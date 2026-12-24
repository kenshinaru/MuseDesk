package app.musedesk.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.musedesk.R
import app.musedesk.data.Appearance
import app.musedesk.data.phoneIsIndonesian

val LocalId = compositionLocalOf { true }

/** Bahasa UI sebagai state global agar tr() bisa dipakai di lambda non-composable. */
object Lang {
    var indo by androidx.compose.runtime.mutableStateOf(phoneIsIndonesian())
}

fun tr(en: String, id: String) = if (Lang.indo) id else en

private val jakarta = FontFamily(
    Font(R.font.jakarta_regular),
    Font(R.font.jakarta_medium, FontWeight.Medium),
    Font(R.font.jakarta_semibold, FontWeight.SemiBold),
    Font(R.font.jakarta_bold, FontWeight.Bold)
)

private fun style(family: FontFamily, size: Int, line: Int, weight: FontWeight) = TextStyle(
    fontFamily = family, fontSize = size.sp, lineHeight = line.sp, fontWeight = weight,
    // Spasi bawaan Material dibuat untuk Roboto; Plus Jakarta Sans sudah lebar.
    letterSpacing = 0.sp
)

/** Skala huruf aplikasi. Tidak ada teks di bawah 12sp. */
private fun appTypography(family: FontFamily) = Typography(
    headlineMedium = style(family, 26, 32, FontWeight.Bold).copy(letterSpacing = (-0.5).sp),
    headlineSmall = style(family, 22, 28, FontWeight.Bold).copy(letterSpacing = (-0.3).sp),
    titleLarge = style(family, 20, 26, FontWeight.Bold),
    titleMedium = style(family, 16, 22, FontWeight.SemiBold),
    titleSmall = style(family, 15, 20, FontWeight.SemiBold),
    bodyLarge = style(family, 15, 22, FontWeight.Normal),
    bodyMedium = style(family, 14, 20, FontWeight.Normal),
    bodySmall = style(family, 13, 18, FontWeight.Normal),
    labelLarge = style(family, 14, 20, FontWeight.SemiBold),
    labelMedium = style(family, 13, 18, FontWeight.Medium),
    labelSmall = style(family, 12, 16, FontWeight.Medium)
)

private val appType = appTypography(jakarta)
private val systemType = appTypography(FontFamily.Default)

internal data class ResolvedTheme(val id: String, val dark: Boolean, val blur: Boolean)

internal fun resolveTheme(mode: String, systemDark: Boolean): ResolvedTheme {
    val id = when (mode) {
        "glass" -> if (systemDark) "dark_blur" else "light_blur"
        "light", "dark", "amoled", "dark_blur", "light_blur" -> mode
        else -> "system"
    }
    val dark = when (id) {
        "system" -> systemDark
        "light", "light_blur" -> false
        else -> true
    }
    return ResolvedTheme(id, dark, id == "dark_blur" || id == "light_blur")
}

@Composable
internal fun navigationSurface(background: Color): Color = when {
    android.os.Build.VERSION.SDK_INT < 35 -> background
    isSystemInDarkTheme() -> Color(0xFF141416)
    else -> Color(0xFFF2F2F4)
}

@Composable
internal fun SystemBarColors(background: Color) {
    val view = LocalView.current
    val dialog = (view.parent as? androidx.compose.ui.window.DialogWindowProvider)?.window
    val window = dialog ?: generateSequence(view.context) {
        (it as? android.content.ContextWrapper)?.baseContext
    }.filterIsInstance<android.app.Activity>().firstOrNull()?.window ?: return
    val light = background.luminance() > 0.5f
    val navigation = navigationSurface(background)
    DisposableEffect(window, background, navigation) {
        val decor = window.decorView
        fun applyAppearance() {
            @Suppress("DEPRECATION")
            window.navigationBarColor = navigation.toArgb()
            if (android.os.Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = true
            val bars = androidx.core.view.WindowCompat.getInsetsController(window, decor)
            bars.isAppearanceLightStatusBars = light
            bars.isAppearanceLightNavigationBars = navigation.luminance() > 0.5f
        }
        val focusListener = android.view.ViewTreeObserver.OnWindowFocusChangeListener { focused ->
            if (focused) applyAppearance()
        }
        val update = Runnable { applyAppearance() }
        applyAppearance()
        decor.postOnAnimation(update)
        decor.viewTreeObserver.addOnWindowFocusChangeListener(focusListener)
        onDispose {
            decor.removeCallbacks(update)
            if (decor.viewTreeObserver.isAlive) {
                decor.viewTreeObserver.removeOnWindowFocusChangeListener(focusListener)
            }
        }
    }
}

fun Color.foreground() = if (luminance() > .18f) Color.Black else Color.White

enum class Accent(val color: Color, val en: String, val id: String) {
    LIME(Color(0xFFB8F45B), "Lime", "Limau"),
    MINT(Color(0xFF6BE9BD), "Mint", "Mint"),
    SKY(Color(0xFF84D6FF), "Sky blue", "Biru langit"),
    LAVENDER(Color(0xFFC4ABFF), "Lavender", "Lavendel"),
    ROSE(Color(0xFFFFA6CC), "Rose", "Merah muda"),
    CORAL(Color(0xFFFF9682), "Coral", "Koral"),
    PEACH(Color(0xFFFFBF78), "Peach", "Persik"),
    GOLD(Color(0xFFFFDA60), "Gold", "Emas")
}

private val hexPattern = Regex("#[0-9a-fA-F]{6}")
fun Color.hex() = "#%06X".format(toArgb() and 0xFFFFFF)

fun resolveAccent(value: String?): Color {
    val preset = Accent.entries.firstOrNull { it.name == value }
    if (preset != null) return preset.color
    return if (value != null && hexPattern.matches(value))
        Color(0xFF000000L or value.drop(1).toLong(16)) else Accent.LIME.color
}

@Composable
fun AppTheme(appearance: Appearance, content: @Composable () -> Unit) {
    val theme = resolveTheme(appearance.themeMode, isSystemInDarkTheme())
    val dark = theme.dark
    val amoled = theme.id == "amoled"
    val accent = resolveAccent(appearance.accent)
    val ink = if (dark) Color.White else Color(0xFF19191B)
    val paper = if (dark) Color(0xFF242426) else Color(0xFFF4F4F2)
    val bg = if (dark) Color(0xFF101010) else Color(0xFFFFFFFF)
    val line = if (dark) Color(0xFF343437) else Color(0xFFE5E5E2)
    val subtle = if (dark) Color(0xFFBBBBBE) else Color(0xFF606064)
    val colors = (if (dark) darkColorScheme() else lightColorScheme()).copy(
        tertiary = accent,
        onTertiary = accent.foreground(),
        primary = ink,
        onPrimary = bg,
        primaryContainer = line,
        onPrimaryContainer = ink,
        secondaryContainer = line,
        onSecondaryContainer = ink,
        secondary = ink,
        onSecondary = bg,
        background = bg,
        onBackground = ink,
        surface = paper,
        onSurface = ink,
        surfaceVariant = line,
        onSurfaceVariant = subtle,
        surfaceContainer = paper,
        surfaceContainerHigh = paper,
        surfaceContainerHighest = line,
        surfaceContainerLow = paper,
        outline = line,
        outlineVariant = line,
        surfaceTint = Color.Transparent
    )
    val radius = when (appearance.cardShape) {
        "square" -> 4
        "round" -> 24
        else -> 14
    }
    val density = LocalDensity.current
    val scaledDensity = remember(density, appearance.textScale) {
        Density(density.density, density.fontScale * appearance.textScale.coerceIn(80, 140) / 100f)
    }
    val scheme = if (amoled) colors.copy(
        background = Color.Black, surface = Color(0xFF111111),
        surfaceContainer = Color(0xFF111111), surfaceContainerHigh = Color(0xFF111111),
        surfaceContainerLow = Color(0xFF111111)
    ) else colors
    SystemBarColors(if (amoled) Color.Black else bg)
    androidx.compose.runtime.SideEffect { Lang.indo = appearance.indonesian }
    CompositionLocalProvider(
        LocalId provides appearance.indonesian,
        LocalGlass provides theme.blur,
        LocalDensity provides scaledDensity
    ) {
        MaterialTheme(
            colorScheme = scheme,
            shapes = Shapes(
                RoundedCornerShape(8.dp),
                RoundedCornerShape(14.dp),
                RoundedCornerShape(18.dp),
                RoundedCornerShape(radius.dp),
                RoundedCornerShape((radius + 6).dp)
            ),
            typography = if (appearance.systemFont) systemType else appType,
            content = content
        )
    }
}

@Composable
fun Panel(title: String? = null, content: @Composable ColumnScope.() -> Unit) {
    Surface(
        shape = MaterialTheme.shapes.large,
        color = surfaceColor(),
        contentColor = MaterialTheme.colorScheme.onSurface,
        border = surfaceBorder()
    ) {
        Column(
            Modifier.fillMaxWidth().padding(Dimens.panel),
            verticalArrangement = Arrangement.spacedBy(Dimens.section)
        ) {
            if (title != null) Text(title, style = MaterialTheme.typography.titleMedium)
            content()
        }
    }
}

@Composable fun Heading(title: String) = Text(title, style = MaterialTheme.typography.titleMedium)

@Composable fun Hint(message: String) = Text(
    message,
    style = MaterialTheme.typography.bodySmall,
    color = MaterialTheme.colorScheme.onSurfaceVariant
)
