package com.plexora.core

import kotlinx.serialization.Serializable
import kotlin.random.Random

@Serializable
enum class Repeat { OFF, ALL, ONE }

/** A song in the queue. [id] tells two of the same song apart. */
@Serializable
data class QueueItem(
    val id: Long,
    val track: Track,
    /** Put here by the Guest DJ. */
    val dj: Boolean = false,
)

/**
 * What plays: the songs, which one is on, shuffle and repeat. It never changes; each edit gives a
 * new queue. [items] is the order they play in. While shuffled, [unshuffled] remembers the ids in
 * the order they were in, to go back to.
 */
@Serializable
data class Queue(
    val items: List<QueueItem> = emptyList(),
    val index: Int = -1,
    val repeat: Repeat = Repeat.OFF,
    val unshuffled: List<Long>? = null,
    private val nextId: Long = 1,
    /** The playlist these songs were played from: its songs may be mixed into each other ([MixedLists]). */
    val from: String = "",
) {
    val current: QueueItem? get() = items.getOrNull(index)
    val shuffled: Boolean get() = unshuffled != null
    val upNext: List<QueueItem> get() = items.drop(index + 1)

    private fun number(tracks: List<Track>) = tracks.mapIndexed { i, t -> QueueItem(nextId + i, t) }

    /** Plays these songs from [start]; shuffled, it plays first (or any, when [start] is null). */
    fun play(tracks: List<Track>, start: Int? = 0, shuffle: Boolean = false, random: Random = Random, from: String = ""): Queue {
        if (tracks.isEmpty()) return copy(items = emptyList(), index = -1, unshuffled = null, from = "")
        val new = number(tracks)
        val first = (start ?: if (shuffle) random.nextInt(tracks.size) else 0).coerceIn(tracks.indices)
        val q = copy(items = new, index = first, unshuffled = null, nextId = nextId + new.size, from = from)
        return if (shuffle) q.shuffle(random) else q
    }

    /** A queue left on another device, with its [songs] in the order they play. */
    fun carried(songs: List<Track>, left: LeftOff.Left): Queue {
        val new = number(songs)
        return Queue(new, left.index, left.repeat, left.order?.map { new[it].id }, nextId + new.size, left.from)
    }

    /** The songs still to come (and those before) in any order, after the one playing. */
    fun shuffle(random: Random = Random): Queue {
        val now = current ?: return this
        return copy(items = listOf(now) + (items - now).shuffled(random), index = 0, unshuffled = unshuffled ?: items.map { it.id })
    }

    fun unshuffle(): Queue {
        val order = unshuffled ?: return this
        val place = order.withIndex().associate { (i, id) -> id to i }
        val back = items.sortedBy { place[it.id] ?: Int.MAX_VALUE }
        return copy(items = back, index = back.indexOfFirst { it.id == current?.id }, unshuffled = null)
    }

    /** Shuffled or not, as something else put it in the order it's in. */
    fun marked(shuffled: Boolean): Queue = if (shuffled == this.shuffled) this else copy(unshuffled = if (shuffled) items.map { it.id } else null)

    /** The song playing goes on, and these are all that's queued after it, unshuffled. */
    fun goOnWith(tracks: List<Track>): Queue {
        val now = current ?: return play(tracks)
        val new = number(tracks)
        return copy(items = listOf(now) + new, index = 0, unshuffled = null, nextId = nextId + new.size, from = "")
    }

    fun addNext(tracks: List<Track>): Queue = insert(tracks, index + 1)

    fun addLast(tracks: List<Track>): Queue = insert(tracks, items.size)

    private fun insert(tracks: List<Track>, at: Int): Queue {
        if (items.isEmpty()) return play(tracks)
        val new = number(tracks)
        val ids = new.map { it.id }
        // Out of shuffle, "next" songs stay after the one they were put after.
        val order = unshuffled?.let { o ->
            val p = if (at == items.size) o.size else o.indexOf(current?.id) + 1
            o.take(p) + ids + o.drop(p)
        }
        return copy(items = items.take(at) + new + items.drop(at), unshuffled = order, nextId = nextId + new.size)
    }

    /** Takes a song out. When it's the one playing, the one after it is on (or none is left). */
    fun remove(id: Long): Queue {
        val at = items.indexOfFirst { it.id == id }
        if (at < 0) return this
        val left = items - items[at]
        val i = if (at < index) index - 1 else index
        return copy(items = left, index = i.coerceAtMost(left.lastIndex), unshuffled = unshuffled?.minus(id))
    }

    /** Puts a song taken out of [was] back where it was. */
    fun putBack(was: Queue, id: Long): Queue {
        val at = was.items.indexOfFirst { it.id == id }
        if (at < 0 || items.isEmpty() || items.any { it.id == id }) return this
        val to = at.coerceAtMost(items.size)
        val order = unshuffled?.let { o -> o.toMutableList().apply { add((was.unshuffled?.indexOf(id) ?: -1).let { if (it < 0) o.size else it.coerceAtMost(o.size) }, id) } }
        return copy(items = items.toMutableList().apply { add(to, was.items[at]) }, index = if (to <= index) index + 1 else index, unshuffled = order)
    }

    fun move(from: Int, to: Int): Queue {
        if (from !in items.indices || to !in items.indices || from == to) return this
        val moved = items.toMutableList().apply { add(to, removeAt(from)) }
        return copy(items = moved, index = moved.indexOfFirst { it.id == current?.id })
    }

    fun clearUpNext(): Queue {
        val gone = upNext.mapTo(HashSet()) { it.id }
        return copy(items = items.take(index + 1), unshuffled = unshuffled?.filterNot { it in gone })
    }

    /**
     * The queue of a player that's cast to, after something else changed it. Songs that were never
     * sent there stay, around the ones that were.
     */
    fun adopt(theirs: Adopted): Queue {
        if (theirs.songs.isEmpty()) return this
        val mine = items.associateBy { it.id }
        var n = nextId
        val new = theirs.songs.map { (id, t) -> mine[id] ?: QueueItem(n++, t) }
        val kept = new.mapTo(HashSet()) { it.id }
        fun unsent(l: List<QueueItem>) = l.filter { it.id !in theirs.sent && it.id !in kept }
        val before = unsent(items.take(index.coerceAtLeast(0)))
        // (a queue with none of our songs is another one altogether)
        if (theirs.songs.none { it.first in mine }) return copy(items = new, index = theirs.on, unshuffled = null, nextId = n)
        val all = before + new + unsent(items.drop(index + 1))
        val order = unshuffled?.let { o -> o.filter { id -> all.any { it.id == id } } + all.map { it.id }.filter { it !in o } }
        return copy(items = all, index = before.size + theirs.on, unshuffled = order, nextId = n)
    }

    /** The DJ's song, after the one playing. */
    fun addFromDj(t: Track): Queue {
        val q = addNext(listOf(t))
        return q.copy(items = q.items.mapIndexed { i, it -> if (i == q.index + 1) it.copy(dj = true) else it })
    }

    /** Takes out the DJ's songs that haven't played yet. */
    fun withoutDj(): Queue = upNext.filter { it.dj }.fold(this) { q, i -> q.remove(i.id) }

    /** Back to the queue there [was] before this one. */
    fun backTo(was: Queue): Queue = was.copy(nextId = maxOf(nextId, was.nextId))

    fun jump(id: Long): Queue = items.indexOfFirst { it.id == id }.let { if (it < 0) this else copy(index = it) }

    /** Where the queue goes when the song ends ([ended]) or Next is pressed; null at its end. */
    fun next(ended: Boolean = false): Queue? = when {
        items.isEmpty() -> null
        ended && repeat == Repeat.ONE -> this
        index < items.lastIndex -> copy(index = index + 1)
        repeat == Repeat.ALL || repeat == Repeat.ONE -> copy(index = 0)
        else -> null
    }

    /** The next song that's [here], past any that aren't; null when there's none to come. */
    fun nextHere(here: (Track) -> Boolean): Queue? =
        ((index + 1..items.lastIndex) + if (repeat == Repeat.ALL) 0 until index else IntRange.EMPTY)
            .firstOrNull { here(items[it].track) }?.let { copy(index = it) }

    /** The last song before this one that's [here]. */
    fun previousHere(here: (Track) -> Boolean): Queue? =
        (index - 1 downTo 0).firstOrNull { here(items[it].track) }?.let { copy(index = it) }

    fun previous(): Queue = when {
        index > 0 -> copy(index = index - 1)
        repeat == Repeat.ALL && items.isNotEmpty() -> copy(index = items.lastIndex)
        else -> this
    }

    /** A song's new rating, wherever it is in the queue. */
    fun rated(key: String, rating: Int): Queue =
        copy(items = items.map { if (it.track.key == key) it.copy(track = it.track.copy(rating = rating)) else it })

    /** What Plex says about a song's sound when it's asked for that song alone. */
    fun detailed(t: Track): Queue = copy(items = items.map {
        val s = it.track
        if (s.key != t.key) it else it.copy(track = s.copy(sampleRate = t.sampleRate, bitDepth = if (t.bitDepth > 0) t.bitDepth else s.bitDepth, channels = if (t.channels > 0) t.channels else s.channels))
    })
}
