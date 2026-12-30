package com.plexora.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import com.plexora.core.Playlist
import com.plexora.core.SongPicker
import com.plexora.core.Track
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import java.io.IOException

/**
 * A playlist built song by song from [seed]: others like it play one at a time, each over and over until
 * it's added or skipped. It's made in Plex with the first one added, and [seed] goes in too.
 * Or more songs for a playlist that's there already, [to], which [have] these: then others like those.
 * It's all in the full-screen player, which opens with the first song: closing that ends it.
 * (buildStart in ui/js/10-playlists.js has the same.)
 */
class SongBySong(private val model: AppModel, val seed: Track, val title: String, private val to: Playlist? = null, private val have: List<Track> = emptyList()) {
    private val picker = SongPicker(model.parts.songsLike, seed, have = have)

    /** The song to add or skip. */
    var now by mutableStateOf<Track?>(null)
        private set

    /** The songs in the playlist, as they were added: only [seed] until it's made. */
    var kept by mutableStateOf(have.ifEmpty { listOf(seed) })
        private set

    /** How many songs are in the playlist: none until it's made. */
    val songs get() = if (to != null || kept.size > 1) kept.size else 0
    var busy by mutableStateOf(true)
        private set

    /** Why there's no song to try, when Plex couldn't say. */
    var problem by mutableStateOf("")
        private set

    /** Plex has no more songs like these. */
    var over by mutableStateOf(false)
        private set

    /** Whether there's a song to add or skip now. */
    val can get() = !busy && now != null && !over && problem.isEmpty()

    /** Whether another one can be asked for. */
    val canSkip get() = !busy && !over

    val count get() = if (songs == 0) "Starts with “${seed.title}”" else "${"%,d".format(songs)} ${if (songs == 1) "song" else "songs"} in the playlist"

    /** Why there's no song to add or skip, or nothing. */
    val says
        get() = when {
            problem.isNotEmpty() -> problem
            over -> "Plex has no more songs like ${if (songs > 0) "these" else "“${seed.title}”"}."
            now == null -> "Finding a song like it…"
            else -> ""
        }

    private var key = to?.key.orEmpty()
    private var ended = false
    private val from = model.page
    private var shown = false

    /** The player was opened for this, and not there already. */
    private var opened = false
    private var adding: Job? = null
    private val watch = model.act {
        // Something else was played meanwhile, from a widget or a car: that goes on.
        model.player.state.collect { s -> now?.let { if (s.track?.key != it.key && !over) { opened = false; finish() } } }
    }

    init {
        next()
    }

    fun next() {
        busy = true
        problem = ""
        model.act {
            val t = try {
                model.io { picker.next() }
            } catch (e: IOException) {
                problem = e.message ?: "Plex didn't answer."
                null
            }
            if (ended) return@act
            busy = false
            if (t == null) {
                over = problem.isEmpty()
                if (now != null && model.player.state.value.playing) model.player.toggle()
            } else {
                now = t
                model.player.tryOut(t)
                if (!shown) show(t)
            }
        }
    }

    private fun show(t: Track) {
        shown = true
        model.act {
            model.player.state.first { it.track?.key == t.key }
            if (ended) return@act
            opened = !model.playerOpen
            model.playerOpen = true
            snapshotFlow { model.playerOpen }.first { !it }
            finish()
        }
    }

    fun add() {
        val t = now ?: return
        if (busy) return
        busy = true
        adding = model.act {
            try {
                model.io {
                    if (key.isEmpty()) key = model.parts.playlists.create(title, listOf(seed.key, t.key))
                    else model.parts.playlists.add(key, listOf(t.key))
                }
            } catch (e: IOException) {
                // (the song plays on, to try again)
                busy = false
                throw e
            }
            picker.added(t)
            kept = kept + t
            if (!ended) next()
        }
    }

    /** The end of it: the playlist opens, if there is one. */
    fun finish() {
        if (ended) return
        ended = true
        if (model.building === this) model.building = null
        if (opened) model.playerOpen = false
        model.player.triedOut()
        model.act {
            adding?.join()
            watch.cancel()
            if (to != null) {
                val n = kept.size - have.size
                if (n > 0) {
                    model.say("Added $n ${if (n == 1) "song" else "songs"} to ${to.title}.", null)
                    model.playlistChanged(key)
                }
                return@act
            }
            if (key.isEmpty()) return@act model.say("No songs were added, so no playlist was made.", null)
            model.say("Saved \"$title\" with $songs songs.", null)
            model.reloadPlaylists()
            val made = model.io { model.parts.playlists.all() }.find { it.key == key }
            // (not over a page that was opened from the player)
            if (made != null && model.page == from) model.open(Page.PlaylistPage(made))
        }
    }
}
