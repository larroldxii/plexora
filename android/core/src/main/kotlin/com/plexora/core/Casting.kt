package com.plexora.core

import com.plexora.core.PlexClient.PlayState
import java.io.IOException
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

/** Something else that can play the music: a Plex player on the account, or a speaker on the home network. */
data class CastTarget(
    val id: String,
    val name: String,
    /** "Plexamp", "WiiM Pro Receiver", "Google Nest Mini"… */
    val product: String,
    /** Where it answers, home addresses first. */
    val uris: List<String>,
    /** It's a TV, or something else with a screen, that isn't a Plex player. */
    val screen: Boolean = false,
) {
    /** On the home network, and not a Plex player. */
    val isSpeaker: Boolean get() = id.startsWith(SPEAKER) || isGoogle
    val isGoogle: Boolean get() = id.startsWith(GOOGLE)

    internal companion object {
        const val SPEAKER = "upnp:"
        const val GOOGLE = "cast:"
    }
}

/** What something that's cast to says it's doing. */
data class Said(
    val state: PlayState,
    /** The song, by its id in the queue; null when it isn't one of ours. */
    val item: Long?,
    val positionMs: Long,
    /** 0 to 100, when it says. */
    val volume: Int? = null,
    /** Its queue, when something else has changed it. */
    val queue: Adopted? = null,
    /** Shuffle there, from a Plexora: its queue is still in the order it had, for this side to shuffle. */
    val shuffled: Boolean? = null,
    val repeat: Repeat? = null,
)

/** A player's own queue: its songs, with their ids in ours where they have one. [sent]: all it was given. */
data class Adopted(val songs: List<Pair<Long?, Track>>, val on: Int, val sent: Set<Long>)

/** Something else has started to play on what was cast to. */
class TakenOverException : IOException("It plays something else now.")

/**
 * Plays the queue on something else. Its calls block, and come from one thread at a time, but for
 * [look]. Songs are told apart by their id in the queue.
 */
interface CastLink {
    val target: CastTarget

    /** This device has to stay awake to walk it through the queue, and to tell Plex what plays. */
    val led: Boolean

    fun play(items: List<QueueItem>, index: Int, positionMs: Long, repeat: Repeat)

    /** Whether the songs of the next [play] or [update] are shuffled: they come in the order to play either way. */
    fun shuffled(on: Boolean) {}

    /** The songs around the one playing have changed, or it's on to another one of them. */
    fun update(items: List<QueueItem>, index: Int, repeat: Repeat)

    fun skipTo(items: List<QueueItem>, index: Int, repeat: Repeat)
    fun resume()
    fun pause()
    fun stop()
    fun seek(ms: Long)
    fun volume(percent: Int)

    /** What it's doing now. Some wait to answer until there's news. */
    fun look(): Said

    /** Whether it was sent Plex's MP3 of this song (by its id in the queue) and not the file itself; null when that isn't known. */
    fun converted(id: Long): Boolean? = null

    /** The ids that the songs of its own queue ([Said.queue]) have been given here. */
    fun named(ids: List<Long>) {}
}

/** Finds what the music can be played on, and connects to it. */
class Casting(private val plex: PlexClient, private val speakers: Speakers = Speakers(plex)) {
    /** Both kinds, only those that answer from here. Speakers are still listed when plex.tv can't be asked. */
    fun targets(): List<CastTarget> {
        val pool = Executors.newCachedThreadPool()
        try {
            val near = pool.submit(Callable { speakers.find() })
            val players = try {
                players()
            } catch (e: IOException) {
                if (near.get().isEmpty()) throw e
                emptyList()
            }
            // Plex keeps listing players that are off or on another network, and what it says of whether
            // they're on is often old, so each is asked, at all its addresses at once.
            val asked = players.map { t -> t.uris.map { at -> pool.submit(Callable { plex.playerAnswers(at, t.id) }) } }
            return players.filterIndexed { i, _ -> asked[i].any { it.get() } } + near.get()
        } finally {
            pool.shutdown()
        }
    }

    private fun players(): List<CastTarget> {
        val s = plex.settings.plex
        return plex.resources()
            .filter { r -> r["provides"].text.split(',').any { it.trim() == "player" } }
            .map { r ->
                val at = r["connections"].items.filter { !it["relay"].flag && it["uri"].text.startsWith("http") }.sortedBy { !it["local"].flag }
                CastTarget(r["clientIdentifier"].text, r["name"].text, r["product"].text, at.map { cleanUrl(it["uri"].text) }.distinct())
            }
            .filter { it.id.isNotEmpty() && it.id != s.clientId && it.id != s.playerClientId }
            .sortedBy { it.name.lowercase() }
    }

    fun open(t: CastTarget): CastLink {
        if (t.isSpeaker) return speakers.open(t)
        if (t.uris.isEmpty()) throw PlexException("${t.name} hasn't told Plex where it can be reached. Is it on, and signed in to your Plex account?")
        val at = t.uris.firstOrNull { plex.playerAnswers(it, t.id) } ?: throw PlexException("${t.name} isn't answering. Is it on, and on the same network?")
        return PlexPlayer(plex, t, at)
    }
}

/**
 * A Plex player (Plexamp, Plexora on a computer, a Plex app on a TV), driven the way Plexamp's cast
 * button does. The songs go over as a play queue on the server, so it plays through them by itself.
 */
internal class PlexPlayer(private val plex: PlexClient, override val target: CastTarget, private val at: String) : CastLink {
    override val led = false

    /** A song in the play queue on the server: Plex's number for it there, and ours. */
    private data class Entry(val item: String, val id: Long?, val track: Track)

    private val commands = AtomicLong()
    private var queue = ""
    private var version = 0L
    private var entries = emptyList<Entry>()
    private val sent = HashSet<Long>()
    private var repeat = Repeat.OFF

    /** Whether the songs are shuffled, and what it has been told of that. */
    private var shuffled = false
    private var toldShuffled = false

    private fun ask(path: String, vararg query: Pair<String, String>, seconds: Long = 8): String = try {
        plex.askPlayer(at + path, query.toList() + ("commandID" to "${commands.incrementAndGet()}"), target.id, seconds)
    } catch (e: PlexException) {
        throw PlexException("${target.name} didn't take that. ${e.message}", e)
    } catch (e: IOException) {
        throw PlexException("Can't reach ${target.name}", e)
    }

    private fun tell(command: String, vararg query: Pair<String, String>) {
        ask("/player/playback/$command", *query, "type" to "music")
    }

    private fun uri(songs: List<QueueItem>) =
        "server://${plex.machineId()}/com.plexapp.plugins.library/library/metadata/${songs.joinToString(",") { it.track.key }}"

    @Synchronized
    override fun shuffled(on: Boolean) {
        shuffled = on
    }

    /** Has it read its queue again. ("shuffled" only lights the button of a Plexora: "shuffle" would have it shuffle them again.) */
    private fun refresh() {
        tell("refreshPlayQueue", "playQueueID" to queue, "shuffled" to if (shuffled) "1" else "0")
        toldShuffled = shuffled
    }

    /** The songs it's to have: the one playing and what follows. */
    private fun ahead(items: List<QueueItem>, index: Int, repeat: Repeat): List<QueueItem> =
        (items.drop(index) + if (repeat == Repeat.ALL) items.take(index) else emptyList()).take(AHEAD)

    /** Reads the play queue. Songs of [added], in their order, are the ones not known yet. */
    private fun read(id: String, added: List<QueueItem> = emptyList()) {
        val v = plex.get("/playQueues/$id", "own" to "1", "window" to "${AHEAD * 4}")["MediaContainer"]
        val known = entries.associateBy { it.item }
        val new = added.toMutableList()
        entries = v["Metadata"].items.map { m ->
            val item = m["playQueueItemID"].text
            known[item] ?: Entry(item, new.firstOrNull { it.track.key == m["ratingKey"].text }?.also(new::remove)?.id, track(m))
        }
        entries.mapNotNullTo(sent) { it.id }
        queue = id
        version = v["playQueueVersion"].long
    }

    @Synchronized
    override fun play(items: List<QueueItem>, index: Int, positionMs: Long, repeat: Repeat) {
        val songs = ahead(items, index, repeat)
        val first = songs.first().track.key
        val made = plex.call(
            "POST", "/playQueues", "type" to "audio", "uri" to uri(songs), "key" to "/library/metadata/$first", "shuffle" to "0",
            "repeat" to number(repeat), "continuous" to "0", "includeChapters" to "0", "includeRelated" to "0", "own" to "1",
        )["MediaContainer"]["playQueueID"].text
        if (made.isEmpty()) throw PlexException("Plex didn't make a play queue of those songs.")
        entries = emptyList()
        sent.clear()
        read(made, songs)
        this.repeat = repeat
        val server = java.net.URI(plex.settings.plex.base)
        ask(
            "/player/playback/playMedia", "key" to "/library/metadata/$first", "offset" to "$positionMs", "machineIdentifier" to plex.machineId(),
            "protocol" to server.scheme, "address" to server.host, "port" to "${if (server.port > 0) server.port else if (server.scheme == "https") 443 else 80}",
            "token" to plex.settings.plex.accessToken, "containerKey" to "/playQueues/$made?own=1&window=200",
            "providerIdentifier" to "com.plexapp.plugins.library", "shuffle" to "0", "shuffled" to if (shuffled) "1" else "0",
            "repeat" to number(repeat), "type" to "music", seconds = 15,
        )
        toldShuffled = shuffled
    }

    @Synchronized
    override fun update(items: List<QueueItem>, index: Int, repeat: Repeat) {
        if (repeat != this.repeat) {
            tell("setParameters", "repeat" to number(repeat))
            this.repeat = repeat
        }
        val now = entries.indexOfLast { it.id == items[index].id }
        if (now < 0) return
        val want = ahead(items, index, repeat).drop(1)
        val place = want.withIndex().associate { (i, it) -> it.id to i }
        val on = entries[now]
        var next = entries.drop(now + 1) + if (repeat == Repeat.ALL) entries.take(now) else emptyList()
        val same = next.size <= want.size && next.indices.all { next[it].id == want[it].id }
        // (more are sent once it's getting through what it has)
        if (same && (next.size == want.size || next.size >= AHEAD / 2)) {
            if (shuffled != toldShuffled) refresh()
            return
        }

        val stay = next.filter { it.id in place }
        val much = outOfOrder(stay.map { place.getValue(it.id!!) }).size > MOVES
        for (e in if (much) next else next - stay.toSet()) plex.call("DELETE", "/playQueues/$queue/items/${e.item}")
        next = if (much) emptyList() else stay
        val has = next.mapTo(HashSet()) { it.id }
        val missing = want.filter { it.id !in has }
        if (missing.isNotEmpty()) plex.call("PUT", "/playQueues/$queue", "uri" to uri(missing), "next" to "0")
        read(queue, missing)

        val from = entries.indexOfFirst { it.item == on.item }
        next = (entries.drop(from + 1) + if (repeat == Repeat.ALL) entries.take(from) else emptyList()).filter { it.id in place }
        val moving = outOfOrder(next.map { place.getValue(it.id!!) })
        var before = on.item
        for (e in next.sortedBy { place[it.id] }) {
            if (place[e.id] in moving) plex.call("PUT", "/playQueues/$queue/items/${e.item}/move", "after" to before)
            before = e.item
        }
        if (moving.isNotEmpty()) read(queue)
        refresh()
    }

    @Synchronized
    override fun skipTo(items: List<QueueItem>, index: Int, repeat: Repeat) {
        val e = entries.lastOrNull { it.id == items[index].id }
        if (e == null) play(items, index, 0, repeat)
        else tell("skipTo", "key" to "/library/metadata/${e.track.key}", "playQueueItemID" to e.item)
    }

    override fun resume() = tell("play")
    override fun pause() = tell("pause")
    override fun stop() = tell("stop")
    override fun seek(ms: Long) = tell("seekTo", "offset" to "$ms")
    override fun volume(percent: Int) = tell("setParameters", "volume" to "$percent")

    override fun look(): Said {
        val t = xmlTags(ask("/player/timeline/poll", "wait" to "1", seconds = 25), "Timeline").find { it("type") == "music" }
            ?: return Said(PlayState.STOPPED, null, 0)
        return heard(t)
    }

    @Synchronized
    private fun heard(t: (String) -> String): Said {
        val theirs = t("playQueueID").ifEmpty { t("containerKey").substringAfter("/playQueues/", "").takeWhile { it.isDigit() } }
        val key = t("ratingKey").ifEmpty { t("key").substringAfterLast('/') }
        val item = t("playQueueItemID")
        var changed: Adopted? = null
        if (theirs.isNotEmpty() && (theirs != queue || (t("playQueueVersion").toLongOrNull() ?: 0) > version)) {
            val before = entries
            read(theirs)
            if (entries.map { it.item } != before.map { it.item }) {
                val on = entries.indexOfFirst { if (item.isEmpty()) it.track.key == key else it.item == item }
                changed = Adopted(entries.map { it.id to it.track }, on.coerceAtLeast(0), sent.toSet())
            }
        }
        val e = entries.find { it.item == item && item.isNotEmpty() } ?: entries.find { it.track.key == key }
        return Said(
            PlayState.entries.find { it.id == t("state") } ?: PlayState.STOPPED, e?.id,
            t("time").toDoubleOrNull()?.toLong()?.coerceAtLeast(0) ?: 0,
            t("volume").toDoubleOrNull()?.toInt()?.coerceIn(0, 100), changed,
            if (target.product == PRODUCT) t("shuffle").ifEmpty { null }?.let { it == "1" } else null, repeatOf(t("repeat")),
        )
    }

    @Synchronized
    override fun named(ids: List<Long>) {
        if (ids.size == entries.size) entries = entries.zip(ids) { e, id -> e.copy(id = id) }
        sent += ids
    }

    private companion object {
        /** How many songs it's given at a time. */
        const val AHEAD = 100

        /** More than this out of place, and what's to come is sent anew. */
        const val MOVES = 20
    }
}

/** Of the numbers 0, 1, 2… in some other order: those that aren't in the longest run already in order. */
internal fun outOfOrder(order: List<Int>): Set<Int> {
    val length = IntArray(order.size) { 1 }
    val before = IntArray(order.size) { -1 }
    for (i in order.indices) for (j in 0 until i) if (order[j] < order[i] && length[j] + 1 > length[i]) {
        length[i] = length[j] + 1
        before[i] = j
    }
    val stay = HashSet<Int>()
    var i = length.indices.maxByOrNull { length[it] } ?: -1
    while (i >= 0) {
        stay += order[i]
        i = before[i]
    }
    return order.filterTo(HashSet()) { it !in stay }
}

/** Repeat as Plex numbers it. */
internal fun number(r: Repeat) = when (r) {
    Repeat.OFF -> "0"
    Repeat.ONE -> "1"
    Repeat.ALL -> "2"
}

internal fun repeatOf(number: String?): Repeat? = Repeat.entries.find { number(it) == number }
