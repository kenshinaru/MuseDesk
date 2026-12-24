package app.musedesk.theme

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

internal val LocalGlass = staticCompositionLocalOf { false }

internal fun glassEdge() = BorderStroke(
    1.dp,
    Brush.linearGradient(
        listOf(
            Color.White.copy(alpha = 0.48f),
            Color.Gray.copy(alpha = 0.12f),
            Color.White.copy(alpha = 0.24f)
        )
    )
)

@Composable
internal fun surfaceColor(base: Color = MaterialTheme.colorScheme.surface): Color =
    if (LocalGlass.current) base.copy(alpha = 0.72f) else base

@Composable
internal fun surfaceBorder(): BorderStroke? = if (LocalGlass.current) glassEdge() else null

@Composable
internal fun GlassBackground() {
    val ink = MaterialTheme.colorScheme.onBackground
    Canvas(
        Modifier.fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .blur(36.dp)
    ) {
        val r = size.minDimension
        drawCircle(
            Brush.radialGradient(
                listOf(ink.copy(alpha = 0.23f), Color.Transparent),
                Offset(size.width * 0.18f, size.height * 0.16f), r * 0.84f
            ), r * 0.84f, Offset(size.width * 0.18f, size.height * 0.16f)
        )
        drawCircle(
            Brush.radialGradient(
                listOf(ink.copy(alpha = 0.18f), Color.Transparent),
                Offset(size.width * 0.95f, size.height * 0.73f), r * 0.80f
            ), r * 0.80f, Offset(size.width * 0.95f, size.height * 0.73f)
        )
    }
}
