package app.musedesk.web

import app.musedesk.data.estimateTokens

/** Mengubah probe berkala satu akun menjadi kejadian "sedang membalas" / "selesai". */
class ReplyTracker {
    enum class Event { NONE, GENERATING, FINISHED }

    private var url: String? = null
    private var hash = ""
    private var count = 0
    private var generating = false
    private var lastFinishedHash = ""

    /** Hanya true sekali per balasan, supaya notifikasi & statistik tidak dobel. */
    var isNewReply = false
        private set

    fun observe(probe: Automation.ActivityProbe): Event {
        isNewReply = false
        val event = when {
            url != probe.url -> {
                url = probe.url
                generating = false
                Event.NONE
            }
            // Riwayat chat baru selesai dirender setelah halaman dibuka, bukan balasan baru.
            !generating && !probe.hasStopButton && hash.isBlank() -> Event.NONE
            probe.hasStopButton || (probe.lastReplyHash.isNotBlank() &&
                probe.lastReplyHash != hash && probe.assistantCount >= count) -> {
                generating = true
                Event.GENERATING
            }
            generating -> {
                generating = false
                if (probe.lastReplyHash.isNotBlank() && probe.lastReplyHash != lastFinishedHash) {
                    lastFinishedHash = probe.lastReplyHash
                    isNewReply = true
                }
                Event.FINISHED
            }
            else -> Event.NONE
        }
        hash = probe.lastReplyHash
        count = probe.assistantCount
        return event
    }
}

/** Hitung turn & estimasi token dari percakapan yang tampil saat balasan selesai. */
class TurnCounter {
    data class Turn(val turns: Int, val inputTokens: Int, val outputTokens: Int)

    private var lastUser = ""
    private var lastReply = ""

    fun count(messages: List<ChatMessage>): Turn? {
        val userIndex = messages.indexOfLast { it.role == "user" }
        val reply = messages.drop(userIndex + 1).joinToString("\n") { it.text }.trim()
        if (reply.isBlank()) return null
        val user = messages.getOrNull(userIndex)?.text?.trim().orEmpty()
        // Balasan yang sempat jeda lalu lanjut: tambah selisihnya saja, bukan turn baru.
        val continued = lastReply.isNotBlank() && user == lastUser &&
            reply.startsWith(lastReply.take(CONTINUATION_PREFIX))
        val previous = if (continued) estimateTokens(lastReply) else 0
        lastUser = user
        lastReply = reply
        return Turn(
            turns = if (continued) 0 else 1,
            inputTokens = if (continued) 0 else estimateTokens(user),
            outputTokens = (estimateTokens(reply) - previous).coerceAtLeast(0)
        )
    }

    private companion object { const val CONTINUATION_PREFIX = 60 }
}
