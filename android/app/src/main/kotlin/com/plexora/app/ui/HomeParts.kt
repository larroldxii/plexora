package com.plexora.app.ui

import androidx.compose.ui.graphics.vector.ImageVector
import com.plexora.app.Page
import com.plexora.core.HomePart

/** A section of Home (HOME_SECTIONS in ui/js/06-home.js): its name, what it shows, and the page See all opens. */
class HomeSection(val icon: ImageVector, val name: String, val kind: String, val long: String = name, val all: Page? = null) {
    /** What can be changed about its layout. */
    val can: List<String> = when (kind) {
        "flow" -> emptyList()
        "hero" -> listOf("look", "cols")
        "short", "friend", "quick" -> listOf("look", "rows", "cols")
        else -> listOf("look", "card", "rows", "cols")
    }
}

private val sections = mapOf(
    "flow" to HomeSection(Icons.Album, "Cover Flow", "flow", "Cover Flow (favourite playlists, artists or albums)"),
    "quick" to HomeSection(Icons.Grid, "Quick picks", "quick", "Quick picks (what you played lately, and what's new)"),
    "heroes" to HomeSection(Icons.Image, "Highlights", "hero", "Highlights (the big cards)"),
    "mixes" to HomeSection(Icons.Copies, "Mixes for you", "mix", "Mixes for you (new every day)"),
    "favorites" to HomeSection(Icons.Heart, "Favourite playlists", "playlist"),
    "pinned" to HomeSection(Icons.Pin, "Pinned", "pin", "Pinned (albums, artists, playlists, genres…)"),
    "live" to HomeSection(Icons.Levels, "Friends listening now", "friend", all = Page.Friends),
    "recent" to HomeSection(Icons.Clock, "Recently added", "song", "Recently added songs", Page.TopSongs("new")),
    "played" to HomeSection(Icons.History, "Recently played", "song"),
    "playlists" to HomeSection(Icons.Playlist, "Playlists", "playlist", all = Page.Playlists),
    "favArtists" to HomeSection(Icons.Artist, "Favourite artists", "artist"),
    "newMusic" to HomeSection(Icons.Bell, "New from your favourite artists", "new", "New from your favourite artists (albums you don't have yet)"),
    "again" to HomeSection(Icons.Clock, "Albums you played lately", "album"),
    "most" to HomeSection(Icons.Tracks, "Most played", "song", "Most played songs", Page.TopSongs("most")),
    "rated" to HomeSection(Icons.Star, "Top rated", "song", "Top rated songs", Page.TopSongs("rated")),
    "rediscover" to HomeSection(Icons.Copies, "Rediscover", "album", "Rediscover (other albums every day)"),
    "downloaded" to HomeSection(Icons.Download, "Downloaded", "playlist", "Downloaded playlists", Page.Downloads),
    "shortcuts" to HomeSection(Icons.Shuffle, "Jump back in", "short"),
)

fun homeSection(id: String): HomeSection = sections.getValue(id)

/** How a section is laid out: as the user set it, and for the rest as its kind comes (HOME_LOOK). */
class HomeLook(p: HomePart, narrow: Boolean) {
    private val kind = homeSection(p.id).kind
    val row = p.look?.let { it == "row" } ?: (kind in listOf("flow", "album", "artist", "new", "song", "mix"))
    val list = p.card?.let { it == "list" } ?: (kind in listOf("quick", "playlist", "song", "short", "friend"))
    val rows = p.rows ?: when (kind) { "quick" -> if (narrow) 4 else 2; "playlist", "song", "friend" -> 4; "short" -> 6; "pin" -> 2; else -> 1 }
    val cols = p.cols ?: 0
    val wide = p.wide ?: 1f
    val tall = p.tall ?: 1f
    val size = p.size ?: 1f
    val move = p.move
    val src = p.src ?: "pl"
    val pick = p.pick ?: "fav"
    val tap = p.tap ?: "open"
    val glass = p.glass ?: "clear"
    val head = p.head != "off"
    /** Where Cover Flow's names go: "on" (under it), "top" (in the heading) or "off". */
    val cap = (p.cap ?: "on").let { if (it == "top" && !head) "on" else it }
    val sub = p.sub != "off"

    /** How far a slider goes. */
    fun range(of: String): ClosedFloatingPointRange<Float> = when {
        of == "size" -> 0.3f..1.8f
        of == "tall" && list && "card" in homeSection(id).can -> 0.4f..3.5f
        of == "tall" -> 0.4f..2f
        else -> 0.6f..2.2f
    }

    private val id = p.id
}

val homeMoves = listOf(
    "" to "None", "spot" to "Spotlight", "deck" to "Deck", "curve" to "Curved wall", "ferris" to "Ferris wheel", "window" to "Window", "fold" to "Folding doors",
    "wave" to "Wave", "focus" to "Focus", "rise" to "Rise", "elastic" to "Elastic", "zip" to "Zipper", "vinyl" to "Vinyl",
)
