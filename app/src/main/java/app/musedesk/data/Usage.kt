package app.musedesk.data

import kotlinx.serialization.Serializable
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToInt

/*
 * Statistik pemakaian per akun. Urutan "kuota terbaik" dan rumus estimasi token mengacu pada
 * muse-switcher (MIT, lihat LICENSE-muse-switcher); angka token akun berasal dari server.
 */

@Serializable
data class UsageDay(
    /** Tanggal lokal ISO, mis. 2026-12-24. */
    val date: String,
    val turns: Int = 0,
    val inputTokens: Int = 0,
    val outputTokens: Int = 0,
    /** Total kenaikan persen kuota gratis pada hari itu, dari hasil cek server. */
    val quotaUsed: Int = 0,
    /** Izin jaringan yang disetujui approver otomatis hari itu. */
    val approvals: Int = 0
) {
    val tokens: Int get() = inputTokens + outputTokens
}

@Serializable
data class AccountUsage(
    /** Hasil cek server terakhir. */
    val token: TokenInfo? = null,
    val days: List<UsageDay> = emptyList(),
    /** Kejadian terakhir di akun ini; 0 = belum pernah tercatat. */
    val lastReplyAt: Long = 0,
    val lastApprovedAt: Long = 0
)

object UsageLog {
    const val HISTORY_DAYS = 14

    fun dateOf(now: Long, zone: ZoneId = ZoneId.systemDefault()): LocalDate =
        Instant.ofEpochMilli(now).atZone(zone).toLocalDate()

    /** Kenaikan kuota gratis terpakai antara dua cek (poin persen); cek pertama tidak dihitung. */
    fun quotaDelta(old: TokenInfo?, new: TokenInfo): Int {
        val before = old?.percentUsed ?: return 0
        val after = new.percentUsed ?: return 0
        val rise = if (old.quotaIsStale(new.checkedAt)) after else after - before
        return rise.roundToInt().coerceAtLeast(0)
    }

    /**
     * Simpan hasil cek server. Bila sesi hidup tapi angkanya gagal dibaca, hasil lama
     * dipertahankan utuh supaya jam "Dicek" selalu cocok dengan angka yang tampil.
     */
    fun recordToken(
        usage: AccountUsage, reading: TokenInfo, zone: ZoneId = ZoneId.systemDefault()
    ): AccountUsage {
        val old = usage.token
        if (!reading.hasNumbers && reading.status != TokenStatus.LOGOUT && old?.hasNumbers == true) return usage
        val delta = quotaDelta(old, reading)
        val next = usage.copy(token = reading)
        return if (delta == 0) next
        else addToDay(next, reading.checkedAt, zone) { it.copy(quotaUsed = it.quotaUsed + delta) }
    }

    fun recordTurn(
        usage: AccountUsage, turns: Int, inputTokens: Int, outputTokens: Int, now: Long,
        zone: ZoneId = ZoneId.systemDefault()
    ): AccountUsage = addToDay(usage.copy(lastReplyAt = now), now, zone) {
        it.copy(
            turns = it.turns + turns,
            inputTokens = it.inputTokens + inputTokens,
            outputTokens = it.outputTokens + outputTokens
        )
    }

    fun recordApprovals(
        usage: AccountUsage, count: Int, now: Long, zone: ZoneId = ZoneId.systemDefault()
    ): AccountUsage = addToDay(usage.copy(lastApprovedAt = now), now, zone) { it.copy(approvals = it.approvals + count) }

    /** Jumlah [days] hari terakhir termasuk hari ini, semua akun digabung. */
    fun recent(usages: Collection<AccountUsage>, now: Long, days: Int = 7): UsageDay =
        history(usages.toList(), now).takeLast(days).fold(UsageDay("")) { sum, day -> sum + day }

    private operator fun UsageDay.plus(day: UsageDay) = copy(
        turns = turns + day.turns, inputTokens = inputTokens + day.inputTokens,
        outputTokens = outputTokens + day.outputTokens, quotaUsed = quotaUsed + day.quotaUsed,
        approvals = approvals + day.approvals
    )

    private fun addToDay(
        usage: AccountUsage, now: Long, zone: ZoneId, change: (UsageDay) -> UsageDay
    ): AccountUsage {
        val today = dateOf(now, zone)
        val key = today.toString()
        val oldest = today.minusDays(HISTORY_DAYS - 1L).toString()
        val current = usage.days.firstOrNull { it.date == key } ?: UsageDay(key)
        return usage.copy(
            days = (usage.days.filter { it.date != key && it.date >= oldest } + change(current))
                .sortedBy { it.date }
        )
    }

    /** Selalu [HISTORY_DAYS] entri berurutan sampai hari ini; hari tanpa data bernilai nol. */
    fun history(
        usages: List<AccountUsage>, now: Long, zone: ZoneId = ZoneId.systemDefault()
    ): List<UsageDay> {
        val byDate = usages.flatMap { it.days }.groupBy { it.date }
        val today = dateOf(now, zone)
        return (HISTORY_DAYS - 1L downTo 0L).map { back ->
            val key = today.minusDays(back).toString()
            byDate[key].orEmpty().fold(UsageDay(key)) { sum, day -> sum + day }
        }
    }
}

/** Perkiraan kasar: aksara CJK 0,75 token, karakter lain 0,25 token. */
fun estimateTokens(text: String): Int {
    if (text.isBlank()) return 0
    var cjk = 0
    var other = 0
    var index = 0
    while (index < text.length) {
        val code = text.codePointAt(index)
        index += Character.charCount(code)
        when {
            Character.isWhitespace(code) -> Unit
            Character.isIdeographic(code) || code in 0x3040..0x30FF || code in 0xAC00..0xD7AF -> cjk++
            else -> other++
        }
    }
    return max(1, ceil(cjk * 0.75 + other * 0.25).toInt())
}

/**
 * Akun paling lega menurut cek server terakhir: token tambahan terbanyak dulu, lalu sisa kuota
 * gratis. Akun logout, terbatas, sedang cooldown, atau belum diketahui angkanya tidak dipilih.
 */
fun bestQuotaAccount(state: DeskState, now: Long): Account? = state.accounts
    .mapNotNull { account ->
        val token = state.usage[account.id]?.token
        if (token?.status != TokenStatus.AKTIF || (account.cooldownUntil ?: 0L) > now) return@mapNotNull null
        val extra = token.topupBalance ?: 0L
        val free = token.percentUsed?.takeUnless { token.quotaIsStale(now) }?.let { 100 - it } ?: 0.0
        if (extra > 0 || free > 0) Triple(account, extra, free) else null
    }
    .maxWithOrNull(
        compareBy<Triple<Account, Long, Double>>({ it.second }, { it.third }, { it.first.pinned })
            .thenByDescending { it.first.createdAt }
    )?.first

object UsageExport {
    private fun cell(text: String): String {
        // Cegah nama akun dibaca sebagai rumus saat CSV dibuka di spreadsheet.
        val safe = if (text.firstOrNull()?.let { it in "=+-@\t\r" } == true) "'$text" else text
        return if (safe.any { it in ",\"\n\r" }) "\"" + safe.replace("\"", "\"\"") + "\"" else safe
    }

    fun csv(state: DeskState): String = buildString {
        append("date,account,plan,turns,input_tokens_est,output_tokens_est,quota_used_points\r\n")
        state.accounts.forEach { account ->
            val usage = state.usage[account.id] ?: return@forEach
            usage.days.forEach { day ->
                append(
                    listOf(
                        day.date, cell(account.name.ifBlank { account.host }),
                        cell(usage.token?.tier.orEmpty()), day.turns, day.inputTokens,
                        day.outputTokens, day.quotaUsed
                    ).joinToString(",")
                )
                append("\r\n")
            }
        }
    }

    @Serializable
    private data class Row(
        val account: String, val token: TokenInfo?, val days: List<UsageDay>
    )

    @Serializable
    private data class Report(
        val exportedAt: Long, val tokensAreEstimates: Boolean, val accounts: List<Row>
    )

    fun json(state: DeskState, now: Long): String = DeskJson.json.encodeToString(
        Report.serializer(),
        Report(now, true, state.accounts.mapNotNull { account ->
            state.usage[account.id]?.let {
                Row(account.name.ifBlank { account.host }, it.token, it.days)
            }
        })
    )
}
