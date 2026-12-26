package com.plexora.core

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class LinksTest {
    private fun song(title: String, artist: String, album: String = "", seconds: Double = 0.0) = Music(false, title, artist, album, seconds)
    private fun hit(title: String, artist: String, album: String = "", seconds: Double = 0.0) = Hit(Music(false, title, artist, album, seconds, url = "https://x/$title/$album"))

    @Test
    fun otherVersionsAreNotTheSong() {
        val hits = listOf(
            hit("Breezeblocks (Live)", "alt-J", "Artists Den One (Live)", 226.0),
            hit("Breezeblocks (iTunes Session)", "alt-J", "iTunes Session", 226.0),
            hit("Breezeblocks (Tinlicker Remix)", "alt-J", "Remixes", 227.0),
            hit("Breezeblocks", "Tribute to alt-J", "Covers", 227.0),
        )
        assertNull(pick(song("Breezeblocks", "alt-J", "An Awesome Wave", 227.0), hits))
        // …but a live one is found as the live one.
        assertEquals(hits[0].music.url, pick(song("Breezeblocks (Live)", "alt-J", "", 226.0), hits))
    }

    @Test
    fun theRadioEditIsTooShort() {
        val full = song("Get Lucky", "Daft Punk", "Random Access Memories", 369.0)
        val edits = listOf(
            hit("Get Lucky (Radio Edit - feat. Pharrell Williams and Nile Rodgers)", "Daft Punk", "Get Lucky", 248.0),
            hit("Get Lucky", "Daft Punk, Pharrell Williams & Nile Rodgers", "Get Lucky - Single", 248.0),
        )
        val album = hit("Get Lucky (feat. Pharrell Williams and Nile Rodgers)", "Daft Punk", "Random Access Memories", 369.0)
        assertNull(pick(full, edits))
        assertEquals(album.music.url, pick(full, edits + album))
    }

    @Test
    fun theSameAlbumFirstAndLooseNames() {
        val best = hit("Mr. Brightside - Remastered 2011", "The Killers", "Hot Fuss (Deluxe)", 224.0)
        assertEquals(best.music.url, pick(song("Mr. Brightside", "The Killers", "Hot Fuss", 222.0), listOf(hit("Mr Brightside", "Killers", "Direct Hits", 222.0), best)))
        assertNull(pick(song("Take On Me", "a-ha", "", 225.0), listOf(hit("Take On Me", "Omaha Band", "", 225.0))))
        assertTrue(version("Live Forever").isEmpty() && version("Song (Album Version)").isEmpty())
        // Songs whose names have no letters are told apart.
        assertNull(pick(song("???", "!!!"), listOf(hit("...", "!!!"))))
    }

    @Test
    fun albumsAreNotTheirSingles() {
        fun h(title: String, songs: Int) = Hit(Music(true, title, "Daft Punk", songs = songs, url = "https://x/$title"))
        val want = Music(true, "Random Access Memories", "Daft Punk", songs = 13)
        val hits = listOf(h("Random Access Memories - Single", 1), h("Random Access Memories (10th Anniversary Edition)", 22), h("Random Access Memories", 13))
        assertEquals(hits[2].music.url, pick(want, hits))
        assertNull(pick(want, hits.take(1)))
        assertNull(pick(want.copy(artist = "Someone"), hits))
    }

    @Test
    fun linksSayWhatTheyAreOf() {
        fun id(l: String) = Service.of(l)?.let { s -> point(s, l.toHttpUrl())?.let { "${s.name} ${it.kind} ${it.id}" } }.orEmpty()
        assertEquals("SPOTIFY track 69kOkLUC", id("https://open.spotify.com/intl-de/track/69kOkLUC?si=abc"))
        assertEquals("SPOTIFY album 4m2880", id("https://open.spotify.com/album/4m2880"))
        assertEquals("APPLE track 617154366", id("https://music.apple.com/us/album/get-lucky/617154241?i=617154366"))
        assertEquals("APPLE album 558262493", id("https://music.apple.com/gb/album/an-awesome-wave/558262493"))
        assertEquals("APPLE track 617154366", id("https://music.apple.com/us/song/get-lucky/617154366"))
        assertEquals("DEEZER track 67238735", id("https://www.deezer.com/en/track/67238735"))
        assertEquals("YOUTUBE track 5NV6Rdv1a3I", id("https://music.youtube.com/watch?v=5NV6Rdv1a3I&si=x"))
        assertEquals("YOUTUBE track 5NV6Rdv1a3I", id("https://youtu.be/5NV6Rdv1a3I?t=3"))
        assertEquals("TIDAL track 20115564", id("https://tidal.com/browse/track/20115564/u"))
        assertEquals("APPLE playlist pl.f4d1-x", id("https://music.apple.com/us/playlist/todays-hits/pl.f4d1-x"))
        assertEquals("DEEZER playlist 3155776842", id("https://www.deezer.com/en/playlist/3155776842"))
        for (no in listOf("https://open.spotify.com/artist/37i9", "https://evil.example/track/1", "https://open.spotify.com.evil.example/track/1", "https://music.amazon.com/albums/B00")) {
            assertEquals(no, "", id(no))
        }
    }

    @Test
    fun videosNameTheirSongs() {
        fun of(title: String, channel: String) = videoSong(title, channel).let { it.title to it.artist }
        assertEquals("Get Lucky" to "Daft Punk", of("Daft Punk - Get Lucky (Official Audio) ft. Pharrell Williams, Nile Rodgers", "DaftPunkVEVO"))
        assertEquals("Breezeblocks" to "alt-J", of("Breezeblocks", "alt-J - Topic"))
        assertEquals("Song (Live)" to "Band", of("Band - Song (Live)", "x"))
    }

    // ---------- with a library and the services ----------

    private fun row(key: Int, title: String, artist: String, album: String, seconds: Int) =
        """{"ratingKey":"$key","title":"$title","grandparentTitle":"$artist","parentTitle":"$album","duration":${seconds * 1000}}"""

    private fun plex(site: (String, String?) -> String?) = FakePlex { r ->
        when (val p = r.requestUrl!!.encodedPath) {
            "/library/sections/1/all" -> """{"MediaContainer":{"totalSize":3,"Metadata":[${row(1, "Get Lucky", "Daft Punk", "Hits", 367)},
                ${row(2, "Get Lucky", "Daft Punk", "Random Access Memories", 369)},${row(3, "Get Lucky (Radio Edit)", "Daft Punk", "Get Lucky", 248)}]}}"""
            "/library/sections/1/albums" -> """{"MediaContainer":{"totalSize":1,"Metadata":[{"ratingKey":"9","title":"Random Access Memories","parentTitle":"Daft Punk","leafCount":13}]}}"""
            else -> site(p, r.param("q"))
        }
    }

    private fun links(plex: FakePlex) = plex.client().let { Links(plex.online(it), Library(it, File(tempDir(), "albums.json"))) }

    @Test
    fun aSpotifyLinkIsFoundInTheLibrary() = plex { p, _ ->
        if (p != "/open.spotify.com/embed/track/69k") null
        else """<script>{"props":{"entity":{"name":"Get Lucky (feat. \"P\" {W})","artists":[{"name":"Daft Punk"},{"name":"Pharrell Williams"}],"duration":369000,"visualIdentity":{"image":[{"url":"https://i/1"}]}},"x":1}}</script>"""
    }.use {
        val x = links(it).open("Listen to this! https://open.spotify.com/track/69k?si=1.") as Linked.One
        assertEquals(listOf("1", "2"), x.songs.map { s -> s.key }.sorted())
        assertEquals(listOf("3"), x.others.map { s -> s.key })
        assertEquals("9", x.by?.key)
        assertEquals("https://i/1", x.what.cover)
    }

    @Test
    fun playlistsAreMatchedSongBySong() = plex { p, _ ->
        when (p) {
            "/api.deezer.com/playlist/5" -> """{"title":"Mix","creator":{"name":"Jo"},"nb_tracks":2}"""
            "/api.deezer.com/playlist/5/tracks" -> """{"data":[{"title":"Get Lucky","artist":{"name":"Daft Punk"},"album":{"title":"Random Access Memories"},"duration":369},{"title":"Else","artist":{"name":"Nobody"}}]}"""
            else -> null
        }
    }.use {
        val x = links(it).open("https://www.deezer.com/en/playlist/5") as Linked.Songs
        assertEquals(listOf("2", null), x.songs.map { s -> s.second?.key })
        assertEquals("Mix" to 2, x.title to x.total)
    }

    @Test
    fun searchesSayWhatIsHereAndFallBack() = plex { p, _ ->
        when (p) {
            "/api.deezer.com/search/album" -> """{"error":{"message":"Quota"}}"""
            "/itunes.apple.com/search" -> """{"results":[{"collectionName":"Random Access Memories","artistName":"Daft Punk","trackCount":13,"artworkUrl100":"https://a/100x100bb.jpg"},{"collectionName":"New","artistName":"B"}]}"""
            else -> null
        }
    }.use {
        val found = links(it).search("random").filter { f -> f.first.isAlbum }
        assertEquals(listOf(true, false), found.map { f -> f.second.there })
        assertEquals("https://a/300x300bb.jpg", found[0].first.cover)
        assertEquals("https://www.deezer.com/search/A%20B%20It%27s", Service.DEEZER.search(Music(false, "It’s", "A B")))
        assertThrows(PlexException::class.java) { links(it).open("no link here") }
        // Nothing of the user's goes to these sites.
        assertTrue(it.asked.filter { r -> "apple" in r.path!! || "deezer" in r.path!! }.none { r -> r.headers.names().any { h -> h.startsWith("X-Plex") } })
    }
}
