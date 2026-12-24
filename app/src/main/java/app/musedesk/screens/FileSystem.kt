package app.musedesk.screens

import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalContext
import app.musedesk.DeskViewModel
import app.musedesk.R
import app.musedesk.chat.FsEntry
import app.musedesk.components.ActionRow
import app.musedesk.components.AppButton
import app.musedesk.components.ButtonKind
import app.musedesk.components.EmptyPanel
import app.musedesk.components.Feedback
import app.musedesk.components.FeedbackSheet
import app.musedesk.components.Pick
import app.musedesk.components.MenuAction
import app.musedesk.components.OverflowMenu
import app.musedesk.components.RoundAction
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.OutlinedTextField
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.style.TextOverflow
import app.musedesk.data.DeskState
import app.musedesk.data.presetLabel
import app.musedesk.theme.Dimens
import app.musedesk.theme.Hint
import app.musedesk.theme.Panel
import app.musedesk.theme.tr
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private fun sizeLabel(bytes: Long): String = when {
    bytes < 0 -> ""
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> "%.1f KB".format(bytes / 1024.0)
    else -> "%.1f MB".format(bytes / 1024.0 / 1024.0)
}

/** Alat > File sistem: isi penyimpanan akun Muse, unggah dari HP, unduh ke HP. */
@Composable
internal fun FileSystemPage(vm: DeskViewModel, state: DeskState, back: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val museAccounts = remember(state.accounts) { state.accounts.filter { it.isMuse } }
    var accountId by remember { mutableStateOf(museAccounts.firstOrNull()?.id) }
    var path by remember { mutableStateOf("") }
    var entries by remember { mutableStateOf<List<FsEntry>?>(null) }
    var loading by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf<String?>(null) }
    var progress by remember { mutableStateOf<Float?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var info by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableStateOf(0) }
    var editing by remember { mutableStateOf<FsEntry?>(null) }
    var editText by remember { mutableStateOf("") }
    var editLoading by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf<FsEntry?>(null) }
    var renameText by remember { mutableStateOf("") }
    var deleting by remember { mutableStateOf<FsEntry?>(null) }

    LaunchedEffect(accountId, path, reload) {
        val acc = accountId ?: return@LaunchedEffect
        loading = true; error = null
        runCatching { vm.fsList(acc, path) }
            .onSuccess { entries = it }
            .onFailure {
                entries = emptyList()
                error = tr("Could not read this folder: ", "Tidak bisa membaca folder ini: ") +
                    (it.message ?: it.javaClass.simpleName)
            }
        loading = false
    }

    val uploadLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris: List<Uri> ->
        val acc = accountId ?: return@rememberLauncherForActivityResult
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        scope.launch {
            for (uri in uris) {
                var name = "file"
                var size = -1L
                context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                        if (nameIdx >= 0) cursor.getString(nameIdx)?.let { name = it }
                        if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) size = cursor.getLong(sizeIdx)
                    }
                }
                busy = tr("Uploading $name…", "Mengunggah $name…"); progress = 0f
                val target = if (path.isBlank()) "workspace/user/files/$name" else "$path/$name"
                runCatching {
                    val input = context.contentResolver.openInputStream(uri)
                        ?: error("tidak bisa membuka file")
                    input.use { vm.fsUpload(acc, target, it, size) { p -> progress = p } }
                }.onSuccess {
                    info = tr("Uploaded $name to $target", "Terunggah $name ke $target")
                }.onFailure {
                    error = tr("Upload failed: ", "Unggah gagal: ") + (it.message ?: "")
                }
            }
            busy = null; progress = null; reload++
        }
    }

    ToolScaffold(tr("File system", "File sistem"), back) {
        if (museAccounts.isEmpty()) {
            EmptyPanel(
                tr("No Muse account", "Belum ada akun Muse"),
                tr("Add and sign in to a Muse account first.", "Tambah dan login akun Muse dulu.")
            )
            return@ToolScaffold
        }
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            val current = museAccounts.firstOrNull { it.id == accountId }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(current?.name?.ifBlank { presetLabel(current.url) } ?: "",
                        style = MaterialTheme.typography.titleSmall, maxLines = 1,
                        overflow = TextOverflow.Ellipsis)
                    Text(if (path.isBlank()) tr("Root folder", "Folder utama") else "/$path",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                OverflowMenu(listOfNotNull(
                    MenuAction(tr("Upload file", "Upload file")) {
                        if (busy == null) uploadLauncher.launch(arrayOf("*/*"))
                    },
                    *museAccounts.filter { it.id != accountId }.map { acc ->
                        MenuAction(tr("Switch to ", "Ganti ke ") +
                            acc.name.ifBlank { presetLabel(acc.url) }) {
                            accountId = acc.id; path = ""
                        }
                    }.toTypedArray(),
                    if (path.isNotBlank()) MenuAction(tr("Rename folder", "Ganti nama folder")) {
                        renaming = FsEntry(path.substringAfterLast('/'), path, true)
                        renameText = path.substringAfterLast('/')
                    } else null,
                    if (path.isNotBlank()) MenuAction(tr("Delete folder", "Hapus folder"),
                        danger = true) {
                        deleting = FsEntry(path.substringAfterLast('/'), path, true)
                    } else null
                ))
            }
            busy?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            progress?.let { LinearProgressIndicator(progress = { it }, Modifier.fillMaxWidth()) }
                AppButton(tr("Delete folder", "Hapus folder"), Modifier.weight(1f),
                    ButtonKind.TONAL) {
                    deleting = FsEntry(path.substringAfterLast('/'), path, true)
                }
            }
            if (path.isNotBlank()) ActionRow(
                R.drawable.line_back, "..",
                tr("Parent folder", "Folder di atasnya")
            ) { path = path.substringBeforeLast('/', "") }
            when {
                loading && entries == null -> EmptyPanel(
                    tr("Loading…", "Memuat…"),
                    tr("Reading the account file system.", "Membaca file sistem akun.")
                )
                entries.isNullOrEmpty() -> EmptyPanel(
                    tr("Empty folder", "Folder kosong"),
                    tr("Upload a file to put it here.", "Upload file untuk mengisinya.")
                )
                else -> entries!!.forEach { entry ->
                    Panel {
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 44.dp)
                                .clickable {
                                    if (entry.isDir) path = entry.path else {
                                        val acc = accountId ?: return@clickable
                                        editing = entry; editLoading = true; editText = ""
                                        scope.launch {
                                            runCatching { vm.fsReadText(acc, entry.path) }
                                                .onSuccess { editText = it }
                                                .onFailure {
                                                    error = tr("Could not open file: ",
                                                        "Tidak bisa membuka file: ") + (it.message ?: "")
                                                    editing = null
                                                }
                                            editLoading = false
                                        }
                                    }
                                },
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            if (entry.isDir) {
                                androidx.compose.material3.Icon(
                                    androidx.compose.ui.res.painterResource(R.drawable.line_folder),
                                    null, Modifier.heightIn(min = 26.dp),
                                    tint = MaterialTheme.colorScheme.onSurface
                                )
                            } else {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    androidx.compose.material3.Icon(
                                        androidx.compose.ui.res.painterResource(R.drawable.line_file),
                                        null, Modifier.heightIn(min = 24.dp),
                                        tint = MaterialTheme.colorScheme.onSurface
                                    )
                                    val ext = entry.name.substringAfterLast('.', "")
                                        .uppercase().take(4)
                                    if (ext.isNotBlank()) Text(ext,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                            Column(Modifier.weight(1f)) {
                                Text(entry.name, style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    if (entry.isDir) tr("Folder", "Folder") else listOf(
                                        entry.name.substringAfterLast('.', "").uppercase(),
                                        sizeLabel(entry.size)
                                    ).filter { it.isNotBlank() }.joinToString(" · "),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            OverflowMenu(listOfNotNull(
                                if (!entry.isDir) MenuAction(tr("Download", "Unduh")) {
                                    val acc = accountId ?: return@MenuAction
                                    scope.launch {
                                        busy = tr("Downloading ${entry.name}…",
                                            "Mengunduh ${entry.name}…")
                                        val target = File(context.getExternalFilesDir(null),
                                            "MuseDesk/${entry.name}")
                                        runCatching { vm.fsDownload(acc, entry, target) }
                                            .onSuccess {
                                                info = tr("Downloaded to ${target.path}",
                                                    "Terunduh ke ${target.path}")
                                            }
                                            .onFailure {
                                                error = tr("Download failed: ",
                                                    "Unduh gagal: ") + (it.message ?: "")
                                            }
                                        busy = null
                                    }
                                } else null,
                                MenuAction(tr("Rename", "Ganti nama")) {
                                    renaming = entry; renameText = entry.name
                                },
                                MenuAction(tr("Delete", "Hapus"), danger = true) {
                                    deleting = entry
                                }
                            ))
                        }
                    }
                }
            }
            editing?.let { entry ->
                androidx.compose.ui.window.Dialog(
                    onDismissRequest = { editing = null },
                    properties = androidx.compose.ui.window.DialogProperties(
                        usePlatformDefaultWidth = false)
                ) {
                    androidx.compose.material3.Surface(
                        Modifier.fillMaxWidth()
                            .fillMaxHeight(),
                        color = MaterialTheme.colorScheme.background
                    ) {
                        Column(
                            Modifier.padding(16.dp)
                                .fillMaxHeight(),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(entry.name, Modifier.weight(1f),
                                    style = MaterialTheme.typography.titleMedium,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                                RoundAction(R.drawable.line_close, tr("Close", "Tutup"),
                                    filled = false) { editing = null }
                            }
                            if (editLoading) Text(tr("Loading…", "Memuat…"),
                                style = MaterialTheme.typography.bodySmall)
                            OutlinedTextField(
                                value = editText, onValueChange = { editText = it },
                                modifier = Modifier.fillMaxWidth().weight(1f),
                                enabled = !editLoading,
                                textStyle = MaterialTheme.typography.bodySmall
                                    .copy(fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace)
                            )
                            AppButton(tr("Save", "Simpan"), Modifier.fillMaxWidth(),
                                enabled = !editLoading && busy == null) {
                                val acc = accountId ?: return@AppButton
                                scope.launch {
                                    busy = tr("Saving…", "Menyimpan…")
                                    runCatching { vm.fsWriteText(acc, entry.path, editText) }
                                        .onSuccess {
                                            info = tr("Saved ${entry.name}",
                                                "Tersimpan ${entry.name}")
                                            editing = null; reload++
                                        }
                                        .onFailure {
                                            error = tr("Save failed: ", "Simpan gagal: ") +
                                                (it.message ?: "")
                                        }
                                    busy = null
                                }
                            }
                        }
                    }
                }
            Hint(tr(
                "Tap a file to edit it. The download icon saves it to this phone. Uploads go to the open folder (root uploads land in workspace/user/files).",
                "Ketuk file untuk mengeditnya. Ikon unduh menyimpannya ke HP. Upload masuk ke folder yang sedang dibuka (di root masuk ke workspace/user/files)."
            ))
        }
    }

    renaming?.let { entry ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { renaming = null },
            title = { Text(tr("Rename", "Ganti nama")) },
            text = {
                OutlinedTextField(renameText, { renameText = it },
                    Modifier.fillMaxWidth(), singleLine = true)
            },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = {
                    val acc = accountId; val newName = renameText.trim()
                    renaming = null
                    if (acc != null && newName.isNotBlank() && !newName.contains('/')) {
                        val parent = entry.path.substringBeforeLast('/', "")
                        val target = if (parent.isBlank()) newName else "$parent/$newName"
                        scope.launch {
                            runCatching { vm.fsRename(acc, entry.path, target) }
                                .onSuccess {
                                    info = tr("Renamed to $newName", "Diganti jadi $newName")
                                    if (entry.isDir) path = target
                                    editing = null; reload++
                                }
                                .onFailure {
                                    error = tr("Rename failed: ", "Ganti nama gagal: ") +
                                        (it.message ?: "")
                                }
                        }
                    }
                }) { Text(tr("Save", "Simpan")) }
            },
            dismissButton = {
                androidx.compose.material3.TextButton({ renaming = null }) {
                    Text(tr("Cancel", "Batal"))
                }
            }
        )
    }
    deleting?.let { entry ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text(tr("Delete?", "Hapus?")) },
            text = { Text(entry.path) },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = {
                    val acc = accountId; deleting = null
                    if (acc != null) scope.launch {
                        runCatching { vm.fsDelete(acc, entry.path, entry.isDir) }
                            .onSuccess {
                                info = tr("Deleted ${entry.name}", "Terhapus ${entry.name}")
                                editing = null
                                if (entry.isDir) path = entry.path.substringBeforeLast('/', "")
                                reload++
                            }
                            .onFailure {
                                error = tr("Delete failed: ", "Hapus gagal: ") +
                                    (it.message ?: "")
                            }
                    }
                }) { Text(tr("Delete", "Hapus")) }
            },
            dismissButton = {
                androidx.compose.material3.TextButton({ deleting = null }) {
                    Text(tr("Cancel", "Batal"))
                }
            }
        )
    }
    error?.let {
        FeedbackSheet(Feedback.ERROR, tr("File system", "File sistem"), it, dismiss = { error = null })
    }
    info?.let {
        FeedbackSheet(Feedback.SUCCESS, tr("File system", "File sistem"), it, dismiss = { info = null })
    }
}
