package com.plexora.app

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Intent
import android.os.Looper
import android.view.View
import androidx.media3.session.MediaLibraryService
import androidx.test.core.app.ApplicationProvider
import com.plexora.app.player.PlaybackService
import com.plexora.core.CastTarget
import com.plexora.core.Track
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

/** The Now playing widget, its buttons pressed as on the home screen. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestApp::class, sdk = [36])
class PlayingWidgetTest {
    private val plex = SamplePlex()
    private val app = ApplicationProvider.getApplicationContext<TestApp>()
    private lateinit var service: ServiceController<PlaybackService>
    private var widget = 0
    private val player get() = app.parts.player
    private val songs = List(3) { Track(key = "${1000 + it}", title = "Song $it", artist = "x", codec = "flac", part = "/p") }

    @Before
    fun start() {
        app.signIn(plex)
        service = Robolectric.buildService(PlaybackService::class.java).create()
        val name = ComponentName(app, PlaybackService::class.java)
        shadowOf(app).setComponentNameAndServiceForBindService(name, service.get().onBind(Intent(MediaLibraryService.SERVICE_INTERFACE).setComponent(name)))
        widget = shadowOf(AppWidgetManager.getInstance(app)).createWidget(PlayingWidget.KIND, R.layout.widget_now_playing)
    }

    @After
    fun stop() {
        service.destroy()
        plex.close()
    }

    private fun until(what: String, done: () -> Boolean) {
        val end = System.currentTimeMillis() + 20_000
        while (!done()) {
            check(System.currentTimeMillis() < end) { "Waited too long: $what" }
            shadowOf(Looper.getMainLooper()).idleFor(20, TimeUnit.MILLISECONDS)
            Thread.sleep(5)
        }
    }

    private fun button(id: Int): View = shadowOf(AppWidgetManager.getInstance(app)).getViewFor(widget).findViewById(id)
    private fun shows() = "${button(R.id.w_play).contentDescription}"

    /** Plays by the button, which starts the playback service. */
    private fun pressPlay() {
        button(R.id.w_play).performClick()
        service.get().onStartCommand(shadowOf(app).nextStartedService, 0, 1)
    }

    @Test
    fun pausesAndPlaysHere() {
        player.play(songs, 0)
        until("it shows that it plays") { player.state.value.playing && shows() == "Pause" }
        button(R.id.w_play).performClick()
        until("it pauses") { !player.state.value.playing && shows() == "Play" }
        pressPlay()
        until("it plays again") { player.state.value.playing && shows() == "Pause" }
    }

    @Test
    fun pausesAndPlaysWhatIsCastTo() {
        player.play(songs, 0)
        player.castTo(CastTarget("desk", "Desk", "Plexora", listOf(plex.url)))
        until("it plays there") { player.state.value.cast?.id == "desk" && plex.desk.state == "playing" && shows() == "Pause" }
        button(R.id.w_play).performClick()
        until("it pauses there") { plex.desk.state == "paused" && !player.state.value.playing && shows() == "Play" }
        pressPlay()
        until("it plays there again") { plex.desk.state == "playing" && player.state.value.playing && shows() == "Pause" }
        button(R.id.w_next).performClick()
        until("the next song plays there") { plex.desk.on == 1 && player.state.value.track?.key == "1001" }
        assertEquals("desk", player.state.value.cast?.id)
    }
}
