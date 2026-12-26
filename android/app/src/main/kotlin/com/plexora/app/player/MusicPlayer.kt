package com.plexora.app.player

import android.app.Application
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.core.net.toUri
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.extractor.DefaultExtractorsFactory
import com.plexora.core.Downloads
import com.plexora.core.PlayReporter
import com.plexora.core.Playing
import com.plexora.core.PlexClient
import com.plexora.core.Queue
import com.plexora.core.Repeat
import com.plexora.core.SavedQueue
import com.plexora.core.Track
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import okhttp3.OkHttpClient
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

data class PlayerState(
    val queue: Queue = Queue(),
    /** Playing, or about to once enough has loaded. */
    val playing: Boolean = false,
    val loading: Boolean = false,
    /** When the sleep timer stops the music (SystemClock.elapsedRealtime), or null. */
    val sleepAt: Long? = null,
) {
    val track: Track? get() = queue.current?.track
}

/**
 * Plays the queue. [Queue] says what plays and in which order; ExoPlayer is given the same list, so
 * songs follow each other without gaps, and says when it has moved on. Used on the main thread.
 */
@OptIn(UnstableApi::class)
class MusicPlayer(private val app: Application, private val plex: PlexClient, file: File, private val downloads: Downloads) {
    private val main = Handler(Looper.getMainLooper())
    private val disk = Handler(HandlerThread("plexora-queue").apply { start() }.looper)
    private val reports = Handler(HandlerThread("plexora-reports").apply { start() }.looper)
    private val saved = SavedQueue(file)

    private val _state = MutableStateFlow(PlayerState())
    val state: StateFlow<PlayerState> = _state

    /** Something to tell the user: a song that can't play, or why Plex stopped it. */
    var onMessage: (String) -> Unit = {}

    /** The songs in the queue by key, for the loading threads. */
    private val songs = ConcurrentHashMap<String, Track>()

    /** Songs whose original can't be played here: Plex converts them. */
    private val converted = ConcurrentHashMap.newKeySet<String>()

    /** Songs that are being played from this device's own files. */
    private val fromHere = ConcurrentHashMap.newKeySet<String>()

    val exo: ExoPlayer = ExoPlayer.Builder(app)
        .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), true)
        .setHandleAudioBecomingNoisy(true)
        .setWakeMode(C.WAKE_MODE_NETWORK)
        .setLoadControl(DefaultLoadControl.Builder().setBufferDurationsMs(50_000, 120_000, 1_000, 3_000).build())
        .setMediaSourceFactory(
            DefaultMediaSourceFactory(source(), DefaultExtractorsFactory().setConstantBitrateSeekingAlwaysEnabled(true)),
        )
        .build()

    private val queue: Queue get() = _state.value.queue
    val positionMs: Long get() = exo.currentPosition
    val durationMs: Long get() = exo.duration.takeIf { it > 0 && !isConverted(_state.value.track) } ?: _state.value.track?.durationMs ?: 0

    init {
        exo.addListener(object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                _state.value = _state.value.copy(
                    playing = exo.playWhenReady && exo.playbackState != Player.STATE_ENDED && exo.playbackState != Player.STATE_IDLE,
                    loading = exo.playWhenReady && exo.playbackState == Player.STATE_BUFFERING,
                )
            }

            override fun onMediaItemTransition(item: MediaItem?, reason: Int) {
                val id = item?.mediaId?.toLongOrNull() ?: return
                if (id != queue.current?.id) show(queue.jump(id))
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) = save()

            override fun onPlayerError(error: PlaybackException) = failed(error)
        })
        saved.read()?.let { (q, position) ->
            show(q)
            load(q, position)
        }
        val reporter = PlayReporter(
            send = {
                try {
                    plex.timeline(it.key, it.state, it.positionMs, it.durationMs)
                } catch (e: IOException) {
                    null // the next report tries again
                }
            },
            onStopped = { why -> main.post { exo.pause(); onMessage(why) } },
        )
        main.post(object : Runnable {
            override fun run() {
                val now = nowPlaying()
                val at = SystemClock.elapsedRealtime()
                // (a slow answer mustn't leave a line of old reports behind it)
                report?.let(reports::removeCallbacks)
                report = Runnable { reporter.tick(now, at) }.also(reports::post)
                if (exo.isPlaying && at - savedAt > 10_000) save()
                checkSleep(at)
                main.postDelayed(this, 1000)
            }
        })
    }

    private fun nowPlaying(): Playing? {
        val t = _state.value.track ?: return null
        val s = when {
            exo.playbackState == Player.STATE_IDLE || exo.playbackState == Player.STATE_ENDED -> return null
            // (a queue from last time that hasn't been played yet)
            !exo.playWhenReady && !played -> return null
            !exo.playWhenReady -> PlexClient.PlayState.PAUSED
            exo.playbackState == Player.STATE_BUFFERING -> PlexClient.PlayState.BUFFERING
            else -> PlexClient.PlayState.PLAYING
        }
        if (exo.playWhenReady) played = true
        return Playing(t.key, s, positionMs, durationMs)
    }

    private var played = false
    private var report: Runnable? = null
    private var savedAt = 0L

    // ---------- what the screens ask for ----------

    fun play(tracks: List<Track>, start: Int? = 0, shuffle: Boolean = false) {
        val q = queue.play(tracks, start, shuffle)
        show(q)
        load(q, 0)
        exo.play()
    }

    fun toggle() {
        if (exo.playWhenReady && exo.playbackState != Player.STATE_ENDED && exo.playbackState != Player.STATE_IDLE) {
            exo.pause()
            return
        }
        if (exo.playbackState == Player.STATE_ENDED) exo.seekTo(0, 0)
        if (exo.playbackState == Player.STATE_IDLE) exo.prepare()
        exo.play()
    }

    fun seek(ms: Long) = exo.seekTo(ms)

    fun next() {
        queue.next()?.let { goTo(it) }
    }

    /** Back to the song's start, or in its first seconds, to the song before. */
    fun previous() = if (positionMs > 3000) exo.seekTo(0) else goTo(queue.previous())

    fun jump(id: Long) {
        goTo(queue.jump(id))
        exo.play()
    }

    private fun goTo(q: Queue) {
        show(q)
        exo.seekTo(q.index, 0)
        if (exo.playbackState == Player.STATE_IDLE) exo.prepare()
    }

    fun addNext(tracks: List<Track>) = edit(queue.addNext(tracks))
    fun addLast(tracks: List<Track>) = edit(queue.addLast(tracks))
    fun remove(id: Long) = edit(queue.remove(id))
    fun move(from: Int, to: Int) = edit(queue.move(from, to))
    fun clearUpNext() = edit(queue.clearUpNext())
    fun toggleShuffle() = edit(if (queue.shuffled) queue.unshuffle() else queue.shuffle())
    fun rated(key: String, rating: Int) = show(queue.rated(key, rating))

    fun cycleRepeat() {
        val r = Repeat.entries[(queue.repeat.ordinal + 1) % Repeat.entries.size]
        show(queue.copy(repeat = r))
        exo.repeatMode = mode(r)
    }

    /** Stops the music in [minutes]; null turns the timer off. */
    fun sleep(minutes: Int?) {
        exo.volume = 1f
        _state.value = _state.value.copy(sleepAt = minutes?.let { SystemClock.elapsedRealtime() + it * 60_000L })
    }

    /** The last seconds before the timer fade out. */
    private fun checkSleep(at: Long) {
        val end = _state.value.sleepAt ?: return
        val left = end - at
        if (left <= 0) {
            exo.pause()
            sleep(null)
        } else if (left < FADE_MS) {
            exo.volume = left.toFloat() / FADE_MS
        }
    }

    // ---------- keeping ExoPlayer's list the same as the queue ----------

    private fun show(q: Queue) {
        _state.value = _state.value.copy(queue = q)
        for (i in q.items) songs[i.track.key] = i.track
        save()
    }

    private fun load(q: Queue, position: Long) {
        exo.repeatMode = mode(q.repeat)
        if (q.items.isEmpty()) {
            exo.stop()
            exo.clearMediaItems()
            return
        }
        exo.setMediaItems(q.items.map { item(it.id, it.track) }, q.index, position)
        exo.prepare()
    }

    /** Changes the songs around the one playing without touching it. */
    private fun edit(q: Queue) {
        val before = queue
        if (q == before) return
        show(q)
        if (q.current == null || q.current?.id != before.current?.id || exo.mediaItemCount != before.items.size) {
            load(q, 0)
            return
        }
        val at = exo.currentMediaItemIndex
        // Only what differs: songs added at the end of a long queue leave the rest as it is.
        val now = before.items.map { it.id }
        val want = q.items.map { it.id }
        val head = now.zip(want).takeWhile { (a, b) -> a == b }.size
        if (head > at) {
            exo.replaceMediaItems(head, now.size, q.items.drop(head).map { item(it.id, it.track) })
        } else {
            exo.removeMediaItems(at + 1, now.size)
            exo.removeMediaItems(0, at)
            exo.addMediaItems(q.items.drop(q.index + 1).map { item(it.id, it.track) })
            exo.addMediaItems(0, q.items.take(q.index).map { item(it.id, it.track) })
        }
    }

    private fun item(id: Long, t: Track) = MediaItem.Builder()
        .setMediaId("$id")
        .setUri("$SONG:${t.key}")
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(t.title)
                .setArtist(t.artist)
                .setAlbumTitle(t.album)
                .setDurationMs(t.durationMs)
                .setArtworkUri(t.thumb.ifEmpty { null }?.let { Uri.fromParts("plexora-cover", it, null) })
                .build(),
        )
        .build()

    private fun mode(r: Repeat) = when (r) {
        Repeat.OFF -> Player.REPEAT_MODE_OFF
        Repeat.ALL -> Player.REPEAT_MODE_ALL
        Repeat.ONE -> Player.REPEAT_MODE_ONE
    }

    private fun save() {
        val q = queue
        savedAt = SystemClock.elapsedRealtime()
        val position = if (exo.mediaItemCount == 0) 0 else positionMs
        disk.removeCallbacksAndMessages(null)
        disk.post { saved.write(q, position) }
    }

    // ---------- where a song's sound comes from ----------

    /** Whether the song plays, or last played, from the file on this device. */
    internal fun usesOwnFile(key: String) = key in fromHere

    private fun isConverted(t: Track?) = t != null && (t.key in converted || t.key !in fromHere && (!t.playable || plex.overRelay))

    /** Songs are given to ExoPlayer by key; their links are made as each one is opened. */
    private fun source(): DataSource.Factory {
        val http = OkHttpClient.Builder().connectTimeout(8, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build()
        return ResolvingDataSource.Factory(DefaultDataSource.Factory(app, OkHttpDataSource.Factory(http))) { spec: DataSpec ->
            val t = songs[spec.uri.schemeSpecificPart] ?: throw IOException("That song isn't in the queue any more.")
            val file = downloads.file(t.key)?.takeIf { t.key !in converted }
            // A song that began before it was downloaded goes on as it began: its file may be another format.
            if (spec.position == 0L) if (file != null) fromHere += t.key else fromHere -= t.key
            if (file != null && t.key in fromHere) {
                spec.withUri(Uri.fromFile(file))
            } else if (!isConverted(t)) {
                spec.withUri(plex.streamUrl(t).toUri())
            } else {
                // Plex converts from a time, not a byte: at 320 kbit/s, 40,000 bytes are a second.
                val from = spec.position / BYTES_PER_SECOND
                spec.buildUpon().setUri(plex.transcodeUrl(t, from)).setPosition(0).setUriPositionOffset(spec.position).setKey(null).build()
            }
        }
    }

    private fun failed(e: PlaybackException) {
        val item = queue.current ?: return
        val t = item.track
        val network = e.errorCode in 2000..2999 && e.errorCode != PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS
        when {
            // The original can't be played: once more, converted by Plex.
            !network && !isConverted(t) -> {
                converted += t.key
                load(queue, positionMs)
            }
            network -> {
                onMessage("Can't reach your Plex server.")
                // Its address may have changed: found again, Play works.
                reports.post {
                    try {
                        plex.findServer()
                    } catch (x: IOException) {
                        // said already
                    }
                }
            }
            else -> {
                onMessage("\"${t.title}\" can't be played.")
                val q = queue.next()
                if (q != null && q.current?.id != item.id && q.index > queue.index) goTo(q)
            }
        }
    }

    private companion object {
        const val SONG = "plexora"
        const val BYTES_PER_SECOND = 40_000
        const val FADE_MS = 15_000
    }
}
