package app.musedesk.chat

import app.musedesk.approver.SessionCookie
import app.musedesk.data.Account
import app.musedesk.data.MediaItem
import app.musedesk.data.TokenStatus
import app.musedesk.web.Automation
import app.musedesk.web.ChatMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class ChatThread(val path: String, val title: String)

/** Isi halaman Muse yang sedang berjalan di belakang layar. */
data class ChatPage(
    val composer: Boolean = false,
    val stop: Boolean = false,
    val path: String = "",
    val threads: List<ChatThread> = emptyList(),
    val messages: List<ChatMessage> = emptyList()
)

enum class ChatNotice { SEND_FAILED, NOT_SENT, MOVED, UNSURE,
    /** Lampiran hanya bisa lewat server; halaman Muse tidak bisa diisi berkas dari sini. */
    MEDIA_FAILED }

data class ChatState(
    val accountId: String? = null,
    val page: ChatPage = ChatPage(),
    /** Halaman hidup, selesai dimuat, dan punya kolom chat: boleh mengirim. */
    val live: Boolean = false,
    /** Kolom chat pernah terlihat, jadi akun ini memang sudah bisa dipakai. */
    val wasLive: Boolean = false,
    val server: ServerSnapshot = ServerSnapshot(),
    val serverLoading: Boolean = false,
    /** Detik sampai riwayat dibaca ulang sendiri; 0 = tidak ada yang dijadwalkan. */
    val serverRetryIn: Int = 0,
    val sending: Boolean = false,
    /** Pesan yang baru dikirim, sampai muncul sendiri di halaman. */
    val pending: String? = null,
    val pendingFiles: List<MediaItem> = emptyList(),
    /** Persen lampiran besar yang sudah terunggah; null = tidak sedang mengunggah. */
    val uploading: Int? = null,
    /** Isi halaman tepat sebelum [pending] dikirim; menentukan letaknya dan mana balasannya. */
    val before: List<ChatMessage> = emptyList(),
    val waitingReply: Boolean = false,
    /** Halaman masih mengaku menulis, padahal isinya sudah lama tidak bergerak. */
    val stalled: Boolean = false,
    val notice: ChatNotice? = null,
    /** Kapan [page] terakhir terbaca. */
    val pageAt: Long = 0,
    /** Server langsung terbukti bisa dipakai akun ini, jadi mengirim tidak perlu menunggu halaman. */
    val line: Boolean = false,
    /** UUID obrolan baru yang belum terbuka di halaman Muse. */
    val draft: String? = null,
    /** Balasan yang sedang mengalir dari server. */
    val stream: String? = null,
    /** Jalur pesan terakhir, untuk "Info jalur chat". */
    val lastSend: RouteReport? = null
) {
    val onMain: Boolean get() = draft == null && (page.path.isBlank() || page.path == MAIN)
    val busy: Boolean get() = !stalled && (draft == null && page.stop || waitingReply)

    /** Obrolan yang sedang tampil, menurut server; null = obrolan utama. */
    val session: String? get() = draft ?: SESSION_PATH.matchEntire(page.path)?.groupValues?.get(1)
    /** Obrolannya dikenal server. Jalur halaman lain hanya bisa ditulis lewat halamannya. */
    val direct: Boolean get() = line && (onMain || session != null)
    val canSend: Boolean get() = live || direct

    /** Isi halaman, selama halaman memang menampilkan obrolan ini. */
    private val shown: List<ChatMessage> get() = if (draft == null) page.messages else emptyList()
    internal val base: List<ChatMessage> get() = shown

    /** Riwayat server hanya untuk obrolan pemiliknya. Halaman yang tertidur kalah dari server. */
    val messages: List<ChatMessage> get() {
        val known = if (server.session == session && (onMain || session != null)) server.messages else emptyList()
        return when {
            shown.isEmpty() -> resolve(known, emptyList())
            !live && server.at > pageAt && known.isNotEmpty() -> resolve(known, shown).ifEmpty { shown }
            else -> withMedia(resolve(known, shown), shown)
        }
    }

    /** Obrolan di menu: dari halaman, dilengkapi daftar server. */
    val threads: List<ChatThread> get() = (page.threads + server.sessions
        .filter { it.isThread && !it.isPrimary && !it.archived }
        .map { ChatThread(threadPath(it.id), it.title.ifBlank { it.snippet }.ifBlank { it.id.take(8) }) })
        .distinctBy { it.path }

    private val fresh: List<ChatMessage> get() = shown.takeLast(
        if (before.isEmpty() && pending != null) sinceMine(pending) else freshCount(before, shown)
    )

    /** Dikirim sebelum isi halaman terbaca: riwayat lama yang menyusul muncul bukan balasannya. */
    private fun sinceMine(text: String): Int {
        val mine = shown.indexOfLast { it.role == "user" && textKey(it.text) == textKey(text) }
        return when {
            mine >= 0 -> shown.size - mine
            shown.any { it.role == "user" } -> 0
            else -> shown.size
        }
    }

    /** Sudah ada kata dari Muse sejak pesan terakhir dikirim dari sini. */
    val replied: Boolean get() = fresh.lastOrNull()?.role == "assistant"
    /** Pesan user mana pun yang baru muncul di halaman, walau tampil sedikit berbeda dari yang diketik. */
    val arrived: Boolean get() = fresh.any { it.role == "user" }

    /**
     * Isi layar dari yang paling lama ke yang paling baru. Pesan yang barusan dikirim berdiri
     * setelah semua yang sudah ada saat dikirim, dan sebelum apa pun yang muncul sesudahnya.
     */
    val timeline: List<ChatLine> get() {
        val lines = messages.map { ChatLine(it) }
        val coming = listOfNotNull(stream?.takeUnless { replied }?.let { ChatLine(ChatMessage("assistant", it)) })
        val mine = ChatLine(ChatMessage("user", pending ?: return lines + coming, pendingFiles.size, pendingFiles), local = true)
        val at = (lines.size - fresh.size).coerceAtLeast(0)
        val after = lines.drop(at).filterNot {
            pendingFiles.isNotEmpty() && it.message.role == "user" && it.message.files.isEmpty() &&
                textKey(it.message.text) == textKey(pending)
        }
        return lines.take(at) + mine + after + coming
    }

    /** [shown] diawali riwayat server, dan server masih menyimpan yang lebih lama lagi. */
    fun olderOnServer(shown: List<ChatLine>): Boolean =
        server.hasMore && shown.count { !it.local }.let { it > 0 && it > base.size }

    companion object {
        const val MAIN = "/"
        private val SESSION_PATH = Regex("/thread/([A-Za-z0-9-]{8,64})")
        fun threadPath(session: String) = "/thread/$session"
    }
}

/**
 * Tampilkan layar native? Halaman web (login) dipakai selama akun belum terbukti login.
 *
 * Halaman muse.ai saat logout pun punya kolom chat, jadi [ChatState.live] saja tidak cukup:
 * tanpa bukti login positif (server bilang aktif/terbatas, ada cookie sesi, atau kolom chat
 * pernah hidup di sesi login akun ini) layar native tidak ditampilkan. Kalau server jelas bilang
 * LOGOUT dan tidak ada cookie sesi, selalu halaman login. Akun tidur/belum dicek tetap boleh
 * dibuka untuk memastikan, tapi tampil web dulu sampai loginnya terbukti.
 */
fun showsNativeChat(
    enabled: Boolean, state: ChatState, accountId: String, token: TokenStatus?, hasSession: Boolean = false
): Boolean {
    if (!enabled) return false
    val chat = state.takeIf { it.accountId == accountId }
    // Server menolak sesi dan tidak ada cookie: belum login, tampilkan halaman login.
    if (token == TokenStatus.LOGOUT && !hasSession) return false
    val signedIn = token == TokenStatus.AKTIF || token == TokenStatus.TERBATAS ||
        hasSession || chat?.wasLive == true
    return signedIn && (chat?.live == true || chat?.wasLive == true || token != null)
}

/** Halaman Muse di belakang layar, sejauh yang dibutuhkan chat native. */
internal interface ChatDriver {
    /** Boleh dibaca sekarang: aplikasi di depan, WebView hidup, halaman selesai dimuat. */
    fun ready(accountId: String): Boolean
    suspend fun probe(accountId: String, known: String): Automation.ChatProbe?
    /** Tulis ke kolom chat halaman lalu kirim; true bila kolomnya sudah kosong lagi. */
    suspend fun send(account: Account, text: String): Boolean
    suspend fun openThread(accountId: String, path: String)
    suspend fun openThreadList(accountId: String): Boolean
    suspend fun newThread(accountId: String): Boolean
}

/** Mesin chat native untuk satu akun yang sedang dibuka. Dipanggil dari main thread. */
internal class ChatController(
    private val scope: CoroutineScope,
    private val driver: ChatDriver,
    private val server: ServerChat,
    private val fastMs: Long = 700L,
    private val idleMs: Long = 1_500L,
    /** Balasan yang sudah tampil dan selama ini tidak bertambah dianggap selesai. */
    private val quietMs: Long = 20_000L,
    /** Tanpa kabar selama ini, indikator menulis dimatikan. */
    private val timeoutMs: Long = 90_000L,
    /** Jeda baca ulang riwayat server setelah gagal; berlipat dua sampai [historyMaxMs]. */
    private val historyRetryMs: Long = 30_000L,
    private val historyMaxMs: Long = 5 * 60_000L,
    private val shared: (String) -> SharedLine? = { null },
    /** Kirim langsung lewat server; null = hanya lewat halaman. */
    private val lane: MuseLane? = null,
    private val turnMs: Long = 10 * 60_000L,
    private val cookie: (String) -> SessionCookie
) {
    private val _state = MutableStateFlow(ChatState())
    val state: StateFlow<ChatState> = _state
    private var follow: Job? = null
    private var load: Job? = null
    private var account: Account? = null
    @Volatile private var sends = 0
    private var failures = 0
    /** Obrolan yang riwayatnya terakhir diminta, supaya yang gagal tidak diminta terus-menerus. */
    private var asked: String? = null
    /** Giliran yang sedang diikuti langsung dari server. */
    private var turn: Job? = null

    fun open(account: Account) {
        this.account = account
        if (_state.value.accountId != account.id) {
            close()
            _state.value = ChatState(accountId = account.id)
        }
        if (follow?.isActive == true) return
        follow = scope.launch { follow(account.id) }
        // Yang gagal atau sudah lama dibaca ulang tiap chat dibuka, tidak menunggu jadwalnya.
        val server = _state.value.server
        if (server.routes.none { it.ok } || System.currentTimeMillis() - server.at > STALE_MS) refreshServer(account)
    }

    /** Berhenti memantau; percakapan yang sudah tampil tetap diingat untuk dibuka lagi. */
    fun pause() { follow?.cancel(); follow = null }

    fun close() {
        pause()
        failures = 0
        asked = null
        load?.cancel()
        turn?.cancel()
        _state.value = ChatState()
    }

    /** Sesi akun ini berakhir: jangan sisakan percakapannya di layar. */
    fun forget(accountId: String) { if (_state.value.accountId == accountId) close() }

    private fun patch(id: String, change: (ChatState) -> ChatState) =
        _state.update { if (it.accountId == id) change(it) else it }

    fun refreshServer(account: Account) {
        if (load?.isActive == true || !account.isMuseAi) return
        // Obrolan baru yang belum dikirimi apa-apa belum ada di server.
        val target = _state.value.takeIf { it.accountId == account.id }
            ?.run { if (draft != null && server.session != draft) null else session }
        asked = target
        load = scope.launch {
            patch(account.id) { it.copy(serverLoading = true, serverRetryIn = 0) }
            try {
                val session = cookie(account.id)
                val snapshot = withContext(Dispatchers.IO) {
                    server.load(session, shared(account.id), target) { failed ->
                        patch(account.id) { it.copy(server = it.server.copy(routes = failed.routes)) }
                    }
                }
                val ok = snapshot.routes.any { route -> route.ok }
                failures = if (ok) 0 else failures + 1
                // Jalur BACA RE kedua: daftar obrolan asli. Hanya dicoba kalau riwayat sudah tembus,
                // supaya tidak menambah beban saat gateway memang sedang menolak. Gagalnya tidak
                // menjatuhkan riwayat; cuma muncul jujur di "Info jalur chat".
                val enriched = if (ok) withContext(Dispatchers.IO) {
                    val (route, sess) = server.sessions(session, shared(account.id))
                    snapshot.copy(routes = snapshot.routes + route, sessions = sess)
                } else snapshot
                patch(account.id) {
                    // Gangguan sesaat tidak menghapus riwayat yang sudah terbaca.
                    it.copy(
                        server = if (ok) enriched else it.server.copy(routes = enriched.routes),
                        // Obrolan yang tidak ada bukan berarti servernya tidak bisa dipakai.
                        line = lane != null && (ok || it.line && target != null)
                    )
                }
            } finally { patch(account.id) { it.copy(serverLoading = false) } }
        }
    }

    private suspend fun follow(id: String) {
        var mark = ""
        var still = 0L
        var waited = 0L
        while (true) {
            val probe = if (driver.ready(id)) driver.probe(id, mark) else null
            when {
                probe == null -> { mark = ""; patch(id) { it.copy(live = false) } }
                probe.page != null -> {
                    mark = probe.mark
                    if (probe.page.messages != _state.value.page.messages || !_state.value.busy) still = 0L
                    val opened = probe.page.composer && !_state.value.live
                    patch(id) { applied(it, probe.page) }
                    // Baru login: percobaan baca server sebelumnya pasti ditolak, jadi ulangi.
                    if (opened && _state.value.server.routes.none { it.ok }) account?.let(::refreshServer)
                }
            }
            val now = _state.value
            // Pindah obrolan: ambil riwayat obrolan itu juga.
            if (now.line && now.draft == null && (now.onMain || now.session != null) &&
                now.server.session != now.session && asked != now.session) account?.let(::refreshServer)
            // Balasan yang mengalir dari server tidak perlu dikejar dengan membaca halaman cepat-cepat.
            val following = turn?.isActive == true
            val pace = if ((now.busy || now.sending) && !following) fastMs else idleMs
            if (following) still = 0L
            // Tombol stop yang tertinggal di halaman tidak boleh menahan indikatornya selamanya.
            if (now.busy && !now.sending) {
                still += pace
                val limit = if (now.replied) quietMs else timeoutMs
                if (still >= limit) patch(id) { it.copy(stalled = true, waitingReply = false) }
            }
            // Riwayat yang gagal dibaca dicoba terus selama chat ini dibuka, makin lama makin jarang.
            if (now.serverLoading || now.server.routes.isEmpty() || now.server.routes.any { it.ok }) waited = 0
            else {
                waited += pace
                val gap = (historyRetryMs shl (failures - 1).coerceIn(0, 10)).coerceAtMost(historyMaxMs)
                if (waited >= gap) { waited = 0; account?.let(::refreshServer) }
                else ((gap - waited + 999) / 1000).toInt().let { left ->
                    if (left != now.serverRetryIn) patch(id) { it.copy(serverRetryIn = left) }
                }
            }
            delay(pace)
        }
    }

    private fun applied(old: ChatState, page: ChatPage): ChatState {
        val next = old.copy(
            page = page, live = page.composer, wasLive = old.wasLive || page.composer,
            pageAt = System.currentTimeMillis(),
            draft = old.draft?.takeUnless { page.path == ChatState.threadPath(it) }
        )
        // Halaman masih di obrolan lain: isinya tidak bicara soal pesan yang sedang dikirim.
        if (next.draft != null) return next
        return next.copy(
            // Halaman belum tentu memuat lampirannya; gelembung sendiri bertahan sampai riwayat server terbaca.
            pending = next.pending.takeUnless { next.arrived && next.pendingFiles.isEmpty() },
            waitingReply = next.waitingReply && (page.stop || !next.replied),
            stalled = next.stalled && page.messages == old.page.messages && page.stop == old.page.stop
        )
    }

    /**
     * Kirim langsung lewat server bila sudah terbukti jalan; halaman Muse hanya cadangan untuk pesan
     * yang PASTI belum sampai. [done] true bila pesannya diterima.
     */
    fun send(account: Account, text: String, files: List<Outgoing> = emptyList(), done: (Boolean) -> Unit) {
        val before = _state.value
        if (before.accountId != account.id || !before.canSend || before.sending || text.isBlank() && files.isEmpty()) return done(false)
        val ticket = ++sends
        scope.launch {
            patch(account.id) {
                it.copy(sending = true, pending = text, pendingFiles = files.map { f -> f.shown() }, uploading = null,
                    before = it.base, stalled = false, notice = null, stream = null)
            }
            if (lane != null && before.direct) {
                val refused = byServer(lane, account, text, files, before, ticket, done) ?: return@launch
                patch(account.id) { it.copy(uploading = null, lastSend = RouteReport(ChatStream.SEND, false, refused)) }
                if (!before.live || before.draft != null || files.isNotEmpty()) {
                    patch(account.id) {
                        it.copy(sending = false, pending = null, pendingFiles = emptyList(),
                            notice = if (files.isEmpty()) ChatNotice.SEND_FAILED else ChatNotice.MEDIA_FAILED)
                    }
                    return@launch done(false)
                }
            } else if (files.isNotEmpty()) {
                patch(account.id) {
                    it.copy(sending = false, pending = null, pendingFiles = emptyList(), notice = ChatNotice.MEDIA_FAILED,
                        lastSend = RouteReport(ChatStream.SEND, false, "jalur server belum siap, lampiran tidak dikirim"))
                }
                return@launch done(false)
            }
            // Halaman bisa berpindah obrolan sendiri; jangan sampai pesan masuk ke tempat lain.
            val now = driver.probe(account.id, "")?.page
            if (now != null) patch(account.id) { it.copy(page = now, before = now.messages) }
            val problem = when {
                now == null || !now.composer -> ChatNotice.SEND_FAILED
                now.path != before.page.path -> ChatNotice.MOVED
                else -> if (driver.send(account, text)) null else ChatNotice.NOT_SENT
            }
            patch(account.id) {
                val done = it.copy(sending = false, notice = problem, waitingReply = problem == null,
                    lastSend = RouteReport("halaman Muse", problem == null,
                        it.lastSend?.takeUnless { r -> r.ok }?.let { r -> "cadangan, server: ${r.detail}" } ?: "server belum siap"))
                // Balasan kilat bisa sudah terbaca selagi proses kirimnya belum selesai.
                if (problem == null) applied(done, done.page) else done.copy(pending = null)
            }
            done(problem == null)
            if (problem == null) {
                // Balasan yang tak kunjung terbaca tidak boleh membuat indikatornya macet.
                delay(timeoutMs)
                if (ticket == sends) patch(account.id) {
                    // Belum dijawab dan tidak ada di halaman: jangan terus tampil seolah terkirim.
                    it.copy(waitingReply = false, pending = it.pending.takeIf { _ -> it.replied })
                }
            }
        }
    }

    /** Mengembalikan alasan bila pesannya pasti belum terkirim; null = sudah ditangani di sini. */
    private suspend fun byServer(
        lane: MuseLane, account: Account, text: String, files: List<Outgoing>, start: ChatState, ticket: Int, done: (Boolean) -> Unit
    ): String? {
        val id = account.id
        val began = System.currentTimeMillis()
        // Pesan berikutnya boleh menyusul; hanya giliran terbaru yang mengatur layar.
        fun mine(change: (ChatState) -> ChatState) = patch(id) { if (ticket == sends) change(it) else it }
        turn = currentCoroutineContext()[Job]
        val outcome = withContext(Dispatchers.IO) {
            lane.ask(id, start.session, text, turnMs, fresh = start.draft != null, files = files, watcher = object : TurnWatcher() {
                override fun uploading(part: Float) = mine { it.copy(uploading = (part * 100).toInt()) }
                override fun accepted() {
                    val took = System.currentTimeMillis() - began
                    scope.launch {
                        val here = ticket == sends
                        patch(id) {
                            it.copy(sending = false, uploading = null, waitingReply = it.waitingReply || here,
                                lastSend = RouteReport(ChatStream.SEND, true, "diterima server dalam $took ms"))
                        }
                        // Obrolannya sekarang ada di server; halaman boleh menyusul membukanya.
                        if (here) start.draft?.let { driver.openThread(id, ChatState.threadPath(it)) }
                        done(true)
                    }
                }
                override fun writing(text: String) = mine { it.copy(stream = text) }
            })
        }
        when (outcome) {
            is Outcome.NotSent -> { turn = null; return outcome.reason }
            is Outcome.Unsure -> {
                patch(id) {
                    it.copy(sending = false, pending = null, pendingFiles = emptyList(), uploading = null,
                        waitingReply = false, notice = ChatNotice.UNSURE,
                        lastSend = RouteReport(ChatStream.SEND, false, outcome.reason))
                }
                done(false)
            }
            is Outcome.Replied -> {
                // Riwayat server jadi pegangan, supaya hasilnya tetap tampil walau halamannya tidur.
                val session = cookie(id) // milik WebView: ambil di thread utama
                val fresh = withContext(Dispatchers.IO) { server.load(session, shared(id), start.session) }
                mine {
                    val read = fresh.at > 0 && it.session == fresh.session
                    val next = if (read) it.copy(
                        server = fresh.copy(routes = fresh.routes + it.server.routes.filter { r -> r.route == ServerChat.SESSIONS },
                            sessions = it.server.sessions)
                    ) else it
                    val visible = read && fresh.messages.any { m ->
                        m.role == "user" && textKey(m.text) == textKey(text) && m.files.size >= files.size
                    }
                    // Percakapan bermedia ditampilkan menurut server walau halamannya hidup.
                    val shown = visible && (!next.live || fresh.messages.any { m -> m.files.isNotEmpty() })
                    next.copy(
                        waitingReply = false,
                        pending = next.pending.takeUnless { shown },
                        pendingFiles = if (shown) emptyList() else next.pendingFiles,
                        stream = next.stream.takeUnless { shown || next.replied }
                    )
                }
                if (start.draft != null) {
                    val (_, sessions) = withContext(Dispatchers.IO) { server.sessions(session, shared(id)) }
                    if (sessions.isNotEmpty()) patch(id) { it.copy(server = it.server.copy(sessions = sessions)) }
                }
            }
        }
        return null
    }

    fun openThread(accountId: String, path: String) {
        if (path != ChatState.MAIN && !THREAD_PATH.matches(path)) return
        scope.launch { driver.openThread(accountId, path) }
        moved(accountId)
    }

    /**
     * Obrolan baru. Di server ia lahir dari pesan pertama ke UUID buatan sendiri, jadi cukup
     * menyiapkan layar kosong. Tanpa jalur server: tombol di halaman Muse, atau obrolan utama.
     */
    fun newThread(accountId: String) {
        if (_state.value.accountId == accountId && _state.value.line) {
            moved(accountId)
            patch(accountId) { it.copy(draft = java.util.UUID.randomUUID().toString()) }
            return
        }
        scope.launch {
            if (driver.newThread(accountId)) moved(accountId)
            else { driver.openThread(accountId, ChatState.MAIN); moved(accountId) }
        }
    }

    fun loadThreads(accountId: String) { scope.launch { driver.openThreadList(accountId) } }

    private fun moved(accountId: String) {
        // Balasan yang masih mengalir milik obrolan sebelumnya; jangan tampil di obrolan tujuan.
        if (_state.value.accountId == accountId) { sends++; turn = null }
        patch(accountId) { it.copy(pending = null, pendingFiles = emptyList(), uploading = null, before = emptyList(), waitingReply = false, stalled = false, notice = null,
            draft = null, stream = null) }
    }

    fun clearNotice() = _state.update { it.copy(notice = null) }

    private companion object {
        const val STALE_MS = 5 * 60_000L
        val THREAD_PATH = Regex("/(?:c|chat|thread|s)/[^/?#\\s]{1,200}", RegexOption.IGNORE_CASE)
    }
}
