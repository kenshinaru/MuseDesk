package app.musedesk.approver

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.mockwebserver.MockWebServer
import okio.ByteString.Companion.toByteString
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.spec.X509EncodedKeySpec
import java.util.concurrent.CopyOnWriteArrayList
import javax.crypto.KeyAgreement

private fun hex(text: String) = ByteArray(text.length / 2) { text.substring(2 * it, 2 * it + 2).toInt(16).toByte() }
private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }

class NoiseTest {
    @Test fun x25519MatchesRfc7748() {
        assertEquals(
            "c3da55379de9c6908e94ea4df28d084f32eccf03491c71f754b4075577a28552",
            X25519.agree(
                hex("a546e36bf0527c9d3b16154b82465edd62144c0ac1fc5a18506a2244ba449ac4"),
                hex("e6db6867583030db3594c1a424b15f7c726624ec26b3353b10a903a6d0ab1c4c")
            ).hex()
        )
        // Kunci publik pembanding dihitung dengan OpenSSL.
        val alice = X25519.KeyPair(hex("77076d0a7318a57d3c16c17251b26645df4c2f92ebc0992ac177fba51db92c2a"))
        assertEquals("f8a9535a2d2ff605e8e144d54f4ef5c62313a2055dbb21fddd3fd9c299eb015d", alice.public.hex())
        // 1000 putaran dari RFC.
        var k = ByteArray(32).also { it[0] = 9 }
        var u = k
        repeat(1000) { val next = X25519.agree(k, u); u = k; k = next }
        assertEquals("684cf59ba83309552800ef566f2f4d3c1c3887c49360e3875f2eb94d99532c51", k.hex())
        assertThrows(IllegalArgumentException::class.java) { X25519.agree(k, ByteArray(32)) }
    }

    @Test fun x25519AgreesWithPlatform() {
        val prefix = hex("302a300506032b656e032100")
        repeat(50) {
            val theirs = KeyPairGenerator.getInstance("X25519").generateKeyPair()
            val mine = X25519.generate()
            val expected = KeyAgreement.getInstance("X25519").run {
                init(theirs.private)
                doPhase(KeyFactory.getInstance("X25519").generatePublic(X509EncodedKeySpec(prefix + mine.public)), true)
                generateSecret()
            }
            assertArrayEquals(expected, X25519.agree(mine.private, theirs.public.encoded.takeLast(32).toByteArray()))
        }
    }

    /** Vektor direkam dari work/noise.cjs asli dengan kunci tetap. */
    @Test fun handshakeAndFramesMatchOriginalClient() {
        val noise = NoiseInitiator(pair(0x11), pair(0x22))
        assertEquals("7b4e909bbe7ffe44c465a220037d608ee35897d31ef972f07f74892cb0f73f130a205555555555555555555555555555555555555555555555555555555555555555", noise.message1(ProtoWriter().bytes(1, ByteArray(32) { 0x55 }).build()).hex())
        noise.readMessage2(hex("7b0d47d93427f8311160781c7c733fd89f88970aef490d8aa0ee19a4cb8a1b1476c390387466635d58f0323bdcbe69099601a1a274074852c87a5a56adbc22007e01cfe599cd376503e03f5428a3b0bf4389e1e5df3cab06fce7d293951b5bd6772d7217c0fc7ba7f3947f"))
        assertEquals("b9cb19690dfcfb9a42e033388870388167c822982ffe1d4ef4c15a4d3e5d9d41670669d47fb0bcc69a82863aea34eebbcb30e686541e1221ccb9e8f6da9011b9", noise.message3().hex())
        val (send, receive) = noise.split()
        val transport = NoiseTransport(send, receive)
        val (stream, frames) = transport.request("GET", "/approvals", listOf("x-app-id" to "hatch-web"), EMPTY)
        val plain = CipherState(hex("eb2fe0bed643c43335b1354ec654dc80e37916a5b95f315e54435ddd476ef060")).decrypt(frames.single())
        // chunk_id acak, jadi bandingkan mulai field sesudahnya.
        val original = "08e3e987dad8bba9f1c101100018012234080112300801122c0a03474554120a2f617070726f76616c731a150a08782d6170702d6964120968617463682d77656222002801"
        assertTrue(plain.hex().endsWith(original.substring(original.indexOf("10001801"))))
        assertNull(transport.read(hex("7baef57d1d8c0be00c2f60506902bc03c9d7dee5d8abe534633b39cffd24384171f14438")))
        val head = transport.read(hex("17af3c5ed748b3516dda284a50aea158d4a2633044ec376218918e4623188c294e"))!!
        val tail = transport.read(hex("ff9c8467cc5de0d2b45fff961833d04831626c76feda6e538db107f378898c148cdf7cce5666d675762b017239ba9ad895712395b1a3f9a5f7a10dda5efeee28049ad7b8"))!!
        assertEquals(stream, head.streamId)
        assertEquals(200, head.status)
        assertFalse(head.end)
        assertTrue(tail.end)
        assertEquals("{\"ok\":true,\"result\":{\"pending\":[]}}", String(head.body + tail.body))
    }

    @Test fun tamperedOrBrokenFramesAreRejected() {
        val key = ByteArray(32) { 7 }
        val sealed = CipherState(key).encrypt(byteArrayOf(1, 2, 3))
        sealed[0] = (sealed[0].toInt() xor 1).toByte()
        assertThrows(Exception::class.java) { CipherState(key).decrypt(sealed) }
        for (bad in listOf("08", "0affffffff0f01", "0a05aa", "0b", "08ffffffffffffffffffffff01"))
            assertThrows(bad, ProtocolException::class.java) { ProtoReader(hex(bad)) }
        val big = CipherState(key).let { cipher ->
            cipher.encrypt(ProtoWriter().varint(1, 1).varint(2, 0).varint(3, 9_000_000).bytes(4, EMPTY).build())
        }
        assertThrows(ProtocolException::class.java) { NoiseTransport(CipherState(key), CipherState(key)).read(big) }
    }

    @Test fun domainFinderShowsHostsOnly() {
        fun find(json: String) = Approver.findDomain(Json.parseToJsonElement(json))
        assertEquals("registry.npmjs.org", find("""{"approval_id":"x","request":{"destination_domain":"registry.npmjs.org"}}"""))
        assertEquals("", find("""{"host":"https://a.example/?token=rahasia"}"""))
        assertEquals("", find("""{"host":"localhost","url":"a.example"}"""))
    }
}

/** Gateway tiruan: REST + WebSocket + responder Noise, cukup untuk alur penuh approver. */
class ApproverFlowTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val server = MockWebServer()
    private val cookie = FakeCookie("sesi-lama-0123456789")
    private val decisions = CopyOnWriteArrayList<String>()
    private val cards = CopyOnWriteArrayList<String>()
    @Volatile private var sweeps = 0
    @Volatile private var tokenStatus = 200
    @Volatile private var tokenBody = """{"token":"s0:rahasia","notary_token":"n"}"""
    @Volatile private var vms = """[{"vm_id":"vm-a","name":"A"},{"vm_id":"vm-b","name":"B","is_preferred":true}]"""

    private fun answer(path: String, body: String): Pair<Int, String> {
        if (path == "/approvals") {
            sweeps++
            val list = cards.joinToString(",") { """{"approval_id":"$it","destination_domain":"$it.example.com"}""" }
            return 200 to """{"ok":true,"result":{"pending":[$list],"pending_approvals":[$list]}}"""
        }
        val id = path.removePrefix("/approvals/").removeSuffix("/decide")
        decisions += "$id $body"
        if (id == "keras" || (id == "sekali" && "allow_always" in body))
            return 400 to """{"ok":false,"error":{"code":"scope"}}"""
        cards -= id
        return 200 to """{"ok":true,"result":{"approval":{"status":"allowed"}}}"""
    }

    private fun approver(poll: Long = 40) = Approver(
        scope, MuseGateway(server.url("/"), server.url("/v1/noise")), retryMs = 20, sessionPollMs = 30
    ) { poll }

    private val gateway = FakeGateway(server, tokenReply = { tokenStatus to tokenBody }, vms = { vms }) { call ->
        if (call.path == "/chat/history") return@FakeGateway 200 to """{"chat_events":[]}"""
        assertEquals(NoiseTransport.SENTINEL, call.service)
        answer(call.path, call.body)
    }
    private val http get() = gateway.http
    private val sockets get() = gateway.sockets

    private fun start(approver: Approver) {
        gateway.start()
        approver.sync(mapOf("a" to { cookie }))
    }

    /** Riwayat menumpang sambungan approver tanpa mengacaukan sweep, dan putusnya pulih sendiri. */
    @Test fun historyRidesOnTheApproverLine() {
        val approver = approver(poll = 5)
        suspend fun read() = approver.borrow("a") { it.call("GET", "/chat/history", null, NoiseTransport.DAEMON) }
        assertNull(runBlocking { read() })
        start(approver)
        eventually("menyapu") { sweeps > 2 }
        repeat(20) { assertNotNull(runBlocking { read() }) }
        assertEquals("tetap satu sambungan", 1, sockets.size)
        cards += "biasa"
        eventually("tetap menyetujui") { cards.isEmpty() }
        assertTrue(runCatching { runBlocking { approver.borrow("a") { throw java.io.IOException("putus") } } }.isFailure)
        val before = sweeps
        eventually("menyambung ulang") { sweeps > before + 3 && runBlocking { read() } != null }
        approver.stopAll()
        eventually("berhenti") { runBlocking { read() } == null }
    }

    private fun eventually(what: String, ok: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 8_000
        while (!ok()) {
            assertTrue("menunggu: $what", System.currentTimeMillis() < deadline)
            Thread.sleep(10)
        }
    }

    @After fun tearDown() { scope.cancel(); server.shutdown() }

    @Test fun approvesPermanentlyWithFallback() {
        cards += listOf("biasa", "sekali", "keras")
        val approver = approver()
        start(approver)
        eventually("dua disetujui, satu mentok") { approver.status.value["a"]?.let { it.approved == 2 && it.stuck == 1 } == true }
        val status = approver.status.value.getValue("a")
        assertEquals(ApproverState.ACTIVE, status.state)
        assertEquals("sekali.example.com", status.lastDomain)
        assertEquals(
            """biasa {"decision":"allow_always","always_scope":"destination_domain","allow_always_scope":"destination_domain"}""",
            decisions.first()
        )
        assertEquals("kartu dobel hanya diputus sekali", 1, decisions.count { it.startsWith("biasa") })
        assertTrue(decisions.contains("""sekali {"decision":"allow_once"}"""))
        val before = sweeps
        eventually("tetap memeriksa") { sweeps > before + 3 }
        assertEquals("kartu mentok berhenti dicoba", 6, decisions.count { it.startsWith("keras") })
        val token = http.first { it.path == "/api/hatch/token" }
        assertEquals("hatch_sess=sesi-lama-0123456789", token.getHeader("Cookie"))
        assertEquals("same-origin", token.getHeader("Sec-Fetch-Site"))
        assertEquals("""{"vmAddress":"https://vm-b.metaaivm.com/","vmName":"B"}""", token.body.readUtf8())
        assertEquals("sesi-hasil-rotasi-server-0001", cookie.value)
        val upgrade = http.first { it.path!!.startsWith("/v1/noise") }.requestUrl!!
        assertEquals("vm-b", upgrade.queryParameter("vm_id"))
        assertEquals("s0:rahasia", upgrade.queryParameter("auth_token"))
        assertNull(http.first { it.path!!.startsWith("/v1/noise") }.getHeader("Cookie"))
    }

    @Test fun reconnectsAfterDrop() {
        val approver = approver()
        start(approver)
        eventually("aktif") { approver.status.value["a"]?.state == ApproverState.ACTIVE }
        sockets.first().close(1001, null)
        cards += "baru"
        eventually("pulih setelah ditutup server") { approver.status.value["a"]?.approved == 1 }
        // Frame yang gagal didekripsi tidak boleh dilanjutkan di koneksi yang sama.
        val connections = http.count { it.path!!.startsWith("/v1/noise") }
        sockets.last().send(ByteArray(40).toByteString())
        eventually("sambung ulang") { http.count { it.path!!.startsWith("/v1/noise") } > connections }
        cards += "lagi"
        eventually("pulih setelah frame rusak") { approver.status.value["a"]?.approved == 2 }
        assertEquals(ApproverState.ACTIVE, approver.status.value["a"]?.state)
    }

    @Test fun replacedCookieNeverReusesOldConnection() {
        val approver = approver()
        start(approver)
        eventually("aktif") { approver.status.value["a"]?.state == ApproverState.ACTIVE }
        // Logout di halaman: cookie diganti sesi yang belum login, soket lama masih terbuka.
        tokenStatus = 401
        cookie.value = "sesi-anonim-setelah-logout"
        eventually("berhenti") { approver.status.value["a"]?.state == ApproverState.NEEDS_LOGIN }
        cards += "jangan-disetujui"
        Thread.sleep(200)
        assertTrue(decisions.isEmpty())
        eventually("soket lama ditutup") { sockets.isEmpty() }
    }

    @Test fun waitsForNewSessionThenResumes() {
        tokenStatus = 401
        val approver = approver()
        start(approver)
        eventually("butuh login") { approver.status.value["a"]?.state == ApproverState.NEEDS_LOGIN }
        tokenStatus = 200
        cookie.value = "sesi-baru-setelah-login-ulang"
        eventually("aktif lagi") { approver.status.value["a"]?.state == ApproverState.ACTIVE }
    }

    @Test fun reportsVmMismatchAndMissingVm() {
        tokenStatus = 403
        tokenBody = """{"error":"hatch_vm_auth_no_match"}"""
        val approver = approver()
        start(approver)
        eventually("ditolak") { approver.status.value["a"]?.state == ApproverState.VM_MISMATCH }
        approver.stopAll()
        vms = "[]"
        approver.sync(mapOf("a" to { cookie }))
        eventually("belum ada VM") { approver.status.value["a"]?.state == ApproverState.NEEDS_LOGIN }
    }

    @Test fun refusesVmIdThatIsNotAHostLabel() {
        vms = """[{"vm_id":"evil.example/#"}]"""
        val approver = approver()
        start(approver)
        eventually("ditolak") { approver.status.value["a"]?.state == ApproverState.RETRYING }
        assertTrue(http.none { it.path == "/api/hatch/token" })
    }

    @Test fun stopsCleanlyAndRestarts() {
        val approver = approver()
        start(approver)
        eventually("aktif") { approver.status.value["a"]?.state == ApproverState.ACTIVE }
        approver.sync(emptyMap())
        eventually("soket ditutup") { sockets.isEmpty() }
        Thread.sleep(100)
        val before = sweeps
        cards += "setelah-mati"
        Thread.sleep(250)
        assertEquals(before, sweeps)
        assertTrue(decisions.isEmpty())
        assertTrue(approver.status.value.isEmpty())
        approver.sync(mapOf("a" to { cookie }))
        eventually("hidup lagi") { approver.status.value["a"]?.approved == 1 }
    }

    @Test fun wakeSkipsTheWait() {
        val approver = approver(poll = 600_000)
        start(approver)
        eventually("aktif") { approver.status.value["a"]?.state == ApproverState.ACTIVE }
        cards += "mendadak"
        approver.wake("a")
        eventually("langsung diproses") { approver.status.value["a"]?.approved == 1 }
    }
}
