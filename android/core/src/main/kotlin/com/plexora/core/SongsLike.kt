package com.plexora.core

import kotlinx.serialization.json.JsonElement
import kotlin.random.Random

/** A queue made from one song, which comes first. Not [alike]: Plex hasn't analysed how it sounds, so they share its artist and genre. */
data class Likes(val songs: List<Track>, val alike: Boolean)

/** "Play songs like this": the songs that sound most like one, the closest first (plex_songs_like in core/src/listening.rs). */
class SongsLike(private val plex: PlexClient, private val library: Library, private val random: Random = Random) {
    /** [not]: songs to do without. */
    fun of(key: String, not: Set<String> = emptySet()): Likes {
        val seed = plex.get("/library/metadata/$key").metadata.firstOrNull() ?: throw PlexException("Plex doesn't have that song any more.")
        val album = seed["parentRatingKey"].text
        val elsewhere = if (album.isEmpty()) emptyArray() else arrayOf("excludeParentID" to album)
        val near = orNone { plex.get("/library/metadata/$key/nearest", "limit" to "${150 + not.size.coerceAtMost(350)}", "maxDistance" to "0.5", *elsewhere).metadata }

        val picked = ArrayList<JsonElement>()
        val keys = HashSet(not).apply { add(key) }
        val names = hashSetOf(name(seed))
        val per = hashMapOf(artist(seed) to 1)
        fun add(from: List<JsonElement>, most: Int, upTo: Int = SIZE) {
            for (t in from) {
                if (picked.size >= upTo) return
                val k = t["ratingKey"].text
                val r = t["userRating"].number ?: 0.0
                val by = artist(t)
                // (not one rated low, nor another version of a song that's in already)
                if (k.isEmpty() || k in keys || r > 0 && r < 5 || name(t) in names || (per[by] ?: 0) >= most) continue
                keys += k
                names += name(t)
                per.merge(by, 1, Int::plus)
                picked += t
            }
        }
        // The closest first, though not in the same order every time.
        val close = near.withIndex().sortedBy { (i, _) -> i + random.nextInt(20) }.map { it.value }
        add(close, 3)
        // A small library: more by each artist rather than a short queue.
        if (picked.size < ENOUGH) add(close, 8)
        val alike = picked.isNotEmpty()
        if (picked.size < ENOUGH) {
            val artist = seed["grandparentRatingKey"].text
            val theirs = if (artist.isEmpty()) emptyList() else orNone { plex.get("/library/metadata/$artist/allLeaves").metadata }
            val genre = if (album.isEmpty()) "" else orNone { plex.get("/library/metadata/$album").metadata }.firstOrNull()["Genre"].items.firstOrNull()["id"].text
            val others = if (genre.isEmpty()) emptyList() else orNone {
                plex.get(
                    "/library/sections/${plex.section}/all", "album.genre" to genre,
                    "type" to "10", "sort" to "random", "X-Plex-Container-Start" to "0", "X-Plex-Container-Size" to "100",
                ).metadata
            }
            val had = picked.size
            add(theirs.shuffled(random), 8)
            add(others, 3, ENOUGH.coerceAtLeast(picked.size))
            val more = picked.drop(had).shuffled(random)
            while (picked.size > had) picked.removeAt(picked.lastIndex)
            picked += more
        }
        // Plex's lists of songs that sound alike leave out what's needed to play them.
        val songs = library.songs(listOf(key) + spread(seed, picked).map { it["ratingKey"].text }).filter { it.part.isNotEmpty() }
        if (songs.firstOrNull()?.key != key) throw PlexException("Plex can't play that song.")
        return Likes(songs, alike)
    }

    /** The same order, but for an artist's songs that would follow each other, where there are others to put between. */
    private fun spread(seed: JsonElement, songs: List<JsonElement>): List<JsonElement> {
        val left = songs.toMutableList()
        var last = artist(seed)
        return List(songs.size) {
            left.removeAt(left.indexOfFirst { artist(it) != last }.coerceAtLeast(0)).also { last = artist(it) }
        }
    }

    /** On a compilation, the song's own artist. */
    private fun artist(t: JsonElement): String {
        val by = t["grandparentTitle"].text
        return (if (by.equals("Various Artists", true)) t["originalTitle"].text.ifEmpty { by } else by).lowercase()
    }

    private fun name(t: JsonElement) = artist(t) to t["title"].text.lowercase()

    /** A server without sonic analysis has no such lists. */
    private fun orNone(read: () -> List<JsonElement>) = try {
        read()
    } catch (e: NoServerException) {
        throw e
    } catch (e: PlexException) {
        emptyList()
    }

    private companion object {
        const val SIZE = 49
        const val ENOUGH = 24
    }
}
