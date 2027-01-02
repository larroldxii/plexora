package com.plexora.core

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Encrypts small secrets with a key the system keeps (the Android Keystore). Null when it can't. */
interface SecretBox {
    fun seal(plain: ByteArray): ByteArray?
    fun open(sealed: ByteArray): ByteArray?
}

/** The Plex part of settings.json, under the names the Tauri app gives them (core/src/settings.rs). */
@Serializable
data class PlexSettings(
    val token: String = "",
    @SerialName("server_url") val serverUrl: String = "",
    @SerialName("server_name") val serverName: String = "",
    @SerialName("server_token") val serverToken: String = "",
    /** The server's own id, to find it again when its address changes. */
    @SerialName("server_id") val serverId: String = "",
    @SerialName("server_url_before") val serverUrlBefore: String = "",
    /** Home addresses the server has answered at, newest first. */
    @SerialName("home_urls") val homeUrls: List<String> = emptyList(),
    /** "home", "outside", "relay", or "" when not known. */
    @SerialName("server_via") val serverVia: String = "",
    /** "" (home when it answers) or "remote" (the remote address everywhere). */
    val connect: String = "",
    @SerialName("section_key") val sectionKey: String = "",
    @SerialName("section_title") val sectionTitle: String = "",
    @SerialName("client_id") val clientId: String = "",
    @SerialName("player_client_id") val playerClientId: String = "",
    @SerialName("player_token") val playerToken: String = "",
    @SerialName("device_name") val deviceName: String = "",
) {
    val accessToken: String get() = serverToken.ifEmpty { token }
    val base: String get() = cleanUrl(serverUrl)
}

/** Copying playlists to Spotify, through a developer app of the user's own. */
@Serializable
data class SpotifySettings(
    @SerialName("client_id") val clientId: String = "",
    @SerialName("refresh_token") val refreshToken: String = "",
    @SerialName("user_name") val userName: String = "",
) {
    val connected: Boolean get() = clientId.isNotEmpty() && refreshToken.isNotEmpty()
}

@Serializable
private data class Secrets(
    @SerialName("plex_token") val plexToken: String = "",
    @SerialName("plex_server_token") val plexServerToken: String = "",
    @SerialName("plex_player_token") val plexPlayerToken: String = "",
    @SerialName("spotify_refresh_token") val spotifyRefreshToken: String = "",
)

/**
 * settings.json, in the same place and format as the Tauri app keeps it, so this app can take over
 * from that one signed in. What this app doesn't use is kept as it was found. The sign-ins are
 * sealed together under "sealed".
 */
class SettingsStore(
    private val file: File,
    private val box: SecretBox?,
    /** What to start with in place of what's in the file: what [handOver] gave, in another app. */
    given: String? = null,
) {
    @Volatile
    private var rest: JsonObject = JsonObject(emptyMap())

    /** Sealed sign-ins that couldn't be opened: kept until there are new ones to replace them. */
    private var unreadable: String? = null

    @Volatile
    var plex: PlexSettings = PlexSettings()
        private set

    @Volatile
    var spotify: SpotifySettings = SpotifySettings()
        private set

    @Volatile
    var lyricsOnline: Boolean = true
        private set

    init {
        load(given)
        // (straight away, so that the sign-ins are never in the file unsealed)
        if (given != null) save(plex, spotify, lyricsOnline)
    }

    /** All of it, the sign-ins too and not sealed: only for the app that takes this one's place. */
    @Synchronized
    fun handOver(): String = json.encodeToString(
        JsonObject.serializer(),
        JsonObject(
            rest + mapOf(
                "plex" to merge(rest["plex"], json.encodeToJsonElement(plex)),
                "spotify" to merge(rest["spotify"], json.encodeToJsonElement(spotify)),
                "lyrics_online" to JsonPrimitive(lyricsOnline),
            ),
        ),
    )

    private fun load(given: String?) {
        val root = try {
            json.parseToJsonElement(given ?: file.readText()) as? JsonObject
        } catch (e: IOException) {
            null
        } catch (e: IllegalArgumentException) {
            null
        }
        if (root != null) {
            rest = JsonObject(root - SEALED)
            plex = decode<PlexSettings>(root["plex"]) ?: PlexSettings()
            lyricsOnline = root["lyrics_online"]?.flag ?: true
            spotify = decode<SpotifySettings>(root["spotify"]) ?: SpotifySettings()
            val sealed = root[SEALED].text
            if (sealed.isNotEmpty()) {
                val open = fromHex(sealed)?.let { box?.open(it) }?.let { decode<Secrets>(it) }
                if (open == null) {
                    unreadable = sealed
                } else {
                    plex = plex.copy(token = open.plexToken, serverToken = open.plexServerToken, playerToken = open.plexPlayerToken)
                    spotify = spotify.copy(refreshToken = open.spotifyRefreshToken)
                }
            }
        }
        if (given == null && (plex.clientId.isEmpty() || plex.playerClientId.isEmpty())) {
            update { it.copy(clientId = it.clientId.ifEmpty { newId() }, playerClientId = it.playerClientId.ifEmpty { newId() }) }
        }
    }

    @Synchronized
    fun update(change: (PlexSettings) -> PlexSettings) {
        val next = change(plex)
        save(next, spotify, lyricsOnline)
        plex = next
    }

    @Synchronized
    fun updateSpotify(change: (SpotifySettings) -> SpotifySettings) {
        val next = change(spotify)
        save(plex, next, lyricsOnline)
        spotify = next
    }

    @Synchronized
    fun setLyricsOnline(on: Boolean) {
        save(plex, spotify, on)
        lyricsOnline = on
    }

    /** Whether Deezer may be asked for new albums by the favourite artists ([NewMusic]): it's sent their names. */
    val newMusic: Boolean get() = rest[NEW_MUSIC]?.flag ?: false

    @Synchronized
    fun setNewMusic(on: Boolean) {
        val before = rest
        rest = JsonObject(rest + (NEW_MUSIC to JsonPrimitive(on)))
        try {
            save(plex, spotify, lyricsOnline)
        } catch (e: IOException) {
            rest = before
            throw e
        }
    }

    /** Forgets the server and the Plex sign-ins (this device's ids stay). */
    @Synchronized
    fun signOut() {
        unreadable = null
        update { PlexSettings(clientId = it.clientId, playerClientId = it.playerClientId, deviceName = it.deviceName) }
    }

    private fun save(p: PlexSettings, sp: SpotifySettings, online: Boolean) {
        val secrets = Secrets(p.token, p.serverToken, p.playerToken, sp.refreshToken)
        val sealed = if (secrets == Secrets()) {
            unreadable
        } else {
            box?.seal(json.encodeToString(Secrets.serializer(), secrets).toByteArray())?.let(::toHex)
        }
        // No box (or it failed): the sign-ins stay in the file, rather than be lost.
        val bare = if (sealed == null) p else p.copy(token = "", serverToken = "", playerToken = "")
        val out = rest.toMutableMap()
        out["plex"] = merge(rest["plex"], json.encodeToJsonElement(bare))
        out["lyrics_online"] = JsonPrimitive(online)
        if (rest["spotify"] is JsonObject || sp != SpotifySettings()) {
            out["spotify"] = merge(rest["spotify"], json.encodeToJsonElement(if (sealed == null) sp else sp.copy(refreshToken = "")))
        }
        if (sealed != null) out[SEALED] = JsonPrimitive(sealed)
        writeAtomic(file, json.encodeToString(JsonObject.serializer(), JsonObject(out)))
        rest = JsonObject(out - SEALED)
        if (secrets != Secrets()) unreadable = null
    }

    private fun merge(old: JsonElement?, new: JsonElement): JsonElement =
        JsonObject((old as? JsonObject).orEmpty() + (new as JsonObject))

    private inline fun <reified T> decode(e: JsonElement?): T? =
        try {
            e?.let { json.decodeFromJsonElement<T>(it) }
        } catch (x: IllegalArgumentException) {
            null
        }

    private inline fun <reified T> decode(bytes: ByteArray): T? =
        try {
            json.decodeFromString<T>(bytes.decodeToString())
        } catch (x: IllegalArgumentException) {
            null
        }

    private companion object {
        const val SEALED = "sealed"
        const val NEW_MUSIC = "new_music"
    }
}

internal fun newId(): String = java.util.UUID.randomUUID().toString()

internal fun toHex(b: ByteArray): String = b.joinToString("") { "%02x".format(it) }

internal fun fromHex(s: String): ByteArray? {
    if (s.length % 2 != 0) return null
    return ByteArray(s.length / 2) { i -> (s.substring(2 * i, 2 * i + 2).toIntOrNull(16) ?: return null).toByte() }
}

/** Written beside the file, then moved over it: a crash leaves the old file or the new one. */
internal fun writeAtomic(file: File, text: String) = writeAtomic(file) { it.write(text.toByteArray()) }

internal fun writeAtomic(file: File, write: (OutputStream) -> Unit) {
    file.absoluteFile.parentFile?.mkdirs()
    val tmp = File(file.path + ".tmp")
    tmp.outputStream().buffered().use(write)
    Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
}
