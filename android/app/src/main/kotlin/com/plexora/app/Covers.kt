package com.plexora.app

import coil3.ImageLoader
import coil3.decode.DataSource
import coil3.decode.ImageSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.SourceFetchResult
import coil3.request.Options
import com.plexora.core.PlexClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import okio.Buffer
import okio.FileSystem
import okio.buffer
import okio.sink

/** Reads [Cover]s from the Plex server, keeping them on disk by path and size. */
fun coverFetcher(plex: PlexClient) = Fetcher.Factory<Cover> { cover, options, loader -> CoverFetcher(cover, options, loader, plex) }

private class CoverFetcher(
    private val cover: Cover,
    private val options: Options,
    private val loader: ImageLoader,
    private val plex: PlexClient,
) : Fetcher {
    override suspend fun fetch(): FetchResult = runInterruptible(Dispatchers.IO) {
        // (a cover's path changes when the cover does; the server's id keeps two servers' apart)
        val key = "${plex.settings.plex.serverId}|${cover.path}|${cover.size}"
        val disk = loader.diskCache
        val kept = disk?.openSnapshot(key)
        if (kept != null) {
            SourceFetchResult(ImageSource(kept.data, FileSystem.SYSTEM, key, kept), null, DataSource.DISK)
        } else {
            val bytes = plex.photo(cover.path, cover.size)
            disk?.openEditor(key)?.let { editor ->
                try {
                    editor.data.toFile().sink().buffer().use { it.write(bytes) }
                    editor.metadata.toFile().writeText("")
                    editor.commit()
                } catch (e: java.io.IOException) {
                    editor.abort()
                }
            }
            SourceFetchResult(ImageSource(Buffer().write(bytes), FileSystem.SYSTEM), null, DataSource.NETWORK)
        }
    }
}
