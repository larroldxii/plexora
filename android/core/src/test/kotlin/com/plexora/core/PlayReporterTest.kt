package com.plexora.core

import com.plexora.core.PlexClient.PlayState.PAUSED
import com.plexora.core.PlexClient.PlayState.PLAYING
import com.plexora.core.PlexClient.PlayState.STOPPED
import org.junit.Assert.assertEquals
import org.junit.Test

class PlayReporterTest {
    private val sent = ArrayList<Playing>()
    private val reasons = ArrayList<String>()
    private var answer: String? = null
    private val r = PlayReporter({ sent += it; answer }, { reasons += it })
    private fun at(key: String, second: Int, state: PlexClient.PlayState = PLAYING, position: Int = second) =
        r.tick(Playing(key, state, position * 1000L, 200_000), second * 1000L)

    @Test
    fun reportsEveryFiveSecondsAndOnChanges() {
        for (s in 0..10) at("1", s)
        assertEquals(listOf(0L, 5000L, 10000L), sent.map { it.positionMs })
        at("1", 11, PAUSED)
        at("1", 12, PAUSED, 11)
        assertEquals(PAUSED, sent.last().state)
        assertEquals(4, sent.size)
        at("1", 13, PAUSED, 90)
        assertEquals("a seek is told at once", 90_000L, sent.last().positionMs)
    }

    @Test
    fun endsASongWhereItWasLastSeen() {
        for (s in 0..3) at("1", s)
        at("2", 4, position = 0)
        assertEquals(listOf(PLAYING, STOPPED, PLAYING), sent.map { it.state })
        assertEquals(3000L, sent[1].positionMs)
        r.tick(null, 5000)
        assertEquals(STOPPED, sent.last().state)
        assertEquals("2", sent.last().key)
    }

    @Test
    fun aStopFromTheDashboardIsQuietUntilPlayedAgain() {
        answer = "Bedtime"
        at("1", 0)
        assertEquals(listOf("Bedtime"), reasons)
        answer = null
        sent.clear()
        for (s in 1..60) at("1", s, PAUSED)
        assertEquals(0, sent.size)
        at("1", 61)
        assertEquals(PLAYING, sent.single().state)
    }
}
