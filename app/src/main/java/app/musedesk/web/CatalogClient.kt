package app.musedesk.web

import app.musedesk.data.CatalogItem
import app.musedesk.data.CatalogSnapshot
import app.musedesk.data.CatalogSources
import app.musedesk.data.DeskJson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Ambil katalog Skill/MCP publik dari sumber nyata:
 * - Skill: repo GitHub `anthropics/skills` (daftar folder + SKILL.md mentah).
 * - MCP: registry resmi `registry.modelcontextprotocol.io`.
 *
 * Tidak pernah menjalankan kode apa pun; hanya mengunduh teks. Hasilnya di-cache ke disk supaya
 * mode offline tetap menampilkan katalog terakhir beserta tanggal dan sumbernya.
 */
class CatalogClient(
    private val cacheDir: File,
    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).build()
) {
    /** [snapshot] bisa dari jaringan atau cache; [fromCache] membedakannya; [error] bila gagal online. */
    data class Load(val snapshot: CatalogSnapshot?, val fromCache: Boolean, val error: String? = null)

    suspend fun load(kind: String): Load = withContext(Dispatchers.IO) {
        val fresh = runCatching { if (kind == "mcp") fetchMcp() else fetchSkills() }
        fresh.getOrNull()?.let { snapshot ->
            writeCache(snapshot)
            return@withContext Load(snapshot, false)
        }
        val cached = readCache(kind)
        Load(cached, cached != null, error = fresh.exceptionOrNull()?.let { safeError(it) } ?: "gagal mengambil katalog")
    }

    /** Ambil isi SKILL.md untuk satu skill (dipakai saat install, tanpa tempel manual). */
    suspend fun skillContent(item: CatalogItem): String? = withContext(Dispatchers.IO) {
        if (item.kind != "skill" || item.path.isBlank()) return@withContext null
        get("${CatalogSources.SKILLS_RAW}/${item.path}/SKILL.md")?.takeIf { it.isNotBlank() }
    }

    // ---- Skills: GitHub contents API ----

    private fun fetchSkills(): CatalogSnapshot {
        val body = get(CatalogSources.SKILLS_API) ?: throw java.io.IOException("tidak ada jawaban")
        val array = DeskJson.json.parseToJsonElement(body) as? JsonArray ?: throw java.io.IOException("format tak dikenal")
        val items = array.filterIsInstance<JsonObject>()
            .filter { (it["type"] as? JsonPrimitive)?.contentOrNull == "dir" }
            .mapNotNull { node ->
                val name = (node["name"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
                if (name.startsWith(".")) return@mapNotNull null
                CatalogItem(
                    kind = "skill", id = "skill:$name", name = name,
                    description = "", path = name,
                    source = "${CatalogSources.SKILLS_HUMAN}/tree/main/skills/$name"
                )
            }
        return CatalogSnapshot("skill", items, System.currentTimeMillis(), CatalogSources.SKILLS_HUMAN)
    }

    // ---- MCP: official registry ----

    private fun fetchMcp(): CatalogSnapshot {
        val body = get("${CatalogSources.MCP_REGISTRY}?limit=100") ?: throw java.io.IOException("tidak ada jawaban")
        val root = DeskJson.json.parseToJsonElement(body) as? JsonObject ?: throw java.io.IOException("format tak dikenal")
        val servers = root["servers"] as? JsonArray ?: throw java.io.IOException("daftar server kosong")
        val items = servers.filterIsInstance<JsonObject>().mapNotNull { entry ->
            val server = entry["server"] as? JsonObject ?: return@mapNotNull null
            fun s(key: String) = (server[key] as? JsonPrimitive)?.contentOrNull.orEmpty()
            val name = s("name").ifBlank { return@mapNotNull null }
            val remote = (server["remotes"] as? JsonArray)?.filterIsInstance<JsonObject>()?.firstOrNull()
            CatalogItem(
                kind = "mcp", id = "mcp:$name",
                name = s("title").ifBlank { name },
                description = s("description"),
                source = s("websiteUrl").ifBlank { CatalogSources.MCP_HUMAN },
                mcpUrl = (remote?.get("url") as? JsonPrimitive)?.contentOrNull.orEmpty(),
                mcpTransport = (remote?.get("type") as? JsonPrimitive)?.contentOrNull.orEmpty()
            )
        }
        return CatalogSnapshot("mcp", items, System.currentTimeMillis(), CatalogSources.MCP_HUMAN)
    }

    // ---- HTTP + cache ----

    private fun get(url: String): String? {
        val request = Request.Builder().url(url)
            .header("User-Agent", "MuseDesk/1.0")
            .header("Accept", "application/json").build()
        http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw java.io.IOException("HTTP ${response.code}")
            return response.body?.string()
        }
    }

    private fun cacheFile(kind: String) = File(cacheDir, "catalog-$kind.json")

    private fun writeCache(snapshot: CatalogSnapshot) = runCatching {
        cacheFile(snapshot.kind).writeText(DeskJson.json.encodeToString(CatalogSnapshot.serializer(), snapshot))
    }

    private fun readCache(kind: String): CatalogSnapshot? = runCatching {
        val file = cacheFile(kind)
        if (!file.exists()) null
        else DeskJson.json.decodeFromString(CatalogSnapshot.serializer(), file.readText())
    }.getOrNull()

    private fun safeError(e: Throwable): String = when (e) {
        is java.net.UnknownHostException -> "tidak ada koneksi"
        is java.net.SocketTimeoutException -> "jaringan lambat"
        else -> e.message?.take(60) ?: "gangguan jaringan"
    }
}

/** Ambil "description:" dari frontmatter YAML SKILL.md untuk ditampilkan di detail. */
fun skillDescription(skillMd: String): String {
    val lines = skillMd.lineSequence().iterator()
    if (!lines.hasNext() || lines.next().trim() != "---") return ""
    val sb = StringBuilder()
    var capturing = false
    while (lines.hasNext()) {
        val line = lines.next()
        if (line.trim() == "---") break
        when {
            line.startsWith("description:") -> {
                capturing = true
                sb.append(line.substringAfter("description:").trim().trimStart('>', '|').trim())
            }
            capturing && (line.startsWith("  ") || line.startsWith("\t")) -> sb.append(' ').append(line.trim())
            capturing -> capturing = false
        }
    }
    return sb.toString().trim().take(600)
}
