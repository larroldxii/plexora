package com.plexora.app.ui

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.background
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.layout
import android.graphics.Color as AndroidColor
import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.withInfiniteAnimationFrameNanos
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import com.plexora.app.AppModel
import com.plexora.app.player.PlayerState
import com.plexora.core.Spectrum
import com.plexora.core.Track
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.max

/** Draws what's heard over the whole player, round [place]: where the cover was. */
@Composable
fun Visualizer(model: AppModel, state: PlayerState, t: Track, visual: Visual, place: Rect?, modifier: Modifier) {
    val listener = model.player.listener
    val cover = coverTones(LocalContext.current, t.thumb)
    val tones = remember(cover, model.visualColor) { model.visualColor?.let { Tones.of(AndroidColor.parseColor(it)) } ?: cover }
    val drawing = remember(visual) { Drawing(visual) }
    val sound = remember { FloatArray(Spectrum.SIZE) }
    var frame by remember { mutableLongStateOf(SystemClock.uptimeMillis()) }
    LaunchedEffect(drawing) {
        while (true) withInfiniteAnimationFrameNanos {
            // (60 a second is plenty, and how the drawings are timed)
            val ms = it / 1_000_000
            if (ms - frame !in 0..13) frame = ms
        }
    }
    val name = remember { Animatable(0f) }
    LaunchedEffect(visual) {
        name.snapTo(1f)
        name.animateTo(0f, tween(900, 1100))
    }
    Box(modifier) {
        Canvas(Modifier.fillMaxSize().graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }) {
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

/** Follows a finger that drags it, and tells which way it was let go: [onSide] gets 1 to the left, for the next. */
@Composable
fun Modifier.swipes(onSide: (Int) -> Unit, onDown: (() -> Unit)? = null, onUp: (() -> Unit)? = null): Modifier {
    val sideways by rememberUpdatedState(onSide)
    val down by rememberUpdatedState(onDown)
    val up by rememberUpdatedState(onUp)
    val scope = rememberCoroutineScope()
    val x = remember { Animatable(0f) }
    return graphicsLayer {
        translationX = x.value * 0.6f
        alpha = 1 - (abs(x.value) / size.width.coerceAtLeast(1f)).coerceIn(0f, 0.6f)
    }.pointerInput(Unit) {
        var dx = 0f
        var dy = 0f
        fun back() = scope.launch { x.animateTo(0f) }
        detectDragGestures(
            onDragStart = {
                dx = 0f
                dy = 0f
            },
            onDragCancel = { back() },
            onDragEnd = {
                val far = 56.dp.toPx()
                when {
                    abs(dx) > abs(dy) && abs(dx) > far -> sideways(if (dx < 0) 1 else -1)
                    dy > far && abs(dy) > abs(dx) -> down?.invoke()
                    dy < -far && abs(dy) > abs(dx) -> up?.invoke()
                }
                back()
            },
        ) { change, by ->
            change.consume()
            dx += by.x
            dy += by.y
            if (abs(dx) > abs(dy)) scope.launch { x.snapTo(dx) }
        }
    }
}
