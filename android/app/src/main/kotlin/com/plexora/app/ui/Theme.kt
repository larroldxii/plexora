package com.plexora.app.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/** Plexora's colours (ui/styles.css): near-black and neutral, so the covers bring the colour. */
object Colors {
    val bg = Color(0xFF0B0B0C)
    val dock = Color(0xFF0D0D0E)
    val surface = Color(0xFF141416)
    val raised = Color(0xFF1C1C1F)
    val active = Color(0xFF242427)
    val line = Color(0xFF222225)
    val text = Color(0xFFF5F5F7)
    val text2 = Color(0xFFA1A1A6)
    val text3 = Color(0xFF85858B)
    val accent = Color(0xFF2F6FED)
    val accentText = Color(0xFF9DBCFF)
    val red = Color(0xFFFF7A73)
}

@Composable
fun PlexoraTheme(content: @Composable () -> Unit) = MaterialTheme(
    colorScheme = darkColorScheme(
        primary = Colors.text,
        onPrimary = Colors.bg,
        primaryContainer = Colors.accent,
        onPrimaryContainer = Color.White,
        secondary = Colors.text,
        secondaryContainer = Colors.active,
        onSecondaryContainer = Colors.text,
        background = Colors.bg,
        onBackground = Colors.text,
        surface = Colors.bg,
        onSurface = Colors.text,
        surfaceVariant = Colors.raised,
        onSurfaceVariant = Colors.text2,
        surfaceContainerLowest = Colors.bg,
        surfaceContainerLow = Colors.raised,
        surfaceContainer = Colors.raised,
        surfaceContainerHigh = Colors.raised,
        surfaceContainerHighest = Colors.active,
        inverseSurface = Colors.active,
        inverseOnSurface = Colors.text,
        inversePrimary = Colors.accentText,
        outline = Colors.text3,
        outlineVariant = Colors.line,
        error = Colors.red,
    ),
    content = content,
)
