package com.plexora.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SignalPathTest {
    private val flac = Track("1", "Song", "Artist", codec = "flac", sampleRate = 48_000, bitDepth = 16)
    private val speaker = SoundOutput(SoundOutput.Kind.SPEAKER, "This phone's speaker", 48_000)
    private val plain = SoundFacts(flac, "FLAC 48/16", home = true, rate = 48_000, output = speaker)

    private fun SoundFacts.steps() = signalPath(this).steps.map { "${it.title}: ${it.effect}" }

    @Test
    fun untouchedSoundIsLossless() {
        assertEquals(listOf("FLAC 48/16: SAME", "Sent as it is: SAME", "This phone's speaker: SAME"), plain.steps())
        assertEquals("Lossless", signalPath(plain).title)
        // Downloaded, nothing is sent.
        assertEquals(listOf("FLAC 48/16: SAME", "This phone's speaker: SAME"), plain.copy(downloaded = true).steps())
        // Plex calls the sound of a WAV file "pcm_s16le".
        assertEquals("Lossless", signalPath(plain.copy(track = flac.copy(codec = "pcm_s16le"))).title)
    }

    @Test
    fun aCompressedFileIsAsGoodAsItGets() {
        val mp3 = plain.copy(track = flac.copy(codec = "mp3", bitDepth = 0), format = "MP3 320 kbps")
        assertEquals("As good as the file", signalPath(mp3).title)
        assertEquals("Changed on the way", signalPath(mp3.copy(equalizer = true)).title)
    }

    @Test
    fun whatChangesTheSoundIsNamedInOrder() {
        val f = plain.copy(track = flac.copy(sampleRate = 96_000, bitDepth = 24), format = "FLAC 96/24", rate = 96_000, equalizer = true, level = 0.5f)
        assertEquals(
            listOf("FLAC 96/24: SAME", "Sent as it is: SAME", "24-bit to 16-bit: CHANGED", "Equalizer: CHANGED", "Volume levelling: −6.0 dB: CHANGED", "This phone's speaker: CHANGED"), f.steps(),
        )
        assertEquals("Android changes 96 kHz to the 48 kHz it plays at.", signalPath(f).steps.last().about)
        assertEquals("Changed on the way", signalPath(f).title)
        assertTrue(plain.copy(level = 1.001f).steps().none { "levelling" in it })
    }

    @Test
    fun conversionsSayWhy() {
        fun plex(f: SoundFacts) = signalPath(f).let { p -> assertEquals("Compressed on the way", p.title); p.steps.single { it.part == Part.PLEX } }
        val f = plain.copy(track = flac.copy(bitDepth = 24), kbps = 192)
        assertEquals(PathStep(Part.PLEX, "Made into MP3 192 by Plex", "To use less data, as set in Settings.", Effect.LOSSY, Fix.PLAYBACK), plex(f))
        assertTrue("what's MP3 by now has no 24 bits", f.steps().none { "16-bit" in it })
        assertEquals(Fix.PLEX, plex(f.copy(needed = true, relay = true)).fix)
        assertEquals("The original file can't be played here. No decoder.", plex(f.copy(needed = true, why = "No decoder.")).about)
        assertEquals("That's how it was downloaded to this phone.", plex(f.copy(downloaded = true)).about)
    }

    @Test
    fun whatCantBeSeenIsntCalledLossless() {
        fun on(k: SoundOutput.Kind) = signalPath(plain.copy(output = SoundOutput(k, "Something", 48_000))).title
        assertEquals("Compressed on the way", on(SoundOutput.Kind.BLUETOOTH))
        assertEquals("Can't see all of it", on(SoundOutput.Kind.USB))
        assertEquals("Can't see all of it", signalPath(plain.copy(output = null)).title)
        assertEquals("Can't see all of it", signalPath(plain.copy(rate = 0)).title)
    }

    @Test
    fun castingSaysWhatTheOtherEndGets() {
        val desk = CastTarget("x", "Desk", "Plexamp", true, emptyList())
        val nest = CastTarget("cast:x", "Kitchen", "Nest", true, emptyList())
        // (the equalizer and levelling are only for what plays here)
        val f = plain.copy(cast = desk, equalizer = true, level = 0.5f, downloaded = true)
        assertEquals(listOf("FLAC 48/16: SAME", "Desk: UNKNOWN"), f.steps())
        assertEquals(listOf("FLAC 48/16: SAME", "Sent as it is: SAME", "Kitchen: UNKNOWN"), f.copy(cast = nest, castConverted = false).steps())
        assertEquals("Compressed on the way", signalPath(f.copy(cast = nest, castConverted = true)).title)
    }
}
