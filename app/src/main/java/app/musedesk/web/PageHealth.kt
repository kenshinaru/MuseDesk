package app.musedesk.web

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Hasil probe DOM (`DomScripts.pageHealth`) setelah halaman selesai dimuat. */
@Serializable
data class PageHealth(
    val readyState: String = "",
    val title: String = "",
    val textLength: Int = 0,
    val elements: Int = 0,
    /** Elemen berisi teks/kontrol yang benar-benar terlihat di dalam viewport. */
    val visibleContent: Int = 0,
    /** Gambar/canvas/iframe yang terlihat (mis. logo splash atau spinner). */
    val visibleMedia: Int = 0,
    val hasComposer: Boolean = false,
    val viewportWidth: Int = 0,
    val viewportHeight: Int = 0,
    val serviceWorker: Boolean = false
) {
    enum class Verdict { OK, BLANK, STUCK }

    val verdict: Verdict
        get() = when {
            viewportHeight <= 0 || viewportWidth <= 0 -> Verdict.BLANK
            hasComposer || visibleContent > 0 -> Verdict.OK
            visibleMedia > 0 -> Verdict.STUCK
            else -> Verdict.BLANK
        }

    /** Ringkasan teknis satu baris untuk kartu error. */
    fun summary(): String = "ready=${readyState.ifBlank { "?" }} · teks=$textLength · " +
        "elemen=$elements · tampil=$visibleContent/$visibleMedia · " +
        "composer=${if (hasComposer) "ya" else "tidak"} · " +
        "viewport=${viewportWidth}x$viewportHeight" + (if (serviceWorker) " · sw" else "")

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        /** [raw] adalah nilai evaluateJavascript: string JSON yang di-encode lagi. */
        fun parse(raw: String?): PageHealth? {
            if (raw.isNullOrBlank() || raw == "null") return null
            return runCatching {
                json.decodeFromString(serializer(), json.decodeFromString<String>(raw))
            }.getOrNull()
        }
    }
}

/** Error console iklan/analitik/CSP tidak ada hubungannya dengan halaman kosong. */
object ConsoleNoise {
    private val NOISE = Regex(
        "pagead|doubleclick|googlesyndication|googleadservices|google-analytics|" +
            "googletagmanager|analytics\\.google|/ads/|adservice|connect\\.facebook\\.net|" +
            "facebook\\.com/tr|Permissions-Policy|third-party cookie|ResizeObserver loop",
        RegexOption.IGNORE_CASE
    )
    const val KEEP = 5

    fun isNoise(message: String): Boolean = message.isBlank() || NOISE.containsMatchIn(message)

    fun append(errors: List<String>, message: String): List<String> {
        val line = message.trim().take(300)
        return if (isNoise(message) || line in errors) errors else (errors + line).takeLast(KEEP)
    }
}

/** User-agent diturunkan dari WebView yang terpasang agar versi Chrome tidak basi. */
object UserAgents {
    private val CHROME = Regex("Chrome/(\\d+)")
    private const val FALLBACK_MAJOR = "131"

    fun desktop(defaultUa: String): String {
        val major = CHROME.find(defaultUa)?.groupValues?.get(1) ?: FALLBACK_MAJOR
        return "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/$major.0.0.0 Safari/537.36"
    }

    fun mobile(defaultUa: String): String =
        defaultUa.replace("; wv", "").replace(Regex("Version/4\\.0\\s*"), "")
}
