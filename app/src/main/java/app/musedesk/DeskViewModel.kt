package app.musedesk

import android.app.Application
import android.content.ComponentCallbacks2
import android.content.res.Configuration
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.musedesk.approver.Approver
import app.musedesk.approver.ApproverStatus
import app.musedesk.approver.MuseGateway
import app.musedesk.approver.SessionCookie
import app.musedesk.chat.ChatController
import app.musedesk.chat.ChatDriver
import app.musedesk.chat.AccountLines
import app.musedesk.chat.FsClient
import app.musedesk.chat.FsEntry
import app.musedesk.chat.MediaLibrary
import app.musedesk.chat.MuseLane
import app.musedesk.chat.Outcome
import app.musedesk.chat.Outgoing
import app.musedesk.chat.TurnWatcher
import app.musedesk.chat.ServerChat
import app.musedesk.data.Account
import app.musedesk.data.AccountName
import app.musedesk.data.AccountUsage
import app.musedesk.data.CatalogItem
import app.musedesk.data.ChatGroup
import app.musedesk.data.ContextCard
import app.musedesk.data.DeskState
import app.musedesk.data.DeskStore
import app.musedesk.data.GroupMessage
import app.musedesk.data.GroupSeat
import app.musedesk.data.MediaItem
import app.musedesk.data.SharedExtension
import app.musedesk.data.UsageLog
import app.musedesk.data.TokenInfo
import app.musedesk.data.TokenStatus
import app.musedesk.data.pinHash
import app.musedesk.screens.MediaPort
import app.musedesk.theme.tr
import app.musedesk.token.TokenCheck
import app.musedesk.token.TokenClient
import app.musedesk.token.TokenMonitor
import app.musedesk.token.TokenProblem
import app.musedesk.web.Automation
import app.musedesk.web.CatalogClient
import app.musedesk.web.ExtensionPrompts
import app.musedesk.web.GroupEngine
import app.musedesk.web.GroupPhase
import app.musedesk.web.GroupTalk
import app.musedesk.web.InjectClient
import app.musedesk.web.ReplyTracker
import app.musedesk.web.SendResult
import app.musedesk.web.skillDescription
import app.musedesk.web.TurnCounter
import app.musedesk.web.WebEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

class DeskViewModel internal constructor(
    app: Application, gateway: MuseGateway, private val tokens: TokenClient = TokenClient()
) : AndroidViewModel(app) {
    /** Dipakai pabrik ViewModel bawaan. */
    constructor(app: Application) : this(app, MuseGateway())

    private val store = DeskStore(app)
    val engine = WebEngine(app)
    val automation = Automation(engine)
    private val catalog = CatalogClient(app.cacheDir)
    val inject = InjectClient()

    val state: StateFlow<DeskState> = store.state.stateIn(
        viewModelScope, SharingStarted.Eagerly, DeskState()
    )
    val runtime = engine.runtime

    /** false sampai state tersimpan selesai dibaca (termasuk status kunci PIN). */
    private val _ready = MutableStateFlow(false)
    val ready: StateFlow<Boolean> = _ready

    /** Diisi MainActivity; monitor balasan melambat saat aplikasi di latar. */
    private val onScreen = MutableStateFlow(true)
    var foreground: Boolean
        get() = onScreen.value
        set(value) {
            onScreen.value = value
            if (value) approver.wakeAll()
        }

    /** Permintaan user: kartu izin dicek tiap 3 detik, termasuk saat aplikasi di latar. */
    private val approver = Approver(viewModelScope, gateway) { APPROVER_MS }
    val approverStatus: StateFlow<Map<String, ApproverStatus>> = approver.status
    private val approverCheck = Channel<Unit>(Channel.CONFLATED)
    /** Akun yang sedang dimatikan/dibersihkan; state-nya belum sempat menyusul. */
    private val approverHold = mutableSetOf<String>()

    private val tokenMonitor = TokenMonitor(
        // Ikut menghitung waktu HP tidur, jadi begitu dibuka lagi akunnya langsung dianggap perlu dicek.
        viewModelScope, tokens, clock = android.os.SystemClock::elapsedRealtime, save = ::saveToken
    )
    val tokenChecks: StateFlow<Map<String, TokenCheck>> = tokenMonitor.checks
    /** Akun yang sesinya sedang dihapus; jangan dicek sampai selesai. */
    private val clearing = mutableSetOf<String>()
    /** Sesi login terakhir yang sudah dicek per akun hidup; hanya di memori. */
    private val checkedSession = HashMap<String, Int?>()

    /** Kirim dan terima balasan langsung lewat server, menumpang kanal approver bila hidup. */
    private val lines = object : AccountLines {
        override suspend fun <T : Any> borrow(accountId: String, block: suspend (MuseGateway.Connection) -> T): T? =
            approver.borrow(accountId, block)
        override suspend fun cookie(accountId: String) =
            withContext(Dispatchers.Main.immediate) { engine.storedSessionCookie(accountId) }
        override fun approvalsChanged(accountId: String) = approver.wake(accountId)
    }
    private val lane = MuseLane(gateway, lines)
    private val fs = FsClient(gateway, lines)

    suspend fun fsList(accountId: String, path: String): List<FsEntry> = fs.list(accountId, path)
    suspend fun fsUpload(accountId: String, path: String, input: java.io.InputStream, total: Long,
        progress: (Float) -> Unit = {}) = fs.upload(accountId, path, input, total, progress)
    suspend fun fsDownload(accountId: String, entry: FsEntry, target: java.io.File) =
        fs.download(accountId, entry, target)
    suspend fun fsReadText(accountId: String, path: String) = fs.readText(accountId, path)
    suspend fun fsWriteText(accountId: String, path: String, text: String) =
        fs.writeText(accountId, path, text)
    suspend fun fsDelete(accountId: String, path: String, recursive: Boolean) =
        fs.delete(accountId, path, recursive)
    suspend fun fsRename(accountId: String, from: String, to: String) =
        fs.rename(accountId, from, to)

    /** Lampiran chat: diunduh lewat kanal akun yang sama, disimpan di cache per akun. */
    private val library = MediaLibrary(gateway, lines, java.io.File(app.cacheDir, "media"))

    fun mediaOf(accountId: String): MediaPort = object : MediaPort {
        override suspend fun thumbnail(item: MediaItem) = library.thumbnail(accountId, item)
        override suspend fun file(item: MediaItem, progress: (Float) -> Unit) = library.file(accountId, item, progress)
    }

    internal val chat = ChatController(
        viewModelScope,
        object : ChatDriver {
            override fun ready(accountId: String) = foreground && engine.isAlive(accountId) &&
                runtime.value[accountId]?.loading != true
            override suspend fun probe(accountId: String, known: String) =
                automation.probeChat(accountId, known, nameOf(accountId))
            override suspend fun send(account: Account, text: String) = automation.sendToAccount(
                account, text, true, state.value.settings.maxActiveAccounts, keepIds()
            ).ok
            override suspend fun openThread(accountId: String, path: String) =
                automation.openThread(accountId, path)
            override suspend fun openThreadList(accountId: String) = automation.openThreadList(accountId)
            override suspend fun newThread(accountId: String) = automation.newThread(accountId)
        },
        ServerChat(gateway),
        shared = { id -> { request -> approver.borrow(id, request) } },
        lane = lane,
        cookie = engine::storedSessionCookie
    )

    private val _locked = MutableStateFlow(false)
    val requestedTab = MutableStateFlow<Int?>(null)
    val inPip = MutableStateFlow(false)
    val locked: StateFlow<Boolean> = _locked

    private class Monitored {
        val replies = ReplyTracker()
        val turns = TurnCounter()
    }

    // Harus dideklarasikan sebelum init yang mendaftarkannya.
    private val memoryCallbacks = object : ComponentCallbacks2 {
        override fun onConfigurationChanged(newConfig: Configuration) = Unit
        @Deprecated("Deprecated in Java")
        override fun onLowMemory() = engine.trimMemory(keepIds())
        override fun onTrimMemory(level: Int) {
            // UI_HIDDEN (20) cuma berarti pindah aplikasi, bukan memori sesak.
            @Suppress("DEPRECATION")
            val critical = level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
                level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND
            if (critical) engine.trimMemory(keepIds())
        }
    }

    init {
        viewModelScope.launch {
            val first = store.current()
            _locked.value = first.settings.pinHash.isNotBlank()
            withTimeoutOrNull(2_000) { state.first { it == first || it.accounts.isNotEmpty() } }
            _ready.value = true
            store.dropWebDav()
            withContext(Dispatchers.IO) { runCatching {
                library.trim()
                val old = System.currentTimeMillis() - OUTBOX_KEEP_MS
                java.io.File(app.cacheDir, "outbox").listFiles()?.filter { it.lastModified() < old }?.forEach { it.deleteRecursively() }
            } }
        }
        app.registerComponentCallbacks(memoryCallbacks)
        startActivityMonitor(app)
        startHibernateTimer()
        startProfileSyncTimer()
        startApprover()
        startTokenRefresh()
        countApprovals()
    }

    private fun nameOf(accountId: String) =
        state.value.accounts.firstOrNull { it.id == accountId }?.name.orEmpty()

    private fun keepIds(current: DeskState = state.value): Set<String> =
        setOfNotNull(current.activeAccountId, current.splitSecondaryId)

    override fun onCleared() {
        getApplication<Application>().unregisterComponentCallbacks(memoryCallbacks)
        approver.stopAll()
        engine.destroy()
    }

    /** Porting activityMonitor muse-desk: deteksi balasan selesai, plus statistik. */
    private fun startActivityMonitor(app: Application) {
        val monitored = mutableMapOf<String, Monitored>()
        viewModelScope.launch {
            while (true) {
                delay(if (foreground) 2_500 else 6_000)
                val current = state.value
                monitored.keys.retainAll { engine.isAlive(it) }
                for (account in current.accounts) {
                    if (!engine.isAlive(account.id)) continue
                    if (runtime.value[account.id]?.loading == true) continue
                    val probe = automation.probeActivity(account.id) ?: continue
                    val monitor = monitored.getOrPut(account.id) { Monitored() }
                    when (monitor.replies.observe(probe)) {
                        ReplyTracker.Event.NONE -> Unit
                        ReplyTracker.Event.GENERATING -> {
                            if (runtime.value[account.id]?.generating != true) approver.wake(account.id)
                            engine.markGenerating(account.id, true)
                        }
                        ReplyTracker.Event.FINISHED -> {
                            val isActivePane = current.activeAccountId == account.id
                            engine.markGenerating(account.id, false, unread = !isActivePane)
                            if (!monitor.replies.isNewReply) continue
                            if (!isActivePane && !account.muted &&
                                current.settings.notifyOnReplyComplete
                            ) notifyReplyDone(app, account, probe.lastReplyPreview)
                            monitor.turns.count(automation.visibleConversation(account.id, 20, account.name))
                                ?.let { saveTurn(account.id, it) }
                            checkToken(account, SOON_MS)
                        }
                    }
                }
            }
        }
    }

    /** Approver mengikuti sesi: hidup + login + sakelar ON = jalan; selain itu berhenti. */
    private fun startApprover() {
        viewModelScope.launch {
            state.map { current -> current.accounts.map { Triple(it.id, it.url, it.autoApprove) } }
                .distinctUntilChanged().collect { approverCheck.trySend(Unit) }
        }
        viewModelScope.launch {
            // Halaman selesai dimuat (mungkin baru login) atau akun ditidurkan lewat jalur mana pun.
            runtime.map { all -> all.mapValues { it.value.status } }
                .distinctUntilChanged().collect { approverCheck.trySend(Unit) }
        }
        viewModelScope.launch {
            while (true) {
                val ready = approvable()
                approver.sync(ready.associate { it.id to { engine.sessionCookie(it.id) } })
                ApproverService.setRunning(getApplication(), ready.isNotEmpty())
                if (foreground) checkNewSessions()
                withTimeoutOrNull(if (foreground) 3_000L else 15_000L) { approverCheck.receive() }
            }
        }
    }

    private fun approvable(): List<Account> {
        val accounts = state.value.accounts
        accounts.forEach { if (!it.autoApprove) approverHold -= it.id }
        val ready = accounts.filter {
            it.autoApprove && it.id !in approverHold && it.isMuseAi &&
                engine.hasMuseSession(it.id)
        }
        // Tanpa multi-profile semua akun memakai satu sesi: cukup satu penjaga.
        return if (engine.multiProfileSupported) ready else ready.take(1)
    }

    /** Diisi MainActivity: minta izin latar (notifikasi + baterai) saat approver dinyalakan. */
    var onApproverEnabled: (() -> Unit)? = null

    fun setAutoApprove(accountId: String, on: Boolean) {
        if (on) { approverHold -= accountId; onApproverEnabled?.invoke() }
        else holdApprover(accountId)
        updateAccount(accountId) { it.copy(autoApprove = on) }
    }

    private fun holdApprover(accountId: String) {
        approverHold += accountId
        approver.stop(accountId)
    }

    /** Tidurkan akun; approver-nya ikut berhenti saat itu juga. */
    fun hibernate(accountId: String) {
        // Approver tetap jalan: cukup sesi login, halaman boleh tidur.
        engine.hibernate(accountId)
    }

    // ---- Status & token dari server ----

    /** Akun yang baru login, logout, atau berganti sesi langsung dicek. */
    private fun checkNewSessions() {
        val alive = state.value.accounts.filter { it.isMuseAi && engine.isAlive(it.id) }
        checkedSession.keys.retainAll(alive.mapTo(mutableSetOf()) { it.id })
        for (account in alive) {
            val mark = engine.sessionMark(account.id)
            if (account.id in checkedSession && checkedSession[account.id] == mark) continue
            // Baru saja login: langsung cek, jangan biarkan status lama tampil sampai semenit.
            val justSignedIn = mark != null && account.id in checkedSession && (checkedSession[account.id] == null ||
                state.value.usage[account.id]?.token?.status == TokenStatus.LOGOUT)
            // Ditolak pembatas: tandanya belum dicatat, jadi dicoba lagi di putaran berikutnya.
            if (justSignedIn) profileTried -= account.id
            if (checkToken(account, if (justSignedIn) 0 else SOON_MS)) checkedSession[account.id] = mark
        }
    }

    /**
     * Token diperbarui sendiri selama aplikasi di depan: satu akun per giliran, yang paling lama
     * belum dicek duluan. Di latar berhenti total, dan begitu dibuka lagi langsung menyusul.
     */
    private fun startTokenRefresh() {
        viewModelScope.launch {
            while (true) {
                onScreen.first { it }
                val current = state.value
                current.accounts
                    .filter { it.isMuseAi && it.id !in clearing && !tokenMonitor.running(it.id) }
                    .filter { account -> tokenMonitor.age(account.id)?.let { it >= refreshGap(current, account.id) } != false }
                    .maxByOrNull { tokenMonitor.age(it.id) ?: Long.MAX_VALUE }
                    ?.let { checkToken(it) }
                delay(TOKEN_TURN_MS)
            }
        }
    }

    private fun refreshGap(current: DeskState, accountId: String): Long {
        val problem = tokenChecks.value[accountId]?.problem
        return when {
            // Ditolak server: login baru terdeteksi sendiri, jadi tidak perlu ditanya terus.
            problem == TokenProblem.SERVER ||
                problem == null && current.usage[accountId]?.token?.status == TokenStatus.LOGOUT -> REJECTED_REFRESH_MS
            accountId == current.activeAccountId -> ACTIVE_REFRESH_MS
            else -> OTHER_REFRESH_MS
        }
    }

    /** Statistik izin yang disetujui; penghitung approver sendiri hilang saat pekerjanya berhenti. */
    private fun countApprovals() {
        viewModelScope.launch {
            val counted = HashMap<String, Int>()
            approver.status.collect { all ->
                counted.keys.retainAll(all.keys)
                for ((id, status) in all) {
                    val fresh = status.approved - (counted.put(id, status.approved) ?: 0)
                    if (fresh > 0) updateUsage(id) { UsageLog.recordApprovals(it, fresh, System.currentTimeMillis()) }
                }
            }
        }
    }

    /** Mulai cek token kecuali yang terakhir belum setua [gapMs]. */
    fun checkToken(account: Account, gapMs: Long = 0): Boolean =
        account.id !in clearing && tokenMonitor.check(
            account.id, gapMs, page = { withContext(Dispatchers.Main) { automation.pageSession(account.id) } }
        ) {
            val session = engine.storedSessionCookie(account.id)
            object : SessionCookie by session {
                override suspend fun rotate(sent: String, setCookie: String) {
                    session.rotate(sent, setCookie)
                    // Rotasi oleh cek kita sendiri bukan login baru.
                    withContext(Dispatchers.Main) {
                        if (account.id in checkedSession) checkedSession[account.id] = engine.sessionMark(account.id)
                    }
                }
            }
        }

    private fun saveToken(accountId: String, info: TokenInfo) {
        // Angka yang sama tidak perlu ditulis ke disk tiap setengah menit; jam ceknya ada di memori.
        val old = state.value.usage[accountId]?.token
        if (old != null && old.copy(checkedAt = info.checkedAt) == info &&
            info.checkedAt - old.checkedAt < SAVE_SAME_MS) return
        updateUsage(accountId) { UsageLog.recordToken(it, info) }
    }

    private fun forgetSession(accountId: String) {
        clearing += accountId
        holdApprover(accountId)
        tokenMonitor.forget(accountId)
        checkedSession -= accountId
        chat.forget(accountId)
        profileTried -= accountId
        viewModelScope.launch(Dispatchers.IO) { runCatching { library.forget(accountId) } }
    }

    private fun saveTurn(accountId: String, turn: TurnCounter.Turn) {
        if (turn.turns + turn.inputTokens + turn.outputTokens == 0) return
        val now = System.currentTimeMillis()
        updateUsage(accountId) {
            UsageLog.recordTurn(it, turn.turns, turn.inputTokens, turn.outputTokens, now)
        }
    }

    private fun usageOf(current: DeskState, accountId: String) =
        current.usage[accountId] ?: AccountUsage()

    private fun updateUsage(accountId: String, transform: (AccountUsage) -> AccountUsage) =
        update { current ->
            if (current.accounts.none { it.id == accountId }) current
            else current.copy(
                usage = current.usage + (accountId to transform(usageOf(current, accountId)))
            )
        }

    fun clearUsageHistory() = update { current ->
        current.copy(usage = current.usage.mapValues { it.value.copy(days = emptyList()) })
    }

    private fun notifyReplyDone(app: Application, account: Account, preview: String) {
        runCatching {
            val manager = app.getSystemService(android.content.Context.NOTIFICATION_SERVICE)
                as android.app.NotificationManager
            val channelId = "replies"
            if (android.os.Build.VERSION.SDK_INT >= 26) {
                manager.createNotificationChannel(
                    android.app.NotificationChannel(
                        channelId, "Balasan selesai",
                        android.app.NotificationManager.IMPORTANCE_DEFAULT
                    )
                )
            }
            val intent = android.content.Intent(app, MainActivity::class.java).apply {
                flags = android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP
                putExtra("accountId", account.id)
            }
            val pending = android.app.PendingIntent.getActivity(
                app, account.id.hashCode(), intent,
                android.app.PendingIntent.FLAG_UPDATE_CURRENT or
                    android.app.PendingIntent.FLAG_IMMUTABLE
            )
            val notification = android.app.Notification.Builder(app, channelId)
                .setSmallIcon(R.drawable.desk_mark)
                .setContentTitle(account.name.ifBlank { "MuseDesk" })
                .setContentText(preview.ifBlank { "Balasan selesai" })
                .setStyle(android.app.Notification.BigTextStyle().bigText(preview))
                .setContentIntent(pending)
                .setAutoCancel(true)
                .build()
            manager.notify(account.id.hashCode(), notification)
        }
    }

    private fun startHibernateTimer() {
        viewModelScope.launch {
            while (true) {
                delay(60_000)
                val current = state.value
                val minutes = current.settings.autoHibernateMinutes
                if (minutes <= 0) continue
                val cutoff = System.currentTimeMillis() - minutes * 60_000L
                val keep = keepIds(current)
                for (account in current.accounts) {
                    if (account.id in keep) continue
                    val rt = runtime.value[account.id] ?: continue
                    if (engine.isAlive(account.id) && !rt.generating &&
                        engine.lastActiveAt(account.id) in 1 until cutoff
                    ) hibernate(account.id)
                }
            }
        }
    }

    fun unlock(pin: String): Boolean {
        val ok = state.value.settings.pinHash == pinHash(pin)
        if (ok) _locked.value = false
        return ok
    }

    fun lock() {
        if (state.value.settings.pinHash.isNotBlank()) _locked.value = true
    }

    private fun update(transform: (DeskState) -> DeskState) {
        viewModelScope.launch { store.update(transform) }
    }

    fun saveAccount(account: Account) = update { current ->
        val exists = current.accounts.any { it.id == account.id }
        val named = account.copy(
            name = account.name.ifBlank { AccountName.fallback(current.accounts, account) }, nameRules = AccountName.RULES
        )
        current.copy(
            accounts = if (exists) current.accounts.map { if (it.id == account.id) named else it }
            else current.accounts + named,
            activeAccountId = current.activeAccountId ?: account.id
        )
    }

    /** Ubah satu akun dari state terbaru, supaya tidak menimpa perubahan lain. */
    fun updateAccount(accountId: String, transform: (Account) -> Account) = update { current ->
        current.copy(accounts = current.accounts.map {
            if (it.id == accountId) transform(it) else it
        })
    }

    /** Muat ulang akun, atau bangunkan bila sedang tidur / renderer-nya mati. */
    fun reloadAccount(account: Account) = engine.reload(
        account, state.value.settings.maxActiveAccounts, keepIds() + account.id
    )

    /** Sesinya berakhir: muat ulang supaya halaman lama yang masih tampil berganti ke halaman login. */
    fun signInAgain(account: Account) {
        if (engine.isAlive(account.id)) reloadAccount(account)
    }

    /** Cukup ubah state; Stage membuat ulang WebView saat mode user-agent berubah. */
    fun toggleDesktopMode(account: Account) = updateAccount(account.id) {
        it.copy(userAgentMode = if (it.userAgentMode == "mobile") "auto" else "mobile")
    }

    /** Hapus cookie, storage, dan cache akun ini lalu muat lagi dari awal. */
    fun clearSessionAndReload(account: Account) {
        forgetSession(account.id)
        viewModelScope.launch {
            try { engine.clearSession(account.id, allowShared = true) }
            finally { approverHold -= account.id; clearing -= account.id }
            // Setelah ini bisa login akun lain; angka token lama tidak berlaku lagi.
            updateUsage(account.id) { it.copy(token = null) }
            // Akun berikutnya punya profil dan side chat grupnya sendiri.
            updateAccount(account.id) { if (it.customAvatar) it else it.copy(avatarUrl = "", avatarMark = "") }
            update { current -> current.copy(groups = current.groups.map { it.copy(seats = it.seats - account.id) }) }
            reloadAccount(account)
        }
    }

    fun deleteAccount(account: Account) {
        forgetSession(account.id)
        viewModelScope.launch { engine.deleteSession(account.id) }
        update { current ->
            current.copy(
                accounts = current.accounts.filterNot { it.id == account.id },
                usage = current.usage - account.id,
                activeAccountId = if (current.activeAccountId == account.id)
                    current.accounts.firstOrNull { it.id != account.id }?.id
                else current.activeAccountId,
                splitSecondaryId = if (current.splitSecondaryId == account.id) null
                else current.splitSecondaryId
            )
        }
    }

    /** Proxy WebView bersifat global di Android: ikuti akun yang sedang dibuka. */
    fun applyProxy(account: Account?) {
        if (!androidx.webkit.WebViewFeature.isFeatureSupported(
                androidx.webkit.WebViewFeature.PROXY_OVERRIDE)) return
        val controller = androidx.webkit.ProxyController.getInstance()
        val proxy = account?.proxy?.trim().orEmpty()
        if (proxy.isBlank()) {
            controller.clearProxyOverride({}, {})
        } else {
            val hostPort = proxy.substringAfterLast('@')
            val rule = if (hostPort.startsWith("http")) hostPort else "http://$hostPort"
            val config = androidx.webkit.ProxyConfig.Builder()
                .addProxyRule(rule).addDirect().build()
            controller.setProxyOverride(config, {}, {})
        }
    }

    fun activate(accountId: String) {
        applyProxy(state.value.accounts.firstOrNull { it.id == accountId })
        engine.markRead(accountId)
        // Mengetuk akun aktif yang sedang tidur harus membangunkannya.
        state.value.accounts.firstOrNull { it.id == accountId }?.let {
            engine.obtain(it, state.value.settings.maxActiveAccounts, keepIds() + accountId)
            if (it.isMuseAi) checkToken(it, SOON_MS)
        }
        update { it.copy(activeAccountId = accountId) }
    }

    fun setSplitSecondary(accountId: String?) = update { it.copy(splitSecondaryId = accountId) }

    fun reorderAccounts(orderedIds: List<String>) = update { current ->
        val byId = current.accounts.associateBy { it.id }
        current.copy(accounts = orderedIds.mapNotNull { byId[it] } +
            current.accounts.filter { it.id !in orderedIds })
    }

    fun saveCard(card: ContextCard) = update { current ->
        val exists = current.cards.any { it.id == card.id }
        val stamped = card.copy(updatedAt = System.currentTimeMillis())
        current.copy(cards = if (exists) current.cards.map { if (it.id == card.id) stamped else it }
        else current.cards + stamped)
    }

    fun deleteCard(id: String) = update { it.copy(cards = it.cards.filterNot { c -> c.id == id }) }

    fun saveExtension(ext: SharedExtension) = update { current ->
        val exists = current.extensions.any { it.id == ext.id }
        val stamped = ext.copy(updatedAt = System.currentTimeMillis())
        current.copy(extensions = if (exists)
            current.extensions.map { if (it.id == ext.id) stamped else it }
        else current.extensions + stamped)
    }

    fun deleteExtension(id: String) =
        update { it.copy(extensions = it.extensions.filterNot { e -> e.id == id }) }

    fun updateSettings(transform: (app.musedesk.data.DeskSettings) -> app.musedesk.data.DeskSettings) =
        update { it.copy(settings = transform(it.settings)) }

    /** Impor/Pull: riwayat pemakaian perangkat ini dipertahankan untuk akun yang masih ada. */
    fun replaceState(next: DeskState) = update { current ->
        val ids = next.accounts.mapTo(mutableSetOf()) { it.id }
        next.copy(usage = (next.usage + current.usage).filterKeys { it in ids })
    }

    fun exportJson(): String = app.musedesk.data.DeskJson.encode(
        state.value.copy(
            settings = state.value.settings.copy(pinHash = "")
        )
    )

    /** Nama yang terbaca di sync sebelumnya; hanya untuk situs yang tidak punya API profil. */
    private val nameReadings = java.util.concurrent.ConcurrentHashMap<String, String>()
    /** Kapan profil server terakhir dicoba per akun. */
    private val profileTried = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /**
     * Sync nama, avatar, dan tasks satu akun. Akun muse.ai membaca nama dan avatar dari profil di
     * server (GET /identity), tidak pernah dari teks halaman. [force] = diminta user.
     */
    suspend fun syncProfile(accountId: String, force: Boolean = false): Boolean {
        val account = state.value.accounts.firstOrNull { it.id == accountId } ?: return false
        if (!account.isMuseAi) return syncPage(account, force)
        val server = syncServerProfile(account, force)
        // Dari halaman hanya daftar tugasnya, dan hanya bila halamannya memang sedang hidup.
        if (engine.isAlive(accountId)) syncPage(account, force = false)
        return server
    }

    private suspend fun syncServerProfile(account: Account, force: Boolean): Boolean {
        profileTried[account.id] = System.currentTimeMillis()
        val known = if (force || account.avatarUrl.isBlank()) "" else account.avatarMark
        val profile = try { withContext(Dispatchers.IO) { lane.profile(account.id, known, wake = force) } }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) { return false }
        val picture = profile.picture?.let {
            "data:image/jpeg;base64," + android.util.Base64.encodeToString(it, android.util.Base64.NO_WRAP)
        }
        update { current ->
            val now = current.accounts.firstOrNull { it.id == account.id } ?: return@update current
            var next = AccountName.fromServer(current.accounts, now, profile.name, profile.named, force)
            if (picture != null && (force || !now.customAvatar))
                next = next.copy(avatarUrl = picture, avatarMark = profile.avatarMark, customAvatar = false)
            if (next == now) current else current.copy(accounts = current.accounts.map { if (it.id == next.id) next else it })
        }
        return true
    }

    private suspend fun syncPage(account: Account, force: Boolean): Boolean {
        val current = state.value
        val result = automation.syncProfile(
            account, current.settings.maxActiveAccounts,
            setOfNotNull(current.activeAccountId, current.splitSecondaryId, account.id)
        ) ?: return false
        if (account.isMuseAi) {
            if (result.tasks != account.scheduledTasks) updateAccount(account.id) { it.copy(scheduledTasks = result.tasks) }
            return true
        }
        val previous = nameReadings.put(account.id, result.name.name)
        updateAccount(account.id) {
            it.copy(
                name = AccountName.next(it, result.name, previous, force),
                avatarUrl = if (result.avatar.isNotBlank() &&
                    (force || (!it.customAvatar && it.avatarUrl.isBlank()))
                ) result.avatar else it.avatarUrl,
                scheduledTasks = result.tasks
            )
        }
        return result.name.name.isNotBlank() || result.avatar.isNotBlank() || result.tasks.isNotEmpty()
    }

    private fun startProfileSyncTimer() {
        viewModelScope.launch {
            delay(4_000)
            while (true) {
                if (foreground) runCatching { syncProfiles() }
                delay(PROFILE_TURN_MS)
            }
        }
    }

    /** Akun aktif lebih sering, sisanya bergiliran satu per satu. VM yang tertidur tidak dibangunkan. */
    private suspend fun syncProfiles() {
        val current = state.value
        val now = System.currentTimeMillis()
        val due = current.accounts.filter { account ->
            val last = profileTried[account.id] ?: 0L
            account.id !in clearing && account.isMuse && now - last >= when {
                // Avatar belum pernah terbaca: akun baru, jangan menunggu lama.
                account.isMuseAi && account.avatarMark.isBlank() -> PROFILE_NEW_MS
                account.id == current.activeAccountId -> PROFILE_ACTIVE_MS
                else -> PROFILE_OTHER_MS
            } && (if (account.isMuseAi) current.usage[account.id]?.token?.status != TokenStatus.LOGOUT
            else engine.isAlive(account.id) && runtime.value[account.id].let { it?.loading != true && it?.hasProblem != true })
        }.minByOrNull { profileTried[it.id] ?: 0L } ?: return
        profileTried[due.id] = now
        syncProfile(due.id)
    }

    /** Gabungkan hasil audit: cocokkan kind+nama, gabungkan installedAccountIds. */
    fun upsertExtensions(incoming: List<SharedExtension>): Int {
        var added = 0
        update { current ->
            val merged = current.extensions.toMutableList()
            for (item in incoming) {
                val index = merged.indexOfFirst {
                    it.kind == item.kind && it.name.equals(item.name, ignoreCase = true)
                }
                if (index >= 0) {
                    val existing = merged[index]
                    merged[index] = existing.copy(
                        description = item.description.ifBlank { existing.description },
                        mcpUrl = item.mcpUrl.ifBlank { existing.mcpUrl },
                        skillContent = item.skillContent.ifBlank { existing.skillContent },
                        installedAccountIds = (existing.installedAccountIds +
                            item.installedAccountIds).distinct(),
                        updatedAt = System.currentTimeMillis()
                    )
                } else {
                    merged += item
                    added++
                }
            }
            current.copy(extensions = merged)
        }
        return added
    }

    // ---- Group chat (Alat → Group chat) ----

    /** Fase menulis per anggota per grup; sementara, tidak disimpan ke disk. */
    private val _groupPhases = MutableStateFlow<Map<String, Map<String, GroupPhase>>>(emptyMap())
    val groupPhases: StateFlow<Map<String, Map<String, GroupPhase>>> = _groupPhases
    private val _groupRunning = MutableStateFlow<Set<String>>(emptySet())
    val groupRunning: StateFlow<Set<String>> = _groupRunning

    /** Antrean per grup: pesan user diproses satu per satu, satu putaran per pesan. */
    private val groupQueues = java.util.concurrent.ConcurrentHashMap<String, Channel<GroupPost>>()
    private class GroupPost(val message: GroupMessage, val files: List<Outgoing>)
    /** Jalur cadangan lewat WebView berat dan berebut slot akun hidup: satu akun per giliran. */
    private val groupPage = Mutex()

    fun createGroup(name: String, memberIds: List<String>): String {
        val group = ChatGroup(name = name.trim().ifBlank { "Grup" }, memberIds = memberIds.distinct())
        update { it.copy(groups = it.groups + group) }
        return group.id
    }

    fun renameGroup(groupId: String, name: String) {
        val group = state.value.groups.firstOrNull { it.id == groupId } ?: return
        val next = group.copy(name = name.trim().ifBlank { group.name })
        if (next.name == group.name) return
        update { current -> current.copy(groups = current.groups.map { if (it.id == groupId) it.copy(name = next.name) else it }) }
        // Side chat yang sudah ada ikut berganti judul; gagal pun tidak mengganggu grupnya.
        val title = GroupTalk.title(next, state.value.settings.appearance.indonesian)
        viewModelScope.launch(Dispatchers.IO) {
            group.seats.forEach { (accountId, seat) -> if (seat.seen.isNotBlank()) lane.rename(accountId, seat.session, title) }
        }
    }

    fun setGroupMembers(groupId: String, memberIds: List<String>) = update { current ->
        current.copy(groups = current.groups.map {
            if (it.id == groupId) it.copy(memberIds = memberIds.distinct()) else it
        })
    }

    fun deleteGroup(groupId: String) {
        groupQueues.remove(groupId)?.close()
        _groupPhases.value = _groupPhases.value - groupId
        _groupRunning.value = _groupRunning.value - groupId
        update { it.copy(groups = it.groups.filterNot { g -> g.id == groupId }) }
    }

    /** Kirim pesan user ke grup; langsung tampil, lalu diantre untuk satu putaran balasan. */
    fun sendGroupMessage(groupId: String, text: String, files: List<Outgoing> = emptyList()) {
        val clean = text.trim()
        if (clean.isBlank() && files.isEmpty()) return
        val message = GroupMessage(senderId = "user", text = clean, files = files.map { it.shown() })
        appendGroupMessage(groupId, message)
        queueFor(groupId).trySend(GroupPost(message, files))
    }

    private fun queueFor(groupId: String): Channel<GroupPost> =
        groupQueues.getOrPut(groupId) {
            Channel<GroupPost>(Channel.UNLIMITED).also { channel ->
                viewModelScope.launch {
                    for (post in channel) runCatching { runGroupRound(groupId, post) }
                }
            }
        }

    private suspend fun runGroupRound(groupId: String, post: GroupPost) {
        // Pesan dan side chat dari putaran sebelumnya disimpan lewat antrean yang sama; tunggu sampai terlihat.
        withTimeoutOrNull(3_000) { state.first { s -> s.groups.any { g -> g.id == groupId && g.messages.any { it.id == post.message.id } } } }
        val current = state.value
        val group = current.groups.firstOrNull { it.id == groupId } ?: return
        val members = group.memberIds.mapNotNull { id -> current.accounts.firstOrNull { it.id == id } }
        if (members.isEmpty()) {
            appendGroupMessage(groupId, GroupMessage(
                senderId = "system", senderName = "", failed = true,
                text = tr("No members in this group.", "Belum ada anggota di grup ini.")
            ))
            return
        }
        _groupRunning.value = _groupRunning.value + groupId
        try {
            groupEngine(groupId, post).round(
                members,
                onPhase = { accountId, phase -> setGroupPhase(groupId, accountId, phase) },
                onReply = { reply ->
                    appendGroupMessage(groupId, GroupMessage(
                        senderId = reply.accountId, senderName = reply.name,
                        text = reply.text ?: reply.error.orEmpty(), failed = reply.error != null, files = reply.files
                    ))
                }
            )
        } finally {
            _groupRunning.value = _groupRunning.value - groupId
            _groupPhases.value = _groupPhases.value - groupId
        }
    }

    /**
     * Tiap anggota diajak bicara di side chat khusus grup ini di akunnya sendiri. Obrolan utama
     * tidak pernah dipakai, juga saat jalur servernya gagal.
     */
    private fun groupEngine(groupId: String, post: GroupPost): GroupEngine {
        val indonesian = state.value.settings.appearance.indonesian
        fun say(en: String, id: String) = if (indonesian) id else en
        // Dipegang di sini selama putaran, karena penyimpanannya menyusul belakangan.
        val seats = java.util.concurrent.ConcurrentHashMap<String, GroupSeat>()
        return GroupEngine(indonesian = indonesian) { account, last, phase ->
            val current = state.value
            val group = current.groups.firstOrNull { it.id == groupId } ?: return@GroupEngine GroupEngine.Answer(null)
            val seat = seats.getOrPut(account.id) { group.seats[account.id] ?: GroupSeat() }
            val names = current.accounts.associate { it.id to it.name.ifBlank { it.host } }
            val text = GroupTalk.compose(
                group.copy(seats = group.seats + (account.id to seat)), post.message, account.id, names, indonesian
            )
            fun arrived() = keepSeat(groupId, account.id, seat.copy(seen = post.message.id))
            if (!account.isMuseAi) return@GroupEngine if (post.files.isNotEmpty()) GroupEngine.Answer(null, say(
                "This site has no route for attachments.", "Situs ini tidak punya jalur untuk lampiran."
            )) else groupByPage(account, text, null, phase).also { if (it.text != null) arrived() }
            val fresh = seat.seen.isBlank()
            // Simpan pengenal side chat sebelum mengirim, supaya tidak lahir dua bila aplikasi tertutup di tengah jalan.
            if (fresh) keepSeat(groupId, account.id, seat)
            val outcome = withContext(Dispatchers.IO) {
                lane.ask(account.id, seat.session, text, GROUP_REPLY_MS, fresh = fresh, files = post.files, watcher = object : TurnWatcher() {
                    override fun sending() = phase(GroupPhase.SENDING)
                    override fun accepted() {
                        phase(GroupPhase.WAITING)
                        arrived()
                        if (fresh) viewModelScope.launch(Dispatchers.IO) {
                            lane.rename(account.id, seat.session, GroupTalk.title(group, indonesian))
                        }
                    }
                })
            }
            when (outcome) {
                is Outcome.Replied -> GroupEngine.Answer(outcome.text, say(
                    "Message delivered, but Muse has not finished replying. See this group's side chat in the account.",
                    "Pesannya sampai, tapi Muse belum selesai membalas. Lihat side chat grup ini di akunnya."
                ), files = outcome.files)
                is Outcome.Unsure -> GroupEngine.Answer(null, say(
                    "Connection dropped (${outcome.reason}). It may have been delivered, check this group's side chat in the account.",
                    "Sambungan putus (${outcome.reason}). Mungkin sudah sampai, cek side chat grup ini di akunnya."
                ))
                is Outcome.NotSent -> when {
                    outcome.login -> GroupEngine.Answer(null, say(
                        "Not signed in. Open this account and sign in first.",
                        "Belum login. Buka akunnya dan login dulu."
                    ))
                    // Side chat-nya dihapus di Muse: buat yang baru, lengkap dengan perkenalannya.
                    outcome.gone -> { seats[account.id] = GroupSeat(); GroupEngine.Answer(null, "server: ${outcome.reason}", resend = true) }
                    !last -> GroupEngine.Answer(null, resend = true)
                    fresh -> GroupEngine.Answer(null, "server: ${outcome.reason}. " + say(
                        "The group's side chat does not exist yet, and it was not sent elsewhere so the main chat stays clean.",
                        "Side chat grupnya belum terbentuk, dan tidak dialihkan ke mana-mana supaya obrolan utama tetap bersih."
                    ))
                    post.files.isNotEmpty() -> GroupEngine.Answer(null, "server: ${outcome.reason}. " + say(
                        "Attachments only go through the server.", "Lampiran cuma bisa lewat jalur server."
                    ))
                    else -> groupByPage(account, text, seat.session, phase).let {
                        if (it.text != null) it.also { arrived() }
                        else it.copy(error = "server: ${outcome.reason}; " + say("Muse page: ", "halaman Muse: ") + it.error)
                    }
                }
            }
        }
    }

    private fun keepSeat(groupId: String, accountId: String, seat: GroupSeat) = update { current ->
        current.copy(groups = current.groups.map { if (it.id == groupId) it.copy(seats = it.seats + (accountId to seat)) else it })
    }

    /**
     * Cadangan bila jalur server memang tidak tembus: tulis lewat halaman Muse akun itu, di side
     * chat [session]. Bila halamannya tidak bisa dibuktikan ada di sana, tidak ada yang ditulis.
     */
    private suspend fun groupByPage(
        account: Account, text: String, session: String?, phase: (GroupPhase) -> Unit
    ): GroupEngine.Answer = groupPage.withLock {
        val maxActive = state.value.settings.maxActiveAccounts
        // Patokan: balasan terakhir sebelum kirim, supaya yang ditunggu benar-benar balasan baru.
        automation.extractLastReply(account, 2000, maxActive, keepIds())
        val origin = automation.probeChat(account.id, "", account.name)?.page?.path
        try {
            if (session != null) {
                val target = app.musedesk.chat.ChatState.threadPath(session)
                automation.openThread(account.id, target)
                val there = withTimeoutOrNull(12_000) {
                    while (automation.probeChat(account.id, "", account.name)?.page?.path != target) delay(400)
                    true
                }
                if (there == null) return GroupEngine.Answer(null, tr("the group's side chat did not open", "side chat grupnya tidak terbuka"))
            }
            val previous = automation.extractLastReply(account, 2000, maxActive, keepIds()).orEmpty().ifBlank { null }
            phase(GroupPhase.SENDING)
            val sent = automation.sendToAccount(account, text, true, maxActive, keepIds(), patient = true)
            if (!sent.ok) return GroupEngine.Answer(null, sent.error)
            phase(GroupPhase.WAITING)
            GroupEngine.Answer(awaitGroupReply(account, previous), tr("no reply in time", "tidak ada balasan tepat waktu"))
        } finally {
            // Kembalikan halamannya ke obrolan yang tadi terbuka.
            if (session != null && !origin.isNullOrBlank()) automation.openThread(account.id, origin)
        }
    }

    /** Tunggu balasan baru yang stabil; kembalikan null bila tidak datang tepat waktu. */
    private suspend fun awaitGroupReply(account: Account, previous: String?): String? {
        val maxActive = state.value.settings.maxActiveAccounts
        val deadline = System.currentTimeMillis() + GROUP_PAGE_MS
        var last: String? = null
        var stable = 0
        while (System.currentTimeMillis() < deadline) {
            delay(1_500)
            val current = automation.extractLastReply(account, 2000, maxActive, keepIds())
            if (!current.isNullOrBlank() && current != previous) {
                if (current == last) { if (++stable >= 2) return current } else { last = current; stable = 0 }
            }
        }
        return last
    }

    private fun setGroupPhase(groupId: String, accountId: String, phase: GroupPhase) {
        _groupPhases.update { all ->
            val forGroup = (all[groupId].orEmpty()) + (accountId to phase)
            all + (groupId to forGroup)
        }
    }

    private fun appendGroupMessage(groupId: String, message: GroupMessage) = update { current ->
        current.copy(groups = current.groups.map {
            if (it.id == groupId) it.withMessage(message) else it
        })
    }

    private companion object {
        const val ACTIVE_REFRESH_MS = 30_000L
        const val OTHER_REFRESH_MS = 60_000L
        const val REJECTED_REFRESH_MS = 180_000L
        /** Jarak antar akun, supaya banyak akun tidak ditanyakan serentak. */
        const val TOKEN_TURN_MS = 5_000L
        /** Setelah balasan selesai atau ganti akun: segera, asal tidak baru saja dicek. */
        const val SOON_MS = 10_000L
        const val SAVE_SAME_MS = 5 * 60_000L
        const val APPROVER_MS = 5_000L
        /** Batas satu giliran anggota grup lewat server; Muse yang memakai alat bisa butuh menit. */
        const val GROUP_REPLY_MS = 180_000L
        const val GROUP_PAGE_MS = 90_000L
        /** Seberapa sering jadwal profil diperiksa, dan umur profil sebelum dibaca ulang. */
        const val PROFILE_TURN_MS = 15_000L
        const val PROFILE_NEW_MS = 60_000L
        const val PROFILE_ACTIVE_MS = 5 * 60_000L
        const val PROFILE_OTHER_MS = 30 * 60_000L
        const val REF_TRIES = 3
        const val REF_PAUSE_MS = 1_500L
        const val OUTBOX_KEEP_MS = 14 * 24 * 60 * 60_000L
    }

    // ---- Hub katalog publik (Skills & MCP) ----

    suspend fun loadCatalog(kind: String) = catalog.load(kind)

    /** Cek versi terbaru di GitHub Release; null bila gagal. */
    suspend fun latestRelease(): Pair<String, String>? =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching {
                val conn = java.net.URL(
                    "https://api.github.com/repos/kenshinaru/MuseDesk/releases/latest"
                ).openConnection() as java.net.HttpURLConnection
                conn.setRequestProperty("User-Agent", "MuseDesk")
                conn.connectTimeout = 10000; conn.readTimeout = 10000
                val body = conn.inputStream.bufferedReader().readText()
                val tag = Regex("\"tag_name\"\\s*:\\s*\"v?([^\"]+)\"")
                    .find(body)?.groupValues?.get(1) ?: return@runCatching null
                val url = Regex("\"browser_download_url\"\\s*:\\s*\"(https://github.com/kenshinaru/MuseDesk/releases/download/[^\"]+\\.apk)\"")
                    .find(body)?.groupValues?.get(1) ?: return@runCatching null
                tag to url
            }.getOrNull()
        }
    suspend fun searchSkills(query: String) = catalog.searchSkills(query)

    /** Ambil deskripsi dari SKILL.md untuk layar detail. */
    suspend fun catalogSkillDescription(item: CatalogItem): String =
        catalog.skillContent(item)?.let { skillDescription(it) }.orEmpty()

    /**
     * Pasang item katalog ke satu akun Muse: buat SharedExtension (skill ambil SKILL.md asli,
     * mcp pakai URL), lalu kirim prompt instalasi ke akun itu. Tidak ada kode yang dijalankan di HP.
     */
    suspend fun installFromCatalog(item: CatalogItem, accountId: String): SendResult {
        val account = state.value.accounts.firstOrNull { it.id == accountId }
            ?: return SendResult(accountId, false, tr("account not found", "akun tidak ditemukan"))
        val extension = if (item.kind == "mcp") SharedExtension(
            kind = "mcp", name = item.name, description = item.description,
            mcpUrl = item.mcpUrl, mcpTransport = item.mcpTransport.ifBlank { "streamable-http" }
        ) else {
            val content = catalog.skillContent(item)
                ?: return SendResult(accountId, false, tr("could not fetch SKILL.md", "gagal mengambil SKILL.md"))
            SharedExtension(
                kind = "skill", name = item.name,
                description = skillDescription(content), skillContent = content
            )
        }
        saveExtension(extension)
        val prompt = ExtensionPrompts.syncPrompt(
            extension, state.value.settings.appearance.indonesian
        )
        val sent = automation.sendToAccount(
            account, prompt, true, state.value.settings.maxActiveAccounts, keepIds()
        )
        if (sent.ok) markExtensionsInstalled(listOf(extension.id), accountId)
        return sent
    }

    fun markExtensionsInstalled(extensionIds: List<String>, accountId: String) = update { current ->
        current.copy(extensions = current.extensions.map { ext ->
            if (ext.id in extensionIds && accountId !in ext.installedAccountIds)
                ext.copy(installedAccountIds = ext.installedAccountIds + accountId)
            else ext
        })
    }

    // ---- Inject Token (Suntik Token) ----

    /** ID device acak-persisten untuk ikatan order anti-IDOR. Bukan ANDROID_ID (privasi). */
    fun injectDeviceId(): String {
        val prefs = getApplication<Application>()
            .getSharedPreferences("inject", android.content.Context.MODE_PRIVATE)
        prefs.getString("device_id", null)?.let { return it }
        val id = "md-" + java.util.UUID.randomUUID().toString().replace("-", "")
        prefs.edit().putString("device_id", id).apply()
        return id
    }

    /** [code] kosong = gagal, dan [problem] menyebut sebabnya dalam bahasa user. */
    class RefCode(val code: String, val problem: String = "", val usesRemaining: Int = -1, val maxUses: Int = -1)

    /**
     * Kode referral akun yang dipilih, dibaca langsung dari server Muse memakai sesi akun itu di
     * HP; halamannya boleh tertidur. Bila belum tembus, halamannya dibangunkan dan ditanya juga,
     * lalu dicoba lagi. Server Suntik Token hanya menerima kodenya, tidak pernah cookie/password.
     */
    suspend fun injectRefCode(accountId: String): RefCode {
        val account = state.value.accounts.firstOrNull { it.id == accountId }
            ?: return RefCode("", tr("The account is no longer in the list.", "Akunnya sudah tidak ada di daftar."))
        var page: Pair<Int, String>? = null
        var server = app.musedesk.token.Referral()
        for (attempt in 0 until REF_TRIES) {
            if (attempt > 0) delay(REF_PAUSE_MS * attempt)
            val cookie = engine.storedSessionCookie(accountId)
            server = withContext(Dispatchers.IO) { tokens.referral(cookie) }
            if (server.code.isNotBlank()) return RefCode(server.code, usesRemaining = server.usesRemaining, maxUses = server.maxUses)
            // Jawaban pasti dari server; mengulang tidak akan mengubahnya.
            if (server.problem == TokenProblem.CHECKPOINT || server.problem == null) break
            page = automation.pageReferral(account, state.value.settings.maxActiveAccounts, keepIds())
            page?.takeIf { it.second.isNotBlank() }?.let { return RefCode(it.second) }
        }
        return RefCode("", when {
            server.problem == TokenProblem.CHECKPOINT -> tr(
                "Meta asks this account to verify. Open the account, finish the verification, then try again.",
                "Meta minta verifikasi untuk akun ini. Buka akunnya, selesaikan verifikasinya, lalu coba lagi.")
            server.problem == null -> tr(
                "The account is signed in, but Muse has not given it a referral code yet.",
                "Akunnya sudah login, tapi Muse belum memberi kode referral untuk akun ini.")
            server.problem == TokenProblem.NETWORK -> tr(
                "Muse could not be reached after $REF_TRIES tries. Check the internet connection, then try again.",
                "Muse tidak bisa dihubungi setelah $REF_TRIES kali coba. Cek internetnya, lalu coba lagi.")
            server.http == 401 || server.http == 403 || page?.first == 401 || page?.first == 403 -> tr(
                "Muse refused this account's session (HTTP ${maxOf(server.http, page?.first ?: 0)}). Open the account and sign in again.",
                "Muse menolak sesi akun ini (HTTP ${maxOf(server.http, page?.first ?: 0)}). Buka akunnya lalu login ulang.")
            server.problem == TokenProblem.LOGIN_UNKNOWN -> tr(
                "No sign-in was found for this account on this phone. Open the account and sign in first.",
                "Login akun ini tidak ditemukan di HP. Buka akunnya dan login dulu.")
            else -> tr("Muse is having trouble (HTTP ${server.http}) after $REF_TRIES tries. Try again in a moment.",
                "Muse lagi bermasalah (HTTP ${server.http}) setelah $REF_TRIES kali coba. Coba lagi sebentar lagi.")
        })
    }
}
