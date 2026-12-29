package com.plexora.core

import java.util.Locale
import kotlin.math.abs
import kotlin.math.log10

/** What a step does to the sound. [LOW]: it's compressed so much that it can be heard. */
enum class Effect { SAME, CHANGED, LOSSY, LOW, UNKNOWN }

/** Where a step can be changed. */
enum class Fix { PLAYBACK, EQUALIZER, PLEX }

enum class Part(val title: String) {
    SOURCE("Source"), PLEX("Converter"), DECODER("Decoder"), EQUALIZER("Equalizer"), LEVEL("Volume Levelling"), MIXER("Mixer"), OUTPUT("Output")
}

/** "Source  FLAC", with "1.1 Mbps · 44.1 kHz / 16-bit int / Stereo" under it, and [why] when that needs saying. */
data class PathStep(val part: Part, val name: String, val about: String, val effect: Effect, val why: String = "", val fix: Fix? = null)

/** What this phone plays on. */
data class SoundOutput(val kind: Kind, val name: String, /** The rate Android mixes at, or 0. */ val rate: Int) {
    enum class Kind { SPEAKER, WIRED, USB, BLUETOOTH, OTHER }
}

/** What's known of how the song playing gets to the speakers. */
data class SoundFacts(
    val track: Track,
    val downloaded: Boolean = false,
    /** What Plex converts it to in kbit/s, or 0 for the original file. */
    val kbps: Int = 0,
    /** It's converted because the original can't be had or played, not to use less data. */
    val needed: Boolean = false,
    val why: String = "",
    val relay: Boolean = false,
    /** What the player gets, in Hz and channels, or 0. */
    val rate: Int = 0,
    val channels: Int = 0,
    /** How much louder or quieter volume levelling plays it: 1 for as it is. */
    val level: Float = 1f,
    val equalizer: Boolean = false,
    val output: SoundOutput? = null,
    val cast: CastTarget? = null,
    /** Whether what it's cast to gets Plex's conversion, when that's known. */
    val castConverted: Boolean? = null,
    /** More than 16 bits stay as they are, as floats. */
    val full: Boolean = false,
    /** How long the sound takes to get out, or 0. */
    val delayMs: Int = 0,
)

enum class Quality(val title: String) { LOSSLESS("Lossless"), HIGH("High Quality"), STANDARD("Standard Quality"), UNKNOWN("Can't Tell") }

/** Each step from the song's file to the speakers, as Plexamp shows it. The same is on Windows, in ui/js/03-player.js. */
data class SignalPath(val quality: Quality, /** "This device · Re-encoded for Bluetooth" */ val about: String, val steps: List<PathStep>)

private val EXACT = setOf("flac", "alac", "wav", "aiff")

/** Below this, compressed sound isn't called high quality. */
private const val HIGH_KBPS = 256

private fun one(x: Double) = "%.1f".format(Locale.ROOT, x).removeSuffix(".0")
private fun khz(hz: Int) = if (hz > 0) "${one(hz / 1000.0)} kHz" else ""
private fun speed(kbps: Int) = if (kbps >= 1000) "${one(kbps / 1000.0)} Mbps" else if (kbps > 0) "$kbps kbps" else ""
private fun layout(n: Int) = when (n) { 0 -> ""; 1 -> "Mono"; 2 -> "Stereo"; 3 -> "2.1"; 4 -> "4.0"; 5 -> "5.0"; 6 -> "5.1"; 7 -> "6.1"; 8 -> "7.1"; else -> "$n channels" }
private fun list(by: String, vararg words: String) = words.filter { it.isNotEmpty() }.joinToString(by)

fun signalPath(f: SoundFacts): SignalPath {
    val t = f.track
    val codec = t.codec.lowercase()
    val exact = codec in EXACT || codec.startsWith("pcm")
    val cast = f.cast
    val here = f.downloaded && cast == null
    val steps = ArrayList<PathStep>()
    fun add(part: Part, name: String, about: String, effect: Effect, why: String = "", fix: Fix? = null) = steps.add(PathStep(part, name, about, effect, why, fix))
    fun lossy(kbps: Int) = if (kbps in 1 until HIGH_KBPS) Effect.LOW else Effect.LOSSY

    val type = if (codec.startsWith("pcm")) "WAV" else codec.uppercase()
    add(
        Part.SOURCE, list(" · ", type, if (here) "Downloaded" else ""),
        list(" · ", speed(t.bitrate), list(" / ", khz(t.sampleRate), if (exact && t.bitDepth > 0) "${t.bitDepth}-bit int" else "", layout(t.channels))),
        if (exact) Effect.SAME else if (codec.isEmpty()) Effect.UNKNOWN else lossy(t.bitrate),
    )
    val kbps = if (cast == null) f.kbps else if (f.castConverted == true) 320 else 0
    if (kbps > 0) add(
        Part.PLEX, "Plex", list(" › ", type, "MP3 $kbps kbps"), lossy(kbps),
        when {
            cast != null -> "${cast.name} doesn't take the original file."
            here -> "That's how it was downloaded."
            !f.needed -> "To use less data, as set in Settings."
            f.relay -> "Your server is reached through Plex's relay, which won't send the original file."
            else -> list(" ", "The original file can't be played here.", if (f.why.isEmpty()) "" else "${f.why.trimEnd('.')}.")
        },
        if (cast != null || here) null else if (!f.needed) Fix.PLAYBACK else if (f.relay) Fix.PLEX else null,
    )
    val converted = if (kbps > 0) "Converted by Plex" else ""

    if (cast != null) {
        add(Part.OUTPUT, cast.name, if (cast.isSpeaker) "Plays the song by itself" else "Gets the song from Plex by itself", Effect.UNKNOWN)
        val quality = when {
            steps.any { it.effect == Effect.LOW } -> Quality.STANDARD
            f.castConverted == null || codec.isEmpty() -> Quality.UNKNOWN
            else -> Quality.HIGH
        }
        return SignalPath(quality, list(" · ", cast.name, converted.ifEmpty { if (f.castConverted == false) "Gets the original file" else "What it does with the sound can't be seen" }), steps)
    }

    val deep = kbps == 0 && exact && t.bitDepth > 16
    val bits = if (kbps > 0) "MP3" else if (!exact) type else if (t.bitDepth > 0 && t.bitDepth != 16) "${t.bitDepth}-bit int" else ""
    add(Part.DECODER, "", list(" › ", bits, if (deep && f.full) "32-bit float" else "16-bit int"), if (deep && !f.full) Effect.CHANGED else Effect.SAME)
    if (f.equalizer) add(Part.EQUALIZER, "", "On, as you set it", Effect.CHANGED, fix = Fix.EQUALIZER)
    val db = if (f.level > 0) 20 * log10(f.level) else 0f
    if (abs(db) >= 0.05f) add(Part.LEVEL, "", "${if (db > 0) "+" else "-"}${"%.1f".format(Locale.ROOT, abs(db))} dB", Effect.CHANGED, fix = Fix.PLAYBACK)

    val o = f.output
    val bluetooth = o?.kind == SoundOutput.Kind.BLUETOOTH
    // What Android mixes at is only known for the phone itself.
    val rate = if (o?.kind == SoundOutput.Kind.SPEAKER || o?.kind == SoundOutput.Kind.WIRED) o.rate else 0
    val resampled = rate > 0 && f.rate > 0 && rate != f.rate
    add(Part.MIXER, "", if (resampled) "${khz(f.rate)} › ${khz(rate)}" else "", if (resampled) Effect.CHANGED else Effect.SAME)
    add(
        Part.OUTPUT, o?.name ?: "Android Audio", list(" · ", list(" / ", khz(if (rate > 0) rate else f.rate), layout(f.channels)), if (f.delayMs > 0) "${f.delayMs} ms" else ""),
        // (Android doesn't say how many bits it plays)
        if (bluetooth) Effect.LOSSY else if (rate <= 0 || f.rate <= 0 || deep && f.full) Effect.UNKNOWN else Effect.SAME,
    )

    val after = steps.drop(1).map { it.effect }
    val quality = when {
        codec.isEmpty() && kbps == 0 -> Quality.UNKNOWN
        // (a small file made into a bigger one is still as it was)
        steps.any { it.effect == Effect.LOW } -> Quality.STANDARD
        exact && after.all { it == Effect.SAME } -> Quality.LOSSLESS
        else -> Quality.HIGH
    }
    val said = list(", ", converted, if (bluetooth) (if (kbps > 0) "re-encoded for Bluetooth" else "Re-encoded for Bluetooth") else "")
    val about = said.ifEmpty {
        when {
            steps.any { it.effect == Effect.CHANGED && it.part != Part.MIXER } -> "Adjusted by Plexora"
            resampled -> "Resampled by Android"
            Effect.UNKNOWN in after -> "Untouched up to Android"
            else -> "Untouched"
        }
    }
    return SignalPath(quality, "This device · $about", steps)
}
