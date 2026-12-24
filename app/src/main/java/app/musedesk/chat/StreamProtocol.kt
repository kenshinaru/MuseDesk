package app.musedesk.chat

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.util.UUID

/**
 * Bentuk chat yang terbukti jalan di server asli dengan sesi web (24 Des 2026): HTTP biasa di dalam
 * kanal Noise, service daemon. POST /chat/stream hanya menjawab tanda terima; balasannya mengalir
 * lewat POST /chat/subscribe, satu JSON per baris. Murni, tanpa jaringan.
 */
internal object ChatStream {
    const val SEND = "/chat/stream"
    const val SUBSCRIBE = "/chat/subscribe"
    const val WRITE = "/fs/write"
    const val RENAME = "/session/rename"
    private val CAPABILITIES = buildJsonArray { add("chat_cancel"); add("delta_stream") }

    /** Pengenal perangkat yang tetap per akun, tanpa membawa data apa pun. */
    fun node(accountId: String): String = UUID.nameUUIDFromBytes("musedesk:$accountId".toByteArray()).toString()

    /**
     * [session] null = obrolan utama. UUID yang belum dikenal server melahirkan obrolan baru.
     * [files] sudah berbentuk item server: lihat [inline] dan [reference].
     */
    fun send(text: String, session: String?, node: String, files: List<JsonObject> = emptyList()): JsonObject = buildJsonObject {
        put("items", buildJsonArray {
            if (text.isNotBlank() || files.isEmpty()) add(buildJsonObject { put("type", "text"); put("text", text) })
            files.forEach { add(it) }
        })
        put("node_id", node)
        if (session != null) put("session_id", session)
        put("capabilities", CAPABILITIES)
    }

    /** Lampiran kecil ikut di dalam pesannya. */
    fun inline(name: String, mime: String, base64: String): JsonObject = buildJsonObject {
        put("type", if (mime.startsWith("image/")) "image" else "file")
        put("mime_type", mime); put("data_base64", base64); put("filename", name)
    }

    /** Lampiran yang sudah diunggah ke penyimpanan akun. */
    fun reference(name: String, mime: String, path: String): JsonObject = buildJsonObject {
        put("type", "file_ref"); put("mime_type", mime); put("path", path); put("filename", name)
    }

    fun write(path: String, base64: String, first: Boolean): JsonObject = buildJsonObject {
        put("path", path); put("data_base64", base64)
        put("overwrite", first); put("append", !first); put("create_parent", first)
    }

    fun subscribe(session: String?, after: Long): JsonObject = buildJsonObject {
        if (session != null) put("session_id", session)
        put("after_stream_seq", 0)
        put("after_chat_event_seq", after)
        put("capabilities", CAPABILITIES)
    }
}

/**
 * Merangkai satu giliran dari aliran event: yang dihitung hanya balasan sesudah pesan [userId].
 * Muse boleh menulis beberapa pesan dalam satu giliran ("aku cek ya", lalu hasilnya), jadi giliran
 * baru selesai saat tugasnya selesai, bukan saat pesan pertamanya selesai.
 */
internal class TurnReader(private val before: Long, private val userId: String?) {
    private val parts = java.util.TreeMap<Long, StringBuilder>()
    private val writing = HashSet<Long>()
    /** Pesan yang teks utuhnya sudah datang; potongan yang menyusul dari siaran ulang diabaikan. */
    private val whole = HashSet<Long>()
    /** Lampiran per event; event yang sama bisa disiarkan ulang. */
    private val media = java.util.TreeMap<Long, List<app.musedesk.data.MediaItem>>()
    private var session: String? = null
    private var mine: Long? = null
    private var started = false

    var done = false
        private set
    /** Kabar terakhir soal kesibukan Muse. Potongan teks tidak mengubahnya: bisa saja siaran ulang. */
    private var idle = false
    /** Muse sudah diam dan semua pesannya utuh; dipakai bila tanda selesai tidak pernah datang. */
    val resting: Boolean get() = idle && writing.isEmpty()

    private fun after() = maxOf(before, mine ?: 0L)

    /** Pesan Muse di giliran ini, berurutan. */
    val messages: List<String> get() = parts.tailMap(after(), false).values.map { it.toString().trim() }.filter { it.isNotEmpty() }
    val text: String? get() = messages.lastOrNull()
    /** Foto, video, suara, dan berkas yang dikirim Muse di giliran ini. */
    val files: List<app.musedesk.data.MediaItem> get() = media.tailMap(after(), false).values.flatten()
    val answered: Boolean get() = text != null || files.isNotEmpty()

    fun accept(line: JsonObject) {
        val payload = line["payload"] as? JsonObject ?: return
        val from = payload["session_id"].str()
        if (line["type"].str() == "res") { session = from; return }
        // Langganan obrolan utama tidak boleh ikut menghitung obrolan lain.
        if (from != null && session != null && from != session) return
        if (payload["stream_lane"].str() == "subagent") return
        val seq = payload["message_seq"].lng()
        when (line["event"].str()) {
            "message.user" -> if (userId == null || payload["message_id"].str() == userId) mine = payload["seq"].lng()
            "delta.message_start" -> if (seq !in whole) writing += seq
            "delta.text_append" -> if (seq !in whole) {
                writing += seq
                parts.getOrPut(seq) { StringBuilder() }.append(payload["text"].str().orEmpty())
            }
            "delta.message_done" -> {
                writing -= seq
                full(payload)?.let { parts[seq] = StringBuilder(it); whole += seq }
            }
            "delta.presentation" -> MediaEvents.read(payload).takeIf { it.isNotEmpty() }?.let {
                media[(payload["chat_event_seq"] ?: payload["seq"]).lng()] = it
            }
            "agent.status" -> idle = payload["activity_code"].str() in QUIET
            "task.status" -> when (payload["status"].str()) {
                "running" -> { idle = false; if (mine != null) started = true }
                // Tugas sebelumnya bisa baru dilaporkan selesai sesudah pesan ini dikirim. Yang tidak
                // pasti milik pesan ini cukup dianggap diam; pemanggil menunggu sebentar lagi.
                in ENDED -> {
                    idle = true
                    if (writing.isEmpty() && mine != null && (answered || started)) done = true
                }
            }
        }
    }

    private fun full(payload: JsonObject): String? =
        ((payload["transcript"] as? JsonObject)?.get("messages") as? JsonArray)?.filterIsInstance<JsonObject>()
            ?.flatMap { (it["content"] as? JsonArray).orEmpty() }?.filterIsInstance<JsonObject>()
            ?.filter { it["type"].str() == "text" }?.mapNotNull { it["text"].str() }
            ?.joinToString("\n")?.takeIf { it.isNotBlank() }

    private companion object {
        val ENDED = setOf("completed", "failed", "cancelled", "canceled", "error")
        val QUIET = setOf("online", "idle")
    }
}

private fun JsonElement?.str() = (this as? JsonPrimitive)?.contentOrNull
private fun JsonElement?.lng() = (this as? JsonPrimitive)?.longOrNull ?: 0L

/**
 * Pembaca jawaban `api/session/list` (RE §3): {sessions, next_cursor}. Jalur BACA paling aman
 * menurut RE. Murni, tanpa jaringan.
 */
object SessionList {
    data class Session(
        val id: String,
        val title: String,
        val updatedAt: Long,
        val snippet: String,
        val isPrimary: Boolean,
        val isThread: Boolean,
        val unread: Int,
        val archived: Boolean,
        val pinned: Boolean,
    )

    data class Page(val sessions: List<Session>, val nextCursor: String?)

    private fun JsonElement?.str() = (this as? JsonPrimitive)?.contentOrNull
    private fun JsonElement?.flag() = (this as? JsonPrimitive)?.booleanOrNull == true
    private fun JsonElement?.lng() = (this as? JsonPrimitive)?.longOrNull
        ?: (this as? JsonPrimitive)?.contentOrNull?.toLongOrNull() ?: 0L
    private fun JsonElement?.int() = ((this as? JsonPrimitive)?.contentOrNull?.toIntOrNull()) ?: 0

    /** null bila bukan bentuk {sessions:[…]} (bisa dibungkus result). */
    fun parse(reply: JsonElement): Page? {
        val root = (reply as? JsonObject) ?: return null
        val obj = (root["result"] as? JsonObject) ?: root
        val rows = (obj["sessions"] as? JsonArray) ?: return null
        val sessions = rows.filterIsInstance<JsonObject>().mapNotNull { row ->
            val id = (row["session_id"].str() ?: row["id"].str())?.takeIf { it.isNotBlank() }
                ?: return@mapNotNull null
            Session(
                id = id,
                title = (row["title"].str() ?: row["name"].str() ?: row["snippet"].str()).orEmpty().trim(),
                updatedAt = if (row["updated_at_ms"] != null) row["updated_at_ms"].lng() else row["created_at_ms"].lng(),
                snippet = row["snippet"].str().orEmpty(),
                isPrimary = row["is_primary"].flag(),
                isThread = row["is_thread"].flag(),
                unread = (row["unread_count"] ?: row["unread"]).int(),
                archived = row["archived"].flag(),
                pinned = row["pinned"].flag() || row["is_pinned"].flag(),
            )
        }
        val cursor = (obj["next_cursor"] ?: JsonNull).str()
        return Page(sessions, cursor?.takeIf { it.isNotBlank() })
    }
}
