package app.musedesk.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp
import app.musedesk.R
import app.musedesk.theme.foreground

/*
 * Satu aturan ikon untuk seluruh aplikasi, mengikuti WA Bot Engine: glyph putih (atau aksen)
 * di atas lingkaran/chip gelap. Kebalikannya hanya untuk panah putih dan sakelar.
 */

/** Alas ikon di dalam kartu: selalu lebih gelap dari kartunya, kecuali di AMOLED yang sudah hitam. */
@Composable
internal fun discOnCard(): Color {
    val paper = MaterialTheme.colorScheme.surface.luminance()
    return when {
        paper > 0.5f -> Coal
        paper < 0.01f -> Color(0xFF2B2B2E)
        else -> Color(0xFF101010)
    }
}

/** Alas ikon langsung di atas latar layar. */
@Composable
internal fun discOnPage(): Color {
    val palette = MaterialTheme.colorScheme
    return if (palette.background.luminance() > 0.5f) Coal
    else if (palette.background == Color.Black) Color(0xFF1C1C1E) else palette.surface
}

/** Warna aksen untuk glyph di alas gelap; aksen yang terlalu tua dicerahkan supaya terbaca. */
@Composable
internal fun glyphAccent(): Color {
    val accent = MaterialTheme.colorScheme.tertiary
    return if (accent.foreground() == Color.White) lerp(accent, Color.White, 0.5f) else accent
}

@Composable
fun IconDisc(
    icon: Int, size: Int = 42, glyph: Int = 20, tint: Color = Color.White,
    fill: Color = discOnCard(), shape: Shape = CircleShape
) = Box(Modifier.size(size.dp).background(fill, shape), contentAlignment = Alignment.Center) {
    Glyph(icon, glyph, tint)
}

/** Panah tujuan di ujung baris: hitam di lingkaran putih. */
@Composable
fun ArrowDisc(size: Int = 34) {
    val light = MaterialTheme.colorScheme.surface.luminance() > 0.5f
    val edge = if (light) Modifier.border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape) else Modifier
    Box(Modifier.size(size.dp).background(Color.White, CircleShape).then(edge), contentAlignment = Alignment.Center) {
        Glyph(R.drawable.line_next, size / 2, Color(0xFF171717))
    }
}
