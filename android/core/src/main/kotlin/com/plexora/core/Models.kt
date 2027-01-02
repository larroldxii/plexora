package com.plexora.core

import kotlinx.serialization.Serializable

data class Pin(val id: Long, val code: String, val url: String)

data class Account(val name: String, val username: String, val thumb: String)

data class Connection(val uri: String, val local: Boolean, val relay: Boolean, val address: String, val port: Long)

data class Server(val id: String, val name: String, val owned: Boolean, val token: String, val connections: List<Connection>)

data class Section(val key: String, val title: String)

@Serializable
data class Album(
    /** Plex's number for it. */
    val key: String,
    val title: String,
    val artist: String,
    val artistKey: String = "",
    val year: Int = 0,
    val genre: String = "",
    val songs: Int = 0,
    /** When Plex added it (seconds since 1970). */
    val added: Long = 0,
    /** The cover, as a path on the server (see [PlexClient.photo]). */
    val thumb: String = "",
)

/** By several artists, as Plex names them. */
val Album.various: Boolean get() = Regex("various( artists)?|va", RegexOption.IGNORE_CASE).matches(artist.trim())

data class AlbumInfo(val summary: String, val genres: List<String>, val styles: List<String>, val label: String, val released: String)

/** How an artist's top songs were picked. */
enum class TopBy { POPULAR, PLAYED, NEWEST }

data class Artist(
    val key: String,
    val name: String,
    val summary: String,
    val genres: List<String>,
    val country: String,
    val thumb: String,
    val songs: Int,
    val topBy: TopBy,
    val top: List<Track>,
)

@Serializable
data class Playlist(
    val key: String,
    val title: String,
    val songs: Int,
    val seconds: Long,
    /** Filled by Plex from rules, so its songs can't be edited. */
    val smart: Boolean,
    val thumb: String,
    val summary: String,
    val updated: Long,
)

/**
 * A song. It holds no server address or sign-in: links are made when they're needed, so a saved
 * queue keeps working when the server moves and never gives the sign-in away.
 */
@Serializable
data class Track(
    val key: String,
    val title: String,
    val artist: String,
    val album: String = "",
    val albumKey: String = "",
    val artistKey: String = "",
    val track: Int = 0,
    val disc: Int = 0,
    val year: Int = 0,
    val durationMs: Long = 0,
    /** The original file's path on the server ("/library/parts/…"). */
    val part: String = "",
    val codec: String = "",
    val container: String = "",
    val bitrate: Int = 0,
    val sampleRate: Int = 0,
    val bitDepth: Int = 0,
    val channels: Int = 0,
    val thumb: String = "",
    /** Stars as Plex keeps them: 0 to 10 in half stars, 0 for none. */
    val rating: Int = 0,
    val plays: Int = 0,
    val added: Long = 0,
    /** Its entry in the playlist it was read from. */
    val playlistItemId: String = "",
) {
    /** Android plays the original itself. Anything else (ALAC, WMA, AIFF…) Plex converts to MP3 320. */
    val playable: Boolean get() = part.isNotEmpty() && codec in PLAYABLE

    val lossless: Boolean get() = codec.lowercase() in LOSSLESS

    companion object {
        private val LOSSLESS = setOf("flac", "alac", "wav", "aiff")
        private val PLAYABLE = setOf("flac", "mp3", "aac", "vorbis", "opus", "pcm", "wav")
    }
}

open class PlexException(message: String, cause: Throwable? = null) : java.io.IOException(message, cause)

/** The server doesn't answer at any of its addresses. */
class NoServerException(message: String, cause: Throwable? = null) : PlexException(message, cause)
