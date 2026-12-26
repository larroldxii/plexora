package com.plexora.app.ui

import android.content.Context
import android.graphics.Bitmap
import androidx.collection.LruCache
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.size.Size
import coil3.toBitmap
import com.plexora.app.Cover

private val plain = Color(0xFF2A2A2E)
private val known = LruCache<String, Color>(300)

fun lerpDark(c: Color, by: Float) = lerp(c, Color.Black, by)

/** The colour that goes with a cover, dark enough for white words on it. */
@Composable
fun coverColor(context: Context, thumb: String): Color {
    var color by remember { mutableStateOf(known[thumb] ?: plain) }
    LaunchedEffect(thumb) {
        color = known[thumb] ?: run {
            val request = ImageRequest.Builder(context).data(Cover(thumb, 200)).size(Size(48, 48)).allowHardware(false).build()
            val result = if (thumb.isEmpty()) null else SingletonImageLoader.get(context).execute(request) as? SuccessResult
            result?.let { colorOf(it.image.toBitmap()) }?.also { known.put(thumb, it) } ?: plain
        }
    }
    val shown by animateColorAsState(color, tween(500), label = "cover colour")
    return shown
}

/** A colour, dark enough for white words on it. */
fun deep(c: Color): Color {
    val hsv = FloatArray(3)
    android.graphics.Color.colorToHSV(c.toArgb(), hsv)
    hsv[1] = hsv[1].coerceAtMost(0.75f)
    hsv[2] = hsv[2].coerceIn(0.25f, 0.42f)
    return Color(android.graphics.Color.HSVToColor(hsv))
}

private val tones = LruCache<String, Tones>(100)

/** The two colours the visualizers take from a cover. */
@Composable
fun coverTones(context: Context, thumb: String): Tones {
    var out by remember { mutableStateOf(tones[thumb] ?: Tones.usual) }
    LaunchedEffect(thumb) {
        out = tones[thumb] ?: run {
            val request = ImageRequest.Builder(context).data(Cover(thumb, 200)).size(Size(48, 48)).allowHardware(false).build()
            val result = if (thumb.isEmpty()) null else SingletonImageLoader.get(context).execute(request) as? SuccessResult
            result?.let { Tones.of(it.image.toBitmap()) }?.also { tones.put(thumb, it) } ?: Tones.usual
        }
    }
    return out
}

/** The hue with the most colour in it across the picture, or its grey. */
internal fun colorOf(b: Bitmap): Color {
    val pixels = IntArray(b.width * b.height).also { b.getPixels(it, 0, b.width, 0, 0, b.width, b.height) }
    val weight = FloatArray(24)
    val sum = Array(24) { FloatArray(3) }
    val hsv = FloatArray(3)
    for (p in pixels) {
        android.graphics.Color.colorToHSV(p, hsv)
        val w = hsv[1] * hsv[1] * hsv[2]
        val i = (hsv[0] / 15f).toInt().coerceIn(0, 23)
        weight[i] += w
        sum[i][0] += w * android.graphics.Color.red(p)
        sum[i][1] += w * android.graphics.Color.green(p)
        sum[i][2] += w * android.graphics.Color.blue(p)
    }
    val best = weight.indices.maxBy { weight[it] }
    if (weight[best] < pixels.size * 0.01f) return plain
    val (r, g, bl) = sum[best].map { (it / weight[best]).toInt() }
    android.graphics.Color.RGBToHSV(r, g, bl, hsv)
    hsv[1] = hsv[1].coerceAtMost(0.75f)
    hsv[2] = hsv[2].coerceIn(0.25f, 0.42f)
    return Color(android.graphics.Color.HSVToColor(hsv))
}
