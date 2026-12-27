package com.plexora.core

import com.plexora.core.PlexClient.PlayState.PLAYING
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class MissedPlaysTest {
    private val file = File(tempDir(), "missed.json")
    private var server = "srv"
    private var plays = MissedPlays(file) { server }

    /** What the server counted, by the rule a real one (1.43) goes by. */
    private val counted = ArrayList<String>()
    private val early = HashSet<String>()
    private fun serverHears(p: Playing) {
        val at = p.positionMs.toDouble() / p.durationMs
        if (at > 0 && at < 0.5) early += p.key
        if (at >= 0.9 && early.remove(p.key)) counted += p.key
    }

    private var now: Playing? = null
    private var reach = true
    private var clock = 1_700_000_000L
    private val reporter = PlayReporter({
        if (reach) serverHears(it)
        plays.told(it, reach)
        null
    }, {})

    /** Plays a song of [length] seconds, reachable when [online] says so for the second it's at. */
    private fun song(key: String, length: Int = 200, from: Int = 0, to: Int = length, online: (Int) -> Boolean) {
        for (s in from until to) {
            now = Playing(key, PLAYING, s * 1000L, length * 1000L)
            tick(online(s))
        }
    }

    private fun tick(online: Boolean) {
        reach = online
        clock++
        plays.watch(now, clock)
        reporter.tick(now, clock * 1000)
    }

    private fun stop(online: Boolean) {
        now = null
        tick(online)
    }

    private fun send() = plays.send(now) { m ->
        serverHears(Playing(m.key, PLAYING, m.durationMs / 4, m.durationMs))
        serverHears(Playing(m.key, PLAYING, m.durationMs, m.durationMs))
    }

    @Test
    fun everyPlayIsCountedOnceWhereverTheConnectionBreaks() {
        for (gone in 0..200 step 7) for (back in gone..210 step 7) {
            counted.clear()
            early.clear()
            song("a") { it !in gone until back }
            song("b") { true }
            stop(true)
            send()
            assertEquals("gone $gone to $back", listOf("a", "b"), counted.sorted())
            assertTrue(plays.all.isEmpty())
        }
    }

    @Test
    fun offlinePlaysAreKeptUntilTheServerIsBack() {
        song("a") { false }
        song("a") { false } // twice in a row
        song("b", to = 100) { false } // skipped
        song("c", from = 150) { false } // only its end
        song("d") { false }
        assertEquals("the one still playing waits", listOf("a", "a"), sent())
        stop(false)
        plays.save()
        plays = MissedPlays(file) { server }
        assertEquals(listOf("a", "a", "d"), plays.all.map { it.key })
        assertTrue(plays.all[0].at in 1_700_000_170..1_700_000_190)
        assertFalse(plays.send(null) { throw NoServerException("no") })
        assertEquals(3, plays.all.size)
        server = "other"
        assertEquals(emptyList<String>(), sent())
        server = "srv"
        send()
        assertEquals(listOf("a", "a", "d"), counted)
        assertEquals(0, MissedPlays(file) { server }.all.size)
    }

    /** What would be sent now, without it arriving. */
    private fun sent(): List<String> = ArrayList<String>().also { l ->
        plays.send(now) {
            l += it.key
            throw PlexException("not now")
        }
    }

    @Test
    fun aSongThatIsGoneIsForgottenAndManyGoAFewAtATime() {
        repeat(45) { song("$it", 20) { false } }
        stop(false)
        var asked = 0
        assertTrue(plays.send(null) { asked++; if (it.key == "3") throw NotThereException("gone") })
        assertEquals(20, asked)
        assertTrue(plays.send(null) {})
        assertFalse(plays.send(null) {})
        assertEquals(0, plays.all.size)
    }

    @Test
    fun theServerIsToldOfTheStartAndTheEnd() = FakePlex { "" }.use { plex ->
        plex.client().played(MissedPlay("srv", "5", 200_000, 1_700_000_000))
        assertEquals(listOf("playing 50000", "stopped 200000"), plex.asked.map { "${it.param("state")} ${it.param("time")}" })
        assertTrue(plex.asked.all { it.route == "GET /:/timeline" && it.param("ratingKey") == "5" && it.param("offline") == "1" })
    }
}
