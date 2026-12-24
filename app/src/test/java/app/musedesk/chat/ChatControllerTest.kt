package app.musedesk.chat

import app.musedesk.approver.FakeCookie
import app.musedesk.approver.FakeGateway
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

class ChatControllerTest {
    private val server = MockWebServer()
    private val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private val scope = CoroutineScope(main + SupervisorJob())
    private val account = Account(id = "a")
    private fun user(text: String) = ChatMessage("user", text)
    private fun muse(text: String) = ChatMessage("assistant", text)

    private class Page : ChatDriver {
        @Volatile var ready = true
        @Volatile var page = ChatPage(composer = true, path = "/")
        @Volatile var sendOk = true
        /** Balasan yang sudah tampil sebelum proses kirim selesai. */
        @Volatile var instant: ChatMessage? = null
        @Volatile var showsMine = true
        @Volatile var probes = 0
        val sent = CopyOnWriteArrayList<String>()
        val opened = CopyOnWriteArrayList<String>()
        override fun ready(accountId: String) = ready
        override suspend fun probe(accountId: String, known: String): ChatProbe {
            probes++
            return page.hashCode().toString().let { if (it == known) ChatProbe(it, null) else ChatProbe(it, page) }
        }
        override suspend fun send(account: Account, text: String): Boolean {
            sent += text
            if (sendOk) page = page.copy(
                stop = instant == null,
                messages = page.messages + listOfNotNull(ChatMessage("user", text).takeIf { showsMine }, instant)
            )
            return sendOk
        }
        override suspend fun openThread(accountId: String, path: String) { opened += path }
        override suspend fun openThreadList(accountId: String) = false
        override suspend fun newThread(accountId: String) = false
    }

    private val page = Page()
    @Volatile private var door: Int? = null
    private val gateway = FakeGateway(server, door = { door }) { call ->
        if (call.path.startsWith(ServerChat.SESSIONS))
            200 to """{"sessions":[{"session_id":"s1","title":"Satu"},{"session_id":"s2","is_thread":true}],"next_cursor":null}"""
        else 200 to """{"chat_events":[
            {"event_name":"user_message","display_text":"lama"},{"event_name":"agent_message","display_text":"iya"},
            {"event_name":"user_message","display_text":"baru"}],"has_more":false}"""
    }
    private val chat = ChatController(scope, page, ServerChat(gateway.also { it.start() }.client(), listOf(1)), 5, 5, quietMs = 200, timeoutMs = 700, historyRetryMs = 100) {
        FakeCookie("sesi-uji-0123456789")
    }

    @Test fun failedHistoryKeepsRetryingUntilItWorks() {
        door = 403
        onMain { chat.open(account) }
        eventually("gagal") { s -> s.server.routes.isNotEmpty() && !s.serverLoading && s.serverRetryIn > 0 }
        assertFalse(chat.state.value.server.routes.any { it.ok })
        door = null
        eventually("pulih sendiri") { s -> s.server.routes.any { it.ok } && !s.serverLoading }
        assertEquals(3, chat.state.value.server.messages.size)
        assertEquals(0, chat.state.value.serverRetryIn)
    }

    @After fun tearDown() { scope.cancel(); main.close(); server.shutdown() }

    private fun <T> onMain(block: () -> T): T = runBlocking { withContext(main) { block() } }
    private fun eventually(what: String, ok: (ChatState) -> Boolean) {
        val end = System.currentTimeMillis() + 5_000
        while (!ok(chat.state.value)) { assertTrue("menunggu: $what\n${chat.state.value}", System.currentTimeMillis() < end); Thread.sleep(5) }
    }
    private fun send(text: String): Boolean {
        val result = CopyOnWriteArrayList<Boolean>()
        onMain { chat.send(account, text) { result += it } }
        eventually("selesai kirim") { result.isNotEmpty() }
        return result.single()
    }
    private fun openLive() { onMain { chat.open(account) }; eventually("siap") { it.live && it.server.routes.any { r -> r.ok } } }

    @Test fun showsServerHistoryBeforeThePageWakesUp() {
        page.ready = false
        onMain { chat.open(account) }
        eventually("riwayat server") { it.messages.size == 3 }
        assertFalse(chat.state.value.live)
        assertFalse("belum boleh kirim", send("halo"))
        assertTrue(page.sent.isEmpty())
        page.page = page.page.copy(messages = listOf(muse("iya"), user("baru"), muse("jawaban")))
        page.ready = true
        eventually("halaman menyambung riwayat") { it.live && it.messages == listOf(user("lama"), muse("iya"), user("baru"), muse("jawaban")) }
    }

    @Test fun sendsOnceAndTracksTheReply() {
        openLive()
        assertTrue(send("apa kabar"))
        assertEquals(listOf("apa kabar"), page.sent)
        eventually("pesan muncul di halaman") { it.pending == null && it.busy }
        page.page = page.page.copy(messages = page.page.messages + muse("baik"), stop = false)
        eventually("balasan masuk") { !it.busy && it.messages.last() == muse("baik") }
        assertNull(chat.state.value.notice)
    }

    private fun texts() = chat.state.value.timeline.map { it.message.text }

    @Test fun sameTextTwiceKeepsOrderAndStopsWriting() {
        page.page = page.page.copy(messages = listOf(user("oi"), muse("oi, sini bro")))
        openLive()
        eventually("halaman terbaca") { it.messages.size == 2 }
        page.instant = muse("oi, sini bro")
        assertTrue(send("oi"))
        eventually("selesai") { !it.busy && it.pending == null }
        assertEquals(listOf("oi", "oi, sini bro", "oi", "oi, sini bro"), texts())
    }

    @Test fun replyWithoutMyBubbleStillStopsWritingAndSitsBelow() {
        page.page = page.page.copy(messages = listOf(user("a"), muse("b")))
        openLive()
        eventually("halaman terbaca") { it.messages.size == 2 }
        page.showsMine = false
        assertTrue(send("oi"))
        assertEquals(listOf("a", "b", "oi"), texts())
        page.page = page.page.copy(messages = page.page.messages + muse("oi, sini bro"), stop = false)
        eventually("indikator mati") { !it.busy }
        Thread.sleep(900)
        assertEquals("pesan user tidak hilang dan tetap di atas balasannya", listOf("a", "b", "oi", "oi, sini bro"), texts())
    }

    @Test fun stuckStopButtonCannotHoldTheIndicator() {
        openLive()
        assertTrue(send("oi"))
        page.page = page.page.copy(messages = page.page.messages + muse("ya"))
        eventually("balasan tampil, tombol stop masih ada") { it.busy && it.messages.last() == muse("ya") }
        eventually("dianggap selesai") { !it.busy && it.page.stop }
        // Balasannya ternyata lanjut: indikator boleh hidup lagi, lalu mati lagi.
        page.page = page.page.copy(messages = page.page.messages.dropLast(1) + muse("ya, lanjut"))
        eventually("menulis lagi") { it.busy }
        page.page = page.page.copy(stop = false)
        eventually("selesai") { !it.busy }
    }

    @Test fun noReplyAtAllTimesOut() {
        openLive()
        assertTrue(send("oi"))
        page.page = page.page.copy(stop = false)
        assertTrue(chat.state.value.busy)
        eventually("pengaman") { !it.busy }
        assertEquals(listOf("oi"), texts().takeLast(1))
    }

    @Test fun refusesWhenThePageMovedOrFails() {
        openLive()
        onMain { chat.pause() }
        page.page = page.page.copy(path = "/c/lain")
        assertFalse(send("jangan nyasar"))
        assertEquals(ChatNotice.MOVED, chat.state.value.notice)
        assertTrue(page.sent.isEmpty())
        onMain { chat.open(account) }
        eventually("ikut pindah") { it.page.path == "/c/lain" }
        page.sendOk = false
        assertFalse(send("macet"))
        assertEquals(ChatNotice.NOT_SENT, chat.state.value.notice)
        assertNull("gelembung bayangan hilang", chat.state.value.pending)
    }

    @Test fun opensOnlyThreadPaths() {
        openLive()
        onMain {
            for (path in listOf("/c/abc", "/", "https://lain.example/c/x", "/settings", "/c/a/b", "//lain.example"))
                chat.openThread("a", path)
        }
        eventually("dibuka") { page.opened.size == 2 }
        Thread.sleep(50)
        assertEquals(listOf("/c/abc", "/"), page.opened.toList())
    }

    @Test fun sessionListFromServerFillsThreadsWithoutError() {
        openLive()
        eventually("sesi terbaca") { it.server.sessions.size == 2 }
        val s = chat.state.value.server
        assertEquals(listOf("s1", "s2"), s.sessions.map { it.id })
        assertTrue("rute api/session/list OK", s.routes.any { it.route == ServerChat.SESSIONS && it.ok })
    }

    @Test fun newThreadFallsBackToMainChatWithoutNotice() {
        openLive()
        // driver.newThread selalu gagal (Page), jadi harus jatuh ke jalur lama: buka obrolan utama.
        onMain { chat.newThread("a") }
        eventually("fallback buka utama") { page.opened.contains("/") }
        Thread.sleep(50)
        assertNull("tidak ada error obrolan baru", chat.state.value.notice)
    }

    @Test fun switchingAndLeavingStopsEverything() {
        openLive()
        onMain { chat.open(Account(id = "b")) }
        assertEquals("b", chat.state.value.accountId)
        onMain { chat.forget("a") }
        assertEquals("b", chat.state.value.accountId)
        onMain { chat.forget("b") }
        assertEquals(ChatState(), chat.state.value)
        Thread.sleep(50)
        val before = page.probes
        Thread.sleep(100)
        assertEquals(before, page.probes)
    }
}
