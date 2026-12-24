package app.musedesk.screens

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.media.MediaPlayer
import android.net.Uri
import android.provider.OpenableColumns
import android.widget.MediaController
import android.widget.Toast
import android.widget.VideoView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.FileProvider
import app.musedesk.R
import app.musedesk.chat.Outgoing
import app.musedesk.components.Glyph
import app.musedesk.components.RoundAction
import app.musedesk.data.MediaItem
import app.musedesk.data.sizeText
import app.musedesk.theme.tr
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/** Sumber isi lampiran satu akun; melempar bila tidak bisa diambil. */
interface MediaPort {
    suspend fun thumbnail(item: MediaItem): File
    suspend fun file(item: MediaItem, progress: (Float) -> Unit): File
}

internal const val MAX_UPLOAD = 100L * 1024 * 1024

/**
 * Salin pilihan user ke cache: izin baca dari pemilih berkas bisa berakhir sebelum semua akun
 * selesai dikirimi. Mengembalikan null bila tidak terbaca atau melebihi [MAX_UPLOAD].
 */
internal fun copyOutgoing(context: Context, uri: Uri): Outgoing? = runCatching {
    val resolver = context.contentResolver
    var name = ""
    resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
        if (it.moveToFirst()) name = it.getString(0).orEmpty()
    }
    val mime = resolver.getType(uri).orEmpty()
    val extension = android.webkit.MimeTypeMap.getSingleton().getExtensionFromMimeType(mime)
    val safe = MediaItem.safeName(name.ifBlank { uri.lastPathSegment.orEmpty() })
        .let { if ('.' in it || extension == null) it else "$it.$extension" }
    val target = File(File(context.cacheDir, "outbox/" + UUID.randomUUID().toString().take(8)).apply { mkdirs() }, safe)
    val fits = resolver.openInputStream(uri)!!.use { input ->
        target.outputStream().use { output ->
            val buffer = ByteArray(64 * 1024)
            var total = 0L
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                total += n
                if (total > MAX_UPLOAD) break
                output.write(buffer, 0, n)
            }
            total <= MAX_UPLOAD
        }
    }
    if (!fits) { target.parentFile?.deleteRecursively(); return null }
    Outgoing(target, safe, mime.ifBlank {
        android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(safe.substringAfterLast('.', "").lowercase())
            ?: "application/octet-stream"
    })
}.getOrNull()

/** Tombol lampirkan: foto dan video lewat pemilih foto, selebihnya lewat pemilih berkas. Tanpa izin tambahan. */
@Composable
internal fun AttachButton(enabled: Boolean, add: (List<Outgoing>) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var open by remember { mutableStateOf(false) }
    fun take(uris: List<Uri>) {
        if (uris.isEmpty()) return
        scope.launch {
            val files = withContext(Dispatchers.IO) { uris.take(MAX_FILES).map { copyOutgoing(context, it) } }
            add(files.filterNotNull())
            if (files.any { it == null }) Toast.makeText(context, tr(
                "Some files could not be read or are larger than 100 MB.",
                "Ada berkas yang tidak terbaca atau lebih dari 100 MB."
            ), Toast.LENGTH_LONG).show()
        }
    }
    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(MAX_FILES), ::take)
    val documents = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments(), ::take)
    fun start(launch: () -> Unit) {
        open = false
        try { launch() } catch (_: ActivityNotFoundException) {
            Toast.makeText(context, tr("No file picker on this phone.", "HP ini tidak punya pemilih berkas."), Toast.LENGTH_LONG).show()
        }
    }
    Box(Modifier.heightIn(min = 48.dp), contentAlignment = Alignment.Center) {
        RoundAction(R.drawable.line_attach, tr("Attach", "Lampirkan"), enabled = enabled) { open = true }
        DropdownMenu(open, { open = false }) {
            DropdownMenuItem({ Text(tr("Photos & videos", "Foto & video")) }, {
                start { gallery.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)) }
            })
            DropdownMenuItem({ Text(tr("Documents & other files", "Dokumen & file lain")) }, {
                start { documents.launch(arrayOf("*/*")) }
            })
        }
    }
}

private const val MAX_FILES = 10

/** Lampiran yang akan ikut terkirim, di atas kolom tulis. */
@Composable
internal fun AttachStrip(files: List<Outgoing>, enabled: Boolean, remove: (Outgoing) -> Unit) {
    if (files.isEmpty()) return
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        files.forEach { file ->
            Surface(
                shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceVariant,
                contentColor = MaterialTheme.colorScheme.onSurface
            ) {
                Row(
                    Modifier.padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Column(Modifier.widthIn(max = 160.dp)) {
                        Text(file.name, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(sizeText(file.size), style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    RoundAction(R.drawable.line_close, tr("Remove ", "Buang ") + file.name, enabled, filled = false) { remove(file) }
                }
            }
        }
    }
}

private fun decode(file: File, target: Int): ImageBitmap? {
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.path, options)
    var sample = 1
    while (maxOf(options.outWidth, options.outHeight) / (sample * 2) >= target) sample *= 2
    return BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })?.asImageBitmap()
}

private fun mediaReason(e: Throwable): String = when (e) {
    is java.io.IOException -> e.message ?: tr("connection dropped", "sambungan putus")
    else -> app.musedesk.approver.MuseGateway.reason(e)
}

/** Isi satu lampiran di gelembung: foto dan video tampil, suara dan video bisa diputar, semuanya bisa dibuka dan disimpan. */
@Composable
internal fun MediaCard(item: MediaItem, port: MediaPort?) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val own = remember(item.local) { item.local.takeIf { it.isNotBlank() }?.let(::File)?.takeIf { it.isFile } }
    val reachable = own != null || port != null && item.path.isNotBlank()
    var preview by remember(item) { mutableStateOf<ImageBitmap?>(null) }
    var progress by remember(item) { mutableStateOf<Float?>(null) }
    var problem by remember(item) { mutableStateOf<String?>(null) }
    var playing by remember(item) { mutableStateOf<File?>(null) }

    LaunchedEffect(item, port) {
        if (item.kind != MediaItem.IMAGE && item.kind != MediaItem.VIDEO || !reachable) return@LaunchedEffect
        try {
            preview = withContext(Dispatchers.IO) {
                when {
                    own != null && item.kind == MediaItem.IMAGE -> decode(own, 1024)
                    own != null -> frame(own)
                    else -> decode(port!!.thumbnail(item), 1024)
                }
            }
        } catch (e: CancellationException) { throw e } catch (e: Exception) { problem = mediaReason(e) }
    }

    fun fetch(then: (File) -> Unit) {
        if (progress != null) return
        problem = null
        progress = 0f
        scope.launch {
            try { then(own ?: port!!.file(item) { progress = it }) }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { problem = mediaReason(e) }
            finally { progress = null }
        }
    }
    var saving by remember(item) { mutableStateOf<File?>(null) }
    val save = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(item.mime.ifBlank { "application/octet-stream" })
    ) { uri ->
        val source = saving
        saving = null
        if (uri != null && source != null) scope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching { context.contentResolver.openOutputStream(uri)!!.use { out -> source.inputStream().use { it.copyTo(out) } } }.isSuccess
            }
            Toast.makeText(context, if (ok) tr("Saved", "Tersimpan") else tr("Could not save", "Gagal menyimpan"), Toast.LENGTH_SHORT).show()
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        when (item.kind) {
            MediaItem.IMAGE, MediaItem.VIDEO -> {
                val shown = playing
                if (item.kind == MediaItem.VIDEO && shown != null) VideoBox(shown, preview) { problem = it; playing = null }
                else preview?.let { image ->
                    Box(
                        Modifier.fillMaxWidth().aspectRatio((image.width.toFloat() / image.height.coerceAtLeast(1)).coerceIn(0.6f, 2.2f))
                            .clip(MaterialTheme.shapes.medium).clickable(enabled = reachable) {
                                fetch { if (item.kind == MediaItem.VIDEO) playing = it else openFile(context, it, item) }
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Image(image, item.name.ifBlank { tr("Photo", "Foto") }, Modifier.matchParentSize(), contentScale = ContentScale.Crop)
                        if (item.kind == MediaItem.VIDEO) PlayDisc(tr("Play video", "Putar video"))
                    }
                } ?: FileLine(item, reachable) {
                    fetch { if (item.kind == MediaItem.VIDEO) playing = it else openFile(context, it, item) }
                }
            }
            MediaItem.AUDIO -> playing?.let { AudioLine(it, item) { why -> problem = why; playing = null } }
                ?: FileLine(item, reachable) { fetch { playing = it } }
            else -> FileLine(item, reachable) { fetch { openFile(context, it, item) } }
        }
        val status = when {
            progress != null -> tr("Downloading… ", "Mengunduh… ") + (progress!! * 100).toInt() + "%"
            problem != null -> tr("Failed: ", "Gagal: ") + problem
            !reachable -> tr("No longer on this phone or in Muse", "Sudah tidak ada di HP maupun di Muse")
            else -> null
        }
        if (status != null) Text(status, style = MaterialTheme.typography.bodySmall)
        if (reachable) Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            val colors = ButtonDefaults.textButtonColors(contentColor = LocalContentColor.current)
            TextButton({ fetch { openFile(context, it, item) } }, enabled = progress == null, colors = colors) { Text(tr("Open", "Buka")) }
            TextButton({
                fetch { file ->
                    saving = file
                    try { save.launch(MediaItem.safeName(item.name)) } catch (_: ActivityNotFoundException) {
                        saving = null
                        problem = tr("no place to save on this phone", "HP ini tidak punya pemilih tempat simpan")
                    }
                }
            }, enabled = progress == null, colors = colors) { Text(tr("Save", "Simpan")) }
        }
    }
}

private fun frame(file: File): ImageBitmap? {
    val reader = android.media.MediaMetadataRetriever()
    return try { reader.setDataSource(file.path); reader.getFrameAtTime(0)?.asImageBitmap() }
    catch (_: RuntimeException) { null } finally { runCatching { reader.release() } }
}

@Composable
private fun PlayDisc(label: String) = Box(
    Modifier.size(52.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.6f))
        .semantics { contentDescription = label }, contentAlignment = Alignment.Center
) { Glyph(R.drawable.line_play, 24, Color.White) }

@Composable
private fun FileLine(item: MediaItem, enabled: Boolean, onClick: () -> Unit) = Row(
    Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small).clickable(enabled = enabled, onClick = onClick).padding(vertical = 6.dp),
    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)
) {
    val playable = item.kind == MediaItem.AUDIO || item.kind == MediaItem.VIDEO
    Glyph(if (playable) R.drawable.line_play else R.drawable.line_file, 24, LocalContentColor.current)
    Column(Modifier.weight(1f)) {
        Text(item.name.ifBlank { tr("File", "Berkas") }, style = MaterialTheme.typography.titleSmall,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text(listOf(kindText(item.kind), sizeText(item.size)).filter { it.isNotBlank() }.joinToString(" · "),
            style = MaterialTheme.typography.bodySmall)
    }
}

internal fun kindText(kind: String) = when (kind) {
    MediaItem.IMAGE -> tr("Photo", "Foto")
    MediaItem.VIDEO -> "Video"
    MediaItem.AUDIO -> tr("Audio", "Suara")
    else -> tr("Document", "Dokumen")
}

@Composable
private fun VideoBox(file: File, poster: ImageBitmap?, fail: (String) -> Unit) {
    val ratio = poster?.let { (it.width.toFloat() / it.height.coerceAtLeast(1)).coerceIn(0.6f, 2.2f) } ?: (16f / 9f)
    AndroidView(
        factory = { context ->
            VideoView(context).apply {
                val controls = MediaController(context)
                controls.setAnchorView(this)
                setMediaController(controls)
                setOnErrorListener { _, _, _ ->
                    fail(tr("this phone cannot play the video; try Open", "HP ini tidak bisa memutar videonya; coba Buka")); true
                }
                setVideoPath(file.path)
                start()
            }
        },
        onRelease = { it.stopPlayback() },
        modifier = Modifier.fillMaxWidth().aspectRatio(ratio).clip(MaterialTheme.shapes.medium)
    )
}

@Composable
private fun AudioLine(file: File, item: MediaItem, fail: (String) -> Unit) {
    var running by remember(file) { mutableStateOf(false) }
    val player = remember(file) {
        runCatching {
            MediaPlayer().apply {
                setDataSource(file.path)
                setOnCompletionListener { running = false }
                prepare()
                start()
            }
        }.getOrNull()
    }
    LaunchedEffect(player) {
        if (player == null) fail(tr("this phone cannot play the audio; try Open", "HP ini tidak bisa memutar suaranya; coba Buka"))
        else running = true
    }
    DisposableEffect(player) { onDispose { player?.release() } }
    Row(
        Modifier.fillMaxWidth().padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        RoundAction(if (running) R.drawable.line_pause else R.drawable.line_play,
            if (running) tr("Pause", "Jeda") else tr("Play", "Putar")) {
            player?.let { if (running) it.pause() else it.start(); running = !running }
        }
        Text(item.name, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

/** Serahkan ke aplikasi lain di HP; izinnya hanya untuk satu berkas ini. */
internal fun openFile(context: Context, file: File, item: MediaItem) {
    val opened = runCatching {
        val uri = FileProvider.getUriForFile(context, context.packageName + ".files", file)
        context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, item.mime.ifBlank { "*/*" })
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
    }.isSuccess
    if (!opened) Toast.makeText(context, tr("No app on this phone can open this file. Use Save.",
        "Tidak ada aplikasi di HP ini yang bisa membuka berkasnya. Pakai Simpan."), Toast.LENGTH_LONG).show()
}
