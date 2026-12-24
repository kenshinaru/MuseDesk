package app.musedesk.chat

import app.musedesk.approver.FakeCookie
import app.musedesk.approver.MuseGateway
import app.musedesk.approver.SessionCookie
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

class MuseLaneTest {
    private val server = MockWebServer()
    @Volatile private var door: Int? = null
    private val muse = FakeMuse(server) { door }
    @Volatile private var live: MuseGateway.Connection? = null
    private var cookie: SessionCookie = FakeCookie("sesi-uji-0123456789")
    private val lane = MuseLane(muse.gateway.client(), object : AccountLines {
        override suspend fun <T : Any> borrow(accountId: String, block: suspend (MuseGateway.Connection) -> T): T? =
            live?.let { try { block(it) } catch (e: java.io.IOException) { live = null; throw e } }
        override suspend fun cookie(accountId: String) = cookie
    }, pollMs = 30, restMs = 100)
    private val steps = CopyOnWriteArrayList<String>()
    private val watcher = object : TurnWatcher() {
        override fun sending() { steps += "kirim" }
        override fun accepted() { steps += "diterima" }
        override fun writing(text: String) { steps += text }
    }
    private fun ask(text: String, session: String? = null, limit: Long = 5_000, fresh: Boolean = false) =
        runBlocking { lane.ask("a", session, text, limit, fresh, watcher) }
    private fun dials() = muse.gateway.http.count { it.requestUrl!!.encodedPath == "/v1/noise" }

    @After fun tearDown() = server.shutdown()

    @Test fun sendsAndFollowsTheReplyToTheVeryEnd() {
        muse.add(null, "assistant", "balasan lama")
        muse.reply = { listOf("aku cek ya", "hasilnya é 🌧 beres") }
        assertEquals(Outcome.Replied("hasilnya é 🌧 beres", true), ask("cek"))
        assertEquals(listOf("cek"), muse.users())
        assertEquals(listOf("kirim", "diterima"), steps.take(2))
        assertEquals("aku cek ya\n\nhasilnya é 🌧 beres", steps.last())
        assertTrue("mengalir sedikit demi sedikit", steps.size > 5)
        assertEquals(1, dials())
    }

    @Test fun oneChannelCarriesChatAndApprovalsTogether() = runBlocking {
        muse.gateway.client().connect(cookie).use { shared ->
            live = shared
            coroutineScope {
                val answers = listOf("s-1", "s-2", null).map { session ->
                    if (session != null) muse.add(session, "user", "awal")
                    async { lane.ask("a", session, "tanya $session", 5_000) }
                }
                repeat(10) { assertTrue("pending" in shared.call("GET", "/approvals", null).toString()) }
                assertEquals(listOf("s-1", "s-2", null).map { Outcome.Replied("balasan: tanya $it", true) }, answers.map { it.await() })
            }
            // Aliran yang selesai dipakai ditutup, bukan dibiarkan menumpuk di server.
            assertTrue("pending" in shared.call("GET", "/approvals", null).toString())
            assertEquals(3, muse.gateway.resets.size)
        }
        assertEquals(1, dials())
    }

    @Test fun acceptedButConnectionLostIsNeverSentTwice() {
        muse.dropAfterAccept = true
        assertEquals(Outcome.Replied("balasan: penting", true), ask("penting"))
        assertEquals("tidak dobel", listOf("penting"), muse.users())
    }

    @Test fun lostBeforeAcceptIsProvenByHistory() {
        muse.add(null, "user", "penting") // pesan lama berteks sama tidak boleh dikira pesan ini
        muse.dropBeforeAccept = true
        assertTrue(ask("penting") is Outcome.NotSent)
        assertEquals(1, muse.users().size)
    }

    @Test fun unreachableHistoryStaysHonest() {
        muse.dropBeforeAccept = true
        val result = runBlocking {
            lane.ask("a", null, "x", 5_000, watcher = object : TurnWatcher() { override fun sending() { door = 503 } })
        }
        assertTrue(result.toString(), result is Outcome.Unsure)
    }

    @Test fun deadSharedLineIsReplacedBeforeSending() {
        live = runBlocking { muse.gateway.client().connect(cookie) }.also { it.close() }
        assertEquals(Outcome.Replied("balasan: hai", true), ask("hai"))
        assertEquals(listOf("hai"), muse.users())
        assertEquals(2, dials())
    }

    @Test fun refusalsAndMissingLoginAreDefinite() {
        muse.refuse = 429
        assertEquals(Outcome.NotSent("HTTP 429"), ask("x"))
        cookie = FakeCookie(null)
        assertEquals(Outcome.NotSent("belum login", login = true), ask("x"))
        assertTrue(muse.users().isEmpty())
    }

    @Test fun newChatIsBornFromItsFirstMessage() {
        assertEquals(Outcome.Replied("balasan: halo", true), ask("halo", "uuid-baru-1", fresh = true))
        assertEquals("uuid-baru-1", muse.rows.first().session)
        assertEquals(ChatStream.SEND, muse.gateway.calls.first().path)
    }

    @Test fun slowMuseIsReportedAsDeliveredNotFailed() {
        muse.silent = true
        assertEquals(Outcome.Replied(null, false), ask("lama", limit = 400))
        assertEquals(listOf("lama"), muse.users())
    }
}
