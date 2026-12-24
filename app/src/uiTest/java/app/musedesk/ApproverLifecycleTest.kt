package app.musedesk

import android.app.Application
import android.os.Looper
import android.webkit.CookieManager
import androidx.lifecycle.ViewModelStore
import app.musedesk.approver.MuseGateway
import app.musedesk.data.Account
import app.musedesk.data.TokenStatus
import app.musedesk.token.TokenClient
import app.musedesk.token.TokenProblem
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/** Kapan approver menyala dan mati, lewat ViewModel + WebEngine asli dan gateway tiruan. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ApproverLifecycleTest {
    private val server = MockWebServer()
    private val tokenServer = MockWebServer()
    private lateinit var vm: DeskViewModel
    private val account = Account(id = "akun-uji", name = "muse 1")

    @Before fun setUp() {
        // Cukup menolak: yang diuji adalah hidup/matinya pekerja, bukan isi protokolnya.
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = MockResponse().setResponseCode(401)
        }
        tokenServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = when (request.path) {
                "/api/hatch/invite" -> MockResponse().setBody("{}")
                "/api/auth/check" -> MockResponse().setBody("""{"access_token":"rahasia-akses"}""")
                else -> MockResponse().setBody("""{"topup_balance":1238800000,"topup_total":2400000000}""")
            }
        }
        vm = DeskViewModel(
            RuntimeEnvironment.getApplication(), MuseGateway(server.url("/"), server.url("/ws")),
            TokenClient(tokenServer.url("/"), tokenServer.url("/"), retryMs = 10)
        )
        vm.saveAccount(account)
        eventually("akun tersimpan") { current() != null }
        vm.engine.obtain(account, 3, setOf(account.id))
    }

    @After fun tearDown() {
        vm.deleteAccount(account)
        // DataStore dipakai bersama antar tes: tunggu tulisannya selesai.
        eventually("akun terhapus") { current() == null }
        logout()
        // ViewModel yang masih hidup bisa menahan antrean tulis DataStore milik tes berikutnya.
        ViewModelStore().apply { put("vm", vm) }.clear()
        advance(100)
        server.shutdown()
        tokenServer.shutdown()
    }

    private fun current() = vm.state.value.accounts.firstOrNull { it.id == account.id }
    private fun running() = account.id in vm.approverStatus.value
    private fun login() =
        CookieManager.getInstance().setCookie("https://muse.ai", "hatch_sess=sesi-uji-0123456789")
    private fun logout() = CookieManager.getInstance().removeAllCookies(null)

    private fun advance(millis: Long) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(millis))
        Thread.sleep(10)
    }

    private fun eventually(what: String, ok: () -> Boolean) {
        repeat(400) { if (ok()) return; advance(100) }
        assertTrue("menunggu: $what", ok())
    }

    private fun staysOff(what: String) = repeat(80) {
        advance(100)
        assertTrue(what, !running())
    }

    private fun startByLogin() {
        login()
        eventually("nyala setelah login") { running() }
        eventually("menghubungi gateway") { server.requestCount > 0 }
    }

    @Test fun startsOnlyAfterLoginAndStopsOnLogout() {
        staysOff("belum login")
        assertEquals(0, server.requestCount)
        startByLogin()
        assertTrue(current()!!.autoApprove)
        logout()
        eventually("mati setelah logout") { !running() }
        staysOff("tetap mati")
    }

    @Test fun switchStopsAtOnceAndPersists() {
        startByLogin()
        vm.setAutoApprove(account.id, false)
        assertTrue("berhenti saat itu juga", !running())
        staysOff("tidak menyala sendiri")
        assertEquals(false, current()?.autoApprove)
        vm.setAutoApprove(account.id, true)
        eventually("nyala lagi") { running() }
        // Lewat editor akun.
        vm.saveAccount(current()!!.copy(autoApprove = false))
        eventually("mati lewat editor") { !running() }
        vm.saveAccount(current()!!.copy(autoApprove = true))
        eventually("nyala lewat editor") { running() }
    }

    @Test fun sleepStopsAndWakeRestarts() {
        startByLogin()
        vm.hibernate(account.id)
        assertTrue(!running())
        staysOff("akun tidur")
        vm.engine.obtain(account, 3, setOf(account.id))
        eventually("nyala saat dibangunkan") { running() }
        // Jalur otomatis (memori penuh) tidak lewat vm.hibernate; di latar pun harus segera mati.
        vm.foreground = false
        advance(100)
        vm.engine.trimMemory(emptySet())
        advance(500)
        assertTrue("berhenti segera", !running())
    }

    @Test fun deleteStopsForGood() {
        startByLogin()
        vm.deleteAccount(account)
        assertTrue(!running())
        staysOff("akun dihapus")
    }

    private fun token() = vm.state.value.usage[account.id]?.token

    @Test fun tokenFollowsLoginAndSessionEnd() {
        fun unknown() = vm.tokenChecks.value[account.id].let { it?.running == false && it.problem == TokenProblem.LOGIN_UNKNOWN }
        eventually("dicek walau belum login") { unknown() }
        assertEquals("tanpa jawaban server tidak boleh bilang logout", null, token())
        assertEquals(0, tokenServer.requestCount)
        // Cek tanpa cookie menunggu jawaban halaman belasan detik, jadi pakai jarak semenit.
        justChecked(60_000)
        login()
        // Login baru langsung dicek, tanpa menunggu pembatas semenit.
        eventually("angka server tersimpan") { token()?.topupBalance == 1_238_800_000L }
        assertEquals(TokenStatus.AKTIF, token()?.status)
        assertTrue("rahasia tidak ikut tersimpan", vm.exportJson().let { "rahasia" !in it && "sesi-uji" !in it })
        // Akun tidur tetap bisa dicek.
        vm.hibernate(account.id)
        idle()
        val asked = tokenServer.requestCount
        assertTrue(vm.checkToken(account))
        eventually("dicek saat tidur") { tokenServer.requestCount >= asked + 3 && !checking() }
        vm.clearSessionAndReload(account)
        assertTrue("tidak dicek selagi sesi dihapus", !vm.checkToken(account))
        eventually("angka lama hilang") { token()?.topupBalance == null }
        eventually("dicek ulang tanpa sesi") { unknown() }
        assertEquals(null, token())
    }

    private fun checking() = vm.tokenChecks.value[account.id]?.running == true
    private fun idle() = eventually("cek selesai") { !checking() }

    /** Tanpa tombol: angka diperbarui sendiri di depan, berhenti di latar, menyusul saat dibuka. */
    @Test fun tokenRefreshesByItselfOnlyOnScreen() {
        login()
        eventually("cek pertama") { token()?.topupBalance == 1_238_800_000L }
        idle()
        val first = tokenServer.requestCount
        waitChecks(first + 6)
        vm.foreground = false
        idle()
        val paused = tokenServer.requestCount
        repeat(20) { advance(10_000) }
        assertEquals("di latar tidak mengecek", paused, tokenServer.requestCount)
        vm.foreground = true
        waitChecks(paused + 3)
        justChecked()
    }

    /** Pemicu cepat (ganti akun, balasan selesai) tidak menembak server bertubi-tubi. */
    private fun justChecked(gapMs: Long = 10_000) {
        idle()
        vm.checkToken(account)
        idle()
        assertTrue("dibatasi per akun", !vm.checkToken(account, gapMs))
    }

    private fun waitChecks(count: Int) {
        repeat(100) { if (tokenServer.requestCount < count) advance(5_000) }
        assertTrue("cek berkala: ${tokenServer.requestCount} < $count", tokenServer.requestCount >= count)
    }

    @Test fun newLoginIsCheckedAutomatically() {
        login()
        vm.engine.reload(account, 3, setOf(account.id))
        eventually("cek otomatis") { token()?.status == TokenStatus.AKTIF }
    }
}
