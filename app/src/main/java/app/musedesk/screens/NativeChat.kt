package app.musedesk.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import app.musedesk.R
import app.musedesk.chat.ChatNotice
import app.musedesk.chat.ChatState
import app.musedesk.chat.ChatThread
import app.musedesk.chat.Outgoing
import app.musedesk.components.AppButton
import app.musedesk.components.ButtonKind
import app.musedesk.components.EmptyPanel
import app.musedesk.components.Glyph
import app.musedesk.components.RoundAction
import app.musedesk.components.agoText
import app.musedesk.components.discOnPage
import app.musedesk.components.glyphAccent
import app.musedesk.components.tickingNow
import app.musedesk.theme.Dimens
import app.musedesk.theme.Heading
import app.musedesk.theme.surfaceBorder
import app.musedesk.theme.surfaceColor
import app.musedesk.theme.tr
import app.musedesk.web.ChatMessage
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Aksi layar chat; dipisah dari ViewModel supaya layarnya bisa dirender sendiri di test. */
class ChatActions(
    val send: (String, List<Outgoing>, (Boolean) -> Unit) -> Unit = { _, _, _ -> },
    val openWeb: () -> Unit = {},
    val openThread: (String) -> Unit = {},
    val newThread: () -> Unit = {},
    val dismissNotice: () -> Unit = {},
    /** Isi lampiran akun ini; null = hanya bisa dilihat di halaman Muse. */
    val media: MediaPort? = null
)

/** Nama obrolan yang sedang dibuka di halaman. */
internal fun chatTitle(chat: ChatState): String =
    if (chat.onMain) tr("Main chat", "Obrolan utama")
    else if (chat.draft != null) tr("New side chat", "Obrolan sampingan baru")
    else chat.threads.firstOrNull { it.path == chat.page.path }?.title ?: tr("Side chat", "Obrolan sampingan")

/** Ruang chat native: gelembung pesan dan kolom tulis, menutupi halaman web di belakangnya. */
@Composable
fun NativeChat(accountId: String, chat: ChatState, pageLoading: Boolean, asleep: Boolean, actions: ChatActions) {
    var draft by rememberSaveable(accountId) { mutableStateOf("") }
    var files by remember(accountId) { mutableStateOf(emptyList<Outgoing>()) }
    val lines = remember(
        chat.page.messages, chat.server.messages, chat.page.path, chat.pending, chat.pendingFiles, chat.before, chat.stream, chat.draft, chat.live
    ) { chat.timeline }
    val list = rememberLazyListState()
    // Selama user tidak sedang membaca ke atas, layar selalu menempel ke pesan terbaru.
    var follow by remember(accountId, chat.page.path) { mutableStateOf(true) }
    val scope = rememberCoroutineScope()
    // Kolom chat biasanya siap beberapa detik setelah halaman dimuat; lewat itu beri jalan keluar.
    var stuck by remember(accountId) { mutableStateOf(false) }
    LaunchedEffect(accountId, chat.canSend, pageLoading, asleep) {
        stuck = false
        if (!chat.canSend && !pageLoading && !asleep) { delay(12_000); stuck = true }
    }
    LaunchedEffect(list, accountId, chat.page.path) {
        // Hanya geseran jari yang mengubahnya; pesan baru yang mendorong isi layar tidak.
        list.interactionSource.interactions.collect { if (it is DragInteraction.Start) follow = false }
    }
    LaunchedEffect(list, accountId, chat.page.path) {
        snapshotFlow { !list.isScrollInProgress && list.firstVisibleItemIndex == 0 && list.firstVisibleItemScrollOffset < 80 }
            .collect { if (it) follow = true }
    }
    LaunchedEffect(chat.sending) { if (chat.sending) follow = true }
    LaunchedEffect(lines, chat.busy, follow) { if (follow) list.scrollToItem(0) }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize()) {
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                val side = maxOf(12.dp, (maxWidth - Dimens.contentMax) / 2)
                val bubble = minOf(maxWidth, Dimens.contentMax) * 0.84f
                if (lines.isEmpty()) Box(
                    Modifier.fillMaxSize().padding(Dimens.screen), Alignment.Center
                ) {
                    when {
                        chat.canSend -> EmptyPanel(
                            tr("Nothing here yet", "Belum ada pesan"),
                            tr("Write the first message below.", "Tulis pesan pertamamu di bawah.")
                        )
                        !asleep && !stuck -> EmptyPanel(
                            tr("Opening chat…", "Membuka chat…"),
                            tr("Reading the conversation of this account.", "Lagi membaca percakapan akun ini.")
                        )
                    }
                } else LazyColumn(
                    Modifier.fillMaxSize(), state = list, reverseLayout = true,
                    contentPadding = PaddingValues(horizontal = side, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.Bottom)
                ) {
                    // Begitu kata pertama mengalir, isinya sendiri yang jadi tanda.
                    if (chat.busy && chat.stream == null) item(key = "typing") {
                        Bubble(ChatMessage("assistant", tr("Muse is writing…", "Muse lagi menulis…")), bubble, faded = true) {}
                    }
                    items(lines.size, key = { lines.size - 1 - it }) { back ->
                        val line = lines[lines.size - 1 - back]
                        Bubble(line.message, bubble, line.local && chat.sending, actions.media,
                            if (line.local) chat.uploading else null, actions.openWeb)
                    }
                    // Urutan daftarnya terbalik, jadi butir terakhir tampil paling atas.
                    if (chat.olderOnServer(lines)) item(key = "older") {
                        TextButton(actions.openWeb, Modifier.fillMaxWidth()) {
                            Text(tr("Older messages are on the Muse page", "Pesan yang lebih lama ada di halaman Muse"))
                        }
                    }
                }
                if (!follow && lines.isNotEmpty()) Box(Modifier.align(Alignment.BottomEnd).padding(12.dp)) {
                    RoundAction(R.drawable.line_down, tr("Newest message", "Pesan terbaru")) {
                        follow = true
                        scope.launch { list.scrollToItem(0) }
                    }
                }
            }
            if (chat.serverLoading && lines.isEmpty()) LinearProgressIndicator(
                Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.tertiary
            )
            when {
                chat.notice != null -> NoticeRow(noticeText(chat.notice), tr("Muse page", "Halaman Muse"), {
                    actions.dismissNotice(); actions.openWeb()
                }, actions.dismissNotice)
                stuck -> NoticeRow(
                    tr("The Muse page has no message box yet. It may be asking you to sign in or confirm something.",
                        "Halaman Muse belum menampilkan kolom chat. Mungkin minta login atau konfirmasi."),
                    tr("Muse page", "Halaman Muse"), actions.openWeb
                )
            }
            Composer(
                draft, files,
                if (chat.canSend) tr("Write a message", "Tulis pesan") else tr("Preparing the account…", "Menyiapkan akun…"),
                chat.canSend && !chat.sending, { draft = it }, { files = it }
            ) {
                val text = draft.trim()
                val sent = files
                actions.send(text, sent) { ok ->
                    if (ok && draft.trim() == text) draft = ""
                    if (ok) files = files - sent.toSet()
                }
            }
        }
    }
}

private fun noticeText(notice: ChatNotice) = when (notice) {
    ChatNotice.SEND_FAILED -> tr("Not sent: neither the server nor the Muse page is ready.",
        "Belum terkirim: jalur server dan halaman Muse sama-sama belum siap.")
    ChatNotice.UNSURE -> tr("The connection dropped while sending. It may have been delivered; check before resending.",
        "Sambungan putus pas mengirim. Mungkin sudah sampai; cek dulu sebelum kirim ulang.")
    ChatNotice.MEDIA_FAILED -> tr("Not sent: attachments need the server route, which is not through yet. Try again, or attach it on the Muse page.",
        "Belum terkirim: lampiran cuma bisa lewat jalur server, dan sekarang belum tembus. Coba lagi, atau lampirkan di halaman Muse.")
    ChatNotice.NOT_SENT -> tr("The text may still be in the Muse page's message box, unsent. Check there before resending.",
        "Teksnya mungkin masih di kolom chat halaman Muse, belum terkirim. Cek di sana sebelum kirim ulang.")
    ChatNotice.MOVED -> tr("Not sent: the page just switched to another chat. Check, then send again.",
        "Belum terkirim: halamannya barusan pindah obrolan. Cek dulu, lalu kirim lagi.")
}

@Composable
private fun NoticeRow(text: String, action: String, onAction: () -> Unit, dismiss: (() -> Unit)? = null) = Surface(
    Modifier.fillMaxWidth().padding(horizontal = 12.dp),
    shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceVariant,
    contentColor = MaterialTheme.colorScheme.onSurface
) {
    Column(Modifier.padding(start = 14.dp, end = 6.dp, top = 10.dp)) {
        Text(text, Modifier.padding(end = 8.dp), style = MaterialTheme.typography.bodySmall)
        Row(Modifier.align(Alignment.End)) {
            if (dismiss != null) TextButton(dismiss) { Text(tr("Close", "Tutup")) }
            TextButton(onAction) { Text(action) }
        }
    }
}

@Composable
private fun Bubble(
    message: ChatMessage, maxWidth: androidx.compose.ui.unit.Dp, faded: Boolean = false,
    media: MediaPort? = null, uploading: Int? = null, openWeb: () -> Unit
) {
    val palette = MaterialTheme.colorScheme
    val mine = message.role == "user"
    Box(Modifier.fillMaxWidth(), if (mine) Alignment.CenterEnd else Alignment.CenterStart) {
        Surface(
            Modifier.widthIn(max = maxWidth),
            shape = MaterialTheme.shapes.large,
            color = if (mine) palette.tertiary else surfaceColor(),
            contentColor = (if (mine) palette.onTertiary else palette.onSurface).copy(alpha = if (faded) 0.6f else 1f),
            border = if (mine) null else surfaceBorder()
        ) {
            Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), Arrangement.spacedBy(6.dp)) {
                if (message.text.isNotBlank()) SelectionContainer {
                    Text(remember(message.text) { richText(message.text) }, style = MaterialTheme.typography.bodyLarge)
                }
                message.files.forEach { MediaCard(it, media) }
                if (uploading != null) Text(tr("Uploading… $uploading%", "Mengunggah… $uploading%"),
                    style = MaterialTheme.typography.labelMedium)
                if (message.media > message.files.size) Text(
                    tr("${message.media} media · open on the Muse page", "${message.media} media · buka di halaman Muse"),
                    Modifier.clickable(onClick = openWeb).padding(vertical = 4.dp),
                    style = MaterialTheme.typography.labelMedium
                )
            }
        }
    }
}

private val MARKUP = Regex("""\*\*(\S(?:[^\n]*?\S)?)\*\*|`([^`\n]+)`""")
private val HEADING = Regex("""(?m)^#{1,6} +""")

/** Markdown ringan: tebal, kode, dan judul. Selebihnya ditampilkan apa adanya. */
internal fun richText(raw: String): AnnotatedString = buildAnnotatedString {
    val text = raw.replace(HEADING, "")
    var at = 0
    for (match in MARKUP.findAll(text)) {
        append(text, at, match.range.first)
        val bold = match.groups[1]
        withStyle(
            if (bold != null) SpanStyle(fontWeight = FontWeight.Bold) else SpanStyle(fontFamily = FontFamily.Monospace)
        ) { append((bold ?: match.groups[2]!!).value) }
        at = match.range.last + 1
    }
    append(text, at, text.length)
}

/** Kolom tulis untuk chat akun dan ruang grup: lampirkan, tulis, kirim. */
@Composable
internal fun Composer(
    draft: String, files: List<Outgoing>, hint: String, ready: Boolean, set: (String) -> Unit,
    setFiles: (List<Outgoing>) -> Unit, writable: Boolean = true, send: () -> Unit
) {
    val palette = MaterialTheme.colorScheme
    val style = MaterialTheme.typography.bodyLarge
    val enabled = ready && (draft.isNotBlank() || files.isNotEmpty())
    AttachStrip(files, ready) { gone -> setFiles(files - gone) }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        AttachButton(ready) { setFiles((files + it).take(10)) }
        Surface(
            Modifier.weight(1f), shape = MaterialTheme.shapes.large, color = surfaceColor(),
            contentColor = palette.onSurface,
            border = surfaceBorder() ?: androidx.compose.foundation.BorderStroke(1.dp, palette.outlineVariant)
        ) {
            BasicTextField(
                draft, set,
                Modifier.heightIn(min = Dimens.touch).padding(horizontal = 16.dp, vertical = 13.dp)
                    .semantics { contentDescription = tr("Message", "Pesan") },
                enabled = writable,
                textStyle = style.copy(color = palette.onSurface),
                cursorBrush = SolidColor(palette.onSurface), maxLines = 6,
                decorationBox = { field ->
                    if (draft.isEmpty()) Text(
                        hint, style = style, color = palette.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                    field()
                }
            )
        }
        Surface(
            onClick = send, enabled = enabled, shape = CircleShape,
            modifier = Modifier.semantics { contentDescription = tr("Send", "Kirim") },
            color = discOnPage(),
            contentColor = if (enabled) glyphAccent() else Color.White.copy(alpha = 0.35f)
        ) {
            Box(Modifier.size(Dimens.touch), contentAlignment = Alignment.Center) { Glyph(R.drawable.line_send, 20) }
        }
    }
}

/** Daftar obrolan akun, dari tautan yang ada di halaman Muse. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ThreadSheet(chat: ChatState, actions: ChatActions, close: () -> Unit) {
    ModalBottomSheet(
        onDismissRequest = close, containerColor = MaterialTheme.colorScheme.background,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ) { ThreadList(chat, actions, close) }
}

@Composable
internal fun ThreadList(chat: ChatState, actions: ChatActions, close: () -> Unit) {
    val threads = listOf(ChatThread(ChatState.MAIN, tr("Main chat", "Obrolan utama"))) + chat.threads
    // Di layar lebar isinya dijaga di tengah dan tidak melebar penuh; sisi kiri-kanan simetris.
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val side = maxOf(Dimens.screen, (maxWidth - Dimens.contentMax) / 2)
        LazyColumn(
            Modifier.fillMaxWidth().navigationBarsPadding(),
            contentPadding = PaddingValues(start = side, end = side, bottom = Dimens.screen),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(Dimens.gap)
        ) {
            item {
                Text(
                    tr("Chats", "Daftar obrolan"), Modifier.fillMaxWidth(),
                    style = MaterialTheme.typography.titleMedium,
                    textAlign = TextAlign.Center
                )
            }
            item {
                AppButton(
                    tr("New side chat", "Obrolan sampingan baru"), Modifier.fillMaxWidth(),
                    ButtonKind.TONAL, enabled = chat.canSend
                ) { actions.newThread(); close() }
            }
            items(threads, key = { it.path }) { thread ->
                ThreadRow(thread.title, selected = chat.draft == null && thread.path == chat.page.path.ifBlank { ChatState.MAIN }) {
                    actions.openThread(thread.path); close()
                }
            }
        }
    }
}

@Composable
private fun ThreadRow(title: String, selected: Boolean, onClick: () -> Unit) {
    val palette = MaterialTheme.colorScheme
    Surface(
        onClick = onClick, shape = MaterialTheme.shapes.medium,
        color = if (selected) palette.tertiary else palette.surfaceVariant,
        contentColor = if (selected) palette.onTertiary else palette.onSurface
    ) {
        Box(
            Modifier.fillMaxWidth().heightIn(min = Dimens.touch).padding(horizontal = 14.dp, vertical = 10.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(title, style = MaterialTheme.typography.titleSmall,
                textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** Jalur mana yang benar-benar jalan di akun ini. Tanpa isi pesan, cookie, atau token. */
@Composable
internal fun ChatRouteDialog(chat: ChatState, retry: () -> Unit, close: () -> Unit) = AlertDialog(
    onDismissRequest = close,
    title = { Text(tr("Chat routes", "Info jalur chat")) },
    text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val server = chat.server
            val ok = server.routes.any { it.ok }
            val lines = server.routes.map { (if (it.ok) "OK  " else tr("FAILED  ", "GAGAL  ")) + it.route + ": " + it.detail }
            Text(
                listOf(
                    tr("Read, from server without WebView:", "Baca, dari server tanpa WebView:"),
                    lines.joinToString("\n").ifBlank { if (chat.serverLoading) "" else tr("not tried yet", "belum dicoba") },
                    when {
                        chat.serverLoading -> tr("trying to connect…", "lagi mencoba menyambung…")
                        !ok && chat.serverRetryIn > 0 -> tr("retries by itself in ${chat.serverRetryIn}s",
                            "dicoba lagi sendiri dalam ${chat.serverRetryIn} dtk")
                        else -> ""
                    },
                    // Riwayat lama yang masih tampil harus mengaku kapan dibacanya.
                    if (server.at > 0) tr("Last read: ", "Terakhir terbaca: ") + agoText(server.at, tickingNow()) else "",
                    "MuseDesk " + app.musedesk.BuildConfig.VERSION_NAME
                ).filter { it.isNotBlank() }.joinToString("\n"),
                style = MaterialTheme.typography.bodySmall
            )
            Text(
                listOf(
                    tr("Send and live replies, straight to the server:", "Kirim dan balasan langsung, lewat server:"),
                    if (chat.direct) tr("OK  ready", "OK  siap") else tr("not ready", "belum siap"),
                    tr("Backup, through the Muse page:", "Cadangan, lewat halaman Muse:"),
                    if (chat.live) tr("OK  ready", "OK  siap") else tr("not ready", "belum siap"),
                    tr("Photos, videos, and files:", "Foto, video, dan berkas:"),
                    if (chat.direct) tr("OK  through the server; there is no backup through the Muse page",
                        "OK  lewat server; tidak ada cadangan lewat halaman Muse")
                    else tr("not ready, only the server route can carry them", "belum siap, cuma jalur server yang bisa membawanya"),
                    chat.lastSend?.let {
                        tr("Last message: ", "Pesan terakhir: ") +
                            (if (it.ok) "OK  " else tr("FAILED  ", "GAGAL  ")) + it.route + ": " + it.detail
                    }
                ).filterNotNull().joinToString("\n"),
                style = MaterialTheme.typography.bodySmall
            )
        }
    },
    confirmButton = { TextButton(retry, enabled = !chat.serverLoading) { Text(tr("Try again", "Coba lagi")) } },
    dismissButton = { TextButton(close) { Text(tr("Close", "Tutup")) } }
)
