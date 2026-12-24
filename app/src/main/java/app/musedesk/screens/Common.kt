package app.musedesk.screens

import android.graphics.BitmapFactory
import android.util.Base64
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.musedesk.components.discOnCard
import app.musedesk.components.glyphAccent
import app.musedesk.data.Account
import app.musedesk.theme.foreground

private val avatarCache = LruCache<String, ImageBitmap>(32)
private const val AVATAR_PX = 256
private const val AVATAR_MAX_BYTES = 4 * 1024 * 1024

private fun fetchAvatar(url: String): ByteArray {
    val connection = java.net.URL(url).openConnection().apply {
        connectTimeout = 10_000
        readTimeout = 10_000
    }
    require(connection.contentLength <= AVATAR_MAX_BYTES)
    return connection.getInputStream().use { it.readBytes() }
}

/** Decode seperlunya: avatar tampil kecil, tidak perlu bitmap ukuran asli. */
private fun decodeAvatar(bytes: ByteArray): ImageBitmap? {
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    var sample = 1
    while (minOf(options.outWidth, options.outHeight) / (sample * 2) >= AVATAR_PX) sample *= 2
    options.inJustDecodeBounds = false
    options.inSampleSize = sample
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)?.asImageBitmap()
}

@Composable
fun AccountAvatar(account: Account, size: Int = 42, active: Boolean = false) {
    var bitmap by remember(account.avatarUrl) {
        mutableStateOf(avatarCache[account.avatarUrl])
    }
    LaunchedEffect(account.avatarUrl) {
        val source = account.avatarUrl
        if (source.isBlank() || bitmap != null) return@LaunchedEffect
        val loaded = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching {
                val bytes = if (source.startsWith("data:image")) {
                    Base64.decode(source.substringAfter("base64,"), Base64.DEFAULT)
                } else if (source.startsWith("http")) {
                    fetchAvatar(source)
                } else return@runCatching null
                decodeAvatar(bytes)
            }.getOrNull()
        }
        if (loaded != null) {
            avatarCache.put(source, loaded)
            bitmap = loaded
        }
    }
    val ring = if (active && bitmap == null) Modifier.border(1.5.dp, glyphAccent(), CircleShape) else Modifier
    Box(
        Modifier.size(size.dp).clip(CircleShape).background(discOnCard(), CircleShape).then(ring),
        contentAlignment = Alignment.Center
    ) {
        val image = bitmap
        if (image != null) {
            Image(
                image, null,
                Modifier.size(size.dp),
                contentScale = ContentScale.Crop
            )
        } else {
            Text(
                account.initial,
                color = if (active) glyphAccent() else Color.White,
                fontWeight = FontWeight.Bold,
                fontSize = (size * 0.42f).sp
            )
        }
    }
}

fun statusLabel(
    alive: Boolean, loading: Boolean, generating: Boolean,
    cooldownUntil: Long?, indonesian: Boolean
): String {
    val now = System.currentTimeMillis()
    return when {
        cooldownUntil != null && cooldownUntil > now -> {
            val minutes = ((cooldownUntil - now) / 60000).coerceAtLeast(1)
            if (indonesian) "Cooldown · $minutes mnt" else "Cooldown · ${minutes}m"
        }
        generating -> if (indonesian) "Lagi membalas…" else "Replying…"
        loading -> if (indonesian) "Memuat…" else "Loading…"
        alive -> if (indonesian) "Aktif" else "Active"
        else -> if (indonesian) "Tidur" else "Sleeping"
    }
}

fun compactCount(n: Int): String {
    if (n < 1000) return n.toString()
    var unit = 1000L
    for (suffix in listOf("K", "M", "B")) {
        val tenths = (n * 10L + unit / 2) / unit
        if (tenths < 10000) {
            val decimal = if (tenths % 10 == 0L) "" else ".${tenths % 10}"
            return "${tenths / 10}$decimal$suffix"
        }
        unit *= 1000
    }
    return n.toString()
}
