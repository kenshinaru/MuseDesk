package app.musedesk.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import app.musedesk.data.TokenInfo
import app.musedesk.data.TokenStatus
import app.musedesk.data.formatTokens
import app.musedesk.theme.Lang
import app.musedesk.theme.tr
import app.musedesk.token.TokenCheck
import app.musedesk.token.TokenProblem
import kotlinx.coroutines.delay
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt

internal fun tokenText(raw: Long) = formatTokens(raw, decimalComma = Lang.indo)

/** "13 Des, 16.53" */
internal fun checkedText(millis: Long): String =
    DateTimeFormatter.ofPattern(if (Lang.indo) "d MMM, HH.mm" else "d MMM, HH:mm", appLocale())
        .format(Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()))

/** Umur bacaan yang bergerak: "12 dtk lalu", lalu jamnya bila sudah lebih dari sejam. */
internal fun agoText(at: Long, now: Long): String {
    val seconds = ((now - at) / 1000).coerceAtLeast(0)
    return when {
        seconds < 5 -> tr("just now", "baru saja")
        seconds < 60 -> tr("${seconds}s ago", "$seconds dtk lalu")
        seconds < 3600 -> tr("${seconds / 60}m ago", "${seconds / 60} mnt lalu")
        else -> checkedText(at)
    }
}

/** Jam sekarang yang berdetak selama layarnya terlihat; berhenti saat aplikasi di latar. */
@Composable
internal fun tickingNow(stepMs: Long = 1_000): Long {
    val owner = LocalLifecycleOwner.current
    val now = produceState(System.currentTimeMillis(), owner, stepMs) {
        owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) { value = System.currentTimeMillis(); delay(stepMs) }
        }
    }
    return now.value
}

/** Cek terakhir tidak bisa memastikan loginnya; status tersimpan tidak boleh tampil seolah pasti. */
internal fun loginUnknown(check: TokenCheck?) =
    check?.problem == TokenProblem.LOGIN_UNKNOWN

/** Ketukan di kartunya harus mengantar ke login, bukan ke chat. */
internal fun needsLogin(info: TokenInfo?, check: TokenCheck?) =
    info?.status == TokenStatus.LOGOUT || loginUnknown(check)

internal fun problemText(info: TokenInfo?, check: TokenCheck?): String? = when (check?.problem) {
    null -> if (info?.status != TokenStatus.LOGOUT) null
    else if (check != null && check.http > 0) tr(
        "Muse's server rejected this login (HTTP ${check.http}). Tap to sign in.",
        "Server Muse menolak sesi login akun ini (HTTP ${check.http}). Ketuk buat login ulang."
    ) else tr("The last check said signed out. Tap to sign in.",
        "Cek terakhir bilang belum login. Ketuk buat login ulang.")
    TokenProblem.LOGIN_UNKNOWN -> tr(
        "This account's login could not be read, so it may still be signed in. Tap to open it and make sure.",
        "Login akun ini belum terbaca di HP, jadi belum tentu logout. Ketuk buat buka dan memastikan."
    )
    TokenProblem.COOKIE_HIDDEN -> tr(
        "The Muse page is signed in, but the app cannot read that login, so there are no token numbers.",
        "Halaman Muse sudah login, tapi aplikasi belum bisa membaca login itu, jadi angka token kosong."
    )
    TokenProblem.NETWORK -> tr("Check failed: no connection.", "Gagal cek: tidak tersambung ke server.")
    TokenProblem.SERVER -> tr("Check failed: server answered HTTP ${check.http}.",
        "Gagal cek: server menjawab HTTP ${check.http}.")
    TokenProblem.NO_NUMBERS -> tr("Session is alive, but token numbers cannot be read now (HTTP ${check.http}).",
        "Sesi hidup, tapi angka token belum bisa dibaca (HTTP ${check.http}).")
    TokenProblem.CHECKPOINT -> tr("Meta asks for verification. Tap to open the Muse page of this account.",
        "Meta minta verifikasi. Ketuk buat buka halaman Muse akun ini.")
}

/** Sisa kuota gratis dalam satu baris; kosong bila server tidak menyebutkannya. */
internal fun freeQuotaText(info: TokenInfo, now: Long): String {
    val used = info.percentUsed ?: return ""
    return if (info.quotaIsStale(now)) tr("Free quota has reset, updating soon", "Kuota gratis sudah reset, sebentar lagi diperbarui")
    else tr("Free quota ${used.roundToInt()}% used", "Kuota gratis terpakai ${used.roundToInt()}%") +
        info.resetsAt?.let { " · reset " + checkedText(it * 1000) }.orEmpty()
}

/** Lampu akun: hijau normal, kuning saat kuotanya terbatas. Yang perlu login dimatikan pemanggilnya. */
@Composable
internal fun lampColor(info: TokenInfo?, normal: Color = markColor()): Color =
    if (info?.status == TokenStatus.TERBATAS) Color(0xFFFFB020) else normal

/**
 * Baris paket di bawah bar: "Muse Free - 30,97B/31B". Nama paket di depan, lalu sisa/total token
 * tambahan. Bila total tidak diketahui, cukup sisanya. Kosong bila angkanya belum terbaca.
 */
internal fun planLine(info: TokenInfo?): String {
    if (info == null) return ""
    val tier = info.tier.trim()
    val balance = info.topupBalance?.let(::tokenText)
    val total = info.topupTotal?.takeIf { it > 0 }?.let(::tokenText)
    val amount = when {
        balance != null && total != null -> "$balance/$total"
        balance != null -> balance
        else -> ""
    }
    val limited = if (info.status == TokenStatus.TERBATAS) tr(" (Limited)", " (Terbatas)") else ""
    return when {
        tier.isNotBlank() && amount.isNotBlank() -> "$tier - $amount$limited"
        tier.isNotBlank() -> tier + limited
        else -> amount + limited
    }
}

/**
 * Kartu token yang disederhanakan (permintaan user 1.0.0):
 * ```
 * Token tambahan
 * [bar]
 * Muse Free - 30,97B/31B
 * ```
 * Tanpa angka besar di atas bar, tanpa jam "Dicek", tanpa "dari total". Cek berkala tetap jalan di
 * belakang. Masalah login tetap tampil sebagai teks merah di tempat baris paket.
 * [dense] untuk kartu di tab Akun.
 */
@Composable
fun TokenBlock(
    info: TokenInfo?,
    check: TokenCheck?,
    modifier: Modifier = Modifier,
    dense: Boolean = false,
    muted: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    danger: Color = MaterialTheme.colorScheme.error,
    fill: Color = MaterialTheme.colorScheme.tertiary,
    track: Color = if (markColor() == fill) MaterialTheme.colorScheme.surfaceVariant
    // Aksen terang di kartu terang: jalurnya digelapkan supaya batas isinya tetap terlihat.
    else MaterialTheme.colorScheme.onSurface
) {
    val type = MaterialTheme.typography
    val small = if (dense) type.labelSmall.copy(fontWeight = FontWeight.Normal) else type.bodySmall
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(if (dense) 6.dp else 8.dp)) {
        Text(tr("Extra tokens", "Token tambahan"), style = small, color = muted)
        Box(Modifier.fillMaxWidth().height(if (dense) 6.dp else 8.dp).clip(CircleShape).background(track)) {
            info?.topupFraction?.let { left ->
                Box(Modifier.fillMaxWidth(left).fillMaxHeight().background(fill, CircleShape))
            }
        }
        val problem = problemText(info, check)
        val plan = planLine(info).ifBlank {
            if (check?.running == true) tr("Checking…", "Mengecek…") else "–"
        }
        // Di layar sempit atau huruf besar isinya bisa dua baris; ruangnya disiapkan supaya kartu tak loncat.
        val lines = if (LocalConfiguration.current.screenWidthDp / LocalDensity.current.fontScale < 350) 2 else 1
        Text(
            problem ?: plan,
            style = small, color = if (problem != null) danger else muted,
            minLines = lines, maxLines = lines, overflow = TextOverflow.Ellipsis
        )
    }
}

/** Aksen terang di latar terang nyaris tak terlihat sebagai tanda; pakai tinta teks saja. */
@Composable
internal fun markColor(): Color {
    val palette = MaterialTheme.colorScheme
    val a = palette.tertiary.luminance() + 0.05f
    val b = palette.surface.luminance() + 0.05f
    return if (maxOf(a, b) / minOf(a, b) >= 3f) palette.tertiary else palette.onSurface
}
