package app.musedesk.chat

import app.musedesk.approver.MuseGateway
import app.musedesk.approver.NoiseTransport
import app.musedesk.approver.RpcRejected
import app.musedesk.approver.SessionCookie
import app.musedesk.approver.SessionRejected
import app.musedesk.approver.VmRejected
import app.musedesk.data.MediaItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.IOException
import java.util.Base64
import java.util.UUID

/** Lampirannya yang ditolak, bukan obrolannya. */
internal class UploadRejected(status: Int) : RpcRejected(status)

/** [picture] null = avatarnya tidak berubah atau tidak ada. */
internal class ServerProfile(val name: String, val named: Boolean, val avatarMark: String, val picture: ByteArray?)

/** Nasib satu pesan. Hanya [NotSent] yang boleh dikirim ulang atau dialihkan ke jalur lain. */
internal sealed interface Outcome {
    /** Pesannya diterima server. [finished] false = Muse belum selesai saat batas tunggunya habis. */
    data class Replied(val text: String?, val finished: Boolean, val files: List<MediaItem> = emptyList()) : Outcome {
        val empty: Boolean get() = text == null && files.isEmpty()
    }
    /** Pasti tidak ada di server. [gone] = obrolan tujuannya sendiri sudah tidak ada. */
    data class NotSent(val reason: String, val login: Boolean = false, val gone: Boolean = false) : Outcome
    /** Sambungan putus sesudah pesannya lepas dan riwayatnya tidak bisa dicek. */
    data class Unsure(val reason: String) : Outcome
}

/** Sumber sambungan akun: kanal approver yang hidup didahulukan. */
internal interface AccountLines {
    /** null bila akun ini sedang tidak punya sambungan hidup. */
    suspend fun <T : Any> borrow(accountId: String, block: suspend (MuseGateway.Connection) -> T): T?
    /** Suspend karena cookie WebView hanya boleh disentuh dari thread utama. */
    suspend fun cookie(accountId: String): SessionCookie
    /** Server mengabarkan perubahan kartu izin lewat aliran chat. */
    fun approvalsChanged(accountId: String) = Unit
}

/** Yang ingin diketahui peminta selama satu giliran berjalan. */
internal open class TurnWatcher {
    /** Kemajuan mengunggah lampiran besar, 0..1. */
    open fun uploading(part: Float) = Unit
    /** Sambungan siap dan pesannya mulai dikirim. */
    open fun sending() = Unit
    open fun accepted() = Unit
    /** Balasan sejauh ini, makin lama makin panjang. */
    open fun writing(text: String) = Unit
}

/**
 * Kirim pesan dan tunggu balasannya langsung lewat server, tanpa WebView.
 *
 * Server TIDAK menyaring pesan dobel (ID pesan yang sama tetap jadi dua pesan), dan permintaan yang
 * kehabisan waktu di HP bisa saja sudah diterima. Karena itu begitu pesan lepas dari HP, kegagalan
 * apa pun diperiksa dulu ke riwayat server sebelum disebut belum terkirim.
 */
internal class MuseLane(
    private val gateway: MuseGateway,
    private val lines: AccountLines,
    private val pollMs: Long = 2_000L,
    private val restMs: Long = 2_500L
) {
    private class Step(val session: String?, val text: String, val files: List<Outgoing>, val limitMs: Long) {
        var deadline = System.currentTimeMillis() + limitMs
        /** Lampiran yang sudah siap dirujuk, supaya tidak diunggah ulang saat ganti sambungan. */
        val ready = HashMap<Outgoing, JsonObject>()
        @Volatile var dispatched = false
        @Volatile var accepted = false
        /** Nomor pesan terbaru sebelum mengirim. */
        var before = 0L
        var userId: String? = null
        fun left() = deadline - System.currentTimeMillis()
    }

    /** [fresh] = [session] adalah UUID obrolan yang belum ada di server. */
    suspend fun ask(
        accountId: String, session: String?, text: String, limitMs: Long, fresh: Boolean = false,
        watcher: TurnWatcher = TurnWatcher(), files: List<Outgoing> = emptyList()
    ): Outcome {
        val step = Step(session, text, files, limitMs)
        try {
            try {
                lines.borrow(accountId) { talk(it, accountId, step, fresh, watcher) }?.let { return it }
            } catch (e: IOException) {
                // Kanal pinjaman bisa sudah mati tanpa ketahuan (pindah jaringan). Selama pesannya
                // belum lepas, aman diulang di sambungan baru.
                if (step.dispatched) throw e
            }
            return gateway.connect(lines.cookie(accountId)).use { talk(it, accountId, step, fresh, watcher) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val refused = e is RpcRejected && e.status < 500 || e is SessionRejected || e is VmRejected
            if (!step.dispatched || !step.accepted && refused)
                return Outcome.NotSent(
                    MuseGateway.reason(e), e is SessionRejected && !e.noVm,
                    gone = session != null && !fresh && e is RpcRejected && e.status == 404 && e !is UploadRejected
                )
            return recover(accountId, step, watcher, MuseGateway.reason(e))
        }
    }

    private suspend fun talk(
        connection: MuseGateway.Connection, accountId: String, step: Step, fresh: Boolean, watcher: TurnWatcher
    ): Outcome.Replied = coroutineScope {
        val items = step.files.map { file -> step.ready.getOrPut(file) { prepare(connection, step, file, watcher) } }
        // Mengunggah berkas besar tidak boleh memakan waktu menunggu balasannya.
        if (items.isNotEmpty()) step.deadline = System.currentTimeMillis() + step.limitMs
        if (!fresh) step.before = rows(connection, step.session, 1, PROBE_MS).maxOfOrNull { it["seq"].long() } ?: 0L
        val events = Channel<JsonObject>(Channel.UNLIMITED)
        fun listen() = launch {
            try {
                connection.stream(ChatStream.SUBSCRIBE, ChatStream.subscribe(step.session, step.before)) { events.send(it) }
                events.close(IOException("aliran balasan ditutup"))
            } catch (e: Exception) { events.close(if (e is IOException) e else IOException(MuseGateway.reason(e))) }
        }
        watcher.sending()
        // Obrolan baru belum ada di server, jadi baru bisa didengarkan setelah pesannya diterima.
        val early = if (fresh) null else listen()
        val receipt = connection.call(
            "POST", ChatStream.SEND, ChatStream.send(step.text, step.session, ChatStream.node(accountId), items),
            NoiseTransport.DAEMON, if (items.isEmpty()) SEND_MS else FILE_MS
        ) { step.dispatched = true } as? JsonObject
        step.userId = receipt?.get("reply_to_message_id").text() ?: receipt?.get("message_id").text()
        step.accepted = true
        watcher.accepted()
        val listening = early ?: listen()
        try { follow(events, accountId, step, watcher) } finally { listening.cancel() }
    }

    /** Kecil: ikut di dalam pesannya. Besar: diunggah per potong ke penyimpanan akun, lalu dirujuk. */
    private suspend fun prepare(
        connection: MuseGateway.Connection, step: Step, file: Outgoing, watcher: TurnWatcher
    ): JsonObject {
        val encoder = Base64.getEncoder()
        val mime = file.mime.ifBlank { "application/octet-stream" }
        if (file.size <= INLINE && step.files.sumOf { it.size } <= 2 * INLINE)
            return ChatStream.inline(file.name, mime, encoder.encodeToString(file.file.readBytes()))
        val safe = MediaItem.safeName(file.name)
        val extension = safe.substringAfterLast('.', "")
        val path = "workspace/user/files/" + safe.substringBeforeLast('.') + "_" + UUID.randomUUID().toString().take(8) +
            if (extension.isEmpty()) "" else ".$extension"
        val total = step.files.sumOf { it.size }.coerceAtLeast(1)
        val earlier = step.files.takeWhile { it !== file }.sumOf { it.size }
        var done = 0L
        file.file.inputStream().use { input ->
            val buffer = ByteArray(CHUNK)
            while (true) {
                var filled = 0
                while (filled < CHUNK) { val n = input.read(buffer, filled, CHUNK - filled); if (n < 0) break; filled += n }
                if (filled == 0 && done > 0) break
                try {
                    connection.call(
                        "POST", ChatStream.WRITE,
                        ChatStream.write(path, encoder.encodeToString(buffer.copyOf(filled)), done == 0L),
                        NoiseTransport.DAEMON, FILE_MS
                    )
                } catch (e: RpcRejected) { throw UploadRejected(e.status) }
                done += filled
                watcher.uploading(((earlier + done).toFloat() / total).coerceAtMost(1f))
                if (filled < CHUNK) break
            }
        }
        return ChatStream.reference(file.name, mime, path)
    }

    /** Beri nama obrolan sampingan supaya mudah dikenali di daftar; gagal pun tidak apa-apa. */
    suspend fun rename(accountId: String, session: String, title: String): Boolean = try {
        line(accountId) {
            it.call("POST", ChatStream.RENAME, buildJsonObject { put("session_id", session); put("title", title) }, NoiseTransport.DAEMON)
        }
        true
    } catch (e: CancellationException) { throw e } catch (e: Exception) { false }

    /**
     * Nama dan avatar Muse akun ini dari sumber resminya, GET /identity, bukan dari teks halaman.
     * [known] = tanda avatar yang sudah dipegang; gambarnya hanya diambil bila berbeda.
     */
    suspend fun profile(accountId: String, known: String, wake: Boolean): ServerProfile = line(accountId, wake) { connection ->
        val reply = connection.call("GET", "/identity", null, NoiseTransport.DAEMON) as? JsonObject
            ?: throw IOException("profil tidak dikenal")
        val avatar = reply["avatar"] as? JsonObject
        val image = avatar?.get("image_path").text().orEmpty().trimStart('/')
        val exists = (avatar?.get("image_exists") as? JsonPrimitive)?.contentOrNull != "false"
        val usable = exists && image.isNotBlank() && image.split('/').none { it == ".." || it.isBlank() }
        val mark = if (usable) image + "|" + avatar?.get("assets_revision").text().orEmpty() else ""
        val picture = if (!usable || mark == known) null else try {
            connection.bytes("/fs/thumbnail/${MediaItem.encoded(image)}?size=256").takeIf { it.isNotEmpty() }
        } catch (e: RpcRejected) { null }
        ServerProfile(
            reply["name"].text().orEmpty().trim(), (reply["name_set"] as? JsonPrimitive)?.contentOrNull == "true",
            if (picture == null && mark != known) "" else mark, picture
        )
    }

    private suspend fun <T : Any> line(
        accountId: String, wake: Boolean = true, block: suspend (MuseGateway.Connection) -> T
    ): T {
        val shared = try { lines.borrow(accountId, block) } catch (e: IOException) { null }
        return shared ?: gateway.connect(lines.cookie(accountId), wake = wake).use { block(it) }
    }

    private suspend fun follow(
        events: Channel<JsonObject>, accountId: String, step: Step, watcher: TurnWatcher
    ): Outcome.Replied {
        val turn = TurnReader(step.before, step.userId)
        var told: String? = null
        while (!turn.done) {
            val left = step.left()
            if (left <= 0) return Outcome.Replied(turn.text, false, turn.files)
            val settled = turn.resting && turn.answered
            val event = withTimeoutOrNull(if (settled) minOf(left, restMs) else left) { events.receive() }
            if (event == null) { if (settled) break else continue }
            if (event["event"].text()?.startsWith("approval") == true) lines.approvalsChanged(accountId)
            turn.accept(event)
            turn.messages.joinToString("\n\n").takeIf { it.isNotEmpty() && it != told }?.let { told = it; watcher.writing(it) }
        }
        return Outcome.Replied(turn.text, true, turn.files)
    }

    /** Pesan sudah lepas tapi kabarnya putus: riwayat server yang menentukan. */
    private suspend fun recover(accountId: String, step: Step, watcher: TurnWatcher, why: String): Outcome {
        var misses = 0
        var failures = 0
        var last: Outcome.Replied? = null
        fun known(finished: Boolean) = last?.copy(finished = finished) ?: Outcome.Replied(null, finished)
        while (true) {
            delay(pollMs)
            try {
                val rows = try { history(accountId, step.session) }
                catch (e: RpcRejected) { if (e.status == 404) emptyList() else throw e }
                failures = 0
                val mine = rows.firstOrNull { step.isMine(it) }
                if (mine == null && !step.accepted) {
                    if (++misses >= MISSES) return Outcome.NotSent(why)
                } else {
                    if (!step.accepted) { step.accepted = true; watcher.accepted() }
                    val from = mine?.get("seq")?.long() ?: step.before
                    val answers = rows.filter { it["role"].text() == "assistant" && it["seq"].long() > from }.sortedBy { it["seq"].long() }
                    val files = answers.map { MediaEvents.read(it["payload"] as? JsonObject) }
                    val text = answers.filterIndexed { i, _ -> files[i].isEmpty() }.lastOrNull()
                        ?.get("display_text").text()?.takeIf { it.isNotBlank() }
                    val reply = Outcome.Replied(text, true, files.flatten()).takeUnless { it.empty }
                    // Dua kali sama = sudah berhenti ditulis.
                    if (reply != null && reply == last) return reply
                    last = reply
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (++failures >= FAILURES) return if (step.accepted) known(false) else Outcome.Unsure(why)
            }
            if (step.left() <= 0) return if (step.accepted) known(false) else Outcome.Unsure(why)
        }
    }

    private fun Step.isMine(row: JsonObject): Boolean {
        if (row["role"].text() != "user") return false
        return userId?.let { it == row["message_id"].text() }
            ?: (row["seq"].long() > before && textKey(
                MediaEvents.userText(row["payload"] as? JsonObject) ?: row["display_text"].text().orEmpty()
            ) == textKey(text))
    }

    private suspend fun history(accountId: String, session: String?): List<JsonObject> {
        try { lines.borrow(accountId) { rows(it, session, 20, PROBE_MS) }?.let { return it } }
        catch (e: IOException) { /* kanalnya yang putus; coba yang baru */ }
        return gateway.connect(lines.cookie(accountId)).use { rows(it, session, 20, PROBE_MS) }
    }

    private suspend fun rows(
        connection: MuseGateway.Connection, session: String?, limit: Int, timeoutMs: Long
    ): List<JsonObject> {
        val path = ServerChat.HISTORY + "?limit=$limit" + ServerChat.sessionQuery("&", session)
        val reply = connection.call("GET", path, null, NoiseTransport.DAEMON, timeoutMs) as? JsonObject
        return (reply?.get("chat_events") as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
    }

    private fun JsonElement?.text() = (this as? JsonPrimitive)?.contentOrNull
    private fun JsonElement?.long() = (this as? JsonPrimitive)?.longOrNull ?: 0L

    private companion object {
        const val SEND_MS = 20_000L
        const val FILE_MS = 60_000L
        /** Batas lampiran yang ikut di dalam pesan. */
        const val INLINE = 512L * 1024
        /** Ukuran potongan unggahan, sama dengan halaman Muse. */
        const val CHUNK = 512 * 1024
        const val PROBE_MS = 6_000L
        const val MISSES = 3
        const val FAILURES = 3
    }
}
