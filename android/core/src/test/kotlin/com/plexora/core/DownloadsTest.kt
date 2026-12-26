package com.plexora.core

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class DownloadsTest {
    private val gone = mutableSetOf<String>()
    private val plex = FakePlex { r ->
        when {
            r.route.startsWith("GET /library/parts/") -> r.requestUrl!!.pathSegments[2].let { if (it in gone) null else "original $it" }
            "transcode/universal" in r.route -> "small ${r.param("path")!!.substringAfterLast('/')}"
            "/photo/" in r.route -> "picture"
            r.route == "GET /identity" -> """{"MediaContainer":{"machineIdentifier":"srv"}}"""
            else -> null
        }
    }
    private val dir = tempDir()
    private val client = plex.client()
    private val lists = mutableMapOf("900" to listOf(1, 2, 3), "901" to listOf(3, 4))
    private fun song(n: Int, codec: String = "flac") = Track("$n", "Song $n", "x", codec = codec, part = "/library/parts/$n/file.$codec", thumb = "/thumb/${n % 2}")
    private fun open(c: PlexClient = client) = Downloads(c, dir) { d -> if (d.kind == DownloadKind.SONG) d.tracks else lists.getValue(d.key).map { song(it) } }
    private val downloads = open()
    private fun list(key: String, mp3: Boolean = false) = Download(DownloadKind.PLAYLIST, key, "List $key", thumb = "/thumb/9", mp3 = mp3)
    private fun fetched() = plex.asked.count { "/library/parts/" in it.route || "transcode/universal" in it.route }
    private fun text(n: Int) = downloads.file("$n")?.readText()

    @After
    fun close() = plex.close()

    @Test
    fun aSongIsSavedOnceAndStaysForAsLongAsADownloadHasIt() {
        downloads.want(list("900"))
        downloads.want(list("901"))
        assertNull(downloads.file("1"))
        downloads.work()
        assertEquals(4, fetched())
        assertEquals("original 3", text(3))
        assertTrue(downloads.state.items.none { it.pending || it.failed > 0 })
        assertNotNull(downloads.cover("/thumb/1"))
        downloads.remove("PLAYLIST/900")
        assertEquals(setOf("3", "4"), downloads.state.saved.keys)
        downloads.remove("PLAYLIST/901")
        assertEquals(listOf("downloads.json"), File(dir, "srv").list()!!.toList())
    }

    @Test
    fun itsAllThereAtTheNextStart() {
        downloads.want(list("900"))
        downloads.work()
        val again = open()
        assertEquals("original 2", again.file("2")!!.readText())
        assertEquals(listOf("1", "2", "3"), again.state["PLAYLIST/900"]!!.tracks.map { it.key })
        assertEquals(3, again.state.savedOf(again.state.items[0]))
        // Another server's songs have the same numbers.
        val other = plex.client { it.copy(serverId = "other") }
        assertNull(open(other).file("2"))
    }

    @Test
    fun smallerOnesAndWhatThePhoneCantPlayAreConverted() {
        downloads.want(list("900", mp3 = true))
        downloads.want(Download(DownloadKind.SONG, "7", "Song 7", tracks = listOf(song(7, "alac"))))
        downloads.work()
        assertEquals("small 1", text(1))
        assertEquals("small 7", text(7))
        // Now the originals: ones that are only smaller here are fetched again, the converted one isn't.
        downloads.want(list("900"))
        downloads.want(downloads.state["SONG/7"]!!)
        downloads.work()
        assertEquals("original 1", text(1))
        assertEquals(7, fetched())
        assertFalse(File(dir, "srv").list()!!.any { "1.small" in it })
        // An original does when a smaller one is asked for.
        downloads.want(list("900", mp3 = true))
        downloads.work()
        assertEquals(7, fetched())
    }

    @Test
    fun aMissingSongDoesntStopTheOthers() {
        gone += "2"
        downloads.want(list("900"))
        downloads.work()
        val d = downloads.state.items[0]
        assertEquals(1, d.failed)
        assertTrue(d.error, d.error.startsWith("Song 2"))
        assertEquals(setOf("1", "3"), downloads.state.saved.keys)
    }

    @Test
    fun aPlaylistThatChangedIsBroughtUpToDate() {
        fun listed(songs: Int, updated: Long) = listOf(Playlist("900", "Renamed", songs, 0, false, "", "", updated))
        downloads.want(list("900").copy(listed = 3, updated = 5))
        downloads.work()
        downloads.follow(listed(3, 5))
        assertFalse(downloads.state.items[0].pending)
        lists["900"] = listOf(2, 3, 8)
        downloads.follow(listed(3, 6))
        downloads.work()
        assertEquals("Renamed", downloads.state.items[0].title)
        assertEquals(setOf("2", "3", "8"), downloads.state.saved.keys)
        downloads.follow(listed(3, 6))
        assertFalse(downloads.state.items[0].pending)
    }

    @Test
    fun anAnswerThatIsntPlexsDeletesNothing() {
        downloads.want(list("900"))
        downloads.work()
        FakePlex { "<html>Welcome to our Wi-Fi</html>" }.use { portal ->
            val c = portal.client()
            val d = Downloads(c, dir) { Playlists(c).tracks(it.key) }
            d.want(d.state.items[0])
            d.work()
            assertEquals(setOf("1", "2", "3"), d.state.saved.keys)
            assertTrue(d.state.items[0].error.isNotEmpty())
        }
    }

    @Test
    fun itWaitsAndGoesOnFromThere() {
        var may = 2
        downloads.holdOff = { if (may-- > 0) "" else "Waiting for Wi-Fi" }
        downloads.want(list("900"))
        downloads.work()
        assertEquals(setOf("1"), downloads.state.saved.keys)
        assertEquals("Waiting for Wi-Fi", downloads.state.waiting)
        assertTrue(downloads.state.items[0].pending)
        downloads.holdOff = { "" }
        downloads.work()
        assertEquals(3, fetched())
        assertEquals("", downloads.state.waiting)
    }

    @Test
    fun withNoServerItStaysPending() {
        plex.close()
        downloads.want(list("900"))
        downloads.work()
        assertTrue(downloads.state.items[0].pending)
        assertEquals("Waiting for your Plex server", downloads.state.waiting)
        assertNull(downloads.state.active)
    }

    @Test
    fun stoppingAndRemovingWhileItDownloads() {
        downloads.want(list("900"))
        downloads.onChange = { if ("1" in it.saved && it.items[0].pending) downloads.stop("PLAYLIST/900") }
        downloads.work()
        assertEquals(setOf("1"), downloads.state.saved.keys)
        downloads.onChange = { if ("2" in it.saved && it.items.isNotEmpty()) downloads.remove("PLAYLIST/900") }
        downloads.want(list("900"))
        downloads.work()
        assertEquals(DownloadsState(), downloads.state)
        assertEquals(listOf("downloads.json"), File(dir, "srv").list()!!.toList())
    }
}
