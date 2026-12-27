package com.plexora.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class MusicMenuTest {
    private fun list(items: List<String>) = """{"MediaContainer":{"totalSize":${items.size},"Metadata":[${items.joinToString(",")}]}}"""

    private fun album(key: Int, title: String, artist: String, artistKey: Int) =
        """{"ratingKey":"$key","title":"$title","parentTitle":"$artist","parentRatingKey":"$artistKey","year":${1900 + key},"addedAt":$key,"leafCount":3,"thumb":"/a/$key"}"""

    private fun song(key: Int, title: String, n: Int, album: Int, artist: String, artistKey: Int) =
        """{"ratingKey":"$key","title":"$title","index":$n,"parentIndex":1,"parentRatingKey":"$album","grandparentTitle":"$artist","grandparentRatingKey":"$artistKey",
            "Media":[{"audioCodec":"flac","container":"flac","Part":[{"key":"/library/parts/$key/file.flac"}]}]}"""

    private val songs = listOf(
        song(1, "Blue Hour", 1, 10, "Juno Field", 50), song(2, "Undertow", 2, 10, "Juno Field", 50), song(3, "My Way Home", 3, 10, "Juno Field", 50),
        song(4, "Undertow", 1, 11, "The Pylons", 51), song(5, "Cold Tea", 2, 11, "The Pylons", 51),
    )

    private fun plex(albums: List<String> = listOf(album(10, "Small Hours", "Juno Field", 50), album(11, "Night Bus", "The Pylons", 51))) = FakePlex { r ->
        when (r.requestUrl!!.encodedPath) {
            "/library/sections/1/albums" -> list(albums)
            "/library/sections/1/all" -> list(songs)
            "/playlists" -> list(listOf("""{"ratingKey":"900","title":"Late drive","leafCount":3}""", """{"ratingKey":"901","title":"Empty","leafCount":0}""", """{"ratingKey":"902","title":"Running","leafCount":1}"""))
            "/playlists/900/items" -> list(listOf(songs[4], songs[0], songs[4]))
            "/library/metadata/10/children" -> list(songs.take(3))
            "/library/metadata/11/children" -> list(songs.drop(3))
            "/library/metadata/51/allLeaves" -> list(songs.drop(3))
            "/library/parts/5/file.flac" -> "sound"
            else -> null
        }
    }

    private lateinit var library: Library
    private lateinit var downloads: Downloads
    private lateinit var kept: KeptStore

    private fun menu(server: FakePlex): MusicMenu {
        val c = server.client()
        val dir = tempDir()
        library = Library(c, File(dir, "albums.json"))
        val playlists = Playlists(c)
        downloads = Downloads(c, File(dir, "downloads")) { playlists.tracks(it.key) }
        kept = KeptStore(File(dir, "kept.json"))
        return MusicMenu(library, playlists, downloads, Mixes(c, library, File(dir, "mixes.json")), PlayedLately(File(dir, "played.json")) { "srv" }, kept)
    }

    private fun Picked.keys() = songs.map { it.key }

    @Test
    fun aSongInAListPlaysTheListFromThere() = plex().use { server ->
        val m = menu(server)
        val lines = m.open("playlist/900")
        assertEquals(listOf("Shuffle", "Cold Tea", "Blue Hour", "Cold Tea"), lines.map { it.title })
        // The second time the song is in it, and not the first.
        val p = m.pick(lines[3].id)
        assertEquals(listOf("5", "1", "5"), p.keys())
        assertEquals(2, p.start)
        assertTrue(m.pick(lines[0].id).shuffle)
        // The list has changed since it was shown.
        assertEquals(1, m.pick("playlist/900/0/1").start)
        assertThrows(PlexException::class.java) { m.pick("playlist/900/0/77") }
        // The app was closed since: a line's id is enough.
        assertEquals(1, menu(server).pick("playlist/900/1/1").start)
    }

    @Test
    fun menusOfPlaylistsAlbumsAndArtists() = plex().use { server ->
        val m = menu(server)
        assertEquals(listOf("Late drive", "Running"), m.open("playlists").map { it.title })
        kept.keep(favourites = Favourites(pl = listOf("902")))
        assertEquals(listOf("Running" to "Favourites", "Late drive" to "All playlists"), m.open("playlists").map { it.title to it.group })
        assertEquals(listOf("Night Bus", "Small Hours"), m.open("albums").map { it.title })
        val artists = m.open("artists")
        assertEquals(listOf("Juno Field", "The Pylons"), artists.map { it.title })
        val pylons = m.open(artists[1].id)
        assertEquals(listOf("Shuffle", "Night Bus"), pylons.map { it.title })
        assertEquals(listOf("4", "5"), m.pick(pylons[0].id).keys())
        kept.keep(pins = listOf(Pinned("playlist", "900", "Late drive"), Pinned("album", "plex:11", "Night Bus"), Pinned("artist", "Juno Field", "Juno Field")))
        val home = m.open("home")
        assertEquals(listOf("Late drive", "Night Bus", "Juno Field"), home.filter { it.group == "Pinned" }.map { it.title })
        assertEquals(listOf("Night Bus", "Small Hours"), home.filter { it.group == "Recently added" }.map { it.title })
        assertEquals(5, m.pick(home[0].id).songs.size)
    }

    @Test
    fun aLongListIsSplitByLetter() = plex(List(320) { album(1000 + it, "S%03d".format(it), "A", 1) } + album(1, "Élan", "A", 1) + album(2, "99", "A", 1)).use { server ->
        val m = menu(server)
        val letters = m.open("albums")
        assertEquals(setOf("#", "E", "S"), letters.map { it.title }.toSet())
        assertEquals(listOf("99"), m.open(letters.first { it.title == "#" }.id).map { it.title })
        val s = m.open(letters.first { it.title == "S" }.id)
        assertEquals(listOf("S000 – S299", "S300 – S319"), s.map { it.title })
        assertEquals(320, s.sumOf { m.open(it.id).size })
        assertTrue(s.all { it.folder })
    }

    @Test
    fun askedForOutLoud() = plex().use { server ->
        val m = menu(server)
        fun said(words: String) = m.find(Asked(words))
        assertEquals(listOf("5", "1", "5"), said("my late drive playlist")!!.keys())
        assertEquals(listOf("4", "5"), said("pylons")!!.keys())
        assertEquals(listOf("1", "2", "3"), said("Small Hours by Juno Field")!!.keys())
        said("Undertow by The Pylons")!!.let { assertEquals("4", it.songs[it.start].key) }
        said("my way home")!!.let { assertEquals("3", it.songs[it.start].key) }
        m.find(Asked("cold tea the pylons", artist = "The Pylons", song = "Cold Tea"))!!.let { assertEquals("5", it.songs[it.start].key) }
        assertNull(said("Something else"))
        assertEquals(5, said("")!!.songs.size)
        assertEquals(listOf("Undertow", "Undertow"), m.search("under").map { it.title })
    }

    @Test
    fun downloadsAreThereWithoutTheServer() {
        val server = plex()
        val m = menu(server)
        library.refreshAlbums()
        // Cold Tea is saved (it's in there twice); the other song of the playlist can't be.
        downloads.want(Download(DownloadKind.PLAYLIST, "900", "Late drive"))
        downloads.work()
        assertEquals(setOf("5"), downloads.state.saved.keys)
        server.close()
        assertEquals("Downloads", m.open("home").single { it.id == "downloads" }.title)
        assertEquals(listOf("Late drive" to "2 songs"), m.open("playlists").map { it.title to it.about })
        assertEquals(listOf("Shuffle", "Cold Tea", "Cold Tea"), m.open("playlist/900").map { it.title })
        assertEquals(listOf("5"), m.pick("downloads/shuffle").keys())
        assertEquals(listOf("5", "5"), m.find(Asked("late drive"))!!.keys())
        assertEquals(2, m.open("albums").size)
        assertThrows(NoServerException::class.java) { m.open("album/10") }
    }
}
