package app.musedesk

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.text.TextLayoutResult
import app.musedesk.data.ChatGroup
import app.musedesk.data.GroupMessage
import app.musedesk.screens.GroupRoom
import app.musedesk.web.GroupPhase
import app.musedesk.approver.ApproverState
import app.musedesk.approver.ApproverStatus
import app.musedesk.components.Confirm
import app.musedesk.components.TabBar
import app.musedesk.data.Account
import app.musedesk.data.AccountUsage
import app.musedesk.data.Appearance
import app.musedesk.data.ContextCard
import app.musedesk.data.DeskSettings
import app.musedesk.data.DeskState
import app.musedesk.data.MediaItem
import app.musedesk.chat.*
import app.musedesk.data.RAW_PER_B
import app.musedesk.data.TokenInfo
import app.musedesk.data.TokenStatus
import app.musedesk.data.UsageDay
import app.musedesk.data.UsageLog
import app.musedesk.screens.ChatRouteDialog
import app.musedesk.screens.AccountEditor
import app.musedesk.screens.ChatActions
import app.musedesk.screens.NativeChat
import app.musedesk.screens.ThreadList
import app.musedesk.token.TokenCheck
import app.musedesk.token.TokenProblem
import app.musedesk.web.ChatMessage
import app.musedesk.screens.AccountsScreen
import app.musedesk.screens.HomeScreen
import app.musedesk.screens.SettingsScreen
import app.musedesk.screens.StageLayer
import app.musedesk.screens.ToolsScreen
import app.musedesk.theme.AppTheme
import app.musedesk.web.AccountRuntime
import app.musedesk.web.AccountStatus
import app.musedesk.web.PageHealth
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.Locale

/** Render tiap layar lalu pastikan tidak ada kata yang pecah di tengah. PNG: build/ui-shots. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class)
class UiRenderTest(private val device: String, private val qualifiers: String, private val scale: Int) {
    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun devices() = listOf(
            arrayOf("phone", "in-rID-w392dp-h800dp-xhdpi", 100),
            arrayOf("land", "in-rID-w800dp-h360dp-land-xhdpi", 100),
            arrayOf("small", "in-rID-w320dp-h568dp-xhdpi", 100),
            arrayOf("small-big-text", "in-rID-w320dp-h568dp-xhdpi", 140)
        )
    }

    init {
        RuntimeEnvironment.setQualifiers(qualifiers)
        // Bahasa aplikasi mengikuti HP; mesin tes berbahasa Inggris.
        Locale.setDefault(Locale("in", "ID"))
    }

    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val accounts = listOf(
        Account(id = "a", name = "muse 1", pinned = true),
        Account(id = "b", name = "Akun Muse Dengan Nama Sangat Panjang Sekali", group = "Kerjaan")
    )
    private val state = DeskState(
        accounts = accounts, activeAccountId = "a",
        cards = listOf(ContextCard(title = "Profil", content = "Isi kartu contoh")),
        settings = DeskSettings(appearance = Appearance(themeMode = "dark", textScale = scale))
    )
    private val now = System.currentTimeMillis()
    private fun withUsage(theme: String = "dark") = state.copy(
        settings = state.settings.copy(appearance = state.settings.appearance.copy(themeMode = theme)),
        usage = mapOf(
            "a" to AccountUsage(
                TokenInfo(TokenStatus.AKTIF, now - 300_000, "Muse Free", 12.0, "SUFFICIENT", "METERED",
                    now / 1000 + 86_400 * 4, 1_238_800_000, 60 * RAW_PER_B),
                (0L..13L step 2).map {
                    UsageDay(UsageLog.dateOf(now).minusDays(it).toString(), 9 + it.toInt() * 3, 1200, 15400, 7)
                }
            ),
            "b" to AccountUsage(
                TokenInfo(TokenStatus.TERBATAS, now, "Muse Free", 100.0, "EXHAUSTED", "METERED",
                    now / 1000 + 7_200, 0, 30 * RAW_PER_B),
                listOf(UsageDay(UsageLog.dateOf(now).toString(), 4, 90, 2100, 3))
            )
        )
    )

    private val tabs = listOf("Beranda", "Akun", "Chat", "Alat", "Pengaturan")

    private fun show(
        name: String, tab: Int, look: Appearance = state.settings.appearance,
        content: @Composable (DeskViewModel) -> Unit
    ) {
        val vm = DeskViewModel(RuntimeEnvironment.getApplication())
        rule.mainClock.autoAdvance = false
        rule.setContent {
            AppTheme(look) {
                Surface(color = MaterialTheme.colorScheme.background) {
                    Column(Modifier.fillMaxSize()) {
                        Box(Modifier.weight(1f)) { content(vm) }
                        TabBar(tabs, tab) {}
                    }
                }
            }
        }
        rule.mainClock.advanceTimeBy(800)
        shoot(name)
    }

    private fun shoot(name: String) {
        val view = rule.activity.window.decorView
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        rule.runOnUiThread { view.draw(Canvas(bitmap)) }
        val out = File(System.getProperty("ui.shots") ?: "build/ui-shots").apply { mkdirs() }
        File(out, "$name-$device.png").outputStream()
            .use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        val broken = mutableListOf<String>()
        fun walk(node: SemanticsNode) {
            val results = mutableListOf<TextLayoutResult>()
            node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(results)
            results.forEach { layout ->
                val text = layout.layoutInput.text.text
                for (line in 0 until layout.lineCount - 1) {
                    val end = layout.getLineEnd(line)
                    if (end in 1 until text.length && text[end - 1].isLetter() && text[end].isLetter())
                        broken += text
                }
                // Label pendek (tombol/tab/chip) tidak boleh terpotong elipsis.
                val last = layout.lineCount - 1
                if (text.length <= 12 && (layout.isLineEllipsized(last) ||
                        layout.getLineRight(last) - layout.getLineLeft(last) > layout.size.width + 1)) broken += "terpotong: $text"
            }
            node.children.forEach(::walk)
        }
        rule.onAllNodes(isRoot(), useUnmergedTree = true).fetchSemanticsNodes().forEach(::walk)
        assertTrue("$name/$device: $broken", broken.isEmpty())
    }

    @Test fun home() {
        var adds = 0
        show("home", 0) { HomeScreen(it, state, emptyMap(), {}, {}, { adds++ }) }
        rule.onNode(androidx.compose.ui.test.hasContentDescription("Tambah akun")).performClick()
        assertTrue("tombol + menambah akun", adds == 1)
        noButtons()
    }

    /** Dihapus atas permintaan user: token memperbarui diri, kartunya sendiri yang diketuk. */
    private fun noButtons() {
        for (gone in listOf("Cek status & token", "Buka chat", "Buka Akun", "Cek semua akun", "Login ulang", "Tambah"))
            rule.onNodeWithText(gone).assertDoesNotExist()
    }

    @Test fun homeEmpty() = show("home-empty", 0) {
        HomeScreen(it, DeskState(settings = state.settings), emptyMap(), {}, {}, {})
    }

    @Test fun homeAmoled() = show("home-amoled", 0, Appearance(themeMode = "amoled", textScale = scale)) {
        HomeScreen(it, withUsage("amoled"), emptyMap(), {}, {}, {}, approvers)
    }

    @Test fun accounts() {
        show("accounts", 1) { AccountsScreen(it, state, emptyMap()) {} }
        noButtons()
        rule.onNode(androidx.compose.ui.test.hasContentDescription("Tambah akun")).assertExists()
        rule.onAllNodesWithContentDescription("Aksi lainnya")[0].performClick()
        rule.mainClock.advanceTimeBy(500)
        rule.onNodeWithText("Hapus").assertExists()
        rule.onNodeWithText("Tidurkan").assertDoesNotExist()
    }

    @Test fun homeLight() = show("home-light", 0, Appearance(themeMode = "light", textScale = scale)) {
        HomeScreen(it, withUsage("light"), emptyMap(), {}, {}, {})
    }

    /** Kartu seperti mini app: badge, token tambahan, bar, jam cek, dan masalah cek. */
    @Test fun accountCard() {
        val data = withUsage("light").let { it.copy(
            accounts = accounts + Account(id = "c", name = "muse 3"),
            usage = it.usage + ("c" to AccountUsage(TokenInfo(TokenStatus.LOGOUT, now)))
        ) }
        val checks = mapOf("a" to TokenCheck(problem = TokenProblem.NO_NUMBERS, http = 403), "b" to TokenCheck(running = true))
        show("account-card", 1, data.settings.appearance) { AccountsScreen(it, data, emptyMap(), checks = checks) {} }
        rule.onNodeWithText("30,97B", substring = true).assertExists()
        rule.onNodeWithText("AKTIF").assertDoesNotExist()
        rule.onNodeWithText("Sesi aktif", substring = true).assertDoesNotExist()
        for (step in 1..3) {
            rule.onNode(androidx.compose.ui.test.hasScrollToIndexAction()).scrollBy(420f)
            shoot("account-card$step")
        }
    }

    private val talk = listOf(
        ChatMessage("user", "Bro, tolong rangkum **tiga** poin rapat tadi"),
        ChatMessage("assistant", "## Rangkuman\n1. Rilis pindah ke Jumat\n2. `build-apk.sh` dipakai untuk rilis\n3. Desain tetap"),
        ChatMessage("user", "sip"), ChatMessage("assistant", "", 2)
    )
    private val threads = listOf(ChatThread("/c/a", "Resep masak"), ChatThread("/c/b", "Judul obrolan yang lumayan panjang sekali buat satu baris"))

    @Test fun nativeChat() {
        val chat = ChatState("a", ChatPage(true, true, "/", threads, talk), live = true, pending = "lanjut poin nomor dua")
        show("chat-native", 2) { StageLayer(it, withUsage(), emptyMap(), true, false, chat, {}, {}) }
        rule.onNodeWithText("Obrolan utama").assertExists()
        rule.onNodeWithText("Muse lagi menulis…").assertExists()
        val media = rule.onNodeWithText("2 media · buka di halaman Muse").getUnclippedBoundsInRoot()
        assertTrue(media.top < rule.onNodeWithText("lanjut poin nomor dua").getUnclippedBoundsInRoot().top)
    }

    @Test fun nativeChatStates() {
        val chat = androidx.compose.runtime.mutableStateOf(ChatState("a", server = ServerSnapshot(talk.map { ServerMessage(it.role, it.text, it.media) }, hasMore = true)))
        var sent = ""
        show("chat-native-wait", 2) {
            NativeChat("a", chat.value, false, false, ChatActions(send = { text, _, done -> sent = text; done(true) }))
        }
        // Landscape: tautannya ada di atas daftar, di luar layar.
        if (device != "land") rule.onNodeWithText("Pesan yang lebih lama ada di halaman Muse").assertExists()
        // Riwayat server terbaca, tapi belum boleh mengirim.
        val send = rule.onNode(androidx.compose.ui.test.hasContentDescription("Kirim"))
        val box = rule.onNode(androidx.compose.ui.test.hasContentDescription("Pesan"))
        box.performTextInput("halo bro")
        rule.mainClock.advanceTimeBy(300)
        send.performClick()
        assertTrue(sent.isEmpty())
        rule.mainClock.advanceTimeBy(13_000)
        shoot("chat-native-stuck")
        chat.value = ChatState("a", ChatPage(true, path = "/c/x"), live = true, notice = ChatNotice.NOT_SENT)
        rule.mainClock.advanceTimeBy(500)
        rule.onNodeWithText("Belum ada pesan").assertExists()
        shoot("chat-native-notice")
        send.performClick()
        assertTrue(sent == "halo bro")
        rule.mainClock.advanceTimeBy(300)
        rule.onNodeWithText("Tulis pesan").assertExists()
    }

    /** Server siap: boleh kirim walau halamannya tidur, dan balasan tampil selagi ditulis. */
    @Test fun nativeChatDirect() {
        val history = ServerSnapshot(talk.map { ServerMessage(it.role, it.text, it.media, sure = true) }, at = 5,
            routes = listOf(RouteReport("/chat/history", true, "ok")))
        val chat = androidx.compose.runtime.mutableStateOf(ChatState("a", server = history, line = true))
        var sent = ""
        show("chat-direct", 2) {
            NativeChat("a", chat.value, false, false, ChatActions(send = { text, _, done -> sent = text; done(true) }))
        }
        rule.onNode(androidx.compose.ui.test.hasContentDescription("Pesan")).performTextInput("halo")
        rule.mainClock.advanceTimeBy(300)
        rule.onNode(androidx.compose.ui.test.hasContentDescription("Kirim")).performClick()
        assertTrue(sent == "halo")
        chat.value = chat.value.copy(pending = "halo", waitingReply = true, stream = "Hai, aku lagi")
        androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
        rule.mainClock.advanceTimeBy(500)
        val reply = rule.onNodeWithText("Hai, aku lagi").getUnclippedBoundsInRoot()
        assertTrue(reply.top > rule.onNodeWithText("halo").getUnclippedBoundsInRoot().top)
        rule.onNodeWithText("Muse lagi menulis…").assertDoesNotExist()
        shoot("chat-direct-stream")
        chat.value = chat.value.copy(pending = null, waitingReply = false, stream = null, notice = ChatNotice.UNSURE)
        androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
        rule.mainClock.advanceTimeBy(500)
        rule.onNodeWithText("Mungkin sudah sampai", substring = true).assertExists()
        shoot("chat-direct-unsure")
    }

    /** Foto, video, suara, dan dokumen di gelembung; gambarnya dibaca dari penyimpanan akun. */
    @Test fun chatMedia() {
        val picture = File.createTempFile("foto", ".jpg").apply {
            val image = Bitmap.createBitmap(320, 200, Bitmap.Config.ARGB_8888)
            Canvas(image).drawColor(android.graphics.Color.rgb(200, 60, 60))
            outputStream().use { image.compress(Bitmap.CompressFormat.JPEG, 80, it) }
        }
        // Pustaka native Robolectric harus menyiapkan dirinya di thread utama sebelum dipakai thread latar.
        android.graphics.BitmapFactory.decodeFile(picture.path)
        val port = object : app.musedesk.screens.MediaPort {
            override suspend fun thumbnail(item: MediaItem) = if (item.name == "hilang.png") throw java.io.IOException("berkasnya sudah tidak ada di Muse") else picture
            override suspend fun file(item: MediaItem, progress: (Float) -> Unit) = picture
        }
        fun item(kind: String, name: String, size: Long = 2_400_000) = MediaItem(kind, name, "x/y", "workspace/$name", size)
        val lines = listOf(
            ServerMessage("user", "ini berkasnya", 2, files = listOf(item("image", "foto liburan.jpg"), item("file", "Laporan Keuangan Kuartal Terakhir Yang Namanya Panjang.pdf")), sure = true),
            ServerMessage("assistant", "", 1, files = listOf(item("video", "klip.mp4")), sure = true),
            ServerMessage("assistant", "", 1, files = listOf(item("audio", "nada.mp3", 900)), sure = true),
            ServerMessage("assistant", "", 1, files = listOf(item("image", "hilang.png")), sure = true)
        )
        val chat = ChatState("a", server = ServerSnapshot(lines, at = 5, routes = listOf(RouteReport("/chat/history", true, "ok"))), line = true)
        show("chat-media", 2) { NativeChat("a", chat, false, false, ChatActions(media = port)) }
        fun settle() = repeat(20) { Thread.sleep(20); rule.mainClock.advanceTimeBy(100) }
        settle(); shoot("chat-media-end")
        rule.onNodeWithText("Gagal: berkasnya sudah tidak ada di Muse").assertExists()
        val list = rule.onAllNodes(androidx.compose.ui.test.hasScrollAction())
        list[0].performTouchInput { swipeDown() }; settle(); shoot("chat-media-middle")
        list[0].performTouchInput { swipeDown() }; settle(); shoot("chat-media-top")
        rule.onAllNodesWithContentDescription("Lampirkan")[0].performClick(); rule.mainClock.advanceTimeBy(500)
        rule.onNodeWithText("Foto & video").assertExists()
        rule.onNodeWithText("Dokumen & file lain").assertExists()
    }

    @Test fun attachStrip() {
        val file = File.createTempFile("lampiran", ".pdf").apply { writeText("x".repeat(3000)) }
        val removed = mutableListOf<String>()
        show("chat-attach", 2) {
            Column { app.musedesk.screens.AttachStrip(listOf(Outgoing(file, "Dokumen Penting Sekali 2026.pdf", "application/pdf"), Outgoing(file, "a.jpg", "image/jpeg")), true) { f -> removed += f.name } }
        }
        rule.onNode(androidx.compose.ui.test.hasContentDescription("Buang a.jpg")).performTouchInput { down(center); up() }
        assertTrue("$removed", removed == listOf("a.jpg") || device.startsWith("small"))
    }

    @Test fun threadList() = show("chat-threads", 2) {
        ThreadList(ChatState("a", ChatPage(true, path = "/c/a", threads = threads), live = true), ChatActions()) {}
    }

    /** Data token masuk, cek ulang, gagal, atau logout: kartu di bawahnya tidak boleh bergeser. */
    @Test fun accountCardStaysPut() {
        val filled = withUsage()
        val usage = androidx.compose.runtime.mutableStateOf(emptyMap<String, AccountUsage>())
        val checks = androidx.compose.runtime.mutableStateOf(emptyMap<String, TokenCheck>())
        val on = androidx.compose.runtime.mutableStateOf(mapOf("a" to ApproverStatus(ApproverState.CONNECTING)))
        show("accounts-empty", 1) { AccountsScreen(it, filled.copy(usage = usage.value), emptyMap(), on.value, checks.value) {} }
        // Kepala grup akun kedua berada persis di bawah kartu pertama.
        fun place(): Float {
            androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
            rule.mainClock.advanceTimeBy(500)
            return rule.onNodeWithText("Kerjaan", useUnmergedTree = true).getUnclippedBoundsInRoot().top.value
        }
        // Landscape: grup kedua di luar layar, jadi tidak ada di pohon LazyColumn.
        if (rule.onAllNodesWithText("Kerjaan").fetchSemanticsNodes().isEmpty()) return
        val start = place()
        fun same(what: String) = place().let { assertTrue("$device $what: $start -> $it", kotlin.math.abs(it - start) < 1f) }
        checks.value = mapOf("a" to TokenCheck(running = true)); same("mengecek")
        usage.value = filled.usage; checks.value = mapOf("a" to TokenCheck()); same("data masuk")
        shoot("accounts-steady")
        on.value = mapOf("a" to ApproverStatus(ApproverState.ACTIVE, 12, "registry.npmjs.org", stuck = 1)); if (scale == 100) same("approver")
        checks.value = mapOf("a" to TokenCheck(running = true)); if (scale == 100) same("cek ulang")
        // Huruf besar: teks peringatan memang butuh baris lebih, terbaca penuh lebih penting.
        if (scale > 100) return
        checks.value = mapOf("a" to TokenCheck(problem = TokenProblem.NO_NUMBERS, http = 403)); same("angka gagal")
        checks.value = mapOf("a" to TokenCheck(problem = TokenProblem.LOGIN_UNKNOWN)); same("belum pasti")
        shoot("accounts-unsure")
        usage.value = filled.usage + ("a" to AccountUsage(TokenInfo(TokenStatus.LOGOUT, now)))
        checks.value = mapOf("a" to TokenCheck(http = 401)); same("logout")
        shoot("accounts-logout")
    }

    /** Seluruh kartu akun aktif bisa diketuk, sisa tokennya terbaca, dan masalah login terbaca. */
    @Test fun homeAccountCard() {
        val used = withUsage()
        val data = androidx.compose.runtime.mutableStateOf(used)
        val checks = androidx.compose.runtime.mutableStateOf(mapOf("a" to TokenCheck(at = System.currentTimeMillis())))
        val opened = mutableListOf<String>()
        show("home-card", 0) { HomeScreen(it, data.value, emptyMap(), { id -> opened += id }, {}, {}, checks = checks.value) }
        fun settle(name: String) {
            androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
            rule.mainClock.advanceTimeBy(500)
            shoot(name)
        }
        rule.onNodeWithText("Muse Free - 30,97B/60B").assertExists()
        rule.onNodeWithText("muse 1").performClick()
        assertTrue("$opened", opened == listOf("a"))
        checks.value = mapOf("a" to TokenCheck(at = System.currentTimeMillis() - 42_000))
        settle("home-card")
        // Kartu simple: jam cek tidak ditampilkan, angkanya tetap.
        rule.onNodeWithText("dtk lalu", substring = true).assertDoesNotExist()
        rule.onNodeWithText("Muse Free - 30,97B/60B").assertExists()
        data.value = used.copy(usage = used.usage + ("a" to AccountUsage(TokenInfo(TokenStatus.LOGOUT, now))))
        checks.value = mapOf("a" to TokenCheck(http = 401))
        settle("home-logout")
        rule.onNodeWithText("Server Muse menolak sesi login akun ini (HTTP 401). Ketuk buat login ulang.").assertExists()
        rule.onNodeWithText("LOGOUT").assertDoesNotExist()
        rule.onNodeWithText("Server Muse menolak", substring = true).performClick()
        assertTrue("$opened", opened.size == 2)
        checks.value = mapOf("a" to TokenCheck(problem = TokenProblem.LOGIN_UNKNOWN))
        settle("home-unsure")
        rule.onNodeWithText("BELUM PASTI").assertDoesNotExist()
        rule.onNodeWithText("belum terbaca di HP", substring = true).assertExists()
        data.value = used.copy(usage = used.usage + ("a" to used.usage["b"]!!))
        checks.value = emptyMap()
        settle("home-limited")
        rule.onNodeWithText("TERBATAS").assertDoesNotExist()
        rule.onNodeWithText("Muse Free - 0B/30B (Terbatas)").assertExists()
    }

    /** Info jalur chat harus jujur: langkah yang gagal, percobaan berikutnya, dan umur riwayat yang tampil. */
    @Test fun chatRouteInfo() {
        val failed = ChatState("a", ChatPage(true, false, "/"), live = true, serverRetryIn = 24, server = ServerSnapshot(
            at = System.currentTimeMillis() - 180_000,
            routes = listOf(RouteReport("gateway", false, "percobaan ke-4, 1 VM > sesi > token > pintu gateway: ditolak gateway (HTTP 403)"))
        ))
        val chat = androidx.compose.runtime.mutableStateOf(failed)
        show("chat-route", 2) { ChatRouteDialog(chat.value, {}) {} }
        for (text in listOf("GAGAL  gateway: percobaan ke-4", "HTTP 403", "dicoba lagi sendiri dalam 24 dtk", "Terakhir terbaca: 3 mnt lalu"))
            rule.onNodeWithText(text, substring = true).assertExists()
        chat.value = failed.copy(serverRetryIn = 0, serverLoading = true)
        androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
        rule.mainClock.advanceTimeBy(300)
        rule.onNodeWithText("lagi mencoba menyambung", substring = true).assertExists()
        rule.onNodeWithText("dicoba lagi sendiri", substring = true).assertDoesNotExist()
    }

    /** Pesan baru selalu di bawah dan terlihat, kecuali user sedang membaca ke atas. */
    @Test fun chatFollowsTheNewestMessage() {
        val old = (1..40).map { ChatMessage(if (it % 2 == 0) "assistant" else "user", "pesan ke-$it") }
        fun at(messages: List<ChatMessage>, stop: Boolean = false) = ChatState("a", ChatPage(true, stop, "/", messages = messages), live = true)
        val chat = androidx.compose.runtime.mutableStateOf(at(old))
        show("chat-follow", 2) { NativeChat("a", chat.value, false, false, ChatActions()) }
        fun top(text: String) = rule.onNodeWithText(text).getUnclippedBoundsInRoot().top.value
        fun next(state: ChatState) {
            chat.value = state
            androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
            rule.mainClock.advanceTimeBy(800)
        }
        next(at(old).copy(sending = true, pending = "oi", before = old))
        next(at(old, stop = true).copy(waitingReply = true, pending = "oi", before = old))
        assertTrue(top("pesan ke-40") < top("oi") && top("oi") < top("Muse lagi menulis…"))
        // Balasannya terbaca lebih dulu daripada gelembung user.
        next(at(old + ChatMessage("assistant", "oi, sini bro")).copy(pending = "oi", before = old))
        assertTrue(top("oi") < top("oi, sini bro"))
        rule.onNodeWithText("Muse lagi menulis…").assertDoesNotExist()
        shoot("chat-follow")
        val now = old + ChatMessage("user", "oi") + ChatMessage("assistant", "oi, sini bro")
        next(at(now))
        for (i in 1..6) next(at(now + (1..i).map { ChatMessage("assistant", "baru $it") }))
        rule.onNodeWithText("baru 6").assertIsDisplayed()
        // Digeser ke atas: tidak ditarik paksa, ada tombol turun.
        rule.onNode(androidx.compose.ui.test.hasScrollToIndexAction()).performTouchInput { swipeDown() }
        rule.mainClock.advanceTimeBy(2_000)
        next(at(now + (1..7).map { ChatMessage("assistant", "baru $it") }))
        rule.onNodeWithText("baru 7").assertDoesNotExist()
        shoot("chat-scrolled")
        rule.onNode(androidx.compose.ui.test.hasContentDescription("Pesan terbaru")).performClick()
        rule.mainClock.advanceTimeBy(800)
        rule.onNodeWithText("baru 7").assertIsDisplayed()
        rule.onNode(androidx.compose.ui.test.hasContentDescription("Pesan terbaru")).assertDoesNotExist()
    }

    @Test fun homeQuota() = show("home-quota", 0) { HomeScreen(it, withUsage(), emptyMap(), {}, {}, {}) }.also {
        // 7 hari terakhir memuat hari ke-0, 2, 4, 6 akun a (9, 15, 21, 27) dan 4 turn akun b.
        rule.onNode(androidx.compose.ui.test.hasScrollToIndexAction()).also { list ->
            repeat(8) { if (rule.onAllNodesWithText("76 balasan · 7 hari").fetchSemanticsNodes().isEmpty()) list.scrollBy(300f) }
        }
        rule.onNodeWithText("76 balasan · 7 hari").assertExists()
        shoot("home-quota2")
    }

    @Test fun accountsQuota() =
        show("accounts-quota", 1) { AccountsScreen(it, withUsage(), emptyMap()) {} }

    private val approvers = mapOf(
        "a" to ApproverStatus(ApproverState.ACTIVE, 12, "registry.npmjs.org", stuck = 1),
        "b" to ApproverStatus(ApproverState.NEEDS_LOGIN)
    )

    @Test fun homeApprover() {
        val busy = withUsage().let { d -> d.copy(usage = d.usage + ("a" to UsageLog.recordApprovals(d.usage.getValue("a"), 128, now - 200_000))) }
        show("home-approver", 0) { HomeScreen(it, busy, mapOf("b" to AccountRuntime(generating = true)), {}, {}, {}, approvers) }
        rule.onNodeWithText("Approver aktif").assertExists()
        val line = rule.onNodeWithText("Approver aktif · 1 perlu manual · 12 disetujui · registry.npmjs.org", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val name = rule.onNodeWithText("muse 1", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue("persis di bawah nama", (line.top - name.bottom).value in 0f..12f)
        for (gone in listOf("AKTIF", "Akun Muse Dengan Nama Sangat Panjang Sekali")) rule.onNodeWithText(gone).assertDoesNotExist()
        rule.onNodeWithText("Sesi aktif", substring = true).assertDoesNotExist()
        for (step in 1..(if (device == "phone") 1 else 3)) {
            rule.onNode(androidx.compose.ui.test.hasScrollToIndexAction()).scrollBy(300f)
            shoot("home-approver${step + 1}")
        }
        rule.onNode(androidx.compose.ui.test.hasScrollToIndexAction()).scrollBy(2_000f)
        rule.onNodeWithText("Izin terakhir").assertExists()
        rule.onNodeWithText("3 mnt lalu · muse 1 · registry.npmjs.org").assertExists()
    }

    @Test fun accountsApprover() {
        show("accounts-approver", 1) { AccountsScreen(it, withUsage(), emptyMap(), approvers) {} }
        rule.onAllNodesWithContentDescription("Aksi lainnya")[0].performClick()
        rule.mainClock.advanceTimeBy(500)
        rule.onNodeWithText("Matikan approver").assertExists()
        shoot("accounts-approver-menu")
    }

    @Test fun usage() = usagePage("usage", "dark")

    @Test fun usageLight() = usagePage("usage-light", "light")

    private fun usagePage(name: String, theme: String) {
        val data = withUsage(theme)
        show("$name-menu", 3, data.settings.appearance) { ToolsScreen(it, data) {} }
        rule.onNode(androidx.compose.ui.test.hasScrollToIndexAction()).scrollBy(1500f)
        rule.onNodeWithText("Statistik pemakaian").performClick()
        rule.mainClock.advanceTimeBy(500)
        shoot(name)
        // Pilih akun pertama supaya metrik Kuota dan bar kuotanya ikut tampil.
        rule.onNodeWithText("Semua akun").performClick()
        rule.mainClock.advanceTimeBy(500)
        rule.onNodeWithText("muse 1").performClick()
        rule.mainClock.advanceTimeBy(500)
        rule.onNodeWithText("Kuota").performClick()
        rule.mainClock.advanceTimeBy(500)
        rule.onNodeWithText("49% kuota").assertExists()
        shoot("$name-account")
        rule.onNode(androidx.compose.ui.test.hasScrollToIndexAction()).scrollBy(900f)
        shoot("$name-end")
    }

    private fun androidx.compose.ui.test.SemanticsNodeInteraction.scrollBy(y: Float) {
        val action = fetchSemanticsNode().config[SemanticsActions.ScrollBy].action!!
        rule.runOnUiThread { action(0f, y) }
        rule.mainClock.advanceTimeBy(1500)
    }

    @Test fun editor() {
        show("editor", 1) { AccountEditor(accounts[1], close = {}, save = {}) }
        rule.onNodeWithText("Setujui akses jaringan otomatis").assertExists()
    }

    @Test fun tools() = show("tools", 3) { ToolsScreen(it, state) {} }

    @Test fun groupChat() {
        show("tools2", 3) { ToolsScreen(it, state) {} }
        rule.onNodeWithText("Group chat").performClick()
        rule.mainClock.advanceTimeBy(500)
        rule.onNodeWithText("Grup baru").assertExists()
        shoot("group-list")
    }

    /** Status tiap akun terlihat sendiri-sendiri, dan yang gagal menyebut sebabnya. */
    @Test fun groupRoom() {
        val phases = androidx.compose.runtime.mutableStateOf(mapOf("a" to GroupPhase.CONNECTING, "b" to GroupPhase.WAITING))
        val group = ChatGroup("g", "Tes", listOf("a", "b"), listOf(
            GroupMessage("1", "user", text = "Hai semua"),
            GroupMessage("2", "a", "muse 1", "Belum login. Buka akunnya dan login dulu.", failed = true),
            GroupMessage("3", "b", accounts[1].name, "Hai! Ada yang bisa **dibantu**?")
        ))
        show("group-room", 3) { GroupRoom(group, accounts, phases.value, true, {}, {}) { _, _ -> } }
        rule.onNodeWithText("menyambung…").assertExists()
        rule.onNodeWithText("lagi menulis…").assertExists()
        phases.value = mapOf("a" to GroupPhase.RETRYING, "b" to GroupPhase.DONE)
        androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
        rule.mainClock.advanceTimeBy(500)
        rule.onNodeWithText("belum tembus, dicoba sekali lagi…").assertExists()
        rule.onNodeWithText("lagi menulis…").assertDoesNotExist()
        shoot("group-room-retry")
    }

    @Test fun settings() {
        show("settings", 4) { SettingsScreen(it, state, {}, {}) }
        val list = rule.onNode(androidx.compose.ui.test.hasScrollToIndexAction())
        for (index in 1..5) {
            list.performScrollToIndexNow(index)
            shoot("settings$index")
        }
    }

    private fun androidx.compose.ui.test.SemanticsNodeInteraction.performScrollToIndexNow(i: Int) {
        val action = fetchSemanticsNode().config[SemanticsActions.ScrollToIndex].action!!
        rule.runOnUiThread { action(i) }
        rule.mainClock.advanceTimeBy(300)
    }

    @Test fun chatEmpty() = show("chat", 2) {
        StageLayer(it, DeskState(settings = state.settings), emptyMap(), true, false, goHome = {}, addAccount = {})
    }

    @Test fun chatProblem() = show("chatlive", 2) {
        val broken = AccountRuntime(
            status = AccountStatus.ACTIVE, url = "https://muse.ai/", blank = true,
            health = PageHealth("complete", "Muse", 12, 40, viewportWidth = 392, viewportHeight = 700),
            consoleErrors = listOf("Uncaught TypeError: contoh error yang lumayan panjang untuk kartu")
        )
        StageLayer(it, state, mapOf("a" to broken), true, false, goHome = {}, addAccount = {})
    }

    @Test fun deleteSheet() = show("sheet", 1) { Confirm("Hapus akun? muse 1", {}) {} }
}
