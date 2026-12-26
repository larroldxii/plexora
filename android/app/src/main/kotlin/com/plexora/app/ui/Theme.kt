package com.plexora.app.ui

import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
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
    val active: Color @Composable @ReadOnlyComposable get() = solid(now.active)
    val text: Color @Composable @ReadOnlyComposable get() = solid(now.text)
    val text2: Color @Composable @ReadOnlyComposable get() = solid(now.text2)
    val text3: Color @Composable @ReadOnlyComposable get() = solid(now.text3)
    val accent: Color @Composable @ReadOnlyComposable get() = solid(now.accent)
    val onAccent: Color @Composable @ReadOnlyComposable get() = solid(now.onAccent)
    val accentText: Color @Composable @ReadOnlyComposable get() = solid(now.accentText)
    val red: Color @Composable @ReadOnlyComposable get() = if (now.light) Color(0xFFC62828) else Color(0xFFFF7A73)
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
                surfaceContainerLow = solid(raised),
                surfaceContainer = solid(raised),
                surfaceContainerHigh = solid(raised),
                surfaceContainerHighest = solid(active),
                inverseSurface = solid(active),
                inverseOnSurface = solid(text),
                inversePrimary = solid(accentText),
                outline = solid(text3),
                outlineVariant = solid(line),
                error = if (light) Color(0xFFC62828) else Color(0xFFFF7A73),
            )
        }
    }
    MaterialTheme(scheme) {
        CompositionLocalProvider(LocalShades provides shades, LocalContentColor provides solid(shades.text), content = content)
    }
}
