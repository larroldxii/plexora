package com.plexora.core

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

const val PRODUCT = "Plexora"
internal const val PLAYER_PROVIDES = "client,player,pubsub-player"

/**
 * Talks to plex.tv and the Plex server. Calls block, so they're made off the main thread. When the
 * server can't be reached at its saved address, it's looked for at its other ones and asked again.
 */
class PlexClient(
    val settings: SettingsStore,
    private val version: String,
    http: OkHttpClient = OkHttpClient(),
    private val plexTv: String = "https://plex.tv",
    private val platform: String = "Android",
) {
    internal val http: OkHttpClient = http.newBuilder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    private val findLock = Any()
    private var foundAt: Long? = null

    // ---------- requests ----------

    private fun headers(rb: Request.Builder, token: String, clientId: String): Request.Builder {
        rb.header("Accept", "application/json")
            .header("X-Plex-Client-Identifier", clientId)
            .header("X-Plex-Product", PRODUCT)
            .header("X-Plex-Version", version)
            .header("X-Plex-Platform", platform)
            .addUnsafeNonAscii("X-Plex-Device-Name", deviceName)
        if (token.isNotEmpty()) rb.header("X-Plex-Token", token)
        return rb
    }

    val deviceName: String
        get() = settings.plex.deviceName.filterNot { it.isISOControl() }.trim().take(40).trim().ifEmpty { PRODUCT }

    private fun Request.Builder.addUnsafeNonAscii(name: String, value: String): Request.Builder {
        val h = build().headers.newBuilder().addUnsafeNonAscii(name, value).build()
        return headers(h)
    }

    private fun plexTv(method: String, path: String, query: List<Pair<String, String>> = emptyList(), token: String = ""): JsonElement =
        parse(plexTvText(method, path, query, token))

    /** An answer of plex.tv's to the signed-in account, as it is: the older ones are XML. */
    internal fun plexTvText(path: String): String = plexTvText("GET", path, emptyList(), signedIn())

    private fun plexTvText(method: String, path: String, query: List<Pair<String, String>>, token: String, asPlayer: Boolean = false): String {
        val url = (plexTv + path).toHttpUrl().with(query)
        val body = if (method == "POST" || method == "PUT") ByteArray(0).toRequestBody() else null
        val rb = headers(Request.Builder().url(url), token, if (asPlayer) settings.plex.playerClientId else settings.plex.clientId)
        if (asPlayer) rb.header("X-Plex-Provides", PLAYER_PROVIDES).header("X-Plex-Device", platform).header("X-Plex-Model", "standalone")
        val request = rb.method(method, body).build()
        val response = try {
            http.newCall(request).execute()
        } catch (e: IOException) {
            throw PlexException("Couldn't reach plex.tv", e)
        }
        response.use {
            if (it.code == 401) throw PlexException("Plex rejected the sign-in. Sign in to Plex again.")
            if (!it.isSuccessful) throw PlexException("plex.tv answered ${it.code}")
            return it.body?.string().orEmpty()
        }
    }

    private fun parse(text: String): JsonElement =
        try {
            if (text.isBlank()) JsonNull else json.parseToJsonElement(text)
        } catch (e: IllegalArgumentException) {
            JsonNull
        }

    internal fun <T> send(
        method: String,
        path: String,
        query: List<Pair<String, String>>,
        clientId: String?,
        content: RequestBody? = null,
        /** A friend's, to do it in their account. */
        token: String? = null,
        read: (okhttp3.Response) -> T,
    ): T {
        var base = ""
        fun once(): T {
            val s = settings.plex
            base = s.base
            if (base.isEmpty() || s.accessToken.isEmpty()) throw PlexException("Connect to your Plex server first.")
            val url = (base + path).toHttpUrlOrNull()?.with(query) ?: throw PlexException("$base isn't a server address.")
            val body = content ?: if (method == "PUT" || method == "POST") ByteArray(0).toRequestBody() else null
            val request = headers(Request.Builder().url(url), token ?: s.accessToken, clientId ?: s.clientId).method(method, body).build()
            http.newCall(request).execute().use {
                if (it.code == 401 && token != null) throw PlexException("Plex didn't let you into your friend's account. Refresh your friends and try again.")
                if (it.code == 404) throw NotThereException("Plex answered 404 for $path")
                if (it.code == 401) throw PlexException("Plex rejected the sign-in. Sign in to Plex again.")
                if (!it.isSuccessful) throw PlexException("Plex answered ${it.code} for $path")
                return read(it)
            }
        }
        return try {
            once()
        } catch (e: PlexException) {
            throw e
        } catch (e: IOException) {
            // A change isn't sent twice unless it can't have arrived the first time.
            if (method != "GET" && !neverConnected(e)) throw PlexException("Plex stopped answering", e)
            try {
                findServer(base)
            } catch (x: IOException) {
                throw NoServerException("Can't reach your Plex server", e)
            }
            try {
                once()
            } catch (x: PlexException) {
                throw x
            } catch (x: IOException) {
                throw NoServerException("Can't reach your Plex server", x)
            }
        }
    }

    private fun neverConnected(e: IOException) =
        e is java.net.ConnectException || e is java.net.UnknownHostException || e is java.net.NoRouteToHostException

    internal fun call(method: String, path: String, vararg query: Pair<String, String>, clientId: String? = null, token: String? = null): JsonElement =
        send(method, path, query.toList(), clientId, token = token) { parse(it.body?.string().orEmpty()) }

    internal fun get(path: String, vararg query: Pair<String, String>, token: String? = null): JsonElement = call("GET", path, *query, token = token)

    internal fun bytes(path: String): ByteArray = send("GET", path, emptyList(), null) { it.body?.bytes() ?: ByteArray(0) }

    internal fun upload(path: String, jpeg: ByteArray) = send("POST", path, emptyList(), null, jpeg.toRequestBody("image/jpeg".toMediaType())) {}

    /**
     * The items of an answer. A page that isn't Plex's (a hotel's Wi-Fi sign-in, say) is an error
     * rather than an empty list, which would empty playlists and delete their downloads.
     */
    internal fun itemsOf(v: JsonElement): List<JsonElement> {
        if (v["MediaContainer"] == null) throw PlexException("Something other than your Plex server answered.")
        return v.metadata
    }

    /** Every item of a list, read 500 at a time. */
    internal fun paged(path: String, vararg query: Pair<String, String>, token: String? = null): List<JsonElement> {
        val out = ArrayList<JsonElement>()
        while (true) {
            val v = get(path, *query, "X-Plex-Container-Start" to "${out.size}", "X-Plex-Container-Size" to "$PAGE", token = token)
            val items = itemsOf(v)
            out += items
            val total = v["MediaContainer"]["totalSize"].number?.toInt()
            if (items.size < PAGE || total != null && out.size >= total) return out
        }
    }

    internal val section: String
        get() = settings.plex.sectionKey.ifEmpty { throw PlexException("Pick your Plex music library first.") }

    // ---------- signing in ----------

    /** Starts signing in: the page at [Pin.url] approves it, then [checkPin] says so. */
    fun startPin(): Pin = startPin(asPlayer = false)

    private fun startPin(asPlayer: Boolean): Pin {
        val v = parse(plexTvText("POST", "/api/v2/pins", listOf("strong" to "true"), "", asPlayer))
        val id = v["id"].long
        val code = v["code"].text
        if (id == 0L || code.isEmpty()) throw PlexException("plex.tv didn't start the sign-in")
        val query = "https://x/".toHttpUrl().newBuilder()
            .addQueryParameter("clientID", if (asPlayer) settings.plex.playerClientId else settings.plex.clientId)
            .addQueryParameter("code", code)
            .addQueryParameter("context[device][product]", PRODUCT)
            .apply { if (asPlayer) addQueryParameter("context[device][deviceName]", deviceName) }
            .build().encodedQuery
        return Pin(id, code, "https://app.plex.tv/auth#?$query")
    }

    /** True once the sign-in has been approved (it's then saved). */
    fun checkPin(id: Long): Boolean {
        val token = plexTv("GET", "/api/v2/pins/$id")["authToken"].text
        if (token.isEmpty()) return false
        settings.update { it.copy(token = token) }
        return true
    }

    // ---------- this app as a player on the account, for others to control (see RemoteControl) ----------

    /** Starts adding it: Plex asks to approve it as when signing in, then [checkPlayerPin] says so. */
    fun startPlayerPin(): Pin {
        signedIn()
        return startPin(asPlayer = true)
    }

    fun checkPlayerPin(id: Long): Boolean {
        val token = parse(plexTvText("GET", "/api/v2/pins/$id", emptyList(), "", asPlayer = true))["authToken"].text
        if (token.isEmpty()) return false
        settings.update { it.copy(playerToken = token) }
        return true
    }

    private fun asPlayer(method: String, path: String, vararg query: Pair<String, String>) = plexTvText(method, path, query.toList(), settings.plex.playerToken, asPlayer = true)

    private fun playerDevice(): String = xmlTags(asPlayer("GET", "/devices.xml"), "Device")
        .find { it("clientIdentifier") == settings.plex.playerClientId }?.invoke("id").orEmpty()
        .ifEmpty { throw PlexException("This phone is no longer a player on your Plex account. Set it up again.") }

    /** Tells plex.tv where on the home network this player answers, and what it's called. */
    internal fun publishPlayer(uri: String) {
        asPlayer("PUT", "/devices/${playerDevice()}", "Connection[][uri]" to uri, "name" to deviceName)
    }

    /** Takes this player off the account (when plex.tv can be reached) and forgets it. */
    fun removePlayer() {
        try {
            asPlayer("DELETE", "/devices/${playerDevice()}.xml")
        } catch (e: IOException) {
            // it's forgotten here either way
        }
        settings.update { it.copy(playerToken = "") }
    }

    /** The account's number, as the player. */
    internal fun playerAccount(): String =
        parse(asPlayer("GET", "/api/v2/user"))["id"].text.ifEmpty { throw PlexException("plex.tv gave no account number") }

    fun account(): Account {
        val v = plexTv("GET", "/api/v2/user", token = signedIn())
        val username = v["username"].text
        val name = listOf(v["friendlyName"].text, v["title"].text, username).firstOrNull { it.isNotBlank() }.orEmpty().trim()
        return Account(name, username, v["thumb"].text)
    }

    private fun signedIn() = settings.plex.token.ifEmpty { throw PlexException("Sign in to Plex first.") }

    fun servers(): List<Server> =
        plexTv("GET", "/api/v2/resources", listOf("includeHttps" to "1", "includeRelay" to "1"), signedIn()).items
            .filter { "server" in it["provides"].text }
            .map { r ->
                val connections = r["connections"].items.map {
                    Connection(it["uri"].text, it["local"].flag, it["relay"].flag, it["address"].text, it["port"].long)
                }
                Server(
                    r["clientIdentifier"].text, r["name"].text, r["owned"].flag, r["accessToken"].text,
                    connections.sortedWith(compareBy({ it.relay }, { !it.local })),
                )
            }

    /** The devices on the account, players among them, as plex.tv lists them. */
    internal fun resources(): List<JsonElement> =
        plexTv("GET", "/api/v2/resources", listOf("includeHttps" to "1", "includeRelay" to "0", "includeIPv6" to "0"), signedIn()).items

    // ---------- looking after the library ----------

    /** Which Plex the server runs, or why it can't be asked. */
    fun version(): String = get("/identity")["MediaContainer"]["version"].text.substringBefore('-')

    /** Has the server look for new and changed files. */
    fun scan() {
        call("GET", "/library/sections/$section/refresh")
    }

    /** Has the server forget what's in its library but whose files are gone. */
    fun emptyTrash() {
        call("PUT", "/library/sections/$section/emptyTrash")
    }

    /** Has the server look up an item's cover and details again. */
    fun refreshItem(key: String) {
        call("PUT", "/library/metadata/$key/refresh")
    }

    // ---------- choosing the server ----------

    /** Uses the best address of a server from [servers] that answers. */
    fun useServer(server: Server) {
        val token = server.token.ifEmpty { settings.plex.token }
        val at = addressesOf(server).sortedBy { settings.plex.rank(it.second) }
        val best = firstAnswering(at.map { it.first }, token, server.id, 6)
            ?: throw PlexException("\"${server.name}\" doesn't answer. Is it on, and is this device online?")
        switchTo(at[best].first, at[best].second, server)
    }

    /** Uses a server at this address of it. */
    fun useServer(server: Server, at: Connection) {
        val url = cleanUrl(at.uri)
        val token = server.token.ifEmpty { settings.plex.token }
        firstAnswering(listOf(url), token, server.id, 8) ?: throw PlexException("\"${server.name}\" doesn't answer at $url")
        switchTo(url, if (at.relay) Via.RELAY else if (at.local) Via.HOME else Via.OUTSIDE, server)
    }

    /** Uses a server by an address typed in, with its own [token] when there's no sign-in. */
    fun useAddress(address: String, token: String = "") {
        val url = cleanUrl(address).let { if ("://" in it) it else "http://$it" }
        if (url.toHttpUrlOrNull() == null) throw PlexException("Enter the server's address, such as http://192.168.1.20:32400")
        if (token.isNotBlank()) {
            val id = identity(url, token.trim(), 10) ?: throw PlexException("Can't reach a Plex server at $url")
            check(url, token.trim(), "the token")
            settings.update { if (it.token.isEmpty()) it.copy(token = token.trim()) else it }
            return switchTo(url, viaOf(url), Server(id, "", false, token.trim(), emptyList()))
        }
        val listed = try {
            servers()
        } catch (e: PlexException) {
            emptyList()
        }
        val id = identity(url, settings.plex.accessToken, 10) ?: throw PlexException("Can't reach a Plex server at $url")
        val server = listed.find { it.id == id } ?: Server(id, "", false, "", emptyList())
        check(url, server.token.ifEmpty { signedIn() })
        switchTo(url, viaOf(url), server)
    }

    /** /identity answers anyone, so a server typed in is also asked something that needs the sign-in. */
    private fun check(url: String, token: String, what: String = "your sign-in") {
        val request = headers(Request.Builder().url("$url/library/sections"), token, settings.plex.clientId).build()
        try {
            http.newCall(request).execute().use {
                if (it.code == 401) throw PlexException("The server at $url didn't accept $what.")
                if (!it.isSuccessful) throw PlexException("$url answered ${it.code}")
            }
        } catch (e: PlexException) {
            throw e
        } catch (e: IOException) {
            throw PlexException("Can't reach $url", e)
        }
    }

    private fun switchTo(url: String, via: Via, server: Server?) = settings.update { s ->
        val same = server == null || server.id.isEmpty() || s.serverId.isEmpty() || server.id == s.serverId
        val old = s.base
        var n = s.copy(
            serverUrl = url,
            serverVia = via.id,
            serverUrlBefore = when {
                !same -> ""
                url != old -> old
                else -> s.serverUrlBefore
            },
            // Another server's library and home addresses are no use for this one.
            homeUrls = if (same) s.homeUrls else emptyList(),
            sectionKey = if (same) s.sectionKey else "",
            sectionTitle = if (same) s.sectionTitle else "",
        )
        if (server != null) {
            n = n.copy(
                serverId = server.id.ifEmpty { n.serverId },
                serverName = server.name.ifEmpty { if (same) n.serverName else "" },
                serverToken = when {
                    server.token.isNotEmpty() -> if (server.token == s.token) "" else server.token
                    same -> n.serverToken
                    else -> ""
                },
            )
        }
        if (via == Via.HOME) n.rememberHome(url) else n
    }

    /** The machine identifier of the server at [url], or null when none answers there. */
    private fun identity(url: String, token: String, seconds: Long): String? {
        val address = "$url/identity".toHttpUrlOrNull() ?: return null
        val quick = http.newBuilder().callTimeout(seconds, TimeUnit.SECONDS).build()
        return try {
            quick.newCall(headers(Request.Builder().url(address), token, settings.plex.clientId).build()).execute().use {
                if (it.isSuccessful) parse(it.body?.string().orEmpty())["MediaContainer"]["machineIdentifier"].text.ifEmpty { null } else null
            }
        } catch (e: IOException) {
            null
        }
    }

    /**
     * Of [urls], asked all at once, the first in the list where the server answers. With an [id],
     * only that server counts: another network can have a different one at the same home address,
     * and it shouldn't be sent this one's sign-in, so the token goes only to answers that match.
     */
    private fun firstAnswering(urls: List<String>, token: String, id: String, seconds: Long): Int? {
        if (urls.isEmpty()) return null
        val pool = Executors.newFixedThreadPool(urls.size)
        try {
            val tries = urls.map { u ->
                pool.submit(Callable {
                    val found = identity(u, if (id.isEmpty()) token else "", seconds)
                    found != null && (id.isEmpty() || found == id)
                })
            }
            return tries.indexOfFirst { it.get() }.takeIf { it >= 0 }
        } finally {
            pool.shutdownNow()
        }
    }

    /**
     * A server's addresses. Each home one is also tried as plain http to its IP: Plex gives them as
     * `*.plex.direct` names, which some routers won't look up.
     */
    private fun addressesOf(server: Server): List<Pair<String, Via>> = server.connections.flatMap { c ->
        val via = if (c.relay) Via.RELAY else if (c.local) Via.HOME else Via.OUTSIDE
        val host = if (':' in c.address) "[${c.address}]" else c.address
        listOfNotNull(
            cleanUrl(c.uri).takeIf { it.isNotEmpty() }?.let { it to via },
            if (via == Via.HOME && c.uri.startsWith("https://") && c.address.isNotEmpty() && c.port > 0) "http://$host:${c.port}" to via else null,
        )
    }.distinctBy { it.first }

    private fun savedServer(): Server {
        val s = settings.plex
        val all = servers()
        return all.find { s.serverId.isNotEmpty() && it.id == s.serverId }
            ?: all.takeIf { s.serverId.isEmpty() }?.let { l ->
                l.find { s.serverName.isNotEmpty() && it.name == s.serverName } ?: l.filter { it.owned }.singleOrNull()
            }
            ?: throw PlexException("Plex didn't list your server. Is it on, and signed in to the same Plex account?")
    }

    private fun candidates(): Pair<List<Pair<String, Via>>, Server?> {
        val server = try {
            savedServer()
        } catch (e: PlexException) {
            null
        }
        val listed = server?.let(::addressesOf).orEmpty()
        val known = settings.plex.knownHomeUrls().map { u -> u to (listed.find { it.first == u }?.second ?: Via.HOME) }
        return (known + listed).distinctBy { it.first } to server
    }

    /**
     * Looks for the saved server at every address it may have, at most every 20 seconds. [failed] is
     * the address that didn't answer: when another request has moved on from it, there's nothing to do.
     */
    fun findServer(failed: String = settings.plex.base): String = synchronized(findLock) {
        if (settings.plex.base != failed) return settings.plex.base
        val now = System.nanoTime()
        foundAt?.let { if (now - it < TimeUnit.SECONDS.toNanos(20)) throw PlexException("Looked for the Plex server a moment ago.") }
        val (all, server) = candidates()
        val s = settings.plex
        val sorted = all.sortedBy { s.rank(it.second) }
        val i = firstAnswering(sorted.map { it.first }, server?.token?.ifEmpty { null } ?: s.accessToken, server?.id ?: s.serverId, 6)
        foundAt = System.nanoTime()
        if (i == null) throw PlexException("Can't reach your Plex server. Is it on, and is this device online?")
        switchTo(sorted[i].first, sorted[i].second, server)
        sorted[i].first
    }

    /** Moves to a better address (home rather than away or the relay) when one answers now. */
    fun preferBest(): Boolean {
        val s = settings.plex
        val now = s.rank(s.currentVia)
        if (s.token.isEmpty() || s.base.isEmpty() || now == 0) return false
        val (all, server) = candidates()
        val better = all.filter { s.rank(it.second) < now }.sortedBy { s.rank(it.second) }
        val i = firstAnswering(better.map { it.first }, server?.token?.ifEmpty { null } ?: s.accessToken, server?.id ?: s.serverId, 3) ?: return false
        switchTo(better[i].first, better[i].second, server)
        return true
    }

    /** The server's own id, by which players and play queues name it. */
    internal fun machineId(): String = settings.plex.serverId.ifEmpty { get("/identity")["MediaContainer"]["machineIdentifier"].text }

    /**
     * Where something else on the home network is to fetch songs from: the server's home address, a
     * plain http one first, as not every speaker can look up Plex's https names.
     */
    internal fun homeAddress(): String {
        val s = settings.plex
        var home = (listOf(s.base).filter(::isHomeUrl) + s.knownHomeUrls())
        if (home.none { it.startsWith("http://") }) home = home + candidates().first.filter { it.second == Via.HOME }.map { it.first }
        home = home.distinct().sortedBy { !it.startsWith("http://") }
        return firstAnswering(home, s.accessToken, s.serverId, 3)?.let { home[it] } ?: s.base
    }

    /** Asks a player on the network something, as a controller of it, or has it do something. */
    internal fun askPlayer(url: String, query: List<Pair<String, String>>, player: String, seconds: Long): String {
        toPlayer(url, query, player, seconds, settings.plex.token).use {
            if (!it.isSuccessful) throw PlexException("It answered ${it.code}")
            return it.body?.string().orEmpty()
        }
    }

    /**
     * Whether a player answers at the address [at]. It isn't sent the sign-in: an old address may be
     * someone else's by now. One that wants it (401, 403) is there too.
     */
    internal fun playerAnswers(at: String, player: String): Boolean = try {
        toPlayer("$at/resources", emptyList(), player, 3, "").use { it.isSuccessful || it.code == 401 || it.code == 403 }
    } catch (e: IOException) {
        false
    }

    private fun toPlayer(url: String, query: List<Pair<String, String>>, player: String, seconds: Long, token: String): Response {
        val address = url.toHttpUrlOrNull()?.with(query) ?: throw PlexException("$url isn't an address.")
        val request = headers(Request.Builder().url(address), token, settings.plex.clientId)
            .header("X-Plex-Target-Client-Identifier", player).header("Accept", "application/xml").build()
        return http.newBuilder().readTimeout(seconds, TimeUnit.SECONDS).connectTimeout(minOf(seconds, 8), TimeUnit.SECONDS).build().newCall(request).execute()
    }

    fun sections(): List<Section> = get("/library/sections")["MediaContainer"]["Directory"].items
        .filter { it["type"].text == "artist" }
        .map { Section(it["key"].text, it["title"].text) }

    fun useSection(section: Section) = settings.update { it.copy(sectionKey = section.key, sectionTitle = section.title) }

    // ---------- links ----------

    private fun link(path: String, query: List<Pair<String, String>>, base: String = settings.plex.base): String {
        val s = settings.plex
        return (base + path).toHttpUrlOrNull()?.with(query + ("X-Plex-Token" to s.accessToken))?.toString().orEmpty()
    }

    /** A picture of the server's as a JPEG, [size] pixels square. Large ones are never blown up. */
    fun photo(path: String, size: Int): ByteArray {
        val large = size > 1000
        val query = listOf("width" to "$size", "height" to "$size", "minSize" to "1", "upscale" to if (large) "0" else "1") +
            (if (large) listOf("quality" to "95") else emptyList()) + ("url" to path)
        return send("GET", "/photo/:/transcode", query, null) { it.body?.bytes() ?: ByteArray(0) }
    }

    /** The original file. The client id ties it to the Now Playing reports (see [timeline]). */
    fun streamUrl(t: Track, base: String = settings.plex.base): String =
        if (t.part.isEmpty()) "" else link(t.part, listOf("X-Plex-Client-Identifier" to settings.plex.playerClientId, "X-Plex-Product" to PRODUCT), base)

    /** A cover, for a speaker to show. */
    internal fun photoUrl(path: String, base: String): String =
        if (path.isEmpty()) "" else link("/photo/:/transcode", listOf("width" to "600", "height" to "600", "minSize" to "1", "upscale" to "1", "url" to path), base)

    /** The song as MP3, made by Plex as it's read: for formats that can't be played here, and over the relay. */
    fun transcodeUrl(t: Track, fromSeconds: Long = 0, kbps: Int = 320, base: String = settings.plex.base): String =
        link(TRANSCODE, transcodeQuery(t, settings.plex.playerClientId, fromSeconds, kbps), base)

    private fun transcodeQuery(t: Track, clientId: String, fromSeconds: Long = 0, kbps: Int = 320) = listOf(
        "path" to "/library/metadata/${t.key}",
        "mediaIndex" to "0",
        "partIndex" to "0",
        "protocol" to "http",
        "directPlay" to "0",
        "directStream" to "0",
        "musicBitrate" to "$kbps",
        "X-Plex-Client-Identifier" to clientId,
        "X-Plex-Product" to PRODUCT,
        "X-Plex-Platform" to "Chrome",
    ) + if (fromSeconds > 0) listOf("offset" to "$fromSeconds") else emptyList()

    /**
     * Reads a whole song, to keep it: the original, or as MP3 320. [read] gets its sound and its
     * length (-1 when Plex doesn't say); it's called again from the start when the server has moved.
     */
    fun <T> download(t: Track, mp3: Boolean, read: (InputStream, Long) -> T): T {
        // (this device's own id, so that Plex doesn't end what the player's is playing)
        val (path, query) = if (mp3) TRANSCODE to transcodeQuery(t, settings.plex.clientId) else t.part to emptyList()
        return send("GET", path, query, null) { r ->
            val body = r.body ?: throw PlexException("Plex sent nothing for ${t.title}")
            read(body.byteStream(), body.contentLength())
        }
    }

    val overRelay: Boolean get() = settings.plex.currentVia == Via.RELAY

    // ---------- telling Plex what's played ----------

    enum class PlayState(val id: String) { PLAYING("playing"), PAUSED("paused"), BUFFERING("buffering"), STOPPED("stopped") }

    /** Reports what's playing. Returns why, when playback was stopped from the server's Dashboard. */
    fun timeline(key: String, state: PlayState, positionMs: Long, durationMs: Long): String? {
        val v = call(
            "GET", "/:/timeline",
            "ratingKey" to key, "key" to "/library/metadata/$key", "state" to state.id,
            "time" to "$positionMs", "duration" to "$durationMs", "hasMDE" to "1",
            clientId = settings.plex.playerClientId,
        )["MediaContainer"]
        val why = v["terminationText"].text.trim()
        return why.ifEmpty { if (v["terminationCode"].text.isEmpty()) null else "Your Plex server stopped this playback." }
    }

    /**
     * Counts a play from when the server couldn't be told. It counts one when it's told of a place in the
     * song's first half and then of its end (see [MissedPlays]), and puts it in the history, which
     * [scrobble] doesn't, at the time it's told. (As the usual client: what plays now has its own.)
     */
    fun played(m: MissedPlay) {
        for ((state, at) in listOf(PlayState.PLAYING to m.durationMs / 4, PlayState.STOPPED to m.durationMs)) {
            get(
                "/:/timeline",
                "ratingKey" to m.key, "key" to "/library/metadata/${m.key}", "state" to state.id,
                "time" to "$at", "duration" to "${m.durationMs}", "hasMDE" to "1",
                "offline" to "1", "updated" to "${m.at}",
            )
        }
    }

    /** Counts a play. */
    fun scrobble(key: String) {
        get("/:/scrobble", "key" to key, "identifier" to "com.plexapp.plugins.library")
    }

    /** Rates a song from 1 to 10 in half stars; 0 takes its rating away. */
    fun rate(key: String, rating: Int) {
        val r = rating.coerceIn(0, 10)
        call("PUT", "/:/rate", "key" to key, "identifier" to "com.plexapp.plugins.library", "rating" to if (r == 0) "-1" else "$r")
    }

    private companion object {
        const val PAGE = 500
        const val TRANSCODE = "/music/:/transcode/universal/start.mp3"
    }
}

internal fun HttpUrl.with(query: List<Pair<String, String>>): HttpUrl =
    newBuilder().apply { query.forEach { (k, v) -> addQueryParameter(k, v) } }.build()
