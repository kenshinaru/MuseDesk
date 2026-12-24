package app.musedesk.web

import app.musedesk.data.ChatGroup
import app.musedesk.data.GroupMessage

/**
 * Isi pesan yang dikirim ke side chat khusus grup di tiap akun. Penjelasannya cukup sekali, di
 * pesan pertama side chat itu; sesudahnya murni transkrip grup, tanpa instruksi berulang.
 * Murni, tanpa jaringan.
 */
object GroupTalk {
    private const val KEEP = 20
    private const val LINE_MAX = 1_500

    fun title(group: ChatGroup, indonesian: Boolean): String =
        (if (indonesian) "Grup: " else "Group: ") + name(group, indonesian).take(60)

    /** [me] sudah pernah diajak bicara di side chat grup ini? */
    fun introduced(group: ChatGroup, me: String): Boolean = group.seats[me]?.seen?.isNotBlank() == true

    /** Pesan untuk anggota [me] tentang [message]: yang belum ia baca, lalu pesan barunya. */
    fun compose(group: ChatGroup, message: GroupMessage, me: String, names: Map<String, String>, indonesian: Boolean): String {
        val transcript = (unread(group, message, me).map { line(it, names, indonesian) } + line(message, names, indonesian)).joinToString("\n")
        return if (introduced(group, me)) transcript else intro(group, me, names, indonesian) + "\n\n" + transcript
    }

    private fun name(group: ChatGroup, indonesian: Boolean) = group.name.ifBlank { if (indonesian) "Grup" else "Group" }

    private fun intro(group: ChatGroup, me: String, names: Map<String, String>, indonesian: Boolean): String {
        val mine = names[me].orEmpty().ifBlank { "Muse" }
        val others = group.memberIds.filter { it != me }.mapNotNull { names[it]?.ifBlank { null } }
        return if (indonesian) {
            "Obrolan ini khusus untuk grup \"${name(group, true)}\". Isinya aku" +
                (if (others.isEmpty()) "" else ", " + others.joinToString(", ")) + ", dan kamu sebagai \"$mine\". " +
                "Yang masuk ke sini transkrip grupnya, formatnya \"Nama: pesan\"; \"User\" itu aku. " +
                "Tiap ada pesan baru, langsung balas sebagai dirimu: singkat, nyambung, tanpa menulis namamu di depan."
        } else {
            "This chat is only for the group \"${name(group, false)}\". In it: me" +
                (if (others.isEmpty()) "" else ", " + others.joinToString(", ")) + ", and you as \"$mine\". " +
                "What arrives here is the group's transcript, as \"Name: message\"; \"User\" is me. " +
                "When something new comes in, just reply as yourself: short, on topic, without your name in front."
        }
    }

    /** Yang muncul di grup sejak pesan terakhir yang sampai ke [me], tanpa ucapannya sendiri. */
    private fun unread(group: ChatGroup, message: GroupMessage, me: String): List<GroupMessage> {
        val seat = group.seats[me] ?: return emptyList()
        if (seat.seen.isBlank()) return emptyList()
        val all = group.messages
        val from = all.indexOfFirst { it.id == seat.seen }
        val now = all.indexOfFirst { it.id == message.id }.let { if (it < 0) all.size else it }
        return all.filterIndexed { index, row ->
            index > from && row.id != message.id && !row.failed && row.senderId != me && row.senderId != "system" &&
                // Pesan user berikutnya yang masih antre punya gilirannya sendiri.
                !(row.fromUser && index > now)
        }.takeLast(KEEP)
    }

    private fun line(message: GroupMessage, names: Map<String, String>, indonesian: Boolean): String {
        val who = if (message.fromUser) "User" else names[message.senderId]?.ifBlank { null } ?: message.senderName
        val text = message.text.trim().let { if (it.length > LINE_MAX) it.take(LINE_MAX - 1) + "…" else it }
        // Lampiran user ikut sungguhan; lampiran anggota lain hanya disebut, tidak diteruskan.
        val sent = if (message.fromUser || message.files.isEmpty()) "" else
            (if (indonesian) "[mengirim " else "[sent ") + message.files.joinToString(", ") { it.name } + "]"
        val said = listOf(text, sent).filter { it.isNotBlank() }.joinToString(" ")
        return "$who: " + said.ifBlank { if (indonesian) "(lampiran)" else "(attachment)" }
    }

    /** Muse kadang tetap menulis namanya di depan; di ruang grup namanya sudah tampil sendiri. */
    fun withoutOwnName(text: String, me: String): String =
        if (me.isBlank()) text.trim()
        else text.trim().replace(Regex("^\\*{0,2}" + Regex.escape(me) + "\\*{0,2}\\s*:\\*{0,2}\\s*", RegexOption.IGNORE_CASE), "")
}
