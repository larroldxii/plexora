package com.plexora.app

import androidx.annotation.OptIn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import com.plexora.app.player.MusicPlayer
import com.plexora.core.Friends
import com.plexora.core.Invite
import com.plexora.core.Library
import com.plexora.core.Listening
import com.plexora.core.PlexException
import com.plexora.core.Repeat
import com.plexora.core.Session
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import kotlin.math.abs

/** Friends are hearing what plays here. */
data class Hosting(
    val name: String,
    /** Each listener's playlist that carries the session. */
    val playlists: Map<String, String> = emptyMap(),
    /** When each last checked in. */
    val heard: Map<String, Long> = emptyMap(),
) {
    fun isHere(friend: String) = System.currentTimeMillis() - (heard[friend] ?: 0) < 45_000
}

/** Playing along with a friend. */
data class Following(
    val host: String,
    /** The session's playlist, or "" when it's just what [friend] plays, in whichever Plex app. */
    val playlist: String,
    val friend: String,
    val session: Session? = null,
    /** Paused here, while theirs goes on. */
    val held: Boolean = false,
)

/**
 * Listening together (see [Friends]), as the host or a listener. It goes on with the app off the
 * screen, as the music does. Used on the main thread.
 */
@OptIn(UnstableApi::class)
class Together(private val player: MusicPlayer, private val friends: Friends, private val library: Library, private val file: File) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    var hosting by mutableStateOf<Hosting?>(null)
        private set
    var following by mutableStateOf<Following?>(null)
        private set

    /** Something to tell the user. */
    var onMessage: (String) -> Unit = {}

    private var job: Job? = null

    private suspend fun <T> io(f: () -> T): T = withContext(Dispatchers.IO) { f() }

    // ---------- the host ----------

    /** There's something to tell the listeners. */
    private val changed = Channel<Unit>(Channel.CONFLATED)

    /** The session's count. From the time, so that one started again later is newer than the last. */
    private var n = 0L

    private fun now(name: String): Session {
        val s = player.state.value
        val t = s.track
        return Session(
            name, ++n, System.currentTimeMillis(), t?.key.orEmpty(), t?.title.orEmpty(), t?.artist.orEmpty(),
            player.positionMs, s.playing && t != null, s.queue.next()?.current?.track?.key.orEmpty(),
        )
    }

    /** Has these friends hear what plays here, too. Gives how many could be reached. */
    suspend fun invite(ids: List<String>): Int {
        if (player.state.value.track == null) throw PlexException("Play something first, then start listening together.")
        if (following != null) leave("")
        val new = ids.filter { it !in hosting?.playlists.orEmpty() }
        val name = hosting?.name ?: io { friends.me() }
        if (hosting == null) n = System.currentTimeMillis()
        val first = now(name)
        val got = io { friends.open(new, first) }
        val all = hosting?.playlists.orEmpty() + got
        keep(all)
        val fresh = hosting == null
        hosting = (hosting ?: Hosting(name)).copy(playlists = all)
        if (fresh) job = scope.launch { host() }
        return got.size
    }

    /** Writes what's playing as it changes, and every few seconds. */
    private suspend fun host() {
        while (true) {
            if (withTimeoutOrNull(5_000) { changed.receive() } != null) delay(300)
            val h = hosting ?: return
            val s = now(h.name)
            val heard = io { friends.push(h.playlists, s) }
            hosting = hosting?.copy(heard = heard)
        }
    }

    fun stop() {
        val h = hosting ?: return
        job?.cancel()
        hosting = null
        end(h.playlists, h.name)
    }

    private fun end(playlists: Map<String, String>, name: String) {
        scope.launch {
            io { friends.close(playlists, name) }
            if (hosting == null) keep(emptyMap())
        }
    }

    /** The session's playlists are kept, to be tidied away next time if the app is closed in the middle of it. */
    private suspend fun keep(playlists: Map<String, String>) = io {
        try {
            if (playlists.isEmpty()) file.delete() else file.writeText(Json.encodeToString(playlists))
        } catch (e: IOException) {
            // (they'd be used again by the next session)
        }
    }

    fun tidy() {
        if (hosting != null) return
        scope.launch {
            val left = io {
                try {
                    Json.decodeFromString<Map<String, String>>(file.readText())
                } catch (e: IOException) {
                    emptyMap()
                } catch (e: IllegalArgumentException) {
                    emptyMap()
                }
            }
            if (left.isNotEmpty() && hosting == null) end(left, "")
        }
    }

    // ---------- a listener ----------

    fun join(i: Invite) = follow(Following(i.session.host, i.playlist, "", i.session))

    fun join(l: Listening) = follow(Following(l.user, "", l.userId))

    private fun follow(f: Following) {
        stop()
        leave("")
        following = f
        seekAt = 0
        checkedIn = 0
        missed = 0
        queued = ""
        loaded = ""
        player.djRests = true
        player.repeat(Repeat.OFF)
        job = scope.launch {
            while (following != null) {
                step()
                delay(if (f.playlist.isEmpty()) 5_000 else 2_000)
            }
        }
    }

    fun leave(why: String = "You left the listening session.") {
        if (following == null) return
        following = null
        job?.cancel()
        player.djRests = false
        if (why.isNotEmpty()) onMessage(why)
    }

    /** Back to where they are, after a pause here. */
    fun catchUp() {
        following = following?.copy(held = false) ?: return
        seekAt = 0
        tries = 0
        scope.launch { step() }
    }

    private var seekAt = 0L
    private var checkedIn = 0L
    private var missed = 0

    /** The next song, when it was put in the queue from here. */
    private var queued = ""

    /** The host's song that was last started here, and how often. */
    private var loaded = ""
    private var tries = 0

    /** What's changed in the player is this class's doing, not the user's. */
    private var ours = false

    private fun mine(f: () -> Unit) {
        ours = true
        try {
            f()
        } finally {
            ours = false
        }
    }

    private suspend fun step() {
        val f = following ?: return
        val s = try {
            io { if (f.playlist.isEmpty()) playedBy(f) else friends.read(f.playlist) }
        } catch (e: IOException) {
            return // the server didn't answer: next time
        }
        val at = following?.takeIf { it.playlist == f.playlist && it.friend == f.friend } ?: return
        if (s == null) {
            // (between two songs, the server may have nothing for a moment)
            if (f.playlist.isEmpty() && ++missed < 3) return
            return leave("${f.host} stopped playing.")
        }
        missed = 0
        if (s.n < (at.session?.n ?: 0)) return
        val time = System.currentTimeMillis()
        if (s.isStale(time)) return leave("${f.host} isn't sharing any more.")
        following = at.copy(session = s)
        if (f.playlist.isNotEmpty() && time - checkedIn > 15_000) {
            checkedIn = time
            scope.launch {
                try {
                    io { friends.checkIn(f.playlist) }
                } catch (e: IOException) {
                    // next time
                }
            }
        }
        if (!at.held) playAlong(s, exact = f.playlist.isNotEmpty())
    }

    /** What a friend plays in another app, as a session's state. */
    private fun playedBy(f: Following): Session? = friends.listening().find { it.userId == f.friend }?.let {
        val time = System.currentTimeMillis()
        Session(f.host, time, time, it.key, it.title, it.artist, it.positionMs, it.playing)
    }

    /**
     * Plays the host's song at their place, with the one after it lined up so that it follows on
     * without a gap. Not [exact]: only which song is known well, so the rest is left alone.
     */
    private suspend fun playAlong(s: Session, exact: Boolean) {
        val exo = player.exo
        val now = player.state.value.track?.key
        if (s.key.isEmpty()) {
            if (exo.playWhenReady) mine { exo.pause() }
            return
        }
        val time = System.currentTimeMillis()
        if (now != s.key) {
            // Here the next song has begun, and there it's about to.
            val length = player.state.value.queue.items.find { it.track.key == s.key }?.track?.durationMs ?: Long.MAX_VALUE
            if (now == s.next && now == queued && s.positionAt(time) > length - 8_000) return
            // (a song that can't be played here isn't tried again and again)
            if (s.key != loaded) tries = 0
            loaded = s.key
            if (tries >= 3) return
            val list = songs(s.key, s.next)
            val latest = following ?: return
            // (it may have moved on, or been paused here, meanwhile)
            if (latest.held || latest.session?.key != s.key) return
            if (list.firstOrNull()?.key != s.key) return
            tries++
            queued = list.getOrNull(1)?.key.orEmpty()
            mine { player.play(list, 0, false, s.positionAt(System.currentTimeMillis()), paused = !s.playing) }
            seekAt = System.currentTimeMillis()
            return
        }
        if (!exact) return
        mine {
            if (s.playing != exo.playWhenReady) if (s.playing) exo.play() else exo.pause()
            val want = s.positionAt(time)
            if (time - seekAt > 5_000 && abs(player.positionMs - want) > 2_000) {
                player.seek(want)
                seekAt = time
            }
        }
        val next = player.state.value.queue.upNext.map { it.track.key }
        if (s.next != next.firstOrNull().orEmpty() && (next.isEmpty() || next == listOf(queued))) {
            val list = songs(s.next)
            if (following?.session?.key != s.key || player.state.value.track?.key != s.key) return
            queued = list.firstOrNull()?.key.orEmpty()
            mine {
                player.clearUpNext()
                player.addLast(list)
            }
        }
    }

    private suspend fun songs(vararg keys: String) = keys.filter { it.isNotEmpty() }.let { k ->
        try {
            if (k.isEmpty()) emptyList() else io { library.songs(k) }
        } catch (e: IOException) {
            emptyList() // next time
        }
    }

    init {
        player.exo.addListener(object : Player.Listener {
            override fun onMediaItemTransition(item: MediaItem?, reason: Int) {
                changed.trySend(Unit)
                val f = following ?: return
                val key = player.state.value.track?.key
                if (!ours && key != f.session?.key && key != queued) leave("You left ${f.host}'s music to play your own.")
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                changed.trySend(Unit)
                val f = following ?: return
                if (ours) return
                if (!playWhenReady) following = f.copy(held = true) else if (f.held) catchUp()
            }

            override fun onPositionDiscontinuity(old: Player.PositionInfo, new: Player.PositionInfo, reason: Int) {
                if (reason == Player.DISCONTINUITY_REASON_SEEK) changed.trySend(Unit)
            }
        })
    }
}
