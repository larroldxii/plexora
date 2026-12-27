package com.plexora.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Build
import android.text.TextPaint
import android.text.TextUtils
import kotlin.math.max

/** The year's recap as a picture to share, the same as Plexora draws on Windows (ui/js/07-home-extras.js). */
class RecapCard(
    private val over: String,
    private val big: String,
    private val artist: String,
    private val plays: String,
    /** Two numbers, each with what it counts. */
    private val totals: List<Pair<String, String>>,
    /** Each one's title and artist. */
    private val songs: List<Pair<String, String>>,
) {
    /** [page]: as the page shows it, a little shorter than the picture that's shared. */
    fun draw(cover: Bitmap?, covers: List<Bitmap?>, page: Boolean = false): Bitmap {
        val high = if (page) 690 else 716
        val b = Bitmap.createBitmap(1080, (high * SCALE).toInt(), Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        c.drawColor(0xFF16224F.toInt())
        c.scale(SCALE, SCALE)
        if (cover != null) {
            c.save()
            c.translate(if (page) 404f else 304f, 220f)
            c.rotate(8f)
            c.drawRoundRect(RectF(-150f, -150f, 150f, 150f), 22f, 22f, Paint(Paint.ANTI_ALIAS_FLAG).apply { setShadowLayer(if (page) 48f else 50f, 0f, 20f, 0x80000000.toInt()) })
            picture(c, cover, RectF(-150f, -150f, 150f, 150f), 22f)
            c.restore()
        }
        val quiet = 0xFFC4D6FF.toInt()
        text(c, over, 24f, 44f, 13f, true, quiet, apart = page)
        text(c, big, 22f, if (page) 108f else 118f, 76f, true)
        text(c, "TOP ARTIST", 24f, 314f, 12.5f, true, quiet, apart = page)
        text(c, artist, 24f, 350f, 30f, true)
        text(c, plays, 24f, if (page) 379f else 374f, 14f, false, 0xD9FFFFFF.toInt())
        totals.forEachIndexed { i, (n, what) ->
            val x = 24f + i * 183
            c.drawRoundRect(RectF(x, 400f, x + 173, if (page) 486f else 474f), 16f, 16f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x1AFFFFFF })
            text(c, n, x + 14, if (page) 441f else 438f, 26f, true, room = 150f)
            text(c, what, x + 14, if (page) 468f else 460f, 12.5f, false, 0xCCFFFFFF.toInt())
        }
        text(c, "TOP SONGS", 24f, 508f, 12.5f, true, quiet, apart = page)
        songs.forEachIndexed { i, s ->
            val y = 520f + i * 40
            text(c, "${i + 1}", 24f, y + 25, 14f, true)
            covers.getOrNull(i)?.let { picture(c, it, RectF(52f, y + 3, 86f, y + 37), 6f) }
            if (page) {
                val wide = text(c, s.first, 96f, y + 25, 14f, true, room = 284f)
                if (wide < 250) text(c, " · ${s.second}", 96 + wide, y + 25, 14f, false, 0xBFFFFFFF.toInt(), 284 - wide)
            } else text(c, "${s.first} · ${s.second}", 96f, y + 25, 14f, true, room = 284f)
        }
        text(c, "♪ Plexora", 24f, high - 18f, 12f, true, 0xBFFFFFFF.toInt())
        return b
    }

    private fun picture(c: Canvas, b: Bitmap, to: RectF, corner: Float) {
        c.save()
        c.clipPath(Path().apply { addRoundRect(to, corner, corner, Path.Direction.CW) })
        // (its middle, when it isn't square)
        val by = max(to.width() / b.width, to.height() / b.height)
        val w = (to.width() / by / 2).toInt()
        val h = (to.height() / by / 2).toInt()
        c.drawBitmap(b, Rect(b.width / 2 - w, b.height / 2 - h, b.width / 2 + w, b.height / 2 + h), to, Paint(Paint.FILTER_BITMAP_FLAG))
        c.restore()
    }

    private fun text(c: Canvas, s: String, x: Float, y: Float, size: Float, bold: Boolean, color: Int = Color.WHITE, room: Float = 356f, apart: Boolean = false): Float {
        val p = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = size
            this.color = color
            typeface = if (!bold) Typeface.DEFAULT else if (size > 20 && Build.VERSION.SDK_INT >= 28) Typeface.create(Typeface.DEFAULT, 900, false) else Typeface.create("sans-serif", Typeface.BOLD)
            if (apart) letterSpacing = 0.12f
        }
        val shown = TextUtils.ellipsize(s, p, room, TextUtils.TruncateAt.END).toString()
        c.drawText(shown, x, y, p)
        return p.measureText(shown)
    }

    private companion object {
        const val SCALE = 1080f / 404
    }
}
