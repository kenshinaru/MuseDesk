package app.musedesk.screens

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.musedesk.DeskViewModel
import app.musedesk.R
import app.musedesk.components.ActionRow
import app.musedesk.components.AppButton
import app.musedesk.components.ButtonKind
import app.musedesk.components.ButtonRow
import app.musedesk.components.ButtonSpec
import app.musedesk.components.ChoiceChips
import app.musedesk.components.Confirm
import app.musedesk.components.DayColumns
import app.musedesk.components.Pick
import app.musedesk.components.TokenBlock
import app.musedesk.components.appLocale
import app.musedesk.components.freeQuotaText
import app.musedesk.components.tokenText
import app.musedesk.data.Account
import app.musedesk.data.AccountUsage
import app.musedesk.data.DeskState
import app.musedesk.data.UsageDay
import app.musedesk.data.UsageExport
import app.musedesk.data.UsageLog
import app.musedesk.data.bestQuotaAccount
import app.musedesk.data.presetLabel
import app.musedesk.theme.Dimens
import app.musedesk.theme.Hint
import app.musedesk.theme.Panel
import app.musedesk.theme.tr
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.format.DateTimeFormatter

private fun Account.label() = name.ifBlank { presetLabel(url) }

/** Pintasan ke akun dengan sisa token terbanyak menurut cek server terakhir. */
@Composable
fun BestQuotaRow(state: DeskState, openStage: (String) -> Unit) {
    val context = LocalContext.current
    val now = System.currentTimeMillis()
    val best = bestQuotaAccount(state, now)
    val token = best?.let { state.usage[it.id]?.token }
    val known = state.accounts.any { state.usage[it.id]?.token != null }
    val hint = if (known) tr("No tokens left to show", "Belum ada sisa token terbaca")
    else tr("Not checked yet", "Belum pernah dicek")
    ActionRow(
        R.drawable.line_match,
        tr("Best quota", "Kuota terbaik"),
        if (best != null && token != null)
            (token.topupBalance?.takeIf { it > 0 }?.let(::tokenText) ?: freeQuotaText(token, now)) + " · " + best.label()
        else hint,
        // Tetap satu baris supaya kartu akun di bawahnya tidak bergeser saat angkanya masuk.
        active = best != null, subtitleLines = 1
    ) {
        if (best != null) openStage(best.id)
        else Toast.makeText(context, hint, Toast.LENGTH_LONG).show()
    }
}

private enum class Metric { TURNS, TOKENS, QUOTA }

private fun UsageDay.value(metric: Metric) = when (metric) {
    Metric.TURNS -> turns
    Metric.TOKENS -> tokens
    Metric.QUOTA -> quotaUsed
}

private fun amount(value: Int, metric: Metric) = when (metric) {
    Metric.TURNS -> "$value turn"
    Metric.TOKENS -> "±${compactCount(value)} token"
    Metric.QUOTA -> tr("$value% of quota", "$value% kuota")
}

private fun dateText(date: String, pattern: String) =
    DateTimeFormatter.ofPattern(pattern, appLocale()).format(LocalDate.parse(date))

@Composable
internal fun UsagePage(vm: DeskViewModel, state: DeskState, back: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var accountId by remember { mutableStateOf<String?>(null) }
    var chosen by remember { mutableStateOf(Metric.TURNS) }
    var day by remember { mutableIntStateOf(UsageLog.HISTORY_DAYS - 1) }
    var clearing by remember { mutableStateOf(false) }

    val account = state.accounts.firstOrNull { it.id == accountId }
    // Menjumlah persen dari paket yang berbeda tidak ada artinya, jadi kuota per akun saja.
    val metric = if (account == null && chosen == Metric.QUOTA) Metric.TURNS else chosen
    val usages = if (account != null) listOf(state.usage[account.id] ?: AccountUsage())
    else state.accounts.mapNotNull { state.usage[it.id] }
    val now = System.currentTimeMillis()
    val history = remember(usages, UsageLog.dateOf(now)) { UsageLog.history(usages, now) }
    val total = history.sumOf { it.value(metric) }

    fun write(uri: Uri?, content: () -> String) {
        if (uri == null) return
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openOutputStream(uri, "wt")!!
                        .use { it.write(content().toByteArray()) }
                }.isSuccess
            }
            Toast.makeText(
                context, if (ok) tr("Export done", "Ekspor selesai") else tr("Export failed", "Ekspor gagal"),
                Toast.LENGTH_SHORT
            ).show()
        }
    }
    val csv = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/csv")
    ) { uri -> write(uri) { UsageExport.csv(state) } }
    val json = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri -> write(uri) { UsageExport.json(state, System.currentTimeMillis()) } }

    ToolScaffold(tr("Statistics", "Statistik"), back) {
        Column(verticalArrangement = Arrangement.spacedBy(Dimens.section)) {
            Panel {
                val all = tr("All accounts", "Semua akun")
                Pick(
                    tr("Account", "Akun"), account?.label() ?: all,
                    listOf(all) + state.accounts.map { it.label() }
                ) { accountId = if (it == 0) null else state.accounts[it - 1].id }
                ChoiceChips(
                    listOfNotNull(
                        Metric.TURNS to "Turn",
                        Metric.TOKENS to "Token",
                        if (account != null) Metric.QUOTA to tr("Quota", "Kuota") else null
                    ), metric
                ) { chosen = it }
                account?.let { state.usage[it.id]?.token }?.let { TokenBlock(it, null) }
            }
            Panel(tr("Last ${UsageLog.HISTORY_DAYS} days", "${UsageLog.HISTORY_DAYS} hari terakhir")) {
                val picked = history[day]
                Text(amount(total, metric), style = MaterialTheme.typography.headlineSmall)
                DayColumns(
                    history.map { it.value(metric) }, day,
                    tr("Daily chart, total ", "Grafik harian, total ") + amount(total, metric),
                    dateText(history.first().date, "d MMM"), tr("Today", "Hari ini")
                ) { day = it }
                Text(
                    dateText(picked.date, "EEEE, d MMM") + ": " + amount(picked.value(metric), metric),
                    style = MaterialTheme.typography.bodyMedium
                )
            }
            val active = history.filter { it.turns + it.tokens + it.quotaUsed > 0 }.reversed()
            if (active.isNotEmpty()) Panel(tr("Per day", "Rincian harian")) {
                active.forEach { item ->
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(dateText(item.date, "EEEE, d MMM"), style = MaterialTheme.typography.titleSmall)
                        Text(
                            listOfNotNull(
                                amount(item.turns, Metric.TURNS), amount(item.tokens, Metric.TOKENS),
                                if (account != null) amount(item.quotaUsed, Metric.QUOTA) else null
                            ).joinToString(" · "),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
            Hint(tr(
                "Tokens here are estimates from the visible text length, not server numbers. Turns count only while the account is open in this app. Quota shows the rise of the free quota between two server checks. Real balances are on the account cards.",
                "Token di halaman ini estimasi dari panjang teks yang tampil, bukan angka server. Turn hanya terhitung selama akun hidup di aplikasi ini. Kuota adalah kenaikan kuota gratis di antara dua cek server. Saldo token asli ada di kartu akun."
            ))
            val hasUsage = state.usage.values.any { it.days.isNotEmpty() || it.token != null }
            val date = UsageLog.dateOf(now)
            ButtonRow(
                ButtonSpec(tr("Export CSV", "Ekspor CSV"), enabled = hasUsage) {
                    runCatching { csv.launch("musedesk-usage-$date.csv") }
                },
                ButtonSpec(tr("Export JSON", "Ekspor JSON"), ButtonKind.TONAL, hasUsage) {
                    runCatching { json.launch("musedesk-usage-$date.json") }
                }
            )
            if (state.usage.values.any { it.days.isNotEmpty() }) AppButton(
                tr("Clear history", "Hapus riwayat"), Modifier.fillMaxWidth(), ButtonKind.DANGER
            ) { clearing = true }
        }
    }
    if (clearing) Confirm(
        tr("Clear usage history for all accounts?", "Hapus riwayat pemakaian semua akun?"),
        dismiss = { clearing = false }
    ) {
        vm.clearUsageHistory()
        clearing = false
    }
}
