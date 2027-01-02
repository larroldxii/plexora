package com.plexora.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.LocalDate

/** (newmusic.rs has the same test for Windows.) */
class NewMusicTest {
    private val lately = LocalDate.now().minusDays(30).toString()
    private val soon = LocalDate.now().plusDays(20).toString()

    private fun here(key: Int, title: String, artist: String) = """{"ratingKey":"$key","title":"$title","parentTitle":"$artist","leafCount":9}"""
    private fun out(title: String, kind: String, date: String, fans: Int = 1) =
        """{"title":"$title","record_type":"$kind","release_date":"$date","fans":$fans,"link":"https://d/$fans/$title","cover_medium":"https://c/1"}"""
    private fun data(vararg x: String) = """{"data":[${x.joinToString(",")}]}"""

    @Test
    fun newAlbumsByTheRightArtistThatArentHere() {
        var down = false
        FakePlex { r ->
            val p = r.requestUrl!!.encodedPath
            when {
                p == "/library/sections/1/albums" -> """{"MediaContainer":{"totalSize":3,"Metadata":[${here(1, "First Light", "Juno")},${here(2, "Already Here", "Juno")},${here(3, "Basement", "Lone")}]}}"""
                down -> null
                // (the more popular Juno is somebody else)
                p == "/api.deezer.com/search/artist" && r.param("q") == "Juno" -> data("""{"id":1,"name":"Juno","nb_fan":900}""", """{"id":2,"name":"JUNO","nb_fan":5}""", """{"id":3,"name":"Juno Reactor","nb_fan":999}""")
                p == "/api.deezer.com/artist/1/albums" -> data(out("Not Ours", "album", lately))
                p == "/api.deezer.com/artist/2/albums" -> data(
                    out("First Light", "album", "2001-01-01"), out("Night Drive", "album", lately), out("Night Drive (Deluxe)", "album", lately, 7), out("Night Drive (Live)", "album", lately),
                    out("Already Here (Deluxe Edition)", "album", lately), out("Just a Song", "single", lately), out("Old", "ep", "2001-01-01"), out("Small One", "ep", soon), out("No Date", "album", "0000-00-00"),
                )
                // Two of this name, and neither has an album that's here: not known which.
                p == "/api.deezer.com/search/artist" -> data("""{"id":4,"name":"Lone"}""", """{"id":5,"name":"Lone"}""")
                p == "/api.deezer.com/artist/4/albums" || p == "/api.deezer.com/artist/5/albums" -> data(out("Guess", "album", lately))
                else -> null
            }
        }.use { plex ->
            val client = plex.client()
            val library = Library(client, File(tempDir(), "albums.json"))
            val kept = File(tempDir(), "newmusic.json")
            val new = NewMusic(client.settings, Links(plex.online(client), library), library, kept)
            fun asked() = plex.asked.filter { "deezer" in it.path!! }
            val names = listOf("Juno", "Lone", "Various Artists")

            // Off, as it comes: nothing is asked.
            assertEquals(NewAlbums(), new.by(names, look = true))
            assertTrue(asked().isEmpty())

            client.settings.setNewMusic(true)
            assertTrue(new.by(names, look = false).let { it.due && it.albums.isEmpty() } && asked().isEmpty())
            val got = new.by(names, look = true)
            assertEquals(listOf("Small One", "Night Drive (Deluxe)", "Night Drive (Live)"), got.albums.map { it.title })
            assertFalse(got.due)
            assertTrue("only the names", asked().none { r -> "Various" in r.path!! || r.headers.names().any { it.startsWith("X-Plex") } })

            // Kept: the same again without asking. An artist who's no favourite any more isn't shown.
            val n = asked().size
            assertEquals(3, new.by(names, look = true).albums.size)
            assertTrue(new.by(names.drop(1), look = false).albums.isEmpty())
            assertEquals(n, asked().size)

            // Deezer not reached: what was known stays, and it's tried again next time.
            down = true
            new.by(names + "New One", look = true).let { assertTrue(it.albums.size == 3 && it.due && "Deezer" in it.error) }

            // Turned off: what was kept goes.
            client.settings.setNewMusic(false)
            assertEquals(NewAlbums(), new.by(names, look = true))
            assertFalse(kept.exists())
        }
    }

    @Test
    fun theChoiceIsKept() {
        val file = File(tempDir(), "settings.json")
        assertFalse(SettingsStore(file, null).newMusic)
        SettingsStore(file, null).setNewMusic(true)
        SettingsStore(file, null).update { it.copy(deviceName = "x") }
        assertTrue(SettingsStore(file, null).newMusic)
    }
}
