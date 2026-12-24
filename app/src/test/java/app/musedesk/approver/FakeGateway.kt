package app.musedesk.approver

import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.ByteString
import okio.ByteString.Companion.toByteString
import java.util.concurrent.CopyOnWriteArrayList

internal fun pair(fill: Int) = X25519.KeyPair(ByteArray(32) { fill.toByte() })

internal class FakeCookie(@Volatile var value: String?) : SessionCookie {
    override val userAgent = "UA-uji"
    override suspend fun read() = value
    override suspend fun rotate(sent: String, setCookie: String) {
        if (value == sent) value = setCookie.substringAfter('=').substringBefore(';')
    }
}

internal class RpcCall(val service: Long, val method: String, val path: String, val body: String, val range: String? = null)

/** Gateway tiruan: REST sesi/token + WebSocket + responder Noise XX sungguhan. */
internal class FakeGateway(
    private val server: MockWebServer,
    private val tokenReply: () -> Pair<Int, String> = { 200 to """{"token":"s0:rahasia"}""" },
    private val vms: () -> String = { """[{"vm_id":"vm-a","name":"A"}]""" },
    /** Kode HTTP penolakan di pintu WebSocket; null = diterima. */
    private val door: () -> Int? = { null },
    /** Kode tutup WebSocket sebagai ganti jawaban RPC; null = dijawab biasa. */
    /** Jawaban untuk permintaan membangunkan VM. */
    private val wake: () -> Int = { 200 },
    private val hangUp: () -> Int? = { null },
    /** Jawaban yang mengalir; true = ditangani di sini (boleh juga sengaja tidak dijawab). */
    private val stream: (RpcCall, Push) -> Boolean = { _, _ -> false },
    private val answer: (RpcCall) -> Pair<Int, String>
) {
    /** Kirim sepotong badan jawaban; potongannya bebas, tidak harus pas sebaris. */
    fun interface Push { fun send(part: ByteArray, end: Boolean) }
    /** Nomor stream yang dibatalkan klien. */
    val resets = CopyOnWriteArrayList<Long>()

    val http = CopyOnWriteArrayList<RecordedRequest>()
    val sockets = CopyOnWriteArrayList<WebSocket>()
    val calls = CopyOnWriteArrayList<RpcCall>()

    fun client() = MuseGateway(server.url("/"), server.url("/v1/noise"))

    fun start() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                http += request
                return when (request.requestUrl!!.encodedPath) {
                    "/api/session" -> MockResponse().setBody("""{"vms":${vms()}}""")
                    "/api/hatch/token" -> tokenReply().let { (status, body) ->
                        MockResponse().setResponseCode(status).setBody(body)
                            .addHeader("Set-Cookie", "hatch_sess=sesi-hasil-rotasi-server-0001; Path=/; HttpOnly")
                    }
                    "/api/hatch/vm/wake" -> MockResponse().setResponseCode(wake()).setBody("")
                    else -> door()?.let { MockResponse().setResponseCode(it) }
                        ?: MockResponse().withWebSocketUpgrade(Responder())
                }
            }
        }
    }

    private inner class Responder : WebSocketListener() {
        private val state = SymmetricState()
        private val ephemeral = pair(0x33)
        private val static = pair(0x44)
        private lateinit var receive: CipherState
        private lateinit var send: CipherState
        private var step = 0
        private var chunk = 1L
        /** Permintaan besar datang dalam beberapa potong berurutan. */
        private val whole = java.io.ByteArrayOutputStream()

        override fun onOpen(webSocket: WebSocket, response: Response) { sockets += webSocket }
        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(1000, null); sockets -= webSocket }
        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { sockets -= webSocket }

        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
            val data = bytes.toByteArray()
            when (step++) {
                0 -> {
                    val peer = data.copyOf(32)
                    state.mixHash(peer); state.mixHash(data.copyOfRange(32, data.size))
                    state.mixHash(ephemeral.public)
                    state.mixKey(X25519.agree(ephemeral.private, peer))
                    val s = state.encryptAndHash(static.public)
                    state.mixKey(X25519.agree(static.private, peer))
                    webSocket.send((ephemeral.public + s + state.encryptAndHash("bukti".toByteArray())).toByteString())
                }
                1 -> {
                    val peerStatic = state.decryptAndHash(data.copyOf(48))
                    state.mixKey(X25519.agree(ephemeral.private, peerStatic))
                    state.decryptAndHash(data.copyOfRange(48, data.size))
                    state.split().let { receive = it.first; send = it.second }
                }
                else -> {
                    val piece = ProtoReader(receive.decrypt(data))
                    whole.write(piece.blob(4)!!)
                    if (piece.number(2) + 1 < piece.number(3)) return
                    val service = ProtoReader(whole.toByteArray().also { whole.reset() })
                    val frame = ProtoReader(service.blob(2)!!)
                    if (frame.blob(5) != null) { resets += frame.number(1); return }
                    val request = ProtoReader(frame.blob(2)!!)
                    val call = RpcCall(
                        service.number(1), String(request.blob(1)!!), String(request.blob(2)!!), String(request.blob(4)!!),
                        Regex("bytes=\\d+-\\d+").find(String(ProtoReader(service.blob(2)!!).blob(2)!!, Charsets.ISO_8859_1))?.value
                    )
                    calls += call
                    hangUp()?.let { webSocket.close(it, "alasan rahasia"); return }
                    val id = frame.number(1)
                    var head = true
                    if (stream(call) { part, end -> reply(webSocket, id, if (head) 200 else null, part, end); head = false }) return
                    val (status, body) = answer(call)
                    // Potong seperti server asli: kepala dengan status, lalu badan per bagian.
                    val parts = body.toByteArray().toList().chunked(40_000).map { it.toByteArray() }.ifEmpty { listOf(EMPTY) }
                    parts.forEachIndexed { index, part ->
                        reply(webSocket, id, if (index == 0) status else null, part, index == parts.lastIndex)
                    }
                }
            }
        }

        /** [status] terisi = kepala jawaban. Urutan enkripsi harus sama dengan urutan kirim. */
        @Synchronized private fun reply(webSocket: WebSocket, stream: Long, status: Int?, part: ByteArray, last: Boolean) {
            val end = if (last) 1L else 0L
            val reply = ProtoWriter().varint(1, stream).run {
                if (status != null) bytes(3, ProtoWriter().varint(1, status.toLong()).bytes(3, part).varint(4, end).build())
                else bytes(4, ProtoWriter().bytes(1, part).varint(2, end).build())
            }.build()
            webSocket.send(send.encrypt(
                ProtoWriter().varint(1, chunk++).varint(2, 0).varint(3, 1)
                    .bytes(4, ProtoWriter().bytes(1, reply).build()).build()
            ).toByteString())
        }
    }
}
