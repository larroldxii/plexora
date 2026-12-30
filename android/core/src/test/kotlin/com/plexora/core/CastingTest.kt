package com.plexora.core

import com.plexora.core.PlexClient.PlayState
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import kotlin.concurrent.thread

class CastingTest {
    /** A pretend server that keeps a play queue, and a player on it that takes commands. */
    private class House {
        var queue = mutableListOf<Pair<Int, Int>>() // Plex's number for the entry, and the song
        var id = 70
        var version = 1
        private var items = 900
        var timeline = ""
        val told = ArrayList<String>()

        private fun keys(r: RecordedRequest) = r.param("uri")!!.substringAfterLast('/').split(',').map { items++ to it.toInt() }

        val plex = FakePlex { r ->
            val path = r.requestUrl!!.pathSegments
            when {
                r.route == "GET /api/v2/resources" -> """[
                    {"clientIdentifier":"me","name":"This one","provides":"player"},
                    {"clientIdentifier":"srv","name":"Attic","provides":"server"},
                    {"clientIdentifier":"tv","name":"TV","product":"Plex for Android (TV)","provides":"client,player","presence":true,"connections":[]},
                    {"clientIdentifier":"off","name":"Office PC","product":"Plexora","provides":"player","presence":true,"connections":[{"uri":"http://127.0.0.1:2","local":true}]},
                    {"clientIdentifier":"amp","name":"Desk","product":"Plexamp","provides":"player","presence":false,"connections":[
                      {"uri":"http://127.0.0.1:${r.requestUrl!!.port}","local":false},{"uri":"http://127.0.0.1:2/","local":true},{"uri":"https://relay","relay":true}]}]"""
                r.route == "GET /resources" -> "<MediaContainer/>"
                path[0] == "player" && path.last() == "poll" -> "<MediaContainer><Timeline type=\"video\" state=\"stopped\"/>$timeline</MediaContainer>"
                path[0] == "player" -> "".also { told += path.last() + listOf("offset", "playQueueItemID", "volume", "repeat", "shuffled").mapNotNull { k -> r.param(k)?.let { " $k=$it" } }.joinToString("") }
                r.route == "POST /playQueues" -> {
                    queue = keys(r).toMutableList()
                    id++
                    """{"MediaContainer":{"playQueueID":$id}}"""
                }
                path[0] != "playQueues" -> null
                r.method == "GET" -> """{"MediaContainer":{"playQueueID":$id,"playQueueVersion":$version,"Metadata":[${queue.joinToString(",") { (i, k) -> """{"ratingKey":"$k","playQueueItemID":$i,"title":"Song $k"}""" }}]}}"""
                r.method == "DELETE" -> "".also { queue.removeAll { it.first == path[3].toInt() }; version++ }
                path.last() == "move" -> "".also {
                    val e = queue.first { it.first == path[3].toInt() }
                    queue.remove(e)
                    queue.add(queue.indexOfFirst { it.first == r.param("after")!!.toInt() } + 1, e)
                    version++
                }
                else -> "".also { queue += keys(r); version++ }
            }
        }
        val songs get() = queue.map { it.second }
        fun changes() = plex.asked.count { it.method != "GET" }

        fun link() = Casting(plex.client { it.copy(clientId = "me") }, Speakers(plex.client(), { emptyList() })).open(CastTarget("amp", "Desk", "Plexamp", listOf(plex.url)))
    }

    private fun queue(n: Int) = Queue().play(List(n) { song(100 + it) })
    private fun CastLink.play(q: Queue, at: Long = 0) = play(q.items, q.index, at, q.repeat)
    private fun CastLink.update(q: Queue) = update(q.items, q.index, q.repeat)

    @Test
    fun listsThePlayersThatAnswer() {
        val h = House()
        val plex = h.plex.client { it.copy(clientId = "me") }
        assertEquals(
            listOf(CastTarget("amp", "Desk", "Plexamp", listOf("http://127.0.0.1:2", h.plex.url))),
            Casting(plex, Speakers(plex, { emptyList() })).targets(),
        )
        // (an old address may be someone else's by now)
        assertNull(h.plex.asked.single { it.route == "GET /resources" }.getHeader("X-Plex-Token"))
    }

    @Test
    fun aPlayersQueueFollowsThisOne() {
        val h = House()
        val link = h.link()
        var q = queue(6).jump(2)
        link.play(q, 5000)
        assertEquals(listOf(101, 102, 103, 104, 105), h.songs)
        assertEquals("playMedia offset=5000 repeat=0 shuffled=0", h.told.single())

        fun changed(new: Queue, what: String) {
            q = new
            link.update(q)
            val on = h.songs.indexOf(q.current!!.track.key.toInt())
            assertEquals(what, q.items.drop(q.index).map { it.track.key.toInt() }, h.songs.drop(on))
        }
        changed(q.addNext(listOf(song(200), song(201))), "added next")
        changed(q.addLast(listOf(song(202))), "added last")
        changed(q.remove(q.items[3].id), "removed")
        val before = h.changes()
        changed(q.move(2, 6), "moved")
        assertEquals(1, h.changes() - before)
        assertEquals("refreshPlayQueue shuffled=0", h.told.last())
        // On to the next: what has played stays there.
        val told = h.told.size
        changed(q.next()!!, "next")
        assertEquals(told, h.told.size)
        link.shuffled(true)
        changed(q.shuffle(kotlin.random.Random(3)), "shuffled")
        assertEquals("refreshPlayQueue shuffled=1", h.told.last())
        // Told too when the songs stay as they are, and only once.
        link.shuffled(false)
        link.update(q)
        assertEquals("refreshPlayQueue shuffled=0", h.told.last())
        val all = h.told.size
        link.update(q)
        assertEquals(all, h.told.size)
        changed(q.clearUpNext(), "cleared")

        link.skipTo(q.items, q.index, q.repeat)
        assertEquals("skipTo playQueueItemID=${h.queue.first { it.second == q.current!!.track.key.toInt() }.first}", h.told.last())
        link.seek(9000)
        link.volume(40)
        assertEquals(listOf("seekTo offset=9000", "setParameters volume=40"), h.told.takeLast(2))
    }

    @Test
    fun aLongQueueGoesOverBitByBit() {
        val h = House()
        val link = h.link()
        var q = queue(300)
        link.play(q)
        assertEquals(100, h.songs.size)
        val before = h.changes()
        repeat(40) { q = q.next()!!; link.update(q) }
        assertEquals(before, h.changes())
        repeat(20) { q = q.next()!!; link.update(q) }
        assertEquals((100 until h.songs.size + 100).toList(), h.songs)
        assertTrue("${h.songs.size}", h.songs.size > 140)
        // All of it in another order.
        q = q.shuffle(kotlin.random.Random(5))
        link.update(q)
        assertEquals(q.items.take(100).map { it.track.key.toInt() }, h.songs.dropWhile { it != 160 })
    }

    @Test
    fun aPlayerSaysWhatItPlays() {
        val h = House()
        val link = h.link()
        val q = queue(3)
        link.play(q)
        val (item, key) = h.queue[1]
        h.timeline = """<Timeline type="music" state="playing" time="61000" duration="200000" ratingKey="$key" playQueueItemID="$item" playQueueID="${h.id}" playQueueVersion="1" volume="35"/>"""
        assertEquals(Said(PlayState.PLAYING, q.items[1].id, 61_000, 35), link.look())
        // Someone adds a song from another controller.
        h.queue.add(2, 999 to 500)
        h.version = 2
        h.timeline = h.timeline.replace("playQueueVersion=\"1\"", "playQueueVersion=\"2\"")
        val theirs = link.look().queue!!
        assertEquals(listOf(q.items[0].id, q.items[1].id, null, q.items[2].id), theirs.songs.map { it.first })
        assertEquals("Song 500", theirs.songs[2].second.title)
        assertEquals(1, theirs.on)
        val new = q.jump(q.items[1].id).adopt(theirs)
        link.named(new.items.map { it.id })
        assertEquals(listOf("100", "101", "500", "102"), new.items.map { it.track.key })
        assertNull(link.look().queue)
        // (nothing to change back)
        val before = h.changes()
        link.update(new)
        assertEquals(before, h.changes())
        h.timeline = """<Timeline type="music" state="stopped"/>"""
        assertEquals(PlayState.STOPPED, link.look().state)
    }

    // ---------- speakers ----------

    private val wiim = """<?xml version="1.0"?><root xmlns="urn:schemas-upnp-org:device-1-0"><device>
        <deviceType>urn:schemas-upnp-org:device:MediaRenderer:1</deviceType><friendlyName>WiiM Pro</friendlyName>
        <manufacturer>Linkplay Technology Inc.</manufacturer><modelName>WiiM Pro Receiver</modelName><UDN>uuid:FF98-1</UDN><serviceList>
        <service><serviceType>urn:schemas-upnp-org:service:AVTransport:1</serviceType><controlURL>/upnp/control/rendertransport1</controlURL></service>
        <service><serviceType>urn:schemas-upnp-org:service:ConnectionManager:1</serviceType><controlURL>/upnp/control/renderconnmgr1</controlURL></service>
        <service><serviceType>urn:schemas-upnp-org:service:RenderingControl:1</serviceType><controlURL>/upnp/control/rendercontrol1</controlURL></service>
        </serviceList></device></root>"""

    @Test
    fun readsASpeakersDescription() {
        val d = speakerInfo(wiim, "http://192.168.1.9:49152/description.xml")!!
        assertEquals(listOf("WiiM Pro", "WiiM Pro Receiver", "uuid:FF98-1"), listOf(d.name, d.model, d.udn))
        assertEquals("http://192.168.1.9:49152/upnp/control/rendertransport1", d.transport)
        assertTrue(d.volume!!.endsWith("/rendercontrol1"))
        // Not one that plays, a Plex app, or one that sends commands somewhere else.
        assertNull(speakerInfo(wiim.replace("MediaRenderer", "MediaServer"), "http://192.168.1.9/d.xml"))
        assertNull(speakerInfo(wiim.replace("Linkplay Technology Inc.", "Plex, Inc."), "http://192.168.1.9/d.xml"))
        assertNull(speakerInfo(wiim.replace("/upnp/control/rendertransport1", "http://evil.example/x"), "http://192.168.1.9/d.xml"))
        assertEquals(listOf(205_000L, 7_500L, null), listOf("0:03:25", "00:00:07.500", "NOT_IMPLEMENTED").map(::fromHms))
        assertEquals("01:02:05", toHms(3_725_999))
        assertEquals("A &amp; B", xmlText("<a><Res>x</Res><R b='1'>A &amp;amp; B</R></a>", "R"))
    }

    /** A pretend speaker: what it's playing, what's lined up, and every command it got. */
    private inner class Box : AutoCloseable {
        var uri = ""
        var next = ""
        var state = "STOPPED"
        var rel = 0L
        var volume = 30
        var noNext = false
        val log = ArrayList<String>()
        private val web = MockWebServer().apply {
            dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest) = answer(request)
            }
            start(InetAddress.getByName("127.0.0.1"), 0)
        }
        val url = "http://127.0.0.1:${web.port}/d.xml"
        var time = 0L

        private fun answer(r: RecordedRequest): MockResponse {
            val action = r.getHeader("SOAPACTION").orEmpty().substringAfter('#').trim('"')
            val body = r.body.readUtf8()
            fun arg(n: String) = xmlText(body, n)
            val out = when (action) {
                "" -> wiim
                "GetProtocolInfo" -> "<Sink>http-get:*:audio/flac:*,http-get:*:audio/mpeg:*</Sink>"
                "GetTransportInfo" -> "<CurrentTransportState>$state</CurrentTransportState>"
                "GetPositionInfo" -> "<TrackURI>${xmlEscape(uri)}</TrackURI><RelTime>${toHms(rel)}</RelTime>"
                "GetVolume" -> "<CurrentVolume>$volume</CurrentVolume>"
                else -> {
                    log += (action + " " + arg("CurrentURI") + arg("NextURI") + arg("Target") + arg("DesiredVolume")).trim()
                    when (action) {
                        "SetAVTransportURI" -> { uri = arg("CurrentURI"); next = ""; rel = 0; state = "STOPPED" }
                        "SetNextAVTransportURI" -> if (noNext) return MockResponse().setResponseCode(500) else next = arg("NextURI")
                        "Play" -> state = "PLAYING"
                        "Pause" -> state = "PAUSED_PLAYBACK"
                        "Stop" -> state = "STOPPED"
                        "Seek" -> rel = fromHms(arg("Target"))!!
                        "SetVolume" -> volume = arg("DesiredVolume").toInt()
                    }
                    ""
                }
            }
            return MockResponse().setBody(out)
        }

        fun link(): Speaker {
            val plex = FakePlex { null }.client()
            val target = CastTarget("upnp:x", "WiiM Pro", "", listOf(url))
            return Speaker(plex, UpnpLine(plex.http, "WiiM Pro", speakerInfo(wiim, url)!!), target, "http://192.168.1.2:32400") { time }
        }

        /** Goes on to what's lined up, as it does by itself. */
        fun goOn() {
            uri = next
            next = ""
            rel = 0
        }

        override fun close() = web.shutdown()
    }

    private val four = Queue().play(listOf("flac", "opus", "flac", "mp3").mapIndexed { i, c -> song(101 + i, "Song & co").copy(codec = c, part = "/parts/$i", durationMs = 100_000, channels = 2, sampleRate = 44_100) })
    private fun id(i: Int) = four.items[i].id

    @Test
    fun walksASpeakerThroughTheQueue() = Box().use { box ->
        val s = box.link()
        s.play(four, 61_000)
        // The original, from the server's address at home, named so it's known again.
        assertTrue(box.uri, box.uri.startsWith("http://192.168.1.2:32400/parts/0?") && box.uri.endsWith("plexoraItem=${id(0)}"))
        // Playing: it goes to where the song was, then lines up the next (as MP3: it doesn't take Opus).
        assertEquals(Said(PlayState.PLAYING, id(0), 61_000, 30), s.look())
        assertTrue("Seek 00:01:01" in box.log)
        s.look()
        assertTrue(box.next, "/music/:/transcode/" in box.next && "session=plexora-${id(1)}" in box.next)
        // It goes on by itself: known, from the start, and the one after lined up.
        box.time += 39_000
        box.goOn()
        assertEquals(Said(PlayState.PLAYING, id(1), 0, 30), s.look())
        s.look()
        assertTrue(box.next, box.next.endsWith("plexoraItem=${id(2)}"))
        // The one lined up is taken out: another is, and when that comes too late, it's sent.
        val q = four.jump(id(1)).remove(id(2))
        s.update(q.items, q.index, q.repeat)
        box.goOn()
        assertEquals(id(3), s.look().item)
        assertTrue(box.uri, box.uri.endsWith("plexoraItem=${id(3)}"))
        // Paused, on again, and the volume.
        s.look()
        s.pause()
        assertEquals(PlayState.PAUSED, s.look().state)
        s.resume()
        s.volume(12)
        assertEquals(12, box.volume)
        assertEquals(PlayState.PLAYING, s.look().state)
        // The end.
        box.time += 99_000
        box.rel = 99_000
        s.look()
        box.state = "STOPPED"
        assertEquals(PlayState.STOPPED, s.look().state)
    }

    @Test
    fun aSpeakerThatTakesNoNextSongIsSentIt() = Box().use { box ->
        box.noNext = true
        val s = box.link()
        s.play(four)
        s.look()
        assertEquals(1, box.log.count { it.startsWith("SetNext") })
        box.time += 97_000
        box.state = "STOPPED"
        assertEquals(id(1), s.look().item)
        assertEquals("PLAYING", box.state)
        // One it can't play: after a while, the one after that.
        box.state = "STOPPED"
        box.time += 5_000
        assertEquals(id(1), s.look().item)
        box.time += 8_000
        assertEquals(id(2), s.look().item)
        // Stopped halfway (on the speaker): that's that.
        s.look()
        box.time += 20_000
        box.state = "STOPPED"
        assertEquals(PlayState.STOPPED, s.look().state)
    }

    @Test
    fun aSpeakerPlaysSomethingElse() = Box().use { box ->
        val s = box.link()
        s.play(four)
        s.look()
        box.uri = "http://radio.example/live"
        box.time += 13_000
        s.look()
        box.time += 5_000
        assertThrows(TakenOverException::class.java) { s.look() }
        Unit
    }

    @Test
    fun findsASpeakerOnTheNetwork() = Box().use { box ->
        val here = InetAddress.getByName("127.0.0.1") as Inet4Address
        DatagramSocket(InetSocketAddress(here, 0)).use { socket ->
            thread(isDaemon = true) {
                val p = DatagramPacket(ByteArray(2000), 2000)
                socket.receive(p)
                val question = String(p.data, 0, p.length)
                fun say(at: String) = "HTTP/1.1 200 OK\r\nST: urn:schemas-upnp-org:device:MediaRenderer:1\r\nLOCATION: $at\r\n\r\n".toByteArray().let { socket.send(DatagramPacket(it, it.size, p.socketAddress)) }
                if (question.startsWith("M-SEARCH")) {
                    say("http://192.0.2.1/elsewhere.xml")
                    say(box.url)
                }
            }
            val speakers = Speakers(FakePlex { null }.client(), { listOf(here) }, socket.localSocketAddress as InetSocketAddress)
            assertEquals(listOf(CastTarget("upnp:uuid:FF98-1", "WiiM Pro", "WiiM Pro Receiver", listOf(box.url))), speakers.find())
        }
    }

    @Test
    fun movesAsFewAsItCan() {
        assertEquals(setOf(4), outOfOrder(listOf(0, 1, 4, 2, 3)))
        assertEquals(setOf(0), outOfOrder(listOf(1, 2, 3, 0)))
        assertEquals(emptySet<Int>(), outOfOrder(emptyList()))
    }
}
