package app.musedesk

import app.musedesk.data.*
import app.musedesk.web.Automation.ActivityProbe
import app.musedesk.web.ChatMessage
import app.musedesk.web.ReplyTracker
import app.musedesk.web.ReplyTracker.Event
import app.musedesk.web.TurnCounter
import org.junit.Assert.*
import org.junit.Test
import java.time.ZoneOffset

class UsageTest {
    private val zone = ZoneOffset.UTC
    private val day = 86_400_000L
    private val t0 = 1_790_000_000_000L / day * day + 3_600_000L

    private fun token(used: Double?, extra: Long? = null, resetAt: Long? = null,
                      status: TokenStatus = TokenStatus.AKTIF, tier: String = "") =
        TokenInfo(status, t0, tier, used, resetsAt = resetAt?.div(1000), topupBalance = extra)

    @Test fun historyKeepsFourteenDays() {
        var usage = AccountUsage()
        for (i in 0L..19L) usage = UsageLog.recordTurn(usage, 1, 2, 3, t0 + i * day, zone)
        usage = UsageLog.recordTurn(usage, 1, 2, 3, t0 + 19 * day, zone)
        assertEquals(14, usage.days.size)
        val history = UsageLog.history(listOf(usage, usage), t0 + 20 * day, zone)
        assertEquals(14, history.size)
        assertEquals(0, history.last().turns)
        assertEquals(4, history[12].turns)
        assertEquals(20, history[12].tokens)
    }

    @Test fun estimatesTokens() {
        assertEquals(0, estimateTokens("  "))
        assertEquals(1, estimateTokens("a"))
        assertEquals(3, estimateTokens("你好世界"))
        assertEquals(5, estimateTokens("abcdefghij klmnopqrst"))
    }

    @Test fun picksBestQuotaFromServerNumbers() {
        fun acc(id: String, pinned: Boolean = false, cooldown: Long? = null) =
            Account(id = id, name = id, pinned = pinned, cooldownUntil = cooldown, createdAt = 1)
        val data = mapOf(
            "rich" to token(100.0, 30 * RAW_PER_B), "poor" to token(0.0, RAW_PER_B),
            "free" to token(20.0), "tired" to token(90.0, 0), "cool" to token(0.0, 99 * RAW_PER_B),
            "limited" to token(0.0, 0, status = TokenStatus.TERBATAS),
            "out" to token(null, status = TokenStatus.LOGOUT), "stale" to token(5.0, resetAt = t0 + 10_000),
            "empty" to token(100.0, 0)
        )
        val state = DeskState(
            accounts = data.keys.map { acc(it, cooldown = if (it == "cool") t0 + 100_000 else null) } + acc("unknown"),
            usage = data.mapValues { AccountUsage(it.value) }
        )
        fun best(vararg ids: String) =
            bestQuotaAccount(state.copy(accounts = state.accounts.filter { it.id in ids }), t0 + 20_000)?.id
        assertEquals("rich", bestQuotaAccount(state, t0)?.id)
        assertEquals("poor", best("poor", "free"))
        assertEquals("free", best("free", "tired"))
        assertNull(best("limited", "out", "stale", "empty", "unknown", "cool"))
        val tie = DeskState(accounts = listOf(acc("x"), acc("y", pinned = true)),
            usage = mapOf("x" to AccountUsage(token(5.0)), "y" to AccountUsage(token(5.0))))
        assertEquals("y", bestQuotaAccount(tie, t0)?.id)
    }

    @Test fun exportsAndPersists() {
        val state = DeskState(
            accounts = listOf(Account(id = "a", name = "=HYPERLINK(\"x\"),1", nameRules = AccountName.RULES)),
            usage = mapOf("a" to AccountUsage(token(35.0, tier = "Plus"), listOf(UsageDay("2026-12-24", 2, 10, 20, 5))))
        )
        val rows = UsageExport.csv(state).trim().split("\r\n")
        assertEquals("2026-12-24,\"'=HYPERLINK(\"\"x\"\"),1\",Plus,2,10,20,5", rows[1])
        assertTrue(UsageExport.json(state, t0).contains("\"tokensAreEstimates\":true"))
        assertEquals(state, DeskJson.decode(DeskJson.encode(state)))
        assertTrue("state versi lama tetap terbaca", DeskJson.decode("""{"accounts":[]}""").usage.isEmpty())
    }

    private fun probe(hash: String, stop: Boolean = false, count: Int = 1, url: String = "u") =
        ActivityProbe(stop, count, hash, "", url)

    @Test fun trackerIgnoresHistoryAndReportsOnce() {
        val t = ReplyTracker()
        assertEquals(Event.NONE, t.observe(probe("", count = 0)))
        assertEquals("riwayat baru dirender", Event.NONE, t.observe(probe("old", count = 5)))
        assertEquals(Event.NONE, t.observe(probe("old", count = 5)))
        assertEquals(Event.GENERATING, t.observe(probe("new1", count = 6)))
        assertEquals(Event.GENERATING, t.observe(probe("new2", true, 6)))
        assertEquals(Event.FINISHED, t.observe(probe("new2", count = 6)))
        assertTrue(t.isNewReply)
        assertEquals(Event.GENERATING, t.observe(probe("new2", true, 6)))
        assertEquals(Event.FINISHED, t.observe(probe("new2", count = 6)))
        assertFalse(t.isNewReply)
        assertEquals("pindah chat", Event.NONE, t.observe(probe("other", count = 9, url = "v")))
        assertEquals(Event.NONE, t.observe(probe("other", count = 9, url = "v")))
    }

    @Test fun countsTurnsWithoutDoubling() {
        val c = TurnCounter()
        val ask = ChatMessage("user", "x".repeat(40))
        val old = ChatMessage("assistant", "lama")
        val a = "jawaban ".repeat(20).trim()
        fun reply(text: String) = ChatMessage("assistant", text)
        assertNull(c.count(listOf(ask)))
        val first = c.count(listOf(old, ask, reply(a)))!!
        assertEquals(TurnCounter.Turn(1, 10, estimateTokens(a)), first)
        val more = c.count(listOf(old, ask, reply(a), reply("lanjutan panjang")))!!
        assertEquals(0, more.turns + more.inputTokens)
        assertEquals(estimateTokens("lanjutan panjang").toDouble(), more.outputTokens.toDouble(), 1.0)
        assertEquals(1, c.count(listOf(ask, reply("beda sama sekali")))!!.turns)
    }
}
