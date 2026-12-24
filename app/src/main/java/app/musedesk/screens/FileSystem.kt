package app.musedesk.screens

import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.ui.platform.LocalContext
import app.musedesk.DeskViewModel
import app.musedesk.R
import app.musedesk.chat.FsEntry
import app.musedesk.components.ActionRow
import app.musedesk.components.AppButton
import app.musedesk.components.EmptyPanel
import app.musedesk.components.Feedback
import app.musedesk.components.FeedbackSheet
import app.musedesk.components.Pick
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
        Column(verticalArrangement = Arrangement.spacedBy(Dimens.section)) {
            Panel {
                val names = museAccounts.map { it.name.ifBlank { presetLabel(it.url) } }
                val index = museAccounts.indexOfFirst { it.id == accountId }.coerceAtLeast(0)
                Pick(tr("Account", "Akun"), names[index], names) {
                    accountId = museAccounts[it].id; path = ""
                }
                Hint(
                    if (path.isBlank()) tr("Root folder", "Folder utama") else "/$path"
                )
                AppButton(
                    tr("Upload file", "Upload file"),
                    enabled = busy == null,
                    modifier = Modifier.fillMaxWidth()
                ) { uploadLauncher.launch(arrayOf("*/*")) }
                busy?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                progress?.let { LinearProgressIndicator(progress = { it }, Modifier.fillMaxWidth()) }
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
                    ActionRow(
                        if (entry.isDir) R.drawable.line_inbox else R.drawable.line_file,
                        entry.name,
                        if (entry.isDir) tr("Folder", "Folder")
                        else listOf(sizeLabel(entry.size), entry.modified.take(16))
                            .filter { it.isNotBlank() }.joinToString(" · ")
                    ) {
                        if (entry.isDir) {
                            path = entry.path
                        } else {
                            val acc = accountId ?: return@ActionRow
                            scope.launch {
                                busy = tr("Downloading ${entry.name}…", "Mengunduh ${entry.name}…")
                                val target = File(
                                    context.getExternalFilesDir(null), "MuseDesk/${entry.name}"
                                )
                                runCatching { vm.fsDownload(acc, entry, target) }
                                    .onSuccess {
                                        info = tr("Downloaded to ${target.path}",
                                            "Terunduh ke ${target.path}")
                                    }
                                    .onFailure {
                                        error = tr("Download failed: ", "Unduh gagal: ") +
                                            (it.message ?: "")
                                    }
                                busy = null
                            }
                        }
                    }
                }
            }
            Hint(tr(
                "Tap a file to download it to this phone. Uploads go to the open folder (root uploads land in workspace/user/files).",
                "Ketuk file untuk mengunduhnya ke HP. Upload masuk ke folder yang sedang dibuka (di root masuk ke workspace/user/files)."
            ))
        }
    }

    error?.let {
        FeedbackSheet(Feedback.ERROR, tr("File system", "File sistem"), it, dismiss = { error = null })
    }
    info?.let {
        FeedbackSheet(Feedback.SUCCESS, tr("File system", "File sistem"), it, dismiss = { info = null })
    }
}
