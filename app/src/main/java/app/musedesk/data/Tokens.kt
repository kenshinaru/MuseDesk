package app.musedesk.data

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.math.BigDecimal
import java.math.RoundingMode
import kotlin.math.roundToLong

/* Status & token akun dari server Meta. Satuan dan aturannya mengikuti meta-token-check.md. */

@Serializable
enum class TokenStatus { AKTIF, TERBATAS, LOGOUT }

/** Hasil cek terakhir. Hanya angka dan status; tidak pernah memuat cookie atau token akses. */
@Serializable
data class TokenInfo(
    val status: TokenStatus,
    val checkedAt: Long,
    val tier: String = "",
    /** Kuota gratis yang terpakai, 0..100. */
    val percentUsed: Double? = null,
    val quotaStatus: String = "",
    val usageState: String = "",
    /** Epoch detik (UTC). */
    val resetsAt: Long? = null,
    /** Token tambahan, satuan mentah server ([RAW_PER_B] = 1B). */
    val topupBalance: Long? = null,
    val topupTotal: Long? = null
) {
    val hasNumbers: Boolean get() = percentUsed != null || topupBalance != null

    /** Sisa token tambahan 0..1; null bila totalnya tidak diketahui atau nol. */
    val topupFraction: Float? get() {
        val total = topupTotal?.takeIf { it > 0 } ?: return null
        return ((topupBalance ?: return null).toDouble() / total).coerceIn(0.0, 1.0).toFloat()
    }

    /** Jadwal reset sudah lewat sejak dicek, jadi persen kuota gratisnya tidak berlaku lagi. */
    fun quotaIsStale(now: Long): Boolean =
        resetsAt != null && now / 1000 >= resetsAt && checkedAt / 1000 < resetsAt
}

const val RAW_PER_B = 40_000_000L

/** "30,97B", "1B", "0,5B": maksimal dua desimal tanpa nol di belakang. */
fun formatTokens(raw: Long, decimalComma: Boolean = true): String {
    if (raw <= 0) return "0B"
    val value = BigDecimal(raw).divide(BigDecimal(RAW_PER_B), 2, RoundingMode.HALF_UP)
    // Sisa yang sangat kecil bukan berarti habis.
    val text = if (value.signum() == 0) "<0.01" else value.stripTrailingZeros().toPlainString()
    return (if (decimalComma) text.replace('.', ',') else text) + "B"
}

object Subscription {
    // Regex dari meta-token-check.md §3, cadangan bila kolom angkanya tidak ada.
    private val LABEL = Regex(
        """(?:(\d+(?:[.,]\d+)?)%\s*used\s*)?\(([\d.,]+)\s*([BMK]?)\s*tokens?\s+left\)""",
        RegexOption.IGNORE_CASE
    )
    private val THOUSANDS = Regex("""\d{1,3}(,\d{3})+(\.\d+)?""")

    private fun JsonElement?.obj() = this as? JsonObject
    private fun JsonObject?.text(key: String) =
        (this?.get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
            .replace(Regex("\\s+"), " ").trim().take(60)
    private fun JsonObject?.number(key: String) =
        (this?.get(key) as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull()?.takeIf { it.isFinite() }

    /** Label berbahasa Inggris: koma pemisah ribuan, kecuali jelas dipakai sebagai desimal. */
    private fun decimal(text: String): Double? =
        (if (THOUSANDS.matches(text)) text.replace(",", "") else text.replace(',', '.'))
            .trimEnd('.').toDoubleOrNull()

    /** Sisa (mentah) dan persen terpakai dari teks seperti "0% used (30B tokens left)". */
    internal fun parseLabel(label: String): Pair<Long, Double?>? {
        val match = LABEL.find(label) ?: return null
        val amount = decimal(match.groupValues[2]) ?: return null
        val raw = when (match.groupValues[3].uppercase()) {
            "B" -> amount * RAW_PER_B
            "M" -> amount * RAW_PER_B * 0.001
            "K" -> amount * RAW_PER_B * 0.000001
            else -> amount
        }
        return raw.roundToLong() to decimal(match.groupValues[1])
    }

    /** Jawaban `GET /hatch/subscription`; null bila tidak memuat angka token maupun kuota. */
    fun parse(body: JsonElement?, now: Long): TokenInfo? {
        val root = body.obj() ?: return null
        val usage = root["usage"].obj()
        var balance = root.number("topup_balance")?.roundToLong()
        var total = root.number("topup_total")?.roundToLong()
        var usedUp = false
        if (balance == null) parseLabel(root.text("topup_row_value_label"))?.let { (left, used) ->
            balance = left
            if (total == null && used != null && used < 100) total = (left / (1 - used / 100)).roundToLong()
            usedUp = left <= 0 && used != null && used >= 100
        }
        val info = TokenInfo(
            status = if ((balance ?: 1) <= 0 && ((total ?: 0) > 0 || usedUp)) TokenStatus.TERBATAS
            else TokenStatus.AKTIF,
            checkedAt = now,
            tier = root["tier"].obj().text("name"),
            percentUsed = usage.number("percent_used")?.coerceIn(0.0, 100.0),
            quotaStatus = usage.text("quota_status"),
            usageState = usage.text("state"),
            resetsAt = usage.number("resets_at")?.toLong()?.takeIf { it > 0 },
            topupBalance = balance?.coerceAtLeast(0),
            topupTotal = total?.coerceAtLeast(0)
        )
        return info.takeIf { it.hasNumbers }
    }
}
