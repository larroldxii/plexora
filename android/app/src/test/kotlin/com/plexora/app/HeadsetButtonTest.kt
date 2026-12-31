package com.plexora.app

import android.app.NotificationManager
import android.content.Intent
import android.media.AudioManager
import android.os.Looper
import android.view.KeyEvent
import androidx.test.core.app.ApplicationProvider
import com.plexora.app.player.PlaybackService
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
import java.io.File
import java.util.concurrent.TimeUnit

/** A headset's play button with the app closed: only the queue's file is there, and Android starts the rest. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestApp::class, sdk = [36])
class HeadsetButtonTest {
    private val plex = SamplePlex()
    private val app = ApplicationProvider.getApplicationContext<TestApp>()
    private var service: ServiceController<PlaybackService>? = null
    private val player get() = app.parts.player

    @Before
    fun start() = app.signIn(plex)

    @After
    fun stop() {
        service?.destroy()
        plex.close()
    }

    /** What the app left when it was closed. */
    private fun left(index: Int, positionMs: Long) {
        fun item(id: Int) = """{"id":$id,"track":{"key":"${1000 + id}","title":"Song $id","artist":"Someone","part":"/library/parts/$id/1/file.flac","codec":"flac","durationMs":200000}}"""
        File(app.filesDir, "queue.json").writeText("""{"queue":{"items":[${item(1)},${item(2)},${item(3)}],"index":$index,"nextId":4},"positionMs":$positionMs}""")
    }

    /** Pressed, as Android tells it: to the receiver the manifest names. What that starts is given back. */
    private fun press(key: Int): Intent? {
        val button = Intent(Intent.ACTION_MEDIA_BUTTON).putExtra(Intent.EXTRA_KEY_EVENT, KeyEvent(KeyEvent.ACTION_DOWN, key))
        val receiver = app.packageManager.queryBroadcastReceivers(Intent(button).setPackage(app.packageName), 0).single().activityInfo
        assertTrue(receiver.exported)
        assertEquals(HeadsetButton::class.java.name, receiver.name)
        HeadsetButton().onReceive(app, button)
        return shadowOf(app).nextStartedService
    }

    private fun run(intent: Intent) {
        assertEquals(PlaybackService::class.java.name, intent.component!!.className)
        service = Robolectric.buildService(PlaybackService::class.java, intent).create().startCommand(0, 1)
    }

    private fun until(what: String, done: () -> Boolean) {
        val end = System.currentTimeMillis() + 20_000
        while (!done()) {
            check(System.currentTimeMillis() < end) { "Waited too long: $what" }
            shadowOf(Looper.getMainLooper()).idleFor(20, TimeUnit.MILLISECONDS)
            Thread.sleep(5)
        }
    }

    private fun goesOn(key: Int) {
        left(1, 42_000)
        run(press(key)!!)
        until("it plays") { player.exo.isPlaying }
        assertEquals("Song 2", player.state.value.track!!.title)
        assertTrue("${player.positionMs}", player.positionMs in 42_000..60_000)
        until("its notification") { shadowOf(service!!.get()).lastForegroundNotification != null }
        // Still playing once it would have been given up.
        shadowOf(Looper.getMainLooper()).idleFor(4, TimeUnit.SECONDS)
        assertTrue(player.state.value.playing)
        assertFalse(shadowOf(service!!.get()).isStoppedBySelf)
    }

    @Test
    fun playGoesOnWhereItWas() = goesOn(KeyEvent.KEYCODE_MEDIA_PLAY)

    @Test
    fun soDoesAButtonThatPlaysAndPauses() = goesOn(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)

    @Test
    fun soDoesTheOneOnACable() = goesOn(KeyEvent.KEYCODE_HEADSETHOOK)

    @Test
    fun startsOverAfterTheLastSong() {
        left(2, 200_000)
        run(press(KeyEvent.KEYCODE_MEDIA_PLAY)!!)
        until("it plays") { player.exo.isPlaying }
        assertEquals("Song 1", player.state.value.track!!.title)
    }

    @Test
    fun nothingToGoOnWith() {
        assertNull(press(KeyEvent.KEYCODE_MEDIA_PLAY))
    }

    @Test
    fun otherButtonsDontStartIt() {
        left(1, 42_000)
        assertNull(press(KeyEvent.KEYCODE_MEDIA_NEXT))
        assertNull(press(KeyEvent.KEYCODE_MEDIA_PAUSE))
    }

    /**
     * Android refuses the sound. Told before the usual notification is up, the service closes again;
     * told after, it stays, paused. Android has to have seen a notification either way, or it ends the app.
     */
    private fun refused(early: Boolean) {
        left(1, 42_000)
        shadowOf(app.getSystemService(AudioManager::class.java)).setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
        run(press(KeyEvent.KEYCODE_MEDIA_PLAY)!!)
        if (early) {
            shadowOf(Looper.getMainLooper()).runOneTask()
            Thread.sleep(300)
        }
        shadowOf(Looper.getMainLooper()).idleFor(4, TimeUnit.SECONDS)
        assertFalse(player.state.value.playing)
        val s = shadowOf(service!!.get())
        val stays = service!!.get().isPlaybackOngoing && s.lastForegroundNotification != null
        assertTrue(stays || s.isForegroundStopped && s.isStoppedBySelf)
    }

    @Test
    fun copesWhenAndroidKeepsItSilent() = refused(early = false)

    @Test
    fun copesWhenAndroidSaysSoAtOnce() = refused(early = true)

    @Test
    fun closesAgainWhenNothingPlays() {
        left(1, 42_000)
        // (a button that doesn't have it play, as when it's paused again before it began)
        run(press(KeyEvent.KEYCODE_MEDIA_PLAY)!!.putExtra(Intent.EXTRA_KEY_EVENT, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PAUSE)))
        shadowOf(Looper.getMainLooper()).idleFor(4, TimeUnit.SECONDS)
        val s = shadowOf(service!!.get())
        // (Robolectric forgets the notification once it's taken away, but not that it had a channel)
        assertTrue(app.getSystemService(NotificationManager::class.java).notificationChannels.isNotEmpty())
        assertTrue(s.isForegroundStopped)
        assertTrue(s.isStoppedBySelf)
    }
}
