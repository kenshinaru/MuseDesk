package app.musedesk.token

import app.musedesk.approver.FakeCookie
import app.musedesk.data.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.time.ZoneOffset
import java.util.concurrent.CopyOnWriteArrayList

/** Contoh jawaban dari meta-token-check.md §3. */
private const val EXAMPLE = """{
  "tier": {"tier_id": "hatch_free", "name": "Muse Free", "tier_code": "HATCH_FREE", "is_paid": false, "rank": 0},
  "usage": {"state": "METERED", "percent_used": 0, "resets_at": 1798675815, "quota_status": "SUFFICIENT", "overspend_basis_points": null},
  "usage_row_value_label": "0% used",
  "topup_balance": 1200000000, "topup_total": 1200000000,
  "topup_row_value_label": "0% used (30B tokens left)", "topup_eligible": true, "complimentary_offer": null
}"""

class TokenTest {
    private val now = 1_798_000_000_000L
    private fun parse(text: String) = Subscription.parse(DeskJson.json.parseToJsonElement(text), now)
    private fun topup(balance: String, total: String) = parse("""{"topup_balance":$balance,"topup_total":$total}""")!!

    @Test fun parsesTheDocumentedExample() {
        val info = parse(EXAMPLE)!!
        assertEquals(TokenInfo(TokenStatus.AKTIF, now, "Muse Free", 0.0, "SUFFICIENT", "METERED",
            1798675815, 1_200_000_000, 1_200_000_000), info)
        assertEquals("30B", formatTokens(info.topupBalance!!))
        assertEquals(1f, info.topupFraction)
    }

    @Test fun formatsLikeTheMiniApp() {
        assertEquals("30,97B", formatTokens(1_238_800_000))
        assertEquals("1B", formatTokens(RAW_PER_B))
        assertEquals("0,5B", formatTokens(20_000_000))
        assertEquals("100B", formatTokens(100 * RAW_PER_B))
        assertEquals("1250,1B", formatTokens(1_250 * RAW_PER_B + 4_000_000))
        assertEquals("30.97B", formatTokens(1_238_800_000, decimalComma = false))
        assertEquals("0B", formatTokens(0))
        assertEquals("sisa kecil bukan nol", "<0,01B", formatTokens(1))
    }

    @Test fun statusFollowsTopup() {
        assertEquals(TokenStatus.TERBATAS, topup("0", "1200000000").status)
        assertEquals(TokenStatus.TERBATAS, topup("-5", "1200000000").status)
        assertEquals("tidak pernah punya token tambahan", TokenStatus.AKTIF, topup("0", "0").status)
        assertEquals(TokenStatus.AKTIF, topup("1", "1200000000").status)
        assertNull(topup("0", "0").topupFraction)
        assertEquals(0.25f, topup("300000000", "1200000000").topupFraction)
    }

    @Test fun fallsBackToTheLabel() {
        fun label(text: String) = parse("""{"topup_row_value_label":"$text"}""")
        assertEquals(RAW_PER_B, label("0% used (1B tokens left)")!!.topupBalance)
        label("75% used (7.5B tokens left)")!!.let {
            assertEquals(300_000_000L, it.topupBalance)
            assertEquals(1_200_000_000L, it.topupTotal)
        }
        assertEquals(20_000_000L, label("(500M tokens left)")!!.topupBalance)
        assertEquals(40_000L, label("(1,000K tokens left)")!!.topupBalance)
        assertEquals("tanpa satuan = mentah", 1234L, label("(1,234 tokens left)")!!.topupBalance)
        assertEquals(RAW_PER_B * 3 / 2, label("12,5% used (1,5B token left)")!!.topupBalance)
        assertEquals(TokenStatus.TERBATAS, label("100% used (0 tokens left)")!!.status)
        assertNull(label("30B tokens"))
        // Kolom angka selalu menang atas label.
        assertEquals(5L, parse("""{"topup_balance":5,"topup_total":10,"topup_row_value_label":"0% used (30B tokens left)"}""")!!.topupBalance)
    }

    @Test fun rejectsAnswersWithoutNumbers() {
        assertNull(parse("""{"error":"x"}"""))
        assertNull(parse("[]"))
        assertNull(parse("""{"topup_balance":null,"usage":{"percent_used":"banyak"}}"""))
        assertEquals(12.5, parse("""{"usage":{"percent_used":12.5}}""")!!.percentUsed!!, 0.0)
    }

    @Test fun recordingKeepsNumbersHonest() {
        val zone = ZoneOffset.UTC
        fun info(used: Double, at: Long, reset: Long = now / 1000 + 100) =
            TokenInfo(TokenStatus.AKTIF, at, percentUsed = used, resetsAt = reset, topupBalance = 7)
        val first = UsageLog.recordToken(AccountUsage(), info(40.0, now), zone)
        assertTrue("cek pertama bukan kenaikan", first.days.isEmpty())
        assertEquals(15, UsageLog.recordToken(first, info(55.0, now + 1), zone).days.single().quotaUsed)
        assertEquals("sesudah reset", 3, UsageLog.recordToken(first, info(3.0, now + 200_000), zone).days.single().quotaUsed)
        assertEquals("angka gagal dibaca", first, UsageLog.recordToken(first, TokenInfo(TokenStatus.AKTIF, now + 9), zone))
        val out = UsageLog.recordToken(first, TokenInfo(TokenStatus.LOGOUT, now + 9), zone)
        assertEquals(TokenInfo(TokenStatus.LOGOUT, now + 9), out.token)
        val state = DeskState(usage = mapOf("a" to first))
        assertEquals(state, DeskJson.decode(DeskJson.encode(state)))
        // State 0.5.0 (kolom quota lama) tetap terbuka.
        val old = DeskJson.decode("""{"accounts":[{"id":"a"}],"usage":{"a":{"quota":{"usedPercent":5},"days":[{"date":"2026-12-24","turns":2}]}}}""")
        assertEquals(2, old.usage.getValue("a").days.single().turns)
        assertNull(old.usage.getValue("a").token)
    }

    // ---- Alur HTTP ----

    private val server = MockWebServer()
    private val scope = CoroutineScope(Dispatchers.Default + Job())
    private val seen = CopyOnWriteArrayList<RecordedRequest>()
    private val cookie = FakeCookie("rahasia-cookie-0123456789")
    private val replies = mutableMapOf(
        "/api/hatch/invite" to { MockResponse().setBody("{}") },
        "/api/auth/check" to { MockResponse().setBody("""{"ok":true,"access_token":"rahasia-akses"}""") },
        "/hatch/subscription" to { MockResponse().setBody(EXAMPLE) }
    )

    @After fun tearDown() { scope.cancel(); server.shutdown() }

    private fun client(): TokenClient {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                seen += request
                return replies.getValue(request.path!!)()
            }
        }
        return TokenClient(server.url("/"), server.url("/"), retryMs = 10)
    }

    private fun check() = runBlocking { client().check(cookie) }
    private fun paths() = seen.map { it.method + " " + it.path }

    @Test fun followsTheDocumentedSequence() {
        val result = check()
        assertEquals(listOf("GET /api/hatch/invite", "POST /api/auth/check", "GET /hatch/subscription"), paths())
        assertEquals("{}", seen[1].body.readUtf8())
        for (request in seen) TokenClient.HEADERS.forEach { (name, value) -> assertEquals(name, value, request.getHeader(name)) }
        assertEquals("hatch_sess=rahasia-cookie-0123456789", seen[0].getHeader("Cookie"))
        assertNull(seen[0].getHeader("Authorization"))
        assertEquals("Bearer rahasia-akses", seen[2].getHeader("Authorization"))
        assertNull("cookie tidak ikut ke hatch-api", seen[2].getHeader("Cookie"))
        assertEquals(TokenStatus.AKTIF, result.info!!.status)
        assertNull(result.problem)
        assertFalse("rahasia tidak pernah ada di hasil", "rahasia" in result.toString())
    }

    @Test fun signedOutOnlyWhenInviteSaysSo() {
        for (code in listOf(401, 403)) {
            seen.clear()
            replies["/api/hatch/invite"] = { MockResponse().setResponseCode(code) }
            check().let { assertEquals(TokenStatus.LOGOUT, it.info!!.status); assertEquals("alasannya ikut", code, it.http) }
            assertEquals("dipastikan dua kali", List(2) { "GET /api/hatch/invite" }, paths())
        }
        replies["/api/hatch/invite"] = { MockResponse().setResponseCode(403).setBody("""{"checkpointRequired":true}""") }
        assertEquals(TokenProblem.CHECKPOINT, check().problem)
        replies["/api/hatch/invite"] = { MockResponse() }
        for (code in listOf(401, 403, 500)) {
            replies["/api/auth/check"] = { MockResponse().setResponseCode(code) }
            check().let { assertEquals(TokenStatus.AKTIF, it.info!!.status); assertEquals(TokenProblem.NO_NUMBERS, it.problem) }
        }
        seen.clear()
        cookie.value = null
        assertEquals("cookie tidak ada bukan bukti logout", TokenResult(null, TokenProblem.LOGIN_UNKNOWN), check())
        assertTrue("tanpa cookie tidak ada permintaan", seen.isEmpty())
    }

    @Test fun pageDecidesWhenTheCookieCannot() {
        val unreadable = object : app.musedesk.approver.SessionCookie by cookie {
            override suspend fun read(): String? = throw app.musedesk.approver.SessionUnreadable()
        }
        cookie.value = null
        for (source in listOf(cookie, unreadable)) {
            fun ask(page: Int?) = runBlocking { client().check(source) { page } }
            assertEquals(TokenStatus.AKTIF, ask(200).info!!.status)
            assertEquals(TokenProblem.COOKIE_HIDDEN, ask(200).problem)
            assertEquals(TokenStatus.LOGOUT, ask(401).info!!.status)
            for (vague in listOf(null, 302, 500)) assertEquals(TokenResult(null, TokenProblem.LOGIN_UNKNOWN), ask(vague))
        }
        assertTrue(seen.isEmpty())
        // Cek langsung ditolak, tapi halaman akun yang sama diterima server: bukan logout.
        cookie.value = "rahasia-cookie-0123456789"
        replies["/api/hatch/invite"] = { MockResponse().setResponseCode(403) }
        runBlocking { client().check(cookie) { 200 } }.let {
            assertEquals(TokenStatus.AKTIF, it.info!!.status); assertEquals(TokenProblem.NO_NUMBERS, it.problem)
        }
        assertEquals(TokenStatus.LOGOUT, runBlocking { client().check(cookie) { 401 } }.info!!.status)
    }

    @Test fun rotationDuringTheCheckIsNotALogout() {
        var tries = 0
        replies["/api/hatch/invite"] = {
            // Halaman merotasi cookie tepat setelah cookie lama terkirim.
            if (tries++ == 0) { cookie.value = "cookie-baru-0123456789"; MockResponse().setResponseCode(401) } else MockResponse()
        }
        assertEquals(TokenStatus.AKTIF, check().info!!.status)
        assertEquals("hatch_sess=cookie-baru-0123456789", seen[1].getHeader("Cookie"))
    }

    @Test fun statusTextIsNeverAName() {
        for (text in listOf(
            "baru saja", "Baru saja.", "barusan", "12 dtk lalu", "3 detik yang lalu", "5 mnt lalu", "2 jam lalu", "sejam lalu",
            "beberapa menit yang lalu", "sekitar 3 jam lalu", "kemarin", "Tidak ada aktivitas", "Tidak ada aktivitas terbaru",
            "Belum ada aktivitas", "belum ada pesan", "just now", "5m", "5m ago", "2 hours ago", "an hour ago", "a few seconds ago",
            "yesterday", "10:32 PM", "14.05", "No activity", "No recent activity", "Last active 5m ago", "Terakhir dilihat kemarin",
            "Aktif 5 menit lalu", "Active now", "Aktif", "online", "Sedang mengetik…", "Thinking...", "Menunggu", "Baru saja · Tidak ada aktivitas",
            "● Online", "刚刚", "3分钟前"
        )) assertTrue(text, AccountName.isStatus(text))
        for (text in listOf("BOZ", "Anda Wijaya", "Sejati", "Muse 2", "Akun kerja", "Jamal", "Harian Kompas", "Online Shop", "Aktifa",
            "Barus", "Minggus", "Dhani", "Sam", "Andy", "5 Sekawan", "Nowel", "Obrolan"
        )) assertFalse(text, AccountName.isStatus(text))
    }

    @Test fun namesOnlyChangeWhenTheSourceIsSure() {
        val vacant = Account(name = "Muse AI"); val named = Account(name = "BOZ"); val own = Account(name = "Kerja", customName = true)
        fun next(a: Account, name: String, trusted: Boolean, previous: String? = null, force: Boolean = false) =
            AccountName.next(a, NameReading(name, trusted), previous, force)
        assertEquals("RIO", next(vacant, "RIO", true))
        assertEquals("Muse AI", next(vacant, "RIO", false))
        assertEquals("RIO", next(vacant, "RIO", false, "RIO"))
        assertEquals("BOZ", next(named, "RIO", true))
        assertEquals("RIO", next(named, " RIO ", true, "RIO"))
        assertEquals("tebakan posisi tidak menimpa", "BOZ", next(named, "RIO", false, "RIO"))
        assertEquals("Kerja", next(own, "RIO", true, "RIO"))
        assertEquals("RIO", next(own, "RIO", true, force = true))
        for (bad in listOf("", "Anda:", "baru saja", "Tidak ada aktivitas"))
            for (a in listOf(vacant, named, own)) assertEquals(a.name, next(a, bad, true, bad, force = true))
    }

    /** Nama dari profil server menang atas nama pendaftaran; "Muse" bawaan server bukan nama. */
    @Test fun serverProfileDecidesTheName() {
        val one = Account(id = "a", name = "Muse 1"); val shop = Account(id = "b", name = "Toko", registeredName = "Toko")
        val own = Account(id = "c", name = "Pilihanku", customName = true); val page = Account(id = "d", name = "AI yang bisa")
        val all = listOf(one, shop, own, page)
        fun name(a: Account, name: String, named: Boolean, force: Boolean = false) = AccountName.fromServer(all, a, name, named, force).name
        assertEquals("Luna", name(one, " Luna ", true)); assertEquals("Luna", name(shop, "Luna", true))
        assertEquals("diganti user sendiri", "Pilihanku", name(own, "Luna", true))
        assertEquals("Luna", name(own, "Luna", true, force = true)); assertEquals("Pilihanku", name(own, "Muse", false, force = true))
        assertEquals("belum bernama: nama pendaftaran", "Toko", name(shop, "Muse", false))
        assertEquals("Muse 1", name(one, "Muse", false))
        assertEquals("sisa teks halaman dibuang", "Muse 4", name(page, "Muse", false))
        // Nama lama yang diketik user jadi nama pendaftaran, sekali saja.
        val old = AccountName.repaired(listOf(Account(id = "a", name = "Kerja", customName = true), Account(id = "b", name = ", AI yang")))
        assertEquals(listOf("Kerja", "Muse 2"), old.map { it.name }); assertEquals("Kerja", old[0].registeredName)
        assertFalse(old[0].customName); assertEquals(old, AccountName.repaired(old))
        val renamed = old.map { it.copy(customName = true) }
        assertEquals("ganti nama sesudahnya tetap milik user", renamed, AccountName.repaired(renamed))
        assertEquals("tidak kembar", "Muse 3", AccountName.numbered(listOf(Account(id = "x", name = "muse 2"), Account(id = "y")), "y"))
    }

    @Test fun referralComesFromTheServerWithAClearReason() {
        fun ask(reply: Pair<Int, String>): Referral {
            val server = MockWebServer().apply { enqueue(okhttp3.mockwebserver.MockResponse().setResponseCode(reply.first).setBody(reply.second)); start() }
            return kotlinx.coroutines.runBlocking { TokenClient(server.url("/"), server.url("/")).referral(app.musedesk.approver.FakeCookie("sesi-uji-0123456789")) }
                .also { server.shutdown() }
        }
        assertEquals(Referral("AB12CD"), ask(200 to """{"code":"ab12cd","invite_state":"x"}"""))
        assertEquals("belum punya kode", Referral(http = 200), ask(200 to "{}"))
        assertEquals(TokenProblem.CHECKPOINT, ask(403 to """{"type":"checkpointRequired"}""").problem)
        assertEquals(401, ask(401 to "").http); assertEquals(TokenProblem.SERVER, ask(502 to "").problem)
        assertEquals(TokenProblem.LOGIN_UNKNOWN, kotlinx.coroutines.runBlocking { TokenClient().referral(app.musedesk.approver.FakeCookie(null)) }.problem)
    }

    @Test fun oldDataWithWebDavStaysIntact() {
        val old = """{"accounts":[{"id":"a","name":"BOZ","customName":true}],"cards":[{"id":"k","title":"Kartu"}],"activeAccountId":"a",
            "settings":{"defaultUrl":"https://muse.ai","pinHash":"p","webdavUrl":"https://dav.contoh","webdavUsername":"u",
            "webdavPasswordEnc":"x","webdavPassphraseEnc":"y","webdavLastSyncAt":12}}"""
        val state = DeskJson.import(old)
        assertEquals("BOZ", state.accounts.single().name); assertEquals("Kartu", state.cards.single().title)
        assertEquals("p", state.settings.pinHash); assertEquals("a", state.activeAccountId)
        assertFalse(DeskJson.encode(state).contains("webdav", ignoreCase = true))
        for (junk in listOf("", "bukan json", "{}", "[]", """{"halo":1}""", """{"accounts":"x"}"""))
            assertTrue(junk, runCatching { DeskJson.import(junk) }.isFailure)
    }

    @Test fun cleansLabelNamesAndFollowsThePhoneLanguage() {
        fun name(json: String) = DeskJson.decode("""{"accounts":[{"id":"a",$json}]}""").accounts.single().let { it.name to it.customName }
        assertEquals("Muse 1" to false, name(""""name":"Anda:","customName":true"""))
        assertEquals("Muse 1" to false, name(""""name":" You: """"))
        assertEquals("MuseAI CN" to false, name(""""name":"Anda:","url":"https://www.museai.cc""""))
        assertEquals("Anda Wijaya" to false, name(""""name":"Anda Wijaya","customName":true"""))
        assertEquals("Muse 2" to false, name(""""name":"Muse 2""""))
        for (wrong in listOf("baru saja", "Tidak ada aktivitas", "5 menit lalu", "just now")) {
            assertEquals(wrong, "Muse 1" to false, name(""""name":"$wrong""""))
            assertEquals(wrong, "Muse 1" to false, name(""""name":"$wrong","customName":true"""))
        }
        assertEquals("Muse 1" to false, name(""""name":"Aktif""""))
        assertEquals("potongan teks halaman", "Muse 1" to false, name(""""name":", AI yang","customName":true"""))
        assertEquals("nama pilihan sendiri", "Siap" to false, name(""""name":"Siap","customName":true"""))

        val before = java.util.Locale.getDefault()
        try {
            fun indo(json: String) = DeskJson.decode("""{"settings":{"appearance":{$json}}}""").settings.appearance.indonesian
            for (tag in listOf("id-ID", "in-ID")) {
                java.util.Locale.setDefault(java.util.Locale.forLanguageTag(tag))
                assertTrue(indo(""))
                assertTrue("setelan lama tanpa pilihan jelas ikut HP", indo(""""indonesian":false"""))
                assertFalse("pilihan user dihormati", indo(""""language":"en""""))
            }
            java.util.Locale.setDefault(java.util.Locale.US)
            assertFalse(indo(""))
            assertTrue(indo(""""language":"id""""))
            val kept = DeskState(settings = DeskSettings(Appearance(language = "id")))
            assertEquals(kept, DeskJson.decode(DeskJson.encode(kept)))
        } finally { java.util.Locale.setDefault(before) }
    }

    @Test fun upstreamTroubleIsNotAStatus() {
        var tries = 0
        replies["/api/hatch/invite"] = { MockResponse().setResponseCode(if (tries++ == 0) 502 else 200) }
        assertEquals("pulih setelah diulang", TokenStatus.AKTIF, check().info!!.status)
        replies["/api/hatch/invite"] = { MockResponse().setResponseCode(502) }
        assertEquals(TokenResult(null, TokenProblem.SERVER, 502), check())
        replies["/api/hatch/invite"] = { MockResponse().setResponseCode(302).setHeader("Location", "/login") }
        assertEquals("pengalihan tidak diikuti", 302, check().http)
        replies["/api/hatch/invite"] = { MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST) }
        assertEquals(TokenResult(null, TokenProblem.NETWORK), check())
        replies["/api/hatch/invite"] = { MockResponse() }
        replies["/hatch/subscription"] = { MockResponse().setResponseCode(403).setBody("<html>") }
        assertEquals(403, check().http)
        replies["/hatch/subscription"] = { MockResponse().setBody("<html>") }
        assertEquals(TokenProblem.NO_NUMBERS, check().problem)
    }

    @Test fun usesRotatedCookieForTheNextStep() {
        replies["/api/hatch/invite"] = { MockResponse().addHeader("Set-Cookie", "hatch_sess=hasil-rotasi-0123456789; Path=/") }
        check()
        assertEquals("hatch_sess=hasil-rotasi-0123456789", seen[1].getHeader("Cookie"))
    }

    @Test fun monitorThrottlesAutomaticChecksOnly() {
        var clock = 0L
        val saved = CopyOnWriteArrayList<String>()
        val monitor = TokenMonitor(scope, client(), clock = { clock }, save = { id, _ -> saved += id })
        fun start(id: String, now: Boolean) = monitor.check(id, if (now) 0 else 60_000) { cookie }
        fun settle() {
            val end = System.currentTimeMillis() + 5_000
            while (monitor.checks.value.values.any { it.running }) { assertTrue(System.currentTimeMillis() < end); Thread.sleep(5) }
            Thread.sleep(20)
        }
        assertTrue(start("a", false))
        assertFalse("masih berjalan", start("a", true))
        assertTrue("akun lain tidak ikut dibatasi", start("b", false))
        settle()
        assertTrue("jam bacaan maju", monitor.checks.value.getValue("a").at > 0)
        assertEquals(null, monitor.age("c"))
        clock = 59_999
        assertEquals(59_999L, monitor.age("a"))
        assertFalse(start("a", false))
        assertTrue("yang mendesak tidak dibatasi", start("a", true))
        settle()
        clock += 60_000
        assertTrue(start("a", false))
        monitor.forget("a")
        Thread.sleep(200)
        assertEquals("cek yang dibatalkan tidak tersimpan", 2, saved.count { it == "a" })
        assertFalse("a" in monitor.checks.value)
        assertTrue("sesudah sesi dihapus boleh langsung cek", start("a", false))
        settle()
    }
}
