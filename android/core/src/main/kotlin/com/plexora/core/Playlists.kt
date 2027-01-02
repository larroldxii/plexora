package com.plexora.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import java.io.File
import java.io.IOException

/**
 * The music playlists on the server. Smart ones are filled by Plex, so their songs can't be edited.
 * With a friend's [token], theirs. The list is kept in [cache], for when Plex is slow or away.
 */
class Playlists internal constructor(private val plex: PlexClient, private val token: String?, private val cache: File? = null) {
    constructor(plex: PlexClient, cache: File? = null) : this(plex, null, cache)

    @Serializable
    private data class Saved(val owner: String, val list: List<Playlist>)

    /** The server they're from. */
    private val owner get() = plex.settings.plex.let { it.serverId.ifEmpty { it.base } }

    /** The ones to show: some are only where Plexora keeps things. */
    fun all(): List<Playlist> {
        val from = owner
        val list = raw().filterNot { PlexBox.isOne(it.title, it.summary) || Friends.isSession(it) }
        // (not when another server was picked meanwhile)
        if (from == owner) save(list)
        return list
    }

    @Synchronized
    private fun save(list: List<Playlist>) {
        if (cache != null) writeAtomic(cache, json.encodeToString(Saved.serializer(), Saved(owner, list)))
    }

    /** The ones to show as they were last time, or null when this server's haven't been read yet. */
    @Synchronized
    fun saved(): List<Playlist>? = try {
        cache?.takeIf { it.exists() }?.let { json.decodeFromString<Saved>(it.readText()) }?.takeIf { it.owner.isNotEmpty() && it.owner == owner }?.list
    } catch (e: IOException) {
        null
    } catch (e: IllegalArgumentException) {
        null
    }

    /** Signed out: the list goes too. */
    @Synchronized
    fun forget() {
        cache?.delete()
    }

    internal fun raw(): List<Playlist> = plex.itemsOf(get("/playlists", "playlistType" to "audio"))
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

    private fun items(key: String): List<JsonElement> = plex.paged("/playlists/${id(key)}/items", token = token)

    /** Adds songs at the end, in this order, leaving out ones it has already. Returns how many. */
    fun add(key: String, songs: List<String>): Int {
        val has = items(key).mapTo(HashSet()) { it["ratingKey"].text }
        val new = songs.filter { has.add(it) }
        append(key, new)
        return new.size
    }

    /** A part at a time: a long list doesn't fit in one address. No song is twice in a part, as Plex would take it once. */
    private fun append(key: String, songs: List<String>) {
        if (songs.isEmpty()) return
        val server = machineId()
        parts(songs).forEach { call("PUT", "/playlists/${id(key)}/items", "uri" to songsUri(server, it)) }
    }

    private fun parts(songs: List<String>): List<List<String>> {
        val parts = ArrayList<LinkedHashSet<String>>()
        for (s in songs) if (parts.isEmpty() || parts.last().size == PART || !parts.last().add(s)) parts += linkedSetOf(s)
        return parts.map { it.toList() }
    }

    /** Makes a playlist of these songs (Plex needs at least one) and returns its key. */
    fun create(title: String, songs: List<String>): String {
        val name = named(title)
        val list = songs.distinct()
        if (list.isEmpty()) throw PlexException("Pick a song to start the playlist with.")
        val made = call(
            "POST", "/playlists",
            "type" to "audio", "title" to name, "smart" to "0", "uri" to songsUri(machineId(), list.take(PART)),
        ).metadata.firstOrNull()["ratingKey"].text
        if (made.isEmpty()) throw PlexException("Plex didn't make the playlist.")
        append(made, list.drop(PART))
        return made
    }

    fun remove(key: String, itemId: String) {
        call("DELETE", "/playlists/${id(key)}/items/${id(itemId)}")
    }

    /** Moves an entry to just after another one, or to the top. */
    fun move(key: String, itemId: String, after: String?) {
        val q = if (after.isNullOrEmpty()) emptyArray() else arrayOf("after" to after)
        call("PUT", "/playlists/${id(key)}/items/${id(itemId)}/move", *q)
    }

    /** Adds a song just after another one that's in the playlist, [to] (by their keys), or at the end when that one is gone. */
    fun addAfter(key: String, song: String, to: String) {
        val before = items(key)
        val had = before.mapTo(HashSet()) { it["playlistItemID"].text }
        append(key, listOf(song))
        val after = before.firstOrNull { it["ratingKey"].text == to }["playlistItemID"].text
        val item = items(key).firstOrNull { it["playlistItemID"].text !in had } ?: throw PlexException("Plex didn't add the song.")
        if (after.isNotEmpty()) move(key, item["playlistItemID"].text, after)
    }

    /** The playlists each song is in, by their keys. (Not the smart ones: Plex fills those itself.) */
    internal fun ofSongs(): Map<String, List<String>> {
        val out = HashMap<String, MutableList<String>>()
        for (p in raw()) if (!p.smart) for (t in itemsIfThere(p.key).map { it["ratingKey"].text }.distinct()) out.getOrPut(t) { ArrayList() } += p.key
        return out
    }

    private fun itemsIfThere(key: String) = try {
        items(key)
    } catch (e: NotThereException) {
        emptyList()
    }

    /** An entry of a playlist that was put in for [of], another song. */
    internal class StandIn(val playlist: String, val item: String, val of: String)

    /** Puts [kept] into a playlist right after the first of the songs [going], unless one of [keep] is in it already. */
    internal fun standIn(key: String, going: Set<String>, keep: Set<String>, kept: String): StandIn? {
        val items = itemsIfThere(key)
        val old = items.find { it["ratingKey"].text in going } ?: return null
        if (items.any { it["ratingKey"].text in keep }) return null
        append(key, listOf(kept))
        val new = items(key).find { it["ratingKey"].text == kept }?.get("playlistItemID").text.ifEmpty { throw PlexException("Plex didn't add the song.") }
        val s = StandIn(key, new, old["ratingKey"].text)
        try {
            move(key, new, old["playlistItemID"].text)
        } catch (e: IOException) {
            takeOut(s)
            throw e
        }
        return s
    }

    internal fun takeOut(s: StandIn) = try {
        remove(s.playlist, s.item)
    } catch (e: IOException) {
        // (it stays: the song is in the playlist twice then)
    }

    /** Removes songs one by one, as Plex does. Gives the ones it removed: it may stop part way. */
    fun remove(key: String, songs: List<Track>): List<Track> {
        songs.forEach { id(it.playlistItemId) }
        val gone = ArrayList<Track>()
        for (t in songs) {
            try {
                remove(key, t.playlistItemId)
            } catch (e: PlexException) {
                if (gone.isEmpty()) throw e
                break
            }
            gone += t
        }
        return gone
    }

    /**
     * Puts removed songs back where they were (undo); [was] is the playlist before. Plex adds them at
     * the end, then each is moved to after the entry it followed, which can be another one put back.
     */
    fun putBack(key: String, was: List<Track>, removed: List<Track>) {
        val before = items(key).mapTo(HashSet()) { it["playlistItemID"].text }
        val back = removed.mapTo(HashSet()) { it.playlistItemId }
        val songs = was.withIndex().filter { it.value.playlistItemId in back }
        append(key, songs.map { it.value.key })
        val new = items(key).filter { it["playlistItemID"].text !in before }.toMutableList()
        val now = HashMap<String, String>() // the entry it was, and the one it is now
        for ((i, t) in songs) {
            val at = new.indexOfFirst { it["ratingKey"].text == t.key }
            if (at < 0) throw PlexException("Plex didn't add ${t.title} back")
            val item = new.removeAt(at)["playlistItemID"].text
            val after = was.getOrNull(i - 1)?.playlistItemId
            move(key, item, now[after] ?: after)
            now[t.playlistItemId] = item
        }
    }

    fun rename(key: String, title: String) {
        call("PUT", "/playlists/${id(key)}", "title" to named(title))
    }

    fun describe(key: String, text: String) {
        call("PUT", "/playlists/${id(key)}", "summary" to text.trim())
    }

    /** Its description now, or null when there's no such playlist any more. */
    internal fun description(key: String): String? = try {
        get("/playlists/${id(key)}").metadata.firstOrNull()["summary"].text
    } catch (e: NotThereException) {
        null
    }

    /** How many songs fit the rules now. */
    fun smartCount(r: SmartRules): Int {
        val v = plex.get("/library/sections/${plex.section}/all", "type" to "10", *r.filters().toTypedArray(), "X-Plex-Container-Start" to "0", "X-Plex-Container-Size" to "0")
        return (v["MediaContainer"]["totalSize"].number ?: v["MediaContainer"]["size"].number ?: 0.0).toInt()
    }

    /** Makes a playlist that Plex fills by these rules, and gives its key. */
    fun createSmart(title: String, r: SmartRules): String {
        return call("POST", "/playlists", "type" to "audio", "title" to named(title), "smart" to "1", "uri" to smartUri(r))
            .metadata.firstOrNull()["ratingKey"].text.ifEmpty { throw PlexException("Plex didn't make the playlist.") }
    }

    private fun smartUri(r: SmartRules): String {
        val at = r.address(plex.section)
        return "server://${machineId()}/com.plexapp.plugins.library$at"
    }

    /** The rules a smart playlist has now. */
    fun smartRules(key: String): SmartRules {
        val (section, r) = SmartRules.read(get("/playlists/${id(key)}").metadata.firstOrNull()["content"].text)
            ?: throw PlexException("This playlist has rules that Plexora can't show. Change them in Plex.")
        if (section != plex.section) throw PlexException("This playlist is filled from another library in Plex. Switch to that library to change its rules.")
        val genre = r.genre ?: return r
        return r.copy(genre = plex.genres().find { it.key == genre.key } ?: genre.copy(title = "The one it has now"))
    }

    /** Gives a smart playlist other rules. Its name, cover and description stay. */
    fun changeSmart(key: String, r: SmartRules) {
        call("PUT", "/playlists/${id(key)}/items", "uri" to smartUri(r))
    }

    /** All that Plex says about a playlist. */
    internal fun details(key: String): JsonElement? = get("/playlists/${id(key)}").metadata.firstOrNull()

    /** Makes a deleted playlist again, of [songs] or filled by [rules] (the address of its songs), and gives its key. Nothing is left of it when that fails. */
    internal fun remake(title: String, summary: String, rules: String?, songs: List<String>): String {
        val first = parts(songs).firstOrNull().orEmpty()
        val uri = if (rules != null) "server://${machineId()}/com.plexapp.plugins.library$rules" else songsUri(machineId(), first)
        val key = call("POST", "/playlists", "type" to "audio", "title" to title, "smart" to if (rules != null) "1" else "0", "uri" to uri)
            .metadata.firstOrNull()["ratingKey"].text.ifEmpty { throw PlexException("Plex didn't make the playlist.") }
        try {
            append(key, songs.drop(first.size))
            if (summary.isNotEmpty()) describe(key, summary)
        } catch (e: IOException) {
            try {
                delete(key)
            } catch (x: IOException) {
                // (Plex is gone)
            }
            throw e
        }
        return key
    }

    /** Deletes the playlist for good (its songs stay in the library). One of the user's own goes through [DeletedPlaylists], so that it can come back. */
    fun delete(key: String) {
        call("DELETE", "/playlists/${id(key)}")
        saved()?.let { l -> save(l.filter { it.key != key }) }
    }

    private fun call(method: String, path: String, vararg query: Pair<String, String>) = plex.call(method, path, *query, token = token)
    private fun get(path: String, vararg query: Pair<String, String>) = plex.get(path, *query, token = token)

    private fun named(title: String) = title.trim().ifEmpty { throw PlexException("Give the playlist a name.") }

    internal fun machineId(): String =
        plex.get("/identity")["MediaContainer"]["machineIdentifier"].text.ifEmpty { throw PlexException("Plex didn't say which server it is.") }

    private fun songsUri(server: String, songs: List<String>) =
        "server://$server/com.plexapp.plugins.library/library/metadata/${songs.joinToString(",") { id(it) }}"

    /** Only a number: an empty or odd one would make this the address of something else, such as every song in the list. */
    private fun id(s: String): String {
        if (s.isEmpty() || !s.all { it in '0'..'9' }) throw PlexException("Plex doesn't know that item. Open the playlist again.")
        return s
    }

    private companion object {
        const val PART = 150
    }
}
