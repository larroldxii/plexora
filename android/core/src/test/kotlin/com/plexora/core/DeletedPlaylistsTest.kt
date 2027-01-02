package com.plexora.core

import java.io.File
import java.net.URLEncoder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class DeletedPlaylistsTest {
    private val rules = "/library/sections/1/all?type=10&sort=titleSort%3Adesc&push=1&track.userRating>>=6&or=1&artist.title=A%26B&pop=1&limit=4"
    private var full = false
    private var now = 1_800_000_000L
    private val dir = tempDir()

    /** The playlists 7 (songs 1 to 3 and 1 again) and 8 (smart). Song 2 is gone by the time they come back. */
    private val server = FakePlex { r ->
        fun list(vararg items: String) = """{"MediaContainer":{"machineIdentifier":"srv","Metadata":[${items.joinToString(",")}]}}"""
        when (r.route) {
            "GET /identity" -> list()
            "GET /playlists/7" -> list("""{"ratingKey":"7","title":"Road","summary":"For the car","leafCount":4,"thumb":"/cover/7"}""")
            "GET /playlists/8" -> list("""{"ratingKey":"8","title":"Loved","smart":true,"leafCount":30,"content":"library://x/directory/${URLEncoder.encode(rules, "UTF-8")}"}""")
            "GET /playlists/7/items" -> list(*listOf(1, 2, 3, 1).map { """{"ratingKey":"$it"}""" }.toTypedArray())
            "GET /cover/7" -> "a cover"
            "GET /library/metadata/1,2,3,1" -> list("""{"ratingKey":"1"}""", """{"ratingKey":"3"}""")
            "POST /playlists" -> list("""{"ratingKey":"70"}""")
            "PUT /playlists/70/items" -> if (full) null else ""
            else -> if (r.method == "GET") null else ""
        }
    }

    private fun deleted(id: String = "srv"): DeletedPlaylists {
        val plex = server.client { it.copy(serverId = id) }
        return DeletedPlaylists(plex, Playlists(plex), dir) { now }
    }

    @Test
    fun `a deleted playlist comes back`() {
        val d = deleted()
        assertThrows(PlexException::class.java) { d.delete("") }
        d.delete("7")
        assertEquals("DELETE /playlists/7", server.asked.last().route)
        val e = deleted().all().single()
        assertEquals(listOf("Road", 4, false, 30), listOf(e.title, e.count, e.smart, e.daysLeft(now)))

        // Plex stops halfway: nothing half is left, and it can be tried again.
        full = true
        assertThrows(PlexException::class.java) { d.bringBack(e.id) }
        assertEquals("DELETE /playlists/70", server.asked.last().route)
        full = false
        server.asked.clear()

        val r = d.bringBack(e.id)
        assertEquals(listOf<Any>("70", 1, true), listOf(r.key, r.missing, r.cover))
        // (a song isn't twice in one address: Plex would take it once)
        assertEquals(listOf("1,3", "1"), server.asked.mapNotNull { it.param("uri") }.map { it.substringAfterLast('/') })
        assertTrue(server.asked.any { it.route == "PUT /playlists/70" && it.param("summary") == "For the car" })
        assertEquals("a cover", server.asked.single { it.route == "POST /library/metadata/70/posters" }.body.readUtf8())
        // Once only, and its cover isn't kept any longer.
        assertThrows(PlexException::class.java) { d.bringBack(e.id) }
        assertTrue(d.all().isEmpty())
        assertFalse(File(dir, "${e.id}.img").exists())
    }

    @Test
    fun `a smart one gets its rules back`() {
        val d = deleted()
        val e = d.delete("8")
        assertTrue(e.smart)
        d.bringBack(e.id)
        val made = server.asked.single { it.method == "POST" }
        assertEquals("1", made.param("smart"))
        assertEquals("server://srv/com.plexapp.plugins.library$rules", made.param("uri"))
    }

    @Test
    fun `they go after a while and stay with their server`() {
        val e = deleted().delete("7")
        assertTrue(deleted("other").all().isEmpty())
        now += 29 * 86_400
        assertEquals(1, deleted().all().single().daysLeft(now))
        now += 86_400
        assertTrue(deleted().all().isEmpty())
        assertFalse(File(dir, "${e.id}.img").exists())
    }
}
