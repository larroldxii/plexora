package com.plexora.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SignalPathTest {
    private val flac = Track("1", "Song", "Artist", codec = "flac", bitrate = 1100, sampleRate = 48_000, bitDepth = 16, channels = 2)
    private val speaker = SoundOutput(SoundOutput.Kind.SPEAKER, "Phone speaker", 48_000)
    private val plain = SoundFacts(flac, rate = 48_000, channels = 2, output = speaker)

    private fun SoundFacts.steps() = signalPath(this).steps.map { s -> "${s.part} ${s.name}: ${s.about}: ${s.effect}" }
    private fun SoundFacts.sum() = signalPath(this).let { "${it.quality}: ${it.about}" }

    @Test
    fun untouchedSoundIsLossless() {
        assertEquals(
            listOf("SOURCE FLAC: 1.1 Mbps · 48 kHz / 16-bit int / Stereo: SAME", "DECODER : 16-bit int: SAME", "MIXER : : SAME", "OUTPUT Phone speaker: 48 kHz / Stereo: SAME"), plain.steps(),
        )
        assertEquals("LOSSLESS: This device · Untouched", plain.sum())
        assertEquals("FLAC · Downloaded", signalPath(plain.copy(downloaded = true)).steps.first().name)
        // Plex calls the sound of a WAV file "pcm_s16le".
        assertEquals("LOSSLESS: This device · Untouched", plain.copy(track = flac.copy(codec = "pcm_s16le")).sum())
    }

    @Test
    fun aCompressedFileIsntLossless() {
        val mp3 = plain.copy(track = flac.copy(codec = "mp3", bitDepth = 0, bitrate = 320))
        assertEquals("HIGH: This device · Untouched", mp3.sum())
        assertEquals("SOURCE MP3: 320 kbps · 48 kHz / Stereo: LOSSY", mp3.steps().first())
        assertEquals("DECODER : MP3 › 16-bit int: SAME", mp3.steps()[1])
        assertEquals("STANDARD: This device · Untouched", mp3.copy(track = mp3.track.copy(bitrate = 128)).sum())
    }

    @Test
    fun whatChangesTheSoundIsNamedInOrder() {
        val f = plain.copy(track = flac.copy(sampleRate = 96_000, bitDepth = 24), rate = 96_000, equalizer = true, level = 0.5f)
        assertEquals(
            listOf("DECODER : 24-bit int › 16-bit int: CHANGED", "EQUALIZER : On, as you set it: CHANGED", "LEVEL : -6.0 dB: CHANGED", "MIXER : 96 kHz › 48 kHz: CHANGED", "OUTPUT Phone speaker: 48 kHz / Stereo: SAME"), f.steps().drop(1),
        )
        assertEquals("HIGH: This device · Adjusted by Plexora", f.sum())
        assertEquals("HIGH: This device · Resampled by Android", plain.copy(rate = 44_100).sum())
        assertTrue(signalPath(plain.copy(level = 1.001f)).steps.none { it.part == Part.LEVEL })
    }

    @Test
    fun moreThan16BitsStay() {
        val f = plain.copy(track = flac.copy(bitDepth = 24), full = true, delayMs = 240)
        assertEquals(listOf("DECODER : 24-bit int › 32-bit float: SAME", "MIXER : : SAME", "OUTPUT Phone speaker: 48 kHz / Stereo · 240 ms: UNKNOWN"), f.steps().drop(1))
        assertEquals("HIGH: This device · Untouched up to Android", f.sum())
    }

    @Test
    fun conversionsSayWhy() {
        fun plex(f: SoundFacts) = signalPath(f).steps.single { it.part == Part.PLEX }
        val f = plain.copy(track = flac.copy(bitDepth = 24), kbps = 192)
        assertEquals(PathStep(Part.PLEX, "Plex", "FLAC › MP3 192 kbps", Effect.LOW, "To use less data, as set in Settings.", Fix.PLAYBACK), plex(f))
        assertEquals("STANDARD: This device · Converted by Plex", f.sum())
        assertEquals("HIGH: This device · Converted by Plex", f.copy(kbps = 320).sum())
        assertTrue("what's MP3 by now has no 24 bits", f.steps().any { it == "DECODER : MP3 › 16-bit int: SAME" })
        assertEquals(Fix.PLEX, plex(f.copy(needed = true, relay = true)).fix)
        assertEquals("The original file can't be played here. No decoder.", plex(f.copy(needed = true, why = "No decoder.")).why)
        assertEquals("That's how it was downloaded.", plex(f.copy(downloaded = true)).why)
    }

    @Test
    fun whatCantBeSeenIsntCalledLossless() {
        fun on(k: SoundOutput.Kind) = plain.copy(output = SoundOutput(k, "Something", 48_000)).sum()
        assertEquals("HIGH: This device · Re-encoded for Bluetooth", on(SoundOutput.Kind.BLUETOOTH))
        assertEquals("HIGH: This device · Untouched up to Android", on(SoundOutput.Kind.USB))
        assertEquals("HIGH: This device · Untouched up to Android", plain.copy(output = null).sum())
        assertEquals("HIGH: This device · Untouched up to Android", plain.copy(rate = 0).sum())
        assertEquals("UNKNOWN: This device · Untouched", plain.copy(track = flac.copy(codec = "")).sum())
        assertEquals("HIGH: This device · Converted by Plex, re-encoded for Bluetooth", plain.copy(kbps = 320, output = SoundOutput(SoundOutput.Kind.BLUETOOTH, "Buds", 48_000)).sum())
    }

    @Test
    fun castingSaysWhatTheOtherEndGets() {
        val desk = CastTarget("x", "Desk", "Plexamp", true, emptyList())
        val nest = CastTarget("cast:x", "Kitchen", "Nest", true, emptyList())
        // (the equalizer and levelling are only for what plays here)
        val f = plain.copy(cast = desk, equalizer = true, level = 0.5f, downloaded = true)
        assertEquals(listOf("OUTPUT Desk: Gets the song from Plex by itself: UNKNOWN"), f.steps().drop(1))
        assertEquals("UNKNOWN: Desk · What it does with the sound can't be seen", f.sum())
        assertEquals("HIGH: Kitchen · Gets the original file", f.copy(cast = nest, castConverted = false).sum())
        assertEquals("HIGH: Kitchen · Converted by Plex", f.copy(cast = nest, castConverted = true).sum())
    }
}
