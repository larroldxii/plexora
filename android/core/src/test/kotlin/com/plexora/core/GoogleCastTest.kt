package com.plexora.core

import com.plexora.core.PlexClient.PlayState
import kotlinx.serialization.json.JsonElement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.security.KeyStore
import java.util.Collections
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import kotlin.concurrent.thread

class GoogleCastTest {
    /** A pretend Google Cast device, as strict as the real ones about what it's sent. */
    private class Nest : AutoCloseable {
        class Song(val id: Int, val url: String, val media: JsonElement)

        private val server = TLS.serverSocketFactory.createServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))
        val port = server.localPort
        val log: MutableList<String> = Collections.synchronizedList(ArrayList())

        /** The app running: its name, id and session. */
        @Volatile var app: Triple<String, String, String>? = null
        @Volatile var level = 0.3
        @Volatile var state = "IDLE"
        @Volatile var at = 0.0
        @Volatile var on = 0
        @Volatile var media = 0
        val queue: MutableList<Song> = Collections.synchronizedList(ArrayList())

        /** Kinds of music it won't play. */
        @Volatile var refuses = ""
        private var sessions = 0
        private var ids = 0
        private val open: MutableList<SSLSocket> = Collections.synchronizedList(ArrayList())
        val connections get() = open.size

        private val accepting = thread(isDaemon = true) {
            try {
                while (true) (server.accept() as SSLSocket).let { s -> open += s; thread(isDaemon = true) { try { serve(s) } catch (e: IOException) { s.close() } } }
            } catch (e: IOException) {
                // closed
            }
        }

        fun drop() = open.toList().forEach { it.close() }

        /** Goes on to what's lined up, as it does by itself. */
        fun goOn() {
            on = queue[queue.indexOfFirst { it.id == on } + 1].id
            at = 0.0
        }

        private fun serve(s: SSLSocket) {
            val input = DataInputStream(s.inputStream)
            val out = DataOutputStream(s.outputStream)
            fun say(from: String, about: String, text: String) = CastMessage(from, "*", about, text).bytes().let { out.writeInt(it.size); out.write(it); out.flush() }
            val joined = HashSet<String>()
            var told = -1
            while (true) {
                val m = CastMessage.read(ByteArray(input.readInt()).also(input::readFully))
                val d = json.parseToJsonElement(m.text)
                val type = d["type"].text
                val n = d["requestId"].text
                if (m.about.endsWith("tp.connection")) {
                    joined += m.to
                    // (a question of its own, in between)
                    say("receiver-0", "urn:x-cast:com.google.cast.tp.heartbeat", """{"type":"PING"}""")
                    continue
                }
                if (type == "PONG") continue
                check(m.to in joined) { "Spoken to before it was connected to: ${m.to}" }
                fun receiver() = say(
                    "receiver-0", m.about,
                    """{"type":"RECEIVER_STATUS","requestId":$n,"status":{"volume":{"level":$level},"applications":[${app?.let { (name, id, session) -> """{"displayName":"$name","appId":"$id","sessionId":"$session","transportId":"t-$session"}""" }.orEmpty()}]}}""",
                )
                fun media(all: Boolean) {
                    val i = queue.indexOfFirst { it.id == on }
                    val status = if (media == 0) "" else """{"mediaSessionId":$media,"playerState":"$state","currentTime":$at,"currentItemId":$on""" +
                        (if (all || told != on) ""","media":${queue[i].media}""" else "") +
                        ""","items":[${queue.drop(i).joinToString(",") { """{"itemId":${it.id},"media":${it.media}}""" }}]}"""
                    told = on
                    say(m.to, m.about, """{"type":"MEDIA_STATUS","requestId":$n,"status":[$status]}""")
                }
                if (type != "GET_STATUS") log += type + when (type) {
                    "LOAD" -> " ${d["currentTime"].text} ${d["media"]["contentType"].text}"
                    "SEEK" -> " ${d["currentTime"].text}"
                    "QUEUE_REMOVE" -> " ${d["itemIds"].items.joinToString { it.text }}"
                    else -> ""
                }
                fun add(what: JsonElement?) = Song(++ids, what["contentId"].text, what!!).also { queue += it }
                if (m.to == "receiver-0") {
                    when (type) {
                        "LAUNCH" -> {
                            say(m.to, m.about, """{"type":"LAUNCH_STATUS","requestId":$n,"status":"USER_ALLOWED"}""")
                            app = Triple("Default Media Receiver", d["appId"].text, "s${++sessions}")
                            media = 0
                            queue.clear()
                        }
                        "SET_VOLUME" -> level = d["volume"]["level"].number!!
                        "STOP" -> if (d["sessionId"].text == app?.third) { app = null; media = 0 }
                    }
                    receiver()
                    continue
                }
                if (type !in setOf("LOAD", "GET_STATUS") && d["mediaSessionId"].text != "$media" || media == 0 && type !in setOf("LOAD", "GET_STATUS")) {
                    say(m.to, m.about, """{"type":"INVALID_REQUEST","requestId":$n,"reason":"INVALID_MEDIA_SESSION_ID"}""")
                    continue
                }
                when (type) {
                    "LOAD" -> {
                        if (d["media"]["contentType"].text == refuses) {
                            say(m.to, m.about, """{"type":"LOAD_FAILED","requestId":$n}""")
                            continue
                        }
                        media++
                        queue.clear()
                        on = add(d["media"]).id
                        at = d["currentTime"].number!!
                        state = "PLAYING"
                    }
                    "QUEUE_INSERT" -> d["items"].items.forEach { check(it["itemId"] == null); add(it["media"]) }
                    "QUEUE_REMOVE" -> d["itemIds"].items.forEach { i -> queue.removeAll { "${it.id}" == i.text } }
                    "PLAY" -> state = "PLAYING"
                    "PAUSE" -> state = "PAUSED"
                    "SEEK" -> at = d["currentTime"].number!!
                }
                media(type == "GET_STATUS")
            }
        }

        val target get() = CastTarget("cast:abc", "Kitchen", "Google Nest Mini", true, listOf("cast://127.0.0.1:$port"))
        var time = 0L
        fun link(plex: PlexClient = FakePlex { null }.client()) = Speaker(plex, GoogleCastLine("Kitchen", target.uris), target, "http://192.168.1.2:32400") { time }
        override fun close() {
            server.close()
            accepting.join(5_000) // (it can take one more connection until it has noticed)
            drop()
        }
    }

    private val four = Queue().play(listOf("flac", "alac", "flac", "mp3").mapIndexed { i, c -> song(101 + i, "Song & \"co\"").copy(codec = c, part = "/parts/$i", durationMs = 100_000, channels = 2, sampleRate = 44_100, thumb = "/thumb/$i") })
    private fun id(i: Int) = four.items[i].id
    private fun Speaker.play(q: Queue, at: Long = 0) = play(q.items, q.index, at, q.repeat)

    @Test
    fun walksACastDeviceThroughTheQueue() = Nest().use { nest ->
        val s = nest.link()
        s.play(four, 61_000)
        // The original, from where the song was, with what a screen shows of it.
        assertEquals(listOf("LAUNCH", "LOAD 61.0 audio/flac"), nest.log.toList())
        val first = nest.queue.single()
        assertTrue(first.url, first.url.startsWith("http://192.168.1.2:32400/parts/0?") && first.url.endsWith("plexoraItem=${id(0)}"))
        assertEquals("Song & \"co\"", first.media["metadata"]["title"].text)
        assertTrue(first.media["metadata"]["images"].at(0)["url"].text.startsWith("http://192.168.1.2:32400/photo/"))
        assertEquals(Said(PlayState.PLAYING, id(0), 61_000, 30), s.look())
        // The next is lined up (as MP3: it doesn't take ALAC), and it goes on to it by itself.
        assertEquals(listOf(id(0), id(1)), nest.queue.map { it.url.substringAfterLast('=').toLong() })
        assertTrue("/music/:/transcode/" in nest.queue[1].url)
        nest.time += 39_000
        nest.goOn()
        assertEquals(Said(PlayState.PLAYING, id(1), 0, 30), s.look())
        assertEquals(id(2), nest.queue.last().url.substringAfterLast('=').toLong())
        // The one lined up is taken out of the queue: it's swapped for the one after it.
        val q = four.jump(id(1)).remove(id(2))
        s.update(q.items, q.index, q.repeat)
        val before = nest.queue.last().id
        s.look()
        assertTrue("QUEUE_REMOVE $before" in nest.log)
        assertEquals(listOf(id(1), id(3)), nest.queue.takeLast(2).map { it.url.substringAfterLast('=').toLong() })
        // Paused, on again, somewhere else in the song, and the volume.
        s.pause()
        assertEquals(PlayState.PAUSED, s.look().state)
        s.resume()
        s.seek(20_000)
        s.volume(55)
        assertEquals(0.55, nest.level, 0.001)
        assertEquals(Said(PlayState.PLAYING, id(1), 20_000, 55), s.look())
        // Stopped, its player is closed too.
        s.stop()
        assertEquals(null, nest.app)
        assertEquals(PlayState.STOPPED, s.look().state)
    }

    @Test
    fun aLostConnectionIsMadeAgain() = Nest().use { nest ->
        val s = nest.link()
        s.play(four)
        s.look()
        nest.drop()
        nest.at = 30.0
        nest.time += 30_000
        assertEquals(Said(PlayState.PLAYING, id(0), 30_000, 30), s.look())
        nest.drop()
        s.pause()
        assertEquals("PAUSED", nest.state)
        assertEquals(3, nest.connections)
        assertEquals(1, nest.log.count { it == "LAUNCH" })
        // Paused for long, it closed its player: the song is sent again, from where it was.
        s.look()
        nest.app = null
        nest.media = 0
        nest.drop()
        s.resume()
        assertEquals("LOAD 30.0 audio/flac", nest.log.last())
        assertEquals(PlayState.PLAYING, s.look().state)
        // Gone altogether.
        nest.close()
        assertThrows(PlexException::class.java) { s.look() }
        Unit
    }

    @Test
    fun anotherAppTakesOver() = Nest().use { nest ->
        val s = nest.link()
        s.play(four)
        s.look()
        nest.app = Triple("Spotify", "CC32E753", "theirs")
        nest.time += 13_000
        repeat(6) { s.look() }
        nest.time += 5_000
        assertThrows(TakenOverException::class.java) { s.look() }
        // (and it's left alone)
        assertEquals("theirs", nest.app!!.third)
    }

    @Test
    fun whatItCantPlayGoesAsMp3() = Nest().use { nest ->
        nest.refuses = "audio/flac"
        nest.link().play(four)
        assertEquals(listOf("LOAD 0.0 audio/flac", "LOAD 0.0 audio/mpeg"), nest.log.drop(1))
        // Not even that: it can't reach the server, say.
        nest.refuses = "audio/mpeg"
        val e = assertThrows(PlexException::class.java) { nest.link().play(four.jump(id(3))) }
        assertEquals("Kitchen couldn't play that song from your Plex server.", e.message)
        // A higher sample rate than it takes isn't tried. (Plex's lists don't say it.)
        nest.refuses = ""
        val plex = FakePlex { r -> if (r.route == "GET /library/metadata/101") """{"MediaContainer":{"Metadata":[{"ratingKey":"101","Media":[{"Part":[{"Stream":[{"streamType":2,"samplingRate":192000}]}]}]}]}}""" else null }
        val high = Queue().play(listOf(four.items[0].track.copy(sampleRate = 0)))
        nest.link(plex.client()).play(high)
        assertEquals("LOAD 0.0 audio/mpeg", nest.log.last())
    }

    // ---------- finding them ----------

    /** An answer as the devices give it, names shortened with pointers. */
    private fun answer(id: String, name: String, model: String, can: Int, port: Int, ip: List<Int>) = ByteArrayOutputStream().also { b ->
        val o = DataOutputStream(b)
        fun name(vararg l: String) = l.forEach { o.writeByte(it.length); o.writeBytes(it) }
        fun record(kind: Int, data: ByteArray) {
            o.writeShort(kind); o.writeShort(0x8001); o.writeInt(120); o.writeShort(data.size); o.write(data)
        }
        o.write(byteArrayOf(0, 0, 0x84.toByte(), 0, 0, 0, 0, 1, 0, 0, 0, 3))
        name("_googlecast", "_tcp", "local"); o.writeByte(0) // at 12
        val instance = byteArrayOf(4) + "Nest".toByteArray() + byteArrayOf(0xc0.toByte(), 12)
        val at = o.size() + 10
        record(12, instance)
        val pointer = byteArrayOf((0xc0 or (at shr 8)).toByte(), at.toByte())
        o.write(pointer)
        record(16, listOf("id=$id", "md=$model", "fn=$name", "ca=$can").map { it.toByteArray() }.fold(ByteArray(0)) { a, t -> a + byteArrayOf(t.size.toByte()) + t })
        o.write(pointer)
        record(33, byteArrayOf(0, 0, 0, 0, (port shr 8).toByte(), port.toByte(), 4) + "host".toByteArray() + byteArrayOf(0xc0.toByte(), 29))
        name("host"); o.write(byteArrayOf(0xc0.toByte(), 29))
        record(1, ip.map { it.toByte() }.toByteArray())
    }.toByteArray()

    @Test
    fun readsWhatADeviceAnswers() {
        val a = answer("abc", "Küche", "Google Nest Mini", 199172, 8009, listOf(192, 168, 1, 30))
        val d = castDevices(a, a.size, "192.168.1.9").single()
        assertEquals(CastDevice("abc", "Küche", "Google Nest Mini", 199172, "192.168.1.30", 8009), d)
        assertFalse(d.screen || d.group)
        assertTrue(d.copy(can = 5).screen && d.copy(model = "Google Cast Group").group)
        // Cut off anywhere, or pointing at itself, it does no harm.
        for (n in 0..a.size) castDevices(a, n, "192.168.1.9")
        castDevices(byteArrayOf(0, 0, 0, 0, 0, 1, 0, 0, 0, 0, 0, 0, 0xc0.toByte(), 12), 14, "192.168.1.9")
        // Messages survive the trip, and rubbish isn't one.
        val m = CastMessage("sender-0", "receiver-0", "urn:x", "{\"a\":\"${"é".repeat(300)}\"}")
        assertEquals(m, CastMessage.read(m.bytes()))
        assertThrows(IOException::class.java) { CastMessage.read(m.bytes().copyOf(50)) }
    }

    @Test
    fun findsThemOnTheNetwork() {
        val here = InetAddress.getByName("127.0.0.1") as Inet4Address
        DatagramSocket(InetSocketAddress(here, 0)).use { socket ->
            thread(isDaemon = true) {
                val p = DatagramPacket(ByteArray(2000), 2000)
                while (true) {
                    try { socket.receive(p) } catch (e: IOException) { return@thread }
                    if ("_googlecast" !in String(p.data, 0, p.length)) continue
                    fun say(a: ByteArray) = socket.send(DatagramPacket(a, a.size, p.socketAddress))
                    say(answer("tv", "Living room", "Chromecast", 463365, 8009, listOf(192, 168, 1, 31)))
                    say(answer("all", "Everywhere", "Google Cast Group", 199204, 32187, listOf(192, 168, 1, 30)))
                    // Not at home: left out.
                    say(answer("far", "Elsewhere", "Chromecast", 5, 8009, listOf(8, 8, 4, 4)))
                }
            }
            val at = socket.localSocketAddress as InetSocketAddress
            val nowhere = InetSocketAddress(here, 9)
            assertEquals(
                listOf(
                    CastTarget("cast:all", "Everywhere", "Speaker group", true, listOf("cast://192.168.1.30:32187")),
                    CastTarget("cast:tv", "Living room", "Chromecast", true, listOf("cast://192.168.1.31:8009"), screen = true),
                ),
                Speakers(FakePlex { null }.client(), { listOf(here) }, nowhere, at).find(),
            )
        }
    }

    private companion object {
        /** A certificate made on the spot, as each device has one of its own. */
        val TLS: SSLContext by lazy {
            val f = File(tempDir(), "cast.p12")
            val tool = File(System.getProperty("java.home"), "bin/keytool").path
            val made = ProcessBuilder(tool, "-genkeypair", "-alias", "a", "-keyalg", "RSA", "-dname", "CN=cast", "-keystore", f.path, "-storetype", "PKCS12", "-storepass", "secret")
                .redirectErrorStream(true).start()
            val said = made.inputStream.bufferedReader().readText()
            check(made.waitFor() == 0) { said }
            val store = KeyStore.getInstance("PKCS12").apply { f.inputStream().use { load(it, "secret".toCharArray()) } }
            val keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(store, "secret".toCharArray()) }
            SSLContext.getInstance("TLS").apply { init(keys.keyManagers, null, null) }
        }
    }
}
