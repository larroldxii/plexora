package com.plexora.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class ArtworkTest {
    private fun art(plex: FakePlex) = Artwork(plex.client(), "1") { plex.url + "/" + it.substringAfter("://") }

    @Test
    fun usesAPictureOfPlexs() {
        val changed = AtomicInteger()
        FakePlex { r ->
            when (r.route) {
                "GET /library/metadata/201/posters" -> """{"MediaContainer":{"Metadata":[
                    {"ratingKey":"upload://posters/ab","thumb":"/library/metadata/201/file?url=x","selected":true},
                    {"ratingKey":"https://example.com/a.jpg","thumb":"https://example.com/a.jpg","selected":false},{"ratingKey":"","thumb":"/x"}]}}"""
                "GET /library/metadata/201" -> """{"MediaContainer":{"Metadata":[{"thumb":"/t/${changed.get()}"}]}}"""
                "PUT /library/metadata/201/poster" -> "".also { changed.incrementAndGet() }
                "PUT /library/sections/1/all" -> ""
                else -> null
            }
        }.use {
            val choices = art(it).inPlex("201")
            assertEquals(listOf("Added by you" to true, "Plex" to false), choices.map { c -> c.from to c.on })
            assertEquals("/t/1", art(it).use(ArtKind.ALBUM, "201", choices[1]))
            val put = it.asked.filter { r -> r.method == "PUT" }
            assertEquals("https://example.com/a.jpg", put[0].param("url"))
            assertEquals(listOf("9", "201", "1"), listOf("type", "id", "thumb.locked").map(put[1]::param))
        }
    }

    @Test
    fun sendsAPictureOfOnesOwn() = FakePlex { r ->
        when (r.route) {
            "POST /library/metadata/77/posters" -> ""
            "GET /library/metadata/77" -> """{"MediaContainer":{"Metadata":[{"composite":"/c"}]}}"""
            else -> null
        }
    }.use {
        assertEquals("/c", art(it).send(ArtKind.PLAYLIST, "77", byteArrayOf(1, 2, 3)))
        val sent = it.asked.first { r -> r.method == "POST" }
        assertEquals("image/jpeg", sent.getHeader("Content-Type"))
        assertEquals(3, sent.body.size)
        assertTrue(it.asked.none { r -> r.method == "PUT" })
        assertThrows(PlexException::class.java) { art(it).send(ArtKind.ALBUM, "78", ByteArray(1)) }
        Unit
    }

    @Test
    fun looksOnline() = FakePlex { r ->
        when (r.requestUrl!!.encodedPath) {
            "/api.deezer.com/search/artist" -> """{"data":[{"name":"Mara Quill","picture_xl":"http://x/1","picture_medium":"http://x/m"},{"name":"Mara","picture_xl":"http://x/artist//2"},{"name":"Else","picture_xl":"http://x/3"}]}"""
            "/itunes.apple.com/search" -> """{"results":[{"artworkUrl100":"https://a/z/100x100bb.jpg","collectionName":"Al","artistName":"Ar"},{"artworkUrl100":""}]}"""
            "/musicbrainz.org/ws/2/release/" -> """{"releases":[{"id":"r1","score":100,"title":"Al","date":"2001-02-03","country":"GB"},{"id":"r2","score":20}]}"""
            "/commons.wikimedia.org/w/api.php" -> """{"query":{"pages":{"5":{"index":2,"title":"File:B b.jpg","imageinfo":[{"width":900,"height":900,"mime":"image/png","thumburl":"https://w/330px-b","url":"https://w/b"}]},
                "6":{"index":1,"title":"File:A_a.jpg","imageinfo":[{"width":4000,"height":3000,"mime":"image/jpeg","thumburl":"https://w/330px-a","url":"https://w/a"}]}}}}"""
            else -> null
        }
    }.use {
        val a = art(it)
        assertEquals(listOf("Mara Quill"), a.search(ArtKind.ARTIST, ArtSource.DEEZER, "mara quill").map { c -> c.name })
        assertEquals("https://a/z/3000x3000bb.jpg", a.search(ArtKind.ALBUM, ArtSource.APPLE, "al").single().id)
        assertEquals("2001, GB", a.search(ArtKind.ALBUM, ArtSource.MUSICBRAINZ, "x", "Ar", "Al (Deluxe)").single().about)
        assertEquals("release:\"Al\" AND artist:\"Ar\"", it.asked.last().param("query"))
        assertEquals(listOf("https://w/1920px-a", "https://w/b"), a.search(ArtKind.ARTIST, ArtSource.WIKIMEDIA, "x").map { c -> c.id })
        assertThrows(PlexException::class.java) { a.search(ArtKind.ALBUM, ArtSource.DEEZER, " ") }
        // Nothing of the user's goes to these sites.
        assertTrue(it.asked.none { r -> r.headers.names().any { h -> h.startsWith("X-Plex") } })
    }

    @Test
    fun matchesTitlesAndArtists() {
        assertEquals("X", baseTitle("X (Deluxe) [Remastered]"))
        assertEquals("Album", baseTitle("Album - EP"))
        assertEquals("(Untitled)", baseTitle("(Untitled)"))
        assertTrue(sameArtist("AC/DC", "AC-DC"))
        assertTrue(sameArtist("Artist", "Artist feat. Someone"))
        assertFalse(sameArtist("Air", "Fairport Convention"))
        assertFalse(sameArtist("", "Anyone"))
    }
}
