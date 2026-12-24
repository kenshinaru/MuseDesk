package app.musedesk.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.musedesk.theme.Lang
import java.util.Locale

internal fun appLocale(): Locale = if (Lang.indo) Locale("in", "ID") else Locale.ENGLISH

/** Kolom harian satu seri; ketuk satu hari untuk memilihnya. Nilai persisnya ada di rincian. */
@Composable
fun DayColumns(
    values: List<Int>, selected: Int, description: String,
    startLabel: String, endLabel: String, onSelect: (Int) -> Unit
) {
    val palette = MaterialTheme.colorScheme
    val mark = markColor()
    val muted = palette.onSurfaceVariant
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Canvas(
            Modifier.fillMaxWidth().height(112.dp)
                .semantics { contentDescription = description }
                .pointerInput(values.size) {
                    detectTapGestures {
                        onSelect((it.x / size.width * values.size).toInt().coerceIn(values.indices))
                    }
                }
        ) {
            val slot = size.width / values.size
            val bar = minOf(24.dp.toPx(), slot - 4.dp.toPx())
            val base = size.height - 1.dp.toPx()
            val top = values.max().coerceAtLeast(1).toFloat()
            drawRoundRect(
                palette.surfaceVariant, Offset(selected * slot, 0f), Size(slot, base),
                CornerRadius(6.dp.toPx())
            )
            values.forEachIndexed { index, value ->
                if (value <= 0) return@forEachIndexed
                val height = (value / top * (base - 8.dp.toPx())).coerceAtLeast(2.dp.toPx())
                val left = index * slot + (slot - bar) / 2
                val radius = CornerRadius(minOf(4.dp.toPx(), height, bar / 2))
                drawPath(Path().apply {
                    addRoundRect(RoundRect(
                        Rect(left, base - height, left + bar, base),
                        topLeft = radius, topRight = radius
                    ))
                }, mark)
            }
            drawLine(palette.outlineVariant, Offset(0f, base), Offset(size.width, base), 1.dp.toPx())
        }
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            Text(startLabel, style = MaterialTheme.typography.bodySmall, color = muted, maxLines = 1)
            Text(endLabel, style = MaterialTheme.typography.bodySmall, color = muted, maxLines = 1)
        }
    }
}
