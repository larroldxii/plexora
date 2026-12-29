package com.plexora.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.plexora.app.AppModel
import com.plexora.core.Handover
import com.plexora.core.MixAsk
import com.plexora.core.MixCurves
import com.plexora.core.MixWave
import com.plexora.core.Track
import com.plexora.core.instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

// A transition made by hand (the same in mixPanel of ui/js/10-playlists.js): the two songs drawn as
// they're heard, one above the other, to be dragged to where they meet, and what's heard of each
// during the mix as lines to draw.

private val FIRST = Color(0xFF5B93FF)
private val SECOND = Color(0xFFFFB35C)
private val PIT = Color.Black.copy(alpha = 0.28f)

/** How much of the songs is drawn, in seconds: from [BEFORE] ahead of the mix. */
private const val SHOWN = 30f
private const val BEFORE = 6f

/** How loud a song is from one time to another, 0 to 1. */
private fun loud(w: MixWave?, from: Double, to: Double): Float {
    if (from < 0) return 0f
    if (w == null) return 0.3f
    val (x, at) = if (from >= w.tailAt) w.tail to w.tailAt else w.head to 0.0
    var v = 0
    for (i in ((from - at) * MixWave.A_SECOND).toInt()..((to - at) * MixWave.A_SECOND).toInt()) v = max(v, x.getOrElse(i) { 0 })
    return v / 255f
}

private fun time(s: Double) = "${s.toInt() / 60}:${"${s.toInt() % 60}".padStart(2, '0')}"

/** Where the two songs meet, and for how long. The core has them meet on the beat nearest to where they're put. */
@Composable
internal fun MixTimeline(model: AppModel, a: Track, b: Track, ask: MixAsk, plan: Handover, pick: (MixAsk) -> Unit) {
    val waves by produceState<Pair<MixWave?, MixWave?>>(null to null, a.key, b.key) {
        value = withContext(Dispatchers.IO) { model.player.mixWave(a.key) to model.player.mixWave(b.key) }
    }
    // What's being dragged (0 and 1: a song, 2: the mix's end), and how far, in pixels.
    var held by remember { mutableIntStateOf(-1) }
    var far by remember { mutableFloatStateOf(0f) }
    val most = max(floor(plan.most).toInt(), 1)
    val move by rememberUpdatedState { what: Int, by: Double ->
        pick(
            when (what) {
                0 -> ask.copy(out = max(plan.outAt - by, 0.0))
                1 -> ask.copy(into = max(plan.inAt - by, 0.0))
                else -> ask.copy(beats = ((plan.secs + by) / plan.beat).roundToInt().coerceIn(1, most))
            },
        )
    }

    fun Modifier.dragged(what: Int, width: Float) = pointerInput(what, width) {
        detectHorizontalDragGestures(
            onDragStart = { held = what; far = 0f },
            onDragCancel = { held = -1 },
            onDragEnd = {
                held = -1
                if (abs(far) > 2) move(what, far * SHOWN / width.toDouble())
            },
        ) { c, by ->
            c.consume()
            far += by
        }
    }

    /** For those who can't drag: a beat at a time. */
    fun Modifier.steps(what: Int, about: String, state: String) = semantics {
        contentDescription = about
        stateDescription = state
        progressBarRangeInfo = ProgressBarRangeInfo(0f, -1f..1f)
        setProgress { if (it != 0f) move(what, if (it > 0) plan.beat else -plan.beat); it != 0f }
    }

    BoxWithConstraints(Modifier.padding(top = 12.dp).fillMaxWidth().height(148.dp).clip(RoundedCornerShape(12.dp)).background(PIT).border(1.dp, Colors.line, RoundedCornerShape(12.dp))) {
        val width = constraints.maxWidth.toFloat()
        val wide = maxWidth
        val second = wide / SHOWN
        val secs = (if (held == 2) (plan.secs + far * SHOWN / width).coerceIn(plan.beat, most * plan.beat) else plan.secs).toFloat()
        val line = Colors.line
        Canvas(Modifier.fillMaxSize()) {
            val pps = size.width / SHOWN
            val x0 = BEFORE * pps
            drawRect(Color.White.copy(alpha = 0.09f), Offset(x0, 0f), Size(secs * pps, size.height))
            drawLine(line, Offset(0f, size.height / 2), Offset(size.width, size.height / 2), 1.dp.toPx())
            for (row in 0..1) {
                val mid = size.height * if (row == 0) 0.25f else 0.75f
                val off = if (held == row) far / pps else 0f
                fun at(t: Float) = (if (row == 1) plan.inAt + t else plan.outAt + if (t > 0) t * plan.rate else t.toDouble()) - off
                var x = 0f
                while (x < size.width) {
                    val t = (x - x0) / pps
                    val high = max(loud(if (row == 0) waves.first else waves.second, at(t), at(t + 3.dp.toPx() / pps)) * size.height * 0.2f, 1f)
                    val on = if (row == 0) t < secs else t >= 0
                    if (at(t) >= 0) drawRect((if (row == 0) FIRST else SECOND).copy(alpha = if (on) 1f else 0.28f), Offset(x, mid - high), Size(2.dp.toPx(), high * 2))
                    x += 3.dp.toPx()
                }
            }
            drawLine(Color.White.copy(alpha = 0.7f), Offset(x0, 0f), Offset(x0, size.height), 2.dp.toPx())
        }
        for ((i, t) in listOf(a, b).withIndex()) {
            val about = if (i == 0) "Where the mix starts in ${t.title}" else "Where ${t.title} starts from"
            Box(Modifier.offset(y = 74.dp * i).fillMaxWidth().height(74.dp).steps(i, about, time(if (i == 0) plan.outAt else plan.inAt)).dragged(i, width)) {
                Box(Modifier.padding(start = 8.dp, top = 5.dp).widthIn(max = wide * 0.6f).clip(RoundedCornerShape(6.dp)).background(Color.Black.copy(alpha = 0.62f)).padding(horizontal = 7.dp, vertical = 1.dp)) {
                    Words(t.title, Modifier.clearAndSetSemantics {}, 11.5f, 600, if (i == 0) Color(0xFFA9C6FF) else Color(0xFFFFD19B), 1)
                }
            }
        }
        if (!ask.style.instant) Box(
            Modifier.offset(x = second * (BEFORE + secs) - 18.dp).width(36.dp).fillMaxHeight()
                .steps(2, "How long the mix is", "${(plan.secs / plan.beat).roundToInt()} beats").dragged(2, width),
            Alignment.Center,
        ) {
            Box(Modifier.width(2.dp).fillMaxHeight().background(Color.White))
            Box(Modifier.size(10.dp, 34.dp).background(Color.White, CircleShape))
        }
    }
}

private class Heard(val name: String, val top: String, val low: String)

private val LINES = listOf(
    Heard("Volume", "All of it", "Silent"), Heard("Bass", "All of it", "None"), Heard("Treble", "All of it", "None"),
    Heard("Filter", "Only the high notes", "Only the low notes"),
)
private val MOMENTS = listOf("at the start", "a quarter in", "halfway", "three quarters in", "at the end")

/** What's heard of each song during the mix. It comes into view when [show] goes up. */
@Composable
internal fun MixLines(a: Track, b: Track, kept: MixCurves, show: Int, draw: (MixCurves) -> Unit) {
    var line by remember { mutableIntStateOf(0) }
    var second by remember { mutableStateOf(false) }
    var held by remember { mutableStateOf<MixCurves?>(null) }
    val view = remember { BringIntoViewRequester() }
    LaunchedEffect(show) { if (show > 0) view.bringIntoView() }
    val curves = held ?: kept
    val now by rememberUpdatedState(kept)
    val done by rememberUpdatedState(draw)
    fun with(c: MixCurves, point: Int, to: Float): MixCurves {
        val v = (to * 100).roundToInt() / 100f
        return if (second) c.copy(b = c.b.with(line, point, v)) else c.copy(a = c.a.with(line, point, v))
    }

    Words("What you hear", Modifier.padding(top = 16.dp, bottom = 9.dp), 13f, color = Colors.text2)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for ((i, l) in LINES.withIndex()) Chip(l.name, line == i) { line = i }
    }
    Row(Modifier.padding(top = 10.dp), Arrangement.spacedBy(8.dp)) {
        for ((i, t) in listOf(a, b).withIndex()) {
            val on = second == (i == 1)
            Row(
                Modifier.weight(1f, fill = false).height(34.dp).clip(CircleShape).background(if (on) Colors.raised else Color.Transparent).clickable(role = Role.RadioButton) { second = i == 1 }
                    .semantics(mergeDescendants = true) { selected = on; contentDescription = "Draw ${t.title}" }.padding(horizontal = 12.dp),
                Arrangement.spacedBy(8.dp), Alignment.CenterVertically,
            ) {
                Box(Modifier.size(9.dp).background(if (i == 0) FIRST else SECOND, CircleShape))
                Words(t.title, Modifier.clearAndSetSemantics {}, 13f, if (on) 600 else 400, if (on) Colors.text else Colors.text2, 1)
            }
        }
    }
    val floor = if (line == 3) -1f else 0f
    Box(Modifier.bringIntoViewRequester(view).padding(top = 4.dp).fillMaxWidth().height(152.dp).clip(RoundedCornerShape(12.dp)).background(PIT).border(1.dp, Colors.line, RoundedCornerShape(12.dp))) {
        Words(LINES[line].top, Modifier.align(Alignment.TopCenter).padding(top = 3.dp), 11f, color = Colors.text3, lines = 1)
        Words(LINES[line].low, Modifier.align(Alignment.BottomCenter).padding(bottom = 3.dp), 11f, color = Colors.text3, lines = 1)
        BoxWithConstraints(
            Modifier.fillMaxSize().pointerInput(line, second) {
                awaitEachGesture {
                    val edge = EDGE.toPx()
                    val down = awaitFirstDown()
                    // (the window mustn't scroll away under the finger)
                    down.consume()
                    val wide = size.width - 2 * edge
                    val point = (0..4).filter { !MixCurves.fixed(!second, line, it) }.minBy { abs(down.position.x - edge - it * wide / 4) }
                    fun at(y: Float) {
                        val v = 1 - ((y - edge) / (size.height - 2 * edge)).coerceIn(0f, 1f)
                        // (easy to find again: the filter's middle lets everything through)
                        held = with(held ?: now, point, if (line != 3) v else if (abs(v - 0.5f) < 0.04f) 0f else v * 2 - 1)
                    }
                    at(down.position.y)
                    while (true) {
                        val c = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                        if (!c.pressed) break
                        c.consume()
                        at(c.position.y)
                    }
                    held?.let { done(it) }
                    held = null
                }
            },
        ) {
            val wide = maxWidth - EDGE * 2
            val high = maxHeight - EDGE * 2
            fun down(v: Float) = (1 - v) / (1 - floor)
            Canvas(Modifier.fillMaxSize()) {
                val e = EDGE.toPx()
                val w = size.width - 2 * e
                val h = size.height - 2 * e
                if (line == 3) drawLine(Color.White.copy(alpha = 0.4f), Offset(e, e + h / 2), Offset(e + w, e + h / 2), 1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 5.dp.toPx())))
                for (n in listOf(!second, second)) {
                    val path = Path()
                    (if (n) curves.b else curves.a).all[line].forEachIndexed { i, v -> if (i == 0) path.moveTo(e, e + h * down(v)) else path.lineTo(e + w * i / 4, e + h * down(v)) }
                    drawPath(path, (if (n) SECOND else FIRST).copy(alpha = if (n == second) 1f else 0.4f), style = Stroke((if (n == second) 3 else 2).dp.toPx(), join = StrokeJoin.Round))
                }
            }
            val ink = if (second) SECOND else FIRST
            (if (second) curves.b else curves.a).all[line].forEachIndexed { i, v ->
                val fixed = MixCurves.fixed(!second, line, i)
                val size: Dp = if (fixed) 8.dp else 20.dp
                val knob = Modifier.offset(EDGE + wide * (i / 4f) - size / 2, EDGE + high * down(v) - size / 2).size(size).background(ink, CircleShape)
                if (fixed) Box(knob) else Box(
                    knob.padding(4.dp).background(Color.White, CircleShape).semantics {
                        contentDescription = "${LINES[line].name} of ${(if (second) b else a).title}, ${MOMENTS[i]}"
                        stateDescription = "${(v * 100).roundToInt()} percent"
                        progressBarRangeInfo = ProgressBarRangeInfo(v, floor..1f)
                        setProgress { done(with(now, i, min(max(it, floor), 1f))); true }
                    },
                )
            }
        }
    }
}

private val EDGE = 14.dp
