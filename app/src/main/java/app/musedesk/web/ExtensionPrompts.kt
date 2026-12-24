package app.musedesk.web

import app.musedesk.data.SharedExtension
import org.json.JSONArray

/**
 * Prompt audit/sync Skills & MCP, diporting dari muse-desk electron/extensions.ts.
 * Audit meminta Muse membalas satu blok JSON; sync mengirim prompt instalasi.
 */
object ExtensionPrompts {

    fun auditPrompt(indonesian: Boolean): String = if (indonesian) """
        Tolong inventarisir semua custom Skill dan MCP server / Connector yang terpasang di akun ini.

        Aturan:
        - Jangan tampilkan secret, token, API key, atau password apa pun.
        - Balas HANYA dengan satu blok kode ```json berisi array.
        - Setiap item Skill: {"kind":"skill","name":"...","description":"...","skillContent":"isi SKILL.md bila bisa diakses"}
        - Setiap item MCP: {"kind":"mcp","name":"...","description":"...","mcpUrl":"https://... untuk server remote, kosongkan untuk tool lokal","mcpTransport":"streamable-http|sse|stdio","mcpAuth":"oauth|api-key|none"}
        - Bila tidak ada, balas [] di dalam blok json.
    """.trimIndent() else """
        Please inventory all custom Skills and MCP servers / Connectors installed on this account.

        Rules:
        - Never output any secret, token, API key, or password.
        - Reply with ONLY one ```json code block containing an array.
        - Each Skill item: {"kind":"skill","name":"...","description":"...","skillContent":"SKILL.md content if accessible"}
        - Each MCP item: {"kind":"mcp","name":"...","description":"...","mcpUrl":"https://... for remote servers, omit for local tools","mcpTransport":"streamable-http|sse|stdio","mcpAuth":"oauth|api-key|none"}
        - If there are none, reply with [] inside the json block.
    """.trimIndent()

    fun parseAuditReply(replyText: String, accountId: String): List<SharedExtension> {
        val fenced = Regex("```(?:json)?\\s*(\\[[\\s\\S]*?\\])\\s*```").find(replyText)
            ?.groupValues?.get(1)
        val raw = fenced ?: run {
            val start = replyText.indexOf('[')
            val end = replyText.lastIndexOf(']')
            if (start in 0 until end) replyText.substring(start, end + 1) else return emptyList()
        }
        val array = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        val out = mutableListOf<SharedExtension>()
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            val kind = obj.optString("kind").lowercase()
            val name = obj.optString("name").trim()
            if ((kind != "skill" && kind != "mcp") || name.isBlank()) continue
            val mcpUrl = obj.optString("mcpUrl").trim()
            out += SharedExtension(
                kind = kind,
                name = name,
                description = obj.optString("description").trim(),
                mcpUrl = mcpUrl,
                mcpTransport = obj.optString("mcpTransport").ifBlank {
                    if (mcpUrl.isNotBlank()) "streamable-http" else "stdio"
                },
                mcpAuth = obj.optString("mcpAuth").ifBlank {
                    if (mcpUrl.isNotBlank()) "oauth" else "none"
                },
                skillContent = obj.optString("skillContent"),
                installedAccountIds = listOf(accountId)
            )
        }
        return out
    }

    fun syncPrompt(ext: SharedExtension, indonesian: Boolean): String {
        if (ext.kind == "mcp" && ext.mcpUrl.isNotBlank()) {
            return """
                Please create a Custom Connector (MCP server) on this account with:
                - Name: ${ext.name}
                - URL: ${ext.mcpUrl}
                - Transport: ${ext.mcpTransport}
                - Auth: ${ext.mcpAuth}
                ${ext.description}
                Tell me when it is installed, or what manual step (such as OAuth) I still need to do.
            """.trimIndent()
        }
        if (ext.kind == "mcp") {
            return if (indonesian) """
                Tolong pasang MCP server lokal ini di akun ini:
                - Nama: ${ext.name}
                - Transport: ${ext.mcpTransport}
                ${ext.description}
                Beri tahu saya bila sudah terpasang atau langkah manual yang masih perlu saya lakukan.
            """.trimIndent() else """
                Please install this local MCP server on this account:
                - Name: ${ext.name}
                - Transport: ${ext.mcpTransport}
                ${ext.description}
                Tell me when it is installed, or what manual step I still need to do.
            """.trimIndent()
        }
        val content = ext.skillContent.ifBlank { "# ${ext.name}\n\n${ext.description}" }
        return if (indonesian) """
            Tolong pasang skill ini dengan nama "${ext.name}". Isi SKILL.md-nya:

            ```markdown
            $content
            ```

            Beri tahu saya bila sudah terpasang.
        """.trimIndent() else """
            Please install this skill named "${ext.name}". Its SKILL.md content:

            ```markdown
            $content
            ```

            Tell me when it is installed.
        """.trimIndent()
    }

    fun batchSyncPrompt(extensions: List<SharedExtension>, indonesian: Boolean): String {
        val remoteMcp = extensions.filter { it.kind == "mcp" && it.mcpUrl.isNotBlank() }
        val localMcp = extensions.filter { it.kind == "mcp" && it.mcpUrl.isBlank() }
        val skills = extensions.filter { it.kind == "skill" }
        return buildString {
            appendLine(
                if (indonesian) "Tolong pasang item-item berikut di akun ini, lalu laporkan mana yang berhasil dan mana yang butuh langkah manual."
                else "Please install the following items on this account, then report which succeeded and which need a manual step."
            )
            if (remoteMcp.isNotEmpty()) {
                appendLine("\n## Remote MCP")
                remoteMcp.forEach {
                    appendLine("- ${it.name}: ${it.mcpUrl} (transport=${it.mcpTransport}, auth=${it.mcpAuth}) ${it.description}")
                }
            }
            if (localMcp.isNotEmpty()) {
                appendLine("\n## Local/Stdio MCP")
                localMcp.forEach { appendLine("- ${it.name}: ${it.description}") }
            }
            if (skills.isNotEmpty()) {
                appendLine("\n## Skills")
                skills.forEach {
                    appendLine("\n### ${it.name}")
                    appendLine("```markdown")
                    appendLine(it.skillContent.ifBlank { "# ${it.name}\n\n${it.description}" })
                    appendLine("```")
                }
            }
        }.trim()
    }
}
