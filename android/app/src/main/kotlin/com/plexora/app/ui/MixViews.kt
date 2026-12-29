package com.plexora.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.plexora.app.AppModel
import com.plexora.core.Handover
import com.plexora.core.MixAsk
import com.plexora.core.MixFacts
import com.plexora.core.MixStyle
import com.plexora.core.Track
import com.plexora.core.curves
import com.plexora.core.instant
import com.plexora.core.keysFit
import kotlin.math.roundToInt

// Mixing, on a playlist's page (the same in ui/js/10-playlists.js). How it's worked out is in the
// core's Mixing.kt, and how it sounds in its Blend.kt.

/** Turns mixing on or off for a playlist. */
@Composable
internal fun MixButton(on: Boolean, look: MusicLook, onClick: () -> Unit) {
    val narrow = LocalNarrow.current
    val ink = if (on) Color(0xFF111111) else Color.White
    Row(
        Modifier.height(46.dp).widthIn(min = 46.dp).clip(CircleShape).background(if (on) Color.White else look.glass.button).clickable(role = Role.Switch, onClick = onClick)
            .semantics { selected = on; contentDescription = if (on) "Mix songs into each other, on" else "Mix songs into each other" }.padding(horizontal = if (narrow) 13.dp else 16.dp),
        Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), Alignment.CenterVertically,
    ) {
        Icon(Icons.Mix, null, Modifier.size(20.dp), ink)
        if (!narrow) Words("Mix", Modifier.clearAndSetSemantics {}, 14f, 600, ink, 1)
    }
}

/** A song's tempo and its key on the Camelot wheel. */
@Composable
internal fun MixTags(f: MixFacts?) = Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
    @Composable
    fun tag(text: String, about: String) = Box(Modifier.widthIn(min = 30.dp).clip(RoundedCornerShape(7.dp)).background(Color.White.copy(alpha = 0.1f)).padding(horizontal = 7.dp, vertical = 2.dp).semantics { contentDescription = about }, Alignment.Center) {
        Words(text, Modifier.clearAndSetSemantics {}, 12f, 600, Color.White.copy(alpha = 0.82f), 1, align = TextAlign.Center, style = TextStyle(fontFeatureSettings = "tnum"))
    }
    if (f == null) return@Row
    if (f.bpm > 0) tag("${f.bpm}", "${f.bpm} beats a minute")
    if (f.camelot.isNotEmpty()) tag(f.camelot, f.keyName)
}

/** Between two songs: how the one goes into the other. */
@Composable
internal fun MixChip(own: MixAsk?, a: Track, b: Track, modifier: Modifier, onClick: () -> Unit) = Box(modifier.fillMaxWidth().height(28.dp).padding(start = 16.dp), Alignment.CenterStart) {
    val ink = Color.White.copy(alpha = if (own != null) 1f else 0.65f)
    val name = (own ?: MixAsk()).title
    Row(
        Modifier.height(26.dp).clip(CircleShape).background(if (own != null) Color.White.copy(alpha = 0.14f) else Color.Transparent).clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = "From ${a.title} to ${b.title}: $name. Change" }.padding(start = 8.dp, end = 11.dp),
        Arrangement.spacedBy(6.dp), Alignment.CenterVertically,
    ) {
        Icon(Icons.Mix, null, Modifier.size(15.dp), ink)
        Words(name, Modifier.clearAndSetSemantics {}, 12f, 600, ink, 1)
    }
}

/** What mixing is doing on a playlist's page. */
internal fun mixHint(model: AppModel, list: List<Track>, facts: Map<String, MixFacts?>): String {
    val all = list.mapTo(HashSet()) { it.key }
    val done = all.count { it in facts }
    return when {
        model.player.state.value.cast != null -> "Songs only mix when they play on this phone."
        done >= all.size -> "Songs mix into each other. Tap between two songs to choose how."
        model.player.metered -> "Songs mix into each other. The rest are listened to for their tempo and key once you’re on Wi-Fi."
        else -> "Listening for each song’s tempo and key: $done of ${all.size}. You can play it meanwhile."
    }
}

/** How [a] goes into [b] in a playlist. What's picked counts straight away. [hear] plays [a] from a time in it. */
@Composable
internal fun MixSheet(model: AppModel, list: String, a: Track, b: Track, facts: Map<String, MixFacts?>, onClose: () -> Unit, hear: (Long) -> Unit) {
    val ask = model.mixed.own(list, a, b) ?: MixAsk()
    val fa = facts[a.key]
    val fb = facts[b.key]
    fun between(ask: MixAsk) = if (fa != null && fb != null) Handover.between(fa, fb, ask) else null
    val plan = between(ask)
    val hearing by model.player.ear.now.collectAsState()
    fun pick(to: MixAsk) = model.mix(model.mixed.picked(list, a, b, to))
    val curves = ask.curves ?: plan?.let { it.curves ?: it.style.curves() } ?: MixStyle.BLEND.curves()
    var toLines by remember { mutableIntStateOf(0) }
    // (in its own style, it goes on from what's heard now)
    fun style(s: MixStyle) {
        pick(ask.copy(style = s, curves = if (s == MixStyle.OWN) curves else null))
        if (s == MixStyle.OWN) toLines++
    }
    Modal("Transition", onClose, foot = {
        // (from a few seconds before the next song comes in)
        Btn("Hear it", icon = Icons.Play, kind = Kind.GHOST, enabled = plan != null) { hear(((plan!!.outAt - 8) * 1000).toLong().coerceAtLeast(0)) }
        Btn("Done", kind = Kind.PRIMARY, onClick = onClose)
    }) {
        for (t in listOf(a, b)) Row(Modifier.fillMaxWidth().padding(vertical = 7.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            CoverImage(t.thumb, 200, Modifier.size(44.dp), 9.dp)
            Column(Modifier.weight(1f)) {
                Words(t.title, size = 15f, weight = 600, lines = 1)
                Words(t.artist, size = 13f, color = Colors.text2, lines = 1)
            }
            MixTags(facts[t.key])
        }
        if (plan != null) MixTimeline(model, a, b, ask, plan, ::between, ::pick)
        else if (fa == null || fb == null) Waiting(model, listOf(a, b).filter { facts[it.key] == null }, facts, hearing)
        if (plan != null || ask != MixAsk()) Row(Modifier.fillMaxWidth().padding(top = 8.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            Words(if (plan == null) "" else "Drag a song sideways to choose where they meet, and the line at the end of the mix for its length.", Modifier.weight(1f), 13f, color = Colors.text2)
            if (ask != MixAsk()) Btn("Start over", kind = Kind.GHOST) { pick(MixAsk()) }
        }
        Words("Style", Modifier.padding(top = 14.dp, bottom = 9.dp), 13f, color = Colors.text2)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (s in MixStyle.entries) Chip(s.title, ask.style == s) { style(s) }
        }
        Words(ask.style.about, Modifier.padding(top = 9.dp), 13f, color = Colors.text2)
        if (!ask.style.instant) {
            Words("Length", Modifier.padding(top = 16.dp, bottom = 9.dp), 13f, color = Colors.text2)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for ((beats, name) in MixAsk.LENGTHS) Chip(name, ask.beats == beats) { pick(ask.copy(beats = beats)) }
            }
        }
        val say = when {
            ask.style == MixStyle.OFF -> ""
            fa == null || fb == null -> "Until both songs have been listened to, one just fades into the other."
            plan == null -> "These songs are too short to mix."
            ask.style == MixStyle.CUT -> ""
            else -> listOf(
                "${plan.style.title}, ${plan.secs.roundToInt().coerceAtLeast(1)} seconds.",
                if (plan.inTime) "Their beats fall together." else "Their tempos are too far apart to match the beats.",
                if (keysFit(fa.key, fb.key)) "Their keys go together." else "",
            ).filter { it.isNotEmpty() }.joinToString(" ")
        }
        if (say.isNotEmpty()) Words(say, Modifier.padding(top = 9.dp), 13f, color = Colors.text2)
        if (!ask.style.instant) MixLines(a, b, curves, toLines) { pick(ask.copy(style = MixStyle.OWN, curves = it)) }
    }
}

/** Where the waveforms will be: what's still missing for them, and what can be done about it. */
@Composable
private fun Waiting(model: AppModel, left: List<Track>, facts: Map<String, MixFacts?>, hearing: Pair<String, Int>?) = Column(
    Modifier.padding(top = 12.dp).fillMaxWidth().heightIn(min = 110.dp).clip(RoundedCornerShape(12.dp)).background(Color.Black.copy(alpha = 0.28f)).padding(16.dp),
    Arrangement.spacedBy(10.dp, Alignment.CenterVertically), Alignment.CenterHorizontally,
) {
    val now = left.find { it.key == hearing?.first }
    val failed = left.find { it.key in facts }
    val say = when {
        now != null -> "Listening to “${now.title}”: ${hearing!!.second / 60}:${"${hearing.second % 60}".padStart(2, '0')}"
        failed != null -> "Plexora couldn’t listen to “${failed.title}”" + model.player.ear.why[failed.key]?.takeIf { it.isNotEmpty() }?.let { " ($it)" }.orEmpty() + "."
        hearing == null && model.player.metered -> "The waveforms need both songs to be listened to. Plexora waits for Wi-Fi with that, as this connection counts as mobile data."
        else -> "The waveforms show here once Plexora has listened to both songs. It finishes another song first."
    }
    Words(say, size = 13f, color = Colors.text2, align = TextAlign.Center)
    if (now == null && (failed != null || hearing == null && model.player.metered)) Btn(if (failed != null) "Try again" else "Listen now", kind = Kind.GHOST) { model.player.listenTo(left, onData = true) }
}
