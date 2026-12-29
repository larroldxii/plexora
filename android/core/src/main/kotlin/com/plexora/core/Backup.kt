package com.plexora.core

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import java.io.IOException
import java.time.Instant
import java.util.Base64
import kotlin.math.roundToInt

/** A picture of the user's own: [key] is "banner" or "avatar". */
class OwnPicture(val key: String, val type: String, val bytes: ByteArray)

/**
 * What the user made or chose on a device, in one file. It's the Tauri app's (ui/js/13-settings.js),
 * so that a backup made in either can be restored in the other: "page" holds the Tauri page's own
 * storage, each as text. What's null wasn't in the file. Never the sign-ins.
 */
class Backup(
    val look: Look? = null,
    val looks: List<SavedLook>? = null,
    /** The visualizer in the cover's place ("" for the cover), the last one, and their colour ("": the cover's). */
    val visual: String? = null,
    val lastVisual: String? = null,
    val visualColor: String? = null,
    val sound: SoundSettings? = null,
    val dj: DjSettings? = null,
    val pins: List<Pinned>? = null,
    val favourites: Favourites? = null,
    /** The player's colour for some albums (see [KeptStore.colors]). */
    val colors: Map<String, String>? = null,
    /** Songs whose lyrics were moved (see [KeptStore.shifts]). */
    val shifts: Map<String, Int>? = null,
    val auto: AutoDownload? = null,
    val wishes: List<Music> = emptyList(),
    val lyricsOnline: Boolean? = null,
    val pictures: List<OwnPicture> = emptyList(),
    val version: String = "",
    val from: String = "",
    val made: Instant? = null,
    /** The playlists that are mixed, and how. */
    val mixed: Map<String, MixedLists.Mixed>? = null,
) {
    fun write(secrets: List<String>): String {
        val page = buildMap<String, String> {
            fun keep(key: String, e: JsonElement) = put(key, e.toString())
            look?.let { keep("mh-custom", bare(it)) }
            looks?.let { l -> keep("mh-looks", JsonArray(l.map { JsonObject(mapOf("name" to JsonPrimitive(it.name), "custom" to bare(it.look), "at" to JsonPrimitive(it.at))) })) }
            visual?.let { put("mh-viz", it.ifEmpty { "off" }) }
            lastVisual?.takeIf { it.isNotEmpty() }?.let { put("mh-viz-last", it) }
            visualColor?.let { put("mh-viz-color", it.ifEmpty { "cover" }) }
            sound?.let { s ->
                keep("mh-playback", buildJsonObject {
                    put("transition", JsonPrimitive(s.transition.name.lowercase()))
                    put("secs", JsonPrimitive(s.fadeSeconds))
                    put("ratings", JsonPrimitive(if (s.stars) "stars" else "like"))
                    put("level", JsonPrimitive(s.levelling.name.lowercase()))
                    put("qWifi", JsonPrimitive(s.wifiKbps))
                    put("qMobile", JsonPrimitive(s.mobileKbps))
                })
                keep("mh-eq", buildJsonObject {
                    put("on", JsonPrimitive(s.eq.on))
                    val mine = s.eq.mine.indexOfFirst { it.bands == s.eq.bands }
                    put("preset", JsonPrimitive(EqSettings.PRESETS.indexOfFirst { it.bands == s.eq.bands }.let { if (it >= 0) PRESETS[it] else if (mine >= 0) "mine:$mine" else "custom" }))
                    put("bands", json.encodeToJsonElement(s.eq.bands))
                    put("preamp", JsonPrimitive(s.eq.preamp))
                    put("limit", JsonPrimitive(s.eq.limit))
                    put("mine", json.encodeToJsonElement(s.eq.mine))
                })
            }
            dj?.let { keep("mh-dj", buildJsonObject { put("mode", JsonPrimitive(it.mode?.name?.lowercase() ?: "off")); put("every", JsonPrimitive(it.every)) }) }
            pins?.let { keep("mh-pins", json.encodeToJsonElement(it)) }
            favourites?.let { keep("mh-favs", json.encodeToJsonElement(it)) }
            auto?.let { keep("mh-autodl", json.encodeToJsonElement(it)) }
            mixed?.let { keep("mh-mix", json.encodeToJsonElement(it)) }
            colors?.let { keep("mh-np-colors", json.encodeToJsonElement(it)) }
            shifts?.let { keep("mh-lyr-shift", json.encodeToJsonElement(it)) }
        }
        val root = buildJsonObject {
            put("app", JsonPrimitive("Plexora"))
            put("backup", JsonPrimitive(1))
            put("version", JsonPrimitive(version))
            put("made", JsonPrimitive("${made ?: Instant.now()}"))
            put("from", JsonPrimitive(from))
            put("page", json.encodeToJsonElement(page))
            put("wish", JsonArray(wishes.map { w ->
                buildJsonObject {
                    put("kind", JsonPrimitive(if (w.isAlbum) "album" else "song"))
                    put("title", JsonPrimitive(w.title))
                    put("artist", JsonPrimitive(w.artist))
                    put("album", JsonPrimitive(w.album))
                    put("duration", JsonPrimitive(w.seconds))
                    put("tracks", JsonPrimitive(w.songs))
                    put("cover", JsonPrimitive(w.cover))
                    put("url", JsonPrimitive(w.url))
                }
            }))
            put("settings", buildJsonObject { lyricsOnline?.let { put("lyrics_online", JsonPrimitive(it)) } })
            put("pics", JsonArray(pictures.map {
                buildJsonObject {
                    put("key", JsonPrimitive(it.key))
                    put("name", JsonPrimitive(it.key))
                    put("type", JsonPrimitive(it.type))
                    put("data", JsonPrimitive(Base64.getEncoder().encodeToString(it.bytes)))
                }
            }))
        }
        return secrets.filter { it.length >= 8 }.fold(root.toString()) { t, s -> t.replace(s, "") }
    }

    companion object {
        /** The biggest file it reads, and the biggest picture and all of them together it takes along. */
        const val MOST = 64L * 1024 * 1024
        const val PICTURE = 8L * 1024 * 1024
        const val PICTURES = 16L * 1024 * 1024

        /** [EqSettings.PRESETS] in the Tauri app. */
        private val PRESETS = listOf("flat", "bass", "vocal", "treble", "rock", "electronic", "acoustic", "night")
        private val KBPS = 32..1000

        /** (nulls out: the Tauri app fills in what's missing) */
        private fun bare(l: Look): JsonElement = strip(json.encodeToJsonElement(l))

        private fun strip(e: JsonElement): JsonElement = when (e) {
            is JsonObject -> JsonObject(e.filterValues { it !is JsonNull }.mapValues { strip(it.value) })
            is JsonArray -> JsonArray(e.map(::strip))
            else -> e
        }

        fun read(text: String): Backup {
            val root = parse(text) as? JsonObject
            val page = root["page"] as? JsonObject
            if (root["app"].text != "Plexora" || root["backup"].long < 1 || page == null) throw IOException("That isn't a Plexora backup.")
            if (root["backup"].long > 1) throw IOException("That backup is from a newer Plexora. Update this one first.")
            fun of(key: String): JsonElement? = page[key].text.ifEmpty { null }?.let(::parse)
            val color = page["mh-viz-color"].text
            return Backup(
                look = (of("mh-custom") as? JsonObject)?.let(Look::of),
                looks = (of("mh-looks") as? JsonArray)?.mapNotNull { l -> l["name"].text.ifEmpty { null }?.let { SavedLook(it, Look.of(l["custom"]), l["at"].long) } },
                visual = page["mh-viz"].text.ifEmpty { null }?.let { if (it == "off") "" else it },
                lastVisual = page["mh-viz-last"].text.ifEmpty { null },
                visualColor = if (color.isEmpty()) null else if (Regex("#[0-9a-fA-F]{6}").matches(color)) color else "",
                sound = sound(of("mh-playback"), of("mh-eq")),
                dj = of("mh-dj")?.let { d -> DjSettings(DjMode.entries.find { it.name.equals(d["mode"].text, true) }, d["every"].long.toInt().coerceIn(1, 3)) },
                pins = (of("mh-pins") as? JsonArray)?.mapNotNull {
                    try {
                        json.decodeFromJsonElement<Pinned>(it)
                    } catch (e: IllegalArgumentException) {
                        null
                    }
                },
                favourites = (of("mh-favs") as? JsonObject)?.let { f ->
                    fun list(k: String) = f[k].items.map { it.text }.filter { it.isNotEmpty() }
                    Favourites(list("pl"), list("ar"), list("al"))
                },
                auto = (of("mh-autodl") as? JsonObject)?.let { AutoDownload(it["on"].flag, it["quality"].text.takeIf { q -> q == "mp3" } ?: "original") },
                mixed = (of("mh-mix") as? JsonObject)?.entries?.mapNotNull { (k, l) ->
                    try {
                        k to json.decodeFromJsonElement<MixedLists.Mixed>(l)
                    } catch (e: IllegalArgumentException) {
                        null
                    }
                }?.toMap(),
                colors = (of("mh-np-colors") as? JsonObject)?.mapValues { it.value.text.lowercase() }?.filterValues { it == "black" || Regex("#[0-9a-f]{6}").matches(it) },
                shifts = (of("mh-lyr-shift") as? JsonObject)?.mapValues { it.value.number?.toInt() ?: 0 }?.filterValues { it != 0 },
                wishes = root["wish"].items.filter { it["title"].text.isNotEmpty() }.map {
                    Music(it["kind"].text == "album", it["title"].text, it["artist"].text, it["album"].text, it["duration"].number ?: 0.0, it["tracks"].long.toInt(), web(it["cover"].text), web(it["url"].text))
                },
                lyricsOnline = root["settings"]["lyrics_online"]?.flag,
                pictures = root["pics"].items.mapNotNull { p ->
                    val key = p["key"].text
                    val type = p["type"].text
                    if (key != "banner" && key != "avatar" || !type.startsWith("image/")) return@mapNotNull null
                    try {
                        OwnPicture(key, type, Base64.getDecoder().decode(p["data"].text)).takeIf { it.bytes.isNotEmpty() }
                    } catch (e: IllegalArgumentException) {
                        null
                    }
                },
                version = root["version"].text,
                from = root["from"].text,
                made = try {
                    Instant.parse(root["made"].text)
                } catch (e: java.time.format.DateTimeParseException) {
                    null
                },
            )
        }

        private fun parse(text: String): JsonElement? = try {
            json.parseToJsonElement(text)
        } catch (e: IllegalArgumentException) {
            null
        }

        private fun web(link: String) = if (link.startsWith("https://") || link.startsWith("http://")) link else ""

        private fun sound(p: JsonElement?, e: JsonElement?): SoundSettings? {
            if (p == null && e == null) return null
            val d = SoundSettings()
            fun kbps(k: String) = p[k].long.toInt().let { if (it in KBPS) it else 0 }
            fun db(v: JsonElement?) = (v.number ?: 0.0).toFloat().coerceIn(-EqSettings.RANGE, EqSettings.RANGE).let { (it * 2).roundToInt() / 2f }
            fun bands(v: JsonElement?) = v.items.map(::db).takeIf { it.size == EqSettings.HZ.size }
            return SoundSettings(
                Transition.entries.find { it.name.equals(p["transition"].text, true) } ?: d.transition,
                p["secs"].number?.roundToInt()?.coerceIn(1, 12) ?: d.fadeSeconds,
                Levelling.entries.find { it.name.equals(p["level"].text, true) } ?: d.levelling,
                kbps("qWifi"), kbps("qMobile"),
                EqSettings(
                    e["on"].flag, bands(e["bands"]) ?: d.eq.bands, db(e["preamp"]), e["limit"]?.flag ?: true,
                    e["mine"].items.mapNotNull { m -> bands(m["bands"])?.let { b -> m["name"].text.ifEmpty { null }?.let { EqPreset(it, b) } } },
                ),
                stars = p["ratings"].text == "stars",
            )
        }
    }
}
