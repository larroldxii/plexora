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
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.size.Size
import coil3.toBitmap
import com.plexora.app.Cover
import kotlin.math.abs

/** A colour's hue (0..360) and how much of it there is (0..1). */
data class Hue(val h: Float, val s: Float) {
    fun at(light: Float, alpha: Float = 1f) = Color.hsl(h, s, light, alpha)
}

/** What a cover's colours are: the one it fades into ([auto]), and up to five others, most used first (npCoverColors). */
class CoverHues(val auto: Hue, val more: List<Hue>)

private val grey = Hue(240f, 0.06f)
private val known = LruCache<String, CoverHues>(300)

/** The cover's colours, or null until they've been read. */
@Composable
fun coverHues(context: Context, thumb: String): CoverHues? {
    var found by remember(thumb) { mutableStateOf(known[thumb]) }
    LaunchedEffect(thumb) { if (found == null) found = small(context, thumb)?.let(::huesOf)?.also { known.put(thumb, it) } }
    return found
}

private suspend fun small(context: Context, thumb: String): Bitmap? {
    if (thumb.isEmpty()) return null
    val request = ImageRequest.Builder(context).data(Cover(thumb, 200)).size(Size(48, 48)).allowHardware(false).build()
    return (SingletonImageLoader.get(context).execute(request) as? SuccessResult)?.image?.toBitmap()
}

/** The dark colour that goes with a cover; it eases from one cover's to the next. */
@Composable
fun coverColor(context: Context, thumb: String): Color {
    var hue by remember { mutableStateOf(known[thumb]?.auto ?: grey) }
    val found = coverHues(context, thumb)
    LaunchedEffect(found, thumb) { if (found != null) hue = found.auto else if (thumb.isEmpty()) hue = grey }
    val shown by animateColorAsState(hue.at(0.26f), tween(500), label = "cover colour")
    return shown
}

/** The colour the bars take from a cover: the one it fades into, or when that's nearly grey, its main one (glassTint). */
@Composable
fun barColor(context: Context, thumb: String): Color? = coverHues(context, thumb)?.let { f -> (if (f.auto.s < 0.16f) f.more.firstOrNull() ?: f.auto else f.auto).at(0.5f) }

private val tones = LruCache<String, Tones>(100)

/** The two colours the visualizers take from a cover. */
@Composable
fun coverTones(context: Context, thumb: String): Tones {
    var out by remember { mutableStateOf(tones[thumb] ?: Tones.usual) }
    LaunchedEffect(thumb) { out = tones[thumb] ?: small(context, thumb)?.let(Tones::of)?.also { tones.put(thumb, it) } ?: Tones.usual }
    return out
}

internal fun huesOf(b: Bitmap): CoverHues {
    val pixels = IntArray(b.width * b.height).also { b.getPixels(it, 0, b.width, 0, 0, b.width, b.height) }
    val hsl = FloatArray(3)
    fun red(p: Int) = (p shr 16 and 255).toFloat()
    fun green(p: Int) = (p shr 8 and 255).toFloat()
    fun blue(p: Int) = (p and 255).toFloat()
    fun hue(sum: FloatArray, w: Float): Hue {
        androidx.core.graphics.ColorUtils.RGBToHSL((sum[0] / w).toInt(), (sum[1] / w).toInt(), (sum[2] / w).toInt(), hsl)
        return Hue(hsl[0], hsl[1])
    }
    // The lower half: an average, leaning towards coloured pixels so a little colour isn't lost in grey.
    val low = FloatArray(3)
    var sum = 0f
    for (i in pixels.size / 2 until pixels.size) {
        val p = pixels[i]
        androidx.core.graphics.ColorUtils.colorToHSL(p, hsl)
        val w = 0.25f + hsl[1]
        low[0] += red(p) * w
        low[1] += green(p) * w
        low[2] += blue(p) * w
        sum += w
    }
    val auto = hue(low, sum.coerceAtLeast(0.01f)).let { Hue(it.h, it.s.coerceAtMost(0.6f)) }
    // The whole cover, in 24 bands of hue: each band's average colour, weighted by how vivid its pixels are.
    val weight = FloatArray(24)
    val bands = Array(24) { FloatArray(3) }
    for (p in pixels) {
        androidx.core.graphics.ColorUtils.colorToHSL(p, hsl)
        if (hsl[1] < 0.12f || hsl[2] < 0.08f || hsl[2] > 0.92f) continue
        val w = hsl[1] * (1 - abs(hsl[2] - 0.5f))
        val i = (hsl[0] / 15).toInt().mod(24)
        bands[i][0] += red(p) * w
        bands[i][1] += green(p) * w
        bands[i][2] += blue(p) * w
        weight[i] += w
    }
    val all = weight.sum()
    val more = ArrayList<Hue>()
    for (i in weight.indices.filter { weight[it] > all * 0.03f }.sortedByDescending { weight[it] }) {
        val c = hue(bands[i], weight[i]).let { Hue(it.h, it.s.coerceIn(0.2f, 0.75f)) }
        val near = (more + auto).any { o -> abs(o.h - c.h).let { minOf(it, 360 - it) } < 20 && abs(o.s - c.s) < 0.25f }
        if (more.size < 5 && !near) more += c
    }
    return CoverHues(auto, more)
}
