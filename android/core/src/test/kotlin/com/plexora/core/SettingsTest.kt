package com.plexora.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SettingsTest {
    private val file = File(tempDir(), "settings.json")

    /** As the Tauri app writes it, with settings this app doesn't know. */
    private fun tauriFile(box: FakeBox = FakeBox()) {
        val sealed = toHex(
            box.seal("""{"plex_token":"ACCOUNT","plex_server_token":"SERVER","plex_player_token":"PLAYER","spotify_refresh_token":"SPOTIFY"}""".toByteArray()),
        )
        file.writeText(
            """{"library_path":"","folder_art_size":500,"lyrics_online":false,
            "plex":{"token":"","server_url":"http://192.168.1.5:32400","server_token":"","section_key":"3","client_id":"me","player_client_id":"player","server_prefix":"/music"},
            "spotify":{"client_id":"sp","refresh_token":"","user_name":"x"},"devices":{},"sealed":"$sealed"}""",
        )
    }

    @Test
    fun takesOverFromTheTauriApp() {
        tauriFile()
        val s = SettingsStore(file, FakeBox())
        assertEquals("ACCOUNT", s.plex.token)
        assertEquals("SERVER", s.plex.accessToken)
        assertEquals("PLAYER", s.plex.playerToken)
        assertEquals("3", s.plex.sectionKey)
        assertEquals("me", s.plex.clientId)
        assertFalse(s.lyricsOnline)
    }

    @Test
    fun keepsWhatItDoesntUseAndSealsTheSignIns() {
        tauriFile()
        SettingsStore(file, FakeBox()).update { it.copy(sectionKey = "4") }
        val text = file.readText()
        for (t in listOf("ACCOUNT", "SERVER", "PLAYER", "SPOTIFY")) assertFalse(t, t in text)
        val root = json.parseToJsonElement(text)
        assertEquals("500", root["folder_art_size"].text)
        assertEquals("/music", root["plex"]["server_prefix"].text)
        assertEquals("sp", root["spotify"]["client_id"].text)
        assertTrue("SPOTIFY" in FakeBox().open(fromHex(root["sealed"].text)!!)!!.decodeToString())
        assertEquals("ACCOUNT", SettingsStore(file, FakeBox()).plex.token)
    }

    @Test
    fun signInsThatCantBeOpenedAreKeptUntilReplaced() {
        tauriFile()
        val here = SettingsStore(file, FakeBox(2))
        assertEquals("", here.plex.token)
        here.update { it.copy(sectionKey = "4") }
        assertEquals("ACCOUNT", SettingsStore(file, FakeBox(1)).plex.token)
        here.update { it.copy(token = "NEW") }
        assertEquals("NEW", SettingsStore(file, FakeBox(2)).plex.token)
    }

    @Test
    fun signingOutKeepsOnlyTheIds() {
        tauriFile()
        SettingsStore(file, FakeBox()).signOut()
        val s = SettingsStore(file, FakeBox())
        assertEquals("", s.plex.token)
        assertEquals("", s.plex.serverUrl)
        assertEquals("me", s.plex.clientId)
        assertTrue("SPOTIFY" in FakeBox().open(fromHex(json.parseToJsonElement(file.readText())["sealed"].text)!!)!!.decodeToString())
    }

    @Test
    fun withoutABoxNothingIsLost() {
        val s = SettingsStore(file, null)
        assertTrue(s.plex.clientId.isNotEmpty())
        s.update { it.copy(token = "T") }
        val again = SettingsStore(file, null)
        assertEquals("T", again.plex.token)
        assertEquals(s.plex.clientId, again.plex.clientId)
    }
}
