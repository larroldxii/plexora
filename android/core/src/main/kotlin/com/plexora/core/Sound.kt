package com.plexora.core

import kotlinx.serialization.Serializable
import java.io.File
import java.io.IOException
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/** How one song follows another. */
enum class Transition { SWEET, CROSSFADE, GAPLESS }

/** What volume levelling evens out. AUTO: albums for songs played as part of one, songs otherwise. */
enum class Levelling { AUTO, SONG, ALBUM, OFF }

@Serializable
data class SoundSettings(
    val transition: Transition = Transition.SWEET,
    /** The longest two songs may overlap. */
    val fadeSeconds: Int = 8,
    val levelling: Levelling = Levelling.AUTO,
    /** What Plex sends, in kbit/s as MP3, or 0 for the original files. */
    val wifiKbps: Int = 0,
    val mobileKbps: Int = 0,
    val eq: EqSettings = EqSettings(),
    /** Songs are rated with stars, not with a Like button. */
    val stars: Boolean = false,
) {
    /** What this song is asked for in: 0 for the original, which one that's that small already is sent as. */
    fun kbpsFor(t: Track, mobile: Boolean): Int {
        val wanted = if (mobile) mobileKbps else wifiKbps
        return if (wanted > 0 && t.codec in LOSSY && t.bitrate > 0 && t.bitrate <= wanted * 1.1) 0 else wanted
    }
}

private val LOSSY = setOf("mp3", "aac", "vorbis", "opus", "wma", "wmav2", "ac3", "eac3")

/** Keeps [SoundSettings] in a file. */
class SoundStore(private val file: File) {
    @Volatile
    var settings: SoundSettings = try {
        json.decodeFromString<SoundSettings>(file.readText())
    } catch (e: IOException) {
        SoundSettings()
    } catch (e: IllegalArgumentException) {
        SoundSettings()
    }
        private set

    @Synchronized
    fun save(s: SoundSettings) {
        settings = s
        writeAtomic(file, json.encodeToString(SoundSettings.serializer(), s))
    }
}

/**
 * Plex's loudness analysis of a song. The ramps are how loud its first and last half minute or so
 * are: `dB seconds;` pairs, in seconds from the start, or back from the end. The gains bring the
 * song, or its album, to -18 LUFS; the peaks are their loudest samples (1 is full scale).
 */
@Serializable
data class Loudness(
    val startRamp: String = "",
    val endRamp: String = "",
    val gain: Double? = null,
    val albumGain: Double? = null,
    val peak: Double? = null,
    val albumPeak: Double? = null,
) {
    /**
     * How much louder (over 1) or quieter to play it, for about the loudness other apps play at
     * (-14 LUFS). Turned up only as far as its loudest sample allows. 1 when Plex hasn't analysed it.
     */
    fun factor(mode: Levelling, inAlbum: Boolean): Float {
        val byAlbum = when (mode) {
            Levelling.OFF -> return 1f
            Levelling.SONG -> false
            Levelling.ALBUM -> true
            Levelling.AUTO -> inAlbum
        } && albumGain != null
        val g = (if (byAlbum) albumGain else gain) ?: return 1f
        val f = 10.0.pow((g + PREAMP).coerceIn(-24.0, 12.0) / 20)
        val top = (if (byAlbum) albumPeak else peak)?.takeIf { it > 0 } ?: return f.toFloat()
        return min(f, max(1 / top, 1.0)).toFloat()
    }
}

/** How far above Plex's -18 LUFS songs are aimed. */
private const val PREAMP = 4.0

/** The analyses of songs, asked for once each and kept, so that fades work without the server too. */
class LoudnessFinder(private val plex: PlexClient, private val file: File) {
    @Serializable
    private data class Kept(val songs: Map<String, Loudness> = emptyMap())

    private var kept: LinkedHashMap<String, Loudness>? = null
    private var unsaved = 0

    private fun kept() = kept ?: LinkedHashMap(
        try {
            json.decodeFromString<Kept>(file.readText()).songs
        } catch (e: IOException) {
            emptyMap()
        } catch (e: IllegalArgumentException) {
            emptyMap()
        },
    ).also { kept = it }

    private fun id(t: Track) = "${plex.settings.plex.serverId}/${t.key}"

    /** Null when Plex can't be asked now. */
    fun of(t: Track): Loudness? {
        synchronized(this) { kept()[id(t)] }?.let { return it }
        val found = try {
            read(t.key)
        } catch (e: IOException) {
            return null
        }
        synchronized(this) {
            val all = kept()
            all[id(t)] = found
            while (all.size > MOST) all.remove(all.keys.first())
            if (++unsaved >= 10) save()
        }
        return found
    }

    @Synchronized
    fun save() {
        if (unsaved == 0) return
        unsaved = 0
        try {
            writeAtomic(file, json.encodeToString(Kept.serializer(), Kept(kept())))
        } catch (e: IOException) {
            // Asked for again next time.
        }
    }

    private fun read(key: String): Loudness {
        val stream = plex.itemsOf(plex.get("/library/metadata/$key", "includeLoudnessRamps" to "1")).firstOrNull()["Media"].at(0)["Part"].at(0)["Stream"].items
            .find { it["streamType"].long == 2L }
        return Loudness(
            stream["startRamp"].text, stream["endRamp"].text,
            stream["gain"].number, stream["albumGain"].number, stream["peak"].number, stream["albumPeak"].number,
        )
    }

    private companion object {
        const val MOST = 5000
    }
}

/** How a handover is played, in seconds. The next song starts [overlap] before the end of this one. */
data class Fade(val overlap: Double, val fadeOut: Double, val fadeIn: Double) {
    /** The volumes of the song ending and the one starting, [at] seconds into the overlap. */
    fun volumes(at: Double): Pair<Float, Float> {
        val from = overlap - fadeOut
        val out = if (fadeOut <= 0 || at <= from) 1.0 else cos(((at - from) / fadeOut).coerceIn(0.0, 1.0) * PI / 2)
        val into = if (fadeIn <= 0 || at >= fadeIn) 1.0 else sin((at / fadeIn).coerceIn(0.0, 1.0) * PI / 2)
        return out.toFloat() to into.toFloat()
    }

    companion object {
        /**
         * How [a] hands over to [b], or null when they just follow each other: songs of one album
         * always do. A sweet fade overlaps only where it sounds right: as the first song fades out,
         * and over silence at the start of the second.
         */
        fun between(a: Track, b: Track, la: Loudness?, lb: Loudness?, set: SoundSettings): Fade? {
            if (set.transition == Transition.GAPLESS || a.albumKey.isNotEmpty() && a.albumKey == b.albumKey) return null
            // (never more than half of either song)
            val most = minOf(set.fadeSeconds.toDouble(), a.durationMs / 2000.0, b.durationMs / 2000.0)
            if (set.transition == Transition.CROSSFADE) return Fade(most, most, most).takeIf { most >= SHORTEST }
            val end = ramp(la?.endRamp.orEmpty())
            val start = ramp(lb?.startRamp.orEmpty())
            if (end.size < 2 || start.size < 2) return null
            val tail = quietSeconds(end, 12.0)
            val overlap = min(tail + quietSeconds(start, 30.0), most)
            // The next song starts at its full volume, so that its first note keeps its attack.
            return Fade(overlap, min(tail, overlap), 0.0).takeIf { overlap >= SHORTEST }
        }

        /** A plain crossfade between [a] and [b], whatever the setting is. */
        fun over(a: Track, b: Track, set: SoundSettings): Fade? = between(a.copy(albumKey = ""), b, null, null, set.copy(transition = Transition.CROSSFADE))

        /** Shorter overlaps wouldn't be heard. */
        private const val SHORTEST = 0.25

        internal fun ramp(s: String): List<Pair<Double, Double>> = s.split(';').mapNotNull { p ->
            val (db, at) = p.trim().split(' ').mapNotNull { it.toDoubleOrNull() }.takeIf { it.size == 2 } ?: return@mapNotNull null
            if (at >= 0) db to at else null
        }.sortedBy { it.second }

        /** How long it stays more than [drop] dB under its loudest, counted from the song's edge. */
        internal fun quietSeconds(ramp: List<Pair<Double, Double>>, drop: Double): Double {
            val limit = (ramp.maxOfOrNull { it.first } ?: return 0.0) - drop
            val i = ramp.indexOfFirst { it.first >= limit }
            if (i <= 0) return 0.0
            val (db0, t0) = ramp[i - 1]
            val (db1, t1) = ramp[i]
            return t0 + (t1 - t0) * ((limit - db0) / (db1 - db0)).coerceIn(0.0, 1.0)
        }
    }
}

@Serializable
data class EqPreset(val name: String, val bands: List<Float>)

@Serializable
data class EqSettings(
    val on: Boolean = false,
    /** Each band's boost or cut in dB, lowest first. */
    val bands: List<Float> = List(10) { 0f },
    val preamp: Float = 0f,
    /** Turns it all down by the biggest boost, and softly limits what still goes over. */
    val limit: Boolean = true,
    /** The listener's own presets. */
    val mine: List<EqPreset> = emptyList(),
) {
    val active: Boolean get() = on && (preamp != 0f || bands.any { it != 0f })

    companion object {
        const val RANGE = 12f
        val HZ = listOf(31, 62, 125, 250, 500, 1000, 2000, 4000, 8000, 16000)
        val PRESETS = listOf(
            EqPreset("Flat", listOf(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f)),
            EqPreset("Bass boost", listOf(6f, 5f, 4f, 2f, 0f, 0f, 0f, 0f, 0f, 0f)),
            EqPreset("Vocal", listOf(-2f, -1f, 0f, 2f, 4f, 4f, 3f, 1f, 0f, -1f)),
            EqPreset("Treble", listOf(0f, 0f, 0f, 0f, 0f, 1f, 2f, 4f, 5f, 6f)),
            EqPreset("Rock", listOf(4f, 3f, 1f, -1f, -2f, -1f, 1f, 3f, 4f, 4f)),
            EqPreset("Electronic", listOf(5f, 4f, 1f, 0f, -2f, 1f, 0f, 2f, 4f, 5f)),
            EqPreset("Acoustic", listOf(3f, 2f, 1f, 1f, 2f, 2f, 3f, 3f, 2f, 1f)),
            EqPreset("Late night", listOf(-4f, -3f, -1f, 0f, 1f, 2f, 2f, 1f, -1f, -3f)),
        )
    }
}

/** The equalizer as it runs on the sound: a peaking filter an octave wide for each band (Audio EQ Cookbook). */
class Equalizer(private val rate: Int, private val channels: Int) {
    private val n = EqSettings.HZ.size
    private val c = Array(n) { FLAT }
    private val z1 = Array(channels) { DoubleArray(n) }
    private val z2 = Array(channels) { DoubleArray(n) }
    private var gain = 1.0
    private var limit = false

    /** Whether it changes anything at all. */
    var active = false
        private set

    /** Takes these settings from the next sample on. The filters keep what they hold, so nothing clicks. */
    fun set(s: EqSettings) {
        active = s.active
        val bands = List(n) { i -> (s.bands.getOrNull(i) ?: 0f).coerceIn(-EqSettings.RANGE, EqSettings.RANGE).toDouble().takeIf { EqSettings.HZ[i] < rate * 0.45 } ?: 0.0 }
        for (i in 0 until n) c[i] = if (bands[i] == 0.0) FLAT else peaking(EqSettings.HZ[i], bands[i])
        limit = s.limit
        gain = 10.0.pow((s.preamp.coerceIn(-EqSettings.RANGE, EqSettings.RANGE) - if (limit) max(bands.max(), 0.0) else 0.0) / 20)
    }

    private fun peaking(hz: Int, db: Double): DoubleArray {
        val a = 10.0.pow(db / 40)
        val w = 2 * PI * hz / rate
        val alpha = sin(w) / (2 * 1.41)
        val a0 = 1 + alpha / a
        return doubleArrayOf((1 + alpha * a) / a0, -2 * cos(w) / a0, (1 - alpha * a) / a0, -2 * cos(w) / a0, (1 - alpha / a) / a0)
    }

    /** One sample of a channel, where 1 is full scale. */
    fun run(channel: Int, x: Double): Double {
        var v = x * gain
        val s1 = z1[channel]
        val s2 = z2[channel]
        for (i in 0 until n) {
            val f = c[i]
            if (f === FLAT) {
                s1[i] = 0.0
                s2[i] = 0.0
                continue
            }
            val y = f[0] * v + s1[i]
            s1[i] = f[1] * v - f[3] * y + s2[i]
            s2[i] = f[2] * v - f[4] * y
            v = y
        }
        if (limit && (v > KNEE || v < -KNEE)) {
            val over = kotlin.math.abs(v) - KNEE
            val soft = KNEE + (1 - KNEE) * (over / (over + 1 - KNEE))
            v = if (v < 0) -soft else soft
        }
        return v
    }

    private companion object {
        val FLAT = doubleArrayOf(1.0, 0.0, 0.0, 0.0, 0.0)
        const val KNEE = 0.9
    }
}
