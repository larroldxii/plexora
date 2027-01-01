package com.plexora.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class QueueTest {
    private val songs = (1..6).map { song(it) }
    private fun Queue.keys() = items.map { it.track.key.toInt() }
    private fun Queue.on() = current?.track?.key?.toInt()

    @Test
    fun playsOnToTheEnd() {
        var q = Queue().play(songs, 4)
        assertEquals(5, q.on())
        q = q.next(ended = true)!!
        assertEquals(6, q.on())
        assertNull(q.next(ended = true))
        assertEquals(1, q.copy(repeat = Repeat.ALL).next(ended = true)!!.on())
        assertEquals(6, q.copy(repeat = Repeat.ONE).next(ended = true)!!.on())
        assertEquals(1, q.copy(repeat = Repeat.ONE).next()!!.on())
    }

    @Test
    fun shufflesAfterTheSongPlayingAndBack() {
        val q = Queue().play(songs, 2).shuffle(Random(1))
        assertEquals(3, q.on())
        assertEquals(0, q.index)
        assertEquals((1..6).toSet(), q.keys().toSet())
        assertTrue(q.shuffled)
        val back = q.next()!!.unshuffle()
        assertEquals((1..6).toList(), back.keys())
        assertEquals(q.next()!!.on(), back.on())
        assertFalse(back.shuffled)
    }

    @Test
    fun songsAddedWhileShuffledFindTheirPlace() {
        val q = Queue().play(songs, 2).shuffle(Random(1)).addNext(listOf(song(50))).addLast(listOf(song(60)))
        assertEquals(50, q.keys()[1])
        assertEquals(listOf(1, 2, 3, 50, 4, 5, 6, 60), q.unshuffle().keys())
    }

    @Test
    fun removingKeepsTheRightSongOn() {
        val q = Queue().play(songs, 2)
        assertEquals(3, q.remove(q.items[0].id).on())
        assertEquals(3, q.remove(q.items[5].id).on())
        assertEquals(4, q.remove(q.items[2].id).on())
        val one = Queue().play(songs.take(1))
        assertNull(one.remove(one.items[0].id).current)
    }

    @Test
    fun movingKeepsTheSameSongOn() {
        val q = Queue().play(songs, 2)
        assertEquals(3, q.move(5, 0).on())
        assertEquals(listOf(6, 1, 2, 3, 4, 5), q.move(5, 0).keys())
        assertEquals(3, q.move(2, 4).on())
    }

    @Test
    fun theSameSongTwiceIsTwoEntries() {
        val q = Queue().play(listOf(song(1), song(1)))
        assertEquals(1, q.remove(q.items[1].id).items.size)
        assertEquals(2, q.items.map { it.id }.toSet().size)
    }

    @Test
    fun clearsWhatsNext() {
        val q = Queue().play(songs, 2).shuffle(Random(3)).addNext(listOf(song(9))).clearUpNext()
        assertEquals(listOf(3), q.keys())
        assertEquals(listOf(3), q.unshuffle().keys())
    }

    @Test
    fun findsTheSongsThatAreHere() {
        val q = Queue().play(songs, 2)
        fun here(vararg keys: Int): (Track) -> Boolean = { it.key.toInt() in keys }
        assertEquals(5, q.nextHere(here(1, 3, 5, 6))!!.on())
        assertNull(q.nextHere(here(1, 3)))
        assertEquals(1, q.copy(repeat = Repeat.ALL).nextHere(here(1, 3))!!.on())
        assertNull(q.copy(repeat = Repeat.ALL).nextHere(here(3)))
        assertEquals(1, q.previousHere(here(1, 3, 5))!!.on())
        assertNull(q.previousHere(here(3, 5)))
    }

    @Test
    fun isKeptAsItWas() {
        val q = Queue().play(songs, 2).shuffle(Random(1)).copy(repeat = Repeat.ALL)
        val back = json.decodeFromString<Queue>(json.encodeToString(Queue.serializer(), q))
        assertEquals(q, back)
        assertEquals(8, back.addLast(listOf(song(7), song(8))).items.map { it.id }.toSet().size)
    }
}
