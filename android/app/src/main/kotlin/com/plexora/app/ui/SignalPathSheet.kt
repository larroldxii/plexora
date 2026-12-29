package com.plexora.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.plexora.app.AppModel
import com.plexora.app.Page
import com.plexora.core.Effect
import com.plexora.core.Fix
import com.plexora.core.Part
import com.plexora.core.PathStep
import com.plexora.core.Quality
import com.plexora.core.SignalPath
import com.plexora.core.signalPath
import kotlinx.coroutines.delay

/** Each step from the song's file to the speakers, and what it does to the sound. */
@Composable
fun SignalPathSheet(model: AppModel, onClose: () -> Unit) {
    val state by model.player.state.collectAsState()
    fun now(): SignalPath? = model.player.facts()?.let(::signalPath)
    var path by remember { mutableStateOf(now()) }
    // (headphones are plugged in, or the next song is of another kind)
    LaunchedEffect(state) {
        while (true) {
            path = now()
            delay(1000)
        }
    }
    val t = state.track
    val p = path
    if (t == null || p == null) return LaunchedEffect(Unit) { onClose() }
    fun fix(f: Fix) {
        onClose()
        model.playerOpen = false
        when (f) {
            Fix.EQUALIZER -> model.open(Page.Equalizer)
            Fix.PLAYBACK -> { model.openMain(Page.Settings()); model.open(Page.Settings("playback")) }
            Fix.PLEX -> model.openMain(Page.Plex)
        }
    }
    Sheet("Signal path", onClose, t.thumb) {
        item {
            Row(Modifier.fillMaxWidth().padding(start = 8.dp, end = 8.dp, bottom = 16.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
                Column(Modifier.weight(1f), Arrangement.spacedBy(3.dp)) {
                    Words(p.quality.title, size = 17f, weight = 700, color = when (p.quality) { Quality.LOSSLESS, Quality.HIGH -> Colors.green; Quality.STANDARD -> Colors.amber; Quality.UNKNOWN -> Colors.text })
                    Words(p.about, size = 13f, color = Colors.text2)
                }
            }
        }
        itemsIndexed(p.steps) { i, s -> Step(s, i == p.steps.lastIndex, s.fix?.let { { fix(it) } }) }
    }
}

@Composable
private fun ink(e: Effect): Color = when (e) {
    Effect.SAME -> Colors.green
    Effect.CHANGED -> Colors.accentText
    Effect.LOSSY, Effect.LOW -> Colors.amber
    Effect.UNKNOWN -> Colors.text3
}

private fun icon(p: Part) = when (p) {
    Part.SOURCE -> Icons.Tracks
    Part.PLEX -> Icons.Plex
    Part.DECODER -> Icons.Pulse
    Part.EQUALIZER -> Icons.Equalizer
    Part.LEVEL -> Icons.Volume
    Part.MIXER -> Icons.Levels
    Part.OUTPUT -> Icons.Speaker
}

/** A step, with a line down to the next one. */
@Composable
private fun Step(s: PathStep, last: Boolean, change: (() -> Unit)?) = Row(
    Modifier.fillMaxWidth().height(IntrinsicSize.Min).clip(RoundedCornerShape(10.dp)).then(if (change == null) Modifier else Modifier.clickable(onClickLabel = "Change", onClick = change)).padding(horizontal = 8.dp), Arrangement.spacedBy(14.dp),
) {
    val color = ink(s.effect)
    Column(Modifier.width(38.dp).fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(38.dp).background(color.copy(alpha = 0.16f), CircleShape), Alignment.Center) { Icon(icon(s.part), null, Modifier.size(19.dp), color) }
        if (!last) Box(Modifier.padding(vertical = 3.dp).width(2.dp).weight(1f).background(Colors.line2, CircleShape))
    }
    Column(Modifier.weight(1f).padding(bottom = if (last) 8.dp else 18.dp).heightIn(min = 38.dp), Arrangement.spacedBy(2.dp, Alignment.CenterVertically)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            Words(s.part.title, weight = 600)
            if (s.name.isNotEmpty()) Words(s.name, color = Colors.text2)
        }
        if (s.about.isNotEmpty()) Words(s.about, size = 13f, color = Colors.text2)
        if (s.why.isNotEmpty()) Words(s.why, size = 12.5f, color = Colors.text3)
        if (change != null) Words("Change", Modifier.padding(top = 2.dp), 12.5f, 600, Colors.accentText)
    }
}
