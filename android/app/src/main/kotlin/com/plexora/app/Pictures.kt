package com.plexora.app

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.media.ExifInterface
import android.os.Build
import androidx.core.content.FileProvider
import androidx.core.graphics.scale
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import kotlin.math.max
import kotlin.math.roundToInt

private const val UNREADABLE = "That picture couldn't be read. Try a JPEG or PNG."

/** The picture as a JPEG of at most [most] pixels a side, the right way up. */
fun jpegOf(picture: ByteArray, most: Int = 2000): ByteArray {
    val b = decode(picture, most) ?: throw IOException(UNREADABLE)
    return jpeg(b)
}

fun jpeg(b: Bitmap): ByteArray = ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.JPEG, 92, it) }.toByteArray()

fun decode(picture: ByteArray, most: Int): Bitmap? = if (Build.VERSION.SDK_INT >= 28) {
    try {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(picture))) { d, info, _ ->
            d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val by = most.toFloat() / max(info.size.width, info.size.height)
            if (by < 1) d.setTargetSize((info.size.width * by).roundToInt().coerceAtLeast(1), (info.size.height * by).roundToInt().coerceAtLeast(1))
        }
    } catch (e: IOException) {
        null
    }
} else {
    decodeOld(picture, most)
}

/** Before Android 9, which turns pictures the right way up by itself. */
private fun decodeOld(picture: ByteArray, most: Int): Bitmap? {
    val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(picture, 0, picture.size, o)
    val side = max(o.outWidth, o.outHeight)
    if (side <= 0) return null
    val b = BitmapFactory.decodeByteArray(picture, 0, picture.size, BitmapFactory.Options().apply { inSampleSize = (side / most).coerceAtLeast(1) }) ?: return null
    val turn = when (ExifInterface(ByteArrayInputStream(picture)).getAttributeInt(ExifInterface.TAG_ORIENTATION, 0)) {
        ExifInterface.ORIENTATION_ROTATE_90 -> 90f
        ExifInterface.ORIENTATION_ROTATE_180 -> 180f
        ExifInterface.ORIENTATION_ROTATE_270 -> 270f
        else -> 0f
    }
    val by = most.toFloat() / max(b.width, b.height)
    val small = if (by < 1) b.scale((b.width * by).roundToInt().coerceAtLeast(1), (b.height * by).roundToInt().coerceAtLeast(1)) else b
    return if (turn == 0f) small else Bitmap.createBitmap(small, 0, 0, small.width, small.height, Matrix().apply { postRotate(turn) }, true)
}

/** Opens Android's share sheet with a picture. */
fun share(context: Context, picture: ByteArray, name: String, text: String) {
    val file = File(context.cacheDir, "shared/$name.jpg")
    file.parentFile?.mkdirs()
    file.writeBytes(picture)
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
    val send = Intent(Intent.ACTION_SEND).setType("image/jpeg").putExtra(Intent.EXTRA_STREAM, uri).putExtra(Intent.EXTRA_TEXT, text)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    send.clipData = android.content.ClipData.newRawUri("", uri)
    context.startActivity(Intent.createChooser(send, null))
}
