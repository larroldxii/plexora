package com.plexora.app

import android.net.ConnectivityManager
import android.net.NetworkInfo
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.plexora.app.player.MusicPlayer
import com.plexora.core.Blend
import com.plexora.core.Handover
import com.plexora.core.MixAsk
import com.plexora.core.MixStyle
import com.plexora.core.MixedLists
import com.plexora.core.curves
import com.plexora.core.SoundSettings
import com.plexora.core.Track
import com.plexora.core.Transition
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkInfo
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.Duration
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sin

/** Mixes real (made-up) songs, and looks at every sample that reaches the speaker. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestApp::class, sdk = [36])
class MixTest {
    private val plex = SamplePlex()
    private lateinit var player: MusicPlayer
    private lateinit var app: TestApp

    /** Drums at a tempo over a chord, 60 seconds each. */
    private val sounds = listOf(Triple(124.0, 0.73, 220.0), Triple(121.0, 0.31, 330.0), Triple(97.0, 0.5, 262.0)).map { (bpm, first, hz) ->
        ShortArray(60 * RATE) { i ->
            val t = i.toDouble() / RATE
            if (t < first) return@ShortArray 0
            val b = (t - first) * bpm / 60
            val beat = floor(b).toLong()
            val into = (b - beat) * 60 / bpm
            val x = 0.08 * sin(2 * PI * hz * t) + 0.08 * sin(3 * PI * hz * t) + (if (beat % 4 == 0L) 0.6 else 0.25) * exp(-into * 12) * sin(2 * PI * (50 + 60 * exp(-into * 40)) * into) + 0.2 * exp(-into * 80) * sin(i * i * 0.37)
            (x * 32767).toInt().toShort()
        }
    }
    private val songs = List(3) { Track(key = "${2000 + it}", title = "Song $it", artist = "x", codec = "pcm", part = "/library/parts/$it/a.wav", durationMs = 60_000) }

    @Before
    fun start() {
        plex.drums = { n ->
            val x = sounds[n]
            val b = Buffer().writeUtf8("RIFF").writeIntLe(36 + x.size * 2).writeUtf8("WAVEfmt ").writeIntLe(16).writeShortLe(1).writeShortLe(1)
                .writeIntLe(RATE).writeIntLe(RATE * 2).writeShortLe(2).writeShortLe(16).writeUtf8("data").writeIntLe(x.size * 2)
            for (v in x) b.writeShortLe(v.toInt())
            b
        }
        app = ApplicationProvider.getApplicationContext()
        app.signIn(plex)
        val wifi = ShadowNetworkInfo.newInstance(NetworkInfo.DetailedState.CONNECTED, ConnectivityManager.TYPE_WIFI, 0, true, NetworkInfo.State.CONNECTED)
        shadowOf(app.getSystemService(ConnectivityManager::class.java)).setActiveNetworkInfo(wifi)
        player = app.parts.player
        player.sound = SoundSettings(Transition.CROSSFADE, fadeSeconds = 4)
        player.mixing(MixedLists().switched("900", true))
    }

    @After
    fun stop() = plex.close()

    private fun play(seconds: Int, done: () -> Boolean): Boolean {
        repeat(seconds * 50) {
            if (done()) return true
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20))
            // (sound is worked on in real time: at this pace it has at least a fifth of what it has on a phone)
            Thread.sleep(if (player.state.value.playing) 4 else 2)
        }
        return done()
    }

    private val song get() = player.state.value.track?.title

    private var ask = MixAsk()

    private fun handover() = Handover.between(player.mixFacts.value["2000"]!!, player.mixFacts.value["2001"]!!, ask)!!

    /** Plays on until the second song has come in, where it should. */
    private fun mixes() {
        var last = 0L
        assertTrue("the next song starts", play(60) {
            assertFalse(player.fading)
            (song == "Song 1").also { if (!it) last = player.positionMs }
        })
        assertEquals("out of the first", handover().outAt * 1000, last.toDouble(), 700.0)
        assertEquals("where its music does", handover().inAt * 1000, player.positionMs.toDouble(), 700.0)
    }

    private fun heardFirst() {
        player.listenTo(songs)
        assertTrue("${player.mixFacts.value}", play(120) { player.mixFacts.value.size == 3 })
    }

    @Test
    fun songsMixOnTheBeatWithoutAGap() {
        heardFirst()
        val (a, b) = songs.map { player.mixFacts.value[it.key]!! }
        assertEquals(124, a.bpm)
        assertEquals(121, b.bpm)
        val how = Handover.between(a, b, MixAsk())!!
        assertEquals(MixStyle.BLEND, how.style)

        player.play(songs, from = "900", positionMs = START * 1000L, paused = true)
        val speaker = app.speakers[0]
        speaker.kept = ByteArrayOutputStream()
        player.toggle()
        mixes()
        assertTrue("it goes on", play(40) { player.positionMs > (how.inAt + how.secs) * 1000 + 2000 })
        assertEquals("Song 1", song)

        val all = ByteBuffer.wrap(speaker.kept!!.toByteArray()).order(ByteOrder.nativeOrder()).asShortBuffer()
        val got = ShortArray(all.remaining()).also(all::get)
        val from = START * RATE
        val cut = (how.outAt * RATE).roundToInt()
        val into = (how.inAt * RATE).roundToInt()
        for (i in 0 until cut - from - 1) assertEquals("before the mix, at $i", sounds[0][from + i], got[i])
        // (which sample a time falls on can be rounded either way)
        val off = (-1..1).flatMap { x -> (-1..1).map { y -> x to y } }.minOf { (x, y) ->
            val blend = Blend(how, RATE, 1)
            FloatArray(sounds[0].size - cut - x) { sounds[0][cut + x + it] / 32768f }.let { blend.feed(it, it.size) }
            blend.end()
            val n = got.size - (cut + x - from)
            val want = FloatArray(n) { sounds[1][into + y + it] / 32768f }
            blend.run(want, n)
            assertTrue(blend.over)
            (0 until n).maxOf { abs(got[cut + x - from + it] - want[it] * 32768) }
        }
        assertTrue("$off", off < 2)
    }

    @Test
    fun aMixPutByHandStartsThere() {
        heardFirst()
        // (as far from their ends as it goes)
        ask = MixAsk(MixStyle.OWN, 8, 30.0, 30.0, MixStyle.RISE.curves())
        player.mixing(MixedLists().switched("900", true).picked("900", songs[0], songs[1], ask))
        val how = handover()
        assertTrue("$how", how.outAt < 31 && how.inAt > 29 && how.curves != null)
        player.play(songs, from = "900", positionMs = 20_000)
        mixes()
        assertTrue("it goes on", play(20) { player.positionMs > (how.inAt + how.secs) * 1000 + 2000 })
        assertEquals("Song 1", song)
    }

    /** From the Transition window, with hardly any time for the next song to come. */
    @Test
    fun aMixIsHeardFromRightBefore() {
        heardFirst()
        for (to in listOf(MixAsk(), MixAsk(MixStyle.OWN, 8, 30.0, 30.0, MixStyle.RISE.curves()))) {
            ask = to
            player.mixing(MixedLists().switched("900", true).picked("900", songs[0], songs[1], ask))
            val how = handover()
            player.hearMix(songs, 0, ((how.outAt - 2.5) * 1000).toLong(), ((how.inAt + 3) * 1000).toLong(), "900")
            assertTrue(player.readying.value && !player.exo.playWhenReady)
            assertTrue("it starts", play(10) { !player.readying.value && player.state.value.playing })
            mixes()
            assertTrue("it goes on", play(20) { player.positionMs > (how.inAt + how.secs) * 1000 + 1000 })
        }
        // Called off before it plays.
        player.hearMix(songs, 0, 1000, 5000, "900")
        player.hush()
        play(2) { false }
        assertFalse(player.state.value.playing || player.readying.value)
    }

    @Test
    fun aPairCanBeLeftUnmixed() {
        heardFirst()
        player.mixing(MixedLists().switched("900", true).picked("900", songs[0], songs[1], MixAsk(MixStyle.OFF)))
        player.play(songs, from = "900", positionMs = 50_000)
        assertTrue(play(30) { assertFalse(player.fading); song == "Song 1" })
        assertTrue("${player.positionMs}", player.positionMs < 300)
        play(3) { assertFalse(player.fading); false }
    }

    @Test
    fun anotherSongComesNextAfterAll() {
        heardFirst()
        val how = handover()
        player.play(songs, from = "900", positionMs = START * 1000L)
        // (the end of the song has been taken in by now)
        assertTrue(play(60) { player.positionMs > how.outAt * 1000 - 1000 })
        player.remove(player.state.value.queue.upNext[0].id)
        play(2) { false }
        assertEquals("Song 0", song)
        assertEquals("it goes on from where it was", how.outAt * 1000 + 1000, player.positionMs.toDouble(), 700.0)
        assertTrue("the song after it comes", play(60) { song == "Song 2" })
        assertTrue(play(5) { player.positionMs > 2000 })
    }

    @Test
    fun seekingBackWhileMixing() {
        heardFirst()
        player.play(songs, from = "900", positionMs = START * 1000L)
        mixes()
        play(3) { false }
        player.back()
        assertTrue(play(10) { song == "Song 0" && player.positionMs in 1000..5000 })
        player.seek(START * 1000L)
        mixes()
        assertTrue("it goes on", play(20) { player.positionMs > 10_000 })
    }

    private companion object {
        const val RATE = 22_050
        const val START = 36
    }
}
