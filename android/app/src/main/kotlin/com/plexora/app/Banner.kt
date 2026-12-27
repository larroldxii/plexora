package com.plexora.app

import android.app.Application
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.plexora.core.Backup
import com.plexora.core.OwnPicture
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.net.URLConnection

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

    /** The user's own pictures for the Library page's tiles and its banner ("hero"), by which one. */
    var tiles by mutableStateOf(dir.listFiles().orEmpty().filter { it.name.startsWith(TILE) && it.extension != "tmp" }.sortedBy { it.lastModified() }.associate { it.name.removePrefix(TILE).substringBefore('-') to Media(it) })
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
        when {
            what == BANNER -> media = m
            what == FACE -> face = m
            else -> what.removePrefix(TILE).let { tiles = if (m == null) tiles - it else tiles + (it to m) }
        }
        dir.listFiles().orEmpty().filter { it.name.startsWith("$what-") && it != m?.file }.forEach { it.delete() }
    }

    /** Takes one of the user's own away, but keeps its file for an Undo ([putBack]) until the next. */
    fun remove(what: String): Media? {
        dir.listFiles().orEmpty().filter { it.name.startsWith(GONE) }.forEach { it.delete() }
        val m = (if (what == BANNER) media else face) ?: return null
        val aside = File(dir, GONE + m.file.name)
        val moved = m.file.renameTo(aside)
        use(null, what)
        return if (moved) Media(aside) else null
    }

    fun putBack(m: Media, what: String) {
        val file = File(dir, m.file.name.removePrefix(GONE))
        if (m.file.renameTo(file)) use(Media(file), what)
    }

    /** The pictures of the user's own for a backup. The names of those too big for it (or a video) go into [left]. */
    fun pictures(left: MutableList<String>): List<OwnPicture> {
        var room = Backup.PICTURES
        return listOf(Triple("banner", media, "the banner"), Triple("avatar", face, "your picture")).mapNotNull { (key, m, name) ->
            if (m == null) return@mapNotNull null
            val size = m.file.length()
            if (m.video || size > minOf(room, Backup.PICTURE)) {
                left += name
                return@mapNotNull null
            }
            room -= size
            val bytes = m.file.readBytes()
            val type = URLConnection.guessContentTypeFromStream(bytes.inputStream()) ?: if (String(bytes, 0, minOf(12, bytes.size), Charsets.ISO_8859_1).endsWith("WEBP")) "image/webp" else "image/jpeg"
            OwnPicture(key, type, bytes)
        }
    }

    companion object {
        const val BANNER = "banner"
        private const val GONE = "gone-"
        const val FACE = "face"

        /** Before a tile's id: the name of its picture. */
        const val TILE = "tile_"
        private const val MOST = 100_000_000L
    }
}
