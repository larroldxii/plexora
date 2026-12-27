package com.plexora.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class WishlistTest {
    /** A pretend Plex with one playlist of the user's own, and the Wishlist's once it's made. */
    private class Server(private val most: Int = 100_000) {
        @Volatile var kept: String? = null
        @Volatile var made = false
        @Volatile var newest = 1
        val plex = FakePlex { r ->
            when (r.route) {
                "GET /playlists" -> {
                    val box = if (made) ""","totalSize":2""" else ""
                    val more = if (made) ""","${"x"}":0},{"ratingKey":"9","title":"${Wishlist.TITLE}","summary":"${kept.orEmpty()}"""" else ""
                    """{"MediaContainer":{"size":1$box,"Metadata":[{"ratingKey":"5","title":"${Wishlist.TITLE}","summary":"My own list"$more}]}}"""
                }
                "GET /library/sections/1/all" -> """{"MediaContainer":{"totalSize":$newest,"Metadata":[{"ratingKey":"100","title":"Here","grandparentTitle":"Band","addedAt":$newest}]}}"""
                "GET /library/sections/1/albums" -> """{"MediaContainer":{"Metadata":[{"ratingKey":"7","title":"Al","parentTitle":"Band","leafCount":9}]}}"""
                "GET /identity" -> """{"MediaContainer":{"machineIdentifier":"abc"}}"""
                "POST /playlists" -> """{"MediaContainer":{"Metadata":[{"ratingKey":"9"}]}}""".also { made = true }
                "PUT /playlists/9" -> "".also { kept = r.param("summary")?.take(most) }
                "GET /playlists/9" -> """{"MediaContainer":{"Metadata":[{"summary":"${kept.orEmpty()}"}]}}"""
                "DELETE /playlists/9" -> "".also { made = false; kept = null }
                else -> null
            }
        }
        var time = 1_000_000L

        fun device(dir: File = tempDir()): Wishlist {
            val c = plex.client()
            val library = Library(c, File(dir, "albums.json"))
            return Wishlist(c, Links(plex.online(c), library), library, File(dir, "wishlist.json")) { ++time }
        }
    }

    private fun wish(title: String, artist: String = "Band") = Music(false, title, artist, cover = "https://c/$title")
    private val Wishlist.titles get() = state.value.list.map { it.title }

    @Test
    fun thingsAreAddedOnceTakenOffAndPutBack() {
        val s = Server()
        val dir = tempDir()
        val a = s.device(dir)
        assertEquals(2, a.add(listOf(wish("One"), wish("Two"), wish("ONE "))))
        assertEquals(0, a.add(listOf(wish("two"))))
        val off = a.remove(setOf(wish("One").wishId))
        assertEquals(listOf("Two"), a.titles)
        a.putBack(off)
        assertEquals(setOf("One", "Two"), s.device(dir).titles.toSet())
    }

    @Test
    fun whatTurnsUpIsToldOnce() {
        val s = Server()
        val a = s.device()
        a.add(listOf(wish("Here"), wish("Not here"), Music(true, "Al (Deluxe)", "Band")))
        assertEquals(setOf("Here", "Al (Deluxe)"), a.checkNews().map { it.title }.toSet())
        assertEquals("100", a.owned.value[wish("Here").wishId]?.song?.key)
        assertEquals(emptyList<Wish>(), a.checkNews())
        s.plex.asked.clear()
        a.checkNews()
        assertEquals("nothing was added, so the library isn't read", 1, s.plex.asked.size)
        s.newest++
        assertEquals(emptyList<Wish>(), a.checkNews())
        assertTrue(s.plex.asked.size > 2)
    }

    @Test
    fun allDevicesKeepTheSameList() {
        val s = Server()
        val a = s.device()
        val b = s.device()
        a.add(listOf(wish("Señorita & más", "Björk"), wish("Two")))
        assertFalse("not made unasked", b.join())
        assertFalse(s.made)
        a.share()
        b.add(listOf(wish("Three")))
        assertTrue(b.join())
        assertTrue(a.sync())
        assertEquals(setOf("Señorita & más", "Two", "Three"), a.titles.toSet())
        assertFalse(a.toShare)
        // Taken off on one, it comes off the other; put on again later, it comes back.
        b.remove(setOf(wish("Two").wishId))
        assertTrue(b.toShare)
        b.sync()
        a.sync()
        assertEquals(setOf("Señorita & más", "Three"), a.titles.toSet())
        a.add(listOf(wish("Two")))
        a.sync()
        b.sync()
        assertTrue("Two" in b.titles)
        val writes = s.plex.asked.count { it.method == "PUT" }
        a.sync()
        assertEquals("nothing changed, nothing written", writes, s.plex.asked.count { it.method == "PUT" })
        // Ended everywhere.
        a.unshare(everywhere = true)
        assertFalse(b.sync())
        assertEquals(null, b.state.value.shared)
        assertEquals(3, b.titles.size)
        assertTrue(s.plex.asked.none { it.method == "DELETE" && it.route != "DELETE /playlists/9" })
    }

    @Test
    fun itIsWrittenAsTheTauriAppDoes() {
        val s = WishState(listOf(Wish(true, "B", "X", at = 5, on = 7, songs = 3), Wish(false, "A \"q\"", "Y", "Al", 200.4, cover = "https://c", at = 4)), gone = mapOf("song|z|y" to 9L))
        assertEquals("""{"v":1,"lean":0,"w":[[1,"B","X","",0,3,5,7,"",""],[0,"A \"q\"","Y","Al",200,0,4,4,"https://c",""]],"g":{"song|z|y":9}}""", Wishlist.pack(s, false))
        assertEquals("""{"v":1,"lean":1,"w":[[1,"B","X","",0,3,5,7],[0,"A \"q\"","Y","Al",200,0,4,4]],"g":{"song|z|y":9}}""", Wishlist.pack(s, true))
        assertEquals("héllo", Wishlist.unpack("x plexora-wish:1:" + Wishlist.squeeze("héllo")))
        assertThrows(PlexException::class.java) { Wishlist.unpack("plexora-wish:1:!!") }
    }

    @Test
    fun aListPlexWouldCutShortIsNotLost() {
        val s = Server(most = 300)
        val a = s.device()
        a.add(List(200) { wish("Song ${it * 7919 % 1000} ${it.hashCode() * 31}") })
        assertThrows(PlexException::class.java) { a.share() }
        assertFalse("the playlist made for it is gone again", s.made)
        assertEquals(200, a.titles.size)
        assertEquals(null, a.state.value.shared)
    }
}
