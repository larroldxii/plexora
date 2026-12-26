package com.plexora.core

import com.plexora.core.PlexClient.PlayState
import kotlin.math.abs

/** What's playing at one moment. */
data class Playing(val key: String, val state: PlayState, val positionMs: Long, val durationMs: Long)

/**
 * Tells the Plex server what plays here, so it shows in the server's Dashboard and the server counts
 * the play: when anything changes, and every few seconds while playing. Call [tick] about once a
 * second. [send] gives a reason when playback was stopped from the Dashboard; [onStopped] gets it.
 */
class PlayReporter(private val send: (Playing) -> String?, private val onStopped: (String) -> Unit) {
    private var sent: Playing? = null
    private var sentAt = 0L
    private var seen: Playing? = null

    /** The song stopped from the Dashboard: not reported again until it's played again. */
    private var stopped = ""

    fun tick(now: Playing?, atMs: Long) {
        if (stopped.isNotEmpty()) {
            if (now?.key == stopped && now.state != PlayState.PLAYING) return
            stopped = ""
        }
        // Stopped, or on to another song: end the last one's session where it was last seen.
        sent?.let { last ->
            if (now?.key != last.key) {
                send((seen?.takeIf { it.key == last.key } ?: last).copy(state = PlayState.STOPPED))
                sent = null
            }
        }
        if (now != null && due(now, atMs)) {
            val why = send(now)
            if (why != null) {
                stopped = now.key
                sent = null
                seen = null
                onStopped(why)
                send(now.copy(state = PlayState.STOPPED))
                return
            }
            sent = now
            sentAt = atMs
        }
        seen = now
    }

    private fun due(now: Playing, atMs: Long): Boolean {
        val last = sent ?: return true
        val since = atMs - sentAt
        val expected = last.positionMs + if (last.state == PlayState.PLAYING) since else 0
        val every = if (now.state == PlayState.PLAYING) 5_000 else 30_000
        return now.state != last.state || since >= every || abs(now.positionMs - expected) > 3_000
    }
}
