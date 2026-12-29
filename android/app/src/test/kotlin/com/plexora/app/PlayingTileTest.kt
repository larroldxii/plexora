package com.plexora.app

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Intent
import android.os.Looper
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.view.KeyEvent
import androidx.media3.session.MediaLibraryService
import androidx.test.core.app.ApplicationProvider
import com.plexora.app.player.PlaybackService
import com.plexora.core.Track
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import java.lang.reflect.Proxy
import java.util.concurrent.TimeUnit

/** The Quick Settings tile, tapped as Android does. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestApp::class, sdk = [36])
class PlayingTileTest {
    private val plex = SamplePlex()
    private val app = ApplicationProvider.getApplicationContext<TestApp>()
    private lateinit var service: ServiceController<PlaybackService>
    private lateinit var tile: PlayingTile
    private var opened: Intent? = null
    private val player get() = app.parts.player
    private val songs = List(3) { Track(key = "${1000 + it}", title = "Song $it", artist = "x", codec = "flac", part = "/p") }

    @Before
    fun start() {
        app.signIn(plex)
        service = Robolectric.buildService(PlaybackService::class.java).create()
        val name = ComponentName(app, PlaybackService::class.java)
        shadowOf(app).setComponentNameAndServiceForBindService(name, service.get().onBind(Intent(MediaLibraryService.SERVICE_INTERFACE).setComponent(name)))
        tile = Robolectric.buildService(PlayingTile::class.java).create().get()
        // Android's side, which opens the app for a tile. (Robolectric has none.)
        val kind = Class.forName("android.service.quicksettings.IQSService")
        val android = Proxy.newProxyInstance(kind.classLoader, arrayOf(kind)) { _, method, args ->
            if (method.name == "startActivity") opened = shadowOf(args.last() as PendingIntent).savedIntent
            if (method.returnType == Boolean::class.javaPrimitiveType) false else null
        }
        TileService::class.java.getDeclaredField("mService").apply { isAccessible = true }.set(tile, android)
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

    /** What a tap started, given to the playback service. */
    private fun started(): Intent = shadowOf(app).nextStartedService.also { service.get().onStartCommand(it, 0, 1) }

    private fun shows(state: Int, about: String) {
        tile.onStartListening()
        assertEquals(state, tile.qsTile.state)
        assertEquals(about, "${tile.qsTile.subtitle}")
    }

    @Test
    fun goesOnWithTheSongAndPausesIt() {
        player.play(songs, 1, paused = true)
        shows(Tile.STATE_INACTIVE, "Song 1")
        tile.onClick()
        val sent = started()
        assertEquals(Intent.ACTION_MEDIA_BUTTON, sent.action)
        assertEquals(KeyEvent.KEYCODE_MEDIA_PLAY, sent.getParcelableExtra(Intent.EXTRA_KEY_EVENT, KeyEvent::class.java)!!.keyCode)
        until("it plays") { player.state.value.playing }
        assertEquals("Song 1", player.state.value.track!!.title)
        shows(Tile.STATE_ACTIVE, "Song 1")
        tile.onClick()
        until("it pauses") { !player.state.value.playing }
        shows(Tile.STATE_INACTIVE, "Song 1")
    }

    @Test
    fun shufflesTheLibraryWhenThereIsNothing() {
        shows(Tile.STATE_INACTIVE, "Shuffle my library")
        tile.onClick()
        started()
        // A notification straight away, and a second tap changes nothing.
        assertNotNull(shadowOf(service.get()).lastForegroundNotification)
        shows(Tile.STATE_INACTIVE, "Shuffling…")
        tile.onClick()
        assertNull(shadowOf(app).nextStartedService)
        until("it plays") { player.state.value.playing }
        assertEquals(120, player.state.value.queue.items.size)
        assertTrue(player.state.value.queue.shuffled)
        shows(Tile.STATE_ACTIVE, player.state.value.track!!.title)
        // The playback notification takes the place of the one for the wait.
        val notes = shadowOf(app.getSystemService(NotificationManager::class.java))
        until("the usual notification") { notes.allNotifications.singleOrNull()?.extras?.getCharSequence("android.title")?.toString() == player.state.value.track!!.title }
    }

    @Test
    fun saysWhenPlexIsAway() {
        plex.close()
        tile.onClick()
        started()
        until("it gives up") { !PlayingTile.starting }
        assertNull(player.state.value.track)
        assertTrue(shadowOf(service.get()).isStoppedBySelf)
        assertTrue(shadowOf(service.get()).isForegroundStopped)
        shows(Tile.STATE_INACTIVE, "Shuffle my library")
    }

    @Test
    fun opensTheAppWhenItIsNotConnected() {
        app.parts.settings.update { it.copy(token = "", serverUrl = "", serverToken = "", sectionKey = "") }
        shows(Tile.STATE_INACTIVE, "Connect to Plex first")
        tile.onClick()
        assertNull(shadowOf(app).nextStartedService)
        assertEquals(MainActivity::class.java.name, opened!!.component!!.className)
    }

    @Test
    fun opensTheAppWhenAndroidKeepsItSilent() {
        player.play(songs, 1, paused = true)
        tile.onClick()
        // (the service isn't given it, so nothing starts)
        assertNotNull(shadowOf(app).nextStartedService)
        shadowOf(Looper.getMainLooper()).idleFor(4, TimeUnit.SECONDS)
        assertFalse(player.state.value.playing)
        tile.onClick()
        assertNull(shadowOf(app).nextStartedService)
        assertEquals(MainActivity.PLAY, opened!!.getStringExtra(MainActivity.PAGE))
        // Then the tile plays by itself again.
        tile.onClick()
        assertNotNull(shadowOf(app).nextStartedService)
    }
}
