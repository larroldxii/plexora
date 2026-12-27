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
    private val inPlex = mutableSetOf<String>()
    private val onLrclib = mutableSetOf<String>()
    private var lrclibDown = false
    private var wordsBroken = false
    private val plex = FakePlex { r ->
        when {
            r.route.startsWith("GET /library/parts/") -> r.requestUrl!!.pathSegments[2].let { if (it in gone) null else "original $it" }
            "transcode/universal" in r.route -> "small ${r.param("path")!!.substringAfterLast('/')}"
            "/photo/" in r.route -> "picture"
            r.route.startsWith("GET /library/metadata/") -> r.requestUrl!!.pathSegments[2].let { n ->
                """{"MediaContainer":{"Metadata":[{"Media":[{"Part":[{"Stream":[${if (n in inPlex) """{"streamType":4,"key":"/words/$n","codec":"lrc"}""" else ""}]}]}]}]}}"""
            }
            r.route.startsWith("GET /words/") -> if (wordsBroken) null else "[00:01.00]Plex ${r.requestUrl!!.pathSegments[1]}"
            r.route == "GET /search" -> if (lrclibDown) "<html>" else r.param("track_name")!!.let { if (it in onLrclib) """[{"syncedLyrics":"[00:01.00]LRCLIB $it"}]""" else "[]" }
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
    private fun withLyrics() = Downloads(client, dir, LyricsFinder(client, plex.url)) { d -> lists.getValue(d.key).map { song(it) } }
    private fun Downloads.words(n: Int) = lyrics("$n")?.lyrics?.lines?.joinToString { it.text }
    private fun asked(route: String) = plex.asked.count { it.route.startsWith("GET /$route") }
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

    @Test
    fun lyricsAreSavedWithTheSongsAndGoWithThem() {
        inPlex += "1"
        onLrclib += "Song 2"
        val d = withLyrics()
        d.want(list("900"))
        d.work()
        assertEquals("Plex 1", d.words(1))
        assertEquals("LRCLIB Song 2", d.words(2))
        assertEquals(SavedLyrics(null, online = true), d.lyrics("3"))
        assertEquals("they aren't songs", setOf("1", "2", "3"), d.state.saved.keys)
        // Nothing is looked up again, at the next start neither.
        plex.asked.clear()
        withLyrics().saveLyrics()
        assertEquals(0, plex.asked.size)
        // With no server they're still there.
        plex.close()
        assertEquals("Plex 1", withLyrics().words(1))
        d.remove("PLAYLIST/900")
        assertEquals(listOf("downloads.json"), File(dir, "srv").list()!!.toList())
    }

    @Test
    fun songsDownloadedBeforeGetTheirLyrics() {
        inPlex += "1"
        onLrclib += "Song 2"
        downloads.want(list("900"))
        downloads.work()
        val d = withLyrics()
        assertNull(d.lyrics("1"))
        d.holdOff = { "Waiting for Wi-Fi" }
        d.saveLyrics()
        assertNull(d.lyrics("1"))
        d.holdOff = { "" }
        d.saveLyrics()
        assertEquals("Plex 1, LRCLIB Song 2", "${d.words(1)}, ${d.words(2)}")
        assertEquals("no song is fetched again", 3, fetched())
        // One without is looked up again after a while.
        onLrclib += "Song 3"
        d.saveLyrics()
        assertNull(d.words(3))
        File(dir, "srv/lyrics-3.json").setLastModified(System.currentTimeMillis() - 31L * 24 * 60 * 60 * 1000)
        withLyrics().saveLyrics()
        assertEquals("LRCLIB Song 3", d.words(3))
    }

    @Test
    fun lyricsThatCouldntBeLookedUpAreAnotherTime() {
        lists["900"] = (1..6).toList()
        onLrclib += "Song 2"
        inPlex += "6"
        lrclibDown = true
        val d = withLyrics()
        d.want(list("900"))
        d.work()
        assertEquals("the songs come all the same", 6, d.state.saved.size)
        assertFalse(d.state.items[0].pending)
        assertEquals("it's left alone after a few misses", 3, asked("search"))
        assertNull(d.lyrics("2"))
        assertEquals("Plex 6", d.words(6))
        lrclibDown = false
        d.saveLyrics()
        assertEquals("LRCLIB Song 2", d.words(2))
    }

    @Test
    fun lyricsPlexFailsToSendArentNone() {
        inPlex += "1"
        wordsBroken = true
        val d = withLyrics()
        d.want(list("900"))
        d.work()
        assertNull(d.lyrics("1"))
        wordsBroken = false
        d.saveLyrics()
        assertEquals("Plex 1", d.words(1))
    }

    @Test
    fun aWifiSignInPageDoesntMeanThereAreNone() {
        downloads.want(list("900"))
        downloads.work()
        FakePlex { "<html>Welcome to our Wi-Fi</html>" }.use { portal ->
            Downloads(portal.client(), dir, LyricsFinder(portal.client(), portal.url)) { it.tracks }.saveLyrics()
        }
        assertNull(downloads.lyrics("1"))
    }

    @Test
    fun lrclibIsAskedOnlyWhenTurnedOn() {
        onLrclib += "Song 1"
        client.settings.setLyricsOnline(false)
        val d = withLyrics()
        d.want(list("900"))
        d.work()
        assertEquals(0, asked("search"))
        assertEquals(SavedLyrics(null, online = false), d.lyrics("1"))
        client.settings.setLyricsOnline(true)
        d.saveLyrics()
        assertEquals("LRCLIB Song 1", d.words(1))
    }

    @Test
    fun lyricsThePlayerFindsReplaceTheSavedOnes() {
        fun words(text: String, synced: Boolean = true) = Lyrics(listOf(LyricLine(if (synced) 1000 else null, text)), synced)
        inPlex += "1"
        val d = withLyrics()
        d.want(list("900"))
        d.work()
        d.foundLyrics("1", words("Corrected"), online = false)
        assertEquals("Corrected", d.words(1))
        d.foundLyrics("1", words("Not synced", synced = false), online = true)
        assertEquals("Corrected", d.words(1))
        d.foundLyrics("77", words("Not downloaded"), online = false)
        assertNull(d.lyrics("77"))
    }
}
