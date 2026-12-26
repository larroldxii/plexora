package com.plexora.app.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.collectLatest
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/** How a row's cards move as it's scrolled: [style] by where the card is, from -1 (the left edge) over 0 (the middle) to 1. */
internal fun Modifier.moves(style: String?, row: LazyListState, i: Int, lean: State<Float>?): Modifier = if (style == null) this else graphicsLayer {
    if (lean != null) {
        rotationZ = lean.value
        transformOrigin = TransformOrigin(0.5f, 1f)
        return@graphicsLayer
    }
    val at = row.layoutInfo.visibleItemsInfo.find { it.index == i } ?: return@graphicsLayer
    val room = (row.layoutInfo.viewportEndOffset + row.layoutInfo.viewportStartOffset).coerceAtLeast(1)
    move(style, ((at.offset + at.size / 2f) / room * 2 - 1).coerceIn(-1.5f, 1.5f), i, at.offset.toFloat(), at.size.toFloat())
}

private fun GraphicsLayerScope.move(style: String, d: Float, i: Int, left: Float, width: Float) {
    val far = abs(d).coerceAtMost(1f)
    fun scale(s: Float) {
        scaleX = s
        scaleY = s
    }
    cameraDistance = 12f
    when (style) {
        "spot" -> {
            scale(1.04f - 0.2f * far)
            alpha = 1f - 0.45f * far
        }
        // The first one stays while the next slide over it.
        "deck" -> if (left < 0) {
            val gone = (-left / width).coerceIn(0f, 1f)
            translationX = -left * 0.8f
            scale(1f - 0.15f * gone)
            alpha = 1f - 0.7f * gone
        }
        "curve" -> {
            rotationY = -d * 34f
            scale(0.94f + 0.06f * far)
        }
        "ferris" -> {
            rotationZ = d * 9f
            translationY = (1 - cos(d * PI.toFloat() / 2.6f)) * 34.dp.toPx()
        }
        "fold" -> {
            transformOrigin = TransformOrigin(if (d < 0) 1f else 0f, 0.5f)
            rotationY = d * 48f * far
        }
        "wave" -> translationY = sin(d * PI.toFloat() * 1.2f) * 10.dp.toPx()
        "focus" -> alpha = 1f - 0.65f * far
        "rise" -> {
            val coming = ((d - 0.4f) / 0.8f).coerceIn(0f, 1f)
            translationY = coming * 40.dp.toPx()
            alpha = 1f - 0.8f * coming
        }
        "zip" -> translationY = (if (i % 2 == 0) -1 else 1) * far * 14.dp.toPx()
    }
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
