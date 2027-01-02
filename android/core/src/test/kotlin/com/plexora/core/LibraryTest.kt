package com.plexora.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class LibraryTest {
    private fun list(items: List<String>, total: Int = items.size) =
        """{"MediaContainer":{"totalSize":$total,"Metadata":[${items.joinToString(",")}]}}"""

    @Test
    fun readsAlbumsAPageAtATimeAndKeepsThem() = FakePlex { r ->
        val start = r.param("X-Plex-Container-Start")!!.toInt()
        if (r.route != "GET /library/sections/1/albums") null
        else list((start until minOf(start + 500, 620)).map { """{"ratingKey":"$it","title":"T$it","parentTitle":"${if (it % 2 == 0) "beta" else "Alpha"}","year":2000,"leafCount":9}""" }, 620)
    }.use { plex ->
        val file = File(tempDir(), "albums.json")
        val c = plex.client()
        assertNull(Library(c, file).savedAlbums())
        val albums = Library(c, file).refreshAlbums()
        assertEquals(620, albums.size)
        assertEquals("Alpha", albums.first().artist)
        assertEquals(2, plex.asked.size)
        assertEquals(albums, Library(c, file).savedAlbums())
        c.settings.update { it.copy(sectionKey = "2") }
        assertNull(Library(c, file).savedAlbums())
    }

    @Test
    fun readsASong() = FakePlex {
        list(listOf("""{"ratingKey":"7","title":"Song","grandparentTitle":"Various","originalTitle":"Singer","parentTitle":"Album","parentRatingKey":"3",
            "index":2,"parentIndex":1,"duration":61000,"userRating":7.0,"parentThumb":"/t","Media":[{"audioCodec":"FLAC","container":"flac","audioChannels":2,
            "Part":[{"key":"/library/parts/1/f.flac","Stream":[{"streamType":2,"samplingRate":96000,"bitDepth":24}]}]}]}"""))
    }.use { plex ->
        val t = Library(plex.client(), File(tempDir(), "a")).albumTracks("3").single()
        assertEquals("Singer", t.artist)
        assertEquals(61000, t.durationMs)
        assertEquals(7, t.rating)
        assertEquals("flac", t.codec)
        assertEquals(96000, t.sampleRate)
        assertEquals(24, t.bitDepth)
        assertEquals("/t", t.thumb)
    }

    @Test
    fun picksTheTopSongs() {
        fun s(vararg f: Pair<String, Any>) = json.parseToJsonElement(f.joinToString(",", "{", "}") { (k, v) -> "\"$k\":" + if (v is String) "\"$v\"" else "$v" })
        val a = s("title" to "Hit", "ratingCount" to 90)
        val b = s("title" to "hit ", "ratingCount" to 80)
        val c = s("title" to "Other", "ratingCount" to 5, "viewCount" to 50)
        assertEquals(TopBy.POPULAR to listOf("Hit", "Other"), topSongs(listOf(c, b, a), 5).let { it.first to it.second.map(Track::title) })
        val d = s("title" to "Mine", "viewCount" to 3)
        val e = s("title" to "Loved", "userRating" to 10)
        assertEquals(TopBy.PLAYED to listOf("Mine", "Loved"), topSongs(listOf(e, d), 5).let { it.first to it.second.map(Track::title) })
        assertEquals(TopBy.NEWEST, topSongs(listOf(s("title" to "x")), 5).first)
    }

    /** A playlist whose entries are numbered as Plex numbers them. */
    private class Playlist(vararg songs: Int) {
        val entries = songs.mapIndexed { i, k -> k to 100 + i }.toMutableList()
        private var next = 500
        val plex = FakePlex { r ->
            val path = r.requestUrl!!.pathSegments
            when {
                r.route == "GET /identity" -> """{"MediaContainer":{"machineIdentifier":"srv"}}"""
                r.route == "GET /playlists/9/items" ->
                    """{"MediaContainer":{"Metadata":[${entries.joinToString(",") { """{"ratingKey":"${it.first}","playlistItemID":${it.second}}""" }}]}}"""
                r.route == "PUT /playlists/9/items" -> "".also {
                    r.param("uri")!!.substringAfterLast('/').split(',').forEach { entries += it.toInt() to next++ }
                }
                r.method == "DELETE" && path.size == 4 -> "".also { entries.removeAll { it.second == path[3].toInt() } }
                r.method == "PUT" && path.last() == "move" -> "".also {
                    val e = entries.first { it.second == path[3].toInt() }
                    entries.remove(e)
                    val after = r.param("after")
                    entries.add(if (after == null) 0 else entries.indexOfFirst { it.second == after.toInt() } + 1, e)
                }
                else -> null
            }
        }
        val songs get() = entries.map { it.first }
    }

    @Test
    fun takesSongsOutAndPutsThemBack() {
        val p = Playlist(1, 2, 3, 2, 5)
        p.plex.use {
            val lists = Playlists(it.client())
            for (out in listOf(listOf(1), listOf(0), listOf(4), listOf(0, 1, 3), listOf(0, 1, 2, 3, 4))) {
                val was = lists.tracks("9")
                assertEquals(out.size, lists.remove("9", out.map(was::get)).size)
                assertEquals(was.filterIndexed { i, _ -> i !in out }.map { t -> t.key.toInt() }, p.songs)
                lists.putBack("9", was, out.map(was::get))
                assertEquals(listOf(1, 2, 3, 2, 5), p.songs)
            }
        }
    }

    @Test
    fun addsOnlySongsItDoesntHave() {
        val p = Playlist(1, 2)
        p.plex.use {
            assertEquals(401, Playlists(it.client()).add("9", listOf("2", "7", "7") + (1000 until 1400).map(Int::toString)))
            assertEquals(listOf(1, 2, 7) + (1000 until 1400), p.songs)
        }
    }

    @Test
    fun neverSendsAnOddKey() = FakePlex { "" }.use {
        val lists = Playlists(it.client())
        assertThrows(PlexException::class.java) { lists.remove("9", "") }
        assertThrows(PlexException::class.java) { lists.delete("") }
        assertThrows(PlexException::class.java) { lists.delete("9/items") }
        assertEquals(0, it.asked.size)
    }

    @Test
    fun hidesTheWishlistsPlaylist() = FakePlex {
        list(listOf("""{"ratingKey":"1","title":"Plexora Wishlist","summary":"x plexora-wish:1:abc"}""", """{"ratingKey":"2","title":"Mine","leafCount":3,"smart":true,"composite":"/c"}"""))
    }.use {
        val p = Playlists(it.client()).all().single()
        assertEquals("Mine", p.title)
        assertEquals(true, p.smart)
        assertEquals("/c", p.thumb)
    }

    @Test
    fun keepsThePlaylistsForWhenPlexIsAway() {
        var up = true
        FakePlex { r ->
            if (!up) null
            else if (r.method == "DELETE") ""
            else list(listOf("""{"ratingKey":"1","title":"Mine","leafCount":3,"composite":"/c"}""", """{"ratingKey":"2","title":"Other"}"""))
        }.use {
            val file = File(tempDir(), "playlists.json")
            val c = it.client()
            assertNull(Playlists(c, file).saved())
            val all = Playlists(c, file).all()
            up = false
            assertThrows(java.io.IOException::class.java) { Playlists(c, file).all() }
            assertEquals(all, Playlists(c, file).saved())
            up = true
            Playlists(c, file).delete("2")
            assertEquals(all.take(1), Playlists(c, file).saved())
            c.settings.update { s -> s.copy(serverId = "another") }
            assertNull(Playlists(c, file).saved())
            Playlists(c, file).forget()
            assertTrue(!file.exists())
        }
    }

    @Test
    fun keepsTheSongsForWhenPlexIsAway() {
        var up = true
        var none = false
        FakePlex { r ->
            if (!up) null
            else if (none) list(emptyList())
            else list(listOf("""{"ratingKey":"1","title":"Undertow","grandparentTitle":"Mara Quill","userRating":8,"viewCount":3}""", """{"ratingKey":"2","title":"Ferry"}"""))
        }.use {
            val dir = tempDir()
            val c = it.client()
            fun again() = Library(c, File(dir, "albums.json"), File(dir, "songs.json"))
            assertNull(again().savedSongs())
            val all = again().songs()
            up = false
            assertThrows(java.io.IOException::class.java) { again().songs() }
            assertEquals(all, again().savedSongs())
            assertEquals(8, all[0].rating)
            // An answer without any leaves them be.
            up = true
            none = true
            again().songs()
            assertEquals(all, again().savedSongs())
            c.settings.update { s -> s.copy(sectionKey = "another") }
            assertNull(again().savedSongs())
            again().forgetSongs()
            assertTrue(!File(dir, "songs.json").exists())
            File(dir, "songs.json").writeText("{broken")
            assertNull(again().savedSongs())
        }
    }

    @Test
    fun smartRulesBecomePlexsFilters() {
        val r = SmartRules(4, Genre("12", "Pop"), 1990, 1999, PlayedRule.IDLE, 90, 30, SmartOrder.OLDEST, limit = 50)
        assertEquals(
            "/library/sections/3/all?type=10&sort=lastViewedAt%3Aasc&userRating>>=7&album.genre=12&album.year>>=1989&album.year<<=2000&push=1&lastViewedAt<<=-90d&or=1&viewCount=0&pop=1&addedAt>>=-30d&limit=50",
            r.address("3"),
        )
        assertEquals("Pop, 1990 to 1999, 4 stars and up, Not played lately, Added lately", r.name)
        assertEquals("/library/sections/3/all?type=10&sort=random", SmartRules(limit = 0).address("3"))
        assertThrows(PlexException::class.java) { SmartRules(fromYear = 2001, toYear = 1999).address("3") }
    }

    /** As Plex 1.43 gives an address back. */
    private fun kept(at: String) = "library://x/directory/" + java.net.URLEncoder.encode(at, "UTF-8").replace("+", "%20").replace(".", "%2E")

    @Test
    fun rulesAreReadBack() {
        listOf(
            SmartRules(4, Genre("12", ""), 1990, 1999, PlayedRule.IDLE, 90, 30, SmartOrder.OLDEST, limit = 50),
            SmartRules(limit = 0),
            SmartRules(stars = 1, played = PlayedRule.NEVER, order = SmartOrder.RATING),
            SmartRules(played = PlayedRule.LATELY, playedNumber = 7, order = SmartOrder.PLAYS),
            SmartRules(played = PlayedRule.OFTEN, playedNumber = 10, order = SmartOrder.ADDED),
            SmartRules(ownOrder = "artist.titleSort:desc,album.year"),
            SmartRules(ownOrder = ""),
        ).forEach { assertEquals("3" to it, SmartRules.read(kept(it.address("3")))) }
        // As other apps write them: with "track.", "and" and a group around it all.
        val theirs = "/library/sections/3/all?type=10&sort=titleSort&push=1&track.userRating>>=7&and=1&push=1&track.lastViewedAt<<=-90d&or=1&track.viewCount=0&pop=1&pop=1"
        val r = SmartRules(4, played = PlayedRule.IDLE, playedNumber = 90, ownOrder = "titleSort", limit = 0)
        assertEquals("3" to r, SmartRules.read(kept(theirs)))
        assertEquals("3" to r, SmartRules.read("server://abc/com.plexapp.plugins.library$theirs"))
    }

    @Test
    fun rulesItCantShowAreRefused() {
        listOf(
            "type=9", "type=10&artist.id=5", "type=10&userRating>>=6", "type=10&userRating=8", "type=10&album.genre=4,5", "type=10&album.genre=4&album.genre=5",
            "type=10&addedAt>>=-3mon", "type=10&lastViewedAt<<=-90d", "type=10&viewCount=0&viewCount>>=4", "type=10&push=1&userRating>>=7&or=1&addedAt>>=-30d&pop=1",
            "type=10&push=1&lastViewedAt<<=-90d&or=1&viewCount=0&pop=1&or=1&userRating>>=7", "type=10&push=1&userRating>>=7&pop=1&push=1&addedAt>>=-30d&pop=1",
        ).forEach { assertEquals(it, null, SmartRules.read(kept("/library/sections/3/all?$it"))) }
        assertEquals(null, SmartRules.read(""))
    }

    @Test
    fun aSmartPlaylistGetsOtherRules() = FakePlex {
        when (it.route) {
            "GET /playlists/77" -> list(listOf("""{"content":"${kept("/library/sections/1/all?type=10&sort=random&userRating>>=9&album.genre=7&limit=25")}"}"""))
            "GET /playlists/78" -> list(listOf("""{"content":"${kept("/library/sections/2/all?type=10")}"}"""))
            "GET /library/sections/1/genre" -> """{"MediaContainer":{"Directory":[{"key":"7","title":"Folk"}]}}"""
            "GET /identity" -> """{"MediaContainer":{"machineIdentifier":"abc"}}"""
            "PUT /playlists/77/items" -> "{}"
            else -> null
        }
    }.use {
        val lists = Playlists(it.client())
        val r = lists.smartRules("77")
        assertEquals("Folk, 5 stars", r.name)
        assertThrows(PlexException::class.java) { lists.smartRules("78") }
        lists.changeSmart("77", r.copy(stars = 4))
        assertEquals("server://abc/com.plexapp.plugins.library/library/sections/1/all?type=10&sort=random&userRating>>=7&album.genre=7&limit=25", it.asked.last().param("uri"))
    }

    @Test
    fun countsAndMakesASmartPlaylist() = FakePlex {
        when (it.route) {
            "GET /library/sections/1/all" -> """{"MediaContainer":{"size":0,"totalSize":142}}"""
            "GET /identity" -> """{"MediaContainer":{"machineIdentifier":"abc"}}"""
            "POST /playlists" -> list(listOf("""{"ratingKey":"77"}"""))
            else -> null
        }
    }.use {
        val lists = Playlists(it.client())
        val r = SmartRules(stars = 5, played = PlayedRule.OFTEN, playedNumber = 10, limit = 25)
        assertEquals(142, lists.smartCount(r))
        assertThrows(PlexException::class.java) { lists.createSmart(" ", r) }
        assertEquals("77", lists.createSmart("Best", r))
        assertEquals("server://abc/com.plexapp.plugins.library/library/sections/1/all?type=10&sort=random&userRating>>=9&viewCount>>=9&limit=25", it.asked.last().param("uri"))
        assertEquals("1", it.asked.last().param("smart"))
    }
}
