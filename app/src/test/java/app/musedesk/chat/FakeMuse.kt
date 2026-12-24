package app.musedesk.chat

import app.musedesk.approver.FakeGateway
import app.musedesk.approver.RpcCall
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import okhttp3.mockwebserver.MockWebServer
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/** Muse tiruan dengan perilaku yang direkam dari server asli: tanda terima dulu, balasan mengalir. */
internal class FakeMuse(server: MockWebServer, wake: () -> Int = { 503 }, door: () -> Int? = { null }) {
    /** Berkas di penyimpanan akun, isinya teks biasa. */
    val store = java.util.concurrent.ConcurrentHashMap<String, String>()
    val titles = java.util.concurrent.ConcurrentHashMap<String, String>()
    @Volatile var identity = """{"name":"Muse","name_set":false}"""
    /** Lampiran yang dikirim Muse sesudah teksnya: isi `payload` apa adanya. */
    @Volatile var shows: List<String> = emptyList()
    class Row(val session: String?, val role: String, val text: String, val seq: Int, val id: String, val payload: String = "") {
        @Volatile var finished = true
    }
    val rows = CopyOnWriteArrayList<Row>()
    private val listeners = CopyOnWriteArrayList<Pair<String?, FakeGateway.Push>>()
    private var seq = 100
    /** Pesan-pesan Muse untuk satu pesan user. */
    @Volatile var reply: (String) -> List<String> = { listOf("balasan: $it") }
    /** Terima pesannya tapi putuskan sambungan sebelum tanda terimanya sampai. */
    @Volatile var dropAfterAccept = false
    /** Putuskan sambungan tanpa menerima pesannya. */
    @Volatile var dropBeforeAccept = false
    @Volatile var refuse: Int? = null
    @Volatile var silent = false

    @Synchronized fun add(session: String?, role: String, text: String, payload: String = "") =
        Row(session, role, text, ++seq, "m$seq", payload).also { rows += it }
    fun users() = rows.filter { it.role == "user" }.map { it.text }

    val gateway: FakeGateway = FakeGateway(server, door = door, wake = wake, stream = ::stream) { call ->
        files(call)?.let { return@FakeGateway it }
        when {
            call.path == ChatStream.SEND -> (refuse ?: 500) to "{}"
            call.path == "/approvals" -> 200 to """{"ok":true,"result":{"pending":[]}}"""
            call.path.startsWith(ServerChat.SESSIONS) -> 200 to """{"sessions":[${
                rows.mapNotNull { it.session }.distinct().joinToString(",") { """{"session_id":"$it","title":"Judul $it","is_thread":true}""" }
            }]}"""
            else -> {
                val session = query(call.path, "session_id")
                val limit = query(call.path, "limit")?.toInt() ?: 50
                val mine = rows.filter { it.session == session }
                if (session != null && mine.isEmpty()) 404 to """{"ok":false,"error":{"code":"not_found"}}"""
                else 200 to """{"ok":true,"result":{"has_more":false,"chat_events":[${mine.takeLast(limit).joinToString(",") { row ->
                    """{"event_name":"message.${row.role}","message_id":"${row.id}","role":"${row.role}","seq":${row.seq},
                        "display_text":${JsonPrimitive(row.text)},"payload":{"role":"${row.role}"${row.payload}}}"""
                }}]}}"""
            }
        }
    }.also { it.start() }

    private fun files(call: RpcCall): Pair<Int, String>? = when {
        call.path == ChatStream.WRITE -> {
            val body = Json.parseToJsonElement(call.body) as JsonObject
            val path = (body["path"] as JsonPrimitive).content
            val part = String(java.util.Base64.getDecoder().decode((body["data_base64"] as JsonPrimitive).content))
            store[path] = (if ((body["append"] as JsonPrimitive).content == "true") store[path].orEmpty() else "") + part
            200 to """{"ok":true,"result":{"path":"/$path"}}"""
        }
        call.path == ChatStream.RENAME -> {
            val body = Json.parseToJsonElement(call.body) as JsonObject
            titles[(body["session_id"] as JsonPrimitive).content] = (body["title"] as JsonPrimitive).content
            200 to """{"ok":true,"result":{"updated":true}}"""
        }
        call.path == "/identity" -> 200 to """{"ok":true,"result":$identity}"""
        call.path.startsWith("/fs/thumbnail/") -> 200 to "gambar kecil"
        call.path.startsWith("/fs/raw/") -> {
            val all = store[java.net.URLDecoder.decode(call.path.removePrefix("/fs/raw/"), "UTF-8")]
            val (from, to) = Regex("(\\d+)-(\\d+)").find(call.range.orEmpty())!!.destructured
            if (all == null) 404 to """{"ok":false,"error":{"code":"not_found"}}"""
            else if (from.toInt() >= all.length) 416 to "" else 206 to all.substring(from.toInt(), minOf(all.length, to.toInt() + 1))
        }
        else -> null
    }

    private fun query(path: String, key: String) = Regex("[?&]$key=([^&]+)").find(path)?.groupValues?.get(1)

    private fun stream(call: RpcCall, push: FakeGateway.Push): Boolean {
        if (call.path != ChatStream.SEND && call.path != ChatStream.SUBSCRIBE) return false
        val body = Json.parseToJsonElement(call.body) as JsonObject
        val session = (body["session_id"] as? JsonPrimitive)?.contentOrNull
        if (call.path == ChatStream.SUBSCRIBE) {
            push.send("""{"type":"res","status":"ok","payload":{"session_id":"${session ?: "utama"}"}}""".line(), false)
            // Seperti server asli: yang sudah terjadi sejak nomor yang diminta disiarkan ulang.
            val after = (body["after_chat_event_seq"] as JsonPrimitive).content.toInt()
            listeners += session to push
            for (row in rows) if (row.session == session && row.seq > after && row.finished) {
                push.send(line(session, if (row.role == "user") "message.user" else "delta.message_done", if (row.role == "user") user(row) else done(row)), false)
            }
            return true
        }
        refuse?.let { return false }
        if (dropBeforeAccept) { gateway.sockets.last().close(1011, null); return true }
        val items = body["items"]!!.jsonArray.map { it.jsonObject }
        val text = (items[0]["text"] as? JsonPrimitive)?.content.orEmpty()
        // Seperti server asli: penanda lampiran ditempel di teks, rinciannya di metadata.
        val sent = items.filter { it["type"].toString() != "\"text\"" }.map { item ->
            val name = (item["filename"] as JsonPrimitive).content
            val path = (item["path"] as? JsonPrimitive)?.content ?: "workspace/user/files/$name".also { store[it] = String(java.util.Base64.getDecoder().decode((item["data_base64"] as JsonPrimitive).content)) }
            Triple(name, (item["mime_type"] as JsonPrimitive).content, path)
        }
        val mine = if (sent.isEmpty()) add(session, "user", text) else add(session, "user", text + sent.joinToString("") { "\n[file:${it.second} ${it.third}]" },
            ""","metadata":{"attachments":[${sent.joinToString(",") { """{"filename":"${it.first}","mime_type":"${it.second}","path":"${it.third}","bytes_len":${store[it.third]?.length ?: 0}}""" }}],"parts":[{"type":"text","text":${JsonPrimitive(text)}}]}""")
        if (dropAfterAccept) {
            reply(text).forEach { add(session, "assistant", it) }
            gateway.sockets.last().close(1011, null)
            return true
        }
        push.send("""{"message_id":"${mine.id}","reply_to_message_id":"${mine.id}","session_id":"${session ?: "utama"}"}""".toByteArray(), true)
        if (!silent) thread(isDaemon = true) { answer(mine) }
        return true
    }

    private fun answer(mine: Row) {
        // Obrolan baru baru didengarkan setelah tanda terimanya sampai; server asli mengulang event-nya.
        val end = System.currentTimeMillis() + 3_000
        while (listeners.none { it.first == mine.session } && System.currentTimeMillis() < end) Thread.sleep(5)
        event(mine, "message.user", user(mine))
        event(mine, "task.status", """"status":"running"""")
        for (text in reply(mine.text)) {
            val row = Row(mine.session, "assistant", text, nextSeq(), "m$seq").also { it.finished = false; rows += it }
            event(mine, "delta.message_start", """"message_seq":${row.seq}""")
            text.chunked(5).forEach { event(mine, "delta.text_append", """"message_seq":${row.seq},"text":${JsonPrimitive(it)}"""); Thread.sleep(3) }
            row.finished = true
            event(mine, "delta.message_done", done(row))
        }
        for (shown in shows) event(mine, "delta.presentation", """"chat_event_seq":${nextSeq()},$shown""")
        event(mine, "task.status", """"status":"completed"""")
    }

    private fun event(mine: Row, name: String, payload: String) {
        val bytes = line(mine.session, name, payload)
        // Dipotong di tengah baris, bahkan di tengah huruf, seperti di jaringan asli.
        val cut = bytes.size / 2
        for ((session, push) in listeners) if (session == mine.session) {
            push.send(bytes.copyOf(cut), false); push.send(bytes.copyOfRange(cut, bytes.size), false)
        }
    }
    private fun line(session: String?, name: String, payload: String) =
        """{"type":"event","event":"$name","payload":{"session_id":"${session ?: "utama"}",$payload}}""".line()
    private fun user(row: Row) = """"message_id":"${row.id}","seq":${row.seq}"""
    private fun done(row: Row) = """"message_seq":${row.seq},"status":"completed","transcript":{"messages":[{"content":[{"type":"text","text":${JsonPrimitive(row.text)}}]}]}"""
    @Synchronized private fun nextSeq() = ++seq
    private fun String.line() = (this + "\n").toByteArray()
}
