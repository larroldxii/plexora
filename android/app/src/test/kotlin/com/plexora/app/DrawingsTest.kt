package com.plexora.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.plexora.app.ui.Box
import com.plexora.app.ui.Drawing
import com.plexora.app.ui.SongAt
import com.plexora.app.ui.Tones
import com.plexora.app.ui.Visual
import com.plexora.core.Spectrum
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DrawingsTest {
    /** Something like music: a beat twice a second, a chord, and some noise on top. */
    private fun music(ms: Long) = FloatArray(Spectrum.SIZE) { i ->
        val t = ms / 1000.0 + i / 48_000.0
        val beat = t % 0.5
        val kick = sin(2 * PI * 60 * t) * exp(-beat * 9)
        val chord = listOf(220.0, 277.0, 330.0, 880.0, 1760.0, 3520.0).withIndex().sumOf { (k, f) -> sin(2 * PI * f * t) / (k + 3) } * (0.6 + 0.4 * sin(t * 3))
        val hiss = (Math.random() - 0.5) * 0.3 * exp(-(t % 0.25) * 14)
        (kick * 0.5 + chord * 0.25 + hiss).toFloat()
    }

    @Test
    fun eachDrawsSomethingAndMoves() {
        val w = 380
        val h = 400
        val shots = System.getProperty("plexora.screenshots").orEmpty()
        val sheet = shots.ifEmpty { null }?.let { Bitmap.createBitmap(w * 5, h * 5, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(16, 16, 20)) } }
        val box = Box(w / 2f, h / 2f, w * 0.44f, h * 0.44f)
        val tones = Tones.of(Color.rgb(230, 80, 120)).copy(two = Tones.of(Color.rgb(70, 170, 240)).one)
        for (v in Visual.entries) {
            val drawing = Drawing(v)
            val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val seen = ArrayList<Int>()
            for (frame in 0..150) {
                val ms = 5_000L + frame * 16
                b.eraseColor(Color.TRANSPARENT)
                drawing.draw(Canvas(b), w, h, box, 1f, ms, music(ms), 48_000, SongAt("1", frame / 200f, true), tones)
                if (frame % 50 == 0 && frame > 0) seen += IntArray(w * h).also { b.getPixels(it, 0, w, 0, 0, w, h) }.also { p ->
                    assertTrue("$v draws nothing", p.count { Color.alpha(it) > 20 } > 1000)
                }.contentHashCode()
            }
            assertTrue("$v doesn't move", seen.toSet().size == seen.size)
            sheet?.let { Canvas(it).drawBitmap(b, (v.ordinal % 5) * w.toFloat(), (v.ordinal / 5) * h.toFloat(), null) }
        }
        sheet?.let { s -> File(shots, "visualizers.png").outputStream().use { s.compress(Bitmap.CompressFormat.PNG, 100, it) } }
    }

    /** On a 120 Hz screen the bars fall as fast as on a 60 Hz one. */
    @Test
    fun theyMoveAsFastOnAFasterScreen() {
        val w = 380
        val h = 400
        fun after(step: Long): IntArray {
            val drawing = Drawing(Visual.SPECTRUM)
            val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val loud = FloatArray(Spectrum.SIZE) { i -> listOf(110.0, 440.0, 1760.0, 7040.0).sumOf { sin(2 * PI * it * i / 48_000) }.toFloat() / 5 }
            for (ms in 0L..1200L step step) {
                b.eraseColor(Color.TRANSPARENT)
                drawing.draw(Canvas(b), w, h, Box(w / 2f, h / 2f, w * 0.44f, h * 0.44f), 1f, 5_000 + ms, if (ms < 960) loud else FloatArray(Spectrum.SIZE), 48_000, SongAt("1", 0f, true), Tones.of(Color.WHITE))
            }
            return IntArray(w * h).also { b.getPixels(it, 0, w, 0, 0, w, h) }
        }
        val slow = after(16)
        val fast = after(8)
        val lit = slow.count { Color.alpha(it) > 128 }
        val other = slow.indices.count { (Color.alpha(slow[it]) > 128) != (Color.alpha(fast[it]) > 128) }
        assertTrue("$other of $lit differ", lit > 1000 && other < lit * 0.1)
    }

    @Test
    fun theColoursComeFromTheCover() {
        val cover = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
        for (x in 0 until 32) for (y in 0 until 32) cover.setPixel(x, y, if (x < 20) Color.rgb(220, 30, 40) else Color.rgb(40, 90, 210))
        val t = Tones.of(cover)
        assertTrue("$t", t.one.h > 340 || t.one.h < 15)
        assertTrue("$t", t.two.h in 205f..235f)
        cover.eraseColor(Color.GRAY)
        assertTrue(Tones.of(cover).one.s == 0f)
    }
}
