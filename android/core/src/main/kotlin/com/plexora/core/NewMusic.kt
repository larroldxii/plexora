package com.plexora.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import java.io.File
import java.io.IOException
import java.time.LocalDate

/** An album that came out lately, or will soon. */
@Serializable
data class NewAlbum(
    val title: String,
    /** As the library names them. */
    val artist: String,
    /** "2026-12-04" */
    val date: String,
    val cover: String = "",
    /** Its page on Deezer. */
    val url: String = "",
) {
    val music: Music get() = Music(true, title, artist, cover = cover, url = url)
}

/** [albums] has the newest first. [due]: some of the artists are to be looked up. [error]: why some couldn't be just now. */
data class NewAlbums(val albums: List<NewAlbum> = emptyList(), val due: Boolean = false, val error: String = "")

/**
 * New albums by the favourite artists that aren't in the library, for a section of Home. They come
 * from Deezer, which is sent the artists' names and nothing else, and only once the user has turned it
 * on ([SettingsStore.newMusic]). Each artist is looked up about once a day; what was found is kept in
 * [file]. (core/src/newmusic.rs has the same for Windows.)
 */
class NewMusic(private val settings: SettingsStore, private val links: Links, private val library: Library, private val file: File, private val now: () -> Long = System::currentTimeMillis) {
    /** What's known of an artist, and when that was asked. */
    @Serializable
    private data class Known(val at: Long, val albums: List<NewAlbum>)

    private fun read(): Map<String, Known> = try {
        json.decodeFromString(file.readText())
    } catch (e: IOException) {
        emptyMap()
    } catch (e: IllegalArgumentException) {
        emptyMap()
    }

    /**
     * New albums by [artists] that the library doesn't have, as far as that's known. [look]: first asks
     * Deezer about the artists it wasn't asked about lately. Turned off, nothing is asked and what was
     * kept goes.
     */
    @Synchronized
    fun by(artists: List<String>, look: Boolean): NewAlbums {
        if (!settings.newMusic) return forget()
        val time = now()
        val since = LocalDate.ofEpochDay(time / DAY - NEW_FOR).toString()
        val known = read().toMutableMap()
        // (a time ahead of now: the clock was wrong then)
        fun due(a: String) = !nobody(a) && known[a].let { it == null || it.at > time || time - it.at > AGAIN }
        var error = ""
        if (look && artists.any(::due)) {
            val here = library.savedAlbums() ?: library.refreshAlbums()
            var failed = 0
            for (a in artists.filter(::due)) {
                if (!settings.newMusic) return forget() // (turned off meanwhile)
                try {
                    known[a] = Known(time, newOnes(a, albumsOf(a, here.filter { it.artist == a }.map { plainTitle(it.title) }.toSet()), since))
                    failed = 0
                } catch (e: PlexException) {
                    error = e.message.orEmpty()
                    if (++failed == 2) break // not reached, most likely: the rest next time
                }
            }
            known.keys.retainAll(artists.toSet())
            writeAtomic(file, json.encodeToString(known.toMap()))
        }
        val all = artists.mapNotNull { known[it] }.flatMap { it.albums }.filter { it.date >= since }.distinctBy { it.url.ifEmpty { it.music.wishId } }
        val new = if (all.isEmpty()) all else all.zip(links.have(all.map { it.music })).filter { !it.second.there }.map { it.first }
        return NewAlbums(new.sortedWith(compareByDescending(NewAlbum::date).thenBy { it.title }), artists.any(::due), error)
    }

    private fun forget() = NewAlbums().also { file.delete() }

    /**
     * The artist's albums on Deezer. Of several with the same name, the one with an album the library
     * has ([owned]: plain titles); with none that has, only a name nobody shares is sure enough.
     */
    private fun albumsOf(name: String, owned: Set<String>): List<JsonElement> {
        val key = credits(name).first()
        val same = links.deezer("search/artist", "q" to name, "limit" to "25")["data"].items
            .filter { credits(it["name"].text).firstOrNull() == key }.sortedByDescending { it["nb_fan"].long }
        for (a in same.take(4)) {
            val all = ArrayList<JsonElement>()
            for (page in 0 until PAGES) {
                val got = links.deezer("artist/${a["id"].long}/albums", "limit" to "100", "index" to "${page * 100}")["data"].items
                all += got
                if (got.size < 100) break
            }
            if (same.size == 1 || all.any { plainTitle(it["title"].text) in owned }) return all
        }
        return emptyList()
    }

    /** The albums and EPs among these that came out since then, each once (not its clean or deluxe copy too). */
    private fun newOnes(name: String, all: List<JsonElement>, since: String): List<NewAlbum> =
        all.filter { it["record_type"].text in listOf("album", "ep") && it["title"].text.isNotEmpty() && it["release_date"].text.let { d -> d.length == 10 && d >= since } }
            // (the one with the most listeners stands for its copies)
            .sortedByDescending { it["fans"].long }
            .distinctBy { plainTitle(it["title"].text) to version(it["title"].text) }
            .map { NewAlbum(it["title"].text, name, it["release_date"].text, web(it["cover_medium"].text), web(it["link"].text)) }

    private companion object {
        const val DAY = 86_400_000L
        const val AGAIN = 20 * 3_600_000L

        /** How many days an album is new. */
        const val NEW_FOR = 365L

        /** The most pages of an artist's albums read, 100 each. */
        const val PAGES = 5

        /** A name that isn't one artist's. */
        fun nobody(name: String) = name.isBlank() || name.lowercase().filter { it.isLetterOrDigit() } in listOf("variousartists", "various", "unknownartist")
    }
}
