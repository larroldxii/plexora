package com.plexora.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.plexora.core.Shades

/** The colours to pick from everywhere (ACCENTS). */
internal val accents = listOf(
    "#2f6fed" to "Blue", "#8b5cf6" to "Purple", "#d946ef" to "Magenta", "#ec4899" to "Pink", "#ef4444" to "Red", "#f97316" to "Orange",
    "#eab308" to "Yellow", "#22c55e" to "Green", "#14b8a6" to "Teal", "#06b6d4" to "Cyan", "#64748b" to "Slate",
)

internal fun colorOf(hex: String) = solid(Shades.rgb(hex))

/** What was typed as #rrggbb: also without the #, and #rgb. Null when it isn't a colour. */
internal fun hexOf(typed: String): String? {
    val v = typed.trim().lowercase().removePrefix("#")
    return when {
        Regex("[0-9a-f]{6}").matches(v) -> "#$v"
        Regex("[0-9a-f]{3}").matches(v) -> "#" + v.map { "$it$it" }.joinToString("")
        else -> null
    }
}

private fun toneOf(hex: String) = Tone.of(Shades.rgb(hex) or 0xFF000000.toInt())

/** Any colour, by its hue, strength and lightness or its code. [other]: a way to not have one. */
@Composable
fun ColorDialog(title: String, start: String, onClose: () -> Unit, other: String = "", onOther: () -> Unit = {}, onPick: (String) -> Unit) {
    var tone by remember { mutableStateOf(toneOf(start)) }
    var text by remember { mutableStateOf(start) }
    val typed = hexOf(text)
    fun set(t: Tone) {
        tone = t
        text = "#%06x".format(t.color() and 0xFFFFFF)
    }
    Modal(title, onClose, wide = 480.dp, foot = {
        if (other.isNotEmpty()) Btn(other, kind = Kind.GHOST) { onClose(); onOther() }
        Btn("Cancel", kind = Kind.GHOST, onClick = onClose)
        Btn("Use it", kind = Kind.PRIMARY, enabled = typed != null) { onClose(); typed?.let(onPick) }
    }) {
        Box(Modifier.padding(bottom = 16.dp).fillMaxWidth().height(56.dp).clip(RoundedCornerShape(12.dp)).background(colorOf(typed ?: start)))
        Dabs(typed.orEmpty(), { text = it; tone = toneOf(it) })
        LookRow("Colour") { Slide(tone.h, 0f..360f, "Colour") { set(tone.copy(h = it)) } }
        LookRow("Strength") { Slide(tone.s, 0f..100f, "Strength") { set(tone.copy(s = it)) } }
        LookRow("Lightness") { Slide(tone.l, 0f..100f, "Lightness") { set(tone.copy(l = it)) } }
        LookRow("Its code") {
            Field(text, { t ->
                text = t.take(7)
                hexOf(t)?.let { tone = toneOf(it) }
            }, Modifier.fillMaxWidth(), label = "Its code")
        }
    }
}
