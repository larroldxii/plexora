package com.plexora.core

import kotlin.math.abs

/** A song or an album, as a music service or a wishlist names it. */
data class Music(
    val isAlbum: Boolean,
    val title: String,
    val artist: String,
    /** The album a song is on. */
    val album: String = "",
    /** A song's length (0: not known). */
    val seconds: Double = 0.0,
    /** An album's songs (0: not known). */
    val songs: Int = 0,
    val cover: String = "",
    /** Its page on the service it's from. */
    val url: String = "",
)

fun Track.music() = Music(false, title, artist, album, durationMs / 1000.0, cover = thumb)

fun Album.music() = Music(true, title, artist, songs = songs, cover = thumb)

/** Where a song or album is in the library (neither: it isn't). */
class Owned(val song: Track? = null, val album: Album? = null) {
    val there: Boolean get() = song != null || album != null
}

/** What a service's search found. */
internal class Hit(val music: Music, /** A version with words cut out: only when there's no other. */ val cleaned: Boolean = false)

/** Words in a title's notes that make it another recording. */
private val VERSIONS = setOf(
    "live", "remix", "mix", "rmx", "acoustic", "instrumental", "demo", "session", "sessions", "karaoke", "edit", "sped", "slowed", "cover",
    "unplugged", "reprise", "cappella", "acapella", "orchestral", "dub", "extended", "tribute", "stripped", "nightcore", "rerecorded", "version",
)

/** After one of these, "version" and "mix" are the ordinary recording's ("Album Version"). */
private val ORDINARY = setOf("album", "single", "original", "explicit", "clean", "remastered", "remaster", "stereo", "mono", "lp", "studio")

private fun words(s: String) = s.map { if (it.isLetterOrDigit()) it else ' ' }.joinToString("").split(' ').filter { it.isNotEmpty() }

/**
 * What a title says about which recording it is: the telling words in its notes ("(Live at …)",
 * "[X Remix]", "- Radio Edit"), sorted. Empty for the ordinary one.
 */
internal fun version(title: String): List<String> {
    val notes = StringBuilder()
    var depth = 0
    for (c in title) when {
        c == '(' || c == '[' -> { depth++; notes.append(' ') }
        c == ')' || c == ']' -> { depth--; notes.append(' ') }
        depth > 0 -> notes.append(c)
    }
    notes.append(' ').append(title.substringAfter(" - ", ""))
    val words = words(notes.toString().lowercase().replace("re-recorded", "rerecorded"))
    return words.filterIndexed { i, w ->
        w in VERSIONS && !((w == "version" || w == "mix") && i > 0 && words[i - 1] in ORDINARY)
    }.map { it.trimEnd('s') }.distinct().sorted()
}

private fun lettersOf(s: String) = s.lowercase().filter { it.isLetterOrDigit() }

/** A title on its own: no notes, featured artists or "- Remastered 2011". */
internal fun plainTitle(title: String): String {
    var t = baseTitle(title)
    val before = t.substringBefore(" - ")
    if (before.length < t.length && before.isNotBlank() && ("remaster" in t.substringAfter(" - ").lowercase() || version(title).isNotEmpty())) t = before
    listOf(" feat. ", " feat ", " ft. ", " featuring ").map { t.indexOf(it, ignoreCase = true) }.filter { it >= 0 }.minOrNull()?.let { t = t.take(it) }
    // (a name can have no letters at all: "???")
    return lettersOf(t).ifEmpty { title.trim().lowercase() }
}

private val BETWEEN = listOf(", ", " & ", " and ", " feat. ", " feat ", " ft. ", " featuring ", " with ", " x ", " / ", "; ", " (feat. ")

/** The artists credited in a name ("A, B & C feat. D"), and the whole name, without "The". */
internal fun credits(name: String): List<String> {
    val whole = name.lowercase()
    val parts = BETWEEN.fold(listOf(whole)) { l, by -> l.flatMap { it.split(by) } }
    return (listOf(whole) + parts).map { p -> p.trim().removePrefix("the ").let { lettersOf(it).ifEmpty { it } } }.filter { it.isNotEmpty() }
}

/** An artist's name without the others credited with them, to search with. */
internal fun firstArtist(name: String): String =
    listOf(", ", " & ", " feat. ", " feat ", " ft. ", " / ", "; ").map { name.indexOf(it, ignoreCase = true) }.filter { it >= 0 }.minOrNull()
        .let { if (it == null) name else name.take(it) }.trim()

/** The page of the song or album that surely is this one; null when there's none. */
internal fun pick(want: Music, hits: List<Hit>): String? {
    val ours = credits(want.artist)
    val kind = version(want.title)
    val title = plainTitle(want.title)
    val album = plainTitle(want.album)
    return hits.filter { h ->
        val m = h.music
        m.url.startsWith("https://") && plainTitle(m.title) == title && version(m.title) == kind && credits(m.artist).any { it in ours }
    }.mapNotNull { h ->
        val m = h.music
        // (an album's nearest number of songs is the ordinary one rather than a deluxe one; a single named after it isn't it)
        if (want.isAlbum) {
            if (m.songs > 0 && m.songs * 2 < want.songs) return@mapNotNull null
            return@mapNotNull Triple(h.cleaned, false, if (want.songs > 0 && m.songs > 0) abs(m.songs - want.songs) else 0) to m.url
        }
        val off = if (want.seconds > 0 && m.seconds > 0) abs(m.seconds - want.seconds) else 0.0
        val sameAlbum = want.album.isNotBlank() && plainTitle(m.album) == album
        // (the same album's copy may have a longer silence at its end)
        val allowed = if (sameAlbum) maxOf(want.seconds * 0.1, 15.0) else maxOf(want.seconds * 0.04, 6.0)
        if (off <= allowed) Triple(h.cleaned, !sameAlbum, off.toInt()) to m.url else null
    }.minWithOrNull(compareBy({ it.first.first }, { it.first.second }, { it.first.third }))?.second
}

/** The library, to look up many songs and albums in at once. */
internal class Shelves(private val songs: List<Track>, private val albums: List<Album>) {
    private val songsBy by lazy { songs.groupBy { plainTitle(it.title) } }
    private val albumsBy by lazy { albums.groupBy { plainTitle(it.title) } }

    /** The copies of a song (the same album first, then the nearest length), and its other versions. */
    fun songs(want: Music): Pair<List<Track>, List<Track>> {
        val kind = version(want.title)
        val theirs = credits(want.artist)
        val album = plainTitle(want.album)
        fun off(t: Track) = if (want.seconds > 0 && t.durationMs > 0) abs(t.durationMs / 1000.0 - want.seconds) else 0.0
        return songsBy[plainTitle(want.title)].orEmpty().filter { t -> credits(t.artist).any { it in theirs } }
            .sortedWith(compareBy({ want.album.isEmpty() || plainTitle(it.album) != album }, { off(it).toInt() }))
            .partition { version(it.title) == kind && off(it) <= maxOf(want.seconds * 0.06, 12.0) }
            .let { (a, b) -> a.take(MOST) to b.take(MOST) }
    }

    /** The albums that are this one, the nearest number of songs first. */
    fun albums(want: Music): List<Album> {
        val kind = version(want.title)
        val theirs = credits(want.artist)
        return albumsBy[plainTitle(want.title)].orEmpty()
            .filter { a -> version(a.title) == kind && credits(a.artist).any { it in theirs } }
            .sortedBy { abs(it.songs - want.songs) }.take(MOST)
    }

    /** An album by one of the artists credited. */
    fun by(artist: String): Album? = credits(artist).firstNotNullOfOrNull { c -> albums.find { credits(it.artist).first() == c } }

    fun has(want: Music) = if (want.isAlbum) Owned(album = albums(want).firstOrNull()) else Owned(song = songs(want).first.firstOrNull())

    private companion object {
        const val MOST = 6
    }
}
