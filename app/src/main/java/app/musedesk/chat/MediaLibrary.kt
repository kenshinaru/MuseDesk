package app.musedesk.chat

import app.musedesk.approver.MuseGateway
import app.musedesk.approver.RpcRejected
import app.musedesk.data.MediaItem
import app.musedesk.data.sha256
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/** Berkas yang siap dikirim; sudah disalin ke HP supaya bisa dibaca ulang saat mencoba lagi. */
data class Outgoing(val file: File, val name: String, val mime: String) {
    val size: Long get() = file.length()
    fun shown() = MediaItem(MediaItem.kindOf(mime), name, mime, size = size, local = file.path)
}

/** Berkasnya sudah tidak ada di penyimpanan akun Muse. */
internal class MediaGone : IOException("berkasnya sudah tidak ada di Muse")

/**
 * Mengambil lampiran dari penyimpanan akun lewat kanal yang sama dengan chat (GET /fs/raw dan
 * /fs/thumbnail), lalu menyimpannya di cache HP per akun. Tidak ada alamat umum yang dibuat.
 */
internal class MediaLibrary(
    private val gateway: MuseGateway, private val lines: AccountLines, private val root: File,
    private val part: Int = 1024 * 1024
) {
    private val gates = ConcurrentHashMap<String, Mutex>()

    private fun folder(accountId: String) = File(root, sha256(accountId).take(16))
    private fun place(accountId: String, item: MediaItem) =
        File(folder(accountId), sha256(item.path + "|" + item.size).take(20))

    /** Gambar kecil untuk gelembung: foto, atau cuplikan pertama video. */
    suspend fun thumbnail(accountId: String, item: MediaItem): File = kept(File(place(accountId, item), "thumb")) { out ->
        val bytes = line(accountId) { it.bytes("/fs/thumbnail/${MediaItem.encoded(item.path)}?size=$THUMB_PX") }
        if (bytes.isEmpty()) throw MediaGone()
        out.writeBytes(bytes)
    }

    /** Berkas utuh; [progress] 0..1 bila ukurannya diketahui. */
    suspend fun file(accountId: String, item: MediaItem, progress: (Float) -> Unit = {}): File =
        kept(File(place(accountId, item), "asli/" + MediaItem.safeName(item.name))) { out ->
            out.delete()
            line(accountId) { connection ->
                var at = out.length()
                while (true) {
                    val bytes = connection.bytes("/fs/raw/${MediaItem.encoded(item.path)}", at, part)
                    out.appendBytes(bytes)
                    at += bytes.size
                    if (item.size > 0) progress((at.toFloat() / item.size).coerceAtMost(1f))
                    // Lebih dari yang diminta = server mengirim semuanya sekaligus.
                    if (bytes.size != part) break
                }
            }
        }

    /** Satu unduhan per berkas; hasil setengah jadi tidak pernah dianggap selesai. */
    private suspend fun kept(target: File, fetch: suspend (File) -> Unit): File =
        gates.getOrPut(target.path) { Mutex() }.withLock {
            withContext(Dispatchers.IO) {
                if (target.isFile) return@withContext target.also { it.setLastModified(System.currentTimeMillis()) }
                target.parentFile!!.mkdirs()
                val temp = File(target.path + ".part")
                try {
                    fetch(temp)
                    if (!temp.exists()) temp.createNewFile()
                    if (!temp.renameTo(target)) throw IOException("penyimpanan HP penuh atau terkunci")
                } finally { temp.delete() }
                target
            }
        }

    private suspend fun <T : Any> line(accountId: String, block: suspend (MuseGateway.Connection) -> T): T = try {
        val shared = try { lines.borrow(accountId, block) } catch (e: IOException) { null }
        shared ?: gateway.connect(lines.cookie(accountId)).use { block(it) }
    } catch (e: CancellationException) {
        throw e
    } catch (e: RpcRejected) {
        throw if (e.status == 404) MediaGone() else e
    }

    fun forget(accountId: String) { folder(accountId).deleteRecursively() }

    /** Buang yang paling lama tidak dibuka sampai cache-nya kembali di bawah [limit]. */
    fun trim(limit: Long = CACHE_LIMIT) {
        val files = root.walkBottomUp().filter { it.isFile }.sortedBy { it.lastModified() }.toList()
        var total = files.sumOf { it.length() }
        for (file in files) {
            if (total <= limit) break
            total -= file.length()
            file.delete()
        }
    }

    private companion object {
        const val THUMB_PX = 512
        const val CACHE_LIMIT = 300L * 1024 * 1024
    }
}
