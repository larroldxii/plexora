package com.plexora.core

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sign
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan
import kotlin.math.tanh

// Two songs mixed into each other (Mixing.kt says where): the first kept in time with the second,
// and what's heard of each as the one takes over from the other.
//
// The Windows app has the same in Rust (core/src/player/blend.rs): change both together.

/** What's heard of a song at one moment. */
data class HeardOf(
    val gain: Double = 1.0,
    /** How much of its bass, 0 to 1. */
    val bass: Double = 1.0,
    /** How much of its highest notes, 0 to 1. */
    val treble: Double = 1.0,
    /** Only what's above this many Hz (0: everything)... */
    val above: Double = 0.0,
    /** ...and below this (0: everything). */
    val below: Double = 0.0,
)

/** 0 before [from], 1 after [to], smoothly in between. */
private fun ease(t: Double, from: Double, to: Double): Double {
    val x = ((t - from) / (to - from)).coerceIn(0.0, 1.0)
    return x * x * (3 - 2 * x)
}

/**
 * What's heard of the song ending and the one starting, [at] (0 to 1) of the way through. At the
 * start the first is whole, and at the end the second.
 */
fun MixStyle.shape(at: Double): Pair<HeardOf, HeardOf> {
    val t = at.coerceIn(0.0, 1.0)
    fun rising(from: Double, to: Double) = sin(((t - from) / (to - from)).coerceIn(0.0, 1.0) * PI / 2)
    fun falling(from: Double, to: Double) = cos(((t - from) / (to - from)).coerceIn(0.0, 1.0) * PI / 2)
    return when (this) {
        MixStyle.BLEND -> {
            // (both at full loudness in the middle would stand out)
            val both = 1 - 0.18 * sin(PI * t)
            val x = ease(t, 0.45, 0.55)
            HeardOf(falling(0.5, 1.0) * both, bass = 1 - x) to HeardOf(rising(0.0, 0.5) * both, bass = x)
        }
        MixStyle.RISE -> HeardOf(falling(0.7, 1.0), above = 20 * 200.0.pow(t)) to HeardOf(rising(0.0, 0.6), bass = ease(t, 0.35, 0.55))
        MixStyle.MELT -> HeardOf(falling(0.4, 1.0), below = 20_000 * 0.01.pow(t)) to HeardOf(rising(0.1, 0.9), bass = ease(t, 0.5, 0.75))
        else -> HeardOf(falling(0.0, 1.0)) to HeardOf(rising(0.0, 1.0))
    }
}

/** The same for a mix drawn by hand. */
private fun MixCurves.shape(at: Double): Pair<HeardOf, HeardOf> {
    val x = at.coerceIn(0.0, 1.0) * 4
    val i = min(x.toInt(), 3)
    fun one(c: SongCurves): HeardOf {
        fun v(l: List<Float>) = l[i] + (l[i + 1] - l[i]).toDouble() * (x - i)
        // (both all the time, wherever the line is, so that neither is heard coming on)
        val filtered = c.filter.any { it != 0f }
        val f = v(c.filter)
        return HeardOf(
            v(c.volume), v(c.bass), v(c.treble),
            above = if (filtered) 20 * 200.0.pow(max(f, 0.0)) else 0.0,
            below = if (filtered) 20_000 * 0.01.pow(max(-f, 0.0)) else 0.0,
        )
    }
    return one(a) to one(b)
}

/** What's heard of both, [at] (0 to 1) of the way through. */
fun Handover.shape(at: Double): Pair<HeardOf, HeardOf> = curves?.shape(at) ?: style.shape(at)

/** A style as curves, to go on from by hand. */
fun MixStyle.curves(): MixCurves {
    val steps = List(5) { shape(it / 4.0) }
    fun one(l: List<HeardOf>) = SongCurves(
        l.map { it.gain.toFloat() }, l.map { it.bass.toFloat() }, l.map { it.treble.toFloat() },
        l.map { (if (it.above > 0) ln(it.above / 20) / ln(200.0) else if (it.below > 0) -ln(it.below / 20_000) / ln(0.01) else 0.0).toFloat() },
    )
    return MixCurves(one(steps.map { it.first }), one(steps.map { it.second })).sound()
}

/** A filter that can be moved while it runs (Andrew Simper's state variable filter), for each channel. */
private class Svf(private val rate: Double, channels: Int) {
    private var a1 = 0.0
    private var a2 = 0.0
    private var a3 = 0.0
    private val z1 = DoubleArray(channels)
    private val z2 = DoubleArray(channels)
    private var low = 0.0
    private var high = 0.0

    fun at(hz: Double) {
        val g = tan(PI * min(hz / rate, 0.49))
        a1 = 1 / (1 + g * (g + K))
        a2 = g * a1
        a3 = g * a2
    }

    private fun run(c: Int, x: Double) {
        val v3 = x - z2[c]
        val v1 = a1 * z1[c] + a2 * v3
        val v2 = z2[c] + a2 * z1[c] + a3 * v3
        z1[c] = 2 * v1 - z1[c]
        z2[c] = 2 * v2 - z2[c]
        low = v2
        high = x - K * v1 - v2
    }

    fun below(c: Int, x: Double): Double {
        run(c, x)
        return low
    }

    fun above(c: Int, x: Double): Double {
        run(c, x)
        return high
    }

    private companion object {
        val K = sqrt(2.0)
    }
}

/** One song's filters. */
private class Strip(rate: Int, channels: Int) {
    private val bass = Svf(rate.toDouble(), channels).apply { at(180.0) }
    private val treble = Svf(rate.toDouble(), channels).apply { at(3000.0) }
    private val above = Svf(rate.toDouble(), channels)
    private val below = Svf(rate.toDouble(), channels)
    var now = HeardOf()
        private set

    fun set(h: HeardOf) {
        if (h.above > 0) above.at(h.above)
        if (h.below > 0) below.at(h.below)
        now = h
    }

    fun run(c: Int, x: Double): Double {
        // (always run, so that it's ready when it's needed)
        var y = now.bass * x + (1 - now.bass) * bass.above(c, x)
        y = now.treble * y + (1 - now.treble) * treble.below(c, y)
        if (now.above > 0) y += edge(now.above / 20) * (above.above(c, y) - y)
        if (now.below > 0) y += edge(20_000 / now.below) * (below.below(c, y) - y)
        return y
    }

    /** How much of a filter is heard, by how far it's from letting everything through: it comes on, and goes off, without a jump. */
    private fun edge(far: Double) = (ln(far) / 0.25).coerceIn(0.0, 1.0)
}

/** Samples that are added at the end and taken from the front. */
class Samples {
    private var data = FloatArray(8192)
    private var from = 0
    private var to = 0
    val size: Int get() = to - from

    operator fun get(i: Int): Float = data[from + i]

    fun add(x: Float) {
        if (to == data.size) room(1)
        data[to++] = x
    }

    fun add(x: FloatArray, n: Int) {
        if (to + n > data.size) room(n)
        x.copyInto(data, to, 0, n)
        to += n
    }

    fun drop(n: Int) {
        from += min(n, size)
    }

    private fun room(n: Int) {
        val into = if ((size + n) * 2 > data.size) FloatArray(max(data.size * 2, (size + n) * 2)) else data
        data.copyInto(into, 0, from, to)
        to -= from
        from = 0
        data = into
    }
}

/**
 * Plays sound faster or slower without changing its pitch: short pieces of it, overlapping, each
 * taken from where it goes on best from the one before (WSOLA).
 */
class Stretch(rate: Int, private val ch: Int, private val speed: Double) {
    /** Half a piece: how far apart they start. */
    private val hop = rate / 40

    /** How far around its place a piece is looked for. */
    private val seek = hop / 2
    private val input = Samples()

    /** Frames of the song before [input]. */
    private var dropped = 0
    private var pieces = 0
    private var last = 0
    private val plain = abs(speed - 1) < 1e-4
    var ended = false
        private set

    /** Takes in more of the song and adds what's ready to [out]. */
    fun feed(x: FloatArray, n: Int, out: Samples) {
        if (plain) return out.add(x, n)
        input.add(x, n)
        while (piece(out)) Unit
    }

    /** There's no more of the song: silence from here on. */
    fun end(out: Samples) {
        if (!ended && !plain) {
            val n = (3 * hop + 2 * seek) * ch
            input.add(FloatArray(n), n)
            while (piece(out)) Unit
        }
        ended = true
    }

    private fun x(f: Int, c: Int) = input[(f - dropped) * ch + c]

    private fun mono(f: Int): Float {
        var s = 0f
        for (c in 0 until ch) s += x(f, c)
        return s
    }

    private fun place(piece: Int) = (piece.toDouble() * hop * speed).toInt()

    private fun piece(out: Samples): Boolean {
        val want = place(pieces)
        if (want + seek + 2 * hop > dropped + input.size / ch) return false
        if (pieces == 0) {
            // The first half of the first piece is the song itself.
            for (f in 0 until hop) for (c in 0 until ch) out.add(x(f, c))
            pieces = 1
            return true
        }
        // Where it goes on most like the last piece would have.
        val next = last + hop
        val like = FloatArray((hop + 3) / 4) { mono(next + it * 4) }
        var best = -Float.MAX_VALUE
        var from = want
        fun look(a: Int, b: Int, step: Int) {
            for (p in a..b step step) {
                var dot = 0f
                var power = 1e-9f
                for (i in like.indices) {
                    val v = mono(p + i * 4)
                    dot += like[i] * v
                    power += v * v
                }
                val s = dot / sqrt(power)
                if (s > best) {
                    best = s
                    from = p
                }
            }
        }
        val low = max(want - seek, dropped)
        val high = want + seek
        look(low, high, 8)
        look(max(from - 7, low), min(from + 7, high), 1)
        for (i in 0 until hop) {
            val w = (0.5 - 0.5 * cos(PI * (i + 0.5) / hop)).toFloat()
            for (c in 0 until ch) out.add(x(next + i, c) * (1 - w) + x(from + i, c) * w)
        }
        last = from
        pieces++
        // Nothing before the next piece's place, or the last one's end, is needed again.
        val keep = min(last + hop, place(pieces) - seek)
        if (keep > dropped) {
            input.drop((keep - dropped) * ch)
            dropped = keep
        }
        return true
    }
}

/** A mix under way, at the next song's rate and channels. */
class Blend(private val how: Handover, rate: Int, private val ch: Int) {
    /** How many frames it takes, and how many have been. */
    val length = max((how.secs * rate).toLong(), 1)
    var done = 0L
        private set
    val over: Boolean get() = done >= length
    private val stretch = Stretch(rate, ch, how.rate)
    private val ready = Samples()
    private val out = Strip(rate, ch)
    private val into = Strip(rate, ch)
    private var wasOut = 1.0
    private var wasInto = 0.0

    /** More of the song ending is needed for the next [n] frames. */
    fun shortOf(n: Int): Boolean = !stretch.ended && ready.size / ch < n

    /** [n] samples of the song ending. */
    fun feed(x: FloatArray, n: Int) = stretch.feed(x, n, ready)

    fun end() = stretch.end(ready)

    /** Mixes the song ending into [b], [frames] of the one starting. What comes after the mix is left as it is. */
    fun run(b: FloatArray, frames: Int) {
        for (f in 0 until frames) {
            if (over) return
            val i = done % STEP
            if (i == 0L) {
                val start = how.shape(0.0)
                wasOut = if (done == 0L) start.first.gain else out.now.gain
                wasInto = if (done == 0L) start.second.gain else into.now.gain
                val (o, n) = how.shape((done + STEP).toDouble() / length)
                out.set(o)
                into.set(n)
            }
            val part = (i + 1).toDouble() / STEP
            val ga = wasOut + (out.now.gain - wasOut) * part
            val gb = wasInto + (into.now.gain - wasInto) * part
            for (c in 0 until ch) {
                val a = if (c < ready.size) ready[c].toDouble() else 0.0
                b[f * ch + c] = soft((out.run(c, a) * ga + into.run(c, b[f * ch + c].toDouble()) * gb).toFloat())
            }
            ready.drop(ch)
            done++
        }
    }

    /** Two songs can add up past full scale: gently kept under it. */
    private fun soft(x: Float): Float {
        val a = abs(x)
        return if (a <= 0.95f) x else sign(x) * (0.95f + 0.05f * tanh((a - 0.95f) / 0.05f))
    }

    private companion object {
        /** The filters move this often, in frames. */
        const val STEP = 32L
    }
}

/** Turns sound at one rate into another, a piece at a time. */
class Rates(from: Int, to: Int, private val ch: Int) {
    private val same = from == to
    private val ratio = from.toDouble() / to
    private val wide = max(ratio, 1.0)
    private val half = (16 * wide).toInt() + 1
    private val table = if (same) emptyArray() else Array(PHASES + 1) { p ->
        FloatArray(2 * half + 1) { i ->
            val d = (i - half - p.toDouble() / PHASES) / wide
            val s = if (abs(d) < 1e-9) CUTOFF else sin(PI * CUTOFF * d) / (PI * d)
            (if (abs(d) > 16) 0.0 else s * (0.5 + 0.5 * cos(PI * d / 16)) / wide).toFloat()
        }
    }
    private val input = Samples().apply { if (!same) add(FloatArray(half * ch), half * ch) }
    private var at = half.toDouble()

    /** Takes in [n] samples and gives those that are ready to [out]. */
    fun feed(x: FloatArray, n: Int, out: (FloatArray, Int) -> Unit) {
        if (same) return out(x, n)
        input.add(x, n)
        val have = input.size / ch
        val made = FloatArray((((have - half - at) / ratio).toInt() + 2).coerceAtLeast(0) * ch)
        var k = 0
        while (at + half + 1 < have) {
            val i = at.toInt()
            val taps = table[((at - i) * PHASES).roundToInt()]
            for (c in 0 until ch) {
                var sum = 0f
                for (j in taps.indices) sum += taps[j] * input[(i - half + j) * ch + c]
                made[k++] = sum
            }
            at += ratio
        }
        val done = at.toInt() - half
        if (done > 0) {
            input.drop(done * ch)
            at -= done
        }
        if (k > 0) out(made, k)
    }

    private companion object {
        const val PHASES = 256
        const val CUTOFF = 0.94
    }
}
