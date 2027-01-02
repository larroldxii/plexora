package com.plexora.core

import kotlinx.serialization.SerialName
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import java.io.File
import java.io.IOException
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

// Mixing a playlist's songs into each other, as a DJ would: what has to be known about each song
// (its tempo, where its beats fall, its key, where its music really starts and ends), and from two
// songs, where the one goes into the other. How that sounds is in Blend.kt.
//
// The Windows app has the same in Rust (core/src/mix.rs): change both together.

/** Where the beats are, near one end of a song. */
@Serializable
data class Beats(
    val bpm: Double = 0.0,
    /** When one that starts a bar falls, in seconds into the song. */
    val at: Double = 0.0,
    /** They're steady and clear enough to mix on. */
    val sure: Boolean = false,
) {
    val period: Double get() = 60 / max(bpm, 1.0)
}

/** What's known about a song for mixing it. */
@Serializable
data class MixFacts(
    val len: Double,
    /** When something is first heard, and when the music ends or has mostly faded out, in seconds. */
    val start: Double,
    val end: Double,
    val head: Beats,
    val tail: Beats,
    /** 0 to 11: C major to B major; 12 to 23: C minor to B minor; -1: none found. */
    val key: Int,
) {
    /** The tempo to show, or 0 when it has none that's clear. */
    val bpm: Int get() = (if (head.sure) head.bpm else if (tail.sure) tail.bpm else 0.0).roundToInt()

    /** The key on the Camelot wheel, such as "8A", and by name, such as "A minor". Empty: none found. */
    val camelot: String get() = wheel(key)?.let { (n, major) -> "$n${if (major) "B" else "A"}" }.orEmpty()
    val keyName: String get() = if (key < 0) "" else "${NOTES[key % 12]} ${if (key < 12) "major" else "minor"}"
}

private val NOTES = listOf("C", "D♭", "D", "E♭", "E", "F", "F♯", "G", "A♭", "A", "B♭", "B")

/** A key's place on the Camelot wheel, on which neighbours go together: 1 to 12, and whether it's major. */
internal fun wheel(key: Int): Pair<Int, Boolean>? = when (key) {
    in 0..11 -> (key * 7 + 7) % 12 + 1 to true
    in 12..23 -> ((key - 12 + 3) * 7 + 7) % 12 + 1 to false
    else -> null
}

/** Whether two keys sound well together: the same, or next to each other on the wheel. */
fun keysFit(a: Int, b: Int): Boolean {
    val (na, ma) = wheel(a) ?: return false
    val (nb, mb) = wheel(b) ?: return false
    return na == nb || ma == mb && (na - nb).mod(12) in setOf(1, 11)
}

/** How one song goes into the next. */
@Serializable
enum class MixStyle(val title: String, val about: String) {
    @SerialName("auto") AUTO("Auto", "Plexora picks what suits the two songs."),
    @SerialName("blend") BLEND("Blend", "Both songs play together, and the bass passes from one to the other halfway."),
    @SerialName("fade") FADE("Fade", "The first song fades out while the next fades in."),
    @SerialName("rise") RISE("Rise", "The first song thins out upwards, as if it lifts off, while the next comes in under it."),
    @SerialName("melt") MELT("Melt", "The first song gets duller and sinks away under the next."),
    @SerialName("own") OWN("Own", "As you draw it."),
    @SerialName("cut") CUT("Cut", "The next song starts at once, on the beat."),
    @SerialName("off") OFF("No mix", "The next song starts when this one ends."),
}

/**
 * What's heard of a song during a mix, at five moments from its start to its end, with straight lines
 * between them: its volume, bass and treble (0 to 1), and a filter (-1: only the lowest notes, 0:
 * everything, 1: only the highest).
 */
@Serializable(with = SongCurves.AsLists::class)
data class SongCurves(val volume: List<Float>, val bass: List<Float>, val treble: List<Float>, val filter: List<Float>) {
    val all: List<List<Float>> get() = listOf(volume, bass, treble, filter)

    fun with(line: Int, point: Int, to: Float): SongCurves = of(all.mapIndexed { i, l -> if (i == line) l.mapIndexed { k, v -> if (k == point) to else v } else l })

    /** As the Windows app keeps them: four lists of five. */
    object AsLists : KSerializer<SongCurves> {
        private val lists = ListSerializer(ListSerializer(Float.serializer()))
        override val descriptor = lists.descriptor
        override fun serialize(encoder: Encoder, value: SongCurves) = encoder.encodeSerializableValue(lists, value.all)
        override fun deserialize(decoder: Decoder): SongCurves {
            val l = decoder.decodeSerializableValue(lists)
            if (l.size != 4 || l.any { it.size != 5 }) throw SerializationException("Not curves: $l")
            return of(l)
        }
    }

    companion object {
        fun of(l: List<List<Float>>) = SongCurves(l[0], l[1], l[2], l[3])
    }
}

/** The same for the song ending ([a]) and the one starting ([b]). */
@Serializable
data class MixCurves(val a: SongCurves, val b: SongCurves) {
    /**
     * Without what would be heard as a jump: the mix starts with all of the first song, and ends with
     * all of the second and none of the first.
     */
    fun sound(): MixCurves {
        fun one(c: SongCurves, first: Boolean) = SongCurves.of(
            c.all.mapIndexed { line, l ->
                l.mapIndexed { i, v ->
                    if (fixed(first, line, i)) (if (line == 3 || first && i == 4) 0f else 1f)
                    else if (v.isFinite()) v.coerceIn(if (line == 3) -1f else 0f, 1f) else 0f
                }
            },
        )
        return MixCurves(one(a, true), one(b, false))
    }

    companion object {
        /** Whether a point of a [line] (0: the volume, 3: the filter) stays where it is. */
        fun fixed(first: Boolean, line: Int, point: Int): Boolean = if (first) point == 0 || line == 0 && point == 4 else point == 4
    }
}

/** What's asked for between two songs. */
@Serializable
data class MixAsk(
    val style: MixStyle = MixStyle.AUTO,
    /** How long, or 0 for what suits them. */
    val beats: Int = 0,
    /** When the mix starts in the first song, and from where the next one plays, in seconds, when that was chosen. It's the beat nearest to it. */
    val out: Double? = null,
    val into: Double? = null,
    /** For [MixStyle.OWN]. */
    val curves: MixCurves? = null,
) {
    /** Such as "Rise · medium". */
    val title: String get() = listOfNotNull(
        style.title,
        if (beats > 0 && !style.instant) LENGTHS.find { it.first == beats }?.second?.lowercase() ?: "$beats beats" else null,
        if (moved) "moved" else null,
    ).joinToString(" · ")

    /** Its place was chosen by hand. */
    val moved: Boolean get() = style != MixStyle.OFF && (out != null || into != null)

    companion object {
        val LENGTHS = listOf(0 to "Auto", 8 to "Short", 16 to "Medium", 32 to "Long")
    }
}

/** It has no length to pick. */
val MixStyle.instant: Boolean get() = this == MixStyle.CUT || this == MixStyle.OFF

/** Where and how a song goes into the next. Times are in seconds. */
data class Handover(
    val style: MixStyle,
    /** When the next song joins, into this one. */
    val outAt: Double,
    /** Where the next song starts from. */
    val inAt: Double,
    /** How long both play. */
    val secs: Double,
    /** How fast this song plays meanwhile, so that its beats keep to the next one's. */
    val rate: Double,
    /** Their beats fall together. */
    val inTime: Boolean = false,
    /** A beat of the mix, in seconds, and the most it can be long, in beats. */
    val beat: Double = 0.5,
    val most: Double = 0.0,
    /** For [MixStyle.OWN]. */
    val curves: MixCurves? = null,
) {
    companion object {
        /** Songs aren't sped up or slowed down by more than this to match. */
        internal const val MOST_STRETCH = 0.06
        private const val LONGEST = 20.0

        /** How far from the end of the first song, and the start of the next, a mix can be put by hand. */
        private const val REACH = 30.0

        /**
         * How fast a song at [a] beats a minute has to play for its beats to fall on those of one at [b]
         * (every second one, when one is about twice as fast).
         */
        internal fun matchRate(a: Double, b: Double) = listOf(1.0, 2.0, 0.5).map { b * it / a }.minBy { abs(it - 1) }

        /** How [a] goes into [b]. Null when they can't be mixed, or aren't to be: they follow each other. */
        fun between(a: MixFacts, b: MixFacts, ask: MixAsk): Handover? {
            if (ask.style == MixStyle.OFF) return null
            val ga = a.tail
            val gb = b.head
            val exact = if (ga.sure && gb.sure) matchRate(ga.bpm, gb.bpm) else 0.0
            val matched = abs(exact - 1) <= MOST_STRETCH
            val rate = if (matched) exact else 1.0
            val style = when {
                ask.style == MixStyle.OWN && ask.curves == null -> MixStyle.FADE
                ask.style != MixStyle.AUTO -> ask.style
                matched -> MixStyle.BLEND
                else -> MixStyle.FADE
            }
            // The next song comes in on its first beat (which can be a little into it).
            var inAt = max(b.start - 0.02, 0.0)
            var inBar = 0
            if (ask.into != null) {
                inAt = ask.into.coerceIn(0.0, max(min(b.start + REACH, b.end * 0.6), 0.0))
                if (gb.sure) {
                    var k = floor((inAt - gb.at) / gb.period + 0.5).toLong()
                    if (gb.at + k * gb.period < 0) k++
                    inAt = gb.at + k * gb.period
                    inBar = k.mod(4)
                }
            } else if (gb.sure) {
                var k = ceil((b.start - 0.06 - gb.at) / gb.period).toLong()
                if (gb.at + k * gb.period < 0) k++
                inAt = gb.at + k * gb.period
                inBar = k.mod(4)
            }
            val beat = if (gb.sure) gb.period else if (ga.sure) ga.period else 0.5
            val most = minOf(LONGEST, (a.end - a.start) * 0.4, (b.end - inAt) * 0.4)
            if (most < 0.5) return null
            val chosen = ask.out?.let { want ->
                val x = want.coerceIn(max(a.end - REACH, a.start + 0.6), max(a.len - 0.5, max(a.end - REACH, a.start + 0.6)))
                if (!ga.sure) return@let x
                val on = ga.at + floor((x - ga.at) / ga.period + 0.5) * ga.period
                if (on > a.len - 0.3) on - ga.period else if (on <= a.start + 0.5) on + ga.period else on
            }
            if (style == MixStyle.CUT) {
                // On the beat that would have come next.
                val last = a.len - 0.05
                var at = a.end
                if (chosen != null) {
                    at = chosen
                } else if (ga.sure) {
                    val k = ((a.end - ga.at) / ga.period).let { floor(it + 0.5) }
                    at = ga.at + k * ga.period
                    if (at > last) at -= ga.period
                }
                at = min(at, last)
                return if (at > a.start) Handover(style, at, inAt, 0.03, 1.0, matched, beat, most / beat) else null
            }
            var beats = when {
                ask.beats > 0 -> ask.beats.toDouble()
                matched -> if (keysFit(a.key, b.key)) 32.0 else 16.0
                // (without a beat in common, two songs at once soon sound like two songs at once)
                else -> 12.0
            }
            // (as long as there's something left of the first song)
            val room = if (chosen != null) min(most, (a.len - chosen) / rate) else most
            // (moved along by hand, it only gets as much shorter as it has to)
            if (chosen != null && ask.beats > 0) beats = max(min(beats, floor(room / beat)), 1.0)
            while (beats * beat > room && beats > 1) beats /= 2
            val secs = beats * beat
            var outAt = a.end - secs * rate
            if (chosen != null) {
                outAt = chosen
            } else if (ga.sure) {
                // On a beat of its own; when they keep time together, on the same one of the bar.
                val p = ga.period
                val bars = matched && abs(gb.bpm / ga.bpm - 1) <= MOST_STRETCH
                val step = if (bars) 4 * p else p
                val first = if (bars) ga.at + inBar * p else ga.at
                outAt = first + floor((outAt - first) / step + 0.05) * step
            }
            return if (outAt > a.start + 0.5) Handover(style, outAt, inAt, secs, rate, matched, beat, room / beat, ask.curves?.takeIf { style == MixStyle.OWN }?.sound()) else null
        }
    }
}

/**
 * The songs in the order in which each goes best into the next, from the first on: a tempo close by
 * (half or double counts as the same), and a key beside it on the Camelot wheel. Songs without a
 * tempo come last, in their own order. (mixOrder in ui/js/10-playlists.js is the same.)
 */
fun smoothest(songs: List<Track>, facts: Map<String, MixFacts?>): List<Track> {
    fun of(t: Track) = facts[t.key]?.takeIf { it.bpm > 0 }
    val left = songs.filterTo(ArrayList()) { of(it) != null }
    if (left.isEmpty()) return songs
    val out = arrayListOf(left.removeAt(0))
    while (left.isNotEmpty()) {
        val from = of(out.last())!!
        out += left.removeAt(left.indices.minBy { far(from, of(left[it])!!) })
    }
    return out + songs.filter { of(it) == null }
}

private fun far(a: MixFacts, b: MixFacts): Double {
    val r = listOf(1.0, 2.0, 0.5).minOf { abs(log2(b.bpm * it / a.bpm)) } * 12
    val (na, ma) = wheel(a.key) ?: return r + 1.5
    val (nb, mb) = wheel(b.key) ?: return r + 1.5
    val d = abs(na - nb)
    return r + min(d, 12 - d) * 0.5 + if (ma == mb) 0.0 else 0.5
}

/** A song that goes well after another one. */
data class MixFit(
    val key: String,
    /** The song it goes best after, of those asked about. */
    val to: String,
    /** Why, such as "2 BPM faster · keys go together". */
    val how: String,
    /** Their keys go together too, not just their beats. */
    val keys: Boolean,
    val facts: MixFacts,
)

/** How [b] goes after [a]: whether their keys fit, how far apart they are, and that in words. Null when their beats can't fall together. */
private fun fit(a: MixFacts, b: MixFacts): Triple<Boolean, Double, String>? {
    if (!a.tail.sure || !b.head.sure) return null
    val from = a.tail.bpm
    val rate = Handover.matchRate(from, b.head.bpm)
    val off = abs(rate - 1)
    if (off > Handover.MOST_STRETCH) return null
    val times = rate * from / b.head.bpm
    val more = ((rate - 1) * from).roundToInt()
    val tempo = when {
        times > 1.5 -> "half the tempo"
        times < 0.75 -> "twice the tempo"
        more == 0 -> "same tempo"
        else -> "${abs(more)} BPM ${if (more > 0) "faster" else "slower"}"
    }
    val keys = keysFit(a.key, b.key)
    val (far, key) = if (!keys) 1.0 to "" else if (a.key == b.key) 0.0 to " · same key" else 0.3 to " · keys go together"
    return Triple(keys, off / Handover.MOST_STRETCH + far, tempo + key)
}

/**
 * The songs in [all] that go well after one of [seeds], the best first, each once. Those that sound
 * like them ([alike]) come before others that fit as well. (fits in core/src/mix.rs is the same.)
 */
fun mixFits(seeds: Map<String, MixFacts>, all: Map<String, MixFacts>, alike: Set<String>): List<MixFit> = all.mapNotNull { (key, b) ->
    val (to, f) = seeds.entries.mapNotNull { (to, a) -> fit(a, b)?.let { to to it } }.minWithOrNull(compareBy({ !it.second.first }, { it.second.second })) ?: return@mapNotNull null
    val (keys, far, how) = f
    val near = key in alike
    (if (near) far - 0.5 else far) to MixFit(key, to, if (near) "$how · sounds alike" else how, keys, b)
}.sortedWith(compareBy({ !it.second.keys }, { it.first }, { it.second.key })).map { it.second }

// ---------- listening to a song ----------

/** How loud a song is through its first and last [HeardSong.EDGE] seconds: [A_SECOND] times a second, 0 to 255. */
@Serializable
data class MixWave(val len: Double, val head: List<Int>, val tail: List<Int>, val tailAt: Double) {
    companion object {
        const val A_SECOND = 10.0
    }
}

/** The first and last [EDGE] seconds of a song (the same, for a short one), at [RATE] samples a second. */
class HeardSong(
    val len: Double,
    val head: FloatArray,
    val tail: FloatArray,
    /** When the tail starts, in seconds into the song. */
    val tailAt: Double,
) {
    /** How loud it is, to draw it. */
    fun wave(): MixWave {
        val n = RATE / MixWave.A_SECOND
        fun peaks(x: FloatArray) = FloatArray((x.size / n).toInt()) { i -> ((i * n).toInt() until ((i + 1) * n).toInt()).maxOf { abs(x[it]) } }
        val h = peaks(head)
        val t = peaks(tail)
        val most = max(max(h.maxOrNull() ?: 0f, t.maxOrNull() ?: 0f), 0.01f)
        return MixWave(len, h.map { (it / most * 255).roundToInt() }, t.map { (it / most * 255).roundToInt() }, tailAt)
    }

    fun facts(): MixFacts? {
        if (head.size < RATE || tail.size < RATE) return null
        val lh = levels(head)
        val lt = levels(tail)
        val step = LEVEL.toDouble() / RATE
        fun loud(l: FloatArray) = l.sortedArray().let { it[min(it.size * 9 / 10, it.size - 1)] }
        val quiet = max(loud(lh) * 0.0316f, 1e-3f)
        val start = (lh.indexOfFirst { it > quiet }.takeIf { it >= 0 } ?: return null) * step
        val faded = max(loud(lt) * 0.25f, 1e-3f)
        val end = min(tailAt + ((lt.indexOfLast { it > faded }.takeIf { it >= 0 } ?: return null) + 1) * step, len)
        val near = (GRID * RATE).toInt()
        val s = (start * RATE).toInt()
        val e = min(((end - tailAt) * RATE).toInt(), tail.size)
        val t = max(e - near, 0)
        return MixFacts(
            len, start, end,
            beatsOf(head.copyOfRange(s, min(s + near, head.size)), start), beatsOf(tail.copyOfRange(t, e), tailAt + t.toDouble() / RATE),
            keyOf(listOf(head.copyOfRange(s, head.size), tail.copyOf(e))),
        )
    }

    companion object {
        /** Songs are listened to at this rate, left and right as one. */
        const val RATE = 11_025

        /** How much of a song's start and end is listened to, in seconds. */
        const val EDGE = 45.0

        /** The part of that nearest the edge, which the beats are read from. */
        private const val GRID = 26.0
        private const val LEVEL = 441

        /** Samples from one look at the sound to the next. */
        private const val HOP = 128
        private const val WIN = 512

        /** How much more has to happen on the beats than at any other moment. */
        private const val SURE = 2.6

        private fun levels(x: FloatArray) = FloatArray((x.size + LEVEL - 1) / LEVEL) { i ->
            val to = min((i + 1) * LEVEL, x.size)
            var sum = 0f
            for (k in i * LEVEL until to) sum += x[k] * x[k]
            sqrt(sum / (to - i * LEVEL))
        }

        /** How strongly something new sounds at each moment, in all and in the bass. */
        private fun onsets(x: FloatArray): Pair<FloatArray, FloatArray> {
            val fft = Fourier(WIN)
            val was = FloatArray(WIN / 2 + 1)
            val n = if (x.size < WIN) 0 else (x.size - WIN) / HOP + 1
            val all = FloatArray(n)
            val low = FloatArray(n)
            for (i in 0 until n) {
                val mags = fft.levels(x, i * HOP)
                for (k in 1..WIN / 2) {
                    val now = ln(1 + 100 * mags[k])
                    val up = max(now - was[k], 0f)
                    was[k] = now
                    all[i] += up
                    // (up to about 150 Hz)
                    if (k <= 7) low[i] += up
                }
            }
            // (the first look has nothing before it to compare with)
            if (n > 0) {
                all[0] = 0f
                low[0] = 0f
            }
            return sharpened(all) to sharpened(low)
        }

        /** What stands out from the half second around it. */
        private fun sharpened(x: FloatArray): FloatArray {
            val half = 22
            val sums = DoubleArray(x.size + 1)
            for (i in x.indices) sums[i + 1] = sums[i] + x[i]
            return FloatArray(x.size) { i ->
                val a = max(i - half, 0)
                val b = min(i + half + 1, x.size)
                max(x[i] - ((sums[b] - sums[a]) / (b - a)).toFloat(), 0f)
            }
        }

        private fun between(x: FloatArray, at: Double): Double {
            val i = floor(at).toInt()
            if (i < 0 || i + 1 >= x.size) return 0.0
            val f = at - i
            return x[i] * (1 - f) + x[i + 1] * f
        }

        /** How much of [x] falls on beats [period] apart, the first at [first]. */
        private fun onBeats(x: FloatArray, first: Double, period: Double): Double {
            var sum = 0.0
            var n = 0
            var at = first
            while (at < x.size - 1) {
                sum += between(x, at)
                n++
                at += period
            }
            return sum / max(n, 1)
        }

        /** The beats of a piece of a song that starts [from] seconds into it. */
        private fun beatsOf(x: FloatArray, from: Double): Beats {
            val (all, low) = onsets(x)
            val hops = RATE.toDouble() / HOP
            if (all.size < hops * 8) return Beats()
            // Which tempo repeats best, of 60 to 190 beats a minute, those near 120 being the likeliest.
            fun same(lag: Double): Double {
                val n = all.size - ceil(lag).toInt() - 1
                var sum = 0.0
                for (i in 0 until n) sum += all[i] * between(all, i + lag)
                return sum / n
            }
            var most = 0.0
            var about = 0.0
            var bpm = 60.0
            while (bpm < 190) {
                val lag = hops * 60 / bpm
                val score = (same(lag) + 0.5 * same(lag * 2) + 0.25 * same(lag * 4)) * exp(-0.5 * (log2(bpm / 120) / 0.6).pow(2))
                if (score > most) {
                    most = score
                    about = bpm
                }
                bpm *= 1.01
            }
            if (about == 0.0) return Beats()
            // Then exactly, with where the beats fall.
            var best = 0.0
            var tempo = about
            var phase = 0.0
            fun look(span: Double, step: Double, around: Double) {
                var b = around * (1 - span)
                while (b <= around * (1 + span)) {
                    val p = hops * 60 / b
                    var first = 0.0
                    while (first < p) {
                        val s = onBeats(all, first, p)
                        if (s > best) {
                            best = s
                            tempo = b
                            phase = first
                        }
                        first += 0.5
                    }
                    b *= 1 + step
                }
            }
            look(0.025, 0.001, about)
            look(0.001, 0.0002, tempo)
            val p = hops * 60 / tempo
            val mean = all.average()
            // The bar starts on the beat with the most bass.
            val bar = (0 until 4).maxBy { onBeats(low, phase + it * p, 4 * p) }
            // (a look sees a sound come in once it's about in its middle)
            val at = from + ((phase + bar * p) * HOP + WIN / 2.0) / RATE
            return Beats(tempo, at, mean > 1e-6 && best / mean > SURE)
        }

        private val MAJOR = doubleArrayOf(6.35, 2.23, 3.48, 2.33, 4.38, 4.09, 2.52, 5.19, 2.39, 3.66, 2.29, 2.88)
        private val MINOR = doubleArrayOf(6.33, 2.68, 3.52, 5.38, 2.60, 3.53, 2.54, 4.75, 3.98, 2.69, 3.34, 3.17)

        /** The key whose notes are heard most (Krumhansl and Kessler's profiles). */
        private fun keyOf(parts: List<FloatArray>): Int {
            val n = 4096
            val fft = Fourier(n)
            val notes = DoubleArray(12)
            for (x in parts) for (from in 0..x.size - n step n) {
                val mag = fft.levels(x, from)
                for (k in 30 until 600) {
                    // Only what stands out as a note.
                    if (mag[k] <= mag[k - 1] || mag[k] < mag[k + 1]) continue
                    val note = 12 * log2(k.toDouble() * RATE / n / 440) + 69
                    val near = floor(note + 0.5)
                    notes[near.toInt().mod(12)] += sqrt(mag[k].toDouble()) * (1 - abs(note - near))
                }
            }
            val mean = notes.average()
            val spread = sqrt(notes.sumOf { (it - mean).pow(2) })
            if (mean <= 0 || spread / mean < 0.1) return -1
            fun alike(p: DoubleArray, root: Int): Double {
                val m = p.average()
                return (0 until 12).sumOf { (p[it] - m) * (notes[(it + root) % 12] - mean) } / (sqrt(p.sumOf { (it - m).pow(2) }) * spread)
            }
            return (0 until 24).map { it to alike(if (it < 12) MAJOR else MINOR, it % 12) }.maxBy { it.second }.let { (k, s) -> if (s > 0.4) k else -1 }
        }
    }
}

/** How much of each pitch there is in [size] samples, through a Hann window. */
internal class Fourier(private val size: Int) {
    private val window = FloatArray(size) { (0.5 - 0.5 * cos(2 * PI * it / size)).toFloat() }
    private val cosines = FloatArray(size / 2) { cos(2 * PI * it / size).toFloat() }
    private val sines = FloatArray(size / 2) { sin(2 * PI * it / size).toFloat() }
    private val re = FloatArray(size)
    private val im = FloatArray(size)
    private val out = FloatArray(size / 2 + 1)

    fun levels(x: FloatArray, from: Int): FloatArray {
        for (i in 0 until size) {
            re[i] = x[from + i] * window[i]
            im[i] = 0f
        }
        var j = 0
        for (i in 1 until size) {
            var bit = size shr 1
            while (j and bit != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j or bit
            if (i < j) re[i] = re[j].also { re[j] = re[i] }
        }
        var len = 2
        while (len <= size) {
            val half = len / 2
            val step = size / len
            for (at in 0 until size step len) for (k in 0 until half) {
                val a = at + k
                val b = a + half
                val wr = cosines[k * step]
                val wi = -sines[k * step]
                val r = re[b] * wr - im[b] * wi
                val i = re[b] * wi + im[b] * wr
                re[b] = re[a] - r
                im[b] = im[a] - i
                re[a] += r
                im[a] += i
            }
            len *= 2
        }
        for (k in 0..size / 2) out[k] = sqrt(re[k] * re[k] + im[k] * im[k])
        return out
    }
}

/** Takes in a song as it's decoded, and keeps its start and its end at [HeardSong.RATE]. */
class SongEar {
    private val edge = (HeardSong.EDGE * HeardSong.RATE).toInt()
    private val head = FloatArray(edge)
    private var heads = 0
    private val ring = FloatArray(edge)
    private var rings = 0L

    /** When what's in the ring started, in seconds into the song. */
    private var from = 0.0
    private var rate = 0
    private var ratio = 1.0
    private var half = 0
    private var table = emptyArray<FloatArray>()
    private var input = FloatArray(0)
    private var have = 0
    private var at = 0.0

    /** The song's whole start is in. */
    val startHeard: Boolean get() = heads == edge

    /** The next sound comes from [seconds] into the song. */
    fun jump(seconds: Double) {
        from = seconds
        rings = 0
        have = half
        input.fill(0f)
        at = half.toDouble()
    }

    private fun tune(rate: Int) {
        this.rate = rate
        ratio = rate.toDouble() / HeardSong.RATE
        val wide = max(ratio, 1.0)
        half = ceil(12 * wide).toInt()
        table = Array(PHASES) { p ->
            FloatArray(2 * half + 1) { i ->
                val d = (i - half - p.toDouble() / PHASES) / wide
                val c = 0.92
                val s = if (abs(d) < 1e-9) c else sin(PI * c * d) / (PI * d)
                (if (abs(d) > 12) 0.0 else s * (0.5 + 0.5 * cos(PI * d / 12)) / wide).toFloat()
            }
        }
        input = FloatArray(2 * half + 8192)
        jump(from)
    }

    /** [n] samples, left and right as one. */
    fun hear(x: FloatArray, n: Int, rate: Int) {
        if (rate != this.rate) tune(rate)
        if (have + n > input.size) input = input.copyOf(max(input.size * 2, have + n))
        x.copyInto(input, have, 0, n)
        have += n
        while (at + half + 1 < have) {
            val i = at.toInt()
            val taps = table[((at - i) * PHASES).toInt()]
            var sum = 0f
            for (k in taps.indices) sum += taps[k] * input[i - half + k]
            if (heads < edge && from == 0.0) head[heads++] = sum
            ring[(rings++ % edge).toInt()] = sum
            at += ratio
        }
        val done = at.toInt() - half
        if (done > 0) {
            input.copyInto(input, 0, done, have)
            have -= done
            at -= done
        }
    }

    fun heard(): HeardSong {
        val n = min(rings, edge.toLong()).toInt()
        val first = rings - n
        return HeardSong(from + rings.toDouble() / HeardSong.RATE, head.copyOf(heads), FloatArray(n) { ring[((first + it) % edge).toInt()] }, from + first.toDouble() / HeardSong.RATE)
    }

    private companion object {
        const val PHASES = 64
    }
}

// ---------- what's kept ----------

/** The facts of the songs listened to so far, in a file. [server]: whose songs' keys they are. */
class MixFactsStore(private val file: File, private val server: () -> String) {
    @Serializable
    private data class Kept(val version: Int = 0, val songs: Map<String, MixFacts> = emptyMap())

    private var kept: HashMap<String, MixFacts>? = null

    private fun kept() = kept ?: HashMap(
        try {
            json.decodeFromString<Kept>(file.readText()).takeIf { it.version == VERSION }?.songs.orEmpty()
        } catch (e: IOException) {
            emptyMap()
        } catch (e: IllegalArgumentException) {
            emptyMap()
        },
    ).also { kept = it }

    @Synchronized
    fun of(key: String): MixFacts? = kept()["${server()}/$key"]

    /** All that's known of this server's songs, by their keys. */
    @Synchronized
    fun all(): Map<String, MixFacts> {
        val own = "${server()}/"
        return kept().filterKeys { it.startsWith(own) }.mapKeys { it.key.removePrefix(own) }
    }

    private fun waveOf(key: String) = File(File(file.absoluteFile.parentFile, "waves"), "${server()}-$key".map { if (it.isLetterOrDigit()) it else '-' }.joinToString("") + ".json")

    /** The song drawn, when it's been listened to. Reads a file. */
    fun wave(key: String): MixWave? = try {
        json.decodeFromString<MixWave>(waveOf(key).readText())
    } catch (e: IOException) {
        null
    } catch (e: IllegalArgumentException) {
        null
    }

    fun keep(key: String, wave: MixWave) {
        try {
            waveOf(key).run {
                parentFile?.mkdirs()
                writeAtomic(this, json.encodeToString(MixWave.serializer(), wave))
            }
        } catch (e: IOException) {
            // It isn't drawn.
        }
    }

    @Synchronized
    fun keep(key: String, facts: MixFacts) {
        kept()["${server()}/$key"] = facts
        try {
            writeAtomic(file, json.encodeToString(Kept.serializer(), Kept(VERSION, kept())))
        } catch (e: IOException) {
            // Listened to again another time.
        }
    }

    private companion object {
        /** Goes up when songs have to be listened to again. */
        const val VERSION = 2
    }
}

/** Which playlists are mixed, and what was picked between two of a list's songs, by "song>song". */
@Serializable
data class MixedLists(val lists: Map<String, Mixed> = emptyMap()) {
    @Serializable
    data class Mixed(val on: Boolean = false, val own: Map<String, MixAsk> = emptyMap())

    fun on(list: String): Boolean = lists[list]?.on == true

    fun own(list: String, a: Track, b: Track): MixAsk? = lists[list]?.own?.get("${a.key}>${b.key}")

    /** How [a] goes into [b] when they play from this list, or null when it isn't mixed. */
    fun between(list: String, a: Track, b: Track): MixAsk? = if (on(list)) own(list, a, b) ?: MixAsk() else null

    /** With what's kept for the playlist [old] under its new key. */
    fun renamed(old: String, new: String): MixedLists = lists[old]?.let { MixedLists(lists - old + (new to it)) } ?: this

    fun switched(list: String, on: Boolean) = with(list) { it.copy(on = on) }

    fun picked(list: String, a: Track, b: Track, ask: MixAsk) = with(list) {
        val pair = "${a.key}>${b.key}"
        it.copy(own = if (ask == MixAsk()) it.own - pair else it.own + (pair to ask))
    }

    private fun with(list: String, f: (Mixed) -> Mixed): MixedLists {
        val l = f(lists[list] ?: Mixed())
        return MixedLists(if (l == Mixed()) lists - list else lists + (list to l))
    }
}

/** Keeps [MixedLists] in a file: Plex has no place for them. */
class MixedStore(private val file: File) {
    @Volatile
    var lists: MixedLists = try {
        json.decodeFromString<MixedLists>(file.readText())
    } catch (e: IOException) {
        MixedLists()
    } catch (e: IllegalArgumentException) {
        MixedLists()
    }
        private set

    @Synchronized
    fun save(l: MixedLists) {
        lists = l
        try {
            writeAtomic(file, json.encodeToString(MixedLists.serializer(), l))
        } catch (e: IOException) {
            // Out of space, say: they count until the app is closed.
        }
    }
}
