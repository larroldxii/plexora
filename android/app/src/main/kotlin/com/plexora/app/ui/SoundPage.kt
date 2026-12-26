package com.plexora.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.plexora.app.AppModel
import com.plexora.core.EqPreset
import com.plexora.core.EqSettings
import com.plexora.core.Levelling
import com.plexora.core.SoundSettings
import com.plexora.core.Transition
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

private class Choice<T>(val value: T, val name: String, val about: String)

private val transitions = listOf(
    Choice(Transition.SWEET, "Sweet fades", "A song that fades out overlaps the next one, going by Plex's loudness analysis. Others follow with no gap, as songs of one album always do."),
    Choice(Transition.CROSSFADE, "Crossfade", "Every song overlaps the next, except songs of one album."),
    Choice(Transition.GAPLESS, "Gapless", "Each song starts as the one before ends."),
)

private val levellings = listOf(
    Choice(Levelling.AUTO, "Automatic", "An album played in order keeps its quiet and loud songs. Shuffles and playlists are evened out song by song."),
    Choice(Levelling.SONG, "Every song alike", "Every song plays at about the same loudness."),
    Choice(Levelling.ALBUM, "Every album alike", "Albums play at about the same loudness."),
    Choice(Levelling.OFF, "Off", "Songs play as they are."),
)

private val qualities = listOf(
    Choice(0, "Original", "About 30 MB a song when it's lossless"),
    Choice(320, "MP3 320", "About 10 MB a song"),
    Choice(192, "MP3 192", "About 6 MB a song"),
    Choice(128, "MP3 128", "About 4 MB a song"),
)

/** A setting with a few choices, picked from a list. */
@Composable
private fun <T> Pick(title: String, choices: List<Choice<T>>, value: T, set: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val now = choices.first { it.value == value }
    ItemRow(title, now.name) { open = true }
    if (open) Menu(title, now.about, choices.map { c -> MenuItem(if (c.value == value) Icons.Check else Icons.Blank, c.name, about = c.about) { set(c.value) } }, { open = false })
}

@Composable
fun SoundPage(model: AppModel) {
    var s by remember { mutableStateOf(model.player.sound) }
    fun set(new: SoundSettings) {
        s = new
        model.player.sound = new
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(14.dp)) {
        SectionTitle("Between songs")
        Pick("How songs follow each other", transitions, s.transition) { set(s.copy(transition = it)) }
        if (s.transition != Transition.GAPLESS) {
            var seconds by remember { mutableStateOf(s.fadeSeconds.toFloat()) }
            Column(Modifier.padding(horizontal = 8.dp)) {
                Text("${if (s.transition == Transition.CROSSFADE) "Crossfade length" else "Longest fade"}: ${count(seconds.roundToInt(), "second")}")
                Slider(seconds, { seconds = it }, Modifier.semantics { contentDescription = "Seconds" }, valueRange = 1f..12f, steps = 10, onValueChangeFinished = { set(s.copy(fadeSeconds = seconds.roundToInt())) })
            }
        }
        SectionTitle("Volume levelling")
        Pick("How loud songs play", levellings, s.levelling) { set(s.copy(levelling = it)) }
        SectionTitle("Streaming quality")
        Pick("On Wi-Fi", qualities, s.wifiKbps) { set(s.copy(wifiKbps = it)) }
        Pick("On mobile data", qualities, s.mobileKbps) { set(s.copy(mobileKbps = it)) }
        Text("From the next song. Downloaded songs play from this phone.", Modifier.padding(horizontal = 8.dp), color = Colors.text3, style = MaterialTheme.typography.bodySmall)
        EqualizerSection(s.eq) { set(s.copy(eq = it)) }
    }
}

private fun decibels(v: Float): String {
    val sign = if (v > 0) "+" else if (v < 0) "−" else ""
    return sign + if (v % 1 == 0f) "${abs(v).toInt()}" else "%.1f".format(Locale.ROOT, abs(v))
}

@Composable
private fun EqualizerSection(eq: EqSettings, set: (EqSettings) -> Unit) {
    var naming by remember { mutableStateOf(false) }
    SectionTitle("Equalizer", Modifier.padding(top = 8.dp)) { Switch(eq.on, { set(eq.copy(on = it)) }) }
    val presets = EqSettings.PRESETS + eq.mine
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
        for (p in presets) FilterChip(p.bands == eq.bands, { set(eq.copy(on = true, bands = p.bands)) }, { Text(p.name) })
    }
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        eq.bands.forEachIndexed { i, v ->
            val hz = EqSettings.HZ[i]
            Band(if (hz >= 1000) "${hz / 1000}k" else "$hz", v, eq.on, Modifier.weight(1f)) { new ->
                set(eq.copy(on = true, bands = eq.bands.toMutableList().also { it[i] = new }))
            }
        }
    }
    Column(Modifier.padding(horizontal = 8.dp)) {
        Text("Preamp: ${decibels(eq.preamp)} dB")
        Slider(eq.preamp, { set(eq.copy(preamp = (it * 2).roundToInt() / 2f)) }, Modifier.semantics { contentDescription = "Preamp" }, valueRange = -EqSettings.RANGE..EqSettings.RANGE)
    }
    ItemRow("Keep it from distorting", "Turns everything down by the biggest boost", trail = { Switch(eq.limit, { set(eq.copy(limit = it)) }) }) { set(eq.copy(limit = !eq.limit)) }
    Row {
        val mine = eq.mine.find { it.bands == eq.bands }
        if (mine != null) TextButton({ set(eq.copy(mine = eq.mine - mine)) }) { Text("Delete ${mine.name}") }
        else if (presets.none { it.bands == eq.bands }) TextButton({ naming = true }) { Text("Save as a preset") }
    }
    if (naming) NameDialog("Save as a preset", "", "Save", { naming = false }) { set(eq.copy(mine = eq.mine + EqPreset(it.trim(), eq.bands))) }
}

/** One band's slider, upright. */
@Composable
private fun Band(name: String, value: Float, on: Boolean, modifier: Modifier, set: (Float) -> Unit) = Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
    val change by rememberUpdatedState(set)
    val color = if (on) Colors.accentText else Colors.text3
    Text(decibels(value), color = Colors.text2, style = MaterialTheme.typography.labelSmall)
    BoxWithConstraints(
        Modifier.height(180.dp).fillMaxWidth()
            .semantics {
                contentDescription = "$name hertz"
                stateDescription = "${decibels(value)} decibels"
                progressBarRangeInfo = ProgressBarRangeInfo(value, -EqSettings.RANGE..EqSettings.RANGE)
                setProgress { change(it.coerceIn(-EqSettings.RANGE, EqSettings.RANGE)); true }
            }
            .pointerInput(Unit) {
                awaitEachGesture {
                    fun at(y: Float) = change((((1 - (y / size.height).coerceIn(0f, 1f)) * 2 - 1) * EqSettings.RANGE * 2).roundToInt() / 2f)
                    val down = awaitFirstDown()
                    // (the page mustn't scroll away under the finger)
                    down.consume()
                    at(down.position.y)
                    while (true) {
                        val c = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                        if (!c.pressed) break
                        c.consume()
                        at(c.position.y)
                    }
                }
            },
        contentAlignment = Alignment.TopCenter,
    ) {
        val knob = 18.dp
        Box(Modifier.width(3.dp).fillMaxHeight().background(Colors.active, CircleShape))
        Box(Modifier.offset(y = (maxHeight - knob) * ((1 - value / EqSettings.RANGE) / 2)).size(knob).background(if (on) color else Color.Gray, CircleShape))
    }
    Text(name, color = Colors.text2, style = MaterialTheme.typography.labelSmall)
}
