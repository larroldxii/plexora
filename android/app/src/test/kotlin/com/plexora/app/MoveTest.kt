package com.plexora.app

import android.content.Context
import android.net.Uri
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.plexora.app.ui.MoveScreen
import com.plexora.core.SettingsStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileNotFoundException

/** Moving to the app with the new id. Both sides are the same app here: what was copied is put back over what was deleted. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestApp::class, sdk = [36], qualifiers = CLOSED)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MoveTest {
    @get:Rule
    val compose = createComposeRule()

    private val app = ApplicationProvider.getApplicationContext<TestApp>()
    private val files: File = app.filesDir
    private val at = Uri.parse("content://$OLD_ID.handover")
    private val move = Move(app)

    @Before
    fun theOldApp() {
        Robolectric.buildContentProvider(HandOver::class.java).create(at.authority)
        SettingsStore(File(files, "settings.json"), app.box).update { it.copy(token = "secret-token", serverId = "s1", clientId = "this-phone") }
        File(files, "look.json").writeText("looks")
        File(files, "downloads/s1").mkdirs()
        File(files, "downloads/s1/1 one.original.flac").writeText("sound")
        File(files, "downloads/s1/2.original.flac.part").writeText("so")
        File(files, "downloads/s1/downloads.json").writeText("list")
        app.getSharedPreferences("plexora", Context.MODE_PRIVATE).edit().putBoolean("choice", true).putBoolean("home_network_intro", true).putBoolean("home_network_asked", true).commit()
    }

    private fun clear() {
        files.listFiles()!!.forEach { it.deleteRecursively() }
        File(app.dataDir, "shared_prefs/plexora.xml").delete()
    }

    @Test
    fun everythingIsCopiedAndPutInPlaceAtTheNextStart() {
        val found = move.look()!!
        assertEquals(1, found.songs)
        var told = 0L
        move.copy(found, music = true) { told = it }
        assertEquals(found.all, told)
        assertFalse(Move.moved(app))
        val staged = File(app.dataDir, "moving")
        assertFalse("the sign-in is never in a file unsealed", staged.walk().any { it.isFile && "secret-token" in it.readText() })

        clear()
        Move.finish(app)
        val plex = SettingsStore(File(files, "settings.json"), app.box).plex
        assertEquals("secret-token s1 this-phone", "${plex.token} ${plex.serverId} ${plex.clientId}")
        assertEquals("looks", File(files, "look.json").readText())
        assertEquals("sound", File(files, "downloads/s1/1 one.original.flac").readText())
        assertFalse(File(files, "downloads/s1/2.original.flac.part").exists())
        assertTrue(File(app.dataDir, "shared_prefs/plexora.xml").readText().contains("choice"))
        assertFalse("the home network is asked for again", app.getSharedPreferences("plexora", Context.MODE_PRIVATE).all.keys.any { "home_network" in it })
        assertTrue(Move.moved(app))
        assertFalse(staged.exists())
    }

    @Test
    fun stoppedHalfwayNothingChangesAndItGoesOnFromThere() {
        val staged = File(app.dataDir, "moving")
        File(staged, "files/downloads/s1").mkdirs()
        File(staged, "files/downloads/s1/1 one.original.flac").writeText("SOUND") // (copied before, as its size says)
        File(staged, "files/gone.json").writeText("deleted since")
        Move.finish(app)
        assertEquals("sound", File(files, "downloads/s1/1 one.original.flac").readText())

        move.copy(move.look()!!, music = true) {}
        assertEquals("SOUND", File(staged, "files/downloads/s1/1 one.original.flac").readText())
        assertFalse(File(staged, "files/gone.json").exists())

        // Without the downloads, the ones that were copied go again.
        move.copy(move.look()!!, music = false) {}
        assertFalse(File(staged, "files/downloads/s1/1 one.original.flac").exists())
        assertTrue(File(staged, "files/look.json").exists())
    }

    @Test
    fun theOldAppGivesOnlyWhatGoesAlong() {
        fun ask(path: String) = app.contentResolver.openInputStream(at.buildUpon().appendQueryParameter("path", path).build())!!.use { it.reader().readText() }
        assertEquals("looks", ask("files/look.json"))
        for (path in listOf("files/settings.json", "files/../files/settings.json", "shared_prefs/move.xml", "../../etc/hosts")) assertThrows(path, FileNotFoundException::class.java) { ask(path) }
        // Not before it has taken over what the Tauri app left.
        File(app.dataDir, "offline.json").writeText("{}")
        assertNull(move.look())
        File(app.dataDir, "offline.json").delete()
        File(files, "settings.json").delete()
        assertNull(move.look())
    }

    @Test
    fun itAsksThenCopies() {
        val model = MoveModel(app)
        var again = false
        compose.setContent { MoveScreen(model, { again = true }, {}, {}, {}) }
        model.look()
        compose.waitUntil(8_000) { shadowOf(app.mainLooper).idle(); model.at == MoveModel.At.READY }
        picture("move-ask")
        compose.onNodeWithText("Move my things").performClick()
        compose.waitUntil(8_000) { shadowOf(app.mainLooper).idle(); again }
        assertTrue(File(app.dataDir, "moving/whole").exists())
    }

    @Test
    fun withAnOlderVersionItSaysWhatToDo() {
        File(files, "settings.json").delete()
        val model = MoveModel(app)
        compose.setContent { MoveScreen(model, {}, {}, {}, {}) }
        model.look()
        compose.waitUntil(8_000) { shadowOf(app.mainLooper).idle(); model.at == MoveModel.At.OLD_FIRST }
        compose.onNodeWithText("Get the update").assertExists()
        picture("move-old-first")
    }

    private fun picture(name: String) {
        val dir = System.getProperty("plexora.screenshots").orEmpty()
        if (dir.isEmpty()) return
        File(dir).mkdirs()
        compose.waitForIdle()
        File(dir, "$name.png").outputStream().use { compose.onNode(isRoot()).captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
    }
}
