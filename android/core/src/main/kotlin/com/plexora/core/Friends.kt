package com.plexora.core

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.xml.sax.InputSource
import java.io.StringReader
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.abs
import kotlin.math.roundToLong

/** Someone the server is shared with. */
data class Friend(val id: String, val name: String, val username: String, val thumb: String, /** In the owner's Plex Home. */ val home: Boolean)

/**
 * What the host of a listening session is playing, as it's kept in the listeners' playlists. The
 * Tauri app writes and reads the same.
 */
data class Session(
    val host: String,
    /** Counts up: an older state can be written back by a listener checking in. */
    val n: Long,
    /** When this was so (milliseconds since 1970). */
    val at: Long,
    /** The song, or "" when nothing's playing. */
    val key: String = "",
    val title: String = "",
    val artist: String = "",
    val positionMs: Long = 0,
    val playing: Boolean = false,
    /** The song after it. */
    val next: String = "",
    val end: Boolean = false,
) {
    /** Where the song is by now. */
    fun positionAt(now: Long) = (if (playing) positionMs + now - at else positionMs).coerceAtLeast(0)

    /** Whether its host has stopped writing it (closed the app, say). */
    fun isStale(now: Long) = abs(now - at) > 25_000

    internal fun write(): String = buildJsonObject {
        put("plexhub", 1)
        put("host", host)
        put("n", n)
        put("at", at)
        if (end) {
            put("end", true)
        } else {
            put("key", key)
            put("title", title)
            put("artist", artist)
            put("pos", (positionMs / 100.0).roundToLong() / 10.0)
            put("playing", playing)
            put("next", next)
        }
    }.toString()

    internal companion object {
        fun read(text: String): Session? {
            val v = obj(text) ?: return null
            if (v["plexhub"].long == 0L) return null
            return Session(
                v["host"].text, v["n"].long, v["at"].long, v["key"].text, v["title"].text, v["artist"].text,
                ((v["pos"].number ?: 0.0) * 1000).toLong(), v["playing"].flag, v["next"].text, v["end"].flag,
            )
        }

        fun obj(text: String): JsonObject? = try {
            json.parseToJsonElement(text) as? JsonObject
        } catch (e: IllegalArgumentException) {
            null
        }
    }
}

/** A listening session this account is in, and what it plays. */
class Invite(val playlist: String, val session: Session)

/** A song a friend is playing from this server now, in any Plex app. */
data class Listening(
    val userId: String,
    val user: String,
    val key: String,
    val title: String,
    val artist: String,
    val thumb: String,
    val positionMs: Long,
    val playing: Boolean,
    /** What they play it on. */
    val player: String,
)

/**
 * The people the server is shared with: giving them songs, and listening together.
 *
 * plex.tv tells the server's owner who they are, with each one's own sign-in for this server. So a
 * playlist can be made in a friend's account, and shows in all their Plex apps. Those sign-ins stay
 * in memory here.
 *
 * Listening together needs nothing but the server too. The host keeps a playlist "Listening with …"
 * in each listener's account, whose description says what's playing ([Session]). A listener's Plexora
 * reads it every few seconds and plays along, and writes when it last did ("heard") beside it.
 * Taking the playlist away ends the session.
 */
class Friends(private val plex: PlexClient, private val now: () -> Long = System::currentTimeMillis) {
    @Volatile
    private var tokens: Map<String, String> = emptyMap()
    private var me: Pair<String, String>? = null

    /** The signed-in user's name, as friends know them. */
    @Synchronized
    fun me(): String {
        val s = plex.settings.plex
        me?.takeIf { it.first == s.token }?.let { return it.second }
        val name = try {
            plex.account().name
        } catch (e: PlexException) {
            ""
        }
        if (name.isNotEmpty()) me = s.token to name
        return name.ifEmpty { s.serverName.ifEmpty { PRODUCT } }
    }

    /** Everyone the server is shared with. Only its owner can see them. */
    fun all(): List<Friend> {
        val server = plex.settings.plex.serverId
        val shared = try {
            tags(plex.plexTvText("/api/servers/$server/shared_servers"), "SharedServer")
        } catch (e: PlexException) {
            throw PlexException("Only your Plex server's owner can see who it's shared with. (${e.message})", e)
        }
        val users = try {
            tags(plex.plexTvText("/api/users"), "User").associateBy { it("id") }
        } catch (e: PlexException) {
            emptyMap() // (only their names and pictures)
        }
        val found = shared.filter { it("userID").isNotEmpty() && it("accessToken").isNotEmpty() }.distinctBy { it("userID") }
        tokens = found.associate { it("userID") to it("accessToken") }
        return found.map { s ->
            val u = users[s("userID")] ?: { "" }
            fun first(vararg names: String) = names.firstOrNull { it.isNotBlank() }?.trim().orEmpty()
            val username = first(s("username"), u("username"))
            Friend(s("userID"), first(u("title"), username, s("email"), "Friend"), username, u("thumb"), u("home") == "1")
        }.sortedBy { it.name.lowercase() }
    }

    /** The attributes of every element called [name]. */
    private fun tags(xml: String, name: String): List<(String) -> String> {
        val found = try {
            DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(InputSource(StringReader(xml))).getElementsByTagName(name)
        } catch (e: org.xml.sax.SAXException) {
            throw PlexException("plex.tv sent something that couldn't be read.", e)
        }
        return List(found.length) { i -> { a: String -> (found.item(i) as org.w3c.dom.Element).getAttribute(a) } }
    }

    /** The playlists in a friend's account. */
    private fun of(friend: String): Playlists {
        if (friend !in tokens) all()
        return Playlists(plex, tokens[friend] ?: throw PlexException("That friend no longer has your Plex server."))
    }

    private fun Playlists.titled(title: String) = raw().find { it.title == title && !it.smart }?.key

    /** Puts songs in a new playlist of a friend's, or with [append], at the end of the one called that. */
    fun give(friend: String, title: String, songs: List<String>, append: Boolean) {
        val theirs = of(friend)
        val there = if (append) theirs.titled(title) else null
        if (there != null) theirs.add(there, songs) else theirs.create(title, songs)
    }

    // ---------- listening together: the host ----------

    /** Starts a session with these friends: the playlist of each one that could be reached. */
    fun open(friends: List<String>, s: Session): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        var failed: PlexException? = null
        for (f in friends) {
            try {
                val theirs = of(f)
                // (one left from before is used again)
                val list = theirs.titled(SESSION + s.host) ?: theirs.create(SESSION + s.host, listOf(s.key))
                theirs.describe(list, s.write())
                out[f] = list
            } catch (e: PlexException) {
                failed = e
            }
        }
        if (out.isEmpty()) failed?.let { throw it }
        return out
    }

    /** Tells the listeners, and gives when each last checked in. */
    fun push(playlists: Map<String, String>, s: Session): Map<String, Long> {
        val heard = HashMap<String, Long>()
        for ((f, list) in playlists) {
            try {
                val theirs = of(f)
                val at = theirs.description(list)?.let(Session::obj)["heard"].long
                if (at > 0) heard[f] = at
                theirs.describe(list, if (at > 0) heardAt(s.write(), at) else s.write())
            } catch (e: PlexException) {
                // (the next one tries again)
            }
        }
        return heard
    }

    /** Ends the session: says so, then takes the playlists away. */
    fun close(playlists: Map<String, String>, host: String) {
        val end = Session(host, now(), now(), end = true).write()
        for ((f, list) in playlists) {
            try {
                of(f).apply { describe(list, end); delete(list) }
            } catch (e: PlexException) {
                // Its listener sees that nothing's written any more.
            }
        }
    }

    // ---------- listening together: a listener ----------

    private val mine = Playlists(plex)

    /** The sessions this account is in that are going on now. */
    fun invites(): List<Invite> = mine.raw().filter { it.title.startsWith(SESSION) }
        .mapNotNull { p -> Session.read(p.summary)?.takeIf { !it.end && !it.isStale(now()) }?.let { Invite(p.key, it) } }

    /** What a session plays now; null once it's over. */
    fun read(playlist: String): Session? {
        val text = mine.description(playlist) ?: return null
        return (Session.read(text) ?: throw PlexException("That session couldn't be read.")).takeIf { !it.end }
    }

    /** Checks in, so that the host sees who's there. */
    fun checkIn(playlist: String) {
        val text = mine.description(playlist) ?: return
        if (Session.read(text)?.end == false) mine.describe(playlist, heardAt(text, now()))
    }

    private fun heardAt(state: String, at: Long) = JsonObject(Session.obj(state).orEmpty() + ("heard" to JsonPrimitive(at))).toString()

    /** What friends are playing from this server now. Only its owner can see that. */
    fun listening(): List<Listening> = plex.itemsOf(plex.get("/status/sessions"))
        .filter { it["type"].text == "track" && it["ratingKey"].text.isNotEmpty() && it["User"]["id"].text.let { id -> id.isNotEmpty() && id != OWNER } }
        .map { t ->
            fun JsonElement?.first(vararg names: String) = names.map { this[it].text }.firstOrNull { it.isNotEmpty() }.orEmpty()
            Listening(
                t["User"]["id"].text, t["User"]["title"].text.ifEmpty { "A friend" }, t["ratingKey"].text, t["title"].text, t["grandparentTitle"].text,
                t.first("parentThumb", "thumb"), t["viewOffset"].long, t["Player"]["state"].text != "paused", t["Player"].first("title", "product"),
            )
        }

    internal companion object {
        /** How a session's playlist is titled, before the host's name. */
        const val SESSION = "Listening with "

        fun isSession(p: Playlist) = p.title.startsWith(SESSION) && Session.read(p.summary) != null
    }
}
