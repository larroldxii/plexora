package com.plexora.core

import java.io.IOException
import java.net.URLDecoder
import java.net.URLEncoder
import java.text.Collator
import java.text.Normalizer
import java.time.LocalDate

/** A line of the menus in a car: opened ([folder]) or played. [group] is the heading it's under. */
data class MenuItem(
    val id: String,
    val title: String,
    val about: String = "",
    val thumb: String = "",
    val folder: Boolean = true,
    val group: String = "",
)

/** Songs to play, from [start]; shuffled, any of them first. */
class Picked(val songs: List<Track>, val start: Int = 0, val shuffle: Boolean = false, val from: String = "")

/** What was asked for out loud. [words] is all of it; the rest is there when it was understood. */
data class Asked(val words: String, val artist: String = "", val album: String = "", val song: String = "", val playlist: String = "", val genre: String = "")

/**
 * The library as menus, for Android Auto. A line's id says where it is ("playlist/900") and, for a
 * song, its place there ("playlist/900/3/1021"), so it can still be played when the app has been
 * closed since. Downloaded music is there without the server.
 */
class MusicMenu(
    private val library: Library,
    private val playlists: Playlists,
    private val downloads: Downloads,
    private val mixes: Mixes,
    private val played: PlayedLately,
    private val kept: KeptStore,
    private val today: () -> Long = { LocalDate.now().toEpochDay() },
) {
    /** The lists opened last, so that a song tapped in one plays at once. */
    private val opened = object : LinkedHashMap<String, List<Track>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: Map.Entry<String, List<Track>>) = size > 20
    }

    /** The lines of a menu. */
    fun open(id: String): List<MenuItem> {
        val at = parts(id)
        return when (at[0]) {
            HOME -> home()
            PLAYLISTS -> playlistMenu()
            ALBUMS -> long(id, albums().sortedWith(byName { it.title }), Album::title, ::line)
            ARTISTS -> long(id, artists(albums()), By::name, ::line)
            "artist" -> listOf(shuffled(id)) + albums().filter { it.by == at[1] }.sortedBy { it.year }.map { line(it).copy(about = if (it.year > 0) "${it.year}" else "") }
            "mixes" -> mixes.of(today()).mapIndexed { i, m -> MenuItem("mix/$i", m.title, m.artists, m.thumb, folder = false) }
            "downloads" -> downloads.state.let { s ->
                s.items.filter { s.savedOf(it) > 0 }.map { MenuItem(id("download", it.kind.name, it.key), it.title, songs(s.savedOf(it)), it.thumb) }
                    .let { if (it.isEmpty()) it else listOf(shuffled(id)) + it }
            }
            else -> songsOf(id, again = true).let { all ->
                if (all.isEmpty()) return emptyList()
                val inAlbum = at[0] == "album"
                listOf(shuffled(id)) + all.take(MOST).mapIndexed { i, t -> MenuItem("$id/$i/${t.key}", t.title, t.artist, if (inAlbum) "" else t.thumb, folder = false) }
            }
        }
    }

    /** What a line plays. */
    fun pick(id: String): Picked {
        val at = parts(id)
        val from = if (at[0] == "playlist") at.getOrElse(1) { "" } else ""
        if (at.last() == SHUFFLE) return Picked(songsOf(id.removeSuffix("/$SHUFFLE")), shuffle = true, from = from)
        if (at[0] == "song") return fromAlbum(at[1])
        // (where the song is in its list comes last: "/3/1021")
        val deep = if (at[0] == "download") 5 else if (at[0] == "lately") 3 else 4
        if (at.size < deep) return Picked(songsOf(id), shuffle = at[0] == "mix", from = from)
        val songs = songsOf(id.split('/').dropLast(2).joinToString("/"))
        val key = at.last()
        val place = at[at.size - 2].toIntOrNull() ?: 0
        // (the list may have changed since)
        val start = if (songs.getOrNull(place)?.key == key) place else songs.indexOfFirst { it.key == key }
        if (start < 0) throw PlexException("That song isn't there any more.")
        return Picked(songs, start, from = from)
    }

    private fun home(): List<MenuItem> {
        val saved = downloads.state
        val albums = try { albums() } catch (e: NoServerException) { emptyList() }
        val lines = ArrayList<MenuItem>()
        lines += MenuItem("all/$SHUFFLE", "Shuffle library", folder = false)
        lines += MenuItem("mixes", "Mixes for you")
        if (played.songs.isNotEmpty()) lines += MenuItem("lately", "Played lately")
        if (saved.items.any { saved.savedOf(it) > 0 }) lines += MenuItem("downloads", "Downloads")
        kept.pins.mapNotNullTo(lines) { p ->
            when (p.t) {
                "playlist" -> MenuItem(id("playlist", p.id), p.name)
                "album" -> albums.find { it.key == p.key }?.let(::line)
                "artist" -> artists(albums).find { it.name == p.id }?.let(::line)
                else -> null
            }?.copy(group = "Pinned")
        }
        albums.sortedByDescending { it.added }.take(NEW).mapTo(lines) { line(it).copy(group = "Recently added") }
        return lines
    }

    private fun playlistMenu(): List<MenuItem> {
        val all = try {
            playlists.all().filter { it.songs > 0 }.map { MenuItem(id("playlist", it.key), it.title, songs(it.songs), it.thumb) }
        } catch (e: NoServerException) {
            val s = downloads.state
            s.items.filter { it.kind == DownloadKind.PLAYLIST && s.savedOf(it) > 0 }.map { MenuItem(id("playlist", it.key), it.title, songs(s.savedOf(it)), it.thumb) }.ifEmpty { throw e }
        }
        val loved = kept.favourites.pl.mapNotNull { key -> all.find { it.id == id("playlist", key) } }
        if (loved.isEmpty()) return all.take(MOST)
        return loved.map { it.copy(group = "Favourites") } + (all - loved.toSet()).take(MOST).map { it.copy(group = "All playlists") }
    }

    // ---------- long lists ----------

    /**
     * A list too long for a car (what's sent there at once is limited too) as a menu of first
     * letters, and a letter with too many as parts of it.
     */
    private fun <T> long(id: String, all: List<T>, name: (T) -> String, line: (T) -> MenuItem): List<MenuItem> {
        if (all.size <= MOST) return all.map(line)
        val at = parts(id)
        val letters = all.groupBy { letter(name(it)) }
        val under = letters[at.getOrNull(1) ?: return letters.map { (l, of) -> MenuItem(id(at[0], l), l, "${of.size}") }].orEmpty()
        if (under.size <= MOST) return under.map(line)
        val pieces = under.chunked(MOST)
        val n = at.getOrNull(2) ?: return pieces.mapIndexed { i, p -> MenuItem(id(at[0], at[1], "$i"), "${name(p.first())} – ${name(p.last())}", "${p.size}") }
        return pieces.getOrNull(n.toIntOrNull() ?: 0).orEmpty().map(line)
    }

    private fun letter(name: String): String {
        val c = Normalizer.normalize(name.trim(), Normalizer.Form.NFD).firstOrNull()?.uppercaseChar() ?: '#'
        return if (c.isLetter()) "$c" else "#"
    }

    // ---------- what there is ----------

    private class By(val key: String, val name: String, val albums: List<Album>)

    private val Album.by: String get() = artistKey.ifEmpty { artist }

    private fun albums(): List<Album> = library.savedAlbums() ?: library.refreshAlbums()

    private fun artists(all: List<Album>) = all.groupBy { it.by }.map { (key, of) -> By(key, of[0].artist, of) }.sortedWith(byName { it.name })

    private fun <T> byName(name: (T) -> String): Comparator<T> = Collator.getInstance().let { order -> Comparator { a, b -> order.compare(name(a), name(b)) } }

    private fun line(a: Album) = MenuItem(id("album", a.key), a.title, a.artist, a.thumb)
    private fun line(a: By) = MenuItem(id("artist", a.key), a.name, if (a.albums.size == 1) "1 album" else "${a.albums.size} albums", a.albums.firstOrNull { it.thumb.isNotEmpty() }?.thumb.orEmpty())
    private fun shuffled(id: String) = MenuItem("$id/$SHUFFLE", "Shuffle", folder = false)
    private fun songs(n: Int) = if (n == 1) "1 song" else "$n songs"

    /** The songs of a menu, [again] from the server even when it was opened lately. */
    private fun songsOf(id: String, again: Boolean = false): List<Track> {
        if (!again) synchronized(opened) { opened[key(id)] }?.let { return it }
        val at = parts(id)
        val songs = when (at[0]) {
            "playlist" -> orSaved(DownloadKind.PLAYLIST, at[1]) { playlists.tracks(at[1]) }
            "album" -> orSaved(DownloadKind.ALBUM, at[1]) { library.albumTracks(at[1]) }
            "artist" -> orSaved({ t -> t.artistKey.ifEmpty { t.artist } == at[1] }) {
                if (at[1].all { it in '0'..'9' }) library.artistTracks(at[1]) else albums().filter { it.by == at[1] }.flatMap { library.albumTracks(it.key) }
            }
            "mix" -> library.songs(mixes.of(today()).getOrNull(at[1].toIntOrNull() ?: 0)?.songs.orEmpty())
            "lately" -> played.songs.map { it.track }
            "downloads" -> saved()
            "download" -> downloads.state.let { s -> s["${at[1]}/${at[2]}"]?.tracks.orEmpty().filter { it.key in s.saved } }
            "all" -> everySong()
            else -> throw PlexException("That isn't there any more.")
        }
        synchronized(opened) { opened[key(id)] = songs }
        return songs
    }

    /** (songs' numbers are the server's own) */
    private fun key(id: String) = "${library.owner} $id"

    private fun saved(): List<Track> = downloads.state.let { s -> s.items.flatMap { it.tracks }.distinctBy { it.key }.filter { it.key in s.saved } }

    private fun orSaved(which: (Track) -> Boolean, read: () -> List<Track>): List<Track> = try {
        read()
    } catch (e: NoServerException) {
        saved().filter(which).ifEmpty { throw e }
    }

    /** All here already, it needn't be asked for: there may be no signal on the road. */
    private fun orSaved(kind: DownloadKind, key: String, read: () -> List<Track>): List<Track> {
        val s = downloads.state
        val songs = s["$kind/$key"]?.tracks.orEmpty()
        val here = songs.filter { it.key in s.saved }
        if (here.isNotEmpty() && here.size == songs.size) return here
        return try {
            read()
        } catch (e: NoServerException) {
            here.ifEmpty { throw e }
        }
    }

    private fun everySong() = orSaved({ true }) { library.songs() }

    /** A song that was searched for, and the rest of its album after it. */
    private fun fromAlbum(key: String): Picked {
        val all = everySong()
        val t = all.find { it.key == key } ?: throw PlexException("That song isn't there any more.")
        val album = if (t.albumKey.isEmpty()) listOf(t) else all.filter { it.albumKey == t.albumKey }.sortedWith(compareBy({ it.disc }, { it.track }))
        return Picked(album, album.indexOf(t))
    }

    // ---------- searching ----------

    /** Everything with these words in its name (nearly so, when there's nothing), what starts with them first. */
    fun search(words: String): List<MenuItem> {
        if (words.isBlank()) return emptyList()
        return found(Search(words)).ifEmpty { found(Search(words, typos = true)) }
    }

    private fun found(s: Search): List<MenuItem> {
        fun <T> best(all: List<T>, n: Int, artist: (T) -> String = { "" }, name: (T) -> String) =
            all.filter { s.finds(name(it)) || s.finds("${name(it)} ${artist(it)}") && !s.finds(artist(it)) }.sortedWith(compareBy<T> { s.rank(name(it)) }.then(byName(name))).take(n)
        val albums = albums()
        return best(artists(albums), 8) { it.name }.map { line(it).copy(group = "Artists") } +
            best(albums, 16, { it.artist }) { it.title }.map { line(it).copy(group = "Albums") } +
            best(playlistMenu(), 8) { it.title }.map { it.copy(group = "Playlists") } +
            best(everySong(), 30, { it.artist }) { it.title }.map { MenuItem(id("song", it.key), it.title, it.artist, it.thumb, folder = false, group = "Songs") }
    }

    /** What was asked for out loud, or null when nothing is like it. With no words, the whole library. */
    fun find(asked: Asked): Picked? {
        val (words, artist, album, song, playlist, genre) = asked
        val found = when {
            playlist.isNotEmpty() -> playlistCalled(playlist, 1)
            song.isNotEmpty() -> songCalled(song, artist, 1)
            album.isNotEmpty() -> albumCalled(album, artist, 1)
            artist.isNotEmpty() -> artistCalled(artist, 1)
            genre.isNotEmpty() -> ofGenre(genre)
            words.isBlank() -> Picked(everySong(), shuffle = true)
            else -> null
        }
        return found?.takeIf { it.songs.isNotEmpty() } ?: anythingCalled(words)
    }

    private fun anythingCalled(words: String): Picked? {
        val all = words.trim()
        if (all.isEmpty()) return null
        // As it was said ("My Way"), then without what's only said around a name ("my Late drive playlist").
        val ways = listOf(all, all.replace(BEFORE, "").replace(AFTER, "")).filter { it.isNotBlank() }.distinct()
        // Its whole name first, for each kind, then a part of it.
        for (like in listOf(3, 2, 1)) for (q in ways) {
            (playlistCalled(q, like) ?: artistCalled(q, like) ?: albumCalled(q, "", like) ?: songCalled(q, "", like))?.let { return it }
            // "Blue Hour by Juno Field"
            val by = q.lowercase().lastIndexOf(" by ").takeIf { it > 0 } ?: continue
            val (title, who) = q.take(by) to q.drop(by + 4)
            (albumCalled(title, who, like) ?: songCalled(title, who, like))?.let { return it }
        }
        return null
    }

    /** How much a name is like the one asked for: 3 the same, 2 it starts with it, 1 it has it in it, or 0. */
    private fun likeness(name: String, asked: String): Int {
        val (n, a) = credits(name).first() to credits(asked).first()
        return if (n == a) 3 else if (a.length < 3) 0 else if (n.startsWith(a)) 2 else if (a in n) 1 else 0
    }

    private fun <T> called(all: List<T>, name: (T) -> String, asked: String, like: Int): T? =
        all.map { it to likeness(name(it), asked) }.filter { it.second >= like }.maxByOrNull { it.second }?.first

    private fun by(who: String, artist: String) = artist.isEmpty() || credits(artist).first() in credits(who)

    private fun playlistCalled(name: String, like: Int): Picked? = called(
        try { playlistMenu() } catch (e: NoServerException) { emptyList() }, { it.title }, name, like,
    )?.let { Picked(songsOf(it.id), from = parts(it.id).last()) }

    private fun artistCalled(name: String, like: Int): Picked? = called(artists(albums()), { it.name }, name, like)?.let { Picked(songsOf(id("artist", it.key)), shuffle = true) }

    private fun albumCalled(name: String, artist: String, like: Int): Picked? =
        called(albums().filter { by(it.artist, artist) }, { it.title }, name, like)?.let { Picked(songsOf(id("album", it.key))) }

    private fun songCalled(name: String, artist: String, like: Int): Picked? =
        called(everySong().filter { by(it.artist, artist) }, { it.title }, name, like)?.let { fromAlbum(it.key) }

    private fun ofGenre(name: String): Picked? {
        val g = called(library.genres(), { it.title }, name, 1) ?: return null
        val albums = library.browseAlbums("genre", g.key)
        return Picked(library.songs().filter { it.albumKey in albums }, shuffle = true)
    }

    companion object {
        const val HOME = "home"
        const val PLAYLISTS = "playlists"
        const val ALBUMS = "albums"
        const val ARTISTS = "artists"
        private const val SHUFFLE = "shuffle"

        /** The most lines of one kind in a menu. */
        const val MOST = 300
        private const val NEW = 12

        private val BEFORE = Regex("^(some |my |the )?((playlist|album|song|artist|music by|songs by) )?", RegexOption.IGNORE_CASE)
        private val AFTER = Regex(" (playlist|album|song|songs|music)$", RegexOption.IGNORE_CASE)

        private fun id(vararg parts: String) = parts.joinToString("/") { URLEncoder.encode(it, "UTF-8") }
        private fun parts(id: String) = id.split('/').map { URLDecoder.decode(it, "UTF-8") }
    }
}
