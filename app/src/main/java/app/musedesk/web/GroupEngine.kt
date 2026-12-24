package app.musedesk.web

import app.musedesk.data.Account
import app.musedesk.data.MediaItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay

/** Fase satu anggota grup dalam satu putaran; tampil apa adanya di ruang grup. */
enum class GroupPhase { CONNECTING, SENDING, WAITING, RETRYING, DONE, FAILED }

/**
 * Orkestrator group chat. Semua anggota disambungkan dan dikirimi bersamaan, jadi akun yang lambat
 * tidak menahan yang lain. Loop dicegah secara struktural: tiap pesan user memicu **tepat satu
 * putaran**, satu balasan per akun. Balasan anggota lain diteruskan di putaran BERIKUTNYA, lihat [GroupTalk].
 *
 * Murni dari I/O luar ([talk]) supaya bisa diuji tanpa WebView dan server.
 */
class GroupEngine(
    private val retryMs: Long = 1_500L,
    private val indonesian: Boolean = true,
    /** Bicara dengan satu akun: apakah ini kesempatan terakhir, dan pelapor fase. */
    private val talk: suspend (Account, Boolean, (GroupPhase) -> Unit) -> Answer
) {
    /** [resend] = pesannya PASTI belum sampai, jadi aman dikirim sekali lagi. */
    data class Answer(
        val text: String?, val error: String = "", val resend: Boolean = false, val files: List<MediaItem> = emptyList()
    ) { val empty: Boolean get() = text.isNullOrBlank() && files.isEmpty() }

    /** Balasan satu anggota pada satu putaran. */
    data class Reply(
        val accountId: String, val name: String, val text: String?, val error: String?, val files: List<MediaItem> = emptyList()
    )

    /** [onReply] dipanggil begitu tiap akun menjawab. */
    suspend fun round(
        members: List<Account>,
        onPhase: (String, GroupPhase) -> Unit = { _, _ -> },
        onReply: (Reply) -> Unit = {}
    ): List<Reply> = coroutineScope {
        members.map { member ->
            async {
                val name = member.name.ifBlank { member.host }
                onPhase(member.id, GroupPhase.CONNECTING)
                var answer = attempt(member, false, onPhase)
                if (answer.empty && answer.resend) {
                    onPhase(member.id, GroupPhase.RETRYING)
                    delay(retryMs)
                    answer = attempt(member, true, onPhase)
                }
                val text = answer.text?.let { GroupTalk.withoutOwnName(it, name) }?.ifBlank { null }
                onPhase(member.id, if (answer.empty) GroupPhase.FAILED else GroupPhase.DONE)
                Reply(member.id, name, text, if (answer.empty) answer.error.ifBlank { fail() } else null, answer.files).also(onReply)
            }
        }.awaitAll()
    }

    /** Satu akun yang error tidak boleh membatalkan balasan akun lain. */
    private suspend fun attempt(
        member: Account, last: Boolean, onPhase: (String, GroupPhase) -> Unit
    ): Answer = try {
        talk(member, last) { onPhase(member.id, it) }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Answer(null, fail())
    }

    private fun fail() = if (indonesian) "gagal mengirim" else "failed to send"
}
