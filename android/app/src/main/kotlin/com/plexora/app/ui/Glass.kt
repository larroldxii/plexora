package com.plexora.app.ui

import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.RenderEffect
import android.graphics.Shader
import android.os.Build
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.plexora.core.Look
import com.plexora.core.Shades

/** What's behind the glass: the page, kept as it's drawn so that the bars over it can show it blurred. */
class Behind(val layer: GraphicsLayer) {
    var at by mutableStateOf(Offset.Zero)
}

@Composable
fun rememberBehind(): Behind {
    val layer = rememberGraphicsLayer()
    return remember(layer) { Behind(layer) }
}

/** This is what's seen through the glass over it. */
fun Modifier.seenThrough(behind: Behind): Modifier = onGloballyPositioned { behind.at = it.positionInRoot() }.drawWithContent {
    behind.layer.record { this@drawWithContent.drawContent() }
    drawLayer(behind.layer)
}

/** Frosted glass (backdrop-filter): what's behind it, blurred and a little stronger in colour, under [wash]. */
@Composable
fun Modifier.frosted(behind: Behind, shape: Shape, blur: Dp, saturation: Float, wash: Brush): Modifier {
    val pane = rememberGraphicsLayer()
    var at by remember { mutableStateOf(Offset.Zero) }
    return clip(shape).onGloballyPositioned { at = it.positionInRoot() }.drawBehind {
        if (Build.VERSION.SDK_INT >= 31) {
            val r = blur.toPx()
            pane.renderEffect = RenderEffect.createBlurEffect(
                r, r, RenderEffect.createColorFilterEffect(ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(saturation) })), Shader.TileMode.CLAMP,
            ).asComposeRenderEffect()
            pane.record { translate(behind.at.x - at.x, behind.at.y - at.y) { drawLayer(behind.layer) } }
            drawLayer(pane)
        } else drawRect(Color(0xE6101012)) // (no blur before Android 12: nearly solid instead)
        drawRect(wash)
    }
}

/**
 * A bar's background: solid, or the glass that's picked. [part] is as in [Shades.bar], [shades] are its,
 * [tinted] when they're in the colours of the cover, and [floats] when it's a pane of its own with an edge all round.
 */
@Composable
fun Modifier.bar(look: Look, part: String, shades: Shades, tinted: Boolean, behind: Behind, shape: Shape, floats: Boolean): Modifier {
    val solid = solid(shades.bg)
    // (from one song's colour to the next's it eases, only drawn again)
    val eased = animateColorAsState(solid, tween(800), label = "bar colour")
    val own = !tinted && look.colors[part] != null
    if (look.glass == "off") return clip(shape).drawBehind { drawRect(eased.value) }.then(if (floats) Modifier.border(1.dp, solid(shades.line2), shape) else Modifier)
    val ownPage = look.colors["bg"] != null && !tinted
    val edge = if (own) solid(shades.line2) else if (look.glass == "black") Color.White.copy(alpha = 0.12f) else Color.White.copy(alpha = 0.32f)
    val black = look.glass == "black"
    val wash: Brush = when {
        own && part == "side" -> return clip(shape).background(solid)
        own -> Brush.verticalGradient(List(2) { solid.copy(alpha = 0.92f) })
        ownPage -> Brush.verticalGradient(List(2) { if (part == "top") solid.copy(alpha = 0.72f) else solid(shades.dock).copy(alpha = 0.78f) })
        black -> Brush.verticalGradient(List(2) { if (tinted) solid.copy(alpha = 0.62f) else Color.Black.copy(alpha = if (floats) 0.5f else 0.55f) })
        else -> Brush.verticalGradient(if (floats) listOf(Color.White.copy(alpha = 0.2f), Color.White.copy(alpha = 0.07f)) else listOf(Color.White.copy(alpha = 0.13f), Color.White.copy(alpha = 0.05f)))
    }
    val pane = frosted(behind, shape, if (black) 24.dp else 18.dp, if (black) 1.6f else 1.8f, wash)
    return pane
        .then(if (!black && tinted) Modifier.drawBehind { drawRect(eased.value.copy(alpha = 0.24f)) } else Modifier)
        .then(if (floats) Modifier.border(1.dp, edge, shape) else Modifier)
}
