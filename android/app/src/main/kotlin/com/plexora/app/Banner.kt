package com.plexora.app

import android.app.Application
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream

/** A picture or video of the user's own, copied into the app. */
class Media(val file: File) {
    val video: Boolean get() = file.extension == "video"
}

/** The picture or video at the top of Home, and the user's own picture beside their name. */
class Banner(private val app: Application) {
    private val dir = File(app.filesDir, "mine")

    var media by mutableStateOf(kept(BANNER))
        private set
    var face by mutableStateOf(kept(FACE))
        private set

    private fun kept(what: String): Media? = dir.listFiles().orEmpty().filter { it.name.startsWith("$what-") && it.extension != "tmp" }.maxByOrNull { it.lastModified() }?.let(::Media)

    /** Copies what was picked. Call [use] with it, on the main thread. */
    fun copy(from: Uri, what: String): Media {
        val resolver = app.contentResolver
        val type = resolver.getType(from) ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(MimeTypeMap.getFileExtensionFromUrl("$from")).orEmpty()
        val size = resolver.query(from, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else null } ?: 0
        if (size > MOST) throw IOException("That's too big. It can be up to ${MOST / 1_000_000} MB.")
        return try {
            (resolver.openInputStream(from) ?: throw FileNotFoundException()).use { keep(it, type, what) }
        } catch (e: FileNotFoundException) {
            throw IOException("That file can't be opened any more.")
        } catch (e: SecurityException) {
            throw IOException("Plexora isn't allowed to open that file.")
        }
    }

    fun keep(from: InputStream, type: String, what: String): Media {
        val video = type.startsWith("video/")
        if (!type.startsWith("image/") && !(video && what == BANNER)) throw IOException(if (what == BANNER) "That isn't a picture or a video." else "That isn't a picture.")
        dir.mkdirs()
        val file = File(dir, "$what-${System.currentTimeMillis()}.${if (video) "video" else "image"}")
        val part = File(dir, "${file.name}.tmp")
        try {
            part.outputStream().use { out ->
                val buffer = ByteArray(64 * 1024)
                var all = 0L
                while (true) {
                    val n = from.read(buffer)
                    if (n < 0) break
                    all += n
                    if (all > MOST) throw IOException("That's too big. It can be up to ${MOST / 1_000_000} MB.")
                    out.write(buffer, 0, n)
                }
            }
            if (!part.renameTo(file)) throw IOException("It couldn't be kept.")
        } finally {
            part.delete()
        }
        return Media(file)
    }

    /** Shows it from now on; null goes back to what Plexora shows by itself. */
    fun use(m: Media?, what: String) {
        if (what == BANNER) media = m else face = m
        dir.listFiles().orEmpty().filter { it.name.startsWith("$what-") && it != m?.file }.forEach { it.delete() }
    }

    companion object {
        const val BANNER = "banner"
        const val FACE = "face"
        private const val MOST = 100_000_000L
    }
}
