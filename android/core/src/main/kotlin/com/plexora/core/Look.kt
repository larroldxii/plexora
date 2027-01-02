package com.plexora.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import java.io.File
import java.io.IOException
import kotlin.math.abs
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
    /** How wide and how high its cards are, and how big Cover Flow is, 1 as they come. */
    val wide: Float? = null,
    val tall: Float? = null,
    val size: Float? = null,
    /** What Cover Flow shows, "pl" (playlists), "ar" (artists) or "al" (albums), and "fav" (the favourites) or "all" of them. */
    val src: String? = null,
    val pick: String? = null,
    /** How a row's cards move as it's scrolled (see [Look.MOVES]). */
    val move: String? = null,
    /** Its heading ("on" or "off"). Cover Flow: where the name shows ("on", under it, "top", as the heading, or "off") and the line under that. */
    val head: String? = null,
    val cap: String? = null,
    val sub: String? = null,
    /** Cover Flow: the glass of a turned cover's card ("clear", "black" or "color"), and what a tap on the middle one does ("open", "menu" or "play"). */
    val glass: String? = null,
    val tap: String? = null,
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
    /** The top bar, the menu and the player bar: "off" (solid), or "black" or "clear" glass the page goes on under. */
    val glass: String = "off",
    val glassTint: String = "off",
    /** "side" (the menu, behind a button on a phone) or "bar" (buttons floating along the bottom). */
    val navStyle: String = "side",
    val barSize: String = "m",
    /** The bottom bar and the player above it: "round" or "soft". */
    val barShape: String = "round",
    /** What's left out of the menu. */
    val nav: List<String> = emptyList(),
    /** The bars' play button: "round" (a circle) or "plain" (an outline, like Next). */
    val playBtn: String = "round",
    /** The library's pages: "covers" or "list". */
    val libView: String = "covers",
    /** The Artists page as covers: "grid" (round photos), "records", "shelf", "glass" or "posters", and how big, in %. */
    val arView: String = "grid",
    val arSize: Int = 100,
    /** How many of the round ones go across, and down the screen at once (0: as they fit), on a narrow screen and on a wide one. */
    val arCols: Int = 0,
    val arRows: Int = 0,
    val arColsWide: Int = 0,
    val arRowsWide: Int = 0,
    val libHero: Boolean = true,
    val lib: List<Entry> = LIB,
    /** The full-screen player's name and buttons go away while lyrics play. */
    val lyrTuck: Boolean = true,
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
    /** A playlist's buttons and list: "art" (from its cover), "clear", "dark" or a #rrggbb colour. */
    val plGlass: String = "art",
    /** A pane of that glass behind the songs of an album, an artist and a playlist. */
    val songsGlass: Boolean = true,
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
    /** What's behind a menu: "clear", "dim" or "blur". */
    val popBehind: String = "clear",
    /** How menus open: "auto", "slide", "pop", "fade" or "unfold". */
    val popOpen: String = "auto",
    /** "Already in this playlist": "plain", "card", "sheet" or "note", in "clear", "black" or "color" glass. */
    val popDup: String = "card",
    val popDupLook: String = "color",
    /** Share's services: "grid", or a list with "glass", "tiles" or "plain" icons. */
    val popShare: String = "grid",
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
            glass = ok(glass, d.glass, listOf("off", "black", "clear")),
            glassTint = ok(glassTint, d.glassTint, listOf("off", "player", "all")),
            navStyle = ok(navStyle, d.navStyle, listOf("side", "bar")),
            barSize = ok(barSize, d.barSize, listOf("s", "m", "l")),
            barShape = ok(barShape, d.barShape, listOf("round", "soft")),
            playBtn = ok(playBtn, d.playBtn, listOf("round", "plain")),
            libView = ok(libView, d.libView, listOf("covers", "list")),
            arView = ok(arView, d.arView, listOf("grid", "records", "shelf", "glass", "posters")),
            arSize = arSize.coerceIn(AR_SIZE),
            arCols = arCols.coerceIn(0, AR_COLS),
            arRows = arRows.coerceIn(0, AR_ROWS),
            arColsWide = arColsWide.coerceIn(0, AR_COLS_WIDE),
            arRowsWide = arRowsWide.coerceIn(0, AR_ROWS),
            lib = merge(lib, LIB, Entry::id),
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
                    wide = it.wide?.coerceIn(0.5f, 2.5f),
                    tall = it.tall?.coerceIn(0.3f, 3.5f),
                    size = it.size?.coerceIn(0.3f, 2f),
                    head = it.head?.takeIf(ON_OFF::contains),
                    cap = it.cap?.takeIf { c -> c == "top" || c in ON_OFF },
                    sub = it.sub?.takeIf(ON_OFF::contains),
                    glass = it.glass?.takeIf { g -> g in listOf("clear", "black", "color") },
                    tap = it.tap?.takeIf { t -> t in listOf("open", "menu", "play") },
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
            popOpen = ok(popOpen, d.popOpen, POPS.getValue("popOpen")),
            popDup = ok(popDup, d.popDup, POPS.getValue("popDup")),
            popDupLook = ok(popDupLook, d.popDupLook, POPS.getValue("popDupLook")),
            popShare = ok(popShare, d.popShare, POPS.getValue("popShare")),
            plBg = ok(plBg, d.plBg, listOf("blur", "wash", "fade", "plain")),
            plGlass = plGlass.takeIf { it in listOf("art", "clear", "dark") } ?: hex(plGlass) ?: d.plGlass,
        )
    }

    fun spots(at: String): List<String> = np.filter { it.at == at }.map { it.id }

    /** The Artists page's columns and rows on a screen this wide. */
    fun artistGrid(narrow: Boolean): Pair<Int, Int> = if (narrow) arCols to arRows else arColsWide to arRowsWide

    fun withArtistGrid(narrow: Boolean, cols: Int, rows: Int): Look = if (narrow) copy(arCols = cols, arRows = rows) else copy(arColsWide = cols, arRowsWide = rows)

    companion object {
        val AR_SIZE = 50..200
        const val AR_COLS = 8
        const val AR_COLS_WIDE = 12
        const val AR_ROWS = 6
        val BASES = listOf("dark", "black", "dim", "tint")

        private val ON_OFF = listOf("on", "off")

        /** The background, the menu, the player bar, the bottom bar, cards and menus, and text. */
        val PARTS = listOf("bg", "side", "dock", "bar", "card", "text")
        val PLACES = listOf("row", "tab", "bar", "top", "menu", "off")
        val STARTS = listOf("home", "library", "albums", "artists", "tracks", "playlists", "downloads", "search", "plex")
        val BANNER_H = 5..90
        val MOVES = listOf("spot", "deck", "curve", "ferris", "window", "fold", "wave", "focus", "rise", "elastic", "zip", "vinyl")
        val POPS = mapOf(
            "popLook" to listOf("dark", "clear", "black", "color"), "popLayout" to listOf("list", "quick", "two", "song", "bubble", "strip"), "popSize" to listOf("s", "m", "l"),
            "popRound" to listOf("soft", "round", "extra"), "popIcons" to listOf("plain", "color", "none"), "popBehind" to listOf("clear", "dim", "blur"),
            "popOpen" to listOf("auto", "slide", "pop", "fade", "unfold"), "popDup" to listOf("plain", "card", "sheet", "note"), "popDupLook" to listOf("clear", "black", "color"),
            "popShare" to listOf("grid", "glass", "tiles", "plain"),
        )

        val BAR = listOf(
            Entry("home", true), Entry("library", true), Entry("albums", true), Entry("artists", true), Entry("tracks", false), Entry("playlists", true),
            Entry("downloads", false), Entry("search", false), Entry("wishlist", false), Entry("friends", false), Entry("stats", false), Entry("nowplaying", false),
            Entry("plex", false), Entry("customize", false), Entry("settings", true), Entry("menu", false),
        )

        /** The Library page's tiles. */
        val LIB = listOf("artists", "albums", "tracks", "recent", "genres", "playlists", "compilations", "years", "moods", "styles", "downloaded", "wishlist", "duplicates").map { Entry(it, true) }
        val SPOTS = listOf(
            Spot("like", "row"), Spot("format", "row"), Spot("cast", "row"), Spot("playlist", "row"), Spot("dj", "row"),
            Spot("history", "tab"), Spot("queue", "tab"), Spot("lyrics", "tab"), Spot("related", "tab"),
        )
        val HOME = listOf("quick", "flow", "heroes", "mixes", "favorites", "pinned", "live", "recent", "played", "playlists", "favArtists", "newMusic", "again", "most", "rated", "rediscover", "downloaded", "shortcuts")
            .map { HomePart(it, it !in listOf("quick", "favArtists", "newMusic", "again", "most", "rated", "rediscover", "downloaded")) }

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

/** A look kept under a name. [at]: when, in seconds, or 0 when that's not known. */
class SavedLook(val name: String, val look: Look, val at: Long = 0)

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

    /** The full-screen player shows the lyrics, and which list is under it. */
    val lyrics: Boolean get() = kept.rest["lyrics"].text == "1"
    val tab: String get() = kept.rest["tab"].text

    private fun read(): Kept {
        val root = try {
            json.parseToJsonElement(file.readText()) as? JsonObject
        } catch (e: IOException) {
            null
        } catch (e: IllegalArgumentException) {
            null
        }.orEmpty()
        val saved = root["saved"].items.mapNotNull { s -> s["name"].text.ifEmpty { null }?.let { SavedLook(it, Look.of(s["look"]), s["at"].long) } }
        return Kept(Look.of(root["look"]), saved, root - "look" - "saved")
    }

    @Synchronized
    fun set(look: Look = this.look, saved: List<SavedLook> = this.saved, rest: Map<String, String> = emptyMap()) {
        val k = Kept(look.clean(), saved, kept.rest + rest.mapValues { JsonPrimitive(it.value) })
        kept = k
        val out = k.rest + mapOf(
            "look" to json.encodeToJsonElement(k.look),
            "saved" to kotlinx.serialization.json.JsonArray(k.saved.map { JsonObject(mapOf("name" to JsonPrimitive(it.name), "look" to json.encodeToJsonElement(it.look), "at" to JsonPrimitive(it.at))) }),
        )
        writeAtomic(file, json.encodeToString(JsonObject.serializer(), JsonObject(out)))
    }
}

// ---------- colours ----------

/** The colours of a part of the app: a background and what reads on it. As 0xRRGGBB. (The names in ui/styles.css differ: raised is --surface-2, accent --blue.) */
data class Shades(
    val bg: Int,
    val surface: Int,
    val raised: Int,
    /** Under a finger. */
    val hover: Int,
    val active: Int,
    val line: Int,
    val line2: Int,
    /** An empty bar. */
    val track: Int,
    /** The menu's, the player bar's, the side panels', windows' and pop-up menus' backgrounds. */
    val side: Int,
    val dock: Int,
    val panel: Int,
    val modal: Int,
    val menu: Int,
    val text: Int,
    val text2: Int,
    val text3: Int,
    val accent: Int,
    val accentHi: Int,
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

        /** A colour's hue (0 to 360), saturation and lightness (0 to 100), in whole numbers. */
        fun hsl(c: Int): Triple<Int, Int, Int> {
            val r = (c shr 16 and 255) / 255.0
            val g = (c shr 8 and 255) / 255.0
            val b = (c and 255) / 255.0
            val top = maxOf(r, g, b)
            val d = top - minOf(r, g, b)
            val l = top - d / 2
            if (d == 0.0) return Triple(0, 0, (l * 100).roundToInt())
            val h = when (top) { r -> (g - b) / d % 6; g -> (b - r) / d + 2; else -> (r - g) / d + 4 }
            return Triple(((h * 60 + 360) % 360).roundToInt(), (d / (1 - abs(2 * l - 1)) * 100).roundToInt(), (l * 100).roundToInt())
        }

        fun ofHsl(h: Int, s: Double, l: Double): Int {
            val a = s / 100 * min(l / 100, 1 - l / 100)
            fun part(n: Int): Int {
                val k = (n + h / 30.0) % 12
                return ((l / 100 - a * maxOf(-1.0, minOf(k - 3, 9 - k, 1.0))) * 255).roundToInt().coerceIn(0, 255)
            }
            return (part(0) shl 16) or (part(8) shl 8) or part(4)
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

        /** [c] made lighter or darker until it reads well on [bg]. */
        private fun readable(c: Int, bg: Int): Int {
            var out = c
            repeat(16) {
                if (contrast(out, bg) >= 4.5) return out
                out = mix(out, if (readsOn(bg) == PAPER) 0xFFFFFF else 0, 0.15f)
            }
            return readsOn(bg)
        }

        /** [shades] with this accent, and what goes with it. */
        private fun accented(shades: Shades, accent: Int): Shades {
            val (h, s, l) = hsl(accent)
            return shades.copy(
                accent = accent, accentHi = ofHsl(h, s.toDouble(), min(l + 9, 88).toDouble()),
                onAccent = if (contrast(0xFFFFFF, accent) >= TEXT_MIN) 0xFFFFFF else INK,
                accentText = readable(ofHsl(h, s.toDouble(), max(l + 26, 80).toDouble()), shades.bg),
            )
        }

        private fun of(bg: Int, side: Int, surface: Int, raised: Int, hover: Int, active: Int, line: Int, line2: Int, dock: Int, panel: Int, modal: Int, menu: Int) =
            Shades(bg, surface, raised, hover, active, line, line2, 0x2A2A2D, side, dock, panel, modal, menu, PAPER, 0xA1A1A6, 0x6E6E73, 0, 0, 0, 0)

        /** Shades for a background of any colour: steps from it towards the words on it. */
        fun on(bg: Int, accent: Int, wanted: Int? = null, card: Int? = null): Shades {
            val text = wanted?.takeIf { contrast(it, bg) >= TEXT_MIN } ?: readsOn(bg)
            fun step(k: Float) = mix(bg, text, k)
            val surface = card ?: step(0.045f)
            val up = card ?: step(0.05f)
            return accented(
                Shades(
                    bg, surface, mix(surface, text, 0.04f), step(0.06f), step(0.11f), step(0.1f), step(0.17f), step(0.15f),
                    bg, step(0.01f), step(0.025f), up, mix(up, text, 0.03f), text, mix(text, bg, 0.34f), mix(text, bg, 0.55f), 0, 0, 0, 0,
                ),
                accent,
            )
        }

        /** The app's own backgrounds. */
        private fun base(look: Look): Shades {
            val accent = rgb(look.accent)
            val (h, strong) = hsl(accent)
            val s = min(strong, 28).toDouble()
            fun tint(l: Int, k: Double = 1.0) = ofHsl(h, s * k, l.toDouble())
            val shades = when (look.base) {
                "black" -> of(0x000000, 0x000000, 0x0F0F11, 0x18181B, 0x121214, 0x1F1F22, 0x1B1B1E, 0x2B2B2F, 0x040405, 0x09090A, 0x111113, 0x151517)
                "dim" -> of(0x1A1A1D, 0x161619, 0x242428, 0x2D2D32, 0x27272B, 0x34343A, 0x303035, 0x404046, 0x1D1D20, 0x202024, 0x26262A, 0x2A2A2F)
                // A dark shade of the accent.
                "tint" -> of(tint(6), tint(6), tint(10), tint(14, 0.85), tint(9), tint(17, 0.8), tint(15, 0.7), tint(22, 0.6), tint(7), tint(8), tint(10), tint(13))
                else -> of(0x0B0B0C, 0x0B0B0C, 0x141416, 0x1C1C1F, 0x18181A, 0x242427, 0x222225, 0x323236, 0x0D0D0E, 0x111113, 0x161618, 0x1C1C1E)
            }
            return accented(shades, accent)
        }

        /** The page's. */
        fun page(look: Look): Shades {
            val c = look.colors.mapValues { rgb(it.value) }
            if (c["bg"] == null && c["card"] == null && c["text"] == null) return base(look)
            val usual = base(look)
            val own = on(c["bg"] ?: usual.bg, rgb(look.accent), c["text"], c["card"])
            return if (c["bg"] != null) own else own.copy(side = usual.side, dock = usual.dock, panel = usual.panel, modal = c["card"] ?: usual.modal, menu = if (c["card"] != null) own.menu else usual.menu)
        }

        /** Those of a bar: the top one ("top"), the menu ("side"), the player's ("dock") or the bottom one ("bar"). [cover]: the colour of what's playing, when the bars take it. */
        fun bar(look: Look, part: String, cover: Int? = null): Shades {
            val page = page(look)
            if (cover != null && (look.glassTint == "all" || look.glassTint == "player" && part == "dock")) {
                val (h, s) = hsl(cover)
                val black = look.glass == "black"
                return page.copy(bg = ofHsl(h, min(s, 62).toDouble(), if (look.glass == "clear") 52.0 else if (black) 12.0 else if (part == "dock") 14.0 else 11.0))
            }
            look.colors[part]?.let { return on(rgb(it), page.accent, look.colors["text"]?.let(::rgb), look.colors["card"]?.let(::rgb)) }
            return page.copy(bg = when (part) { "side" -> page.side; "top" -> page.bg; "dock" -> if (look.navStyle == "bar") page.raised else page.dock; else -> page.raised })
        }

        /** The full-screen player's, which stays dark. */
        fun player(look: Look): Shades = base(look.copy(base = "dark"))
    }
}
