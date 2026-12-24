package app.musedesk.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.musedesk.DeskViewModel
import app.musedesk.R
import app.musedesk.chat.Outgoing
import app.musedesk.components.AppButton
import app.musedesk.components.ButtonKind
import app.musedesk.components.Confirm
import app.musedesk.components.EditorBody
import app.musedesk.components.EmptyPanel
import app.musedesk.components.Field
import app.musedesk.components.FullEditor
import app.musedesk.components.MenuAction
import app.musedesk.components.ActionRow
import app.musedesk.components.RoundAction
import app.musedesk.components.ScreenList
import app.musedesk.data.Account
import app.musedesk.data.ChatGroup
import app.musedesk.data.DeskState
import app.musedesk.data.GroupMessage
import app.musedesk.data.presetLabel
import app.musedesk.theme.Dimens
import app.musedesk.theme.surfaceBorder
import app.musedesk.theme.surfaceColor
import app.musedesk.theme.tr
import app.musedesk.web.ChatMessage
import app.musedesk.web.GroupPhase

/** Daftar grup + ruang percakapan grup. Ganti Broadcast lama. */
@Composable
fun GroupChatPage(vm: DeskViewModel, state: DeskState, back: () -> Unit) {
    var openId by remember { mutableStateOf<String?>(null) }
    var creating by remember { mutableStateOf(false) }
    var editingMembers by remember { mutableStateOf<ChatGroup?>(null) }
    var renaming by remember { mutableStateOf<ChatGroup?>(null) }
    var deleting by remember { mutableStateOf<ChatGroup?>(null) }

    val open = state.groups.firstOrNull { it.id == openId }
    if (open != null) {
        GroupRoom(vm, state, open, back = { openId = null },
            manageMembers = { editingMembers = open })
    } else {
        GroupList(state, back,
            create = { creating = true },
            openGroup = { openId = it },
            manage = { editingMembers = it },
            rename = { renaming = it },
            delete = { deleting = it })
    }

    if (creating) GroupEditor(
        state, title = tr("New group", "Grup baru"),
        initialName = "", initialMembers = emptyList(),
        dismiss = { creating = false }
    ) { name, members -> openId = vm.createGroup(name, members); creating = false }

    editingMembers?.let { group ->
        GroupEditor(
            state, title = tr("Group members", "Anggota grup"),
            initialName = group.name, initialMembers = group.memberIds,
            dismiss = { editingMembers = null }
        ) { name, members ->
            vm.renameGroup(group.id, name)
            vm.setGroupMembers(group.id, members)
            editingMembers = null
        }
    }
    renaming?.let { group ->
        var name by remember(group.id) { mutableStateOf(group.name) }
        FullEditor({ renaming = null }, tr("Rename group", "Ganti nama grup"), {
            vm.renameGroup(group.id, name); renaming = null
        }, name.isNotBlank()) {
            EditorBody { app.musedesk.theme.Panel { Field(tr("Name", "Nama"), name) { name = it } } }
        }
    }
    deleting?.let { group ->
        Confirm(tr("Delete this group?", "Hapus grup ini?"), dismiss = { deleting = null }) {
            vm.deleteGroup(group.id); if (openId == group.id) openId = null; deleting = null
        }
    }
}

@Composable
private fun GroupList(
    state: DeskState, back: () -> Unit, create: () -> Unit, openGroup: (String) -> Unit,
    manage: (ChatGroup) -> Unit, rename: (ChatGroup) -> Unit, delete: (ChatGroup) -> Unit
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
                Text(tr("Group chat", "Group chat"), Modifier.weight(1f),
                    style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(Dimens.gap)) {
                AppButton(tr("New group", "Grup baru"), Modifier.fillMaxWidth(),
                    enabled = state.accounts.isNotEmpty(), onClick = create)
                if (state.groups.isEmpty()) EmptyPanel(
                    tr("No groups yet", "Belum ada grup"),
                    tr("Make a group, pick the Muse accounts, and chat with all of them at once.",
                        "Buat grup, pilih akun Muse, lalu ngobrol bareng semuanya sekaligus.")
                )
                state.groups.forEach { group ->
                    val names = group.memberIds
                        .mapNotNull { id -> state.accounts.firstOrNull { it.id == id } }
                        .joinToString(", ") { it.name.ifBlank { presetLabel(it.url) } }
                    ActionRow(
                        R.drawable.line_send,
                        group.name.ifBlank { tr("Group", "Grup") },
                        names.ifBlank { tr("no members", "belum ada anggota") },
                        menu = listOf(
                            MenuAction(tr("Members", "Anggota")) { manage(group) },
                            MenuAction(tr("Rename", "Ganti nama")) { rename(group) },
                            MenuAction(tr("Delete", "Hapus"), danger = true) { delete(group) }
                        )
                    ) { openGroup(group.id) }
                }
            }
        }
    }
}

@Composable
private fun GroupRoom(
    vm: DeskViewModel, state: DeskState, group: ChatGroup, back: () -> Unit, manageMembers: () -> Unit
) {
    val phases by vm.groupPhases.collectAsState()
    val running by vm.groupRunning.collectAsState()
    GroupRoom(
        group, group.memberIds.mapNotNull { id -> state.accounts.firstOrNull { it.id == id } },
        phases[group.id].orEmpty(), group.id in running, back, manageMembers, vm::mediaOf
    ) { text, files -> vm.sendGroupMessage(group.id, text, files) }
}

/** Isi ruang grup tanpa ViewModel, supaya bisa dirender sendiri di test. */
@Composable
internal fun GroupRoom(
    group: ChatGroup, members: List<Account>, groupPhases: Map<String, GroupPhase>, isRunning: Boolean,
    back: () -> Unit, manageMembers: () -> Unit, media: (String) -> MediaPort? = { null },
    send: (String, List<Outgoing>) -> Unit
) {
    BackHandler(onBack = back)
    var draft by remember(group.id) { mutableStateOf("") }
    var files by remember(group.id) { mutableStateOf(emptyList<Outgoing>()) }
    val list = rememberLazyListState()

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize()) {
            Row(
                Modifier.fillMaxWidth().padding(start = 4.dp, end = 6.dp).heightIn(min = Dimens.touch),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                RoundAction(R.drawable.line_back, tr("Back", "Kembali"), onClick = back)
                Column(Modifier.weight(1f)) {
                    Text(group.name.ifBlank { tr("Group", "Grup") },
                        style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(members.joinToString(", ") { it.name.ifBlank { presetLabel(it.url) } }
                        .ifBlank { tr("no members", "belum ada anggota") },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                RoundAction(R.drawable.line_inbox, tr("Members", "Anggota"), onClick = manageMembers)
            }

            Box(Modifier.weight(1f).fillMaxWidth()) {
                if (group.messages.isEmpty()) Box(
                    Modifier.fillMaxSize().padding(Dimens.screen), Alignment.Center
                ) {
                    EmptyPanel(
                        tr("Say hello", "Mulai ngobrol"),
                        tr("Your message goes to every member; each replies with its own name.",
                            "Pesanmu masuk ke semua anggota; tiap akun membalas dengan namanya sendiri.")
                    )
                } else LazyColumn(
                    Modifier.fillMaxSize(), state = list, reverseLayout = true,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.Bottom)
                ) {
                    // Indikator "menulis…" per akun di paling bawah (paling atas daftar terbalik).
                    members.forEach { account ->
                        val status = phaseText(groupPhases[account.id]) ?: return@forEach
                        item(key = "typing-${account.id}") {
                            GroupBubble(
                                account.name.ifBlank { presetLabel(account.url) },
                                status, mine = false, faded = true
                            )
                        }
                    }
                    items(group.messages.size, key = { group.messages[group.messages.size - 1 - it].id }) { back ->
                        val msg = group.messages[group.messages.size - 1 - back]
                        GroupBubble(
                            if (msg.fromUser) tr("You", "Kamu") else msg.senderName,
                            msg.text, mine = msg.fromUser, failed = msg.failed, files = msg.files,
                            media = remember(msg.senderId) { if (msg.fromUser) null else media(msg.senderId) }
                        )
                    }
                }
            }

            Composer(
                draft, files,
                when {
                    members.isEmpty() -> tr("Add members first", "Tambah anggota dulu")
                    isRunning -> tr("Members are replying…", "Anggota lagi membalas…")
                    else -> tr("Message the group", "Tulis ke grup")
                },
                members.isNotEmpty(), { draft = it }, { files = it }, writable = members.isNotEmpty()
            ) {
                send(draft.trim(), files); draft = ""; files = emptyList()
            }
        }
    }
}

/** null = akun ini tidak sedang mengerjakan apa-apa. */
private fun phaseText(phase: GroupPhase?): String? = when (phase) {
    GroupPhase.CONNECTING -> tr("connecting…", "menyambung…")
    GroupPhase.SENDING -> tr("sending…", "mengirim…")
    GroupPhase.WAITING -> tr("typing…", "lagi menulis…")
    GroupPhase.RETRYING -> tr("not through yet, trying once more…", "belum tembus, dicoba sekali lagi…")
    GroupPhase.DONE, GroupPhase.FAILED, null -> null
}

@Composable
private fun GroupBubble(
    sender: String, text: String, mine: Boolean, faded: Boolean = false, failed: Boolean = false,
    files: List<app.musedesk.data.MediaItem> = emptyList(), media: MediaPort? = null
) {
    val palette = MaterialTheme.colorScheme
    Box(Modifier.fillMaxWidth(), if (mine) Alignment.CenterEnd else Alignment.CenterStart) {
        Surface(
            Modifier.widthIn(max = 320.dp),
            shape = MaterialTheme.shapes.large,
            color = if (mine) palette.tertiary else surfaceColor(),
            contentColor = (if (mine) palette.onTertiary else palette.onSurface).copy(alpha = if (faded) 0.6f else 1f),
            border = if (mine) null else surfaceBorder()
        ) {
            Column(Modifier.padding(horizontal = 14.dp, vertical = 8.dp), Arrangement.spacedBy(2.dp)) {
                if (!mine) Text(
                    sender.ifBlank { tr("Account", "Akun") },
                    style = MaterialTheme.typography.labelMedium,
                    color = if (failed) palette.error else palette.tertiary
                )
                if (text.isNotBlank()) Text(
                    remember(text) { richText(text) },
                    style = MaterialTheme.typography.bodyLarge,
                    color = if (failed) palette.error else Color.Unspecified
                )
                files.forEach { MediaCard(it, media) }
            }
        }
    }
}

@Composable
private fun GroupEditor(
    state: DeskState, title: String, initialName: String, initialMembers: List<String>,
    dismiss: () -> Unit, save: (String, List<String>) -> Unit
) {
    var name by remember { mutableStateOf(initialName) }
    val selected = remember { mutableStateListOf<String>().apply { addAll(initialMembers) } }
    FullEditor(dismiss, title, { save(name, selected.toList()) },
        name.isNotBlank() && selected.isNotEmpty()) {
        EditorBody {
            app.musedesk.theme.Panel { Field(tr("Group name", "Nama grup"), name) { name = it } }
            app.musedesk.theme.Heading(tr("Members", "Anggota"))
            app.musedesk.theme.Panel {
                state.accounts.forEach { account ->
                    MemberRow(account, account.id in selected) {
                        if (it) selected.add(account.id) else selected.remove(account.id)
                    }
                }
            }
        }
    }
}

@Composable
private fun MemberRow(account: Account, checked: Boolean, onToggle: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp).toggleable(
            value = checked, role = androidx.compose.ui.semantics.Role.Checkbox
        ) { onToggle(!checked) },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        AccountAvatar(account, 36)
        Column(Modifier.weight(1f)) {
            Text(account.name.ifBlank { presetLabel(account.url) },
                style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(account.host, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        androidx.compose.material3.Checkbox(checked, onCheckedChange = null)
    }
}
