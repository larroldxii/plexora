package com.plexora.core

import kotlin.random.Random

/** Finds songs in the whole library that mix well with some (mix_near in core/src/listening.rs, and mix_fits in its mix.rs). */
class MixFinder(private val plex: PlexClient, private val library: Library, private val songsLike: SongsLike, private val known: MixFactsStore, private val random: Random = Random) {
    /** Songs that may mix well with others, to be listened to. [alike]: they sound like them, by Plex's sonic analysis. */
    class Near(val songs: List<Track>, val alike: Boolean)

    fun facts(key: String): MixFacts? = known.of(key)

    /**
     * Which songs to listen to: those that sound most like [keys], the closest first. When Plex hasn't
     * analysed them, others by the artist and of the genre.
     */
    fun near(keys: List<String>): Near {
        val seeds = if (keys.size > SEEDS) keys.shuffled(random).take(SEEDS) else keys
        if (seeds.isEmpty()) return Near(emptyList(), false)
        val lists = seeds.map { k ->
            try {
                plex.get("/library/metadata/$k/nearest", "limit" to "${SIZE / seeds.size}", "maxDistance" to "0.5").metadata
            } catch (e: NoServerException) {
                throw e
            } catch (e: PlexException) {
                emptyList()
            }
        }
        val had = keys.toHashSet()
        val near = ArrayList<String>()
        for (i in 0 until lists.maxOf { it.size }) for (t in lists.mapNotNull { it.getOrNull(i) }) {
            val key = t["ratingKey"].text
            val r = t["userRating"].number ?: 0.0
            if (key.isNotEmpty() && !(r > 0 && r < 5) && had.add(key)) near += key
        }
        // (Plex's lists of songs that sound alike leave out what's needed to play them)
        if (near.isNotEmpty()) return Near(songs(near), true)
        return Near(songsLike.of(seeds[0]).songs.filter { had.add(it.key) }, false)
    }

    /** The songs listened to so far that go well after one of [seeds], the best first, without those in [not]. */
    fun fits(seeds: List<String>, alike: Set<String>, not: Set<String>): List<MixFit> {
        val all = known.all()
        val from = seeds.mapNotNull { k -> all[k]?.let { k to it } }.toMap()
        return mixFits(from, all - from.keys - seeds.toSet() - not, alike)
    }

    /** Those of these songs that can be played. */
    fun songs(keys: List<String>): List<Track> = library.songs(keys).filter { it.part.isNotEmpty() }

    private companion object {
        /** How many songs to listen to at most, and around how many of a playlist's they're looked for. */
        const val SIZE = 200
        const val SEEDS = 8
    }
}
