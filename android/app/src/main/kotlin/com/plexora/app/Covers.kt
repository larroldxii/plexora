package com.plexora.app

import coil3.ImageLoader
import coil3.decode.DataSource
import coil3.decode.ImageSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.SourceFetchResult
import coil3.request.Options
import com.plexora.core.Artwork
import com.plexora.core.Downloads
import com.plexora.core.PlexClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import okio.Buffer
import okio.FileSystem
import okio.Path.Companion.toOkioPath
import okio.buffer
import okio.sink
import java.io.File
import java.io.IOException

/** Reads [Cover]s from the Plex server, keeping them on disk by path and size. A download's are here already. */
fun coverFetcher(plex: PlexClient, downloads: Downloads, artwork: Artwork) =
    Fetcher.Factory<Cover> { cover, options, loader -> CoverFetcher(cover, options, loader, plex, downloads, artwork) }

/** What a cover is kept on disk as: its path changes when the cover does, and the server's id keeps two servers' apart. */
internal fun coverKey(plex: PlexClient, c: Cover) = "${plex.settings.plex.serverId}|${c.path}|${c.size}"

private class CoverFetcher(
    private val cover: Cover,
    private val options: Options,
    private val loader: ImageLoader,
    private val plex: PlexClient,
    private val downloads: Downloads,
    private val artwork: Artwork,
) : Fetcher {
    override suspend fun fetch(): FetchResult = runInterruptible(Dispatchers.IO) {
        val key = coverKey(plex, cover)
        val disk = loader.diskCache
        val kept = disk?.openSnapshot(key)
        if (kept != null) {
            SourceFetchResult(ImageSource(kept.data, FileSystem.SYSTEM, key, kept), null, DataSource.DISK)
        } else {
            val saved = downloads.cover(cover.path)
            if (saved != null && cover.size <= Downloads.COVER_SIZE) return@runInterruptible fromFile(saved)
            val bytes = try {
                if (cover.path.startsWith("http")) artwork.small(cover.path) else plex.photo(cover.path, cover.size)
            } catch (e: IOException) {
                return@runInterruptible fromFile(saved ?: throw e)
            }
            disk?.openEditor(key)?.let { editor ->
                try {
                    editor.data.toFile().sink().buffer().use { it.write(bytes) }
                    editor.metadata.toFile().writeText("")
                    editor.commit()
                } catch (e: IOException) {
                    editor.abort()
                }
            }
            SourceFetchResult(ImageSource(Buffer().write(bytes), FileSystem.SYSTEM), null, DataSource.NETWORK)
        }
    }

    private fun fromFile(f: File): FetchResult = SourceFetchResult(ImageSource(f.toOkioPath(), FileSystem.SYSTEM), null, DataSource.DISK)
}
