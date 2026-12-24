package app.musedesk.chat

import app.musedesk.web.ChatMessage

/** Kunci pembanding yang tahan beda format: halaman tampil polos, server mengirim markdown. */
internal fun textKey(text: String): String =
    text.filter { it.isLetterOrDigit() }.lowercase().take(60).ifEmpty { text.filterNot { it.isWhitespace() }.take(60) }

internal fun ChatMessage.key(): String = role + ":" + textKey(text)

/** Satu baris di layar chat. [local] = pesan user yang belum terbaca di halaman. */
data class ChatLine(val message: ChatMessage, val local: Boolean = false)

/**
 * Berapa pesan di ujung [after] yang baru muncul sejak [before]. Membandingkan urutannya, bukan
 * sekadar teksnya, karena "oi" yang sama bisa dikirim berkali-kali. Halaman boleh memuat pesan
 * lama di depan atau membuang yang lama; pesan terakhir juga boleh berubah karena masih ditulis.
 */
internal fun freshCount(before: List<ChatMessage>, after: List<ChatMessage>): Int {
    if (before.isEmpty()) return after.size
    val old = before.map { it.key() }
    val now = after.map { it.key() }
    for (edited in 0..minOf(2, old.size)) {
        val steady = old.dropLast(edited)
        if (steady.isEmpty()) return (now.size - edited).coerceAtLeast(0)
        // Utuh, mungkin didahului pesan lama yang baru dimuat.
        for (at in 0..now.size - steady.size) if (now.subList(at, at + steady.size) == steady)
            return (now.size - at - steady.size - edited).coerceAtLeast(0)
        // Bagian depannya sudah tidak ada di halaman.
        for (gone in 1 until steady.size) {
            val rest = steady.size - gone
            if (rest <= now.size && now.subList(0, rest) == steady.subList(gone, steady.size))
                return (now.size - rest - edited).coerceAtLeast(0)
        }
    }
    return 0
}

/**
 * Sambungkan riwayat server ke pesan yang tampil di halaman. Halaman selalu menang; server
 * hanya menambah pesan yang lebih lama, dan hanya bila keduanya terbukti obrolan yang sama.
 */
internal fun mergeHistory(server: List<ChatMessage>, page: List<ChatMessage>): List<ChatMessage> {
    if (server.isEmpty() || page.isEmpty()) return page
    val known = server.map { it.key() }
    val shown = page.map { it.key() }
    if (shown.count { it in known } < minOf(2, page.size)) return page
    // Teks pendek berulang cocok di banyak tempat: pakai pergeseran yang paling banyak cocoknya.
    val shift = (-(shown.size - 1) until known.size).maxByOrNull { shift ->
        // Bila seri, tempat yang paling baru yang dipakai.
        shown.indices.count { known.getOrNull(it + shift) == shown[it] } * known.size.toLong() * 2 + shift
    } ?: return page
    val first = shown.indices.firstOrNull { shown[it] in known } ?: return page
    val at = known.indices.filter { known[it] == shown[first] }.minByOrNull { kotlin.math.abs(it - first - shift) } ?: return page
    // Pesan halaman sebelum titik temu tidak dikenal server; jangan dibuang diam-diam.
    return server.take((at - first).coerceAtLeast(0)) + page
}

/**
 * Halaman hanya tahu "ada gambar", server tahu berkasnya. Begitu percakapan ini punya lampiran,
 * riwayat server yang jadi pegangan, ditambah pesan halaman yang lebih baru dari yang terbaca.
 */
internal fun withMedia(server: List<ChatMessage>, page: List<ChatMessage>): List<ChatMessage> {
    if (server.none { it.files.isNotEmpty() }) return mergeHistory(server, page)
    val keys = server.filter { it.text.isNotBlank() }.map { it.key() }
    val met = page.indexOfLast { it.text.isNotBlank() && it.key() in keys }
    if (met < 0) return server
    val at = server.indexOfLast { it.text.isNotBlank() && it.key() == page[met].key() }
    // Server sudah lebih jauh dari halaman: sisa halaman tidak bisa dipastikan letaknya.
    if (server.drop(at + 1).any { it.text.isNotBlank() }) return server
    val labels = server.flatMap { it.files }.map { textKey(it.name) }
    return server + page.drop(met + 1).filterNot { it.text.isBlank() || textKey(it.text) in labels }
}
