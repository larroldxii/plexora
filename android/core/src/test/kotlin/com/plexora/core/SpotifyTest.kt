package com.plexora.core

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.HttpURLConnection
import java.net.ServerSocket
import java.net.URI
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

class SpotifyTest {
    private val id = "0123456789abcdef0123456789abcdef"
    private val sent = CopyOnWriteArrayList<String>()
    @Volatile private var refuse = false

    private val site = FakePlex { r ->
        val q = r.param("q").orEmpty()
        when (r.route) {
            "POST /accounts.spotify.com/api/token" -> """{"access_token":"a","refresh_token":"r2","expires_in":3600}""".also { sent += r.body.readUtf8() }
            "GET /api.spotify.com/v1/me/playlists" -> if (refuse) null else """{"items":[]}"""
            "GET /api.spotify.com/v1/me" -> """{"display_name":"Ann","id":"x"}"""
            "GET /api.spotify.com/v1/search" -> """{"tracks":{"items":[
                {"name":"Lights - Live","artists":[{"name":"Band"}],"album":{"name":"Live"},"duration_ms":201000,"external_urls":{"spotify":"https://open.spotify.com/track/live"}}
                ${if ("Lights" in q) ",{\"name\":\"Lights\",\"artists\":[{\"name\":\"Guest\"},{\"name\":\"Band\"}],\"album\":{\"name\":\"One\"},\"duration_ms\":200500,\"external_urls\":{\"spotify\":\"https://open.spotify.com/track/abc\"}}" else ""}]}}"""
            "POST /api.spotify.com/v1/me/playlists" -> """{"id":"new","external_urls":{"spotify":"https://open.spotify.com/playlist/new"}}""".also { sent += r.body.readUtf8() }
            "POST /api.spotify.com/v1/playlists/new/items" -> "{}".also { sent += r.body.readUtf8() }
            else -> null
        }
    }
    private val file = File(tempDir(), "settings.json")
    private val port = ServerSocket(0).use { it.localPort }
    private fun store() = SettingsStore(file, FakeBox())
    private fun spotify(s: SettingsStore = store()) = Spotify(s, hosts = { site.url + "/" + it.substringAfter("://") }, port = port)

    /** What the browser does once the user says yes. */
    private fun browser(address: String, state: String? = null) = thread {
        val u = address.toHttpUrl()
        fun ask(path: String) = (URI(u.queryParameter("redirect_uri")!!.replace("/callback", path)).toURL().openConnection() as HttpURLConnection).responseCode
        assertEquals(404, ask("/favicon.ico"))
        assertEquals(200, ask("/callback?code=yes&state=${state ?: u.queryParameter("state")}"))
    }

    @Test
    fun signsInAndStaysSignedIn() {
        val s = store()
        assertTrue(spotify(s).connect(" $id ", { browser(it) }) { true })
        assertEquals(SpotifySettings(id, "r2", "Ann"), s.spotify)
        assertEquals(s.spotify, store().spotify)
        assertFalse("the sign-in is sealed", "\"r2\"" in file.readText())
        assertTrue("code_verifier=" in sent[0])
        spotify(s).disconnect()
        assertEquals(SpotifySettings(id), store().spotify)
    }

    @Test
    fun aSignInThatIsntThisOneIsRefused() {
        assertThrows(PlexException::class.java) { spotify().connect(id, { browser(it, state = "other") }) { true } }
        assertThrows(PlexException::class.java) { spotify().connect("nope", {}) { true } }
        assertFalse(spotify().connect(id, {}) { false })
        refuse = true
        assertThrows(PlexException::class.java) { spotify().connect(id, { browser(it) }) { true } }
        assertFalse(spotify().connected)
    }

    @Test
    fun aPlaylistIsCopied() {
        val s = store()
        s.updateSpotify { it.copy(clientId = id, refreshToken = "r") }
        val songs = listOf(
            Track("1", "Lights (Remastered 2011)", "Band", durationMs = 200_000), Track("2", "Other", "Band", durationMs = 200_000),
            Track("3", "Lights", "Somebody else", durationMs = 200_000),
        )
        assertNull(spotify(s).copy("Mine", songs) { it < 1 })
        assertEquals("nothing was made", 1, sent.size)
        val r = spotify(s).copy("Mine", songs) { true }!!
        assertEquals(1, r.added)
        assertEquals(listOf("2", "3"), r.missing.map { it.key })
        assertEquals("https://open.spotify.com/playlist/new", r.url)
        assertEquals("""{"uris":["spotify:track:abc"]}""", sent.last())
        assertTrue("\"public\":false" in sent[sent.size - 2])
        assertThrows(PlexException::class.java) { spotify(s).copy("Mine", songs.drop(1)) { true } }
    }

    @Test
    fun theChallengeIsTheVerifiersHash() {
        // SHA-256("abc"), from FIPS 180-2.
        assertEquals("ungWv48Bz-pBQUDeXa4iI7ADYaOWF3qctBD_YfIAFa0", Spotify.challenge("abc"))
    }
}
