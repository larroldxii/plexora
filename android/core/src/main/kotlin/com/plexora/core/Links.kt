package com.plexora.core

import kotlinx.serialization.json.JsonElement
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.net.URLEncoder

/** The streaming services whose links are sent and read. */
enum class Service(val title: String, private val searching: String) {
    SPOTIFY("Spotify", "https://open.spotify.com/search/"),
    APPLE("Apple Music", "https://music.apple.com/us/search?term="),
    DEEZER("Deezer", "https://www.deezer.com/search/"),
    YOUTUBE("YouTube Music", "https://music.youtube.com/search?q="),
    TIDAL("Tidal", "https://tidal.com/search?q="),
    AMAZON("Amazon Music", "https://music.amazon.com/search/");

    /** A link that searches the service for it. */
    fun search(m: Music): String {
        val words = "${m.artist} ${m.title}".trim().replace(Regex("[‘’]"), "'").replace(Regex("[“”\"]"), "")
        return searching + URLEncoder.encode(words, "UTF-8").replace("+", "%20")
    }

    companion object {
        /** Which one a link is from, by its address. */
        fun of(link: String): Service? = link.toHttpUrlOrNull()?.host?.removePrefix("www.").let {
            when (it) {
                "open.spotify.com", "spotify.link", "spotify.app.link" -> SPOTIFY
                "music.apple.com", "itunes.apple.com", "geo.music.apple.com" -> APPLE
                "deezer.com", "link.deezer.com", "deezer.page.link" -> DEEZER
                "youtube.com", "music.youtube.com", "m.youtube.com", "youtu.be" -> YOUTUBE
                "tidal.com", "listen.tidal.com" -> TIDAL
                else -> if (it?.startsWith("music.amazon.") == true) AMAZON else null
            }
        }
    }
}

/** What a link is of, and where that is in the library. */
sealed interface Linked {
    val service: Service
    val link: String

    /** A song or an album: the library's copies, the best first. */
    class One(
        override val service: Service,
        override val link: String,
        val what: Music,
        val songs: List<Track>,
        /** Other versions of the song there (live, a remix, a radio edit). */
        val others: List<Track>,
        val albums: List<Album>,
        /** An album by the same artist. */
        val by: Album?,
    ) : Linked

    /** A playlist's songs, each with the library's copy of it. */
    class Songs(
        override val service: Service,
        override val link: String,
        val title: String,
        val by: String,
        val cover: String,
        /** How many it has: a service may show fewer. */
        val total: Int,
        val songs: List<Pair<Music, Track?>>,
    ) : Linked
}

/** What a link points at. */
internal data class Pointer(val kind: String, val id: String)

private class Found(val title: String, val by: String, val cover: String, val total: Int, val songs: List<Music>)

/** Sharing music as links of the streaming services, finding the music of such links here, and searching a service's catalogue. */
class Links(private val online: Online, private val library: Library, private val spotify: Spotify? = null) {
    private fun shelves(songs: Boolean, albums: Boolean = true) =
        Shelves(if (songs) library.songs() else emptyList(), if (albums) library.savedAlbums() ?: library.refreshAlbums() else emptyList())

    private fun apple(what: String, vararg query: Pair<String, String>) = online.json("Apple Music", "https://itunes.apple.com/$what", *query)["results"].items

    internal fun deezer(what: String, vararg query: Pair<String, String>): JsonElement {
        val v = online.json("Deezer", "https://api.deezer.com/$what", *query)
        if (v["error"] != null) throw PlexException("Deezer: ${v["error"]["message"].text.ifEmpty { "that didn't work" }}")
        return v
    }

    /** Its page on [service], or null when it surely isn't found there. Spotify can be asked once it's connected; the rest can't. */
    fun find(service: Service, m: Music): String? {
        if (m.title.isBlank() || m.artist.isBlank()) return null
        if (service == Service.SPOTIFY) return spotify?.takeIf { it.connected }?.find(m)
        // (a live or remixed song's notes are part of what to look for)
        val title = if (m.isAlbum || version(m.title).isEmpty()) baseTitle(m.title) else m.title
        val q = "${firstArtist(m.artist)} $title".replace(Regex("[:\"\\s]+"), " ").trim()
        val hits = when (service) {
            Service.APPLE -> apple("search", "term" to q, "media" to "music", "entity" to if (m.isAlbum) "album" else "song", "limit" to "25").map(if (m.isAlbum) ::appleAlbum else ::appleSong)
            Service.DEEZER -> deezer(if (m.isAlbum) "search/album" else "search/track", "q" to q, "limit" to "25")["data"].items.map(if (m.isAlbum) ::deezerAlbum else ::deezerSong)
            else -> return null
        }
        return pick(m, hits)
    }

    /** Songs and albums by these words, from a music service's catalogue, and where the library has each. */
    fun search(words: String): List<Pair<Music, Owned>> {
        val found = try {
            searchDeezer(words).ifEmpty { searchApple(words) }
        } catch (e: PlexException) {
            searchApple(words)
        }.filter { it.title.isNotEmpty() }.distinctBy { Triple(it.isAlbum, it.title.lowercase(), it.artist.lowercase()) }
        return found.zip(
            try {
                have(found)
            } catch (e: PlexException) {
                found.map { Owned() } // (Plex isn't answering: not known)
            },
        )
    }

    private fun searchDeezer(q: String) =
        deezer("search/album", "q" to q, "limit" to "8")["data"].items.map { deezerAlbum(it).music } +
            deezer("search/track", "q" to q, "limit" to "25")["data"].items.map { deezerSong(it).music }

    private fun searchApple(q: String) =
        apple("search", "term" to q, "media" to "music", "entity" to "album", "limit" to "8").map { appleAlbum(it).music } +
            apple("search", "term" to q, "media" to "music", "entity" to "song", "limit" to "25").map { appleSong(it).music }

    /** Where the library has each of these. */
    fun have(list: List<Music>): List<Owned> {
        val s = shelves(songs = list.any { !it.isAlbum }, albums = list.any { it.isAlbum })
        return list.map(s::has)
    }

    /** What the first link in [text] is of, and the library's copies of it. */
    fun open(text: String): Linked {
        val link = Regex("https?://[^\\s<>\"]+").find(text)?.value?.trimEnd(')', '.', ',', '!', '?')
            ?: throw PlexException("There's no link in what was shared. Share a song, an album or a playlist from a music app.")
        val service = Service.of(link) ?: throw PlexException("That isn't a link from a music service Plexora knows.")
        if (service == Service.AMAZON) throw PlexException("Amazon Music doesn't say what its links are of.")
        val url = link.toHttpUrlOrNull()!!.newBuilder().scheme("https").build()
        val at = point(service, url) ?: follow(service, url) ?: throw PlexException("That link isn't to a song, an album or a playlist.")
        if (at.kind == "playlist") {
            val p = playlist(service, url, at.id)
            if (p.songs.isEmpty()) throw PlexException("There are no songs in that playlist, or it isn't public.")
            val here = shelves(songs = true, albums = false)
            return Linked.Songs(service, link, p.title, p.by, web(p.cover), maxOf(p.total, p.songs.size), p.songs.map { it to here.has(it).song })
        }
        var what = one(service, url, at).let { it.copy(isAlbum = at.kind == "album", cover = web(it.cover), url = link) }
        if (what.title.isEmpty()) throw PlexException("Couldn't read that link.")
        val here = shelves(songs = !what.isAlbum)
        var found = here.songs(what)
        // (a video's name can have the two the other way round)
        if (service == Service.YOUTUBE && found.first.isEmpty() && found.second.isEmpty()) {
            val turned = what.copy(title = what.artist, artist = what.title)
            here.songs(turned).let { if (it.first.isNotEmpty() || it.second.isNotEmpty()) { what = turned; found = it } }
        }
        return Linked.One(service, link, what, found.first, found.second, if (what.isAlbum) here.albums(what) else emptyList(), here.by(what.artist))
    }

    /** Where a short link (spotify.link/…, link.deezer.com/…) leads. */
    private fun follow(service: Service, url: HttpUrl): Pointer? {
        if (service != Service.SPOTIFY && service != Service.DEEZER) return null
        val (end, page) = online.page(service.title, url.toString())
        if (Service.of(end.toString()) == service) point(service, end)?.let { return it }
        // (or a page that says where)
        return Regex("https://open\\.spotify\\.com/[A-Za-z0-9/-]+").findAll(page).firstNotNullOfOrNull { m -> m.value.toHttpUrlOrNull()?.let { point(Service.SPOTIFY, it) } }
            .takeIf { service == Service.SPOTIFY }
    }

    private fun one(service: Service, url: HttpUrl, at: Pointer): Music {
        val album = at.kind == "album"
        return when (service) {
            Service.SPOTIFY -> spotifyMusic(online.page("Spotify", "https://open.spotify.com/embed/${at.kind}/${at.id}").second)
            Service.APPLE -> {
                // The shop of the link's country: not every song is in every one.
                val country = url.pathSegments.first().takeIf { it.length == 2 } ?: "us"
                apple("lookup", "id" to at.id, "country" to country).firstOrNull()?.let { if (album) appleAlbum(it) else appleSong(it) }?.music
                    ?: throw PlexException("Apple Music doesn't have that any more.")
            }
            Service.DEEZER -> deezer("${at.kind}/${at.id}").let { if (album) deezerAlbum(it) else deezerSong(it) }.music
            Service.YOUTUBE -> {
                val v = online.json("YouTube", "https://www.youtube.com/oembed", "format" to "json", "url" to "https://www.youtube.com/watch?v=${at.id}")
                videoSong(v["title"].text, v["author_name"].text).copy(cover = v["thumbnail_url"].text)
            }
            else -> tidalMusic(online.page("Tidal", "https://tidal.com/${at.kind}/${at.id}").second)
        } ?: throw PlexException("Couldn't read that ${service.title} link.")
    }

    private fun playlist(service: Service, url: HttpUrl, id: String): Found = when (service) {
        Service.SPOTIFY -> spotifyList(online.page("Spotify", "https://open.spotify.com/embed/playlist/$id").second)
        Service.APPLE -> appleList(online.page("Apple Music", url.toString()).second)
        Service.DEEZER -> deezerList(id)
        else -> throw PlexException("Playlists can be read from Spotify, Apple Music and Deezer only.")
    } ?: throw PlexException("Couldn't read that ${service.title} playlist. Is it public?")

    private fun deezerList(id: String): Found {
        val r = deezer("playlist/$id", "limit" to "1")
        val songs = ArrayList<Music>()
        while (songs.size < LIST_MAX) {
            val page = deezer("playlist/$id/tracks", "limit" to "100", "index" to "${songs.size}")["data"].items
            page.mapTo(songs) { deezerSong(it).music }
            if (page.size < 100) break
        }
        return Found(r["title"].text, r["creator"]["name"].text, r["picture_medium"].text, r["nb_tracks"].long.toInt(), songs)
    }

    private companion object {
        /** The most songs read of a playlist. */
        const val LIST_MAX = 2000
    }
}

internal fun web(address: String) = if (address.startsWith("https://")) address else ""

/** What a link of [service] points at: "track", "album" or "playlist", and its id. */
internal fun point(service: Service, url: HttpUrl): Pointer? {
    fun ok(s: String?) = s?.takeIf { it.length in 1..63 && it.all { c -> c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '-' || c == '_' } }
    val parts = url.pathSegments.filter { it.isNotEmpty() }
    if (service == Service.YOUTUBE) {
        val id = ok(if (url.host == "youtu.be") parts.firstOrNull() else url.queryParameter("v"))
        return id?.let { Pointer("track", it) } ?: ok(url.queryParameter("list"))?.let { Pointer("playlist", it) }
    }
    val at = parts.indexOfFirst { it in setOf("track", "album", "song", "playlist") }
    if (at < 0) return null
    val kind = if (parts[at] == "song") "track" else parts[at]
    if (service == Service.APPLE) {
        if (kind == "playlist") return parts.last().takeIf { it.startsWith("pl.") }?.let { Pointer(kind, it) }
        // …/album/<name>/<id>?i=<song's id>, or …/song/<name>/<id>
        ok(url.queryParameter("i"))?.let { return Pointer("track", it) }
        return ok(parts.last().removePrefix("id"))?.takeIf { it.all(Char::isDigit) }?.let { Pointer(kind, it) }
    }
    return ok(parts.getOrNull(at + 1))?.let { Pointer(kind, it) }
}

/** The JSON value that starts at [from]: up to where its brackets close. */
private fun valueAt(text: String, from: Int): JsonElement? {
    var depth = 0
    var quoted = false
    var i = from
    while (i < text.length) {
        val c = text[i]
        if (quoted) {
            if (c == '\\') i++ else if (c == '"') quoted = false
        } else when (c) {
            '"' -> quoted = true
            '{', '[' -> depth++
            '}', ']' -> if (--depth == 0) return try {
                json.parseToJsonElement(text.substring(from, i + 1))
            } catch (e: IllegalArgumentException) {
                null
            }
        }
        i++
    }
    return null
}

/** Spotify's player for other sites says what it plays, in the page's data. */
private fun spotifyEntity(page: String): JsonElement? = page.indexOf(ENTITY).takeIf { it >= 0 }?.let { valueAt(page, it + ENTITY.length) }

private const val ENTITY = "\"entity\":"

private fun spotifyMusic(page: String): Music? = spotifyEntity(page)?.let { v ->
    Music(
        false, v["name"].text, v["artists"].items.joinToString(", ") { it["name"].text }.ifEmpty { v["subtitle"].text },
        seconds = v["duration"].long / 1000.0, songs = v["trackList"].items.size, cover = v["visualIdentity"]["image"].at(0)["url"].text,
    )
}

/** A playlist there: its first 100 songs. */
private fun spotifyList(page: String): Found? = spotifyEntity(page)?.takeIf { it["trackList"] != null }?.let { v ->
    val images = v["visualIdentity"]["image"]
    Found(
        v["name"].text, v["subtitle"].text, (images.at(1) ?: images.at(0))["url"].text, 0,
        v["trackList"].items.filter { it["entityType"].text != "episode" && it["title"].text.isNotEmpty() }.map {
            val id = it["uri"].text.substringAfter("spotify:track:", "")
            Music(
                false, it["title"].text, it["subtitle"].text.replace('\u00a0', ' '), seconds = it["duration"].long / 1000.0,
                url = if (id.isEmpty()) "" else "https://open.spotify.com/track/$id",
            )
        },
    )
}

/** A playlist's page on Apple Music has its songs in the page's data. */
private fun appleList(page: String): Found? {
    fun data(mark: String): JsonElement? {
        val at = page.indexOf(mark)
        val from = if (at < 0) -1 else page.indexOf('>', at) + 1
        return if (from <= 0) null else valueAt(page, from)
    }
    val about = data("id=schema:music-playlist") ?: data("id=\"schema:music-playlist\"") ?: return null
    val songs = data("id=\"serialized-server-data\"")["data"].at(0)["data"]["sections"].items.flatMap { it["items"].items }
        .filter { it["contentDescriptor"]["kind"].text == "song" && it["artistName"].text.isNotEmpty() }
        .map {
            Music(
                false, it["title"].text, it["artistName"].text, it["tertiaryLinks"].at(0)["title"].text, it["duration"].long / 1000.0,
                cover = it["artwork"]["dictionary"]["url"].text.replace("{w}x{h}bb.{f}", "300x300bb.jpg"), url = it["contentDescriptor"]["url"].text,
            )
        }
    return Found(about["name"].text, about["author"]["name"].text, songs.firstOrNull()?.cover.orEmpty(), about["numTracks"].long.toInt(), songs)
}

/** Tidal's pages are titled "Artist - Title". */
private fun tidalMusic(page: String): Music? {
    fun meta(name: String) = page.substringAfter("property=\"$name\" content=\"", "").substringBefore('"')
        .replace("&quot;", "\"").replace("&#39;", "'").replace("&#x27;", "'").replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&")
    val name = meta("og:title")
    return if (" - " in name) Music(false, name.substringAfter(" - "), name.substringBefore(" - "), cover = meta("og:image")) else null
}

/** The song and artist of a video: "Artist - Song (Official Video)", or the song alone on the artist's own channel. */
internal fun videoSong(title: String, channel: String): Music {
    if (channel.endsWith(" - Topic")) return Music(false, title.trim(), channel.removeSuffix(" - Topic"))
    // Without "ft. …" and "(Official Video)" at the end.
    var t = listOf(" ft. ", " feat. ", " feat ").map { title.indexOf(it, ignoreCase = true) }.filter { it >= 0 }.minOrNull().let { if (it == null) title else title.take(it) }.trim()
    while (t.endsWith(')') || t.endsWith(']')) {
        val i = t.indexOfLast { it == '(' || it == '[' }
        val note = t.drop(maxOf(i, 0)).lowercase()
        if (i <= 0 || version(t).isNotEmpty() || listOf("official", "video", "audio", "lyric", "visuali").none { it in note }) break
        t = t.take(i).trimEnd()
    }
    for (by in listOf(" - ", " – ")) if (by in t) return Music(false, t.substringAfter(by).trim(), t.substringBefore(by).trim())
    return Music(false, t, channel.removeSuffix("VEVO").removeSuffix(" Official").trim())
}

private fun big(address: String) = address.replace("100x100", "300x300")

private fun appleSong(r: JsonElement) = Hit(
    Music(false, r["trackName"].text, r["artistName"].text, r["collectionName"].text, r["trackTimeMillis"].long / 1000.0, cover = web(big(r["artworkUrl100"].text)), url = r["trackViewUrl"].text.removeSuffix("&uo=4")),
    cleaned = r["trackExplicitness"].text == "cleaned",
)

private fun appleAlbum(r: JsonElement) = Hit(
    Music(true, r["collectionName"].text, r["artistName"].text, songs = r["trackCount"].long.toInt(), cover = web(big(r["artworkUrl100"].text)), url = r["collectionViewUrl"].text.removeSuffix("?uo=4")),
    cleaned = r["collectionExplicitness"].text == "cleaned",
)

private fun deezerSong(r: JsonElement) =
    Hit(Music(false, r["title"].text, r["artist"]["name"].text, r["album"]["title"].text, r["duration"].long.toDouble(), cover = web(r["album"]["cover_medium"].text), url = r["link"].text))

private fun deezerAlbum(r: JsonElement) =
    Hit(Music(true, r["title"].text, r["artist"]["name"].text, songs = r["nb_tracks"].long.toInt(), cover = web(r["cover_medium"].text), url = r["link"].text))
