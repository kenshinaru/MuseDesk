package app.musedesk.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.musedesk.DeskViewModel
import app.musedesk.R
import app.musedesk.components.ActionRow
import app.musedesk.components.AppButton
import app.musedesk.components.ButtonRow
import app.musedesk.components.ButtonSpec
import app.musedesk.components.Confirm
import app.musedesk.components.EditorBody
import app.musedesk.components.EmptyPanel
import app.musedesk.components.Feedback
import app.musedesk.components.FeedbackSheet
import app.musedesk.components.Field
import app.musedesk.components.FullEditor
import app.musedesk.components.MenuAction
import app.musedesk.components.Pick
import app.musedesk.components.RoundAction
import app.musedesk.components.ScreenList
import app.musedesk.components.Toggle
import app.musedesk.data.Account
import app.musedesk.data.ContextCard
import app.musedesk.data.DeskState
import app.musedesk.data.SharedExtension
import app.musedesk.data.presetLabel
import app.musedesk.theme.Dimens
import app.musedesk.theme.Heading
import app.musedesk.theme.Hint
import app.musedesk.theme.Panel
import app.musedesk.theme.tr
import kotlinx.coroutines.launch

private enum class ToolPage { MENU, GROUP, HANDOFF, CARDS, EXTENSIONS, INJECT, USAGE, FILES }

@Composable
fun ToolsScreen(vm: DeskViewModel, state: DeskState, openStage: (String) -> Unit) {
    var page by remember { mutableStateOf(ToolPage.MENU) }
    when (page) {
        ToolPage.MENU -> ScreenList {
            item { PageHeader(tr("Tools", "Alat")) }
            item {
                Column(verticalArrangement = Arrangement.spacedBy(Dimens.gap)) {
                    ActionRow(
                        R.drawable.line_send,
                        tr("Group chat", "Group chat"),
                        tr("A WhatsApp-style group with your Muse accounts",
                            "Grup ala WhatsApp bareng akun Muse kamu"),
                        active = state.accounts.size > 1
                    ) { page = ToolPage.GROUP }
                    ActionRow(
                        R.drawable.line_next,
                        tr("Context handoff", "Context handoff"),
                        tr("Carry a conversation to another account",
                            "Pindahkan percakapan ke akun lain")
                    ) { page = ToolPage.HANDOFF }
                    ActionRow(
                        R.drawable.line_inbox,
                        tr("Context cards", "Context card"),
                        tr("${state.cards.size} saved cards", "${state.cards.size} kartu tersimpan")
                    ) { page = ToolPage.CARDS }
                    ActionRow(
                        R.drawable.line_api,
                        tr("Skills & MCP Hub", "Skills & MCP Hub"),
                        tr("${state.extensions.size} shared items",
                            "${state.extensions.size} item bersama")
                    ) { page = ToolPage.EXTENSIONS }
                    ActionRow(
                        R.drawable.line_api,
                        tr("Inject Token", "Suntik Token"),
                        tr("Top up Muse tokens via in-app QRIS",
                            "Isi token Muse lewat QRIS di dalam aplikasi"),
                        active = state.accounts.any { it.isMuse }
                    ) { page = ToolPage.INJECT }
                    ActionRow(
                        R.drawable.line_file,
                        tr("File system", "File sistem"),
                        tr("Browse and upload files in your Muse account",
                            "Lihat dan upload file di akun Muse kamu"),
                        active = state.accounts.any { it.isMuse }
                    ) { page = ToolPage.FILES }
                    ActionRow(
                        R.drawable.line_logs,
                        tr("Usage statistics", "Statistik pemakaian"),
                        tr("Turns and token estimates per account",
                            "Turn dan estimasi token per akun")
                    ) { page = ToolPage.USAGE }
                }
            }
            if (state.accounts.isEmpty()) item {
                EmptyPanel(
                    tr("Add an account first", "Tambah akun dulu"),
                    tr("Tools work on your signed-in accounts.",
                        "Alat bekerja pada akun yang sudah login.")
                )
            }
        }
        ToolPage.GROUP -> GroupChatPage(vm, state) { page = ToolPage.MENU }
        ToolPage.HANDOFF -> HandoffPage(vm, state, openStage) { page = ToolPage.MENU }
        ToolPage.CARDS -> CardsPage(vm, state) { page = ToolPage.MENU }
        ToolPage.EXTENSIONS -> ExtensionsPage(vm, state) { page = ToolPage.MENU }
        ToolPage.INJECT -> InjectPage(vm, state) { page = ToolPage.MENU }
        ToolPage.USAGE -> UsagePage(vm, state) { page = ToolPage.MENU }
        ToolPage.FILES -> FileSystemPage(vm, state) { page = ToolPage.MENU }
    }
}

@Composable
internal fun ToolScaffold(
    title: String,
    back: () -> Unit,
    content: @Composable () -> Unit
) {
    BackHandler(onBack = back)
    ScreenList {
        item {
            Row(
                Modifier.fillMaxWidth().heightIn(min = Dimens.touch),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                RoundAction(R.drawable.line_back, tr("Back to Tools", "Kembali ke Alat"), onClick = back)
                Text(
                    title, Modifier.weight(1f),
                    style = MaterialTheme.typography.titleLarge,
                    maxLines = 1, overflow = TextOverflow.Ellipsis
                )
            }
        }
        item { content() }
    }
}

@Composable
private fun AccountCheckList(
    accounts: List<Account>,
    selected: MutableList<String>
) {
    Panel {
        accounts.forEach { account ->
            val checked = account.id in selected
            Row(
                Modifier.fillMaxWidth().heightIn(min = 52.dp).toggleable(
                    checked, role = Role.Checkbox
                ) { if (it) selected.add(account.id) else selected.remove(account.id) },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                AccountAvatar(account, 36)
                Column(Modifier.weight(1f)) {
                    Text(account.name.ifBlank { presetLabel(account.url) },
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(account.host, style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Checkbox(checked, onCheckedChange = null)
            }
        }
    }
}

@Composable
private fun HandoffPage(
    vm: DeskViewModel, state: DeskState,
    openStage: (String) -> Unit, back: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var sourceId by remember { mutableStateOf(state.activeAccountId ?: state.accounts.firstOrNull()?.id) }
    var targetId by remember {
        mutableStateOf(state.accounts.firstOrNull { it.id != sourceId }?.id)
    }
    var autoSend by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<String?>(null) }
    var preview by remember { mutableStateOf("") }

    fun accountPicker(label: String, currentId: String?, set: (String) -> Unit): @Composable () -> Unit = {
        val names = state.accounts.map { it.name.ifBlank { presetLabel(it.url) } }
        val index = state.accounts.indexOfFirst { it.id == currentId }.coerceAtLeast(0)
        if (names.isNotEmpty()) Pick(label, names[index], names) { set(state.accounts[it].id) }
    }

    ToolScaffold(tr("Context handoff", "Context handoff"), back) {
        Column(verticalArrangement = Arrangement.spacedBy(Dimens.section)) {
            Panel {
                accountPicker(tr("From", "Dari"), sourceId) { sourceId = it }.invoke()
                accountPicker(tr("To", "Ke"), targetId) { targetId = it }.invoke()
                Toggle(tr("Send automatically", "Kirim otomatis"), autoSend) { autoSend = it }
                Hint(tr(
                    "Takes the last 6 messages (max 2400 characters) from the source chat and inserts them into the target composer.",
                    "Mengambil 6 pesan terakhir (maks. 2400 karakter) dari chat sumber dan memasukkannya ke composer tujuan."
                ))
            }
            if (preview.isNotBlank()) Panel(tr("Preview", "Pratinjau")) {
                Text(preview, style = MaterialTheme.typography.bodySmall)
            }
            AppButton(
                if (busy) tr("Working…", "Bekerja…") else tr("Hand off context", "Pindahkan konteks"),
                onClick = {
                    val source = state.accounts.firstOrNull { it.id == sourceId }
                    val target = state.accounts.firstOrNull { it.id == targetId }
                    if (source == null || target == null || source.id == target.id) {
                        result = tr("Pick two different accounts.", "Pilih dua akun yang berbeda.")
                        return@AppButton
                    }
                    busy = true
                    scope.launch {
                        val messages = vm.automation.extractConversation(
                            source, 6, 2400, state.settings.maxActiveAccounts,
                            setOf(source.id, target.id)
                        )
                        if (messages.isEmpty()) {
                            busy = false
                            result = tr(
                                "No conversation found on the source account. Open it and check the chat is visible.",
                                "Percakapan tidak ditemukan di akun sumber. Buka akunnya dan pastikan chat terlihat."
                            )
                            return@launch
                        }
                        val text = tr(
                            "Context from another conversation:\n\n",
                            "Konteks dari percakapan lain:\n\n"
                        ) + vm.automation.formatConversation(messages)
                        preview = text
                        val sent = vm.automation.sendToAccount(
                            target, text, autoSend,
                            state.settings.maxActiveAccounts,
                            setOf(source.id, target.id)
                        )
                        busy = false
                        result = if (sent.ok) tr(
                            "Context inserted into ${target.name.ifBlank { presetLabel(target.url) }}.",
                            "Konteks dimasukkan ke ${target.name.ifBlank { presetLabel(target.url) }}."
                        ) else sent.error
                        if (sent.ok && !autoSend) openStage(target.id)
                    }
                },
                enabled = !busy && state.accounts.size >= 2,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
    result?.let {
        FeedbackSheet(Feedback.SUCCESS, tr("Handoff", "Handoff"), it, dismiss = { result = null })
    }
}

@Composable
private fun CardsPage(vm: DeskViewModel, state: DeskState, back: () -> Unit) {
    val scope = rememberCoroutineScope()
    var editing by remember { mutableStateOf<ContextCard?>(null) }
    var deleting by remember { mutableStateOf<ContextCard?>(null) }
    var injectTarget by remember { mutableStateOf<ContextCard?>(null) }
    var result by remember { mutableStateOf<String?>(null) }

    ToolScaffold(tr("Context cards", "Context card"), back) {
        Column(verticalArrangement = Arrangement.spacedBy(Dimens.gap)) {
            AppButton(
                tr("Add card", "Tambah kartu"),
                onClick = { editing = ContextCard() },
                modifier = Modifier.fillMaxWidth()
            )
            if (state.cards.isEmpty()) EmptyPanel(
                tr("No cards yet", "Belum ada kartu"),
                tr("Save profile, project, or style text and inject it into any account.",
                    "Simpan teks profil, proyek, atau gaya, lalu suntikkan ke akun mana pun.")
            )
            state.cards.forEach { card ->
                ActionRow(
                    R.drawable.line_inbox,
                    card.title.ifBlank { tr("Untitled", "Tanpa judul") },
                    card.category + " · " + card.content.take(80),
                    menu = listOf(
                        MenuAction(tr("Inject to account", "Suntik ke akun")) { injectTarget = card },
                        MenuAction(tr("Edit", "Ubah")) { editing = card },
                        MenuAction(tr("Delete", "Hapus"), danger = true) { deleting = card }
                    )
                ) { editing = card }
            }
        }
    }

    editing?.let { card ->
        var draft by remember(card.id) { mutableStateOf(card) }
        FullEditor({ editing = null }, tr("Context card", "Context card"), {
            vm.saveCard(draft); editing = null
        }, draft.content.isNotBlank()) {
            EditorBody {
                Panel {
                    Field(tr("Title", "Judul"), draft.title) { draft = draft.copy(title = it) }
                    val categories = listOf("profile", "project", "style", "custom")
                    Pick(
                        tr("Category", "Kategori"), draft.category, categories
                    ) { draft = draft.copy(category = categories[it]) }
                    Field(tr("Content", "Isi"), draft.content, multi = true) {
                        draft = draft.copy(content = it)
                    }
                }
            }
        }
    }
    deleting?.let { card ->
        Confirm(tr("Delete card?", "Hapus kartu?"), dismiss = { deleting = null }) {
            vm.deleteCard(card.id); deleting = null
        }
    }
    injectTarget?.let { card ->
        var targetId by remember { mutableStateOf(state.activeAccountId ?: state.accounts.firstOrNull()?.id) }
        var autoSend by remember { mutableStateOf(false) }
        FullEditor({ injectTarget = null }, tr("Inject card", "Suntik kartu"), {
            val target = state.accounts.firstOrNull { it.id == targetId }
            injectTarget = null
            if (target != null) scope.launch {
                val sent = vm.automation.sendToAccount(
                    target, card.content, autoSend,
                    state.settings.maxActiveAccounts, setOf(target.id)
                )
                result = if (sent.ok) tr("Card injected.", "Kartu tersuntik.") else sent.error
            }
        }, targetId != null) {
            EditorBody {
                Panel {
                    val names = state.accounts.map { it.name.ifBlank { presetLabel(it.url) } }
                    val index = state.accounts.indexOfFirst { it.id == targetId }.coerceAtLeast(0)
                    if (names.isNotEmpty()) Pick(tr("Account", "Akun"), names[index], names) {
                        targetId = state.accounts[it].id
                    }
                    Toggle(tr("Send automatically", "Kirim otomatis"), autoSend) { autoSend = it }
                    Hint(card.content.take(300))
                }
            }
        }
    }
    result?.let {
        FeedbackSheet(Feedback.SUCCESS, tr("Context card", "Context card"), it,
            dismiss = { result = null })
    }
}

@Composable
private fun ExtensionsPage(vm: DeskViewModel, state: DeskState, back: () -> Unit) {
    val scope = rememberCoroutineScope()
    var editing by remember { mutableStateOf<SharedExtension?>(null) }
    var deleting by remember { mutableStateOf<SharedExtension?>(null) }
    var result by remember { mutableStateOf<String?>(null) }
    var browsing by remember { mutableStateOf(false) }
    if (browsing) { HubBrowser(vm, state) { browsing = false }; return }

    fun syncToAll(ext: SharedExtension) {
        scope.launch {
            val targets = state.accounts.filter { it.isMuse }
            if (targets.isEmpty()) {
                result = tr("No Muse account found.", "Tidak ada akun Muse.")
                return@launch
            }
            val prompt = app.musedesk.web.ExtensionPrompts.syncPrompt(
                ext, state.settings.appearance.indonesian
            )
            val results = vm.automation.broadcast(
                targets, prompt, true, state.settings.maxActiveAccounts
            )
            results.filter { it.ok }.forEach {
                vm.markExtensionsInstalled(listOf(ext.id), it.accountId)
            }
            result = results.joinToString("\n") { r ->
                val name = targets.firstOrNull { it.id == r.accountId }?.name ?: r.accountId
                if (r.ok) "✓ $name" else "✗ $name — ${r.error}"
            }
        }
    }

    ToolScaffold(tr("Skills & MCP Hub", "Skills & MCP Hub"), back) {
        Column(verticalArrangement = Arrangement.spacedBy(Dimens.gap)) {
            Hint(tr(
                "Shared Skills and MCP servers. Syncing sends an install prompt to the target Muse account; verify in that account afterwards.",
                "Skills dan server MCP bersama. Sinkronisasi mengirim prompt instalasi ke akun Muse tujuan; verifikasi di akun itu setelahnya."
            ))
            AppButton(
                tr("Browse public catalog", "Jelajahi katalog publik"),
                onClick = { browsing = true },
                modifier = Modifier.fillMaxWidth()
            )
            AppButton(
                tr("Add item manually", "Tambah item manual"),
                onClick = { editing = SharedExtension() },
                kind = app.musedesk.components.ButtonKind.TONAL,
                modifier = Modifier.fillMaxWidth()
            )
            val museAccounts = state.accounts.filter { it.isMuse }
            if (museAccounts.isNotEmpty()) {
                var auditId by remember { mutableStateOf(museAccounts.first().id) }
                Panel(tr("Audit an account", "Audit akun")) {
                    val names = museAccounts.map { it.name.ifBlank { presetLabel(it.url) } }
                    val index = museAccounts.indexOfFirst { it.id == auditId }.coerceAtLeast(0)
                    Pick(tr("Muse account", "Akun Muse"), names[index], names) {
                        auditId = museAccounts[it].id
                    }
                    ButtonRow(
                        ButtonSpec(
                            tr("Send audit prompt", "Kirim prompt audit"),
                            onClick = {
                                val account = museAccounts.first { it.id == auditId }
                                scope.launch {
                                    val sent = vm.automation.auditExtensions(
                                        account,
                                        state.settings.appearance.indonesian,
                                        state.settings.maxActiveAccounts,
                                        setOf(account.id)
                                    )
                                    result = if (sent.ok) tr(
                                        "Audit prompt sent. Wait for Muse to reply, then tap Import from reply.",
                                        "Prompt audit terkirim. Tunggu Muse membalas, lalu ketuk Impor dari balasan."
                                    ) else sent.error
                                }
                            }
                        ),
                        ButtonSpec(
                            tr("Import from reply", "Impor dari balasan"),
                            onClick = {
                                val account = museAccounts.first { it.id == auditId }
                                scope.launch {
                                    val imported = vm.automation.importExtensionsFromReply(
                                        account,
                                        state.settings.maxActiveAccounts,
                                        setOf(account.id)
                                    )
                                    result = if (imported.isEmpty()) tr(
                                        "No valid JSON found in the last reply yet.",
                                        "Belum ada JSON valid di balasan terakhir."
                                    ) else {
                                        vm.upsertExtensions(imported)
                                        tr(
                                            "Imported ${imported.size} items from ${account.name}.",
                                            "Mengimpor ${imported.size} item dari ${account.name}."
                                        )
                                    }
                                }
                            }
                        )
                    )
                    if (state.extensions.isNotEmpty()) AppButton(
                        tr("Sync all missing to this account", "Sync semua yang belum ada ke akun ini"),
                        onClick = {
                            val account = museAccounts.first { it.id == auditId }
                            val pending = state.extensions.filter {
                                account.id !in it.installedAccountIds
                            }
                            if (pending.isEmpty()) {
                                result = tr(
                                    "Everything is already marked installed on this account.",
                                    "Semua sudah ditandai terpasang di akun ini."
                                )
                                return@AppButton
                            }
                            scope.launch {
                                val prompt = app.musedesk.web.ExtensionPrompts.batchSyncPrompt(
                                    pending, state.settings.appearance.indonesian
                                )
                                val sent = vm.automation.sendToAccount(
                                    account, prompt, true,
                                    state.settings.maxActiveAccounts, setOf(account.id)
                                )
                                if (sent.ok) vm.markExtensionsInstalled(
                                    pending.map { it.id }, account.id
                                )
                                result = if (sent.ok) tr(
                                    "Batch sync sent (${pending.size} items). Verify in the account.",
                                    "Sync batch terkirim (${pending.size} item). Verifikasi di akunnya."
                                ) else sent.error
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
            if (state.extensions.isEmpty()) EmptyPanel(
                tr("Nothing shared yet", "Belum ada item bersama"),
                tr("Add a Skill (SKILL.md content) or an MCP server, then sync it to other accounts.",
                    "Tambah Skill (isi SKILL.md) atau server MCP, lalu sinkronkan ke akun lain.")
            )
            state.extensions.forEach { ext ->
                ActionRow(
                    R.drawable.line_api,
                    ext.name.ifBlank { tr("Untitled", "Tanpa judul") },
                    ext.kind.uppercase() + " · " +
                        tr("installed on ${ext.installedAccountIds.size}",
                            "terpasang di ${ext.installedAccountIds.size}") +
                        " · " + ext.description.take(60),
                    menu = listOf(
                        MenuAction(tr("Sync to Muse accounts", "Sinkron ke akun Muse")) { syncToAll(ext) },
                        MenuAction(tr("Edit", "Ubah")) { editing = ext },
                        MenuAction(tr("Delete", "Hapus"), danger = true) { deleting = ext }
                    )
                ) { editing = ext }
            }
        }
    }

    editing?.let { ext ->
        var draft by remember(ext.id) { mutableStateOf(ext) }
        FullEditor({ editing = null }, tr("Shared item", "Item bersama"), {
            vm.saveExtension(draft); editing = null
        }, draft.name.isNotBlank()) {
            EditorBody {
                Panel {
                    Pick(
                        tr("Kind", "Jenis"),
                        if (draft.kind == "mcp") "MCP" else "Skill",
                        listOf("Skill", "MCP")
                    ) { draft = draft.copy(kind = if (it == 1) "mcp" else "skill") }
                    Field(tr("Name", "Nama"), draft.name) { draft = draft.copy(name = it) }
                    Field(tr("Description", "Deskripsi"), draft.description, multi = true) {
                        draft = draft.copy(description = it)
                    }
                    if (draft.kind == "mcp") {
                        Field("MCP URL", draft.mcpUrl) { draft = draft.copy(mcpUrl = it.trim()) }
                        val transports = listOf("streamable-http", "sse", "stdio")
                        Pick("Transport", draft.mcpTransport, transports) {
                            draft = draft.copy(mcpTransport = transports[it])
                        }
                        val auths = listOf("none", "oauth", "api-key")
                        Pick("Auth", draft.mcpAuth, auths) {
                            draft = draft.copy(mcpAuth = auths[it])
                        }
                    } else {
                        Field("SKILL.md", draft.skillContent, multi = true) {
                            draft = draft.copy(skillContent = it)
                        }
                    }
                }
            }
        }
    }
    deleting?.let { ext ->
        Confirm(tr("Delete item?", "Hapus item?"), dismiss = { deleting = null }) {
            vm.deleteExtension(ext.id); deleting = null
        }
    }
    result?.let {
        FeedbackSheet(Feedback.SUCCESS, tr("Sync", "Sinkronisasi"), it, dismiss = { result = null })
    }
}
