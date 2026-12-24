package app.musedesk.approver

import app.musedesk.approver.MuseGateway.Companion.string
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

enum class ApproverState { CONNECTING, ACTIVE, RETRYING, NEEDS_LOGIN, VM_MISMATCH }

data class ApproverStatus(
    val state: ApproverState,
    val approved: Int = 0,
    /** Domain terakhir yang diizinkan, bila server menyebutkannya. */
    val lastDomain: String = "",
    /** Kartu yang ditolak server berulang kali dan harus diputuskan manual. */
    val stuck: Int = 0
)

/**
 * Penyetuju otomatis kartu approval egress, satu pekerja per akun yang hidup dan login.
 * Logika sweep mengikuti ninetysix-daemon.cjs: allow_always + destination_domain, lalu
 * allow_once bila ditolak. Bagian login email/password aslinya sengaja tidak dibawa.
 */
internal class Approver(
    private val scope: CoroutineScope,
    private val gateway: MuseGateway = MuseGateway(),
    private val retryMs: Long = 5_000L,
    private val sessionPollMs: Long = 15_000L,
    /** Jeda antar pemeriksaan untuk akun ini; dibaca ulang tiap putaran. */
    private val interval: (String) -> Long
) {
    private class Worker(val cookie: SessionCookie) {
        var job: Job? = null
        @Volatile var connection: MuseGateway.Connection? = null
        val wake = Channel<Unit>(Channel.CONFLATED)
        val failures = HashMap<String, Int>()
    }

    private val workers = java.util.concurrent.ConcurrentHashMap<String, Worker>()
    private val _status = MutableStateFlow<Map<String, ApproverStatus>>(emptyMap())
    val status: StateFlow<Map<String, ApproverStatus>> = _status

    /** Samakan pekerja dengan daftar akun yang seharusnya dijaga. Panggil dari main thread. */
    fun sync(wanted: Map<String, () -> SessionCookie>) {
        (workers.keys - wanted.keys).forEach(::stop)
        wanted.forEach { (id, cookie) ->
            if (workers.containsKey(id)) return@forEach
            val worker = Worker(cookie())
            workers[id] = worker
            _status.update { it + (id to ApproverStatus(ApproverState.CONNECTING)) }
            worker.job = scope.launch(Dispatchers.IO) { run(id, worker) }
        }
    }

    fun stop(id: String) {
        workers.remove(id)?.job?.cancel()
        _status.update { it - id }
    }

    /**
     * Pinjam sambungan approver yang sedang hidup; null bila tidak ada. Bila pemakaiannya gagal
     * di tengah jalan, sambungannya dibuang dan approver menyambung ulang sendiri.
     */
    suspend fun <T> borrow(id: String, block: suspend (MuseGateway.Connection) -> T): T? {
        val connection = workers[id]?.connection ?: return null
        try { return block(connection) }
        catch (e: RpcRejected) { throw e }
        // Peminjam yang berhenti menunggu bukan tanda sambungannya rusak.
        catch (e: CancellationException) { throw e }
        catch (e: Throwable) { connection.close(); throw e }
    }

    fun stopAll() = workers.keys.toList().forEach(::stop)

    /** Periksa sekarang juga, mis. saat Muse mulai bekerja atau aplikasi dibuka lagi. */
    fun wake(id: String) { workers[id]?.wake?.trySend(Unit) }
    fun wakeAll() = workers.keys.forEach(::wake)

    private fun patch(id: String, worker: Worker, change: (ApproverStatus) -> ApproverStatus) =
        _status.update { map ->
            // Pekerja yang sudah dihentikan tidak boleh memunculkan statusnya kembali.
            val old = map[id]
            if (old == null || worker.job?.isCancelled == true) map else map + (id to change(old))
        }

    private fun state(id: String, worker: Worker, next: ApproverState) =
        patch(id, worker) { it.copy(state = next) }

    private suspend fun run(id: String, worker: Worker) {
        var retries = 0
        var rejections = 0
        while (true) {
            try {
                gateway.connect(worker.cookie, wake = false).use { connection ->
                    val session = worker.cookie.read()
                    try {
                        // Cookie berubah = logout, ganti akun, atau rotasi oleh halaman. Koneksi lama
                        // masih milik sesi sebelumnya, jadi sambung ulang dan periksa dari awal.
                        while (worker.cookie.read() == session) {
                            sweep(id, worker, connection)
                            retries = 0
                            rejections = 0
                            state(id, worker, ApproverState.ACTIVE)
                            worker.connection = connection
                            withTimeoutOrNull(interval(id)) { worker.wake.receive() }
                        }
                    } finally { worker.connection = null }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: SessionRejected) {
                state(id, worker, ApproverState.NEEDS_LOGIN)
                awaitNewSession(worker, rejections++)
            } catch (e: VmRejected) {
                state(id, worker, ApproverState.VM_MISMATCH)
                awaitNewSession(worker, rejections++)
            } catch (e: Exception) {
                state(id, worker, ApproverState.RETRYING)
                val backoff = (retryMs shl retries.coerceAtMost(6)).coerceAtMost(RETRY_MAX_MS)
                retries++
                withTimeoutOrNull(backoff) { worker.wake.receive() }
            }
        }
    }

    /**
     * Coba lagi begitu cookie berubah (login ulang). Tanpa perubahan pun dicoba setelah
     * 1, 2, 4, … maksimal 16 menit, karena akun baru butuh waktu menyiapkan VM-nya.
     */
    private suspend fun awaitNewSession(worker: Worker, rejections: Int) {
        val rejected = worker.cookie.read()
        repeat(4 shl rejections.coerceAtMost(4)) {
            delay(sessionPollMs)
            if (worker.cookie.read() != rejected) return
        }
    }

    private suspend fun sweep(id: String, worker: Worker, connection: MuseGateway.Connection) {
        val list = connection.call("GET", "/approvals", null) as? JsonObject
            ?: throw ProtocolException("daftar approval tidak dikenal")
        // Kartu yang sama bisa muncul di kedua daftar.
        val cards = listOf("pending", "pending_approvals")
            .flatMap { (list[it] as? JsonArray).orEmpty() }.filterIsInstance<JsonObject>()
            .mapNotNull { card -> card.string("approval_id")?.let { it to card } }.toMap()
        worker.failures.keys.retainAll(cards.keys)
        for ((approval, card) in cards) {
            if ((worker.failures[approval] ?: 0) >= MAX_FAILURES) continue
            val reply = decide(connection, approval)
            if (reply == null) worker.failures.merge(approval, 1, Int::plus)
            else {
                worker.failures.remove(approval)
                val domain = findDomain(card).ifBlank { findDomain(reply) }
                patch(id, worker) { it.copy(approved = it.approved + 1, lastDomain = domain) }
            }
        }
        val stuck = worker.failures.values.count { it >= MAX_FAILURES }
        patch(id, worker) { it.copy(stuck = stuck) }
    }

    private suspend fun decide(connection: MuseGateway.Connection, approval: String): JsonElement? {
        val path = "/approvals/" + java.net.URLEncoder.encode(approval, "UTF-8").replace("+", "%20") + "/decide"
        return try {
            connection.call("POST", path, buildJsonObject {
                put("decision", "allow_always")
                put("always_scope", SCOPE)
                put("allow_always_scope", SCOPE)
            })
        } catch (e: RpcRejected) {
            try { connection.call("POST", path, buildJsonObject { put("decision", "allow_once") }) }
            catch (e: RpcRejected) { null }
        }
    }

    internal companion object {
        private const val SCOPE = "destination_domain"
        private const val MAX_FAILURES = 3
        private const val RETRY_MAX_MS = 5 * 60_000L
        private val DOMAIN_KEYS = listOf("destination_domain", "domain", "destination_host", "host", "hostname")
        private val DOMAIN = Regex("[A-Za-z0-9*]([A-Za-z0-9.-]{0,251}[A-Za-z0-9])?(:\\d{1,5})?")

        /** Hanya nama host yang boleh tampil di UI, bukan URL atau isi permintaan. */
        fun findDomain(node: JsonElement, depth: Int = 0): String {
            if (depth > 4) return ""
            return when (node) {
                is JsonObject -> DOMAIN_KEYS.firstNotNullOfOrNull { key ->
                    (node[key] as? JsonPrimitive)?.contentOrNull?.takeIf { '.' in it && DOMAIN.matches(it) }
                } ?: node.values.firstNotNullOfOrNull { findDomain(it, depth + 1).ifBlank { null } }.orEmpty()
                is JsonArray -> node.firstNotNullOfOrNull { findDomain(it, depth + 1).ifBlank { null } }.orEmpty()
                else -> ""
            }
        }
    }
}
