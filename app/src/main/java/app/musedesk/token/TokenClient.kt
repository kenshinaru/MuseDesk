package app.musedesk.token

import app.musedesk.approver.MuseGateway
import app.musedesk.approver.SessionCookie
import app.musedesk.approver.SessionUnreadable
import app.musedesk.approver.await
import app.musedesk.data.DeskJson
import app.musedesk.data.Subscription
import app.musedesk.data.TokenInfo
import app.musedesk.data.TokenStatus
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

enum class TokenProblem {
    /** Tidak tersambung sama sekali. */
    NETWORK,
    /** Cek sesi dijawab selain 200/401/403; status akun tidak diketahui. */
    SERVER,
    /** Sesi hidup, tapi angka tokennya tidak bisa dibaca saat ini. */
    NO_NUMBERS,
    /** Meta minta verifikasi di halaman Muse. */
    CHECKPOINT,
    /** Cookie login akun tidak ada/terbaca dan halamannya tidak bisa ditanya; belum tentu logout. */
    LOGIN_UNKNOWN,
    /** Halaman Muse akun ini terbukti login, tapi cookie-nya tidak terbaca aplikasi. */
    COOKIE_HIDDEN
}

/** [info] null berarti status akun tidak diketahui dan hasil lama harus dipertahankan. */
internal data class TokenResult(
    val info: TokenInfo?, val problem: TokenProblem? = null, val http: Int = 0
)

/** [code] kosong tanpa [problem] = server menjawab, tapi akun ini memang belum punya kode. */
internal data class Referral(val code: String = "", val problem: TokenProblem? = null, val http: Int = 0,
    val usesRemaining: Int = -1, val maxUses: Int = -1, val useCount: Int = -1)

/**
 * Cek status & token langsung ke server, persis urutan meta-token-check.md:
 * invite (sesi hidup?) → auth/check (tukar access_token) → hatch/subscription (angka).
 * LOGOUT hanya dari jawaban server, tidak pernah dari cookie yang gagal diambil.
 * Cookie dan access_token hanya lewat di memori; tidak pernah masuk hasil, log, atau pesan error.
 */
internal class TokenClient(
    private val web: HttpUrl = "https://muse.ai/".toHttpUrl(),
    private val api: HttpUrl = "https://hatch-api.meta.ai/".toHttpUrl(),
    private val retryMs: Long = 1_500L
) {
    private val http = OkHttpClient.Builder()
        // Cookie dan Bearer dipasang manual, jadi jangan pernah ikut pengalihan ke host lain.
        .followRedirects(false)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    private class Reply(val status: Int, val body: String)

    /** [page] menanyakan sesi lewat halaman akun (kode HTTP invite), null bila tidak bisa. */
    suspend fun check(cookie: SessionCookie, page: suspend () -> Int? = { null }): TokenResult = try {
        run(cookie, page)
    } catch (e: SessionUnreadable) {
        withoutCookie(page)
    } catch (e: IOException) {
        TokenResult(null, TokenProblem.NETWORK)
    }

    private suspend fun run(cookie: SessionCookie, page: suspend () -> Int?): TokenResult {
        // GET /api/auth/check sengaja tidak dipakai: ia menjawab 403 untuk sesi yang sah.
        var invite = museCall(cookie, "api/hatch/invite", null) ?: return withoutCookie(page)
        if (invite.status != 200 && CHECKPOINT !in invite.body) {
            // Penolakan pun diulang: halaman atau approver bisa merotasi cookie persis saat dikirim.
            delay(retryMs)
            invite = museCall(cookie, "api/hatch/invite", null) ?: return withoutCookie(page)
        }
        when (invite.status) {
            200 -> Unit
            401, 403 -> return when {
                CHECKPOINT in invite.body -> signedOut(invite.status, TokenProblem.CHECKPOINT)
                page() == 200 -> aliveWithoutNumbers(invite.status)
                else -> signedOut(invite.status)
            }
            else -> return TokenResult(null, TokenProblem.SERVER, invite.status)
        }
        val exchange = museCall(cookie, "api/auth/check", "{}") ?: return withoutCookie(page)
        val access = if (exchange.status == 200)
            ((parse(exchange.body) as? JsonObject)?.get("access_token") as? JsonPrimitive)
                ?.contentOrNull?.takeIf { it.isNotBlank() }
        else null
        // Bukan bukti logout: kehidupan sesi hanya ditentukan oleh invite.
        if (access == null) return aliveWithoutNumbers(exchange.status)
        val subscription = send(
            request(api.resolve("hatch/subscription")!!).header("Authorization", "Bearer $access").build()
        )
        if (subscription.status != 200) return aliveWithoutNumbers(subscription.status)
        return Subscription.parse(parse(subscription.body), now())?.let { TokenResult(it) }
            ?: aliveWithoutNumbers(200)
    }

    /** Kode referral akun ini langsung dari server, tanpa membutuhkan halamannya.
     *  Sesuai muse-generate-invite-code.md: GET dulu; bila code kosong dan invite
     *  belum EXHAUSTED, POST body kosong ke endpoint yang sama untuk reveal/generate. */
    suspend fun referral(cookie: SessionCookie): Referral = try {
        val reply = museCall(cookie, "api/hatch/invite", null)
        fun codeOf(r: Reply?): String =
            ((r?.takeIf { it.status == 200 }?.let { parse(it.body) } as? JsonObject)?.get("code") as? JsonPrimitive)
                ?.contentOrNull?.trim()?.uppercase().orEmpty()
        val code = codeOf(reply)
        fun intOf(name: String): Int =
            ((reply?.takeIf { it.status == 200 }?.let { parse(it.body) } as? JsonObject)?.get(name) as? JsonPrimitive)
                ?.contentOrNull?.toIntOrNull() ?: -1
        val remaining = intOf("uses_remaining"); val maxUses = intOf("max_uses"); val useCount = intOf("use_count")
        when {
            reply == null -> Referral(problem = TokenProblem.LOGIN_UNKNOWN)
            code.isNotBlank() -> Referral(code, usesRemaining = remaining, maxUses = maxUses, useCount = useCount)
            CHECKPOINT in reply.body -> Referral(problem = TokenProblem.CHECKPOINT, http = reply.status)
            reply.status == 200 && "EXHAUSTED" !in reply.body -> {
                val revealed = museCall(cookie, "api/hatch/invite", "")
                val revealedCode = codeOf(revealed)
                when {
                    revealed == null -> Referral(problem = TokenProblem.LOGIN_UNKNOWN)
                    revealedCode.isNotBlank() -> Referral(revealedCode, usesRemaining = remaining, maxUses = maxUses, useCount = useCount)
                    CHECKPOINT in revealed.body ->
                        Referral(problem = TokenProblem.CHECKPOINT, http = revealed.status)
                    else -> Referral(http = revealed.status)
                }
            }
            reply.status == 200 -> Referral(http = 200)
            else -> Referral(problem = TokenProblem.SERVER, http = reply.status)
        }
    } catch (e: SessionUnreadable) {
        Referral(problem = TokenProblem.LOGIN_UNKNOWN)
    } catch (e: IOException) {
        Referral(problem = TokenProblem.NETWORK)
    }

    private fun now() = System.currentTimeMillis()
    private fun signedOut(status: Int, problem: TokenProblem? = null) =
        TokenResult(TokenInfo(TokenStatus.LOGOUT, now()), problem, status)
    /** Cookie tidak ada di tangan: hanya jawaban server lewat halamannya yang bisa memutuskan. */
    private suspend fun withoutCookie(page: suspend () -> Int?): TokenResult = when (val status = page()) {
        200 -> TokenResult(TokenInfo(TokenStatus.AKTIF, now()), TokenProblem.COOKIE_HIDDEN, status)
        401, 403 -> signedOut(status)
        else -> TokenResult(null, TokenProblem.LOGIN_UNKNOWN)
    }
    private fun aliveWithoutNumbers(status: Int) =
        TokenResult(TokenInfo(TokenStatus.AKTIF, now()), TokenProblem.NO_NUMBERS, status)

    /** null bila cookie sesinya hilang di tengah jalan. Hanya hatch_sess yang dikirim. */
    private suspend fun museCall(cookie: SessionCookie, path: String, body: String?): Reply? {
        val sent = cookie.read() ?: return null
        val request = request(web.resolve(path)!!)
            .header("Cookie", "${MuseGateway.SESSION_COOKIE}=$sent")
            .apply { if (body != null) post(body.toByteArray().toRequestBody(JSON)) }
            .build()
        return send(request) { setCookie -> cookie.rotate(sent, setCookie) }
    }

    private fun request(url: HttpUrl) = Request.Builder().url(url)
        .apply { HEADERS.forEach { (name, value) -> header(name, value) } }

    private suspend fun send(request: Request, rotate: suspend (String) -> Unit = {}): Reply =
        http.newCall(request).await().use { response ->
            if (response.isSuccessful) MuseGateway.rotatedSession(response)?.let { rotate(it) }
            Reply(response.code, response.peekBody(MAX_BODY).string())
        }

    private fun parse(text: String): JsonElement? =
        runCatching { DeskJson.json.parseToJsonElement(text) }.getOrNull()

    internal companion object {
        private const val CHECKPOINT = "checkpointRequired"
        private const val MAX_BODY = 512L * 1024
        private val JSON = "application/json".toMediaType()

        /** Header §0; tanpa sec-* / Origin sebagian endpoint menjawab 403. */
        val HEADERS = listOf(
            "Origin" to "https://muse.ai",
            "Referer" to "https://muse.ai/",
            "Accept" to "application/json",
            "Accept-Language" to "en-US,en;q=0.9",
            "Content-Type" to "application/json",
            "sec-ch-ua" to "\"Google Chrome\";v=\"131\", \"Chromium\";v=\"131\", \"Not_A Brand\";v=\"24\"",
            "sec-ch-ua-mobile" to "?0",
            "sec-ch-ua-platform" to "\"Windows\"",
            "sec-fetch-dest" to "empty",
            "sec-fetch-mode" to "cors",
            "sec-fetch-site" to "same-origin",
            "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
        )
    }
}
