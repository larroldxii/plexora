package com.plexora.app

import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.plexora.app.player.MusicPlayer
import com.plexora.core.SoundSettings
import com.plexora.core.Track
import com.plexora.core.Transition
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
import java.time.Duration

/** Plays real sound files, 20 seconds each, with the clock run by the test. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestApp::class, sdk = [36])
class FadeTest {
    private val plex = SamplePlex()
    private lateinit var player: MusicPlayer
    private fun songs(album: String = "") =
        List(3) { Track(key = "${2000 + it}", title = "Song $it", artist = "x", albumKey = album, codec = "pcm", part = "/library/parts/$it/a.wav", durationMs = 20_000) }

    @Before
    fun start() {
        val app = ApplicationProvider.getApplicationContext<TestApp>()
        app.signIn(plex)
        player = app.parts.player
        player.sound = SoundSettings(Transition.CROSSFADE, fadeSeconds = 4)
    }

    @After
    fun stop() = plex.close()

    /** Lets it play until [done], in steps of a fiftieth of a second. */
    private fun play(seconds: Int, done: () -> Boolean): Boolean {
        repeat(seconds * 50) {
            if (done()) return true
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20))
            Thread.sleep(2)
        }
        return done()
    }

    private val song get() = player.state.value.track?.title

    @Test
    fun theNextSongStartsWhileThisOneEnds() {
        player.play(songs())
        assertTrue("it plays", play(10) { player.positionMs > 500 })
        assertTrue("the next one starts", play(30) { song == "Song 1" })
        assertTrue("overlapping", player.fading)
        val volumes = ArrayList<Float>()
        play(10) { volumes += player.exo.volume; !player.fading }
        assertTrue("$volumes", volumes.first() < 0.3f && volumes.last() == 1f)
        assertTrue("it went on: ${player.positionMs}", player.positionMs > 2000)
        assertEquals("Song 1", song)
    }

    @Test
    fun songsOfAnAlbumJustFollow() {
        player.play(songs("7"))
        assertTrue(play(40) { assertFalse(player.fading); song == "Song 1" })
        play(5) { assertFalse(player.fading); false }
    }
}
