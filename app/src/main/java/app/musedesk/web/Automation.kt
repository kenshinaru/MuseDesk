package app.musedesk.web

import app.musedesk.chat.ChatPage
import app.musedesk.chat.ChatThread
import app.musedesk.data.Account
import app.musedesk.data.DeskJson
import app.musedesk.data.SenderLabel
import app.musedesk.dom.DomScripts
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.json.JSONArray
import org.json.JSONObject

data class SendResult(val accountId: String, val ok: Boolean, val error: String = "")
data class ChatMessage(
    val role: String, val text: String,
    /** Jumlah gambar/video di gelembung ini, termasuk yang isinya tidak diketahui. */
    val media: Int = 0,
    /** Lampiran yang bisa ditampilkan dan diunduh sendiri; hanya dari server. */
    val files: List<app.musedesk.data.MediaItem> = emptyList()
)

private fun decodeJsString(raw: String?): String? {
    if (raw.isNullOrBlank() || raw == "null") return null
    return runCatching { JSONArray("[$raw]").getString(0) }.getOrNull() ?: raw
}

private fun decodeJsBool(raw: String?): Boolean = raw?.trim() == "true"

class Automation(private val engine: WebEngine) {

    /** Pastikan akun hidup; bila baru dibangunkan, tunggu halamannya selesai dimuat. */
    private suspend fun open(account: Account, maxActive: Int, keepIds: Set<String>, loadMs: Long = 15_000) {
        engine.obtain(account, maxActive, keepIds + account.id)
        withTimeoutOrNull(loadMs) {
            engine.runtime.first { it[account.id]?.loading != true }
        }
    }

    suspend fun waitComposer(accountId: String, timeoutMs: Long = 12_000): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (decodeJsBool(engine.eval(accountId, DomScripts.hasComposer))) return true
            delay(250)
        }
        return false
    }

    /**
     * Tulis teks ke composer akun dan (opsional) kirim.
     * Verifikasi: teks harus masuk, dan setelah kirim composer harus kosong.
     */
    suspend fun sendToAccount(
        account: Account,
        text: String,
        autoSend: Boolean,
        maxActive: Int,
        keepIds: Set<String>,
        /** Akun yang baru dibangunkan butuh waktu lebih lama sampai kolom chat-nya muncul. */
        patient: Boolean = false
    ): SendResult {
        open(account, maxActive, keepIds, if (patient) 30_000 else 15_000)
        if (!waitComposer(account.id, if (patient) 30_000 else 12_000)) return SendResult(
            account.id, false,
            // Kolom chat yang tak muncul belum tentu soal login; cookie sesinya yang tahu.
            if (engine.hasMuseSession(account.id)) "halaman Muse belum selesai disiapkan" else "belum login di akun ini"
        )
        val inserted = decodeJsBool(engine.eval(account.id, DomScripts.setComposer(text)))
        if (!inserted) return SendResult(account.id, false, "teks gagal masuk composer")
        if (!autoSend) return SendResult(account.id, true)
        delay(180)
        var sent = decodeJsBool(engine.eval(account.id, DomScripts.clickSend))
        delay(350)
        if (decodeJsBool(engine.eval(account.id, DomScripts.composerNonEmpty))) {
            // Klik belum mengosongkan composer: coba Enter.
            decodeJsBool(engine.eval(account.id, DomScripts.dispatchEnter))
            delay(350)
            sent = !decodeJsBool(engine.eval(account.id, DomScripts.composerNonEmpty))
        } else {
            sent = true
        }
        engine.markGenerating(account.id, true)
        return if (sent) SendResult(account.id, true)
        else SendResult(account.id, false, "teks masuk tapi belum terkirim, cek tab Chat")
    }

    suspend fun broadcast(
        accounts: List<Account>,
        text: String,
        autoSend: Boolean,
        maxActive: Int,
        onProgress: (SendResult) -> Unit = {}
    ): List<SendResult> {
        val results = mutableListOf<SendResult>()
        for (account in accounts) {
            val result = sendToAccount(
                account, text, autoSend, maxActive,
                // Jangan tahan semua target sekaligus: cukup yang masih membalas.
                accounts.map { it.id }
                    .filterTo(mutableSetOf()) { engine.runtime.value[it]?.generating == true }
            )
            results += result
            onProgress(result)
            delay(150)
        }
        return results
    }

    /** Percakapan yang sedang tampil, tanpa membangunkan akun yang tidur. */
    suspend fun visibleConversation(
        accountId: String, maxMessages: Int, name: String = ""
    ): List<ChatMessage> {
        val raw = decodeJsString(
            engine.eval(accountId, DomScripts.extractConversation(maxMessages))
        )
        return runCatching {
            val array = JSONArray(raw ?: "[]")
            (0 until array.length()).map {
                val obj = array.getJSONObject(it)
                ChatMessage(
                    obj.optString("role", "assistant"), SenderLabel.strip(obj.optString("text"), name)
                )
            }.filter { it.text.isNotBlank() }
        }.getOrDefault(emptyList())
    }

    suspend fun extractConversation(
        account: Account,
        maxMessages: Int = 6,
        maxChars: Int = 2400,
        maxActive: Int,
        keepIds: Set<String>
    ): List<ChatMessage> {
        open(account, maxActive, keepIds)
        var messages = visibleConversation(account.id, maxMessages, account.name)
        if (messages.isEmpty()) {
            val last = extractLastReply(account, 1500, maxActive, keepIds)
            if (!last.isNullOrBlank()) messages = listOf(ChatMessage("assistant", last))
        }
        // Pilih dari yang terbaru selama total muat maxChars.
        val picked = mutableListOf<ChatMessage>()
        var total = 0
        for (message in messages.asReversed()) {
            val cost = message.text.length + 14
            if (picked.isNotEmpty() && total + cost > maxChars) break
            val trimmed = if (message.text.length > maxChars)
                message.copy(text = message.text.take(maxChars - 1) + "…") else message
            picked += trimmed
            total += cost
        }
        return picked.asReversed()
    }

    fun formatConversation(messages: List<ChatMessage>): String =
        messages.joinToString("\n\n") {
            (if (it.role == "user") "User: " else "Assistant: ") + it.text
        }

    suspend fun extractLastReply(
        account: Account,
        maxLength: Int = 1500,
        maxActive: Int,
        keepIds: Set<String>
    ): String? {
        open(account, maxActive, keepIds)
        return decodeJsString(engine.eval(account.id, DomScripts.extractLastReply(maxLength)))
            ?.trim()?.ifBlank { null }
    }

    data class ActivityProbe(
        val hasStopButton: Boolean,
        val assistantCount: Int,
        val lastReplyHash: String,
        val lastReplyPreview: String,
        val url: String
    )

    suspend fun probeActivity(accountId: String): ActivityProbe? {
        val raw = decodeJsString(engine.eval(accountId, DomScripts.activityProbe)) ?: return null
        return runCatching {
            val obj = JSONObject(raw)
            ActivityProbe(
                hasStopButton = obj.optBoolean("hasStopButton"),
                assistantCount = obj.optInt("assistantCount"),
                lastReplyHash = obj.optString("lastReplyHash"),
                lastReplyPreview = obj.optString("lastReplyPreview"),
                url = obj.optString("url")
            )
        }.getOrNull()
    }

    /** [page] null berarti isinya sama dengan bacaan bertanda [mark] sebelumnya. */
    class ChatProbe(val mark: String, val page: ChatPage?)

    /** Baca chat di halaman untuk layar native; null bila halamannya tidak menjawab. */
    suspend fun probeChat(accountId: String, known: String, name: String = ""): ChatProbe? {
        val raw = engine.eval(accountId, DomScripts.chatProbe(known))
        return withContext(Dispatchers.Default) { parseChat(decodeJsString(raw), known, name) }
    }

    /**
     * Pendapat halaman akun itu sendiri tentang sesinya: kode HTTP dari server, atau null bila
     * akun tidur, halamannya bukan muse.ai, atau jawabannya tidak bisa dipegang.
     */
    suspend fun pageSession(accountId: String): Int? {
        if (!engine.isAlive(accountId)) return null
        withTimeoutOrNull(10_000) { engine.runtime.first { it[accountId]?.loading != true } }
        if (!decodeJsBool(engine.eval(accountId, DomScripts.sessionProbe))) return null
        repeat(40) {
            delay(200)
            val status = decodeJsString(engine.eval(accountId, DomScripts.sessionProbeResult))?.toIntOrNull()
            if (status != null) return when {
                status == 0 -> null
                // Kolom chat masih ada: penolakan 403 bisa soal lain, bukan bukti logout.
                status == 403 && decodeJsBool(engine.eval(accountId, DomScripts.hasComposer)) -> null
                else -> status
            }
        }
        return null
    }

    /** Bangunkan halaman akun, tunggu siap, lalu minta kode referralnya dari sana. null = halamannya tidak bisa ditanya. */
    suspend fun pageReferral(account: Account, maxActive: Int, keepIds: Set<String>): Pair<Int, String>? {
        open(account, maxActive, keepIds, 30_000)
        if (!decodeJsBool(engine.eval(account.id, DomScripts.invitePage))) return null
        repeat(50) {
            delay(200)
            val answer = decodeJsString(engine.eval(account.id, DomScripts.invitePageResult)).orEmpty()
            if (':' in answer) return (answer.substringBefore(':').toIntOrNull() ?: 0) to answer.substringAfter(':').trim().uppercase()
        }
        return null
    }

    suspend fun openThread(accountId: String, path: String) {
        engine.eval(accountId, DomScripts.openThread(path))
    }

    suspend fun openThreadList(accountId: String): Boolean =
        decodeJsBool(engine.eval(accountId, DomScripts.openThreadList))

    /** Tombol obrolan baru sering baru ada setelah laci daftar obrolan terbuka. */
    suspend fun newThread(accountId: String): Boolean {
        if (decodeJsBool(engine.eval(accountId, DomScripts.newThread))) return true
        if (!openThreadList(accountId)) return false
        delay(700)
        return decodeJsBool(engine.eval(accountId, DomScripts.newThread))
    }

    data class ProfileResult(
        val name: app.musedesk.data.NameReading,
        val avatar: String,
        val tasks: List<app.musedesk.data.ScheduledTask>
    )

    /** Ambil nama/avatar/scheduled tasks dari halaman akun (profileSync muse-desk). */
    suspend fun syncProfile(
        account: Account,
        maxActive: Int,
        keepIds: Set<String>
    ): ProfileResult? {
        open(account, maxActive, keepIds)
        val raw = decodeJsString(engine.eval(account.id, DomScripts.profileProbe)) ?: return null
        return runCatching {
            val obj = JSONObject(raw)
            val tasksArray = obj.optJSONArray("tasks")
            val tasks = mutableListOf<app.musedesk.data.ScheduledTask>()
            if (tasksArray != null) {
                for (i in 0 until tasksArray.length()) {
                    val item = tasksArray.optJSONObject(i) ?: continue
                    val title = item.optString("title").trim()
                    if (title.isBlank()) continue
                    tasks += app.musedesk.data.ScheduledTask(
                        title = title,
                        timeText = item.optString("timeText").trim(),
                        frequency = item.optString("frequency").trim()
                    )
                }
            }
            ProfileResult(
                name = app.musedesk.data.NameReading(obj.optString("name").trim(), obj.optBoolean("trusted")),
                avatar = obj.optString("avatarDataUrl").ifBlank { obj.optString("avatarUrl") }.trim(),
                tasks = tasks
            )
        }.getOrNull()
    }

    /** Kirim prompt audit Skills/MCP; balasan diimpor terpisah setelah Muse selesai. */
    suspend fun auditExtensions(
        account: Account,
        indonesian: Boolean,
        maxActive: Int,
        keepIds: Set<String>
    ): SendResult = sendToAccount(
        account, ExtensionPrompts.auditPrompt(indonesian),
        autoSend = true, maxActive = maxActive, keepIds = keepIds
    )

    /** Parse balasan audit terakhir jadi daftar ekstensi. */
    suspend fun importExtensionsFromReply(
        account: Account,
        maxActive: Int,
        keepIds: Set<String>
    ): List<app.musedesk.data.SharedExtension> {
        val reply = extractLastReply(account, 12000, maxActive, keepIds) ?: return emptyList()
        return ExtensionPrompts.parseAuditReply(reply, account.id)
    }
}

/** Hasil `DomScripts.chatProbe`: kosong = tidak berubah, selain itu "tanda\nJSON". */
internal fun parseChat(raw: String?, known: String, name: String = ""): Automation.ChatProbe? {
    if (raw == null) return null
    if (raw.isEmpty()) return Automation.ChatProbe(known, null)
    return runCatching {
        val obj = DeskJson.json.parseToJsonElement(raw.substringAfter('\n')).jsonObject
        fun rows(key: String) = obj.getValue(key).jsonArray.map { it.jsonObject }
        fun JsonObject.text(key: String) = get(key)?.jsonPrimitive?.content.orEmpty()
        Automation.ChatProbe(
            raw.substringBefore('\n'),
            ChatPage(
                composer = obj.text("composer") == "true", stop = obj.text("stop") == "true",
                path = obj.text("path"),
                threads = rows("threads").map { ChatThread(it.text("path"), it.text("title")) },
                messages = rows("messages").map {
                    ChatMessage(it.text("role"), SenderLabel.strip(it.text("text"), name), it.text("media").toIntOrNull() ?: 0)
                }
            )
        )
    }.getOrNull()
}
