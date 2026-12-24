package app.musedesk.screens

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.musedesk.DeskViewModel
import app.musedesk.R
import app.musedesk.approver.ApproverState
import app.musedesk.approver.ApproverStatus
import app.musedesk.components.ActionRow
import app.musedesk.components.AppButton
import app.musedesk.components.ApproverLine
import app.musedesk.components.ArrowDisc
import app.musedesk.components.ChoiceChips
import app.musedesk.components.Confirm
import app.musedesk.components.DeskLogo
import app.musedesk.components.EditorBody
import app.musedesk.components.EmptyPanel
import app.musedesk.components.Field
import app.musedesk.components.FullEditor
import app.musedesk.components.HeroCard
import app.musedesk.components.IconDisc
import app.musedesk.components.MenuAction
import app.musedesk.components.OverflowMenu
import app.musedesk.components.Pick
import app.musedesk.components.RoundAction
import app.musedesk.components.ScreenList
import app.musedesk.components.SearchField
import app.musedesk.components.StatusDot
import app.musedesk.components.Toggle
import app.musedesk.components.TokenBlock
import app.musedesk.components.discOnCard
import app.musedesk.components.lampColor
import app.musedesk.components.agoText
import app.musedesk.components.approverText
import app.musedesk.components.fitScale
import app.musedesk.components.glyphAccent
import app.musedesk.components.needsLogin
import app.musedesk.components.serviceText
import app.musedesk.components.tickingNow
import app.musedesk.data.Account
import app.musedesk.data.DeskState
import app.musedesk.data.TokenInfo
import app.musedesk.data.URL_PRESETS
import app.musedesk.data.UsageLog
import app.musedesk.data.presetLabel
import app.musedesk.theme.Dimens
import app.musedesk.theme.Heading
import app.musedesk.theme.Hint
import app.musedesk.theme.Lang
import app.musedesk.theme.Panel
import app.musedesk.theme.foreground
import app.musedesk.theme.surfaceBorder
import app.musedesk.theme.surfaceColor
import app.musedesk.theme.tr
import app.musedesk.token.TokenCheck
import app.musedesk.web.AccountRuntime
import kotlinx.coroutines.launch

@Composable
fun PageHeader(title: String, logo: Boolean = false, action: @Composable (() -> Unit)? = null) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = Dimens.touch),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        if (logo) DeskLogo(40)
        Text(
            title, Modifier.weight(1f),
            style = MaterialTheme.typography.headlineMedium,
            maxLines = 1, overflow = TextOverflow.Ellipsis
        )
        action?.invoke()
    }
}

/**
 * Kepala kartu: nama, lalu status approver persis di bawahnya. Kedua baris selalu ada, jadi
 * tingginya tidak berubah saat status berganti. Peringatan ada di lampu dan keterangan kartu.
 */
@Composable
private fun AccountHead(
    name: String, style: TextStyle,
    status: String, approver: ApproverStatus?, showsApprover: Boolean,
    modifier: Modifier = Modifier, muted: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    lineStyle: TextStyle = MaterialTheme.typography.bodySmall, lamp: (@Composable () -> Unit)? = null
) = Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
    val bigText = LocalDensity.current.fontScale > 1.2f
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(name, Modifier.weight(1f, fill = false), style = style, maxLines = 1, overflow = TextOverflow.Ellipsis)
        lamp?.invoke()
    }
    if (showsApprover) ApproverLine(status, approver, color = muted, maxLines = if (bigText) 2 else 1, style = lineStyle)
    else Text(status, style = lineStyle, color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

/** Isi baris kedua kartu: approver selama akun hidup, ditambah keadaan yang memang perlu diketahui. */
private fun headStatus(account: Account, alive: Boolean, rt: AccountRuntime?, approver: ApproverStatus?): String {
    val cooling = account.cooldownUntil?.let { it > System.currentTimeMillis() } == true
    val now = if (cooling || rt?.generating == true || !alive)
        statusLabel(alive, false, rt?.generating == true, account.cooldownUntil, Lang.indo) else ""
    val approving = if (account.isMuseAi) approverText(account.autoApprove, alive, approver).orEmpty() else ""
    return listOf(approving, now).filter { it.isNotBlank() }.joinToString(" · ").ifBlank { account.host }
}

@Composable
fun HomeScreen(
    vm: DeskViewModel,
    state: DeskState,
    runtime: Map<String, AccountRuntime>,
    openStage: (String) -> Unit,
    goTab: (Int) -> Unit,
    addAccount: () -> Unit,
    approvers: Map<String, ApproverStatus> = vm.approverStatus.collectAsState().value,
    checks: Map<String, TokenCheck> = vm.tokenChecks.collectAsState().value
) {
    val active = state.accounts.firstOrNull { it.id == state.activeAccountId }
        ?: state.accounts.firstOrNull()
    val aliveCount = state.accounts.count { vm.engine.isAlive(it.id) || it.id in approvers }
    val generatingCount = runtime.values.count { it.generating }
    fun open(account: Account) {
        if (needsLogin(state.usage[account.id]?.token, checks[account.id])) vm.signInAgain(account)
        openStage(account.id)
    }
    ScreenList {
        item {
            PageHeader("MuseDesk", logo = true) {
                RoundAction(R.drawable.line_add, tr("Add account", "Tambah akun"), onClick = addAccount)
            }
        }
        item {
            val alive = active != null && (vm.engine.isAlive(active.id) || active.id in approvers)
            ServiceCard(active, alive, active?.let { approvers[it.id] }) { on ->
                active?.let { vm.setAutoApprove(it.id, on) }
            }
        }
        if (active != null) item {
            ActiveAccountCard(
                active, vm.engine.isAlive(active.id) || active.id in approvers, runtime[active.id],
                approvers[active.id], state.usage[active.id]?.token, checks[active.id]
            ) { open(active) }
        }
        if (approvers.isNotEmpty() && !state.settings.approverNoticeSeen) item {
            Panel(tr("Auto-approve is on", "Approver otomatis aktif")) {
                Hint(tr(
                    "Every site Muse asks to reach is allowed permanently without asking you. Turn it off with the switch above, or per account from the ⋮ menu on the Accounts tab. Rules already granted stay in Muse until you remove them there.",
                    "Setiap situs yang diminta Muse langsung diizinkan permanen tanpa bertanya ke kamu. Matikan lewat sakelar di atas, atau per akun lewat menu ⋮ di tab Akun. Izin yang sudah diberikan tetap ada di Muse sampai kamu hapus di sana."
                ))
                AppButton(tr("Got it", "Mengerti"), Modifier.fillMaxWidth()) {
                    vm.updateSettings { it.copy(approverNoticeSeen = true) }
                }
            }
        }
        if (!vm.engine.multiProfileSupported) item {
            Panel(tr("Session isolation unavailable", "Isolasi sesi tidak tersedia")) {
                Hint(tr(
                    "This device's WebView does not support multi-profile, so accounts would share one login session. Update Android System WebView, then restart the app.",
                    "WebView di HP ini tidak mendukung multi-profile, jadi akun akan berbagi satu sesi login. Perbarui Android System WebView, lalu mulai ulang aplikasi."
                ))
            }
        }
        item {
            val week = UsageLog.recent(state.accounts.mapNotNull { state.usage[it.id] }, System.currentTimeMillis())
            Column(verticalArrangement = Arrangement.spacedBy(Dimens.gap)) {
                Row(
                    Modifier.fillMaxWidth().padding(top = 4.dp),
                    verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(tr("Activity", "Aktivitas"), Modifier.weight(1f),
                        style = MaterialTheme.typography.headlineSmall, maxLines = 1)
                    Text(
                        tr("${week.turns} replies · 7 days", "${week.turns} balasan · 7 hari"),
                        Modifier.padding(bottom = 3.dp), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1
                    )
                }
                val cards = listOf(
                    HomeStat(R.drawable.line_inbox, tr("Accounts", "Akun"), state.accounts.size) { goTab(1) },
                    HomeStat(R.drawable.line_api, tr("Alive", "Hidup"), aliveCount) { goTab(1) },
                    HomeStat(R.drawable.line_send, tr("Replying", "Membalas"), generatingCount) { goTab(2) },
                    HomeStat(R.drawable.line_rules, tr("Approved", "Disetujui"), week.approvals, tr("7 days", "7 hari")) { goTab(1) }
                )
                // Landscape: empat sebaris, supaya baris-baris di bawahnya tidak terdorong jauh.
                val columns = if (LocalConfiguration.current.screenWidthDp.dp >= Dimens.wide) 4 else 2
                cards.chunked(columns).forEach { line ->
                    Row(horizontalArrangement = Arrangement.spacedBy(Dimens.gap)) {
                        line.forEach { MetricCard(it, cards.map { card -> card.label }, it === cards[0], Modifier.weight(1f)) }
                    }
                }
            }
        }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(Dimens.gap)) {
                ActionRow(
                    R.drawable.line_send,
                    tr("Broadcast prompt", "Broadcast prompt"),
                    tr("Send one prompt to many accounts", "Kirim satu prompt ke banyak akun")
                ) { goTab(3) }
                ActionRow(
                    R.drawable.line_api,
                    tr("Tools", "Alat"),
                    tr("Handoff, theater, context cards, Skills & MCP",
                        "Handoff, theater, context card, Skills & MCP")
                ) { goTab(3) }
                LastEventRow(state, approvers, openStage) { goTab(2) }
            }
        }
        val allTasks = state.accounts.flatMap { account ->
            account.scheduledTasks.map { account to it }
        }
        if (allTasks.isNotEmpty()) item {
            Panel(tr("Scheduled tasks", "Tugas terjadwal")) {
                allTasks.take(12).forEach { (account, task) ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        AccountAvatar(account, 32)
                        Column(Modifier.weight(1f)) {
                            Text(task.title, style = MaterialTheme.typography.titleSmall,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                listOf(account.name, task.timeText, task.frequency)
                                    .filter { it.isNotBlank() }.joinToString(" · "),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1, overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
        if (state.accounts.isEmpty()) item {
            EmptyPanel(
                tr("Ready when you are", "Siap kapan pun"),
                tr("Tap + to add a Muse account. Each one keeps its own login.",
                    "Ketuk + buat tambah akun Muse. Tiap akun menyimpan login-nya sendiri.")
            )
        }
    }
}

/** Kartu Layanan: sakelarnya menyalakan approver otomatis untuk akun aktif, tidak lebih. */
@Composable
private fun ServiceCard(active: Account?, alive: Boolean, status: ApproverStatus?, set: (Boolean) -> Unit) {
    val on = active?.isMuseAi == true && active.autoApprove
    val accent = MaterialTheme.colorScheme.tertiary
    HeroCard {
        Row(
            Modifier.fillMaxWidth().toggleable(
                on, enabled = active?.isMuseAi == true, role = Role.Switch,
                interactionSource = remember { MutableInteractionSource() }, indication = null, onValueChange = set
            ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(tr("Service", "Layanan"), style = MaterialTheme.typography.headlineSmall, maxLines = 1)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    StatusDot(on && status?.state == ApproverState.ACTIVE, glyphAccent())
                    Text(
                        when {
                            active == null -> tr("No account yet", "Belum ada akun")
                            !active.isMuseAi -> tr("Approver is for muse.ai only", "Approver khusus muse.ai")
                            else -> serviceText(on, alive, status)
                        },
                        style = MaterialTheme.typography.bodyMedium, color = Color(0xFFDDDDDE),
                        maxLines = 2, overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Switch(
                checked = on, onCheckedChange = null, modifier = Modifier.scale(1.1f),
                enabled = active?.isMuseAi == true,
                colors = SwitchDefaults.colors(
                    checkedTrackColor = accent,
                    checkedThumbColor = accent.foreground(),
                    checkedBorderColor = accent,
                    uncheckedTrackColor = Color(0xFF535359),
                    uncheckedThumbColor = Color.White,
                    uncheckedBorderColor = Color.Transparent
                )
            )
        }
    }
}

/** Akun aktif dan tokennya. Ketuk untuk membuka chat, atau login bila sesinya sudah berakhir. */
@Composable
private fun ActiveAccountCard(
    account: Account, alive: Boolean, rt: AccountRuntime?, approver: ApproverStatus?,
    token: TokenInfo?, check: TokenCheck?, onClick: () -> Unit
) = Surface(
    onClick = onClick, shape = MaterialTheme.shapes.large, color = surfaceColor(),
    contentColor = MaterialTheme.colorScheme.onSurface, border = surfaceBorder()
) {
    Column(Modifier.padding(start = 14.dp, end = 12.dp, top = 12.dp, bottom = 10.dp)) {
        // Layar 320dp: beri ruang supaya nama tetap utuh.
        val narrow = LocalConfiguration.current.screenWidthDp < 350
        val type = MaterialTheme.typography
        Row(verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(if (narrow) 8.dp else 12.dp)) {
            AccountAvatar(account, if (narrow) 36 else 42, active = true)
            AccountHead(
                account.name.ifBlank { presetLabel(account.url) }, if (narrow) type.titleSmall else type.titleMedium,
                headStatus(account, alive, rt, approver), approver, alive && account.isMuseAi, Modifier.weight(1f)
            )
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(if (narrow) 4.dp else 8.dp)) {
                StatusDot(alive && !needsLogin(token, check), lampColor(token))
                ArrowDisc()
            }
        }
        if (account.isMuseAi) TokenBlock(token, check, Modifier.padding(top = 10.dp), dense = true)
    }
}

/** Balasan atau izin terakhir yang benar-benar tercatat, tanpa isi pesannya. */
@Composable
private fun LastEventRow(
    state: DeskState, approvers: Map<String, ApproverStatus>, openStage: (String) -> Unit, openChat: () -> Unit
) {
    val now = tickingNow(5_000)
    val last = state.accounts.mapNotNull { account ->
        state.usage[account.id]?.let { account to maxOf(it.lastReplyAt, it.lastApprovedAt) }
    }.filter { it.second > 0 }.maxByOrNull { it.second }
    val (account, at) = last ?: return ActionRow(
        R.drawable.line_logs, tr("Last event", "Kejadian terakhir"),
        tr("No reply or approval recorded yet", "Belum ada balasan atau izin tercatat"), subtitleLines = 1, onClick = openChat
    )
    val approved = state.usage[account.id]?.lastApprovedAt == at
    ActionRow(
        R.drawable.line_logs,
        if (approved) tr("Last approval", "Izin terakhir") else tr("Last reply", "Balasan terakhir"),
        listOf(
            agoText(at, now), account.name.ifBlank { presetLabel(account.url) },
            if (approved) approvers[account.id]?.lastDomain.orEmpty() else ""
        ).filter { it.isNotBlank() }.joinToString(" · "),
        subtitleLines = 1
    ) { openStage(account.id) }
}

private class HomeStat(
    val icon: Int, val label: String, val value: Int, val span: String = "", val onClick: () -> Unit
)

/** Kartu angka besar, selalu gelap di semua tema. [accent]: ikonnya hijau, untuk kartu pertama. */
@Composable
private fun MetricCard(metric: HomeStat, labels: List<String>, accent: Boolean, modifier: Modifier) {
    val palette = MaterialTheme.colorScheme
    val light = palette.surface.luminance() > 0.5f
    val ink = if (light) Color.White else palette.onSurface
    Surface(
        onClick = metric.onClick,
        modifier = modifier,
        shape = MaterialTheme.shapes.large,
        color = surfaceColor(if (light) Color(0xFF242426) else palette.surface),
        contentColor = ink,
        border = surfaceBorder()
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                IconDisc(metric.icon, 34, 18, if (accent) glyphAccent() else Color.White,
                    if (light) Color(0xFF101010) else discOnCard(), MaterialTheme.shapes.extraSmall)
                // Semua label mengecil bersama bila yang terpanjang tidak muat.
                BoxWithConstraints(Modifier.weight(1f)) {
                    val style = MaterialTheme.typography.labelLarge
                    Text(metric.label, style = style, fontSize = style.fontSize * fitScale(labels, style, maxWidth),
                        color = ink.copy(alpha = 0.78f), maxLines = 1, softWrap = false)
                }
            }
            Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(compactCount(metric.value), maxLines = 1,
                    style = MaterialTheme.typography.headlineMedium.copy(fontSize = 30.sp, lineHeight = 34.sp))
                if (metric.span.isNotEmpty()) Text(metric.span, Modifier.padding(bottom = 4.dp),
                    style = MaterialTheme.typography.labelSmall, color = ink.copy(alpha = 0.7f), maxLines = 1)
            }
        }
    }
}

/** Kartu di tab Akun; seluruhnya bisa diketuk untuk membuka chat atau login ulang. */
@Composable
private fun AccountRow(
    vm: DeskViewModel,
    account: Account,
    runtime: AccountRuntime?,
    isActive: Boolean,
    menu: List<MenuAction>,
    token: TokenInfo?,
    check: TokenCheck?,
    approver: ApproverStatus?,
    onClick: () -> Unit
) {
    val alive = vm.engine.isAlive(account.id) || approver != null
    Surface(
        onClick = onClick,
        shape = MaterialTheme.shapes.large,
        color = surfaceColor(),
        contentColor = MaterialTheme.colorScheme.onSurface,
        border = surfaceBorder()
    ) {
        Column(Modifier.padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 8.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box {
                    AccountAvatar(account, 36, isActive)
                    if (runtime?.unread == true) Box(
                        Modifier.size(10.dp).align(Alignment.TopEnd)
                            .background(MaterialTheme.colorScheme.tertiary, CircleShape)
                    )
                }
                AccountHead(
                    account.name.ifBlank { presetLabel(account.url) },
                    MaterialTheme.typography.titleSmall,
                    headStatus(account, alive, runtime, approver), approver,
                    alive && account.isMuseAi, Modifier.weight(1f),
                    lineStyle = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Normal)
                )
                // Lampu dan menu satu kelompok di kanan.
                Row(verticalAlignment = Alignment.CenterVertically) {
                    StatusDot(alive && !needsLogin(token, check), lampColor(token, MaterialTheme.colorScheme.tertiary))
                    OverflowMenu(menu)
                }
            }
            if (account.isMuseAi) TokenBlock(token, check, Modifier.padding(top = 4.dp, bottom = 4.dp), dense = true)
        }
    }
}

@Composable
fun AccountsScreen(
    vm: DeskViewModel,
    state: DeskState,
    runtime: Map<String, AccountRuntime>,
    approvers: Map<String, ApproverStatus> = vm.approverStatus.collectAsState().value,
    checks: Map<String, TokenCheck> = vm.tokenChecks.collectAsState().value,
    openStage: (String) -> Unit
) {
    var editing by remember { mutableStateOf<Account?>(null) }
    var creating by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<Account?>(null) }
    var proxying by remember { mutableStateOf<Account?>(null) }
    var query by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    val filtered = state.accounts.filter {
        query.isBlank() || it.name.contains(query, true) ||
            it.host.contains(query, true) || it.group.contains(query, true)
    }
    val groups = filtered.groupBy { it.group.ifBlank { "" } }

    fun accountMenu(account: Account) = listOfNotNull(
        MenuAction(tr("Edit", "Ubah")) { editing = account },
        MenuAction(tr("Sync profile", "Sync profil")) {
            scope.launch {
                val ok = vm.syncProfile(account.id, force = true)
                Toast.makeText(
                    context,
                    if (ok) tr("Profile synced", "Profil tersinkron")
                    else tr("Profile not found. Is it signed in?",
                        "Profil tidak ditemukan. Sudah login?"),
                    Toast.LENGTH_SHORT
                ).show()
            }
        },
        MenuAction(if (account.pinned) tr("Unpin", "Lepas pin") else tr("Pin", "Pin")) {
            vm.updateAccount(account.id) { it.copy(pinned = !it.pinned) }
        },
        MenuAction(
            if (account.autoApprove) tr("Turn off approver", "Matikan approver")
            else tr("Turn on approver", "Nyalakan approver")
        ) { vm.setAutoApprove(account.id, !account.autoApprove) },
        if (vm.engine.isAlive(account.id)) MenuAction(tr("Hibernate", "Tidurkan")) {
            vm.hibernate(account.id)
        } else null,
        MenuAction(
            if (account.proxy.isBlank()) tr("Add proxy", "Tambah proxy")
            else tr("Proxy: ", "Proxy: ") + account.proxy.substringAfterLast('@')
        ) { proxying = account },
        MenuAction(tr("Delete", "Hapus"), danger = true) { deleting = account }
    )

    val searchable = state.accounts.size > 1
    val wide = LocalConfiguration.current.screenWidthDp.dp >= Dimens.wide
    ScreenList {
        item {
            PageHeader(tr("Accounts", "Akun")) {
                // Landscape: tinggi layar mahal, jadi kolom cari ikut di baris judul.
                if (searchable && wide) SearchField(
                    tr("Search accounts", "Cari akun"), query, Modifier.width(300.dp)
                ) { query = it }
                RoundAction(R.drawable.line_add, tr("Add account", "Tambah akun")) { creating = true }
            }
        }
        if (searchable && !wide) item {
            SearchField(tr("Search accounts", "Cari akun"), query, Modifier.fillMaxWidth()) {
                query = it
            }
        }
        if (filtered.isEmpty()) item {
            if (query.isNotBlank()) EmptyPanel(
                tr("Not found", "Tidak ketemu"),
                tr("No account matches \"$query\".", "Tidak ada akun yang cocok dengan \"$query\".")
            ) else EmptyPanel(
                tr("No accounts", "Tidak ada akun"),
                tr("Tap + to add your Muse accounts. Each one keeps its own login.",
                    "Ketuk + buat tambah akun Muse kamu. Tiap akun menyimpan login-nya sendiri.")
            )
        }
        groups.forEach { (group, accounts) ->
            if (group.isNotBlank()) item { Heading(group) }
            items(accounts.sortedByDescending { it.pinned }, key = { it.id }) { account ->
                AccountRow(
                    vm, account, runtime[account.id], account.id == state.activeAccountId,
                    menu = accountMenu(account), token = state.usage[account.id]?.token,
                    check = checks[account.id],
                    approver = approvers[account.id]
                ) {
                    if (needsLogin(state.usage[account.id]?.token, checks[account.id])) vm.signInAgain(account)
                    openStage(account.id)
                }
            }
        }
    }

    if (creating) AccountEditor(
        initial = Account(name = "", url = state.settings.defaultUrl), isNew = true,
        close = { creating = false },
        save = { vm.saveAccount(it); creating = false; openStage(it.id) }
    )
    editing?.let { account ->
        AccountEditor(
            initial = account,
            close = { editing = null },
            save = { vm.saveAccount(it); editing = null }
        )
    }
    proxying?.let { account ->
        var text by remember(account.id) { mutableStateOf(account.proxy) }
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { proxying = null },
            title = { Text("Proxy · " + account.name.ifBlank { presetLabel(account.url) }) },
            text = {
                Column {
                    app.musedesk.components.Field(
                        tr("host:port or user:pass@host:port", "host:port atau user:pass@host:port"),
                        text
                    ) { text = it }
                    Hint(tr("Empty = direct connection. Applies when this account is opened.",
                        "Kosong = koneksi langsung. Berlaku saat akun ini dibuka."))
                }
            },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = {
                    vm.updateAccount(account.id) { it.copy(proxy = text.trim()) }
                    if (state.activeAccountId == account.id)
                        vm.applyProxy(account.copy(proxy = text.trim()))
                    proxying = null
                }) { Text(tr("Save", "Simpan")) }
            },
            dismissButton = {
                androidx.compose.material3.TextButton({ proxying = null }) {
                    Text(tr("Cancel", "Batal"))
                }
            }
        )
    }
    deleting?.let { account ->
        Confirm(
            tr("Delete account?", "Hapus akun?") + " " +
                account.name.ifBlank { presetLabel(account.url) },
            dismiss = { deleting = null }
        ) {
            vm.deleteAccount(account)
            deleting = null
        }
    }
}

@Composable
fun AccountEditor(initial: Account, isNew: Boolean = false, close: () -> Unit, save: (Account) -> Unit) {
    var draft by remember(initial.id) { mutableStateOf(initial) }
    val presetIndex = URL_PRESETS.indexOfFirst {
        it.url.trimEnd('/') == draft.url.trimEnd('/')
    }
    val valid = draft.url.startsWith("https://") || draft.url.startsWith("http://")
    FullEditor(close, tr("Account", "Akun"), {
        val typed = draft.name.trim()
        // Akun baru: nama ini nama pendaftaran. Akun lama yang namanya diubah: pilihan user, tidak ditimpa sync.
        save(when {
            isNew -> draft.copy(name = typed, registeredName = typed, customName = false)
            typed == initial.name.trim() -> draft.copy(name = typed)
            else -> draft.copy(name = typed, customName = typed.isNotEmpty(), registeredName = typed)
        })
    }, valid) {
        EditorBody {
            Panel {
                Pick(
                    tr("Service", "Layanan"),
                    if (presetIndex >= 0) URL_PRESETS[presetIndex].label
                    else URL_PRESETS.first().label,
                    URL_PRESETS.map { it.label }
                ) { index ->
                    val preset = URL_PRESETS[index]
                    draft = draft.copy(url = preset.url)
                }
                Field(tr("Name", "Nama"), draft.name) { draft = draft.copy(name = it) }
                Hint(tr("Once signed in, the name set in the Muse profile is used by itself. This name stays until then.",
                    "Setelah login, nama dari profil Muse terpakai sendiri. Sebelum itu pakai nama ini."))
                Hint(draft.url)
                Field(tr("Group", "Grup"), draft.group) { draft = draft.copy(group = it) }
                Field(tr("Note", "Catatan"), draft.note, multi = true) { draft = draft.copy(note = it) }
                Toggle(tr("Pinned", "Dipin"), draft.pinned) { draft = draft.copy(pinned = it) }
            }
            Panel(tr("Browser", "Peramban")) {
                val uaModes = listOf("auto", "desktop", "mobile", "custom")
                val uaLabels = listOf(
                    tr("Auto (recommended)", "Otomatis (disarankan)"),
                    "Desktop Chrome",
                    tr("Mobile WebView", "WebView seluler"),
                    tr("Custom", "Kustom")
                )
                Pick(
                    "User-Agent",
                    uaLabels[uaModes.indexOf(draft.userAgentMode).coerceAtLeast(0)],
                    uaLabels
                ) { draft = draft.copy(userAgentMode = uaModes[it]) }
                if (draft.userAgentMode == "custom") Field(
                    "Custom User-Agent", draft.customUserAgent, multi = true
                ) { draft = draft.copy(customUserAgent = it) }
                Hint(tr(
                    "Auto starts with a desktop Chrome user-agent and falls back to mobile by itself if the page stays blank.",
                    "Otomatis mulai dari user-agent Chrome desktop, lalu pindah sendiri ke mobile kalau halamannya tetap kosong."
                ))
                Field(tr("Text zoom %", "Zoom teks %"), draft.zoom.toString()) {
                    draft = draft.copy(zoom = it.toIntOrNull()?.coerceIn(50, 200) ?: 100)
                }
                Toggle(tr("Muted", "Bisu"), draft.muted) { draft = draft.copy(muted = it) }
            }
            Panel("Approver") {
                Toggle(
                    tr("Auto-approve network access", "Setujui akses jaringan otomatis"),
                    draft.autoApprove,
                    tr("Starts by itself while this account is signed in and awake. Every site Muse asks for is allowed permanently.",
                        "Jalan sendiri selama akun ini login dan tidak tidur. Setiap situs yang diminta Muse langsung diizinkan permanen.")
                ) { draft = draft.copy(autoApprove = it) }
            }
            Panel(tr("Cooldown", "Cooldown")) {
                // null = belum diubah; pengingat yang sudah berjalan dibiarkan.
                var picked by remember(initial.id) {
                    val running = (initial.cooldownUntil ?: 0L) > System.currentTimeMillis()
                    mutableStateOf(if (running) null else 0)
                }
                ChoiceChips(
                    listOf(
                        0 to tr("Off", "Mati"), 30 to tr("30 min", "30 mnt"),
                        60 to tr("1 hour", "1 jam"), 180 to tr("3 hours", "3 jam")
                    ),
                    picked
                ) { minutes ->
                    picked = minutes
                    draft = draft.copy(
                        cooldownUntil = if (minutes == 0) null
                        else System.currentTimeMillis() + minutes * 60_000L
                    )
                }
                Hint(tr(
                    "A reminder timer for rate-limited accounts. It does not block opening the account.",
                    "Pengingat untuk akun yang kena batas. Tidak menghalangi membuka akun."
                ))
            }
        }
    }
}
