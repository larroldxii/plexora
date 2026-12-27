package com.plexora.app.ui

import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.plexora.core.Look
import com.plexora.core.Shades

fun solid(rgb: Int) = Color(0xFF000000.toInt() or rgb)
val Color.rgb: Int get() = toArgb() and 0xFFFFFF

val LocalShades = staticCompositionLocalOf { Shades.page(Look()) }

/** The colours here: the page's, or those of the bar or player this is in (ui/styles.css). */
object Colors {
    private val now: Shades @Composable @ReadOnlyComposable get() = LocalShades.current
    val bg: Color @Composable @ReadOnlyComposable get() = solid(now.bg)
    val surface: Color @Composable @ReadOnlyComposable get() = solid(now.surface)
    val raised: Color @Composable @ReadOnlyComposable get() = solid(now.raised)
    val hover: Color @Composable @ReadOnlyComposable get() = solid(now.hover)
    val line: Color @Composable @ReadOnlyComposable get() = solid(now.line)
    val line2: Color @Composable @ReadOnlyComposable get() = solid(now.line2)
    val track: Color @Composable @ReadOnlyComposable get() = solid(now.track)
    val panel: Color @Composable @ReadOnlyComposable get() = solid(now.panel)
    val modal: Color @Composable @ReadOnlyComposable get() = solid(now.modal)
    val menu: Color @Composable @ReadOnlyComposable get() = solid(now.menu).copy(alpha = 0.96f)
    val accentHi: Color @Composable @ReadOnlyComposable get() = solid(now.accentHi)

    /** Words on the text colour itself (a lit button). */
    val onText: Color @Composable @ReadOnlyComposable get() = solid(Shades.readsOn(now.text))
    val green = Color(0xFF4CC38A)
    val amber = Color(0xFFF0B44C)
    val active: Color @Composable @ReadOnlyComposable get() = solid(now.active)
    val text: Color @Composable @ReadOnlyComposable get() = solid(now.text)
    val text2: Color @Composable @ReadOnlyComposable get() = solid(now.text2)
    val text3: Color @Composable @ReadOnlyComposable get() = solid(now.text3)
    val accent: Color @Composable @ReadOnlyComposable get() = solid(now.accent)
    val onAccent: Color @Composable @ReadOnlyComposable get() = solid(now.onAccent)
    val accentText: Color @Composable @ReadOnlyComposable get() = solid(now.accentText)
    val red: Color @Composable @ReadOnlyComposable get() = if (now.light) Color(0xFFC62828) else Color(0xFFFF5F57)
}

/** The page's type (ui/styles.css): the system's font as it is, without Material's wider letters. */
private val type = Typography().run {
    fun TextStyle.plain(size: Int = 0, line: Float = 1.45f) = copy(letterSpacing = 0.sp, lineHeight = line.em, fontSize = if (size > 0) size.sp else fontSize)
    Typography(
        displayLarge.plain(line = 1.1f), displayMedium.plain(line = 1.1f), displaySmall.plain(line = 1.1f),
        headlineLarge.plain(line = 1.15f), headlineMedium.plain(line = 1.15f), headlineSmall.plain(line = 1.2f),
        titleLarge.plain(20, 1.3f), titleMedium.plain(16), titleSmall.plain(14),
        bodyLarge.plain(15), bodyMedium.plain(14), bodySmall.plain(13),
        labelLarge.plain(14), labelMedium.plain(12), labelSmall.plain(11),
    )
}

/** What's in it takes these colours. */
@Composable
fun Shaded(shades: Shades, content: @Composable () -> Unit) {
    val scheme = remember(shades) {
        with(shades) {
            darkColorScheme(
                primary = solid(text),
                onPrimary = solid(bg),
                primaryContainer = solid(accent),
                onPrimaryContainer = solid(onAccent),
                secondary = solid(text),
                secondaryContainer = solid(active),
                onSecondaryContainer = solid(text),
                background = solid(bg),
                onBackground = solid(text),
                surface = solid(bg),
                onSurface = solid(text),
                surfaceVariant = solid(raised),
                onSurfaceVariant = solid(text2),
                surfaceContainerLowest = solid(bg),
                surfaceContainerLow = solid(modal),
                surfaceContainer = solid(menu),
                surfaceContainerHigh = solid(modal),
                surfaceContainerHighest = solid(active),
                inverseSurface = solid(active),
                inverseOnSurface = solid(text),
                inversePrimary = solid(accentText),
                outline = solid(text3),
                outlineVariant = solid(line2),
                error = if (light) Color(0xFFC62828) else Color(0xFFFF7A73),
            )
        }
    }
    MaterialTheme(scheme, typography = type) {
        CompositionLocalProvider(LocalShades provides shades, LocalContentColor provides solid(shades.text), content = content)
    }
}
