package com.plexora.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class AnalysisTest {
    private fun tone(hz: Double, rate: Int, n: Int) = FloatArray(n) { (0.01 * sin(2 * PI * hz * it / rate)).toFloat() }

    @Test
    fun aToneShowsAtItsPitch() {
        val s = Spectrum()
        repeat(20) { s.read(tone(1000.0, 48_000, Spectrum.SIZE)) }
        val at = s.levels.indices.maxBy { s.levels[it] }
        assertTrue("peak at bin $at", abs(at * 48_000.0 / Spectrum.SIZE - 1000) < 12)
        assertTrue(s.levels[at] > 0.5f)
        assertTrue(s.levels[at * 4] < 0.1f)
        repeat(60) { s.read(FloatArray(Spectrum.SIZE)) }
        assertEquals(0f, s.levels.max(), 0f)
    }

    @Test
    fun itFollowsTheSoundAsFastHoweverOftenItsRead() {
        val sound = tone(1000.0, 48_000, Spectrum.SIZE)
        val often = Spectrum().apply { repeat(12) { read(sound, 0.5f) } }
        val seldom = Spectrum().apply { repeat(6) { read(sound) } }
        for (i in often.levels.indices) assertEquals(seldom.levels[i], often.levels[i], 0.001f)
    }

    @Test
    fun theTapeGivesWhatIsHeardNotWhatWasWrittenLast() {
        val tape = SoundTape(10_000)
        // Ten pieces of 100 ms, each full of its own number.
        for (i in 0 until 10) tape.write(i * 100_000L, FloatArray(100) { i.toFloat() }, 100, 1000)
        val out = FloatArray(50)
        assertTrue(tape.read(400_000, out))
        assertEquals(setOf(3f), out.toSet())
        assertTrue(tape.read(1_000_000, out))
        assertEquals(setOf(9f), out.toSet())
        assertFalse("not written yet", tape.read(1_100_000, out))
        assertEquals(setOf(0f), out.toSet())
        // Somewhere else in the song: what was before it isn't its past.
        tape.write(60_000_000, FloatArray(60) { 1f }, 60, 1000)
        assertFalse(tape.read(60_010_000, out))
        assertTrue(tape.read(60_060_000, out))
    }

    @Test
    fun theTapeGoesRound() {
        val tape = SoundTape(1000)
        for (i in 0 until 50) tape.write(i * 100_000L, FloatArray(100) { i.toFloat() }, 100, 1000)
        val out = FloatArray(100)
        assertTrue(tape.read(4_500_000, out))
        assertEquals(setOf(44f), out.toSet())
        assertFalse("written over", tape.read(3_000_000, out))
    }
}
