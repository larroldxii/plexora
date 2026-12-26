package com.plexora.core

import kotlinx.serialization.json.JsonElement

/** The music playlists on the server. Smart ones are filled by Plex, so their songs can't be edited. */
class Playlists(private val plex: PlexClient) {
    fun all(): List<Playlist> = plex.itemsOf(plex.get("/playlists", "playlistType" to "audio"))
        .filterNot { isWishBox(it) }
        .map {
            Playlist(
                key = it["ratingKey"].text,
                title = it["title"].text,
                songs = it["leafCount"].long.toInt(),
                seconds = it["duration"].long / 1000,
                smart = it["smart"].flag,
                thumb = it["thumb"].text.ifEmpty { it["composite"].text },
                summary = it["summary"].text.trim(),
                updated = it["updatedAt"].long,
            )
        }

    fun tracks(key: String): List<Track> = items(key).map(::track)

    private fun items(key: String): List<JsonElement> = plex.paged("/playlists/${id(key)}/items")

    /** Adds songs at the end, in this order, leaving out ones it has already. Returns how many. */
    fun add(key: String, songs: List<String>): Int {
        val has = items(key).mapTo(HashSet()) { it["ratingKey"].text }
        val new = songs.filter { has.add(it) }
        append(key, new)
        return new.size
    }

    /** A part at a time: a long list doesn't fit in one address. */
    private fun append(key: String, songs: List<String>) {
        if (songs.isEmpty()) return
        val server = machineId()
        songs.chunked(PART).forEach { plex.call("PUT", "/playlists/${id(key)}/items", "uri" to songsUri(server, it)) }
    }

    /** Makes a playlist of these songs (Plex needs at least one) and returns its key. */
    fun create(title: String, songs: List<String>): String {
        val name = named(title)
        val list = songs.distinct()
        if (list.isEmpty()) throw PlexException("Pick a song to start the playlist with.")
        val made = plex.call(
            "POST", "/playlists",
            "type" to "audio", "title" to name, "smart" to "0", "uri" to songsUri(machineId(), list.take(PART)),
        ).metadata.firstOrNull()["ratingKey"].text
        if (made.isEmpty()) throw PlexException("Plex didn't make the playlist.")
        append(made, list.drop(PART))
        return made
    }

    fun remove(key: String, itemId: String) {
        plex.call("DELETE", "/playlists/${id(key)}/items/${id(itemId)}")
    }

    /** Moves an entry to just after another one, or to the top. */
    fun move(key: String, itemId: String, after: String?) {
        val q = if (after.isNullOrEmpty()) emptyArray() else arrayOf("after" to after)
        plex.call("PUT", "/playlists/${id(key)}/items/${id(itemId)}/move", *q)
    }

    /** Puts a removed song back after the entry it followed (undo). */
    fun putBack(key: String, song: String, after: String?) {
        val before = items(key).mapTo(HashSet()) { it["playlistItemID"].text }
        append(key, listOf(song))
        val new = items(key).lastOrNull { it["ratingKey"].text == song && it["playlistItemID"].text !in before }
            ?: throw PlexException("Plex didn't add the song back")
        move(key, new["playlistItemID"].text, after)
    }

    fun rename(key: String, title: String) {
        plex.call("PUT", "/playlists/${id(key)}", "title" to named(title))
    }

    /** Deletes the playlist for good (its songs stay in the library). */
    fun delete(key: String) {
        plex.call("DELETE", "/playlists/${id(key)}")
    }

    private fun named(title: String) = title.trim().ifEmpty { throw PlexException("Give the playlist a name.") }

    private fun machineId(): String =
        plex.get("/identity")["MediaContainer"]["machineIdentifier"].text.ifEmpty { throw PlexException("Plex didn't say which server it is.") }

    private fun songsUri(server: String, songs: List<String>) =
        "server://$server/com.plexapp.plugins.library/library/metadata/${songs.joinToString(",") { id(it) }}"

    /** Only a number: an empty or odd one would make this the address of something else, such as every song in the list. */
    private fun id(s: String): String {
        if (s.isEmpty() || !s.all { it in '0'..'9' }) throw PlexException("Plex doesn't know that item. Open the playlist again.")
        return s
    }

    /** The hidden playlist the Tauri app keeps the Wishlist in (core/src/wishbox.rs). */
    private fun isWishBox(p: JsonElement) = p["title"].text == "Plexora Wishlist" && "plexora-wish:1:" in p["summary"].text

    private companion object {
        const val PART = 150
    }
}
