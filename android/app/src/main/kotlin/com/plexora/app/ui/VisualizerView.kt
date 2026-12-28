package com.plexora.app.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.togetherWith
import android.graphics.Color as AndroidColor
import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.withInfiniteAnimationFrameNanos
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.FrameRateCategory
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.preferredFrameRate
import androidx.compose.ui.unit.dp
import com.plexora.app.AppModel
import com.plexora.app.Cover
import com.plexora.app.player.PlayerState
import com.plexora.core.Spectrum
import com.plexora.core.Track
import kotlin.math.max

/** Draws what's heard over the whole player, round [place]: where the cover was. */
@Composable
fun Visualizer(model: AppModel, state: PlayerState, t: Track, visual: Visual, place: Rect?, turn: Int, modifier: Modifier) = AnimatedContent(visual, modifier, {
    // The old one goes a little to the side as the next comes in from the other.
    (slideInHorizontally(slide()) { (it * 0.3f * turn).toInt() } + fadeIn(slide())) togetherWith (slideOutHorizontally(slide()) { (it * -0.3f * turn).toInt() } + fadeOut(slide()))
}, label = "visualizer") { Drawn(model, state, t, it, place) }

private fun <T> slide() = tween<T>(320, easing = CubicBezierEasing(0.2f, 0.8f, 0.2f, 1f))

@Composable
private fun Drawn(model: AppModel, state: PlayerState, t: Track, visual: Visual, place: Rect?) {
    val listener = model.player.listener
    val cover = coverTones(LocalContext.current, t.thumb)
    val tones = remember(cover, model.visualColor) { model.visualColor?.let { Tones.of(AndroidColor.parseColor(it)) } ?: cover }
    val drawing = remember(visual) { Drawing(visual) }
    val sound = remember { FloatArray(Spectrum.SIZE) }
    var frame by remember { mutableLongStateOf(SystemClock.uptimeMillis()) }
    LaunchedEffect(drawing) {
        while (true) withInfiniteAnimationFrameNanos {
            // As often as the screen shows a picture, but the layered ones 60 times a second.
            val ms = it / 1_000_000
            if (!visual.layered || ms - frame !in 0..13) frame = ms
        }
    }
    val name = remember { Animatable(0f) }
    LaunchedEffect(visual) {
        name.snapTo(1f)
        name.animateTo(0f, tween(900, 1100))
    }
    Box(Modifier.fillMaxSize()) {
        Canvas(Modifier.fillMaxSize().preferredFrameRate(if (visual.layered) FrameRateCategory.Normal else FrameRateCategory.High).graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }) {
            val ms = frame
            val p = place ?: return@Canvas
            listener.hear(sound)
            val total = max(1, model.player.durationMs)
            drawing.draw(
                drawContext.canvas.nativeCanvas, size.width.toInt(), size.height.toInt(),
                Box(p.center.x, p.center.y, max(40f, p.width * 0.48f), max(40f, p.height * 0.46f)), density, ms, sound, listener.tape.rate,
                SongAt(t.key, (model.player.positionMs.toFloat() / total).coerceIn(0f, 1f), state.playing), tones,
            )
            // It fades towards the words and buttons beside it, or below it.
            if (p.width < size.width * 0.9f) return@Canvas drawRect(Brush.horizontalGradient(0.46f to Color.Black, 0.74f to Color.Black.copy(alpha = 0.35f)), blendMode = BlendMode.DstIn)
            val end = (p.bottom / size.height).coerceIn(0.1f, 0.98f)
            drawRect(Brush.verticalGradient(end - 0.03f to Color.Black, (end + 0.1f).coerceAtMost(1f) to Color.Transparent), blendMode = BlendMode.DstIn)
        }
        place?.let { p ->
            Words(
                visual.title,
                Modifier.layout { m, c ->
                    val one = m.measure(c.copy(minWidth = 0, minHeight = 0))
                    layout(one.width, one.height) { one.place(p.center.x.toInt() - one.width / 2, 120.dp.roundToPx()) }
                }.graphicsLayer { alpha = name.value }.clip(CircleShape).background(Color.Black.copy(alpha = 0.55f)).padding(horizontal = 16.dp, vertical = 7.dp),
                14f, 600, Color.White, 1,
            )
        }
    }
}

/** Every visualizer, the cover, and their colour. */
@Composable
fun VisualMenu(model: AppModel, onClose: () -> Unit) {
    var coloring by remember { mutableStateOf(false) }
    if (coloring) return ColorDialog("Visualizer colour", model.visualColor ?: "#4a84f5", onClose, "Match the cover", { model.colorVisuals(null) }) { model.colorVisuals(it) }
    val own = model.visualColor != null
    val items = buildList {
        add(MenuItem(if (model.visual == null) Icons.Check else Icons.Image, "Cover") { model.show(null) })
        for (v in Visual.entries) {
            if (v.kind.isNotEmpty()) add(menuHead(v.kind))
            add(MenuItem(if (model.visual == v) Icons.Check else Icons.Pulse, v.title) { model.show(v) })
        }
        add(MenuLine)
        add(MenuItem(if (own) Icons.Image else Icons.Check, "Colour from the cover") { model.colorVisuals(null) })
        add(MenuItem(if (own) Icons.Check else Icons.Edit, if (own) "Your colour (change…)" else "Choose a colour…", stays = true) { coloring = true })
    }
    Menu("Visualizers", "", items, { if (!coloring) onClose() })
}
