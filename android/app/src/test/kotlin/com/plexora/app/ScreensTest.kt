package com.plexora.app

import android.content.ComponentName
import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.printToString
import androidx.test.core.app.ApplicationProvider
import com.plexora.app.player.PlaybackService
import org.junit.Assert.assertEquals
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
import java.io.File

/** The app with a pretend Plex server, for pictures called [name]. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestApp::class, sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
abstract class ScreenTest(private val name: String) {
    protected val plex = SamplePlex()
    protected val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(object : ExternalResource() {
        override fun before() {
            val app = ApplicationProvider.getApplicationContext<TestApp>()
            app.signIn(plex)
            // (services aren't really started here: the player is used without its own)
            shadowOf(app).declareComponentUnbindable(ComponentName(app, PlaybackService::class.java))
        }

        override fun after() = plex.close()
    }).around(compose)

    /** Waits until one of these is on the screen. */
    protected fun waitFor(vararg texts: String) = try {
        compose.waitUntil(8_000) { texts.any { compose.onAllNodesWithText(it).fetchSemanticsNodes().isNotEmpty() } }
    } catch (e: ComposeTimeoutException) {
        throw AssertionError("${texts.toList()} isn't there.\n" + compose.onAllNodes(isRoot()).printToString(maxDepth = 30) + "\nPlex was asked: ${plex.asked}", e)
    }

    protected fun picture(what: String) {
        val dir = System.getProperty("plexora.screenshots").orEmpty()
        if (dir.isEmpty()) return
        repeat(8) { Thread.sleep(80); compose.waitForIdle() } // (the covers load meanwhile)
        val image = compose.onAllNodes(isRoot()).onLast().captureToImage().asAndroidBitmap()
        File(dir).mkdirs()
        File(dir, "$name-$what.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    protected fun tab(text: String) = compose.onAllNodesWithText(text).onLast().performClick()

    protected fun lookAround() {
        waitFor("Harbour Lights")
        waitFor("Late drive")
        picture("1-home")
        tab("Library")
        waitFor("Small Hours")
        picture("2-library")
        compose.onNodeWithText("Small Hours").performClick()
        waitFor("Paper Boats")
        picture("3-album")
        compose.onNodeWithText("Juno Field").performClick()
        waitFor("Top songs", "Your top songs")
        picture("4-artist")
        compose.onNodeWithContentDescription("Back").performClick()
        waitFor("Paper Boats")
        compose.onNodeWithText("Paper Boats").performClick()
        assertEquals("1061", state().track?.key)
        assertEquals(10, state().queue.items.size)
        compose.runOnIdle { compose.activity.model().playerOpen = true }
        waitFor("Lyrics")
        picture("5-player")
        tab("Up next")
        waitFor("Clear")
        picture("6-queue")
        tab("Lyrics")
        waitFor("All the boats are made of paper")
        picture("7-lyrics")
        compose.onNodeWithContentDescription("Close the player").performClick()
        tab("Search")
        compose.onNode(hasSetTextAction()).performTextInput("harbour blue")
        waitFor("Blue Hour")
        picture("8-search")
    }

    protected fun state() = ApplicationProvider.getApplicationContext<TestApp>().parts.player.state.value

    protected fun removeAndUndo() {
        waitFor("Late drive")
        compose.onNodeWithText("Late drive").performClick()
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

    /** Downloads a playlist, then opens and plays it with the server gone. */
    protected fun downloadAndGoOffline() {
        val parts = ApplicationProvider.getApplicationContext<TestApp>().parts
        parts.downloader.wifiOnly = false // (Robolectric's network is a mobile one)
        waitFor("Late drive")
        compose.onNodeWithText("Late drive").performClick()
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
        tab("Downloads")
        waitFor("Late drive")
        picture("12-downloads")
        compose.onNodeWithText("Late drive").performClick()
        waitFor("Undertow")
        val song = plex.inPlaylist[0].toString()
        compose.onNodeWithText("Undertow").performClick()
        assertEquals(song, state().track?.key)
        compose.waitUntil(8_000) { compose.waitForIdle(); parts.player.usesOwnFile(song) }
        assertTrue(plex.asked.none { "/library/parts/" in it })
    }

    protected fun sound() {
        waitFor("Late drive")
        compose.runOnIdle { compose.activity.model().open(Page.Sound) }
        waitFor("Equalizer")
        compose.onNodeWithText("Rock").performScrollTo().performClick()
        assertEquals(4f, ApplicationProvider.getApplicationContext<TestApp>().parts.player.sound.eq.bands[0])
        picture("13-equalizer")
        compose.onNodeWithText("Sweet fades").performScrollTo()
        picture("14-sound")
    }

    protected fun signOut() {
        waitFor("Late drive")
        compose.runOnIdle { compose.activity.model().signOut() }
        waitFor("Sign in with Plex")
        picture("0-sign-in")
        assertEquals("", ApplicationProvider.getApplicationContext<TestApp>().parts.settings.plex.token)
    }
}

private const val CLOSED = "w384dp-h900dp-420dpi"
private const val OPEN = "w800dp-h880dp-land-360dpi"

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
class SoundPageTest : ScreenTest("closed") {
    @Test
    fun thePresetIsUsed() = sound()
}

@Config(qualifiers = CLOSED)
class SignOutTest : ScreenTest("closed") {
    @Test
    fun signingOutForgetsTheAccount() = signOut()
}

private fun MainActivity.model() = androidx.lifecycle.ViewModelProvider(this)[AppModel::class.java]
