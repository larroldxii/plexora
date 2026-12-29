package com.plexora.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

class MixingTest {
    /** A made-up song: drums at [bpm] with the first bar at [first] seconds, over a chord. */
    private fun song(rate: Int, secs: Double, bpm: Double, first: Double, chord: List<Double> = A_MINOR): FloatArray {
        val dice = Random(7)
        return FloatArray((secs * rate).toInt()) { i ->
            val t = i.toDouble() / rate
            if (t < first) return@FloatArray 0f
            val b = (t - first) * bpm / 60
            val beat = floor(b).toLong()
            val into = (b - beat) * 60 / bpm
            val hz = 50 + 60 * exp(-into * 40)
            (chord.sumOf { 0.04 * sin(2 * PI * it * t) } + (if (beat % 4 == 0L) 0.6 else 0.25) * exp(-into * 12) * sin(2 * PI * hz * into) + 0.15 * (dice.nextDouble() * 2 - 1) * exp(-into * 60)).toFloat()
        }
    }

    private fun hear(x: FloatArray, rate: Int): MixFacts {
        val ear = SongEar()
        for (from in x.indices step 4000) ear.hear(x.copyOfRange(from, min(from + 4000, x.size)), min(4000, x.size - from), rate)
        return ear.heard().facts()!!
    }

    private fun off(at: Double, bpm: Double, first: Double, beats: Int): Double {
        val p = 60 / bpm * beats
        return (at - first).mod(p).let { min(it, p - it) }
    }

    @Test
    fun findsTheTempoTheBeatsAndTheKey() {
        for ((bpm, first, rate) in listOf(Triple(124.0, 0.73, 44_100), Triple(92.5, 1.4, 48_000), Triple(140.0, 0.2, 96_000))) {
            val f = hear(song(rate, 100.0, bpm, first), rate)
            assertEquals(100.0, f.len, 0.01)
            assertEquals(first, f.start, 0.06)
            for (b in listOf(f.head, f.tail)) {
                assertTrue("$f", b.sure && abs(b.bpm / bpm - 1) < 0.002)
                assertTrue("$bpm: $b", off(b.at, bpm, first, 4) < 0.025)
            }
            assertEquals("8A", f.camelot)
            assertEquals("A minor", f.keyName)
        }
    }

    @Test
    fun theEndCanBeHeardByItself() {
        val x = song(44_100, 200.0, 124.0, 0.73)
        val ear = SongEar()
        ear.hear(x, 46 * 44_100, 44_100)
        assertTrue(ear.startHeard)
        ear.jump(150.0)
        ear.hear(x.copyOfRange(150 * 44_100, x.size), 50 * 44_100, 44_100)
        val f = ear.heard().facts()!!
        assertEquals(200.0, f.len, 0.01)
        assertTrue("$f", off(f.tail.at, 124.0, 0.73, 4) < 0.025 && f.tail.at > 160 && off(f.head.at, 124.0, 0.73, 4) < 0.025)
    }

    @Test
    fun isNotSureOfBeatsThatAreNotThere() {
        val dice = Random(5)
        val f = hear(FloatArray(44_100 * 60) { dice.nextFloat() * 0.4f - 0.2f }, 44_100)
        assertFalse("$f", f.head.sure || f.tail.sure)
        assertEquals(0, f.bpm)
    }

    @Test
    fun songsMeetOnTheBeat() {
        val a = hear(song(44_100, 150.0, 124.0, 0.73), 44_100)
        val b = hear(song(44_100, 150.0, 121.0, 0.31), 44_100)
        val h = Handover.between(a, b, MixAsk())!!
        assertEquals(MixStyle.BLEND, h.style)
        assertEquals(121.0 / 124, h.rate, 0.003)
        assertEquals(32 * 60 / 121.0, h.secs, 0.1)
        assertTrue("$h", h.inTime && off(h.outAt, 124.0, 0.73, 4) < 0.03 && off(h.inAt, 121.0, 0.31, 4) < 0.03)
        assertTrue("$h", h.outAt + h.secs * h.rate <= a.end + 0.2)
        // Another tempo altogether: a plain, shorter fade.
        val c = hear(song(44_100, 150.0, 97.0, 0.0), 44_100)
        val plain = Handover.between(a, c, MixAsk())!!
        assertTrue("$plain", plain.style == MixStyle.FADE && plain.rate == 1.0 && plain.secs < 9)
        assertNull(Handover.between(a, b, MixAsk(MixStyle.OFF)))
        val cut = Handover.between(a, b, MixAsk(MixStyle.CUT))!!
        assertTrue("$cut", cut.secs < 0.1 && off(cut.outAt, 124.0, 0.73, 1) < 0.06)
    }

    @Test
    fun theWheel() {
        assertTrue(keysFit(0, 21) && keysFit(0, 7) && keysFit(0, 5))
        assertFalse(keysFit(0, 6) || keysFit(-1, 0) || keysFit(7, 21))
    }

    @Test
    fun goesFromTheOneSongToTheOtherInEveryStyle() {
        for (s in MixStyle.entries - MixStyle.AUTO - MixStyle.OFF) {
            val h = Handover(s, 0.0, 0.0, if (s == MixStyle.CUT) 0.03 else 2.0, 0.98, curves = if (s == MixStyle.OWN) WILD else null)
            val m = Blend(h, 44_100, 1)
            val wave = FloatArray(4 * 44_100) { (0.5 * sin(2 * PI * 300 * it / 44_100)).toFloat() }
            m.feed(wave, wave.size)
            val n = m.length.toInt()
            val out = wave.copyOf(n)
            for (from in 0 until n step 777) {
                val some = out.copyOfRange(from, min(from + 777, n))
                m.run(some, some.size)
                some.copyInto(out, from)
            }
            assertTrue(m.over)
            assertEquals("$s", wave[n - 1], out[n - 1], 0.02f)
            val step = (1 until n).maxOf { abs(out[it] - out[it - 1]) }
            assertTrue("$s jumps by $step", step < 0.08f)
        }
    }

    @Test
    fun stretchingKeepsThePitch() {
        for (speed in listOf(0.95, 1.05)) {
            val x = FloatArray(5 * 44_100) { (0.5 * sin(2 * PI * 440 * it / 44_100)).toFloat() }
            val out = Samples()
            Stretch(44_100, 1, speed).feed(x, x.size, out)
            val y = FloatArray(out.size) { out[it] }
            assertEquals(5 / speed, y.size / 44_100.0, 0.1)
            assertEquals(440.0, (1 until y.size).count { y[it - 1] < 0 && y[it] >= 0 } * 44_100.0 / y.size, 2.0)
        }
    }

    @Test
    fun changesTheRate() {
        for ((from, to) in listOf(44_100 to 48_000, 96_000 to 44_100, 44_100 to 44_100)) {
            val x = FloatArray(from * 2 * 2) { (0.5 * sin(2 * PI * (if (it % 2 == 0) 1000 else 300) * (it / 2) / from)).toFloat() }
            val out = Samples()
            val r = Rates(from, to, 2)
            for (at in x.indices step 1000) x.copyOfRange(at, min(at + 1000, x.size)).let { r.feed(it, it.size) { y, n -> out.add(y, n) } }
            assertEquals(to * 2.0, out.size / 2.0, 60.0)
            for (i in 2000 until to) for (c in 0..1) assertEquals(0.5 * sin(2 * PI * (if (c == 0) 1000 else 300) * i / to), out[i * 2 + c].toDouble(), 0.002)
        }
    }

    @Test
    fun keepsWhatWasPickedForAList() {
        val file = File.createTempFile("mixed", ".json")
        val (a, b, c) = List(3) { Track(key = "$it", title = "Song $it", artist = "") }
        val store = MixedStore(file)
        store.save(store.lists.switched("900", true).picked("900", a, b, MixAsk(MixStyle.RISE, 16)))
        val l = MixedStore(file).lists
        assertEquals("Rise · medium", l.between("900", a, b)!!.title)
        assertEquals(MixAsk(), l.between("900", b, c))
        assertNull(l.between("901", a, b))
        assertNull(l.switched("900", false).between("900", a, b))
        assertEquals(MixedLists(), l.picked("900", a, b, MixAsk()).switched("900", false))
        file.delete()
    }

    @Test
    fun ordersSongsBySmoothness() {
        fun f(bpm: Double, key: Int) = MixFacts(200.0, 0.0, 200.0, Beats(bpm, 0.0, true), Beats(bpm, 0.0, true), key)
        val songs = List(5) { Track(key = "$it", title = "$it", artist = "") }
        val facts = mapOf("0" to f(120.0, 0), "1" to f(90.0, 0), "2" to null, "3" to f(122.0, 7), "4" to f(121.0, 6))
        assertEquals(listOf("0", "3", "4", "1", "2"), smoothest(songs, facts).map { it.key })
    }

    @Test
    fun findsTheSongsThatGoAfterOne() {
        fun f(bpm: Double, key: Int) = Beats(bpm, 0.0, bpm > 0).let { MixFacts(200.0, 0.0, 199.0, it, it, key) }
        // 21: A minor (8A); 0: C major (8B); 16: E minor (9A); 13: C sharp minor (12A).
        val all = mapOf(
            "clash" to f(124.0, 13), "major" to f(122.0, 0), "next" to f(127.0, 16), "far" to f(140.0, 21),
            "none" to f(0.0, 21), "half" to f(62.0, 21), "same" to f(124.0, 21), "no-key" to f(124.0, -1), "edge" to f(130.0, 21),
        )
        assertEquals(
            listOf(
                Triple("half", "half the tempo · same key", true),
                Triple("same", "same tempo · same key", true),
                Triple("next", "3 BPM faster · keys go together · sounds alike", true),
                Triple("major", "2 BPM slower · keys go together", true),
                Triple("edge", "6 BPM faster · same key", true),
                Triple("clash", "same tempo", false),
                Triple("no-key", "same tempo", false),
            ),
            mixFits(mapOf("a" to f(124.0, 21)), all, setOf("next")).map { Triple(it.key, it.how, it.keys) },
        )
        // Of several songs, the one it goes best after.
        val to = mixFits(mapOf("a" to f(124.0, 21), "b" to f(139.0, 21), "c" to f(124.0, 13)), all, emptySet()).associate { it.key to it.to }
        assertEquals(listOf("b", "c", "a", null), listOf("far", "clash", "same", "none").map { to[it] })
        assertTrue(mixFits(mapOf("a" to f(0.0, 21)), all, emptySet()).isEmpty())
    }

    @Test
    fun aMixCanBePutSomewhereElse() {
        val a = hear(song(44_100, 150.0, 124.0, 0.73), 44_100)
        val b = hear(song(44_100, 150.0, 121.0, 0.31), 44_100)
        val h = Handover.between(a, b, MixAsk(beats = 12, out = 130.1, into = 16.4))!!
        assertTrue("$h", abs(h.outAt - 130.1) < 0.25 && off(h.outAt, 124.0, 0.73, 1) < 0.03)
        assertTrue("$h", abs(h.inAt - 16.4) < 0.25 && off(h.inAt, 121.0, 0.31, 1) < 0.03)
        assertEquals(12 * 60 / 121.0, h.secs, 0.05)
        // Not too far, and no longer than the first song lasts.
        val far = Handover.between(a, b, MixAsk(out = 20.0, into = 100.0))!!
        assertTrue("$far", abs(far.outAt - (a.end - 30)) < 0.3 && abs(far.inAt - (b.start + 30)) < 0.3)
        val late = Handover.between(a, b, MixAsk(out = 147.0, beats = 32))!!
        assertTrue("$late", late.secs in 2.4..3.3 && late.most * late.beat <= 3.3)
        assertNotNull(Handover.between(a, b, MixAsk(out = 999.0, into = -5.0)))
        assertEquals(130.1, Handover.between(a, b, MixAsk(MixStyle.CUT, out = 130.1))!!.outAt, 0.25)
        val own = Handover.between(a, b, MixAsk(MixStyle.OWN, curves = MixCurves(WILD.a.with(0, 0, 0.5f), WILD.b.with(3, 1, -3f))))!!.curves!!
        assertTrue("$own", own.a.volume.first() == 1f && own.a.volume.last() == 0f && own.b.filter[1] == -1f && own.b.volume.last() == 1f)
        assertEquals(MixStyle.FADE, Handover.between(a, b, MixAsk(MixStyle.OWN))!!.style)
    }

    @Test
    fun whatIsDrawnByHandIsKept() {
        val ask = MixAsk(MixStyle.OWN, 12, 130.1, 16.4, WILD)
        val text = json.encodeToString(MixAsk.serializer(), ask)
        assertTrue(text, text.contains("\"curves\":{\"a\":[[1.0,0.3"))
        assertEquals(ask, json.decodeFromString(MixAsk.serializer(), text))
        assertEquals(MixAsk(MixStyle.RISE, 16), json.decodeFromString(MixAsk.serializer(), "{\"style\":\"rise\",\"beats\":16}"))
        assertEquals("Own · 12 beats · moved", ask.title)
        // A style's own filter, drawn.
        val rise = MixStyle.RISE.curves()
        assertEquals(0.5f, rise.a.filter[2], 1e-5f)
        val how = Handover(MixStyle.OWN, 0.0, 0.0, 1.0, 1.0, curves = rise)
        assertEquals(MixStyle.RISE.shape(0.5).first.above, how.shape(0.5).first.above, 0.1)
        assertEquals(-1f, MixStyle.MELT.curves().a.filter[4], 1e-5f)
    }

    @Test
    fun aSongIsDrawn() {
        val x = song(44_100, 100.0, 120.0, 2.0)
        val ear = SongEar()
        ear.hear(x, x.size, 44_100)
        val dir = File.createTempFile("waves", "").apply { delete(); mkdirs() }
        val store = MixFactsStore(File(dir, "mixing.json")) { "s/1" }
        store.keep("20:1", ear.heard().wave())
        val w = store.wave("20:1")!!
        assertTrue("$w", w.head.size in 449..450 && w.tail.size in 449..450 && abs(w.tailAt - 55) < 0.01)
        assertTrue("$w", w.head.take(19).all { it == 0 } && (w.head + w.tail).max() == 255)
        assertNull(store.wave("21"))
        dir.deleteRecursively()
    }

    private companion object {
        /** Everything moves about. */
        val WILD = MixCurves(
            SongCurves(listOf(1f, 0.3f, 1f, 0.8f, 0f), listOf(1f, 0f, 1f, 0f, 0f), listOf(1f, 0f, 0f, 1f, 1f), listOf(0f, 1f, -1f, 0f, 0.5f)),
            SongCurves(listOf(0f, 1f, 0.2f, 1f, 1f), listOf(0f, 0f, 1f, 0f, 1f), listOf(0f, 1f, 1f, 0f, 1f), listOf(-1f, 0f, 1f, 0.5f, 0f)),
        )
        val A_MINOR = listOf(220.0, 261.63, 329.63, 440.0, 523.25)
    }
}
