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
        for (s in found.songs) {
            println("${s.artist} / ${s.title} same album ${s.sameAlbum}: ${s.copies.map { it.id.file to it.size }}")
            val ids = s.copies.map { it.id }
            assertEquals(Deleted(ids.drop(1)), d.delete(ids.take(1), ids.drop(1)))
        }
        assertEquals(emptyList<Duplicate>(), d.find().songs)
    }
}
