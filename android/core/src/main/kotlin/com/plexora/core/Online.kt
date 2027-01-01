package com.plexora.core

import kotlinx.serialization.json.JsonElement
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * Asks sites other than Plex: the music services, for covers and links, and GitHub, for new
 * versions. They get what's looked for and the app's name, nothing about the user.
 */
class Online(plex: PlexClient, private val version: String, private val hosts: (String) -> String = { it }) {
    private val web = plex.http.newBuilder().callTimeout(60, TimeUnit.SECONDS).build()

    /** For files: a slow connection takes a while. */
    private val slow = web.newBuilder().callTimeout(1, TimeUnit.HOURS).build()

    /** When each site may be asked again (System.nanoTime), so that they aren't asked too often. */
    private val turns = HashMap<String, Long>()

    private fun waitTurn(who: String) {
        val gap = GAPS[who] ?: return
        val now = System.nanoTime()
        val at = synchronized(turns) {
            val at = maxOf(turns[who] ?: now, now)
            if (at - now > LONGEST_WAIT) throw slowDown(who)
            turns[who] = at + gap
            at
        }
        TimeUnit.NANOSECONDS.sleep(at - now)
    }

    private fun slowDown(who: String) = PlexException("$who asked to slow down. Try again in a minute.")

    internal fun json(who: String, address: String, vararg query: Pair<String, String>): JsonElement {
        waitTurn(who)
        val text = get(hosts(address).toHttpUrl().with(query.toList()), who) { whole(it, who).decodeToString() }
        return try {
            json.parseToJsonElement(text)
        } catch (e: IllegalArgumentException) {
            throw PlexException("$who sent something that couldn't be read.")
        }
    }

    /** A page, and where it was found in the end: short links lead to others. */
    internal fun page(who: String, address: String): Pair<HttpUrl, String> =
        get(hosts(address).toHttpUrlOrNull() ?: throw PlexException("That isn't a link."), who) { it.request.url to whole(it, who).decodeToString() }

    /** A picture, whole. */
    internal fun picture(address: String, who: String): ByteArray =
        get(address.toHttpUrlOrNull() ?: throw PlexException("That isn't a picture's web address."), who) { whole(it, who) }

    /** A picture or video at a link of the user's, and what kind it says it is ("image/gif"). */
    fun media(link: String): Pair<ByteArray, String> {
        val url = hosts(link.trim()).toHttpUrlOrNull() ?: throw PlexException("That isn't a link. One starts with https://")
        return get(url, url.host) { r ->
            val type = r.body?.contentType()?.let { "${it.type}/${it.subtype}" }.orEmpty()
            if (!type.startsWith("image/") && !type.startsWith("video/")) throw PlexException("That link isn't to a picture or a video.")
            whole(r, url.host) to type
        }
    }

    /** Fetches a file to [to], telling [at] how many bytes are here. It's only kept when it has this size and SHA-256. */
    internal fun download(who: String, address: String, size: Long, sha256: String, to: File, at: (Long) -> Unit) {
        var whole = false
        try {
            get(hosts(address).toHttpUrl(), who, slow) { r ->
                val body = r.body?.source() ?: throw PlexException("$who sent nothing")
                val hash = MessageDigest.getInstance("SHA-256")
                val some = ByteArray(64 * 1024)
                var have = 0L
                saving { to.outputStream() }.use { out ->
                    while (have <= size) {
                        val n = body.read(some)
                        if (n < 0) break
                        have += n
                        hash.update(some, 0, n)
                        saving { out.write(some, 0, n) }
                        at(have)
                    }
                }
                whole = have == size && hash.digest().joinToString("") { "%02x".format(it) } == sha256
            }
        } finally {
            if (!whole) to.delete()
        }
        if (!whole) throw PlexException("The download didn't arrive whole. Try again.")
    }

    private fun <T> saving(work: () -> T): T = try {
        work()
    } catch (e: IOException) {
        throw PlexException("It couldn't be saved. Is there room on the phone?", e)
    }

    private fun <T> get(url: HttpUrl, who: String, client: OkHttpClient = web, read: (Response) -> T): T {
        val request = Request.Builder().url(url).header("User-Agent", "$PRODUCT/$version").build()
        try {
            client.newCall(request).execute().use {
                if (it.code == 403 || it.code == 429) {
                    if (who in GAPS) synchronized(turns) { turns[who] = System.nanoTime() + TimeUnit.MINUTES.toNanos(1) }
                    throw slowDown(who)
                }
                if (it.code == 404) throw NotThereException("$who doesn't have that any more.")
                if (!it.isSuccessful) throw PlexException("$who answered ${it.code}")
                return read(it)
            }
        } catch (e: PlexException) {
            throw e
        } catch (e: IOException) {
            throw PlexException("Couldn't reach $who", e)
        }
    }

    private fun whole(r: Response, who: String): ByteArray {
        val body = r.body ?: throw PlexException("$who sent nothing")
        if (body.contentLength() > MOST || body.source().request(MOST + 1)) throw PlexException("$who sent too much.")
        return body.source().readByteArray()
    }

    private companion object {
        const val MOST = 40L * 1024 * 1024
        val LONGEST_WAIT = TimeUnit.SECONDS.toNanos(15)

        /** The least time between two questions. */
        val GAPS = mapOf("Apple Music" to TimeUnit.MILLISECONDS.toNanos(3100), "Deezer" to TimeUnit.MILLISECONDS.toNanos(150))
    }
}

/** The site doesn't have it. */
internal class NotThereException(message: String) : PlexException(message)
