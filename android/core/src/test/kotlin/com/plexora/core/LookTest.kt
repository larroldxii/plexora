package com.plexora.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class LookTest {
    @get:Rule
    val dir = TemporaryFolder()

    @Test
    fun whatTheOtherAppKeptIsRead() {
        val l = Look.of(
            json.parseToJsonElement(
                """{"accent":"#EF4444","base":"black","colors":{"bg":"#102030","panel":"#ffffff","text":"red"},"covers":"l","barSize":"m","bannerH":400,"barLabels":"yes",
                "bar":[{"id":"playlists","on":true},{"id":"home","on":true},{"id":"import","on":true}],
                "np":[{"id":"cast","at":"row"},{"id":"output","at":"row"},{"id":"lyrics","at":"nowhere"}],
                "home":[{"id":"recent","on":true,"look":"grid","card":"list","rows":9,"tall":1.2,"title":"  New  "},{"id":"flow","on":true}]}""",
            ),
        )
        assertEquals("#ef4444", l.accent)
        assertEquals("black", l.base)
        assertEquals(mapOf("bg" to "#102030"), l.colors)
        assertEquals("l", l.covers)
        assertTrue(l.barLabels)
        assertEquals(90, l.bannerH)
        assertEquals(Look.BAR.map { it.id }.toSet(), l.bar.map { it.id }.toSet())
        assertTrue(l.bar.indexOfFirst { it.id == "playlists" } < l.bar.indexOfFirst { it.id == "home" })
        assertEquals("row", l.np.first { it.id == "cast" }.at)
        assertEquals("tab", l.np.first { it.id == "lyrics" }.at)
        assertEquals(HomePart("recent", true, "grid", "list", 6, tall = 1.2f, title = "New"), l.home.first { it.id == "recent" })
        assertEquals(Look.HOME.size, l.home.size)
        assertEquals(Look(), Look.of(null))
    }

    @Test
    fun theArtistsPagesLookIsRead() {
        val l = Look.of(json.parseToJsonElement("""{"arView":"posters","arSize":900,"arCols":4,"arRowsWide":99,"arColsWide":-3}"""))
        assertEquals("posters", l.arView)
        assertEquals(200, l.arSize)
        assertEquals(4 to 0, l.artistGrid(true))
        assertEquals(0 to 6, l.artistGrid(false))
        assertEquals(4 to 0, l.withArtistGrid(false, 5, 2).artistGrid(true))
        assertEquals("grid", Look.of(json.parseToJsonElement("""{"arView":"pyramid"}""")).arView)
    }

    @Test
    fun aLookAndSavedOnesAreKept() {
        val f = File(dir.root, "look.json")
        val s = LookStore(f)
        s.set(Look(accent = "#22c55e"), listOf(SavedLook("Night", Look(base = "black"))), mapOf("visual" to "galaxy"))
        s.set(s.look.copy(base = "dim"))
        val again = LookStore(f)
        assertEquals("#22c55e", again.look.accent)
        assertEquals("dim", again.look.base)
        assertEquals("black", again.saved.single().look.base)
        assertEquals("galaxy", again.visual)
        f.writeText("{broken")
        assertEquals(Look(), LookStore(f).look)
    }

    @Test
    fun wordsCanBeReadOnAnyColour() {
        for (bg in listOf("#000000", "#ffffff", "#ffe08a", "#7f7f7f", "#d946ef", "#0a2a12")) for (accent in listOf("#2f6fed", "#eab308", "#111111", "#ffffff")) {
            val s = Shades.page(Look(accent = accent, colors = mapOf("bg" to bg, "text" to bg)))
            assertTrue("$bg $accent text", Shades.contrast(s.text, s.bg) >= 4.4)
            assertTrue("$bg $accent text on cards", Shades.contrast(s.text, s.raised) >= 3.6)
            assertTrue("$bg $accent accent", Shades.contrast(s.accentText, s.bg) >= 4)
            assertTrue("$bg $accent on accent", Shades.contrast(s.onAccent, s.accent) >= 2.6)
        }
        assertTrue(Shades.page(Look(colors = mapOf("bg" to "#ffffff"))).light)
        assertFalse(Shades.page(Look(base = "tint", accent = "#eab308")).light)
    }

    @Test
    fun theBarsTakeTheCoversColourWhenAsked() {
        val look = Look(glassTint = "player", colors = mapOf("dock" to "#ff0000", "bar" to "#00ff00"))
        assertEquals(0x18242F, Shades.bar(look, "dock", 0x223344).bg) // (the cover's colour, darker)
        assertEquals(0x00FF00, Shades.bar(look, "bar", 0x223344).bg)
        assertEquals(0xFF0000, Shades.bar(look.copy(glassTint = "off"), "dock", 0x223344).bg)
    }
}
