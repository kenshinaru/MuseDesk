package app.musedesk.data

import kotlinx.serialization.Serializable

/**
 * Satu item katalog publik (Skill atau server MCP). Hanya metadata + sumber; tidak pernah ada
 * kode yang dieksekusi di HP. Isi SKILL.md diambil terpisah saat dibutuhkan (detail/install).
 */
@Serializable
data class CatalogItem(
    val kind: String,          // skill | mcp
    val id: String,            // kunci stabil: path skill atau nama server MCP
    val name: String,
    val description: String = "",
    /** URL yang bisa dibuka manusia untuk memeriksa sumbernya. */
    val source: String = "",
    /** Hanya untuk kind == mcp. */
    val mcpUrl: String = "",
    val mcpTransport: String = "",
    /** Hanya untuk kind == skill: path di repo untuk mengambil SKILL.md. */
    val path: String = ""
)

/** Hasil katalog yang disimpan untuk mode offline. */
@Serializable
data class CatalogSnapshot(
    val kind: String,
    val items: List<CatalogItem> = emptyList(),
    val fetchedAt: Long = 0,
    /** Dari mana katalog ini; ditampilkan di UI. */
    val source: String = ""
)

object CatalogSources {
    const val SKILLS_API = "https://api.github.com/repos/anthropics/skills/contents/skills"
    const val SKILLS_RAW = "https://raw.githubusercontent.com/anthropics/skills/main/skills"
    const val SKILLS_HUMAN = "https://github.com/anthropics/skills"
    const val MCP_REGISTRY = "https://registry.modelcontextprotocol.io/v0/servers"
    const val MCP_HUMAN = "https://registry.modelcontextprotocol.io"
}
