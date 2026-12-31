package com.plexora.core

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SetupTest {
    /** A pretend Plex that keeps the setup's playlist. */
    private class Server {
        @Volatile var kept: String? = null
        @Volatile var made = false
        @Volatile var down = false
        @Volatile var id = "one"
        val plex = FakePlex { r ->
            if (down) null else when (r.route) {
                "GET /playlists" -> {
                    val box = if (made) """,{"ratingKey":"9","title":"Plexora Setup","summary":"${kept.orEmpty()}"}""" else ""
                    """{"MediaContainer":{"Metadata":[{"ratingKey":"5","title":"Plexora Setup","summary":"My own list"}$box]}}"""
                }
                "GET /library/sections/1/all" -> """{"MediaContainer":{"Metadata":[{"ratingKey":"100"}]}}"""
                "GET /identity" -> """{"MediaContainer":{"machineIdentifier":"abc"}}"""
                "POST /playlists" -> """{"MediaContainer":{"Metadata":[{"ratingKey":"9"}]}}""".also { made = true }
                "PUT /playlists/9" -> "".also { kept = r.param("summary") }
                "GET /playlists/9" -> """{"MediaContainer":{"Metadata":[{"summary":"${kept.orEmpty()}"}]}}"""
                "DELETE /playlists/9" -> "".also { made = false; kept = null }
                else -> null
            }
        }
        var time = 1_800_000_000_000L
        val text get() = SetupSync.BOX.unpack(kept!!)
        val choices get() = json.parseToJsonElement(text)["i"] as JsonObject
        fun of(k: String) = choices[k].at(0)
        val writes get() = plex.asked.count { it.method == "PUT" }

        /** Another device of the user's changes these. */
        fun other(vararg change: Pair<String, String>) {
            val t = choices.values.maxOf { it.at(1).long } + 5
            val all = choices.mapValues { "[${it.value.at(0)},${it.value.at(1)}]" } + change.associate { it.first to "[${it.second},$t]" }
            kept = SetupSync.BOX.pack("""{"v":1,"i":{${all.entries.joinToString(",") { "${JsonPrimitive(it.key)}:${it.value}" }}}}""")
        }

        inner class Device(var has: DeviceSetup, private val dir: File = tempDir()) {
            var sync = made()
            private fun made() = SetupSync(plex.client(), File(dir, "setup.json"), { id }) { time += 1000; time }
            fun again() { sync = made() }
            fun sync(create: Boolean = false) = runBlocking { sync.sync(create, { has }) { has = it } }
            fun changed() = runBlocking { sync.changed { has } }
            fun offered() = runBlocking { sync.offered() }
            fun stop(everywhere: Boolean) = runBlocking { sync.unshare(everywhere) }
        }
    }

    private fun album(n: Int) = Pinned("album", "plex:$n", "Album $n", "A")
    private val mine = DeviceSetup(
        pins = listOf(album(201), Pinned("playlist", "new-1", "Draft")), favourites = Favourites(pl = listOf("7", "8")), shifts = mapOf("5" to 250),
        mixed = MixedLists(mapOf("7" to MixedLists.Mixed(true, mapOf("1>2" to MixAsk(MixStyle.CUT))))),
    )

    /** The same as the page check has for Windows (tests/ui/smoke.mjs). */
    @Test
    fun whatAnotherDeviceChoseComesHere() {
        val s = Server()
        val a = s.Device(mine)
        assertEquals(SetupSync.Went.NOT_SHARED, a.sync())
        assertFalse("made unasked", s.made)
        assertEquals(SetupSync.Went.DONE, a.sync(create = true))
        assertEquals("""["Album 201","A",""]""", "${s.of("n:album:plex:201")}")
        assertEquals("""["album:plex:201"]""", "${s.of("n")}")
        assertTrue(s.choices.keys.none { "new-" in it })
        a.sync()
        assertEquals("nothing changed, nothing written", 1, s.writes)

        s.other(
            "c:accent" to "\"#ff0000\"", "p:bg" to "\"#101010\"", "p:future" to "\"x\"", "n:album:plex:202" to """["Two","A",""]""", "n:artist:Björk" to """["Björk","Björk",""]""",
            "n" to """["artist:Björk","album:plex:202","album:plex:201"]""", "a:k:9" to "\"black\"", "s:5" to "null", "s:6" to "-500", "m:7" to "null", "m:8" to "1",
            "m:8:3>4" to """{"style":"rise","beats":16}""", "m:8:5>6" to """{"style":"later"}""", "f:pl:7" to "null", "f:pl" to """["8"]""", "f:al:plex:202" to "1", "f:al" to """["plex:202"]""",
        )
        val text = s.text
        a.sync()
        assertEquals("#ff0000" to mapOf("bg" to "#101010"), a.has.look.accent to a.has.look.colors)
        assertEquals(listOf("new-1", "Björk", "plex:202", "plex:201"), a.has.pins.map { it.id })
        assertEquals(Favourites(listOf("8"), emptyList(), listOf("plex:202")), a.has.favourites)
        assertEquals(mapOf("k:9" to "black"), a.has.colors)
        assertEquals(mapOf("6" to -500), a.has.shifts)
        assertEquals(MixedLists.Mixed(false, mapOf("1>2" to MixAsk(MixStyle.CUT))), a.has.mixed.lists["7"])
        assertEquals(MixedLists.Mixed(true, mapOf("3>4" to MixAsk(MixStyle.RISE, 16), "5>6" to MixAsk())), a.has.mixed.lists["8"])
        assertFalse("what came is taken for a change made here", a.changed())
        a.again()
        a.sync()
        assertFalse(a.changed())
        assertEquals(text, s.text)
        assertEquals(1, s.writes)
        // What this app can't make anything of stays as it is for those that can.
        a.has = a.has.copy(shifts = mapOf("6" to 100))
        assertTrue(a.changed())
        a.sync()
        assertEquals("100", "${s.of("s:6")}")
        assertEquals("""{"style":"later"}""", "${s.of("m:8:5>6")}")
        assertEquals("\"x\"", "${s.of("p:future")}")
    }

    @Test
    fun bothSidesCountWhenTheyWereApart() {
        val s = Server()
        val a = s.Device(mine)
        a.sync(create = true)
        val b = s.Device(DeviceSetup(Look(accent = "#0000ff"), "#123456", listOf(album(1)), shifts = mapOf("5" to 100, "9" to 50)))
        assertTrue(b.offered())
        b.sync(create = true)
        assertFalse(b.offered())
        assertEquals("a device joining in takes the colours", Look() to null, b.has.look to b.has.visualColor)
        assertEquals("and puts the rest together", listOf("plex:1", "plex:201"), b.has.pins.map { it.id })
        assertEquals(mapOf("5" to 250, "9" to 50), b.has.shifts)
        a.sync()
        assertEquals(listOf("new-1", "plex:1", "plex:201"), a.has.pins.map { it.id })

        s.down = true
        a.has = a.has.copy(pins = a.has.pins.filter { it.id != "plex:201" }, look = a.has.look.copy(accent = "#111111"))
        assertTrue(a.changed())
        assertThrows(PlexException::class.java) { a.sync() }
        assertTrue(a.sync.state.value.error.isNotEmpty())
        s.down = false
        b.has = b.has.copy(pins = listOf(album(3)) + b.has.pins, look = b.has.look.copy(accent = "#222222"))
        b.sync()
        a.again()
        a.sync()
        b.sync()
        assertEquals("#222222" to "#222222", a.has.look.accent to b.has.look.accent)
        assertEquals(listOf("plex:3", "plex:1"), b.has.pins.map { it.id })
        assertEquals(listOf("new-1", "plex:3", "plex:1"), a.has.pins.map { it.id })
        assertEquals(JsonNull, s.of("n:album:plex:201"))
        assertEquals("", a.sync.state.value.error)
    }

    @Test
    fun itEndsHereOrEverywhere() {
        val s = Server()
        val a = s.Device(mine)
        val b = s.Device(mine)
        a.sync(create = true)
        b.sync(create = true)
        a.stop(everywhere = false)
        assertFalse("not asked again", a.offered())
        assertEquals(SetupSync.Went.NOT_SHARED, a.sync())
        a.sync(create = true)
        a.stop(everywhere = true)
        assertFalse(s.made)
        assertEquals(SetupSync.Went.ENDED, b.sync())
        assertNull(b.sync.state.value.shared)
        assertEquals(mine, b.has)
        // Another server has other albums: it isn't carried over.
        a.sync(create = true)
        val text = s.text
        s.id = "two"
        a.has = DeviceSetup()
        assertEquals(SetupSync.Went.NOT_SHARED, a.sync())
        assertEquals(text, s.text)
        assertTrue(s.plex.asked.none { it.method == "DELETE" && it.route != "DELETE /playlists/9" })
    }
}
