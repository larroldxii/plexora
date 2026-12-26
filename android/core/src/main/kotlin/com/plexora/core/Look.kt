package com.plexora.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import java.io.File
import java.io.IOException
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/** Something that's shown or not, in its place in a list. */
@Serializable
data class Entry(val id: String, val on: Boolean)

/** A button of the full-screen player: "row", "tab", "bar" (between the times), "top", "menu" or "off". */
@Serializable
data class Spot(val id: String, val at: String)

/** A section of Home. What's null is as the section comes. */
@Serializable
data class HomePart(
    val id: String,
    val on: Boolean,
    /** "row" (scrolls sideways) or "grid". */
    val look: String? = null,
    /** "cover" (big pictures) or "list" (a small one beside the name). */
    val card: String? = null,
    val rows: Int? = null,
    /** 0: as many as fit. */
    val cols: Int? = null,
    /** How wide its cards are, 1 as they come. */
    val wide: Float? = null,
    /** What Cover Flow shows, "pl" (playlists), "ar" (artists) or "al" (albums), and "fav" (the favourites) or "all" of them. */
    val src: String? = null,
    val pick: String? = null,
    /** How a row's cards move as it's scrolled (see [Look.MOVES]). */
    val move: String? = null,
    /** A name of the user's own. */
    val title: String? = null,
)

/**
 * What the user picks on the Customize page. The names are the Tauri app's (CUSTOM in
 * ui/js/01-base.js), so that what was customized there can be read here.
 */
@Serializable
data class Look(
    val accent: String = "#2f6fed",
    val base: String = "dark",
    /** Colours of the user's own for parts of the app ([PARTS]). */
    val colors: Map<String, String> = emptyMap(),
    val npColor: String = "cover",
    val npTabs: Boolean = true,
    val np: List<Spot> = SPOTS,
    val glassTint: String = "off",
    val bar: List<Entry> = BAR,
    val barLabels: Boolean = true,
    val miniBtns: String = "next",
    val miniTap: String = "open",
    val miniCast: Boolean = false,
    val miniSleep: Boolean = false,
    val covers: String = "m",
    val start: String = "home",
    val home: List<HomePart> = HOME,
    val banner: Boolean = false,
    /** Its height, in % of the screen's. */
    val bannerH: Int = 40,
    /** The part of the picture that shows, from its top (0) to its bottom (100). */
    val bannerPos: Int = 50,
    val plBg: String = "blur",
    /** Menus: "dark", "clear" (see-through), "black" or "color" (the cover's). */
    val popLook: String = "dark",
    /** "list", "quick" (the first three big, on top), "two" (columns), "song" (what it's about, big, on top), "bubble" (small, in the middle) or "strip" (a row of icons). */
    val popLayout: String = "list",
    /** The layout of Guest DJ's, Add to playlist's and Play on's (kept for the Tauri app's backups): "same" as the others, or one of [popLayout]'s. */
    val popDj: String = "same",
    val popPl: String = "same",
    val popCast: String = "same",
    val popSize: String = "m",
    val popRound: String = "round",
    val popIcons: String = "plain",
    /** What's behind a menu: "clear" or "dim". */
    val popBehind: String = "dim",
) {
    /** With anything odd as it comes, and what a list lacks put in where it belongs. */
    fun clean(): Look {
        val d = Look()
        fun <T> ok(v: T, usual: T, all: Collection<T>) = if (v in all) v else usual
        return copy(
            accent = hex(accent) ?: d.accent,
            base = ok(base, d.base, BASES),
            colors = colors.mapNotNull { (k, v) -> if (k in PARTS) hex(v)?.let { k to it } else null }.toMap(),
            npColor = ok(npColor, d.npColor, listOf("cover", "accent", "plain", "black")),
            np = merge(np.filter { it.at in PLACES }, SPOTS, Spot::id),
            glassTint = ok(glassTint, d.glassTint, listOf("off", "player", "all")),
            bar = merge(bar, BAR, Entry::id).let { b -> if (b.any { it.on }) b else BAR },
            miniBtns = ok(miniBtns, d.miniBtns, listOf("next", "both", "play", "none")),
            miniTap = ok(miniTap, d.miniTap, listOf("open", "play")),
            covers = ok(covers, d.covers, listOf("s", "m", "l")),
            start = ok(start, d.start, STARTS),
            home = merge(home, HOME, HomePart::id).map {
                it.copy(
                    look = it.look?.takeIf { l -> l == "row" || l == "grid" },
                    card = it.card?.takeIf { c -> c == "cover" || c == "list" },
                    rows = it.rows?.coerceIn(1, 6),
                    cols = it.cols?.coerceIn(0, 6),
                    wide = it.wide?.coerceIn(0.6f, 2.2f),
                    src = it.src?.takeIf { s -> s in listOf("pl", "ar", "al") },
                    pick = it.pick?.takeIf { p -> p == "fav" || p == "all" },
                    move = it.move?.takeIf { m -> m in MOVES },
                    title = it.title?.trim()?.take(60)?.ifEmpty { null },
                )
            },
            bannerH = bannerH.coerceIn(BANNER_H),
            bannerPos = bannerPos.coerceIn(0, 100),
            popLook = ok(popLook, d.popLook, POPS.getValue("popLook")),
            popLayout = ok(popLayout, d.popLayout, POPS.getValue("popLayout")),
            popDj = ok(popDj, d.popDj, POPS.getValue("popLayout") + "same"),
            popPl = ok(popPl, d.popPl, POPS.getValue("popLayout") + "same"),
            popCast = ok(popCast, d.popCast, POPS.getValue("popLayout") + "same"),
            popSize = ok(popSize, d.popSize, POPS.getValue("popSize")),
            popRound = ok(popRound, d.popRound, POPS.getValue("popRound")),
            popIcons = ok(popIcons, d.popIcons, POPS.getValue("popIcons")),
            popBehind = ok(popBehind, d.popBehind, POPS.getValue("popBehind")),
            plBg = ok(plBg, d.plBg, listOf("blur", "wash", "fade", "plain")),
        )
    }

    fun spots(at: String): List<String> = np.filter { it.at == at }.map { it.id }

    companion object {
        val BASES = listOf("dark", "black", "dim", "tint")

        /** The background, the player bar, the bottom bar, cards and menus, and text. */
        val PARTS = listOf("bg", "dock", "bar", "card", "text")
        val PLACES = listOf("row", "tab", "bar", "top", "menu", "off")
        val STARTS = listOf("home", "library", "artists", "tracks", "playlists", "downloads", "search")
        val BANNER_H = 15..90
        val MOVES = listOf("spot", "deck", "curve", "ferris", "fold", "wave", "focus", "rise", "elastic", "zip")
        val POPS = mapOf(
            "popLook" to listOf("dark", "clear", "black", "color"), "popLayout" to listOf("list", "quick", "two", "song", "bubble", "strip"), "popSize" to listOf("s", "m", "l"),
            "popRound" to listOf("soft", "round", "extra"), "popIcons" to listOf("plain", "color", "none"), "popBehind" to listOf("clear", "dim"),
        )

        /** The most buttons the bottom bar has room for. */
        const val BAR_MAX = 6
        val BAR = listOf(
            Entry("home", true), Entry("library", true), Entry("artists", false), Entry("tracks", false), Entry("playlists", true), Entry("downloads", true),
            Entry("search", true), Entry("wishlist", false), Entry("friends", false), Entry("stats", false), Entry("settings", false),
        )
        val SPOTS = listOf(
            Spot("like", "row"), Spot("format", "row"), Spot("playlist", "row"), Spot("cast", "top"), Spot("dj", "menu"), Spot("sleep", "menu"), Spot("visual", "menu"),
            Spot("queue", "tab"), Spot("lyrics", "tab"), Spot("related", "tab"), Spot("history", "tab"),
        )
        val HOME = listOf("shortcuts", "flow", "live", "mixes", "favorites", "pinned", "recent", "played", "playlists").map { HomePart(it, true) } +
            listOf("quick", "heroes", "favArtists", "songs", "again", "most", "rated", "rediscover", "downloaded").map { HomePart(it, false) }

        /** Reads what it can of a look: anything that isn't as it should be is as it comes. */
        fun of(saved: JsonElement?): Look {
            var out = json.encodeToJsonElement(Look()) as JsonObject
            for ((k, v) in (saved as? JsonObject).orEmpty()) {
                val with = JsonObject(out + (k to v))
                try {
                    json.decodeFromJsonElement<Look>(with)
                    out = with
                } catch (e: IllegalArgumentException) {
                    // (this one stays as it comes)
                }
            }
            return json.decodeFromJsonElement<Look>(out).clean()
        }

        private fun hex(s: String) = s.lowercase().takeIf { Regex("#[0-9a-f]{6}").matches(it) }

        /** A saved list keeps its order. What it doesn't know goes in before the one it comes before in [all]. */
        private fun <T> merge(saved: List<T>, all: List<T>, id: (T) -> String): List<T> {
            val out = saved.filter { s -> all.any { id(it) == id(s) } }.distinctBy(id).toMutableList()
            for (i in all.indices.reversed()) {
                if (out.any { id(it) == id(all[i]) }) continue
                val at = all.getOrNull(i + 1)?.let { next -> out.indexOfFirst { id(it) == id(next) } } ?: -1
                if (at >= 0) out.add(at, all[i]) else out.add(all[i])
            }
            return out
        }
    }
}

/** A look kept under a name. */
class SavedLook(val name: String, val look: Look)

/** Keeps the look, the saved ones, and which visualizer was picked. */
class LookStore(private val file: File) {
    private class Kept(val look: Look, val saved: List<SavedLook>, val rest: Map<String, JsonElement>)

    @Volatile
    private var kept: Kept = read()

    val look: Look get() = kept.look
    val saved: List<SavedLook> get() = kept.saved

    /** The visualizer in the cover's place, or "" for the cover. */
    val visual: String get() = kept.rest["visual"].text
    val lastVisual: String get() = kept.rest["lastVisual"].text

    /** "" takes the visualizers' colour from the cover. */
    val visualColor: String get() = kept.rest["visualColor"].text

    private fun read(): Kept {
        val root = try {
            json.parseToJsonElement(file.readText()) as? JsonObject
        } catch (e: IOException) {
            null
        } catch (e: IllegalArgumentException) {
            null
        }.orEmpty()
        val saved = root["saved"].items.mapNotNull { s -> s["name"].text.ifEmpty { null }?.let { SavedLook(it, Look.of(s["look"])) } }
        return Kept(Look.of(root["look"]), saved, root - "look" - "saved")
    }

    @Synchronized
    fun set(look: Look = this.look, saved: List<SavedLook> = this.saved, rest: Map<String, String> = emptyMap()) {
        val k = Kept(look.clean(), saved, kept.rest + rest.mapValues { JsonPrimitive(it.value) })
        kept = k
        val out = k.rest + mapOf(
            "look" to json.encodeToJsonElement(k.look),
            "saved" to kotlinx.serialization.json.JsonArray(k.saved.map { JsonObject(mapOf("name" to JsonPrimitive(it.name), "look" to json.encodeToJsonElement(it.look))) }),
        )
        writeAtomic(file, json.encodeToString(JsonObject.serializer(), JsonObject(out)))
    }
}

// ---------- colours ----------

/** The colours of a part of the app: a background and what reads on it. As 0xRRGGBB. */
data class Shades(
    val bg: Int,
    val surface: Int,
    val raised: Int,
    val active: Int,
    val line: Int,
    val text: Int,
    val text2: Int,
    val text3: Int,
    val accent: Int,
    val onAccent: Int,
    val accentText: Int,
) {
    /** Whether dark words read best on it. */
    val light: Boolean get() = readsOn(bg) == INK

    companion object {
        private const val PAPER = 0xF5F5F7
        private const val INK = 0x0B0B0C

        /** Words of the user's own colour that read worse than this on a colour take white or black there. */
        private const val TEXT_MIN = 2.6

        fun rgb(hex: String): Int = hex.removePrefix("#").toInt(16)

        fun mix(a: Int, b: Int, k: Float): Int {
            fun one(shift: Int): Int {
                val x = a shr shift and 255
                val y = b shr shift and 255
                return (x + (y - x) * k).roundToInt().coerceIn(0, 255) shl shift
            }
            return one(16) or one(8) or one(0)
        }

        /** How well one colour reads on another: 1 not at all, 21 black on white. */
        fun contrast(a: Int, b: Int): Double {
            fun light(c: Int) = listOf(16 to 0.2126, 8 to 0.7152, 0 to 0.0722).sumOf { (s, w) ->
                val v = (c shr s and 255) / 255.0
                w * if (v <= 0.04045) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
            }
            val x = light(a)
            val y = light(b)
            return (max(x, y) + 0.05) / (min(x, y) + 0.05)
        }

        fun readsOn(c: Int): Int = if (contrast(PAPER, c) >= contrast(INK, c)) PAPER else INK

        /** [accent] made lighter or darker until it reads well on [bg]. */
        private fun readable(accent: Int, bg: Int): Int {
            var c = accent
            repeat(12) {
                if (contrast(c, bg) >= 4.5) return c
                c = mix(c, if (readsOn(bg) == PAPER) 0xFFFFFF else 0, 0.15f)
            }
            return readsOn(bg)
        }

        private fun with(accent: Int, bg: Int, surface: Int, raised: Int, active: Int, line: Int, text: Int, text2: Int, text3: Int) = Shades(
            bg, surface, raised, active, line, text, text2, text3,
            accent, if (contrast(0xFFFFFF, accent) >= TEXT_MIN) 0xFFFFFF else INK, readable(mix(accent, 0xFFFFFF, if (readsOn(bg) == PAPER) 0.5f else 0f), bg),
        )

        /** Shades for a background of any colour: steps from it towards the words on it. */
        fun on(bg: Int, accent: Int, wanted: Int? = null, card: Int? = null): Shades {
            val text = wanted?.takeIf { contrast(it, bg) >= TEXT_MIN } ?: readsOn(bg)
            val surface = card ?: mix(bg, text, 0.045f)
            return with(accent, bg, surface, mix(surface, text, 0.04f), mix(bg, text, 0.11f), mix(bg, text, 0.1f), text, mix(text, bg, 0.34f), mix(text, bg, 0.45f))
        }

        /** The app's own backgrounds. */
        private fun base(look: Look): Shades {
            val accent = rgb(look.accent)
            fun of(bg: Int, surface: Int, raised: Int, active: Int, line: Int) = with(accent, bg, surface, raised, active, line, PAPER, 0xA1A1A6, 0x85858B)
            return when (look.base) {
                "black" -> of(0x000000, 0x0F0F11, 0x18181B, 0x1F1F22, 0x1B1B1E)
                "dim" -> of(0x1A1A1D, 0x242428, 0x2D2D32, 0x34343A, 0x303035)
                // A dark shade of the accent.
                "tint" -> of(shade(accent, 6), shade(accent, 10), shade(accent, 14), shade(accent, 17), shade(accent, 15))
                else -> of(0x0B0B0C, 0x141416, 0x1C1C1F, 0x242427, 0x222225)
            }
        }

        /** [c]'s hue at a lightness of [l] %, not too strong. */
        private fun shade(c: Int, l: Int): Int {
            val r = c shr 16 and 255
            val g = c shr 8 and 255
            val b = c and 255
            val top = maxOf(r, g, b) / 255f
            val low = minOf(r, g, b) / 255f
            val mid = (top + low) / 2
            if (top == low) return mix(0, 0xFFFFFF, l / 100f)
            val s = min(0.28f, (top - low) / (1 - kotlin.math.abs(2 * mid - 1)))
            val high = l / 100f * (1 + s)
            val deep = l / 100f * (1 - s)
            fun part(v: Int) = ((deep + (high - deep) * (v / 255f - low) / (top - low)) * 255).roundToInt()
            return (part(r) shl 16) or (part(g) shl 8) or part(b)
        }

        /** The page's. */
        fun page(look: Look): Shades {
            val c = look.colors.mapValues { rgb(it.value) }
            if (c["bg"] == null && c["card"] == null && c["text"] == null) return base(look)
            return on(c["bg"] ?: base(look).bg, rgb(look.accent), c["text"], c["card"])
        }

        /** The player bar's ("dock") and the bottom bar's ("bar"). [cover]: the colour of what's playing, when the bars take it. */
        fun bar(look: Look, part: String, cover: Int? = null): Shades {
            val page = page(look)
            val tinted = cover?.takeIf { look.glassTint == "all" || look.glassTint == "player" && part == "dock" }
            val own = tinted ?: look.colors[part]?.let(::rgb) ?: return page.copy(bg = mix(page.bg, page.text, 0.01f))
            return on(own, page.accent, look.colors["text"]?.let(::rgb))
        }

        /** The full-screen player's, which stays dark. */
        fun player(look: Look): Shades = base(look.copy(base = "dark"))
    }
}
