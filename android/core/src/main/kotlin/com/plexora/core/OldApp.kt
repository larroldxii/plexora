package com.plexora.core

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import java.net.URLDecoder

// What the Tauri app leaves on a phone when this one takes its place there. The settings are read as
// they are (Settings.kt) and the downloads are taken over (Downloads.takeOver). The rest is what its
// page kept for itself.

/** The Tauri page's own storage ("mh-…"), beside what a backup of it would have. */
class OldPage(
    val backup: Backup,
    /** Null when it never had a Wishlist. */
    val wishes: WishState?,
    /** The full-screen player shows the lyrics. */
    val lyrics: Boolean,
    /** The list under it ("" when none was picked). */
    val tab: String,
    val shareFirst: Service?,
    val drafts: List<Draft>,
    val searches: List<Searched>,
    /** How often each choice in the menus was picked. */
    val uses: Map<String, Int>,
    val played: List<Heard>,
    /** What was playing, and how far in (ms). */
    val queue: Pair<Queue, Long>?,
    /** The home network was asked about. */
    val homeNetworkAsked: Boolean,
) {
    companion object {
        private val TABS = listOf("queue", "lyrics", "related", "history")

        /** [kept] is the page's storage by name, and [plex] the server it was for. */
        fun read(kept: Map<String, String>, plex: PlexSettings): OldPage {
            fun of(key: String): JsonElement? = kept[key]?.let {
                try {
                    json.parseToJsonElement(it)
                } catch (e: IllegalArgumentException) {
                    null
                }
            }
            val backup = Backup.read(
                buildJsonObject {
                    put("app", JsonPrimitive("Plexora"))
                    put("backup", JsonPrimitive(1))
                    put("page", json.encodeToJsonElement(kept))
                }.toString(),
            )
            // Songs belong to the server they're from.
            fun here(e: JsonElement?) = e["server"].text.let { it.isNotEmpty() && cleanUrl(it) in listOf(plex.base, cleanUrl(plex.serverUrlBefore)) }
            return OldPage(
                backup,
                if (kept.keys.none { it.startsWith("mh-wish") }) null else WishState(
                    (of("mh-wish") as? JsonArray).orEmpty().mapNotNull(::wish).distinctBy { it.id },
                    shared = when (kept["mh-wish-sync"]) { "1" -> true; "0" -> false; else -> null },
                    tell = kept["mh-wish-tell"] == "1",
                    gone = (of("mh-wish-gone") as? JsonObject).orEmpty().mapValues { it.value.long }.filterValues { it > 0 },
                ),
                kept["mh-lyrics"] == "1",
                kept["mh-np-tab"].orEmpty().takeIf { it in TABS }.orEmpty(),
                Service.entries.find { it.name.equals(kept["mh-share-fav"], true) },
                of("mh-new-playlists").items.filter { it["key"].text.startsWith("new-") && it["title"].text.isNotEmpty() }.map { Draft(it["key"].text, it["title"].text, it["summary"].text) },
                of("mh-searches").items.mapNotNull(::searched).distinctBy { it.kind to it.id },
                (of("mh-pop-uses") as? JsonObject).orEmpty().values.flatMap { (it as? JsonObject).orEmpty().entries }
                    .groupBy({ it.key }, { it.value.long.toInt() }).mapValues { it.value.sum() }.filterValues { it > 0 },
                of("mh-history").takeIf(::here)["list"].items.mapNotNull { h -> oldTrack(h["t"])?.let { Heard(it, h["at"].long) } },
                of("mh-queue").takeIf(::here)?.let { queue(it, of("mh-pos")) },
                kept["mh-lan-intro"] == "1",
            )
        }

        private fun wish(w: JsonElement): Wish? {
            fun link(k: String) = w[k].text.takeIf { it.startsWith("https://") || it.startsWith("http://") }.orEmpty()
            if (w["title"].text.isEmpty()) return null
            return Wish(
                w["kind"].text == "album", w["title"].text, w["artist"].text, w["album"].text, w["duration"].number ?: 0.0, w["tracks"].long.toInt(), link("cover"), link("url"),
                w["at"].long, w["on"].long, have = w["have"].let { it is JsonObject || it.flag },
            )
        }

        /** It named artists by their name and songs by their file: those are searched for again. */
        private fun searched(s: JsonElement): Searched? {
            val id = s["id"].text
            val name = s["name"].text.ifEmpty { return null }
            return when (val k = s["k"].text) {
                "q", "artist", "song" -> Searched("words", name.lowercase(), name)
                "album" -> if (id.startsWith("plex:")) Searched(k, id.removePrefix("plex:"), name, s["sub"].text.replace(" · ", " • ")) else Searched("words", name.lowercase(), name)
                "playlist" -> Searched(k, id, name, "Playlist", thumbOf(s["art"].text))
                else -> null
            }
        }

        private fun queue(q: JsonElement, pos: JsonElement?): Pair<Queue, Long>? {
            val all = q["queue"].items.map { t -> oldTrack(t) to (t["dj"] != null) }
            if (all.isEmpty() || all.any { it.first == null }) return null
            val items = all.mapIndexed { i, (t, dj) -> QueueItem(i + 1L, t!!, dj) }
            val order = q["order"].items.map { it.long.toInt() }
            val shuffled = pos["shuffle"].flag && order.sorted() == items.indices.toList()
            val at = pos["idx"].long.toInt().coerceIn(items.indices)
            val repeat = Repeat.entries.find { it.name.equals(pos["repeat"].text, true) } ?: Repeat.OFF
            val queue = if (shuffled) Queue(order.map { items[it] }, order.indexOf(at), repeat, items.map { it.id }, items.size + 1L) else Queue(items, at, repeat, null, items.size + 1L)
            val length = items[at].track.durationMs
            return queue to (pos["time"].long * 1000).coerceIn(0, if (length > 2000) length - 2000 else Long.MAX_VALUE)
        }
    }
}

/** A song as the Tauri app keeps it (core/src/plex.rs, PlexTrack). Its links have the server's address in them; only the paths are used. */
internal fun oldTrack(t: JsonElement?): Track? {
    val key = t["key"].text.ifEmpty { return null }
    return Track(
        key, t["title"].text, t["artist"].text, t["album"].text, t["album_key"].text,
        track = t["track"].long.toInt(), disc = t["disc"].long.toInt(), durationMs = t["duration"].long * 1000,
        part = pathOf(t["stream_url"].text), codec = t["codec"].text, bitrate = t["bitrate"].long.toInt(),
        sampleRate = t["sample_rate"].long.toInt(), bitDepth = t["bit_depth"].long.toInt(), channels = t["channels"].long.toInt(),
        thumb = thumbOf(t["art_url"].text), rating = (t["rating"].number ?: 0.0).toInt(),
    )
}

/** (By hand: the sign-in's stand-in has braces, which a real link can't have.) */
private fun pathOf(link: String) = link.substringBefore('?').substringAfter("://", "").let { if ('/' in it) "/" + it.substringAfter('/') else "" }

/** The picture's path on the server, out of a link to the server's photo transcoder. */
internal fun thumbOf(link: String): String =
    link.substringAfter('?', "").split('&').firstOrNull { it.startsWith("url=") }?.let { URLDecoder.decode(it.removePrefix("url="), "UTF-8") }?.takeIf { it.startsWith("/") }.orEmpty()
