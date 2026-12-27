package com.plexora.app

import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.Looper
import androidx.media3.common.Player
import androidx.test.core.app.ApplicationProvider
import com.plexora.app.player.MusicPlayer
import com.plexora.core.Track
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
import org.robolectric.shadows.MediaCodecInfoBuilder
import org.robolectric.shadows.ShadowMediaCodec
import org.robolectric.shadows.ShadowMediaCodecList
import java.io.File
import java.time.Duration

/** The server goes away in the middle of a song, for longer than what's loaded lasts. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestApp::class, sdk = [36])
class DropoutTest {
    private val plex = SamplePlex()
    private lateinit var player: MusicPlayer
    private val said = ArrayList<String>()

    @Before
    fun start() {
        val app = ApplicationProvider.getApplicationContext<TestApp>()
        app.signIn(plex)
        player = app.parts.player
        player.onMessage = { said += it }
    }

    @After
    fun stop() = plex.close()

    private fun play(seconds: Int, done: () -> Boolean): Boolean {
        repeat(seconds * 50) {
            if (done()) return true
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20))
            Thread.sleep(2)
        }
        return done()
    }

    private fun songs(codec: String) = List(2) {
        Track(key = "${2000 + it}", title = "Song $it", artist = "x", albumKey = "7", codec = codec, part = "/library/parts/$it/a.wav", durationMs = 20_000)
    }

    /** Plays into the break, waits there, and has the server come back. */
    private fun breakAndComeBack(codec: String): Long {
        plex.breaks = true
        player.play(songs(codec))
        assertTrue("it stops for want of more", play(30) { player.positionMs > 5000 && player.exo.playbackState == Player.STATE_BUFFERING })
        val at = player.positionMs
        assertTrue("at $at", at in 5000..15_000)
        play(40) { false }
        assertEquals(Player.STATE_BUFFERING, player.exo.playbackState)
        assertTrue(player.state.value.playing)
        assertTrue(player.lost)
        assertEquals(listOf("Can't reach your Plex server. The music carries on when it's back."), said)
        plex.down = false
        return at
    }

    @Test
    fun theMusicCarriesOnByItself() {
        val at = breakAndComeBack("pcm")
        assertTrue("it goes on", play(20) { player.exo.isPlaying })
        assertTrue("from where it was: $at, ${player.positionMs}", player.positionMs in at - 100..at + 1500)
        assertTrue("and on to the next", play(40) { player.state.value.track?.title == "Song 1" && player.exo.isPlaying })
        assertEquals(1, said.size)
        assertFalse(player.lost)
    }

    @Test
    fun soDoesASongPlexConverts() {
        ShadowMediaCodecList.addCodec(
            MediaCodecInfoBuilder.newBuilder().setName("test.mp3").setCapabilities(
                MediaCodecInfoBuilder.CodecCapabilitiesBuilder.newBuilder().setMediaFormat(MediaFormat.createAudioFormat("audio/mpeg", 44_100, 2)).build(),
            ).build(),
        )
        // Silence, as long as a frame of MP3 is (1152 samples).
        ShadowMediaCodec.addDecoder("test.mp3", ShadowMediaCodec.CodecConfig(8192, 4608) { _, out -> out.put(ByteArray(4608)) })
        // 320 kbit/s at 44.1 kHz: frames of 1044 bytes.
        plex.mp3 = { from ->
            val frame = byteArrayOf(-1, 0xfb.toByte(), 0xe0.toByte(), 0) + ByteArray(1040)
            Buffer().apply { repeat((20 - from) * 38) { write(frame) } }
        }
        val at = breakAndComeBack("wma")
        assertTrue("it goes on", play(20) { player.exo.isPlaying })
        play(1) { false }
        assertTrue("from where it was: $at, ${player.positionMs}", player.positionMs in at - 1100..at + 2500)
        assertTrue(plex.asked.toString(), plex.asked.any { "offset=" in it })
    }

    @Test
    fun aPlayTheServerMissedIsSentLater() {
        val app = ApplicationProvider.getApplicationContext<TestApp>()
        File(app.filesDir, "downloads/sample").apply { mkdirs() }.resolve("2000.original.wav").writeBytes(plex.wav(20).readByteArray())
        plex.down = true
        player.play(songs("pcm").take(1))
        assertTrue("it plays", play(30) { player.positionMs > 19_000 })
        assertEquals(listOf("2000"), app.parts.missed.all.map { it.key })
        assertTrue("to its end", play(5) { !player.exo.isPlaying })
        plex.asked.clear()
        plex.down = false
        assertTrue("it's sent", play(100) { app.parts.missed.all.isEmpty() })
        assertEquals(listOf("5000", "20000"), plex.asked.filter { "offline=1" in it }.map { it.substringAfter("time=").substringBefore('&') })
    }
}
