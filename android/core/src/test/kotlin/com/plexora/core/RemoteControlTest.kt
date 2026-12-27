package com.plexora.core

import com.plexora.core.PlexClient.PlayState
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

class RemoteControlTest {
    private fun item(n: Int) = """{"ratingKey":"${10 + n}","title":"Song $n","playQueueItemID":${900 + n}}"""
    private val plex = FakePlex { r ->
        when {
            r.route == "POST /api/v2/pins" -> """{"id":5,"code":"abc"}"""
            r.route == "GET /api/v2/pins/5" -> """{"authToken":"ptok"}"""
            r.route == "GET /devices.xml" -> """<MediaContainer><Device id="1" clientIdentifier="other"/><Device id="33" clientIdentifier="this"/></MediaContainer>"""
            r.route == "PUT /devices/33" || r.route == "DELETE /devices/33.xml" -> ""
            r.route == "GET /api/v2/user" -> """{"id":77}"""
            r.route == "GET /playQueues/4" -> """{"MediaContainer":{"playQueueID":4,"playQueueVersion":2,"playQueueSelectedItemID":901,"playQueueShuffled":true,"Metadata":[${item(0)},${item(1)},${item(2)}]}}"""
            else -> null
        }
    }
    private val client = plex.client { it.copy(playerClientId = "this", deviceName = "My phone") }
    private val orders = LinkedBlockingQueue<Order>()
    @Volatile private var shown = Shown()
    private fun remote() = RemoteControl(client, "1", { shown }, plex.url) { orders += it }
    private fun next() = orders.poll(5, TimeUnit.SECONDS)

    @Test
    fun othersFindItAndControlIt() {
        val pin = client.startPlayerPin()
        assertTrue(pin.url, "clientID=this" in pin.url)
        assertEquals("this", plex.asked.last().getHeader("X-Plex-Client-Identifier"))
        assertTrue(client.checkPlayerPin(pin.id))
        val remote = remote()
        remote.start()
        // plex.tv is told where it answers.
        val end = System.nanoTime() + 5_000_000_000
        while (plex.asked.none { it.method == "PUT" } && System.nanoTime() < end) Thread.sleep(20)
        val told = plex.asked.first { it.method == "PUT" }
        assertEquals("My phone", told.param("name"))
        assertEquals("ptok", told.getHeader("X-Plex-Token"))
        val at = "http://127.0.0.1:${told.param("Connection[][uri]")!!.substringAfterLast(':')}"

        val http = OkHttpClient()
        fun ask(path: String) = http.newCall(Request.Builder().url(at + path).header("X-Plex-Client-Identifier", "amp").build()).execute().use { it.code to it.body!!.string() }
        assertTrue("title=\"My phone\"" in ask("/resources").second)
        assertEquals(200, ask("/player/playback/playMedia?key=%2Flibrary%2Fmetadata%2F12&containerKey=%2FplayQueues%2F4%3Fown%3D1&offset=5000&repeat=2").first)
        (next() as Order.PlayQueue).let {
            assertEquals(listOf(2, 5000L, Repeat.ALL, "4"), listOf(it.start, it.offsetMs, it.repeat, it.queue.id))
            assertEquals(listOf("900" to "10", "901" to "11", "902" to "12"), it.queue.songs.map { (i, t) -> i to t.key })
            assertTrue(it.queue.shuffled)
        }
        ask("/player/playback/refreshPlayQueue?playQueueID=4&shuffled=0")
        assertEquals(false, (next() as Order.QueueChanged).shuffled)
        ask("/player/playback/refreshPlayQueue?playQueueID=4")
        assertNull((next() as Order.QueueChanged).shuffled)
        ask("/player/playback/pause")
        ask("/player/playback/seekTo?offset=61000")
        ask("/player/playback/setParameters?volume=30&shuffle=1")
        ask("/player/playback/skipTo?playQueueItemID=901&key=%2Flibrary%2Fmetadata%2F11")
        assertEquals(listOf(Order.Pause, Order.Seek(61_000), Order.Set(30, true, null), Order.SkipTo("901", "11")), List(4) { next() })
        assertEquals(500, ask("/player/playback/playMedia?containerKey=%2FplayQueues%2F9").first)
        assertEquals(404, ask("/etc/passwd").first)

        // What plays: when asked, and sent to those who subscribe.
        shown = Shown(PlayState.PAUSED, "12", 61_000, 200_000, 30, true, Repeat.ONE, "4", 2, "902")
        val t = xmlTags(ask("/player/timeline/poll?wait=0&commandID=8").second, "Timeline")[0]
        assertEquals(listOf("paused", "61000", "12", "4", "902", "30", "1", "1"), listOf("state", "time", "ratingKey", "playQueueID", "playQueueItemID", "volume", "shuffle", "repeat").map(t))
        MockWebServer().use { amp ->
            repeat(3) { amp.enqueue(MockResponse()) }
            amp.start()
            ask("/player/timeline/subscribe?port=${amp.port}&commandID=9")
            val r = amp.takeRequest(5, TimeUnit.SECONDS)!!
            assertEquals("/:/timeline", r.path)
            assertTrue("commandID=\"9\"" in r.body.readUtf8())
            shown = shown.copy(state = PlayState.PLAYING)
            remote.changed()
            assertTrue("state=\"playing\"" in amp.takeRequest(5, TimeUnit.SECONDS)!!.body.readUtf8())
        }
        remote.stop()
        client.removePlayer()
        assertEquals("DELETE /devices/33.xml", plex.asked.last { it.method == "DELETE" }.route)
        assertFalse(remote.setUp)
    }

    @Test
    fun readsWhatPlexTvPassesOn() {
        val a = RemoteControl.passedOn("""<Message command="processRemoteControlCommand"><Command path="/player/playback/seekTo" offset="61000" commandID="7" clientIdentifier="ha-1"/></Message>""")!!
        assertEquals(listOf("/player/playback/seekTo", "61000", "ha-1"), listOf(a.path, a.query["offset"], a.client))
        remote().route(a)
        assertEquals(Order.Seek(61_000), next())
        // The query can also come in the path.
        val b = RemoteControl.passedOn("""<Message command="processRemoteControlCommand"><C path="player/playback/playMedia?key=%2Flibrary%2Fmetadata%2F5&amp;offset=0"/></Message>""")!!
        assertEquals("/player/playback/playMedia" to "/library/metadata/5", b.path to b.query["key"])
        assertNull(RemoteControl.passedOn("""<Message command="somethingElse"><C path="/x"/></Message>"""))
        assertNull(RemoteControl.passedOn(""))
    }
}
