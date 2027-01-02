package com.plexora.core

import kotlinx.serialization.json.JsonObject
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.zip.DataFormatException
import java.util.zip.Deflater
import java.util.zip.Inflater

/**
 * Something kept in the user's Plex account for all their devices, as text in the description of a
 * playlist (which needs a song, so it holds one). Plexora leaves it out of its own lists; other Plex
 * apps show it. As core/src/wishbox.rs has it for Windows.
 */
class PlexBox(private val plex: PlexClient, private val what: What) {
    /** [name] is what it's called when something goes wrong. */
    class What(val title: String, private val mark: String, private val intro: String, val name: String) {
        fun holds(title: String, summary: String) = title == this.title && mark in summary

        internal fun pack(text: String): String {
            val d = Deflater(Deflater.BEST_COMPRESSION)
            d.setInput(text.toByteArray())
            d.finish()
            val out = ByteArrayOutputStream()
            val b = ByteArray(8192)
            while (!d.finished()) out.write(b, 0, d.deflate(b))
            d.end()
            return "$intro $mark${Base64.getUrlEncoder().withoutPadding().encodeToString(out.toByteArray())}"
        }

        internal fun unpack(summary: String): String {
            val i = Inflater()
            try {
                i.setInput(Base64.getUrlDecoder().decode(summary.substringAfter(mark).trim()))
                val out = ByteArrayOutputStream()
                val b = ByteArray(8192)
                while (!i.finished() && out.size() < MOST) {
                    val n = i.inflate(b)
                    if (n == 0 && (i.needsInput() || i.needsDictionary())) break
                    out.write(b, 0, n)
                }
                return out.toByteArray().decodeToString()
            } catch (e: IllegalArgumentException) {
                throw PlexException("The kept $name can't be read.", e)
            } catch (e: DataFormatException) {
                throw PlexException("The kept $name can't be read.", e)
            } finally {
                i.end()
            }
        }
    }

    /** The playlist's key and description; the oldest, should there be two. */
    fun find(): Pair<String, String>? {
        val v = plex.get("/playlists", "playlistType" to "audio")
        // An answer that isn't a list of playlists doesn't mean it's gone.
        if (v["MediaContainer"] !is JsonObject) throw PlexException("Plex didn't send its playlists.")
        return v.metadata.filter { what.holds(it["title"].text, it["summary"].text) && it["ratingKey"].number != null }
            .minByOrNull { it["ratingKey"].long }?.let { it["ratingKey"].text to it["summary"].text }
    }

    /** What's kept, or null when there's none. */
    fun read(): String? = find()?.let { what.unpack(it.second) }

    /** Keeps this in the playlist [key], or in a new one, and checks that Plex kept all of it. */
    fun write(key: String?, text: String) {
        val to = key ?: make()
        try {
            val all = what.pack(text)
            plex.call("PUT", "/playlists/$to", "summary" to all)
            if (plex.get("/playlists/$to").metadata.firstOrNull()["summary"].text.trim() != all) throw PlexException("Plex didn't keep the whole ${what.name}.")
        } catch (e: PlexException) {
            if (key == null) plex.call("DELETE", "/playlists/$to")
            throw e
        }
    }

    /** Ends it for every device. */
    fun end() {
        find()?.let { plex.call("DELETE", "/playlists/${it.first}") }
    }

    private fun make(): String {
        val song = plex.get("/library/sections/${plex.section}/all", "type" to "10", "X-Plex-Container-Start" to "0", "X-Plex-Container-Size" to "1")
            .metadata.firstOrNull()["ratingKey"].text.ifEmpty { throw PlexException("Your Plex library has no songs yet.") }
        return Playlists(plex).create(what.title, listOf(song))
    }

    internal companion object {
        /** The most it may unpack to. */
        private const val MOST = 4 * 1024 * 1024

        /** Whether a playlist is one that Plexora keeps something in. */
        fun isOne(title: String, summary: String) = Wishlist.BOX.holds(title, summary) || SetupSync.BOX.holds(title, summary) || CarryOn.BOX.holds(title, summary)
    }
}
