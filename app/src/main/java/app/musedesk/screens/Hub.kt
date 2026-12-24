package app.musedesk.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.musedesk.DeskViewModel
import app.musedesk.R
import app.musedesk.components.ActionRow
import app.musedesk.components.AppButton
import app.musedesk.components.ButtonKind
import app.musedesk.components.EmptyPanel
import app.musedesk.components.Feedback
import app.musedesk.components.FeedbackSheet
import app.musedesk.components.Field
import app.musedesk.components.Pick
import app.musedesk.components.RoundAction
import app.musedesk.components.ScreenList
import app.musedesk.data.CatalogItem
import app.musedesk.data.CatalogSnapshot
import app.musedesk.data.DeskState
import app.musedesk.data.presetLabel
import app.musedesk.theme.Dimens
import app.musedesk.theme.Hint
import app.musedesk.theme.Panel
import app.musedesk.theme.tr
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Jelajah katalog Skill/MCP publik, cari, lihat detail, pasang ke akun pilihan. */
@Composable
fun HubBrowser(vm: DeskViewModel, state: DeskState, back: () -> Unit) {
    BackHandler(onBack = back)
    val scope = rememberCoroutineScope()
    var kind by remember { mutableStateOf("skill") }
    var query by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(false) }
    var snapshot by remember { mutableStateOf<CatalogSnapshot?>(null) }
    var fromCache by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var detail by remember { mutableStateOf<CatalogItem?>(null) }
    var searched by remember { mutableStateOf<List<CatalogItem>?>(null) }
    var searching by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(kind) {
        loading = true; error = null
        val load = vm.loadCatalog(kind)
        snapshot = load.snapshot; fromCache = load.fromCache; error = load.error
        loading = false
    }

    val items = (searched ?: snapshot?.items.orEmpty()).filter {
        searched != null || query.isBlank() ||
            it.name.contains(query, true) || it.description.contains(query, true)
    }

    ScreenList {
        item {
            Row(
                Modifier.fillMaxWidth().heightIn(min = Dimens.touch),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                RoundAction(R.drawable.line_back, tr("Back", "Kembali"), onClick = back)
                Text(tr("Public catalog", "Katalog publik"), Modifier.weight(1f),
                    style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(Dimens.gap)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AppButton(tr("Skills", "Skills"), Modifier.weight(1f),
                        if (kind == "skill") ButtonKind.PRIMARY else ButtonKind.TONAL) { kind = "skill"; query = "" }
                    AppButton("MCP", Modifier.weight(1f),
                        if (kind == "mcp") ButtonKind.PRIMARY else ButtonKind.TONAL) { kind = "mcp"; query = "" }
                }
                Field(
                    if (kind == "skill") tr("Search all of GitHub", "Cari di seluruh GitHub")
                    else tr("Search", "Cari"), query
                ) { query = it; if (it.isBlank()) searched = null }
                if (kind == "skill") AppButton(
                    if (searching) tr("Searching GitHub…", "Mencari di GitHub…")
                    else tr("Search GitHub skills", "Cari skill di GitHub"),
                    Modifier.fillMaxWidth(), ButtonKind.TONAL
                ) {
                    if (!searching && query.isNotBlank()) scope.launch {
                        searching = true; error = null
                        runCatching { vm.searchSkills(query.trim()) }
                            .onSuccess { searched = it }
                            .onFailure {
                                error = tr("GitHub search failed: ", "Pencarian GitHub gagal: ") +
                                    (it.message ?: "")
                            }
                        searching = false
                    }
                }
                snapshot?.let { snap ->
                    val when_ = if (snap.fetchedAt > 0)
                        SimpleDateFormat("d MMM HH:mm", appLocaleHub()).format(Date(snap.fetchedAt)) else "-"
                    Hint(
                        (if (fromCache) tr("Offline — showing cache from $when_. ", "Offline — menampilkan cache $when_. ")
                        else tr("Source: ", "Sumber: ")) + snap.source
                    )
                }
                error?.let {
                    if (snapshot == null) EmptyPanel(tr("Could not load catalog", "Gagal memuat katalog"), it)
                }
            }
        }
        if (loading && snapshot == null) item {
            EmptyPanel(tr("Loading…", "Memuat…"), tr("Fetching the public catalog.", "Mengambil katalog publik."))
        }
        items(items.size) { i ->
            val item = items[i]
            ActionRow(
                if (item.kind == "mcp") R.drawable.line_api else R.drawable.line_rules,
                item.name,
                item.description.ifBlank {
                    if (item.kind == "mcp") item.mcpUrl.ifBlank { tr("MCP server", "Server MCP") }
                    else item.source.ifBlank { tr("Skill", "Skill") }
                }.take(100)
            ) { detail = item }
        }
        if (!loading && snapshot != null && items.isEmpty()) item {
            EmptyPanel(tr("No matches", "Tidak ada hasil"), tr("Try another search.", "Coba kata lain."))
        }
    }

    detail?.let { item ->
        CatalogDetail(vm, state, item, dismiss = { detail = null }) { accountId ->
            val chosen = item; detail = null
            scope.launch {
                val sent = vm.installFromCatalog(chosen, accountId)
                result = if (sent.ok) tr("Install prompt sent. Verify in the account.",
                    "Prompt instalasi terkirim. Verifikasi di akunnya.") else sent.error
            }
        }
    }
    result?.let {
        FeedbackSheet(Feedback.SUCCESS, tr("Install", "Pasang"), it, dismiss = { result = null })
    }
}

@Composable
private fun CatalogDetail(
    vm: DeskViewModel, state: DeskState, item: CatalogItem,
    dismiss: () -> Unit, install: (String) -> Unit
) {
    val museAccounts = state.accounts.filter { it.isMuse }
    var targetId by remember { mutableStateOf(museAccounts.firstOrNull()?.id) }
    var description by remember(item.id) { mutableStateOf(item.description) }
    if (item.kind == "skill" && description.isBlank()) LaunchedEffect(item.id) {
        description = vm.catalogSkillDescription(item)
    }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(item.name, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(description.ifBlank { tr("No description.", "Tanpa deskripsi.") },
                    style = MaterialTheme.typography.bodySmall)
                if (item.kind == "mcp" && item.mcpUrl.isNotBlank())
                    Text("MCP: ${item.mcpTransport} · ${item.mcpUrl}", style = MaterialTheme.typography.labelSmall)
                Text(tr("Source: ", "Sumber: ") + item.source, style = MaterialTheme.typography.labelSmall)
                if (museAccounts.isEmpty()) Text(
                    tr("Add a Muse account to install.", "Tambah akun Muse untuk memasang."),
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error
                ) else {
                    val names = museAccounts.map { it.name.ifBlank { presetLabel(it.url) } }
                    val index = museAccounts.indexOfFirst { it.id == targetId }.coerceAtLeast(0)
                    Pick(tr("Install to", "Pasang ke"), names[index], names) { targetId = museAccounts[it].id }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = museAccounts.isNotEmpty(),
                onClick = { targetId?.let(install) }
            ) { Text(tr("Install", "Pasang")) }
        },
        dismissButton = { TextButton(dismiss) { Text(tr("Close", "Tutup")) } }
    )
}

private fun appLocaleHub(): Locale =
    if (app.musedesk.theme.Lang.indo) Locale("in", "ID") else Locale.ENGLISH
