package app.musedesk.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.musedesk.R
import app.musedesk.theme.Dimens
import app.musedesk.theme.surfaceBorder
import app.musedesk.theme.surfaceColor
import app.musedesk.theme.tr

enum class ButtonKind { PRIMARY, TONAL, DANGER }

data class ButtonSpec(
    val label: String,
    val kind: ButtonKind = ButtonKind.PRIMARY,
    val enabled: Boolean = true,
    /** Warna khusus di luar tema, mis. di kartu utama yang selalu gelap. */
    val colors: ButtonColors? = null,
    /** Label terpanjang yang bisa tampil di tombol ini, supaya lebarnya tetap saat label berganti. */
    val widest: String = label,
    val onClick: () -> Unit
)

private val buttonPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)
private val slimPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)

/** Tombol standar: tinggi 48dp, teks panjang turun per kata (bukan per huruf). */
@Composable
fun AppButton(
    label: String,
    modifier: Modifier = Modifier,
    kind: ButtonKind = ButtonKind.PRIMARY,
    enabled: Boolean = true,
    /** Untuk header: tampak 40dp, area sentuh tetap 48dp. */
    compact: Boolean = false,
    /** Satu baris di dalam [ButtonRow]: jarak tepi lebih rapat, huruf boleh sedikit mengecil. */
    slim: Boolean = false,
    textScale: Float = 1f,
    colors: ButtonColors? = null,
    onClick: () -> Unit
) {
    val palette = MaterialTheme.colorScheme
    Button(
        onClick, modifier.heightIn(min = if (compact) 40.dp else Dimens.touch), enabled,
        contentPadding = if (slim) slimPadding else buttonPadding,
        colors = colors ?: when (kind) {
            ButtonKind.PRIMARY -> ButtonDefaults.buttonColors()
            ButtonKind.TONAL -> ButtonDefaults.buttonColors(palette.surfaceVariant, palette.onSurface)
            ButtonKind.DANGER -> ButtonDefaults.buttonColors(palette.error, palette.onError)
        }
    ) {
        Text(
            label, textAlign = TextAlign.Center, maxLines = if (slim) 1 else 2,
            fontSize = LocalTextStyle.current.fontSize * textScale, overflow = TextOverflow.Ellipsis
        )
    }
}

/** Lebar tiap teks pada gaya ini, sudah termasuk skala huruf pengguna. */
@Composable
private fun labelWidths(labels: List<String>, style: TextStyle): List<Dp> {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    return remember(labels, style, density) {
        with(density) {
            labels.map { measurer.measure(it, style, maxLines = 1).size.width.toDp() }
        }
    }
}

/**
 * Tombol berjajar dalam satu baris ringkas. Sama lebar bila semua label muat, selain itu
 * lebarnya mengikuti panjang label, lalu hurufnya mengecil sedikit. Menumpuk hanya bila itu
 * pun tidak cukup.
 */
@Composable
fun ButtonRow(vararg buttons: ButtonSpec, modifier: Modifier = Modifier, compact: Boolean = false) {
    val type = MaterialTheme.typography
    val base = if (compact) type.labelMedium.fontSize.value / type.labelLarge.fontSize.value else 1f
    val labels = labelWidths(buttons.map { it.widest }, type.labelLarge).map { it * base }
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val room = maxWidth - Dimens.gap * (buttons.size - 1)
        val edge = 27.dp // slimPadding kiri-kanan + kelonggaran pembulatan
        val text = labels.fold(0.dp) { sum, width -> sum + width }
        val scale = ((room - edge * buttons.size) / text).coerceAtMost(1f)
        val even = labels.all { it + edge <= room / buttons.size }
        if (even || scale >= MIN_LABEL_SCALE) Row(horizontalArrangement = Arrangement.spacedBy(Dimens.gap)) {
            buttons.forEachIndexed { index, it ->
                AppButton(
                    it.label, Modifier.weight(if (even) 1f else (labels[index] * scale + edge).value),
                    it.kind, it.enabled, compact, slim = true, textScale = base * if (even) 1f else scale,
                    colors = it.colors, onClick = it.onClick
                )
            }
        } else Column(verticalArrangement = Arrangement.spacedBy(Dimens.gap)) {
            buttons.forEach {
                AppButton(it.label, Modifier.fillMaxWidth(), it.kind, it.enabled, compact, textScale = base, colors = it.colors, onClick = it.onClick)
            }
        }
    }
}

private const val MIN_LABEL_SCALE = 0.86f

/** Tombol ikon bulat: tampak 40dp, area sentuh tetap 48dp. */
@Composable
fun RoundAction(
    icon: Int,
    description: String,
    enabled: Boolean = true,
    filled: Boolean = true,
    onClick: () -> Unit
) {
    val palette = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.semantics { contentDescription = description },
        shape = CircleShape,
        color = if (filled) discOnPage() else Color.Transparent,
        contentColor = (if (filled) Color.White else palette.onSurface).copy(alpha = if (enabled) 1f else 0.35f)
    ) {
        Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) { Glyph(icon, 20) }
    }
}

data class MenuAction(val label: String, val danger: Boolean = false, val onClick: () -> Unit)

/** Aksi sekunder di balik tombol ⋮ supaya tidak pernah berebut lebar dengan isi kartu. */
@Composable
fun OverflowMenu(actions: List<MenuAction>, filled: Boolean = false) {
    var open by remember { mutableStateOf(false) }
    Box {
        RoundAction(R.drawable.line_more, tr("More actions", "Aksi lainnya"), filled = filled) {
            open = true
        }
        DropdownMenu(open, { open = false }) {
            actions.forEachIndexed { index, action ->
                if (action.danger && index > 0) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }
                DropdownMenuItem(
                    text = {
                        Text(
                            action.label,
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (action.danger) MaterialTheme.colorScheme.error
                            else MaterialTheme.colorScheme.onSurface
                        )
                    },
                    onClick = { open = false; action.onClick() }
                )
            }
        }
    }
}

/** Pilihan pendek; membungkus ke baris berikutnya di layar sempit. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun <T> ChoiceChips(options: List<Pair<T, String>>, selected: T?, onSelect: (T) -> Unit) {
    val palette = MaterialTheme.colorScheme
    FlowRow(horizontalArrangement = Arrangement.spacedBy(Dimens.gap)) {
        options.forEach { (value, label) ->
            FilterChip(
                selected = value == selected,
                onClick = { onSelect(value) },
                label = { Text(label, style = MaterialTheme.typography.labelLarge, maxLines = 1) },
                modifier = Modifier.heightIn(min = 36.dp),
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = palette.tertiary,
                    selectedLabelColor = palette.onTertiary
                )
            )
        }
    }
}

/** Kolom cari ringkas setinggi tombol (48dp), tanpa label mengambang. */
@Composable
fun SearchField(hint: String, value: String, modifier: Modifier = Modifier, set: (String) -> Unit) {
    val palette = MaterialTheme.colorScheme
    val style = MaterialTheme.typography.bodyMedium
    Surface(
        modifier.heightIn(min = Dimens.touch),
        shape = CircleShape,
        color = surfaceColor(),
        contentColor = palette.onSurface,
        border = surfaceBorder() ?: BorderStroke(1.dp, palette.outlineVariant)
    ) {
        Row(
            Modifier.padding(start = 14.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Glyph(R.drawable.line_search, 18, palette.onSurfaceVariant)
            BasicTextField(
                value, set,
                Modifier.weight(1f).padding(vertical = 12.dp)
                    .semantics { contentDescription = hint },
                singleLine = true,
                textStyle = style.copy(color = palette.onSurface),
                cursorBrush = SolidColor(palette.onSurface),
                decorationBox = { field ->
                    Box(contentAlignment = Alignment.CenterStart) {
                        if (value.isEmpty()) Text(
                            hint, style = style, color = palette.onSurfaceVariant,
                            maxLines = 1, overflow = TextOverflow.Ellipsis
                        )
                        field()
                    }
                }
            )
            if (value.isNotEmpty()) RoundAction(
                R.drawable.line_close, tr("Clear", "Bersihkan"), filled = false
            ) { set("") }
        }
    }
}

/** Kerangka daftar semua layar: margin seragam, isi ditengahkan di layar lebar. */
@Composable
fun ScreenList(content: LazyListScope.() -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val side = maxOf(Dimens.screen, (maxWidth - Dimens.contentMax) / 2)
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = side, vertical = Dimens.section),
            verticalArrangement = Arrangement.spacedBy(Dimens.section),
            content = content
        )
    }
}

/** Isi FullEditor: bisa digulir dan tidak melar di landscape. */
@Composable
fun ColumnScope.EditorBody(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Column(
            Modifier.widthIn(max = Dimens.contentMax).fillMaxWidth().padding(Dimens.screen),
            verticalArrangement = Arrangement.spacedBy(Dimens.section),
            content = content
        )
    }
}

/** Skala huruf supaya label terpanjang muat satu baris di [slot]; 1f bila sudah muat. */
@Composable
internal fun fitScale(labels: List<String>, style: TextStyle, slot: Dp): Float =
    (slot / labelWidths(labels, style).max()).coerceAtMost(1f)
