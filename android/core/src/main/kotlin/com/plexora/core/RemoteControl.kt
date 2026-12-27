package com.plexora.core

import com.plexora.core.PlexClient.PlayState
import kotlinx.serialization.json.JsonElement
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.io.IOException
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit

/** What plays here, for those who control it. */
data class Shown(
    val state: PlayState = PlayState.STOPPED,
    val key: String = "",
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val volume: Int = 0,
    val shuffled: Boolean = false,
    val repeat: Repeat = Repeat.OFF,
    /** The play queue on the server that this came from, and the song's place in it. */
    val queue: String = "",
    val queueVersion: Long = 0,
    val item: String = "",
)

/** A play queue on the server: its songs, each with Plex's number for its place. */
class ServerQueue(val id: String, val version: Long, val shuffled: Boolean, val selected: Int, val songs: List<Pair<String, Track>>)

/** What someone asks of this player. */
sealed interface Order {
    data class PlayQueue(val queue: ServerQueue, val start: Int, val offsetMs: Long, val repeat: Repeat?, val shuffled: Boolean = queue.shuffled) : Order

    /** Songs were added to, moved in or taken from the queue that plays. */
    data class QueueChanged(val queue: ServerQueue, /** Whether it's shuffled now, when that's said. */ val shuffled: Boolean? = null) : Order
    data object Play : Order
    data object Pause : Order
    data object Next : Order
    data object Previous : Order
    data class Seek(val ms: Long) : Order
    data class Step(val ms: Long) : Order
    data class SkipTo(val item: String, val key: String) : Order
    data class Set(val volume: Int?, val shuffle: Boolean?, val repeat: Repeat?) : Order
}

/**
 * This app as a Plex player: Plexamp and the Plex apps on other devices list it in their cast menu
 * and control it. A small web server on the home network describes the player, says what plays (when
 * asked, or sent to those who subscribe) and takes commands; plex.tv is told where it answers. A
 * websocket to plex.tv is held open too: while it is, plex.tv lists the player as on, which Home
 * Assistant wants, and it passes on commands from those who can't reach this device directly.
 */
class RemoteControl(
    private val plex: PlexClient,
    private val version: String,
    private val shown: () -> Shown,
    private val pubsub: String = "https://pubsub.plex.tv",
    private val order: (Order) -> Unit,
) {
    private class Follower(val url: String) {
        @Volatile var seen = System.nanoTime()
    }

    internal class Ask(val path: String, val query: Map<String, String>, val client: String, val from: String)

    private val lock = Object()
    private var server: ServerSocket? = null
    private var pool: ExecutorService? = null
    private var socket: WebSocket? = null
    private val followers = HashMap<String, Follower>()
    private val commandIds = HashMap<String, String>()
    private var news = 0L

    /** Where it answers; "" while it doesn't. */
    @Volatile var address = ""
        private set

    /** Why others may not find it. */
    @Volatile var problem = ""
        private set

    val setUp: Boolean get() = plex.settings.plex.playerToken.isNotEmpty()

    // ---------- on and off ----------

    /** Starts answering, once it's a player on the account. Can be called again. */
    @Synchronized
    fun start() {
        if (!setUp || server != null) return
        val s = PORTS.firstNotNullOfOrNull {
            try {
                ServerSocket(it)
            } catch (e: IOException) {
                null
            }
        }
        if (s == null) {
            problem = "Other apps are using the ports this needs."
            return
        }
        val p = Executors.newCachedThreadPool { r -> Thread(r, "plexora-remote").apply { isDaemon = true } }
        server = s
        pool = p
        p.execute { accept(s, p) }
        p.execute { tell(s) }
        p.execute { publish(s) }
        p.execute { listen(s) }
    }

    @Synchronized
    fun stop() {
        server?.close()
        server = null
        pool?.shutdownNow()
        pool = null
        socket?.cancel()
        address = ""
        synchronized(lock) {
            followers.clear()
            commandIds.clear()
        }
    }

    /** What plays has changed: those who follow are told now. */
    fun changed() = synchronized(lock) {
        news++
        lock.notifyAll()
    }

    // ---------- answering ----------

    private fun accept(s: ServerSocket, p: ExecutorService) {
        while (!s.isClosed) {
            try {
                val c = s.accept()
                p.execute { c.use(::answer) }
            } catch (e: IOException) {
                // closed, or one that hung up
            } catch (e: RejectedExecutionException) {
                return
            }
        }
    }

    private fun answer(c: Socket) {
        try {
            c.soTimeout = 10_000
            val lines = head(c).split("\r\n")
            val (method, target) = lines[0].split(' ').let { (it.getOrNull(0) ?: return) to (it.getOrNull(1) ?: return) }
            val headers = lines.drop(1).filter { ':' in it }.associate { it.substringBefore(':').trim().lowercase() to it.substringAfter(':').trim() }
            val url = "http://localhost$target".toHttpUrlOrNull() ?: return
            val query = query(url)
            val a = Ask(url.encodedPath, query, headers["x-plex-client-identifier"] ?: query["X-Plex-Client-Identifier"].orEmpty(), c.inetAddress.hostAddress.orEmpty())
            val (status, body) = if (method == "OPTIONS") "200 OK" to "" else route(a)
            val bytes = body.toByteArray()
            c.getOutputStream().apply {
                write(
                    ("HTTP/1.1 $status\r\nContent-Type: text/xml; charset=utf-8\r\nContent-Length: ${bytes.size}\r\nAccess-Control-Allow-Origin: *\r\n" +
                        "Access-Control-Allow-Methods: GET, POST, OPTIONS\r\nAccess-Control-Allow-Headers: *\r\nAccess-Control-Expose-Headers: X-Plex-Client-Identifier\r\n" +
                        "X-Plex-Client-Identifier: ${plex.settings.plex.playerClientId}\r\nConnection: close\r\n\r\n").toByteArray(),
                )
                write(bytes)
                flush()
            }
            if (a.path == "/player/timeline/subscribe") send(a.client)
        } catch (e: IOException) {
            // it hung up
        }
    }

    /** The request without its body, which none of the commands has. */
    private fun head(c: Socket): String {
        val input = c.getInputStream().buffered()
        val out = StringBuilder()
        while (!out.endsWith("\r\n\r\n")) {
            val b = input.read()
            if (b < 0 || out.length > 64 * 1024) throw IOException("Not a request")
            out.append(b.toChar())
        }
        return out.toString()
    }

    /** Answers a request, or a command that plex.tv passes on. */
    internal fun route(a: Ask): Pair<String, String> {
        val command = a.query["commandID"]
        if (command != null && a.client.isNotEmpty()) synchronized(lock) { commandIds[a.client] = command }
        return try {
            when (a.path) {
                "/resources" -> OK to describe()
                "/" -> OK to "$XML<MediaContainer machineIdentifier=\"${plex.settings.plex.playerClientId}\" version=\"1.0\"/>"
                "/player/timeline/subscribe" -> {
                    val port = a.query["port"]?.toIntOrNull()
                    if (a.client.isEmpty() || port == null) return "400 Bad Request" to ""
                    val host = if (':' in a.from) "[${a.from}]" else a.from
                    synchronized(lock) { followers[a.client] = Follower("${if (a.query["protocol"] == "https") "https" else "http"}://$host:$port") }
                    DONE
                }
                "/player/timeline/unsubscribe" -> DONE.also { synchronized(lock) { followers.remove(a.client) } }
                "/player/timeline/poll" -> {
                    synchronized(lock) { followers[a.client]?.seen = System.nanoTime() }
                    if (a.query["wait"] == "1") waitForNews()
                    OK to timeline(command ?: "0")
                }
                else -> {
                    val order = order(a)
                    when {
                        order != null -> DONE.also { order(order) }
                        // (moving about in menus is for TV apps)
                        a.path.startsWith("/player/") -> DONE
                        else -> "404 Not Found" to ""
                    }
                }
            }
        } catch (e: IOException) {
            problem = e.message.orEmpty()
            "500 Internal Server Error" to ""
        }
    }

    private fun waitForNews() = synchronized(lock) {
        val last = news
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(15)
        while (news == last) {
            val ms = (end - System.nanoTime()) / 1_000_000
            if (ms <= 0) break
            try {
                lock.wait(ms)
            } catch (e: InterruptedException) {
                break
            }
        }
    }

    private fun order(a: Ask): Order? {
        val q = a.query
        val on = q["shuffle"]?.let { it == "1" }
        // (a Plexora says it apart: it has put them in that order itself)
        val shuffled = q["shuffled"]?.let { it == "1" }
        return when (a.path.removePrefix("/player/playback/")) {
            "playMedia" -> {
                val key = q["key"].orEmpty().removePrefix("/library/metadata/")
                val id = q["containerKey"].orEmpty().substringAfter("/playQueues/", "").takeWhile { it.isDigit() }
                val queue = if (id.isNotEmpty()) read(plex.get("/playQueues/$id", "own" to "1", "window" to "200")) else {
                    if (key.isEmpty() || !key.all { it.isDigit() }) throw PlexException("Not a song.")
                    ServerQueue("", 0, false, 0, plex.itemsOf(plex.get("/library/metadata/$key")).map { "" to track(it) })
                }
                // (the song named, when it's in the queue, else the queue's own pick)
                val start = queue.selected.takeIf { queue.songs.getOrNull(it)?.second?.key == key } ?: queue.songs.indexOfFirst { it.second.key == key }.takeIf { it >= 0 } ?: queue.selected
                Order.PlayQueue(queue, start, q["offset"]?.toDoubleOrNull()?.toLong() ?: 0, repeatOf(q["repeat"]), shuffled ?: queue.shuffled)
            }
            "createPlayQueue" -> {
                val made = plex.call("POST", "/playQueues", "type" to "audio", "uri" to q["uri"].orEmpty(), "shuffle" to if (on == true) "1" else "0", "continuous" to "0")
                read(made).let { Order.PlayQueue(it, it.selected, 0, null) }
            }
            "refreshPlayQueue" -> Order.QueueChanged(read(plex.get("/playQueues/${q["playQueueID"].orEmpty().filter { it.isDigit() }}", "own" to "1", "window" to "200")), shuffled)
            "play" -> Order.Play
            "pause", "stop" -> Order.Pause
            "skipNext" -> Order.Next
            "skipPrevious" -> Order.Previous
            "stepForward" -> Order.Step(30_000)
            "stepBack" -> Order.Step(-15_000)
            "seekTo" -> Order.Seek(q["offset"]?.toDoubleOrNull()?.toLong() ?: return null)
            "skipTo" -> Order.SkipTo(q["playQueueItemID"].orEmpty(), q["key"].orEmpty().removePrefix("/library/metadata/"))
            "setParameters" -> Order.Set(q["volume"]?.toDoubleOrNull()?.toInt()?.coerceIn(0, 100), on, repeatOf(q["repeat"]))
            else -> null
        }
    }

    private fun read(v: JsonElement): ServerQueue {
        val c = v["MediaContainer"]
        val songs = plex.itemsOf(v).map { it["playQueueItemID"].text to track(it) }
        if (songs.isEmpty()) throw PlexException("That play queue is empty.")
        val on = c["playQueueSelectedItemID"].text
        return ServerQueue(c["playQueueID"].text, c["playQueueVersion"].long, c["playQueueShuffled"].flag, songs.indexOfFirst { it.first == on && on.isNotEmpty() }.coerceAtLeast(0), songs)
    }

    // ---------- what it says ----------

    private fun describe(): String {
        val at = address.toHttpUrlOrNull()
        val id = plex.settings.plex.playerClientId
        val state = when (shown().state) {
            PlayState.PLAYING -> "playing"
            PlayState.STOPPED -> "stopped"
            else -> "paused"
        }
        return "$XML<MediaContainer><Player title=\"${xmlEscape(plex.deviceName)}\" protocol=\"plex\" protocolVersion=\"1\" protocolCapabilities=\"timeline,playback,playqueues\" " +
            "machineIdentifier=\"$id\" product=\"$PRODUCT\" platform=\"Android\" platformVersion=\"\" deviceClass=\"phone\" state=\"$state\" address=\"${at?.host.orEmpty()}\" port=\"${at?.port ?: 0}\" " +
            "version=\"$version\" provides=\"$PLAYER_PROVIDES\"><Connection protocol=\"http\" address=\"${at?.host.orEmpty()}\" port=\"${at?.port ?: 0}\" uri=\"$address\" local=\"1\"/></Player></MediaContainer>"
    }

    private fun timeline(command: String): String {
        val s = shown()
        val server = plex.settings.plex.base.toHttpUrlOrNull()
        fun attributes(vararg a: Pair<String, Any>) = a.joinToString("") { (k, v) -> " $k=\"${xmlEscape("$v")}\"" }
        val common = attributes("type" to "music", "volume" to s.volume, "shuffle" to if (s.shuffled) 1 else 0, "repeat" to number(s.repeat), "controllable" to CONTROLLABLE)
        val music = if (s.state == PlayState.STOPPED || s.key.isEmpty() || server == null) attributes("state" to "stopped", "time" to 0) else {
            attributes(
                "state" to s.state.id, "time" to s.positionMs, "duration" to s.durationMs, "ratingKey" to s.key, "key" to "/library/metadata/${s.key}",
                "machineIdentifier" to plex.settings.plex.serverId, "address" to server.host, "port" to server.port, "protocol" to server.scheme,
            ) + if (s.queue.isEmpty()) "" else attributes("playQueueID" to s.queue, "playQueueVersion" to s.queueVersion, "containerKey" to "/playQueues/${s.queue}", "playQueueItemID" to s.item)
        }
        return "$XML<MediaContainer commandID=\"${xmlEscape(command)}\" location=\"fullScreenMusic\"><Timeline$music$common/><Timeline type=\"video\" state=\"stopped\"/><Timeline type=\"photo\" state=\"stopped\"/></MediaContainer>"
    }

    /** Tells those who follow what plays: at once when it changes, each second while it plays, now and then otherwise. */
    private fun tell(s: ServerSocket) {
        var quiet = 0
        while (!s.isClosed) {
            val before = synchronized(lock) { news }
            try {
                synchronized(lock) { if (news == before) lock.wait(1000) }
            } catch (e: InterruptedException) {
                return
            }
            val ticked = synchronized(lock) { news == before }
            if (ticked) {
                if (shown().state != PlayState.PLAYING && ++quiet < 5) continue
                changed() // (for those waiting for an answer)
            }
            quiet = 0
            val all = synchronized(lock) {
                followers.values.removeAll { System.nanoTime() - it.seen > TimeUnit.SECONDS.toNanos(90) }
                followers.keys.toList()
            }
            all.forEach(::send)
        }
    }

    private fun send(client: String) {
        val (f, command) = synchronized(lock) { (followers[client] ?: return) to (commandIds[client] ?: "0") }
        val url = "${f.url}/:/timeline".toHttpUrlOrNull() ?: return
        val request = Request.Builder().url(url).header("X-Plex-Client-Identifier", plex.settings.plex.playerClientId).header("X-Plex-Product", PRODUCT)
            .post(timeline(command).toRequestBody("text/xml".toMediaType())).build()
        try {
            quick.newCall(request).execute().close()
        } catch (e: IOException) {
            synchronized(lock) { if (System.nanoTime() - f.seen > TimeUnit.SECONDS.toNanos(30)) followers.remove(client, f) }
        }
    }

    private val quick = plex.http.newBuilder().callTimeout(4, TimeUnit.SECONDS).build()

    // ---------- plex.tv ----------

    /** This device's address on the network that reaches the Plex server. */
    private fun home(): String? {
        val base = plex.settings.plex.base.toHttpUrlOrNull()
        return listOfNotNull(base?.let { it.host to it.port }, "8.8.8.8" to 80).firstNotNullOfOrNull { (host, port) ->
            try {
                // (nothing is sent: this only asks which address would be used)
                DatagramSocket().use { it.connect(InetSocketAddress(host, port)); it.localAddress as? Inet4Address }
                    ?.takeIf { !it.isLoopbackAddress && !it.isAnyLocalAddress }?.hostAddress
            } catch (e: IOException) {
                null
            } catch (e: RuntimeException) {
                null // (a host that can't be looked up)
            }
        }
    }

    private fun pause(seconds: Long): Boolean = try {
        Thread.sleep(seconds * 1000)
        true
    } catch (e: InterruptedException) {
        false
    }

    /** Keeps plex.tv up to date with where this answers. */
    private fun publish(s: ServerSocket) {
        var told = ""
        var at = 0L
        while (!s.isClosed) {
            val uri = home()?.let { "http://$it:${s.localPort}" }
            if (uri != null) {
                address = uri
                val say = "$uri|${plex.deviceName}"
                if (say != told || System.nanoTime() - at > TimeUnit.MINUTES.toNanos(30)) {
                    try {
                        plex.publishPlayer(uri)
                        told = say
                        at = System.nanoTime()
                        problem = ""
                    } catch (e: IOException) {
                        problem = e.message.orEmpty()
                    }
                }
            }
            if (!pause(20)) return
        }
    }

    /** Holds the websocket open, again after a while when it drops: longer each time it fails. */
    private fun listen(s: ServerSocket) {
        var wait = 5L
        var account = ""
        val client = plex.http.newBuilder().pingInterval(30, TimeUnit.SECONDS).readTimeout(0, TimeUnit.SECONDS).build()
        while (!s.isClosed) {
            val begun = System.nanoTime()
            try {
                if (account.isEmpty()) account = plex.playerAccount()
                val gone = java.util.concurrent.CountDownLatch(1)
                val p = plex.settings.plex
                val url = "$pubsub/sub/websockets/$account/${p.playerClientId}".toHttpUrl().newBuilder().addQueryParameter("X-Plex-Token", p.playerToken).build()
                socket = client.newWebSocket(Request.Builder().url(url).build(), object : WebSocketListener() {
                    override fun onMessage(webSocket: WebSocket, text: String) {
                        val a = passedOn(text) ?: return
                        try {
                            synchronized(this@RemoteControl) { pool }?.execute { route(a) }
                        } catch (e: RejectedExecutionException) {
                            // turned off meanwhile
                        }
                    }

                    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                        webSocket.close(1000, null)
                        gone.countDown()
                    }

                    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = gone.countDown()
                })
                gone.await()
            } catch (e: InterruptedException) {
                return
            } catch (e: IOException) {
                // plex.tv can't be reached now
            }
            if (System.nanoTime() - begun > TimeUnit.MINUTES.toNanos(1)) wait = 5
            if (!pause(wait)) return
            wait = (wait * 2).coerceAtMost(120)
        }
    }

    internal companion object {
        /** Plexamp itself uses 32500. */
        private val PORTS = 32510..32519
        private const val CONTROLLABLE = "volume,repeat,skipPrevious,seekTo,stepBack,stepForward,stop,playPause,shuffle,skipNext"
        private const val XML = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
        private const val OK = "200 OK"
        private val DONE = OK to "$XML<Response code=\"200\" status=\"OK\"/>"

        private fun query(u: HttpUrl) = (0 until u.querySize).associate { u.queryParameterName(it) to u.queryParameterValue(it).orEmpty() }

        /** A command that plex.tv passes on: `<Message command="processRemoteControlCommand"><Command path="/player/playback/pause" …/></Message>`. */
        fun passedOn(xml: String): Ask? {
            val tags = Regex("<\\w+((?:\\s+[\\w:-]+=\"[^\"]*\")*)\\s*/?>").findAll(xml)
                .map { t -> Regex("([\\w:-]+)=\"([^\"]*)\"").findAll(t.groupValues[1]).associate { it.groupValues[1] to xmlPlain(it.groupValues[2]) } }.toList()
            if (tags.getOrNull(0)?.get("command") != "processRemoteControlCommand") return null
            val attributes = tags.getOrNull(1) ?: return null
            val url = ("http://localhost/" + (attributes["path"] ?: return null).removePrefix("/")).toHttpUrlOrNull() ?: return null
            val q = attributes - "path" + query(url)
            return Ask(url.encodedPath, q, q["clientIdentifier"] ?: q["X-Plex-Client-Identifier"].orEmpty(), "")
        }
    }
}
