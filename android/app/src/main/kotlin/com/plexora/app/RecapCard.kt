package com.plexora.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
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
    private val songs: List<String>,
) {
    fun draw(cover: Bitmap?, covers: List<Bitmap?>): Bitmap {
        val b = Bitmap.createBitmap(1080, (HEIGHT * SCALE).toInt(), Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        c.drawColor(0xFF16224F.toInt())
        c.scale(SCALE, SCALE)
        if (cover != null) {
            c.save()
            c.translate(304f, 220f)
            c.rotate(8f)
            picture(c, cover, RectF(-150f, -150f, 150f, 150f), 22f)
            c.restore()
        }
        val quiet = 0xFFC4D6FF.toInt()
        text(c, over, 24f, 44f, 13f, true, quiet)
        text(c, big, 22f, 118f, 76f, true)
        text(c, "TOP ARTIST", 24f, 314f, 12.5f, true, quiet)
        text(c, artist, 24f, 350f, 30f, true)
        text(c, plays, 24f, 374f, 14f, false, 0xD9FFFFFF.toInt())
        totals.forEachIndexed { i, (n, what) ->
            val x = 24f + i * 183
            c.drawRoundRect(RectF(x, 400f, x + 173, 474f), 16f, 16f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x26FFFFFF })
            text(c, n, x + 14, 438f, 26f, true, room = 150f)
            text(c, what, x + 14, 460f, 12.5f, false, 0xCCFFFFFF.toInt())
        }
        text(c, "TOP SONGS", 24f, 508f, 12.5f, true, quiet)
        songs.forEachIndexed { i, s ->
            val y = 520f + i * 40
            text(c, "${i + 1}", 24f, y + 25, 14f, true)
            covers.getOrNull(i)?.let { picture(c, it, RectF(52f, y + 3, 86f, y + 37), 6f) }
            text(c, s, 96f, y + 25, 14f, true, room = 284f)
        }
        text(c, "♪ Plexora", 24f, 698f, 12f, true, 0xBFFFFFFF.toInt())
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

    private fun text(c: Canvas, s: String, x: Float, y: Float, size: Float, bold: Boolean, color: Int = Color.WHITE, room: Float = 356f) {
        val p = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = size
            this.color = color
            typeface = if (bold) Typeface.create("sans-serif", Typeface.BOLD) else Typeface.DEFAULT
        }
        c.drawText(TextUtils.ellipsize(s, p, room, TextUtils.TruncateAt.END).toString(), x, y, p)
    }

    private companion object {
        const val SCALE = 1080f / 404
        const val HEIGHT = 716
    }
}
