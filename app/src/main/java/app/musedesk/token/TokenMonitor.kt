package app.musedesk.token

import app.musedesk.approver.SessionCookie
import app.musedesk.data.TokenInfo
import app.musedesk.data.TokenStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/** Keadaan cek yang sedang/terakhir berjalan; angkanya sendiri tersimpan di `AccountUsage.token`. */
data class TokenCheck(
    val running: Boolean = false, val problem: TokenProblem? = null, val http: Int = 0,
    /** Kapan server terakhir memberi angka (atau menolak sesinya); 0 = belum selama aplikasi hidup. */
    val at: Long = 0
)

/** Pengatur cek token per akun. Semua fungsi dipanggil dari main thread. */
internal class TokenMonitor(
    private val scope: CoroutineScope,
    private val client: TokenClient,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
    private val save: (String, TokenInfo) -> Unit
) {
    private val started = HashMap<String, Long>()
    private val jobs = HashMap<String, Job>()
    private val slots = Semaphore(2)
    private val _checks = MutableStateFlow<Map<String, TokenCheck>>(emptyMap())
    val checks: StateFlow<Map<String, TokenCheck>> = _checks

    /** Umur cek terakhir akun ini; null bila belum pernah dicek atau sesinya baru dihapus. */
    fun age(id: String): Long? = started[id]?.let { clock() - it }
    fun running(id: String): Boolean = jobs[id]?.isActive == true

    /**
     * Mulai cek, kecuali cek akun itu masih berjalan atau yang terakhir belum setua [gapMs].
     * @return true bila cek dimulai.
     */
    fun check(
        id: String, gapMs: Long, page: suspend () -> Int? = { null }, cookie: () -> SessionCookie
    ): Boolean {
        if (running(id) || age(id)?.let { it < gapMs } == true) return false
        started[id] = clock()
        val session = cookie()
        // Masalah terakhir tetap tercatat selama cek ulang, supaya kartunya tidak berkedip.
        _checks.update { it + (id to (it[id] ?: TokenCheck()).copy(running = true)) }
        jobs[id] = scope.launch {
            val result = withContext(Dispatchers.IO) { slots.withPermit { client.check(session, page) } }
            result.info?.let { save(id, it) }
            // Sesi hidup tanpa angka tidak memajukan jamnya: yang tampil masih angka lama.
            val read = result.info?.takeIf { it.hasNumbers || it.status == TokenStatus.LOGOUT }?.checkedAt
            _checks.update {
                it + (id to TokenCheck(false, result.problem, result.http, read ?: it[id]?.at ?: 0))
            }
        }
        return true
    }

    /** Sesi dihapus: hasil cek yang masih di jalan tidak boleh tersimpan. */
    fun forget(id: String) {
        jobs.remove(id)?.cancel()
        started.remove(id)
        _checks.update { it - id }
    }
}
