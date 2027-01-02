package com.plexora.core

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.encodeToStream
import java.io.File
import java.io.IOException

internal fun track(t: JsonElement): Track {
    val media = t["Media"].at(0)
    val part = media["Part"].at(0)
    val stream = part["Stream"].items.find { it["streamType"].long == 2L }
    return Track(
        key = t["ratingKey"].text,
        title = t["title"].text,
        artist = t["originalTitle"].text.ifEmpty { t["grandparentTitle"].text },
        album = t["parentTitle"].text,
        albumKey = t["parentRatingKey"].text,
        artistKey = t["grandparentRatingKey"].text,
        track = t["index"].long.toInt(),
        disc = t["parentIndex"].long.toInt(),
        year = t["parentYear"].long.toInt(),
        durationMs = t["duration"].long,
        part = part["key"].text,
        codec = media["audioCodec"].text.lowercase(),
        container = media["container"].text.lowercase(),
        bitrate = media["bitrate"].long.toInt(),
        sampleRate = stream["samplingRate"].long.toInt(),
        bitDepth = stream["bitDepth"].long.toInt(),
        channels = (media["audioChannels"].number ?: stream["channels"].number ?: 0.0).toInt(),
        thumb = t["thumb"].text.ifEmpty { t["parentThumb"].text },
        rating = Math.round(t["userRating"].number ?: 0.0).toInt().coerceIn(0, 10),
        plays = t["viewCount"].long.toInt(),
        added = t["addedAt"].long,
        playlistItemId = t["playlistItemID"].text,
    )
}

/**
 * The [n] top songs of an artist: the ones listened to most everywhere (Plex has that from
 * Last.fm), else the ones you play and rate most, else the newest album's first. A song on both a
 * single and an album counts once.
 */
internal fun topSongs(songs: List<JsonElement>, n: Int): Pair<TopBy, List<Track>> {
    fun num(t: JsonElement, k: String) = t[k].number ?: 0.0
    val (by, order) = when {
        songs.any { num(it, "ratingCount") > 0 } ->
            TopBy.POPULAR to compareByDescending<JsonElement> { num(it, "ratingCount") }.thenByDescending { num(it, "viewCount") }
        songs.any { num(it, "viewCount") > 0 || num(it, "userRating") > 0 } ->
            TopBy.PLAYED to compareByDescending<JsonElement> { num(it, "viewCount") }.thenByDescending { num(it, "userRating") }
        else ->
            TopBy.NEWEST to compareByDescending<JsonElement> { num(it, "parentYear") }.thenBy { num(it, "parentIndex") }.thenBy { num(it, "index") }
    }
    return by to songs.sortedWith(order).distinctBy { it["title"].text.trim().lowercase() }.take(n).map(::track)
}

/**
 * The Plex music library. The album list is kept on disk, so the app opens with it at once. So are
 * the songs, in [songCache]: they're found by name before Plex has sent them again, and while it's away.
 */
class Library(private val plex: PlexClient, private val cache: File, private val songCache: File? = null) {
    @Serializable
    private data class Saved(val owner: String, val albums: List<Album>)

    @Serializable
    private data class SavedSongs(val owner: String, val songs: List<Track>)

    /** (tens of thousands of songs: what's empty is left out) */
    private val small = Json(json) { encodeDefaults = false }

    private var saved: Saved? = null
    private var songs: Pair<String, List<Track>>? = null

    /** The server and library the lists were read from. */
    internal val owner: String
        get() = plex.settings.plex.let { "${it.serverId.ifEmpty { it.base }}|${it.sectionKey}" }

    /** The albums as last read, or null when this library hasn't been read yet. */
    @Synchronized
    fun savedAlbums(): List<Album>? {
        if (saved?.owner != owner) {
            saved = try {
                json.decodeFromString<Saved>(cache.readText()).takeIf { it.owner == owner }
            } catch (e: IOException) {
                null
            } catch (e: IllegalArgumentException) {
                null
            }
        }
        return saved?.albums
    }

    /** Reads the albums from Plex, by artist, then year. */
    fun refreshAlbums(): List<Album> {
        val from = owner
        val section = plex.section
        // /albums gives each one's song count, which newer servers leave out of /all.
        val items = try {
            plex.paged("/library/sections/$section/albums")
        } catch (e: PlexException) {
            emptyList()
        }.ifEmpty { plex.paged("/library/sections/$section/all", "type" to "9") }
        val albums = items.filter { it["ratingKey"].text.isNotEmpty() }.map(::album)
            .sortedWith(compareBy({ it.artist.lowercase() }, { it.year }, { it.title.lowercase() }))
        synchronized(this) {
            // (not when another library was picked meanwhile)
            if (from == owner) {
                val s = Saved(from, albums)
                saved = s
                writeAtomic(cache, json.encodeToString(Saved.serializer(), s))
            }
        }
        return albums
    }

    private fun album(a: JsonElement) = Album(
        key = a["ratingKey"].text,
        title = a["title"].text,
        artist = a["parentTitle"].text.ifEmpty { "Unknown artist" },
        artistKey = a["parentRatingKey"].text,
        year = a["year"].long.toInt(),
        genre = a["Genre"].at(0)["tag"].text,
        songs = a["leafCount"].long.toInt(),
        added = a["addedAt"].long,
        thumb = a["thumb"].text,
    )

    /** Every song. Read once, then kept in memory until [refresh]. */
    fun songs(refresh: Boolean = false): List<Track> {
        val from = owner
        if (!refresh) synchronized(this) { songs?.takeIf { it.first == from }?.let { return it.second } }
        val list = plex.paged("/library/sections/${plex.section}/all", "type" to "10").map(::track)
        // (not when another library was picked meanwhile)
        if (from == owner) {
            synchronized(this) { songs = from to list }
            keep(SavedSongs(from, list))
        }
        return list
    }

    private val keeping = Any()

    /** (an answer without any songs doesn't take the place of the list from last time) */
    @OptIn(ExperimentalSerializationApi::class)
    private fun keep(s: SavedSongs) {
        if (songCache == null || s.songs.isEmpty()) return
        try {
            synchronized(keeping) { writeAtomic(songCache) { small.encodeToStream(SavedSongs.serializer(), s, it) } }
        } catch (e: IOException) {
            // (no room, say: they're read from Plex next time)
        }
    }

    /** Every song as last read, without asking Plex, or null when this library's haven't been read yet. */
    @OptIn(ExperimentalSerializationApi::class)
    fun savedSongs(): List<Track>? {
        val from = owner
        synchronized(this) { songs?.takeIf { it.first == from }?.let { return it.second } }
        return try {
            synchronized(keeping) { songCache?.takeIf { it.exists() }?.inputStream()?.buffered()?.use { small.decodeFromStream(SavedSongs.serializer(), it) } }
                ?.takeIf { it.owner == from }?.songs
        } catch (e: IOException) {
            null
        } catch (e: IllegalArgumentException) {
            null
        }
    }

    /** The songs are read again next time: some were deleted, or you signed out. */
    fun forgetSongs() {
        synchronized(this) { songs = null }
        synchronized(keeping) { songCache?.delete() }
    }

    /** Changes when songs are added: how many there are, and the newest one. */
    fun mark(): String {
        val v = plex.get("/library/sections/${plex.section}/all", "type" to "10", "sort" to "addedAt:desc", "X-Plex-Container-Start" to "0", "X-Plex-Container-Size" to "1")
        val t = v.metadata.firstOrNull()
        return "${plex.section}/${v["MediaContainer"]["totalSize"].long}/${t["ratingKey"].text}/${t["addedAt"].long}"
    }

    fun albumTracks(key: String): List<Track> =
        plex.paged("/library/metadata/$key/children").map(::track)
            .ifEmpty { throw PlexException("Plex doesn't have that album any more. Refresh the library.") }

    fun albumInfo(key: String): AlbumInfo {
        val m = plex.get("/library/metadata/$key").metadata.firstOrNull()
            ?: throw PlexException("Plex doesn't have that album any more. Refresh the library.")
        return AlbumInfo(m["summary"].text.trim(), tags(m, "Genre"), tags(m, "Style"), m["studio"].text.trim(), m["originallyAvailableAt"].text)
    }

    fun artist(key: String): Artist {
        val m = plex.get("/library/metadata/$key").metadata.firstOrNull() ?: throw PlexException("Plex doesn't have that artist any more.")
        val all = plex.paged("/library/metadata/$key/allLeaves")
        val (by, top) = topSongs(all, 5)
        return Artist(
            key, m["title"].text, m["summary"].text.trim(), tags(m, "Genre"), tags(m, "Country").firstOrNull().orEmpty(),
            m["thumb"].text, all.size, by, top,
        )
    }

    /** All an artist's songs, oldest album first. */
    fun artistTracks(key: String): List<Track> =
        plex.paged("/library/metadata/$key/allLeaves").map(::track)
            .sortedWith(compareBy({ it.year }, { it.album.lowercase() }, { it.disc }, { it.track }))

    /** Songs that sound like this one (from other albums), when the server has analysed it. */
    fun related(t: Track): List<Track> {
        val not = if (t.albumKey.isEmpty()) emptyArray() else arrayOf("excludeParentID" to t.albumKey)
        return plex.get("/library/metadata/${t.key}/nearest", "limit" to "30", "maxDistance" to "0.35", *not).metadata.map(::track)
    }

    /** Songs that sound like any of these, up to [per] for each. None when the server hasn't analysed them. */
    fun similar(keys: List<String>, per: Int): List<Track> = keys.flatMap { k ->
        try {
            plex.get("/library/metadata/$k/nearest", "limit" to "$per", "maxDistance" to "0.4").metadata.map(::track)
        } catch (e: NoServerException) {
            throw e
        } catch (e: PlexException) {
            emptyList()
        }
    }.distinctBy { it.key }.filter { it.key.isNotEmpty() && it.key !in keys }

    /** These songs, in this order, leaving out any that are gone. */
    fun songs(keys: List<String>): List<Track> {
        val found = keys.distinct().chunked(100).flatMap { part ->
            try {
                plex.itemsOf(plex.get("/library/metadata/${part.joinToString(",")}")).map(::track)
            } catch (e: NoServerException) {
                throw e
            } catch (e: PlexException) {
                emptyList() // (Plex answers 404 when none of them are there)
            }
        }.associateBy { it.key }
        return keys.mapNotNull { found[it] }
    }

    fun genres(): List<Genre> = plex.genres()

    /** What the library's albums can be browsed by: every [field] ("genre", "mood" or "style") there is among them. */
    fun browse(field: String): List<Genre> = plex.get("/library/sections/${plex.section}/$field", "type" to "9")["MediaContainer"]["Directory"].items
        .map { Genre(it["key"].text.substringAfterLast('='), it["title"].text.trim()) }
        .filter { it.title.isNotEmpty() && it.key.isNotEmpty() }
        .sortedBy { it.title.lowercase() }

    /** The albums with that genre, mood or style: every one an album has counts, not only its first. */
    fun browseAlbums(field: String, key: String): Set<String> =
        plex.paged("/library/sections/${plex.section}/all", "type" to "9", field to key).mapTo(HashSet()) { it["ratingKey"].text }

    /** The albums Plex calls compilations. */
    fun compilations(): Set<String> =
        browse("subformat").find { it.title.contains("compilation", true) }?.let { browseAlbums("subformat", it.key) }.orEmpty()

    /** Shows an album's new cover without reading the whole library again. */
    fun coverChanged(album: String, thumb: String): List<Album>? = synchronized(this) {
        val was = saved?.takeIf { it.owner == owner } ?: return null
        val now = was.copy(albums = was.albums.map { if (it.key == album) it.copy(thumb = thumb) else it })
        saved = now
        songs = songs?.let { (o, l) -> o to l.map { if (it.albumKey == album) it.copy(thumb = thumb) else it } }
        writeAtomic(cache, json.encodeToString(Saved.serializer(), now))
        now.albums
    }

    private fun tags(m: JsonElement, name: String) = m[name].items.map { it["tag"].text }.filter { it.isNotEmpty() }
}

/** The genres of the library's albums. */
internal fun PlexClient.genres(): List<Genre> = get("/library/sections/$section/genre", "type" to "9")["MediaContainer"]["Directory"].items
    .map { Genre(it["key"].text.substringAfterLast('='), it["title"].text.trim()) }
    .filter { g -> g.title.isNotEmpty() && g.key.isNotEmpty() && g.key.all { it in '0'..'9' } }
    .sortedBy { it.title.lowercase() }
