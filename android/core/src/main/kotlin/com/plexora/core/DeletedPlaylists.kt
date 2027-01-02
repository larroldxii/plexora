package com.plexora.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import java.io.File
import java.io.IOException
import java.net.URLDecoder
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** A playlist that was deleted, and what it takes to make it again. */
@Serializable
data class DeletedPlaylist(
    val id: String,
    /** Its key before. */
    val key: String,
    /** The server it was on. */
    val server: String,
    val title: String,
    val summary: String = "",
    val count: Int = 0,
    /** When it was deleted (s). */
    val at: Long = 0,
    /** A smart one's rules: the address of its songs, as Plex keeps it. */
    val rules: String = "",
    val songs: List<String> = emptyList(),
    /** Whether it had a cover of its own. */
    val cover: Boolean = false,
) {
    val smart: Boolean get() = rules.isNotEmpty()

    fun daysLeft(now: Long): Int = ((at + DAYS * DAY - now + DAY - 1) / DAY).toInt().coerceAtLeast(0)

    companion object {
        /** How long they're kept. */
        const val DAYS = 30
        internal const val DAY = 86_400L
    }
}

/** One that's back: its [key] now, how many of its songs aren't in the library any more, and whether Plex took its cover. */
class Restored(val key: String, val missing: Int, val cover: Boolean)

/**
 * Playlists deleted in Plexora, which can be brought back for a while. Plex forgets a playlist at once,
 * so what it takes to make it again is read first and kept in [dir]: its name, description and cover, and
 * its songs in order, or a smart one's rules exactly as Plex has them (also those Plexora has no words
 * for). Brought back, it's a new playlist to Plex. (core/src/deleted.rs does the same.)
 */
class DeletedPlaylists(private val plex: PlexClient, private val playlists: Playlists, private val dir: File, private val now: () -> Long = { System.currentTimeMillis() / 1000 }) {
    private val file = File(dir, "list.json")
    private val restoring = Any()

    private fun cover(id: String) = File(dir, "$id.img")

    /** The ones kept, the last deleted first, after [change]. Those that are too old go, with their covers. */
    @Synchronized
    private fun changed(change: (List<DeletedPlaylist>) -> List<DeletedPlaylist>): List<DeletedPlaylist> {
        val was = if (!file.exists()) emptyList() else try {
            json.decodeFromString(ListSerializer(DeletedPlaylist.serializer()), file.readText())
        } catch (e: IllegalArgumentException) {
            emptyList()
        }
        val all = change(was).filter { it.at + DeletedPlaylist.DAYS * DeletedPlaylist.DAY > now() }
        if (all != was) {
            writeAtomic(file, json.encodeToString(ListSerializer(DeletedPlaylist.serializer()), all))
            for (e in was) if (all.none { it.id == e.id }) cover(e.id).delete()
        }
        return all
    }

    /** The ones that can be brought back to this server. */
    fun all(): List<DeletedPlaylist> {
        val server = plex.settings.plex.serverId
        return changed { it }.filter { server.isEmpty() || it.server == server }
    }

    /** Deletes a playlist from Plex, once what brings it back is kept here. */
    fun delete(key: String): DeletedPlaylist {
        val p = playlists.details(key)
        if (p["title"].text.isEmpty()) throw PlexException("Plex didn't send the playlist, so it wasn't deleted. Try again.")
        val rules = if (p["smart"].flag) rulesOf(p["content"].text) else ""
        // (a smart one whose rules Plex doesn't tell comes back with the songs it has now)
        val songs = if (rules.isEmpty()) playlists.tracks(key).map { it.key }.filter { it.isNotEmpty() } else emptyList()
        var e = DeletedPlaylist("${now()}-$key", key, playlists.machineId(), p["title"].text, p["summary"].text, p["leafCount"].number?.toInt() ?: songs.size, now(), rules, songs)
        // Only one it was given: Plex makes the other kind itself.
        val thumb = p["thumb"].text
        val picture = if (thumb.isEmpty()) null else try {
            plex.bytes(thumb)
        } catch (x: IOException) {
            null // (one that Plex can't show any more doesn't keep the playlist from being deleted)
        }
        try {
            if (picture != null) {
                dir.mkdirs()
                val tmp = File(dir, "cover.tmp")
                tmp.writeBytes(picture)
                Files.move(tmp.toPath(), cover(e.id).toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
                e = e.copy(cover = true)
            }
            changed { listOf(e) + it }
        } catch (x: IOException) {
            throw PlexException("The playlist couldn't be kept to bring back, so it wasn't deleted.", x)
        }
        try {
            playlists.delete(key)
        } catch (x: IOException) {
            // Still there: nothing to bring back. (When Plex doesn't say, it's better kept.)
            if (stillThere(key)) changed { l -> l.filterNot { it.id == e.id } }
            throw x
        }
        return e
    }

    private fun stillThere(key: String) = try {
        playlists.details(key)["title"].text.isNotEmpty()
    } catch (e: IOException) {
        false
    }

    /** Makes a deleted playlist again. It stays in the list when that fails. */
    fun bringBack(id: String): Restored = synchronized(restoring) {
        val e = changed { it }.find { it.id == id } ?: throw PlexException("That playlist is back already, or was deleted too long ago.")
        if (playlists.machineId() != e.server) throw PlexException("That playlist was on another Plex server. Switch to that one to bring it back.")
        var missing = 0
        val key = if (e.smart) playlists.remake(e.title, e.summary, e.rules, emptyList()) else {
            val there = there(e.songs)
            val songs = e.songs.filter { it in there }
            missing = e.songs.size - songs.size
            if (songs.isEmpty()) throw PlexException(if (missing > 0) "None of its songs are in your library any more." else "It had no songs, and Plex can't make an empty playlist.")
            playlists.remake(e.title, e.summary, null, songs)
        }
        val cover = !e.cover || try {
            plex.upload("/library/metadata/$key/posters", cover(e.id).readBytes())
            true
        } catch (x: IOException) {
            false
        }
        try {
            changed { l -> l.filterNot { it.id == e.id } }
        } catch (x: IOException) {
            // (it's back, whether or not that can be written down)
        }
        Restored(key, missing, cover)
    }

    /** Which of these songs the library still has. */
    private fun there(songs: List<String>): Set<String> = songs.chunked(150).flatMapTo(HashSet()) { part ->
        try {
            plex.itemsOf(plex.get("/library/metadata/${part.joinToString(",")}")).map { it["ratingKey"].text }
        } catch (e: NotThereException) {
            emptyList() // (none of them)
        }
    }

    /** The address of a smart playlist's songs, from what Plex gives ("content"). */
    private fun rulesOf(content: String): String {
        val at = "/library/"
        val whole = if (at in content) content else try {
            URLDecoder.decode(content.replace("+", "%2B"), "UTF-8")
        } catch (e: IllegalArgumentException) {
            return ""
        }
        return if (at in whole) at + whole.substringAfter(at) else ""
    }
}
