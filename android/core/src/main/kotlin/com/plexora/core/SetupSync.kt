package com.plexora.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import java.io.File
import java.io.IOException

/**
 * What's the same on all the user's devices when that's turned on: pins, favourites, colours, how
 * playlists are mixed, and moved lyrics. The layout, Home, the player's buttons and the sound stay
 * each device's own.
 */
data class DeviceSetup(
    val look: Look = Look(),
    /** The visualizers' colour, or null for the cover's. */
    val visualColor: String? = null,
    val pins: List<Pinned> = emptyList(),
    val favourites: Favourites = Favourites(),
    val colors: Map<String, String> = emptyMap(),
    val shifts: Map<String, Int> = emptyMap(),
    val mixed: MixedLists = MixedLists(),
) {
    /**
     * As single choices, under the names the Windows app gives them (setupNow in
     * ui/js/13-settings.js). What only this device has, a playlist with no songs yet, is left out.
     */
    internal fun choices(): Map<String, JsonElement> = buildMap {
        put("c:accent", JsonPrimitive(look.accent))
        put("c:base", JsonPrimitive(look.base))
        put("c:npColor", JsonPrimitive(look.npColor))
        put("c:plGlass", JsonPrimitive(look.plGlass))
        put("c:viz", JsonPrimitive(visualColor ?: "cover"))
        for (p in Look.PARTS) put("p:$p", JsonPrimitive(look.colors[p].orEmpty()))
        for ((k, v) in colors) put("a:$k", JsonPrimitive(v))
        for ((k, v) in shifts) put("s:$k", JsonPrimitive(v))
        for ((k, l) in mixed.lists) {
            if (isDraft(k)) continue
            if (l.on) put("m:$k", ONE)
            for ((pair, how) in l.own) put("m:$k:$pair", json.encodeToJsonElement(how))
        }
        val shared = pins.filterNot(::own)
        for (p in shared) put("n:${p.t}:${p.id}", JsonArray(listOf(p.name, p.sub, p.icon).map(::JsonPrimitive)))
        put("n", names(shared.map { "${it.t}:${it.id}" }))
        for ((k, l) in lists(favourites)) {
            val ids = l.filterNot(::isDraft)
            for (id in ids) put("f:$k:$id", ONE)
            put("f:$k", names(ids))
        }
    }

    /** This with the choices under [changed] as they are in [all]. */
    internal fun with(all: Map<String, SetupSync.Choice>, changed: Set<String>): DeviceSetup {
        fun hit(vararg starts: String) = changed.any { k -> starts.any(k::startsWith) }
        // What there is under a key, the newest first, by the rest of the key.
        fun under(start: String) = all.filter { (k, c) -> k.startsWith(start) && c.v != JsonNull }.entries
            .sortedWith(compareByDescending<Map.Entry<String, SetupSync.Choice>> { it.value.t }.thenBy { it.key }).associate { it.key.removePrefix(start) to it.value.v }
        fun order(k: String) = all[k]?.v.items.withIndex().associate { (i, id) -> id.text to i }
        var out = this
        if (hit("c:", "p:")) {
            val parts = look.colors.toMutableMap()
            for (p in Look.PARTS) all["p:$p"]?.let { parts[p] = it.v.text }
            val picked = LOOK.mapNotNull { k -> all["c:$k"]?.let { k to it.v } } + ("colors" to json.encodeToJsonElement(parts.toMap()))
            out = out.copy(look = Look.of(JsonObject(json.encodeToJsonElement(look) as JsonObject + picked)))
            all["c:viz"]?.v.text.let { if (it == "cover") out = out.copy(visualColor = null) else if (HEX.matches(it)) out = out.copy(visualColor = it) }
        }
        if (hit("a:")) out = out.copy(colors = under("a:").mapValues { it.value.text }.filterValues { it == "black" || HEX.matches(it) })
        if (hit("s:")) out = out.copy(shifts = under("s:").mapValues { it.value.number?.toInt() ?: 0 }.filterValues { it != 0 })
        if (hit("m:")) {
            val lists = mixed.lists.filterKeys(::isDraft).toMutableMap()
            for ((k, v) in under("m:")) {
                val list = k.substringBefore(':')
                val l = lists[list] ?: MixedLists.Mixed()
                lists[list] = if (':' !in k) l.copy(on = v.flag) else try {
                    l.copy(own = l.own + (k.substringAfter(':') to json.decodeFromJsonElement<MixAsk>(v)))
                } catch (e: IllegalArgumentException) {
                    continue // (one this app can't make yet)
                }
            }
            out = out.copy(mixed = MixedLists(lists))
        }
        if (hit("n")) {
            val at = order("n")
            val made = under("n:").filterValues { it is JsonArray }
            // (one that isn't in the kept order yet was pinned lately: first)
            val sorted = made.keys.sortedBy { at[it] ?: -1 }
            out = out.copy(pins = pins.filter(::own) + sorted.map { k -> made.getValue(k).let { v -> Pinned(k.substringBefore(':'), k.substringAfter(':'), v.at(0).text, v.at(1).text, v.at(2).text) } })
        }
        fun favourites(k: String, now: List<String>): List<String> {
            if (!hit("f:$k")) return now
            val at = order("f:$k")
            return under("f:$k:").keys.reversed().sortedBy { at[it] ?: Int.MAX_VALUE } + now.filter(::isDraft)
        }
        return out.copy(favourites = Favourites(favourites("pl", favourites.pl), favourites("ar", favourites.ar), favourites("al", favourites.al)))
    }

    private companion object {
        val ONE = JsonPrimitive(1)
        val LOOK = listOf("accent", "base", "npColor", "plGlass")
        val HEX = Regex("#[0-9a-f]{6}")

        fun isDraft(key: String) = key.startsWith("new-")
        fun own(p: Pinned) = p.t == "playlist" && isDraft(p.id)
        fun names(l: List<String>) = JsonArray(l.distinct().map(::JsonPrimitive))
        fun lists(f: Favourites) = listOf("pl" to f.pl, "ar" to f.ar, "al" to f.al)
    }
}

/**
 * Keeps [DeviceSetup] the same on the user's devices, in their Plex account ([PlexBox]), as single
 * choices, each with when it was made. A device finds what changed on it since it last looked, and
 * the newest choice counts for each. The Windows app does the same (setupSync in
 * ui/js/13-settings.js), and they share what's kept.
 */
class SetupSync(plex: PlexClient, private val file: File, private val server: () -> String, private val now: () -> Long = System::currentTimeMillis) {
    /** [v] (null for something taken away) was chosen at [t], in seconds. [here]: what this device makes of it, when that [differs]. */
    @Serializable
    data class Choice(val v: JsonElement = JsonNull, val t: Long = 0, val differs: Boolean = false, val here: JsonElement = JsonNull) {
        internal val shown: JsonElement get() = if (differs) here else v
    }

    /** [shared]: null when nothing was chosen here yet. */
    @Serializable
    data class State(
        val shared: Boolean? = null,
        val server: String = "",
        val choices: Map<String, Choice> = emptyMap(),
        /** When it was last brought together with the others' (ms), and why it couldn't be since. */
        val at: Long = 0,
        val error: String = "",
    )

    private val _state = MutableStateFlow(
        try {
            json.decodeFromString<State>(file.readText())
        } catch (e: IOException) {
            State()
        } catch (e: IllegalArgumentException) {
            State()
        },
    )
    val state: StateFlow<State> = _state
    private val box = PlexBox(plex, BOX)
    private val busy = Mutex()

    /** When it last tried (ms). */
    @Volatile
    var tried = 0L
        private set

    private suspend fun keep(s: State) {
        _state.value = s
        withContext(Dispatchers.IO) { writeAtomic(file, json.encodeToString(State.serializer(), s)) }
    }

    /** The others share their setup, and nothing was chosen here yet. */
    suspend fun offered(): Boolean = state.value.shared == null && withContext(Dispatchers.IO) { box.find() } != null

    /** Leaves this device's setup its own, also when it's asked to join in. */
    suspend fun unshare(everywhere: Boolean) = busy.withLock {
        if (everywhere) withContext(Dispatchers.IO) { box.end() }
        keep(State(shared = if (everywhere) null else false))
    }

    /** Notes what was changed here. False when nothing was. */
    suspend fun changed(here: () -> DeviceSetup): Boolean = busy.withLock {
        val s = state.value
        if (s.shared != true) return@withLock false
        val next = stamp(s.choices, here(), 0)
        if (next == s.choices) return@withLock false
        keep(s.copy(choices = next))
        true
    }

    enum class Went { DONE, ENDED, NOT_SHARED }

    /**
     * Puts this device's setup and the kept one together, and writes back what that makes. [create]
     * turns it on here. [here] and [use] are called where this is, one right after the other.
     */
    suspend fun sync(create: Boolean = false, here: () -> DeviceSetup, use: (DeviceSetup) -> Unit): Went = busy.withLock {
        val joins = state.value.shared != true
        if (joins && !create) return@withLock Went.NOT_SHARED
        tried = now()
        // Another server: its albums and playlists have other numbers.
        val on = server()
        if (!joins && on.isNotEmpty() && state.value.server.let { it.isNotEmpty() && it != on }) {
            keep(State())
            return@withLock Went.NOT_SHARED
        }
        try {
            val had = withContext(Dispatchers.IO) { box.find()?.let { it.first to BOX.unpack(it.second) } }
            if (had == null && !create) {
                keep(State())
                return@withLock Went.ENDED
            }
            val kept = had?.let {
                try {
                    json.parseToJsonElement(it.second) as? JsonObject
                } catch (e: IllegalArgumentException) {
                    null // (unreadable: this device's choices instead)
                }
            }
            if (kept["v"].long > 1) throw PlexException("Your setup was changed by a newer Plexora. Update this one.")
            val theirs = (kept["i"] as? JsonObject).orEmpty().mapNotNull { (k, e) -> e.at(1).number?.let { k to Choice(e.at(0) ?: JsonNull, it.toLong()) } }.toMap()
            val was = here()
            // (what's kept counts over what a device that joins in has)
            val mine = stamp(if (joins) emptyMap() else state.value.choices, was, if (joins && kept != null) 1 else 0)
            val (all, news) = merge(mine, theirs)
            var next = all
            if (news.isNotEmpty()) {
                val with = was.with(all, news)
                if (with != was) use(with)
                val shown = with.choices()
                next = all.mapValues { (k, c) -> (shown[k] ?: JsonNull).let { if (it == c.v) Choice(c.v, c.t) else Choice(c.v, c.t, true, it) } }
            }
            if (!joins) keep(state.value.copy(choices = next))
            if (next.any { (k, c) -> c.t > (theirs[k]?.t ?: -1) }) withContext(Dispatchers.IO) { box.write(had?.first, pack(next)) }
            keep(State(true, on.ifEmpty { state.value.server }, next, now()))
            Went.DONE
        } catch (e: IOException) {
            if (!joins) keep(state.value.copy(error = e.message.orEmpty()))
            throw e
        }
    }

    /** [choices] with what has changed here, [at] a time or now. */
    private fun stamp(choices: Map<String, Choice>, here: DeviceSetup, at: Long): Map<String, Choice> {
        val shown = here.choices()
        val out = choices.toMutableMap()
        for (k in shown.keys + choices.keys) {
            val v = shown[k] ?: JsonNull
            if (v == (choices[k]?.shown ?: JsonNull)) continue
            // (in any case after what it was before: clocks differ)
            out[k] = Choice(v, if (at > 0) at else maxOf(now() / 1000, (choices[k]?.t ?: 0) + 1))
        }
        return out
    }

    /** Takes what's newer in [theirs], and gives the keys of the choices that this changed. */
    private fun merge(mine: Map<String, Choice>, theirs: Map<String, Choice>): Pair<Map<String, Choice>, Set<String>> {
        val out = mine.toMutableMap()
        val news = HashSet<String>()
        for ((k, c) in theirs) {
            val m = mine[k]
            if (m != null && m.t > c.t) continue
            if (m != null && m.v == c.v) out[k] = m.copy(t = c.t)
            else {
                out[k] = c
                news += k
            }
        }
        val old = now() / 1000 - GONE_FOR
        out.values.removeAll { it.v == JsonNull && it.t < old }
        return out to news
    }

    internal companion object {
        val BOX = PlexBox.What(
            "Plexora Setup", "plexora-setup:1:",
            "Keeps your pins, favourites, colours, mixes and lyrics timing the same in Plexora on all your devices. Deleting this playlist stops that.", "setup",
        )
        private const val GONE_FOR = 180 * 86_400L

        fun pack(all: Map<String, Choice>): String =
            JsonObject(linkedMapOf("v" to JsonPrimitive(1), "i" to JsonObject(all.toSortedMap().mapValues { (_, c) -> JsonArray(listOf(c.v, JsonPrimitive(c.t))) }))).toString()
    }
}
