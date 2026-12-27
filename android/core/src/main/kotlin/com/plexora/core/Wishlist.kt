package com.plexora.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.Base64
import java.util.zip.DataFormatException
import java.util.zip.Deflater
import java.util.zip.Inflater
import kotlin.math.roundToLong

/** A song or an album that's wished for. */
@Serializable
data class Wish(
    val isAlbum: Boolean,
    val title: String,
    val artist: String = "",
    val album: String = "",
    val seconds: Double = 0.0,
    val songs: Int = 0,
    val cover: String = "",
    val url: String = "",
    /** Its place in the list (ms). */
    val at: Long = 0,
    /** When it was last put on (ms). */
    val on: Long = 0,
    /** It was in the library when last looked. */
    val have: Boolean = false,
) {
    /** What makes two the same, on every device. */
    val id: String get() = wishId(isAlbum, title, artist)
    val music: Music get() = Music(isAlbum, title, artist, album, seconds, songs, cover, url)
}

private fun wishId(isAlbum: Boolean, title: String, artist: String) = listOf(if (isAlbum) "album" else "song", title, artist).joinToString("|") { it.trim().lowercase() }

val Music.wishId: String get() = wishId(isAlbum, title, artist)

@Serializable
data class WishState(
    val list: List<Wish> = emptyList(),
    /** Kept the same on all the user's devices: null when that wasn't chosen here yet. */
    val shared: Boolean? = null,
    /** Tell in a notification when something turns up. */
    val tell: Boolean = false,
    /** What was taken off, and when: it comes off the other devices as well. */
    val gone: Map<String, Long> = emptyMap(),
    /** The library's newest song when it was last looked through for these. */
    val mark: String = "",
) {
    operator fun contains(m: Music) = list.any { it.id == m.wishId }
}

/**
 * Songs and albums to get. It's kept on this device and, when that's turned on, the same on all the
 * user's devices: in their Plex account, as text in the description of a playlist named "Plexora
 * Wishlist" (a playlist needs a song, so it holds one). The format is the Tauri app's
 * (core/src/wishbox.rs and wishPack in ui/js/04-now-playing.js), and both can share a list.
 */
class Wishlist(private val plex: PlexClient, private val links: Links, private val library: Library, private val file: File, private val now: () -> Long = System::currentTimeMillis) {
    private val _state = MutableStateFlow(
        try {
            json.decodeFromString<WishState>(file.readText())
        } catch (e: IOException) {
            WishState()
        } catch (e: IllegalArgumentException) {
            WishState()
        },
    )
    val state: StateFlow<WishState> = _state

    /** Where the library has them, by id, as far as that's been looked up. */
    private val _owned = MutableStateFlow<Map<String, Owned>>(emptyMap())
    val owned: StateFlow<Map<String, Owned>> = _owned

    @Synchronized
    private fun change(f: (WishState) -> WishState): WishState {
        val next = f(_state.value)
        if (next != _state.value) {
            writeAtomic(file, json.encodeToString(WishState.serializer(), next))
            _state.value = next
        }
        return next
    }

    /** Puts these on the list, at the top. Returns how many weren't on it. */
    fun add(items: List<Music>): Int {
        var n = 0
        change { s ->
            val new = items.distinctBy { it.wishId }.filter { it !in s }.map {
                // (in any case after it was last taken off: clocks differ)
                Wish(it.isAlbum, it.title, it.artist, it.album, it.seconds, it.songs, it.cover, it.url, now(), maxOf(now(), (s.gone[it.wishId] ?: 0) + 1))
            }
            n = new.size
            s.copy(list = new + s.list)
        }
        return n
    }

    /** Takes these off and gives them, for [putBack]. */
    fun remove(ids: Set<String>): List<Wish> {
        var out = emptyList<Wish>()
        change { s ->
            val (off, stay) = s.list.partition { it.id in ids }
            out = off
            s.copy(list = stay, gone = if (s.shared == true) s.gone + off.associate { it.id to maxOf(now(), it.on + 1) } else s.gone)
        }
        return out
    }

    fun putBack(items: List<Wish>) {
        change { s ->
            val back = items.filter { i -> s.list.none { it.id == i.id } }.map { it.copy(on = maxOf(now(), (s.gone[it.id] ?: 0) + 1)) }
            s.copy(list = (s.list + back).sortedByDescending { it.at })
        }
    }

    /** Puts the Tauri app's list ([OldPage]) under this one's. */
    fun takeOver(old: WishState) {
        change { s -> s.copy(list = s.list + old.list.filter { o -> s.list.none { it.id == o.id } }, shared = s.shared ?: old.shared, tell = s.tell || old.tell, gone = old.gone + s.gone) }
    }

    fun tell(on: Boolean) {
        change { it.copy(tell = on) }
    }

    /** Looks for them in the library and gives the ones that have turned up since the last time. */
    fun check(): List<Wish> {
        val asked = _state.value.list
        if (asked.isEmpty()) return emptyList()
        val found = asked.map { it.id }.zip(links.have(asked.map { it.music })).toMap()
        _owned.value = found
        var new = emptyList<Wish>()
        change { s ->
            new = s.list.filter { !it.have && found[it.id]?.there == true }
            s.copy(list = s.list.map { w -> found[w.id]?.let { w.copy(have = it.there) } ?: w })
        }
        return new
    }

    /** The same, reading the library anew, when music was added to it since the last time. */
    fun checkNews(): List<Wish> {
        if (_state.value.list.all { it.have }) return emptyList()
        val mark = library.mark()
        if (mark == _state.value.mark) return emptyList()
        library.refreshAlbums()
        library.songs(refresh = true)
        return check().also { change { it.copy(mark = mark) } }
    }

    // ---------- the same list on all devices ----------

    private val syncing = Any()

    /** What the kept list and this one last were, so that nothing is written when nothing changed. */
    private var last = ""

    /** Whether this device's list has changed since it was last shared. */
    val toShare: Boolean get() = _state.value.let { it.shared == true && pack(it, false) != last && pack(it, true) != last }

    /** Starts keeping it the same everywhere. */
    fun share() {
        sync(create = true)
        change { it.copy(shared = true) }
    }

    /** This device keeps a list of its own again. [everywhere], the shared one is deleted. */
    fun unshare(everywhere: Boolean) = synchronized(syncing) {
        if (everywhere) box()?.let { plex.call("DELETE", "/playlists/${it.first}") }
        last = ""
        change { it.copy(shared = if (everywhere) null else false, gone = emptyMap()) }
        Unit
    }

    /** Another of the user's devices has turned it on, and nothing was chosen here yet: this one joins in. */
    fun join(): Boolean {
        if (_state.value.shared != null || box() == null) return false
        share()
        return true
    }

    /**
     * Puts this list and the kept one together, whichever was changed last counting for each thing on
     * it, and writes that back. False when it isn't shared any more: its playlist was deleted.
     */
    fun sync(create: Boolean = false): Boolean = synchronized(syncing) {
        if (_state.value.shared != true && !create) return true
        val had = box()
        if (had == null && !create) {
            unshare(everywhere = true)
            return false
        }
        val got = had?.let { unpack(it.second) }
        val kept = got?.let {
            try {
                json.parseToJsonElement(it) as? JsonObject
            } catch (e: IllegalArgumentException) {
                null // (unreadable: this device's list instead)
            }
        }
        if (kept["v"].long > 1) throw PlexException("Your Wishlist was changed by a newer Plexora. Update this one.")
        val merged = change { merge(it, kept) }
        val lean = kept["lean"].long == 1L
        var mine = pack(merged, lean)
        if (mine != got) {
            val key = had?.first ?: make()
            try {
                try {
                    write(key, mine)
                } catch (e: PlexException) {
                    if (lean || e is NoServerException) throw e
                    mine = pack(merged, true)
                    write(key, mine)
                }
            } catch (e: PlexException) {
                if (had == null) plex.call("DELETE", "/playlists/$key")
                throw e
            }
        }
        last = mine
        true
    }

    private fun merge(s: WishState, kept: JsonObject?): WishState {
        val time = now()
        val gone = HashMap(s.gone)
        (kept["g"] as? JsonObject)?.forEach { (id, at) -> if (at.long > (gone[id] ?: 0)) gone[id] = at.long }
        val mine = s.list.associateByTo(LinkedHashMap()) { it.id }
        fun web(u: String) = if (u.startsWith("https://") || u.startsWith("http://")) u else ""
        for (x in kept["w"].items) {
            fun t(i: Int) = x.at(i).text
            if (t(1).isEmpty()) continue
            val w = Wish(x.at(0).long == 1L, t(1), t(2), t(3), x.at(4).number ?: 0.0, x.at(5).long.toInt(), web(t(8)), web(t(9)), x.at(6).long.takeIf { it > 0 } ?: time, x.at(7).long)
            mine[w.id] = mine[w.id]?.let {
                it.copy(
                    on = maxOf(it.on, w.on), at = maxOf(it.at, w.at), cover = it.cover.ifEmpty { w.cover }, url = it.url.ifEmpty { w.url },
                    album = it.album.ifEmpty { w.album }, seconds = if (it.seconds > 0) it.seconds else w.seconds, songs = if (it.songs > 0) it.songs else w.songs,
                )
            } ?: w
        }
        for ((id, at) in gone.toMap()) {
            val w = mine[id]
            if (w != null && w.on > at) gone -= id else mine -= id
            if (at < time - GONE_FOR) gone -= id
        }
        return s.copy(list = mine.values.sortedByDescending { it.at }, gone = gone)
    }

    /** The playlist's key and description; the oldest, should there be two. */
    private fun box(): Pair<String, String>? {
        val v = plex.get("/playlists", "playlistType" to "audio")
        // An answer that isn't a list of playlists doesn't mean it's gone.
        if (v["MediaContainer"] !is JsonObject) throw PlexException("Plex didn't send its playlists.")
        return v.metadata.filter { isBox(it["title"].text, it["summary"].text) && it["ratingKey"].number != null }
            .minByOrNull { it["ratingKey"].long }?.let { it["ratingKey"].text to it["summary"].text }
    }

    private fun make(): String {
        val song = plex.get("/library/sections/${plex.section}/all", "type" to "10", "X-Plex-Container-Start" to "0", "X-Plex-Container-Size" to "1")
            .metadata.firstOrNull()["ratingKey"].text.ifEmpty { throw PlexException("Your Plex library has no songs yet.") }
        return Playlists(plex).create(TITLE, listOf(song))
    }

    /** Writes the description and checks that Plex kept all of it. */
    private fun write(key: String, list: String) {
        val text = "$INTRO $MARK${squeeze(list)}"
        plex.call("PUT", "/playlists/$key", "summary" to text)
        if (plex.get("/playlists/$key").metadata.firstOrNull()["summary"].text.trim() != text) throw PlexException("Plex didn't keep the whole Wishlist.")
    }

    internal companion object {
        const val TITLE = "Plexora Wishlist"
        private const val MARK = "plexora-wish:1:"
        private const val INTRO = "Keeps your Wishlist the same in Plexora on all your devices. Deleting this playlist stops that."
        private const val GONE_FOR = 180 * 86_400_000L
        private const val MOST = 4 * 1024 * 1024

        fun isBox(title: String, summary: String) = title == TITLE && MARK in summary

        /**
         * The list as it's kept, always written the same way so that two that match compare equal.
         * [lean] is without covers and links, for one too long to keep with them.
         */
        internal fun pack(s: WishState, lean: Boolean): String {
            val w = s.list.sortedBy { it.id }.map { x ->
                val all = listOf(
                    JsonPrimitive(if (x.isAlbum) 1 else 0), JsonPrimitive(x.title), JsonPrimitive(x.artist), JsonPrimitive(x.album),
                    JsonPrimitive(x.seconds.roundToLong()), JsonPrimitive(x.songs), JsonPrimitive(x.at), JsonPrimitive(if (x.on > 0) x.on else x.at),
                )
                JsonArray(if (lean) all else all + JsonPrimitive(x.cover) + JsonPrimitive(x.url))
            }
            val g = s.gone.toSortedMap().mapValues { JsonPrimitive(it.value) }
            return JsonObject(linkedMapOf("v" to JsonPrimitive(1), "lean" to JsonPrimitive(if (lean) 1 else 0), "w" to JsonArray(w), "g" to JsonObject(g))).toString()
        }

        internal fun squeeze(text: String): String {
            val d = Deflater(Deflater.BEST_COMPRESSION)
            d.setInput(text.toByteArray())
            d.finish()
            val out = ByteArrayOutputStream()
            val b = ByteArray(8192)
            while (!d.finished()) out.write(b, 0, d.deflate(b))
            d.end()
            return Base64.getUrlEncoder().withoutPadding().encodeToString(out.toByteArray())
        }

        internal fun unpack(summary: String): String {
            val i = Inflater()
            try {
                i.setInput(Base64.getUrlDecoder().decode(summary.substringAfter(MARK).trim()))
                val out = ByteArrayOutputStream()
                val b = ByteArray(8192)
                while (!i.finished() && out.size() < MOST) {
                    val n = i.inflate(b)
                    if (n == 0 && (i.needsInput() || i.needsDictionary())) break
                    out.write(b, 0, n)
                }
                return out.toByteArray().decodeToString()
            } catch (e: IllegalArgumentException) {
                throw PlexException("The kept Wishlist can't be read.", e)
            } catch (e: DataFormatException) {
                throw PlexException("The kept Wishlist can't be read.", e)
            } finally {
                i.end()
            }
        }
    }
}
