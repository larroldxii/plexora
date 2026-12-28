package com.plexora.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchTest {
    private fun finds(typed: String, name: String) = Search(typed).finds(name)
    private fun nearly(typed: String, name: String) = Search(typed, typos = true).finds(name)

    @Test
    fun accentsAndSignsDontMatter() {
        assertTrue(finds("beyonce", "Beyoncé"))
        assertTrue(finds("Beyoncé", "Beyonce"))
        assertTrue(finds("sigur ros", "Sigur Rós"))
        assertTrue(finds("motorhead", "Motörhead"))
        assertTrue(finds("mo", "MØ"))
        assertTrue(finds("dont stop", "Don’t Stop"))
        assertTrue(finds("don't", "Dont"))
        assertTrue(finds("acdc", "AC/DC"))
        assertTrue(finds("ac/dc", "AC/DC"))
        assertTrue(finds("jayz", "Jay-Z"))
        assertTrue(finds("asap rocky", "A\$AP Rocky"))
        assertTrue(finds("pink", "P!nk"))
        assertTrue(finds("simon and garfunkel", "Simon & Garfunkel"))
        assertTrue(finds("!!!", "!!!"))
        assertTrue(finds("宇多田", "宇多田ヒカル"))
        assertTrue(finds("", "Anything"))
    }

    @Test
    fun wordsFromSeveralNames() {
        val song = "One Dance Drake Views"
        assertTrue(finds("drake one dance", song))
        assertTrue(finds("one dan", song))
        assertTrue(finds("ance", song))
        assertFalse(finds("drake hotline", song))
        assertFalse(finds("thean", "The Animals"))
    }

    @Test
    fun smallTypos() {
        assertFalse(finds("beyonse", "Beyoncé"))
        assertTrue(nearly("beyonse", "Beyoncé"))
        assertTrue(nearly("metalica", "Metallica"))
        assertTrue(nearly("drkae one dance", "One Dance Drake"))
        assertTrue(nearly("radiohaed", "Radiohead"))
        assertTrue(nearly("fleetwod mac", "Fleetwood Mac"))
        assertFalse(nearly("cat", "Car"))
        assertFalse(nearly("drake", "Blake"))
    }

    @Test
    fun theClosestFirst() {
        val names = listOf("Shalom", "Hello Halo", "Halo Again", "Halo")
        assertEquals(listOf("Halo", "Halo Again", "Hello Halo", "Shalom"), names.sortedBy { Search("halo").rank(it) })
        assertEquals(4, Search("drake one dance").rank("One Dance"))
        // Typos only when nothing has it as it's typed.
        assertEquals(listOf("Halo"), listOf("Halo", "Hals").matching("halo") { it })
        assertEquals(listOf("Hals"), listOf("Hals", "Other").matching("halo") { it })
        assertEquals(listOf("b", "a"), listOf("b", "a").matching(" ") { it })
    }
}
