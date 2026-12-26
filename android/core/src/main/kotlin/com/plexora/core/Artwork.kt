package com.plexora.core

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/** What a picture is of; [type] is Plex's number for it. */
enum class ArtKind(internal val type: String) { ALBUM("9"), ARTIST("8"), PLAYLIST("") }

/** A place to look for pictures. */
enum class ArtSource(val title: String, val kinds: Set<ArtKind>) {
    DEEZER("Deezer", setOf(ArtKind.ALBUM, ArtKind.ARTIST)),
    APPLE("Apple Music", setOf(ArtKind.ALBUM)),
    MUSICBRAINZ("MusicBrainz", setOf(ArtKind.ALBUM)),
    WIKIMEDIA("Wikimedia", setOf(ArtKind.ARTIST)),
}

/** A picture to pick from. */
data class ArtChoice(
    /** Plex's name for one it has, else its web address. */
    val id: String,
    /** A small copy: a path on the server, or a web address. */
    val thumb: String,
    val from: String,
    val name: String = "",
    val about: String = "",
    /** The one in use. */
    val on: Boolean = false,
    val inPlex: Boolean = false,
)

/** Album covers, artists' photos and playlist covers: the ones Plex has, ones found online, or one of your own. */
class Artwork(private val plex: PlexClient, private val online: Online) {
    fun inPlex(key: String): List<ArtChoice> = plex.itemsOf(plex.get("/library/metadata/$key/posters")).mapNotNull { m ->
        val id = m["ratingKey"].text
        val thumb = m["thumb"].text.ifEmpty { m["key"].text }
        if (id.isEmpty() || thumb.isEmpty()) return@mapNotNull null
        val from = when {
            id.startsWith("upload:") -> "Added by you"
            id.startsWith("media:") || m["provider"].text == "local" -> "From your files"
            else -> "Plex"
        }
        ArtChoice(id, thumb, from, on = m["selected"].flag, inPlex = true)
    }

    /** Looks online for [words]; while they're still the album's own, [artist] and [album] make the search exact. */
    fun search(kind: ArtKind, source: ArtSource, words: String, artist: String = "", album: String = ""): List<ArtChoice> {
        val q = words.trim().ifEmpty { throw PlexException("Type what to look for.") }
        return when (source) {
            ArtSource.DEEZER -> if (kind == ArtKind.ARTIST) deezerArtists(q) else deezerAlbums(q)
            ArtSource.APPLE -> appleAlbums(q)
            ArtSource.MUSICBRAINZ -> musicBrainz(q, artist, album)
            ArtSource.WIKIMEDIA -> wikimedia(q)
        }.distinctBy { it.id }
    }

    private fun deezerArtists(q: String): List<ArtChoice> {
        val all = deezer("search/artist", q).filter { it["picture_xl"].text.let { u -> u.isNotEmpty() && "/artist//" !in u } }
            .map { ArtChoice(it["picture_xl"].text, it["picture_medium"].text, "Deezer", it["name"].text) }
        return all.filter { sameArtist(q, it.name) }.ifEmpty { all }
    }

    private fun deezerAlbums(q: String) = deezer("search/album", q).filter { it["cover_xl"].text.let { u -> u.isNotEmpty() && "/cover//" !in u } }
        .map { ArtChoice(it["cover_xl"].text, it["cover_medium"].text, "Deezer", it["title"].text, it["artist"]["name"].text) }

    private fun deezer(what: String, q: String): List<JsonElement> {
        val v = online.json("Deezer", "https://api.deezer.com/$what", "q" to q, "limit" to "25")
        v["error"]["message"].text.let { if (it.isNotEmpty()) throw PlexException("Deezer: $it") }
        return v["data"].items
    }

    private fun appleAlbums(q: String) = online.json("Apple Music", "https://itunes.apple.com/search", "term" to q, "media" to "music", "entity" to "album", "limit" to "25")["results"].items
        .mapNotNull {
            val small = it["artworkUrl100"].text
            if (!small.endsWith(SMALL)) return@mapNotNull null
            fun at(px: Int) = small.removeSuffix(SMALL) + "${px}x${px}bb.jpg"
            ArtChoice(at(3000), at(300), "Apple Music", it["collectionName"].text, it["artistName"].text)
        }

    /** Every edition can have a cover of its own; one without any shows none. */
    private fun musicBrainz(q: String, artist: String, album: String): List<ArtChoice> {
        fun quoted(s: String) = "\"" + s.trim().replace("\\", "\\\\").replace("\"", "\\\"") + "\""
        val query = "release:${quoted(if (album.isEmpty()) q else baseTitle(album))}" + if (artist.isEmpty()) "" else " AND artist:${quoted(artist)}"
        return online.json("MusicBrainz", "https://musicbrainz.org/ws/2/release/", "query" to query, "fmt" to "json", "limit" to "20")["releases"].items
            .filter { it["score"].long >= 80 && it["id"].text.isNotEmpty() }.take(15)
            .map { r ->
                fun at(px: Int) = "https://coverartarchive.org/release/${r["id"].text}/front-$px"
                ArtChoice(at(1200), at(250), "MusicBrainz", r["title"].text, listOf(r["date"].text.take(4), r["country"].text).filter { it.isNotEmpty() }.joinToString(", "))
            }
    }

    private fun wikimedia(q: String): List<ArtChoice> {
        val v = online.json(
            "Wikimedia", "https://commons.wikimedia.org/w/api.php",
            "action" to "query", "format" to "json", "generator" to "search", "gsrnamespace" to "6", "gsrlimit" to "30",
            "gsrsearch" to "filetype:bitmap intitle:\"${q.replace('"', ' ')}\"", "prop" to "imageinfo", "iiprop" to "url|size|mime", "iiurlwidth" to "330",
        )
        return (v["query"]["pages"] as? JsonObject)?.values.orEmpty().sortedBy { it["index"].number ?: 999.0 }.mapNotNull { p ->
            val i = p["imageinfo"].at(0)
            val thumb = i["thumburl"].text
            if (minOf(i["width"].long, i["height"].long) < 400 || thumb.isEmpty() || i["mime"].text !in setOf("image/jpeg", "image/png")) return@mapNotNull null
            // The originals can be tens of megabytes: a ready-made smaller copy where there is one.
            val id = if ("/330px-" in thumb && i["width"].long > 1920) thumb.replaceFirst("/330px-", "/1920px-") else i["url"].text
            ArtChoice(id, thumb, "Wikimedia", p["title"].text.removePrefix("File:").substringBeforeLast('.').replace('_', ' '))
        }
    }

    /** A picture found online, whole. */
    fun picture(c: ArtChoice): ByteArray = online.picture(c.id, c.from)

    /** A small copy of one found online, to show. */
    fun small(address: String): ByteArray = online.picture(address, "The site")

    /** Uses one Plex has already. Returns the path of the new picture. */
    fun use(kind: ArtKind, key: String, choice: ArtChoice): String = change(kind, key) {
        plex.call("PUT", "/library/metadata/$key/poster", "url" to choice.id)
    }

    /** Gives Plex a new picture, which every Plex app then shows. */
    fun send(kind: ArtKind, key: String, jpeg: ByteArray): String = change(kind, key) { plex.upload("/library/metadata/$key/posters", jpeg) }

    private fun change(kind: ArtKind, key: String, set: () -> Unit): String {
        val before = thumb(key)
        try {
            set()
        } catch (e: PlexException) {
            throw if (" 401 " in e.message.orEmpty() || " 403 " in e.message.orEmpty()) PlexException("Plex didn't allow it. Only the server's owner can change pictures.", e) else e
        }
        // Kept as it is when Plex refreshes the details.
        if (kind.type.isNotEmpty()) try {
            plex.call("PUT", "/library/sections/${plex.section}/all", "type" to kind.type, "id" to key, "thumb.locked" to "1")
        } catch (e: PlexException) {
            // (it's changed all the same)
        }
        // Plex can take a moment to give it its new address.
        var now = ""
        for (wait in listOf(0L, 300, 700, 1500)) {
            Thread.sleep(wait)
            now = thumb(key)
            if (now.isNotEmpty() && now != before) break
        }
        return now
    }

    private fun thumb(key: String) = try {
        plex.get("/library/metadata/$key").metadata.firstOrNull().let { it["thumb"].text.ifEmpty { it["composite"].text } }
    } catch (e: PlexException) {
        ""
    }

    private companion object {
        const val SMALL = "100x100bb.jpg"
    }
}

/** A title without notes about the edition or format: "X (Deluxe) [Remastered]" and "X - EP" are "X". */
internal fun baseTitle(title: String): String {
    var t = title.trim()
    while (true) {
        val before = t
        for (end in listOf(" - single", " - ep")) if (t.length > end.length && t.endsWith(end, ignoreCase = true)) t = t.dropLast(end.length)
        val open = when (t.lastOrNull()) { ')' -> '('; ']' -> '['; else -> null }
        val i = open?.let(t::lastIndexOf) ?: -1
        if (i > 0) t = t.take(i)
        t = t.trim()
        if (t == before) return t
    }
}

/** Whether two artists' names are the same but for punctuation, or one has more credits after it. */
internal fun sameArtist(a: String, b: String): Boolean {
    fun plain(s: String) = s.lowercase().filter { it.isLetterOrDigit() }
    val (short, long) = listOf(plain(a), plain(b)).sortedBy { it.length }
    return short.isNotEmpty() && (short == long || short.length >= 3 && long.startsWith(short))
}
