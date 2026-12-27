package com.plexora.core

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.TimeUnit

/** How copying a playlist went. */
class Copied(val name: String, /** The new playlist's page. */ val url: String, val added: Int, val missing: List<Track>)

private class SpotifyException(val status: Int, message: String) : PlexException(message)

/**
 * Copies playlists to Spotify, and finds songs there, signed in as the user. Spotify lets apps in
 * only through a developer app, so the user makes one of their own (it's free) and gives its Client
 * ID. Signing in is Spotify's way for apps without a server (PKCE): there's no secret to keep.
 */
class Spotify(
    private val settings: SettingsStore,
    http: OkHttpClient = OkHttpClient(),
    /** Where Spotify is, for tests. */
    private val hosts: (String) -> String = { it },
    private val port: Int = PORT,
) {
    private val http = http.newBuilder().connectTimeout(8, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build()
    private var access: Pair<String, Long>? = null
    private var turn = System.nanoTime()

    val connected: Boolean get() = settings.spotify.connected

    /** Where the browser comes back to. The developer app must have exactly this Redirect URI. */
    val redirect = "http://127.0.0.1:$port/callback"

    // ---------- signing in ----------

    /**
     * Signs in through the browser, which [open] opens, waiting for up to five minutes while
     * [going]. False when it was stopped.
     */
    fun connect(clientId: String, open: (String) -> Unit, going: () -> Boolean): Boolean {
        val id = clientId.trim()
        if (!Regex("[0-9a-fA-F]{32}").matches(id)) throw PlexException("That doesn't look like a Client ID. It's 32 letters and numbers, in your app's settings at Spotify.")
        settings.updateSpotify { it.copy(clientId = id) }
        val verifier = random(64)
        val state = random(16)
        val back = try {
            ServerSocket(port, 5, InetAddress.getByName("127.0.0.1"))
        } catch (e: IOException) {
            throw PlexException("Another app is using what Spotify needs to answer Plexora. Close Plexora and other music apps, and try again.", e)
        }.use { server ->
            open(
                "https://accounts.spotify.com/authorize".toHttpUrl().with(
                    listOf(
                        "client_id" to id, "response_type" to "code", "redirect_uri" to redirect,
                        "code_challenge_method" to "S256", "code_challenge" to challenge(verifier), "scope" to SCOPES, "state" to state,
                    ),
                ).toString(),
            )
            answer(server, going)
        } ?: return false
        back.queryParameter("error")?.let { throw PlexException(if (it == "access_denied") "Plexora wasn't allowed on Spotify." else "The Spotify sign-in failed: $it") }
        val code = back.queryParameter("code")
        if (code == null || back.queryParameter("state") != state) throw PlexException("Spotify's answer didn't match this sign-in. Try again.")
        val v = token("grant_type" to "authorization_code", "code" to code, "redirect_uri" to redirect, "client_id" to id, "code_verifier" to verifier)
        keep(v)
        val refresh = v["refresh_token"].text
        try {
            // What copying needs. (Spotify can refuse the profile to such apps while this works.)
            call("GET", "/me/playlists", "limit" to "1")
        } catch (e: PlexException) {
            access = null
            throw e
        }
        val name = try {
            call("GET", "/me").let { it["display_name"].text.ifEmpty { it["id"].text } }
        } catch (e: PlexException) {
            ""
        }
        settings.updateSpotify { it.copy(refreshToken = refresh, userName = name) }
        return true
    }

    fun disconnect() {
        access = null
        settings.updateSpotify { it.copy(refreshToken = "", userName = "") }
    }

    /** Waits for the browser to come back, and answers it with a short page. */
    private fun answer(server: ServerSocket, going: () -> Boolean): HttpUrl? {
        val until = System.nanoTime() + TimeUnit.MINUTES.toNanos(5)
        server.soTimeout = 300
        while (going()) {
            if (System.nanoTime() > until) throw PlexException("Spotify's sign-in wasn't finished in time. Try again.")
            try {
                server.accept().use { s ->
                    s.soTimeout = 5000
                    val asked = s.getInputStream().bufferedReader().readLine().orEmpty().split(' ').getOrNull(1)
                    val url = asked?.let { "http://127.0.0.1$it".toHttpUrlOrNull() }
                    val ours = url?.encodedPath == "/callback"
                    val text = when {
                        !ours -> ""
                        url?.queryParameter("code") != null -> "Plexora is connected to Spotify. Go back to Plexora."
                        else -> "The Spotify sign-in didn't finish. Go back to Plexora and try again."
                    }
                    val page = """<!doctype html><meta charset=utf-8><meta name=viewport content="width=device-width"><title>Plexora</title>
                        <body style="margin:0;padding:24px;box-sizing:border-box;height:100vh;display:grid;place-items:center;text-align:center;background:#0b0b0c;color:#f5f5f7;font:18px system-ui"><p>$text</p>""".toByteArray()
                    s.getOutputStream().apply {
                        write("HTTP/1.1 ${if (ours) "200 OK" else "404 Not Found"}\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${page.size}\r\nConnection: close\r\n\r\n".toByteArray())
                        write(page)
                        flush()
                    }
                    if (ours) return url
                }
            } catch (e: SocketTimeoutException) {
                // (still waiting)
            } catch (e: IOException) {
                // (it hung up before it was answered)
            }
        }
        return null
    }

    // ---------- asking Spotify ----------

    private fun token(vararg form: Pair<String, String>): JsonElement {
        val body = FormBody.Builder().apply { form.forEach { (k, v) -> add(k, v) } }.build()
        val (status, v) = send(Request.Builder().url(hosts("https://accounts.spotify.com/api/token")).post(body).build())
        if (status !in 200..299) throw SpotifyException(status, "Spotify refused the sign-in ($status). ${v["error_description"].text}".trim())
        return v
    }

    private fun keep(v: JsonElement): String {
        val t = v["access_token"].text.ifEmpty { throw PlexException("Spotify didn't finish the sign-in.") }
        access = t to System.nanoTime() + TimeUnit.SECONDS.toNanos(maxOf(v["expires_in"].long, 120) - 60)
        return t
    }

    private fun accessToken(): String {
        access?.let { (t, until) -> if (System.nanoTime() < until) return t }
        val s = settings.spotify
        if (!s.connected) throw PlexException("Connect Plexora to Spotify first.")
        val v = try {
            token("grant_type" to "refresh_token", "refresh_token" to s.refreshToken, "client_id" to s.clientId)
        } catch (e: SpotifyException) {
            throw if (e.status in 400..401) PlexException("${e.message} Connect to Spotify again in Settings.", e) else e
        }
        // (the old one may stop working when there's a new one)
        v["refresh_token"].text.let { new -> if (new.isNotEmpty() && new != s.refreshToken) settings.updateSpotify { it.copy(refreshToken = new) } }
        return keep(v)
    }

    private var retryAfter = 0L

    private fun send(request: Request): Pair<Int, JsonElement> = try {
        http.newCall(request).execute().use {
            retryAfter = it.header("Retry-After")?.trim()?.toLongOrNull() ?: 0
            it.code to try {
                json.parseToJsonElement(it.body?.string().orEmpty())
            } catch (e: IllegalArgumentException) {
                JsonNull
            }
        }
    } catch (e: IOException) {
        throw PlexException("Couldn't reach Spotify", e)
    }

    /** One question at a time, not too fast, and again when Spotify says to wait. */
    @Synchronized
    private fun call(method: String, path: String, vararg query: Pair<String, String>, body: JsonElement? = null): JsonElement {
        var renewed = false
        repeat(5) { go ->
            TimeUnit.NANOSECONDS.sleep(turn - System.nanoTime())
            turn = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(110)
            val url = hosts("https://api.spotify.com/v1$path").toHttpUrl().with(query.toList())
            val request = Request.Builder().url(url).header("Authorization", "Bearer ${accessToken()}")
                .method(method, body?.toString()?.toRequestBody("application/json".toMediaType())).build()
            val (status, v) = send(request)
            val said = v["error"]["message"].text
            when {
                status in 200..299 -> return v
                status == 401 && !renewed -> {
                    renewed = true
                    access = null
                }
                status == 429 && retryAfter > 60 -> throw SpotifyException(status, "Spotify's limit for your developer app has been reached. Try again later.")
                status == 429 && go < 4 -> TimeUnit.SECONDS.sleep(retryAfter.coerceAtLeast(1))
                status >= 500 && go < 4 -> TimeUnit.SECONDS.sleep(1)
                status == 403 -> throw SpotifyException(
                    status,
                    "Spotify refused access.${if (said.isEmpty()) "" else " It said: \"$said\""}\n\nIt lets a developer app of your own in only for:\n" +
                        "• the account that owns the app, which needs Spotify Premium\n• up to five others, added under the app's User Management\n\n" +
                        "Check at developer.spotify.com/dashboard that you signed in with one of those and that Web API is on for the app. Then connect again.",
                )
                else -> throw SpotifyException(status, "Spotify answered $status. $said".trim())
            }
        }
        throw PlexException("Spotify is busy. Try again in a minute.")
    }

    // ---------- finding and copying ----------

    /** Its page on Spotify, or null when it surely isn't there. */
    fun find(m: Music): String? {
        // (a live or remixed song's notes are part of what to look for)
        val title = clean(if (m.isAlbum || version(m.title).isEmpty()) baseTitle(m.title) else m.title)
        val artist = clean(firstArtist(m.artist))
        if (title.isEmpty()) return null
        val kind = if (m.isAlbum) "album" else "track"
        for (q in listOf("$kind:$title artist:$artist", "$title $artist")) {
            val found = try {
                call("GET", "/search", "q" to q, "type" to kind, "limit" to "10")["${kind}s"]["items"].items
            } catch (e: SpotifyException) {
                if (e.status == 400) emptyList() else throw e // (it couldn't make sense of the words)
            }
            pick(m, found.map { hit(m.isAlbum, it) })?.let { return it }
        }
        return null
    }

    private fun clean(s: String) = s.replace(Regex("[:\"\\s]+"), " ").trim()

    private fun hit(album: Boolean, r: JsonElement) = Hit(
        Music(
            album, r["name"].text, r["artists"].items.joinToString(", ") { it["name"].text }, r["album"]["name"].text, r["duration_ms"].long / 1000.0,
            r["total_tracks"].long.toInt(), url = r["external_urls"]["spotify"].text,
        ),
    )

    /**
     * Copies songs to a new private playlist. They're all looked up first: null when that was
     * stopped ([progress] gives false), with nothing made at Spotify.
     */
    fun copy(name: String, songs: List<Track>, progress: (Int) -> Boolean): Copied? {
        accessToken()
        val found = ArrayList<String>()
        val missing = ArrayList<Track>()
        songs.forEachIndexed { i, t ->
            if (!progress(i)) return null
            val page = find(t.music())
            if (page == null) missing += t else found += "spotify:track:${page.substringAfterLast('/').substringBefore('?')}"
        }
        if (!progress(songs.size)) return null
        if (found.isEmpty()) throw PlexException("None of the songs in $name were found on Spotify, so no playlist was made.")
        val made = call("POST", "/me/playlists", body = buildJsonObject { put("name", name); put("description", "Copied from Plex with Plexora"); put("public", false) })
        val id = made["id"].text.ifEmpty { throw PlexException("Spotify didn't make the playlist.") }
        for (part in found.chunked(100)) {
            call("POST", "/playlists/$id/items", body = JsonObject(mapOf("uris" to JsonArray(part.map(::JsonPrimitive)))))
        }
        return Copied(name, made["external_urls"]["spotify"].text, found.size, missing)
    }

    internal companion object {
        const val PORT = 43827
        private const val SCOPES = "playlist-modify-private playlist-modify-public"
        private val CHARS = ('A'..'Z') + ('a'..'z') + ('0'..'9') + listOf('-', '.', '_', '~')

        private fun random(length: Int) = SecureRandom().let { r -> String(CharArray(length) { CHARS[r.nextInt(CHARS.size)] }) }

        fun challenge(verifier: String): String =
            Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()))
    }
}
