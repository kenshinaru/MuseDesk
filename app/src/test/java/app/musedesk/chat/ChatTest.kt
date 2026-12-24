package app.musedesk.chat

import app.musedesk.approver.FakeCookie
import app.musedesk.approver.FakeGateway
import app.musedesk.approver.NoiseTransport
import app.musedesk.data.SenderLabel
import app.musedesk.data.TokenStatus
import app.musedesk.web.ChatMessage
import app.musedesk.web.parseChat
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatTest {
    private val server = MockWebServer()
    @After fun tearDown() = server.shutdown()

    private fun user(text: String) = ChatMessage("user", text)
    private fun muse(text: String) = ChatMessage("assistant", text)
    private fun json(text: String) = Json.parseToJsonElement(text)

    private fun load(answer: (String) -> Pair<Int, String>, cookie: FakeCookie = FakeCookie("sesi-uji-0123456789")): Pair<FakeGateway, ServerSnapshot> {
        val gateway = FakeGateway(server) { answer(it.path) }
        gateway.start()
        return gateway to runBlocking { ServerChat(gateway.client(), listOf(1, 1, 1)).load(cookie) }
    }

    /** Kolomnya persis dari server asli; nilai event_name dan isi payload di sini rekaan. */
    private fun event(
        text: String?, name: String, at: Long, id: String = "m$at", agent: String? = "ag-1", payload: String = "{}",
        ready: Boolean = true, updated: Long = at, parentAgent: String? = null, emoji: String? = null
    ): String {
        fun q(value: String?) = value?.let { JsonPrimitive(it).toString() } ?: "null"
        return """{"agent_id":${q(agent)},"chat_context":null,"display_text":${q(text)},"display_text_ready":$ready,
            "display_text_updated_at_ms":$updated,"event_name":${q(name)},"message_id":${q(id)},"occurred_at_ms":$at,
            "parent_agent_id":${q(parentAgent)},"parent_message_id":null,"payload":$payload,"reaction_emoji":${q(emoji)}}"""
    }
    private fun history(vararg events: String, more: Boolean = false) =
        """{"channel":"main","chat_events":[${events.joinToString()}],"has_more":$more,"transcript_revision":7}"""
    private fun parse(vararg events: String) = ChatEvents.parse(json(history(*events)))!!
    private fun shown(vararg events: String, page: List<ChatMessage> = emptyList()) = resolve(parse(*events).messages, page)
    private val t = 1_798_000_000_000L

    @Test fun readsChatEventsFromTheOneProvenRoute() {
        val long = "panjang ".repeat(12_000).trim()
        val (gateway, snapshot) = load({ 200 to """{"ok":true,"result":${history(
            event(long, "agent_message", t + 2), event("halo", "user_message", t + 1), event("mencari…", "tool_call", t + 3), more = true
        )}}""" })
        assertEquals("diurutkan menurut occurred_at_ms", listOf(user("halo"), muse(long)), resolve(snapshot.messages, emptyList()))
        assertTrue(snapshot.hasMore)
        val route = snapshot.routes.single()
        assertTrue(route.ok)
        assertTrue(route.detail, route.detail.startsWith("sambungan sendiri\n2 pesan, masih ada yang lebih lama\nevent: "))
        assertFalse("isi pesan tidak pernah ikut", "halo" in route.detail || "panjang" in route.detail || "mencari" in route.detail)
        // /sessions terbukti 404, jadi tidak disentuh lagi.
        assertEquals(listOf("0 GET /chat/history"), gateway.calls.map { "${it.service} ${it.method} ${it.path}" })
        assertEquals(0L, NoiseTransport.DAEMON)
    }

    @Test fun senderComesFromPayloadThenEventName() {
        for (name in listOf("user_message", "UserMessage", "chat.user.message", "human_input"))
            assertEquals(name, listOf(user("a")), shown(event("a", name, t)))
        for (name in listOf("assistant_message", "agentReply", "chat.muse.message", "agent_message_to_user", "bot.notify_user"))
            assertEquals(name, listOf(muse("a")), shown(event("a", name, t)))
        // Payload lebih dipercaya dari nama event, termasuk bila berupa JSON di dalam teks.
        assertEquals(listOf(user("a")), shown(event("a", "agent_message", t, payload = """{"role":"user"}""")))
        assertEquals(listOf(user("a")), shown(event("a", "message", t, payload = """{"message":{"author":{"role":"human"}}}""")))
        assertEquals(listOf(muse("a")), shown(event("a", "message", t, payload = JsonPrimitive("""{"is_user":false}""").toString())))
    }

    @Test fun unclearSenderIsLearnedNeverGuessed() {
        val rows = arrayOf(
            event("pertanyaan lama", "inbound", t), event("jawaban lama", "outbound", t + 1),
            event("pertanyaan baru", "inbound", t + 2), event("**jawaban** baru", "outbound", t + 3)
        )
        assertEquals("tanpa bukti tidak ditampilkan", emptyList<ChatMessage>(), shown(*rows))
        assertTrue(parse(*rows).summary, parse(*rows).summary.startsWith("4 pesan, 4 pengirimnya belum jelas\nevent: inbound ×2, outbound ×2"))
        val page = listOf(user("pertanyaan baru"), muse("jawaban baru"))
        val learned = shown(*rows, page = page)
        assertEquals(listOf(user("pertanyaan lama"), muse("jawaban lama")), learned.take(2))
        assertEquals("riwayat lama tersambung ke halaman", learned.take(2) + page, mergeHistory(learned, page))
        // Jenis event yang dipakai kedua pihak tidak mengajari apa-apa.
        assertTrue(shown(event("pertanyaan baru", "message", t), event("jawaban baru", "message", t + 1), page = page).isEmpty())
        // Halaman mengalahkan tebakan dari nama event.
        assertEquals(listOf(muse("kabar lama"), muse("kabar baru")), shown(
            event("kabar lama", "user_digest", t), event("kabar baru", "user_digest", t + 1), page = listOf(muse("kabar baru"))))
    }

    @Test fun agentIdOnlyCountsWhenItSeparatesTheTwoSides() {
        assertEquals(listOf(user("a"), muse("b")), shown(event("a", "message", t, agent = null), event("b", "message", t + 1)))
        assertTrue(shown(event("a", "message", t), event("b", "message", t + 1)).isEmpty())
        // Pesan user yang jelas ternyata juga punya agent_id: petunjuk itu gugur, sisanya tidak ditebak.
        assertNull(parse(event("a", "user_message", t), event("b", "message", t + 1), event("c", "message", t + 2, agent = "")).messages[1].role)
    }

    @Test fun skipsWhatIsNotAChatBubble() {
        assertEquals(listOf(user("a"), muse("b")), shown(
            event("a", "user_message", t),
            event("👍", "message_reaction", t + 1, emoji = "👍"), event("mengetik", "agent_typing", t + 2),
            event("rahasia", "agent_message", t + 3, payload = """{"type":"tool_use"}"""),
            event("instruksi", "message", t + 4, payload = """{"role":"system"}"""),
            event("antar agen", "agent_message", t + 5, parentAgent = "ag-1"),
            event(null, "agent_message", t + 6), event("  ", "agent_message", t + 7),
            event("b", "agent_message", t + 8)
        ))
        assertEquals("semua bersarang = memang begitu bentuknya", listOf(muse("a")), shown(event("a", "agent_message", t, parentAgent = "x")))
    }

    @Test fun updatesAndUnfinishedTextDoNotDuplicate() {
        assertEquals(listOf(user("a"), muse("versi akhir"), user("c")), shown(
            event("versi awal", "agent_message", t + 1, id = "x", updated = t + 1),
            event("a", "user_message", t), event("c", "user_message", t + 3),
            event("versi akhir", "agent_message", t + 5, id = "x", updated = t + 9)
        ))
        assertEquals("sedang ditulis: ikut halaman", listOf(user("a")), shown(
            event("a", "user_message", t), event("baru setengah", "agent_message", t + 1, ready = false)))
        // Teks tampilan kosong: ambil dari payload. Gambar saja tetap satu gelembung.
        assertEquals(listOf(user("dari payload"), ChatMessage("user", "", 2)), shown(
            event("", "user_message", t, payload = """{"content":[{"type":"text","text":"dari payload"},{"type":"image","text":"x"}]}"""),
            event(null, "user_message", t + 1, payload = """{"attachments":[{},{}]}""")))
    }

    @Test fun orderFallsBackToServerOrderWithoutTimes() {
        assertEquals(listOf(user("a"), muse("b")), shown(event("a", "user_message", t, id = "1"), event("b", "agent_message", 0, id = "2")))
        assertEquals(emptyList<ServerMessage>(), parse().messages)
        assertNull(ChatEvents.parse(json("""{"messages":[]}""")))
        assertNull(ChatEvents.parse(json("[]")))
    }

    @Test fun stripsOnlyAddedSenderLabels() {
        assertEquals(listOf(user("oke bro")), shown(event("Anda:\n\noke bro", "user_message", t)))
        assertEquals("hapus aja", SenderLabel.strip("Anda:\n\nhapus aja"))
        assertEquals("hi", SenderLabel.strip("You:\n \n  hi"))
        assertEquals("siap", SenderLabel.strip("Muse:\n\nsiap"))
        assertEquals("siap", SenderLabel.strip("BOZ (1):\n\nsiap", "BOZ (1)"))
        for (kept in listOf(
            "Anda: gimana kabarnya?", "Kata Anda:\n\nbenar", "Anda", "Anda:", "Muse:\nsatu baris", "Hasilnya:\n\n1. a", "BOZ:\n\nsiap", ""
        )) assertEquals(kept, SenderLabel.strip(kept))
        val probe = parseChat("1:1\n" + """{"composer":true,"stop":false,"path":"/","threads":[],
            "messages":[{"role":"user","text":"Anda:\n\noke bro","media":0},{"role":"assistant","text":"BOZ:\n\nsiap"}]}""", "", "BOZ")!!
        assertEquals(listOf(user("oke bro"), muse("siap")), probe.page!!.messages)
    }

    @Test fun reportsRejectionAndUnknownShapeWithoutValues() {
        assertEquals(RouteReport("/chat/history", false, "ditolak server (HTTP 404)"),
            load({ 404 to """{"ok":false,"error":{"code":"x"}}""" }).second.routes.single())
        val snapshot = load({ 200 to """{"ok":true,"result":{"rows":[{"kunci":"nilai-rahasia","n":{"id_123":1}}]}}""" }).second
        assertEquals("format belum dikenal: {rows[{kunci,n}]}", snapshot.routes.single().detail)
        assertTrue(snapshot.messages.isEmpty())
    }

    @Test fun signedOutNeverTouchesNetwork() {
        val (gateway, snapshot) = load({ 200 to "{}" }, FakeCookie(null))
        assertEquals(listOf(RouteReport("gateway", false, "sesi: belum login")), snapshot.routes)
        assertTrue(gateway.http.isEmpty())
    }

    private val oke = """{"chat_events":[{"event_name":"user_message","display_text":"isi-rahasia"}],"has_more":false}"""
    private fun tries(gateway: FakeGateway) = gateway.http.count { it.requestUrl!!.encodedPath == "/v1/noise" }
    private fun open(gateway: FakeGateway, shared: SharedLine? = null): ServerSnapshot {
        gateway.start()
        return runBlocking { ServerChat(gateway.client(), listOf(1, 1, 1)).load(FakeCookie("sesi-uji-0123456789"), shared) }
    }

    @Test fun rejectedAtTheDoorRetriesWithAFreshToken() {
        val codes = ArrayDeque(listOf<Int?>(403, 500, null))
        val gateway = FakeGateway(server, door = { codes.removeFirst() }) { 200 to oke }
        val snapshot = open(gateway)
        assertEquals(1, snapshot.messages.size)
        assertTrue(snapshot.at > 0)
        assertTrue(snapshot.routes.single().detail, snapshot.routes.single().detail.startsWith("percobaan ke-3, sambungan sendiri\n"))
        assertEquals("token baru tiap percobaan", 3, gateway.http.count { it.requestUrl!!.encodedPath == "/api/hatch/token" })
    }

    @Test fun droppedWhileReadingRetriesThenSaysExactlyWhy() {
        val codes = ArrayDeque(listOf<Int?>(1011, null))
        assertTrue(open(FakeGateway(server, hangUp = { codes.removeFirst() }) { 200 to oke }).routes.single().ok)
    }

    @Test fun permanentFailureNamesTheStepAndLeaksNothing() {
        val gateway = FakeGateway(server, door = { 403 }) { 200 to oke }
        val route = open(gateway).routes.single()
        assertFalse(route.ok)
        assertEquals(4, tries(gateway))
        assertTrue(route.detail, "percobaan ke-4" in route.detail && "pintu gateway" in route.detail && "HTTP 403" in route.detail)
        for (secret in listOf("rahasia", "sesi-uji", "vm-a", "s0:")) assertFalse(route.detail, secret in route.detail)
    }

    @Test fun closeCodeIsReported() {
        val route = open(FakeGateway(server, hangUp = { 4401 }) { 200 to oke }).routes.single()
        assertEquals("/chat/history", route.route)
        assertTrue(route.detail, "kode 4401" in route.detail)
        assertFalse(route.detail, "rahasia" in route.detail)
    }

    @Test fun refusalsAreNotRetriedButServerErrorsAre() {
        val refused = FakeGateway(server) { 404 to "{}" }
        open(refused); assertEquals(1, refused.calls.size)
    }

    @Test fun serverErrorsAreRetried() {
        var n = 0
        val busy = FakeGateway(server) { if (n++ == 0) 503 to "{}" else 200 to oke }
        assertTrue(open(busy).routes.single().ok); assertEquals(2, busy.calls.size)
    }

    @Test fun borrowsTheLiveApproverLineFirst() {
        val gateway = FakeGateway(server) { 200 to oke }
        gateway.start()
        runBlocking {
            gateway.client().connect(FakeCookie("sesi-uji-0123456789")).use { live ->
                val snapshot = ServerChat(gateway.client(), listOf(1)).load(FakeCookie("sesi-uji-0123456789"), { it(live) })
                assertEquals(1, snapshot.messages.size)
                assertTrue(snapshot.routes.single().detail.startsWith("lewat sambungan approver\n"))
            }
        }
        assertEquals("tidak membuka sambungan kedua", 1, tries(gateway))
    }

    @Test fun brokenApproverLineFallsBackAndIsLeftAlone() {
        var asked = 0
        val gateway = FakeGateway(server) { 200 to oke }
        gateway.start()
        val chat = ServerChat(gateway.client(), listOf(1))
        val broken: SharedLine = { asked++; throw java.io.IOException("putus") }
        repeat(2) { assertTrue(runBlocking { chat.load(FakeCookie("sesi-uji-0123456789"), broken) }.routes.single().ok) }
        assertEquals("approver tidak diganggu berulang", 1, asked)
        val down = ServerChat(FakeGateway(server, door = { 403 }) { 200 to oke }.also { it.start() }.client(), listOf(1))
        assertEquals(listOf("sambungan approver", "gateway"),
            runBlocking { down.load(FakeCookie("sesi-uji-0123456789"), broken) }.routes.map { it.route })
    }

    @Test fun approverLineThatAppearsLaterIsUsed() {
        val gateway = FakeGateway(server, door = { 403 }) { 200 to oke }
        gateway.start()
        var turn = 0
        val shared: SharedLine = { if (turn++ == 0) null else kotlinx.serialization.json.Json.parseToJsonElement(oke) }
        assertTrue(runBlocking { ServerChat(gateway.client(), listOf(1, 1)).load(FakeCookie("sesi-uji-0123456789"), shared) }.routes.single().ok)
        assertEquals(1, tries(gateway))
    }

    @Test fun veryLongHistoryDoesNotBreakTheLine() {
        val rows = (1..600).joinToString(",") { """{"event_name":"agent_message","display_text":"$it ${"x".repeat(5_000)}"}""" }
        val snapshot = load({ 200 to """{"chat_events":[$rows],"has_more":true}""" }).second
        assertTrue(snapshot.routes.single().detail, snapshot.routes.single().ok)
    }

    @Test fun mergeOnlyAddsOlderMessagesOfTheSameChat() {
        val old = listOf(user("satu"), muse("**dua** itu `genap`"), user("tiga"), muse("empat"))
        val page = listOf(user("tiga"), muse("empat"), user("lima"))
        assertEquals(old.take(2) + page, mergeHistory(old, page))
        // Halaman menampilkan teks polos, server markdown.
        assertEquals(old.take(1) + listOf(muse("dua itu genap"), user("tiga")),
            mergeHistory(old, listOf(muse("dua itu genap"), user("tiga"))))
        val other = listOf(user("obrolan lain"), muse("empat"), user("beda"))
        assertEquals("satu kecocokan bukan bukti", other, mergeHistory(old, other))
        assertEquals(emptyList<ChatMessage>(), mergeHistory(old, emptyList()))
        // Pesan halaman yang tidak dikenal server tetap ada.
        val lead = listOf(user("asing"), user("tiga"), muse("empat"))
        assertEquals(old.take(1) + lead, mergeHistory(old, lead))
    }

    @Test fun serverHistoryIsNotShownInsideASideChat() {
        val history = ServerSnapshot(listOf(ServerMessage("user", "utama")), hasMore = true)
        fun at(path: String) = ChatState("a", ChatPage(composer = true, path = path), server = history).messages
        assertEquals(listOf(user("utama")), at("/"))
        assertEquals(listOf(user("utama")), at(""))
        assertTrue(at("/c/abc").isEmpty())
        assertTrue(ChatState("a", server = history).let { it.olderOnServer(it.timeline) })
        val side = ChatState("a", ChatPage(messages = listOf(user("lain")), path = "/c/abc"), server = history)
        assertFalse(side.olderOnServer(side.timeline))
    }

    /** Persis kasus di HP user: pesan pendek berulang, balasan mengutip teksnya. */
    @Test fun sentMessageStandsBetweenOldAndNewMessages() {
        val before = listOf(user("oke bro"), muse("[BOZ] siap bro."), user("oi"), muse("[BOZ] oi, sini bro."))
        fun chat(vararg fresh: ChatMessage) = ChatState("a", ChatPage(true, path = "/", messages = before + fresh), pending = "oi", before = before)
        fun texts(chat: ChatState) = chat.timeline.map { it.message.text }
        assertEquals(before.map { it.text } + "oi", texts(chat()))
        // Halaman baru memuat balasannya: pesan user tetap di atas balasan itu.
        assertEquals(before.map { it.text } + listOf("oi", "[BOZ] halo"), texts(chat(muse("[BOZ] halo"))))
        assertFalse("oi yang lama bukan pesan ini", chat().arrived)
        assertTrue(chat(user("oi")).arrived)
        assertTrue("teks boleh ditampilkan beda", chat(user("oi 👋")).arrived)
    }

    @Test fun messageSentBeforeHistoryLoadsStaysAtTheBottom() {
        fun chat(vararg shown: ChatMessage) = ChatState("a", ChatPage(true, path = "/", messages = shown.toList()), pending = "oi")
        val old = arrayOf(user("dulu"), muse("sekali"))
        assertEquals("oi", chat().timeline.single().message.text)
        assertEquals("oi", chat(*old).timeline.last().message.text)
        assertFalse(chat(*old).arrived || chat(*old).replied)
        assertTrue(chat(*old, user("oi"), muse("ya")).let { it.arrived && it.replied })
    }

    @Test fun freshMessagesAreFoundByOrder() {
        val a = listOf(user("oi"), muse("ya"), user("oi"), muse("ya"))
        assertEquals(0, freshCount(a, a))
        assertEquals(2, freshCount(a, a + user("oi") + muse("ya")))
        assertEquals("yang lama dibuang dari halaman", 1, freshCount(a + user("x"), a.drop(2) + user("x") + muse("baru")))
        assertEquals("riwayat lama dimuat di depan", 1, freshCount(a, listOf(user("dulu"), muse("sekali")) + a + user("baru")))
        assertEquals("balasan terakhir masih memanjang", 1, freshCount(a.dropLast(1) + muse("y"), a + user("baru")))
        assertEquals(2, freshCount(emptyList(), a.take(2)))
        assertEquals(0, freshCount(a, emptyList()))
    }

    @Test fun repeatedShortTextsDoNotScrambleHistory() {
        val all = listOf(user("lama"), muse("iya"), user("oi"), muse("ya"), user("tes"), user("oi"), muse("sip"))
        val page = all.drop(2) + user("baru")
        assertEquals(all + user("baru"), mergeHistory(all, page))
        // Server melewatkan satu pesan di tengah: tetap tidak ada yang dobel.
        assertEquals(all + user("baru"), mergeHistory(all - user("tes"), page))
    }

    @Test fun serverHistoryIsChronological() {
        fun row(text: String, at: Long?) = """{"event_name":"user_message","display_text":"$text"${at?.let { ",\"occurred_at_ms\":$it" }.orEmpty()}}"""
        val rows = listOf(row("tiga", 30), row("satu", 10), row("nempel", null), row("dua", 20)).joinToString()
        val history = ChatEvents.parse(kotlinx.serialization.json.Json.parseToJsonElement("""{"chat_events":[$rows],"has_more":false}"""))!!
        assertEquals(listOf("satu", "nempel", "dua", "tiga"), history.messages.map { it.text })
    }

    @Test fun nativeScreenNeverHidesTheLoginPage() {
        fun shown(
            token: TokenStatus?, live: Boolean = false, wasLive: Boolean = false,
            hasSession: Boolean = false, enabled: Boolean = true, id: String = "a"
        ) = showsNativeChat(enabled, ChatState(id, live = live, wasLive = wasLive), "a", token, hasSession)
        assertFalse("belum pernah dicek", shown(null))
        assertFalse(shown(TokenStatus.LOGOUT))
        assertFalse(shown(TokenStatus.LOGOUT, wasLive = true))
        // Halaman logout muse.ai juga punya kolom chat: itu BUKAN bukti login, harus ke halaman login.
        assertFalse("logout + kolom chat landing bukan login", shown(TokenStatus.LOGOUT, live = true))
        assertFalse("akun belum login walau ada kolom chat", shown(null, live = true))
        assertTrue(shown(TokenStatus.AKTIF))
        assertTrue(shown(TokenStatus.TERBATAS))
        // Bukti login dari cookie sesi, walau status token belum sempat terbaca.
        assertTrue("ada cookie sesi + kolom chat hidup", shown(null, live = true, hasSession = true))
        assertTrue("pindah obrolan setelah pernah login", shown(null, wasLive = true))
        assertFalse("keadaan akun lain", shown(null, live = true, hasSession = true, id = "b"))
        assertFalse(shown(TokenStatus.AKTIF, live = true, enabled = false))
    }

    @Test fun readsPageProbe() {
        val probe = parseChat("9:1\n" + """{"composer":true,"stop":false,"path":"/c/x","threads":[{"path":"/c/x","title":"T"}],
            "messages":[{"role":"user","text":"a\nb","media":2}]}""", "")!!
        assertEquals("9:1", probe.mark)
        assertEquals(ChatPage(true, false, "/c/x", listOf(ChatThread("/c/x", "T")), listOf(ChatMessage("user", "a\nb", 2))), probe.page)
        assertNull("tidak berubah", parseChat("", "9:1")!!.page)
        assertNull(parseChat(null, "9:1"))
        assertNull(parseChat("1:1\n{rusak", ""))
    }
}
