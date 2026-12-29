package com.plexora.app

import android.media.AudioDeviceInfo
import android.os.SystemClock
import androidx.media3.common.AudioAttributes
import androidx.media3.common.AuxEffectInfo
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.audio.AudioSink
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

/** A speaker that takes sound at the pace it's heard. Robolectric's takes it all at once. */
class SilentSink : AudioSink {
    /** Everything it was sent, with when, once this is set. */
    @Volatile
    var kept: ByteArrayOutputStream? = null
    val times = ArrayList<Long>()
    private var jumps = false
    private var bytesPerSecond = 1
    private var start = C.TIME_UNSET
    private var written = 0L
    private var playedUs = 0L
    private var since: Long? = null
    private var ended = false
    private var speed = PlaybackParameters.DEFAULT
    private var listener: AudioSink.Listener? = null

    private fun played(): Long {
        val s = since ?: return playedUs
        return minOf(playedUs + ((SystemClock.uptimeMillis() - s) * 1000 * speed.speed).toLong(), written)
    }

    private fun settle() {
        playedUs = played()
        if (since != null) since = SystemClock.uptimeMillis()
    }

    override fun setListener(listener: AudioSink.Listener) { this.listener = listener }
    override fun supportsFormat(format: Format) = getFormatSupport(format) != AudioSink.SINK_FORMAT_UNSUPPORTED
    override fun getFormatSupport(format: Format) =
        if (format.sampleMimeType == MimeTypes.AUDIO_RAW) AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY else AudioSink.SINK_FORMAT_UNSUPPORTED
    override fun getCurrentPositionUs(sourceEnded: Boolean) = if (start == C.TIME_UNSET) AudioSink.CURRENT_POSITION_NOT_SET else start + played()
    override fun configure(inputFormat: Format, specifiedBufferSize: Int, outputChannels: IntArray?) {
        bytesPerSecond = inputFormat.sampleRate * inputFormat.channelCount * Util.getByteDepth(inputFormat.pcmEncoding)
    }
    override fun play() { if (since == null) since = SystemClock.uptimeMillis() }
    override fun pause() {
        settle()
        since = null
    }
    override fun handleDiscontinuity() { jumps = true }
    override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
        if (start == C.TIME_UNSET) start = presentationTimeUs
        if (written - played() > 250_000) return false
        settle()
        if (jumps && presentationTimeUs != start + written) {
            start = presentationTimeUs - written
            listener?.onPositionDiscontinuity()
        }
        jumps = false
        kept?.let { k ->
            times += presentationTimeUs
            k.write(ByteArray(buffer.remaining()).also { buffer.duplicate().get(it) })
        }
        written += buffer.remaining() * 1_000_000L / bytesPerSecond
        buffer.position(buffer.limit())
        ended = false
        return true
    }
    override fun playToEndOfStream() { ended = true }
    override fun isEnded() = ended && !hasPendingData()
    override fun hasPendingData() = written > played()
    override fun setPlaybackParameters(p: PlaybackParameters) {
        settle()
        speed = p
    }
    override fun getPlaybackParameters() = speed
    override fun setSkipSilenceEnabled(on: Boolean) = Unit
    override fun getSkipSilenceEnabled() = false
    override fun setAudioAttributes(a: AudioAttributes) = Unit
    override fun getAudioAttributes(): AudioAttributes? = null
    override fun setAudioSessionId(id: Int) = Unit
    override fun setAuxEffectInfo(i: AuxEffectInfo) = Unit
    override fun setPreferredDevice(d: AudioDeviceInfo?) = Unit
    override fun getAudioTrackBufferSizeUs() = 250_000L
    override fun enableTunnelingV21() = Unit
    override fun disableTunneling() = Unit
    override fun setVolume(v: Float) = Unit
    override fun flush() {
        start = C.TIME_UNSET
        jumps = false
        written = 0
        playedUs = 0
        ended = false
        if (since != null) since = SystemClock.uptimeMillis()
    }
    override fun reset() {
        flush()
        since = null
    }
}
