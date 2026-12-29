package com.plexora.app.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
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
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.plexora.app.AppModel
import com.plexora.core.Handover
import com.plexora.core.MixAsk
import com.plexora.core.MixCurves
import com.plexora.core.MixStyle
import com.plexora.core.MixWave
import com.plexora.core.Track
import com.plexora.core.instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

// A transition made by hand (the same in mixPanel of ui/js/10-playlists.js): the two songs drawn as
// they're heard, one above the other, to be dragged to where they meet. On them, what's heard of each
// during the mix, as lines to draw; and as it plays, a line that goes along.

private val FIRST = Color(0xFF5B93FF)
private val SECOND = Color(0xFFFFB35C)

/** The mix takes this much of the width, after this much of the song before it. */
private const val PART = 0.7f
private const val AHEAD = 0.17f

/** A shorter mix isn't drawn any wider, in seconds. */
private const val LEAST = 4f

/** It plays from at least this long before the mix: the next song has to be ready by then. */
private const val SOON = 2.5f
private val TOP = 14.dp
private val ROW = 104.dp
private val GAP = 32.dp
private val FOOT = 34.dp
private val HIGH = TOP + ROW * 2 + GAP + FOOT

/** What can be drawn: a line's name, what it is at its top and at its bottom, and its colour. */
internal enum class MixLine(val title: String, val top: String, val low: String, val color: Color) {
    VOLUME("Volume", "all of it", "silent", Color(0xFF6FD6FF)),
    BASS("Bass", "all of it", "none", Color(0xFFFFD84D)),
    TREBLE("Treble", "all of it", "none", Color(0xFFB6F27A)),
    FILTER("Filter", "only the high notes", "only the low notes", Color(0xFFE9A2FF));

    val floor: Float get() = if (this == FILTER) -1f else 0f
}
private val MOMENTS = listOf("at the start", "a quarter in", "halfway", "three quarters in", "at the end")

/** How loud a song is from one time to another, 0 to 1. */
private fun loud(w: MixWave?, from: Double, to: Double): Float {
    if (from < 0) return 0f
    if (w == null) return 0.3f
    val (x, at) = if (from >= w.tailAt) w.tail to w.tailAt else w.head to 0.0
    val i = (from - at) * MixWave.A_SECOND
    val k = i.toInt()
    // (drawn finer than it's known, it goes evenly from one to the next)
    if (to - from < 1 / MixWave.A_SECOND) return (x.getOrElse(k) { 0 } + (x.getOrElse(k + 1) { 0 } - x.getOrElse(k) { 0 }) * (i - k).toFloat()) / 255f
    var v = 0
    for (n in k..((to - at) * MixWave.A_SECOND).toInt()) v = max(v, x.getOrElse(n) { 0 })
    return v / 255f
}

private fun time(s: Double) = "${s.toInt() / 60}:${"${s.toInt() % 60}".padStart(2, '0')}"

/** So many beats, in bars when it comes to that. */
private fun bars(beats: Int) = if (beats % 4 != 0) "$beats beat${if (beats == 1) "" else "s"}" else "${beats / 4} bar${if (beats == 4) "" else "s"}"

/** How far into the mix it's playing, in seconds, or null when it isn't. */
private fun playing(model: AppModel, a: Track, b: Track, plan: Handover): Float? {
    val s = model.player.state.value
    if (!s.playing || s.cast != null) return null
    val at = model.player.positionMs / 1000.0
    return when (s.track?.key) {
        a.key -> (at - plan.outAt).let { if (it > 0) it / plan.rate else it }.toFloat()
        b.key -> if (s.queue.items.getOrNull(s.queue.index - 1)?.track?.key == a.key) (at - plan.inAt).toFloat() else null
        else -> null
    }
}

/**
 * Where the two songs meet, for how long, and what's heard of each. The core has them meet on the beat
 * nearest to where they're put. Without a [plan] (they haven't been listened to) only the lines are there.
 */
@Composable
internal fun MixTimeline(
    model: AppModel, a: Track, b: Track, ask: MixAsk, plan: Handover?, curves: MixCurves, line: MixLine, show: Int,
    between: (MixAsk) -> Handover?, pick: (MixAsk) -> Unit, hear: (Float) -> Unit,
) {
    val waves by produceState<Pair<MixWave?, MixWave?>>(null to null, a.key, b.key, plan == null) {
        value = withContext(Dispatchers.IO) { model.player.mixWave(a.key) to model.player.mixWave(b.key) }
    }
    val known = plan != null
    val how = plan ?: Handover(MixStyle.FADE, 0.0, 0.0, 12.0, 1.0, most = 24.0)
    val most = max(floor(how.most).toInt(), 1)
    // What's being dragged: 0 and 1 are the songs, 2 is the mix's end.
    var held by remember { mutableIntStateOf(-1) }
    var drawing by remember { mutableStateOf<MixCurves?>(null) }
    // Where the mix starts in each song, and its length, as drawn: with the finger, and from there to the beat it falls on.
    val outAt = remember(known) { Animatable(how.outAt.toFloat()) }
    val inAt = remember(known) { Animatable(how.inAt.toFloat()) }
    val length = remember(known) { Animatable(how.secs.toFloat()) }
    val drawn = listOf(outAt, inAt, length)
    val real = listOf(how.outAt.toFloat(), how.inAt.toFloat(), how.secs.toFloat())
    for (i in drawn.indices) LaunchedEffect(known, real[i], held == i) { if (held != i) drawn[i].animateTo(real[i], tween(200)) }
    // How many seconds are drawn: the mix always takes as much of the width, once its end is let go.
    val wanted = max(how.secs.toFloat(), LEAST) / PART
    val shown = remember(known) { Animatable(wanted) }
    LaunchedEffect(known, wanted, held == 2) { if (held != 2) shown.animateTo(wanted, tween(200)) }

    /** With one of them at [to]. The others stay as they are now, rather than being worked out anew. */
    fun moved(what: Int, to: Double) = when (what) {
        0, 1 -> ask.copy(
            out = if (what == 0) max(to, 0.0) else ask.out ?: how.outAt,
            into = if (what == 1) max(to, 0.0) else ask.into ?: how.inAt,
            beats = if (ask.beats > 0 || ask.style.instant) ask.beats else max((how.secs / how.beat).roundToInt(), 1),
        )
        else -> ask.copy(beats = (to / how.beat).roundToInt().coerceIn(1, most))
    }

    // (the gesture goes on through recompositions)
    val move by rememberUpdatedState { what: Int, to: Float -> pick(moved(what, to.toDouble())) }
    // As far as it can go: beyond that it stays behind.
    val reach by rememberUpdatedState { what: Int, to: Float ->
        if (what == 2) to.coerceIn(how.beat.toFloat(), min(most * how.beat.toFloat(), shown.value * (1 - AHEAD - 0.02f)).coerceAtLeast(how.beat.toFloat()))
        else {
            val at = between(moved(what, to.toDouble()))?.let { if (what == 0) it.outAt else it.inAt }?.toFloat() ?: to
            if (abs(at - to) > 1f) at else to
        }
    }
    val instant by rememberUpdatedState(ask.style.instant)
    val now by rememberUpdatedState(curves)
    val draw by rememberUpdatedState { to: MixCurves -> pick(ask.copy(style = MixStyle.OWN, curves = to)) }
    val scope = rememberCoroutineScope()

    // It plays: the line that goes along.
    val state by model.player.state.collectAsState()
    var at by remember { mutableStateOf<Float?>(null) }
    val readying by model.player.readying.collectAsState()
    // It was started here: it stops where what's drawn ends.
    var trying by remember { mutableStateOf(false) }
    LaunchedEffect(state.playing, readying) { if (!state.playing && !readying) trying = false }
    DisposableEffect(Unit) { onDispose { if (model.player.readying.value) model.player.hush() } }
    LaunchedEffect(state.playing, plan) {
        // The player only says a few times a second where it is, and when one song goes into the other a
        // little too early: the line goes on by the clock, and is led to where the player is.
        var line: Float? = null
        var said = Float.NaN
        var saidAt = 0L
        var last = System.nanoTime()
        at = null
        while (plan != null && state.playing) {
            val t = playing(model, a, b, plan)
            val now = System.nanoTime()
            val by = (now - last) / 1e9f
            last = now
            val was = line
            line = when {
                t == null -> null
                was == null || abs(t - was) > 1 -> t
                t != said -> max(was, was + by + (t - was - by) * 0.25f)
                now - saidAt > 800_000_000L -> was
                else -> was + by
            }
            if (t != null && t != said) {
                said = t
                saidAt = now
            }
            if (trying && line != null && line > shown.value * (1 - AHEAD)) {
                trying = false
                model.player.hush()
            }
            at = line?.takeIf { it > -shown.value * AHEAD - (if (trying) 5 else 0) && it < shown.value * (1 - AHEAD) }
            delay(8)
        }
    }

    /** For those who can't drag: a beat at a time. */
    fun Modifier.steps(what: Int, about: String, state: String) = if (!known) this else semantics {
        contentDescription = about
        stateDescription = state
        progressBarRangeInfo = ProgressBarRangeInfo(0f, -1f..1f)
        setProgress { if (it != 0f) move(what, real[what] + (if ((it > 0) == (what == 2)) 1 else -1) * how.beat.toFloat()); it != 0f }
    }

    fun with(c: MixCurves, second: Boolean, point: Int, to: Float): MixCurves {
        val v = (to * 100).roundToInt() / 100f
        return if (second) c.copy(b = c.b.with(line.ordinal, point, v)) else c.copy(a = c.a.with(line.ordinal, point, v))
    }

    val view = remember { BringIntoViewRequester() }
    LaunchedEffect(show) { if (show > 0) view.bringIntoView() }
    val pen = line
    var lengths by remember { mutableStateOf(false) }
    BoxWithConstraints(
        Modifier.bringIntoViewRequester(view).padding(vertical = 6.dp).fillMaxWidth().height(HIGH).clip(RoundedCornerShape(12.dp))
            // (a swipe from the screen's side goes back otherwise)
            .systemGestureExclusion()
            // All of it here, on what stays in place: something that moves with the finger can't tell how far that went.
            .pointerInput(pen, known) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    val p = down.position
                    val pps = size.width / shown.value
                    val x0 = size.width * AHEAD
                    if (!instant) {
                        // A point of a line, up and down.
                        val wide = length.value * pps
                        val spots = (0..1).flatMap { row -> (0..4).filter { !MixCurves.fixed(row == 0, pen.ordinal, it) }.map { row to it } }
                        fun value(s: Pair<Int, Int>) = (if (s.first == 0) now.a else now.b).all[pen.ordinal][s.second]
                        fun spot(s: Pair<Int, Int>) = Offset(x0 + wide * s.second / 4, (TOP + (ROW + GAP) * s.first).toPx() + ROW.toPx() * (1 - value(s)) / (1 - pen.floor))
                        val near = spots.minBy { (p - spot(it)).getDistance() }
                        if ((p - spot(near)).getDistance() < 24.dp.toPx()) {
                            down.consume()
                            val from = value(near)
                            while (true) {
                                val c = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                                if (!c.pressed) break
                                c.consume()
                                val v = (from - (c.position.y - p.y) / ROW.toPx() * (1 - pen.floor)).coerceIn(pen.floor, 1f)
                                // (easy to find again: the filter's middle lets everything through)
                                if (drawing != null || abs(c.position.y - p.y) > 2.dp.toPx()) drawing = with(now, near.first == 1, near.second, if (pen == MixLine.FILTER && abs(v) < 0.08f) 0f else v)
                            }
                            drawing?.let { draw(it) }
                            drawing = null
                            return@awaitEachGesture
                        }
                    }
                    if (!known) return@awaitEachGesture
                    val what = when {
                        !instant && abs(p.x - x0 - length.value * pps) < 24.dp.toPx() -> 2
                        p.y < (TOP + ROW + GAP / 2).toPx() -> 0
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
        val heard = drawing ?: curves
        val pit = Colors.raised
        Canvas(Modifier.fillMaxSize()) {
            val pps = size.width / shown.value
            val x0 = size.width * AHEAD
            val before = shown.value * AHEAD
            val secs = length.value
            val x1 = x0 + secs * pps
            fun top(row: Int) = (TOP + (ROW + GAP) * row).toPx()
            val high = ROW.toPx()
            // The mix, with its beats.
            val foot = size.height - 12.dp.toPx()
            drawRoundRect(pit, Offset(x0, 0f), Size(x1 - x0, foot), CornerRadius(10.dp.toPx()))
            if (known && !ask.style.instant) for (k in 1 until (secs / how.beat + 0.01).toInt() step 2) {
                drawRect(Color.White.copy(alpha = 0.045f), Offset(x0 + (k * how.beat * pps).toFloat(), 0f), Size((how.beat * pps).toFloat(), foot))
            }
            // Each bar is always of the same moment of its song, and moves along with it.
            val bar = 3.dp.toPx() / pps
            if (known) for (row in 0..1) {
                val mid = top(row) + high / 2
                val start = (if (row == 0) outAt else inAt).value
                var k = max(floor((start - before) / bar).toInt(), 0)
                while (true) {
                    val t = (k * bar - start).let { if (row == 0 && it > 0) it / how.rate.toFloat() else it }
                    val x = x0 + t * pps
                    if (x > size.width) break
                    val h = max(loud(if (row == 0) waves.first else waves.second, (k * bar).toDouble(), ((k + 1) * bar).toDouble()) * high * 0.4f, 1f)
                    val on = if (row == 0) t < secs else t >= 0
                    drawRect((if (row == 0) FIRST else SECOND).copy(alpha = if (on) 0.85f else 0.25f), Offset(x, mid - h), Size(2.dp.toPx(), h * 2))
                    k++
                }
            }
            if (ask.style.instant) drawLine(Color.White.copy(alpha = 0.7f), Offset(x0, 0f), Offset(x0, foot), 2.dp.toPx())
            // The lines: the one being drawn over the others.
            else for (l in MixLine.entries.sortedBy { it == pen }) for (row in 0..1) {
                val v = (if (row == 0) heard.a else heard.b).all[l.ordinal]
                if (l != pen && v.all { it == if (l == MixLine.FILTER) 0f else 1f }) continue
                val path = Path()
                v.forEachIndexed { i, y ->
                    val spot = Offset(x0 + (x1 - x0) * i / 4, top(row) + high * (1 - y) / (1 - l.floor))
                    if (i == 0) path.moveTo(spot.x, spot.y) else path.lineTo(spot.x, spot.y)
                }
                if (l == pen) drawPath(path, Color.Black.copy(alpha = 0.55f), style = Stroke(6.dp.toPx(), join = StrokeJoin.Round))
                drawPath(path, l.color.copy(alpha = if (l == pen) 1f else 0.45f), style = Stroke((if (l == pen) 2.5f else 1.5f).dp.toPx(), join = StrokeJoin.Round))
            }
        }
        for ((i, t) in listOf(a, b).withIndex()) {
            val about = if (i == 0) "Where the mix starts in ${t.title}" else "Where ${t.title} starts from"
            Box(Modifier.offset(y = TOP + (ROW + GAP) * i).fillMaxWidth().height(ROW).steps(i, about, time(if (i == 0) how.outAt else how.inAt)))
        }
        fun x(part: Float) = wide * (AHEAD + length.value / shown.value * part)
        if (!ask.style.instant) {
            if (known) Box(
                Modifier.offset { IntOffset((x(1f) - 12.dp).roundToPx(), (TOP + ROW + GAP / 2 - 20.dp).roundToPx()) }.size(24.dp, 40.dp).steps(2, "How long the mix is", bars((how.secs / how.beat).roundToInt())),
                Alignment.Center,
            ) { Box(Modifier.size(8.dp, 32.dp).shadow(3.dp, CircleShape).background(Color(0xFFC9CDD6), CircleShape)) }
            for (row in 0..1) (if (row == 0) heard.a else heard.b).all[pen.ordinal].forEachIndexed { i, v ->
                val fixed = MixCurves.fixed(row == 0, pen.ordinal, i)
                val size = if (fixed) 7.dp else 18.dp
                val knob = Modifier.offset { IntOffset((x(i / 4f) - size / 2).roundToPx(), (TOP + (ROW + GAP) * row + ROW * ((1 - v) / (1 - pen.floor)) - size / 2).roundToPx()) }.size(size)
                if (fixed) Box(knob.background(pen.color, CircleShape)) else Box(
                    knob.shadow(3.dp, CircleShape).background(pen.color, CircleShape).padding(3.5.dp).background(Color(0xFF16171A), CircleShape).semantics {
                        contentDescription = "${pen.title} of ${(if (row == 0) a else b).title}, ${MOMENTS[i]}"
                        stateDescription = "${(v * 100).roundToInt()} percent"
                        progressBarRangeInfo = ProgressBarRangeInfo(v, pen.floor..1f)
                        setProgress { draw(with(now, row == 1, i, min(max(it, pen.floor), 1f))); true }
                    },
                )
            }
        }
        // (until it comes to what's drawn, it waits at the side)
        at?.let { t ->
            Box(Modifier.offset { IntOffset(((wide * AHEAD + wide * (t / shown.value)).coerceAtLeast(1.dp) - 1.dp).roundToPx(), 0) }.size(2.5.dp, HIGH - 6.dp).background(Color.White, CircleShape).semantics { contentDescription = "Playing" })
        }
        val on = at != null || trying && (state.playing || readying)
        if (known) Box(
            Modifier.offset(wide * (AHEAD + PART / 2) - 25.dp, TOP + ROW + GAP / 2 - 18.dp).size(50.dp, 36.dp).shadow(4.dp, RoundedCornerShape(12.dp)).background(Color(0xFF3A3D44), RoundedCornerShape(12.dp))
                .clickable(role = Role.Button) {
                    if (on) model.player.hush() else {
                        trying = true
                        hear(max(shown.value * AHEAD, SOON))
                    }
                }.semantics { contentDescription = if (on) "Stop" else "Hear it" },
            Alignment.Center,
        ) { if (readying) CircularProgressIndicator(Modifier.size(18.dp), Color.White, 2.dp) else Icon(if (on) Icons.Stop else Icons.Play, null, Modifier.size(if (on) 24.dp else 18.dp), Color.White) }
        if (known && !ask.style.instant) Row(
            Modifier.align(Alignment.BottomStart).offset(x = wide * (AHEAD + PART / 2) - 65.dp).width(130.dp).height(28.dp), Arrangement.Center,
        ) {
            Row(
                Modifier.height(28.dp).clip(CircleShape).background(Color(0xFF3A3D44)).clickable(role = Role.Button) { lengths = true }.semantics(mergeDescendants = true) { contentDescription = "Length" }.padding(start = 13.dp, end = 8.dp),
                Arrangement.spacedBy(3.dp), Alignment.CenterVertically,
            ) {
                Words(bars(((if (held == 2) length.value.toDouble() else how.secs) / how.beat).roundToInt()), size = 12.5f, weight = 600, color = Color.White, lines = 1)
                Icon(Icons.Down, null, Modifier.size(15.dp), Color.White)
            }
        }
    }
    if (lengths) Menu("Length", "How long both songs play", MixAsk.LENGTHS.map { (beats, name) ->
        MenuItem(if (ask.beats == beats) Icons.Check else Icons.Mix, name, about = if (beats == 0) "What suits the two songs" else bars(beats)) { pick(ask.copy(beats = beats)) }
    }, { lengths = false })
}
