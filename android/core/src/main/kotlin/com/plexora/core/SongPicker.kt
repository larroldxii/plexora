package com.plexora.core

import java.text.Normalizer
import kotlin.random.Random

/**
 * Finds songs like [seed] for a playlist that's built song by song: one at a time, in no particular
 * order, none twice. For a playlist that's there already, [have] are its songs: more are found like all of
 * them, and none that's in it. (buildStart in ui/js/10-playlists.js has the same.)
 */
class SongPicker(private val songsLike: SongsLike, private val seed: Track, private val random: Random = Random, have: List<Track> = emptyList()) {
    private val seen = (have + seed).mapTo(HashSet()) { it.key }
    private val names = (have + seed).mapTo(HashSet(), ::name)
    private val added = ArrayList(have.shuffled(random) + seed)

    /** How many songs' likes are looked for together: several of a playlist's, or it would be all like one of them. */
    private val together = if (have.isEmpty()) 1 else 4

    /** The songs whose likes were looked for. */
    private val asked = HashSet<String>()
    private var pool = emptyList<Track>()

    /** Whether they sound alike by Plex's analysis; if not, they share an artist or genre. */
    var alike = true
        private set

    /** This one is in the playlist now, so songs like it do too. */
    fun added(t: Track) {
        added += t
    }

    /** The next song to try, or null when Plex has no more. */
    fun next(): Track? {
        if (pool.isEmpty()) refill()
        val t = pool.randomOrNull(random) ?: return null
        seen += t.key
        names += name(t)
        pool = pool.filter { it.key != t.key && name(it) !in names }
        return t
    }

    /** More like the ones added last, whose likes weren't looked for yet, or like the first one. */
    private fun refill() {
        val again = seed.key in asked
        val from = added.filter { it.key !in asked }.distinctBy { it.key }.asReversed().take(4 * together) + if (again) listOf(seed) else emptyList()
        for (some in from.chunked(together)) {
            val found = some.map { s -> songsLike.of(s.key, seen).also { asked += s.key } }
            pool = found.flatMap { it.songs.drop(1) }.distinctBy { it.key }.filter { it.key !in seen && name(it) !in names }
            alike = found.any { it.alike }
            if (pool.isNotEmpty()) return
        }
    }

    private fun name(t: Track) = Normalizer.normalize("${t.artist}|${t.title}", Normalizer.Form.NFD).replace(marks, "").lowercase()

    private companion object {
        val marks = Regex("\\p{M}+")
    }
}
