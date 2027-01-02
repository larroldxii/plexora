package com.plexora.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import java.io.IOException

/** What played last on one of the user's devices: [queue] is null when it's played out or was cleared. */
data class LeftOff(
    val device: String,
    /** "phone", "tablet" or "computer". */
    val kind: String,
    /** What the user called the device, if anything. */
    val name: String,
    /** When it last played, in seconds. */
    val at: Long,
    val playing: Boolean = false,
    val queue: Left? = null,
) {
    /** The device, as it's spoken of. */
    val from: String get() = name.ifEmpty { if (kind == "computer") "your computer" else if (kind == "tablet") "your tablet" else "your other phone" }

    /** The queue by its songs' keys, in the order they play. [order]: while shuffled, the places in it in the order from before. */
    data class Left(val songs: List<String>, val index: Int, val positionMs: Long, val repeat: Repeat, val order: List<Int>? = null, val from: String = "") {
        /** Without the songs that [there] doesn't have. Null when the one that's on and all after it are gone. */
        fun having(there: Set<String>): Left? {
            val kept = songs.indices.filter { songs[it] in there }
            val on = kept.indexOfFirst { it >= index }
            if (on < 0) return null
            val place = kept.withIndex().associate { (i, was) -> was to i }
            return copy(songs = kept.map(songs::get), index = on, positionMs = if (kept[on] == index) positionMs else 0, order = order?.mapNotNull(place::get))
        }
    }
}

/**
 * Carrying on from another device: what plays is kept in the user's Plex account ([PlexBox]), the
 * one thing played last, on whichever device. The Windows app does the same (carryNow and carryRead
 * in ui/js/13-settings.js, where what's kept is described).
 */
class CarryOn(plex: PlexClient, private val file: File, private val kind: String, private val name: () -> String, private val now: () -> Long = System::currentTimeMillis) {
    @Serializable
    private data class State(
        val on: Boolean = true,
        val id: String = newId(),
        /** When music last played here (s), and whether Plex hasn't been told yet. */
        val at: Long = 0,
        val unsent: Boolean = false,
        /** What was turned down (when it had played), and until when nothing is offered. */
        val no: Long = 0,
        val until: Long = 0,
    )

    private var state = try {
        json.decodeFromString<State>(file.readText())
    } catch (e: IOException) {
        State().also(::write)
    } catch (e: IllegalArgumentException) {
        State().also(::write)
    }
    private val box = PlexBox(plex, BOX)
    private var seen = 0L

    val on: Boolean @Synchronized get() = state.on

    /** Music played here that Plex hasn't been told of. */
    val unsent: Boolean @Synchronized get() = state.on && state.unsent

    private fun write(s: State) {
        try {
            writeAtomic(file, json.encodeToString(State.serializer(), s))
        } catch (e: IOException) {
            // Out of space, say: this time only, then.
        }
    }

    @Synchronized
    private fun keep(change: (State) -> State) {
        state = change(state).also(::write)
    }

    /** Music plays here, or has just stopped. */
    @Synchronized
    fun played() = keep { it.copy(at = maxOf(now() / 1000, seen + 1), unsent = true) }

    /** Tells Plex what was [played] here. */
    fun send(queue: Queue, positionMs: Long, playing: Boolean, over: Boolean) {
        val s = synchronized(this) { state }
        if (!s.on || !s.unsent) return
        val left = if (over) null else left(queue, positionMs)
        if (left == null && !over) return
        val text = pack(LeftOff(s.id, kind, name().trim(), s.at, playing && !over, left))
        box.write(box.find()?.first, text)
        synchronized(this) { if (state.at == s.at) keep { it.copy(unsent = false) } }
    }

    private fun read(): LeftOff? = box.read()?.let(::unpack)?.also { if (it.device != state.id) synchronized(this) { seen = maxOf(seen, it.at) } }

    /** What another device played since this one did, unless that was turned down. */
    fun offer(): LeftOff? {
        if (!on) return null
        val o = read() ?: return null
        val s = synchronized(this) { state }
        val at = now() / 1000
        return o.takeIf { it.device != s.id && it.at > s.at && it.queue != null && at - it.at <= OLD && it.at > s.no && at >= s.until }
    }

    /** [o] as it is by now: it may have played on since it was offered. */
    fun latest(o: LeftOff): LeftOff = try {
        read()?.takeIf { it.device == o.device && it.queue != null }
    } catch (e: IOException) {
        null
    } ?: o

    /** Not this, and nothing else for an hour. */
    fun turnDown(o: LeftOff) = keep { it.copy(no = o.at, until = now() / 1000 + 3600) }

    /** Turns it on or off on this device. What's kept goes too when it's from here. */
    fun turn(on: Boolean) {
        keep { it.copy(on = on) }
        if (!on && read()?.device == state.id) box.end()
    }

    internal companion object {
        val BOX = PlexBox.What(
            "Plexora Queue", "plexora-queue:1:",
            "Keeps what you played last in Plexora, to carry on with it on another device. You can turn that off in Plexora's settings.", "queue",
        )

        /** How many songs are kept, and how many of those may have played in a queue that's longer. */
        const val MOST = 2000
        const val BEFORE = 200
        private const val OLD = 30 * 86_400L

        fun left(q: Queue, positionMs: Long): LeftOff.Left? {
            if (q.current == null) return null
            val from = if (q.items.size > MOST) (q.index - BEFORE).coerceIn(0, q.items.size - MOST) else 0
            val items = q.items.drop(from).take(MOST)
            val place = items.withIndex().associate { (i, it) -> it.id to i }
            return LeftOff.Left(items.map { it.track.key }, q.index - from, positionMs, q.repeat, q.unshuffled?.mapNotNull(place::get), q.from)
        }

        fun pack(o: LeftOff): String = JsonObject(buildMap {
            put("v", JsonPrimitive(1))
            put("id", JsonPrimitive(o.device))
            put("by", JsonPrimitive(o.kind))
            if (o.name.isNotEmpty()) put("name", JsonPrimitive(o.name))
            put("t", JsonPrimitive(o.at))
            if (o.playing) put("on", JsonPrimitive(1))
            val q = o.queue ?: return@buildMap put("over", JsonPrimitive(1)).let { }
            put("q", JsonArray(q.songs.map { k -> k.toLongOrNull()?.let(::JsonPrimitive) ?: JsonPrimitive(k) }))
            put("i", JsonPrimitive(q.index))
            put("p", JsonPrimitive(q.positionMs))
            put("r", JsonPrimitive(q.repeat.name.lowercase()))
            q.order?.let { u -> put("u", JsonArray(u.map(::JsonPrimitive))) }
            if (q.from.isNotEmpty()) put("f", JsonPrimitive(q.from))
        }).toString()

        /** Null when this version can't read it. */
        fun unpack(text: String): LeftOff? {
            val v: JsonElement = try {
                json.parseToJsonElement(text)
            } catch (e: IllegalArgumentException) {
                return null
            }
            if (v["v"].long != 1L || v["id"].text.isEmpty() || v["t"].long <= 0) return null
            val songs = v["q"].items.map { it.text }
            val on = v["i"].long.toInt()
            val left = if (v["over"].flag) null else {
                if (on !in songs.indices) return null
                val order = v["u"].items.map { it.long.toInt() }.takeIf { it.size == songs.size && it.toSet() == songs.indices.toSet() }
                LeftOff.Left(songs, on, v["p"].long, Repeat.entries.find { it.name.lowercase() == v["r"].text } ?: Repeat.OFF, order, v["f"].text)
            }
            return LeftOff(v["id"].text, v["by"].text, v["name"].text, v["t"].long, v["on"].flag, left)
        }
    }
}
