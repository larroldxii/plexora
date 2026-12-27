package com.plexora.app.ui

import android.os.Build
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.collectLatest
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin

/** For a card's picture, when it moves within the card ("window"). */
internal val LocalWindow = compositionLocalOf<Modifier> { Modifier }

/** The room a scroll style needs over and under a row's cards. */
internal fun moveRoom(style: String?): Pair<Dp, Dp> = when (style) {
    "spot" -> 12.dp to 8.dp
    "curve" -> 14.dp to 14.dp
    "ferris" -> 12.dp to 38.dp
    "fold" -> 10.dp to 10.dp
    "wave" -> 20.dp to 16.dp
    "focus" -> 8.dp to 4.dp
    "elastic" -> 4.dp to 0.dp
    "zip" -> 20.dp to 18.dp
    else -> 0.dp to 0.dp
}

/** Where a card is across its row: [t] from 0 (about to come in at the right) over 0.5 (the middle) to 1 (gone at the left). */
private class At(val left: Float, val width: Float, val room: Float) {
    val t = (1 - (left + width) / (room + width)).coerceIn(0f, 1f)

    /** How far it has come in, and gone out, over the edges. */
    val inside = ((room - left) / width).coerceIn(0f, 1f)
    val gone = (-left / width).coerceIn(0f, 1f)
}

private fun where(row: LazyListState, i: Int): At? = row.layoutInfo.visibleItemsInfo.find { it.index == i }?.let { At(it.offset.toFloat(), it.size.toFloat().coerceAtLeast(1f), row.layoutInfo.viewportEndOffset.toFloat()) }

/** How a row's cards move as it's scrolled (the .mv- styles in ui/styles.css). */
internal fun Modifier.moves(style: String?, row: LazyListState, i: Int, lean: State<Float>?): Modifier = if (style == null || style == "window" || style == "vinyl") this else graphicsLayer {
    if (lean != null) {
        rotationZ = lean.value
        transformOrigin = TransformOrigin(0.5f, 1f)
    } else where(row, i)?.let { move(style, it, i) }
}

private fun GraphicsLayerScope.move(style: String, at: At, i: Int) {
    val t = at.t
    val far = abs(t - 0.5f)
    fun scale(s: Float) {
        scaleX = s
        scaleY = s
    }
    cameraDistance = 800.dp.toPx() / 72
    when (style) {
        "spot" -> {
            scale((1.06f - 0.624f * far).coerceAtLeast(0.82f))
            alpha = (1 - 1.3f * far).coerceAtLeast(0.5f)
        }
        // The one leaving stays at the edge while the next slides over it.
        "deck" -> {
            transformOrigin = TransformOrigin(0f, 0.5f)
            translationX = at.gone * at.width
            scale(1f - 0.12f * at.gone)
            alpha = 1f - 0.55f * at.gone
        }
        "curve" -> {
            rotationY = (t - 0.5f) * 96f
            translationX = (t - 0.5f) * 20.dp.toPx()
            scale(1 + 0.09f * (far * 2).pow(2))
        }
        "ferris" -> {
            rotationZ = (0.5f - t) * 34f
            translationY = 52.dp.toPx() * (far * 2).pow(2)
        }
        "fold" -> {
            cameraDistance = 700.dp.toPx() / 72
            val coming = at.inside < 1
            transformOrigin = TransformOrigin(if (coming) 0f else 1f, 0.5f)
            rotationY = if (coming) 86f * (1 - at.inside) else -86f * at.gone
            alpha = 1 - 0.6f * if (coming) 1 - at.inside else at.gone
        }
        "wave" -> {
            val a = (540 * t - 55) * PI.toFloat() / 180
            translationY = 12.dp.toPx() * sin(a)
            rotationZ = -3.5f * cos(a)
        }
        "focus" -> {
            val off = (far * 3.2f - 0.1f).coerceIn(0f, 1f)
            scale(1.03f - 0.12f * off)
            if (Build.VERSION.SDK_INT >= 31 && off > 0.02f) (5.dp.toPx() * off).let { renderEffect = BlurEffect(it, it) }
            alpha = 1 - 0.42f * off
        }
        "rise" -> if (at.inside < 1) {
            translationX = -16.dp.toPx() * (1 - at.inside)
            translationY = 56.dp.toPx() * (1 - at.inside)
            scale(0.7f + 0.3f * at.inside)
            alpha = 0.05f + 0.95f * at.inside
        } else {
            scale(1 - 0.2f * at.gone)
            alpha = 1 - 0.85f * at.gone
        }
        "zip" -> translationY = (if (i % 2 == 0) -1 else 1) * 20.dp.toPx() * (far * 2).pow(1.15f)
    }
}

/** What a style does within a card: its picture slides behind it as behind a window, or a record comes out of it. */
@Composable
internal fun Moving(style: String?, row: LazyListState, i: Int, content: @Composable BoxScope.() -> Unit) = when (style) {
    "window" -> CompositionLocalProvider(
        LocalWindow provides Modifier.graphicsLayer {
            scaleX = 1.3f
            scaleY = 1.3f
            translationX = ((where(row, i)?.t ?: 0.5f) - 0.5f) * 0.28f * size.width
        },
    ) { Box(content = content) }
    "vinyl" -> Box {
        Canvas(Modifier.matchParentSize().graphicsLayer { translationX = ((where(row, i)?.t ?: 0f).let { t -> (0.44f - 1.496f * abs(t - 0.5f)).coerceAtLeast(0f) }) * size.width; rotationZ = -420 + 840 * (where(row, i)?.t ?: 0.5f); transformOrigin = TransformOrigin(0.5f, size.width / 2 / size.height.coerceAtLeast(1f)) }) {
            // (as big as the cover, that it's behind)
            val r = size.width * 0.48f
            val mid = androidx.compose.ui.geometry.Offset(size.width / 2, size.width / 2)
            drawCircle(Color(0xFF0B0B0C), r, mid)
            var ring = r * 0.44f
            while (ring < r) {
                drawCircle(Color(0xFF29292C), ring, mid, style = Stroke(1.dp.toPx()))
                ring += 3.dp.toPx()
            }
            val clear = Color.White.copy(alpha = 0f)
            val shine = Color.White.copy(alpha = 0.18f)
            drawCircle(Brush.sweepGradient(0f to clear, 0.1f to clear, 0.15f to shine, 0.21f to clear, 0.6f to clear, 0.65f to shine, 0.71f to clear, 1f to clear, center = mid), r, mid)
            drawCircle(Color(0xFF55555C), r * 0.4f, mid)
            drawCircle(Color(0xFF0B0B0C), r * 0.03f, mid)
        }
        content()
    }
    else -> Box(content = content)
}

/** How far a row leans over, from how fast it's scrolled. */
@Composable
internal fun leaning(row: LazyListState): State<Float> {
    val lean = remember { Animatable(0f) }
    LaunchedEffect(row) {
        var was = 0f
        snapshotFlow { row.firstVisibleItemIndex to row.firstVisibleItemScrollOffset }.collectLatest { (i, off) ->
            val size = row.layoutInfo.visibleItemsInfo.firstOrNull()?.size ?: return@collectLatest
            val now = i * size.toFloat() + off
            val by = (now - was).coerceIn(-size / 4f, size / 4f) / size * 28f
            was = now
            lean.animateTo(by.coerceIn(-7f, 7f), spring(stiffness = Spring.StiffnessHigh))
            lean.animateTo(0f, spring(Spring.DampingRatioMediumBouncy, Spring.StiffnessMediumLow))
        }
    }
    return lean.asState()
}
