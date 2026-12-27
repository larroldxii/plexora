package com.plexora.app.player

import android.annotation.SuppressLint
import android.content.Context
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.DeviceInfo
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.plexora.core.Adopted
import com.plexora.core.CastLink
import com.plexora.core.PlexClient.PlayState
import com.plexora.core.QueueItem
import com.plexora.core.Repeat
import com.plexora.core.Said
import com.plexora.core.TakenOverException
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

/**
 * What's cast to, as a media3 player, so that [MusicPlayer], the notification, the lock screen and
 * the volume buttons treat it like ExoPlayer. It shows what it was asked to do at once, passes that
 * on, and follows what the other side says. Used on the main thread; the network has its own.
 */
@OptIn(UnstableApi::class)
class CastPlayer(
    app: Context,
    val link: CastLink,
    /** The queue's songs, by the ids their media items have. */
    private val songs: (Long) -> QueueItem?,
    /** The other side has changed its queue: gives the songs' ids here, once it has been taken over. */
    private val onQueue: (Adopted) -> Unit,
    private val shuffled: () -> Boolean,
    /** Shuffle was turned on or off there. The order is made here, and sent over. */
    private val onShuffle: () -> Unit,
    private val onRepeat: (Repeat) -> Unit,
    private val onProblem: (String) -> Unit,
    /** It can't be reached any more, or ([taken]) plays something else. */
    private val onGone: (taken: Boolean) -> Unit,
) : SimpleBasePlayer(Looper.getMainLooper()) {
    private val main = Handler(Looper.getMainLooper())
    private val work = Executors.newSingleThreadExecutor { Thread(it, "plexora-cast") }
    private var watcher: Thread? = null

    private var media = emptyList<MediaItem>()
    private var on = 0
    private var repeat = REPEAT_MODE_OFF
    private var wanted = false
    private var status = STATE_IDLE
    private var position = 0L
    private var positionAt = 0L
    private var volume: Int? = null

    // What there is to pass on (see [flush]).
    private var send = false
    private var skip = false
    private var edited = false
    private var seek = false
    private var toggled = false
    private var planned = false

    /** Whether it plays, as far as is known, also when that's no longer what's shown. */
    private var sounding = false
    private var stoppedAt = 0L

    /** Where the song was when it was last heard of. */
    private var heardAt = 0L

    /** Goes up with each command, so that an answer from before one isn't taken for one after. */
    @Volatile private var turn = 0
    private var busy = 0

    /** Until these, what the other side says can be from before what was asked of it. */
    private var skipUntil = 0L
    private var changeUntil = 0L
    private var volumeUntil = 0L

    /** Shuffle and repeat, as last sent there, and as it last said: only a change there counts. */
    private var sentModes: Pair<Boolean, Repeat>? = null
    private var saidShuffled: Boolean? = null
    private var saidRepeat: Repeat? = null
    private var modesUntil = 0L

    @Volatile private var over = false

    // A speaker is walked through the queue from here, so the phone has to stay awake for it.
    private val wake = app.getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "plexora:cast").apply { setReferenceCounted(false) }
    @Suppress("DEPRECATION")
    private val wifi = app.applicationContext.getSystemService(WifiManager::class.java)
        .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "plexora:cast").apply { setReferenceCounted(false) }

    @SuppressLint("WakelockTimeout")
    private fun stayAwake() {
        val on = link.led && wanted && !over && (status == STATE_READY || status == STATE_BUFFERING)
        if (on == wake.isHeld) return
        if (on) wake.acquire() else wake.release()
        if (on) wifi.acquire() else wifi.release()
    }

    private fun now() = SystemClock.elapsedRealtime()

    private fun at(): Long {
        val p = position + if (wanted && status == STATE_READY) now() - positionAt else 0
        val length = length()
        return if (length > 0) p.coerceAtMost(length) else p
    }

    private fun length() = media.getOrNull(on)?.mediaMetadata?.durationMs ?: 0

    private fun moveTo(ms: Long) {
        position = ms
        positionAt = now()
    }

    private fun changed() {
        invalidateState()
        stayAwake()
    }

    override fun getState(): State = State.Builder()
        .setAvailableCommands(COMMANDS)
        .setPlayWhenReady(wanted, PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
        .setPlaybackState(if (media.isEmpty() && status != STATE_ENDED) STATE_IDLE else status)
        .setRepeatMode(repeat)
        .setPlaylist(
            media.map {
                MediaItemData.Builder(it.mediaId).setMediaItem(it).setIsSeekable(true)
                    .setDurationUs(it.mediaMetadata.durationMs?.takeIf { ms -> ms > 0 }?.times(1000) ?: C.TIME_UNSET).build()
            },
        )
        .setCurrentMediaItemIndex(if (media.isEmpty()) C.INDEX_UNSET else on)
        .setContentPositionMs { at() }
        .setDeviceInfo(REMOTE)
        .setDeviceVolume(volume ?: 0)
        .build()

    // ---------- what it's asked to do ----------

    private fun done(): ListenableFuture<*> {
        stayAwake()
        if (!planned) {
            planned = true
            // (several things asked for in a row are one command there)
            main.post { planned = false; flush() }
        }
        return Futures.immediateVoidFuture()
    }

    override fun handleSetMediaItems(mediaItems: List<MediaItem>, startIndex: Int, startPositionMs: Long): ListenableFuture<*> {
        media = mediaItems
        on = startIndex.coerceIn(0, mediaItems.lastIndex.coerceAtLeast(0))
        moveTo(startPositionMs.coerceAtLeast(0))
        if (media.isEmpty()) return handleStop()
        send = true
        if (status != STATE_IDLE) status = STATE_BUFFERING
        return done()
    }

    override fun handleAddMediaItems(index: Int, mediaItems: List<MediaItem>) = edit(media.take(index) + mediaItems + media.drop(index))
    override fun handleRemoveMediaItems(fromIndex: Int, toIndex: Int) = edit(media.take(fromIndex) + media.drop(toIndex))
    override fun handleReplaceMediaItems(fromIndex: Int, toIndex: Int, mediaItems: List<MediaItem>) = edit(media.take(fromIndex) + mediaItems + media.drop(toIndex))

    private fun edit(new: List<MediaItem>): ListenableFuture<*> {
        val id = media.getOrNull(on)?.mediaId
        media = new
        on = new.indexOfFirst { it.mediaId == id }.takeIf { it >= 0 } ?: on.coerceIn(0, new.lastIndex.coerceAtLeast(0))
        edited = true
        return done()
    }

    override fun handlePrepare(): ListenableFuture<*> {
        if (media.isNotEmpty() && status == STATE_IDLE) {
            status = STATE_BUFFERING
            send = true
        }
        return done()
    }

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
        moveTo(at())
        wanted = playWhenReady
        toggled = true
        return done()
    }

    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
        val to = if (mediaItemIndex == C.INDEX_UNSET) on else mediaItemIndex
        if (to !in media.indices) return done()
        val ended = status == STATE_ENDED
        if (to != on || ended) skip = true else seek = true
        on = to
        moveTo(if (positionMs == C.TIME_UNSET) 0 else positionMs)
        if (skip && position > 0 || ended) send = true
        if (status != STATE_IDLE && (skip || ended)) status = STATE_BUFFERING
        return done()
    }

    override fun handleSetRepeatMode(repeatMode: Int): ListenableFuture<*> {
        repeat = repeatMode
        edited = true
        return done()
    }

    /** Shuffle was turned on or off here, which may have left the songs as they were. */
    fun modeChanged() {
        edited = true
        done()
    }

    override fun handleStop(): ListenableFuture<*> {
        status = STATE_IDLE
        send = false
        tell { stop() }
        return done()
    }

    override fun handleSetDeviceVolume(deviceVolume: Int, flags: Int): ListenableFuture<*> {
        val v = deviceVolume.coerceIn(0, 100)
        volume = v
        volumeUntil = now() + 2500
        tell { volume(v) }
        return Futures.immediateVoidFuture()
    }

    override fun handleIncreaseDeviceVolume(flags: Int) = louder(STEP, flags)
    override fun handleDecreaseDeviceVolume(flags: Int) = louder(-STEP, flags)

    /** (not before it has said how loud it is: it would jump) */
    private fun louder(by: Int, flags: Int): ListenableFuture<*> = volume?.let { handleSetDeviceVolume(it + by, flags) } ?: Futures.immediateVoidFuture()

    override fun handleRelease(): ListenableFuture<*> {
        end(stop = true)
        return Futures.immediateVoidFuture()
    }

    /** Lets go of it. With [stop] it stops playing too. */
    fun end(stop: Boolean) {
        if (over) return
        over = true
        stayAwake()
        watcher?.interrupt()
        if (stop) work.execute {
            try {
                link.stop()
            } catch (e: IOException) {
                // it's gone, then
            }
        }
        work.shutdown()
    }

    private fun repeats() = when (repeat) {
        REPEAT_MODE_ONE -> Repeat.ONE
        REPEAT_MODE_ALL -> Repeat.ALL
        else -> Repeat.OFF
    }

    private fun queue() = media.mapNotNull { songs(it.mediaId.toLong()) }

    /** Passes on what has been asked for since the last time. */
    private fun flush() {
        if (over || media.isEmpty() || status == STATE_IDLE) return
        // Paused, another song is only shown: it's sent over when it's to play.
        if (skip && !wanted) send = true
        val items = queue()
        val i = items.indexOfFirst { "${it.id}" == media[on].mediaId }
        if (i < 0) return
        val r = repeats()
        val ms = position
        val sh = shuffled()
        if (sentModes != sh to r) {
            sentModes = sh to r
            modesUntil = now() + 4000
        }
        when {
            send -> if (wanted) {
                send = false
                sounding = true
                skipUntil = now() + 8000
                tell(playing = true) { shuffled(sh); play(items, i, ms, r) }
            } else if (sounding) {
                sounding = false
                tell { pause() }
            }
            skip -> {
                skipUntil = now() + 5000
                tell { shuffled(sh); skipTo(items, i, r); update(items, i, r) }
                if (toggled && !link.led) tell { resume() }
            }
            else -> {
                if (edited) tell { shuffled(sh); update(items, i, r) }
                if (seek) tell { seek(ms) }
                if (toggled) if (wanted) tell { resume() } else tell { pause() }
                if (seek || toggled) changeUntil = now() + 2500
            }
        }
        skip = false
        edited = false
        seek = false
        toggled = false
    }

    private fun tell(playing: Boolean = false, what: CastLink.() -> Unit) {
        if (over) return
        turn++
        busy++
        try {
            work.execute {
                val problem = try {
                    link.what()
                    null
                } catch (e: IOException) {
                    e.message ?: "${link.target.name} didn't take that."
                }
                main.post {
                    busy--
                    if (over) return@post
                    if (problem != null) {
                        if (playing) {
                            status = STATE_IDLE
                            wanted = false
                            changed()
                        }
                        onProblem(problem)
                    }
                    if (watcher == null) watch()
                }
            }
        } catch (e: RejectedExecutionException) {
            busy--
        }
    }

    // ---------- what it says ----------

    /** Asks it about once a second what it's doing (Plex players answer when there's news). */
    private fun watch() {
        watcher = Thread({
            var unheard: Long? = null
            while (!over) {
                val t = turn
                // (this clock stands still while the phone sleeps, when it can't be heard)
                val begun = System.nanoTime()
                try {
                    val said = link.look()
                    unheard = null
                    main.post { if (!over && (!link.led || t == turn && busy == 0)) heard(said) }
                } catch (e: TakenOverException) {
                    main.post { gone(taken = true) }
                    return@Thread
                } catch (e: IOException) {
                    val since = unheard ?: begun.also { unheard = it }
                    if (System.nanoTime() - since > LOST_AFTER_NS) {
                        main.post { gone(taken = false) }
                        return@Thread
                    }
                }
                val rest = (if (unheard == null) 900 else 2000) - (System.nanoTime() - begun) / 1_000_000
                try {
                    if (rest > 0) Thread.sleep(rest)
                } catch (e: InterruptedException) {
                    return@Thread
                }
            }
        }, "plexora-cast-watch").apply { isDaemon = true; start() }
    }

    private fun gone(taken: Boolean) {
        if (over) return
        // (it was shown moving on meanwhile: back to where it was last heard of)
        wanted = false
        moveTo(heardAt)
        changed()
        onGone(taken)
    }

    private fun heard(s: Said) {
        val time = now()
        heardAt = if (s.state == PlayState.STOPPED) heardAt else s.positionMs
        if (s.volume != null && time > volumeUntil) volume = s.volume
        s.queue?.let(onQueue)
        val i = s.item?.let { id -> media.indexOfFirst { it.mediaId == "$id" } } ?: on
        when {
            // (nothing has been sent since it stopped, or the queue changed here)
            send || status == STATE_IDLE || i < 0 -> {}
            // Just skipped: until it's on that song, what it says is about the one before.
            time < skipUntil && (i != on || s.state == PlayState.STOPPED) -> {}
            else -> follow(s, i, time)
        }
        changed()
        modes(s, time)
    }

    /** Shuffle or repeat was changed there. */
    private fun modes(s: Said, time: Long) {
        if (busy > 0 || time < modesUntil) return
        val shuffle = s.shuffled != null && saidShuffled != null && s.shuffled != saidShuffled && s.shuffled != shuffled()
        val again = s.repeat?.takeIf { saidRepeat != null && it != saidRepeat && it != repeats() }
        saidShuffled = s.shuffled ?: saidShuffled
        saidRepeat = s.repeat ?: saidRepeat
        if (shuffle) onShuffle()
        again?.let(onRepeat)
    }

    private fun follow(s: Said, i: Int, time: Long) {
        skipUntil = 0
        val playing = s.state == PlayState.PLAYING || s.state == PlayState.BUFFERING
        // (between two songs, a player may say it has stopped)
        if (s.state != PlayState.STOPPED) stoppedAt = 0 else if (stoppedAt == 0L) stoppedAt = time
        if (s.state == PlayState.STOPPED && !link.led && time - stoppedAt < 2500) return
        sounding = playing
        if (i != on) {
            on = i
            status = STATE_READY
            moveTo(s.positionMs)
            changeUntil = 0
            // (a long queue goes over bit by bit)
            if (!link.led) edited = true.also { done() }
        }
        if (s.state == PlayState.STOPPED) {
            val ended = length() - at() < 5000
            moveTo(at())
            if (ended && on < media.lastIndex) {
                // It has played all that it was given.
                on++
                moveTo(0)
                send = true
                status = STATE_BUFFERING
                done()
            } else {
                status = if (ended) STATE_ENDED else STATE_IDLE
                if (!ended) wanted = false
            }
            return
        }
        if (time < changeUntil && (playing != wanted || kotlin.math.abs(s.positionMs - at()) > 3000)) return
        wanted = playing
        status = if (s.state == PlayState.BUFFERING) STATE_BUFFERING else STATE_READY
        // (it's told in steps, and a little late: only what's really off is put right)
        if (!playing || kotlin.math.abs(s.positionMs - at()) > 1500) moveTo(s.positionMs)
    }

    /** Shows the songs of the other side's own queue, which it has already. [theirs]: the ids of those. */
    fun adopt(items: List<MediaItem>, index: Int, theirs: List<Long>) {
        media = items
        on = index
        link.named(theirs)
        changed()
    }

    private companion object {
        const val STEP = 4
        const val LOST_AFTER_NS = 30_000_000_000
        val REMOTE: DeviceInfo = DeviceInfo.Builder(DeviceInfo.PLAYBACK_TYPE_REMOTE).setMinVolume(0).setMaxVolume(100).build()
        val COMMANDS: Player.Commands = Player.Commands.Builder().addAll(
            COMMAND_PLAY_PAUSE, COMMAND_PREPARE, COMMAND_STOP, COMMAND_SEEK_TO_DEFAULT_POSITION, COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
            COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM, COMMAND_SEEK_TO_PREVIOUS, COMMAND_SEEK_TO_NEXT_MEDIA_ITEM, COMMAND_SEEK_TO_NEXT, COMMAND_SEEK_TO_MEDIA_ITEM,
            COMMAND_SET_REPEAT_MODE, COMMAND_GET_CURRENT_MEDIA_ITEM, COMMAND_GET_TIMELINE, COMMAND_GET_METADATA, COMMAND_SET_MEDIA_ITEM,
            COMMAND_CHANGE_MEDIA_ITEMS, COMMAND_GET_DEVICE_VOLUME, COMMAND_SET_DEVICE_VOLUME_WITH_FLAGS, COMMAND_ADJUST_DEVICE_VOLUME_WITH_FLAGS, COMMAND_RELEASE,
        ).build()
    }
}
