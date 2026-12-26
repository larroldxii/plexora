package com.plexora.core

import kotlinx.serialization.Serializable
import java.io.File
import java.io.IOException

/** An album, artist or playlist pinned to Home, as the Tauri app keeps them (mh-pins): an artist's [id] is the name, an album's "plex:" and its number. */
@Serializable
data class Pinned(val t: String, val id: String, val name: String = "", val sub: String = "", val icon: String = "") {
    /** An album's number on the server. */
    val key: String get() = id.removePrefix("plex:")

    companion object {
        fun album(a: Album) = Pinned("album", "plex:${a.key}", a.title, a.artist)
        fun artist(name: String) = Pinned("artist", name, name)
        fun playlist(p: Playlist) = Pinned("playlist", p.key, p.title)
    }
}

/** Something searched for ([kind] "words"), or opened from what was found. */
@Serializable
data class Searched(val kind: String, val id: String, val name: String, val about: String = "", val thumb: String = "", val song: Track? = null)

/** What's pinned to Home and the last searches, on this device. */
class KeptStore(private val file: File) {
    @Serializable
    private data class All(val pins: List<Pinned> = emptyList(), val searches: List<Searched> = emptyList())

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

    @Synchronized
    fun keep(pins: List<Pinned> = this.pins, searches: List<Searched> = this.searches) {
        all = All(pins, searches)
        writeAtomic(file, json.encodeToString(All.serializer(), all))
    }
}

/** With [s] first, and only the last dozen. */
fun List<Searched>.with(s: Searched): List<Searched> = (listOf(s) + filterNot { it.kind == s.kind && it.id == s.id }).take(12)
