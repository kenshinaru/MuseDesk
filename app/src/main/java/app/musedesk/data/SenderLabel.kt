package app.musedesk.data

/**
 * Label pengirim untuk pembaca layar ("Anda:", "You:") yang disisipkan halaman Muse di depan
 * pesan. Ikut terbaca saat teks halaman diekstrak, padahal bukan bagian dari pesannya.
 */
object SenderLabel {
    private const val WORDS = "anda|anda berkata|kamu|you|you said|muse|muse said|assistant|asisten|你|您"
    private val LABEL = Regex("(?i)\\s*(?:$WORDS)\\s*[:：]\\s*")
    private val LEAD = lead(WORDS)

    /** Label selalu berdiri sendiri, dipisah baris kosong; "Anda: gimana?" tulisan user tetap utuh. */
    private fun lead(words: String) = Regex("(?i)^\\s*(?:$words)\\s*[:：][^\\S\\n]*\\n\\s*\\n\\s*")

    fun isLabel(name: String) = LABEL.matches(name)

    /** [name]: nama akun, karena Muse kadang dilabeli dengan nama yang dipilih user. */
    fun strip(text: String, name: String = ""): String {
        val own = name.trim().takeIf { it.isNotEmpty() }?.let { lead(Regex.escape(it)) }
        val match = LEAD.find(text) ?: own?.find(text) ?: return text
        return text.substring(match.range.last + 1)
    }
}
