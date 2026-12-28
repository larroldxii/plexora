package com.plexora.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

// The cases of core/src/lyrics.rs, so both apps read lyrics the same way.
class LyricsTest {
    private fun texts(l: Lyrics) = l.lines.map { it.text }

    @Test
    fun lrcWithTagsOffsetsAndRepeats() {
        val l = parseLrc("\uFEFF[ar:Someone]\n[ti:A Song]\n[offset:+200]\n[00:01.00]\n[00:12.50]First line\n[00:15.123][01:02.00]Chorus <00:16.00>words\n[00:20:50]Third\n")
        assertTrue(l.synced)
        assertEquals(listOf("First line", "Chorus words", "Third", "Chorus words"), texts(l))
        assertEquals(listOf<Long?>(12_300, 14_923, 20_300, 61_800), l.lines.map { it.ms })
        assertEquals(-1, l.lineAt(0))
        assertEquals(1, l.lineAt(15_000))
        // Moved later and earlier.
        assertEquals(0, l.lineAt(15_000, 250))
        assertEquals(1, l.lineAt(14_700, -250))
        assertEquals(listOf("As they came", "0.25 s later", "1.5 s earlier"), listOf(0, 250, -1500).map(::shiftWords))
    }

    @Test
    fun plainTextKeepsSectionNamesAndOneBlankLine() {
        val l = parseLrc("\n[Chorus]\nLa la\n\n\n\nVerse: two\n\n")
        assertFalse(l.synced)
        assertEquals(listOf("[Chorus]", "La la", "", "Verse: two"), texts(l))
    }

    @Test
    fun breaksInSyncedLyrics() =
        assertEquals(listOf("One", "", "Two", ""), texts(parseLrc("[00:05.00]One\n[00:09.00]\n[00:10.00]\n[00:12.00]Two\n[00:30.00]")))

    @Test
    fun allZeroTimesArePlain() {
        val l = parseLrc("[00:00.00]One\n[00:00.00]Two")
        assertFalse(l.synced)
        assertEquals(listOf("One", "Two"), texts(l))
    }

    @Test
    fun times() {
        assertEquals(62_000L, lrcTime("01:02"))
        assertEquals(62_500L, lrcTime("01:02.5"))
        assertEquals(62_050L, lrcTime("01:02.05"))
        assertEquals(3_662_250L, lrcTime("1:01:02.25"))
        assertNull(lrcTime("ar:x"))
        assertNull(lrcTime(""))
    }

    @Test
    fun plexJsonAndXml() {
        val j = parseAny("""{"MediaContainer":{"size":1,"Lyrics":[{"timed":"1","Line":[{"startOffset":1500,"Span":[{"startOffset":1500,"text":"Hello"},{"text":"there"}]},{"startOffset":4000,"Span":[{"text":"Again "},{"text":"and again"}]}]}]}}""")
        assertTrue(j.synced)
        assertEquals(listOf("Hello there", "Again and again"), texts(j))
        val x = parseAny("<?xml version=\"1.0\"?><MediaContainer size=\"1\"><Lyrics timed=\"1\">\n<Line startOffset=\"2000\" endOffset=\"3000\">\n<Span startOffset=\"2000\" text=\"Rock &amp; roll\" /></Line>\n<Line\tstartOffset='5000'><Span text=\"It&#39;s &#x2014; fine\"/></Line></Lyrics></MediaContainer>")
        assertTrue(x.synced)
        assertEquals(listOf("Rock & roll", "It's \u2014 fine"), texts(x))
        assertEquals(5000L, x.lines[1].ms)
    }

    @Test
    fun lrclibEntries() {
        fun entry(s: String) = lrclibEntry(json.parseToJsonElement(s))
        assertTrue(entry("""{"plainLyrics":"A\nB","syncedLyrics":"[00:01.00]A\n[00:02.00]B"}""")!!.synced)
        assertEquals(listOf("A", "", "B"), texts(entry("""{"plainLyrics":"A\n\nB","syncedLyrics":null}""")!!))
        assertTrue(entry("""{"instrumental":true,"plainLyrics":null}""")!!.instrumental)
        assertNull(entry("""{"plainLyrics":"","syncedLyrics":""}"""))
    }

    @Test
    fun titlesForSearching() {
        assertEquals("Song", cleanTitle("Song (Remastered 2011)"))
        assertEquals("Song", cleanTitle("Song - 2009 Remaster"))
        assertEquals("Song", cleanTitle("Song [Bonus Track] (feat. Someone)"))
        assertEquals("Song (Part 2)", cleanTitle("Song (Part 2)"))
        assertEquals("Rock - Paper", cleanTitle("Rock - Paper"))
    }

    @Test
    fun textEncodings() {
        fun bytes(vararg b: Int) = ByteArray(b.size) { b[it].toByte() }
        assertEquals("hi", decodeText(bytes(0xEF, 0xBB, 0xBF, 'h'.code, 'i'.code)))
        assertEquals("hi", decodeText(bytes(0xFF, 0xFE, 'h'.code, 0, 'i'.code, 0)))
        assertEquals("caf\u00e9 \u201cq\u201d", decodeText(bytes('c'.code, 'a'.code, 'f'.code, 0xE9, ' '.code, 0x93, 'q'.code, 0x94)))
    }

    private val meta = """{"MediaContainer":{"Metadata":[{"Media":[{"Part":[{"Stream":[
        {"streamType":4,"id":1,"key":"/library/streams/1","codec":"txt"},{"streamType":4,"id":2,"key":"/library/streams/2","codec":"lrc"}]}]}]}]}}"""

    @Test
    fun takesPlexsSyncedLyricsFirst() = FakePlex {
        when (it.route) {
            "GET /library/metadata/5" -> meta
            "GET /library/streams/2" -> "[00:02.00]Synced"
            "GET /library/streams/1" -> "Plain"
            else -> null
        }
    }.use {
        val l = LyricsFinder(it.client()).fromPlex(song(5))!!
        assertEquals(listOf("Synced"), texts(l))
        assertEquals("Plex", l.source)
        assertEquals(2, it.asked.size)
    }

    @Test
    fun searchesForTheClosestSongUnlessTurnedOff() = FakePlex {
        if (it.route == "GET /search") """[{"duration":300,"syncedLyrics":"[00:01.00]Far"},{"duration":201,"plainLyrics":"Near"},{"duration":203,"syncedLyrics":"[00:01.00]Synced"}]""" else null
    }.use {
        val c = it.client()
        val finder = LyricsFinder(c, it.url)
        val t = song(5, "Song (Remastered)").copy(album = "Album", durationMs = 200_000)
        assertEquals(listOf("Synced"), texts(finder.online(t)!!))
        assertEquals("Song", it.asked.last().param("track_name"))
        assertTrue("the Plex sign-in stays out of it", it.asked.none { r -> r.getHeader("X-Plex-Token") != null })
        val before = it.asked.size
        c.settings.setLyricsOnline(false)
        assertNull(finder.online(t))
        assertEquals(before, it.asked.size)
    }
}
