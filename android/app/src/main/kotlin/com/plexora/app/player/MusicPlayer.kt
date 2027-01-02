package com.plexora.app.player

import android.app.Application
import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.core.net.toUri
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.FlagSet
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.session.MediaSession
import com.plexora.app.CoverProvider
import com.plexora.core.Adopted
import com.plexora.core.CastTarget
import com.plexora.core.Casting
import com.plexora.core.DjMode
import com.plexora.core.DjSettings
import com.plexora.core.Downloads
import com.plexora.core.Fade
import com.plexora.core.GuestDj
import com.plexora.core.Heard
import com.plexora.core.LeftOff
import com.plexora.core.Loudness
import com.plexora.core.Handover
import com.plexora.core.LoudnessFinder
import com.plexora.core.MissedPlays
import com.plexora.core.MixFacts
import com.plexora.core.MixFactsStore
import com.plexora.core.MixWave
import com.plexora.core.MixStyle
import com.plexora.core.MixedLists
import com.plexora.core.MixedStore
import com.plexora.core.Picked
import com.plexora.core.PlayReporter
import com.plexora.core.PlayedLately
import com.plexora.core.Playing
import com.plexora.core.PlexClient
import com.plexora.core.Queue
import com.plexora.core.QueueItem
import com.plexora.core.Repeat
import com.plexora.core.SavedQueue
import com.plexora.core.SoundFacts
import com.plexora.core.SoundOutput
import com.plexora.core.SoundSettings
import com.plexora.core.SoundStore
import com.plexora.core.Track
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import okhttp3.OkHttpClient
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

data class PlayerState(
    val queue: Queue = Queue(),
    /** Playing, or about to once enough has loaded. */
    val playing: Boolean = false,
    val loading: Boolean = false,
    /** When the sleep timer stops the music (SystemClock.elapsedRealtime), or null. */
    val sleepAt: Long? = null,
    /** It stops at the end of this song. */
    val sleepAtEnd: Boolean = false,
    val dj: DjSettings = DjSettings(),
    /** What the music plays on, when that isn't this phone. */
    val cast: CastTarget? = null,
    /** What it's connecting to, by its id. */
    val connecting: String? = null,
    /** How the song is sent, when that isn't its own file. */
    val conversion: Conversion? = null,
) {
    val track: Track? get() = queue.current?.track
}

/** A song that comes as Plex's MP3 at [kbps]: to use less data, or ([needed]) as its file can't be had or played. */
data class Conversion(val kbps: Int, val needed: Boolean, val why: String = "")

/**
 * Plays the queue. [Queue] says what plays and in which order; ExoPlayer is given the same list, so
 * songs follow each other without gaps, and says when it has moved on. Used on the main thread.
 */
@OptIn(UnstableApi::class)
class MusicPlayer(
    private val app: Application,
    private val plex: PlexClient,
    file: File,
    private val downloads: Downloads,
    private val soundStore: SoundStore,
    private val loudness: LoudnessFinder,
    private val playedLately: PlayedLately,
    private val guestDj: GuestDj,
    private val casting: Casting,
    private val missed: MissedPlays,
    private val kept: MixFactsStore,
    private val mixed: MixedStore,
    private val sink: (Context, EqualizerProcessor, Boolean) -> AudioSink,
) {
    private val main = Handler(Looper.getMainLooper())
    private val disk = Handler(HandlerThread("plexora-queue").apply { start() }.looper)
    private val reports = Handler(HandlerThread("plexora-reports").apply { start() }.looper)
    private val saved = SavedQueue(file)

    private val _state = MutableStateFlow(PlayerState(dj = guestDj.settings))
    val state: StateFlow<PlayerState> = _state

    /** Something to tell the user: a song that can't play, or why Plex stopped it. */
    var onMessage: (String) -> Unit = {}

    /** Asks Plex for one song in full, or null when it can't say. */
    var details: (String) -> Track? = { null }
    private val detailed = HashSet<String>()

    /**
     * Plex's lists leave out a song's sample rate and bit depth, so a lossless one would read
     * "FLAC 1097 kbps". The one playing is asked for in full, once.
     */
    private fun askDetails(t: Track) {
        if (!t.lossless || t.sampleRate > 0 || !detailed.add(t.key)) return
        listen.execute {
            val found = details(t.key)
            main.post { if (found == null) detailed -= t.key else if (found.sampleRate > 0) show(queue.detailed(found)) }
        }
    }

    /** The songs in the queue by key, for the loading threads. */
    private val songs = ConcurrentHashMap<String, Track>()

    /** Songs whose original can't be played here: Plex converts them. */
    private val converted = ConcurrentHashMap.newKeySet<String>()
    private val faults = ConcurrentHashMap<String, String>()

    /** What each song was opened as: [FROM_HERE], [ORIGINAL], or the kbit/s Plex converts it to. */
    private val opened = ConcurrentHashMap<String, Int>()

    private val network = app.getSystemService(ConnectivityManager::class.java)
    private val session = app.getSystemService(AudioManager::class.java).generateAudioSessionId()
    private val equalizers = List(2) { EqualizerProcessor().apply { settings = soundStore.settings.eq } }

    /** What's heard, for the visualizers. */
    val listener = Listener()

    /** The mix coming up. */
    @Volatile
    private var mix: MixPlan? = null

    /** A song drawn, once it's been listened to. Reads a file. */
    fun mixWave(key: String): MixWave? = kept.wave(key)

    /** Songs that may be fetched on mobile data to be listened to, by key. */
    private val onData: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** Listens to songs for their tempo and key. */
    val ear = MixEar(app, source(ConcurrentHashMap()), kept) { downloads.file(it.key) != null || it.key in onData || !network.isActiveNetworkMetered }

    /** What's known of songs for mixing them, by key. */
    val mixFacts: StateFlow<Map<String, MixFacts?>> get() = ear.facts

    /** Songs aren't fetched just to listen to them on mobile data. */
    val metered: Boolean get() = network.isActiveNetworkMetered

    /** Has a playlist's songs listened to, until others are asked for. */
    fun listenTo(tracks: List<Track>, onData: Boolean = false) {
        if (onData) tracks.mapTo(this.onData) { it.key }
        for (t in tracks) songs[t.key] = t
        ear.want(tracks, MixEar.LISTED)
    }

    /** Has songs listened to, to find some that mix well, before a playlist's. */
    fun lookThrough(tracks: List<Track>) {
        for (t in tracks) songs[t.key] = t
        ear.want(tracks, MixEar.FINDING)
    }

    private lateinit var mixer: MixSink

    val exo: ExoPlayer = build(equalizers[0], true) { s -> MixSink(listener.tap(s)) { mix }.also { mixer = it } }
        .setAudioAttributes(MUSIC, true)
        .setHandleAudioBecomingNoisy(true)
        .setWakeMode(C.WAKE_MODE_NETWORK)
        .setLoadControl(DefaultLoadControl.Builder().setBufferDurationsMs(MIX_BUFFER_MS, 120_000, 1_000, 3_000).setPrioritizeTimeOverSizeThresholds(true).build())
        .build()
        .apply { audioSessionId = session }

    private val levels = Levels(exo, session)

    /** Plays the end of a song while [exo] is on the next one already. */
    private val fader = Fader(main, exo, levels) { build(equalizers[1], false).setAudioAttributes(MUSIC, false).build().apply { audioSessionId = session } }

    private fun build(eq: EqualizerProcessor, full: Boolean, tap: (AudioSink) -> AudioSink = { it }) = ExoPlayer.Builder(app, Renderers(app) { tap(sink(it, eq, full)) })
        .setMediaSourceFactory(DefaultMediaSourceFactory(source(opened), DefaultExtractorsFactory().setConstantBitrateSeekingAlwaysEnabled(true)).setLoadErrorHandlingPolicy(Patience()))
        .setStuckBufferingDetectionTimeoutMs(Int.MAX_VALUE)

    private val queue: Queue get() = _state.value.queue
    val positionMs: Long get() {
        if (out !== exo) return out.currentPosition
        val begun = mixer.begun?.takeIf { it.from == exo.currentMediaItem?.mediaId }
        return if (begun != null) (begun.how.outAt * 1000).toLong() else maxOf(exo.currentPosition - mixer.aheadUs / 1000, 0)
    }
    val durationMs: Long get() = out.duration.takeIf { it > 0 && !isConverted(_state.value.track) } ?: _state.value.track?.durationMs ?: 0

    /** What plays the queue now: [exo], or what's cast to. */
    var out: Player = exo
        private set
    private val listeners = ArrayList<Player.Listener>()

    /** Follows whatever plays the queue, here or elsewhere. */
    fun follow(l: Player.Listener) {
        listeners += l
        out.addListener(l)
    }

    /** Told when something else plays the queue from now on. */
    var onSwitch: (Player) -> Unit = {}

    private fun nowPlaying(): Playing? {
        // (Plex players tell the server themselves)
        if ((out as? CastPlayer)?.link?.led == false) return null
        val t = _state.value.track ?: return null
        val s = when {
            out.playbackState == Player.STATE_IDLE || out.playbackState == Player.STATE_ENDED -> return null
            // (a queue from last time that hasn't been played yet)
            !out.playWhenReady && !played -> return null
            !out.playWhenReady -> PlexClient.PlayState.PAUSED
            out.playbackState == Player.STATE_BUFFERING -> PlexClient.PlayState.BUFFERING
            else -> PlexClient.PlayState.PLAYING
        }
        if (out.playWhenReady) played = true
        return Playing(t.key, s, positionMs, durationMs)
    }

    private var played = false
    private var report: Runnable? = null
    private var savedAt = 0L

    // ---------- what the screens ask for ----------

    fun play(tracks: List<Track>, start: Int? = 0, shuffle: Boolean = false, positionMs: Long = 0, paused: Boolean = false, from: String = "") {
        fader.drop()
        val q = queue.play(tracks, start, shuffle, from = from)
        show(q)
        load(q, positionMs)
        if (paused) out.pause() else out.play()
    }

    /** Plays a queue left on another device. Gives back what there was, and where in it, for [undoCarry]. */
    fun carryOn(songs: List<Track>, left: LeftOff.Left): Pair<Queue, Long> {
        val was = queue to positionMs
        fader.drop()
        val q = queue.carried(songs, left)
        show(q)
        load(q, left.positionMs)
        out.play()
        return was
    }

    /** The queue from before [carryOn], paused. */
    fun undoCarry(was: Pair<Queue, Long>) {
        fader.drop()
        out.pause()
        val q = queue.backTo(was.first)
        show(q)
        load(q, was.second)
    }

    /** Told when the queue, or the place in it, is kept: with whether it's played out. */
    var onSaved: (Queue, Long, over: Boolean) -> Unit = { _, _, _ -> }

    /** What's to be heard of a mix is being fetched. */
    private val _readying = MutableStateFlow(false)
    val readying: StateFlow<Boolean> = _readying
    private var readyFor = 0

    /**
     * Plays [tracks] from right before one goes into the next: once there's enough of the next one, up to
     * [nextMs] in it, for the mix to be on time.
     */
    fun hearMix(tracks: List<Track>, start: Int, positionMs: Long, nextMs: Long, from: String) {
        play(tracks, start, positionMs = positionMs, paused = out === exo, from = from)
        if (out !== exo) return
        val mine = ++readyFor
        val id = queue.current?.id
        val since = SystemClock.elapsedRealtime()
        _readying.value = true
        main.post(object : Runnable {
            override fun run() {
                if (mine != readyFor) return
                if (exo.playWhenReady || queue.current?.id != id || out !== exo) {
                    _readying.value = false
                    return
                }
                val left = exo.duration - exo.currentPosition
                val there = exo.playbackState == Player.STATE_READY && exo.duration > 0 && exo.totalBufferedDuration >= left + nextMs
                if (there || SystemClock.elapsedRealtime() - since > READY_MS) {
                    exo.play()
                    _readying.value = false
                } else main.postDelayed(this, 50)
            }
        })
    }

    /** Not to be heard after all. */
    fun hush() {
        readyFor++
        _readying.value = false
        out.pause()
    }

    /** What was playing before songs were tried out, and where in it. It's what is kept meanwhile. */
    private var before: Pair<Queue, Long>? = null

    /** Songs are being tried out. */
    val trying: Boolean get() = before != null
    private var tried = ""

    /** Plays a song over and over, to be added to a playlist or not. */
    fun tryOut(t: Track) {
        if (before == null) before = queue to positionMs
        tried = t.key
        play(listOf(t))
        repeat(Repeat.ONE)
    }

    /** No more of that: what was playing before is back, paused, unless something else was played meanwhile. */
    fun triedOut() {
        val (was, at) = before ?: return
        before = null
        if (queue.current?.track?.key != tried) {
            if (queue.repeat == Repeat.ONE) repeat(was.repeat) else save()
            return
        }
        fader.drop()
        out.pause()
        val q = queue.backTo(was)
        show(q)
        load(q, at)
    }

    /** Plays the first of these and then the rest. When it's on already, it isn't started again. */
    fun playOnFrom(tracks: List<Track>) {
        // (listening along with a friend, music of one's own ends that)
        if (tracks.isEmpty() || djRests || queue.current?.track?.key != tracks[0].key) return play(tracks)
        edit(queue.goOnWith(tracks.drop(1)))
        if (!out.playWhenReady || out.playbackState == Player.STATE_ENDED || out.playbackState == Player.STATE_IDLE) toggle()
    }

    /** The same for songs picked in a car: the session gives what this returns to [out], and has it play. */
    fun hand(picked: Picked): MediaSession.MediaItemsWithStartPosition {
        fader.drop()
        show(queue.play(picked.songs, if (picked.shuffle) null else picked.start, picked.shuffle, from = picked.from))
        return handed(0)
    }

    /** The queue there is, to go on with, or null when it's empty. */
    fun handAgain(): MediaSession.MediaItemsWithStartPosition? = if (queue.current == null) null else handed(positionMs)

    private fun handed(at: Long) = MediaSession.MediaItemsWithStartPosition(queue.items.map { item(it.id, it.track) }, queue.index, at)

    fun toggle() {
        if (out.playWhenReady && out.playbackState != Player.STATE_ENDED && out.playbackState != Player.STATE_IDLE) {
            out.pause()
            return
        }
        if (out.playbackState == Player.STATE_ENDED) out.seekTo(0, 0)
        if (out.playbackState == Player.STATE_IDLE) out.prepare()
        out.play()
    }

    /** After the last song, back to the first, for what plays on without [toggle]. A queue read back can be at its very end too. */
    fun rewindIfOver() {
        val atEnd = queue.next() == null && durationMs > 0 && positionMs >= durationMs - 1000
        if (out.playbackState == Player.STATE_ENDED || atEnd && !out.playWhenReady) out.seekTo(0, 0)
    }

    /** The music stops and the queue empties. */
    fun stop() {
        castHome(play = false)
        fader.drop()
        out.pause()
        show(Queue(repeat = queue.repeat))
        load(queue, 0)
    }

    fun seek(ms: Long) {
        fader.drop()
        out.seekTo(ms)
    }

    fun next() {
        comingUp()?.let { goTo(it) }
    }

    /** Back to the song's start, or in its first seconds, to the song before. */
    fun previous() = if (positionMs > 3000) seek(0) else back()

    fun jump(id: Long) {
        goTo(queue.jump(id))
        out.play()
    }

    private fun goTo(q: Queue) {
        fader.drop()
        moveTo(q)
    }

    private fun moveTo(q: Queue) {
        show(q)
        out.seekTo(q.index, 0)
        if (out.playbackState == Player.STATE_IDLE) out.prepare()
    }

    fun addNext(tracks: List<Track>) = edit(queue.addNext(tracks))
    fun addLast(tracks: List<Track>) = edit(queue.addLast(tracks))

    /** Plays a song now; the queue goes on after it. */
    fun playNow(t: Track) {
        val had = queue.current != null
        addNext(listOf(t))
        if (had) next()
        out.play()
    }

    fun remove(id: Long) = edit(queue.remove(id))
    fun putBack(was: Queue, id: Long) = edit(queue.putBack(was, id))

    /** To the song before, wherever this one has got to. */
    fun back() = goTo(if (away()) queue.previousHere(::here) ?: queue.previous() else queue.previous())
    fun move(from: Int, to: Int) = edit(queue.move(from, to))
    fun clearUpNext() = edit(queue.clearUpNext())
    fun toggleShuffle() {
        edit(if (queue.shuffled) queue.unshuffle() else queue.shuffle())
        (out as? CastPlayer)?.modeChanged()
    }

    /** Something else has shuffled the queue, or put it back. */
    fun shuffled(on: Boolean) = show(queue.marked(on))
    fun rated(key: String, rating: Int) = show(queue.rated(key, rating))

    fun cycleRepeat() {
        // (one that's tried out goes on until it's added or skipped)
        if (before != null && queue.current?.track?.key == tried) return
        repeat(Repeat.entries[(queue.repeat.ordinal + 1) % Repeat.entries.size])
    }

    fun repeat(r: Repeat) {
        show(queue.copy(repeat = r))
        out.repeatMode = mode(r)
    }

    /** Stops the music in [minutes]; null turns the timer off. */
    fun sleep(minutes: Int?) {
        levels.sleep = 1f
        exo.pauseAtEndOfMediaItems = false
        _state.value = _state.value.copy(sleepAt = minutes?.let { SystemClock.elapsedRealtime() + it * 60_000L }, sleepAtEnd = false)
    }

    fun sleepAtEnd() {
        sleep(null)
        exo.pauseAtEndOfMediaItems = true
        mix = null
        _state.value = _state.value.copy(sleepAtEnd = true)
    }

    private fun sleptAtEnd() {
        sleep(null)
        onMessage("The sleep timer stopped the music at the end of the song.")
    }

    /** The last seconds before the timer fade out. */
    private fun checkSleep(at: Long) {
        // (ExoPlayer stops at a song's end by itself)
        if (_state.value.sleepAtEnd && out !== exo && out.isPlaying && durationMs - positionMs < 1200) {
            out.pause()
            sleptAtEnd()
        }
        val end = _state.value.sleepAt ?: return
        val left = end - at
        if (left <= 0) {
            out.pause()
            sleep(null)
            onMessage("The sleep timer paused the music.")
        } else if (left < FADE_MS) {
            levels.sleep = left.toFloat() / FADE_MS
        }
    }

    // ---------- playing on something else ----------

    private val connector = Executors.newSingleThreadExecutor { Thread(it, "plexora-connect") }

    /** Has the queue play on a Plex player or a speaker, from where it is now. */
    fun castTo(t: CastTarget) {
        if (_state.value.connecting != null || t.id == _state.value.cast?.id) return
        if (queue.current == null) return onMessage("Play something first, then pick where it plays.")
        _state.value = _state.value.copy(connecting = t.id)
        connector.execute {
            val link = try {
                casting.open(t)
            } catch (e: IOException) {
                main.post {
                    _state.value = _state.value.copy(connecting = null)
                    onMessage(e.message ?: "Can't reach ${t.name}.")
                }
                return@execute
            }
            main.post {
                _state.value = _state.value.copy(connecting = null)
                lateinit var player: CastPlayer
                player = CastPlayer(app, link, { id -> queue.items.find { it.id == id } }, { adopt(player, it) }, { queue.shuffled }, { if (out === player) toggleShuffle() }, { if (out === player) repeat(it) }, { onMessage(it) }) { taken ->
                    if (out !== player) return@CastPlayer
                    switchTo(exo, play = false)
                    onMessage(if (taken) "${t.name} is playing something else now, so the music is back on this phone, paused." else "Lost touch with ${t.name}, so the music is back on this phone, paused.")
                }
                switchTo(player, play = true)
            }
        }
    }

    /** The music back on this phone, going on if it was playing. */
    fun castHome(play: Boolean = out.playWhenReady) {
        if (out !== exo) switchTo(exo, play)
    }

    /** Takes on the songs of a queue that was changed elsewhere, around the one playing. */
    fun adopt(theirs: Adopted) = edit(queue.adopt(theirs))

    /** The volume of what's cast to, 0 to 100. */
    fun volume(percent: Int) {
        if (out !== exo && out.deviceVolume != percent) out.setDeviceVolume(percent, 0)
    }

    private fun switchTo(to: Player, play: Boolean) {
        val from = out
        val at = positionMs
        fader.drop()
        listeners.forEach(from::removeListener)
        out = to
        load(queue, at)
        if (play) out.play() else out.pause()
        listeners.forEach(to::addListener)
        if (from === exo) exo.stop() else (from as CastPlayer).end(stop = true)
        _state.value = _state.value.copy(cast = (to as? CastPlayer)?.link?.target)
        follower.onEvents(to, Player.Events(FlagSet.Builder().build()))
        level(now = true)
        onSwitch(to)
    }

    private fun adopt(from: CastPlayer, theirs: Adopted) {
        if (out !== from) return
        val q = queue.adopt(theirs)
        show(q)
        // (just the songs it has: named in the order they're in there)
        from.adopt(q.items.map { item(it.id, it.track) }, q.index, theirs.songs.size.let { n -> q.items.drop(q.index - theirs.on).take(n).map { it.id } })
    }

    // ---------- how it sounds ----------

    /** Whether a song is ending under the one that has started. */
    val fading: Boolean get() = fader.busy

    var sound: SoundSettings
        get() = soundStore.settings
        set(s) {
            soundStore.save(s)
            equalizers.forEach { it.settings = s.eq }
            level(now = false)
        }

    private val listen = Executors.newSingleThreadExecutor { Thread(it, "plexora-loudness") }
    private val analyses = ConcurrentHashMap<String, Loudness>()
    private val askedFor = HashMap<String, Long>()

    /** Plex's analysis of a song, asked for when it isn't here yet. */
    private fun analysis(t: Track): Loudness? = analyses[t.key] ?: run {
        val at = SystemClock.elapsedRealtime()
        if (at - (askedFor[t.key] ?: -ASK_AGAIN_MS) >= ASK_AGAIN_MS) {
            askedFor[t.key] = at
            listen.execute {
                loudness.of(t)?.let { found ->
                    analyses[t.key] = found
                    main.post { level(now = false) }
                }
            }
        }
        null
    }

    /** Until when the volume stays as it is: a mix that has just been sent to the speaker isn't heard yet. */
    private var levelAt = 0L

    /** Sets the volume the song playing should have, at once or gliding there. */
    private fun level(now: Boolean) {
        if (SystemClock.elapsedRealtime() < levelAt) return
        levels.song(factor(queue) ?: return, now)
    }

    /** How loud the song that's on in [q] should be. */
    private fun factor(q: Queue): Float? {
        val t = q.current?.track ?: return null
        val near = listOfNotNull(q.items.getOrNull(q.index - 1), q.items.getOrNull(q.index + 1))
        val inAlbum = !q.shuffled && t.albumKey.isNotEmpty() && near.any { it.track.albumKey == t.albumKey }
        return analysis(t)?.factor(sound.levelling, inAlbum) ?: 1f
    }

    /** Has the end of this song overlap the next one, when it's nearly there and they should. */
    private fun planFade() {
        val now = queue.current ?: return
        val q = comingUp()
        val next = q?.current
        if (next == null || next.id == now.id || queue.repeat == Repeat.ONE || _state.value.sleepAtEnd || out !== exo) {
            mix = null
            return
        }
        if (!exo.isPlaying) return
        // (it can't be had: this song plays to its end)
        if (away() && !here(next.track)) {
            mix = null
            if (!fader.busy) fader.drop()
            return
        }
        // (a mix is with the song right after it, not one further on)
        val ask = if (q.index == queue.next()?.index) mixed.lists.between(queue.from, now.track, next.track) else null
        val (fa, fb) = listOf(now, next).map { mixFacts.value[it.track.key] }
        if (ask != null && fa != null && fb != null) return planMix(now, next, Handover.between(fa, fb, ask), fa.len)
        mix = null
        val left = durationMs - positionMs
        if (left > FADE_AHEAD_MS || ask?.style == MixStyle.OFF) return
        // (songs to be mixed that nothing is known of yet at least overlap)
        val fade = (if (ask != null) Fade.over(now.track, next.track, sound) else Fade.between(now.track, next.track, analysis(now.track), analysis(next.track), sound)) ?: return
        fader.plan(item(now.id, now.track), durationMs - (fade.overlap * 1000).toLong(), fade) {
            // (the queue may have changed since)
            val then = comingUp().takeIf { queue.current?.id == now.id }?.takeIf { it.current?.id == next.id }
            if (then != null) moveTo(then)
            then != null
        }
    }

    /** Has the song playing go into the next as [how] says, once enough of both is here. */
    private fun planMix(now: QueueItem, next: QueueItem, how: Handover?, lengthS: Double) {
        val at = positionMs / 1000.0
        if (how == null || at > how.outAt || how.outAt - at > FADE_AHEAD_MS / 1000 || exo.totalBufferedDuration / 1000.0 < lengthS - at + how.inAt + MIX_AHEAD_S) {
            if (mix?.from != "${now.id}" || how == null) mix = null
            return
        }
        val was = mix
        if (was != null && was.from == "${now.id}" && was.to == "${next.id}" && was.how == how) return
        val q = queue.next() ?: return
        mix = MixPlan("${now.id}", "${next.id}", how, levels.wanted / levels.able(factor(q) ?: 1f).coerceAtLeast(0.01f), exo.duration.takeIf { it > 0 }?.let { it / 1000.0 } ?: lengthS)
    }

    /** The songs coming up are listened to in time, when they're to be mixed. */
    private fun listenAhead(q: Queue) {
        val near = if (mixed.lists.on(q.from)) q.items.drop(maxOf(q.index, 0)).take(4).map { it.track } else emptyList()
        if (near.map { it.key } == ahead) return
        ahead = near.map { it.key }
        ear.want(near, MixEar.PLAYING)
    }

    private var ahead = emptyList<String>()

    /** Which playlists are mixed, and how. */
    fun mixing(lists: MixedLists) {
        mixed.save(lists)
        listenAhead(queue)
        planFade()
    }

    // ---------- what has played, and the Guest DJ ----------

    private val _heard = MutableStateFlow(playedLately.songs)

    /** The songs played here lately, newest first. */
    val heard: StateFlow<List<Heard>> = _heard

    /** The last song that has started, so that each play counts once. */
    private var startedId = -1L

    private fun started(item: QueueItem) {
        startedId = item.id
        val at = System.currentTimeMillis() / 1000
        disk.post { _heard.value = playedLately.note(item.track, at) }
        askDj(item)
    }

    /** Empties the history, or puts it back (undo). */
    fun replaceHeard(songs: List<Heard>) {
        _heard.value = songs
        disk.post { playedLately.replace(songs) }
    }

    /** Another server's history isn't shown. */
    fun serverChanged() {
        ear.forget()
        ahead = emptyList()
        _heard.value = playedLately.songs
    }

    /** Listening along with a friend: what's next is up to them. */
    var djRests = false

    private val djThread = Executors.newSingleThreadExecutor { Thread(it, "plexora-dj") }
    private var sinceDj = 0

    fun setDj(mode: DjMode?, every: Int = guestDj.settings.every) {
        val before = guestDj.settings
        guestDj.save(DjSettings(mode, every))
        _state.value = _state.value.copy(dj = guestDj.settings)
        if (mode == before.mode) return
        edit(queue.withoutDj())
        // (a new DJ picks its first song straight away)
        sinceDj = every - 1
        if (mode != null && out.playWhenReady) queue.current?.let(::askDj)
    }

    /** Has the DJ add a song after this one, when it's the DJ's turn. */
    private fun askDj(item: QueueItem) {
        val (mode, every) = guestDj.settings
        fun wanted() = guestDj.settings.mode == mode && queue.current?.id == item.id && queue.repeat != Repeat.ONE && queue.upNext.firstOrNull()?.dj != true
        if (mode == null || djRests || item.dj || !wanted() || ++sinceDj < every) return
        sinceDj = 0
        val next = queue.next()?.current?.track?.key
        val avoid = HashSet<String>().apply {
            _heard.value.mapTo(this) { it.track.key }
            queue.items.mapTo(this) { it.track.key }
        }
        djThread.execute {
            val t = try {
                guestDj.pick(mode, item.track.key, next, avoid)
            } catch (e: IOException) {
                null // (none this time)
            }
            if (t != null) main.post { if (wanted()) edit(queue.addFromDj(t)) }
        }
    }

    // ---------- keeping ExoPlayer's list the same as the queue ----------

    private fun show(q: Queue) {
        _state.value = _state.value.copy(queue = q)
        for (i in q.items) songs[i.track.key] = i.track
        mix?.let { if ("${q.current?.id}" != it.from || "${q.next()?.current?.id}" != it.to || q.repeat == Repeat.ONE) mix = null }
        listenAhead(q)
        save()
        level(now = false)
        q.next()?.current?.let { analysis(it.track) }
        q.current?.let { askDetails(it.track) }
    }

    private fun load(q: Queue, position: Long) {
        out.repeatMode = mode(q.repeat)
        if (q.items.isEmpty()) {
            out.stop()
            out.clearMediaItems()
            return
        }
        out.setMediaItems(q.items.map { item(it.id, it.track) }, q.index, position)
        out.prepare()
    }

    /** Changes the songs around the one playing without touching it. */
    private fun edit(q: Queue) {
        val before = queue
        if (q == before) return
        // (told to be ahead for a mix that won't be now, it would go on from there)
        val back = if (out === exo && mixer.aheadUs > 0 && q.next()?.current?.id != before.next()?.current?.id) positionMs else null
        show(q)
        if (q.current == null || q.current?.id != before.current?.id || out.mediaItemCount != before.items.size) {
            load(q, 0)
            return
        }
        val at = out.currentMediaItemIndex
        // Only what differs: songs added at the end of a long queue leave the rest as it is.
        val now = before.items.map { it.id }
        val want = q.items.map { it.id }
        val head = now.zip(want).takeWhile { (a, b) -> a == b }.size
        if (head > at) {
            out.replaceMediaItems(head, now.size, q.items.drop(head).map { item(it.id, it.track) })
        } else {
            out.removeMediaItems(at + 1, now.size)
            out.removeMediaItems(0, at)
            out.addMediaItems(q.items.drop(q.index + 1).map { item(it.id, it.track) })
            out.addMediaItems(0, q.items.take(q.index).map { item(it.id, it.track) })
        }
        back?.let(out::seekTo)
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
                .setArtworkUri(CoverProvider.address(app, t.thumb))
                .build(),
        )
        .build()

    private fun mode(r: Repeat) = when (r) {
        Repeat.OFF -> Player.REPEAT_MODE_OFF
        Repeat.ALL -> Player.REPEAT_MODE_ALL
        Repeat.ONE -> Player.REPEAT_MODE_ONE
    }

    private fun save() {
        if (before != null) return
        val q = queue
        savedAt = SystemClock.elapsedRealtime()
        val position = if (out.mediaItemCount == 0) 0 else positionMs
        saving?.let(disk::removeCallbacks)
        saving = Runnable { saved.write(q, position) }.also(disk::post)
        onSaved(q, position, q.current == null || out.playbackState == Player.STATE_ENDED)
    }

    private var saving: Runnable? = null

    /** Has this queue ready to play on, as at the start, unless there is one already. */
    fun takeUp(q: Queue, position: Long) {
        if (queue.items.isNotEmpty()) return
        load(q, position)
        show(q)
    }

    // ---------- where a song's sound comes from ----------

    /** Whether the song plays, or last played, from the file on this device. */
    internal fun usesOwnFile(key: String) = opened[key] == FROM_HERE

    private fun isConverted(t: Track?) = t != null && ((opened[t.key] ?: 0) > 0 || t.key in converted)

    /** Plays the song's own file again, after Plex had to convert it. */
    fun original() {
        val t = queue.current?.track ?: return
        converted -= t.key
        opened -= t.key
        load(queue, positionMs)
    }

    private fun conversion(): Conversion? {
        val t = queue.current?.track?.takeIf { out === exo } ?: return null
        val kbps = opened[t.key]?.takeIf { it > 0 } ?: return null
        return Conversion(kbps, t.key in converted || !t.playable || plex.overRelay, faults[t.key].orEmpty())
    }

    /** What's known of how the song playing gets to the speakers. */
    fun facts(): SoundFacts? {
        val item = queue.current ?: return null
        val t = item.track
        val c = (out as? CastPlayer)?.link
        if (c != null) return SoundFacts(t, cast = c.target, castConverted = c.converted(item.id))
        val file = downloads.file(t.key)?.takeIf { opened[t.key] == FROM_HERE || opened[t.key] == null && t.key !in converted }
        val small = file != null && downloads.isSmall(file)
        val conv = conversion()
        return SoundFacts(
            t, file != null, if (small) 320 else conv?.kbps ?: 0, conv?.needed == true, conv?.why.orEmpty(), plex.overRelay,
            exo.audioFormat?.sampleRate?.takeIf { it > 0 } ?: 0, exo.audioFormat?.channelCount?.takeIf { it > 0 } ?: t.channels, levels.wanted, sound.eq.active, output(),
            full = listener.full ?: (t.bitDepth > 16), delayMs = if (exo.isPlaying) listener.delayMs else 0,
        )
    }

    private fun output(): SoundOutput? {
        val audio = app.getSystemService(AudioManager::class.java)
        val d = if (Build.VERSION.SDK_INT >= 33) audio.getAudioDevicesForAttributes(android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_MEDIA).setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC).build()).firstOrNull()
        // (before Android 13 it doesn't say which: what's plugged in or connected goes before the speaker)
        else audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).filter { kind(it.type) != SoundOutput.Kind.OTHER }.maxByOrNull { kind(it.type).ordinal }
        if (d == null) return null
        val kind = kind(d.type)
        val name = d.productName?.toString().orEmpty()
        return SoundOutput(
            kind,
            when (kind) {
                SoundOutput.Kind.SPEAKER -> "Phone speaker"
                SoundOutput.Kind.WIRED -> "Headphones"
                SoundOutput.Kind.USB -> name.ifEmpty { "USB" }
                SoundOutput.Kind.BLUETOOTH -> name.ifEmpty { "Bluetooth" }
                SoundOutput.Kind.OTHER -> name.ifEmpty { "Another output" }
            },
            audio.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)?.toIntOrNull() ?: 0,
        )
    }

    private fun kind(type: Int) = when (type) {
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE -> SoundOutput.Kind.SPEAKER
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET -> SoundOutput.Kind.WIRED
        AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_ACCESSORY -> SoundOutput.Kind.USB
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER, AudioDeviceInfo.TYPE_BLE_BROADCAST, AudioDeviceInfo.TYPE_HEARING_AID -> SoundOutput.Kind.BLUETOOTH
        else -> SoundOutput.Kind.OTHER
    }

    /** The server stopped answering, and nothing has come from it since. */
    @Volatile internal var lost = false
        private set

    /** Since when, and when it was last found out. */
    @Volatile private var lostSince = 0L
    @Volatile private var lostAt = 0L
    private var stuckSince = 0L
    private var saidSkip = false
    private var saidLost = false

    /**
     * Keeps trying while the server can't be reached, so that the music carries on by itself. ExoPlayer
     * goes on "buffering" meanwhile, which also keeps the app awake; after an error it would be put to
     * sleep with its screen off. After an hour or more it's given up, as an error.
     */
    private inner class Patience : DefaultLoadErrorHandlingPolicy() {
        override fun getMinimumLoadableRetryCount(dataType: Int) = Int.MAX_VALUE

        override fun getRetryDelayMsFor(info: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
            if (!unreachable(info.exception)) return if (info.errorCount > 3) C.TIME_UNSET else super.getRetryDelayMsFor(info)
            lostAt = SystemClock.elapsedRealtime()
            if (!lost) lostSince = lostAt
            lost = true
            return when {
                info.errorCount > 240 -> C.TIME_UNSET
                info.errorCount > 24 -> 15_000
                else -> minOf(info.errorCount * 1000L, 5000)
            }
        }
    }

    private fun unreachable(e: IOException) = e is HttpDataSource.HttpDataSourceException &&
        e.reason in PlaybackException.ERROR_CODE_IO_UNSPECIFIED..PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT

    /** The server has been away for more than a moment, and still was when it was last tried. */
    private fun away(): Boolean {
        val at = SystemClock.elapsedRealtime()
        return out === exo && lost && at - lostAt < STILL_LOST_MS && at - lostSince >= if (network.activeNetwork == null) AWAY_MS / 3 else AWAY_MS
    }

    /** The song plays from this device. */
    private fun here(t: Track) = t.key !in converted && downloads.file(t.key) != null

    /**
     * The next song that plays without the server. None when this one is to be repeated (or tried out),
     * or when a friend says what plays.
     */
    private fun nextHere(): Queue? = if (queue.repeat == Repeat.ONE || djRests) null else queue.nextHere(::here)

    /** Where the queue goes next: while the server is away, past the songs that only it has, if there's one here. */
    private fun comingUp(): Queue? {
        val next = queue.next()
        return if (next?.current == null || !away() || here(next.current!!.track)) next else nextHere() ?: next
    }

    /** Stuck at a song that only the server has, while it's away: on to the next one that's here. */
    private fun skipLost() {
        if (!lost) saidSkip = false
        if (!away() || !exo.playWhenReady || exo.playbackState != Player.STATE_BUFFERING || fader.busy) return
        if (here(queue.current?.track ?: return)) return
        val q = nextHere() ?: return
        if (!saidSkip) onMessage("Can't reach your Plex server. Only downloaded songs play until it's back.")
        saidSkip = true
        stuckSince = 0
        moveTo(q)
    }

    /** Says so, once, when the music has stopped for want of the server. */
    private fun checkLost(at: Long) {
        skipLost()
        if (out !== exo || !lost || !exo.playWhenReady || exo.playbackState != Player.STATE_BUFFERING) {
            stuckSince = 0
            if (exo.playbackState == Player.STATE_READY) saidLost = false
            return
        }
        if (stuckSince == 0L) stuckSince = at
        if (saidLost || at - stuckSince < 3000 || nextHere() != null) return
        saidLost = true
        onMessage("Can't reach your Plex server. The music carries on when it's back.")
    }

    /** Notes when the server answers again. */
    private inner class Answers : TransferListener {
        override fun onTransferInitializing(source: DataSource, spec: DataSpec, network: Boolean) = Unit
        override fun onTransferStart(source: DataSource, spec: DataSpec, network: Boolean) { lost = false }
        override fun onBytesTransferred(source: DataSource, spec: DataSpec, network: Boolean, bytes: Int) = Unit
        override fun onTransferEnd(source: DataSource, spec: DataSpec, network: Boolean) = Unit
    }

    /** Songs are given to ExoPlayer by key; their links are made as each one is opened. */
    private fun source(opened: ConcurrentHashMap<String, Int>): DataSource.Factory {
        val http = OkHttpClient.Builder().connectTimeout(8, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build()
        return ResolvingDataSource.Factory(DefaultDataSource.Factory(app, OkHttpDataSource.Factory(http).setTransferListener(Answers()))) { spec: DataSpec ->
            val t = songs[spec.uri.schemeSpecificPart] ?: throw IOException("That song isn't in the queue any more.")
            val file = downloads.file(t.key)?.takeIf { t.key !in converted }
            // How a song is sent is settled as it's opened: the rest of it has to be of the same kind.
            val kind = opened[t.key]?.takeIf { spec.position > 0 && (it != FROM_HERE || file != null) } ?: when {
                file != null -> FROM_HERE
                t.key in converted || !t.playable || plex.overRelay -> 320
                else -> sound.kbpsFor(t, network.isActiveNetworkMetered)
            }
            opened[t.key] = kind
            // Its address may have changed (looked for now and then only).
            if (lost && kind != FROM_HERE) {
                try {
                    plex.findServer()
                } catch (e: IOException) {
                    // the old one, then
                }
            }
            when (kind) {
                FROM_HERE -> spec.withUri(Uri.fromFile(file))
                ORIGINAL -> spec.withUri(plex.streamUrl(t).toUri())
                else -> {
                    // Plex converts from a time, not a byte: at 320 kbit/s, 40,000 bytes are a second.
                    val from = spec.position / (kind * 125)
                    spec.buildUpon().setUri(plex.transcodeUrl(t, from, kind)).setPosition(0).setUriPositionOffset(spec.position).setKey(null).build()
                }
            }
        }
    }

    private fun failed(e: PlaybackException) {
        val item = queue.current ?: return
        val t = item.track
        val network = e.errorCode in 2000..2999 && e.errorCode != PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS
        when {
            // The original can't be played: once more, converted by Plex.
            !network && t.key !in converted -> {
                converted += t.key
                faults[t.key] = e.cause?.message.orEmpty()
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
                onMessage("Couldn't play \"${t.title}\".${e.cause?.message?.let { " ${it.trimEnd('.')}." }.orEmpty()}")
                val q = queue.next()
                if (q != null && q.current?.id != item.id && q.index > queue.index) goTo(q)
            }
        }
    }

    private val follower = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            _state.value = _state.value.copy(
                playing = out.playWhenReady && out.playbackState != Player.STATE_ENDED && out.playbackState != Player.STATE_IDLE,
                loading = out.playWhenReady && out.playbackState == Player.STATE_BUFFERING,
                conversion = conversion(),
            )
            // (straight away, when the song before it has just ended)
            if (lost && out.playbackState == Player.STATE_BUFFERING) main.post { skipLost() }
        }

        override fun onMediaItemTransition(item: MediaItem?, reason: Int) {
            val id = item?.mediaId?.toLongOrNull() ?: return
            if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO && mix?.to == item.mediaId) {
                val wait = listener.delayMs.coerceIn(0, 2000).toLong()
                levelAt = SystemClock.elapsedRealtime() + wait
                main.postDelayed({ level(now = true) }, wait)
            } else {
                levelAt = 0
            }
            if (id != queue.current?.id) show(queue.jump(id))
            level(now = true)
        }

        /**
         * What Plex converts has no known length, so when it broke off, ExoPlayer starts it over once
         * it's back: on from where it was, then.
         */
        override fun onPositionDiscontinuity(old: Player.PositionInfo, new: Player.PositionInfo, reason: Int) {
            if (reason == Player.DISCONTINUITY_REASON_INTERNAL && out === exo && old.mediaItemIndex == new.mediaItemIndex &&
                new.positionMs < 1000 && old.positionMs > 1000 && isConverted(queue.current?.track)
            ) exo.seekTo(old.positionMs)
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (!playWhenReady) fader.drop()
            if (reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM) sleptAtEnd()
            // (paused while it was still loading, it wasn't playing before either)
            save()
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) = save()
    }

    // Last, once everything above is there: reading back the queue uses it straight away.
    init {
        follow(follower)
        exo.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) = failed(error)
        })
        saved.read()?.let { (q, position) ->
            show(q)
            load(q, position)
        }
        val reporter = PlayReporter(
            send = {
                try {
                    plex.timeline(it.key, it.state, it.positionMs, it.durationMs).also { _ -> missed.told(it, true) }
                } catch (e: IOException) {
                    missed.told(it, false)
                    null // the next report tries again
                }
            },
            onStopped = { why -> main.post { out.pause(); onMessage(why) } },
        )
        main.post(object : Runnable {
            override fun run() {
                val now = nowPlaying()
                val at = SystemClock.elapsedRealtime()
                // (a slow answer mustn't leave a line of old reports behind it)
                report?.let(reports::removeCallbacks)
                missed.watch(now, System.currentTimeMillis() / 1000)
                report = Runnable {
                    reporter.tick(now, at)
                    sendMissed(now, at)
                }.also(reports::post)
                checkLost(at)
                if (out.isPlaying && at - savedAt > 10_000) save()
                checkSleep(at)
                queue.current?.let { if (out.isPlaying && it.id != startedId) started(it) }
                planFade()
                main.postDelayed(this, 1000)
            }
        })
    }

    private var sendMissedAt = 0L

    /** Tells Plex of the plays it missed, when there are any and it may be reached. */
    private fun sendMissed(now: Playing?, at: Long) {
        missed.save()
        if (at < sendMissedAt || missed.all.isEmpty() || network.activeNetwork == null) return
        sendMissedAt = if (missed.send(now, plex::played)) 0 else at + 60_000
    }

    internal companion object {
        const val SONG = "plexora"
        const val FROM_HERE = -1
        const val ORIGINAL = 0
        const val FADE_AHEAD_MS = 25_000

        /** How much of the next song has to be here for a mix. */
        const val MIX_AHEAD_S = 2.0

        /** A mix put by hand can start 30 seconds before a song's end, and 30 into the next: both have to be here. */
        const val MIX_BUFFER_MS = 75_000

        /** How long the next song may take before a mix is played without waiting for it any longer. */
        const val READY_MS = 12_000L
        const val ASK_AGAIN_MS = 60_000L

        /** How long the server is waited for before songs that only it has are passed over (a third of it with no network at all). */
        const val AWAY_MS = 9_000L

        /** It's tried every 15 seconds or so, and may take a while not to answer. */
        const val STILL_LOST_MS = 30_000L
        val MUSIC: AudioAttributes = AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build()
        const val FADE_MS = 15_000
    }
}
