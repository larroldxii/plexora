package com.plexora.app.player

import android.content.Context
import android.media.MediaFormat
import android.media.audiofx.LoudnessEnhancer
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import androidx.media3.exoplayer.audio.MediaCodecAudioRenderer
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.MediaSource
import com.plexora.core.EqSettings
import com.plexora.core.Equalizer
import com.plexora.core.Fade
import com.plexora.core.SoundTape
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.roundToInt

/**
 * Where a player's sound goes: through the equalizer, to the phone's speaker or headphones.
 * [full]: songs with more than 16 bits keep them. Such sound can't be played faster or slower,
 * which the second player of a fade has to be ([Fader]).
 */
@OptIn(UnstableApi::class)
fun phoneSink(context: Context, eq: EqualizerProcessor, full: Boolean): AudioSink {
    val sink = DefaultAudioSink.Builder(context).setAudioProcessors(arrayOf<AudioProcessor>(eq)).setEnableFloatOutput(full).build()
    return if (full) FullSink(sink, eq) else sink
}

/** ExoPlayer's own renderers, with the sound going to [sink]. */
@OptIn(UnstableApi::class)
class Renderers(context: Context, private val sink: (Context) -> AudioSink) : DefaultRenderersFactory(context) {
    override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioOutputPlaybackParams: Boolean) = sink(context)

    override fun buildAudioRenderers(
        context: Context, extensionRendererMode: Int, mediaCodecSelector: MediaCodecSelector, enableDecoderFallback: Boolean, audioSink: AudioSink,
        eventHandler: Handler, eventListener: AudioRendererEventListener, out: ArrayList<Renderer>,
    ) {
        out += object : MediaCodecAudioRenderer(context, codecAdapterFactory, mediaCodecSelector, enableDecoderFallback, eventHandler, eventListener, audioSink) {
            /** The songs whose sound is on its way, by when they start on the player's clock. */
            private val songs = LinkedHashMap<Long, String>()

            override fun onStreamChanged(formats: Array<out Format>, startPositionUs: Long, offsetUs: Long, mediaPeriodId: MediaSource.MediaPeriodId) {
                super.onStreamChanged(formats, startPositionUs, offsetUs, mediaPeriodId)
                val i = timeline.getIndexOfPeriod(mediaPeriodId.periodUid)
                if (i == C.INDEX_UNSET) return
                songs -= offsetUs
                songs[offsetUs] = timeline.getWindow(timeline.getPeriod(i, Timeline.Period()).windowIndex, Timeline.Window()).mediaItem.mediaId
                if (songs.size > 4) songs -= songs.keys.first()
            }

            override fun processOutputBuffer(
                positionUs: Long, elapsedRealtimeUs: Long, codec: MediaCodecAdapter?, buffer: ByteBuffer?, bufferIndex: Int, bufferFlags: Int, sampleCount: Int,
                bufferPresentationTimeUs: Long, isDecodeOnlyBuffer: Boolean, isLastBuffer: Boolean, format: Format,
            ): Boolean {
                (audioSink as? MixSink)?.now(songs[outputStreamOffsetUs], outputStreamOffsetUs)
                return super.processOutputBuffer(positionUs, elapsedRealtimeUs, codec, buffer, bufferIndex, bufferFlags, sampleCount, bufferPresentationTimeUs, isDecodeOnlyBuffer, isLastBuffer, format)
            }

            override fun getMediaFormat(format: Format, codecMimeType: String, codecMaxInputSize: Int, codecOperatingRate: Float) =
                super.getMediaFormat(format, codecMimeType, codecMaxInputSize, codecOperatingRate).also { decodeAs(it, format) }
        }
    }
}

/** Where the sink takes floats, every song would be decoded to them. Those without more than 16 bits stay as they are. */
@OptIn(UnstableApi::class)
internal fun decodeAs(asked: MediaFormat, song: Format) {
    if (asked.containsKey(MediaFormat.KEY_PCM_ENCODING) && !Util.isEncodingHighResolutionPcm(song.pcmEncoding)) asked.setInteger(MediaFormat.KEY_PCM_ENCODING, C.ENCODING_PCM_16BIT)
}

/** The samples in [b], one at a time from -1 to 1, or null for a kind of sound that isn't known here. */
@OptIn(UnstableApi::class)
internal fun samples(b: ByteBuffer, encoding: Int): (() -> Float)? = when (encoding) {
    C.ENCODING_PCM_16BIT -> ({ b.short / 32768f })
    C.ENCODING_PCM_FLOAT -> ({ b.float })
    C.ENCODING_PCM_32BIT -> ({ b.int / 2147483648f })
    C.ENCODING_PCM_24BIT -> ({ ((b.short.toInt() and 0xFFFF) or (b.get().toInt() shl 16)) / 8388608f })
    else -> null
}

/**
 * Sends sound of more than 16 bits on as floats, which hold 24 bits exactly. ExoPlayer leaves
 * its audio processors out for those, so the equalizer is run here.
 */
@OptIn(UnstableApi::class)
class FullSink(sink: AudioSink, private val processor: EqualizerProcessor) : ForwardingAudioSink(sink) {
    /** The format coming in, when it's one for here. */
    private var format: Format? = null
    private var eq: Equalizer? = null
    private var used: EqSettings? = null
    private var scratch: ByteBuffer = ByteBuffer.allocateDirect(0)

    /** Made of the buffer that came in, and not all taken yet: the same one comes again until it is. */
    private var waiting: ByteBuffer? = null

    override fun configure(config: AudioSink.AudioSinkConfig) {
        val f = config.format
        val was = format
        format = f.takeIf { it.sampleMimeType == MimeTypes.AUDIO_RAW && it.pcmEncoding != C.ENCODING_PCM_16BIT && samples(scratch, it.pcmEncoding) != null }
        if (format == null) return super.configure(config)
        if (eq == null || was?.sampleRate != f.sampleRate || was.channelCount != f.channelCount) {
            eq = Equalizer(f.sampleRate, f.channelCount)
            used = null
        }
        val b = AudioSink.AudioSinkConfig.Builder(f.buildUpon().setPcmEncoding(C.ENCODING_PCM_FLOAT).build()).setOutputChannelMapping(config.outputChannelMapping).setTimeline(config.timeline)
        config.mediaPeriodId?.let { b.setMediaPeriodId(it) }
        super.configure(b.build())
    }

    override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
        val f = format ?: return super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
        val out = waiting ?: floats(buffer, f).also { waiting = it }
        if (!super.handleBuffer(out, presentationTimeUs, encodedAccessUnitCount)) return false
        waiting = null
        buffer.position(buffer.limit())
        return true
    }

    private fun floats(buffer: ByteBuffer, f: Format): ByteBuffer {
        val n = buffer.remaining() / Util.getByteDepth(f.pcmEncoding)
        if (scratch.capacity() < n * 4) scratch = ByteBuffer.allocateDirect(n * 4).order(ByteOrder.nativeOrder())
        val out = scratch
        out.clear()
        val next = samples(buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN), f.pcmEncoding)!!
        val now = processor.settings
        if (now !== used) {
            eq?.set(now)
            used = now
        }
        val eq = eq?.takeIf { it.active }
        for (i in 0 until n) out.putFloat(if (eq == null) next() else eq.run(i % f.channelCount, next().toDouble()).coerceIn(-1.0, 1.0).toFloat())
        out.flip()
        return out
    }

    override fun flush() {
        waiting = null
        super.flush()
    }

    override fun reset() {
        waiting = null
        super.reset()
    }
}

/**
 * The sound on its way to the speaker, for the visualizers. It's only kept while they're [on], and
 * [hear] gives what is heard now rather than what was sent last.
 */
class Listener {
    val tape = SoundTape()

    @Volatile
    var on = false

    /** The song's bits reach Android as they are, as floats. Null before there's any sound. */
    @Volatile
    var full: Boolean? = null
        private set

    /** How long sound takes from the player to the ear, in milliseconds, or 0 while that isn't known. */
    @Volatile
    var delayMs = 0
        private set

    private class At(val us: Long, val since: Long)

    @Volatile
    private var at: At? = null

    @Volatile
    private var moving = false

    /** The last samples heard, or silence while nothing plays. */
    fun hear(into: FloatArray): Boolean {
        val a = at
        if (a == null || !moving) {
            into.fill(0f)
            return false
        }
        // (the player asks where it is every few hundredths of a second)
        val since = ((SystemClock.elapsedRealtimeNanos() - a.since) / 1000).coerceIn(0, 60_000)
        return tape.read(a.us + since, into)
    }

    @OptIn(UnstableApi::class)
    fun tap(sink: AudioSink): AudioSink = object : ForwardingAudioSink(sink) {
        private var format: Format? = null
        private var last = C.TIME_UNSET
        private var end = 0L
        private var delay = 0.0
        private var samples = FloatArray(0)

        override fun configure(config: AudioSink.AudioSinkConfig) {
            format = config.format
            full = Util.isEncodingHighResolutionPcm(config.format.pcmEncoding)
            super.configure(config)
        }

        override fun getCurrentPositionUs(sourceEnded: Boolean): Long = super.getCurrentPositionUs(sourceEnded).also {
            at = if (it == AudioSink.CURRENT_POSITION_NOT_SET) null else At(it, SystemClock.elapsedRealtimeNanos())
        }

        override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
            // (a buffer that didn't fit comes again, partly read)
            if (on && presentationTimeUs != last) format?.let { copy(buffer, presentationTimeUs, it) }
            if (presentationTimeUs != last) format?.let { end = presentationTimeUs + length(buffer, it) }
            last = presentationTimeUs
            return super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount).also { if (it) measure() }
        }

        private fun length(buffer: ByteBuffer, f: Format) =
            if (f.sampleMimeType != MimeTypes.AUDIO_RAW || f.channelCount < 1 || f.sampleRate < 1) 0 else buffer.remaining() / (Util.getByteDepth(f.pcmEncoding) * f.channelCount) * 1_000_000L / f.sampleRate

        /** From what was just sent to what is heard now. It goes up and down with each buffer, so it's evened out. */
        private fun measure() {
            val a = at
            if (a == null || !moving) return
            val now = (end - a.us - (SystemClock.elapsedRealtimeNanos() - a.since) / 1000) / 1000.0
            if (now !in 0.0..5000.0) return
            delay = if (delay == 0.0) now else delay + (now - delay) * 0.05
            delayMs = (delay / 10).roundToInt() * 10
        }

        private fun copy(buffer: ByteBuffer, timeUs: Long, f: Format) {
            if (f.sampleMimeType != MimeTypes.AUDIO_RAW || f.channelCount < 1) return
            val b = buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
            val next = samples(b, f.pcmEncoding) ?: return
            val n = b.remaining() / (Util.getByteDepth(f.pcmEncoding) * f.channelCount)
            if (samples.size < n) samples = FloatArray(n)
            for (i in 0 until n) {
                var sum = 0f
                repeat(f.channelCount) { sum += next() }
                samples[i] = sum / f.channelCount
            }
            tape.write(timeUs, samples, n, f.sampleRate)
        }

        override fun play() {
            moving = true
            super.play()
        }

        override fun pause() {
            moving = false
            super.pause()
        }

        override fun flush() {
            forget()
            super.flush()
        }

        override fun reset() {
            forget()
            super.reset()
        }

        private fun forget() {
            tape.clear()
            last = C.TIME_UNSET
            at = null
            delay = 0.0
            delayMs = 0
        }
    }
}

/** Runs [Equalizer] on the sound. It's always in the way, so that it can be turned on at any time. */
@OptIn(UnstableApi::class)
class EqualizerProcessor : BaseAudioProcessor() {
    @Volatile
    var settings = EqSettings()
    private var used: EqSettings? = null
    private var eq: Equalizer? = null

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT) throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        return inputAudioFormat
    }

    override fun onFlush(streamMetadata: AudioProcessor.StreamMetadata) {
        eq = Equalizer(inputAudioFormat.sampleRate, inputAudioFormat.channelCount)
        used = null
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val size = inputBuffer.remaining()
        if (size == 0) return
        val out = replaceOutputBuffer(size)
        val eq = eq
        val now = settings
        if (now !== used) {
            eq?.set(now)
            used = now
        }
        if (eq == null || !eq.active) {
            out.put(inputBuffer)
        } else {
            val channels = inputAudioFormat.channelCount
            while (inputBuffer.remaining() >= 2 * channels) {
                for (c in 0 until channels) {
                    val y = eq.run(c, inputBuffer.short / 32768.0)
                    out.putShort((y * 32768).coerceIn(-32768.0, 32767.0).toInt().toShort())
                }
            }
        }
        out.flip()
    }
}

/**
 * How loud the main player is: its song's level, a fade, and the sleep timer's. A level over 1 is
 * made by Android's loudness effect, as a player's volume only turns down.
 */
class Levels(private val exo: ExoPlayer, session: Int) {
    private val main = Handler(Looper.getMainLooper())
    private val booster = try {
        LoudnessEnhancer(session)
    } catch (e: RuntimeException) {
        null // a device without it: quiet songs stay quiet
    }
    private var target = 1f

    /** The song's level as it is now, on its way to what it should be. */
    var song = 1f
        private set

    /** Both players' sound goes through the effect. */
    var boost = 1f
        private set

    /** The level the song is to have, as far as this phone can play it that loud. */
    val wanted: Float get() = able(target)

    fun able(factor: Float) = if (booster == null) minOf(factor, 1f) else factor

    var fade = 1f
        set(v) {
            field = v
            apply()
        }
    var sleep = 1f
        set(v) {
            field = v
            apply()
        }

    fun song(factor: Float, now: Boolean) {
        target = factor
        if (now) song = factor
        main.removeCallbacks(glide)
        glide.run()
    }

    /** A new level is slid to: a jump would be heard. */
    private val glide = object : Runnable {
        override fun run() {
            val far = target - song
            song = if (abs(far) < 0.03f) target else song + far * 0.2f
            apply()
            if (song != target) main.postDelayed(this, 30)
        }
    }

    private fun apply() {
        val b = if (booster == null) 1f else maxOf(song, 1f)
        if (b != boost) {
            boost = b
            try {
                booster?.setTargetGain((2000 * log10(b)).toInt())
                booster?.enabled = b > 1f
            } catch (e: RuntimeException) {
                // (taken over by another app)
            }
        }
        exo.volume = (minOf(song, 1f) * fade * sleep).coerceIn(0f, 1f)
    }
}

/**
 * Overlaps songs. A second player gets the song that's ending and plays along silently for its last
 * moments. Then the main one goes on to the next song and the second one is heard instead, fading out.
 * The main player stays the one that says what's playing. When anything isn't ready in time the songs
 * follow each other without a fade.
 */
class Fader(private val main: Handler, private val exo: ExoPlayer, private val levels: Levels, make: () -> ExoPlayer) {
    private class Plan(val item: MediaItem, val at: Long, val fade: Fade, val go: () -> Boolean)

    private val tail by lazy(LazyThreadSafetyMode.NONE, make)
    private var plan: Plan? = null
    private var fading = false

    /** Whether a song is ending under the one playing. */
    val busy: Boolean get() = fading

    /** Overlaps [item], the song playing, from [at] on. [go] moves the main player on, unless it shouldn't any more. */
    fun plan(item: MediaItem, at: Long, fade: Fade, go: () -> Boolean) {
        if (fading) return
        val left = at - exo.currentPosition
        plan?.let {
            if (it.item.mediaId == item.mediaId && abs(it.at - at) < 50 && it.fade == fade) return
            drop()
        }
        if (left !in LEAD_MS + 1000..PREPARE_MS) return
        val p = Plan(item, at, fade, go)
        plan = p
        tail.volume = 0f
        tail.setMediaItem(item, at - LEAD_MS)
        tail.playWhenReady = false
        tail.prepare()
        later(left - LEAD_MS) { lead(p) }
    }

    /** No fade after all, or no more of the one that's on. */
    fun drop() {
        if (plan == null && !fading) return
        main.removeCallbacksAndMessages(TOKEN)
        plan = null
        fading = false
        tail.stop()
        tail.clearMediaItems()
        levels.fade = 1f
    }

    private fun later(ms: Long, f: () -> Unit) {
        main.postAtTime(f, TOKEN, SystemClock.uptimeMillis() + maxOf(ms, 0))
    }

    private fun onTime(p: Plan, at: Long) = exo.isPlaying && exo.currentMediaItem?.mediaId == p.item.mediaId && abs(exo.currentPosition - at) < 500

    /** The second player starts, silently. */
    private fun lead(p: Plan) {
        if (!onTime(p, p.at - LEAD_MS) || tail.playbackState != Player.STATE_READY) return drop()
        tail.play()
        later(500) {
            // They didn't start at the same instant: it catches up, or waits.
            val off = exo.currentPosition - tail.currentPosition
            if (abs(off) > 10) tail.setPlaybackSpeed((1 + off / CATCH_UP_MS.toFloat()).coerceIn(0.5f, 2f))
            later(CATCH_UP_MS) { tail.setPlaybackSpeed(1f) }
        }
        later(p.at - exo.currentPosition) { swap(p) }
    }

    private fun swap(p: Plan) {
        if (!onTime(p, p.at) || !tail.isPlaying) return drop()
        val was = levels.song
        fading = true
        // (dropped by the queue's own changes while it moves on, were it still planned)
        plan = null
        if (!p.go()) return drop()
        val from = SystemClock.uptimeMillis()
        fun step() {
            val t = (SystemClock.uptimeMillis() - from) / 1000.0
            if (t >= p.fade.overlap) return drop()
            val (out, into) = p.fade.volumes(t)
            tail.volume = (was / levels.boost * out * levels.sleep).coerceIn(0f, 1f)
            levels.fade = into
            later(20, ::step)
        }
        step()
    }

    private companion object {
        val TOKEN = Any()

        /** How long before the overlap the second player plays along. */
        const val LEAD_MS = 1500L
        const val CATCH_UP_MS = 600L
        const val PREPARE_MS = 15_000L
    }
}
