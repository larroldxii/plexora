package com.plexora.core

import kotlinx.serialization.Serializable
import java.io.File
import java.io.IOException
import java.net.URLDecoder
import java.net.URLEncoder

/** Albums by a genre, mood, style or year ([field]), as [key] on the server. */
data class Browsed(val field: String, val key: String, val name: String)

/** An album, artist, playlist or genre (and so on) pinned to Home, as the Tauri app keeps them (mh-pins): an artist's [id] is the name, an album's "plex:" and its number. */
@Serializable
data class Pinned(val t: String, val id: String, val name: String = "", val sub: String = "", val icon: String = "") {
    /** An album's number on the server. */
    val key: String get() = id.removePrefix("plex:")

    /** What it browses, for a pinned genre, mood, style or year. */
    val browsed: Browsed? get() {
        val (what, field, key, name) = id.split(":").takeIf { it.size == 4 } ?: return null
        if (what != "browse" || t != "browse") return null
        return try {
            Browsed(field, URLDecoder.decode(key, "UTF-8"), URLDecoder.decode(name, "UTF-8"))
        } catch (e: IllegalArgumentException) {
            null
        }
    }

    companion object {
        fun album(a: Album) = Pinned("album", "plex:${a.key}", a.title, a.artist)
        fun artist(name: String) = Pinned("artist", name, name)
        fun browse(b: Browsed): Pinned {
            fun part(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
            return Pinned("browse", "browse:${b.field}:${part(b.key)}:${part(b.name)}", b.name, b.field.replaceFirstChar(Char::uppercase), mapOf("genre" to "tag", "mood" to "smile", "style" to "layers", "year" to "calendar")[b.field].orEmpty())
        }
        fun playlist(p: Playlist) = Pinned("playlist", p.key, p.title)
    }
}

/** Favourite playlists kept downloaded, as the Tauri app has it (mh-autodl). [quality]: "original" or "mp3". */
@Serializable
data class AutoDownload(val on: Boolean = false, val quality: String = "original")

/** Favourite playlists (by key), artists (by name) and albums ("plex:" and the number), in the order they were picked. As the Tauri app keeps them (mh-favs). */
@Serializable
data class Favourites(val pl: List<String> = emptyList(), val ar: List<String> = emptyList(), val al: List<String> = emptyList()) {
    /** With the playlist [old] under its new key. */
    fun renamed(old: String, new: String) = copy(pl = pl.map { if (it == old) new else it })

    operator fun contains(p: Pinned) = p.id in of(p.t)

    private fun of(t: String) = when (t) { "playlist" -> pl; "artist" -> ar; "album" -> al; else -> emptyList() }

    /** With [p] in it, or taken out. */
    fun toggle(p: Pinned): Favourites {
        val l = of(p.t).let { if (p.id in it) it - p.id else it + p.id }
        return when (p.t) { "playlist" -> copy(pl = l); "artist" -> copy(ar = l); "album" -> copy(al = l); else -> this }
    }
}

/** Something searched for ([kind] "words"), or opened from what was found. */
@Serializable
data class Searched(val kind: String, val id: String, val name: String, val about: String = "", val thumb: String = "", val song: Track? = null)

/** A new playlist that has no songs yet. Plex won't make an empty one, so it's kept here until its first song. */
@Serializable
data class Draft(val key: String, val title: String, val summary: String = "") {
    fun playlist() = Playlist(key, title, 0, 0, smart = false, thumb = "", summary = summary, updated = 0)
}

val Playlist.isDraft: Boolean get() = key.startsWith("new-")

/** What's pinned to Home and the last searches, on this device. */
class KeptStore(private val file: File) {
    @Serializable
    private data class All(val pins: List<Pinned> = emptyList(), val searches: List<Searched> = emptyList(), val favourites: Favourites = Favourites(), val colors: Map<String, String> = emptyMap(), val auto: AutoDownload = AutoDownload(), val drafts: List<Draft> = emptyList(), val shifts: Map<String, Int> = emptyMap())

    @Volatile
    private var all = try {
        json.decodeFromString<All>(file.readText())
    } catch (e: IOException) {
        All()
    } catch (e: IllegalArgumentException) {
        All()
    }

    val pins: List<Pinned> get() = all.pins
    val searches: List<Searched> get() = all.searches

    val favourites: Favourites get() = all.favourites

    /** The player's colour for albums that were given one: "#rrggbb" or "black", by [albumColorKey]. */
    val colors: Map<String, String> get() = all.colors

    val auto: AutoDownload get() = all.auto
    val drafts: List<Draft> get() = all.drafts

    /** How many milliseconds later a song's synced lyrics show than they say (earlier below 0), by its number on the server. */
    val shifts: Map<String, Int> get() = all.shifts

    @Synchronized
    fun keep(pins: List<Pinned> = this.pins, searches: List<Searched> = this.searches, favourites: Favourites = this.favourites, colors: Map<String, String> = this.colors, auto: AutoDownload = this.auto, drafts: List<Draft> = this.drafts, shifts: Map<String, Int> = this.shifts) {
        all = All(pins, searches, favourites, colors, auto, drafts, shifts)
        writeAtomic(file, json.encodeToString(All.serializer(), all))
    }
}

/** How the Tauri app names a song's album among the colours (npAlbumKey). */
val Track.albumColorKey: String get() = if (albumKey.isNotEmpty()) "k:$albumKey" else "a:${artist.lowercase()}|${album.lowercase()}"

/** With [s] first, and only the last dozen. */
fun List<Searched>.with(s: Searched): List<Searched> = (listOf(s) + filterNot { it.kind == s.kind && it.id == s.id }).take(12)
