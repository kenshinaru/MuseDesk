package app.musedesk.chat

import app.musedesk.approver.GatewayTrace
import app.musedesk.approver.MuseGateway
import app.musedesk.approver.NoiseTransport
import app.musedesk.approver.RpcRejected
import app.musedesk.approver.SessionCookie
import app.musedesk.approver.SessionRejected
import app.musedesk.approver.VmRejected
import app.musedesk.data.DeskJson
import app.musedesk.data.SenderLabel
import app.musedesk.web.ChatMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

/** Hasil satu rute untuk layar "Info jalur chat". Tidak pernah memuat isi pesan atau token. */
data class RouteReport(val route: String, val ok: Boolean, val detail: String)

/**
 * Satu pesan dari riwayat server. [role] null berarti pengirimnya tidak bisa dipastikan dari
 * kolomnya; [kind] adalah jenis event-nya, dipakai [resolve] untuk belajar dari halaman.
 */
data class ServerMessage(
    val role: String?, val text: String, val media: Int = 0, val kind: String = "",
    /** Server menyebut pengirimnya secara eksplisit, bukan disimpulkan dari nama event. */
    val sure: Boolean = false,
    val files: List<app.musedesk.data.MediaItem> = emptyList()
)

data class ServerSnapshot(
    val messages: List<ServerMessage> = emptyList(),
    /** Server masih menyimpan pesan yang lebih lama dari yang dikirimkannya. */
    val hasMore: Boolean = false,
    val routes: List<RouteReport> = emptyList(),
    /** Daftar sesi asli dari `api/session/list` (RE). Kosong bila rute itu belum/ tidak jalan. */
    val sessions: List<SessionList.Session> = emptyList(),
    /** Obrolan pemilik [messages]; null = obrolan utama. */
    val session: String? = null,
    /** Kapan [messages] terbaca dari server; 0 = belum pernah. */
    val at: Long = 0
)

/** Meminjam sambungan approver yang sudah hidup; null bila sedang tidak ada. */
internal typealias SharedLine = suspend (suspend (MuseGateway.Connection) -> JsonElement) -> JsonElement?

/**
 * Baca chat lewat gateway Noise tanpa WebView: GET /chat/history dan GET /api/session/list di
 * service daemon. Keduanya terbukti di server asli; parameternya di query, bukan di badan.
 * Mengirim dan mengikuti balasan ada di [MuseLane].
 *
 * Sambungan approver yang sudah hidup didahulukan: jalurnya sama, sudah terbukti tembus, dan
 * gateway tidak perlu melayani dua sambungan untuk satu akun. Bila tidak ada, buka sendiri.
 * Gangguan sesaat dicoba ulang dengan token baru; penolakan yang tidak akan berubah (belum
 * login, 404) langsung dilaporkan.
 */
internal class ServerChat(
    private val gateway: MuseGateway,
    private val pausesMs: List<Long> = listOf(1_000, 3_000, 8_000)
) {
    /** Pinjaman yang gagal memutus sambungan approver, jadi tidak langsung diulang. */
    @Volatile private var sharedFailedAt = 0L

    suspend fun load(
        cookie: SessionCookie, shared: SharedLine? = null, session: String? = null,
        progress: (ServerSnapshot) -> Unit = {}
    ): ServerSnapshot {
        val path = HISTORY + sessionQuery("?", session)
        var own = RouteReport("gateway", false, "belum dicoba")
        var borrowed: RouteReport? = null
        fun report() = ServerSnapshot(routes = listOfNotNull(borrowed, own))
        for (attempt in 0..pausesMs.size) {
            if (attempt > 0) delay(pausesMs[attempt - 1])
            if (shared != null && System.currentTimeMillis() - sharedFailedAt > SHARED_REST_MS) try {
                shared { it.call("GET", path, null, NoiseTransport.DAEMON) }
                    ?.let { return snapshot(it, "lewat sambungan approver", session) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (final(e)) return failed(HISTORY, reason(e))
                sharedFailedAt = System.currentTimeMillis()
                borrowed = RouteReport("sambungan approver", false, reason(e))
            }
            val trace = GatewayTrace()
            val times = if (attempt == 0) "" else "percobaan ke-${attempt + 1}, "
            try {
                return gateway.connect(cookie, trace).use {
                    snapshot(it.call("GET", path, null, NoiseTransport.DAEMON), times + "sambungan sendiri", session)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                own = if (e is RpcRejected || trace.connected) RouteReport(HISTORY, false, times + reason(e))
                else RouteReport("gateway", false, times + trace.toString().ifBlank { reason(e) })
                if (final(e)) return report()
                progress(report())
            }
        }
        return report()
    }

    /** Mencoba lagi tidak akan mengubah jawabannya. */
    private fun final(e: Exception) = e is SessionRejected || e is VmRejected || e is RpcRejected && e.status < 500

    private fun snapshot(reply: JsonElement, via: String, session: String?): ServerSnapshot {
        val history = ChatEvents.parse(reply)
            ?: return failed(HISTORY, "format belum dikenal: " + ChatEvents.shape(reply))
        return ServerSnapshot(
            history.messages, history.hasMore,
            listOf(RouteReport(HISTORY, true, "$via\n" + history.summary)), session = session,
            at = System.currentTimeMillis()
        )
    }

    /**
     * Daftar obrolan asli lewat jalur RE `api/session/list` (service 0). Jalur BACA, aman dicoba.
     * TERPISAH dari [load] supaya pembacaan riwayat yang sudah terbukti minimal tidak terganggu.
     * Mendahulukan sambungan approver yang hidup; jatuh ke sambungan sendiri bila tidak ada.
     */
    suspend fun sessions(cookie: SessionCookie, shared: SharedLine? = null): Pair<RouteReport, List<SessionList.Session>> {
        val reply = try {
            shared?.invoke { it.call("GET", SESSIONS + ACTIVE, null, NoiseTransport.DAEMON) }
                ?: gateway.connect(cookie).use { it.call("GET", SESSIONS + ACTIVE, null, NoiseTransport.DAEMON) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return RouteReport(SESSIONS, false, reason(e)) to emptyList()
        }
        val page = SessionList.parse(reply)
            ?: return RouteReport(SESSIONS, false, "format belum dikenal: " + ChatEvents.shape(reply)) to emptyList()
        val note = "${page.sessions.size} sesi" + (if (page.nextCursor != null) ", masih ada lanjutannya" else "")
        return RouteReport(SESSIONS, true, note) to page.sessions
    }

    private fun reason(e: Exception) = when (e) {
        is RpcRejected -> "ditolak server (HTTP ${e.status})"
        is SessionRejected -> "sesi belum login"
        else -> MuseGateway.reason(e)
    }

    private fun failed(route: String, reason: String) =
        ServerSnapshot(routes = listOf(RouteReport(route, false, reason)))

    companion object {
        const val HISTORY = "/chat/history"
        /** Daftar obrolan asli (RE). Jalur BACA, paling aman dicoba. */
        const val SESSIONS = "/api/session/list"
        /** Obrolan aktif, satu halaman. */
        private const val ACTIVE = "?limit=50&view=active"
        private const val SHARED_REST_MS = 5 * 60_000L

        fun sessionQuery(lead: String, session: String?): String =
            if (session == null) "" else lead + "session_id=" + java.net.URLEncoder.encode(session, "UTF-8")
    }
}

/**
 * Pembaca jawaban GET /chat/history: {channel, chat_events[…], has_more, transcript_revision}.
 * Nama kolomnya dari server asli, tapi NILAI `event_name` dan isi `payload` belum pernah
 * terlihat. Karena itu pengirim ditentukan bertingkat, dan yang tetap meragukan dibiarkan
 * null, bukan ditebak.
 */
internal object ChatEvents {
    class History(val messages: List<ServerMessage>, val hasMore: Boolean, val summary: String)

    private class Event(
        val at: Long, val updated: Long, val id: String, val agent: Boolean, val nested: Boolean,
        val ready: Boolean, val message: ServerMessage
    )

    private val ROLE = listOf(
        "role", "author", "sender", "author_role", "sender_role", "author_type", "sender_type", "from", "source", "type"
    )
    private val FROM_USER = listOf("is_user", "from_user", "is_from_user")
    private val TEXT = listOf("text", "content", "body", "message", "parts")
    private val WRAP = listOf("message", "data", "event")
    private val MEDIA = listOf("attachments", "images", "media", "files")
    private val USER = setOf("user", "human")
    private val ASSISTANT = setOf("assistant", "agent", "model", "muse", "bot", "ai")
    /** Event yang bukan gelembung pesan. */
    private val NOT_CHAT = setOf(
        "tool", "tools", "reaction", "reactions", "typing", "presence", "thinking", "thought", "thoughts",
        "reasoning", "status", "progress", "heartbeat", "approval", "approvals", "system", "receipt", "deleted"
    )
    private val CAMEL = Regex("(?<=[a-z0-9])(?=[A-Z])")
    private val NOT_LETTER = Regex("[^a-z]+")
    /** "message_to_user" ditujukan ke user, bukan dari user. */
    private val TO_USER = Regex("(?:to|for|notify|ask)_(?:user|human)")

    private fun JsonElement?.string() = (this as? JsonPrimitive)?.contentOrNull
    private fun JsonElement?.flag() = (this as? JsonPrimitive)?.booleanOrNull
    private fun JsonElement?.long() = string()?.toDoubleOrNull()?.toLong() ?: 0L

    /** null bila jawabannya bukan bentuk chat_events. */
    fun parse(reply: JsonElement): History? {
        val root = reply as? JsonObject ?: return null
        val rows = (root["chat_events"] as? JsonArray ?: return null).filterIsInstance<JsonObject>()
        var events = rows.mapNotNull(::event)
        // Obrolan internal sub-agen, kecuali memang seluruh riwayat berbentuk begitu.
        if (events.any { !it.nested }) events = events.filterNot { it.nested }
        // Satu pesan bisa tercatat beberapa kali (dibuat, diperbarui): ambil teks terbarunya.
        events = events.withIndex().groupBy { (i, e) -> if (e.id.isBlank()) "#$i" else e.id + "|" + e.message.role }
            .values.map { same ->
                val last = same.maxByOrNull { it.value.updated }!!.value
                Event(same.minOf { it.value.at }, last.updated, last.id, last.agent, last.nested, last.ready, last.message)
            }
        // Kronologis. Yang tanpa waktu menempel di belakang pesan sebelumnya menurut urutan server.
        var clock = 0L
        events = events.map { event -> event to (if (event.at > 0) event.at.also { clock = it } else clock) }
            .sortedBy { it.second }.map { it.first }
        // Pesan terakhir yang teksnya belum selesai ditulis tampil langsung dari halaman.
        if (events.lastOrNull()?.ready == false) events = events.dropLast(1)
        val messages = byAgent(events)
        val hasMore = root["has_more"].flag() == true
        return History(messages, hasMore, summary(rows, messages, hasMore))
    }

    private fun event(row: JsonObject): Event? {
        val name = row["event_name"].string().orEmpty()
        val words = name.replace(CAMEL, "_").lowercase().replace(TO_USER, "").split(NOT_LETTER).toSet()
        val payload = payload(row["payload"])
        val inner = listOfNotNull(payload) + WRAP.mapNotNull { payload?.get(it) as? JsonObject }
        val type = inner.firstNotNullOfOrNull { it["type"].string() }.orEmpty().lowercase().split(NOT_LETTER)
        val outside = inner.any { it["role"].string()?.lowercase() in NOT_CHAT }
        if (outside || words.any { it in NOT_CHAT } || type.any { it in NOT_CHAT }) return null

        val said = inner.firstNotNullOfOrNull(::explicitRole)
        val user = words.any { it in USER }
        val muse = words.any { it in ASSISTANT }
        val role = said ?: if (user == muse) null else if (user) "user" else "assistant"
        val files = MediaEvents.read(payload)
        // Untuk kiriman Muse display_text hanya mengulang label berkasnya.
        val shown = files.isNotEmpty() && name == "delta.presentation"
        val text = if (shown) "" else MediaEvents.userText(payload) ?: row["display_text"].string()?.takeIf { it.isNotBlank() }
            ?: inner.firstNotNullOfOrNull { box ->
                TEXT.firstNotNullOfOrNull { key -> box[key]?.let(::text)?.takeIf { it.isNotBlank() } }
            }.orEmpty()
        val media = maxOf(files.size, inner.maxOfOrNull { box -> MEDIA.sumOf { (box[it] as? JsonArray)?.size ?: 0 } } ?: 0)
        if (text.isBlank() && media == 0) return null
        val agent = !row["agent_id"].string().isNullOrBlank()
        return Event(
            row["occurred_at_ms"].long(), row["display_text_updated_at_ms"].long(),
            // Semua lampiran satu balasan memakai message_id yang sama; id-nya sendiri ada di payload.
            row["message_id"].string().orEmpty() + if (shown) "/" + (payload?.get("id").string() ?: row["seq"].string()) else "", agent, !row["parent_agent_id"].string().isNullOrBlank(),
            row["display_text_ready"].flag() != false,
            ServerMessage(role, SenderLabel.strip(text).trim(), media, name + if (agent) "@agent" else "", said != null, files)
        )
    }

    /** Sebagian server menaruh payload sebagai JSON di dalam teks. */
    private fun payload(node: JsonElement?): JsonObject? = node as? JsonObject
        ?: node.string()?.takeIf { it.trimStart().startsWith("{") }
            ?.let { runCatching { DeskJson.json.parseToJsonElement(it) }.getOrNull() } as? JsonObject

    private fun explicitRole(box: JsonObject): String? =
        FROM_USER.firstNotNullOfOrNull { box[it].flag() }?.let { if (it) "user" else "assistant" }
            ?: ROLE.firstNotNullOfOrNull { key ->
                val value = box[key]
                val name = value.string() ?: (value as? JsonObject)?.let { it["role"] ?: it["type"] }.string()
                when (name?.lowercase()) { in USER -> "user"; in ASSISTANT -> "assistant"; else -> null }
            }

    /**
     * Petunjuk terakhir: agent_id kosong = user, terisi = Muse. Hanya berlaku bila kedua macam
     * memang ada dan tidak bertentangan dengan pesan yang pengirimnya sudah jelas.
     */
    private fun byAgent(events: List<Event>): List<ServerMessage> {
        val usable = events.any { it.agent } && events.any { !it.agent } &&
            events.all { it.message.role == null || (it.message.role == "assistant") == it.agent }
        return events.map {
            if (!usable || it.message.role != null) it.message
            else it.message.copy(role = if (it.agent) "assistant" else "user")
        }
    }

    private fun text(node: JsonElement, depth: Int = 0): String = when {
        depth > 4 -> ""
        node is JsonPrimitive -> if (node.isString) node.content else ""
        node is JsonArray -> node.map { text(it, depth + 1) }.filter { it.isNotBlank() }.joinToString("\n")
        node is JsonObject -> {
            // Bagian selain teks (panggilan alat, pikiran, gambar) tidak ditampilkan sebagai pesan.
            val type = node["type"].string()
            if (type != null && "text" !in type.lowercase()) ""
            else TEXT.firstNotNullOfOrNull { key -> node[key]?.let { text(it, depth + 1) }?.takeIf { it.isNotBlank() } }.orEmpty()
        }
        else -> ""
    }

    private val EVENT_NAME = Regex("[A-Za-z][A-Za-z_.:/-]{0,39}")

    /** Cukup untuk menyesuaikan pembaca dari screenshot: nama event dan kolom, tanpa nilainya. */
    private fun summary(rows: List<JsonObject>, messages: List<ServerMessage>, hasMore: Boolean): String {
        val unclear = messages.count { it.role == null }
        val names = rows.groupingBy { row ->
            row["event_name"].string()?.takeIf(EVENT_NAME::matches) ?: "?"
        }.eachCount().entries.sortedByDescending { it.value }.take(8)
        val payload = rows.firstNotNullOfOrNull { payload(it["payload"]) }
        return listOfNotNull(
            "${messages.size} pesan",
            if (unclear > 0) "$unclear pengirimnya belum jelas" else null,
            if (hasMore) "masih ada yang lebih lama" else null
        ).joinToString(", ") +
            (if (names.isEmpty()) "" else "\nevent: " + names.joinToString { "${it.key} ×${it.value}" }) +
            (if (payload == null) "" else "\npayload: " + shape(payload, 1))
    }

    private val PLAIN_KEY = Regex("[A-Za-z_]{1,32}")

    /** Hanya nama kolom, tanpa nilai: cukup untuk menyesuaikan parser, aman di-screenshot. */
    fun shape(node: JsonElement, depth: Int = 0): String = when (node) {
        is JsonObject -> node.entries.filter { PLAIN_KEY.matches(it.key) }.take(12).joinToString(",", "{", "}") {
            it.key + if (depth < 2 && it.value !is JsonPrimitive) shape(it.value, depth + 1) else ""
        }
        is JsonArray -> "[" + (node.firstOrNull()?.let { if (depth < 3) shape(it, depth + 1) else "…" } ?: "") + "]"
        is JsonPrimitive -> if (node.isString) "teks" else "nilai"
    }
}

/**
 * Pastikan pengirim tiap pesan server. Halaman tahu pasti siapa yang menulis apa, jadi pesan
 * yang tampil di dua tempat mengajari arti jenis event-nya; itu dipakai untuk semua pesan
 * sejenis. Yang tetap tidak jelas tidak ditampilkan daripada salah sisi, dan bila itu sebagian
 * besar isinya, riwayatnya tidak dipakai sama sekali supaya percakapannya tidak bolong-bolong.
 */
internal fun resolve(server: List<ServerMessage>, page: List<ChatMessage>): List<ChatMessage> {
    val shown = page.groupBy { textKey(it.text) }.filterKeys { it.isNotEmpty() }
        .mapValues { (_, same) -> same.map { it.role }.distinct().singleOrNull() }
    val learned = server.filter { !it.sure }.groupBy { it.kind }.mapValues { (_, same) ->
        same.mapNotNull { shown[textKey(it.text)] }.distinct().singleOrNull()
    }
    val clear = server.mapNotNull { message ->
        val role = if (message.sure) message.role else learned[message.kind] ?: message.role
        role?.let { ChatMessage(it, message.text, message.media, message.files) }
    }
    return if (clear.size * 4 >= server.size * 3) clear else emptyList()
}
