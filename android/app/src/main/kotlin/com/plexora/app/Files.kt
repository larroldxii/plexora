package com.plexora.app

import android.content.Context
import android.net.Uri
import java.io.FileNotFoundException
import java.io.IOException

/** Writes [text] into a file the user made a place for. */
fun writeTo(context: Context, to: Uri, text: String) = try {
    (context.contentResolver.openOutputStream(to, "wt") ?: throw FileNotFoundException()).use { it.write(text.toByteArray()) }
} catch (e: IOException) {
    throw IOException("It couldn't be saved there. Try another place.", e)
} catch (e: SecurityException) {
    throw IOException("It couldn't be saved there. Try another place.", e)
}

/** Reads a file the user picked, up to [most] bytes. */
fun readFrom(context: Context, from: Uri, most: Long): String = try {
    (context.contentResolver.openInputStream(from) ?: throw FileNotFoundException()).use { s ->
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val n = s.read(buffer)
            if (n < 0) break
            if (out.size() + n > most) throw IOException("That file is too big.")
            out.write(buffer, 0, n)
        }
        out.toByteArray().decodeToString()
    }
} catch (e: FileNotFoundException) {
    throw IOException("That file can't be opened.", e)
} catch (e: SecurityException) {
    throw IOException("That file can't be opened.", e)
}
