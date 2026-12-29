package com.plexora.core

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URI
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager
import kotlin.math.roundToInt

// Google's speakers, Chromecasts, and what else has Google Cast built in (many TVs and speakers).
// They're spoken to directly, without Google's own library: that one needs Google Play services, and
// this way the queue, the notification and the reporting to Plex are the ones the other speakers have.

/** A Google Cast device (or a group of them) as it announces itself. */
internal data class CastDevice(val id: String, val name: String, val model: String, val can: Int, val host: String, val port: Int) {
    /** It has a screen. */
    val screen: Boolean get() = can and 1 != 0
    val group: Boolean get() = can and 32 != 0 || model == "Google Cast Group"
}

/** The Google Cast devices in an mDNS answer, which came from [from]. */
internal fun castDevices(packet: ByteArray, length: Int, from: String): List<CastDevice> {
    fun u8(at: Int) = if (at < length) packet[at].toInt() and 0xff else throw IndexOutOfBoundsException()
    fun u16(at: Int) = u8(at) shl 8 or u8(at + 1)

    /** The name at [start], and where what follows it begins. */
    fun name(start: Int): Pair<String, Int> {
        val parts = ArrayList<String>()
        var at = start
        var end = -1
        var jumps = 0
        while (true) {
            val n = u8(at)
            if (n >= 0xc0) {
                if (end < 0) end = at + 2
                if (jumps++ > 20) throw IndexOutOfBoundsException()
                at = u16(at) and 0x3fff
            } else if (n == 0) {
                return parts.joinToString(".") to if (end < 0) at + 1 else end
            } else {
                if (at + 1 + n > length) throw IndexOutOfBoundsException()
                parts += String(packet, at + 1, n, Charsets.UTF_8)
                at += 1 + n
            }
        }
    }

    val places = HashMap<String, Pair<String, Int>>()
    val texts = HashMap<String, Map<String, String>>()
    val hosts = HashMap<String, String>()
    try {
        var at = 12
        repeat(u16(4)) { at = name(at).second + 4 }
        repeat(u16(6) + u16(8) + u16(10)) {
            val (who, rest) = name(at)
            val data = rest + 10
            val size = u16(rest + 8)
            if (data + size > length) throw IndexOutOfBoundsException()
            when (u16(rest)) {
                1 -> if (size == 4) hosts[who.lowercase()] = (0..3).joinToString(".") { "${u8(data + it)}" }
                16 -> {
                    val said = HashMap<String, String>()
                    var i = data
                    while (i < data + size) {
                        val n = minOf(u8(i), data + size - i - 1)
                        val s = String(packet, i + 1, n, Charsets.UTF_8)
                        said.putIfAbsent(s.substringBefore('=').lowercase(), s.substringAfter('=', ""))
                        i += 1 + n
                    }
                    texts[who] = said
                }
                33 -> places[who] = name(data + 6).first to u16(data + 4)
            }
            at = data + size
        }
    } catch (e: IndexOutOfBoundsException) {
        // cut off, or not an answer: what was read before that counts
    }
    return places.mapNotNull { (who, place) ->
        val t = texts[who]
        val id = t?.get("id").orEmpty()
        if (!who.endsWith("._googlecast._tcp.local", ignoreCase = true) || id.isEmpty() || place.second == 0) return@mapNotNull null
        val model = t?.get("md").orEmpty()
        CastDevice(id, t?.get("fn").orEmpty().ifEmpty { model }, model, t?.get("ca")?.toIntOrNull() ?: 0, hosts[place.first.lowercase()] ?: from, place.second)
    }
}

/** A message as the devices send and take them (a protobuf with these fields). */
internal data class CastMessage(val from: String, val to: String, val about: String, val text: String) {
    fun bytes(): ByteArray = ByteArrayOutputStream().apply {
        fun number(n: Int) {
            var v = n
            while (v > 0x7f) {
                write(v and 0x7f or 0x80)
                v = v ushr 7
            }
            write(v)
        }
        fun text(field: Int, s: String) {
            val b = s.toByteArray()
            write(field shl 3 or 2)
            number(b.size)
            write(b)
        }
        write(byteArrayOf(0x08, 0)) // the protocol's version
        text(2, from)
        text(3, to)
        text(4, about)
        write(byteArrayOf(0x28, 0)) // its content is text
        text(6, text)
    }.toByteArray()

    companion object {
        fun read(b: ByteArray): CastMessage {
            val fields = arrayOfNulls<String>(7)
            var at = 0
            fun number(): Long {
                var v = 0L
                var shift = 0
                while (true) {
                    val n = b[at++].toInt()
                    v = v or ((n and 0x7f).toLong() shl shift)
                    if (n and 0x80 == 0) return v
                    shift += 7
                    if (shift > 63) throw IOException("Not a message.")
                }
            }
            try {
                while (at < b.size) {
                    val tag = number().toInt()
                    when (tag and 7) {
                        0 -> number()
                        1 -> at += 8
                        5 -> at += 4
                        2 -> {
                            val n = number()
                            if (n < 0 || n > b.size - at) throw IOException("Not a message.")
                            if (tag shr 3 < fields.size) fields[tag shr 3] = String(b, at, n.toInt(), Charsets.UTF_8)
                            at += n.toInt()
                        }
                        else -> throw IOException("Not a message.")
                    }
                }
            } catch (e: IndexOutOfBoundsException) {
                throw IOException("Not a message.", e)
            }
            return CastMessage(fields[2].orEmpty(), fields[3].orEmpty(), fields[4].orEmpty(), fields[6].orEmpty())
        }
    }
}

/** The connection to a device: messages, each after its length, over TLS. */
private class CastWire(host: String, port: Int) : Closeable {
    private val socket: SSLSocket
    private val input: DataInputStream

    init {
        val plain = Socket()
        try {
            plain.connect(InetSocketAddress(host, port), 4000)
            plain.soTimeout = 8000
            plain.tcpNoDelay = true
            socket = TLS.socketFactory.createSocket(plain, host, port, true) as SSLSocket
            socket.startHandshake()
            input = DataInputStream(socket.inputStream.buffered())
        } catch (e: IOException) {
            plain.close()
            throw e
        }
    }

    fun send(m: CastMessage) {
        val b = m.bytes()
        socket.outputStream.write(byteArrayOf((b.size ushr 24).toByte(), (b.size ushr 16).toByte(), (b.size ushr 8).toByte(), b.size.toByte()) + b)
        socket.outputStream.flush()
    }

    /** The next message, waiting up to [ms] for it. After a timeout this connection is of no use any more. */
    fun read(ms: Long): CastMessage {
        socket.soTimeout = ms.coerceIn(1, 60_000).toInt()
        val n = input.readInt()
        if (n !in 0..MOST) throw EOFException("Not a message.")
        return CastMessage.read(ByteArray(n).also(input::readFully))
    }

    override fun close() = try {
        socket.close()
    } catch (e: IOException) {
        // it was gone already
    }

    private companion object {
        const val MOST = 1 shl 20

        /**
         * Each device has a certificate that it made itself, so there's nothing to check it against. (It's
         * only ever used for an address on the home network, as with the speakers that have no TLS at all.)
         */
        val TLS: SSLContext = SSLContext.getInstance("TLS").apply {
            init(null, arrayOf(object : X509TrustManager {
                override fun checkClientTrusted(chain: Array<X509Certificate>, type: String) {}
                override fun checkServerTrusted(chain: Array<X509Certificate>, type: String) {}
                override fun getAcceptedIssuers() = emptyArray<X509Certificate>()
            }), SecureRandom())
        }
    }
}

/**
 * A Google Cast device, playing with the player that's on all of them (Google's "default media
 * receiver"). It's asked and answers over one connection, which is made again when it's lost.
 */
internal class GoogleCastLine(private val name: String, private val uris: List<String>) : SpeakerLine {
    // (what Google says all of them play; no ALAC)
    override val formats = "audio/flac,audio/mpeg,audio/mp4,audio/aac,audio/ogg,audio/wav"
    override val maxRate = 96_000

    private var wire: CastWire? = null
    private var asked = 0

    /** Our player there: where it takes messages, and its session. Null while it isn't running. */
    private var player: String? = null
    private var session = ""

    /** What runs there instead, if anything does. */
    private var other = ""
    private var volume: Int? = null

    /** What it plays, as it last said. */
    private var media: Long? = null
    private var state = "IDLE"
    private var address = ""
    private var position = 0L
    private var item: Long? = null

    /** The songs of its queue that it has told of: their numbers there, and addresses, in order. */
    private var queue = emptyList<Pair<Long, String>>()

    init {
        live { }
    }

    // ---------- talking to it ----------

    /** Does [what] with a connection that works. One that turns out to be gone is made anew, once. */
    private fun <T> live(what: () -> T): T {
        val had = wire != null
        try {
            try {
                connect()
                return what()
            } catch (e: PlexException) {
                throw e
            } catch (e: IOException) {
                close()
                if (!had || e is SocketTimeoutException) throw e
                connect()
                return what()
            }
        } catch (e: PlexException) {
            throw e
        } catch (e: IOException) {
            close()
            throw PlexException("Can't reach $name", e)
        }
    }

    private fun connect() {
        if (wire != null) return
        var problem: IOException? = null
        for (u in uris) try {
            val at = URI(u)
            wire = CastWire(at.host, at.port)
            break
        } catch (e: IOException) {
            problem = e
        }
        if (wire == null) throw problem ?: IOException("No address.")
        player = null
        tell(DEVICE, CONNECTION) { put("type", "CONNECT") }
        ask(DEVICE, RECEIVER, "GET_STATUS")
        // (still playing what it was given, after a lost connection)
        player?.let { ask(it, MEDIA, "GET_STATUS") }
    }

    override fun close() {
        wire?.close()
        wire = null
        player = null
    }

    private fun tell(to: String, about: String, what: JsonObjectBuilder.() -> Unit) =
        (wire ?: throw EOFException()).send(CastMessage(ME, to, about, buildJsonObject(what).toString()))

    /** Asks it something, and waits for the answer. What else it says meanwhile is heard too. */
    private fun ask(to: String, about: String, type: String, seconds: Long = 8, what: JsonObjectBuilder.() -> Unit = {}): JsonElement? {
        val id = ++asked
        tell(to, about) {
            put("type", type)
            put("requestId", id)
            what()
        }
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds)
        while (true) {
            val said = next(end)
            if (said["requestId"].long != id.toLong()) continue
            when (val t = said["type"].text) {
                "RECEIVER_STATUS", "MEDIA_STATUS" -> return said
                // (a TV may ask whether it's all right first)
                "LAUNCH_STATUS" -> {}
                "LOAD_FAILED", "LOAD_CANCELLED" -> throw CantPlayException("$name couldn't play that song from your Plex server.")
                "LAUNCH_ERROR" -> throw PlexException("$name couldn't start its player.")
                else -> throw PlexException("$name said no to $type" + said["reason"].text.ifEmpty { t }.let { if (it.isEmpty()) "" else " ($it)" })
            }
        }
    }

    /** The next thing it says, taken note of. */
    private fun next(end: Long): JsonElement? {
        val left = (end - System.nanoTime()) / 1_000_000
        if (left <= 0) throw SocketTimeoutException()
        val m = (wire ?: throw EOFException()).read(left)
        val said = try {
            json.parseToJsonElement(m.text)
        } catch (e: kotlinx.serialization.SerializationException) {
            return null
        }
        when (m.about) {
            HEARTBEAT -> if (said["type"].text == "PING") tell(m.from, HEARTBEAT) { put("type", "PONG") }
            CONNECTION -> if (said["type"].text == "CLOSE") {
                if (m.from == DEVICE) throw EOFException()
                if (m.from == player) player = null
            }
            RECEIVER -> if (said["type"].text == "RECEIVER_STATUS") running(said["status"])
            MEDIA -> if (said["type"].text == "MEDIA_STATUS" && m.from == player) playing(said["status"])
        }
        return said
    }

    private fun running(s: JsonElement?) {
        s["volume"]["level"].number?.let { volume = (it * 100).roundToInt().coerceIn(0, 100) }
        val app = s["applications"].items.firstOrNull { !it["isIdleScreen"].flag }
        val at = app["transportId"].text
        val ours = app != null && app["sessionId"].text == session && at.isNotEmpty()
        other = if (app == null || ours) "" else app["displayName"].text.ifEmpty { app["appId"].text }
        if (!ours) player = null else if (player != at) join(at)
    }

    private fun join(at: String) {
        player = at
        media = null
        state = "IDLE"
        tell(at, CONNECTION) { put("type", "CONNECT") }
    }

    private fun playing(all: JsonElement?) {
        val s = all.at(0)
        if (s == null) {
            media = null
            state = "IDLE"
            return
        }
        media = s["mediaSessionId"].number?.toLong()
        state = s["playerState"].text
        // (between two songs)
        if (state == "IDLE" && (s["extendedStatus"]["playerState"].text == "LOADING" || s["loadingItemId"].number != null)) state = "BUFFERING"
        s["currentTime"].number?.let { position = (it * 1000).toLong().coerceAtLeast(0) }
        val items = s["items"].items
        if (items.isNotEmpty()) {
            val known = queue.toMap()
            queue = items.mapNotNull { i -> i["itemId"].number?.toLong()?.let { it to i["media"]["contentId"].text.ifEmpty { known[it].orEmpty() } } }
        }
        val on = s["currentItemId"].number?.toLong()
        // The song itself is only told of when it's another one.
        val told = s["media"]["contentId"].text
        if (told.isNotEmpty()) address = told else if (on != item) queue.find { it.first == on }?.let { address = it.second }
        item = on
    }

    /** Starts our player there, unless it runs. */
    private fun start(): String {
        player?.let { return it }
        // (the one that others' music plays on is the same: it's taken over, as everywhere)
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
        var said: JsonElement? = ask(DEVICE, RECEIVER, "LAUNCH", 20) { put("appId", PLAYER) }
        while (true) {
            val app = said["status"]["applications"].items.find { it["appId"].text == PLAYER && it["transportId"].text.isNotEmpty() }
            if (app != null) {
                session = app["sessionId"].text
                other = ""
                queue = emptyList()
                return app["transportId"].text.also(::join)
            }
            said = next(end)
        }
    }

    /** A command for the song playing. */
    private fun command(type: String, what: JsonObjectBuilder.() -> Unit = {}) = live {
        val to = player
        val m = media
        if (to == null || m == null) throw PlexException("$name has stopped.")
        ask(to, MEDIA, type) {
            put("mediaSessionId", m)
            what()
        }
    }

    private fun JsonObjectBuilder.song(s: Handed) = putJsonObject("media") {
        val t = s.track
        put("contentId", s.url)
        put("contentType", s.kind)
        put("streamType", "BUFFERED")
        if (t.durationMs > 0) put("duration", t.durationMs / 1000.0)
        putJsonObject("metadata") {
            put("metadataType", 3)
            put("title", t.title)
            put("artist", t.artist)
            put("albumName", t.album)
            if (s.cover.isNotEmpty()) putJsonArray("images") { addJsonObject { put("url", s.cover) } }
        }
    }

    // ---------- what it's asked to do ----------

    override fun play(s: Handed, fromMs: Long): Boolean {
        live {
            ask(start(), MEDIA, "LOAD", 20) {
                song(s)
                put("autoplay", true)
                put("currentTime", fromMs / 1000.0)
            }
        }
        return true
    }

    override fun next(s: Handed) {
        // What was lined up before isn't to play any more.
        val old = queue.map { it.first }.let { all -> all.drop(all.indexOf(item) + 1) }
        if (item != null && old.isNotEmpty()) {
            command("QUEUE_REMOVE") { putJsonArray("itemIds") { old.forEach { add(it) } } }
            queue = queue.filter { it.first !in old }
        }
        command("QUEUE_INSERT") {
            putJsonArray("items") {
                addJsonObject {
                    song(s)
                    put("autoplay", true)
                    put("preloadTime", 20)
                }
            }
        }
    }

    override fun resume(): Boolean = live {
        val to = player
        val m = media
        // (left paused for long, it closes its player)
        if (to == null || m == null) false
        else {
            ask(to, MEDIA, "PLAY") { put("mediaSessionId", m) }
            true
        }
    }

    override fun pause() {
        command("PAUSE")
    }

    override fun stop() {
        // Its player is closed, so that a TV goes back to what it shows when nothing plays.
        live { if (player != null) ask(DEVICE, RECEIVER, "STOP") { put("sessionId", session) } }
        close()
    }

    override fun seek(ms: Long) {
        command("SEEK") { put("currentTime", ms / 1000.0) }
    }

    override fun volume(percent: Int) {
        live { ask(DEVICE, RECEIVER, "SET_VOLUME") { putJsonObject("volume") { put("level", percent / 100.0) } } }
    }

    override fun look(volume: Boolean): SpeakerSaid = live {
        if (volume || player == null) ask(DEVICE, RECEIVER, "GET_STATUS")
        val to = player
        if (to == null) return@live if (other.isEmpty()) SpeakerSaid("STOPPED", "", null, this.volume) else SpeakerSaid("PLAYING", other, null, this.volume)
        ask(to, MEDIA, "GET_STATUS")
        val says = when (state) {
            "PLAYING" -> "PLAYING"
            "PAUSED" -> "PAUSED_PLAYBACK"
            "IDLE", "" -> "STOPPED"
            else -> "TRANSITIONING"
        }
        SpeakerSaid(says, address, position, this.volume)
    }

    private companion object {
        const val ME = "sender-0"
        const val DEVICE = "receiver-0"
        const val CONNECTION = "urn:x-cast:com.google.cast.tp.connection"
        const val HEARTBEAT = "urn:x-cast:com.google.cast.tp.heartbeat"
        const val RECEIVER = "urn:x-cast:com.google.cast.receiver"
        const val MEDIA = "urn:x-cast:com.google.cast.media"

        /** Google's own player for any app's music. */
        const val PLAYER = "CC1AD845"
    }
}
