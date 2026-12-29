package com.plexora.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

class DuplicatesTest {
    private fun copy(n: Int, title: String, artist: String, album: String, codec: String, bitrate: Int, ms: Long = 180_000, file: String = "/m/$n.$codec") =
        SongCopy(CopyId("$n", "$n", file), Track(key = "$n", title = title, artist = artist, albumKey = album, codec = codec, bitrate = bitrate, durationMs = ms))

    @Test
    fun titlesThatAreTheSameRecording() {
        for ((a, b) in listOf(
            "Love" to "LOVE!", "Love" to "Love (feat. Someone)", "Love" to "Love [Remastered 2011]", "Love" to "Love - 2011 Remaster", "Love" to "Love feat. Someone",
            "Love" to "Love (Explicit)", "Love" to "Love (Album Version)", "Love (Live)" to "Love - Live", "Love (Live) (2009 Remaster)" to "Love [Live]",
        )) assertEquals("$a / $b", titleKey(a), titleKey(b))
        for ((a, b) in listOf(
            "Love" to "Love (Live)", "Love" to "Love (Live, Remastered)", "Love, Pt. 1" to "Love, Pt. 2", "Love (Part 1)" to "Love (Part 2)", "Love" to "Love (Acoustic)", "Love" to "Love (Clean)",
            "Love" to "Love (Taylor's Version)", "1999" to "Love (1999)", "Love" to "Love (1999)", "???" to "!!!", "Love" to "Love - Someone Remix", "Love" to "Love Ⅱ", "Love" to "Love²",
        )) assertNotEquals("$a / $b", titleKey(a), titleKey(b))
    }

    @Test
    fun findsCopiesByArtistTitleAndLength() {
        val found = duplicatesIn(
            listOf(
                copy(1, "River", "Nova", "a", "mp3", 320, 200_000),
                copy(2, "River (Remastered)", "Nova feat. Echo", "b", "flac", 900, 201_500),
                copy(3, "River", "Nova", "c", "flac", 900, 260_000), // another length
                copy(4, "River", "Someone Else", "d", "flac", 900, 200_000),
                copy(5, "Alone", "The Nova", "a", "mp3", 128),
                copy(6, "Alone", "Nova", "a", "mp3", 256),
                copy(7, "River", "Nova", "e", "mp3", 320, 203_500), // near 2, but not near 1
                copy(8, "Unknown length", "Nova", "a", "mp3", 320, 0),
                copy(9, "Unknown length", "Nova", "a", "mp3", 320, 0),
                copy(10, "Listed Twice", "Nova", "a", "flac", 900, file = "/m/5.mp3"),
            ),
        )
        assertEquals(listOf(Triple("Alone", true, "65"), Triple("River (Remastered)", false, "21")), found.map { d -> Triple(d.title, d.sameAlbum, d.copies.joinToString("") { it.id.key }) })
    }

    /** Songs: key to its versions (number, file, whether it's on the disk). */
    private fun server(songs: Map<String, List<Triple<String, String, Boolean>>>) = FakePlex { r ->
        val p = r.requestUrl!!.pathSegments
        val found = p.getOrNull(2).orEmpty().split(',').filter { it in songs }
        when {
            r.method == "DELETE" -> ""
            r.param("checkFiles") != "1" || found.isEmpty() -> null
            else -> found.joinToString(",", """{"MediaContainer":{"Metadata":[""", "]}}") { k ->
                songs.getValue(k).joinToString(",", """{"ratingKey":"$k","Media":[""", "]}") { (id, f, there) -> """{"id":$id,"Part":[{"file":"$f","exists":$there}]}""" }
            }
        }
    }

    private fun FakePlex.deleted() = asked.filter { it.method == "DELETE" }.map { it.requestUrl!!.encodedPath }.also { asked.clear() }
    private fun FakePlex.duplicates() = client().let { Duplicates(it, Library(it, File(tempDir(), "a"))) }

    private val a = CopyId("1", "11", "/a.flac")
    private val b = CopyId("2", "21", "/b.mp3")
    private val c1 = CopyId("3", "31", "/c.flac")
    private val c2 = CopyId("3", "32", "/c.mp3")

    @Test
    fun deletesOnlyWhatItIsToldTo() = server(
        mapOf("1" to listOf(Triple("11", "/a.flac", true)), "2" to listOf(Triple("21", "/b.mp3", true)), "3" to listOf(Triple("31", "/c.flac", true), Triple("32", "/c.mp3", true))),
    ).use { plex ->
        val d = plex.duplicates()
        // A song goes whole; one of the versions of a song goes by itself.
        assertEquals(Deleted(listOf(b, c2, c2)), d.delete(listOf(a, c1), listOf(b, c2, c2)))
        assertEquals(listOf("/library/metadata/2", "/library/metadata/3/media/32"), plex.deleted())
        // All the versions of a song: the song, once.
        d.delete(listOf(a), listOf(c1, c2))
        assertEquals(listOf("/library/metadata/3"), plex.deleted())
        // One that's gone already is done; one that's another file now stays.
        val x = CopyId("9", "91", "/x")
        val r = d.delete(listOf(a), listOf(x, b.copy(file = "/old name.mp3")))
        assertEquals(listOf(x), r.gone)
        assertTrue("changed" in r.error)
        // One has to stay.
        assertThrows(PlexException::class.java) { d.delete(emptyList(), listOf(b)) }
        assertThrows(PlexException::class.java) { d.delete(listOf(CopyId("8", "81", "/b.mp3")), listOf(b)) }
        assertEquals(emptyList<String>(), plex.deleted())
    }

    @Test
    fun theCopyKeptTakesThePlaceOfTheOthersInPlaylists() {
        // (entry, song) of each playlist; 8 has the kept one already, 9 is smart.
        val lists = java.util.TreeMap(mapOf("7" to listOf("70" to "5", "71" to "2", "72" to "3", "73" to "6"), "8" to listOf("80" to "2", "81" to "1"), "9" to listOf("90" to "2")))
        var refuse = true
        var broken = false
        fun list(items: List<String>) = """{"MediaContainer":{"totalSize":${items.size},"Metadata":[${items.joinToString(",")}]}}"""
        FakePlex { r ->
            val p = r.requestUrl!!.pathSegments
            val l = lists[p.getOrElse(1) { "" }].orEmpty()
            when {
                p[0] == "identity" -> """{"MediaContainer":{"machineIdentifier":"abc"}}"""
                p == listOf("playlists") -> list(lists.keys.map { """{"ratingKey":"$it","smart":${it == "9"}}""" })
                p[0] == "playlists" && r.method == "GET" -> list(l.map { (i, t) -> """{"playlistItemID":$i,"ratingKey":"$t"}""" })
                p.last() == "move" -> if (broken) null else {
                    val e = l.first { it.first == p[3] }
                    val left = l - e
                    val at = left.indexOfFirst { it.first == r.param("after") } + 1
                    lists[p[1]] = left.take(at) + e + left.drop(at)
                    ""
                }
                p[0] == "playlists" && r.method == "PUT" -> "".also { lists[p[1]] = l + ("99" to r.param("uri")!!.substringAfterLast('/')) }
                p[0] == "playlists" && r.method == "DELETE" -> "".also { lists[p[1]] = l.filter { it.first != p[3] } }
                r.method == "DELETE" -> if (refuse) null else "".also { lists.replaceAll { _, v -> v.filter { it.second != p[2] } } }
                else -> list(p[2].split(',').map { """{"ratingKey":"$it","Media":[{"id":${it}0,"Part":[{"file":"/$it","exists":true}]}]}""" })
            }
        }.use { plex ->
            val d = plex.duplicates()
            fun c(k: String) = CopyId(k, "${k}0", "/$k")
            val of = d.playlists()
            assertEquals(listOf("7", "8"), of["2"])
            val was = lists.toMap()
            // It can't be deleted, or not be put into a playlist: they're as they were.
            val r = d.delete(listOf(c("1")), listOf(c("2"), c("3")), of)
            assertTrue(r.gone.isEmpty() && r.error.isNotEmpty() && r.playlists == 0)
            assertEquals(was, lists.toMap())
            refuse = false
            broken = true
            assertTrue("left alone" in assertThrows(PlexException::class.java) { d.delete(listOf(c("1")), listOf(c("2"), c("3")), of) }.message!!)
            assertEquals(was, lists.toMap())
            broken = false
            assertEquals(Deleted(listOf(c("2"), c("3")), playlists = 1), d.delete(listOf(c("1")), listOf(c("2"), c("3")), of))
            assertEquals(listOf("70" to "5", "99" to "1", "73" to "6"), lists["7"])
            assertEquals(listOf("81" to "1"), lists["8"])
        }
    }

    @Test
    fun songsWhoseCopiesAreAllKeptAreNotBroughtUpAgain() {
        val kept = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
        // 1 to 3 are one song, 4 and 5 another.
        FakePlex { r ->
            val ids = r.param("id").orEmpty().split(',')
            when {
                r.method == "PUT" && r.param("label[0].tag.tag") == "Plexora kept" -> "".also { kept += ids }
                r.method == "PUT" && r.param("label[].tag.tag-") == "Plexora kept" -> "".also { kept -= ids.toSet() }
                r.method != "GET" -> null
                r.requestUrl!!.encodedPath != "/library/sections/1/all" -> """{"MediaContainer":{"allowMediaDeletion":true}}"""
                else -> (1..5).filter { r.param("label") == null || "$it" in kept }.let { l ->
                    l.joinToString(",", """{"MediaContainer":{"totalSize":${l.size},"Metadata":[""", "]}}") {
                        """{"ratingKey":"$it","title":"${if (it < 4) "River" else "Alone"}","grandparentTitle":"Nova","duration":200000,"Media":[{"id":$it,"duration":200000,"Part":[{"file":"/m/$it.mp3"}]}]}"""
                    }
                }
            }
        }.use { plex ->
            val d = plex.duplicates()
            fun find() = d.find().let { f -> f.songs.map { it.title } to f.kept.map { it.title } }
            assertEquals(listOf("Alone", "River") to emptyList<String>(), find())
            val (alone, river) = d.find().songs
            d.keep(alone, true)
            assertEquals(listOf("River") to listOf("Alone"), find())
            // One that has a copy that's new since then is brought up again.
            d.keep(Duplicate(river.copies.take(2)), true)
            assertEquals(listOf("River") to listOf("Alone"), find())
            d.keep(alone, false)
            assertEquals(listOf("Alone", "River") to emptyList<String>(), find())
        }
    }

    @Test
    fun keepsEverythingWhenTheCopyToKeepIsMissing() = server(mapOf("1" to listOf(Triple("11", "/a.flac", false)), "2" to listOf(Triple("21", "/b.mp3", true)))).use { plex ->
        for (keep in listOf(a, CopyId("7", "71", "/gone.flac"))) {
            assertTrue("nothing was deleted" in assertThrows(PlexException::class.java) { plex.duplicates().delete(listOf(keep), listOf(b)) }.message!!)
        }
        assertEquals(emptyList<String>(), plex.deleted())
    }

    /** On a real server (PLEXORA_TEST_PLEX, its address) whose library 1 holds only made-up music: deletes every copy but the best. */
    @Test
    fun onARealServer() {
        val address = System.getenv("PLEXORA_TEST_PLEX")
        assumeTrue(address != null)
        val store = SettingsStore(File(tempDir(), "settings.json"), FakeBox())
        store.update { it.copy(token = "none", serverUrl = address!!, sectionKey = "1") }
        val plex = PlexClient(store, "0.0.1")
        val d = Duplicates(plex, Library(plex, File(tempDir(), "a")))
        val found = d.find()
        assertTrue(found.allowed && found.songs.isNotEmpty())
        val lists = d.playlists()
        for (s in found.songs) {
            println("${s.artist} / ${s.title} same album ${s.sameAlbum}: ${s.copies.map { it.id.file to it.size }}")
            d.keep(s, true)
            assertTrue(d.find().run { kept.any { it.title == s.title } && songs.none { it.title == s.title } })
            d.keep(s, false)
            assertTrue(d.find().kept.isEmpty())
            val ids = s.copies.map { it.id }
            val r = d.delete(ids.take(1), ids.drop(1), lists)
            println("playlists: ${r.playlists}")
            assertEquals(Deleted(ids.drop(1), playlists = r.playlists), r)
        }
        assertEquals(emptyList<Duplicate>(), d.find().songs)
    }
}
