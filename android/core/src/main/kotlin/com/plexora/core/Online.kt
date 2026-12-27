package com.plexora.core

import kotlinx.serialization.json.JsonElement
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Asks sites other than Plex: the music services, for covers and links, and GitHub, for new
 * versions. They get what's looked for and the app's name, nothing about the user.
 */
class Online(plex: PlexClient, private val version: String, private val hosts: (String) -> String = { it }) {
    private val web = plex.http.newBuilder().callTimeout(60, TimeUnit.SECONDS).build()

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

    private fun <T> get(url: HttpUrl, who: String, read: (Response) -> T): T {
        val request = Request.Builder().url(url).header("User-Agent", "$PRODUCT/$version").build()
        try {
            web.newCall(request).execute().use {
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
