package app.musedesk.chat

import app.musedesk.approver.FakeCookie
import app.musedesk.approver.MuseGateway
import app.musedesk.data.Account
import app.musedesk.web.Automation.ChatProbe
import app.musedesk.web.ChatMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/** Chat native yang mengirim langsung lewat server, dengan halaman Muse sebagai cadangan. */
class DirectSendTest {
    private val server = MockWebServer()
    private val muse = FakeMuse(server)
    private val main = Executors.newSingleThreadExecutor { Thread(it, "utama") }.asCoroutineDispatcher()
    private val scope = CoroutineScope(main + SupervisorJob())
    private val account = Account(id = "a")

    private inner class Page : ChatDriver {
        @Volatile var ready = false
        @Volatile var path = "/"
        val sent = CopyOnWriteArrayList<String>()
        val opened = CopyOnWriteArrayList<String>()
        /** Halaman asli menampilkan isi obrolan yang sama dengan server. */
        private fun page() = ChatPage(true, path = path, messages = (muse.rows.filter { ChatState.threadPath(it.session ?: "") == path || it.session == null && path == "/" }
            .map { ChatMessage(it.role, it.text) } + sent.map { ChatMessage("user", it) }))
        override fun ready(accountId: String) = ready
        override suspend fun probe(accountId: String, known: String) =
            page().let { p -> p.hashCode().toString().let { ChatProbe(it, p.takeIf { _ -> it != known }) } }
        override suspend fun send(account: Account, text: String): Boolean { sent += text; return true }
        override suspend fun openThread(accountId: String, path: String) { opened += path; this.path = path }
        override suspend fun openThreadList(accountId: String) = false
        override suspend fun newThread(accountId: String) = error("tidak dipakai lagi bila server siap")
    }
    private val page = Page()
    private val client = muse.gateway.client()
    private val chat = ChatController(scope, page, ServerChat(client, listOf(1)), 5, 5, quietMs = 200, timeoutMs = 700,
        lane = MuseLane(client, object : AccountLines {
            override suspend fun <T : Any> borrow(accountId: String, block: suspend (MuseGateway.Connection) -> T): T? = null
            override suspend fun cookie(accountId: String) = withContext(main) { mainOnly() }
        }, 30, 100)) { mainOnly() }

    /** WebView asli melempar error bila disentuh dari thread lain; tirukan supaya ketahuan di sini. */
    private fun mainOnly(): FakeCookie {
        check(Thread.currentThread().name.startsWith("utama")) { "cookie diambil di luar thread utama" }
        return FakeCookie("sesi-uji-0123456789")
    }

    @After fun tearDown() { scope.cancel(); main.close(); server.shutdown() }

    private fun <T> onMain(block: () -> T): T = runBlocking { withContext(main) { block() } }
    private fun eventually(what: String, ok: (ChatState) -> Boolean) {
        val end = System.currentTimeMillis() + 5_000
        while (!ok(chat.state.value)) { assertTrue("menunggu: $what\n${chat.state.value}", System.currentTimeMillis() < end); Thread.sleep(3) }
    }
    private fun send(text: String): Boolean {
        val result = CopyOnWriteArrayList<Boolean>()
        onMain { chat.send(account, text) { result += it } }
        eventually("selesai kirim") { result.isNotEmpty() }
        return result.single()
    }
    private fun texts() = chat.state.value.timeline.map { it.message.text }
    private fun open() {
        muse.add(null, "user", "lama"); muse.add(null, "assistant", "iya")
        onMain { chat.open(account) }
        eventually("server siap") { it.direct && !it.serverLoading }
    }

    @Test fun sendsAndShowsTheReplyWhileThePageStillSleeps() {
        open()
        assertFalse(chat.state.value.live)
        assertTrue(send("halo"))
        eventually("balasan lengkap") { !it.busy && it.pending == null && it.stream == null }
        assertEquals(listOf("lama", "iya", "halo", "balasan: halo"), texts())
        assertTrue("halaman tidak disentuh", page.sent.isEmpty())
        assertTrue(chat.state.value.lastSend!!.ok)
        assertTrue(send("lagi"))
        eventually("giliran kedua") { !it.busy && it.pending == null && it.stream == null }
        assertEquals(listOf("lama", "iya", "halo", "balasan: halo", "lagi", "balasan: lagi"), texts())
    }

    @Test fun livePageAndServerNeverShowTheSameMessageTwice() {
        page.ready = true
        open()
        eventually("halaman hidup") { it.live }
        assertTrue(send("halo"))
        eventually("selesai") { !it.busy && it.pending == null && it.stream == null }
        assertEquals(listOf("lama", "iya", "halo", "balasan: halo"), texts())
        assertEquals(listOf("lama", "halo"), muse.users())
    }

    @Test fun refusedMessageGoesThroughThePageOnce() {
        page.ready = true
        open()
        eventually("halaman hidup") { it.live }
        muse.refuse = 400
        assertTrue(send("cadangan"))
        assertEquals(listOf("cadangan"), page.sent)
        assertEquals("halaman Muse", chat.state.value.lastSend!!.route)
        page.ready = false
        eventually("halaman tidur") { !it.live }
        assertFalse(send("mentok"))
        assertEquals(ChatNotice.SEND_FAILED, chat.state.value.notice)
        assertNull(chat.state.value.pending)
    }

    @Test fun replyInProgressDoesNotFollowTheUserIntoAnotherChat() {
        page.ready = true
        muse.add("sesi-lain-1", "user", "isi lain")
        open()
        eventually("halaman hidup") { it.live }
        muse.reply = { listOf("kata ".repeat(120).trim()) }
        assertTrue(send("panjang"))
        eventually("mulai mengalir") { it.stream != null }
        onMain { chat.openThread("a", ChatState.threadPath("sesi-lain-1")) }
        eventually("pindah") { it.session == "sesi-lain-1" }
        repeat(100) { assertNull(chat.state.value.stream); assertFalse(chat.state.value.waitingReply); Thread.sleep(5) }
        assertEquals(listOf("isi lain"), texts())
        assertEquals("pesannya tetap sampai", listOf("isi lain", "lama", "panjang"), muse.users())
    }

    @Test fun newSideChatOpensEmptyAndLandsInItsOwnThread() {
        page.ready = true
        open()
        eventually("halaman hidup") { it.live }
        onMain { chat.newThread("a") }
        assertTrue(texts().isEmpty())
        assertFalse(chat.state.value.onMain)
        val id = chat.state.value.draft!!
        assertTrue(send("topik baru"))
        eventually("pindah ke obrolannya") { it.draft == null && it.session == id && !it.busy && it.pending == null }
        assertEquals(listOf("topik baru", "balasan: topik baru"), texts())
        assertEquals(listOf(ChatState.threadPath(id)), page.opened)
        assertEquals("obrolan utama tidak tersentuh", listOf("lama", "iya"), muse.rows.filter { it.session == null }.map { it.text })
        eventually("muncul di daftar") { state -> state.threads.any { it.path == ChatState.threadPath(id) } }
    }
}
