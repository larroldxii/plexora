package com.plexora.app

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Looper
import android.view.View
import android.widget.TextView
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeLeft
import androidx.media3.common.Player
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.collect.ImmutableList
import com.plexora.app.player.PlaybackService
import com.plexora.app.ui.Visual
import com.plexora.app.ui.top
import com.plexora.core.Beats
import com.plexora.core.MixFacts
import com.plexora.core.MixStyle
import com.plexora.core.curves
import com.plexora.core.EqSettings
import com.plexora.core.Music
import com.plexora.core.Pinned
import com.plexora.core.Repeat
import com.plexora.core.Track
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.AudioDeviceInfoBuilder
import org.robolectric.shadows.ShadowDialog
import java.io.File

/** The app with a pretend Plex server, for pictures called [name]. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestApp::class, sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
abstract class ScreenTest(private val name: String, private val left: (File) -> Unit = {}, private val before: (TestApp) -> Unit = {}) {
    protected val plex = SamplePlex()
    protected val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(object : ExternalResource() {
        override fun before() {
            val app = ApplicationProvider.getApplicationContext<TestApp>()
            // (its files are read as its parts are made, which signing in does)
            left(app.filesDir)
            app.signIn(plex)
            before(app)
            // (the player's one-time tip would be in the way of its tabs)
            app.getSharedPreferences("hints", Context.MODE_PRIVATE).edit().putBoolean("visuals", true).commit()
            // (services aren't really started here: the player is used without its own)
            shadowOf(app).declareComponentUnbindable(ComponentName(app, PlaybackService::class.java))
        }

        override fun after() = plex.close()
    }).around(compose)

    /** Waits until one of these is on the screen. */
    protected fun waitFor(vararg texts: String) = try {
        compose.waitUntil(8_000) { texts.any { compose.onAllNodesWithText(it).fetchSemanticsNodes().isNotEmpty() } }
    } catch (e: ComposeTimeoutException) {
        throw AssertionError("${texts.toList()} isn't there, but ${onScreen()} is.\nPlex was asked: ${plex.asked}", e)
    }

    /** Every text and button on the screen. */
    private fun onScreen() = compose.onAllNodes(SemanticsMatcher("words") { true }).fetchSemanticsNodes()
        .flatMap { n -> n.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } + n.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().map { "[$it]" } }.distinct()

    protected fun picture(what: String) {
        val dir = System.getProperty("plexora.screenshots").orEmpty()
        if (dir.isEmpty()) return
        repeat(8) { Thread.sleep(80); compose.waitForIdle() } // (the covers load meanwhile)
        val image = compose.onAllNodes(isRoot()).onFirst().captureToImage().asAndroidBitmap().copy(Bitmap.Config.ARGB_8888, true)
        // (a sheet or a dialog has a window of its own, over a dimmed screen)
        ShadowDialog.getShownDialogs().lastOrNull { it.isShowing }?.let { d ->
            compose.runOnIdle {
                Canvas(image).apply { drawColor(0x66000000) }.let { d.window!!.decorView.draw(it) }
            }
        }
        File(dir).mkdirs()
        File(dir, "$name-$what.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** Home, with the library there. */
    protected fun atHome() {
        compose.waitUntil(8_000) { compose.waitForIdle(); compose.activity.model().albums.value is Load.Ready }
        waitFor("Cover Flow")
    }

    /** Scrolls Home to what isn't on the screen yet, once it's loaded. */
    protected fun onHome(text: String) {
        waitFor("Cover Flow")
        compose.waitUntil(8_000) {
            compose.waitForIdle()
            try {
                // (the page itself comes before the rows in it)
                compose.onAllNodes(hasScrollToNodeAction() and hasAnyDescendant(hasText("Cover Flow") or hasText("Edit Home") or hasText(text))).onFirst().performScrollToNode(hasText(text) or hasAnyDescendant(hasText(text)))
                true
            } catch (e: AssertionError) {
                false // (it isn't there yet: the search ends at the bottom of the page)
            }
        }
    }

    /** Opens a page from the menu, which is behind ☰ on the closed screen. */
    protected fun go(page: String) {
        val entry = hasText(page) and isSelectable()
        if (compose.onAllNodes(entry).fetchSemanticsNodes().isEmpty()) compose.onNodeWithContentDescription("Menu").performClick()
        compose.onAllNodes(entry).onFirst().performScrollTo().performClick()
        compose.waitForIdle()
    }

    private fun onButton(name: String) = compose.onAllNodes(hasContentDescription(name)).onFirst()
    /** (on the open screen a playlist's or an artist's name is in more places than one) */
    private fun tap(text: String) = compose.onAllNodes(hasText(text) and hasClickAction()).onFirst().performClick()
    private fun album(title: String) = (compose.activity.model().albums.value as Load.Ready).value.first { it.title == title }
    private fun openAlbum(title: String) {
        compose.runOnIdle { compose.activity.model().open(Page.AlbumPage(album(title))) }
        waitFor("Play")
    }
    private fun there(what: SemanticsMatcher) = compose.onAllNodes(what).fetchSemanticsNodes().isNotEmpty()

    private fun openPlaylist() {
        atHome()
        compose.runOnIdle { compose.activity.model().openMain(Page.Playlists) }
        waitFor("Late drive")
        tap("Late drive")
    }

    protected fun lookAround() {
        atHome()
        onHome("Mixes for you")
        picture("1-home")
        go("Albums")
        waitFor("Small Hours")
        picture("2-library")
        tap("Small Hours")
        waitFor("Paper Boats")
        picture("3-album")
        tap("Juno Field")
        waitFor("Top songs", "Your top songs")
        picture("4-artist")
        onButton("Back").performClick()
        waitFor("Paper Boats")
        tap("Paper Boats")
        assertEquals("1061", state().track?.key)
        assertEquals(10, state().queue.items.size)
        compose.runOnIdle { compose.activity.model().playerOpen = true }
        waitFor("Lyrics", "LYRICS")
        picture("5-player")
        press("Up next", "UP NEXT")
        waitFor("NOW PLAYING")
        picture("6-queue")
        compose.onAllNodes(hasText("Lyrics") and isSelectable()).onLast().performClick()
        waitFor("All the boats are made of paper")
        picture("7-lyrics")
        compose.runOnIdle { compose.activity.model().openMain(Page.Search) }
        compose.onNode(hasSetTextAction()).performTextInput("blue h")
        waitFor("Blue Hour")
        picture("8-search")
    }

    /** Lyrics that run early or late are moved, for that song, and stay so. */
    protected fun moveLyrics() {
        compose.runOnIdle { compose.activity.model().run { player.play(listOf(Track("1061", "Paper Boats", "Juno Field", "Harbour Lights", durationMs = 200_000))); showLyrics(true); playerOpen = true } }
        waitFor("All the boats are made of paper")
        val model = compose.runOnIdle { compose.activity.model().also { it.timing = "1061" } }
        waitFor("As they came")
        tap("Later")
        tap("Later")
        waitFor("0.5 s later")
        picture("7b-lyrics-timing")
        assertEquals(mapOf("1061" to 500), model.lyricShifts)
        compose.waitUntil(5000) { model.parts.kept.shifts == mapOf("1061" to 500) }
        // The third line says 10 s; tapped now, that's when it's sung.
        val now = compose.runOnIdle { model.player.positionMs }
        tap("All the boats are made of paper")
        compose.waitUntil(5000) { (model.lyricShifts["1061"] ?: 0) in (now - 10_250 - 50).toInt()..(now - 10_250 + 3000).toInt() }
        tap("Reset")
        waitFor("As they came")
        tap("Done")
        compose.waitUntil(5000) { model.timing.isEmpty() && model.lyricShifts.isEmpty() }
    }

    /** The format opens how the song gets to the speakers, and what changes it there can be gone to. */
    protected fun signalPath() {
        atHome()
        val audio = ApplicationProvider.getApplicationContext<Context>().getSystemService(AudioManager::class.java)
        val music = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
        fun on(type: Int) = shadowOf(audio).setAudioDevicesForAttributes(music, ImmutableList.of(AudioDeviceInfoBuilder.newBuilder().setType(type).build()))
        on(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)
        val model = compose.activity.model()
        compose.runOnIdle {
            model.player.sound = model.player.sound.copy(eq = EqSettings(on = true, preamp = -2f))
            model.player.play(listOf(Track("1061", "Paper Boats", "Juno Field", "Harbour Lights", durationMs = 200_000, part = "/library/parts/1061/a.flac", codec = "flac", bitrate = 2900, channels = 2, sampleRate = 96_000, bitDepth = 24, thumb = "/cover/6")))
            model.playerOpen = true
        }
        waitFor("FLAC 96/24")
        // (on the open screen it's also in the bar behind the player)
        compose.onAllNodes(hasText("FLAC 96/24") and hasClickAction()).onLast().performClick()
        waitFor("High Quality")
        waitFor("This device · Adjusted by Plexora")
        waitFor("24-bit int › 16-bit int") // (the pretend server sends 16-bit sound)
        waitFor("Phone speaker")
        picture("41-signal-path")
        // Headphones are connected meanwhile.
        on(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP)
        compose.mainClock.advanceTimeBy(1500)
        waitFor("This device · Re-encoded for Bluetooth")
        picture("42-signal-path-bluetooth")
        compose.onNode(hasText("Equalizer") and hasClickAction()).performClick()
        compose.waitUntil(5000) { compose.waitForIdle(); !model.pathOpen && !model.playerOpen && model.page == Page.Equalizer }
    }

    protected fun state() = ApplicationProvider.getApplicationContext<TestApp>().parts.player.state.value

    protected fun removeAndUndo() {
        openPlaylist()
        waitFor("Play")
        compose.waitUntil(8_000) { compose.onAllNodes(hasContentDescription("More about", substring = true)).fetchSemanticsNodes().isNotEmpty() }
        val before = plex.inPlaylist.toList()
        compose.onAllNodes(hasContentDescription("More about", substring = true)).onFirst().performClick()
        waitFor("Remove from playlist")
        picture("9-song-menu")
        compose.onNodeWithText("Remove from playlist").performClick()
        waitFor("Undo")
        assertEquals(before.drop(1), plex.inPlaylist)
        compose.onNodeWithText("Undo").performClick()
        compose.waitUntil(8_000) { plex.asked.any { "/move" in it } }
        assertEquals(before.toSet(), plex.inPlaylist.toSet())
        assertTrue(plex.asked.last { "/move" in it }.let { "after" !in it })
    }

    /** With Plex away, the playlists are the ones from last time, and say so until it's back. */
    protected fun oldPlaylists() {
        atHome()
        val model = compose.activity.model()
        compose.runOnIdle { model.openMain(Page.Playlists) }
        waitFor("Sunday morning")
        val note = "Plex can't be reached: this is your list from last time."
        assertTrue(compose.onAllNodesWithText(note).fetchSemanticsNodes().isEmpty())
        plex.down = true
        compose.runOnIdle { model.forget() }
        compose.runOnIdle { model.openMain(Page.Home); model.openMain(Page.Playlists) }
        waitFor(note)
        waitFor("Sunday morning")
        picture("14-playlists-away")
        plex.down = false
        compose.runOnIdle { model.reloadPlaylists() }
        compose.waitUntil(8_000) { compose.onAllNodesWithText(note).fetchSemanticsNodes().isEmpty() }
        waitFor("Sunday morning")
    }

    /** After a restart with Plex away, songs are found by name in the list from last time, which says so until it's back. */
    protected fun oldSongs() {
        atHome()
        val model = compose.activity.model()
        fun search() {
            compose.runOnIdle { model.finding = ""; model.openMain(Page.Search) }
            compose.onNode(hasSetTextAction()).performTextInput("undertow")
        }
        val note = "Plex can't be reached: these are your songs from last time."
        search()
        waitFor("Undertow")
        assertTrue(compose.onAllNodesWithText(note).fetchSemanticsNodes().isEmpty())
        // (what's in memory goes, as when the app closes; the file stays)
        plex.down = true
        compose.runOnIdle { model.openMain(Page.Home); model.forget() }
        model.parts.library.javaClass.getDeclaredField("songs").apply { isAccessible = true }.set(model.parts.library, null)
        search()
        waitFor("Undertow")
        waitFor(note)
        picture("15-search-away")
        compose.runOnIdle { model.openMain(Page.Library(LibraryTab.SONGS)) }
        waitFor(note)
        picture("15-songs-away")
        // Opened again with Plex back: Plex's own.
        plex.down = false
        search()
        compose.waitUntil(8_000) { compose.onAllNodesWithText(note).fetchSemanticsNodes().isEmpty() }
        waitFor("Undertow")
    }

    /** Downloads a playlist, then opens and plays it with the server gone. */
    protected fun downloadAndGoOffline() {
        val parts = ApplicationProvider.getApplicationContext<TestApp>().parts
        parts.downloader.wifiOnly = false // (Robolectric's network is a mobile one)
        openPlaylist()
        waitFor("Undertow")
        compose.onNodeWithContentDescription("Download").performClick()
        waitFor("Original quality")
        picture("10-quality")
        compose.onNodeWithText("Original quality").performClick()
        try {
            compose.waitUntil(8_000) { compose.waitForIdle(); parts.downloads.state.let { it.items.size == 1 && !it.items[0].pending } }
        } catch (e: ComposeTimeoutException) {
            throw AssertionError("It isn't downloaded: ${parts.downloads.state}", e)
        }
        assertEquals("", parts.downloads.state.items[0].error)
        assertEquals(plex.inPlaylist.distinct().size, parts.downloads.state.saved.size)
        picture("11-downloaded-playlist")
        plex.down = true
        plex.asked.clear()
        compose.runOnIdle { compose.activity.model().forget() }
        compose.runOnIdle { compose.activity.model().openMain(Page.Downloads) }
        waitFor("Late drive")
        picture("12-downloads")
        tap("Late drive")
        waitFor("Undertow")
        val song = plex.inPlaylist[0].toString()
        tap("Undertow")
        assertEquals(song, state().track?.key)
        compose.waitUntil(8_000) { compose.waitForIdle(); parts.player.usesOwnFile(song) }
        assertTrue(plex.asked.none { "/library/parts/" in it })
        // Its lyrics were saved with it.
        compose.runOnIdle { compose.activity.model().run { showLyrics(true); playerOpen = true } }
        waitFor("All the boats are made of paper")
        compose.waitForIdle()
        picture("13-offline-lyrics")
    }

    /** The songs that are there twice are found, some are marked, and only those are deleted once that's confirmed. */
    protected fun duplicates() {
        atHome()
        plex.inPlaylist[3] = 1121
        plex.doubles = mapOf(1120 to SamplePlex.Double(1006, "", 320), 1121 to SamplePlex.Double(1015, "Small Rooms, Loud Songs", 256), 1122 to SamplePlex.Double(1015, "The Best of Odd Weather", 128))
        fun queue() = compose.activity.model().player.play(listOf(1120 to "Blue Hour", 1121 to "Signal Fires", 1120 to "Blue Hour", 1001 to "Paper Boats").map { (k, t) -> Track(key = "$k", title = t, artist = "Odd Weather", part = "/library/parts/$k/1/file.flac", container = "flac", codec = "flac", thumb = "/cover/1") }, 1, paused = true)
        compose.runOnIdle { compose.activity.model().run { queue(); open(Page.Library(LibraryTab.BROWSE)) } }
        waitFor("Artists")
        compose.onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToNode(hasText("Duplicates"))
        picture("40-library-tile")
        compose.onNodeWithText("Duplicates").performClick()
        waitFor("On the same album (1)")
        val found = compose.activity.model().duplicates
        assertEquals(listOf("Signal Fires" to 3, "Blue Hour" to 2), (found.found as Load.Ready).value.songs.map { it.title to it.copies.size })
        assertTrue(found.marked.isEmpty())
        picture("41-duplicates")
        fun marked() = compose.runOnIdle { found.marked.map { it.id.key } }
        val list = compose.onAllNodes(hasScrollToNodeAction()).onFirst()
        fun tap(what: String, n: Int) {
            list.performScrollToNode(hasText("Blue Hour"))
            compose.onAllNodesWithText(what)[n].performScrollTo().performClick()
        }
        // Any copy can be listened to, and stopped again.
        compose.onNodeWithContentDescription("Play this copy, from Night Bus").performScrollTo().performClick()
        compose.waitUntil(8_000) { compose.onAllNodes(hasContentDescription("Pause this copy, from Night Bus")).fetchSemanticsNodes().isNotEmpty() }
        assertEquals("1015", compose.activity.model().player.state.value.track?.key)
        picture("44-duplicates-playing")
        compose.onNodeWithContentDescription("Pause this copy, from Night Bus").performClick()
        compose.waitUntil(8_000) { !compose.activity.model().player.state.value.playing }
        compose.runOnIdle { queue() }
        // A song can be kept as it is: it's not found again, until it's brought up again.
        fun titles() = compose.runOnIdle { (found.found as Load.Ready).value.let { f -> f.songs.map { it.title } to f.kept.map { it.title } } }
        list.performScrollToNode(hasText("Blue Hour"))
        compose.onNodeWithText("Keep both").performClick()
        waitFor("Kept. \"Blue Hour\" won't come up again.")
        assertEquals(setOf(1006, 1120), plex.labelled.toSet())
        compose.onNodeWithText("Search again").performClick()
        compose.waitUntil(8_000) { compose.waitForIdle(); found.found is Load.Ready }
        assertEquals(listOf("Signal Fires") to listOf("Blue Hour"), titles())
        compose.runOnIdle { found.keepBoth((found.found as Load.Ready).value.songs[0], true) }
        waitFor("No duplicates left to go through")
        compose.onNodeWithText("Show what you kept").performClick()
        waitFor("Kept (2)")
        picture("45-duplicates-kept")
        repeat(2) { n ->
            compose.onAllNodesWithText("Bring up again").onFirst().performScrollTo().performClick()
            compose.waitUntil(8_000) { compose.waitForIdle(); titles().second.size == 1 - n && plex.labelled.size == 2 * (1 - n) + if (n == 0 && 1121 in plex.labelled) 1 else 0 }
        }
        waitFor("On the same album (1)")
        compose.onAllNodesWithText("Kept. \"Signal Fires\"", substring = true).run { if (fetchSemanticsNodes().isNotEmpty()) onFirst().performClick() } // (away: it's over the buttons on a phone)
        compose.waitForIdle()
        // Of two, marking the one kept keeps the other. (The last two on the page are Blue Hour's.)
        val last = { compose.onAllNodesWithText("Delete").fetchSemanticsNodes().size - 1 }
        list.performScrollToNode(hasText("Blue Hour"))
        tap("Delete", last())
        assertEquals(listOf("1120"), marked())
        tap("Delete", last() - 1)
        assertEquals(listOf("1006"), marked())
        // Of three, one has to be kept first.
        compose.runOnIdle {
            val d = (found.found as Load.Ready).value.songs[0]
            for (c in d.copies) found.mark(d, c, true)
        }
        assertEquals(listOf("1015", "1121", "1006"), marked())
        waitFor("One copy has to stay. Set another one to Keep first.")
        compose.onNodeWithText("One copy has to stay. Set another one to Keep first.").performClick() // (away: it's over the buttons on a phone)
        compose.waitForIdle()
        compose.onNodeWithText("Keep all").performClick()
        assertEquals(emptyList<String>(), marked())
        compose.runOnIdle { found.keepTop((found.found as Load.Ready).value.songs) }
        assertEquals(listOf("1121", "1122", "1120"), marked())
        list.performScrollToNode(hasText("Signal Fires"))
        picture("42-duplicates-marked")
        compose.onNodeWithText("Delete…").performClick()
        waitFor("Delete 3 files?")
        picture("43-duplicates-sure")
        assertTrue(plex.deleted.isEmpty())
        compose.onNodeWithText("Delete 3 files").performClick()
        waitFor("No duplicates")
        assertEquals(setOf(1120, 1121, 1122), plex.deleted.toSet())
        // They leave the queue, except the one playing.
        compose.waitUntil(8_000) { compose.waitForIdle(); compose.activity.model().player.state.value.queue.items.map { it.track.key } == listOf("1121", "1001") }
        waitFor("Deleted 3 files (16.8 MB). Your playlists have the copies you kept.")
        // The one kept is where the deleted one was.
        assertEquals(1015, plex.inPlaylist[3])
        assertTrue(plex.inPlaylist.none { it > 1119 })
    }

    /** New albums by the favourite artists: nothing is asked until it's turned on, and one goes on the Wishlist. */
    protected fun newMusic() {
        atHome()
        val model = compose.activity.model()
        compose.runOnIdle {
            model.favour(com.plexora.core.Pinned.artist("Vela Park"))
            model.favour(com.plexora.core.Pinned.artist("Juno Field"))
            model.customize { l -> l.copy(home = l.home.map { it.copy(on = it.id == "newMusic") }, banner = false) }
        }
        waitFor("Turn on")
        picture("90-new-music-off")
        assertTrue(plex.asked.none { "deezer" in it })
        compose.onNodeWithText("Turn on").performClick()
        waitFor("Breakwater")
        waitFor("Long Shadows")
        assertTrue("one that's in the library", compose.onAllNodesWithText("Harbour Lights (Deluxe)").fetchSemanticsNodes().isEmpty())
        compose.onNodeWithContentDescription("Add to your Wishlist: Breakwater").performClick()
        waitFor("\"Breakwater\" is on your Wishlist.")
        picture("91-new-music")
        assertEquals(listOf("Breakwater"), model.wishes.value.list.map { it.title })
        // Off again: the section goes, and what was found.
        compose.runOnIdle { model.showNewMusic(false) }
        compose.waitUntil(5_000) { compose.waitForIdle(); !model.newMusicOn && model.look.home.none { it.on } && !java.io.File(compose.activity.filesDir, "newmusic.json").exists() }
    }

    /** A friend's playlist is opened from its link; what's missing goes on the Wishlist, with something looked up. */
    protected fun linkAndWishlist() {
        atHome()
        compose.runOnIdle { InstrumentationRegistry.getInstrumentation().callActivityOnNewIntent(compose.activity, Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "Look: https://www.deezer.com/en/playlist/77")) }
        waitFor("You have 3 of 5 songs")
        picture("23-link")
        compose.onNodeWithText("Save the missing songs").performClick()
        waitFor("2 songs are on your Wishlist.")
        compose.onNodeWithText("See").performClick()
        waitFor("Tin Moon")
        compose.onNode(hasSetTextAction()).performTextInput("pylon")
        waitFor("Pylon Songs")
        picture("24-find-to-save")
        compose.onNodeWithText("Pylon Songs").performClick()
        compose.onNodeWithContentDescription("Clear").performClick()
        waitFor("Pylon Songs")
        picture("25-wishlist")
        val wishes = ApplicationProvider.getApplicationContext<TestApp>().parts.wishlist
        assertEquals(listOf("Pylon Songs", "Tin Moon", "Cold Tea"), wishes.state.value.list.map { it.title })
        val at = compose.onNodeWithText("Tin Moon").fetchSemanticsNode().boundsInRoot.center.y
        compose.onAllNodes(isRoot()).onFirst().performTouchInput { swipe(Offset(right * 0.8f, at), Offset(right * 0.1f, at)) }
        waitFor("\"Tin Moon\" is off your Wishlist.")
        compose.onNodeWithText("Undo").performClick()
        compose.waitUntil(5_000) { compose.waitForIdle(); wishes.state.value.list.size == 3 }
        // Something on it turns up in the library.
        compose.runOnIdle { compose.activity.model().wish(listOf(Music(false, "Undertow", "Vela Park")), quiet = true) }
        compose.waitUntil(5_000) { compose.waitForIdle(); wishes.state.value.list.size == 4 }
        compose.runOnIdle { compose.activity.model().openMain(Page.Home); compose.activity.model().checkWishes() }
        compose.waitUntil(8_000) { compose.waitForIdle(); wishes.owned.value.values.any { it.there } || wishes.state.value.list.any { it.have } }
    }

    /** A song's page is looked up on the services; the one held stays at the top. */
    protected fun castToAPlayer() {
        val player = ApplicationProvider.getApplicationContext<TestApp>().parts.player
        fun until(what: () -> Boolean) = compose.waitUntil(15_000) { compose.waitForIdle(); what() }
        atHome()
        compose.runOnIdle { compose.activity.model().run { playFrom { parts.library.albumTracks("106") } } }
        until { state().track != null }
        compose.runOnIdle { compose.activity.model().playerOpen = true }
        waitFor("Lyrics", "LYRICS")
        onButton("Play on another player").performClick()
        waitFor("Desk")
        compose.onNodeWithText("Living room TV").assertDoesNotExist() // (it's off)
        compose.onNodeWithText("Desk").performClick()
        until { state().cast?.id == "desk" && plex.desk.state == "playing" }
        waitFor("Plexora · Playing now")
        until { compose.runOnIdle { player.out.deviceVolume } == 40 }
        compose.mainClock.advanceTimeBy(1000)
        picture("33-cast")
        assertEquals((1060..1069).toList(), plex.desk.queue.map { it.second })
        compose.runOnIdle { assertEquals(Player.STATE_IDLE, player.exo.playbackState); assertEquals(Player.STATE_READY, player.out.playbackState) }

        // It goes on to the next song by itself, and does what's asked here.
        plex.desk.next()
        until { state().track?.key == "1061" }
        compose.runOnIdle { player.addLast(player.state.value.queue.items.take(1).map { it.track }) }
        until { "refreshPlayQueue" in plex.desk.told }
        compose.runOnIdle { player.toggle() }
        until { plex.desk.state == "paused" && !state().playing }
        compose.runOnIdle { player.jump(player.state.value.queue.items[4].id) }
        until { plex.desk.on == 4 || plex.desk.queue.first().second == 1064 }
        until { state().playing && !state().loading }
        compose.runOnIdle { player.out.setDeviceVolume(55, 0) }
        until { plex.desk.volume == 55 }
        // Something else puts a song in its queue.
        plex.desk.queue = plex.desk.queue.toMutableList().apply { add(plex.desk.on + 1, 5 to 1003) }
        plex.desk.version++
        until { state().queue.upNext.firstOrNull()?.track?.key == "1003" }
        assertEquals("1064", state().track?.key)

        // Shuffle and repeat, from here and from there: both show it, and play in the same order.
        fun next() = state().queue.upNext.map { it.track.key.toInt() }
        fun theirs() = plex.desk.queue.drop(plex.desk.queue.indexOfFirst { it.second == 1064 } + 1).map { it.second }
        val inOrder = next()
        compose.runOnIdle { player.toggleShuffle() }
        until { plex.desk.shuffled && next() == theirs() }
        assertTrue(state().queue.shuffled && next() != inOrder)
        // (what it says just after isn't listened to)
        fun aWhile() {
            org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(5))
            val heard = plex.asked.count { "timeline/poll" in it }
            until { plex.asked.count { "timeline/poll" in it } > heard + 2 }
        }
        aWhile()
        assertTrue(plex.desk.shuffled && state().queue.shuffled)
        plex.desk.shuffled = false
        until { !state().queue.shuffled && next() == inOrder && theirs() == inOrder }
        compose.runOnIdle { player.repeat(com.plexora.core.Repeat.ONE) }
        until { plex.desk.repeat == "1" }
        aWhile()
        plex.desk.repeat = "0"
        until { state().queue.repeat == com.plexora.core.Repeat.OFF }

        compose.onNodeWithText("This phone").performClick()
        until { state().cast == null && plex.desk.state == "stopped" }
        compose.runOnIdle { assertEquals(state().queue.items.size, player.exo.mediaItemCount); assertTrue(player.exo.playWhenReady) }
        assertEquals("1064", state().track?.key)
    }

    protected fun controlFromOutside() {
        val player = ApplicationProvider.getApplicationContext<TestApp>().parts.player
        val controlled = ApplicationProvider.getApplicationContext<TestApp>().parts.controlled
        fun until(what: () -> Boolean) = compose.waitUntil(15_000) { compose.waitForIdle(); what() }
        atHome()
        compose.runOnIdle { compose.activity.model().open(Page.Settings("remote")) }
        waitFor("Remote control")
        press("Set up…")
        until { controlled.remote.address.isNotEmpty() }
        waitFor("On")
        picture("34-remote")
        fun ask(what: String) = java.net.URL("http://127.0.0.1:${controlled.remote.address.substringAfterLast(':')}/player/$what").readText()

        plex.desk.queue = listOf(11 to 1005, 12 to 1006, 13 to 1007)
        ask("playback/playMedia?key=%2Flibrary%2Fmetadata%2F1006&containerKey=%2FplayQueues%2F7&offset=30000&commandID=1")
        until { state().track?.key == "1006" }
        assertTrue("${player.positionMs}", player.positionMs >= 30_000)
        ask("timeline/poll?wait=0").let { assertTrue(it, "playQueueItemID=\"12\"" in it) }
        plex.desk.queue = listOf(12 to 1006, 14 to 1009, 13 to 1007)
        ask("playback/refreshPlayQueue?playQueueID=7")
        until { state().queue.items.map { it.track.key } == listOf("1006", "1009", "1007") }
        // Shuffled by whoever sent it: shown so, in the order it came in.
        ask("playback/refreshPlayQueue?playQueueID=7&shuffled=1")
        until { state().queue.shuffled }
        assertEquals(listOf("1006", "1009", "1007"), state().queue.items.map { it.track.key })
        until { "shuffle=\"1\"" in ask("timeline/poll?wait=0") }
        ask("playback/setParameters?shuffle=0")
        until { !state().queue.shuffled && "shuffle=\"0\"" in ask("timeline/poll?wait=0") }
        ask("playback/skipTo?playQueueItemID=14")
        until { state().track?.key == "1009" }
        ask("playback/setParameters?repeat=2&volume=0")
        until { state().queue.repeat == com.plexora.core.Repeat.ALL }
        ask("playback/pause")
        until { !state().playing }
        assertTrue("state=\"paused\"" in ask("timeline/poll?wait=0") && "volume=\"0\"" in ask("timeline/poll?wait=0"))
        press("Turn off")
        until { controlled.remote.address.isEmpty() && !controlled.remote.setUp }
    }

    protected fun shareSong() {
        atHome()
        compose.runOnIdle { compose.activity.model().sharing = Sharing(Music(false, "Cold Tea", "The Pylons", "Pylon Songs", 200.0)) }
        waitFor("Straight to the song")
        compose.onNodeWithText("Tidal").performTouchInput { longClick() }
        picture("26-share")
        val shown = compose.onAllNodes(hasText("Tidal") or hasText("Spotify")).fetchSemanticsNodes().sortedBy { it.positionInRoot.y }
        assertTrue("Tidal" in shown.first().config.toString())
        compose.onNodeWithText("Deezer").performClick()
        compose.waitUntil(8_000) { compose.waitForIdle(); sentText() == "https://www.deezer.com/track/8" }
    }

    /** The user's friends hear what plays here, until it's stopped; one gets a song. */
    protected fun hostFriends() {
        atHome()
        compose.runOnIdle { compose.activity.model().run { playFrom { parts.library.albumTracks("106") }; open(Page.Friends) } }
        waitFor("Sam")
        compose.waitUntil(8_000) { compose.waitForIdle(); state().track != null }
        compose.onAllNodesWithText("Start").onFirst().performClick()
        waitFor("They get an invite in Plexora on their phone, and hear what you play as you play it.")
        picture("27-invite")
        compose.onAllNodesWithText("Start").onLast().performClick()
        compose.waitUntil(8_000) { compose.waitForIdle(); plex.theirs.size == 2 && plex.theirs.values.all { "\"key\":\"1060\"" in it && "\"playing\":true" in it } }
        assertTrue("\"next\":\"1061\"" in plex.theirs["friend1/70"]!!)
        waitFor("Listening together")
        plex.theirs["friend1/70"] = plex.theirs["friend1/70"]!!.dropLast(1) + ",\"heard\":${System.currentTimeMillis()}}"
        compose.runOnIdle { ApplicationProvider.getApplicationContext<TestApp>().parts.player.toggle() }
        compose.waitUntil(8_000) { compose.waitForIdle(); plex.theirs.values.all { "\"playing\":false" in it } }
        waitFor("1 friend listening")
        picture("28-friends")
        compose.onAllNodesWithText("Stop").onFirst().performClick()
        compose.waitUntil(8_000) { compose.waitForIdle(); plex.theirs.isEmpty() }
        compose.runOnIdle { compose.activity.model().share(state().track!!) }
        waitFor("Friend on Plex")
        compose.onNodeWithText("Friend on Plex").performClick()
        waitFor("Added to their playlist \"From Robin\", in all their Plex apps.")
        compose.onAllNodesWithText("Noor").onLast().performClick()
        compose.waitUntil(8_000) { compose.waitForIdle(); plex.asked.any { it.startsWith("POST /playlists") && "From%20Robin" in it && it.endsWith("metadata%2F1060") || "metadata/1060" in it && it.startsWith("POST") } }
    }

    /** A friend's music plays here as they play it, until it's paused here or something else is played. */
    protected fun followAFriend() {
        val player by lazy { ApplicationProvider.getApplicationContext<TestApp>().parts.player }
        var n = System.currentTimeMillis()
        fun says(key: Int, next: Int, seconds: Int, playing: Boolean = true) {
            plex.session = """{"plexhub":1,"host":"Ann","n":${++n},"at":${System.currentTimeMillis()},"key":"$key","title":"Paper Boats","artist":"Juno Field","pos":$seconds.0,"playing":$playing,"next":"$next"}"""
        }
        fun until(what: () -> Boolean) = try {
            compose.waitUntil(10_000) { compose.waitForIdle(); compose.runOnIdle(what) }
        } catch (e: ComposeTimeoutException) {
            throw AssertionError("${compose.activity.model().together.following} It plays ${state().queue.items.map { it.track.key }} at ${state().queue.index}, playing: ${state().playing}", e)
        }
        atHome()
        says(1061, 1062, 40)
        compose.runOnIdle { compose.activity.model().run { act { lookForFriends() } } }
        waitFor("Ann is playing music: Paper Boats. Listen along?")
        assertTrue(compose.onAllNodesWithText("With Ann").fetchSemanticsNodes().isEmpty())
        compose.onNodeWithText("Listen").performClick()
        until { state().track?.key == "1061" && state().playing }
        assertTrue(player.positionMs >= 40_000)
        assertEquals(listOf("1061", "1062"), state().queue.items.map { it.track.key })
        waitFor("With Ann")
        picture("29-following")
        says(1075, 1080, 5, playing = false)
        until { state().track?.key == "1075" && !state().playing }
        // The one after it changes.
        says(1075, 1081, 6)
        until { state().playing && state().queue.upNext.map { it.track.key } == listOf("1081") }
        compose.runOnIdle { player.toggle() }
        waitFor("Paused here")
        says(1081, 1082, 9)
        Thread.sleep(2500)
        until { state().track?.key == "1075" && !state().playing }
        says(1081, 1082, 12)
        compose.onNodeWithText("Catch up").performClick()
        until { state().track?.key == "1081" && state().playing }
        compose.runOnIdle { compose.activity.model().run { playFrom { parts.library.albumTracks("103") } } }
        waitFor("You left Ann's music to play your own.")
        until { state().queue.items.first().track.key == "1030" } // (it may have moved on)
        // Someone playing in another app.
        plex.friendPlays = 1044
        plex.session = null
        compose.runOnIdle { compose.activity.model().run { act { lookForFriends() } } }
        onHome("Friends listening now")
        picture("30-listening-now")
        compose.onNodeWithText("Join").performClick()
        until { state().track?.key == "1044" }
        plex.friendPlays = 1050
        until { state().track?.key == "1050" }
        compose.onAllNodesWithText("Leave").onFirst().performClick()
        compose.runOnIdle { assertEquals(null, compose.activity.model().together.following) }
    }

    private fun chooseCopy() {
        openPlaylist()
        waitFor("My order")
        onButton("More").performClick()
        waitFor("Play next")
        compose.onNode(hasScrollToNodeAction() and hasAnyDescendant(hasText("Play next"))).performScrollToNode(hasText("Copy to Spotify…"))
        compose.onNodeWithText("Copy to Spotify…").performClick()
    }

    protected fun setUpSpotify() {
        chooseCopy()
        waitFor("Connect to Spotify")
        picture("31-spotify")
        compose.onNodeWithContentDescription("Client ID").performScrollTo().performTextInput("not an id")
        compose.onNodeWithText("Connect").performScrollTo().performClick()
        waitFor("That doesn't look like a Client ID. It's 32 letters and numbers, on your app's Settings page at Spotify.")
    }

    /** A deleted playlist comes back with Undo, with its ♥, pin and mixing, and a smart one from the list of them, with its rules. */
    protected fun deletedPlaylists() {
        atHome()
        val model = compose.activity.model()
        fun lists() = (model.playlists.value as? Load.Ready)?.value.orEmpty().map { it.key to it.title }
        compose.runOnIdle { model.openMain(Page.Playlists) }
        compose.waitUntil(8_000) { compose.waitForIdle(); lists().size == 3 }
        assertFalse(there(hasText("Recently deleted")))
        fun playlist(key: String) = (model.playlists.value as Load.Ready).value.first { it.key == key }
        compose.runOnIdle {
            model.pin(Pinned.playlist(playlist("900")))
            model.keepFavourite(Pinned.playlist(playlist("900")))
            model.mix(model.mixed.switched("900", true))
            model.open(Page.PlaylistPage(playlist("900")))
        }
        waitFor("Play")
        compose.runOnIdle { model.delete(playlist("900")) }
        waitFor("Undo")
        compose.waitUntil(8_000) { compose.waitForIdle(); lists().none { it.first == "900" } }
        assertTrue(model.page is Page.Playlists)
        picture("46-playlist-deleted")
        tap("Undo")
        compose.waitUntil(8_000) { compose.waitForIdle(); "903" to "Late drive" in lists() }
        assertTrue(model.pins.any { it.id == "903" } && model.pins.none { it.id == "900" })
        assertTrue("903" in model.favourites.pl && model.mixed.on("903"))
        assertTrue(model.deleted.isEmpty())

        compose.runOnIdle { model.delete(playlist("902")) }
        compose.waitUntil(8_000) { compose.waitForIdle(); there(hasText("Recently deleted")) }
        tap("Deleted \"Running\".") // (away: it's over the buttons on the open screen)
        compose.waitForIdle()
        tap("Recently deleted")
        waitFor("Smart playlist • 30 days left")
        picture("47-recently-deleted")
        tap("Bring back")
        waitFor("\"Running\" is back.")
        assertTrue(plex.asked.any { it.startsWith("POST /playlists") && "smart=1" in it && "addedAt" in it })
        compose.waitUntil(8_000) { compose.waitForIdle(); !there(hasText("Recently deleted")) }
    }

    /** A playlist is copied to Spotify, saying which songs weren't found there. */
    protected fun copyToSpotify() {
        chooseCopy()
        waitFor("Open in Spotify")
        picture("32-copied")
        assertTrue(plex.asked.any { it.startsWith("POST /api.spotify.com/v1/playlists/new/items") })
    }

    private fun sentText(): String? = shadowOf(compose.activity).nextStartedActivity?.takeIf { it.action == Intent.ACTION_CHOOSER }
        ?.let { @Suppress("DEPRECATION") it.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) }?.getStringExtra(Intent.EXTRA_TEXT)

    /** The widget shows the song playing and its buttons work; the icon's shortcuts open their pages. */
    protected fun widgetAndShortcuts() {
        val app = ApplicationProvider.getApplicationContext<TestApp>()
        atHome()
        val widgets = shadowOf(AppWidgetManager.getInstance(app))
        val id = widgets.createWidget(NowPlayingWidget::class.java, R.layout.widget_now_playing)
        fun text(of: Int) = widgets.getViewFor(id).findViewById<TextView>(of).text.toString()
        assertEquals("Nothing playing", text(R.id.w_title))
        compose.runOnIdle { app.parts.player.play(List(3) { Track(key = "${1000 + it}", title = "Song $it", artist = "Someone", codec = "flac", part = "/p", durationMs = 200_000, thumb = "/cover/3") }) }
        compose.waitUntil(8_000) { compose.waitForIdle(); text(R.id.w_title) == "Song 0" }
        assertEquals("Someone", text(R.id.w_artist))
        fun press(view: Int) {
            widgets.getViewFor(id).findViewById<View>(view).performClick()
            shadowOf(Looper.getMainLooper()).idle()
        }
        press(R.id.w_next)
        compose.waitUntil(8_000) { compose.waitForIdle(); text(R.id.w_title) == "Song 1" }
        assertTrue(state().playing)
        press(R.id.w_play)
        compose.waitUntil(8_000) { compose.waitForIdle(); !state().playing }
        while (shadowOf(app).nextStartedService != null) { /* forget the ones so far */ }
        press(R.id.w_play)
        val key = shadowOf(app).nextStartedService
        assertEquals(PlaybackService::class.java.name, key.component?.className)
        assertEquals(Intent.ACTION_MEDIA_BUTTON, key.action)

        val shortcuts = app.getSystemService(ShortcutManager::class.java).dynamicShortcuts.sortedBy { it.rank }
        assertEquals(listOf("shuffle", "search", "downloads", "wishlist"), shortcuts.map { it.id })
        val want = mapOf("search" to Page.Search, "downloads" to Page.Downloads, "wishlist" to Page.Wishlist)
        for (s in shortcuts.filter { it.id in want }) {
            compose.runOnIdle { InstrumentationRegistry.getInstrumentation().callActivityOnNewIntent(compose.activity, s.intent!!) }
            compose.runOnIdle { assertEquals(want[s.id], compose.activity.model().page) }
        }
        compose.runOnIdle { InstrumentationRegistry.getInstrumentation().callActivityOnNewIntent(compose.activity, shortcuts[0].intent!!) }
        compose.waitUntil(8_000) { compose.waitForIdle(); state().queue.items.size == 120 }
    }

    protected fun sound() {
        atHome()
        compose.runOnIdle { compose.activity.model().open(Page.Equalizer) }
        waitFor("Equalizer")
        compose.onNodeWithText("Rock").performScrollTo().performClick()
        assertEquals(4f, ApplicationProvider.getApplicationContext<TestApp>().parts.player.sound.eq.bands[0])
        picture("13-equalizer")
        compose.runOnIdle { compose.activity.model().open(Page.Settings("playback")) }
        waitFor("Playback")
        picture("14-sound")
    }

    /** Mixes a playlist: tempos and keys, how one song goes into the next, and the order that suits. */
    protected fun mixPlaylist() {
        val app = ApplicationProvider.getApplicationContext<TestApp>()
        val tempos = listOf(124.0, 121.0, 97.0, 122.0, 90.0, 126.0, 60.0, 118.0, 100.0, 128.0, 95.0, 174.0, 87.0, 110.0)
        // (all but the fourth have been listened to)
        val facts = plex.inPlaylist.mapIndexedNotNull { i, key ->
            if (i == 3) return@mapIndexedNotNull null
            val b = Beats(tempos[i], 0.2, i != 6)
            "sample/$key" to MixFacts(200.0, 0.1, 199.0, b, b, i * 7 % 24)
        }
        // (and some that aren't in the playlist, all but one of those that sound like its songs)
        val others = (0 until 12).map { 1003 + it * 9 }.filter { it !in plex.inPlaylist }.dropLast(1).mapIndexed { i, key ->
            val b = Beats(124.0 + i % 5 - 2, 0.2, true)
            "sample/$key" to MixFacts(200.0, 0.1, 199.0, b, b, listOf(0, 7, 3, 21)[i % 4])
        }
        val wave = List(450) { if (it % 5 == 0) 235 else 80 + it * 37 % 60 }
        java.io.File(app.filesDir, "waves").mkdirs()
        for (key in plex.inPlaylist) java.io.File(app.filesDir, "waves/sample-$key.json").writeText("""{"len":200.0,"head":$wave,"tail":$wave,"tailAt":155.0}""")
        java.io.File(app.filesDir, "mixing.json").writeText(
            """{"version":2,"songs":{${(facts + others).joinToString(",") { (k, f) -> "\"$k\":${kotlinx.serialization.json.Json.encodeToString(MixFacts.serializer(), f)}" }}}}""",
        )
        openPlaylist()
        waitFor("My order")
        onButton("Mix songs into each other").performClick()
        waitFor("Songs mix into each other. The rest are listened to for their tempo and key once you’re on Wi-Fi.")
        picture("60-mix")
        val (a, b) = plex.inPlaylist.take(2).map(plex::titleOf)
        onButton("From $a to $b: Auto. Change").performScrollTo().performClick()
        waitFor("Blend, 16 seconds. Their beats fall together. Their keys go together.")
        fun node(about: String) = compose.onNodeWithContentDescription(about, useUnmergedTree = true).performScrollTo()
        fun own() = compose.runOnIdle { compose.activity.model().mixed.lists.values.single().own.values.last() }
        compose.onNodeWithText("Rise", useUnmergedTree = true).performScrollTo().performClick()
        node("Length").performClick()
        compose.onNodeWithText("Medium").performClick()
        waitFor("Rise, 8 seconds. Their beats fall together. Their keys go together.")
        picture("61-transition")
        // One that hasn't been listened to: its own style still can be picked and drawn.
        compose.onNodeWithText("Done").performClick()
        val (c, d) = plex.inPlaylist.subList(2, 4).map(plex::titleOf)
        onButton("From $c to $d: Auto. Change").performScrollTo().performClick()
        waitFor("Listen now")
        compose.onNodeWithText("Own", useUnmergedTree = true).performScrollTo().performClick()
        waitFor("As you draw it.")
        assertEquals(MixStyle.BLEND.curves(), own().curves)
        compose.onNodeWithContentDescription("Volume of $c, halfway", useUnmergedTree = true).assertIsDisplayed()
        picture("61-transition-unheard")
        // (asked for, it's listened to on mobile data too, and both are drawn)
        compose.onNodeWithText("Listen now", useUnmergedTree = true).performScrollTo().performClick()
        compose.waitUntil(30_000) { compose.waitForIdle(); there(hasContentDescription("Where the mix starts in $c")) }
        picture("61-transition-heard")
        compose.onNodeWithText("Start over").performClick()
        compose.onNodeWithText("Done").performClick()
        onButton("From $a to $b: Rise · medium. Change").performScrollTo().performClick()
        waitFor("Rise, 8 seconds. Their beats fall together. Their keys go together.")
        // By hand: where they meet, how long, and what's heard. Then all of it left to Plexora again.
        fun drag(about: String, x: Float, y: Float = 0f, held: () -> Unit = {}) {
            node(about).performTouchInput {
                // (beside the mix, where there are no points)
                down(if (about.startsWith("Where")) center.copy(x = right * 0.95f) else center)
                repeat(10) { moveBy(androidx.compose.ui.geometry.Offset(x * density / 10, y * density / 10)) }
            }
            compose.waitForIdle()
            held()
            compose.onAllNodes(isRoot()).onLast().performTouchInput { up() }
        }
        drag("Where the mix starts in $a", 60f)
        val before = own()
        assertTrue("$before", before.beats == 16 && before.into!! < 1 && before.out!! in 180.0..191.0)
        drag("Where $b starts from", -60f)
        assertEquals("the rest stays", before, own().copy(into = before.into))
        assertTrue("${own()}", own().into!! in 0.8..5.0)
        fun line() = node("How long the mix is").fetchSemanticsNode().positionInRoot.x
        val at = line()
        drag("How long the mix is", -80f) {
            // (as far as the finger, but for what it takes to be a drag)
            assertTrue("${(line() - at) / compose.density.density}", (line() - at) / compose.density.density in -80f..-55f)
        }
        assertTrue("${own()}", own().beats in 3..14)
        assertEquals("the mix is as wide again", at, line(), 2f)
        // (a finger beside the points scrolls: nothing changes)
        val whole = own()
        node("Where $b starts from").performTouchInput { swipe(center.copy(x = right * 0.05f), center.copy(x = right * 0.05f, y = center.y - 50 * density)) }
        assertEquals(whole, own())
        drag("Volume of $a, halfway", 0f, 40f)
        assertTrue("${own()}", own().style == MixStyle.OWN && own().curves!!.a.volume[2] < 0.8f && own().curves!!.a.volume[0] == 1f)
        compose.onNodeWithText("Filter", useUnmergedTree = true).performScrollTo().performClick()
        drag("Filter of $b, at the start", 0f, -30f)
        assertTrue("${own()}", own().curves!!.b.filter[0] > 0.3f)
        node("Filter of $a, halfway")
        picture("61-transition-drawn")
        compose.onNodeWithText("Start over").performClick()
        waitFor("Blend, 16 seconds. Their beats fall together. Their keys go together.")
        compose.onNodeWithText("Rise", useUnmergedTree = true).performScrollTo().performClick()
        node("Length").performClick()
        compose.onNodeWithText("Medium").performClick()
        node("Hear it").performClick()
        compose.waitUntil(20_000) { compose.waitForIdle(); compose.activity.model().player.run { state.value.track?.title == a && positionMs > 185_000 } }
        assertEquals("900", compose.activity.model().player.state.value.queue.from)
        // The line goes along, and the button stops it.
        compose.runOnIdle { compose.activity.model().player.seek(191_500) }
        compose.waitUntil(8_000) { compose.waitForIdle(); there(hasContentDescription("Playing")) }
        picture("61-transition-playing")
        node("Stop").performClick()
        compose.waitUntil(8_000) { compose.waitForIdle(); there(hasContentDescription("Hear it")) }
        compose.onNodeWithText("Done").performClick()
        compose.waitUntil(8_000) { compose.waitForIdle(); there(hasContentDescription("From $a to $b: Rise · medium. Change")) }
        compose.onNodeWithText("My order").performClick()
        waitFor("Smoothest mix")
        compose.onNodeWithText("Smoothest mix").performClick()
        waitFor("Smoothest mix")
        picture("62-smoothest")
        findSongsForAMix()
        onButton("Mix songs into each other, on").performClick()
        waitFor("My order")
        assertTrue(!there(hasContentDescription("Change", substring = true)))
    }

    /** Songs that go well with one of the playlist's, and one of them put in after it. */
    private fun findSongsForAMix() {
        val a = plex.inPlaylist[0]
        onButton("More").performClick()
        waitFor("Find songs that mix well…")
        compose.onNodeWithText("Find songs that mix well…").performClick()
        waitFor("Beats and keys go together")
        waitFor("These are from the songs Plexora has listened to. It listens to more once you’re on Wi-Fi.")
        picture("63-mix-find")
        val add = compose.onAllNodes(hasContentDescription("to ${compose.runOnIdle { compose.activity.model().mixSearch!!.into!!.title }}", substring = true))
        val had = plex.inPlaylist.size
        add.onFirst().performClick()
        compose.waitUntil(8_000) { compose.waitForIdle(); plex.inPlaylist.size == had + 1 }
        assertEquals(a, plex.inPlaylist[0])
        compose.waitUntil(8_000) { compose.waitForIdle(); there(hasContentDescription("Added ", substring = true)) }
        compose.onNodeWithText("Done").performClick()
        compose.waitForIdle()
    }

    /** Songs like one play over and over until each is added or skipped; then what was playing is back. */
    protected fun buildSongBySong() {
        atHome()
        val model = compose.activity.model()
        fun song(k: Int) = Track("$k", plex.titleOf(k), "Juno Field", part = "/library/parts/$k/1/file.flac", container = "flac", codec = "flac")
        compose.runOnIdle { model.player.play(listOf(song(1061), song(1062)), 1, positionMs = 30_000); model.openMain(Page.Playlists) }
        waitFor("New playlist")
        tap("New playlist")
        waitFor("Song by song…")
        picture("70-build-menu")
        compose.onNodeWithText("Song by song…").performClick()
        waitFor("Pick a song to start from")
        compose.onNode(hasSetTextAction()).performTextInput("small hours blue hour")
        compose.waitUntil(8_000) { compose.waitForIdle(); compose.onAllNodes(hasText("Blue Hour") and hasClickAction()).fetchSemanticsNodes().size == 1 }
        tap("Blue Hour")
        waitFor("Build a playlist song by song")
        picture("71-build-name")
        compose.onNodeWithText("Start").performClick()
        fun building() = compose.runOnIdle { model.building }
        fun trying(not: String? = null): String {
            compose.waitUntil(8_000) { compose.waitForIdle(); building()!!.let { !it.busy && it.now != null && it.now!!.key != not } }
            return building()!!.now!!.key.also {
                assertEquals(it, state().track?.key)
                assertEquals(1 to Repeat.ONE, state().queue.run { items.size to repeat })
            }
        }
        fun kept(n: Int) = compose.waitUntil(8_000) { compose.waitForIdle(); there(hasContentDescription("$n songs in the playlist")) }
        val a = trying()
        // It's all in the full-screen player.
        compose.waitUntil(8_000) { compose.waitForIdle(); model.playerOpen && there(hasContentDescription("Starts with “Blue Hour”")) }
        assertTrue(there(hasContentDescription("New playlist Songs like Blue Hour")))
        compose.mainClock.advanceTimeBy(1500)
        picture("72-build")
        // Next, as on headphones, doesn't get past it.
        compose.runOnIdle { model.player.next() }
        assertEquals(a, state().track?.key)
        compose.onNodeWithContentDescription("Skip").performClick()
        val b = trying(a)
        assertTrue(plex.asked.none { it.startsWith("POST /playlists") })
        // Undone, it's back, and the one that was on comes after it.
        fun undo() {
            compose.waitUntil(8_000) { compose.waitForIdle(); there(hasContentDescription("Undo skip") and hasClickAction()) }
            compose.mainClock.advanceTimeBy(1000)
            compose.onNodeWithContentDescription("Undo skip").performClick()
        }
        compose.mainClock.advanceTimeBy(1000)
        picture("73-build-undo")
        undo()
        assertEquals(a, trying(b))
        compose.mainClock.advanceTimeBy(1000)
        assertFalse(there(hasContentDescription("Undo skip")))
        compose.onNodeWithContentDescription("Skip").performClick()
        assertEquals(b, trying(a))
        compose.onNodeWithContentDescription("Add").performClick()
        val c = trying(b)
        kept(2)
        // (the pretend server has one list of songs for every playlist, which could have this one already)
        plex.inPlaylist.clear()
        assertTrue(plex.asked.any { it.startsWith("POST /playlists") && "1066%2C$b" in it.replace(",", "%2C") })
        compose.onNodeWithContentDescription("Add").performClick()
        trying(c)
        kept(3)
        assertTrue(there(hasContentDescription("Adding to Songs like Blue Hour")))
        assertEquals(c, "${plex.inPlaylist.last()}")
        val djs = compose.onAllNodes(hasContentDescription("Guest DJ")).fetchSemanticsNodes().size
        assertTrue("$djs", djs == 0 || djs == 1 && there(hasContentDescription("Full screen"))) // (in the bar behind)
        compose.mainClock.advanceTimeBy(1500)
        picture("74-build-full")
        val e = building()!!.now!!.key
        compose.onNode(hasContentDescription("Skip") and hasClickAction()).performClick()
        val f = trying(e)
        compose.onNode(hasContentDescription("Add") and hasClickAction()).performClick()
        val g = trying(f)
        compose.waitUntil(8_000) { compose.waitForIdle(); there(hasContentDescription("4 songs in the playlist")) }
        assertTrue(compose.runOnIdle { model.playerOpen })
        assertFalse(there(hasText("RELATED")) || there(hasText("Related")))
        // The cover swiped to the right adds it, not far enough does nothing, and to the left skips it.
        val screen = compose.onAllNodes(isRoot()).onFirst()
        fun drag(from: Offset, by: Float, shot: String = "") {
            screen.performTouchInput { down(from) }
            repeat(10) { screen.performTouchInput { moveBy(Offset(by / 10, 0f), 40) } }
            if (shot.isNotEmpty()) picture(shot)
            screen.performTouchInput { advanceEventTime(300); up() }
        }
        val cover = compose.onNode(hasAnyLongClick()).fetchSemanticsNode().boundsInRoot
        drag(cover.center, cover.width * 0.2f)
        compose.mainClock.advanceTimeBy(600)
        assertEquals(g, building()!!.now!!.key)
        drag(cover.center, cover.width * 0.4f, "76-build-swipe")
        val h = trying(g)
        compose.waitUntil(8_000) { compose.waitForIdle(); there(hasContentDescription("5 songs in the playlist")) }
        drag(cover.center, -cover.width * 0.4f, "77-build-swipe-away")
        trying(h)
        // The ones skipped come back one by one, the last first, though songs were added in between.
        undo()
        assertEquals(h, trying())
        undo()
        assertEquals(e, trying(h))
        compose.mainClock.advanceTimeBy(1000)
        compose.onNode(hasContentDescription("Skip") and hasClickAction()).performClick()
        assertEquals(h, trying(e))
        compose.mainClock.advanceTimeBy(1000)
        compose.onNode(hasContentDescription("Skip") and hasClickAction()).performClick()
        val i = trying(h)
        // And the play button slid along its track.
        compose.mainClock.advanceTimeBy(1000)
        val round = compose.onAllNodes(hasContentDescription("Pause")).onLast().fetchSemanticsNode().boundsInRoot
        val add = compose.onNode(hasContentDescription("Add") and hasClickAction()).fetchSemanticsNode().boundsInRoot
        drag(round.center, (add.center.x - round.center.x) * 1.3f, "78-build-slide")
        trying(i)
        compose.waitUntil(8_000) { compose.waitForIdle(); there(hasContentDescription("6 songs in the playlist")) }
        compose.runOnIdle { model.showLyrics(true) }
        compose.mainClock.advanceTimeBy(1500)
        picture("75-build-lyrics")
        compose.runOnIdle { model.showLyrics(false) }
        compose.onNodeWithText("End").performClick()
        compose.waitUntil(8_000) { compose.waitForIdle(); (model.page as? Page.PlaylistPage)?.playlist?.title == "Songs like Blue Hour" }
        assertEquals(null, building())
        assertEquals(listOf("1061", "1062"), state().queue.items.map { it.track.key })
        assertEquals("1062" to Repeat.OFF, state().run { track?.key to queue.repeat })
        assertFalse(state().playing)
        assertTrue("${compose.runOnIdle { model.player.positionMs }}", compose.runOnIdle { model.player.positionMs } >= 30_000)
        // Other music played meanwhile goes on, and nothing added is no playlist.
        compose.runOnIdle { model.building = SongBySong(model, song(1066), "None") }
        trying()
        compose.runOnIdle { model.player.play(listOf(song(1010), song(1011))) }
        compose.waitUntil(8_000) { compose.waitForIdle(); building() == null }
        assertEquals("1010" to Repeat.OFF, state().run { track?.key to queue.repeat })
        // The player put away, it goes on in the bar, and is there again when the player is.
        compose.runOnIdle { model.playerOpen = false; model.build(song(1066), "None") }
        val j = trying()
        compose.waitUntil(8_000) { compose.waitForIdle(); model.playerOpen }
        compose.runOnIdle { model.playerOpen = false }
        compose.mainClock.advanceTimeBy(1500)
        compose.waitForIdle()
        compose.runOnIdle { model.player.cycleRepeat(); model.openMain(Page.Home) }
        assertEquals(j, trying())
        picture("79-build-bar")
        compose.runOnIdle { model.playerOpen = true }
        compose.waitUntil(8_000) { compose.waitForIdle(); there(hasContentDescription("Skip") and hasClickAction()) }
        compose.onNodeWithText("End").performClick()
        compose.waitUntil(8_000) { compose.waitForIdle(); building() == null && !model.playerOpen }
        assertEquals(listOf("1010", "1011"), state().queue.items.map { it.track.key })
        assertTrue(plex.asked.none { "title=None" in it })
    }

    /** More songs for a playlist that's there already, like its own. */
    protected fun addSongBySong() {
        openPlaylist()
        waitFor("My order")
        val model = compose.activity.model()
        val had = plex.inPlaylist.map { "$it" }
        compose.onAllNodes(hasContentDescription("More")).onFirst().performClick()
        waitFor("Add song by song…")
        picture("79-build-more-menu")
        compose.onNodeWithText("Add song by song…").performClick()
        fun trying(not: String? = null): String {
            compose.waitUntil(8_000) { compose.waitForIdle(); compose.runOnIdle { model.building }!!.let { !it.busy && it.now != null && it.now!!.key != not } }
            return compose.runOnIdle { model.building }!!.now!!.key
        }
        val a = trying()
        assertFalse(a in had)
        compose.waitUntil(8_000) { compose.waitForIdle(); model.playerOpen && there(hasContentDescription("${had.size} songs in the playlist")) }
        compose.mainClock.advanceTimeBy(1500)
        picture("79-build-more")
        assertTrue(there(hasContentDescription("Adding to Late drive")))
        compose.onNode(hasContentDescription("Add") and hasClickAction()).performClick()
        trying(a)
        assertEquals(had + a, plex.inPlaylist.map { "$it" })
        assertTrue(plex.asked.none { it.startsWith("POST /playlists") })
        compose.onNodeWithText("End").performClick()
        compose.waitUntil(8_000) { compose.waitForIdle(); !model.playerOpen && (model.page as? Page.PlaylistPage)?.playlist?.title == "Late drive" }
        waitFor("Added 1 song to Late drive.")
    }

    /** Drags the first song of a playlist down two places, finds one, picks some, and sorts. */
    protected fun arrangePlaylist() {
        openPlaylist()
        waitFor("My order")
        val before = plex.inPlaylist.toList()
        val rows = before.take(2).map { key -> compose.onNodeWithContentDescription("More about ${plex.titleOf(key)}").fetchSemanticsNode().boundsInRoot.center }
        val step = rows[1].y - rows[0].y
        val screen = compose.onAllNodes(isRoot()).onFirst()
        screen.performTouchInput { down(rows[0].copy(x = right / 3f)) }
        compose.mainClock.advanceTimeBy(800)
        repeat(23) { screen.performTouchInput { moveBy(Offset(0f, step / 10)) } }
        picture("15-dragging")
        screen.performTouchInput { up() }
        val want = before.drop(1).take(2) + before[0] + before.drop(3)
        compose.waitUntil(8_000) { compose.waitForIdle(); plex.inPlaylist.toList() == want }
        assertEquals(1, plex.asked.count { "/move" in it })
        compose.onNode(hasSetTextAction()).performTextInput("tele")
        waitFor("Telephone Wire")
        assertTrue(compose.onAllNodesWithText("Undertow").fetchSemanticsNodes().isEmpty())
        compose.onNode(hasSetTextAction()).performTextReplacement("")
        onButton("More").performClick()
        press("Select songs")
        waitFor("Select all")
        compose.onNodeWithText("Select all").performClick()
        waitFor("14 selected")
        picture("16-selecting")
        onButton("Done picking").performClick()
        compose.onNodeWithText("My order").performClick()
        waitFor("Title")
        compose.onNodeWithText("Title").performClick()
        waitFor("Title")
        assertTrue(!there(hasText("Hold a song, then drag it up or down to move it.")))
    }

    protected fun smartPlaylist() {
        atHome()
        compose.runOnIdle { compose.activity.model().smartNew = true }
        waitFor("37 songs fit.")
        onButton("Rating: Any").performScrollTo().performClick()
        waitFor("5 stars")
        compose.onNodeWithText("5 stars").performClick()
                waitFor("37 songs fit.")
        picture("17-smart")
        compose.onNodeWithText("Create playlist").performScrollTo().performClick()
        compose.waitUntil(8_000) { compose.waitForIdle(); (compose.activity.model().page as? Page.PlaylistPage)?.playlist?.key == "903" }
        val made = plex.asked.single { it.startsWith("POST /playlists") }
        assertTrue(made, "smart=1" in made && "title=5%20stars" in made && "userRating" in made)
    }

    protected fun smartRules() {
        atHome()
        compose.runOnIdle { compose.activity.model().run { open(Page.PlaylistPage((playlists.value as Load.Ready).value.single { it.key == "902" })) } }
        waitFor("SMART PLAYLIST")
        onButton("More").performClick()
        waitFor("Edit rules…")
        compose.onNodeWithText("Edit rules…").performScrollTo().performClick()
        waitFor("37 songs fit.")
        for (now in listOf("Rating: Any", "Genre: Folk", "Added: In the last 60 days", "Songs: 75", "Order: As set in Plex")) onButton(now).assertExists()
        onButton("Rating: Any").performScrollTo().performClick()
        waitFor("4 stars and up")
        compose.onNodeWithText("4 stars and up").performClick()
        waitFor("37 songs fit.")
        picture("17-smart-edit")
        compose.onNodeWithText("Save").performScrollTo().performClick()
        waitFor("Changed the rules of \"Running\".")
        val put = plex.asked.single { it.startsWith("PUT /playlists/902") }
        assertTrue(put, "/items?uri=" in put && listOf("titleSort", "userRating", "album.genre", "-60d", "limit").all { it in put })
    }

    protected fun stats() {
        atHome()
        go("Your stats")
        waitFor("Top artists")
        picture("18-stats")
        compose.runOnIdle { compose.activity.model().open(Page.Recap) }
        waitFor("Share image")
        picture("19-recap")
        compose.onNodeWithText("Share image").performClick()
        // (asking to show notifications came first)
        compose.waitUntil(8_000) { compose.waitForIdle(); shadowOf(compose.activity).nextStartedActivity?.action == Intent.ACTION_CHOOSER }
    }

    protected fun changeCover() {
        atHome()
        openAlbum("Harbour Lights")
        onButton("More").performClick()
        waitFor("Change cover…")
        press("Change cover…")
        waitFor("In use now")
        picture("20-cover")
        compose.onAllNodesWithText("From your files").onFirst().performClick()
        press("Use this picture")
        compose.waitUntil(8_000) { compose.waitForIdle(); (compose.activity.model().page as? Page.AlbumPage)?.album?.thumb == "/cover/21" }
        assertTrue(plex.asked.any { "thumb.locked=1" in it && "id=111" in it })
        val albums = compose.activity.model().albums.value as Load.Ready
        assertEquals("/cover/21", albums.value.single { it.key == "111" }.thumb)
    }

    /** A mix, the Guest DJ adding to it, and the history. */
    protected fun mixAndDj() {
        waitFor("Mixes for you")
        picture("21-home-mixes")
        val model = compose.activity.model()
        compose.waitUntil(8_000) { compose.waitForIdle(); model.mixes.value is Load.Ready }
        val mix = compose.runOnIdle { (model.mixes.value as Load.Ready).value[0] }
        onHome(mix.title)
        tap(mix.title)
        waitFor("Play")
        compose.waitUntil(8_000) { compose.onAllNodes(hasContentDescription("More about", substring = true)).fetchSemanticsNodes().isNotEmpty() }
        picture("22-mix")
        tap("Play")
        compose.waitUntil(8_000) { compose.waitForIdle(); state().queue.items.size == mix.songs.size }
        // (few enough that the ones like them aren't there already)
        compose.runOnIdle { model.player.play(state().queue.items.take(3).map { it.track }) }
        compose.runOnIdle { model.playerOpen = true }
        waitFor("Lyrics", "LYRICS")
        compose.onAllNodes(hasContentDescription("Guest DJ")).onLast().performClick()
        waitFor("Sound-alike")
        picture("23-dj")
        compose.onNodeWithText("Sound-alike").performClick()
        try {
            compose.waitUntil(8_000) { compose.waitForIdle(); state().queue.upNext.firstOrNull()?.dj == true }
        } catch (e: ComposeTimeoutException) {
            throw AssertionError("${state().dj} ${state().queue.upNext.take(3)} ${onScreen()}", e)
        }
        assertEquals(mix.songs[0], state().track?.key)
        assertTrue(state().queue.upNext[0].track.key !in mix.songs.take(3))
        picture("24-dj-queue")
        compose.runOnIdle { model.player.replaceHeard(state().queue.items.take(6).mapIndexed { i, q -> com.plexora.core.Heard(q.track, System.currentTimeMillis() / 1000 - i * 1500) }) }
        compose.onAllNodes(hasText("History") and isSelectable()).onLast().performClick()
        compose.waitUntil(5_000) { compose.waitForIdle(); model.playerTab == "history" }
        picture("25-history")
        compose.runOnIdle { model.player.setDj(null) }
        assertTrue(state().queue.items.none { it.dj })
        // Songs like the one playing, which goes on.
        val on = state().queue.current
        onButton("More options").performClick()
        waitFor("Play songs like this")
        picture("26-songs-like-menu")
        press("Play songs like this")
        compose.waitUntil(8_000) { compose.waitForIdle(); compose.onAllNodesWithText("Playing “${on!!.track.title}”, then", substring = true).fetchSemanticsNodes().isNotEmpty() }
        picture("26-songs-like")
        assertEquals(on, state().queue.current)
        assertEquals(0, state().queue.index)
        assertTrue(state().queue.upNext.size >= 5)
    }

    /** Taps something on a page that may have to be scrolled to. */
    protected fun press(vararg texts: String) {
        // (whatever floats over it there)
        compose.onAllNodes(texts.map(::hasText).reduce(SemanticsMatcher::or) and hasClickAction()).onLast().performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForIdle()
    }

    protected fun customize() {
        atHome()
        val model = compose.activity.model()
        fun part(id: String) = compose.runOnIdle { model.openMain(Page.Home); model.open(Page.Customize(id)) }
        go("Customize")
        waitFor("Saved looks")
        picture("40-customize")
        part("colours")
        waitFor("Accent colour")
        onButton("Green").performClick()
        assertEquals("#22c55e", model.look.accent)
        press("Tinted")
        assertEquals("tint", model.look.base)
        compose.onNodeWithContentDescription("Player bar").performScrollTo().performClick()
        waitFor("Its code")
        picture("41-any-colour")
        compose.onNodeWithContentDescription("Its code").performTextReplacement("#ffe08a")
        press("Use it")
        assertEquals("#ffe08a", model.look.colors["dock"])
        picture("42-colours")

        // The bar along the bottom instead of the menu, without names.
        part("navigation")
        waitFor("Bottom bar")
        press("Bottom bar")
        assertEquals("bar", model.look.navStyle)
        press("Show each button's name under its icon")
        assertEquals(false, model.look.barLabels)
        picture("43-bar")

        part("buttons")
        waitFor("Guest DJ")
        val dj = model.look.np.indexOfFirst { it.id == "dj" }
        compose.onAllNodesWithText("Top right")[dj].performScrollTo().performClick()
        assertEquals("top", model.look.np[dj].at)
        picture("44-buttons")

        // Every setting that can be found is there, under that name.
        compose.runOnIdle { model.customize { it.copy(banner = true) } }
        for ((id, some) in com.plexora.app.ui.findable(model.look).groupBy { it.part }) {
            part(id)
            for (f in some) waitFor(f.name)
        }
        for (id in listOf("mini", "player", "popups", "banner", "library", "pages")) {
            part(id)
            picture("44-$id")
        }
        // One that's searched for opens its part, where only that is put back.
        compose.runOnIdle { model.openMain(Page.Home); model.open(Page.Customize()) }
        waitFor("Find a setting")
        compose.onNodeWithContentDescription("Find a setting").performTextReplacement("sleep")
        waitFor("Extra buttons")
        picture("44-find")
        press("Extra buttons")
        assertEquals(Page.Customize("mini"), model.page)
        press("Sleep timer (shows the time left)")
        assertEquals(true, model.look.miniSleep)
        picture("44-found")
        press("Reset this section")
        assertEquals(false, model.look.miniSleep)
        assertEquals("#22c55e", model.look.accent)

        part("looks")
        waitFor("Save")
        press("Save")
        waitFor("In use")
        picture("45-looks")
        compose.runOnIdle { model.openMain(Page.Home); model.open(Page.Customize()) }
        waitFor("Reset all")
        press("Reset all")
        assertEquals(com.plexora.core.Look(), model.look)
        part("looks")
        waitFor("Look 1")
        press("Use")
        assertEquals("#22c55e", model.look.accent)

        part("home")
        waitFor("Recently added songs")
        compose.onNodeWithContentDescription("Layout of Recently added songs").performSemanticsAction(SemanticsActions.OnClick)
        waitFor("Grid")
        picture("46-section")
        compose.onNodeWithText("Grid").performClick()
        assertEquals("grid", model.look.home.first { it.id == "recent" }.look)
        compose.runOnIdle {
            model.customize { l -> l.copy(banner = true, bannerH = 34, home = l.home.map { if (it.id in listOf("rediscover", "most", "rated")) it.copy(on = true) else it }.sortedBy { it.id != "recent" }) }
            model.openMain(Page.Home)
        }
        waitFor("Good morning", "Good afternoon", "Good evening", "Up late")
        atHome()
        compose.runOnIdle { model.playFrom { model.parts.library.albumTracks("103") } }
        compose.waitUntil(10_000) { compose.waitForIdle(); state().track != null }
        // (the picture of the user's Plex account)
        compose.waitUntil(8_000) { compose.waitForIdle(); plex.asked.any { "/avatar.png" in it } }
        picture("47-home")

        // Words stay readable on a light page.
        compose.runOnIdle { model.customize { it.copy(banner = false, colors = mapOf("bg" to "#f4efe6"), accent = "#d946ef") } }
        picture("48-light")
        compose.runOnIdle { model.open(Page.AlbumPage((model.albums.value as Load.Ready).value[2])) }
        compose.waitForIdle()
        picture("49-light-album")

        // It's all there the next time.
        compose.waitUntil(5000) { model.parts.looks.look == model.look }
        assertEquals(1, com.plexora.core.LookStore(File(compose.activity.filesDir, "look.json")).saved.size)
    }

    protected fun keeping() {
        atHome()
        val model = compose.activity.model()
        // Pinned from an album's menu: it's on Home, first among the albums.
        go("Albums")
        waitFor("Harbour Lights")
        compose.onAllNodesWithText("Harbour Lights").onFirst().performTouchInput { longClick() }
        waitFor("Pin to Home")
        press("Pin to Home")
        compose.runOnIdle { model.openMain(Page.Home); model.pin(com.plexora.core.Pinned.artist("Vela Park")) }
        onHome("Pinned")
        waitFor("Vela Park")
        picture("60-pinned")

        // What's opened from a search is there the next time.
        compose.runOnIdle { compose.activity.model().openMain(Page.Search) }
        compose.onNode(hasSetTextAction()).performTextInput("harbour")
        waitFor("Albums")
        tap("Harbour Lights")
        compose.waitUntil(5000) { model.page is Page.AlbumPage }
        compose.runOnIdle { compose.activity.model().openMain(Page.Search) }
        waitFor("Recent searches")
        assertEquals(listOf("album/Harbour Lights", "words/harbour"), model.searches.map { "${it.kind}/${it.name}" })
        picture("61-searches")
        tap("harbour")
        waitFor("Albums")
        compose.onNodeWithContentDescription("Clear").performClick()
        tap("Clear")
        compose.waitUntil(5000) { model.searches.isEmpty() }
        compose.onNodeWithText("Undo").performClick()
        compose.waitUntil(5000) { model.searches.size == 2 }

        // Backed up, all of it changed, and put back.
        val file = File(compose.activity.filesDir, "backup.json")
        compose.runOnIdle {
            model.customize { it.copy(accent = "#ec4899") }
            model.act { writeTo(compose.activity, android.net.Uri.fromFile(file), model.backUp().first) }
        }
        compose.waitUntil(5000) { compose.waitForIdle(); file.length() > 0 }
        compose.runOnIdle {
            model.customize { com.plexora.core.Look() }
            model.pins.forEach(model::pin)
        }
        assertEquals(0, model.pins.size)
        compose.runOnIdle { model.restore(com.plexora.core.Backup.read(readFrom(compose.activity, android.net.Uri.fromFile(file), 1_000_000))) }
        compose.waitUntil(5000) { compose.waitForIdle(); model.look.accent == "#ec4899" && model.pins.size == 2 }
        // (they're saved a moment after they show)
        compose.waitUntil(5000) { com.plexora.core.KeptStore(File(compose.activity.filesDir, "kept.json")).pins.size == 2 }

        // The diagnostics say what's what, and the settings have it all.
        var said = ""
        compose.runOnIdle { model.act { said = model.diagnostics() } }
        compose.waitUntil(5000) { compose.waitForIdle(); said.isNotEmpty() }
        assertTrue(said, "signed in yes" in said && "127.0.0.1" !in said)
        compose.runOnIdle { model.open(Page.Settings("backup")) }
        waitFor("You see what's in it before anything changes.")
        picture("62-backup")
        // The only address there is isn't a remote one: it says so and goes on.
        compose.runOnIdle { model.openMain(Page.Plex) }
        waitFor("Connect using")
        press("Automatic")
        press("Remote address only")
        compose.waitUntil(10_000) { compose.waitForIdle(); compose.onAllNodesWithText("Is Remote Access on", substring = true).fetchSemanticsNodes().isNotEmpty() }
        assertTrue(model.remoteOnly)
    }

    protected fun favourites() {
        atHome()
        val model = compose.activity.model()
        waitFor("Cover Flow")
        picture("70-home-flow")
        // Favourites: from a menu, and only them in Cover Flow then.
        compose.runOnIdle {
            model.favour(com.plexora.core.Pinned.artist("Vela Park"))
            model.customize { l -> l.copy(home = l.home.map { if (it.id == "flow") it.copy(src = "al") else it }) }
        }
        compose.waitUntil(5000) { model.look.home.first { it.id == "favArtists" }.on }
        val album = (model.albums.value as Load.Ready).value.first { it.title == "Harbour Lights" }
        compose.runOnIdle { model.favour(com.plexora.core.Pinned.album(album)) }
        compose.waitUntil(5000) { compose.onAllNodes(hasContentDescription("Harbour Lights")).fetchSemanticsNodes().size == 1 }
        compose.onNodeWithContentDescription("Harbour Lights").performClick()
        compose.waitUntil(5000) { model.page is Page.AlbumPage }
        onButton("Remove from favourites").performClick()
        compose.waitUntil(5000) { model.favourites.al.isEmpty() }
        assertEquals(listOf("Vela Park"), com.plexora.core.KeptStore(File(compose.activity.filesDir, "kept.json")).favourites.ar)
        // With all albums, a tap on one at a side brings it to the middle, and only the next opens it.
        go("Home")
        compose.onNodeWithText("Cover Flow").assertExists()
        val side = (model.albums.value as Load.Ready).value[0].title
        compose.onNodeWithContentDescription(side).performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForIdle()
        assertEquals(Page.Home, model.page)
        picture("71-flow-albums")
        compose.onNodeWithContentDescription(side).performSemanticsAction(SemanticsActions.OnClick)
        compose.waitUntil(5000) { (model.page as? Page.AlbumPage)?.album?.title == side }

        // Each time Home is opened it starts in the middle of the list; Back finds it where it was moved to.
        go("Home")
        val order = java.text.Collator.getInstance()
        val inOrder = (model.albums.value as Load.Ready).value.sortedWith { a, b -> order.compare(a.artist, b.artist).takeIf { it != 0 } ?: order.compare(a.title, b.title) }
        val middle = inOrder[inOrder.size / 2].title
        val next = inOrder[inOrder.size / 2 + 1].title
        fun opens(title: String) {
            compose.onNodeWithContentDescription(title).performSemanticsAction(SemanticsActions.OnClick)
            compose.waitUntil(5000) { (model.page as? Page.AlbumPage)?.album?.title == title }
        }
        picture("71-flow-middle")
        opens(middle)
        compose.runOnIdle { model.back() }
        compose.waitForIdle()
        compose.onNodeWithContentDescription(next).performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForIdle()
        assertEquals(Page.Home, model.page)
        opens(next)
        compose.runOnIdle { model.back() }
        compose.waitForIdle()
        opens(next)
        go("Home")
        opens(middle)

        // Turned over: a tap beside it turns it back and does nothing else, one on its picture opens it.
        go("Home")
        compose.runOnIdle { model.customize { l -> l.copy(home = l.home.map { if (it.id == "flow") it.copy(tap = "menu") else it }) } }
        fun turn() {
            // (the first may only bring it to the middle)
            repeat(2) {
                if (compose.onAllNodesWithText("Shuffle").fetchSemanticsNodes().isEmpty()) compose.onNodeWithContentDescription(side).performSemanticsAction(SemanticsActions.OnClick)
                compose.waitForIdle()
            }
            waitFor("Shuffle")
        }
        turn()
        picture("71-flow-turned")
        compose.onNodeWithText("Cover Flow").performTouchInput { click() }
        compose.waitUntil(5000) { compose.onAllNodes(hasContentDescription("Open $side")).fetchSemanticsNodes().isEmpty() }
        assertEquals(Page.Home, model.page)
        turn()
        compose.onNodeWithContentDescription("Open $side").performTouchInput { click() }
        compose.waitUntil(5000) { (model.page as? Page.AlbumPage)?.album?.title == side }

        // By mood, and pinned to Home.
        go("Browse")
        waitFor("Moods")
        picture("72-browse")
        compose.onNodeWithText("Moods").performClick()
        waitFor("Late night")
        picture("73-moods")
        compose.onNodeWithText("Late night").performClick()
        waitFor("3 albums • ")
        compose.onNodeWithContentDescription("Pin to Home").performSemanticsAction(SemanticsActions.OnClick)
        compose.waitUntil(5000) { model.pins.singleOrNull()?.id == "browse:mood:22:Late%20night" }
        picture("74-mood")
        assertEquals(com.plexora.core.Browsed("mood", "22", "Late night"), model.pins[0].browsed)
        compose.runOnIdle { model.open(Page.Browse("year")) }
        waitFor("2010")
        compose.onNodeWithText("2010").performClick()
        waitFor("1 album • ")
        compose.runOnIdle { model.open(Page.TopSongs("most")) }
        waitFor("Leave the Light On")
        picture("75-most-played")

        // A colour of its own for the album playing.
        compose.runOnIdle { model.player.play((model.load("songs") { model.parts.library.songs() }.value as Load.Ready).value.take(3)) }
        compose.runOnIdle { model.playerOpen = true }
        waitFor("Lyrics", "LYRICS")
        onButton("More options").performClick()
        press("Background colour")
        waitFor("Usual colour, for every album")
        compose.onNodeWithContentDescription("Colour 1 from the cover").performClick()
        compose.waitUntil(5000) { model.albumColors.values.singleOrNull()?.startsWith("#") == true }
        picture("76-album-colour")
        compose.onNodeWithContentDescription("Black").performClick()
        compose.waitUntil(5000) { model.albumColors.values.single() == "black" }
        tap("Auto")
        compose.waitUntil(5000) { model.albumColors.isEmpty() }
    }

    protected fun menus() {
        atHome()
        val model = compose.activity.model()
        val album = (model.albums.value as Load.Ready).value.first { it.title == "Harbour Lights" }
        compose.runOnIdle { model.open(Page.AlbumPage(album)) }
        for ((i, l) in listOf("quick" to "color", "two" to "clear", "song" to "black", "bubble" to "color", "strip" to "color").withIndex()) {
            compose.runOnIdle { model.customize { it.copy(popLayout = l.first, popLook = l.second, popIcons = if (i % 2 == 0) "color" else "plain", popSize = if (i == 1) "s" else "m") } }
            onButton("More").performClick()
            if (l.first == "strip") {
                onButton("Add to queue").performScrollTo().performClick()
                waitFor("Add to queue")
                picture("8$i-menu-${l.first}")
                compose.onNodeWithText("Add to queue").performClick()
            } else {
                waitFor("Play next")
                picture("8$i-menu-${l.first}")
                press(if (l.first == "quick") "Play next" else "Add to queue")
            }
            compose.waitUntil(5000) { compose.waitForIdle(); compose.onAllNodesWithText("Play next").fetchSemanticsNodes().isEmpty() }
        }
        compose.runOnIdle { model.open(Page.Customize("popups")) }
        waitFor("A menu")
        picture("85-menus")
        press("A menu")
        waitFor("Sleep timer")
    }

    protected fun moreOfHome() {
        atHome()
        val model = compose.activity.model()
        compose.runOnIdle {
            model.customize { l -> l.copy(home = l.home.map { it.copy(on = it.id in listOf("quick", "heroes", "songs", "recent")) }) }
        }
        waitFor("Quick picks")
        waitFor("9 albums", "10 albums", "11 albums", "12 albums")
        picture("90-quick-picks")
        // Every way a row can move, at rest and scrolled.
        for (m in com.plexora.core.Look.MOVES) {
            compose.runOnIdle { model.customize { l -> l.copy(home = l.home.map { if (it.id == "recent") it.copy(on = true, move = m) else it.copy(on = false) }) } }
            waitFor("Recently added")
            compose.onAllNodes(hasScrollToNodeAction()).onLast().performTouchInput { swipeLeft(right * 0.8f, right * 0.45f) }
            compose.waitForIdle()
            picture("91-$m")
            compose.runOnIdle { model.customize { l -> l.copy(home = l.home.map { it.copy(on = false) }) } }
            compose.waitForIdle()
        }

        // Compilations and the newest songs.
        compose.runOnIdle { model.open(Page.BrowseAlbums(com.plexora.core.Browsed("compilations", "", "Compilations"))) }
        waitFor("2 albums • ")
        compose.runOnIdle { model.open(Page.TopSongs("new")) }
        waitFor("Paper Boats")

        // A song held shows its menu; dragged onto the small player, it plays next.
        val songs = (model.load("songs") { model.parts.library.songs() }.value as Load.Ready).value
        compose.runOnIdle { model.player.play(songs.take(2)) }
        compose.waitUntil(5000) { compose.waitForIdle(); model.dropPlace != null }
        val first = top(songs, "new").first()
        val shown = compose.onAllNodesWithText(first.title).onFirst()
        shown.performTouchInput { longClick() }
        waitFor("Play next")
        compose.runOnIdle { (ShadowDialog.getLatestDialog() as androidx.activity.ComponentDialog).onBackPressedDispatcher.onBackPressed() }
        compose.waitUntil(5000) { compose.waitForIdle(); compose.onAllNodesWithText("Play next").fetchSemanticsNodes().isEmpty() }
        val from = compose.onAllNodesWithText(first.title).onFirst().fetchSemanticsNode().boundsInRoot
        val to = model.dropPlace!!.center
        val page = compose.onAllNodes(isRoot()).onFirst()
        page.performTouchInput { down(from.center) }
        compose.mainClock.advanceTimeBy(800)
        page.performTouchInput { moveBy(androidx.compose.ui.geometry.Offset(0f, 60f)); moveTo(to) }
        waitFor("Drop here to play next")
        picture("92-dragged")
        page.performTouchInput { up() }
        compose.waitUntil(5000) { compose.waitForIdle(); state().queue.upNext.firstOrNull()?.track?.key == first.key }
        assertEquals(null, model.dragged)

        // Favourite playlists download by themselves.
        compose.runOnIdle { model.keepFavouritesDownloaded(com.plexora.core.AutoDownload(true)) }
        val list = (model.playlists.value as Load.Ready).value.first { it.title == "Late drive" }
        compose.runOnIdle { model.favour(com.plexora.core.Pinned.playlist(list)) }
        compose.waitUntil(8000) { compose.waitForIdle(); model.downloads.value.items.any { it.key == list.key } }
    }

    protected fun visualizers() {
        openPlaylist()
        val model = compose.activity.model()
        // (songs that can really be heard)
        val songs = List(3) { Track(key = "${2000 + it}", title = "Hum $it", artist = "Vela Park", albumKey = "103", thumb = "/library/metadata/103/thumb/1", codec = "pcm", part = "/library/parts/$it/a.wav", durationMs = 20_000) }
        compose.runOnIdle { model.player.play(songs) }
        compose.waitUntil(15_000) { compose.waitForIdle(); state().playing }
        compose.runOnIdle { model.playerOpen = true }
        waitFor("Lyrics", "LYRICS")
        val cover = hasAnyLongClick()
        compose.onNode(cover).performTouchInput { longClick() }
        compose.waitUntil(5000) { model.visual == Visual.SPECTRUM }
        // It hears the song.
        val sound = FloatArray(com.plexora.core.Spectrum.SIZE)
        compose.waitUntil(20_000) {
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(20))
            model.player.listener.hear(sound) && sound.any { it != 0f }
        }
        compose.onNode(cover).performTouchInput { swipeLeft() }
        compose.waitUntil(5000) { model.visual == Visual.DOTS }
        assertTrue(model.playerOpen)
        picture("50-visualizer")
        compose.onNode(cover).performTouchInput { longClick() }
        waitFor("Bars and lines")
        picture("51-visualizers")
        compose.onNode(hasText("Cover") and hasClickAction()).performClick()
        assertEquals(null, model.visual)
        // The cover is swiped to skip, and pulled down to close.
        val was = state().track?.key
        compose.onNode(cover).performTouchInput { swipeLeft() }
        compose.waitUntil(5000) { compose.waitForIdle(); state().track?.key != was }
        compose.onNode(cover).performTouchInput { swipeDown() }
        compose.waitUntil(5000) { !model.playerOpen }
    }

    private fun hasAnyLongClick() = SemanticsMatcher("the cover") { n ->
        n.config.getOrNull(SemanticsActions.OnLongClick)?.label in listOf("Show a visualizer", "Pick a visualizer")
    }

    protected fun signOut() {
        atHome()
        val parts = ApplicationProvider.getApplicationContext<TestApp>().parts
        val server = parts.settings.plex.base
        compose.runOnIdle { compose.activity.model().signOut() }
        waitFor("Sign in with Plex")
        picture("0-sign-in")
        assertEquals("", parts.settings.plex.token)
        // By the server's address and a token.
        compose.onNodeWithContentDescription("Server address").performTextInput(server)
        compose.onNodeWithContentDescription("Token").performTextInput("typed")
        compose.waitForIdle()
        press("Connect")
        try {
            compose.waitUntil(8_000) { compose.waitForIdle(); parts.settings.plex.serverUrl.isNotEmpty() }
        } catch (e: ComposeTimeoutException) {
            throw AssertionError("$server ${onScreen()}", e)
        }
        assertEquals("typed", parts.settings.plex.token)
        waitFor("Music", "Cover Flow")
        picture("0-connected")
    }

    /** The player folds into the bar under a finger and rises out of it again; the small one is swiped. */
    protected fun sheet() {
        atHome()
        val model = compose.activity.model()
        val songs = kotlinx.coroutines.runBlocking { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { model.parts.library.albumTracks("100") } }
        compose.activity.getSharedPreferences("hints", 0).edit().putBoolean("visuals", true).commit()
        compose.runOnIdle {
            model.player.play(songs, 1, paused = true)
            model.playerOpen = true
        }
        // (the list says it's lossless; Plex is asked for the rest)
        waitFor("FLAC 96/24")
        val root = compose.onAllNodes(isRoot()).onFirst()
        val high = compose.activity.resources.displayMetrics.heightPixels.toFloat()
        val step = high / 12
        fun still(name: String) {
            compose.waitForIdle()
            picture(name)
        }
        fun touch(x: Float, y: Float) = root.performTouchInput { down(Offset(x, y)) }
        fun by(y: Float, times: Int = 4, x: Float = 0f) = repeat(times) { root.performTouchInput { moveBy(Offset(x / times, y / times), 16) } }
        fun lift() = root.performTouchInput {
            advanceEventTime(200)
            up()
        }
        touch(200f, high * 0.2f)
        by(step * 2)
        still("60-sheet-little")
        by(step * 3)
        still("61-sheet-half")
        by(step * 4)
        still("62-sheet-near")
        by(-step * 8)
        still("63-sheet-back")
        lift()
        compose.waitForIdle()
        assertTrue(model.playerOpen)
        touch(200f, high * 0.2f)
        by(step * 7)
        lift()
        compose.waitUntil(5000) { compose.waitForIdle(); !model.playerOpen }
        still("64-in-the-bar")
        // Up out of the bar again.
        val bar = compose.onAllNodesWithText("Paper Boats").fetchSemanticsNodes().map { it.boundsInRoot.center }.filter { it.y < high }.maxBy { it.y }
        touch(bar.x, bar.y)
        by(-high * 0.6f, 8)
        still("65-sheet-rising")
        lift()
        compose.waitUntil(5000) { compose.waitForIdle(); model.playerOpen }
        still("66-open")
        // Back goes up to the player from what's under it, then closes it.
        if (compose.activity.resources.configuration.screenWidthDp <= 760) {
            compose.onAllNodesWithText("RELATED").onFirst().performClick()
            repeat(3) { compose.waitForIdle() }
            compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
            repeat(3) { compose.waitForIdle() }
            assertTrue(model.playerOpen)
            compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
            compose.waitUntil(5000) { compose.waitForIdle(); !model.playerOpen }
        }
        compose.runOnIdle { model.playerOpen = false }
        repeat(3) { compose.waitForIdle() }
        if (model.look.navStyle != "bar" && compose.activity.resources.configuration.screenWidthDp > 760) return
        // Sideways: the next song, then the one before.
        touch(bar.x, bar.y)
        by(0f, 4, -400f)
        still("67-skipping")
        lift()
        compose.waitUntil(5000) { compose.waitForIdle(); state().track?.key == songs[2].key }
        touch(bar.x, bar.y)
        by(0f, 4, 400f)
        lift()
        compose.waitUntil(5000) { compose.waitForIdle(); state().track?.key == songs[1].key }
        // Down: it's put away.
        touch(bar.x, bar.y)
        by(60f)
        still("68-flowing")
        by(300f)
        lift()
        compose.waitUntil(5000) { compose.waitForIdle(); state().track == null }
    }

    /** Albums picked on a wide screen, reading the library again, and the question before Android's own. */
    protected fun severalAlbums() {
        atHome()
        val model = compose.activity.model()
        compose.runOnIdle { model.openMain(Page.Library(LibraryTab.ALBUMS)) }
        compose.waitForIdle()
        compose.runOnIdle { model.chosen = emptyList() }
        val albums = (model.albums.value as Load.Ready).value
        compose.onAllNodesWithText(albums[1].title).onLast().performClick()
        compose.onAllNodesWithText(albums[0].title).onLast().performClick()
        waitFor("2 albums selected")
        picture("70-albums-picked")
        assertEquals(listOf(albums[1].key, albums[0].key), model.chosen)
        compose.onAllNodesWithText("Play").onFirst().performClick()
        compose.waitUntil(5000) { compose.waitForIdle(); state().queue.items.size > 1 }
        assertEquals(albums[1].title, state().track?.album)
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        assertEquals(null, model.chosen)
        compose.runOnIdle { model.refreshLibrary() }
        compose.waitUntil(8_000) { compose.onAllNodesWithText("Library refreshed: ", substring = true).fetchSemanticsNodes().isNotEmpty() }
        picture("71-refreshed")
        compose.runOnIdle { model.homeNetworkFor = "" }
        waitFor("Let Plexora reach your home network")
        picture("72-home-network")
        compose.onNodeWithText("Not now").performClick()
    }

    /** The artists in each look, then in columns and rows, and sized. */
    protected fun artistLooks() {
        atHome()
        val model = compose.activity.model()
        compose.runOnIdle { model.openMain(Page.Library(LibraryTab.ARTISTS)) }
        waitFor("Juno Field")
        picture("80-artists")
        val narrow = name == "closed"
        compose.onNodeWithContentDescription("Look and size").performClick()
        for ((id, title) in listOf("records" to "Records", "glass" to "Glass", "posters" to "Posters", "shelf" to "Shelf")) {
            waitFor(title)
            compose.onAllNodesWithText(title).onLast().performClick()
            compose.waitForIdle()
            assertEquals(id, model.look.arView)
        }
        picture("81-artists-panel")
        compose.onNodeWithText("Done").performClick()
        compose.waitForIdle()
        for (id in listOf("records", "glass", "posters", "shelf")) {
            compose.runOnIdle { model.customize { it.copy(arView = id) } }
            picture("82-artists-$id")
            compose.runOnIdle { model.customize { it.copy(arSize = 60) } }
            picture("83-artists-$id-small")
            compose.runOnIdle { model.customize { it.copy(arSize = 100) } }
        }
        // On the shelf, a spine comes out first, and then opens.
        val spines = SemanticsMatcher("a spine") { n -> n.config.getOrNull(SemanticsProperties.ContentDescription)?.any { d -> d in artistNames(model) } == true }
        val first = artistNames(model).first()
        compose.onAllNodes(spines and hasContentDescription(first)).onFirst().performClick()
        compose.waitForIdle()
        assertEquals(Page.Library(LibraryTab.ARTISTS), model.page)
        compose.onAllNodes(spines and hasContentDescription(first)).onFirst().performClick()
        compose.waitForIdle()
        assertTrue(model.page is Page.ArtistPage)
        compose.runOnIdle {
            model.openMain(Page.Library(LibraryTab.ARTISTS))
            model.customize { it.copy(arView = "grid").withArtistGrid(narrow, 4, 4) }
        }
        picture("84-artists-4-by-4")
        compose.runOnIdle { model.customize { it.withArtistGrid(narrow, 0, 5) } }
        picture("85-artists-5-rows")
        compose.onNodeWithContentDescription("Look and size").performClick()
        compose.onNodeWithContentDescription("Bigger").performClick()
        compose.waitForIdle()
        assertEquals(110, model.look.arSize)
        assertEquals(0 to 0, model.look.artistGrid(narrow))
    }

    private fun artistNames(model: AppModel) = (model.albums.value as Load.Ready).value.map { it.artist }.distinct().sorted()

    /** A song sent smaller says so in the player, and why. */
    protected fun smaller() {
        atHome()
        val model = compose.activity.model()
        val songs = kotlinx.coroutines.runBlocking { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { model.parts.library.albumTracks("100") } }
        compose.runOnIdle {
            model.player.sound = model.player.sound.copy(wifiKbps = 128, mobileKbps = 128)
            model.player.play(songs)
            model.playerOpen = true
        }
        waitFor("MP3 128")
        picture("52-smaller")
        press("MP3 128")
        waitFor("Standard Quality")
        press("To use less data, as set in Settings.")
        compose.waitUntil(5_000) { compose.waitForIdle(); model.page == Page.Settings("playback") }
    }
}

@Config(qualifiers = CLOSED)
class UpdateTest : ScreenTest("closed") {
    @Test
    fun anUpdateIsDownloadedAndInstalled() {
        atHome()
        val model = compose.activity.model()
        compose.runOnIdle { model.lookForUpdateNow() }
        waitFor("Update")
        compose.onNodeWithText("Update").assertIsDisplayed()
        picture("60-update")
        // (what it asked as it opened)
        while (shadowOf(compose.activity).nextStartedActivity != null) Unit
        // What arrives broken isn't installed.
        press("Update")
        waitFor("The download didn't arrive whole. Try again.")
        waitFor("Update")
        assertNull(shadowOf(compose.activity).nextStartedActivity)
        press("Update")
        waitFor("Install")
        picture("61-install")
        var ask: Intent? = null
        compose.waitUntil(5_000) { compose.waitForIdle(); ask = ask ?: shadowOf(compose.activity).nextStartedActivity; ask != null }
        assertEquals("application/vnd.android.package-archive", ask!!.type)
        assertTrue(ask!!.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        assertEquals(NEW_APP, compose.activity.contentResolver.openInputStream(ask!!.data!!)!!.use { it.readBytes().decodeToString() })
        // Android's question was turned down: it's asked again without another download.
        press("Install")
        compose.waitUntil(5_000) { compose.waitForIdle(); shadowOf(compose.activity).nextStartedActivity != null }
        assertEquals(2, plex.asked.count { "Plexora-9.0.0.apk" in it })
    }
}

@Config(qualifiers = CLOSED)
class SmallerTest : ScreenTest("closed") {
    @Test
    fun aSongSentSmallerSaysWhy() = smaller()
}

@Config(qualifiers = CLOSED)
class ArtistLooksClosedTest : ScreenTest("closed") {
    @Test
    fun theArtistsPageChangesItsLook() = artistLooks()
}

@Config(qualifiers = OPEN)
class ArtistLooksOpenTest : ScreenTest("open") {
    @Test
    fun theArtistsPageChangesItsLook() = artistLooks()
}

@Config(qualifiers = CLOSED)
class SheetClosedTest : ScreenTest("closed", before = { it.parts.looks.set(it.parts.looks.look.copy(navStyle = "bar")) }) {
    @Test
    fun thePlayerFoldsIntoTheBar() = sheet()
}

@Config(qualifiers = OPEN)
class SheetOpenTest : ScreenTest("open") {
    @Test
    fun thePlayerFoldsIntoTheBar() = sheet()
}

@Config(qualifiers = CLOSED)
class SignalPathClosedTest : ScreenTest("closed") {
    @Test
    fun theFormatShowsTheSignalPath() = signalPath()
}

@Config(qualifiers = OPEN)
class SignalPathOpenTest : ScreenTest("open") {
    @Test
    fun theFormatShowsTheSignalPath() = signalPath()
}

@Config(qualifiers = CLOSED)
class DuplicatesClosedTest : ScreenTest("closed") {
    @Test
    fun copiesAreChosenAndDeleted() = duplicates()
}

@Config(qualifiers = OPEN)
class DuplicatesOpenTest : ScreenTest("open") {
    @Test
    fun copiesAreChosenAndDeleted() = duplicates()
}

@Config(qualifiers = OPEN)
class SeveralAlbumsTest : ScreenTest("open") {
    @Test
    fun albumsArePickedTogether() = severalAlbums()
}

internal const val CLOSED = "w384dp-h900dp-420dpi"
internal const val OPEN = "w800dp-h880dp-land-360dpi"

// One test in each class: every class has a process of its own (app/build.gradle.kts), as Compose's
// main thread doesn't outlive a test here.

@Config(qualifiers = CLOSED)
class FoldClosedTest : ScreenTest("closed") {
    @Test
    fun aLookAround() = lookAround()
}

@Config(qualifiers = OPEN)
class FoldOpenTest : ScreenTest("open") {
    @Test
    fun aLookAround() = lookAround()
}

@Config(qualifiers = CLOSED)
class LyricsTimingClosedTest : ScreenTest("closed") {
    @Test
    fun lyricsAreMoved() = moveLyrics()
}

@Config(qualifiers = OPEN)
class LyricsTimingOpenTest : ScreenTest("open") {
    @Test
    fun lyricsAreMoved() = moveLyrics()
}

@Config(qualifiers = CLOSED)
class DeletedPlaylistsClosedTest : ScreenTest("closed") {
    @Test
    fun run() = deletedPlaylists()
}

@Config(qualifiers = OPEN)
class DeletedPlaylistsOpenTest : ScreenTest("open") {
    @Test
    fun run() = deletedPlaylists()
}

@Config(qualifiers = CLOSED)
class PlaylistUndoTest : ScreenTest("closed") {
    @Test
    fun removingFromAPlaylistCanBeUndone() = removeAndUndo()
}

@Config(qualifiers = OPEN)
class DownloadTest : ScreenTest("open") {
    @Test
    fun aDownloadedPlaylistPlaysWithNoServer() = downloadAndGoOffline()
}

@Config(qualifiers = CLOSED)
class PlaylistsAwayTest : ScreenTest("closed") {
    @Test
    fun thePlaylistsFromLastTimeAreShown() = oldPlaylists()
}

@Config(qualifiers = OPEN)
class PlaylistsAwayOpenTest : ScreenTest("open") {
    @Test
    fun thePlaylistsFromLastTimeAreShown() = oldPlaylists()
}

@Config(qualifiers = CLOSED)
class SongsAwayTest : ScreenTest("closed") {
    @Test
    fun songsFromLastTimeAreFound() = oldSongs()
}

@Config(qualifiers = OPEN)
class SongsAwayOpenTest : ScreenTest("open") {
    @Test
    fun songsFromLastTimeAreFound() = oldSongs()
}

@Config(qualifiers = CLOSED)
class SoundPageTest : ScreenTest("closed") {
    @Test
    fun thePresetIsUsed() = sound()
}

@Config(qualifiers = CLOSED)
class ArrangePlaylistTest : ScreenTest("closed") {
    @Test
    fun aPlaylistIsReorderedFoundInAndPickedFrom() = arrangePlaylist()
}

@Config(qualifiers = CLOSED)
class MixClosedTest : ScreenTest("closed") {
    @Test
    fun aPlaylistIsMixed() = mixPlaylist()
}

@Config(qualifiers = OPEN)
class MixOpenTest : ScreenTest("open") {
    @Test
    fun aPlaylistIsMixed() = mixPlaylist()
}

@Config(qualifiers = CLOSED)
class SmartPlaylistTest : ScreenTest("closed") {
    @Test
    fun rulesMakeAPlaylist() = smartPlaylist()
}

@Config(qualifiers = CLOSED)
class SmartRulesTest : ScreenTest("closed") {
    @Test
    fun rulesAreChanged() = smartRules()
}

@Config(qualifiers = CLOSED)
class StatsTest : ScreenTest("closed") {
    @Test
    fun theYearIsCountedAndShared() = stats()
}

@Config(qualifiers = CLOSED)
class ArtworkTest : ScreenTest("closed") {
    @Test
    fun aNewCoverShowsEverywhere() = changeCover()
}

@Config(qualifiers = OPEN)
class MixAndDjTest : ScreenTest("open") {
    @Test
    fun theDjAddsToAMix() = mixAndDj()
}

/** The files an earlier version left behind (this queue is 0.2.0's, the look 0.10.0's) are read as the app opens. */
@Config(qualifiers = CLOSED)
class ReopenTest : ScreenTest("closed", left = { files ->
    fun item(id: Int) = """{"id":$id,"track":{"key":"${1000 + id}","title":"Song $id","artist":"Someone","albumKey":"100","part":"/library/parts/$id/1/file.flac","codec":"flac","durationMs":200000}}"""
    File(files, "queue.json").writeText("""{"queue":{"items":[${item(1)},${item(2)},${item(3)}],"index":1,"nextId":4},"positionMs":42000}""")
    ScreenTest::class.java.getResourceAsStream("/look-0.10.0.json")!!.use { File(files, "look.json").writeBytes(it.readBytes()) }
}) {
    @Test
    fun itOpensWithTheQueueFromLastTime() {
        atHome()
        assertEquals("1002", state().track?.key)
        assertEquals(42_000L, ApplicationProvider.getApplicationContext<TestApp>().parts.player.positionMs)
        waitFor("Song 2")
        val look = compose.activity.model().look
        assertEquals("#ff5533 two color l", "${look.accent} ${look.popLayout} ${look.popLook} ${look.covers}")
        picture("0-reopened")
        for (page in listOf(Page.Library(LibraryTab.BROWSE), Page.Search, Page.Customize(), Page.Settings())) {
            compose.runOnIdle { compose.activity.model().openMain(page) }
            compose.waitForIdle()
        }
        compose.runOnIdle { compose.activity.model().playerOpen = true }
        compose.waitForIdle()
        picture("0-reopened-player")
    }
}

/** The first start in the Tauri app's place, over the files that one leaves. */
@Config(qualifiers = CLOSED)
class MoveInTest : ScreenTest("closed", left = { files ->
    val old = files.parentFile!!
    fun song(n: Int) = """{"key":"$n","title":"Song $n","artist":"Someone","album_key":"100","duration":200,"codec":"flac","stream_url":"http://10.0.0.2:32400/library/parts/$n/1/file.flac?X-Plex-Token={plex-token}"}"""
    File(old, "settings.json").writeText("""{"plex":{"server_id":"sample","server_url":"http://10.0.0.2:32400","device_name":"Kitchen","client_id":"the-old-id"},"lyrics_online":false,"organize":{"kept":1}}""")
    File(old, "offline").mkdirs()
    File(old, "offline/1001.flac").writeText("sound")
    File(old, "offline.json").writeText("""{"playlists":[{"key":"900","title":"Focus","quality":"original","tracks":[${song(1001)}],"listed":1}],"files":{"1001":{"file":"1001.flac","quality":"original"}}}""")
}, before = { app ->
    app.parts.old.storage = { _, dir ->
        dir.mkdirs()
        val face = File(dir, "0")
        face.outputStream().use { Bitmap.createBitmap(60, 60, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFF33AA66.toInt()) }.compress(Bitmap.CompressFormat.PNG, 100, it) }
        fun song(n: Int) = """{"key":"$n","title":"Song $n","artist":"Someone","duration":200,"codec":"flac","stream_url":"http://10.0.0.2:32400/library/parts/$n/1/file.flac?X-Plex-Token=t","art_url":""}"""
        val server = app.parts.settings.plex.serverUrl
        OldStorage(
            mapOf(
                "mh-custom" to """{"accent":"#ff5533","covers":"l"}""",
                "mh-pins" to """[{"t":"album","id":"plex:103","name":"Harbour Lights","sub":"Juno Field"}]""",
                "mh-wish" to """[{"kind":"song","title":"Tide","artist":"Vela Park","at":4}]""", "mh-wish-tell" to "1",
                "mh-queue" to """{"server":"$server","queue":[${song(1001)},${song(1002)}],"order":[]}""", "mh-pos" to """{"idx":1,"time":42}""",
            ),
            listOf(OldPicture("avatar", "image/png", face)),
        )
    }
}) {
    @Test
    fun everythingComesAlong() {
        atHome()
        val app = ApplicationProvider.getApplicationContext<TestApp>()
        val model = compose.activity.model()
        compose.waitUntil(8_000) { compose.waitForIdle(); !model.movingIn }
        val p = app.parts.settings.plex
        assertEquals("Kitchen the-old-id sample false", "${p.deviceName} ${p.clientId} ${p.serverId} ${app.parts.settings.lyricsOnline}")
        assertEquals("#ff5533 l", "${model.look.accent} ${model.look.covers}")
        assertEquals("Harbour Lights", model.pins.single().name)
        assertEquals("Tide", model.wishes.value.list.single().title)
        assertTrue(model.banner.face != null)
        assertEquals("1002", state().track?.key)
        assertEquals(42_000L, app.parts.player.positionMs)
        compose.waitUntil(8_000) { compose.waitForIdle(); app.parts.downloads.file("1001")?.readText() == "sound" }
        assertFalse("only once", app.parts.old.waiting || OldApp(app).waiting)
        waitFor("Song 2", "Song 1002")
        picture("0-moved-in")
    }
}

/** The old page can't be read: the app opens all the same, and tries again next time. */
@Config(qualifiers = CLOSED)
class MoveInFailsTest : ScreenTest("closed", left = { File(it.parentFile!!, "settings.json").writeText("""{"plex":{"server_id":"sample"}}""") }, before = { it.parts.old.storage = { _, _ -> null } }) {
    @Test
    fun itOpensAnyway() {
        atHome()
        assertTrue(ApplicationProvider.getApplicationContext<TestApp>().parts.old.waiting)
        assertFalse(compose.activity.model().movingIn)
    }
}

/** The user's other devices share their setup: this one is asked to join in, and goes along with them. */
@Config(qualifiers = CLOSED)
class SameSetupTest : ScreenTest("closed", before = { it.parts.kept.keep(pins = listOf(Pinned.artist("Vela Park"))) }) {
    init {
        plex.setup = packed("""{"v":1,"i":{"c:accent":["#ec4899",1800000000],"n:album:plex:103":[["Glasshouse","Odd Weather",""],1800000000],"n":[["album:plex:103"],1800000000],"m:901":[1,1800000000],"s:1003":[-250,1800000000]}}""")
    }

    private fun packed(text: String): String {
        val out = java.io.ByteArrayOutputStream()
        java.util.zip.DeflaterOutputStream(out).use { it.write(text.toByteArray()) }
        return "Kept. plexora-setup:1:" + java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(out.toByteArray())
    }

    private fun kept() = java.util.zip.InflaterInputStream(java.util.Base64.getUrlDecoder().decode(plex.setup!!.substringAfter("plexora-setup:1:")).inputStream()).readBytes().decodeToString()

    @Test
    fun thisDeviceJoinsIn() {
        val model = compose.activity.model()
        waitFor("Use your setup here too?")
        picture("63-setup-offer")
        assertEquals("nothing changes until it's said", "#2f6fed", model.look.accent)
        compose.onNodeWithText("Use it here").performClick()
        waitFor("Your setup is kept the same on your devices.")
        compose.runOnIdle {
            assertEquals("#ec4899", model.look.accent)
            assertEquals(listOf("Vela Park", "Glasshouse"), model.pins.map { it.name })
            assertTrue(model.mixed.on("901"))
            assertEquals(mapOf("1003" to -250), model.lyricShifts)
        }
        assertTrue(kept(), "n:artist:Vela Park" in kept())
        // A change made here goes along by itself, and the kept playlist isn't among the others.
        compose.runOnIdle { model.customize { it.copy(accent = "#22c55e") } }
        compose.waitUntil(8_000) { compose.waitForIdle(); "#22c55e" in kept() }
        compose.runOnIdle { assertTrue((model.playlists.value as? Load.Ready)?.value.orEmpty().none { it.title == "Plexora Setup" }) }
        // Another device's comes when Plexora is opened again.
        plex.setup = packed(kept().replace(Regex("\"s:1003\":\\[-250,\\d+]"), "\"s:1003\":[500,1900000000]"))
        compose.runOnIdle { model.matchSetup() }
        compose.waitUntil(8_000) { compose.waitForIdle(); model.lyricShifts["1003"] == 500 }
        compose.runOnIdle { model.open(Page.Settings("backup")) }
        waitFor("Your setup")
        picture("64-setup")
        compose.onNodeWithText("On").performClick()
        waitFor("Same setup everywhere")
        picture("65-setup-on")
        compose.onNodeWithText("Turn off everywhere").performClick()
        compose.waitUntil(8_000) { compose.waitForIdle(); plex.setup == null && model.sharedSetup.value.shared == null }
        waitFor("Turn on")
        compose.onNodeWithText("Turn on").performClick()
        waitFor("Same setup everywhere?")
        picture("66-setup-turn-on")
        compose.runOnIdle { assertEquals("#22c55e", model.look.accent) }
    }
}

@Config(qualifiers = CLOSED)
class NewMusicScreenTest : ScreenTest("closed") {
    @Test
    fun newAlbumsAreShownOnceTurnedOn() = newMusic()
}

@Config(qualifiers = CLOSED)
class LinkAndWishlistTest : ScreenTest("closed") {
    @Test
    fun aFriendsPlaylistFillsTheWishlist() = linkAndWishlist()
}

@Config(qualifiers = CLOSED)
class ShareSongTest : ScreenTest("closed") {
    @Test
    fun aSongsPageIsSent() = shareSong()
}

@Config(qualifiers = CLOSED)
class WidgetTest : ScreenTest("closed") {
    @Test
    fun theWidgetAndShortcutsWork() = widgetAndShortcuts()
}

@Config(qualifiers = CLOSED)
class HostTest : ScreenTest("closed") {
    @Test
    fun friendsHearWhatPlaysHere() = hostFriends()
}

@Config(qualifiers = OPEN)
class FollowTest : ScreenTest("open") {
    @Test
    fun aFriendsMusicPlaysHere() = followAFriend()
}

@Config(qualifiers = CLOSED)
class SongBySongTest : ScreenTest("closed") {
    @Test
    fun aPlaylistIsBuiltSongBySong() = buildSongBySong()
}

@Config(qualifiers = OPEN)
class SongBySongOpenTest : ScreenTest("open") {
    @Test
    fun aPlaylistIsBuiltSongBySong() = buildSongBySong()
}

@Config(qualifiers = CLOSED)
class SongBySongMoreTest : ScreenTest("closed") {
    @Test
    fun aPlaylistGetsMoreSongBySong() = addSongBySong()
}

@Config(qualifiers = OPEN)
class SongBySongMoreOpenTest : ScreenTest("open") {
    @Test
    fun aPlaylistGetsMoreSongBySong() = addSongBySong()
}

@Config(qualifiers = CLOSED)
class SpotifySetupTest : ScreenTest("closed") {
    @Test
    fun copyingAsksToConnectFirst() = setUpSpotify()
}

@Config(qualifiers = CLOSED)
class SpotifyCopyTest : ScreenTest("closed", before = { it.parts.settings.updateSpotify { s -> s.copy(clientId = "c", refreshToken = "r", userName = "Robin") } }) {
    @Test
    fun aPlaylistIsCopied() = copyToSpotify()
}

@Config(qualifiers = CLOSED)
class CastTest : ScreenTest("closed") {
    @Test
    fun theMusicPlaysOnAnotherPlayer() = castToAPlayer()
}

@Config(qualifiers = CLOSED)
class ControlledTest : ScreenTest("closed") {
    @Test
    fun otherDevicesPlayOnThisOne() = controlFromOutside()
}

@Config(qualifiers = CLOSED)
class CustomizeTest : ScreenTest("closed") {
    @Test
    fun theLookIsChangedAndKept() = customize()
}

/** With room for the list of sections beside the one that's open. */
@Config(qualifiers = "w1000dp-h700dp-land-320dpi")
class CustomizeWideTest : ScreenTest("wide") {
    @Test
    fun aSettingIsFoundBesideItsSection() {
        atHome()
        val model = compose.activity.model()
        compose.runOnIdle { model.open(Page.Customize("colours")) }
        waitFor("Accent colour")
        picture("40-customize")
        compose.onNodeWithContentDescription("Find a setting").performTextReplacement("share icons")
        waitFor("Share icons")
        compose.onAllNodes(hasText("Share icons") and hasClickAction()).onLast().performSemanticsAction(SemanticsActions.OnClick)
        waitFor("Big grid")
        assertEquals(Page.Customize("popups"), model.page)
        picture("44-found")
    }
}

@Config(qualifiers = OPEN)
class CustomizeOpenTest : ScreenTest("open") {
    @Test
    fun theLookIsChangedAndKept() = customize()
}

@Config(qualifiers = CLOSED)
class KeepingTest : ScreenTest("closed") {
    @Test
    fun pinsSearchesAndBackups() = keeping()
}

@Config(qualifiers = CLOSED)
class FavouritesTest : ScreenTest("closed") {
    @Test
    fun favouritesBrowsingAndColours() = favourites()
}

@Config(qualifiers = OPEN)
class FavouritesOpenTest : ScreenTest("open") {
    @Test
    fun favouritesBrowsingAndColours() = favourites()
}

@Config(qualifiers = CLOSED)
class MenusTest : ScreenTest("closed") {
    @Test
    fun everyLayoutWorks() = menus()
}

@Config(qualifiers = CLOSED)
class MoreOfHomeTest : ScreenTest("closed") {
    @Test
    fun picksRowsAndDragging() = moreOfHome()
}

@Config(qualifiers = CLOSED)
class VisualizerTest : ScreenTest("closed") {
    @Test
    fun theCoverBecomesAVisualizer() = visualizers()
}

@Config(qualifiers = CLOSED)
class SignOutTest : ScreenTest("closed") {
    @Test
    fun signingOutForgetsTheAccount() = signOut()
}

internal fun MainActivity.model() = androidx.lifecycle.ViewModelProvider(this)[AppModel::class.java]
