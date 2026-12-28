package com.plexora.core

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The last moments of sound sent to the speaker, with the time each belongs to, so that what is heard
 * right now can be found in it: a player is handed its sound well before it's heard.
 */
class SoundTape(private val size: Int = 1 shl 18) {
    private val ring by lazy(LazyThreadSafetyMode.NONE) { FloatArray(size) }
    private var written = 0L
    private var endUs = 0L

    var rate = 48_000
        private set

    @Synchronized
    fun clear() {
        written = 0
    }

    /** [count] samples (left and right as one) that start at [timeUs]. */
    @Synchronized
    fun write(timeUs: Long, samples: FloatArray, count: Int, rate: Int) {
        if (rate != this.rate || kotlin.math.abs(timeUs - endUs) > JUMP_US) written = 0
        this.rate = rate
        for (i in 0 until count) ring[((written + i) % size).toInt()] = samples[i]
        written += count
        endUs = timeUs + count * 1_000_000L / rate
    }

    /** The samples heard just before [atUs], oldest first. False, and silence, when they aren't on the tape. */
    @Synchronized
    fun read(atUs: Long, into: FloatArray): Boolean {
        val end = written - (endUs - atUs) * rate / 1_000_000
        if (written == 0L || end > written || end - into.size < max(0, written - size)) {
            into.fill(0f)
            return false
        }
        val from = end - into.size
        for (i in into.indices) into[i] = ring[((from + i) % size).toInt()]
        return true
    }

    private companion object {
        /** Sound this far from where the last ended isn't its continuation. */
        const val JUMP_US = 50_000L
    }
}

/**
 * What the visualizers draw: how much of each pitch there is, in the numbers a web page's analyser
 * gives (a Blackman window, -100 to -30 dB as 0 to 1, smoothed), as Plexora's drawings are made for those.
 */
class Spectrum {
    /** Up to half the sample rate, in [BINS] equal steps. 0..1 */
    val levels = FloatArray(BINS)
    private val smooth = FloatArray(BINS)
    private val re = FloatArray(SIZE)
    private val im = FloatArray(SIZE)

    /** [samples]: the last [SIZE] of them. [frames]: how many 60ths of a second it is since the ones before. */
    fun read(samples: FloatArray, frames: Float = 1f) {
        val kept = 0.7f.pow(frames)
        for (i in 0 until SIZE) {
            re[i] = samples[i] * window[i]
            im[i] = 0f
        }
        transform()
        for (k in 0 until BINS) {
            smooth[k] = kept * smooth[k] + (1 - kept) * sqrt(re[k] * re[k] + im[k] * im[k]) / SIZE
            levels[k] = ((20 * log10(max(smooth[k], 1e-12f)) + 100) / 70).coerceIn(0f, 1f)
        }
    }

    /** The fast Fourier transform, in place. */
    private fun transform() {
        var j = 0
        for (i in 1 until SIZE) {
            var bit = SIZE shr 1
            while (j and bit != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j or bit
            if (i < j) {
                val r = re[i]
                re[i] = re[j]
                re[j] = r
            }
        }
        var len = 2
        while (len <= SIZE) {
            val half = len / 2
            val step = SIZE / len
            for (from in 0 until SIZE step len) for (k in 0 until half) {
                val a = from + k
                val b = a + half
                val wr = cosines[k * step]
                val wi = -sines[k * step]
                val r = re[b] * wr - im[b] * wi
                val i = re[b] * wi + im[b] * wr
                re[b] = re[a] - r
                im[b] = im[a] - i
                re[a] += r
                im[a] += i
            }
            len *= 2
        }
    }

    companion object {
        const val SIZE = 4096
        const val BINS = SIZE / 2
        private val window = FloatArray(SIZE) { (0.42 - 0.5 * cos(2 * PI * it / SIZE) + 0.08 * cos(4 * PI * it / SIZE)).toFloat() }
        private val cosines = FloatArray(BINS) { cos(2 * PI * it / SIZE).toFloat() }
        private val sines = FloatArray(BINS) { sin(2 * PI * it / SIZE).toFloat() }
    }
}
