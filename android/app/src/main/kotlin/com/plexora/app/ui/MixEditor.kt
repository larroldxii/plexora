package com.plexora.app.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.horizontalDrag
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
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import androidx.compose.ui.input.pointer.positionChange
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
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.plexora.app.AppModel
import com.plexora.core.Handover
import com.plexora.core.MixAsk
import com.plexora.core.MixCurves
import com.plexora.core.MixWave
import com.plexora.core.Track
import com.plexora.core.instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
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
internal fun MixTimeline(model: AppModel, a: Track, b: Track, ask: MixAsk, plan: Handover, between: (MixAsk) -> Handover?, pick: (MixAsk) -> Unit) {
    val waves by produceState<Pair<MixWave?, MixWave?>>(null to null, a.key, b.key) {
        value = withContext(Dispatchers.IO) { model.player.mixWave(a.key) to model.player.mixWave(b.key) }
    }
    val most = max(floor(plan.most).toInt(), 1)
    // What's being dragged: 0 and 1 are the songs, 2 is the mix's end.
    var held by remember { mutableIntStateOf(-1) }
    // Where the mix starts in each song, and its length, as drawn: with the finger, and from there to the beat it falls on.
    val outAt = remember { Animatable(plan.outAt.toFloat()) }
    val inAt = remember { Animatable(plan.inAt.toFloat()) }
    val length = remember { Animatable(plan.secs.toFloat()) }
    val drawn = listOf(outAt, inAt, length)
    val real = listOf(plan.outAt.toFloat(), plan.inAt.toFloat(), plan.secs.toFloat())
    for (i in drawn.indices) LaunchedEffect(real[i], held == i) { if (held != i) drawn[i].animateTo(real[i], tween(160)) }

    /** With one of them at [to]. The others stay as they are now, rather than being worked out anew. */
    fun moved(what: Int, to: Double) = when (what) {
        0, 1 -> ask.copy(
            out = if (what == 0) max(to, 0.0) else ask.out ?: plan.outAt,
            into = if (what == 1) max(to, 0.0) else ask.into ?: plan.inAt,
            beats = if (ask.beats > 0 || ask.style.instant) ask.beats else max((plan.secs / plan.beat).roundToInt(), 1),
        )
        else -> ask.copy(beats = (to / plan.beat).roundToInt().coerceIn(1, most))
    }

    // (the gesture goes on through recompositions)
    val move by rememberUpdatedState { what: Int, to: Float -> pick(moved(what, to.toDouble())) }
    // As far as it can go: beyond that it stays behind.
    val reach by rememberUpdatedState { what: Int, to: Float ->
        if (what == 2) to.coerceIn(plan.beat.toFloat(), (most * plan.beat).toFloat())
        else {
            val at = between(moved(what, to.toDouble()))?.let { if (what == 0) it.outAt else it.inAt }?.toFloat() ?: to
            if (abs(at - to) > 1f) at else to
        }
    }
    val instant by rememberUpdatedState(ask.style.instant)
    val scope = rememberCoroutineScope()

    /** For those who can't drag: a beat at a time. */
    fun Modifier.steps(what: Int, about: String, state: String) = semantics {
        contentDescription = about
        stateDescription = state
        progressBarRangeInfo = ProgressBarRangeInfo(0f, -1f..1f)
        setProgress { if (it != 0f) move(what, real[what] + (if ((it > 0) == (what == 2)) 1 else -1) * plan.beat.toFloat()); it != 0f }
    }

    BoxWithConstraints(
        Modifier.padding(top = 12.dp).fillMaxWidth().height(148.dp).clip(RoundedCornerShape(12.dp)).background(PIT).border(1.dp, Colors.line, RoundedCornerShape(12.dp))
            // (a swipe from the screen's side goes back otherwise)
            .systemGestureExclusion()
            // All of it here, on what stays in place: something that moves with the finger can't tell how far that went.
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    val pps = size.width / SHOWN
                    val what = when {
                        !instant && abs(down.position.x - (BEFORE + length.value) * pps) < 24.dp.toPx() -> 2
                        down.position.y < size.height / 2 -> 0
                        else -> 1
                    }
                    // (up and down scrolls the window)
                    var far = 0f
                    val start = awaitHorizontalTouchSlopOrCancellation(down.id) { c, over -> c.consume(); far = over } ?: return@awaitEachGesture
                    held = what
                    val from = drawn[what].value
                    var to = from
                    fun go() {
                        to = reach(what, from + far / pps * if (what == 2) 1 else -1)
                        scope.launch { drawn[what].snapTo(to) }
                    }
                    go()
                    val whole = horizontalDrag(start.id) { c ->
                        far += c.positionChange().x
                        c.consume()
                        go()
                    }
                    if (whole) move(what, to)
                    held = -1
                }
            },
    ) {
        val wide = maxWidth
        val second = wide / SHOWN
        val line = Colors.line
        Canvas(Modifier.fillMaxSize()) {
            val pps = size.width / SHOWN
            val x0 = BEFORE * pps
            val secs = length.value
            drawRect(Color.White.copy(alpha = 0.09f), Offset(x0, 0f), Size(secs * pps, size.height))
            drawLine(line, Offset(0f, size.height / 2), Offset(size.width, size.height / 2), 1.dp.toPx())
            // Each bar is always of the same moment of its song, and moves along with it.
            val bar = 3.dp.toPx() / pps
            for (row in 0..1) {
                val mid = size.height * if (row == 0) 0.25f else 0.75f
                val start = (if (row == 0) outAt else inAt).value
                var k = max(floor((start - BEFORE) / bar).toInt(), 0)
                while (true) {
                    val t = (k * bar - start).let { if (row == 0 && it > 0) it / plan.rate.toFloat() else it }
                    val x = x0 + t * pps
                    if (x > size.width) break
                    val high = max(loud(if (row == 0) waves.first else waves.second, (k * bar).toDouble(), ((k + 1) * bar).toDouble()) * size.height * 0.2f, 1f)
                    val on = if (row == 0) t < secs else t >= 0
                    drawRect((if (row == 0) FIRST else SECOND).copy(alpha = if (on) 1f else 0.28f), Offset(x, mid - high), Size(2.dp.toPx(), high * 2))
                    k++
                }
            }
            drawLine(Color.White.copy(alpha = 0.7f), Offset(x0, 0f), Offset(x0, size.height), 2.dp.toPx())
        }
        for ((i, t) in listOf(a, b).withIndex()) {
            val about = if (i == 0) "Where the mix starts in ${t.title}" else "Where ${t.title} starts from"
            Box(Modifier.offset(y = 74.dp * i).fillMaxWidth().height(74.dp).steps(i, about, time(if (i == 0) plan.outAt else plan.inAt))) {
                Box(Modifier.padding(start = 8.dp, top = 5.dp).widthIn(max = wide * 0.6f).clip(RoundedCornerShape(6.dp)).background(Color.Black.copy(alpha = 0.62f)).padding(horizontal = 7.dp, vertical = 1.dp)) {
                    Words(t.title, Modifier.clearAndSetSemantics {}, 11.5f, 600, if (i == 0) Color(0xFFA9C6FF) else Color(0xFFFFD19B), 1)
                }
            }
        }
        if (!ask.style.instant) Box(
            Modifier.offset { IntOffset((second * (BEFORE + length.value) - 18.dp).roundToPx(), 0) }.width(36.dp).fillMaxHeight()
                .steps(2, "How long the mix is", "${(plan.secs / plan.beat).roundToInt()} beats"),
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
                    val wide = size.width - 2 * edge
                    val high = size.height - 2 * edge
                    val low = if (line == 3) -1f else 0f
                    val down = awaitFirstDown()
                    val values = (if (second) now.b else now.a).all[line]
                    fun spot(i: Int) = Offset(edge + wide * i / 4, edge + high * (1 - values[i]) / (1 - low))
                    // (only by a point: anywhere else the window scrolls)
                    val point = (0..4).filter { !MixCurves.fixed(!second, line, it) }.minBy { (down.position - spot(it)).getDistance() }
                    if ((down.position - spot(point)).getDistance() > 32.dp.toPx()) return@awaitEachGesture
                    down.consume()
                    while (true) {
                        val c = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                        if (!c.pressed) break
                        c.consume()
                        val v = (values[point] - (c.position.y - down.position.y) / high * (1 - low)).coerceIn(low, 1f)
                        // (easy to find again: the filter's middle lets everything through)
                        if (held != null || abs(c.position.y - down.position.y) > 2.dp.toPx()) held = with(now, point, if (line == 3 && abs(v) < 0.08f) 0f else v)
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
