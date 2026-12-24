package app.musedesk.web

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Klien Inject Token (Suntik Token) ke API pelanggan di VPS (app.isn-t.com/inject).
 *
 * Keamanan ditegakkan di server: harga/status hanya dari server, order id & access_token
 * acak kripto (anti-IDOR, terikat device), idempotency key (anti double-order), inject
 * sekali saja. Klien cuma mengirim identitas AMAN: kode referral milik akun Muse user —
 * TIDAK pernah cookie/password. Status di-cek otomatis (poll), satu-satunya tombol aksi
 * adalah Batalkan.
 */
class InjectClient(
    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS).readTimeout(25, TimeUnit.SECONDS).build()
) {
    companion object {
        const val BASE = "https://app.isn-t.com/inject"
        const val UA = "MuseDesk/1.0"
    }

    data class Order(
        val oid: String,
        val accessToken: String,
        val status: String,
        val payAmount: Int,
        val qty: Int,
        val unitPrice: Int,
        val total: Int,
        val expiresAt: String?,
        val done: Int,
        val qrUrl: String?,
        val reused: Boolean,
        val result: String?,
    )

    data class Reply<T>(val ok: Boolean, val data: T? = null, val error: String? = null)

    private val JSON = "application/json; charset=utf-8".toMediaType()

    private fun headers(b: Request.Builder, token: String? = null, device: String? = null) {
        b.header("User-Agent", UA).header("Accept", "application/json")
        if (token != null) b.header("X-Access-Token", token)
        if (device != null) b.header("X-Device-Id", device)
    }

    private fun parseOrder(o: JSONObject): Order = Order(
        oid = o.optString("oid"),
        accessToken = o.optString("access_token"),
        status = o.optString("status"),
        payAmount = o.optInt("pay_amount"),
        qty = o.optInt("qty"),
        unitPrice = o.optInt("unit_price"),
        total = o.optInt("total"),
        expiresAt = o.optString("expires_at").takeIf { it.isNotBlank() },
        done = o.optInt("done"),
        qrUrl = o.optString("qr_url").takeIf { it.isNotBlank() },
        reused = o.optBoolean("reused"),
        result = if (o.has("result")) o.opt("result")?.toString() else null,
    )

    private fun err(body: String?): String =
        runCatching { JSONObject(body ?: "").optString("error") }
            .getOrNull()?.takeIf { it.isNotBlank() } ?: "gagal menghubungi server"

    /** Harga resmi dari server (server-authoritative). */
    suspend fun price(): Reply<Int> = withContext(Dispatchers.IO) {
        runCatching {
            val req = Request.Builder().url("$BASE/price").get().also { headers(it) }.build()
            http.newCall(req).execute().use { r ->
                val body = r.body?.string()
                if (!r.isSuccessful) return@use Reply<Int>(false, error = err(body))
                val j = JSONObject(body ?: "{}")
                Reply(true, j.optInt("unit_price"))
            }
        }.getOrElse { Reply(false, error = it.message ?: "offline") }
    }

    /** Buat / ambil-ulang order (idempoten per device+idem). */
    suspend fun create(device: String, idem: String, ref: String, qty: Int): Reply<Order> =
        withContext(Dispatchers.IO) {
            runCatching {
                val payload = JSONObject()
                    .put("device_id", device).put("idem_key", idem)
                    .put("ref", ref).put("qty", qty).toString()
                val req = Request.Builder().url("$BASE/order")
                    .post(payload.toRequestBody(JSON)).also { headers(it) }.build()
                http.newCall(req).execute().use { r ->
                    val body = r.body?.string()
                    if (!r.isSuccessful) return@use Reply<Order>(false, error = err(body))
                    Reply(true, parseOrder(JSONObject(body ?: "{}")))
                }
            }.getOrElse { Reply(false, error = it.message ?: "offline") }
        }

    /** Cek status (server yang memverifikasi bayar & menjalankan inject sekali). */
    suspend fun status(oid: String, token: String, device: String): Reply<Order> =
        withContext(Dispatchers.IO) {
            runCatching {
                val req = Request.Builder().url("$BASE/order/$oid").get()
                    .also { headers(it, token, device) }.build()
                http.newCall(req).execute().use { r ->
                    val body = r.body?.string()
                    if (!r.isSuccessful) return@use Reply<Order>(false, error = err(body))
                    Reply(true, parseOrder(JSONObject(body ?: "{}")))
                }
            }.getOrElse { Reply(false, error = it.message ?: "offline") }
        }

    /** Batalkan order sendiri yang belum dibayar. */
    suspend fun cancel(oid: String, token: String, device: String): Reply<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                val req = Request.Builder().url("$BASE/order/$oid/cancel")
                    .post(ByteArray(0).toRequestBody(JSON))
                    .also { headers(it, token, device) }.build()
                http.newCall(req).execute().use { r ->
                    val body = r.body?.string()
                    if (!r.isSuccessful) return@use Reply<Unit>(false, error = err(body))
                    Reply(true, Unit)
                }
            }.getOrElse { Reply(false, error = it.message ?: "offline") }
        }

    /** Ambil gambar QRIS (diproksi server dari gateway lokal). */
    suspend fun qr(oid: String, token: String, device: String): ByteArray? =
        withContext(Dispatchers.IO) {
            runCatching {
                val req = Request.Builder().url("$BASE/order/$oid/qr").get()
                    .also { headers(it, token, device) }.build()
                http.newCall(req).execute().use { r ->
                    if (!r.isSuccessful) return@use null
                    r.body?.bytes()
                }
            }.getOrNull()
        }
}
