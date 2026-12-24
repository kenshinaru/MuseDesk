package app.musedesk.data

// Teks status yang bukan nama orang. Dipakai apa adanya oleh skrip halaman (DomScripts) dan di
// sini, jadi polanya harus sah di JavaScript maupun Java dan tetap satu baris.
internal const val STATUS_TIME = """(?:(?:sekitar|kira-kira|about) |~ ?)?(?:\d+ ?(?:d|dtk|detik|s|secs?|seconds?|m|mnt|menit|mins?|minutes?|j|jam|h|hrs?|hours?|hari|days?|w|mgg|minggu|weeks?|bln|bulan|mo|months?|thn|tahun|y|yrs?|years?)|(?:se|satu |beberapa |a few |few |an? |one )(?:detik|menit|jam|hari|minggu|bulan|tahun|saat|seconds?|minutes?|hours?|days?|weeks?|months?|years?|moments?))(?: yang)?(?: (?:lalu|ago|silam))?|baru (?:saja|aja)|barusan|just now|moments? ago|kemarin|yesterday|\d{1,2}[:.]\d{2}(?: ?[ap]\.?m\.?)?|刚刚|刚才|昨天|\d+ ?(?:秒|分钟|小时|天|周|个月|年)前"""
internal const val STATUS_ACTIVITY = """(?:tidak|belum|tak|gak|nggak|no) (?:ada )?(?:recent )?(?:aktivitas|aktifitas|activity|pesan|messages?|balasan|replies)(?: .{1,24})?|(?:last|terakhir) (?:active|seen|online|activity|reply|message|updated|aktif|dilihat|aktivitas|balasan|diperbarui)(?:[: ].{1,24})?|(?:aktif|active|online|dilihat|seen|diperbarui|updated|dibalas|replied) .{0,16}(?:lalu|ago|saja|aja|now|kemarin|yesterday)|tidak aktif|inactive|暂无活动|没有活动"""
internal const val STATUS_STATE = """aktif|active|online|offline|daring|luring|idle|siaga|away|sibuk|busy|siap|ready|selesai|done|dijeda|paused|tertidur|sleeping|asleep|thinking|typing|working|replying|loading|connecting|connected|disconnected|berpikir|mengetik|bekerja|membalas|memuat|menghubungkan|terhubung|tidak terhubung|sedang .{2,24}|menunggu(?: .{1,24})?|waiting(?: .{1,24})?|tadi|now|sekarang|today|hari ini|besok|tomorrow|senin|selasa|rabu|kamis|jumat|sabtu|minggu|(?:mon|tues|wednes|thurs|fri|satur|sun)day|在线|离线|今天"""

/** Nama yang terbaca dari halaman; [trusted] bila sumbernya memang tempat nama, bukan teks di dekat avatar. */
data class NameReading(val name: String, val trusted: Boolean)

/**
 * Nama akun hanya boleh diisi nama. Halaman Muse menaruh umur pesan dan status di tempat yang
 * mirip nama, jadi aturannya: ragu berarti nama lama dibiarkan.
 */
object AccountName {
    private fun phrase(words: String) =
        Regex("[\\s•·●]*(?:$words)(?:\\s*[·•|,–-]\\s*(?:$words))*[\\s.…]*", RegexOption.IGNORE_CASE)

    private val SURE = phrase("$STATUS_TIME|$STATUS_ACTIVITY")
    private val ANY = phrase("$STATUS_TIME|$STATUS_ACTIVITY|$STATUS_STATE")
    /** Nama tidak pernah diawali tanda baca kalimat; itu potongan teks halaman. */
    private val BROKEN = Regex("^[,.;:!?)\\]}»…]")
    private val DEFAULT = Regex("Muse(?: ?AI)?(?: CN)?(?: \\d+)?", RegexOption.IGNORE_CASE)

    private fun tidy(name: String) = name.replace(Regex("\\s+"), " ").trim()

    fun isStatus(name: String) = ANY.matches(tidy(name))

    /**
     * Nama tersimpan yang pasti salah baca. Kata tunggal seperti "Siap" bisa saja nama pilihan
     * user, jadi yang diketik sendiri hanya diganti bila jelas teks waktu atau aktivitas.
     */
    fun wasMisread(account: Account): Boolean = tidy(account.name).let {
        SenderLabel.isLabel(it) || SURE.matches(it) || BROKEN.containsMatchIn(it) || !account.customName && ANY.matches(it)
    }

    /** "Muse N" yang belum dipakai akun lain; N mengikuti urutan akunnya di daftar. */
    fun numbered(accounts: List<Account>, id: String): String {
        val taken = accounts.filter { it.id != id }.map { it.name.trim().lowercase() }.toSet()
        val at = accounts.indexOfFirst { it.id == id }.let { if (it < 0) accounts.size else it } + 1
        return generateSequence(at) { it + 1 }.map { "Muse $it" }.first { it.lowercase() !in taken }
    }

    /** Pengganti selama profil Muse belum memberi nama: nama pendaftaran, atau "Muse N" yang rapi. */
    fun fallback(accounts: List<Account>, account: Account): String = account.registeredName.trim().ifBlank {
        if (account.isMuseAi) numbered(accounts, account.id) else presetLabel(account.url)
    }

    /**
     * Rapikan nama tersimpan. Versi lama membaca nama dari teks halaman (pernah jadi ", AI yang"),
     * dan menandai semua nama yang pernah disimpan sebagai pilihan user.
     */
    fun repaired(accounts: List<Account>): List<Account> {
        var all = accounts
        for (account in accounts) {
            val broken = wasMisread(account) || account.name.isBlank()
            val next = when {
                broken -> account.copy(name = "", customName = false, nameRules = RULES)
                account.nameRules >= RULES -> continue
                account.customName -> account.copy(registeredName = account.name.trim(), customName = false, nameRules = RULES)
                else -> account.copy(nameRules = RULES)
            }
            all = all.map { if (it.id == account.id) next.copy(name = next.name.ifBlank { fallback(all, next) }) else it }
        }
        return all
    }

    /**
     * Nama dari profil server ([named] = Muse-nya memang sudah diberi nama; kalau belum, server
     * menjawab "Muse" untuk semua akun). Nama yang diganti user sendiri hanya kalah oleh [force].
     */
    fun fromServer(accounts: List<Account>, account: Account, name: String, named: Boolean, force: Boolean): Account {
        val clean = tidy(name).take(60)
        if (account.customName && !force) return account
        if (named && clean.isNotEmpty()) return account.copy(name = clean, customName = false, nameRules = RULES)
        // Belum bernama: nama pilihan user tetap, selebihnya kembali ke nama pendaftaran atau "Muse N".
        if (account.customName || DEFAULT.matches(account.name.trim()) && account.name.any { it.isDigit() } && account.registeredName.isBlank()) return account
        return account.copy(name = fallback(accounts, account), nameRules = RULES)
    }

    const val RULES = 1

    /** Nama berikutnya untuk [account]. [previous]: bacaan sebelumnya; [force]: diminta user lewat Sync profil. */
    fun next(account: Account, read: NameReading, previous: String?, force: Boolean): String {
        val name = tidy(read.name)
        if (name.isEmpty() || SenderLabel.isLabel(name) || isStatus(name)) return account.name
        val vacant = account.name.isBlank() || account.name == presetLabel(account.url) || DEFAULT.matches(account.name)
        val steady = name == previous
        val take = when {
            force -> read.trusted || !account.customName
            account.customName -> false
            vacant -> read.trusted || steady
            else -> read.trusted && steady
        }
        return if (take) name else account.name
    }
}
