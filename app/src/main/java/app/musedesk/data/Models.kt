package app.musedesk.data

import kotlinx.serialization.Serializable
import java.util.Locale
import java.util.UUID

fun newId(): String = UUID.randomUUID().toString()

@Serializable
data class ScheduledTask(
    val title: String = "",
    val timeText: String = "",
    val frequency: String = ""
)

@Serializable
data class Account(
    val id: String = newId(),
    val name: String = "",
    val url: String = "https://muse.ai",
    val group: String = "",
    val note: String = "",
    val pinned: Boolean = false,
    val avatarText: String = "",
    val avatarUrl: String = "",
    val customName: Boolean = false,
    val customAvatar: Boolean = false,
    /** Nama yang diketik user saat mendaftarkan akun; dipakai selama nama dari profil Muse belum ada. */
    val registeredName: String = "",
    /** Tanda avatar server yang sedang dipakai; gambarnya hanya diunduh lagi bila berubah. */
    val avatarMark: String = "",
    /** 0 = tersimpan sebelum nama dibaca dari profil server. */
    val nameRules: Int = 0,
    val userAgentMode: String = "auto", // auto | desktop | mobile | custom
    val customUserAgent: String = "",
    val zoom: Int = 100,
    val muted: Boolean = false,
    /** Setujui otomatis kartu izin jaringan Muse selama akun ini login dan hidup. */
    val autoApprove: Boolean = false,
    /** Proxy akun ini: host:port atau user:pass@host:port; kosong = langsung. */
    val proxy: String = "",
    val cooldownUntil: Long? = null,
    val cooldownLabel: String = "",
    val scheduledTasks: List<ScheduledTask> = emptyList(),
    val createdAt: Long = System.currentTimeMillis()
) {
    val host: String get() = url.removePrefix("https://").removePrefix("http://").substringBefore('/')
    /** Akun muse.ai resmi, satu-satunya yang punya API sesi/token dan gateway. */
    val isMuseAi: Boolean get() = host == "muse.ai" || host.endsWith(".muse.ai")
    val isMuse: Boolean get() = host.contains("muse.ai") || host.contains("museai")
    val initial: String get() = avatarText.ifBlank { name.trim().take(1).uppercase().ifBlank { "M" } }
}

@Serializable
data class ContextCard(
    val id: String = newId(),
    val title: String = "",
    val category: String = "custom", // profile | project | style | custom
    val content: String = "",
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)

@Serializable
data class SharedExtension(
    val id: String = newId(),
    val kind: String = "skill", // skill | mcp
    val name: String = "",
    val description: String = "",
    val mcpUrl: String = "",
    val mcpTransport: String = "streamable-http",
    val mcpAuth: String = "none",
    val skillContent: String = "",
    val installedAccountIds: List<String> = emptyList(),
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)

/** Satu pesan di group chat. [senderId] = "user" atau id akun Muse. */
@Serializable
data class GroupMessage(
    val id: String = newId(),
    val senderId: String = "user",
    val senderName: String = "",
    val text: String = "",
    val at: Long = System.currentTimeMillis(),
    val failed: Boolean = false,
    val files: List<MediaItem> = emptyList()
) {
    val fromUser: Boolean get() = senderId == "user"
}

/**
 * Side chat khusus grup di satu akun Muse. [session] = UUID obrolannya di server, [seen] = pesan
 * user terakhir yang sudah sampai ke sana; kosong = side chat-nya belum pernah dipakai.
 */
@Serializable
data class GroupSeat(val session: String = newId(), val seen: String = "")

/** Grup ala WhatsApp: user + beberapa akun Muse saling bicara dalam satu ruang. */
@Serializable
data class ChatGroup(
    val id: String = newId(),
    val name: String = "",
    val memberIds: List<String> = emptyList(),
    val messages: List<GroupMessage> = emptyList(),
    val createdAt: Long = System.currentTimeMillis(),
    /** Per id akun, supaya pesan grup tidak pernah masuk ke obrolan utama siapa pun. */
    val seats: Map<String, GroupSeat> = emptyMap()
) {
    /** Batasi riwayat tersimpan supaya state tidak membengkak tanpa henti. */
    fun withMessage(message: GroupMessage, cap: Int = 300): ChatGroup =
        copy(messages = (messages + message).takeLast(cap))
}

@Serializable
data class Appearance(
    val themeMode: String = "system", // system | light | dark | amoled | light_blur | dark_blur
    val accent: String = "LIME",
    val cardShape: String = "soft", // square | soft | round
    val textScale: Int = 100,
    val systemFont: Boolean = false,
    /** Pilihan user: id | en; "system" mengikuti bahasa HP. */
    val language: String = "system"
) {
    val indonesian: Boolean get() = when (language) {
        "id" -> true
        "en" -> false
        else -> phoneIsIndonesian()
    }
}

/** Java lama memakai kode "in" untuk bahasa Indonesia. */
fun phoneIsIndonesian(): Boolean = Locale.getDefault().language in setOf("in", "id")

@Serializable
data class DeskSettings(
    val appearance: Appearance = Appearance(),
    val maxActiveAccounts: Int = 3,
    val preloadAccounts: Boolean = true,
    val autoHibernateMinutes: Int = 30,
    val notifyOnReplyComplete: Boolean = true,
    val dynamicAccent: Boolean = false,
    val approverNoticeSeen: Boolean = false,
    /** Tab Chat memakai layar native; halaman web hanya untuk login dan cadangan. */
    val nativeChat: Boolean = true,
    val pinHash: String = "",
    val autoLockMinutes: Int = 0,
    val defaultUrl: String = "https://muse.ai"
)

@Serializable
data class DeskState(
    val accounts: List<Account> = emptyList(),
    val cards: List<ContextCard> = emptyList(),
    val groups: List<ChatGroup> = emptyList(),
    val extensions: List<SharedExtension> = emptyList(),
    val settings: DeskSettings = DeskSettings(),
    val activeAccountId: String? = null,
    val splitSecondaryId: String? = null,
    /** Token server & statistik per id akun; terpisah dari Account agar edit/sync tidak menimpanya. */
    val usage: Map<String, AccountUsage> = emptyMap()
)

data class UrlPreset(val label: String, val url: String, val category: String)

val URL_PRESETS = listOf(
    UrlPreset("Muse AI", "https://muse.ai", "Muse"),
    UrlPreset("MuseAI CN", "https://www.museai.cc", "Muse")
)

fun presetLabel(url: String): String =
    URL_PRESETS.firstOrNull { it.url.trimEnd('/') == url.trimEnd('/') }?.label
        ?: url.removePrefix("https://").removePrefix("http://").substringBefore('/')
