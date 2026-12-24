package app.musedesk.approver

import app.musedesk.data.DeskJson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ClosedReceiveChannelException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import java.io.Closeable
import java.io.IOException
import java.security.SecureRandom
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Sesi login ditolak: perlu login ulang di halaman Muse. [noVm] = sesinya dibaca, tapi server belum
 * memberi VM (masih disiapkan, atau login-nya minta verifikasi), jadi masih pantas dicoba lagi.
 */
internal class SessionRejected(val noVm: Boolean = false) : Exception()
/** Akun dan VM tidak cocok; login ulang otomatis tidak akan menolong. */
internal class VmRejected : Exception()
/** Server menjawab tapi menolak permintaan ini; koneksinya sendiri sehat. */
internal open class RpcRejected(val status: Int) : Exception()
internal class SessionUnreadable : IOException("cookie akun tidak bisa dibaca")
/** Gagal di tengah jalur; pesannya aman ditampilkan: hanya tahap, kode, dan jenis gangguannya. */
internal class GatewayFailed(message: String, val status: Int = 0) : IOException(message)

/**
 * Jejak satu percobaan menyambung, untuk "Info jalur chat". Isinya hanya nama tahap, kode HTTP
 * atau kode penutupan, jumlah VM, dan nama kolom; tidak pernah token, id, atau isi jawaban.
 */
internal class GatewayTrace {
    private val steps = java.util.Collections.synchronizedList(mutableListOf<String>())
    fun ok(step: String) { steps += "$step OK" }
    fun fail(step: String) { steps += step }
    /** Sudah lolos jabat tangan: kegagalan sesudah ini soal permintaannya, bukan jalurnya. */
    @Volatile var connected = false
    override fun toString() = synchronized(steps) { steps.joinToString(" > ") }
}

/** Cookie sesi satu akun di profil WebView-nya. Tidak pernah disalin ke penyimpanan lain. */
internal interface SessionCookie {
    val userAgent: String
    /** null = memang tidak ada; [SessionUnreadable] = penyimpanannya sendiri tidak bisa dibuka. */
    suspend fun read(): String?
    /** Terapkan rotasi dari server, hanya bila cookie yang dipakai masih yang [sent]. */
    suspend fun rotate(sent: String, setCookie: String)
}

/*
 * Klien gateway approval muse.ai, porting native dari ninetysix-approver work/rpc.cjs.
 * Pesan exception sengaja tanpa isi respons/URL karena keduanya bisa memuat token.
 */
internal class MuseGateway(
    private val api: HttpUrl = "https://muse.ai/".toHttpUrl(),
    private val gateway: HttpUrl = "https://hatch.metaaivm.com/v1/noise".toHttpUrl(),
    private val wakePauseMs: Long = 2_500L,
    private val wakeLimitMs: Long = 75_000L
) {
    private val http = OkHttpClient.Builder()
        // Cookie dipasang manual, jadi jangan pernah ikut pengalihan ke host lain.
        .followRedirects(false)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    /**
     * Selalu mengambil token baru, jadi menyambung ulang tidak pernah memakai token basi.
     *
     * VM akun yang lama tidak dipakai ditidurkan server: pintunya menjawab 502 terus sampai ada
     * yang membangunkannya lewat /api/hatch/vm/wake, persis yang dilakukan halaman Muse. [wake]
     * false untuk pekerjaan latar yang tidak pantas membangunkan VM orang.
     */
    suspend fun connect(
        cookie: SessionCookie, trace: GatewayTrace = GatewayTrace(), wake: Boolean = true
    ): Connection {
        val vm = trace.step("sesi") { findVm(cookie, trace) }
        val limit = System.currentTimeMillis() + wakeLimitMs
        var tries = 0
        while (true) {
            try { return dial(cookie, vm, trace) }
            catch (e: GatewayFailed) {
                if (!wake || e.status !in ASLEEP || System.currentTimeMillis() >= limit) throw e
                if (tries % WAKE_EVERY == 0) try { trace.step("bangunkan VM") { wakeVm(cookie, vm, tries / WAKE_EVERY) } }
                    catch (_: IOException) { throw e }
                tries++
                delay(wakePauseMs)
            }
        }
    }

    private suspend fun dial(cookie: SessionCookie, vm: Vm, trace: GatewayTrace): Connection {
        val token = trace.step("token") { mintToken(cookie, vm) }
        val url = gateway.newBuilder()
            .addQueryParameter("vm_id", vm.id)
            .addQueryParameter("auth_token", token.string("token") ?: throw ProtocolException("token kosong"))
            .apply { token.string("notary_token")?.let { addQueryParameter("notary_token", it) } }
            .addQueryParameter("app_id", APP_ID)
            .addQueryParameter("request_id", UUID.randomUUID().toString())
            .build()
        val socket = Socket()
        socket.web = http.newWebSocket(
            Request.Builder().url(url).header("Origin", ORIGIN)
                .header("User-Agent", cookie.userAgent).build(),
            socket
        )
        try {
            trace.step("pintu gateway") { socket.opened() }
            val noise = NoiseInitiator()
            val nonce = ByteArray(32).also(SecureRandom()::nextBytes)
            socket.send(noise.message1(ProtoWriter().bytes(1, nonce).build()))
            trace.step("jabat tangan") {
                noise.readMessage2(socket.next(HANDSHAKE_MS))
                socket.send(noise.message3())
            }
            trace.connected = true
            val (send, receive) = noise.split()
            return Connection(socket, NoiseTransport(send, receive))
        } catch (e: Throwable) {
            socket.close()
            throw e
        }
    }

    private suspend fun <T> GatewayTrace.step(name: String, block: suspend () -> T): T =
        try { block().also { ok(name) } }
        catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Exception) { fail(name + ": " + reason(e)); throw e }

    private class Vm(val id: String, val name: String)

    private suspend fun findVm(cookie: SessionCookie, trace: GatewayTrace): Vm {
        val session = call(cookie, "api/session", null)
        val vms = (session["vms"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
        val pick = vms.firstOrNull { (it["is_preferred"] as? JsonPrimitive)?.booleanOrNull == true }
            ?: vms.firstOrNull() ?: session
        trace.ok("${vms.size} VM")
        // Belum ada VM = halaman belum benar-benar login/selesai menyiapkan akun.
        val id = pick.string("vm_id") ?: throw SessionRejected(noVm = true)
        // Dipakai sebagai nama host, jadi jangan terima karakter lain.
        if (!VM_ID.matches(id)) throw ProtocolException("id VM tidak dikenal")
        return Vm(id, pick.string("name") ?: pick.string("vm_name") ?: id)
    }

    private suspend fun mintToken(cookie: SessionCookie, vm: Vm): JsonObject = call(
        cookie, "api/hatch/token",
        buildJsonObject {
            put("vmAddress", "https://${vm.id}.metaaivm.com/")
            put("vmName", vm.name)
        }.toString()
    )

    private suspend fun wakeVm(cookie: SessionCookie, vm: Vm, count: Int) {
        ask(cookie, "api/hatch/vm/wake", buildJsonObject { put("vm_id", vm.id); put("retry_count", count) }.toString())
    }

    private suspend fun call(cookie: SessionCookie, path: String, body: String?): JsonObject =
        parse(ask(cookie, path, body)) as? JsonObject ?: throw ProtocolException("jawaban bukan JSON")

    private suspend fun ask(cookie: SessionCookie, path: String, body: String?): String {
        var attempt = 0
        while (true) {
            val sent = cookie.read() ?: throw SessionRejected()
            val request = Request.Builder().url(api.resolve(path)!!)
                // Hanya hatch_sess: cookie lain membuat endpoint token menjawab 403.
                .header("Cookie", "$SESSION_COOKIE=$sent")
                .header("User-Agent", cookie.userAgent)
                .header("Accept", "*/*")
                .header("Origin", ORIGIN).header("Referer", "$ORIGIN/")
                .header("Sec-Fetch-Dest", "empty").header("Sec-Fetch-Mode", "cors")
                .header("Sec-Fetch-Site", "same-origin")
                .apply { if (body != null) post(body.toRequestBody(JSON)) }
                .build()
            val (status, text) = http.newCall(request).await().use { response ->
                if (response.isSuccessful) rotatedSession(response)?.let { cookie.rotate(sent, it) }
                response.code to response.peekBody(MAX_BODY).string()
            }
            when {
                status in 200..299 -> return text
                VM_MISMATCH.containsMatchIn(text) -> throw VmRejected()
                // Endpoint token kadang menolak sesaat dengan 403.
                status == 403 && ++attempt < 4 -> delay(FORBIDDEN_RETRY_MS)
                status == 401 || status == 403 || status in 300..399 -> throw SessionRejected()
                else -> throw IOException("HTTP $status")
            }
        }
    }

    /**
     * Satu kanal Noise untuk semua keperluan akun: approval, riwayat, kirim, dan aliran balasan.
     * Hanya [read] yang membaca socket; tiap jawaban diantar ke peminta menurut nomor stream-nya,
     * jadi permintaan boleh berjalan bersamaan tanpa saling menunggu.
     */
    class Connection internal constructor(
        private val socket: Socket, private val transport: NoiseTransport
    ) : Closeable {
        private val gate = Any()
        private val inboxes = HashMap<Long, Channel<RpcFrame>>()
        private var broken: Throwable? = null

        init { CoroutineScope(SupervisorJob() + Dispatchers.IO).launch { read() } }

        private suspend fun read() {
            val why: Throwable = try {
                while (true) {
                    val frame = transport.read(socket.receive()) ?: continue
                    synchronized(gate) { inboxes[frame.streamId] }?.trySend(frame)
                }
                @Suppress("UNREACHABLE_CODE") error("")
            } catch (e: ClosedReceiveChannelException) {
                GatewayFailed("koneksi ditutup")
            } catch (e: Throwable) { e }
            synchronized(gate) {
                broken = why
                inboxes.values.forEach { it.close(why) }
                inboxes.clear()
            }
            socket.close()
        }

        /** Urutan enkripsi harus sama dengan urutan kirim, jadi keduanya dalam satu kunci. */
        private fun open(
            method: String, path: String, body: JsonObject?, service: Long, extra: Pair<String, String>? = null
        ): Pair<Long, Channel<RpcFrame>> {
            val headers = buildList {
                if (body != null) add("Content-Type" to "application/json")
                add("x-request-id" to UUID.randomUUID().toString())
                add("x-app-id" to APP_ID)
                extra?.let { add(it) }
            }
            synchronized(gate) {
                broken?.let { throw it }
                val (stream, frames) = transport.request(
                    method, path, headers, body?.toString()?.toByteArray() ?: EMPTY, service
                )
                val inbox = Channel<RpcFrame>(Channel.UNLIMITED)
                inboxes[stream] = inbox
                try { frames.forEach(socket::send) } catch (e: Throwable) { inboxes -= stream; throw e }
                return stream to inbox
            }
        }

        private fun forget(stream: Long) { synchronized(gate) { inboxes -= stream } }

        /**
         * Satu permintaan, satu jawaban utuh. [onSent] dipanggil begitu permintaannya lepas dari HP:
         * gagal sebelum itu berarti pasti belum terkirim. [ProtocolException]/IO = buang koneksinya.
         */
        suspend fun call(
            method: String, path: String, body: JsonObject?, service: Long = NoiseTransport.SENTINEL,
            timeoutMs: Long = RPC_MS, onSent: () -> Unit = {}
        ): JsonElement {
            val opened = open(method, path, body, service)
            onSent()
            val (status, data) = whole(opened, timeoutMs)
            val reply = parse(data.toString(Charsets.UTF_8))
            val envelope = reply as? JsonObject
            val failed = envelope?.get("error").let { it != null && it !is kotlinx.serialization.json.JsonNull }
            if (status == 401) throw SessionRejected()
            if (failed || status >= 400) throw RpcRejected(status)
            return if ((envelope?.get("ok") as? JsonPrimitive)?.booleanOrNull == true && "result" in envelope)
                envelope.getValue("result") else reply ?: throw ProtocolException("jawaban bukan JSON")
        }

        private suspend fun whole(opened: Pair<Long, Channel<RpcFrame>>, timeoutMs: Long): Pair<Int, ByteArray> {
            val (stream, inbox) = opened
            val data = java.io.ByteArrayOutputStream()
            var status = 200
            try {
                withTimeoutOrNull(timeoutMs) {
                    while (true) {
                        val frame = inbox.receive()
                        if (frame.reset) throw IOException("stream direset")
                        frame.status?.let { status = it }
                        data.write(frame.body)
                        if (data.size() > MAX_BODY) throw ProtocolException("respons terlalu besar")
                        if (frame.end) break
                    }
                } ?: throw IOException("RPC timeout")
            } finally { forget(stream) }
            return status to data.toByteArray()
        }

        /**
         * Sepotong berkas mulai [from], paling banyak [count] byte; kosong = sudah habis. Berkas besar
         * diminta per potong supaya memori HP tidak ikut membengkak.
         */
        suspend fun bytes(path: String, from: Long = 0, count: Int = 0, timeoutMs: Long = FILE_MS): ByteArray {
            val range = if (count > 0) "Range" to "bytes=$from-${from + count - 1}" else null
            val (status, data) = whole(open("GET", path, null, NoiseTransport.DAEMON, range), timeoutMs)
            return when {
                status == 416 -> EMPTY
                status == 401 -> throw SessionRejected()
                status >= 400 -> throw RpcRejected(status)
                // Server mengabaikan Range dan mengirim semuanya: hanya sah untuk potongan pertama.
                status == 200 && from > 0 -> EMPTY
                else -> data
            }
        }

        /** Jawaban yang mengalir, satu JSON per baris. Dibatalkan = server diberi tahu untuk berhenti. */
        suspend fun stream(
            path: String, body: JsonObject, service: Long = NoiseTransport.DAEMON, onLine: suspend (JsonObject) -> Unit
        ) {
            val (stream, inbox) = open("POST", path, body, service)
            val line = java.io.ByteArrayOutputStream()
            var status = 200
            var ended = false
            suspend fun flush() {
                val text = line.toString("UTF-8")
                line.reset()
                if (status < 400 && text.isNotBlank()) (parse(text) as? JsonObject)?.let { onLine(it) }
            }
            try {
                while (!ended) {
                    val frame = inbox.receive()
                    ended = frame.end
                    if (frame.reset) throw IOException("stream direset")
                    frame.status?.let { status = it }
                    var from = 0
                    // Baris boleh terpotong di mana saja, jadi dipisah per byte sebelum dibaca sebagai teks.
                    for (at in frame.body.indices) if (frame.body[at] == '\n'.code.toByte()) {
                        line.write(frame.body, from, at - from)
                        from = at + 1
                        flush()
                    }
                    line.write(frame.body, from, frame.body.size - from)
                    if (line.size() > MAX_BODY) throw ProtocolException("respons terlalu besar")
                }
                if (status == 401) throw SessionRejected()
                if (status >= 400) throw RpcRejected(status)
                flush()
            } finally {
                forget(stream)
                if (!ended) synchronized(gate) {
                    if (broken == null) runCatching { transport.reset(stream, service).forEach(socket::send) }
                }
            }
        }

        override fun close() = socket.close()
    }

    internal class Socket : WebSocketListener() {
        lateinit var web: WebSocket
        private val open = Channel<Unit>(1)
        // Riwayat panjang datang bertubi-tubi; yang dibatasi ukurannya, bukan jumlah pesannya.
        private val incoming = Channel<ByteArray>(Channel.UNLIMITED)
        private val queued = AtomicLong()

        override fun onOpen(webSocket: WebSocket, response: Response) { open.trySend(Unit) }
        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
            // Satu pesan terlewat merusak urutan nonce; lebih baik sambung ulang.
            if (queued.addAndGet(bytes.size.toLong()) > MAX_QUEUE) end(webSocket, "jawaban terlalu besar")
            else incoming.trySend(bytes.toByteArray())
        }
        // Alasan dari server tidak ikut dicatat karena isinya tidak bisa dijamin aman.
        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) =
            end(webSocket, "ditutup gateway (kode $code)")
        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = end(
            webSocket,
            // 101 = sudah tersambung; selain itu gateway menolak sebelum jadi WebSocket.
            response?.code?.takeIf { it != 101 }?.let { if (it in ASLEEP) "VM Muse tertidur (HTTP $it)" else "ditolak gateway (HTTP $it)" }
                ?: networkReason(t),
            response?.code?.takeIf { it != 101 } ?: 0
        )

        private fun end(webSocket: WebSocket, why: String, status: Int = 0) {
            open.close(GatewayFailed(why, status))
            incoming.close(GatewayFailed(why, status))
            webSocket.cancel()
        }

        suspend fun opened() = guard(HANDSHAKE_MS) { open.receive() }
        suspend fun next(timeout: Long) = guard(timeout) { receive() }
        suspend fun receive(): ByteArray = incoming.receive().also { queued.addAndGet(-it.size.toLong()) }

        private suspend fun <T> guard(timeout: Long, block: suspend () -> T): T =
            try { withTimeout(timeout) { block() } }
            catch (e: TimeoutCancellationException) { throw GatewayFailed("tidak dijawab ${timeout / 1000} dtk") }

        fun send(data: ByteArray) {
            // Tutupnya sudah tercatat lengkap di antrean masuk; ini hanya bila belum sempat.
            if (!web.send(data.toByteString())) throw incoming.tryReceive().exceptionOrNull() as? IOException
                ?: GatewayFailed("koneksi putus")
        }

        fun close() {
            web.close(1000, null)
            incoming.close()
        }
    }

    companion object {
        const val SESSION_COOKIE = "hatch_sess"
        private const val APP_ID = "hatch-web"
        private const val ORIGIN = "https://muse.ai"
        private const val HANDSHAKE_MS = 15_000L
        private const val RPC_MS = 20_000L
        private const val FILE_MS = 60_000L
        /** Jawaban pintu gateway selama VM-nya belum bangun. */
        private val ASLEEP = setOf(502, 503)
        /** Minta bangun lagi tiap sekian percobaan. */
        private const val WAKE_EVERY = 5
        private const val FORBIDDEN_RETRY_MS = 1_200L
        private const val MAX_BODY = 4L * 1024 * 1024
        private const val MAX_QUEUE = 3 * MAX_BODY
        private val JSON = "application/json".toMediaType()
        private val VM_ID = Regex("[A-Za-z0-9-]{1,63}")
        private val VM_MISMATCH = Regex("hatch_vm_auth_no_match|Gateway VM auth token unavailable", RegexOption.IGNORE_CASE)

        private fun parse(text: String): JsonElement? =
            runCatching { DeskJson.json.parseToJsonElement(text) }.getOrNull()

        /** Set-Cookie berisi sesi hasil rotasi server, bila ada (nilai kosong = penghapusan). */
        fun rotatedSession(response: Response): String? = response.headers("Set-Cookie")
            .lastOrNull { it.startsWith("$SESSION_COOKIE=") && it.substringBefore(';').length > 24 }

        /** Sebab yang aman ditampilkan; pesan pengecualian lain tidak pernah diteruskan. */
        fun reason(e: Throwable): String = when (e) {
            is SessionRejected -> if (e.noVm) "VM Muse belum siap" else "belum login"
            is VmRejected -> "akun dan VM tidak cocok"
            is RpcRejected -> "HTTP ${e.status}"
            is ProtocolException, is IOException -> e.message?.take(60) ?: "gangguan"
            else -> e.javaClass.simpleName.take(30)
        }

        private fun networkReason(t: Throwable): String = when (t) {
            is java.net.UnknownHostException -> "alamat gateway tidak ketemu (DNS)"
            is java.net.SocketTimeoutException -> "jaringan kehabisan waktu"
            is javax.net.ssl.SSLException -> "TLS gagal"
            is java.net.ConnectException -> "gateway tidak bisa dihubungi"
            is java.io.EOFException -> "diputus gateway tanpa kode"
            else -> "jaringan putus (${t.javaClass.simpleName.take(30)})"
        }

        internal fun JsonObject.string(key: String): String? =
            (get(key) as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
    }
}

internal suspend fun Call.await(): Response = suspendCancellableCoroutine { cont ->
    cont.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) = cont.resumeWithException(
            IOException("jaringan gagal")
        )
        override fun onResponse(call: Call, response: Response) {
            if (cont.isActive) cont.resume(response) else response.close()
        }
    })
}
