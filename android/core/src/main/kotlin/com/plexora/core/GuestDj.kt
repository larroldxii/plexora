package com.plexora.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import java.io.File
import java.io.IOException
import kotlin.math.abs
import kotlin.random.Random

@Serializable
enum class DjMode(val title: String, val about: String) {
    TWIN("Sound-alike", "The song that sounds most like the one playing"),
    BRIDGE("Bridge", "A song that sounds halfway between this one and your next, to smooth the change"),
    ERA("Same era", "A song from the same few years that sounds like this one"),
    ARTIST("Same artist", "Another song by this artist, from a different album when there is one"),
    FAVORITES("Favourites", "One of your 4-star-and-up songs that sounds like this one"),
    REDISCOVER("Rediscover", "A song you rated well but haven't played in six months"),
}

/** The Guest DJ: which one, or null for off, and whether it adds a song after each of yours or every 2nd or 3rd. */
@Serializable
data class DjSettings(val mode: DjMode? = null, val every: Int = 1)

/** A DJ that adds songs of its own choosing between yours, picked by how they relate to what's playing. */
class GuestDj(private val plex: PlexClient, private val file: File, private val random: Random = Random) {
    @Volatile
    var settings: DjSettings = try {
        json.decodeFromString<DjSettings>(file.readText()).let { it.copy(every = it.every.coerceIn(1, 3)) }
    } catch (e: IOException) {
        DjSettings()
    } catch (e: IllegalArgumentException) {
        DjSettings()
    }
        private set

    fun save(s: DjSettings) {
        settings = s
        try {
            writeAtomic(file, json.encodeToString(DjSettings.serializer(), s))
        } catch (e: IOException) {
            // (used until the app closes)
        }
    }

    /** The song the DJ plays after [key], or null when it finds none. Never one of [avoid], or one rated low. */
    fun pick(mode: DjMode, key: String, next: String?, avoid: Set<String>): Track? {
        val seed = plex.get("/library/metadata/$key").metadata.firstOrNull() ?: return null
        val artist = seed["grandparentRatingKey"].text
        val album = seed["parentRatingKey"].text
        val year = seed["parentYear"].long
        val title = seed["title"].text.lowercase()

        fun rating(t: JsonElement) = t["userRating"].number ?: 0.0
        fun ok(t: JsonElement): Boolean {
            val k = t["ratingKey"].text
            val r = rating(t)
            // (nor another version of the same song)
            val same = t["grandparentRatingKey"].text == artist && t["title"].text.lowercase() == title
            return k.isNotEmpty() && k != key && k !in avoid && !(r > 0 && r < 5) && !same
        }
        // One of the first few, so that it doesn't always answer a song with the same one.
        fun oneOf(list: List<JsonElement>, first: Int = Int.MAX_VALUE) = list.filter(::ok).take(first).randomOrNull(random)
        fun nearest(limit: Int, distance: String): List<JsonElement> {
            val not = if (album.isEmpty()) emptyArray() else arrayOf("excludeParentID" to album)
            return orNone { plex.get("/library/metadata/$key/nearest", "limit" to "$limit", "maxDistance" to distance, *not).metadata }
        }
        fun twin() = oneOf(nearest(30, "0.35"), 3)
        fun any(vararg filters: Pair<String, String>) = orNone {
            plex.get(
                "/library/sections/${plex.section}/all", *filters,
                "type" to "10", "sort" to "random", "X-Plex-Container-Start" to "0", "X-Plex-Container-Size" to "40",
            ).metadata
        }

        val pick = when (mode) {
            DjMode.TWIN -> twin()
            DjMode.BRIDGE -> {
                val path = if (next == null || next == key) emptyList() else orNone {
                    plex.get("/library/sections/${plex.section}/computePath", "startID" to key, "endID" to next).metadata
                }
                val between = path.filter { ok(it) && it["ratingKey"].text != next }
                between.getOrNull(between.size / 2) ?: twin()
            }
            DjMode.ERA -> if (year <= 0) twin() else {
                oneOf(nearest(120, "0.5").filter { t -> t["parentYear"].long.let { it > 0 && abs(it - year) <= 3 } }, 5)
                    // (Plex's ">>" is "more than")
                    ?: oneOf(any("album.year>>" to "${year - 4}", "album.year<<" to "${year + 4}"))
            }
            DjMode.ARTIST -> {
                val all = if (artist.isEmpty()) emptyList() else orNone { plex.get("/library/metadata/$artist/allLeaves").metadata }
                oneOf(all.filter { it["parentRatingKey"].text != album }) ?: oneOf(all) ?: twin()
            }
            DjMode.FAVORITES ->
                oneOf(nearest(150, "0.6").filter { rating(it) >= 8 }, 5) ?: oneOf(any("userRating>>" to "7"))
            DjMode.REDISCOVER -> {
                val lately = System.currentTimeMillis() / 1000 - HALF_YEAR
                fun forgotten(t: JsonElement) = t["lastViewedAt"].long < lately
                oneOf(nearest(150, "0.6").filter { rating(it) >= 7 && forgotten(it) }, 5)
                    ?: oneOf(any("userRating>>" to "6", "lastViewedAt<<" to "-183d").filter(::forgotten))
            }
        } ?: return null
        // Plex's lists of songs that sound alike leave out what's needed to play them.
        val full = plex.get("/library/metadata/${pick["ratingKey"].text}").metadata.firstOrNull() ?: pick
        return track(full).takeIf { it.part.isNotEmpty() }
    }

    /** A server without sonic analysis has no such lists; the DJ does without. */
    private fun orNone(read: () -> List<JsonElement>) = try {
        read()
    } catch (e: NoServerException) {
        throw e
    } catch (e: PlexException) {
        emptyList()
    }

    private companion object {
        const val HALF_YEAR = 183L * 24 * 3600
    }
}
