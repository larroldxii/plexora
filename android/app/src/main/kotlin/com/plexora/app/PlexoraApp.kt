package com.plexora.app

import android.app.Application
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.key.Keyer
import com.plexora.app.downloads.Downloader
import com.plexora.app.player.MusicPlayer
import com.plexora.core.DownloadKind
import com.plexora.core.Downloads
import com.plexora.core.Library
import com.plexora.core.LyricsFinder
import com.plexora.core.Playlists
import com.plexora.core.PlexClient
import com.plexora.core.SecretBox
import com.plexora.core.SettingsStore
import java.io.File

/** A cover: a picture on the server, by its path there, and how many pixels wide it's wanted. */
data class Cover(val path: String, val size: Int)

/** What the app is made of, for as long as it runs. */
class Parts(app: Application, box: SecretBox, plexTv: String = "https://plex.tv") {
    val settings = SettingsStore(File(app.filesDir, "settings.json"), box)
    val plex = PlexClient(settings, BuildConfig.VERSION_NAME, plexTv = plexTv)
    val library = Library(plex, File(app.filesDir, "albums.json"))
    val playlists = Playlists(plex)
    val lyrics = LyricsFinder(plex)
    val downloads = Downloads(plex, File(app.filesDir, "downloads")) { d ->
        when (d.kind) {
            DownloadKind.PLAYLIST -> playlists.tracks(d.key)
            DownloadKind.ALBUM -> library.albumTracks(d.key)
            DownloadKind.SONG -> d.tracks
        }
    }
    val downloader = Downloader(app, downloads)
    val player by lazy { MusicPlayer(app, plex, File(app.filesDir, "queue.json"), downloads) }
}

open class PlexoraApp : Application(), SingletonImageLoader.Factory {
    open val parts by lazy { Parts(this, KeystoreBox) }

    /** Covers are kept by their path, not their link: that changes with the server's address and has the sign-in in it. */
    override fun newImageLoader(context: coil3.PlatformContext): ImageLoader =
        ImageLoader.Builder(context)
            .components {
                add(Keyer<Cover> { c, _ -> "${c.path}|${c.size}" })
                add(coverFetcher(parts.plex, parts.downloads))
            }
            .build()
}
