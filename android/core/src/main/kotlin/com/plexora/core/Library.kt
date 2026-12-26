package com.plexora.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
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

/** The Plex music library. The album list is kept on disk, so the app opens with it at once. */
class Library(private val plex: PlexClient, private val cache: File) {
    @Serializable
    private data class Saved(val owner: String, val albums: List<Album>)

    private var saved: Saved? = null
    private var songs: Pair<String, List<Track>>? = null

    /** The server and library the lists were read from. */
    private val owner: String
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
        synchronized(this) { songs = from to list }
        return list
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

    private fun tags(m: JsonElement, name: String) = m[name].items.map { it["tag"].text }.filter { it.isNotEmpty() }
}
