package com.plexora.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sin

class SoundTest {
    // Real ramps from a Plex server.
    private val abruptEnd = "-49.30 0.17;-36.54 0.27;-9.10 0.37;-7.65 0.47;-3.89 0.57;-1.23 0.67;0.49 4.67;3.32 4.97;6.09 29.17;"
    private val fadeOutEnd = "-51.00 0.11;-33.97 1.91;-28.50 2.01;-23.71 2.31;-20.98 2.71;-17.84 3.31;-14.50 3.71;-11.12 3.91;-8.60 4.11;-4.85 4.21;-2.45 4.31;0.38 4.51;3.24 6.21;6.45 14.51;"
    private val loudStart = "-51.00 0.00;4.41 0.10;6.14 0.20;"

    private fun song(album: String = "", seconds: Int = 200) = Track("1", "a", "b", albumKey = album, durationMs = seconds * 1000L)
    private val fading = Loudness(loudStart, fadeOutEnd)
    private val abrupt = Loudness(loudStart, abruptEnd)

    @Test
    fun aSweetFadeOverlapsAFadeOutButNotAnAbruptEnding() {
        val set = SoundSettings(fadeSeconds = 10)
        val f = Fade.between(song(), song(), fading, abrupt, set)!!
        assertEquals(4.3, f.overlap, 0.6)
        assertEquals(0.0, f.fadeIn, 0.0)
        assertNull(Fade.between(song("7"), song("7"), fading, abrupt, set))
        assertNull(Fade.between(song(), song(), null, abrupt, set))
        val hard = Fade.between(song(), song(), abrupt, abrupt, set)
        assertTrue("$hard", hard == null || hard.overlap < 0.8)
    }

    @Test
    fun aCrossfadeIsShortForShortSongsAndKeepsItsPower() {
        val f = Fade.between(song(seconds = 6), song(), null, null, SoundSettings(Transition.CROSSFADE))!!
        assertEquals(3.0, f.overlap, 0.0)
        for (i in 0..10) f.volumes(0.3 * i).let { (a, b) -> assertEquals(1f, a * a + b * b, 1e-4f) }
        assertEquals(0f, f.volumes(3.0).first, 1e-4f)
    }

    @Test
    fun levelsComeFromTheSongOrItsAlbumAndStopAtThePeak() {
        fun db(f: Float) = 20 * log10(f)
        val loud = Loudness(gain = -14.32, albumGain = -12.0, peak = 1.0, albumPeak = 1.0)
        assertEquals(-10.32f, db(loud.factor(Levelling.AUTO, false)), 0.01f)
        assertEquals(-8f, db(loud.factor(Levelling.AUTO, true)), 0.01f)
        assertEquals(-8f, db(loud.factor(Levelling.ALBUM, false)), 0.01f)
        assertEquals(1f, loud.factor(Levelling.OFF, true), 0f)
        assertEquals(6.02f, db(Loudness(gain = 6.0, peak = 0.5).factor(Levelling.SONG, false)), 0.01f)
        assertEquals(1f, Loudness(gain = 6.0, peak = 1.0).factor(Levelling.SONG, false), 0f)
        assertEquals(1f, Loudness().factor(Levelling.AUTO, false), 0f)
    }

    private fun levelAt(hz: Double, s: EqSettings): Double {
        val eq = Equalizer(48_000, 1).apply { set(s) }
        val top = (0 until 48_000).maxOf { i -> abs(eq.run(0, 0.25 * sin(2 * PI * hz * i / 48_000))).takeIf { i > 24_000 } ?: 0.0 }
        return 20 * log10(top / 0.25)
    }

    @Test
    fun aBandBoostsItsOwnFrequency() {
        val s = EqSettings(on = true, bands = List(10) { if (it == 5) 6f else 0f }, limit = false)
        assertEquals(6.0, levelAt(1000.0, s), 0.5)
        assertEquals(0.0, levelAt(100.0, s), 0.5)
        assertEquals(0.0, levelAt(1000.0, s.copy(limit = true)), 0.5)
        assertEquals(-6.0, levelAt(100.0, s.copy(limit = true)), 0.5)
        val over = Equalizer(48_000, 1).apply { set(EqSettings(on = true, preamp = 12f)) }
        assertTrue((0 until 1000).all { abs(over.run(0, if (it % 2 == 0) 1.0 else -1.0)) <= 1.0 })
    }

    @Test
    fun smallSongsArentMadeSmaller() {
        val s = SoundSettings(mobileKbps = 192)
        assertEquals(192, s.kbpsFor(Track("1", "", "", codec = "flac", bitrate = 900), true))
        assertEquals(0, s.kbpsFor(Track("1", "", "", codec = "flac", bitrate = 900), false))
        assertEquals(0, s.kbpsFor(Track("1", "", "", codec = "mp3", bitrate = 200), true))
        assertEquals(192, s.kbpsFor(Track("1", "", "", codec = "mp3", bitrate = 320), true))
    }

    @Test
    fun anAnalysisIsAskedForOnceAndKept() {
        FakePlex {
            """{"MediaContainer":{"Metadata":[{"Media":[{"Part":[{"Stream":[{"streamType":2,"gain":"-14.32","albumPeak":0.98,"startRamp":"-50 0;5 0.1;"}]}]}]}]}}"""
        }.use { plex ->
            val file = File(tempDir(), "loudness.json")
            val c = plex.client()
            val finder = LoudnessFinder(c, file)
            val l = finder.of(song())!!
            assertEquals(-14.32, l.gain!!, 0.0)
            assertEquals(0.98, l.albumPeak!!, 0.0)
            finder.of(song())
            finder.save()
            assertEquals(l, LoudnessFinder(c, file).of(song()))
            assertEquals(1, plex.asked.size)
        }
    }

    @Test
    fun settingsAreKept() {
        val file = File(tempDir(), "sound.json")
        val s = SoundSettings(Transition.GAPLESS, 3, Levelling.OFF, 320, 128, EqSettings(true, preamp = 2f))
        SoundStore(file).save(s)
        assertEquals(s, SoundStore(file).settings)
    }
}
