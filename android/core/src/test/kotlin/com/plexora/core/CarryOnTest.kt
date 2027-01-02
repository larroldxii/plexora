package com.plexora.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import kotlin.random.Random

class CarryOnTest {
    /** A pretend Plex that keeps the queue's playlist. */
    private class Server {
        @Volatile var kept: String? = null
        @Volatile var made = false
        @Volatile var down = false
        var time = 1_800_000_000_000L
        val plex = FakePlex { r ->
            if (down) null else when (r.route) {
                "GET /playlists" -> """{"MediaContainer":{"Metadata":[{"ratingKey":"5","title":"Plexora Queue","summary":"My own list"}${if (made) """,{"ratingKey":"9","title":"Plexora Queue","summary":"${kept.orEmpty()}"}""" else ""}]}}"""
                "GET /library/sections/1/all" -> """{"MediaContainer":{"Metadata":[{"ratingKey":"100"}]}}"""
                "GET /identity" -> """{"MediaContainer":{"machineIdentifier":"abc"}}"""
                "POST /playlists" -> """{"MediaContainer":{"Metadata":[{"ratingKey":"9"}]}}""".also { made = true }
                "PUT /playlists/9" -> "".also { kept = r.param("summary") }
                "GET /playlists/9" -> """{"MediaContainer":{"Metadata":[{"summary":"${kept.orEmpty()}"}]}}"""
                "DELETE /playlists/9" -> "".also { made = false; kept = null }
                else -> null
            }
        }
        val text get() = CarryOn.BOX.unpack(kept!!)

        fun device(kind: String = "phone", dir: File = tempDir(), ahead: Long = 0) = CarryOn(plex.client(), File(dir, "carry.json"), kind, { "" }) { time + ahead }
        fun CarryOn.plays(q: Queue, at: Long = 1000, playing: Boolean = false, over: Boolean = false) {
            time += 60_000
            played()
            send(q, at, playing, over)
        }
    }

    private val queue = Queue().play((1..4).map { song(it) }, 1, from = "901")

    @Test
    fun theOtherDeviceIsOfferedWhatPlayedLast() = with(Server()) {
        val (phone, tablet) = device() to device("tablet")
        assertNull(phone.offer())
        phone.plays(queue, 83_000)
        assertNull("its own isn't", phone.offer())
        val o = tablet.offer()!!
        assertEquals("your other phone", o.from)
        assertEquals(LeftOff.Left(listOf("1", "2", "3", "4"), 1, 83_000, Repeat.OFF, null, "901"), o.queue)
        // Played on meanwhile, it goes on from there.
        phone.plays(queue.next()!!, 5_000)
        assertEquals(2, tablet.latest(o).queue!!.index)
        // Once it plays here, it's the other's turn.
        tablet.plays(queue.next()!!, 9_000, playing = true)
        assertNull(tablet.offer())
        assertEquals("your tablet" to true, phone.offer()!!.let { it.from to it.playing })
        // Played out, or cleared: nothing to go on with.
        tablet.plays(queue, over = true)
        assertNull(phone.offer())
    }

    /** The same text as the page check has for Windows (tests/ui/smoke.mjs). */
    @Test
    fun readsAndWritesWhatWindowsDoes() {
        val text = """{"v":1,"id":"pc","by":"computer","name":"Den","t":1800000000,"q":[3,1,4,2],"i":1,"p":83000,"r":"all","u":[1,3,0,2],"f":"901"}"""
        val o = CarryOn.unpack(text)!!
        assertEquals("Den", o.from)
        assertEquals(text, CarryOn.pack(o))
        val q = queue.carried(o.queue!!.songs.map { song(it.toInt()) }, o.queue!!)
        assertEquals(listOf("3", "1", "4", "2") to "1", q.items.map { it.track.key } to q.current!!.track.key)
        assertEquals(listOf("1", "2", "3", "4"), q.unshuffle().items.map { it.track.key })
        assertEquals(o.queue, CarryOn.left(q, 83_000))
        for (bad in listOf("", "[]", "{}", text.replace("\"v\":1", "\"v\":2"), text.replace("\"i\":1", "\"i\":4"))) assertNull(bad, CarryOn.unpack(bad))
        assertNull("an order that doesn't fit is left out", CarryOn.unpack(text.replace("[1,3,0,2]", "[1,3,0,9]"))!!.queue!!.order)
    }

    @Test
    fun songsThatAreGoneAreLeftOut() {
        val l = LeftOff.Left(listOf("3", "1", "4", "2"), 1, 83_000, Repeat.OFF, listOf(1, 3, 0, 2))
        assertEquals(LeftOff.Left(listOf("1", "4", "2"), 0, 83_000, Repeat.OFF, listOf(0, 2, 1)), l.having(setOf("1", "2", "4")))
        assertEquals("the one that was on: the next, from its start", LeftOff.Left(listOf("3", "4"), 1, 0, Repeat.OFF, listOf(0, 1)), l.having(setOf("3", "4")))
        assertNull(l.having(setOf("3")))
    }

    @Test
    fun turnedDownItIsNotOfferedAgain() = with(Server()) {
        val (phone, tablet) = device() to device("tablet")
        phone.plays(queue)
        tablet.turnDown(tablet.offer()!!)
        assertNull(tablet.offer())
        phone.plays(queue)
        assertNull("nor as it plays on", tablet.offer())
        time += 3600_000
        phone.plays(queue)
        assertTrue(tablet.offer() != null)
        time += 31 * 86_400_000L
        assertNull("too long ago", tablet.offer())
    }

    /** What played while Plex was away is told later, unless another device has played since. */
    @Test
    fun withPlexAwayItIsToldLater() = with(Server()) {
        val dir = tempDir()
        val (phone, tablet) = device(dir = dir) to device("tablet")
        tablet.plays(queue)
        down = true
        try {
            phone.plays(queue, 7_000)
            throw AssertionError("it went")
        } catch (e: IOException) {
            assertTrue(phone.unsent)
        }
        down = false
        val again = device(dir = dir)
        assertTrue("also after a restart", again.unsent)
        assertNull("the tablet's is older", again.offer())
        again.send(queue, 7_000, false, false)
        assertFalse(again.unsent)
        assertEquals(7_000, tablet.offer()!!.queue!!.positionMs)
    }

    /** One whose clock is behind still counts as the last to play, once it has seen the other's. */
    @Test
    fun clocksMayDiffer() = with(Server()) {
        val (phone, tablet) = device(ahead = 300_000) to device("tablet")
        phone.plays(queue)
        tablet.offer()
        tablet.plays(queue)
        assertNull(tablet.offer())
        assertTrue(phone.offer() != null)
    }

    @Test
    fun turnedOffNothingIsKeptOrOffered() = with(Server()) {
        val (phone, tablet) = device() to device("tablet")
        phone.plays(queue)
        tablet.turn(false)
        assertNull(tablet.offer())
        assertTrue("it's the phone's", made)
        phone.turn(false)
        assertFalse(made)
        phone.plays(queue)
        assertFalse(made)
    }

    /** Plex keeps up to 32,000 characters. */
    @Test
    fun aVeryLongQueueFits() {
        val all = Queue().play(List(12_000) { song(Random(it).nextInt(100_000, 9_999_999)) }, 5_000, shuffle = true)
        val q = (1..3_000).fold(all) { a, _ -> a.next()!! }
        val l = CarryOn.left(q, 1)!!
        assertEquals(CarryOn.MOST, l.songs.size)
        assertEquals(q.current!!.track.key, l.songs[l.index])
        assertEquals(l.songs.indices.toSet(), l.order!!.toSet())
        val size = CarryOn.BOX.pack(CarryOn.pack(LeftOff("x".repeat(36), "phone", "", 1_800_000_000, true, l))).length
        assertTrue("$size", size < 30_000)
    }
}
