package com.plexora.app

import com.plexora.core.SongsLike
import java.io.IOException
import android.app.Application
import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioSink
import coil3.ImageLoader
import coil3.gif.AnimatedImageDecoder
import coil3.gif.GifDecoder
import coil3.SingletonImageLoader
import coil3.key.Keyer
import com.plexora.app.downloads.Downloader
import com.plexora.app.player.EqualizerProcessor
import com.plexora.app.player.MusicPlayer
import com.plexora.app.player.phoneSink
import com.plexora.core.Artwork
import com.plexora.core.Casting
import com.plexora.core.DownloadKind
import com.plexora.core.DeletedPlaylists
import com.plexora.core.Downloads
import com.plexora.core.Duplicates
import com.plexora.core.Friends
import com.plexora.core.GuestDj
import com.plexora.core.Library
import com.plexora.core.KeptStore
import com.plexora.core.Links
import com.plexora.core.Log
import com.plexora.core.LookStore
import com.plexora.core.LoudnessFinder
import com.plexora.core.LyricsFinder
import com.plexora.core.MissedPlays
import com.plexora.core.MixFactsStore
import com.plexora.core.MixFinder
import com.plexora.core.MixedStore
import com.plexora.core.Mixes
import com.plexora.core.MusicMenu
import com.plexora.core.NewMusic
import com.plexora.core.Online
import com.plexora.core.PlayHistory
import com.plexora.core.PlayedLately
import com.plexora.core.Playlists
import com.plexora.core.PlexClient
import com.plexora.core.SecretBox
import com.plexora.core.SettingsStore
import com.plexora.core.SetupSync
import com.plexora.core.SoundStore
import com.plexora.core.Spotify
import com.plexora.core.Updates
import com.plexora.core.Wishlist
import java.io.File

/** A cover: a picture on the server, by its path there (or a web address), and how many pixels wide it's wanted. */
data class Cover(val path: String, val size: Int)

/** What the app is made of, for as long as it runs. */
@OptIn(UnstableApi::class)
class Parts(
    app: Application,
    box: SecretBox,
    plexTv: String = "https://plex.tv",
    sink: (Context, EqualizerProcessor, Boolean) -> AudioSink = ::phoneSink,
    /** Where other sites are, for tests. */
    sites: (String) -> String = { it },
) {
    val old = OldApp(app)
    val settings = SettingsStore(old.settings(), box).also { if (it.plex.serverId.isEmpty()) old.leaveDownloads() }
    val plex = PlexClient(settings, BuildConfig.VERSION_NAME, plexTv = plexTv)

    /** Whether there's a library to play from. */
    val connected get() = settings.plex.run { base.isNotEmpty() && sectionKey.isNotEmpty() }
    val library = Library(plex, File(app.filesDir, "albums.json"), File(app.filesDir, "songs.json"))
    val playlists = Playlists(plex, File(app.filesDir, "playlists.json"))
    val deleted = DeletedPlaylists(plex, playlists, File(app.filesDir, "deleted-playlists"))
    val duplicates = Duplicates(plex, library, playlists)
    val lyrics = LyricsFinder(plex, sites("https://lrclib.net/api"))
    val sound = SoundStore(File(app.filesDir, "sound.json"))
    private val loudness = LoudnessFinder(plex, File(app.filesDir, "loudness.json"))
    val downloads = Downloads(plex, File(app.filesDir, "downloads"), lyrics, onSaved = { loudness.of(it) }) { d ->
        when (d.kind) {
            DownloadKind.PLAYLIST -> playlists.tracks(d.key)
            DownloadKind.ALBUM -> library.albumTracks(d.key)
            DownloadKind.SONG -> d.tracks
        }
    }
    val downloader = Downloader(app, downloads) { downloads.takeOver(old.dir) }
    val playedLately = PlayedLately(File(app.filesDir, "played.json")) { settings.plex.serverId }
    val missed = MissedPlays(File(app.filesDir, "missed.json")) { settings.plex.serverId }
    val mixed = MixedStore(File(app.filesDir, "mixed.json"))
    private val mixFacts = MixFactsStore(File(app.filesDir, "mixing.json")) { settings.plex.serverId }
    val history = PlayHistory(plex)
    val songsLike = SongsLike(plex, library)
    val mixFinder = MixFinder(plex, library, songsLike, mixFacts)
    val mixes = Mixes(plex, library, File(app.filesDir, "mixes.json")) { playedLately.songs }
    val online = Online(plex, BuildConfig.VERSION_NAME, sites)
    val artwork = Artwork(plex, online)
    val spotify = Spotify(settings, hosts = sites)
    val links = Links(online, library, spotify)
    val friends = Friends(plex)
    val wishlist = Wishlist(plex, links, library, File(app.filesDir, "wishlist.json"))
    val newMusic = NewMusic(settings, links, library, File(app.filesDir, "newmusic.json"))
    val looks = LookStore(File(app.filesDir, "look.json"))
    val kept = KeptStore(File(app.filesDir, "kept.json"))
    val setup = SetupSync(plex, File(app.filesDir, "setup.json"), { settings.plex.serverId })
    val menu = MusicMenu(library, playlists, downloads, mixes, playedLately, kept)

    /** What went wrong, for Settings → Diagnostics. */
    val log = Log(File(app.filesDir, "plexora.log")) { signIns() }

    /** Every sign-in there is: these never go into a file or the log. */
    fun signIns() = settings.plex.run { listOf(token, serverToken, playerToken) } + settings.spotify.refreshToken
    val updates = Updates(online, File(app.filesDir, "updates.json"), BuildConfig.VERSION_NAME, old = BuildConfig.OLD, folder = File(app.cacheDir, "update"))
    val casting = Casting(plex)
    val player by lazy {
        MusicPlayer(app, plex, File(app.filesDir, "queue.json"), downloads, sound, loudness, playedLately, GuestDj(plex, File(app.filesDir, "dj.json")), casting, missed, mixFacts, mixed, sink)
            .also {
                it.details = { key ->
                    try {
                        library.songs(listOf(key)).firstOrNull()
                    } catch (e: IOException) {
                        null // (asked again another time)
                    }
                }
                PlayingWidget.follow(app, it)
                PlayingTile.follow(app, it)
            }
    }
    val controlled by lazy { Controlled(app, plex, player, plexTv.replace("plex.tv", "pubsub.plex.tv")) }
    val together by lazy { Together(player, friends, library, File(app.filesDir, "together.json")) }
}

open class PlexoraApp : Application(), SingletonImageLoader.Factory {
    open val box: SecretBox get() = KeystoreBox
    open val parts by lazy { Parts(this, box) }

    override fun onCreate() {
        super.onCreate()
        // Before anything reads its files.
        Move.finish(this)
        // A crash is written down first, so that it's in the diagnostics.
        val usual = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            try {
                parts.log.add("crash", "${BuildConfig.VERSION_NAME}, ${thread.name}: ${e.stackTraceToString().take(6000)}")
            } finally {
                usual?.uncaughtException(thread, e)
            }
        }
    }

    /** Covers are kept by their path, not their link: that changes with the server's address and has the sign-in in it. */
    override fun newImageLoader(context: coil3.PlatformContext): ImageLoader =
        ImageLoader.Builder(context)
            .components {
                add(Keyer<Cover> { c, _ -> "${c.path}|${c.size}" })
                add(if (android.os.Build.VERSION.SDK_INT >= 28) AnimatedImageDecoder.Factory() else GifDecoder.Factory())
                add(coverFetcher(parts.plex, parts.downloads, parts.artwork))
            }
            .build()
}
