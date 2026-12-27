package com.plexora.core

import kotlinx.serialization.Serializable
import java.io.File
import java.io.IOException

/** A song played to its end that the server doesn't know of. [at]: seconds since 1970. */
@Serializable
data class MissedPlay(val server: String, val key: String, val durationMs: Long, val at: Long)

/**
 * The plays Plex couldn't be told of as they happened, kept to be sent once it can be reached.
 *
 * A Plex server counts a play when it's told of a place in the first half of a song (after 0:00) and
 * then of one past 90% of it. So a play is missed when it went that way here, a report of it failed,
 * and those two didn't both arrive. Where every report arrived, whatever the server made of it stands.
 */
class MissedPlays(private val file: File, private val server: () -> String) {
    private class Play(val key: String) {
        var place = 0.0
        /** Heard in its first half, and then to its end. */
        var early = false
        var ended = false
        /** The server was told of each of those, and whether anything didn't reach it. */
        var toldEarly = false
        var toldEnd = false
        var failed = false
        var missed: MissedPlay? = null
    }

    private var kept = try {
        json.decodeFromString<List<MissedPlay>>(file.readText())
    } catch (e: IOException) {
        emptyList()
    } catch (e: IllegalArgumentException) {
        emptyList()
    }
    private var written = kept
    private var on: Play? = null
    private var before: Play? = null

    val all: List<MissedPlay> @Synchronized get() = kept

    /** Follows what's playing. Called about once a second, whether or not the server answers; [at] is in seconds since 1970. */
    @Synchronized
    fun watch(now: Playing?, at: Long) {
        val place = now?.place
        val p = on
        // (gone back after its end: played once more)
        if (p != null && (p.key != now?.key || p.ended && place != null && place < HALF)) {
            before = p
            on = null
        }
        if (now == null || place == null) return
        val q = on ?: Play(now.key).also { on = it }
        q.place = place
        if (place > 0 && place < HALF) q.early = true
        if (place >= END && q.early && !q.ended) {
            q.ended = true
            q.missed = MissedPlay(server(), now.key, now.durationMs, at)
        }
        settle(q)
    }

    /** [report] was sent to the server, and whether it [arrived]. */
    @Synchronized
    fun told(report: Playing, arrived: Boolean) {
        val place = report.place ?: return
        val last = before?.takeIf { it.key == report.key }
        val p = on?.takeIf { it.key == report.key && !(place >= END && it.place < END && last != null) } ?: last ?: return
        when {
            !arrived -> p.failed = true
            place > 0 && place < HALF -> p.toldEarly = true
            place >= END && p.toldEarly -> p.toldEnd = true
        }
        settle(p)
    }

    private fun settle(p: Play) {
        val m = p.missed ?: return
        val missed = p.failed && !p.toldEnd
        val i = kept.indexOfFirst { it === m }
        if (missed && i < 0) kept = (kept + m).takeLast(MOST)
        // (it did arrive in the end)
        if (!missed && i >= 0) kept = kept.filter { it !== m }
    }

    private fun ready(now: Playing?): List<MissedPlay> {
        val open = listOfNotNull(on, before?.takeIf { it.key == now?.key }).mapNotNull { it.missed }
        return kept.filter { m -> m.server == server() && open.none { it === m } }
    }

    /**
     * Has [send] tell the server of the plays kept for it, oldest first, a few at a time. [now] is
     * what was last reported: a play whose last report may still be sent waits. Returns whether to go
     * on straight away: there are more, and the server answers.
     */
    fun send(now: Playing?, send: (MissedPlay) -> Unit): Boolean {
        val plays = synchronized(this) { ready(now) }
        var well = true
        for (m in plays.take(AT_ONCE)) {
            try {
                send(m)
            } catch (e: NotThereException) {
                // The song has gone from the library: there's nothing to count.
            } catch (e: NoServerException) {
                return false
            } catch (e: IOException) {
                well = false
                continue // another time
            }
            synchronized(this) { kept = kept.filter { it !== m } }
            save()
        }
        return well && plays.size > AT_ONCE
    }

    /** Writes the list down, when it has changed. */
    @Synchronized
    fun save() {
        if (kept == written) return
        try {
            writeAtomic(file, json.encodeToString(kotlinx.serialization.builtins.ListSerializer(MissedPlay.serializer()), kept))
            written = kept
        } catch (e: IOException) {
            // Out of space, say: tried again at the next change.
        }
    }

    private val Playing.place: Double? get() = if (durationMs > 0) positionMs.toDouble() / durationMs else null

    private companion object {
        const val HALF = 0.5
        const val END = 0.9
        const val AT_ONCE = 20
        const val MOST = 5000
    }
}
