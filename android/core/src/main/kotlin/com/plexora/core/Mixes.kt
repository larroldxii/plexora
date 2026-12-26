package com.plexora.core

import kotlinx.serialization.Serializable
import java.io.File
import java.io.IOException
import kotlin.math.pow
import kotlin.random.Random

/** A mix of songs, named after the artist it's made around. */
@Serializable
data class Mix(
    val title: String,
    /** The other artists in it, most songs first. */
    val artists: String,
    val lead: String,
    /** The artist's photo, or an album's cover. */
    val thumb: String,
    val songs: List<String>,
)

/**
 * Up to three mixes a day, each around a few of the artists played most that share a genre: their
 * songs played most, among songs that sound like them, many of them hardly heard. Kept for the day.
 */
class Mixes(private val plex: PlexClient, private val library: Library, private val file: File, private val lately: () -> List<Heard> = { emptyList() }) {
    /** [leads]: the artists the last mixes were made around, newest first, so the next ones differ. */
    @Serializable
    private data class Kept(val owner: String = "", val day: Long = -1, val again: Int = 0, val mixes: List<Mix> = emptyList(), val leads: List<String> = emptyList())

    private var kept = try {
        json.decodeFromString<Kept>(file.readText())
    } catch (e: IOException) {
        Kept()
    } catch (e: IllegalArgumentException) {
        Kept()
    }

    /** The mixes of the [day] (days since 1970, here), made if they aren't yet, or anew when asked. */
    @Synchronized
    fun of(day: Long, anew: Boolean = false): List<Mix> {
        val was = kept.takeIf { it.owner == library.owner } ?: Kept(library.owner)
        if (was.day == day && !anew) return was.mixes
        val again = if (was.day == day) was.again + 1 else 0
        val mixes = make(Random(day * 31 + again * 977 + 7), was.leads)
        kept = Kept(was.owner, day, again, mixes, (mixes.map { it.lead } + was.leads).distinct().take(12))
        try {
            writeAtomic(file, json.encodeToString(Kept.serializer(), kept))
        } catch (e: IOException) {
            // (made again next time)
        }
        return mixes
    }

    private class Artist(val key: String, val name: String, val genre: String, val songs: List<Track>)

    private fun make(random: Random, lastLeads: List<String>): List<Mix> {
        val albums = library.savedAlbums() ?: library.refreshAlbums()
        val genreOfAlbum = albums.associate { it.key to it.genre }
        val byArtist = library.songs().filter { it.artistKey.isNotEmpty() }.groupBy { it.artistKey }
        val names = albums.associate { it.artistKey to it.artist }
        val genres = albums.filter { it.genre.isNotEmpty() }.groupBy { it.artistKey }
            .mapValues { (_, a) -> a.groupingBy { it.genre }.eachCount().maxBy { it.value }.key }

        // The artists played most: Plex's counts, and what was played here lately.
        val plays = HashMap<String, Int>()
        for ((k, songs) in byArtist) songs.sumOf { it.plays }.let { if (it > 0) plays[k] = it }
        for (h in lately()) if (h.track.artistKey in byArtist) plays.merge(h.track.artistKey, 1, Int::plus)
        var most = plays.entries.sortedByDescending { it.value }.map { it.key }
        if (most.size < 9) most = most + (byArtist.keys - most.toSet()).shuffled(random)
        // Drawn by chance, the more played the likelier; the last mixes' artists come last.
        val drawn = most.take(24).mapIndexed { i, k -> k to random.nextDouble().pow(1 + i * 0.12) }.sortedByDescending { it.second }.map { it.first }
        val resting = lastLeads.take((drawn.size - 3).coerceAtLeast(0))
        val order = (drawn - resting.toSet()) + resting.reversed().filter { it in drawn }
        val artists = order.map { k -> Artist(k, names[k] ?: byArtist.getValue(k)[0].artist, genres[k].orEmpty(), byArtist.getValue(k).sortedByDescending { it.plays }) }

        val used = HashSet<String>()
        val groups = ArrayList<List<Artist>>()
        for (a in artists) {
            if (a.key in used || groups.size == 3) continue
            var group = if (a.genre.isEmpty()) listOf(a) else artists.filter { it.key !in used && it.genre == a.genre }.sortedByDescending { it === a }.take(4)
            if (group.size < 2) group = listOf(a) + artists.filter { it !== a && it.key !in used && it.genre.isEmpty() }.take(2)
            group.forEach { used += it.key }
            groups += group
        }
        return groups.mapNotNull { mix(it, byArtist, genreOfAlbum, random) }
    }

    private fun mix(group: List<Artist>, byArtist: Map<String, List<Track>>, genreOfAlbum: Map<String, String>, random: Random): Mix? {
        val lead = group[0]
        val mine = ArrayDeque(group.flatMap { it.songs.take(12).shuffled(random).take(6) }.shuffled(random))
        val seeds = group.flatMap { it.songs.take(6).shuffled(random).take(2) }.map { it.key }
        val alike = ArrayDeque(library.similar(seeds, 12).shuffled(random))
        val picked = LinkedHashMap<String, Track>()
        fun add(t: Track?) = t?.let { picked.putIfAbsent(it.key, it) }
        // Mostly songs like theirs, with theirs in among them.
        while ((mine.isNotEmpty() || alike.isNotEmpty()) && picked.size < 50) {
            add(mine.removeFirstOrNull())
            add(alike.removeFirstOrNull())
            add(alike.removeFirstOrNull())
        }
        // Too few, as without sonic analysis: more of theirs, and others of their genre.
        if (picked.size < 25) {
            val keys = group.map { it.key }.toSet()
            val more = byArtist.values.flatten().filter { it.artistKey in keys || lead.genre.isNotEmpty() && genreOfAlbum[it.albumKey] == lead.genre }
            for (t in more.shuffled(random)) if (picked.size < 40) add(t)
        }
        if (picked.size < 8) return null
        val others = picked.values.filter { it.artistKey != lead.key }.groupingBy { it.artist }.eachCount().entries.sortedByDescending { it.value }.map { it.key }
        val photo = try {
            plex.get("/library/metadata/${lead.key}").metadata.firstOrNull()["thumb"].text
        } catch (e: PlexException) {
            ""
        }
        return Mix(
            "${lead.name} Mix", others.take(6).joinToString(", ").ifEmpty { lead.genre }, lead.key,
            photo.ifEmpty { lead.songs.firstOrNull { it.thumb.isNotEmpty() }?.thumb.orEmpty() }, picked.keys.toList(),
        )
    }
}
