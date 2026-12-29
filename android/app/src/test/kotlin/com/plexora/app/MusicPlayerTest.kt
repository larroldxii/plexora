package com.plexora.app

import androidx.test.core.app.ApplicationProvider
import android.media.MediaFormat
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import com.plexora.app.player.EqualizerProcessor
import com.plexora.app.player.FullSink
import com.plexora.app.player.Listener
import com.plexora.app.player.decodeAs
import com.plexora.app.player.phoneSink
import com.plexora.app.player.MusicPlayer
import com.plexora.core.EqSettings
import com.plexora.core.Track
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.random.Random

@RunWith(RobolectricTestRunner::class)
@Config(application = TestApp::class, sdk = [36])
class MusicPlayerTest {
    private val plex = SamplePlex()
    private lateinit var player: MusicPlayer
    private fun songs(from: Int, n: Int) = List(n) { Track(key = "${1000 + from + it}", title = "Song ${from + it}", artist = "x", codec = "flac", part = "/p") }

    @Before
    fun start() {
        val app = ApplicationProvider.getApplicationContext<TestApp>()
        app.signIn(plex)
        player = app.parts.player
    }

    @After
    fun stop() = plex.close()

    private val queue get() = player.state.value.queue

    /** ExoPlayer has the queue's songs, in its order, with the same one on. */
    private fun same(what: String) {
        assertEquals(what, queue.items.map { "${it.id}" }, (0 until player.exo.mediaItemCount).map { player.exo.getMediaItemAt(it).mediaId })
        if (queue.items.isNotEmpty()) assertEquals(what, queue.index, player.exo.currentMediaItemIndex)
    }

    @Test
    fun exoPlayersListFollowsEveryChange() {
        val random = Random(7)
        player.play(songs(0, 8), 3)
        player.exo.pause()
        same("start")
        repeat(400) { i ->
            val q = queue
            val what = when (random.nextInt(9)) {
                0 -> "next".also { player.addNext(songs(random.nextInt(90), 2)) }
                1 -> "last".also { player.addLast(songs(random.nextInt(90), 1)) }
                2, 3 -> "remove".also { q.items.randomOrNull(random)?.let { player.remove(it.id) } }
                4 -> "move".also { if (q.items.size > 1) player.move(random.nextInt(q.items.size), random.nextInt(q.items.size)) }
                5 -> "shuffle".also { player.toggleShuffle() }
                6 -> "skip".also { player.next() }
                7 -> "jump".also { q.items.randomOrNull(random)?.let { player.jump(it.id) } }
                else -> "back".also { player.previous() }
            }
            player.exo.pause()
            same("$i: $what")
        }
    }

    @Test
    fun whatOtherAppsCanReadHoldsNoSignIn() {
        player.play(songs(0, 1).map { it.copy(thumb = "/library/thumb/1") })
        val item = player.exo.getMediaItemAt(0)
        assertEquals("plexora:1000", item.localConfiguration!!.uri.toString())
        assertEquals("content://com.plexora.app.kotlin.covers/%2Flibrary%2Fthumb%2F1", item.mediaMetadata.artworkUri.toString())
    }

    @Test
    fun theEqualizerCanBeTurnedOnWhileItPlays() {
        val p = EqualizerProcessor()
        p.configure(AudioProcessor.AudioFormat(48_000, 2, C.ENCODING_PCM_16BIT))
        p.flush(AudioProcessor.StreamMetadata.DEFAULT)
        fun run(): List<Int> {
            val b = ByteBuffer.allocateDirect(400).order(ByteOrder.nativeOrder())
            repeat(200) { b.putShort(1000) }
            b.flip()
            p.queueInput(b)
            val out = p.output
            return List(out.remaining() / 2) { out.short.toInt() }
        }
        assertEquals(List(200) { 1000 }, run())
        p.settings = EqSettings(on = true, preamp = 6f)
        assertEquals(1995, run().last())
        p.settings = EqSettings(on = false, preamp = 6f)
        assertEquals(List(200) { 1000 }, run())
    }

    private fun pcm(encoding: Int) = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_RAW).setPcmEncoding(encoding).setChannelCount(2).setSampleRate(96_000).build()
    private fun AudioSink.configure(f: Format) = configure(AudioSink.AudioSinkConfig.Builder(f).build())

    /** What a speaker gets that takes each buffer only the second time it's offered. */
    private class Slow : ForwardingAudioSink(SilentSink()) {
        var format: Format? = null
        val got = ArrayList<Float>()
        private var offered: ByteBuffer? = null

        override fun configure(config: AudioSink.AudioSinkConfig) { format = config.format }

        override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
            if (offered == null) {
                offered = buffer
                return false
            }
            assertTrue("the same buffer comes again", offered === buffer)
            offered = null
            while (buffer.hasRemaining()) got += if (format!!.pcmEncoding == C.ENCODING_PCM_FLOAT) buffer.float else buffer.short / 32768f
            return true
        }
    }

    private fun bytes24(values: List<Int>) = ByteBuffer.allocateDirect(values.size * 3).order(ByteOrder.LITTLE_ENDIAN).apply {
        for (v in values) { putShort(v.toShort()); put((v shr 16).toByte()) }
        flip()
    }

    @Test
    fun all24BitsReachAndroid() {
        val end = Slow()
        val eq = EqualizerProcessor()
        val sink = FullSink(end, eq)
        val values = listOf(0, 1, -1, 8_388_607, -8_388_608, 1_234_567, -7_654_321, 255)
        fun send(b: ByteBuffer): List<Float> {
            end.got.clear()
            assertFalse(sink.handleBuffer(b, 0, 1))
            assertTrue("nothing is taken yet", b.hasRemaining())
            assertTrue(sink.handleBuffer(b, 0, 1))
            assertFalse(b.hasRemaining())
            return end.got.toList()
        }
        sink.configure(pcm(C.ENCODING_PCM_24BIT))
        assertEquals(C.ENCODING_PCM_FLOAT, end.format!!.pcmEncoding)
        assertEquals(values, send(bytes24(values)).map { (it * 8_388_608f).toInt() })
        // The equalizer works on them too.
        eq.settings = EqSettings(on = true, preamp = 6f)
        assertEquals(0.1995f, send(bytes24(List(8) { 838_861 })).last(), 0.0001f)
        // 16-bit sound isn't touched here.
        sink.configure(pcm(C.ENCODING_PCM_16BIT))
        assertEquals(C.ENCODING_PCM_16BIT, end.format!!.pcmEncoding)
        assertEquals(List(4) { 0.5f }, send(ByteBuffer.allocateDirect(8).order(ByteOrder.nativeOrder()).apply { repeat(4) { putShort(16384) }; flip() }))
    }

    @Test
    fun onlySongsWithMoreThan16BitsAreDecodedToFloats() {
        fun asked(song: Int) = MediaFormat().apply { setInteger(MediaFormat.KEY_PCM_ENCODING, C.ENCODING_PCM_FLOAT) }.also { decodeAs(it, Format.Builder().setPcmEncoding(song).build()) }.getInteger(MediaFormat.KEY_PCM_ENCODING)
        assertEquals(C.ENCODING_PCM_FLOAT, asked(C.ENCODING_PCM_24BIT))
        assertEquals(C.ENCODING_PCM_16BIT, asked(C.ENCODING_PCM_16BIT))
        assertEquals(C.ENCODING_PCM_16BIT, asked(Format.NO_VALUE))
        // The decoder is only asked for floats when the sink takes them as they are; the second player's doesn't.
        val app = ApplicationProvider.getApplicationContext<TestApp>()
        assertEquals(AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY, phoneSink(app, EqualizerProcessor(), true).getFormatSupport(pcm(C.ENCODING_PCM_FLOAT)))
        assertEquals(AudioSink.SINK_FORMAT_SUPPORTED_WITH_TRANSCODING, phoneSink(app, EqualizerProcessor(), false).getFormatSupport(pcm(C.ENCODING_PCM_FLOAT)))
    }

    @Test
    fun theDelayIsWhatIsSentButNotHeardYet() {
        val listener = Listener()
        val sink = listener.tap(SilentSink())
        sink.configure(pcm(C.ENCODING_PCM_24BIT))
        assertEquals(true, listener.full)
        sink.play()
        // (100 ms of sound at a time)
        fun send(at: Int) = sink.handleBuffer(ByteBuffer.allocateDirect(9600 * 6), at * 100_000L, 1).also { sink.getCurrentPositionUs(false) }
        send(0)
        send(1)
        assertEquals(200, listener.delayMs)
        sink.flush()
        assertEquals(0, listener.delayMs)
    }
}
