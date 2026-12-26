package com.plexora.app

import android.app.Application
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.Player
import com.plexora.app.player.MusicPlayer
import com.plexora.core.Adopted
import com.plexora.core.Order
import com.plexora.core.PlexClient
import com.plexora.core.PlexClient.PlayState
import com.plexora.core.RemoteControl
import com.plexora.core.ServerQueue
import com.plexora.core.Shown
import kotlin.math.roundToInt

/** Lets other devices control the music here ([RemoteControl]): does what they ask, and says what plays. Used on the main thread. */
class Controlled(app: Application, plex: PlexClient, private val player: MusicPlayer, pubsub: String = "https://pubsub.plex.tv") {
    private val main = Handler(Looper.getMainLooper())
    private val audio = app.getSystemService(AudioManager::class.java)

    /** The play queue on the server that the songs came from: Plex's number for each song's place in it, by its id here. */
    private class Theirs(val id: String, val version: Long, val shuffled: Boolean, val items: Map<Long, String>)

    private var theirs: Theirs? = null

    /** What plays, and when that was, for the network's threads. */
    @Volatile private var last = Shown() to 0L

    val remote = RemoteControl(plex, BuildConfig.VERSION_NAME, ::shown, pubsub) { o -> main.post { does(o) } }

    /** Can be found and controlled from now on, if this phone has been added to the account as a player. */
    fun start() {
        if (!remote.setUp || remote.address.isNotEmpty()) return
        remote.start()
        look()
    }

    fun stop() = remote.stop()

    private fun shown(): Shown {
        val (s, at) = last
        if (s.state != PlayState.PLAYING) return s
        val ms = s.positionMs + SystemClock.elapsedRealtime() - at
        return s.copy(positionMs = if (s.durationMs > 0) ms.coerceAtMost(s.durationMs) else ms)
    }

    private fun look() {
        val s = player.state.value
        val now = s.queue.current
        val from = theirs
        val item = from?.items?.get(now?.id)
        last = Shown(
            when {
                now == null -> PlayState.STOPPED
                s.loading -> PlayState.BUFFERING
                s.playing -> PlayState.PLAYING
                else -> PlayState.PAUSED
            },
            now?.track?.key.orEmpty(), player.positionMs, player.durationMs, volume(), s.queue.shuffled || item != null && from.shuffled, s.queue.repeat,
            if (item == null) "" else from.id, if (item == null) 0 else from.version, item.orEmpty(),
        ) to SystemClock.elapsedRealtime()
    }

    private fun volume() = if (player.state.value.cast != null) player.out.deviceVolume else (audio.getStreamVolume(MUSIC) * 100f / audio.getStreamMaxVolume(MUSIC)).roundToInt()

    private fun does(o: Order) {
        when (o) {
            is Order.PlayQueue -> {
                // (sent here, it plays here, not on what this was casting to)
                player.castHome(play = false)
                player.play(o.queue.songs.map { it.second }, o.start, false, o.offsetMs)
                o.repeat?.let(player::repeat)
                came(o.queue, player.state.value.queue.items.map { it.id })
            }
            is Order.QueueChanged -> changed(o.queue)
            Order.Play -> if (!player.state.value.playing) player.toggle()
            Order.Pause -> player.out.pause()
            Order.Next -> player.next()
            Order.Previous -> player.previous()
            is Order.Seek -> player.seek(o.ms)
            is Order.Step -> player.seek((player.positionMs + o.ms).coerceIn(0, player.durationMs.coerceAtLeast(1)))
            is Order.SkipTo -> {
                val items = player.state.value.queue.items
                val id = theirs?.items?.entries?.find { it.value == o.item && o.item.isNotEmpty() }?.key?.takeIf { id -> items.any { it.id == id } }
                (id ?: items.find { it.track.key == o.key }?.id)?.let(player::jump)
            }
            is Order.Set -> {
                o.volume?.let {
                    if (player.state.value.cast != null) player.volume(it) else audio.setStreamVolume(MUSIC, (it * audio.getStreamMaxVolume(MUSIC) / 100f).roundToInt(), 0)
                }
                o.repeat?.let(player::repeat)
                o.shuffle?.let { on ->
                    theirs = theirs?.let { Theirs(it.id, it.version, on, it.items) }
                    if (on != player.state.value.queue.shuffled) player.toggleShuffle()
                }
            }
        }
        look()
        remote.changed()
    }

    private fun came(q: ServerQueue, ids: List<Long>) {
        theirs = if (q.id.isEmpty()) null else Theirs(q.id, q.version, q.shuffled, ids.zip(q.songs) { id, s -> id to s.first }.toMap())
    }

    /** Someone added, moved or took out songs. */
    private fun changed(q: ServerQueue) {
        val before = theirs?.takeIf { it.id == q.id } ?: return
        val now = player.state.value.queue.current ?: return
        val ids = before.items.entries.associate { it.value to it.key }
        var songs = q.songs.map { ids[it.first] to it.second }
        // (the song playing was taken out: it finishes first)
        val gone = songs.none { it.first == now.id }
        if (gone) songs = listOf(now.id to now.track) + songs
        player.adopt(Adopted(songs, songs.indexOfFirst { it.first == now.id }, before.items.keys))
        val on = player.state.value.queue
        val first = on.index - songs.indexOfFirst { it.first == now.id }
        came(q, on.items.drop(first + if (gone) 1 else 0).take(q.songs.size).map { it.id })
    }

    init {
        player.follow(object : Player.Listener {
            override fun onEvents(p: Player, events: Player.Events) {
                if (remote.address.isEmpty()) return
                look()
                remote.changed()
            }
        })
        main.post(object : Runnable {
            override fun run() {
                // (its place, and the volume, which nothing tells of)
                if (remote.address.isNotEmpty()) look()
                main.postDelayed(this, 1000)
            }
        })
    }

    private companion object {
        const val MUSIC = AudioManager.STREAM_MUSIC
    }
}
