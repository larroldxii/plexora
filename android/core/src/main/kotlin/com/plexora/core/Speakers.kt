package com.plexora.core

import com.plexora.core.PlexClient.PlayState
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.SocketTimeoutException
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/** A speaker as its description says: where its services take commands. */
internal data class SpeakerInfo(val udn: String, val name: String, val model: String, val transport: String, val volume: String?, val formats: String?)

/** Null when it isn't something that plays music handed to it (or is a Plex app, listed already). */
internal fun speakerInfo(xml: String, location: String): SpeakerInfo? {
    val base = location.toHttpUrlOrNull() ?: return null
    val services = Regex("<service>(.*?)</service>", RegexOption.DOT_MATCHES_ALL).findAll(xml).map { it.groupValues[1] }.toList()
    // (on the device itself, whatever its description says)
    fun service(kind: String) = services.find { ":service:$kind:" in xmlText(it, "serviceType") }
        ?.let { base.resolve(xmlText(it, "controlURL")) }?.takeIf { it.host == base.host }?.toString()
    val name = xmlText(xml, "friendlyName")
    val model = xmlText(xml, "modelName")
    val udn = xmlText(xml, "UDN")
    if (udn.isEmpty() || ":device:MediaRenderer:" !in xml || "plex" in (model + xmlText(xml, "manufacturer")).lowercase()) return null
    return SpeakerInfo(udn, name.ifEmpty { model }, model, service("AVTransport") ?: return null, service("RenderingControl"), service("ConnectionManager"))
}

/**
 * Speakers and streamers on the home network that aren't Plex players (WiiM, and others that take
 * music over UPnP/DLNA). They're found by asking the network (SSDP, and mDNS for those that only
 * answer that) and reading each answer's description from the device itself.
 */
class Speakers internal constructor(
    private val plex: PlexClient,
    private val addresses: () -> List<Inet4Address>,
    private val ssdp: InetSocketAddress = InetSocketAddress("239.255.255.250", 1900),
) {
    constructor(plex: PlexClient) : this(plex, ::ownAddresses)

    private val http = plex.http.newBuilder().connectTimeout(3, TimeUnit.SECONDS).readTimeout(8, TimeUnit.SECONDS).build()

    /** Descriptions that led to a speaker before, asked again too: a speaker can miss the question. */
    @Volatile private var known = emptyList<String>()

    private fun at(location: String): SpeakerInfo? = try {
        http.newCall(Request.Builder().url(location).header("Connection", "close").build()).execute().use {
            if (it.isSuccessful) speakerInfo(it.body?.string().orEmpty(), location) else null
        }
    } catch (e: IOException) {
        null
    }

    /** The speakers on the home network now, in about two seconds; none away from it. */
    fun find(): List<CastTarget> {
        val mine = addresses()
        if (mine.isEmpty()) return emptyList()
        val pool = Executors.newCachedThreadPool()
        try {
            val places = mine.map { pool.submit(Callable { ask(it) }) }.flatMap { it.get() } + known
            val found = places.distinct().map { l -> pool.submit(Callable { at(l)?.let { l to it } }) }.mapNotNull { it.get() }
            known = found.map { it.first }
            return found.groupBy { it.second.udn }.values
                .map { same -> same[0].second.let { CastTarget(CastTarget.SPEAKER + it.udn, it.name, it.model, true, same.map { s -> s.first }.sorted()) } }
                .sortedBy { it.name.lowercase() }
        } finally {
            pool.shutdown()
        }
    }

    /** Asks the network behind [me] for speakers: the addresses of their descriptions. */
    private fun ask(me: Inet4Address): Set<String> {
        val found = LinkedHashSet<String>()
        try {
            DatagramSocket(InetSocketAddress(me, 0)).use { socket ->
                socket.soTimeout = 120
                fun send(bytes: ByteArray, to: InetSocketAddress) = try {
                    socket.send(DatagramPacket(bytes, bytes.size, to))
                } catch (e: IOException) {
                    // (no way there from this network)
                }
                fun search(to: InetSocketAddress) = send(
                    "M-SEARCH * HTTP/1.1\r\nHOST: ${to.address.hostAddress}:${to.port}\r\nMAN: \"ssdp:discover\"\r\nMX: 1\r\nST: urn:schemas-upnp-org:device:MediaRenderer:1\r\n\r\n".toByteArray(), to,
                )
                val heard = HashSet<InetAddress>()
                val packet = DatagramPacket(ByteArray(9000), 9000)
                val begun = System.nanoTime()
                var asked = 0
                while (true) {
                    val ms = (System.nanoTime() - begun) / 1_000_000
                    if (ms >= WAIT_MS) break
                    if (asked < 3 && ms >= asked * 500) {
                        asked++
                        search(ssdp)
                        for (kind in listOf("_linkplay", "_googlecast", "_raop", "_spotify-connect")) send(mdnsQuestion("$kind._tcp.local"), InetSocketAddress("224.0.0.251", 5353))
                    }
                    packet.length = 9000
                    try {
                        socket.receive(packet)
                    } catch (e: SocketTimeoutException) {
                        continue
                    }
                    val from = packet.address
                    val host = from.hostAddress
                    val said = String(packet.data, 0, packet.length, Charsets.ISO_8859_1)
                    if (said.startsWith("HTTP/1.1 200")) {
                        val location = said.lineSequence().firstOrNull { it.substringBefore(':').trim().equals("location", ignoreCase = true) }?.substringAfter(':')?.trim()
                        // Only what's on the device that answered.
                        val url = location?.toHttpUrlOrNull()
                        if (url != null && url.scheme == "http" && url.host == host) found += location
                    } else if (packet.length > 12 && from != me && from.isSiteLocalAddress && heard.add(from)) {
                        // Some networks don't pass the first question on: ask those heard of this way directly.
                        search(InetSocketAddress(from, 1900))
                        if ("_linkplay" in said) found += "http://$host:49152/description.xml"
                    }
                }
            }
        } catch (e: IOException) {
            // this network can't be asked
        }
        return found
    }

    fun open(t: CastTarget): CastLink {
        val info = t.uris.firstNotNullOfOrNull(::at) ?: throw PlexException("${t.name} isn't answering. Is it on, and on the same network?")
        return Speaker(plex, http, t, info, plex.homeAddress())
    }

    private companion object {
        const val WAIT_MS = 2200

        /** This device's addresses on private networks: the ones a home network could be behind. */
        fun ownAddresses(): List<Inet4Address> = try {
            NetworkInterface.getNetworkInterfaces().toList()
                .filter { it.isUp && !it.isLoopback && !it.isPointToPoint }
                .flatMap { it.inetAddresses.toList() }.filterIsInstance<Inet4Address>().filter { it.isSiteLocalAddress }
        } catch (e: IOException) {
            emptyList()
        }

        fun mdnsQuestion(name: String): ByteArray = ByteArrayOutputStream().apply {
            write(byteArrayOf(0, 0, 0, 0, 0, 1, 0, 0, 0, 0, 0, 0))
            for (l in name.split('.')) {
                write(l.length)
                write(l.toByteArray())
            }
            write(byteArrayOf(0, 0, 12, 0x80.toByte(), 1)) // PTR, answered to us alone
        }.toByteArray()
    }
}

/** "0:03:25" (or with a fraction) in milliseconds; null for NOT_IMPLEMENTED and the like. */
internal fun fromHms(s: String): Long? {
    val p = s.trim().split(':')
    if (p.size != 3) return null
    val seconds = p[2].toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0 } ?: return null
    return ((p[0].toLongOrNull() ?: return null) * 3600 + (p[1].toLongOrNull() ?: return null) * 60) * 1000 + (seconds * 1000).toLong()
}

internal fun toHms(ms: Long): String = (ms / 1000).let { "%02d:%02d:%02d".format(java.util.Locale.ROOT, it / 3600, it / 60 % 60, it % 60) }

/**
 * Plays the queue on a speaker. It knows nothing of Plex, so a song goes over as its address on the
 * server, which it fetches by itself, with the one after it lined up early (so there's no gap where
 * it can). Walking through the queue is done from here, each time it's looked at.
 */
internal class Speaker(
    private val plex: PlexClient,
    private val http: OkHttpClient,
    override val target: CastTarget,
    private val info: SpeakerInfo,
    /** The Plex server's address, as the speaker is to reach it. */
    private val server: String,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
) : CastLink {
    override val led = true

    /** The formats it says it takes ("" when it doesn't say). */
    private val formats: String = try {
        info.formats?.let { xmlText(call(it, "ConnectionManager", "GetProtocolInfo"), "Sink").lowercase() }.orEmpty()
    } catch (e: IOException) {
        ""
    }

    private var items = emptyList<QueueItem>()
    private var repeat = Repeat.OFF

    /** The song playing. */
    private var at = 0

    /** The one lined up after it on the speaker. [tried]: asked for (it may not take one). */
    private var next: Int? = null
    private var tried = false

    /**
     * What the speaker was last given to play next. It can't be told "nothing after all", so when
     * that's not to play (taken out, or repeat turned off), it's stopped as it begins.
     */
    private var given: Long? = null

    /** When this song was sent; [heard]: the speaker has said it's playing it. */
    private var sentAt = -GRACE_MS
    private var heard = false

    /** Where to go to once it plays. */
    private var seekTo: Long? = null
    private var stopped = false
    private var state = PlayState.BUFFERING

    /** Its position, and when that was. */
    private var pos = 0L
    private var posAt = 0L
    private var volume: Int? = null

    /** Since when the speaker plays something that isn't ours. */
    private var other: Long? = null
    private var looks = 0

    private fun position(): Long {
        val p = pos + if (state == PlayState.PLAYING) clock() - posAt else 0
        val length = length()
        return if (length > 0) minOf(p, length) else p
    }

    private fun length() = items.getOrNull(at)?.track?.durationMs ?: 0

    private fun moveTo(ms: Long) {
        pos = ms
        posAt = clock()
    }

    /** The song after this one, by itself. */
    private fun after(): Int? = when {
        repeat == Repeat.ONE -> at
        at < items.lastIndex -> at + 1
        repeat == Repeat.ALL && items.isNotEmpty() -> 0
        else -> null
    }

    // ---------- talking to it ----------

    private fun call(url: String, service: String, action: String, vararg args: Pair<String, String>): String {
        val ns = "urn:schemas-upnp-org:service:$service:1"
        val id = if (service == "ConnectionManager") "" else "<InstanceID>0</InstanceID>"
        val body = "<?xml version=\"1.0\" encoding=\"utf-8\"?><s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\"><s:Body>" +
            "<u:$action xmlns:u=\"$ns\">$id${args.joinToString("") { (k, v) -> "<$k>${xmlEscape(v)}</$k>" }}</u:$action></s:Body></s:Envelope>"
        // (They hang up after each answer, some without saying so: a connection kept would be dead.)
        val request = Request.Builder().url(url).header("Connection", "close").header("SOAPACTION", "\"$ns#$action\"")
            .post(body.toByteArray().toRequestBody("text/xml; charset=\"utf-8\"".toMediaType())).build()
        val (ok, text) = try {
            http.newCall(request).execute().use { it.isSuccessful to it.body?.string().orEmpty() }
        } catch (e: IOException) {
            throw PlexException("Can't reach ${target.name}", e)
        }
        if (!ok) {
            val why = xmlText(text, "errorDescription")
            throw PlexException("${target.name} said no to $action" + if (why.isEmpty()) "" else " ($why)")
        }
        return text
    }

    private fun transport(action: String, vararg args: Pair<String, String>) = call(info.transport, "AVTransport", action, *args)

    private fun takes(vararg kinds: String) = kinds.any { it in formats }

    /**
     * The song's address for the speaker, and its kind: the original file when it can play that, else
     * Plex's MP3 conversion. It names the song's place in the queue: the speaker says the address
     * it's playing, and that tells which song it is.
     */
    private fun address(i: QueueItem): Pair<String, String> {
        val t = i.track
        val (kind, known) = when (t.codec) {
            "flac" -> "audio/flac" to takes("audio/flac", "audio/x-flac")
            "mp3" -> "audio/mpeg" to true
            "aac" -> "audio/mp4" to takes("audio/mp4", "audio/m4a", "audio/x-m4a", "audio/aac")
            "alac" -> "audio/mp4" to takes("audio/alac", "audio/m4a", "audio/x-m4a")
            "vorbis" -> "audio/ogg" to takes("audio/ogg", "application/ogg")
            "pcm", "wav" -> "audio/wav" to (takes("audio/wav", "audio/x-wav") && t.part.lowercase().endsWith(".wav"))
            else -> "audio/mpeg" to false
        }
        val fits = t.channels <= 2 && t.sampleRate <= 192_000 && t.bitDepth <= 24
        val original = t.part.isNotEmpty() && fits && (known || formats.isEmpty() && t.codec in setOf("flac", "aac"))
        // (A conversion of its own for each song, so lining one up doesn't end the one playing.)
        val url = if (original) plex.streamUrl(t, server) else plex.transcodeUrl(t, base = server) + "&session=plexora-${i.id}"
        return "$url&$MARK=${i.id}" to if (original) kind else "audio/mpeg"
    }

    /** The song as the speaker's own display and app show it. */
    private fun describe(i: QueueItem, url: String, kind: String): String {
        val t = i.track
        fun e(name: String, value: String) = "<$name>${xmlEscape(value)}</$name>"
        return "<DIDL-Lite xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\" xmlns:dc=\"http://purl.org/dc/elements/1.1/\" xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\">" +
            "<item id=\"${i.id}\" parentID=\"0\" restricted=\"1\">" + e("dc:title", t.title) + e("dc:creator", t.artist) + e("upnp:artist", t.artist) +
            e("upnp:album", t.album) + e("upnp:albumArtURI", plex.photoUrl(t.thumb, server)) + "<upnp:class>object.item.audioItem.musicTrack</upnp:class>" +
            "<res protocolInfo=\"http-get:*:$kind:*\" duration=\"${toHms(t.durationMs)}\">${xmlEscape(url)}</res></item></DIDL-Lite>"
    }

    // ---------- what it's asked to do ----------

    @Synchronized
    override fun play(items: List<QueueItem>, index: Int, positionMs: Long, repeat: Repeat) {
        this.items = items
        this.repeat = repeat
        playAt(index, positionMs)
    }

    private fun playAt(i: Int, offset: Long) {
        val item = items[i]
        at = i
        next = null
        tried = false
        given = null
        sentAt = clock()
        heard = false
        stopped = false
        other = null
        seekTo = offset.takeIf { it > 1500 }
        state = PlayState.BUFFERING
        moveTo(offset)
        val (url, kind) = address(item)
        transport("SetAVTransportURI", "CurrentURI" to url, "CurrentURIMetaData" to describe(item, url, kind))
        transport("Play", "Speed" to "1")
    }

    @Synchronized
    override fun update(items: List<QueueItem>, index: Int, repeat: Repeat) {
        val now = this.items.getOrNull(at)?.id
        val before = after()?.let { this.items.getOrNull(it)?.id }
        this.items = items
        this.repeat = repeat
        at = items.indexOfFirst { it.id == now }.takeIf { it >= 0 } ?: index
        // What's lined up may not be next any more.
        next = after()?.takeIf { items[it].id == before && next != null }
        if (next == null) tried = false
    }

    @Synchronized
    override fun skipTo(items: List<QueueItem>, index: Int, repeat: Repeat) = play(items, index, 0, repeat)

    @Synchronized
    override fun resume() {
        transport("Play", "Speed" to "1")
        wake(PlayState.PLAYING)
    }

    @Synchronized
    override fun pause() {
        transport("Pause")
        wake(PlayState.PAUSED)
    }

    private fun wake(s: PlayState) {
        moveTo(position())
        state = s
    }

    @Synchronized
    override fun stop() {
        stopped = true
        state = PlayState.STOPPED
        transport("Stop")
    }

    @Synchronized
    override fun seek(ms: Long) {
        transport("Seek", "Unit" to "REL_TIME", "Target" to toHms(ms))
        moveTo(ms)
        // (Some drop what was lined up when they jump.)
        next = null
        tried = false
    }

    @Synchronized
    override fun volume(percent: Int) {
        call(info.volume ?: return, "RenderingControl", "SetVolume", "Channel" to "Master", "DesiredVolume" to "$percent")
        volume = percent
    }

    /** Lines up the song after this one. */
    private fun lineUp() {
        tried = true
        val i = after() ?: return
        val item = items[i]
        val (url, kind) = address(item)
        try {
            transport("SetNextAVTransportURI", "NextURI" to url, "NextURIMetaData" to describe(item, url, kind))
            given = item.id
            next = i
        } catch (e: IOException) {
            // It doesn't do that: the next song is sent when this one ends.
        }
    }

    // ---------- what it's doing ----------

    private fun movedOn(i: Int) {
        at = i
        next = null
        tried = false
        given = null
        heard = true
        sentAt = clock()
        state = PlayState.PLAYING
        moveTo(0)
    }

    /** Asks what it's doing, and goes on to the next song when it's time. Called about once a second. */
    @Synchronized
    override fun look(): Said {
        if (items.isEmpty()) return said()
        val says = xmlText(transport("GetTransportInfo"), "CurrentTransportState").uppercase()
        val place = transport("GetPositionInfo")
        if (looks++ % 5 == 0) info.volume?.let {
            try {
                volume = xmlText(call(it, "RenderingControl", "GetVolume", "Channel" to "Master"), "CurrentVolume").toIntOrNull() ?: volume
            } catch (e: IOException) {
                // next time
            }
        }
        val uri = xmlText(place, "TrackURI")
        val rel = fromHms(xmlText(place, "RelTime"))
        val id = uri.substringAfter("$MARK=", "").takeWhile { it.isDigit() }.toLongOrNull()
        val on = items.indexOfFirst { it.id == id }
        val young = clock() - sentAt < GRACE_MS
        val playing = says == "PLAYING"

        var go: Int? = null
        var over = false
        when {
            on >= 0 && on == at -> {
                other = null
                val was = position()
                if (playing && heard && length() > 0 && was + 6000 >= length() && rel != null && rel + 6000 < was) {
                    // The same song again: repeated, or not any more.
                    if (next == on) movedOn(on) else if (given == id) over = after() == null
                }
                if (playing) heard = true
            }
            // On to the one lined up, but it's not to play after all.
            on >= 0 && playing && next == null && given == id -> after().let { if (it == null) over = true else go = it }
            // On to another by itself: the one lined up, or one picked on the speaker or in its app.
            on >= 0 && playing && (next == on || !young) -> {
                other = null
                movedOn(on)
            }
            on >= 0 -> {}
            // One of ours that's been taken out of the queue since it was lined up: not that one.
            id != null && playing && heard -> after().let { if (it == null) over = true else go = it }
            id == null && playing && uri.isNotEmpty() && !young -> {
                val since = other ?: clock().also { other = it }
                if (clock() - since > 4000) throw TakenOverException()
            }
        }

        val ours = items.getOrNull(at)?.id == id
        var jump: Long? = null
        when {
            stopped -> {}
            playing && ours -> {
                if (state != PlayState.PLAYING) wake(PlayState.PLAYING)
                if (rel != null) {
                    // Whole seconds, so ours runs on unless it's off by more. Just after a song starts,
                    // some still say where the last one was.
                    val new = clock() - sentAt < 4000 && seekTo == null
                    val p = position()
                    if (abs(p / 1000 - rel / 1000) > 1 && !(new && rel > p)) moveTo(rel)
                }
                jump = seekTo
                seekTo = null
            }
            says == "PAUSED_PLAYBACK" && heard -> {
                state = PlayState.PAUSED
                moveTo(rel ?: position())
            }
            says != "STOPPED" && says != "NO_MEDIA_PRESENT" -> {}
            heard -> {
                // At its end, with nothing lined up (or it doesn't do that): the next is sent now.
                val ended = length() == 0L || position() + 5000 >= length()
                go = if (ended) after() else null
                if (go == null) halted()
            }
            !young -> {
                // It couldn't play it: on to the next, but not round and round.
                go = (at + 1).takeIf { it <= items.lastIndex }
                if (go == null) halted()
            }
        }
        val to = go
        when {
            over -> stop()
            to != null -> playAt(to, 0)
            jump != null -> try {
                seek(jump)
            } catch (e: IOException) {
                // it plays from the start, then
            }
            state == PlayState.PLAYING && heard && !tried -> lineUp()
        }
        return said()
    }

    private fun halted() {
        moveTo(position())
        state = PlayState.STOPPED
        stopped = true
    }

    private fun said() = Said(state, items.getOrNull(at)?.id, position(), volume)

    private companion object {
        /** Added to a song's address, naming its place in the queue. */
        const val MARK = "plexoraItem"

        /** How long a song may take to start before a speaker that says "stopped" is believed. */
        const val GRACE_MS = 12_000L
    }
}
