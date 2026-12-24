package app.musedesk.chat

import app.musedesk.approver.MuseGateway
import app.musedesk.approver.NoiseTransport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.File
import java.io.InputStream
import java.util.Base64

/** Satu entri file sistem akun Muse (halaman Library > File sistem). */
data class FsEntry(
    val name: String,
    val path: String,
    val isDir: Boolean,
    val size: Long = -1,
    val modified: String = ""
)

/**
 * File sistem akun lewat kanal gateway yang sama dengan chat:
 * POST /fs/list untuk daftar, POST /fs/write (base64 per potong) untuk unggah,
 * GET /fs/raw untuk unduh. Bentuk jawaban list dibaca longgar karena server
 * bisa memakai nama field yang berbeda antar versi.
 */
internal class FsClient(
    private val gateway: MuseGateway,
    private val lines: AccountLines
) {
    private suspend fun <T : Any> line(accountId: String, block: suspend (MuseGateway.Connection) -> T): T {
        val shared = try { lines.borrow(accountId, block) } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e else null
        }
        return shared ?: gateway.connect(lines.cookie(accountId), wake = true).use { block(it) }
    }

    /** Jalur server bisa absolut (/home/.../x) atau relatif; samakan ke relatif dari home. */
    private fun normalize(path: String): String {
        var p = path.trim().removePrefix("~/").removePrefix("~")
        p = p.removePrefix("/home/hatch/").removePrefix("home/hatch/")
        return p.trim('/')
    }

    suspend fun list(accountId: String, path: String): List<FsEntry> = line(accountId) { conn ->
        val clean = normalize(path)
        // Coba bentuk jalur yang mungkin diterima server, berhenti di yang berisi.
        val candidates = listOf(clean, if (clean.isBlank()) "." else "./$clean",
            if (clean.isBlank()) "~" else "~/$clean").distinct()
        var last: List<FsEntry> = emptyList()
        var failure: Exception? = null
        for (candidate in candidates) {
            try {
                val reply = conn.call(
                    "POST", "/fs/list",
                    buildJsonObject { put("path", candidate) },
                    NoiseTransport.DAEMON
                )
                last = parseEntries(reply, clean)
                if (last.isNotEmpty() || clean.isBlank()) break
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                failure = e
            }
        }
        if (last.isEmpty() && failure != null && clean.isNotBlank()) throw failure
        last
    }

    /** Baca isi teks berkas untuk editor. */
    suspend fun readText(accountId: String, path: String): String = line(accountId) { conn ->
        val clean = normalize(path)
        val reply = try {
            conn.call("POST", "/fs/read",
                buildJsonObject { put("path", clean) }, NoiseTransport.DAEMON, FILE_MS)
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            val bytes = conn.bytes("/fs/raw/" + clean.split('/').joinToString("/") {
                java.net.URLEncoder.encode(it, "UTF-8").replace("+", "%20")
            }, 0, 2 * 1024 * 1024)
            return@line bytes.toString(Charsets.UTF_8)
        }
        when (reply) {
            is JsonPrimitive -> reply.contentOrNull.orEmpty()
            is JsonObject -> listOf("content", "text", "data", "body").firstNotNullOfOrNull {
                (reply[it] as? JsonPrimitive)?.contentOrNull
            } ?: reply.toString()
            else -> reply.toString()
        }
    }

    suspend fun delete(accountId: String, path: String, recursive: Boolean) {
        line(accountId) { conn ->
            conn.call("POST", "/fs/delete", buildJsonObject {
                put("path", normalize(path)); put("recursive", recursive)
            }, NoiseTransport.DAEMON, FILE_MS)
        }
    }

    suspend fun rename(accountId: String, from: String, to: String) {
        line(accountId) { conn ->
            conn.call("POST", "/fs/rename", buildJsonObject {
                put("path", normalize(from)); put("from", normalize(from))
                put("to", normalize(to)); put("new_path", normalize(to))
            }, NoiseTransport.DAEMON, FILE_MS)
        }
    }

    /** Simpan teks editor (timpa isi berkas). */
    suspend fun writeText(accountId: String, path: String, text: String) {
        val bytes = text.toByteArray(Charsets.UTF_8)
        upload(accountId, normalize(path), bytes.inputStream(), bytes.size.toLong())
    }

    /** Unggah [input] ke [path] di akun; [progress] 0..1. */
    suspend fun upload(
        accountId: String, path: String, input: InputStream, total: Long,
        progress: (Float) -> Unit = {}
    ) {
        line(accountId) { conn ->
            val encoder = Base64.getEncoder()
            val buffer = ByteArray(CHUNK)
            var done = 0L
            var first = true
            while (true) {
                var filled = 0
                while (filled < CHUNK) {
                    val read = withContext(Dispatchers.IO) {
                        input.read(buffer, filled, CHUNK - filled)
                    }
                    if (read < 0) break
                    filled += read
                }
                if (filled == 0 && !first) break
                conn.call(
                    "POST", "/fs/write",
                    buildJsonObject {
                        put("path", path)
                        put("data_base64", encoder.encodeToString(buffer.copyOf(filled)))
                        put("overwrite", first)
                        put("append", !first)
                        put("create_parent", true)
                    },
                    NoiseTransport.DAEMON, FILE_MS
                )
                first = false
                done += filled
                if (total > 0) progress((done.toFloat() / total).coerceAtMost(1f))
                if (filled < CHUNK) break
            }
        }
    }

    /** Unduh berkas utuh ke [target] di HP. */
    suspend fun download(accountId: String, entry: FsEntry, target: File) {
        line(accountId) { conn ->
            withContext(Dispatchers.IO) {
                target.parentFile?.mkdirs()
                target.outputStream().use { out ->
                    var at = 0L
                    while (true) {
                        val bytes = conn.bytes(
                            "/fs/raw/" + entry.path.split('/').joinToString("/") {
                                java.net.URLEncoder.encode(it, "UTF-8").replace("+", "%20")
                            }, at, PART
                        )
                        if (bytes.isEmpty()) break
                        out.write(bytes)
                        at += bytes.size
                        if (bytes.size != PART) break
                    }
                }
            }
        }
    }

    private fun parseEntries(reply: JsonElement, parent: String): List<FsEntry> {
        val array: JsonArray = when (reply) {
            is JsonArray -> reply
            is JsonObject -> listOf("entries", "items", "files", "children", "result")
                .firstNotNullOfOrNull { reply[it] as? JsonArray } ?: JsonArray(emptyList())
            else -> JsonArray(emptyList())
        }
        return array.filterIsInstance<JsonObject>().mapNotNull { node ->
            fun s(vararg keys: String): String = keys.firstNotNullOfOrNull {
                (node[it] as? JsonPrimitive)?.contentOrNull?.takeIf { v -> v.isNotBlank() }
            }.orEmpty()
            val name = s("name", "filename", "file_name").ifBlank {
                s("path").trimEnd('/').substringAfterLast('/')
            }
            if (name.isBlank() || name == "." || name == "..") return@mapNotNull null
            val type = s("type", "kind").lowercase()
            val isDir = type in setOf("dir", "directory", "folder") ||
                (node["is_dir"] as? JsonPrimitive)?.contentOrNull == "true" ||
                (node["is_directory"] as? JsonPrimitive)?.contentOrNull == "true" ||
                (node["directory"] as? JsonPrimitive)?.contentOrNull == "true"
            val rawPath = s("path")
            val path = when {
                rawPath.isBlank() -> if (parent.isBlank()) name else "$parent/$name"
                rawPath.contains('/') && parent.isNotBlank() &&
                    !rawPath.trim('/').startsWith(parent) &&
                    !rawPath.startsWith("/") && !rawPath.startsWith("~") ->
                    "$parent/${rawPath.trim('/')}"
                else -> rawPath
            }.removePrefix("~/").removePrefix("/home/hatch/").trim('/')
            val size = listOf("size", "bytes", "bytes_len", "length").firstNotNullOfOrNull {
                (node[it] as? JsonPrimitive)?.longOrNull
            } ?: -1
            FsEntry(name, path, isDir, size, s("modified", "modified_at", "updated_at", "mtime"))
        }.sortedWith(compareByDescending<FsEntry> { it.isDir }.thenBy { it.name.lowercase() })
    }

    private companion object {
        const val CHUNK = 512 * 1024
        const val PART = 1024 * 1024
        const val FILE_MS = 120_000L
    }
}
