package app.musedesk.screens

import android.content.Context
import android.content.Intent
import android.content.MutableContextWrapper
import android.net.Uri
import android.view.View
import android.view.ViewGroup
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import app.musedesk.DeskViewModel
import app.musedesk.R
import app.musedesk.chat.ChatState
import app.musedesk.chat.showsNativeChat
import app.musedesk.components.loginUnknown
import app.musedesk.components.AppButton
import app.musedesk.components.Confirm
import app.musedesk.components.EmptyPanel
import app.musedesk.components.Field
import app.musedesk.components.RoundAction
import app.musedesk.components.ScreenList
import app.musedesk.data.Account
import app.musedesk.data.DeskState
import app.musedesk.data.presetLabel
import app.musedesk.theme.Dimens
import app.musedesk.theme.tr
import app.musedesk.web.AccountRuntime
import app.musedesk.web.AccountStatus
import app.musedesk.web.PageHealth
import kotlinx.coroutines.delay

/**
 * Lapisan Stage selalu terpasang & ter-layout (INVISIBLE, bukan GONE) supaya
 * WebView akun latar tetap berukuran nyata untuk heuristik DOM fase berikutnya.
 */
@Composable
fun StageLayer(
    vm: DeskViewModel,
    state: DeskState,
    runtime: Map<String, AccountRuntime>,
    visible: Boolean,
    inPip: Boolean = false,
    chatState: ChatState = vm.chat.state.collectAsState().value,
    goHome: () -> Unit,
    addAccount: () -> Unit
) {
    val context = LocalContext.current
    val checks by vm.tokenChecks.collectAsState()
    val activeOrNull = state.accounts.firstOrNull { it.id == state.activeAccountId }
        ?: state.accounts.firstOrNull()
    val secondary = state.accounts.firstOrNull { it.id == state.splitSecondaryId }
    var menuOpen by remember { mutableStateOf(false) }
    var findOpen by remember { mutableStateOf(false) }
    var splitPickerOpen by remember { mutableStateOf(false) }
    var clearConfirm by remember { mutableStateOf(false) }
    var splitRatio by remember { mutableStateOf(0.5f) }

    var threadsOpen by remember { mutableStateOf(false) }
    var routesOpen by remember { mutableStateOf(false) }
    /** Akun yang halaman webnya sengaja dibuka user. */
    var webFor by remember { mutableStateOf(emptySet<String>()) }

    val split = secondary != null && secondary.id != activeOrNull?.id
    val chatWanted = visible && !inPip && !split && activeOrNull != null &&
        state.settings.nativeChat && activeOrNull.id !in webFor
    // Saat berpindah akun, percakapan akun sebelumnya tidak boleh sempat tampil.
    val chat = chatState.takeIf { it.accountId == activeOrNull?.id } ?: ChatState(activeOrNull?.id)
    if (chatWanted) LaunchedEffect(activeOrNull, chatState.accountId) { vm.chat.open(activeOrNull!!) }
    DisposableEffect(chatWanted) { onDispose { vm.chat.pause() } }
    // Halaman bermasalah tetap ditampilkan apa adanya bersama kartu diagnosisnya.
    val native = chatWanted && runtime[activeOrNull!!.id]?.hasProblem != true &&
        showsNativeChat(true, chat, activeOrNull.id, state.usage[activeOrNull.id]?.token?.status
            // Loginnya diragukan: tampilkan halaman Muse, jangan layar chat yang tidak bisa dipakai.
            .takeUnless { loginUnknown(checks[activeOrNull.id]) },
            hasSession = vm.engine.hasMuseSession(activeOrNull.id))

    val keepIds = setOfNotNull(activeOrNull?.id, secondary?.id)
    // configKey ikut jadi kunci: ganti URL/mode user-agent berarti WebView dibuat ulang.
    LaunchedEffect(
        activeOrNull?.let { it.id + vm.engine.configKey(it) + it.zoom },
        secondary?.let { it.id + vm.engine.configKey(it) + it.zoom },
        state.settings.preloadAccounts
    ) {
        activeOrNull?.let { vm.engine.obtain(it, state.settings.maxActiveAccounts, keepIds) }
        secondary?.let { vm.engine.obtain(it, state.settings.maxActiveAccounts, keepIds) }
        if (state.settings.preloadAccounts) {
            // Beri akun yang sedang dilihat jatah jaringan/CPU lebih dulu.
            delay(4_000)
            state.accounts.filter { it.pinned && it.id !in keepIds }
                .take((state.settings.maxActiveAccounts - keepIds.size).coerceAtLeast(0))
                .forEach { vm.engine.obtain(it, state.settings.maxActiveAccounts, keepIds) }
        }
    }

    BackHandler(enabled = visible && activeOrNull != null) {
        val webView = activeOrNull?.let { vm.engine.view(it.id) }
        if (!native && webView?.canGoBack() == true) webView.goBack() else goHome()
    }

    if (activeOrNull == null) {
        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
            if (visible) ScreenList {
                item { PageHeader(tr("Chat", "Chat")) }
                item {
                    EmptyPanel(
                        tr("No account yet", "Belum ada akun"),
                        tr("Add an account first, then it opens here with its own session.",
                            "Tambah akun dulu, nanti terbuka di sini dengan sesinya sendiri.")
                    )
                }
                item {
                    AppButton(
                        tr("Add account", "Tambah akun"), Modifier.fillMaxWidth(),
                        onClick = addAccount
                    )
                }
            }
        }
        return
    }
    val active = activeOrNull

    BoxWithConstraints(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        val wide = maxWidth >= Dimens.wide
        Column(Modifier.fillMaxSize()) {
            if (visible && !inPip) {
                Surface(color = MaterialTheme.colorScheme.background) {
                    Column {
                        Row(
                            Modifier.fillMaxWidth()
                                .padding(start = 14.dp, end = 6.dp, top = 2.dp, bottom = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            AccountAvatar(active, 34, true)
                            Column(Modifier.weight(1f)) {
                                Text(
                                    active.name.ifBlank { presetLabel(active.url) },
                                    style = MaterialTheme.typography.titleSmall,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    if (native) chatTitle(chat)
                                    else runtime[active.id]?.url?.ifBlank { active.host } ?: active.host,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis
                                )
                            }
                            val rt = runtime[active.id]
                            // Landscape: pilihan akun ikut di baris ini agar halaman dapat tinggi penuh.
                            if (wide && state.accounts.size > 1) AccountChips(
                                state.accounts, active.id, runtime, vm::activate,
                                Modifier.weight(1.4f)
                            )
                            if (native) RoundAction(
                                R.drawable.line_inbox, tr("Chats", "Daftar obrolan")
                            ) {
                                vm.chat.loadThreads(active.id)
                                vm.chat.refreshServer(active)
                                threadsOpen = true
                            } else RoundAction(
                                R.drawable.line_back, tr("Back", "Kembali"),
                                enabled = rt?.canGoBack == true
                            ) { vm.engine.view(active.id)?.goBack() }
                            Box {
                                RoundAction(R.drawable.line_more, tr("Menu", "Menu")) {
                                    menuOpen = true
                                }
                                DropdownMenu(menuOpen, { menuOpen = false }) {
                                    if (native) MenuItem(tr("Open Muse page", "Buka halaman Muse")) {
                                        webFor = webFor + active.id; menuOpen = false
                                    } else if (active.id in webFor) MenuItem(tr("Native chat", "Chat native")) {
                                        webFor = webFor - active.id; menuOpen = false
                                    }
                                    if (chatWanted) MenuItem(tr("Chat routes", "Info jalur chat")) {
                                        routesOpen = true; menuOpen = false
                                    }
                                    MenuItem(tr("Reload", "Muat ulang")) {
                                        vm.reloadAccount(active); menuOpen = false
                                    }
                                    if (!native) {
                                        MenuItem(tr("Forward", "Maju")) {
                                            vm.engine.view(active.id)?.goForward(); menuOpen = false
                                        }
                                        MenuItem(tr("Find in page", "Cari di halaman")) {
                                            findOpen = true; menuOpen = false
                                        }
                                        MenuItem(tr("Zoom in", "Perbesar")) {
                                            vm.engine.view(active.id)?.zoomIn(); menuOpen = false
                                        }
                                        MenuItem(tr("Zoom out", "Perkecil")) {
                                            vm.engine.view(active.id)?.zoomOut(); menuOpen = false
                                        }
                                    }
                                    if (secondary == null) MenuItem(tr("Split screen…", "Layar belah…")) {
                                        splitPickerOpen = true; menuOpen = false
                                    } else MenuItem(tr("Turn off split", "Matikan layar belah")) {
                                        vm.setSplitSecondary(null); menuOpen = false
                                    }
                                    MenuItem(tr("Mini mode (PiP)", "Mode mini (PiP)")) {
                                        menuOpen = false
                                        runCatching {
                                            val activity = context as android.app.Activity
                                            activity.enterPictureInPictureMode(
                                                android.app.PictureInPictureParams.Builder()
                                                    .setAspectRatio(android.util.Rational(9, 16))
                                                    .build()
                                            )
                                        }
                                    }
                                    MenuItem(
                                        if (active.userAgentMode == "mobile")
                                            tr("Desktop mode", "Mode desktop")
                                        else tr("Mobile mode", "Mode mobile")
                                    ) {
                                        vm.toggleDesktopMode(active); menuOpen = false
                                    }
                                    MenuItem(tr("Hibernate account", "Tidurkan akun")) {
                                        vm.hibernate(active.id); menuOpen = false
                                    }
                                    MenuItem(tr("Clear session / sign out", "Hapus sesi / keluar")) {
                                        clearConfirm = true; menuOpen = false
                                    }
                                    MenuItem(tr("Open in browser", "Buka di peramban")) {
                                        openInBrowser(context, active.url); menuOpen = false
                                    }
                                }
                            }
                        }
                        if (!wide && state.accounts.size > 1) AccountChips(
                            state.accounts, active.id, runtime, vm::activate,
                            Modifier.fillMaxWidth().padding(horizontal = 12.dp)
                        )
                        val progress = runtime[active.id]?.progress ?: 100
                        if (runtime[active.id]?.loading == true && progress in 1..99) {
                            LinearProgressIndicator(
                                progress = { progress / 100f },
                                modifier = Modifier.fillMaxWidth().height(3.dp),
                                color = MaterialTheme.colorScheme.tertiary
                            )
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    }
                }
            }

            BoxWithConstraints(Modifier.fillMaxSize()) {
                val landscape = maxWidth > maxHeight
                // Semua WebView yang hidup tetap terpasang; yang tidak tampil INVISIBLE.
                state.accounts.filter { vm.engine.isAlive(it.id) }
                    .forEach { account ->
                        val isActivePane = account.id == active.id
                        val isSecondaryPane = split && account.id == secondary?.id
                        val shown = visible && (isActivePane || isSecondaryPane)
                        val paneModifier = when {
                            !split -> Modifier.fillMaxSize()
                            landscape && isActivePane ->
                                Modifier.fillMaxHeight().width(maxWidth * splitRatio)
                            landscape && isSecondaryPane ->
                                Modifier.fillMaxHeight().width(maxWidth * (1f - splitRatio))
                                    .align(Alignment.CenterEnd)
                            !landscape && isActivePane ->
                                Modifier.fillMaxWidth().height(maxHeight * splitRatio)
                            !landscape && isSecondaryPane ->
                                Modifier.fillMaxWidth().height(maxHeight * (1f - splitRatio))
                                    .align(Alignment.BottomCenter)
                            else -> Modifier.fillMaxSize()
                        }
                        // generation: WebView yang dihancurkan tidak boleh dipakai ulang; dulu
                        // ganti mode/hapus sesi menyisakan layar kosong karena ini.
                        key(account.id, runtime[account.id]?.generation) {
                            AndroidView(
                                factory = { ctx ->
                                    val webView = vm.engine.obtain(
                                        account, state.settings.maxActiveAccounts, keepIds
                                    )
                                    (webView.parent as? ViewGroup)?.removeView(webView)
                                    (webView.context as? MutableContextWrapper)?.baseContext = ctx
                                    webView
                                },
                                update = { webView ->
                                    vm.engine.setShown(account, shown)
                                    // Tertutup chat native: halamannya tetap merender, tapi tidak
                                    // boleh merebut keyboard atau terbaca pembaca layar.
                                    val covered = native && isActivePane
                                    webView.isFocusable = !covered
                                    webView.isFocusableInTouchMode = !covered
                                    webView.importantForAccessibility =
                                        if (covered) View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                                        else View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
                                },
                                onRelease = { webView ->
                                    (webView.parent as? ViewGroup)?.removeView(webView)
                                    (webView.context as? MutableContextWrapper)?.baseContext =
                                        context.applicationContext
                                },
                                modifier = paneModifier
                            )
                        }
                    }
                val activeRuntime = runtime[active.id]
                val actions = ChatActions(
                    send = { text, files, done -> vm.chat.send(active, text, files, done) },
                    openWeb = { webFor = webFor + active.id },
                    openThread = { vm.chat.openThread(active.id, it) },
                    newThread = { vm.chat.newThread(active.id) },
                    dismissNotice = { vm.chat.clearNotice() },
                    media = remember(active.id) { vm.mediaOf(active.id) }
                )
                if (native) NativeChat(
                    active.id, chat, activeRuntime?.loading == true,
                    asleep = !vm.engine.isAlive(active.id), actions
                )
                if (native && threadsOpen) ThreadSheet(chat, actions) { threadsOpen = false }
                if (visible && !inPip && activeRuntime != null) when {
                    activeRuntime.hasProblem && !activeRuntime.loading -> ProblemCard(
                        account = active,
                        runtime = activeRuntime,
                        httpStatus = vm.engine.httpStatus(active.id),
                        reload = { vm.reloadAccount(active) },
                        clearSession = { clearConfirm = true },
                        toggleMode = { vm.toggleDesktopMode(active) },
                        openBrowser = { openInBrowser(context, active.url) },
                        modifier = Modifier.align(Alignment.BottomCenter)
                    )
                    activeRuntime.healing -> StageNotice(
                        tr("Page came up blank, recovering…",
                            "Halaman kosong, lagi dipulihkan otomatis…"),
                        Modifier.align(Alignment.BottomCenter)
                    )
                    activeRuntime.status == AccountStatus.SLEEPING -> StageNotice(
                        tr("This account is hibernated.", "Akun ini lagi ditidurkan."),
                        Modifier.align(Alignment.Center),
                        tr("Wake up", "Bangunkan")
                    ) { vm.reloadAccount(active) }
                }
                if (visible && split) {
                    // Pembagi sederhana: ketuk untuk siklus 25/50/75.
                    Box(
                        Modifier.align(Alignment.Center)
                            .size(if (landscape) 28.dp else 56.dp, if (landscape) 56.dp else 28.dp)
                            .background(app.musedesk.components.discOnPage(), CircleShape)
                            .clickable {
                                splitRatio = when (splitRatio) {
                                    0.5f -> 0.65f
                                    0.65f -> 0.35f
                                    else -> 0.5f
                                }
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            if (landscape) "↔" else "↕",
                            color = app.musedesk.components.glyphAccent(),
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }
    }

    if (routesOpen) ChatRouteDialog(chat, { vm.chat.refreshServer(active) }) { routesOpen = false }
    if (findOpen) {
        var query by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = {
                vm.engine.view(active.id)?.clearMatches()
                findOpen = false
            },
            title = { Text(tr("Find in page", "Cari di halaman")) },
            text = { Field(tr("Text", "Teks"), query) { query = it } },
            confirmButton = {
                TextButton({
                    if (query.isNotBlank()) vm.engine.view(active.id)?.findAllAsync(query)
                }) { Text(tr("Find", "Cari")) }
            },
            dismissButton = {
                TextButton({
                    vm.engine.view(active.id)?.clearMatches()
                    findOpen = false
                }) { Text(tr("Close", "Tutup")) }
            }
        )
    }
    if (splitPickerOpen) {
        AlertDialog(
            onDismissRequest = { splitPickerOpen = false },
            title = { Text(tr("Split with", "Belah dengan")) },
            text = {
                Column(
                    Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(Dimens.gap)
                ) {
                    state.accounts.filter { it.id != active.id }.forEach { account ->
                        Surface(
                            onClick = {
                                vm.setSplitSecondary(account.id)
                                splitPickerOpen = false
                            },
                            shape = MaterialTheme.shapes.medium,
                            color = MaterialTheme.colorScheme.surfaceVariant
                        ) {
                            Row(
                                Modifier.fillMaxWidth().padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                AccountAvatar(account, 36)
                                Text(
                                    account.name.ifBlank { presetLabel(account.url) },
                                    maxLines = 1, overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton({ splitPickerOpen = false }) { Text(tr("Cancel", "Batal")) }
            }
        )
    }
    if (clearConfirm) Confirm(
        if (vm.engine.multiProfileSupported) tr(
            "Clear this account's session? You will need to sign in again.",
            "Bersihkan sesi akun ini? Kamu perlu login lagi."
        ) else tr(
            "Clear the session? This WebView shares one session, so ALL accounts will be signed out.",
            "Bersihkan sesi? WebView HP ini berbagi satu sesi, jadi SEMUA akun ikut keluar."
        ),
        dismiss = { clearConfirm = false },
        action = tr("Clear", "Bersihkan")
    ) {
        vm.clearSessionAndReload(active)
        clearConfirm = false
    }
}

private fun openInBrowser(context: Context, url: String) {
    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
}

@Composable
private fun StageNotice(
    text: String, modifier: Modifier, action: String? = null, onAction: () -> Unit = {}
) {
    Surface(
        modifier.padding(16.dp),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceVariant,
        contentColor = MaterialTheme.colorScheme.onSurface
    ) {
        Row(
            Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(text, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.bodyMedium)
            if (action != null) TextButton(onAction) { Text(action) }
        }
    }
}

/** Kartu diagnosis: hanya muncul bila halaman benar-benar gagal atau kosong. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProblemCard(
    account: Account,
    runtime: AccountRuntime,
    httpStatus: Int,
    reload: () -> Unit,
    clearSession: () -> Unit,
    toggleMode: () -> Unit,
    openBrowser: () -> Unit,
    modifier: Modifier
) {
    val health = runtime.health
    val reason = when {
        runtime.error.isNotBlank() -> runtime.error
        health == null -> tr("The page does not respond.", "Halaman tidak merespons.")
        health.verdict == PageHealth.Verdict.STUCK -> tr(
            "The page only shows an image/spinner and never finishes.",
            "Halaman cuma menampilkan gambar/spinner dan tidak kunjung selesai."
        )
        else -> tr("The page loaded but shows nothing.", "Halaman termuat tapi isinya kosong.")
    }
    val details = buildList {
        if (httpStatus > 0) add("HTTP $httpStatus")
        health?.let {
            if (it.title.isNotBlank()) add("title=${it.title}")
            add(it.summary())
        }
        runtime.consoleErrors.takeLast(3).forEach { add("• $it") }
    }
    Surface(
        modifier.padding(12.dp).widthIn(max = Dimens.contentMax).fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceVariant,
        contentColor = MaterialTheme.colorScheme.onSurface
    ) {
        Column(
            // Digulir bila tinggi layar kurang (landscape + huruf besar).
            Modifier.verticalScroll(rememberScrollState()).padding(Dimens.panel),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                tr("Page problem", "Halaman bermasalah"),
                style = MaterialTheme.typography.titleSmall
            )
            Text(reason, style = MaterialTheme.typography.bodyMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(reload) { Text(tr("Reload", "Muat ulang")) }
                TextButton(toggleMode) {
                    Text(
                        if (account.userAgentMode == "mobile")
                            tr("Desktop mode", "Mode desktop")
                        else tr("Mobile mode", "Mode mobile")
                    )
                }
                TextButton(clearSession) {
                    Text(tr("Clear session & reload", "Bersihkan sesi & muat ulang"))
                }
                TextButton(openBrowser) { Text(tr("Open in browser", "Buka di browser")) }
            }
            if (details.isNotEmpty()) Text(
                details.joinToString("\n"),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 9, overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun MenuItem(label: String, onClick: () -> Unit) {
    DropdownMenuItem(text = { Text(label) }, onClick = onClick)
}

/** Pemilih akun yang bisa digeser; nama panjang dipotong rapi, bukan mendorong chip lain. */
@Composable
private fun AccountChips(
    accounts: List<Account>, activeId: String, runtime: Map<String, AccountRuntime>,
    select: (String) -> Unit, modifier: Modifier
) {
    val palette = MaterialTheme.colorScheme
    Row(
        modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(Dimens.gap)
    ) {
        accounts.forEach { account ->
            val selected = account.id == activeId
            Surface(
                onClick = { select(account.id) },
                shape = CircleShape,
                color = if (selected) palette.tertiary else palette.surfaceVariant,
                contentColor = if (selected) palette.onTertiary else palette.onSurface
            ) {
                Row(
                    Modifier.heightIn(min = 36.dp).padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (runtime[account.id]?.generating == true) Box(
                        Modifier.size(7.dp).background(LocalContentColor.current, CircleShape)
                    )
                    Text(
                        account.name.ifBlank { presetLabel(account.url) },
                        Modifier.widthIn(max = 160.dp),
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}
