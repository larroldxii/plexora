package com.plexora.core

import java.util.Locale
import kotlin.math.abs
import kotlin.math.log10

/** What a step does to the sound. */
enum class Effect { SAME, CHANGED, LOSSY, UNKNOWN }

/** Where a step can be changed. */
enum class Fix { PLAYBACK, EQUALIZER, PLEX }

enum class Part { FILE, PLEX, APP, EQUALIZER, LEVEL, OUTPUT }

data class PathStep(val part: Part, val title: String, val about: String, val effect: Effect, val fix: Fix? = null)

/** What this phone plays on. */
data class SoundOutput(val kind: Kind, val name: String, /** The rate Android mixes at, or 0. */ val rate: Int) {
    enum class Kind { SPEAKER, WIRED, USB, BLUETOOTH, OTHER }
}

/** What's known of how the song playing gets to the speakers. */
data class SoundFacts(
    val track: Track,
    /** The file's format, as it's shown elsewhere. */
    val format: String,
    val downloaded: Boolean = false,
    /** What Plex converts it to in kbit/s, or 0 for the original file. */
    val kbps: Int = 0,
    /** It's converted because the original can't be had or played, not to use less data. */
    val needed: Boolean = false,
    val why: String = "",
    val relay: Boolean = false,
    /** The server is reached at home. */
    val home: Boolean = false,
    /** What the player gets, in Hz, or 0. */
    val rate: Int = 0,
    /** How much louder or quieter volume levelling plays it: 1 for as it is. */
    val level: Float = 1f,
    val equalizer: Boolean = false,
    val output: SoundOutput? = null,
    val cast: CastTarget? = null,
    /** Whether what it's cast to gets Plex's conversion, when that's known. */
    val castConverted: Boolean? = null,
)

/** Each step from the song's file to the speakers. The same is on Windows, in ui/js/03-player.js. */
data class SignalPath(val steps: List<PathStep>) {
    private val file = steps.first().effect
    private val after = steps.drop(1).map { it.effect }

    /** What it comes to. */
    val effect: Effect = when {
        Effect.LOSSY in after -> Effect.LOSSY
        Effect.CHANGED in after -> Effect.CHANGED
        Effect.UNKNOWN in after || file == Effect.UNKNOWN -> Effect.UNKNOWN
        else -> file
    }

    val title: String = when {
        Effect.LOSSY in after -> "Compressed on the way"
        effect == Effect.CHANGED -> "Changed on the way"
        effect == Effect.UNKNOWN -> "Can't see all of it"
        file == Effect.LOSSY -> "As good as the file"
        else -> "Lossless"
    }

    val about: String = when {
        Effect.LOSSY in after -> "Some detail is lost where it says Compressed."
        effect == Effect.CHANGED && file == Effect.LOSSY -> "The sound is adjusted where it says Changed. The file itself is compressed too."
        effect == Effect.CHANGED -> "Nothing is compressed, but the sound is adjusted where it says Changed."
        effect == Effect.UNKNOWN -> "Plexora changes nothing, but it can't see what happens at the end."
        file == Effect.LOSSY -> "Nothing is changed on the way. The file itself is compressed."
        else -> "Nothing is changed on the way from the file."
    }
}

private val EXACT = setOf("flac", "alac", "wav", "aiff")

private fun khz(hz: Int) = "%.1f".format(Locale.ROOT, hz / 1000.0).removeSuffix(".0") + " kHz"

fun signalPath(f: SoundFacts): SignalPath {
    val t = f.track
    val codec = t.codec.lowercase()
    val exact = codec in EXACT || codec.startsWith("pcm")
    val steps = ArrayList<PathStep>()
    fun add(part: Part, title: String, about: String, effect: Effect, fix: Fix? = null) = steps.add(PathStep(part, title, about, effect, fix))

    val here = f.downloaded && f.cast == null
    add(
        Part.FILE, f.format.ifEmpty { "The song's file" }, if (here && f.kbps == 0) "Downloaded to this phone" else "On your Plex server",
        if (exact) Effect.SAME else if (codec.isEmpty()) Effect.UNKNOWN else Effect.LOSSY,
    )
    if (f.cast != null) {
        when (f.castConverted) {
            true -> add(Part.PLEX, "Made into MP3 320 by Plex", "${f.cast.name} doesn't take the original file.", Effect.LOSSY)
            false -> add(Part.PLEX, "Sent as it is", "${f.cast.name} gets the original file.", Effect.SAME)
            null -> {}
        }
        add(
            Part.OUTPUT, f.cast.name,
            if (f.cast.isSpeaker) "It plays the song by itself. Plexora can't see what it does with the sound."
            else "It gets the song from your Plex server by itself, and may have it converted. Plexora can't see that.",
            Effect.UNKNOWN,
        )
        return SignalPath(steps)
    }

    if (f.kbps > 0) add(
        Part.PLEX, "Made into MP3 ${f.kbps} by Plex",
        when {
            here -> "That's how it was downloaded to this phone."
            !f.needed -> "To use less data, as set in Settings."
            f.relay -> "Your server is reached through Plex's relay, which won't send the original file."
            else -> "The original file can't be played here.${if (f.why.isEmpty()) "" else " ${f.why.trimEnd('.')}."}"
        },
        Effect.LOSSY, if (here) null else if (!f.needed) Fix.PLAYBACK else if (f.relay) Fix.PLEX else null,
    ) else if (!here) add(Part.PLEX, "Sent as it is", if (f.home) "The original file, over your home network." else "The original file, from outside your home.", Effect.SAME)

    if (f.kbps == 0 && exact && t.bitDepth > 16) add(Part.APP, "${t.bitDepth}-bit to 16-bit", "Plexora plays 16-bit sound on Android.", Effect.CHANGED)
    if (f.equalizer) add(Part.EQUALIZER, "Equalizer", "It's on, as you set it.", Effect.CHANGED, Fix.EQUALIZER)
    val db = if (f.level > 0) 20 * log10(f.level) else 0f
    if (abs(db) >= 0.05f) add(
        Part.LEVEL, "Volume levelling: ${if (db > 0) "+" else "−"}${"%.1f".format(Locale.ROOT, abs(db))} dB", "So that songs play about equally loud.", Effect.CHANGED, Fix.PLAYBACK,
    )

    val o = f.output
    when (o?.kind) {
        null -> add(Part.OUTPUT, "This phone", "Android doesn't say what it plays on.", Effect.UNKNOWN)
        SoundOutput.Kind.BLUETOOTH -> add(Part.OUTPUT, o.name, "Bluetooth compresses the sound again. Apps can't see how much.", Effect.LOSSY)
        SoundOutput.Kind.USB, SoundOutput.Kind.OTHER -> add(Part.OUTPUT, o.name, "Android sends the sound on to it. Apps can't see at what quality.", Effect.UNKNOWN)
        else -> when {
            o.rate <= 0 || f.rate <= 0 -> add(Part.OUTPUT, o.name, "Android doesn't say at what quality.", Effect.UNKNOWN)
            o.rate == f.rate -> add(Part.OUTPUT, o.name, "Android plays at ${khz(o.rate)}, the same as the song.", Effect.SAME)
            else -> add(Part.OUTPUT, o.name, "Android changes ${khz(f.rate)} to the ${khz(o.rate)} it plays at.", Effect.CHANGED)
        }
    }
    return SignalPath(steps)
}
