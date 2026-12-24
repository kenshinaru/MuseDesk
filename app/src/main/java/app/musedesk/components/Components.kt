package app.musedesk.components

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import app.musedesk.R
import app.musedesk.data.Appearance
import app.musedesk.theme.Accent
import app.musedesk.theme.Dimens
import app.musedesk.theme.GlassBackground
import app.musedesk.theme.Heading
import app.musedesk.theme.Hint
import app.musedesk.theme.LocalGlass
import app.musedesk.theme.foreground
import app.musedesk.theme.glassEdge
import app.musedesk.theme.hex
import app.musedesk.theme.resolveAccent
import app.musedesk.theme.resolveTheme
import app.musedesk.theme.surfaceBorder
import app.musedesk.theme.surfaceColor
import app.musedesk.theme.tr
import kotlin.math.roundToInt

val Coal = Color(0xFF19191B)

@Composable
fun DeskLogo(size: Int, fill: Color = discOnPage()) {
    Box(
        Modifier.size(size.dp).background(fill, CircleShape),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            painterResource(R.drawable.desk_mark_light), null,
            Modifier.size((size * 60 / 100).dp),
            tint = Color.Unspecified
        )
    }
}

@Composable
fun Glyph(id: Int, size: Int = 20, color: Color = LocalContentColor.current) {
    Icon(painterResource(id), null, Modifier.size(size.dp), tint = color)
}

@Composable
fun TabBar(tabs: List<String>, current: Int, select: (Int) -> Unit) {
    val palette = MaterialTheme.colorScheme
    val icons = listOf(
        R.drawable.line_home,
        R.drawable.line_inbox,
        R.drawable.line_send,
        R.drawable.line_api,
        R.drawable.line_settings
    )
    val indicatorColor = if (palette.tertiary == palette.background) palette.primary else palette.tertiary
    Column {
        HorizontalDivider(color = palette.outlineVariant)
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            // Landscape pendek: ikon & label sebaris supaya isi layar tidak habis dimakan tab bar.
            val wide = maxWidth >= Dimens.wide
            val slot = maxWidth / tabs.size
            val style = MaterialTheme.typography.labelSmall
            val fit = fitScale(
                tabs, style.copy(fontWeight = FontWeight.Bold),
                slot - if (wide) 42.dp else 8.dp
            )
            val position by animateDpAsState(slot * (current + 0.5f) - 15.dp, tween(300), label = "tab")
            Box(
                Modifier.offset { IntOffset(position.roundToPx(), 0) }
                    .size(30.dp, 3.dp)
                    .background(indicatorColor, CircleShape)
            )
            Row(Modifier.fillMaxWidth().selectableGroup()) {
                tabs.forEachIndexed { index, label ->
                    val active = current == index
                    val tint = if (active) palette.onSurface else palette.onSurfaceVariant
                    val slotModifier = Modifier.weight(1f)
                        .selectable(
                            active,
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            role = Role.Tab
                        ) { if (!active) select(index) }
                    val text: @Composable () -> Unit = {
                        Text(
                            label,
                            style = style, fontSize = style.fontSize * fit,
                            fontWeight = if (active) FontWeight.Bold else null,
                            maxLines = 1, softWrap = false, color = tint
                        )
                    }
                    if (wide) Row(
                        slotModifier.heightIn(min = Dimens.touch),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)
                    ) {
                        Glyph(icons[index], 20, tint)
                        text()
                    } else Column(
                        slotModifier.heightIn(min = 60.dp).padding(top = 9.dp, bottom = 7.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterVertically)
                    ) {
                        Glyph(icons[index], 22, tint)
                        text()
                    }
                }
            }
        }
    }
}

@Composable
fun StatusDot(running: Boolean, signal: Color = MaterialTheme.colorScheme.tertiary) {
    if (!running) {
        Box(Modifier.padding(4.dp).size(8.dp).background(Color(0xFFA6A6AC), CircleShape))
        return
    }
    val pulse = rememberInfiniteTransition(label = "service")
    val phase by pulse.animateFloat(
        0f, 1f, infiniteRepeatable(tween(1500, easing = LinearEasing)), label = "pulse"
    )
    Canvas(Modifier.size(16.dp)) {
        drawCircle(signal.copy(alpha = 0.6f * (1 - phase)), (4 + phase * 4).dp.toPx())
        drawCircle(signal, 3.dp.toPx())
    }
}

@Composable
fun HeroCard(onClick: (() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) {
    val glass = LocalGlass.current
    val color = if (glass) Coal.copy(alpha = 0.86f) else Coal
    val border = if (glass) glassEdge() else BorderStroke(1.dp, Color(0xFF333336))
    val body: @Composable () -> Unit = {
        Column(
            Modifier.fillMaxWidth().padding(Dimens.panel),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            content = content
        )
    }
    if (onClick != null) {
        Surface(onClick = onClick, color = color, contentColor = Color.White,
            shape = MaterialTheme.shapes.large, border = border, content = body)
    } else {
        Surface(color = color, contentColor = Color.White,
            shape = MaterialTheme.shapes.large, border = border, content = body)
    }
}

@Composable
fun ActionRow(
    icon: Int,
    title: String,
    subtitle: String,
    active: Boolean = false,
    menu: List<MenuAction> = emptyList(),
    subtitleLines: Int = 2,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        shape = MaterialTheme.shapes.large,
        color = surfaceColor(),
        contentColor = MaterialTheme.colorScheme.onSurface,
        border = surfaceBorder()
    ) {
        Row(
            Modifier.fillMaxWidth()
                .padding(start = 14.dp, end = if (menu.isEmpty()) 12.dp else 6.dp)
                .padding(vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            IconDisc(icon, tint = if (active) glyphAccent() else Color.White)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 1,
                    overflow = TextOverflow.Ellipsis)
                if (subtitle.isNotBlank()) Text(
                    subtitle, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = subtitleLines, overflow = TextOverflow.Ellipsis
                )
            }
            if (menu.isEmpty()) ArrowDisc()
            else OverflowMenu(menu)
        }
    }
}

@Composable
fun EmptyPanel(title: String, message: String) {
    Surface(
        shape = MaterialTheme.shapes.large,
        color = surfaceColor(),
        contentColor = MaterialTheme.colorScheme.onSurface,
        border = surfaceBorder()
    ) {
        Column(
            Modifier.fillMaxWidth().padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            DeskLogo(48, discOnCard())
            Text(title, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
            Text(message, style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        }
    }
}

@Composable
fun Field(label: String, value: String, multi: Boolean = false, secret: Boolean = false, set: (String) -> Unit) {
    OutlinedTextField(
        value, set, Modifier.fillMaxWidth(),
        label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        textStyle = MaterialTheme.typography.bodyLarge,
        shape = MaterialTheme.shapes.small,
        colors = OutlinedTextFieldDefaults.colors(
            focusedContainerColor = MaterialTheme.colorScheme.background,
            unfocusedContainerColor = MaterialTheme.colorScheme.background,
            unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant
        ),
        singleLine = !multi, minLines = if (multi) 2 else 1, maxLines = if (multi) 8 else 1,
        keyboardOptions = if (secret) KeyboardOptions(keyboardType = KeyboardType.Password)
            else KeyboardOptions.Default,
        visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None
    )
}

@Composable
fun Toggle(label: String, checked: Boolean, subtitle: String? = null, set: (Boolean) -> Unit) {
    // Seluruh baris bisa disentuh, bukan hanya sakelarnya.
    Row(
        Modifier.fillMaxWidth().heightIn(min = Dimens.touch)
            .toggleable(checked, role = Role.Switch, onValueChange = set),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyMedium)
            if (subtitle != null) Text(
                subtitle, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(
            checked = checked, onCheckedChange = null,
            colors = SwitchDefaults.colors(
                checkedThumbColor = MaterialTheme.colorScheme.onTertiary,
                checkedTrackColor = MaterialTheme.colorScheme.tertiary,
                checkedBorderColor = MaterialTheme.colorScheme.tertiary,
                uncheckedThumbColor = MaterialTheme.colorScheme.onSurfaceVariant,
                uncheckedTrackColor = MaterialTheme.colorScheme.background,
                uncheckedBorderColor = MaterialTheme.colorScheme.outline
            )
        )
    }
}

/** Pilihan dropdown: label kecil di atas nilai, jadi keduanya tetap terbaca di layar sempit. */
@Composable
fun Pick(label: String, value: String, choices: List<String>, set: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val palette = MaterialTheme.colorScheme
    Box {
        Surface(
            onClick = { open = true },
            modifier = Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.small,
            color = palette.background,
            contentColor = palette.onBackground,
            border = BorderStroke(1.dp, palette.outlineVariant)
        ) {
            Row(
                Modifier.heightIn(min = 56.dp).padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        label, style = MaterialTheme.typography.labelSmall,
                        color = palette.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        value, style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                }
                Glyph(R.drawable.line_down, 18, palette.onSurfaceVariant)
            }
        }
        DropdownMenu(open, { open = false }) {
            choices.forEachIndexed { index, name ->
                DropdownMenuItem(
                    { Text(name, style = MaterialTheme.typography.bodyMedium) },
                    { open = false; set(index) }
                )
            }
        }
    }
}

@Composable
fun FullEditor(
    close: () -> Unit,
    title: String,
    save: (() -> Unit)?,
    enabled: Boolean = true,
    content: @Composable ColumnScope.() -> Unit
) {
    BackHandler(onBack = close)
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        if (LocalGlass.current) GlassBackground()
        Surface(
            Modifier.fillMaxSize(),
            color = if (LocalGlass.current) Color.Transparent else MaterialTheme.colorScheme.background,
            contentColor = MaterialTheme.colorScheme.onBackground
        ) {
            Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
                Row(
                    Modifier.fillMaxWidth().padding(start = 8.dp, end = 12.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    RoundAction(
                        R.drawable.line_close, tr("Close", "Tutup"), filled = false, onClick = close
                    )
                    Text(
                        title, Modifier.weight(1f),
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                    if (save != null) AppButton(
                        tr("Save", "Simpan"), enabled = enabled, compact = true, onClick = save
                    )
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                content()
            }
        }
    }
}

enum class Feedback { SENDING, SUCCESS, ERROR, DELETE }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FeedbackSheet(
    kind: Feedback, title: String, detail: String, dismiss: () -> Unit,
    action: String? = null, onAction: () -> Unit = {}
) {
    val palette = MaterialTheme.colorScheme
    ModalBottomSheet(
        onDismissRequest = dismiss, containerColor = palette.background,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(start = 24.dp, end = 24.dp, bottom = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(Dimens.section)
        ) {
            val color = when (kind) {
                Feedback.SUCCESS -> glyphAccent()
                Feedback.SENDING -> Color(0xFF99D9FF)
                else -> Color(0xFFFFD671)
            }
            val icon = when (kind) {
                Feedback.SUCCESS -> R.drawable.line_match
                Feedback.SENDING -> R.drawable.line_send
                else -> R.drawable.line_warning
            }
            IconDisc(icon, 64, 32, color, discOnPage())
            Text(title, style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
            if (detail.isNotBlank()) Text(
                detail, style = MaterialTheme.typography.bodyMedium,
                textAlign = TextAlign.Center, color = palette.onSurfaceVariant
            )
            if (kind == Feedback.SENDING) LinearProgressIndicator(Modifier.fillMaxWidth())
            val cancel = tr("Cancel", "Batal")
            val closeLabel = tr("Close", "Tutup")
            if (action != null) ButtonRow(
                ButtonSpec(
                    if (kind == Feedback.DELETE) cancel else closeLabel, ButtonKind.TONAL,
                    onClick = dismiss
                ),
                ButtonSpec(
                    action, if (kind == Feedback.DELETE) ButtonKind.DANGER else ButtonKind.PRIMARY,
                    onClick = onAction
                ),
                modifier = Modifier.padding(top = 4.dp)
            ) else AppButton(
                if (kind == Feedback.SENDING) cancel else closeLabel,
                Modifier.fillMaxWidth().padding(top = 4.dp), onClick = dismiss
            )
        }
    }
}

@Composable
fun Confirm(
    title: String,
    dismiss: () -> Unit,
    action: String = tr("Delete", "Hapus"),
    accept: () -> Unit
) {
    FeedbackSheet(
        Feedback.DELETE, title,
        tr("This cannot be undone.", "Tindakan ini tidak dapat dibatalkan."),
        dismiss, action, accept
    )
}

// ---- Appearance pickers (dari WA Bot Engine) ----

@Composable
fun AccentPicker(selected: String?, select: (String) -> Unit) {
    var editing by rememberSaveable { mutableStateOf(false) }
    val current = resolveAccent(selected)
    val palette = MaterialTheme.colorScheme
    val preset = Accent.entries.firstOrNull { it.color == current }
    Row(verticalAlignment = Alignment.CenterVertically) {
        OptionLabel(tr("Accent color", "Warna aksen"), Modifier.weight(1f))
        Text(
            preset?.let { tr(it.en, it.id) } ?: current.hex(),
            style = MaterialTheme.typography.bodyMedium,
            color = palette.onSurfaceVariant
        )
    }
    Column(Modifier.selectableGroup()) {
        Accent.entries.chunked(4).forEach { row ->
            Row(Modifier.fillMaxWidth()) {
                row.forEach { accent ->
                    val name = tr(accent.en, accent.id)
                    val active = preset == accent
                    Box(
                        Modifier.weight(1f).height(Dimens.touch)
                            .semantics { contentDescription = name }
                            .selectable(
                                active,
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null, role = Role.RadioButton
                            ) { select(accent.name) },
                        contentAlignment = Alignment.Center
                    ) {
                        val ring = if (active) Modifier.border(
                            1.5.dp, palette.onSurface.copy(alpha = 0.24f), CircleShape
                        ) else Modifier
                        Box(
                            Modifier.size(42.dp).then(ring).padding(4.dp)
                                .background(accent.color, CircleShape)
                                .border(1.dp, palette.onSurface.copy(alpha = 0.10f), CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            if (active) Glyph(R.drawable.line_match, 20, accent.color.foreground())
                        }
                    }
                }
            }
        }
    }
    OutlinedButton(
        { editing = true },
        Modifier.fillMaxWidth().heightIn(min = Dimens.touch),
        border = BorderStroke(1.dp, palette.onSurface.copy(alpha = 0.14f))
    ) {
        Box(
            Modifier.size(20.dp)
                .border(1.dp, palette.onSurface.copy(alpha = 0.10f), CircleShape)
                .background(current, CircleShape)
        )
        Spacer(Modifier.width(10.dp))
        Text(tr("Custom color", "Warna kustom"))
    }
    if (editing) ColorEditor(current, { editing = false }) { select(it); editing = false }
}

@Composable
private fun OptionLabel(text: String, modifier: Modifier = Modifier) = Text(
    text, modifier, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium
)

/** Judul opsi + chip-nya, dirapatkan agar terbaca sebagai satu kelompok. */
@Composable
private fun <T> ChoiceGroup(
    title: String, options: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit
) = Column(Modifier.fillMaxWidth()) {
    OptionLabel(title)
    ChoiceChips(options, selected, onSelect)
}

@Composable
fun ThemePicker(themeMode: String, onSelect: (String) -> Unit) = ChoiceGroup(
    tr("Theme", "Tema"),
    listOf(
        "system" to tr("System", "Sistem"),
        "light" to tr("Light", "Terang"),
        "dark" to tr("Dark", "Gelap"),
        "amoled" to "AMOLED",
        "light_blur" to "Light Blur",
        "dark_blur" to "Dark Blur"
    ),
    resolveTheme(themeMode, isSystemInDarkTheme()).id, onSelect
)

@Composable
fun PersonalizeControls(
    appearance: Appearance,
    onFont: (Boolean) -> Unit,
    onShape: (String) -> Unit,
    onScale: (Int) -> Unit,
    onLanguage: (String) -> Unit
) {
    ChoiceGroup(
        tr("Language", "Bahasa"),
        listOf("system" to tr("Same as phone", "Ikut HP"), "id" to "Indonesia", "en" to "English"),
        appearance.language, onLanguage
    )
    ChoiceGroup(
        tr("Font", "Huruf"),
        listOf(false to "Plus Jakarta Sans", true to tr("System font", "Huruf sistem")),
        appearance.systemFont, onFont
    )
    Column {
        // Simpan saat dilepas: kalau langsung, ukuran layar berubah di bawah jari sendiri.
        var scale by remember(appearance.textScale) {
            mutableStateOf(appearance.textScale.toFloat())
        }
        OptionLabel(tr("Text size", "Ukuran teks") + " · ${scale.roundToInt()}%")
        Slider(
            value = scale,
            onValueChange = { scale = it },
            onValueChangeFinished = { onScale(scale.roundToInt()) },
            valueRange = 80f..140f,
            steps = 11,
            modifier = Modifier.semantics { contentDescription = "Text size" }
        )
    }
    ChoiceGroup(
        tr("Card corners", "Sudut kartu"),
        listOf(
            "square" to tr("Square", "Kotak"),
            "soft" to tr("Soft", "Lembut"),
            "round" to tr("Round", "Bulat")
        ),
        appearance.cardShape, onShape
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ColorEditor(initial: Color, close: () -> Unit, apply: (String) -> Unit) {
    val hexPattern = Regex("#[0-9a-fA-F]{6}")
    var hex by rememberSaveable { mutableStateOf(initial.hex()) }
    val valid = hexPattern.matches(hex)
    val color = if (valid) resolveAccent(hex) else initial
    ModalBottomSheet(
        onDismissRequest = close,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ) {
        Column(
            Modifier.fillMaxWidth().imePadding().verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Heading(tr("Custom color", "Warna kustom"))
            Surface(color = color, contentColor = color.foreground(), shape = MaterialTheme.shapes.medium) {
                Text(color.hex(), Modifier.fillMaxWidth().padding(18.dp),
                    style = MaterialTheme.typography.titleLarge)
            }
            Field("HEX (#RRGGBB)", hex) {
                val digits = it.trim().removePrefix("#")
                if (digits.length <= 6 && digits.all { ch -> ch.digitToIntOrNull(16) != null })
                    hex = "#" + digits.uppercase()
            }
            if (!valid) Hint(tr("Enter six hex digits.", "Masukkan enam digit heksadesimal."))
            val channels = listOf(tr("Red", "Merah"), tr("Green", "Hijau"), tr("Blue", "Biru"))
            channels.forEachIndexed { index, label ->
                val shift = 16 - index * 8
                val rgb = color.toArgb()
                val channel = (rgb shr shift) and 255
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(label, Modifier.weight(1f))
                    Text(channel.toString())
                }
                Slider(
                    channel.toFloat(),
                    { next ->
                        hex = Color((rgb and (255 shl shift).inv()) or (next.roundToInt() shl shift)).hex()
                    },
                    Modifier.semantics { contentDescription = label },
                    valueRange = 0f..255f
                )
            }
            ButtonRow(
                ButtonSpec(tr("Cancel", "Batal"), ButtonKind.TONAL, onClick = close),
                ButtonSpec(tr("Apply", "Terapkan"), enabled = valid) { apply(hex) }
            )
        }
    }
}
