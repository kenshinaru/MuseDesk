package app.musedesk.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import app.musedesk.DeskViewModel
import app.musedesk.components.AccentPicker
import app.musedesk.components.AppButton
import app.musedesk.components.ButtonKind
import app.musedesk.components.ButtonRow
import app.musedesk.components.ButtonSpec
import app.musedesk.components.DeskLogo
import app.musedesk.components.Field
import app.musedesk.components.PersonalizeControls
import app.musedesk.components.Pick
import app.musedesk.components.ScreenList
import app.musedesk.components.ThemePicker
import app.musedesk.components.Toggle
import app.musedesk.data.DeskState
import app.musedesk.data.pinHash
import app.musedesk.theme.Dimens
import app.musedesk.theme.Heading
import app.musedesk.theme.Hint
import app.musedesk.theme.Panel
import app.musedesk.theme.tr

@Composable
fun SettingsScreen(
    vm: DeskViewModel,
    state: DeskState,
    exportConfig: () -> Unit,
    importConfig: () -> Unit
) {
    val settings = state.settings
    val appearance = settings.appearance
    var pinDraft by remember { mutableStateOf("") }
    var pinMessage by remember { mutableStateOf("") }

    ScreenList {
        item { PageHeader(tr("Settings", "Pengaturan")) }
        item {
            Panel(tr("Appearance", "Tampilan")) {
                ThemePicker(appearance.themeMode) { mode ->
                    vm.updateSettings { it.copy(appearance = it.appearance.copy(themeMode = mode)) }
                }
                AccentPicker(appearance.accent) { accent ->
                    vm.updateSettings { it.copy(appearance = it.appearance.copy(accent = accent)) }
                }
                PersonalizeControls(
                    appearance = appearance,
                    onFont = { system ->
                        vm.updateSettings { it.copy(appearance = it.appearance.copy(systemFont = system)) }
                    },
                    onShape = { shape ->
                        vm.updateSettings { it.copy(appearance = it.appearance.copy(cardShape = shape)) }
                    },
                    onScale = { scale ->
                        vm.updateSettings { it.copy(appearance = it.appearance.copy(textScale = scale)) }
                    },
                    onLanguage = { language ->
                        vm.updateSettings { it.copy(appearance = it.appearance.copy(language = language)) }
                    }
                )
            }
        }
        item {
            Panel(tr("Notifications", "Notifikasi")) {
                Toggle(
                    tr("Notify when reply finishes", "Notifikasi saat balasan selesai"),
                    settings.notifyOnReplyComplete
                ) { vm.updateSettings { s -> s.copy(notifyOnReplyComplete = it) } }
            }
        }
        item {
            Panel(tr("Privacy lock", "Kunci privasi")) {
                if (settings.pinHash.isBlank()) {
                    Field(tr("New PIN (min. 4 digits)", "PIN baru (min. 4 digit)"),
                        pinDraft, secret = true) { pinDraft = it.filter { c -> c.isDigit() } }
                    AppButton(tr("Set PIN", "Pasang PIN"), Modifier.fillMaxWidth()) {
                        if (pinDraft.length >= 4) {
                            vm.updateSettings { it.copy(pinHash = pinHash(pinDraft)) }
                            pinDraft = ""
                            pinMessage = tr("PIN set.", "PIN terpasang.")
                        } else pinMessage = tr("PIN too short.", "PIN terlalu pendek.")
                    }
                } else {
                    Hint(tr("PIN is set. The app locks on launch.",
                        "PIN terpasang. Aplikasi terkunci saat dibuka."))
                    ButtonRow(
                        ButtonSpec(tr("Lock now", "Kunci sekarang")) { vm.lock() },
                        ButtonSpec(tr("Remove PIN", "Hapus PIN"), ButtonKind.TONAL) {
                            vm.updateSettings { it.copy(pinHash = "") }
                            pinMessage = tr("PIN removed.", "PIN dihapus.")
                        }
                    )
                }
                if (pinMessage.isNotBlank()) Hint(pinMessage)
            }
        }
        item {
            Panel(tr("Backup", "Cadangan")) {
                Hint(tr(
                    "Exports accounts, cards, extensions, and settings as JSON. Login sessions stay on this device and are not exported.",
                    "Mengekspor akun, kartu, ekstensi, dan pengaturan sebagai JSON. Sesi login tetap di HP ini dan tidak ikut diekspor."
                ))
                ButtonRow(
                    ButtonSpec(tr("Export", "Ekspor"), onClick = exportConfig),
                    ButtonSpec(tr("Import", "Impor"), ButtonKind.TONAL, onClick = importConfig)
                )
            }
        }
        item {
            Panel(tr("About", "Tentang")) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    DeskLogo(44, app.musedesk.components.discOnCard())
                    Column {
                        Heading("MuseDesk")
                        Hint(tr("Version", "Versi") + " ${app.musedesk.BuildConfig.VERSION_NAME} · by Ninetysix")
                    }
                }
                val uriHandler = LocalUriHandler.current
                @Composable
                fun LinkRow(label: String, value: String, url: String) {
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = Dimens.touch),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(label, style = MaterialTheme.typography.titleSmall)
                            Text(
                                value,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        TextButton({ runCatching { uriHandler.openUri(url) } }) {
                            Text(tr("Open", "Buka"), maxLines = 1)
                        }
                    }
                }
                var updateMsg by remember { mutableStateOf<String?>(null) }
                var updateUrl by remember { mutableStateOf<String?>(null) }
                val scope = androidx.compose.runtime.rememberCoroutineScope()
                AppButton(tr("Check for updates", "Cek update"), Modifier.fillMaxWidth(),
                    ButtonKind.TONAL) {
                    scope.launch {
                        updateMsg = tr("Checking…", "Mengecek…")
                        val latest = vm.latestRelease()
                        if (latest == null) {
                            updateMsg = tr("Could not check. Try again later.",
                                "Tidak bisa mengecek. Coba lagi nanti.")
                        } else if (latest.first == app.musedesk.BuildConfig.VERSION_NAME) {
                            updateMsg = tr("You are on the latest version.",
                                "Sudah versi terbaru.")
                            updateUrl = null
                        } else {
                            updateMsg = tr("Version ${latest.first} is available.",
                                "Versi ${latest.first} tersedia.")
                            updateUrl = latest.second
                        }
                    }
                }
                updateMsg?.let { Hint(it) }
                updateUrl?.let { url ->
                    val context = androidx.compose.ui.platform.LocalContext.current
                    AppButton(tr("Download & install update", "Unduh & install update"),
                        Modifier.fillMaxWidth()) {
                        scope.launch {
                            updateMsg = tr("Downloading…", "Mengunduh…")
                            val ok = kotlinx.coroutines.withContext(
                                kotlinx.coroutines.Dispatchers.IO) {
                                runCatching {
                                    val dir = java.io.File(context.cacheDir, "update")
                                        .apply { mkdirs() }
                                    val file = java.io.File(dir, "MuseDesk-update.apk")
                                    val conn = java.net.URL(url).openConnection()
                                        as java.net.HttpURLConnection
                                    conn.setRequestProperty("User-Agent", "MuseDesk")
                                    conn.connectTimeout = 15000; conn.readTimeout = 60000
                                    conn.inputStream.use { input ->
                                        file.outputStream().use { input.copyTo(it) }
                                    }
                                    file
                                }.getOrNull()
                            }
                            if (ok == null) {
                                updateMsg = tr("Download failed. Try again.",
                                    "Unduh gagal. Coba lagi.")
                            } else {
                                updateMsg = tr("Downloaded. Installing…",
                                    "Terunduh. Menginstall…")
                                runCatching {
                                    val uri = androidx.core.content.FileProvider
                                        .getUriForFile(context,
                                            context.packageName + ".files", ok)
                                    context.startActivity(android.content.Intent(
                                        android.content.Intent.ACTION_VIEW).apply {
                                        setDataAndType(uri,
                                            "application/vnd.android.package-archive")
                                        addFlags(android.content.Intent
                                            .FLAG_GRANT_READ_URI_PERMISSION)
                                    })
                                }.onFailure {
                                    updateMsg = tr("Could not open installer.",
                                        "Tidak bisa membuka installer.")
                                }
                            }
                        }
                    }
                }
                LinkRow("Author", "Ninetysix · @ninety969", "https://t.me/ninety969")
                LinkRow("Group", "@museXnsym", "https://t.me/museXnsym")
                LinkRow("Muse Store", "@bountyhunt96_bot", "https://t.me/bountyhunt96_bot")
            }
        }
    }
}
