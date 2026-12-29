package com.plexora.app.player

import android.app.Application
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.extractor.DefaultExtractorsFactory
import com.plexora.core.Blend
import com.plexora.core.Handover
import com.plexora.core.HeardSong
import com.plexora.core.MixFacts
import com.plexora.core.MixFactsStore
import com.plexora.core.Rates
import com.plexora.core.SongEar
import com.plexora.core.Track
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToLong

/** The song [from], [seconds] long, is to go into the song [to] (by their ids in the queue). [gain]: how loud [from] is beside [to]. */
class MixPlan(val from: String, val to: String, val how: Handover, val gain: Float, val seconds: Double)

/** Whole samples this app can work on. */
@OptIn(UnstableApi::class)
private val Format.workable: Boolean
    get() = sampleMimeType == MimeTypes.AUDIO_RAW && channelCount > 0 && sampleRate > 0 &&
        pcmEncoding in setOf(C.ENCODING_PCM_16BIT, C.ENCODING_PCM_FLOAT, C.ENCODING_PCM_32BIT, C.ENCODING_PCM_24BIT)

@OptIn(UnstableApi::class)
private val Format.frame: Int get() = Util.getByteDepth(pcmEncoding) * channelCount

/** The silence an MP3 or AAC encoder puts before a song, in seconds. */
@OptIn(UnstableApi::class)
private val Format.delay: Double get() = maxOf(encoderDelay, 0).toDouble() / sampleRate

/**
 * Mixes songs into each other on their way to the speaker. A little before a song's mix starts, the
 * rest of it is taken in rather than sent on: what comes before the mix is still played, and what's in
 * it is kept until the next song's sound comes, right behind it. That goes on mixed with what was kept,
 * as if the next song started there. When it doesn't come in time, or something else does, what was
 * kept is played after all, and the songs just follow each other.
 */
@OptIn(UnstableApi::class)
class MixSink(sink: AudioSink, private val plan: () -> MixPlan?) : ForwardingAudioSink(sink) {
    private class Piece(val data: ByteBuffer, val us: Long)
    private enum class State { PLAIN, TAKING, MIXING }

    private var state = State.PLAIN
    private var mix: MixPlan? = null
    private var format: Format? = null

    /** Whose sound comes in now, and when it started on the player's clock. */
    private var song: String? = null
    private var offsetUs = 0L

    /** The same for the song being taken in: the next one's sound may be here already. */
    private var takenUs = 0L

    /** Still to be played before the mix, and what the mix needs of the song ending. */
    private val held = ArrayDeque<Piece>()
    private val tape = ArrayDeque<Piece>()
    private var tapeUs = 0L
    private var ranDry = 0L

    /** Asked for by the song after, while the one before is still being played from [held]. */
    private var nextConfig: AudioSink.AudioSinkConfig? = null
    private var nextJumps = false
    private var ending = false
    private var topped = false

    /** Not all taken by the speaker yet: the same buffer has to come again until it is. */
    private var passing: ByteBuffer? = null
    private var made: ByteBuffer? = null
    private var madeUs = 0L
    private var failure: Exception? = null

    private var blend: Blend? = null
    private var tapeFormat: Format? = null
    private var rates: Rates? = null
    private var scratch = ByteBuffer.allocateDirect(0)

    /**
     * How far ahead of what's heard the player is told it is. It only starts on the next song in the
     * last 10 seconds of the one before, and a mix can be longer than that.
     */
    @Volatile
    var aheadUs = 0L
        private set

    /** The mix that has begun last: the player may take a moment to say that it's on the next song. */
    @Volatile
    var begun: MixPlan? = null
        private set

    private val putOff: Boolean get() = state == State.TAKING || held.isNotEmpty()

    /** Said before each buffer: the song (its id in the queue) it's of. */
    fun now(song: String?, offsetUs: Long) {
        this.song = song
        this.offsetUs = offsetUs
    }

    override fun configure(config: AudioSink.AudioSinkConfig) {
        if (putOff) {
            nextConfig = config
            return
        }
        format = config.format
        super.configure(config)
    }

    override fun handleDiscontinuity() {
        if (putOff) nextJumps = true else super.handleDiscontinuity()
    }

    override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
        failure?.let {
            failure = null
            throw it
        }
        if (state == State.TAKING) {
            val m = mix!!
            val wanted = plan() === m
            if (wanted && song == m.from && nextConfig == null) {
                take(buffer, presentationTimeUs)
                pump()
                return true
            }
            if (wanted && song == m.to && (nextConfig?.format ?: format)?.workable == true) {
                if (!topUp() || !pump()) return false
                begin(m)
            } else {
                giveUp()
            }
        }
        if (state == State.MIXING) {
            if (song == mix?.to) return mixed(buffer, presentationTimeUs, encodedAccessUnitCount)
            settle()
        }
        if (held.isNotEmpty() && !pump()) return false
        catchUp()
        if (passing !== buffer && due(presentationTimeUs)) {
            state = State.TAKING
            takenUs = offsetUs
            ranDry = 0
            topped = false
            take(buffer, presentationTimeUs)
            return true
        }
        return super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount).also { passing = if (it) null else buffer }
    }

    /** How far into its song sound at [us] on the player's clock is, in seconds. */
    private fun into(us: Long, f: Format) = (us - offsetUs) / 1e6 - f.delay

    /** The mix starts soon after this. */
    private fun due(us: Long): Boolean {
        val p = plan() ?: return false
        val f = format ?: return false
        if (p.from != song || !f.workable || into(us, f) !in p.how.outAt - AHEAD..p.how.outAt) return false
        mix = p
        return true
    }

    private fun copy(b: ByteBuffer, from: Int, to: Int): ByteBuffer {
        val part = b.duplicate()
        part.limit(b.position() + to).position(b.position() + from)
        return ByteBuffer.allocateDirect(to - from).order(ByteOrder.nativeOrder()).put(part).apply { flip() }
    }

    private fun take(b: ByteBuffer, us: Long) {
        val f = format!!
        val frames = b.remaining() / f.frame
        val cut = ((mix!!.how.outAt - into(us, f)) * f.sampleRate).roundToLong().coerceIn(0, frames.toLong()).toInt()
        if (cut > 0) held += Piece(copy(b, 0, cut * f.frame), us)
        if (cut < frames && tapeUs < MOST_US) {
            tape += Piece(copy(b, cut * f.frame, frames * f.frame), us + cut * 1_000_000L / f.sampleRate)
            tapeUs += (frames - cut) * 1_000_000L / f.sampleRate
        }
        b.position(b.limit())
    }

    /**
     * The speaker's side keeps back as much as an MP3 has as padding at its end, and drops it when the
     * next song comes. So it gets that much more, for what's before the mix to be played to its end.
     */
    private fun topUp(): Boolean {
        val f = format!!
        if (topped) return true
        topped = true
        var more = if (f.pcmEncoding == C.ENCODING_PCM_16BIT) maxOf(f.encoderPadding, 0) * f.frame else 0
        for (p in tape.toList()) {
            if (more <= 0) break
            val n = minOf(more, p.data.remaining())
            held += Piece(copy(p.data, 0, n), p.us)
            more -= n
        }
        return true
    }

    /** Plays what's held, as far as it's taken. True: all of it is. */
    private fun pump(): Boolean {
        while (true) {
            val p = held.firstOrNull() ?: break
            if (!super.handleBuffer(p.data, p.us, 1)) return false
            held.removeFirst()
        }
        if (ending && state != State.TAKING) {
            ending = false
            super.playToEndOfStream()
        }
        return true
    }

    /** No mix: what was kept is played after all. */
    private fun giveUp() {
        // (topped up, some of it is there already)
        var twice = if (topped) held.sumOf { p -> if (tape.isNotEmpty() && p.us >= tape.first().us) p.data.remaining() else 0 } else 0
        while (twice > 0 && held.isNotEmpty()) twice -= held.removeLast().data.remaining()
        held += tape
        settle()
    }

    private fun settle() {
        state = State.PLAIN
        mix = null
        tape.clear()
        tapeUs = 0
        blend = null
        rates = null
        made = null
    }

    /** What was put off while the song before was still being played. */
    private fun catchUp() {
        nextConfig?.let {
            nextConfig = null
            format = it.format
            super.configure(it)
        }
        if (nextJumps) {
            nextJumps = false
            super.handleDiscontinuity()
        }
    }

    private fun begin(m: MixPlan) {
        val a = format!!
        val config = nextConfig ?: AudioSink.AudioSinkConfig.Builder(a).build()
        nextConfig = null
        nextJumps = false
        val b = config.format
        format = b
        // The encoder's silence before the song is left out here: the speaker's side would take it from the mix.
        val c = AudioSink.AudioSinkConfig.Builder(b.buildUpon().setEncoderDelay(0).build()).setPreferredBufferSizeOverride(config.preferredBufferSizeOverride)
            .setOutputChannelMapping(config.outputChannelMapping).setTimeline(config.timeline)
        config.mediaPeriodId?.let { c.setMediaPeriodId(it) }
        super.configure(c.build())
        super.handleDiscontinuity()
        tapeFormat = a
        rates = Rates(a.sampleRate, b.sampleRate, b.channelCount)
        blend = Blend(m.how, b.sampleRate, b.channelCount)
        state = State.MIXING
        begun = m
        aheadUs = 0
    }

    private fun mixed(buffer: ByteBuffer, us: Long, count: Int): Boolean {
        val f = format!!
        val out = made ?: run {
            val frames = buffer.remaining() / f.frame
            val skip = ((mix!!.how.inAt - into(us, f)) * f.sampleRate).roundToLong().coerceAtLeast(0)
            if (skip >= frames) {
                buffer.position(buffer.limit())
                return true
            }
            madeUs = us + skip * 1_000_000 / f.sampleRate
            mixInto(buffer, skip.toInt(), frames - skip.toInt(), f).also { made = it }
        }
        if (!super.handleBuffer(out, madeUs, count)) return false
        made = null
        buffer.position(buffer.limit())
        if (blend!!.over) settle()
        return true
    }

    private fun mixInto(buffer: ByteBuffer, skip: Int, frames: Int, f: Format): ByteBuffer {
        val blend = blend!!
        val src = buffer.duplicate().order(ByteOrder.nativeOrder())
        src.position(src.position() + skip * f.frame)
        val next = samples(src, f.pcmEncoding)!!
        val x = FloatArray(frames * f.channelCount) { next() }
        while (blend.shortOf(frames)) {
            val p = tape.removeFirstOrNull()
            if (p == null) blend.end() else unwind(p, tapeFormat!!, f.channelCount)
        }
        blend.run(x, frames)
        val size = frames * f.frame
        if (scratch.capacity() < size) scratch = ByteBuffer.allocateDirect(size).order(ByteOrder.nativeOrder())
        val out = scratch
        out.clear()
        for (v in x) {
            val y = v.coerceIn(-1f, 1f).toDouble()
            when (f.pcmEncoding) {
                C.ENCODING_PCM_16BIT -> out.putShort((y * 32768).roundToLong().coerceIn(-32768, 32767).toInt().toShort())
                C.ENCODING_PCM_FLOAT -> out.putFloat(y.toFloat())
                C.ENCODING_PCM_32BIT -> out.putInt((y * 2147483648.0).roundToLong().coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt())
                else -> (y * 8388608).roundToLong().coerceIn(-8388608, 8388607).toInt().let {
                    out.putShort(it.toShort())
                    out.put((it shr 16).toByte())
                }
            }
        }
        out.flip()
        return out
    }

    /** Gives the mix a piece of what was kept, in the next song's channels and rate, as loud as it was. */
    private fun unwind(p: Piece, a: Format, ch: Int) {
        val next = samples(p.data, a.pcmEncoding)!!
        val frames = p.data.remaining() / a.frame
        val gain = mix!!.gain
        val one = FloatArray(a.channelCount)
        val x = FloatArray(frames * ch)
        for (i in 0 until frames) {
            for (c in one.indices) one[c] = next() * gain
            for (c in 0 until ch) x[i * ch + c] = if (one.size == 1) one[0] else if (ch == 1) one.average().toFloat() else one.getOrElse(c) { 0f }
        }
        rates!!.feed(x, x.size) { y, n -> blend!!.feed(y, n) }
    }

    override fun getCurrentPositionUs(sourceEnded: Boolean): Long {
        // (asked for every few hundredths of a second, also when no sound comes in)
        if (held.isNotEmpty() || state == State.TAKING) {
            try {
                if (pump() && state == State.TAKING) {
                    val at = SystemClock.elapsedRealtime()
                    if (ranDry == 0L) ranDry = at else if (at - ranDry > PATIENCE_MS) giveUp()
                }
            } catch (e: AudioSink.WriteException) {
                failure = e
            } catch (e: AudioSink.InitializationException) {
                failure = e
            }
        }
        val at = super.getCurrentPositionUs(sourceEnded)
        val m = mix
        val f = format
        if (state != State.TAKING || at == AudioSink.CURRENT_POSITION_NOT_SET || m == null || f == null || (at - takenUs) / 1e6 - f.delay < m.how.outAt - CALL) {
            aheadUs = 0
            return at
        }
        val last = takenUs + ((m.seconds - LAST) * 1e6).toLong()
        aheadUs = maxOf(last - at, 0)
        return at + aheadUs
    }

    override fun play() {
        ranDry = 0
        super.play()
    }

    override fun playToEndOfStream() {
        if (state == State.TAKING) giveUp()
        if (held.isEmpty()) return super.playToEndOfStream()
        ending = true
        pump()
    }

    override fun isEnded(): Boolean = held.isEmpty() && !ending && super.isEnded()

    override fun hasPendingData(): Boolean = held.isNotEmpty() || super.hasPendingData()

    override fun flush() {
        forget()
        super.flush()
    }

    override fun reset() {
        forget()
        super.reset()
    }

    private fun forget() {
        held.clear()
        settle()
        passing = null
        failure = null
        ending = false
        begun = null
        aheadUs = 0
        catchUp()
    }

    private companion object {
        /** How long before the mix the rest of the song is taken in, in seconds: the next one has that long to come. */
        const val AHEAD = 6.0
        const val MOST_US = 60_000_000L

        /** How long before the mix the player is to go on to the next song's sound, and what's to be left of this one for that. */
        const val CALL = 3.0
        const val LAST = 9.0

        /** How long the next song may still take once all before the mix has been sent to the speaker, which has some left. */
        const val PATIENCE_MS = 150L
    }
}

/**
 * Listens to songs for what mixing them needs ([MixFacts]), one at a time and much faster than they
 * play. They come from the same place and through the same decoder as when they're played, so that a
 * beat is found where it will be heard.
 */
@OptIn(UnstableApi::class)
class MixEar(
    private val app: Application,
    private val source: DataSource.Factory,
    private val store: MixFactsStore,
    /** Whether a song may be fetched for this now. */
    private val may: (Track) -> Boolean,
) {
    private val thread by lazy { Handler(HandlerThread("plexora-ear", Process.THREAD_PRIORITY_BACKGROUND).apply { start() }.looper) }
    private val _facts = MutableStateFlow(emptyMap<String, MixFacts?>())

    /** What's known of the songs asked for, by key. Null for one that couldn't be listened to. */
    val facts: StateFlow<Map<String, MixFacts?>> = _facts

    /** The song being listened to, by key, and how many seconds of it have been. */
    private val _now = MutableStateFlow<Pair<String, Int>?>(null)
    val now: StateFlow<Pair<String, Int>?> = _now

    /** Why the songs that couldn't be listened to couldn't, by key. */
    @Volatile
    var why = emptyMap<String, String>()
        private set

    private val wanted = sortedMapOf<Int, List<Track>>()
    private var player: ExoPlayer? = null
    private var on: Track? = null
    private val sink = EarSink()

    /** Has these listened to, those of a lower [rank] before others. Replaces those asked for before in that rank. */
    fun want(tracks: List<Track>, rank: Int) {
        thread.post {
            wanted[rank] = tracks
            // (those that couldn't be are tried again)
            val again = tracks.mapTo(HashSet()) { it.key }.filter { it in _facts.value && _facts.value[it] == null }
            if (again.isNotEmpty()) _facts.value -= again.toSet()
            val known = tracks.filter { it.key !in _facts.value }.mapNotNull { t -> store.of(t.key)?.let { t.key to it } }
            if (known.isNotEmpty()) _facts.value += known
            // (one that nobody waits for any more is left)
            if (on != null && wanted.values.none { l -> l.any { it.key == on!!.key } }) done(null, tried = false)
            next()
        }
    }

    /** Another server's songs have the same keys. */
    fun forget() {
        thread.post {
            wanted.clear()
            _facts.value = emptyMap()
            why = emptyMap()
            if (on != null) done(null, tried = false)
        }
    }

    private fun next() {
        if (on != null) return
        val t = wanted.values.firstNotNullOfOrNull { l -> l.firstOrNull { it.key !in _facts.value && may(it) } }
        if (t == null) {
            player?.release()
            player = null
            return
        }
        on = t
        _now.value = t.key to 0
        sink.start(quick = t.lossless && t.playable && t.durationMs > 2.5 * HeardSong.EDGE * 1000)
        val p = player ?: make().also { player = it }
        p.setMediaItem(MediaItem.fromUri("${MusicPlayer.SONG}:${t.key}"))
        p.prepare()
        p.play()
        thread.postDelayed(late, LATE_MS)
    }

    /** It goes on: a slow connection isn't given up on as long as it does. */
    private fun going(ear: SongEar, seconds: Int) {
        val t = on ?: return
        if (sink.ear !== ear) return
        _now.value = t.key to seconds
        thread.removeCallbacks(late)
        thread.postDelayed(late, LATE_MS)
    }

    private val late = Runnable {
        done(null, "nothing came for ${LATE_MS / 1000} seconds, after ${_now.value?.second ?: 0}")
        next()
    }

    private fun done(f: MixFacts?, reason: String = "", tried: Boolean = true) {
        val t = on ?: return
        thread.removeCallbacks(late)
        on = null
        _now.value = null
        player?.stop()
        why = if (f == null && tried) why + (t.key to reason) else why - t.key
        if (f != null) store.keep(t.key, f)
        if (f != null || tried) _facts.value += t.key to f
    }

    private fun make() = ExoPlayer.Builder(app, Renderers(app) { sink })
        .setLooper(thread.looper)
        .setLoadControl(DefaultLoadControl.Builder().setBufferDurationsMs(15_000, 30_000, 500, 500).build())
        .setMediaSourceFactory(DefaultMediaSourceFactory(source, DefaultExtractorsFactory().setConstantBitrateSeekingAlwaysEnabled(true)))
        .build()
        .apply {
            addListener(object : Player.Listener {
                override fun onPlaybackStateChanged(state: Int) {
                    if (state != Player.STATE_ENDED || on == null) return
                    val heard = sink.ear.heard()
                    on?.let { store.keep(it.key, heard.wave()) }
                    done(heard.facts(), "only ${heard.len.toInt()} seconds of sound were found")
                    next()
                }

                override fun onPlayerError(error: PlaybackException) {
                    done(null, listOfNotNull(error.errorCodeName.removePrefix("ERROR_CODE_").lowercase().replace('_', ' '), error.cause?.javaClass?.simpleName).joinToString(", "))
                    next()
                }
            })
        }

    /** Takes sound as fast as it comes, and gives it to [ear]. */
    private inner class EarSink : ForwardingAudioSink(DefaultAudioSink.Builder(app).build()) {
        @Volatile
        var ear = SongEar()

        @Volatile
        private var quick = false

        /** The start is in, and the player is on its way to the end. */
        private var leaping = false
        private var jumped = false
        private var format: Format? = null
        private var offsetUs = 0L
        private var at = AudioSink.CURRENT_POSITION_NOT_SET
        private var ended = false
        private var mono = FloatArray(0)
        private var pieces = 0

        fun start(quick: Boolean) {
            ear = SongEar()
            this.quick = quick
        }

        override fun configure(config: AudioSink.AudioSinkConfig) {
            format = config.format
        }

        override fun setOutputStreamOffsetUs(us: Long) {
            offsetUs = us
        }

        override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
            val f = format
            if (f != null && f.workable && !leaping) {
                val frames = buffer.remaining() / f.frame
                val into = (presentationTimeUs - offsetUs) / 1e6 - f.delay
                if (jumped) {
                    jumped = false
                    ear.jump(into)
                }
                // (an encoder's silence comes before the song)
                val skip = (-into * f.sampleRate).roundToLong().coerceIn(0, frames.toLong()).toInt()
                val next = samples(buffer.duplicate().order(ByteOrder.nativeOrder()), f.pcmEncoding)!!
                if (mono.size < frames) mono = FloatArray(frames)
                for (i in 0 until frames) {
                    var sum = 0f
                    repeat(f.channelCount) { sum += next() }
                    if (i >= skip) mono[i - skip] = sum / f.channelCount
                }
                ear.hear(mono, frames - skip, f.sampleRate)
                if (++pieces % 64 == 0) {
                    val whose = ear
                    thread.post { going(whose, into.toInt()) }
                }
                at = presentationTimeUs + frames * 1_000_000L / f.sampleRate
                if (quick && ear.startHeard) {
                    quick = false
                    leaping = true
                    thread.post {
                        val p = player ?: return@post
                        if (p.duration > 0) p.seekTo(maxOf(p.duration - (HeardSong.EDGE * 1000).toLong() - 1000, p.currentPosition)) else leaping = false
                    }
                }
            }
            buffer.position(buffer.limit())
            return true
        }

        override fun getCurrentPositionUs(sourceEnded: Boolean) = at
        override fun playToEndOfStream() { ended = true }
        override fun isEnded() = ended

        /** (or the player, waiting for more before it starts, wouldn't move on and so not load any more) */
        override fun hasPendingData() = !ended
        override fun handleDiscontinuity() = Unit
        override fun play() = Unit
        override fun pause() = Unit
        override fun flush() {
            at = AudioSink.CURRENT_POSITION_NOT_SET
            ended = false
            if (leaping) jumped = true
            leaping = false
        }

        override fun reset() = flush()
    }

    companion object {
        /** What plays, what's looked through for songs that mix well, and the playlist on the page. */
        const val PLAYING = 0
        const val FINDING = 1
        const val LISTED = 2
        private const val LATE_MS = 60_000L
    }
}
