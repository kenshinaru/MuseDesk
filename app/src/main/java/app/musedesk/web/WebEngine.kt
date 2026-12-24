package app.musedesk.web

import android.annotation.SuppressLint
import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.content.MutableContextWrapper
import android.graphics.Bitmap
import android.net.Uri
import android.net.http.SslError
import android.os.Environment
import android.view.View
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.Profile
import androidx.webkit.ProfileStore
import androidx.webkit.UserAgentMetadata
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import app.musedesk.approver.MuseGateway
import app.musedesk.approver.SessionCookie
import app.musedesk.approver.SessionUnreadable
import app.musedesk.data.Account
import app.musedesk.dom.DomScripts
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

enum class AccountStatus { SLEEPING, LOADING, ACTIVE, ERROR }

data class AccountRuntime(
    val status: AccountStatus = AccountStatus.SLEEPING,
    /** Naik tiap WebView dibuat; dipakai UI sebagai key agar view mati tidak dipakai lagi. */
    val generation: Int = 0,
    val title: String = "",
    val url: String = "",
    val loading: Boolean = false,
    val progress: Int = 0,
    val canGoBack: Boolean = false,
    val canGoForward: Boolean = false,
    val generating: Boolean = false,
    val unread: Boolean = false,
    /** Kegagalan nyata pada halaman utama (jaringan, SSL, renderer mati). */
    val error: String = "",
    /** Error console terakhir setelah noise iklan disaring; hanya diagnostik. */
    val consoleErrors: List<String> = emptyList(),
    val health: PageHealth? = null,
    /** Halaman selesai dimuat tapi tetap kosong setelah pemulihan otomatis. */
    val blank: Boolean = false,
    val healing: Boolean = false
) {
    val hasProblem: Boolean get() = error.isNotBlank() || blank
}

/** Semua fungsi dipanggil dari main thread; hanya [eval] yang berpindah sendiri. */
class WebEngine(private val appContext: Context) {

    private class Session(val view: WebView, val configKey: String, val defaultUa: String) {
        var lastActiveAt = System.currentTimeMillis()
        var shown = false
        var mainFailed = false
        var httpStatus = 0
        var needsCheck = false
        var healStep = 0
        var mobileFallback = false
        var healthJob: Job? = null
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val prefs = appContext.getSharedPreferences("web-engine", Context.MODE_PRIVATE)
    private val sessions = LinkedHashMap<String, Session>()
    private var generations = 0
    private val _runtime = MutableStateFlow<Map<String, AccountRuntime>>(emptyMap())
    val runtime: StateFlow<Map<String, AccountRuntime>> = _runtime

    /** Diisi MainActivity untuk file picker dari halaman web. */
    var fileChooser: ((ValueCallback<Array<Uri>>) -> Unit)? = null

    /** Diisi MainActivity: minta izin Android (mic/kamera) lalu jawab permintaan halaman. */
    var permissionRequester: ((PermissionRequest) -> Unit)? = null

    val multiProfileSupported: Boolean by lazy {
        WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)
    }

    init {
        deletePendingProfiles()
    }

    private fun profileName(accountId: String) = "muse-acct-$accountId"

    private fun profile(accountId: String): Profile? = if (!multiProfileSupported) null
    else runCatching { ProfileStore.getInstance().getProfile(profileName(accountId)) }.getOrNull()

    /**
     * Cookie jar akun ini: milik WebView-nya selama hidup, selain itu milik profilnya. null bila
     * tidak bisa dibuka; tidak pernah jatuh ke jar bawaan, karena itu milik bersama.
     */
    private fun cookies(accountId: String): CookieManager? =
        if (!multiProfileSupported) CookieManager.getInstance()
        else sessions[accountId]?.view
            ?.let { runCatching { WebViewCompat.getProfile(it).cookieManager }.getOrNull() }
            ?: profile(accountId)?.cookieManager

    private fun museSession(accountId: String): String? =
        runCatching { storedSession(accountId) }.getOrNull()

    private fun storedSession(accountId: String): String? =
        (cookies(accountId) ?: throw SessionUnreadable()).getCookie(MUSE_ORIGIN).orEmpty()
            .split(';').map { it.trim() }
            .firstOrNull { it.startsWith("${MuseGateway.SESSION_COOKIE}=") }
            ?.substringAfter('=')?.takeIf { it.length > 10 }

    /** Akun hidup yang cookie sesi Muse-nya ada, artinya sudah login. */
    fun hasMuseSession(accountId: String) = museSession(accountId) != null

    /** Penanda perubahan sesi login, hanya untuk dibandingkan di memori. */
    fun sessionMark(accountId: String): Int? = museSession(accountId)?.hashCode()

    /**
     * Sesi untuk cek token; akun yang tidur pun bisa. Profilnya harus dimuat dulu supaya
     * cookie jar-nya terbuka.
     */
    internal fun storedSessionCookie(accountId: String): SessionCookie {
        if (multiProfileSupported) runCatching {
            ProfileStore.getInstance().getOrCreateProfile(profileName(accountId))
        }
        return sessionCookie(accountId)
    }

    /** Akses sesi untuk approver; selalu lewat cookie jar profil akun, tidak pernah disimpan. */
    internal fun sessionCookie(accountId: String): SessionCookie {
        if (multiProfileSupported) runCatching {
            ProfileStore.getInstance().getOrCreateProfile(profileName(accountId))
        }
        val agent = sessions[accountId]?.view?.settings?.userAgentString.orEmpty()
        return object : SessionCookie {
            override val userAgent = agent
            override suspend fun read() = withContext(Dispatchers.Main) { storedSession(accountId) }
            override suspend fun rotate(sent: String, setCookie: String) =
                withContext(Dispatchers.Main) {
                    // Halaman sudah logout atau merotasi sendiri: jangan ditimpa.
                    if (museSession(accountId) != sent) return@withContext
                    cookies(accountId)?.setCookie(MUSE_ORIGIN, setCookie)
                    flushCookies(accountId)
                }
        }
    }

    fun isAlive(accountId: String) = sessions.containsKey(accountId)
    fun view(accountId: String): WebView? = sessions[accountId]?.view
    fun lastActiveAt(accountId: String): Long = sessions[accountId]?.lastActiveAt ?: 0L

    /** Perubahan nilai ini berarti WebView harus dibuat ulang. */
    fun configKey(account: Account): String =
        listOf(account.url, account.userAgentMode, account.customUserAgent).joinToString("\n")

    private fun patch(id: String, change: (AccountRuntime) -> AccountRuntime) {
        _runtime.update { map -> map + (id to change(map[id] ?: AccountRuntime())) }
    }

    /** Untuk callback WebView: abaikan bila view itu sudah diganti/dihancurkan. */
    private fun patchFrom(id: String, view: WebView, change: (AccountRuntime) -> AccountRuntime) {
        if (sessions[id]?.view === view) patch(id, change)
    }

    fun obtain(account: Account, maxActive: Int, keepIds: Set<String>): WebView {
        sessions[account.id]?.let { existing ->
            if (existing.configKey == configKey(account)) {
                existing.lastActiveAt = System.currentTimeMillis()
                existing.view.settings.textZoom = account.zoom.coerceIn(50, 200)
                return existing.view
            }
            prefs.edit().remove(mobileOkKey(account.id)).apply()
            hibernate(account.id)
        }
        evictFor(account.id, maxActive, keepIds)
        return create(account)
    }

    /** Hibernasi yang paling lama tidak dipakai; yang sedang membalas dikorbankan terakhir. */
    private fun evictFor(accountId: String, maxActive: Int, keepIds: Set<String>) {
        while (sessions.size >= maxActive.coerceAtLeast(1)) {
            val victim = sessions.entries
                .filter { it.key !in keepIds && it.key != accountId }
                .minWithOrNull(
                    compareBy({ _runtime.value[it.key]?.generating == true }, { it.value.lastActiveAt })
                ) ?: break
            hibernate(victim.key)
        }
    }

    private fun create(account: Account): WebView {
        val id = account.id
        // Context bisa diganti ke Activity saat tampil (dialog JS & <select> butuh Activity)
        // tanpa membocorkan Activity ketika WebView hidup di latar.
        val webView = WebView(MutableContextWrapper(appContext))
        // WAJIB: tanpa ini Compose memberi WRAP_CONTENT dan Chromium memaksa tinggi
        // viewport jadi 0, sehingga halaman setinggi layar (muse.ai) tampak kosong.
        webView.layoutParams = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        )
        if (multiProfileSupported) runCatching {
            ProfileStore.getInstance().getOrCreateProfile(profileName(id))
            WebViewCompat.setProfile(webView, profileName(id))
        }
        val session = Session(webView, configKey(account), webView.settings.userAgentString)
        session.mobileFallback = account.userAgentMode == "auto" &&
            prefs.getBoolean(mobileOkKey(id), false)
        configure(webView.settings, account)
        applyUserAgent(session, account)
        cookies(id)?.run {
            setAcceptCookie(true)
            // Login Muse melewati domain lain; tanpa ini sesi tidak tersimpan.
            setAcceptThirdPartyCookies(webView, true)
        }
        webView.webViewClient = client(account, session)
        webView.webChromeClient = chrome(id)
        webView.setDownloadListener { url, userAgent, disposition, mimeType, _ ->
            download(id, url, userAgent, disposition, mimeType)
        }
        sessions[id] = session
        generations += 1
        val generation = generations
        patch(id) {
            AccountRuntime(
                status = AccountStatus.LOADING, loading = true, generation = generation,
                url = account.url, unread = it.unread
            )
        }
        webView.loadUrl(account.url)
        return webView
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun configure(settings: WebSettings, account: Account) = with(settings) {
        javaScriptEnabled = true
        domStorageEnabled = true
        mediaPlaybackRequiresUserGesture = false
        loadWithOverviewMode = true
        useWideViewPort = true
        builtInZoomControls = true
        displayZoomControls = false
        // Popup login (Apple/Google) harus jalan di WebView yang sama;
        // multiple-windows dengan transport sendiri bikin halaman blank.
        setSupportMultipleWindows(false)
        javaScriptCanOpenWindowsAutomatically = true
        mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
        // Halaman web tidak perlu membaca file lokal; upload lewat file picker tetap jalan.
        allowFileAccess = false
        cacheMode = WebSettings.LOAD_DEFAULT
        textZoom = account.zoom.coerceIn(50, 200)
    }

    private fun applyUserAgent(session: Session, account: Account) {
        val settings = session.view.settings
        val desktop = when (account.userAgentMode) {
            "mobile" -> false
            "auto" -> !session.mobileFallback
            else -> true
        }
        settings.userAgentString = when {
            account.userAgentMode == "custom" && account.customUserAgent.isNotBlank() ->
                account.customUserAgent
            desktop -> UserAgents.desktop(session.defaultUa)
            else -> UserAgents.mobile(session.defaultUa)
        }
        // Client Hints harus sejalan dengan UA, kalau tidak situs bisa menyajikan
        // campuran layout desktop dan mobile.
        if (account.userAgentMode != "custom" &&
            WebViewFeature.isFeatureSupported(WebViewFeature.USER_AGENT_METADATA)
        ) runCatching {
            val builder = UserAgentMetadata.Builder(WebSettingsCompat.getUserAgentMetadata(settings))
                .setMobile(!desktop)
                .setPlatform(if (desktop) "Windows" else "Android")
            WebSettingsCompat.setUserAgentMetadata(settings, builder.build())
        }
    }

    private fun client(account: Account, session: Session) = object : WebViewClient() {
        private val id = account.id

        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            val scheme = request.url.scheme?.lowercase()
            if (scheme in WEB_SCHEMES) return false
            openExternal(view, request.url, scheme)
            return true
        }

        override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
            session.healthJob?.cancel()
            session.mainFailed = false
            session.needsCheck = false
            session.lastActiveAt = System.currentTimeMillis()
            patchFrom(id, view) {
                it.copy(status = AccountStatus.LOADING, loading = true, url = url, error = "",
                    consoleErrors = emptyList(), health = null, blank = false)
            }
        }

        override fun onPageFinished(view: WebView, url: String) {
            session.lastActiveAt = System.currentTimeMillis()
            patchFrom(id, view) {
                it.copy(
                    status = if (session.mainFailed) AccountStatus.ERROR else AccountStatus.ACTIVE,
                    loading = false, progress = 100, url = url, title = view.title.orEmpty(),
                    canGoBack = view.canGoBack(), canGoForward = view.canGoForward()
                )
            }
            flushCookies(id)
            if (sessions[id] === session && !session.mainFailed) checkHealth(account, session)
        }

        override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
            // Navigasi SPA tidak memicu onPageFinished; perbarui tombol kembali di sini.
            patchFrom(id, view) {
                it.copy(url = url, canGoBack = view.canGoBack(), canGoForward = view.canGoForward())
            }
        }

        private fun fail(view: WebView, message: String) {
            session.mainFailed = true
            session.healthJob?.cancel()
            patchFrom(id, view) {
                it.copy(status = AccountStatus.ERROR, loading = false, healing = false,
                    error = message)
            }
        }

        override fun onReceivedError(
            view: WebView, request: WebResourceRequest, error: WebResourceError
        ) {
            if (request.isForMainFrame) {
                fail(view, "${error.description} (${error.errorCode})")
            }
        }

        override fun onReceivedHttpError(
            view: WebView, request: WebResourceRequest, response: WebResourceResponse
        ) {
            if (request.isForMainFrame) session.httpStatus = response.statusCode
        }

        override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
            handler.cancel()
            // Tanpa pesan, sertifikat bermasalah hanya terlihat sebagai layar kosong.
            if (Uri.parse(error.url).host == Uri.parse(view.url ?: account.url).host) {
                fail(view, "SSL/sertifikat bermasalah (${error.primaryError}). Cek jam HP & jaringan.")
            }
        }

        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            // Default-nya seluruh aplikasi ikut mati. Buang view ini, biarkan user memuat ulang.
            if (sessions[id]?.view === view) {
                hibernate(id)
                patch(id) {
                    it.copy(status = AccountStatus.ERROR, error = if (detail.didCrash())
                        "Renderer WebView crash" else "Renderer WebView dihentikan sistem (memori penuh)")
                }
            } else runCatching { view.destroy() }
            return true
        }
    }

    private fun chrome(id: String) = object : WebChromeClient() {
        override fun onProgressChanged(view: WebView, newProgress: Int) = patchFrom(id, view) {
            // Kelipatan 10 saja supaya UI tidak recompose puluhan kali per halaman.
            it.copy(progress = newProgress / 10 * 10, loading = newProgress < 100)
        }

        override fun onReceivedTitle(view: WebView, title: String) =
            patchFrom(id, view) { it.copy(title = title) }

        override fun onShowFileChooser(
            view: WebView, callback: ValueCallback<Array<Uri>>, params: FileChooserParams
        ): Boolean {
            val chooser = fileChooser ?: return false
            chooser(callback)
            return true
        }

        override fun onPermissionRequest(request: PermissionRequest) {
            val ask = permissionRequester
            if (ask == null) request.deny() else ask(request)
        }

        override fun onConsoleMessage(message: ConsoleMessage): Boolean {
            if (message.messageLevel() == ConsoleMessage.MessageLevel.ERROR) {
                sessions[id]?.let { session ->
                    patchFrom(id, session.view) {
                        it.copy(consoleErrors =
                            ConsoleNoise.append(it.consoleErrors, message.message().orEmpty()))
                    }
                }
            }
            return true
        }
    }

    // ---- Diagnosis & pemulihan halaman kosong ----

    /**
     * Probe DOM beberapa kali (SPA butuh waktu render). Bila tetap kosong: pulihkan
     * otomatis maksimal dua langkah, baru tampilkan kartu diagnosis.
     */
    private fun checkHealth(account: Account, session: Session) {
        session.healthJob?.cancel()
        if (!session.shown) {
            // WebView yang di-pause tidak merender; hasil probe-nya menyesatkan.
            session.needsCheck = true
            return
        }
        session.needsCheck = false
        val id = account.id
        session.healthJob = scope.launch {
            var health: PageHealth? = null
            for (wait in FIRST_PROBES_MS) {
                delay(wait)
                health = probe(id)
                if (health?.verdict == PageHealth.Verdict.OK) return@launch markHealthy(id, session)
            }
            if (health?.verdict == PageHealth.Verdict.BLANK && heal(account, session)) return@launch
            patch(id) { it.copy(blank = true, healing = false, health = health) }
            // Jaringan lambat: tutup kartunya sendiri kalau halaman akhirnya muncul.
            repeat(LATE_PROBES) {
                delay(LATE_PROBE_MS)
                val late = probe(id)
                if (late?.verdict == PageHealth.Verdict.OK) return@launch markHealthy(id, session)
            }
        }
    }

    private suspend fun probe(id: String) = PageHealth.parse(eval(id, DomScripts.pageHealth))

    private fun markHealthy(id: String, session: Session) {
        session.healStep = 0
        session.httpStatus = 0
        if (session.mobileFallback) prefs.edit().putBoolean(mobileOkKey(id), true).apply()
        patch(id) { it.copy(blank = false, healing = false, health = null) }
    }

    /** @return true bila satu langkah pemulihan dijalankan (halaman sedang dimuat ulang). */
    private suspend fun heal(account: Account, session: Session): Boolean {
        val step = session.healStep++
        when {
            step == 0 -> {
                patch(account.id) { it.copy(healing = true) }
                purgeCaches(account.id, session)
            }
            step == 1 && account.userAgentMode == "auto" -> {
                patch(account.id) { it.copy(healing = true) }
                session.mobileFallback = !session.mobileFallback
                prefs.edit().remove(mobileOkKey(account.id)).apply()
                applyUserAgent(session, account)
            }
            else -> return false
        }
        session.httpStatus = 0
        session.view.requestLayout()
        session.view.reload()
        return true
    }

    /** Service worker + cache basi dibuang; cookie/login tetap. */
    private suspend fun purgeCaches(id: String, session: Session) {
        eval(id, DomScripts.purgeWebCaches)
        delay(PURGE_SETTLE_MS)
        if (sessions[id] === session) session.view.clearCache(true)
    }

    fun httpStatus(accountId: String): Int = sessions[accountId]?.httpStatus ?: 0

    /** Muat ulang manual; membangunkan akun bila WebView-nya sudah tidak ada. */
    fun reload(account: Account, maxActive: Int, keepIds: Set<String>) {
        val session = sessions[account.id]
        if (session == null) {
            obtain(account, maxActive, keepIds)
            return
        }
        session.healStep = 0
        session.httpStatus = 0
        patch(account.id) { it.copy(error = "", blank = false, health = null) }
        if (session.view.url.isNullOrBlank()) session.view.loadUrl(account.url)
        else session.view.reload()
    }

    /** Tampil/sembunyi. onPause/onResume hanya dipanggil saat statusnya berubah. */
    fun setShown(account: Account, shown: Boolean) {
        val session = sessions[account.id] ?: return
        session.view.visibility = if (shown) View.VISIBLE else View.INVISIBLE
        if (shown) session.view.onResume() else session.view.onPause()
        if (session.shown == shown) return
        session.shown = shown
        if (shown) {
            session.lastActiveAt = System.currentTimeMillis()
            if (session.needsCheck) checkHealth(account, session)
        } else if (session.healthJob?.isActive == true) {
            session.healthJob?.cancel()
            session.needsCheck = true
        }
    }

    // ---- Siklus hidup ----

    fun hibernate(accountId: String) {
        val session = sessions.remove(accountId) ?: return
        session.healthJob?.cancel()
        flushCookies(accountId)
        runCatching {
            session.view.stopLoading()
            (session.view.parent as? ViewGroup)?.removeView(session.view)
            session.view.destroy()
        }
        patch(accountId) {
            AccountRuntime(generation = it.generation, url = it.url, title = it.title,
                unread = it.unread)
        }
    }

    fun hibernateInactive(keepIds: Set<String>) {
        sessions.keys.filter { it !in keepIds }.forEach { hibernate(it) }
    }

    /** Memori kritis: lepaskan yang tidak tampil dan tidak sedang membalas. */
    fun trimMemory(keepIds: Set<String>) {
        hibernateInactive(keepIds + _runtime.value.filterValues { it.generating }.keys)
    }

    /**
     * Hapus sesi login akun ini saja. Tanpa dukungan multi-profile semua akun berbagi
     * satu sesi, jadi [allowShared] harus eksplisit karena akun lain ikut keluar.
     */
    suspend fun clearSession(accountId: String, allowShared: Boolean = false) {
        prefs.edit().remove(mobileOkKey(accountId)).apply()
        val shared = !multiProfileSupported
        if (!shared || allowShared) {
            sessions[accountId]?.let { purgeCaches(accountId, it) }
        }
        hibernate(accountId)
        if (!shared || allowShared) runCatching {
            // Tanpa WebView hidup sejak app start, profilnya belum termuat: muat dulu.
            if (!shared) ProfileStore.getInstance().getOrCreateProfile(profileName(accountId))
            val profile = profile(accountId)
            val manager = cookies(accountId)
            if (manager != null) {
                withTimeoutOrNull(CLEAR_TIMEOUT_MS) {
                    suspendCancellableCoroutine { cont ->
                        manager.removeAllCookies { if (cont.isActive) cont.resume(Unit) }
                    }
                }
                (profile?.webStorage ?: WebStorage.getInstance()).deleteAllData()
                flushCookies(accountId)
            }
        }
        patch(accountId) { AccountRuntime(generation = it.generation) }
    }

    /**
     * Profil yang sudah termuat tidak bisa dihapus selama proses hidup, jadi foldernya
     * dijadwalkan dihapus saat aplikasi dibuka lagi.
     */
    suspend fun deleteSession(accountId: String) {
        if (multiProfileSupported) {
            prefs.edit().putStringSet(PENDING_DELETE, pendingDeletes() + accountId).apply()
        }
        clearSession(accountId)
        _runtime.update { it - accountId }
    }

    private fun pendingDeletes(): Set<String> =
        prefs.getStringSet(PENDING_DELETE, null).orEmpty().toSet()

    private fun deletePendingProfiles() {
        val pending = pendingDeletes()
        if (pending.isEmpty() || !multiProfileSupported) return
        val left = pending.filterTo(mutableSetOf()) { id ->
            runCatching { ProfileStore.getInstance().deleteProfile(profileName(id)) }.isFailure
        }
        prefs.edit().putStringSet(PENDING_DELETE, left).apply()
    }

    /** flush() memblokir untuk I/O, jadi jangan di main thread. */
    private fun flushCookies(accountId: String) {
        val manager = runCatching { cookies(accountId) }.getOrNull() ?: return
        scope.launch(Dispatchers.IO) { runCatching { manager.flush() } }
    }

    fun flushAllCookies() = sessions.keys.toList().forEach { flushCookies(it) }

    fun destroy() {
        sessions.keys.toList().forEach { id ->
            runCatching { cookies(id)?.flush() }
            hibernate(id)
        }
        fileChooser = null
        scope.cancel()
    }

    fun markGenerating(accountId: String, generating: Boolean, unread: Boolean? = null) {
        sessions[accountId]?.lastActiveAt = System.currentTimeMillis()
        patch(accountId) { it.copy(generating = generating, unread = unread ?: it.unread) }
    }

    fun markRead(accountId: String) = patch(accountId) { it.copy(unread = false) }

    /**
     * Callback evaluateJavascript tidak pernah datang bila view dihancurkan atau renderer
     * macet; batas waktu mencegah monitor balasan ikut berhenti selamanya.
     */
    suspend fun eval(accountId: String, script: String): String? =
        withContext(Dispatchers.Main.immediate) {
            val webView = view(accountId) ?: return@withContext null
            withTimeoutOrNull(EVAL_TIMEOUT_MS) {
                suspendCancellableCoroutine { cont ->
                    runCatching {
                        webView.evaluateJavascript(script) { if (cont.isActive) cont.resume(it) }
                    }.onFailure { if (cont.isActive) cont.resume(null) }
                }
            }
        }

    // ---- Tautan luar & unduhan ----

    private fun openExternal(view: WebView, uri: Uri, scheme: String?) {
        runCatching {
            val intent = if (scheme == "intent") {
                Intent.parseUri(uri.toString(), Intent.URI_INTENT_SCHEME)
            } else Intent(Intent.ACTION_VIEW, uri)
            // Halaman web tidak boleh memilih komponen internal aplikasi mana pun.
            intent.addCategory(Intent.CATEGORY_BROWSABLE)
            intent.component = null
            intent.selector = null
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val fallback = intent.getStringExtra("browser_fallback_url")
            runCatching { appContext.startActivity(intent) }.onFailure {
                if (fallback != null && URLUtil.isHttpsUrl(fallback)) view.loadUrl(fallback)
            }
        }
    }

    private fun download(
        id: String, url: String, userAgent: String?, disposition: String?, mimeType: String?
    ) {
        runCatching {
            val filename = URLUtil.guessFileName(url, disposition, mimeType)
            val request = DownloadManager.Request(Uri.parse(url)).apply {
                setMimeType(mimeType)
                userAgent?.let { addRequestHeader("User-Agent", it) }
                cookies(id)?.getCookie(url)?.let { addRequestHeader("Cookie", it) }
                setTitle(filename)
                setNotificationVisibility(
                    DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED
                )
                setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, filename)
            }
            (appContext.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager)
                .enqueue(request)
        }
    }

    private fun mobileOkKey(id: String) = "mobile_ok_$id"

    private companion object {
        const val MUSE_ORIGIN = "https://muse.ai"
        val WEB_SCHEMES = setOf("http", "https", "about", "data", "blob")
        val FIRST_PROBES_MS = longArrayOf(1_500, 3_000, 5_000)
        const val LATE_PROBES = 12
        const val LATE_PROBE_MS = 5_000L
        const val PURGE_SETTLE_MS = 600L
        const val EVAL_TIMEOUT_MS = 5_000L
        const val CLEAR_TIMEOUT_MS = 4_000L
        const val PENDING_DELETE = "pending_profile_delete"
    }
}
