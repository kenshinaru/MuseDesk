package app.musedesk.data

import kotlinx.serialization.Serializable
import java.net.URLDecoder
import java.net.URLEncoder

/** Satu lampiran di gelembung chat: foto, video, suara, atau berkas lain. */
@Serializable
data class MediaItem(
    val kind: String = FILE,
    val name: String = "",
    val mime: String = "",
    /** Letaknya di penyimpanan akun Muse pemiliknya, mis. "workspace/user/files/a.pdf". */
    val path: String = "",
    val size: Long = 0,
    /** Salinan di HP, untuk kiriman sendiri. */
    val local: String = ""
) {
    companion object {
        const val IMAGE = "image"
        const val VIDEO = "video"
        const val AUDIO = "audio"
        const val FILE = "file"

        fun kindOf(mime: String): String = when (mime.substringBefore('/').lowercase()) {
            "image" -> if (mime.contains("svg")) FILE else IMAGE
            "video" -> VIDEO
            "audio" -> AUDIO
            else -> FILE
        }

        /**
         * Alamat berkas di penyimpanan akun, atau kosong bila bentuknya tidak dikenal. Jawaban server
         * tidak boleh mengarahkan aplikasi membaca di luar workspace akun itu.
         */
        fun cleanPath(raw: String): String {
            val path = raw.trim().removePrefix("sandbox://").trimStart('/')
            val parts = path.split('/')
            return if (parts.size > 1 && parts[0] == "workspace" && parts.none { it.isBlank() || it == "." || it == ".." }) path else ""
        }

        /** Bagian alamat sesudah /fs/raw/ atau /fs/thumbnail/. */
        fun encoded(path: String): String =
            path.split('/').joinToString("/") { URLEncoder.encode(it, "UTF-8").replace("+", "%20") }

        /** Nama berkas yang aman dipakai di HP maupun di server. */
        fun safeName(raw: String, fallback: String = "file"): String {
            val name = raw.substringAfterLast('/').substringAfterLast('\\')
                .replace(Regex("[\\p{Cntrl}:*?\"<>|#%&{}$!'@+`=\\[\\]]"), "_").trim().trimStart('.')
            val extension = name.substringAfterLast('.', "").take(10)
            val stem = if (extension.isEmpty()) name else name.substringBeforeLast('.')
            return (stem.take(80).ifBlank { fallback } + if (extension.isEmpty()) "" else ".$extension")
        }

        fun nameIn(path: String): String = path.substringAfterLast('/').let { last ->
            runCatching { URLDecoder.decode(last.replace("+", "%2B"), "UTF-8") }.getOrDefault(last)
        }
    }
}

fun sizeText(bytes: Long): String = when {
    bytes <= 0 -> ""
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> "${(bytes + 512) / 1024} KB"
    else -> String.format(java.util.Locale.US, "%.1f MB", bytes / 1048576.0)
}
