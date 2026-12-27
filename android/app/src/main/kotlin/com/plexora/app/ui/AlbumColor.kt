package com.plexora.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.plexora.app.AppModel
import com.plexora.core.Track
import com.plexora.core.albumColorKey

/** Gives the album that's playing a colour of its own in the full-screen player, which shows behind this (npColorPanel). */
@Composable
fun AlbumColorSheet(model: AppModel, t: Track, onClose: () -> Unit) {
    val key = t.albumColorKey
    val now = model.albumColors[key]
    val found = coverHues(LocalContext.current, t.thumb)
    val every = model.look.npColor
    val usual = "the usual colour (${when (every) { "accent" -> "your accent colour"; "plain" -> "plain grey"; "black" -> "black"; else -> "from the cover" }})"
    val auto = usualTone(model, found).at(0.26f)
    // (the one the cover fades into is Auto's already, when Auto is from the cover)
    val cover = if (found == null) emptyList() else ((if (every == "cover") emptyList() else listOf(found.auto)) + found.more).map { "#%06x".format(it.at(0.26f).rgb) }
    val own = now != null && now != "black" && now !in cover
    var any by remember { mutableStateOf(false) }
    fun use(c: String?) = model.keepAlbumColors(if (c == null) model.albumColors - key else model.albumColors + (key to c))
    Modal("Background colour", onClose, aside = true, foot = { Btn("Done", kind = Kind.PRIMARY, onClick = onClose) }) {
        Words(listOf(t.album.ifEmpty { t.title }, t.artist).filter { it.isNotEmpty() }.joinToString(" • "), Modifier.padding(bottom = 14.dp), color = Colors.text2, lines = 1)
        FlowRow(Modifier.padding(bottom = 14.dp), Arrangement.spacedBy(10.dp), Arrangement.spacedBy(10.dp)) {
            Drop(auto, usual.replaceFirstChar { it.uppercase() }, now == null, "Auto") { use(null) }
            for ((i, c) in cover.withIndex()) Drop(colorOf(c), "Colour ${i + 1} from the cover", now == c) { use(c) }
            Drop(Color.Black, "Black", now == "black") { use("black") }
        }
        Row(Modifier.clip(RoundedCornerShape(8.dp)).clickable { any = true }, Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            Words("Any colour", color = Colors.text2)
            Box(Modifier.size(54.dp, 34.dp).border(1.dp, Colors.line2, RoundedCornerShape(8.dp)).padding(3.dp).clip(RoundedCornerShape(4.dp)).background(if (now == null) auto else if (now == "black") Color.Black else colorOf(now)))
            if (own) Badge("In use", tone = BadgeTone.BLUE)
        }
        Words(
            "This album: " + when { now == null -> usual; now == "black" -> "black"; own -> "your own colour"; else -> "a colour from its cover" } + "." + if (found == null && t.thumb.isNotEmpty()) " Reading the colours of the cover…" else "",
            Modifier.padding(top = 8.dp), 12.5f, color = Colors.text3,
        )
        Box(Modifier.padding(top = 16.dp, bottom = 14.dp).fillMaxWidth().height(1.dp).background(Colors.line))
        Words("Usual colour, for every album", Modifier.padding(bottom = 8.dp), 13f, color = Colors.text2)
        Seg(listOf("cover" to "Cover", "accent" to "Accent", "plain" to "Plain", "black" to "Black"), every) { v -> model.customize { it.copy(npColor = v) } }
        Words("Albums given their own colour above keep it.", Modifier.padding(top = 8.dp), 12.5f, color = Colors.text3)
    }
    if (any) ColorDialog("Background colour", now?.takeIf { it != "black" } ?: "#%06x".format(auto.rgb), { any = false }) { use(it) }
}

@Composable
private fun Drop(color: Color, name: String, on: Boolean, inner: String = "", onClick: () -> Unit) = Box(
    Modifier.size(38.dp).then(if (on) Modifier.border(3.dp, Color.White, CircleShape).padding(5.dp) else Modifier).clip(CircleShape).background(Brush.verticalGradient(listOf(color, color))).border(1.dp, Color.White.copy(alpha = 0.15f), CircleShape)
        .clickable(onClick = onClick).semantics { contentDescription = name; selected = on },
    Alignment.Center,
) { if (inner.isNotEmpty()) Words(inner, size = 10f, weight = 700, color = Color.White, lines = 1) }
