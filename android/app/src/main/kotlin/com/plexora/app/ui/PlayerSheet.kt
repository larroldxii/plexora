package com.plexora.app.ui

import androidx.compose.animation.core.Easing
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.isUnspecified
import androidx.compose.ui.util.lerp
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.toSize
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.foundation.gestures.awaitTouchSlopOrCancellation
import androidx.compose.foundation.gestures.drag
import androidx.compose.runtime.Stable
import coil3.compose.rememberAsyncImagePainter
import kotlin.math.abs
import kotlin.math.sign
import kotlinx.coroutines.launch
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.round
import com.plexora.app.AppModel
import com.plexora.app.Cover
import com.plexora.core.Track
import com.plexora.core.with
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.map

/* The full-screen player as a sheet (04-now-playing.js): it folds into the player bar and rises back
   out of it, following the finger. What the two share flies between its place in the player and its
   twin in the bar: the cover to the thumbnail, the names to the names, the buttons to the buttons. */

private val EASE_OPEN = CubicBezierEasing(0.6f, 0.05f, 0.55f, 1f)
private val EASE_CLOSE = CubicBezierEasing(0.45f, 0.1f, 0.6f, 1f)
private val EASE_LET_GO = CubicBezierEasing(0.2f, 0.6f, 0.3f, 1f)

private fun part(v: Float) = v.coerceIn(0f, 1f)
private fun smooth(v: Float) = v * v * (3 - 2 * v)

/** A part of the bar: where it is, and its text size or, for the cover, its corners. */
internal class Twin(val at: Rect, val size: Float)

@Stable
internal class PlayerSheet(private val scope: CoroutineScope, private val density: Float, open: Boolean) {
    /** How far into the bar it is: 0 is open, 1 is the bar. */
    var at by mutableFloatStateOf(if (open) 0f else 1f)
        private set

    /** A finger has it. */
    var held by mutableStateOf(false)
        private set

    /** The bar (on the whole window), its corners, and the bottom bar under it. */
    var bar: Rect? = null
    var round = 0f
    var navBar: Rect? = null

    /** How far the small player is pulled into the bottom bar. */
    var sunk by mutableFloatStateOf(0f)

    /** Where the sheet is on the window, and what its parts are measured from. */
    private var origin = Offset.Zero
    private var size = Size.Zero
    private var inner: LayoutCoordinates? = null
    private val mine = HashMap<String, Twin>()
    private val theirs = HashMap<String, Twin>()

    /** The cover shows (no visualizer or lyrics in its place), and the player is in view, not the lists under it. */
    var coverShows = true
    var inView: () -> Boolean = { true }

    private var run: Job? = null
    private var letGo = false

    // (with no bar to go to, it goes down off the screen)
    private val goal: Rect get() = bar?.translate(-origin) ?: Rect(0f, size.height, size.width, size.height)

    fun follow(p: Float) {
        run?.cancel()
        held = true
        at = part(p)
    }

    /** Moved by a finger that went [dy] down. */
    fun by(dy: Float) = follow(at + dy / goal.top.coerceAtLeast(1f))

    /** Let go: on to open, or into the bar, at the pace that's left. */
    fun release(open: Boolean, model: AppModel) {
        held = false
        if (model.playerOpen == open) run = scope.launch { move(if (open) 0f else 1f, settling(open), EASE_LET_GO) }
        else {
            letGo = true
            model.playerOpen = open
        }
    }

    /** Whether a player let go at [speed] (dp per ms, down) goes into the bar. */
    fun closes(speed: Float) = at > 0.3f && speed > -0.2f || speed > 0.45f && at * goal.top > 40 * density

    private fun settling(open: Boolean) = (320 * if (open) at else 1 - at).toInt().coerceAtLeast(140)

    /** Opens or closes it, as the player was asked to. */
    suspend fun go(open: Boolean) {
        val pulled = letGo
        letGo = false
        if (held || at == (if (open) 0f else 1f)) return
        run?.cancel()
        if (pulled) return move(if (open) 0f else 1f, settling(open), EASE_LET_GO)
        // (its first frame is the long one: the clock starts after it)
        if (open) repeat(2) { withFrameNanos { } }
        if (open) move(0f, 270, EASE_OPEN) else move(1f, (300 * (1 - at)).toInt().coerceAtLeast(120), EASE_CLOSE)
    }

    private suspend fun move(to: Float, ms: Int, easing: Easing) = animate(at, to, animationSpec = tween(ms, easing = easing)) { v, _ -> at = v }

    // ---------- how it's drawn ----------

    private fun cut(q: Float) = object : Shape {
        override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
            val g = goal
            val k = part((q - 0.75f) / 0.25f) // (the bar's width and corners, near the bar)
            val early = part(q / 0.75f)
            fun side(bar: Float) = lerp(3 * density.density * early, bar, k)
            val right = size.width - side(if (bar == null) 0f else (size.width - g.right).coerceAtLeast(0f))
            val r = lerp(14 * density.density * early, if (bar == null) 0f else round, k)
            return Outline.Rounded(RoundRect(side(if (bar == null) 0f else g.left), q * g.top, right, lerp(size.height, g.bottom, q), CornerRadius(r)))
        }
    }

    /** The whole player: cut to the sheet. */
    val whole = Modifier.onGloballyPositioned {
        origin = it.positionInRoot()
        size = it.size.toSize()
    }.graphicsLayer {
        clip = at > 0f
        if (clip) shape = cut(at)
    }

    /** The player's own ground gives way to the bar's near it. */
    val ground: Float get() = if (bar == null) 1f else part((0.97f - at) / 0.15f)

    /** What's on the ground: it rides down with the sheet's top edge. */
    val riding = Modifier.graphicsLayer { translationY = at * goal.top }.onGloballyPositioned { inner = it }

    private val fade: Float get() = 1 - smooth(part((at - 0.1f) / 0.45f))

    /** The bar's own parts show once the player's have landed on them. */
    private val landed: Float get() = part((at - 0.86f) / 0.14f).let { it * it }

    /** What has no twin in the bar is gone by halfway; the top bar ([first]) sooner. */
    fun fades(first: Boolean = false, only: () -> Boolean = { true }) = Modifier.graphicsLayer { if (at > 0f && only()) alpha = if (first) minOf(fade, part(1 - at / 0.2f)) else fade }

    val coverFlies: Boolean get() = coverShows && inView() && "cover" in mine && "cover" in theirs

    fun note(id: String, c: LayoutCoordinates, size: Float) {
        val from = inner?.takeIf { it.isAttached && c.isAttached } ?: return
        mine[id] = Twin(from.localBoundingBoxOf(c, false), size)
    }

    fun noteBar(id: String, c: LayoutCoordinates, size: Float) {
        theirs[id] = Twin(Rect(c.positionInRoot(), c.size.toSize()), size)
    }

    fun forget(id: String, bar: Boolean) {
        (if (bar) theirs else mine).remove(id)
    }

    private fun pair(id: String): Pair<Twin, Twin>? = if (!inView()) null else mine[id]?.let { a -> theirs[id]?.let { a to it } }

    /** Where a part that flies has got to: its middle, and its size beside what it was. */
    private fun flown(a: Twin, b: Twin, q: Float): Pair<Offset, Float> {
        val to = b.at.translate(-origin)
        val s = lerp(1f, if (b.size > 0 && a.size > 0) b.size / a.size else to.width / a.at.width.coerceAtLeast(1f), q)
        val middle = lerp(a.at.center, to.center, q)
        // Words keep to the left, buttons are centred.
        return (if (b.size > 0) Offset(lerp(a.at.left, to.left, q) + a.at.width * s / 2, middle.y) else middle) to s
    }

    /** Draws a part of the player where it is on its way: to its own twin, or beside [lead]. */
    fun GraphicsLayerScope.fly(id: String, lead: String?) {
        val q = at
        if (q == 0f) return
        val own = pair(id)
        val (a, b) = own ?: lead?.let(::pair) ?: run {
            alpha = fade
            return
        }
        val me = mine[id]?.at ?: return
        val (c, s) = flown(a, b, q)
        val middle = c + (me.center - a.at.center) * s
        transformOrigin = TransformOrigin(0f, 0f)
        scaleX = s
        scaleY = s
        translationX = middle.x - me.width * s / 2 - me.left
        translationY = middle.y - me.height * s / 2 - me.top - q * goal.top
        alpha = if (own == null) fade else 1 - landed
    }

    /** The song and the buttons in the bar, there only when the sheet isn't over them. */
    val barParts = Modifier.graphicsLayer {
        val q = at
        alpha = (if (q < 1f) landed else 1f) * part(1 - sunk * 2.4f)
    }

    /** The bar's thumbnail, while the cover flies to it. */
    val thumb = Modifier.graphicsLayer { if (at < 1f && coverFlies) alpha = 0f }

    /** The place of the cover, while the flying one is shown for it. */
    val coverPlace = Modifier.graphicsLayer { if (at > 0f) alpha = if (coverFlies) 0f else fade }

    /** The flying cover's place now, its corners, and how much of it is there (it fades into the player's ground at first). */
    fun cover(corner: Float): Triple<Rect, Float, Float>? {
        val q = at
        if (q == 0f || !coverFlies) return null
        val a = mine.getValue("cover").at
        val b = theirs.getValue("cover")
        val r = lerp(lerp(corner, maxOf(corner, 16 * density), part(q / 0.3f)), b.size, q)
        return Triple(lerp(a, b.at.translate(-origin), q), r, smooth(part((q - 0.55f) / 0.4f)))
    }
}

internal val LocalSheet = staticCompositionLocalOf<PlayerSheet?> { null }

/** A part of the player that flies to its twin in the bar, or goes along with [lead]. [size] is that of its words. */
@Composable
internal fun Modifier.flies(id: String, lead: String? = null, size: Float = 0f): Modifier {
    val sheet = LocalSheet.current ?: return this
    return spot(id, size).graphicsLayer { with(sheet) { fly(id, lead) } }
}

/** Tells the sheet where a part of the player is. */
@Composable
internal fun Modifier.spot(id: String, size: Float = 0f): Modifier {
    val sheet = LocalSheet.current ?: return this
    DisposableEffect(sheet, id) { onDispose { sheet.forget(id, false) } }
    return onGloballyPositioned { sheet.note(id, it, size) }
}

/** Tells the sheet where a part of the bar is; for the cover, [size] is its corners. */
@Composable
internal fun Modifier.twin(id: String, size: Float = 0f): Modifier {
    val sheet = LocalSheet.current ?: return this
    DisposableEffect(sheet, id) { onDispose { sheet.forget(id, true) } }
    return onGloballyPositioned { sheet.noteBar(id, it, size) }.then(if (id == "cover") sheet.thumb else Modifier)
}

@Composable
internal fun Modifier.sheetFades(first: Boolean = false): Modifier = LocalSheet.current?.let { then(it.fades(first)) } ?: this

/** The cover on its way between the player and the bar. */
@Composable
internal fun FlyingCover(sheet: PlayerSheet, t: Track, tone: PlayerTone, lay: Lay) {
    if (t.thumb.isEmpty()) return
    val pictures = listOf(200, 1200).map { rememberAsyncImagePainter(Cover(t.thumb, it)) }
    Canvas(Modifier.fillMaxSize()) {
        val (at, corner, full) = sheet.cover(if (lay == Lay.SIDE) 14.dp.toPx() else 0f) ?: return@Canvas
        val path = Path().apply { addRoundRect(RoundRect(at, CornerRadius(corner))) }
        val canvas = drawContext.canvas
        val fading = full < 1f && lay != Lay.SIDE
        if (fading) canvas.saveLayer(at, Paint())
        clipPath(path) {
            drawRect(tone.at(0.2f), at.topLeft, at.size)
            for (p in pictures) {
                val own = p.intrinsicSize
                if (own.isUnspecified || own.width <= 0f || own.height <= 0f) continue
                val s = maxOf(at.width / own.width, at.height / own.height)
                val w = own.width * s
                val h = own.height * s
                translate(at.center.x - w / 2, if (lay == Lay.TALL) at.top else at.center.y - h / 2) { with(p) { draw(Size(w, h)) } }
            }
            val end = Color.Black.copy(alpha = full)
            if (fading) drawRect(
                if (lay == Lay.TALL) Brush.verticalGradient(0.66f to Color.Black, 1f to end, startY = at.top, endY = at.bottom) else Brush.horizontalGradient(0.58f to Color.Black, 1f to end, startX = at.left, endX = at.right),
                at.topLeft, at.size, blendMode = BlendMode.DstIn,
            )
        }
        if (fading) canvas.restore()
    }
}

// ---------- the bar under the finger ----------

private val SPRING = CubicBezierEasing(0.3f, 1.9f, 0.55f, 1f)
private val FLOW = CubicBezierEasing(0.2f, 0.7f, 0.3f, 1f)

/**
 * The player bar under a finger: pulled up, the full-screen player rises out of it. The small one also
 * skips when it's swiped sideways, giving a little, and flows into the bottom bar when it's pulled down.
 */
@Composable
internal fun Modifier.pulled(model: AppModel, sheet: PlayerSheet, small: Boolean, round: Float?): Modifier {
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val side = remember { Animatable(0f) }
    var gone by remember { mutableFloatStateOf(1f) }
    DisposableEffect(sheet) {
        onDispose {
            sheet.bar = null
            sheet.sunk = 0f
        }
    }
    /** How far it is to the middle of the bottom bar, or off the screen, and that bar's size beside this one's. */
    fun flow(): Triple<Float, Float, Float> {
        val r = sheet.bar ?: return Triple(1f, 1f, 1f)
        val b = sheet.navBar ?: return Triple(r.height + 80, 1f, 1f)
        return Triple((b.center.y - r.center.y).coerceAtLeast(40f), b.width / r.width.coerceAtLeast(1f), b.height / r.height.coerceAtLeast(1f))
    }
    return onGloballyPositioned {
        sheet.bar = Rect(it.positionInRoot(), it.size.toSize())
        sheet.round = round ?: (it.size.height / 2f)
    }.pointerInput(small) {
        val speed = VelocityTracker()
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            if (model.player.state.value.track == null) return@awaitEachGesture
            var way = Offset.Zero
            val first = awaitTouchSlopOrCancellation(down.id) { c, _ ->
                way = c.position - down.position
                if (small || -way.y > abs(way.x)) c.consume()
            } ?: return@awaitEachGesture
            val sideways = abs(way.x) > abs(way.y)
            val up = !sideways && way.y < 0
            speed.resetTracking()
            speed.addPointerInputChange(first)
            var moved = Offset.Zero
            val whole = drag(first.id) { c ->
                speed.addPointerInputChange(c)
                moved = c.position - first.position
                c.consume()
                if (sideways) scope.launch { side.snapTo(sign(moved.x) * minOf(28.dp.toPx(), abs(moved.x) * 0.22f)) }
                else if (up) sheet.bar?.let { sheet.follow((it.top + moved.y) / it.top.coerceAtLeast(1f)) }
                else sheet.sunk = part(moved.y / flow().first)
            }
            val v = speed.calculateVelocity().let { Offset(it.x, it.y) / density / 1000f }
            when {
                sideways -> {
                    val dx = moved.x / density
                    if (whole && (abs(dx) > 90 || abs(v.x) > 0.5f && abs(dx) > 30 && sign(v.x) == sign(dx))) {
                        haptic.performHapticFeedback(HapticFeedbackType.ContextClick)
                        if (dx < 0) model.player.next() else model.player.back()
                    }
                    scope.launch { side.animateTo(0f, tween(380, easing = SPRING)) }
                }
                up -> if (sheet.held) sheet.release(v.y < -0.4f || sheet.at < 0.7f && v.y < 0.3f, model)
                else -> scope.launch {
                    if (sheet.sunk < 0.45f) return@launch animate(sheet.sunk, 0f, animationSpec = tween(240, easing = FLOW)) { x, _ -> sheet.sunk = x }
                    animate(sheet.sunk, 1f, animationSpec = tween(180, easing = FLOW)) { x, _ -> sheet.sunk = x }
                    animate(1f, 0f, animationSpec = tween(120)) { x, _ -> gone = x }
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    model.putAway()
                    sheet.sunk = 0f
                    gone = 1f
                }
            }
        }
    }.graphicsLayer {
        translationX = side.value
        val p = sheet.sunk
        if (p == 0f) return@graphicsLayer
        val (far, wide, high) = flow()
        val k = 1 - (1 - p) * (1 - p)
        translationY = p * far
        scaleX = 1 + (wide - 1) * k
        scaleY = 1 + (high - 1) * k
        alpha = if (sheet.navBar == null) 1 - p else gone
    }
}
