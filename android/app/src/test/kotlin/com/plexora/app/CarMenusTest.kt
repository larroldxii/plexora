package com.plexora.app

import android.content.ComponentName
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Looper
import android.os.ParcelFileDescriptor
import androidx.media3.common.MediaItem
import androidx.media3.session.MediaBrowser
import androidx.media3.session.MediaConstants
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.SessionToken
import androidx.test.core.app.ApplicationProvider
import coil3.SingletonImageLoader
import coil3.annotation.DelicateCoilApi
import com.google.common.util.concurrent.ListenableFuture
import com.plexora.app.player.PlaybackService
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import java.io.FileNotFoundException
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** The app as a car sees it: through its media service, as Android Auto does. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestApp::class, sdk = [36])
class CarMenusTest {
    private val plex = SamplePlex()
    private val app = ApplicationProvider.getApplicationContext<TestApp>()
    private lateinit var service: ServiceController<PlaybackService>
    private lateinit var car: MediaBrowser

    @OptIn(DelicateCoilApi::class)
    @Before
    fun start() {
        // (the one of the test before this has that test's app)
        SingletonImageLoader.reset()
        app.signIn(plex)
        service = Robolectric.buildService(PlaybackService::class.java).create()
        val name = ComponentName(app, PlaybackService::class.java)
        shadowOf(app).setComponentNameAndServiceForBindService(name, service.get().onBind(Intent(MediaLibraryService.SERVICE_INTERFACE).setComponent(name)))
        car = MediaBrowser.Builder(app, SessionToken(app, name)).buildAsync().wait()
    }

    @After
    fun stop() {
        car.release()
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

    private fun <T> ListenableFuture<T>.wait(): T {
        until("an answer") { isDone }
        return get()
    }

    private fun open(id: String): List<MediaItem> = car.getChildren(id, 0, Int.MAX_VALUE, null).wait().value!!.toList()
    private val List<MediaItem>.titles get() = map { "${it.mediaMetadata.title}" }
    private val queue get() = app.parts.player.state.value.queue

    /** What was picked is on, in the queue and in the player alike. */
    private fun plays(title: String, songs: Int) {
        until("$title plays") { queue.current?.track?.title == title && app.parts.player.exo.playWhenReady }
        assertEquals(songs, queue.items.size)
        same()
    }

    private fun same() {
        val exo = app.parts.player.exo
        assertEquals(queue.items.map { "${it.id}" }, (0 until exo.mediaItemCount).map { exo.getMediaItemAt(it).mediaId })
        assertEquals(queue.index, exo.currentMediaItemIndex)
    }

    @Test
    fun picksASongInAPlaylist() {
        val root = car.getLibraryRoot(null).wait()
        assertEquals(MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_GRID_ITEM, root.params!!.extras.getInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_BROWSABLE))
        val tabs = open(root.value!!.mediaId)
        assertEquals(listOf("Home", "Playlists", "Albums", "Artists"), tabs.titles)
        assertTrue(tabs.all { it.mediaMetadata.isBrowsable == true && it.mediaMetadata.isPlayable == false })
        // (the icon is there under the name it's given)
        tabs.forEach { t -> t.mediaMetadata.artworkUri!!.pathSegments.let { (type, name) -> assertNotEquals(0, app.resources.getIdentifier(name, type, app.packageName)) } }

        val playlists = open(tabs[1].mediaId)
        assertEquals("Late drive", playlists.titles.first())
        val songs = open(playlists[0].mediaId)
        assertEquals(15, songs.size)
        car.setMediaItem(songs[4])
        car.prepare()
        car.play()
        plays(songs.titles[4], 14)
        assertEquals(3, queue.index)
        // On to the next, from the car's own button.
        car.seekToNextMediaItem()
        until("the next song") { queue.index == 4 }
        same()
    }

    @Test
    fun shufflesAnAlbumAndThenTakesSomethingElse() {
        val album = open("albums")[0]
        val lines = open(album.mediaId)
        car.setMediaItem(lines[0])
        car.play()
        until("it plays") { queue.items.size == 10 && app.parts.player.exo.playWhenReady }
        assertTrue(queue.shuffled)
        same()
        // Two in a row: the last one is what plays.
        car.setMediaItem(MediaItem.Builder().setMediaId("artist/500").build())
        car.setMediaItem(lines[3])
        plays(lines.titles[3], 10)
        Thread.sleep(300)
        shadowOf(Looper.getMainLooper()).idle()
        plays(lines.titles[3], 10)
    }

    private fun say(words: String) {
        car.setMediaItem(MediaItem.Builder().setRequestMetadata(MediaItem.RequestMetadata.Builder().setSearchQuery(words).build()).build())
        car.play()
    }

    @Test
    fun playsWhatIsAskedForOutLoud() {
        say("sunday morning playlist")
        until("the playlist plays") { queue.items.size == 14 }
        same()
        app.parts.player.next()
        // "Play music" goes on with it.
        say("")
        until("it plays") { app.parts.player.exo.playWhenReady }
        assertEquals(1, queue.index)
        same()
        // Nothing is called this: what plays stays.
        say("qqq zzz")
        Thread.sleep(500)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(14, queue.items.size)
        same()
    }

    @Test
    fun findsWhatIsTyped() {
        assertEquals(0, car.search("blue", null).wait().resultCode)
        val found = car.getSearchResult("blue", 0, 100, null).wait().value!!
        assertTrue(found.titles.all { "Blue" in it })
        car.setMediaItem(found[0])
        car.play()
        plays("Blue Hour", 10)
    }

    @Test
    fun saysToSignInFirst() {
        app.parts.settings.update { it.copy(token = "", serverUrl = "", serverToken = "", sectionKey = "") }
        val r = car.getChildren("plexora", 0, 100, null).wait()
        assertNull(r.value)
        assertTrue("on your phone" in r.sessionError!!.message)
    }

    @Test
    fun givesTheCarCoversButNotToAnyone() {
        val art = open("albums")[0].mediaMetadata.artworkUri!!
        assertEquals("content", art.scheme)
        val provider = Robolectric.buildContentProvider(CoverProvider::class.java).create("${app.packageName}.covers").get()
        val away = Executors.newSingleThreadExecutor()
        fun ask(who: String, uri: Uri): ParcelFileDescriptor {
            shadowOf(provider).setCallingPackage(who)
            val f = away.submit(Callable { provider.openFile(uri, "r") })
            until("a cover") { f.isDone }
            return try { f.get() } catch (e: ExecutionException) { throw e.cause!! }
        }
        repeat(2) { ask("com.google.android.projection.gearhead", art).use { assertEquals(400, BitmapFactory.decodeFileDescriptor(it.fileDescriptor).width) } }
        assertThrows(FileNotFoundException::class.java) { ask("com.example.nosy", art) }
        assertThrows(FileNotFoundException::class.java) { ask(app.packageName, Uri.parse("content://${app.packageName}.covers/https%3A%2F%2Fexample.com%2Fx")) }
        away.shutdown()
    }
}
