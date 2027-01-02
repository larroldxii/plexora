package com.plexora.app

import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import com.plexora.app.player.MusicPlayer
import com.plexora.core.CarryOn
import com.plexora.core.Queue
import java.io.IOException

/** Tells Plex what plays here, so that the user's other devices can carry on with it ([CarryOn]). */
class Carrying(private val carry: CarryOn, private val connected: () -> Boolean) {
    private val main = Handler(Looper.getMainLooper())
    private val net = Handler(HandlerThread("plexora-carry").apply { start() }.looper)
    private lateinit var player: MusicPlayer

    private data class Now(val queue: Queue, val positionMs: Long, val playing: Boolean, val over: Boolean) {
        fun like(o: Now) = playing == o.playing && over == o.over && queue.index == o.queue.index && queue.repeat == o.queue.repeat && queue.from == o.queue.from &&
            (queue.items === o.queue.items || queue.items.map { it.id } == o.queue.items.map { it.id })
    }

    private var noted: Now? = null

    /** A queue from last time that hasn't been played isn't news. */
    private var played = false
    private var sentAt = 0L
    private var due = 0L
    private val send = Runnable { tell() }

    fun follow(p: MusicPlayer) {
        player = p
        p.onSaved = { q, at, over -> note(Now(q, at, p.out.playWhenReady && !over, over)) }
    }

    private fun note(now: Now) {
        if (now.playing) played = true
        // (listening along with a friend, they say what plays)
        if (!played || !carry.on || player.djRests || !connected()) return
        val was = noted
        val same = was != null && now.like(was)
        if (same && kotlin.math.abs(now.positionMs - was.positionMs) < 1000) return
        noted = now
        net.post { carry.played() }
        val at = SystemClock.elapsedRealtime()
        val then = at + if (!now.playing) 300 else if (same) (sentAt + EVERY_MS - at).coerceAtLeast(0) else 3000
        if (due != 0L && due <= then) return
        main.removeCallbacks(send)
        due = then
        main.postDelayed(send, then - at)
    }

    private fun tell() {
        due = 0
        sentAt = SystemClock.elapsedRealtime()
        noted?.let(::tell)
    }

    private fun tell(now: Now) = net.post {
        try {
            carry.send(now.queue, now.positionMs, now.playing, now.over)
        } catch (e: IOException) {
            // (with the next change, or when Plexora is come back to)
        }
    }

    /** What played while Plex couldn't be told. */
    fun catchUp() {
        if (!carry.unsent || due != 0L || player.trying) return
        val s = player.state.value
        tell(Now(s.queue, player.positionMs, s.playing, s.queue.current == null))
    }

    private companion object {
        /** While it plays. */
        const val EVERY_MS = 30_000L
    }
}
