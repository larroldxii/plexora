package com.plexora.app.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import androidx.core.graphics.createBitmap
import androidx.core.graphics.withClip
import androidx.core.graphics.withRotation
import com.plexora.core.Spectrum
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh
import kotlin.random.Random

/** The visualizers, after Plexamp's, as in the Tauri app (ui/js/05-lyrics-visualizers.js). */
enum class Visual(val title: String, val kind: String = "") {
    SPECTRUM("Spectrum", "Bars and lines"), DOTS("Dot Matrix"), STRINGS("Strings"), PULSAR("Pulsar"), PRINT("Soundprint"),
    FREAQY("Freaqy"), SPIDERWEB("Spiderweb"), WAFFLES("Waffles"), TRALIS("Tralis"),
    NEUTRONA("Neutrona", "Shapes"), SHURIKEN("Shuriken"), AMOEBA("Amoeba"), AMNESIAC("Amnesiac"), PEARLS("Tahitian Pearls"),
    DISCO("Disco Ball"), SCRATCH("Scratch"), RETROSPECT("Retrospect"), GALAXY("Galaxy"),
    LAVA("Lava Lamp", "Colour and light"), AURORA("Aurora"), ROTHKO("Rothko"), BLOODSTREAM("Bloodstream"), TRAILS("Trails"),
    VAPE("Sick Vape"), HYPERPAINT("Hyper Paint"),
    ;

    /** The one after it, or before it, round the list. */
    fun step(by: Int): Visual = entries[(ordinal + by).mod(entries.size)]

    val id: String get() = name.lowercase()

    /** These paint on what they drew before, a layer 60 times a second; the others draw each moment afresh, as often as the screen shows one. */
    val layered: Boolean get() = this == AMNESIAC || this == TRAILS || this == HYPERPAINT

    companion object {
        fun of(id: String): Visual? = entries.find { it.id == id }
    }
}

/** A colour as hue (0..360), saturation and lightness (0..100). */
data class Tone(val h: Float, val s: Float, val l: Float) {
    fun color(alpha: Float = 1f, l: Float = this.l, s: Float = this.s): Int {
        val sat = (s / 100).coerceIn(0f, 1f)
        val light = (l / 100).coerceIn(0f, 1f)
        val a = sat * min(light, 1 - light)
        fun f(n: Int): Int {
            val k = (n + h / 30).mod(12f)
            return (255 * (light - a * max(-1f, min(min(k - 3, 9 - k), 1f)))).roundToInt()
        }
        return Color.argb((alpha.coerceIn(0f, 1f) * 255).roundToInt(), f(0), f(8), f(4))
    }

    companion object {
        fun of(color: Int): Tone {
            val r = Color.red(color) / 255f
            val g = Color.green(color) / 255f
            val b = Color.blue(color) / 255f
            val top = max(r, max(g, b))
            val low = min(r, min(g, b))
            val l = (top + low) / 2
            val d = top - low
            if (d == 0f) return Tone(0f, 0f, l * 100)
            val s = d / (1 - abs(2 * l - 1))
            val h = when (top) {
                r -> ((g - b) / d).mod(6f)
                g -> (b - r) / d + 2
                else -> (r - g) / d + 4
            }
            return Tone(h * 60, s * 100, l * 100)
        }
    }
}

/** The two colours a visualizer draws in. */
data class Tones(val one: Tone, val two: Tone) {
    /** Between them: 0 is the first, 1 the second. */
    fun mix(t: Float, alpha: Float): Int {
        var dh = two.h - one.h
        if (dh > 180) dh -= 360
        if (dh < -180) dh += 360
        return Tone((one.h + dh * t).mod(360f), one.s + (two.s - one.s) * t, one.l + (two.l - one.l) * t).color(alpha)
    }

    companion object {
        val usual = Tones(Tone(220f, 89f, 63f), Tone(221f, 100f, 81f))

        /** From a colour of the user's own: that one, and a lighter one for the faint parts. */
        fun of(color: Int) = Tone.of(color).let { Tones(it, it.copy(l = min(92f, it.l + 16))) }

        /** The most vivid colour of a cover, and one of another hue. */
        fun of(cover: Bitmap): Tones {
            val pixels = IntArray(cover.width * cover.height).also { cover.getPixels(it, 0, cover.width, 0, 0, cover.width, cover.height) }
            val by = pixels.map { p -> Tone.of(p).let { it to it.s * (1 - min(1f, abs(it.l / 100 - 0.55f) * 1.8f)) } }.sortedByDescending { it.second }
            val (a, best) = by.firstOrNull() ?: return usual
            if (a.s < 18) return Tones(Tone(0f, 0f, 92f), Tone(0f, 0f, 70f))
            fun far(t: Tone) = abs(t.h - a.h).let { min(it, 360 - it) }
            val b = by.takeWhile { it.second > best * 0.4f }.firstOrNull { far(it.first) > 35 }?.first
            return Tones(a.copy(s = max(60f, a.s), l = 62f), (b ?: a).let { it.copy(s = max(60f, it.s), l = if (b == null) 78f else 66f) })
        }
    }
}

/** Where the open space is on the canvas: its middle, half its width and height. */
class Box(val cx: Float, val cy: Float, val rx: Float, val ry: Float) {
    /** The radius of a circle that fits it. */
    val r = min(rx, ry)
}

/** What's needed about the song besides its sound. */
class SongAt(val key: String, val at: Float, val playing: Boolean)

private const val TAU = (2 * PI).toFloat()

/** Draws paths the way a web page's canvas does. */
private class Pen(val on: Canvas) {
    val path = Path()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeJoin = Paint.Join.ROUND }
    private val rect = RectF()
    var width = 1f
    var round = false

    /** Colours add up to light, as beams do. */
    var light = false

    fun begin() = path.rewind()

    /** To this point: the path's first is moved to. */
    fun to(x: Float, y: Float, first: Boolean) = if (first) path.moveTo(x, y) else path.lineTo(x, y)

    private fun set(style: Paint.Style, color: Int, shader: Shader?) = paint.apply {
        this.style = style
        this.color = color
        this.shader = shader
        strokeWidth = width
        strokeCap = if (round) Paint.Cap.ROUND else Paint.Cap.BUTT
        xfermode = if (light) adding else null
    }

    fun fill(color: Int) = on.drawPath(path, set(Paint.Style.FILL, color, null))
    fun fill(shader: Shader) = on.drawPath(path, set(Paint.Style.FILL, Color.BLACK, shader))
    fun stroke(color: Int) = on.drawPath(path, set(Paint.Style.STROKE, color, null))
    fun stroke(shader: Shader) = on.drawPath(path, set(Paint.Style.STROKE, Color.BLACK, shader))

    fun disc(x: Float, y: Float, r: Float, color: Int) = on.drawCircle(x, y, r, set(Paint.Style.FILL, color, null))
    fun disc(x: Float, y: Float, r: Float, shader: Shader) = on.drawCircle(x, y, r, set(Paint.Style.FILL, Color.BLACK, shader))
    fun ring(x: Float, y: Float, rx: Float, ry: Float, color: Int) {
        rect.set(x - rx, y - ry, x + rx, y + ry)
        on.drawOval(rect, set(Paint.Style.STROKE, color, null))
    }
    fun oval(x: Float, y: Float, rx: Float, ry: Float, color: Int) {
        rect.set(x - rx, y - ry, x + rx, y + ry)
        on.drawOval(rect, set(Paint.Style.FILL, color, null))
    }
    fun box(x: Float, y: Float, w: Float, h: Float, color: Int, corner: Float = 0f) {
        rect.set(x, y, x + w, y + h)
        on.drawRoundRect(rect, corner, corner, set(Paint.Style.FILL, color, null))
    }
    fun line(x1: Float, y1: Float, x2: Float, y2: Float, color: Int) = on.drawLine(x1, y1, x2, y2, set(Paint.Style.STROKE, color, null))

    /** A round glow, from [inner] at its middle to nothing at its edge. */
    fun glow(x: Float, y: Float, r: Float, vararg colors: Int, at: FloatArray? = null) {
        if (r > 0) disc(x, y, r, RadialGradient(x, y, r, colors, at, Shader.TileMode.CLAMP))
    }

    /** Takes away what's there. */
    fun rub(alpha: Float = 1f, what: Canvas.(Paint) -> Unit) {
        set(Paint.Style.FILL, Color.argb((alpha * 255).roundToInt(), 0, 0, 0), null).xfermode = rubbing
        on.what(paint)
    }

    private companion object {
        val adding = PorterDuffXfermode(PorterDuff.Mode.ADD)
        val rubbing = PorterDuffXfermode(PorterDuff.Mode.DST_OUT)
    }
}

private fun down(y1: Float, y2: Float, vararg colors: Int, at: FloatArray? = null) = LinearGradient(0f, y1, 0f, y2, colors, at, Shader.TileMode.CLAMP)
private fun white(alpha: Float) = Color.argb((alpha * 255).roundToInt(), 255, 255, 255)
private fun random() = Random.nextFloat()

/** Draws one visualizer, moment after moment. Picking another takes a new one. */
class Drawing(val visual: Visual) {
    private val spectrum = Spectrum()
    private var wave = FloatArray(0)
    private var rate = 48_000
    private var last = 0L

    /** Seconds since the moment before. */
    private var dt = 0f

    /** The same in 60ths of a second, which is what the fading below is measured in. */
    private var frames = 1f

    /** Milliseconds since the first moment (a Float can't tell the ones of a phone that's been on for a day apart). */
    private var now = 0f
    private var began = 0L
    private var bass = 0f
    private var bassUsual = 0f
    private var beatAt = 0L
    private var colors = Tones.usual

    private fun col(second: Boolean, alpha: Float) = (if (second) colors.two else colors.one).color(alpha)
    private fun mix(t: Float, alpha: Float) = colors.mix(t, alpha)

    /**
     * Draws the moment [ms] on a canvas of [w] by [h]. [sound]: the last samples heard, at [rate].
     * [px]: how many pixels a dp is.
     */
    fun draw(canvas: Canvas, w: Int, h: Int, box: Box, px: Float, ms: Long, sound: FloatArray, rate: Int, song: SongAt, colors: Tones) {
        dt = if (last == 0L) 0f else ((ms - last) / 1000f).coerceIn(0f, 0.1f)
        frames = if (last == 0L) 1f else dt * 60
        last = ms
        if (began == 0L) began = ms
        now = (ms - began).toFloat()
        this.rate = rate
        this.colors = colors
        wave = sound
        spectrum.read(sound, frames)
        val hz = rate / Spectrum.SIZE.toFloat()
        val low = max(1, (30 / hz).toInt())..ceil(150 / hz).toInt()
        val b = (low.sumOf { spectrum.levels[it].toDouble() } / low.count()).toFloat().pow(2)
        bass = if (b > bass) b else b + (bass - b) * left(0.9f)
        with(Pen(canvas)) {
            when (visual) {
                Visual.SPECTRUM -> spectrum(box, px)
                Visual.DOTS -> dots(box)
                Visual.STRINGS -> strings(box, px)
                Visual.PULSAR -> pulsar(box, px, w, ms)
                Visual.PRINT -> print(box, px, song)
                Visual.FREAQY -> freaqy(box, px)
                Visual.SPIDERWEB -> spiderweb(box, px)
                Visual.WAFFLES -> waffles(box)
                Visual.TRALIS -> tralis(box, px)
                Visual.NEUTRONA -> neutrona(box, px, ms)
                Visual.SHURIKEN -> shuriken(box, px)
                Visual.AMOEBA -> amoeba(box, px)
                Visual.AMNESIAC -> amnesiac(box, px, w, h)
                Visual.PEARLS -> pearls(box, px)
                Visual.DISCO -> disco(box, px)
                Visual.SCRATCH -> scratch(box, px, song)
                Visual.RETROSPECT -> retrospect(box, px, w, h)
                Visual.GALAXY -> galaxy(box, px)
                Visual.LAVA -> lava(box)
                Visual.AURORA -> aurora(box)
                Visual.ROTHKO -> rothko(box, px)
                Visual.BLOODSTREAM -> bloodstream(box, px)
                Visual.TRAILS -> trails(box, px, w, h)
                Visual.VAPE -> vape(box, ms)
                Visual.HYPERPAINT -> hyperpaint(box, px, w, h, ms)
            }
        }
    }

    // ---------- what they share ----------

    /** What's left since the moment before of something that keeps [each] of itself every 60th of a second. */
    private fun left(each: Float) = each.pow(frames)

    private var lv = FloatArray(0)
    private var edges = IntArray(0)
    private var edgesFor = 0

    /** [n] bands from 35 Hz to 16 kHz, 0..1, that rise at once and fall smoothly. */
    private fun levels(n: Int): FloatArray {
        if (lv.size != n || edgesFor != rate) {
            if (lv.size != n) lv = FloatArray(n)
            edgesFor = rate
            val half = rate / 2f
            val top = min(16_000f, half)
            edges = IntArray(n + 1) { min(Spectrum.BINS - 1, (35 * (top / 35).pow(it / n.toFloat()) / half * Spectrum.BINS).roundToInt()) }
        }
        val kept = left(0.86f)
        for (i in 0 until n) {
            var m = 0f
            for (b in edges[i]..max(edges[i], edges[i + 1] - 1)) m = max(m, spectrum.levels[b])
            val v = m.pow(1.6f)
            lv[i] = if (v > lv[i]) v else v + (lv[i] - v) * kept
        }
        return lv
    }

    private fun mean(a: FloatArray, from: Int, to: Int): Float {
        var s = 0f
        for (i in from until to) s += a[i]
        return s / max(1, to - from)
    }

    /** Bass, mids and treble. */
    private fun three(): Triple<Float, Float, Float> = levels(24).let { Triple(mean(it, 0, 6), mean(it, 6, 15), mean(it, 15, 24)) }

    /** The bass jumping clearly above what it was lately. */
    private fun beat(ms: Long): Boolean {
        bassUsual = bass + (bassUsual - bass) * left(0.95f)
        if (bass <= bassUsual * 1.3f + 0.04f || ms - beatAt <= 180) return false
        beatAt = ms
        return true
    }

    /** Marks over the bars: pushed up by them, held for a moment, then falling faster and faster. */
    private inner class Peaks(n: Int) {
        val at = FloatArray(n)
        private val hold = FloatArray(n)

        fun follow(l: FloatArray) {
            for (i in l.indices) {
                if (l[i] >= at[i]) {
                    at[i] = l[i]
                    hold[i] = 0.33f
                } else {
                    hold[i] -= dt
                    if (hold[i] < 0) at[i] = max(0f, at[i] - dt * min(2.5f, 0.2f - hold[i] * 3))
                }
            }
        }
    }

    /** A picture that stays from moment to moment, at half size: it's soft anyway, and far less work. */
    private class Kept(val w: Int, val h: Int) {
        val bitmap = createBitmap(max(1, w / 2), max(1, h / 2))
        val pen = Pen(Canvas(bitmap).apply { scale(0.5f, 0.5f) })
        val other = createBitmap(bitmap.width, bitmap.height)
        val smooth = Paint(Paint.FILTER_BITMAP_FLAG)

        fun show(on: Canvas) = on.drawBitmap(bitmap, null, RectF(0f, 0f, w.toFloat(), h.toFloat()), smooth)

        fun fade(by: Float) = pen.rub(by) { drawPaint(it) }
    }

    private var kept: Kept? = null
    private fun kept(w: Int, h: Int) = kept?.takeIf { it.w == w && it.h == h } ?: Kept(w, h).also { kept = it }

    // ---------- bars and lines ----------

    private val peaks by lazy { Peaks(if (visual == Visual.DOTS) 32 else 64) }

    /** 64 bars, bass to treble, each topped by a mark that holds a moment and then falls. */
    private fun Pen.spectrum(b: Box, px: Float) {
        val n = 64
        val lv = levels(n)
        peaks.follow(lv)
        val step = b.rx * 2 / n
        val bw = max(1.5f * px, step * 0.72f)
        val tall = b.ry * 1.8f
        val base = b.cy + tall / 2
        fun x(i: Int) = b.cx - b.rx + i * step + (step - bw) / 2
        begin()
        for (i in 0 until n) path.addRect(x(i), base - max(px, lv[i] * tall), x(i) + bw, base, Path.Direction.CW)
        fill(down(base - tall, base, col(true, 1f), col(false, 1f)))
        for (i in 0 until n) box(x(i), base - peaks.at[i] * tall - 4 * px, bw, 2 * px, white(0.9f))
    }

    /** Columns of lights, lit up to each band's level. */
    private fun Pen.dots(b: Box) {
        val cols = 32
        val rows = 18
        val lv = levels(cols)
        peaks.follow(lv)
        val sx = b.rx * 2 / cols
        val tall = b.ry * 1.8f
        val sy = tall / rows
        val r = min(sx, sy) * 0.36f
        for (c in 0 until cols) {
            val x = b.cx - b.rx + (c + 0.5f) * sx
            val peak = if (peaks.at[c] < 0.03f) -1 else min(rows - 1, (peaks.at[c] * rows).toInt())
            for (row in 0 until rows) {
                val color = if (row == peak) Color.WHITE else if (lv[c] * rows > row + 0.5f) mix(row / (rows - 1f), 0.95f) else white(0.07f)
                disc(x, b.cy + tall / 2 - (row + 0.5f) * sy, r, color)
            }
        }
    }

    /** Twenty waves, one for each slice of the sound: long and slow for the bass, short and quick for the treble. */
    private fun Pen.strings(b: Box, px: Float) {
        val n = 20
        val lv = levels(n)
        light = true
        width = 1.6f * px
        round = true
        for (i in 0 until n) {
            val tall = b.ry * (0.04f + lv[i] * 0.95f)
            val phase = (now * (0.0007f + i * 0.00012f) * (if (i % 2 == 1) -1 else 1)) % TAU
            begin()
            for (p in 0..120) {
                val u = p / 120f
                to(b.cx - b.rx + u * b.rx * 2, b.cy + sin(u * (1 + i * 0.45f) * TAU + phase) * tall * sin(u * PI.toFloat()), p == 0)
            }
            stroke(mix(i / (n - 1f), 0.35f + lv[i] * 0.55f))
        }
    }

    private val ridges = ArrayDeque<FloatArray>()
    private var ridgeAt = 0L

    // How loud each part of the sound usually is, and how much it usually moves. The last one is the sound as a whole.
    private val ridgeUsual = FloatArray(33)
    private val ridgeSwing = FloatArray(33)
    private var ridgeHeard = 0
    private var ridgeLoud = 0f
    private val ridgeRough = FloatArray(65)

    /**
     * Lines stacked like a mountain range, as in Plexamp: every step adds a line at the bottom and the older
     * ones glide up a row behind it, each hiding what's behind it. The mountain is there as long as something is heard, from
     * edge to edge. What bends a line is how far each part of the sound is from its usual loudness, measured against how
     * much it usually moves, so every song and every part of it moves the lines alike.
     */
    private fun Pen.pulsar(b: Box, px: Float, w: Int, ms: Long) {
        val rows = 31
        val half = 32
        val step = 75L
        val lv = levels(half) // (every frame, as they fall a little each time)
        if (ms - ridgeAt >= step) {
            ridgeAt = if (ms - ridgeAt > step * 3) ms else ridgeAt + step
            val sound = mean(lv, 0, half)
            val all = FloatArray(half + 1) { if (it < half) lv[it] else sound }
            // How far each part is from its usual loudness, -1..1.
            val off = FloatArray(half + 1) { tanh((all[it] - ridgeUsual[it]) / max(0.03f, ridgeSwing[it] * 1.8f)) }
            // What's usual is learnt quickly at first, and kept while it's paused: everything is "louder than usual" after silence.
            if (sound > 0.05f) {
                val k = max(0.06f, 1f / ++ridgeHeard)
                for (i in 0..half) {
                    ridgeSwing[i] += (abs(all[i] - ridgeUsual[i]) - ridgeSwing[i]) * min(k, 0.3f)
                    ridgeUsual[i] += (all[i] - ridgeUsual[i]) * k
                }
            }
            // (the mountain grows and sinks over a few lines)
            ridgeLoud += (min(1f, sound / 0.2f) - ridgeLoud) * 0.3f
            // (all parts together move the whole line; what's left of each one makes its peaks and dips)
            val together = mean(off, 0, half)
            val more = FloatArray(half * 2 + 1) { j ->
                // (the two sides have the sound in another order, so they aren't mirrored)
                val band = (if (j < half) half - j + 9 else j - half) % half
                // (a little roughness that lasts a few lines, as a sound's finer parts would give)
                ridgeRough[j] = ridgeRough[j] * 0.6f + (random() - 0.5f) * 0.25f
                0.2f * (off[band] - together) + ridgeRough[j]
            }
            ridges += FloatArray(half * 2 + 1) { j ->
                val soft = (more[max(0, j - 1)] + 4 * more[j] + more[min(half * 2, j + 1)]) / 6
                // (at most 1.3, so the top one stays on the screen)
                (1 - abs(j - half) / half.toFloat()).pow(1.85f) * ridgeLoud * (1 + 0.3f * tanh((soft + 0.14f * off[half]) / 0.3f))
            }
            if (ridges.size > rows + 1) ridges.removeFirst()
        }
        val tall = b.ry * 1.8f
        val high = tall * 0.34f
        val gap = (tall * 1.06f - high * 1.14f) / (rows - 1)
        val bottom = b.cy - tall / 2 + tall * 1.06f
        // (over the whole width where there's next to nothing beside it)
        val wide = if (b.rx * 2 > w * 0.9f) w.toFloat() else b.rx * 2
        val x0 = b.cx - wide / 2
        val under = Path()
        width = 1.4f * px
        // How far it is towards the next line. The newest stays at the bottom and turns from the one before into its own.
        val on = ((ms - ridgeAt) / step.toFloat()).coerceIn(0f, 1f)
        val turned = on * (2 - on)
        ridges.forEachIndexed { r, line ->
            val age = ridges.size - 1 - r
            val up = if (age == 0) 0f else age - 1 + on
            val before = if (age == 0 && r > 0) ridges[r - 1] else line
            val y0 = bottom - up * gap
            begin()
            line.forEachIndexed { j, v -> to(x0 + j / (half * 2f) * wide, y0 - (before[j] + (v - before[j]) * turned) * high, j == 0) }
            under.set(path)
            under.lineTo(x0 + wide, y0 + high)
            under.lineTo(x0, y0 + high)
            under.close()
            rub { drawPath(under, it) }
            // (dimmer towards the top, where the oldest fades away)
            val at = (1 - up / rows).coerceAtLeast(0f)
            stroke(mix(at, (0.25f + 0.7f * at) * (rows - up).coerceIn(0f, 1f)))
        }
    }

    private var printOf = ""
    private val loud = FloatArray(240)

    /** How loud the song was, drawn round a ring as it plays: a print of all of it by its end. */
    private fun Pen.print(b: Box, px: Float, song: SongAt) {
        if (printOf != song.key) {
            printOf = song.key
            loud.fill(0f)
        }
        val lv = levels(24)
        val at = min(loud.size - 1, (song.at * loud.size).toInt())
        if (song.playing) loud[at] = max(loud[at], min(1f, lv.withIndex().sumOf { (i, v) -> v * if (i < 8) 1.3 else 0.85 }.toFloat() / 24 * 1.6f))
        val r0 = b.r * 0.66f
        val out = b.r * 0.44f
        val inn = b.r * 0.22f
        width = 1.5f * px
        ring(b.cx, b.cy, r0, r0, white(0.14f))
        round = true
        width = max(1.5f * px, TAU * r0 / loud.size * 0.62f)
        begin()
        for ((i, v) in loud.withIndex()) {
            if (v == 0f) continue
            val a = i / loud.size.toFloat() * TAU - TAU / 4
            path.moveTo(b.cx + cos(a) * (r0 - v * inn), b.cy + sin(a) * (r0 - v * inn))
            path.lineTo(b.cx + cos(a) * (r0 + v * out), b.cy + sin(a) * (r0 + v * out))
        }
        stroke(RadialGradient(b.cx, b.cy, r0 + out, intArrayOf(col(true, 0.9f), col(false, 0.95f)), floatArrayOf((r0 - inn) / (r0 + out), 1f), Shader.TileMode.CLAMP))
        val a = song.at * TAU - TAU / 4
        disc(b.cx + cos(a) * r0, b.cy + sin(a) * r0, 3.5f * px, Color.WHITE)
    }

    /** The sound bent round into a flower of three layers, turning different ways. */
    private fun Pen.freaqy(b: Box, px: Float) {
        val n = 48
        val lv = levels(n)
        val kx = min(1.6f, b.rx / b.r)
        val ky = min(1.6f, b.ry / b.r)
        light = true
        width = 1.6f * px
        for (layer in 0 until 3) {
            val turn = (now * 0.00025f * (layer + 1) * (if (layer == 1) -1 else 1)) % TAU
            begin()
            for (k in 0 until n * 2) {
                val a = k / (n * 2f) * TAU + turn
                val r = b.r * (1 - layer * 0.22f) * (0.45f + lv[if (k < n) k else n * 2 - 1 - k] * 0.6f)
                to(b.cx + cos(a) * r * kx, b.cy + sin(a) * r * ky, k == 0)
            }
            path.close()
            fill(mix(layer / 2f, 0.14f))
            stroke(mix(layer / 2f, 0.8f))
        }
    }

    /** A web whose threads tremble with their part of the sound. */
    private fun Pen.spiderweb(b: Box, px: Float) {
        val spokes = 12
        val rings = 7
        val lv = levels(spokes)
        val sway = sin(now * 0.0003f) * 0.05f
        fun x(s: Int, ring: Int, a: Float) = b.cx + cos(a) * reach(lv[s], s, ring, rings) * b.rx
        fun y(s: Int, ring: Int, a: Float) = b.cy + sin(a) * reach(lv[s], s, ring, rings) * b.ry
        fun turn(s: Int) = s / spokes.toFloat() * TAU - TAU / 4 + sway
        width = 1.2f * px
        for (s in 0 until spokes) line(b.cx, b.cy, x(s, rings, turn(s)), y(s, rings, turn(s)), mix(0f, 0.35f))
        val all = mean(lv, 0, spokes)
        for (ring in 1..rings) {
            var ox = x(0, ring, turn(0))
            var oy = y(0, ring, turn(0))
            begin()
            path.moveTo(ox, oy)
            for (i in 1..spokes) {
                val s = i % spokes
                val nx = x(s, ring, turn(s))
                val ny = y(s, ring, turn(s))
                // Threads sag a little towards the middle.
                path.quadTo(b.cx + ((ox + nx) / 2 - b.cx) * 0.9f, b.cy + ((oy + ny) / 2 - b.cy) * 0.9f, nx, ny)
                ox = nx
                oy = ny
            }
            width = (1 + ring * 0.12f) * px
            stroke(mix(ring / rings.toFloat(), 0.35f + all * 0.6f))
        }
    }

    private fun reach(v: Float, s: Int, ring: Int, rings: Int) = 0.97f * (ring / rings.toFloat()) * (1 + v * 0.28f * sin(now * 0.006f + ring * 0.9f + s))

    /** Squares like a waffle's, pulsing out from the middle: bass there, treble in the corners. */
    private fun Pen.waffles(b: Box) {
        val n = 9
        val lv = levels(n)
        val step = b.r * 2 / n
        fun odd(k: Float) = max(1, k.toInt() - if (k.toInt() % 2 == 1) 0 else 1)
        val cols = odd(b.rx * 2 / step + 0.01f)
        val rows = odd(b.ry * 2 / step + 0.01f)
        val far = max(1f, (cols - 1) / 2f + (rows - 1) / 2f)
        for (i in 0 until cols) for (j in 0 until rows) {
            val d = min(n - 1, ((abs(i - (cols - 1) / 2f) + abs(j - (rows - 1) / 2f)) / far * (n - 1)).roundToInt())
            val s = step * (0.3f + lv[d] * 0.62f)
            box(b.cx - cols * step / 2 + i * step + (step - s) / 2, b.cy - rows * step / 2 + j * step + (step - s) / 2, s, s, mix(d / (n - 1f), 0.25f + lv[d] * 0.7f), s * 0.22f)
        }
    }

    /** A trellis of crossing lines, each bowing with its band. */
    private fun Pen.tralis(b: Box, px: Float) {
        val n = 10
        val lv = levels(n)
        val half = sqrt(0.5f)
        val side = sqrt(2f) * 0.98f
        light = true
        width = 1.5f * px
        for (dir in intArrayOf(1, -1)) for (k in 0 until n) {
            val x = (-0.5f + (k + 0.5f) / n) * side
            begin()
            for (p in 0..40) {
                val u = p / 40f
                val dx = x + sin(u * PI.toFloat() * 3 + (now * 0.003f) % TAU * dir + k) * lv[k] * side / n * 0.9f * sin(u * PI.toFloat())
                val y = (u - 0.5f) * side
                to(b.cx + (dx - y * dir) * half * b.rx, b.cy + (dx * dir + y) * half * b.ry, p == 0)
            }
            stroke(mix(k / (n - 1f), 0.3f + lv[k] * 0.6f))
        }
    }

    // ---------- shapes ----------

    private class Ring(val at: Long, val t: Float)

    private val rings = ArrayDeque<Ring>()

    /** Neon rings sent out from a glowing core on each beat, fading as they spread. */
    private fun Pen.neutrona(b: Box, px: Float, ms: Long) {
        val (low) = three()
        if (beat(ms) || ms - (rings.lastOrNull()?.at ?: 0) > 900) rings += Ring(ms, random())
        while (rings.isNotEmpty() && ms - rings.first().at >= 1800) rings.removeFirst()
        light = true
        for (r in rings) {
            val age = (ms - r.at) / 1800f
            val left = (1 - age).pow(1.5f)
            for ((thick, alpha) in neon) {
                width = thick * px
                ring(b.cx, b.cy, b.rx * (0.12f + age * 1.5f), b.ry * (0.12f + age * 1.5f), mix(r.t, left * alpha))
            }
        }
        glow(b.cx, b.cy, b.r * (0.17f + low * 0.22f) * 2.2f, col(true, 0.9f), col(false, 0.5f), col(false, 0f), at = floatArrayOf(0f, 0.4f, 1f))
    }

    private val turns = FloatArray(3)

    /** Three throwing stars, one inside another, spinning faster as the music gets busier. */
    private fun Pen.shuriken(b: Box, px: Float) {
        val (low, mid, high) = three()
        val busy = (low + mid + high) / 3
        val parts = floatArrayOf(low, mid, high)
        width = 1.4f * px
        for ((i, star) in stars.withIndex()) {
            val (points, size) = star
            turns[i] = (turns[i] + dt * (0.4f + busy * 5) * (if (i == 1) -1 else 1)) % TAU
            val outer = b.r * size * (1 + parts[i] * 0.4f)
            begin()
            for (k in 0 until points * 2) {
                val r = if (k % 2 == 1) outer * 0.32f else outer
                val a = k / (points * 2f) * TAU + turns[i]
                to(b.cx + cos(a) * r, b.cy + sin(a) * r, k == 0)
            }
            path.close()
            fill(RadialGradient(b.cx, b.cy, outer, intArrayOf(mix(i / 2f, 0.85f), mix(i / 2f, 0.25f)), floatArrayOf(0.1f, 1f), Shader.TileMode.CLAMP))
            stroke(mix(i / 2f, 0.95f))
        }
        rub { drawCircle(b.cx, b.cy, b.r * 0.07f, it) }
    }

    /** A blob that wobbles and stretches, its nucleus drifting inside it. */
    private fun Pen.amoeba(b: Box, px: Float) {
        val lv = levels(12)
        begin()
        for (i in 0 until 120) {
            val a = i / 120f * TAU
            var r = 1f
            for (k in 2..7) r += (0.05f + lv[k + if (k > 5) 4 else 0] * 0.22f) / (k * 0.6f) * sin(k * a + (now * 0.0006f * (1 + k * 0.2f)) % TAU * (if (k % 2 == 1) 1 else -1) + k)
            to(b.cx + cos(a) * r * 0.84f * b.rx, b.cy + sin(a) * r * 0.84f * b.ry, i == 0)
        }
        path.close()
        fill(RadialGradient(b.cx, b.cy, max(b.rx, b.ry), col(true, 0.5f), col(false, 0.3f), Shader.TileMode.CLAMP))
        width = 2.5f * px
        stroke(col(false, 0.9f))
        glow(b.cx + sin(now * 0.0005f) * b.r * 0.15f, b.cy + cos(now * 0.0004f) * b.r * 0.12f, b.r * (0.15f + bass * 0.12f), col(true, 0.9f), col(false, 0.15f))
    }

    private var gain = 1f

    /** The sound's own wave round a circle, each moment's drifting outwards and fading like something forgotten. */
    private fun Pen.amnesiac(b: Box, px: Float, w: Int, h: Int) {
        val k = kept(w, h)
        Canvas(k.other).run {
            drawColor(Color.TRANSPARENT, PorterDuff.Mode.SRC)
            drawBitmap(k.bitmap, 0f, 0f, null)
        }
        k.bitmap.eraseColor(Color.TRANSPARENT)
        val z = 1.035f
        k.smooth.alpha = 230
        k.pen.on.drawBitmap(k.other, null, RectF(b.cx - b.cx * z, b.cy - b.cy * z, b.cx + (w - b.cx) * z, b.cy + (h - b.cy) * z), k.smooth)
        k.smooth.alpha = 255
        val n = 128
        fun at(i: Int) = wave[((i % n) / n.toFloat() * (wave.size - 1)).toInt()]
        var peak = 0.05f
        for (i in 0 until n) peak = max(peak, abs(at(i)))
        gain = gain * 0.95f + min(4f, 0.8f / peak) * 0.05f
        k.pen.begin()
        for (i in 0 until n) {
            val a = i / n.toFloat() * TAU - TAU / 4
            val r = 0.42f + at(i) * 0.24f * gain
            k.pen.to(b.cx + cos(a) * r * b.rx, b.cy + sin(a) * r * b.ry, i == 0)
        }
        k.pen.path.close()
        k.pen.width = 2 * px
        k.pen.stroke(mix((sin(now * 0.0004f) + 1) / 2, 0.95f))
        k.show(on)
    }

    /** Strings of dark, glossy pearls, each swelling with its band. */
    private fun Pen.pearls(b: Box, px: Float) {
        val lv = levels(18)
        val c = colors.one
        width = px
        ring(b.cx, b.cy, b.rx * 0.86f, b.ry * 0.86f, white(0.14f))
        for (inner in booleanArrayOf(false, true)) {
            val n = if (inner) 9 else 18
            val at = if (inner) 0.5f else 0.86f
            for (i in 0 until n) {
                val v = lv[if (inner) i * 2 else i]
                val a = i / n.toFloat() * TAU + (now * 0.00012f) % TAU * if (inner) -1 else 1
                val x = b.cx + cos(a) * b.rx * at
                val y = b.cy + sin(a) * b.ry * at
                val r = b.r * (if (inner) 0.085f else 0.1f) * (0.75f + v * 0.8f)
                val body = Tone((c.h + i * 9) % 360, min(70f, c.s), 40 + v * 25).color(0.95f)
                disc(x, y, r, RadialGradient(x - r * 0.35f, y - r * 0.4f, r * 1.45f, intArrayOf(white(0.95f), body, c.color(0.95f, l = 10f, s = min(50f, c.s))), floatArrayOf(0f, 0.28f, 1f), Shader.TileMode.CLAMP))
            }
        }
    }

    private var spin = 0f

    /** A mirror ball on its string, flashing with the treble and throwing spots of light around. */
    private fun Pen.disco(b: Box, px: Float) {
        val (_, mid, high) = three()
        spin = (spin + dt * (0.35f + mid * 1.2f)) % TAU
        val r = b.r * 0.8f
        val tone = colors.one
        width = 1.5f * px
        line(b.cx, 0f, b.cx, b.cy - r, white(0.35f))
        light = true
        for (i in 0 until 26) {
            val lon = i * 2.39996f + spin
            val seen = cos(lon)
            if (seen < 0) continue
            disc(b.cx + sin(lon) * b.rx * 1.05f, b.cy + sin(i * 12.9898f) * 1.2f * b.ry * 0.85f, (2.5f + seen * 4 + high * 5) * px, mix((i % 5) / 4f, (0.25f + high * 0.6f) * seen))
        }
        light = false
        disc(b.cx, b.cy, r, tone.color(l = 14f, s = 12f))
        val rows = 12
        val cols = 24
        for (row in 0 until rows) {
            val lat = -PI.toFloat() / 2 + (row + 0.5f) / rows * PI.toFloat()
            val cl = cos(lat)
            for (c in 0 until cols) {
                val lon = c / cols.toFloat() * TAU + spin
                val z = cos(lon) * cl
                if (z <= 0.02f) continue
                val lit = max(0f, -sin(lon) * 0.4f * cl - sin(lat) * 0.5f + z * 0.5f)
                val flash = if (sin(c * 7.1f + row * 3.7f + now * 0.004f) > 0.93f - high * 0.2f) 0.6f + high * 0.4f else 0f
                val fw = TAU * r * cl / cols * max(0.12f, cos(lon)) * 0.86f
                val fh = PI.toFloat() * r / rows * 0.86f * max(0.25f, cl)
                box(b.cx + sin(lon) * cl * r - fw / 2, b.cy + sin(lat) * r - fh / 2, fw, fh, tone.color(l = min(95f, 22 + lit * 55 + flash * 45), s = 22f))
            }
        }
    }

    /** A record on a turntable, nudged by the bass like a DJ's hand; its arm moves in as the song goes on. */
    private fun Pen.scratch(b: Box, px: Float, song: SongAt) {
        val (low, _, high) = three()
        if (song.playing) spin = (spin + dt * (33.3f / 60) * TAU + sin(now * 0.025f) * low * low * 0.12f * frames) % TAU
        val r = b.r * 0.95f
        disc(b.cx, b.cy, r, Color.argb(235, 8, 8, 10))
        width = px
        var g = r * 0.38f
        while (g < r * 0.97f) {
            ring(b.cx, b.cy, g, g, white(0.06f))
            g += r * 0.025f
        }
        // Light catching the grooves, turning with the record.
        val grooves = Path().apply {
            fillType = Path.FillType.EVEN_ODD
            addCircle(b.cx, b.cy, r * 0.97f, Path.Direction.CW)
            addCircle(b.cx, b.cy, r * 0.36f, Path.Direction.CW)
        }
        on.withClip(grooves) {
            for (half in 0..1) {
                begin()
                path.moveTo(b.cx, b.cy)
                path.arcTo(RectF(b.cx - r, b.cy - r, b.cx + r, b.cy + r), (spin / TAU + half / 2f) * 360 - 10.3f, 20.6f)
                path.close()
                fill(white(0.07f + high * 0.08f))
            }
        }
        disc(b.cx, b.cy, r * 0.33f, col(false, 1f))
        width = 2 * px
        ring(b.cx, b.cy, r * 0.25f, r * 0.25f, col(true, 0.9f))
        line(b.cx + cos(spin) * r * 0.06f, b.cy + sin(spin) * r * 0.06f, b.cx + cos(spin) * r * 0.3f, b.cy + sin(spin) * r * 0.3f, white(0.55f))
        disc(b.cx, b.cy, r * 0.025f, Color.rgb(221, 221, 221))
        val nr = r * (0.92f - song.at * 0.52f)
        val metal = Color.argb(240, 225, 225, 230)
        width = 4 * px
        round = true
        line(b.cx + r * 0.95f, b.cy - r * 0.9f, b.cx + cos(-0.35f) * nr, b.cy + sin(-0.35f) * nr, metal)
        disc(b.cx + r * 0.95f, b.cy - r * 0.9f, 7 * px, metal)
    }

    /** A striped sun sinking behind mountains the sound draws, and a grid rushing towards you. */
    private fun Pen.retrospect(b: Box, px: Float, w: Int, h: Int) {
        val n = 32
        val lv = levels(n)
        spin = (spin + dt * (0.25f + mean(lv, 0, n) * 2.2f)) % 1
        val horizon = b.cy + b.r * 0.15f
        val sr = b.r * 0.62f
        val sy = horizon - sr * 0.35f
        disc(b.cx, sy, sr * (0.95f + bass * 0.08f), down(sy - sr, sy + sr, col(true, 1f), col(false, 1f)))
        rub { p ->
            for (i in 0 until 6) (sy + sr * (0.05f + i * 0.16f)).let { drawRect(b.cx - sr * 1.1f, it, b.cx + sr * 1.1f, it + sr * (0.03f + i * 0.012f), p) }
            drawRect(0f, horizon, w.toFloat(), h.toFloat(), p)
        }
        val bottom = min(h.toFloat(), b.cy + b.r * 1.3f)
        width = 1.2f * px
        for (k in -10..10) line(b.cx + k * b.rx / 10 * 0.15f, horizon, b.cx + k * b.rx / 10 * 1.6f, bottom, col(false, 0.75f))
        for (i in 0 until 10) {
            val z = (i + spin) / 10
            val y = horizon + (bottom - horizon) * z * z
            line(b.cx - b.rx, y, b.cx + b.rx, y, col(false, 0.15f + z * 0.7f))
        }
        begin()
        path.moveTo(b.cx - b.rx, horizon)
        for (i in 0..64) {
            val d = abs(i / 64f - 0.5f) * 2
            path.lineTo(b.cx - b.rx + i / 64f * b.rx * 2, horizon - (0.12f + lv[min(n - 1, (d * (n - 1)).toInt())] * 0.6f) * b.r * 0.6f * (0.35f + d))
        }
        path.lineTo(b.cx + b.rx, horizon)
        path.close()
        fill(colors.one.let { it.color(0.94f, l = 8f, s = min(60f, it.s)) })
        width = 1.3f * px
        stroke(col(false, 0.9f))
    }

    private class Star(val arm: Int, val d: Float, val off: Float, val size: Float, val twinkle: Float)

    private val sky by lazy {
        List(500) { i ->
            val d = random().pow(0.7f)
            Star(i % 2, d, (random() - 0.5f) * (0.9f - d * 0.5f), random(), random() * TAU)
        }
    }

    /** A spiral of stars round a glowing core, faster with the bass, twinkling with the treble. */
    private fun Pen.galaxy(b: Box, px: Float) {
        val (low, mid, high) = three()
        spin = (spin + dt * (0.12f + (low + mid) * 0.9f)) % TAU
        glow(b.cx, b.cy, b.r * (0.32f + low * 0.22f), col(true, 0.85f), col(false, 0f))
        for (s in sky) {
            val a = s.arm * PI.toFloat() + s.d * 4.2f + s.off + spin
            val size = px * (1.4f + s.size * 2.2f + high * 1.5f)
            val alpha = min(1f, 0.3f + 0.7f * (0.5f + 0.5f * sin(now * 0.004f + s.twinkle)) * (0.3f + high))
            box(b.cx + cos(a) * s.d * b.rx * 1.1f - size / 2, b.cy + sin(a) * s.d * b.ry * 0.85f - size / 2, size, size, mix(1 - min(3, (s.d * 4).toInt()) / 3f, alpha))
        }
    }

    // ---------- colour and light ----------

    /** Soft blobs rising and sinking, swelling with the music. */
    private fun Pen.lava(b: Box) {
        val (low, mid, high) = three()
        val parts = floatArrayOf(low, mid, high)
        light = true
        for (i in 0 until 7) {
            val t = now * (0.00009f + i * 0.000013f) + i * 1.7f
            val c = i / 6f
            glow(
                b.cx + sin(t * 1.3f + i) * b.rx * 0.72f, b.cy + sin(t) * b.ry * 0.9f, b.r * (0.42f + 0.12f * sin(t * 2.1f + i) + parts[i % 3] * 0.4f),
                mix(c, 0.75f), mix(c, 0.45f), mix(c, 0f), at = floatArrayOf(0f, 0.5f, 1f),
            )
        }
    }

    /** Curtains of northern lights, rising and rippling. */
    private fun Pen.aurora(b: Box) {
        val n = 24
        val lv = levels(n)
        val x0 = b.cx - b.rx * 1.1f
        light = true
        for (k in 0 until 3) {
            val base = b.cy + b.ry * (0.45f - k * 0.14f)
            fun y(u: Float) = base + sin(u * 5 + (now * 0.0005f * (k + 1)) % TAU + k * 2) * b.ry * 0.12f + sin(u * 11 - (now * 0.0009f) % TAU) * b.ry * 0.04f
            begin()
            for (p in 0..60) {
                val u = p / 60f
                to(x0 + u * b.rx * 2.2f, y(u) - b.ry * (0.55f + lv[min(n - 1, (u * n).toInt())] * 1.1f) * sin(u * PI.toFloat()), p == 0)
            }
            for (p in 60 downTo 0) path.lineTo(x0 + p / 60f * b.rx * 2.2f, y(p / 60f))
            path.close()
            fill(down(base + b.ry * 0.1f, base - b.ry * 1.8f, mix(k / 2f, 0f), mix(k / 2f, 0.55f), mix(1 - k / 2f, 0.25f), mix(1 - k / 2f, 0f), at = floatArrayOf(0f, 0.1f, 0.45f, 1f)))
        }
    }

    /** Three soft-edged fields of colour, like a Rothko painting, breathing with the music. */
    private fun Pen.rothko(b: Box, px: Float) {
        val (low, mid, high) = three()
        val tall = b.ry * 1.9f
        val parts = arrayOf(floatArrayOf(0.42f + low * 0.12f, 0f, low), floatArrayOf(0.18f + mid * 0.05f, 0.5f, mid), floatArrayOf(0.4f - low * 0.12f, 1f, high))
        val sum = parts.sumOf { it[0].toDouble() }.toFloat()
        var y = b.cy - tall / 2
        for ((part, t, v) in parts) {
            val hh = tall * part / sum
            // Painted a few times, each a little smaller, for soft edges.
            for (layer in 0 until 5) {
                val inset = (4 - layer) * 3 * px + 2 * px
                box(b.cx - b.rx * 0.88f + inset, y + inset + 3 * px, b.rx * 1.76f - inset * 2, hh - inset * 2 - 6 * px, mix(t, 0.12f + v * 0.1f))
            }
            y += hh
        }
    }

    private class Cell(val lane: Int, var x: Float, val speed: Float, val size: Float, val t: Float)

    private val cells by lazy { List(46) { Cell(it % 5, random(), 0.7f + random() * 0.6f, 0.8f + random() * 0.5f, random()) } }

    /** Cells flowing along winding vessels, faster with the bass. */
    private fun Pen.bloodstream(b: Box, px: Float) {
        val (low, mid) = three()
        val x0 = b.cx - b.rx * 1.05f
        val wid = b.rx * 2.1f
        fun y(lane: Float, u: Float) = b.cy + (lane - 2) * b.ry * 0.36f + sin(u * PI.toFloat() * 2.4f + (now * 0.0007f) % TAU + lane * 0.8f) * b.ry * 0.2f
        width = 6 * px
        for (wall in floatArrayOf(-0.6f, 4.6f)) {
            begin()
            for (p in 0..50) to(x0 + p / 50f * wid, y(wall, p / 50f), p == 0)
            stroke(col(false, 0.18f))
        }
        for (c in cells) {
            c.x += dt * (0.05f + low * 0.9f + mid * 0.3f) * c.speed * 0.5f
            if (c.x > 1.05f) c.x -= 1.1f
            val x = x0 + c.x * wid
            val yy = y(c.lane.toFloat(), c.x)
            val r = b.r * 0.075f * c.size * (1 + low * 0.35f)
            on.withRotation(atan2(y(c.lane.toFloat(), c.x + 0.01f) - yy, wid * 0.01f) * 360 / TAU, x, yy) {
                oval(x, yy, r * 1.25f, r, mix(c.t, 0.85f))
                oval(x, yy, r * 0.55f, r * 0.42f, Color.argb(56, 0, 0, 0))
            }
        }
    }

    private class Spark(val band: Int, var a: Float, val r: Float, val dir: Int)

    private val sparks by lazy { List(64) { Spark(it % 16, random() * TAU, 0.25f + random() * 0.75f, if (it % 2 == 1) 1 else -1) } }

    /** Points of light circling at the speed of their band, leaving fading trails. */
    private fun Pen.trails(b: Box, px: Float, w: Int, h: Int) {
        val lv = levels(16)
        val k = kept(w, h)
        k.fade(0.07f)
        for (p in sparks) {
            val v = lv[p.band]
            p.a = (p.a + dt * (0.3f + v * 3.2f) * p.dir) % TAU
            val r = p.r * (0.85f + v * 0.3f)
            k.pen.disc(b.cx + cos(p.a) * r * b.rx, b.cy + sin(p.a) * r * b.ry, px * (1.5f + v * 3.5f), mix(p.band / 15f, 0.85f))
        }
        k.show(on)
    }

    private class Puff(val at: Long, val x: Float, val vx: Float, val vy: Float, val t: Float, val life: Float)

    private var puffs = listOf<Puff>()
    private var due = 0f

    /** Clouds of vapour puffed out from below, swaying as they rise. */
    private fun Pen.vape(b: Box, ms: Long) {
        val (low) = three()
        due = min(3f, due + dt * (8 + low * 30))
        puffs = puffs.filter { ms - it.at < it.life }
        while (due >= 1 && puffs.size < 90) {
            due -= 1
            puffs += Puff(ms, (random() - 0.5f) * 0.25f, (random() - 0.5f) * 0.1f, 0.22f + random() * 0.2f, random(), 2600 + random() * 1600)
        }
        light = true
        for (p in puffs) {
            val age = (ms - p.at) / 1000f
            val f = (ms - p.at) / p.life
            glow(
                b.cx + (p.x + p.vx * age + sin(age * 1.4f + p.t * 6) * 0.06f) * b.rx * 1.6f, b.cy + b.ry * 1.05f - p.vy * age * b.ry * 1.2f, b.r * (0.12f + f * 0.8f),
                mix(p.t, 0.32f * sin(PI.toFloat() * min(1f, f * 1.4f))), mix(p.t, 0f),
            )
        }
    }

    private class Brush(var x: Float, var y: Float, var a: Float, val t: Float)

    private var brushes = listOf<Brush>()

    /** Brushes wandering about, broader and quicker with the music; the painting slowly fades. */
    private fun Pen.hyperpaint(b: Box, px: Float, w: Int, h: Int, ms: Long) {
        val k = kept(w, h)
        k.fade(0.012f)
        val (low, mid, high) = three()
        val busy = (low + mid + high) / 3
        if (brushes.isEmpty()) brushes = List(5) { Brush(b.cx, b.cy, it * 1.26f, it / 4f) }
        k.pen.round = true
        k.pen.width = px * (3 + busy * 26 + low * 10)
        for (p in brushes) {
            p.a += dt * sin(now * 0.0007f + p.t * 9) * 2.4f
            val far = b.r * dt * (0.35f + busy * 2.2f)
            val x = p.x + cos(p.a) * far
            val y = p.y + sin(p.a) * far
            // Near the edge, back towards the middle.
            if (hypot((x - b.cx) / b.rx, (y - b.cy) / b.ry) > 1.1f) p.a = atan2(b.cy - y, b.cx - x) + random() - 0.5f
            k.pen.line(p.x, p.y, x, y, mix(p.t, 0.55f))
            p.x = x
            p.y = y
        }
        if (beat(ms)) {
            val p = brushes.random()
            repeat(6) { k.pen.disc(p.x + (random() - 0.5f) * b.r * 0.4f, p.y + (random() - 0.5f) * b.r * 0.4f, px * (2 + random() * 6), mix(p.t, 0.7f)) }
        }
        k.show(on)
    }

    private companion object {
        /** How thick and how bright each pass of a neon ring is. */
        val neon = listOf(14 to 0.12f, 5 to 0.35f, 2 to 0.9f)

        /** The points and the size of each star. */
        val stars = listOf(4 to 1f, 6 to 0.66f, 8 to 0.38f)
    }
}
