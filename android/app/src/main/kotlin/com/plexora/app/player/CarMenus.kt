package com.plexora.app.player

import android.app.SearchManager
import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import androidx.annotation.DrawableRes
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaConstants
import androidx.media3.session.MediaLibraryService.LibraryParams
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSession.ConnectionResult
import androidx.media3.session.SessionError
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import com.plexora.app.CoverProvider
import com.plexora.app.Parts
import com.plexora.app.R
import com.plexora.core.Asked
import com.plexora.core.MenuItem
import com.plexora.core.MusicMenu
import java.io.IOException
import java.util.concurrent.CancellationException
import java.util.concurrent.Executors

/**
 * Android Auto's side of the app: it shows [MusicMenu]'s menus on the car's screen in its own look,
 * and what's picked or asked for there is played.
 */
@OptIn(UnstableApi::class)
class CarMenus(private val app: Context, private val parts: Parts) : MediaLibrarySession.Callback, AutoCloseable {
    private val main = Handler(Looper.getMainLooper())
    private val readers = Executors.newFixedThreadPool(3) { Thread(it, "plexora-car") }

    /** Counts what was picked: only the last one plays, however long an earlier one takes to be read. */
    private var picks = 0

    override fun close() {
        readers.shutdownNow()
    }

    /** Reads away from the main thread. What goes wrong is in the log, and the future has it. */
    private fun <T> read(work: () -> T): ListenableFuture<T> {
        val done = SettableFuture.create<T>()
        readers.execute {
            try {
                done.set(work())
            } catch (e: Exception) {
                parts.log.add("car", "$e")
                done.setException(e)
            }
        }
        return done
    }

    /** The menus are for cars and what Android trusts with what plays. Other apps get what they always did. */
    override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): ConnectionResult =
        if (controller.isTrusted || session.isAutoCompanionController(controller) || session.isAutomotiveController(controller)) {
            ConnectionResult.accept(ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS, ConnectionResult.DEFAULT_PLAYER_COMMANDS)
        } else {
            ConnectionResult.accept(ConnectionResult.DEFAULT_UNTRUSTED_SESSION_COMMANDS, ConnectionResult.DEFAULT_UNTRUSTED_PLAYER_COMMANDS)
        }

    // ---------- the menus ----------

    override fun onGetLibraryRoot(session: MediaLibrarySession, browser: MediaSession.ControllerInfo, params: LibraryParams?): ListenableFuture<LibraryResult<MediaItem>> {
        // The phone may have left home since the app was last open.
        if (parts.connected && session.isAutoCompanionController(browser)) read {
            try {
                parts.plex.preferBest()
                parts.library.refreshAlbums()
            } catch (e: IOException) {
                // (offline: the menus have what was read before, and the downloads)
            }
        }
        val looks = Bundle().apply {
            putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_BROWSABLE, MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_GRID_ITEM)
            putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_PLAYABLE, MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM)
        }
        return Futures.immediateFuture(LibraryResult.ofItem(item(MenuItem(ROOT, "Plexora")), LibraryParams.Builder().setExtras(looks).build()))
    }

    override fun onGetChildren(session: MediaLibrarySession, browser: MediaSession.ControllerInfo, parentId: String, page: Int, pageSize: Int, params: LibraryParams?): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
        if (!parts.connected) return Futures.immediateFuture(LibraryResult.ofError(SessionError(SessionError.ERROR_SESSION_AUTHENTICATION_EXPIRED, "Open Plexora on your phone and connect it to Plex first.")))
        if (parentId == ROOT) return Futures.immediateFuture(LibraryResult.ofItemList(tabs().page(page, pageSize), params))
        return menu(page, pageSize, params) { parts.menu.open(parentId) }
    }

    private fun menu(page: Int, size: Int, params: LibraryParams?, lines: () -> List<MenuItem>) = read {
        try {
            LibraryResult.ofItemList(lines().page(page, size).map(::item), params)
        } catch (e: IOException) {
            parts.log.add("car", "$e")
            LibraryResult.ofError(SessionError(SessionError.ERROR_IO, e.message ?: "Can't reach your Plex server."))
        }
    }

    private fun <T> List<T>.page(page: Int, size: Int): List<T> = if (page == 0 && size >= this.size) this else drop((page.toLong() * size).coerceAtMost(this.size.toLong()).toInt()).take(size)

    override fun onSubscribe(session: MediaLibrarySession, browser: MediaSession.ControllerInfo, parentId: String, params: LibraryParams?): ListenableFuture<LibraryResult<Void>> {
        if (browser.controllerVersion != MediaSession.ControllerInfo.LEGACY_CONTROLLER_VERSION) session.notifyChildrenChanged(browser, parentId, Int.MAX_VALUE, params)
        return Futures.immediateFuture(LibraryResult.ofVoid())
    }

    override fun onSearch(session: MediaLibrarySession, browser: MediaSession.ControllerInfo, query: String, params: LibraryParams?): ListenableFuture<LibraryResult<Void>> {
        // (what's found is asked for once it's told there's something)
        session.notifySearchResultChanged(browser, query, Int.MAX_VALUE, params)
        return Futures.immediateFuture(LibraryResult.ofVoid())
    }

    override fun onGetSearchResult(session: MediaLibrarySession, browser: MediaSession.ControllerInfo, query: String, page: Int, pageSize: Int, params: LibraryParams?) =
        menu(page, pageSize, params) { parts.menu.search(query) }

    /** A car shows up to four, with icons of one colour. */
    private fun tabs() = listOf(
        tab(MusicMenu.HOME, "Home", R.drawable.car_home),
        tab(MusicMenu.PLAYLISTS, "Playlists", R.drawable.car_playlists),
        tab(MusicMenu.ALBUMS, "Albums", R.drawable.car_albums),
        tab(MusicMenu.ARTISTS, "Artists", R.drawable.car_artists),
    )

    private fun tab(id: String, title: String, @DrawableRes icon: Int) = item(MenuItem(id, title), picture(icon))

    private fun picture(@DrawableRes id: Int): Uri = app.resources.run {
        Uri.Builder().scheme(ContentResolver.SCHEME_ANDROID_RESOURCE).authority(app.packageName).appendPath(getResourceTypeName(id)).appendPath(getResourceEntryName(id)).build()
    }

    private fun item(m: MenuItem) = item(m, if (m.id.endsWith("/shuffle")) picture(R.drawable.sg_shuffle) else CoverProvider.address(app, m.thumb))

    private fun item(m: MenuItem, art: Uri?): MediaItem = MediaItem.Builder()
        .setMediaId(m.id)
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(m.title)
                .setSubtitle(m.about.ifEmpty { null })
                .setArtworkUri(art)
                .setIsBrowsable(m.folder)
                .setIsPlayable(!m.folder)
                .setExtras(if (m.group.isEmpty()) null else Bundle().apply { putString(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_GROUP_TITLE, m.group) })
                .build(),
        )
        .build()

    // ---------- playing ----------

    /** Something was picked in the menus, or asked for out loud. */
    override fun onSetMediaItems(session: MediaSession, controller: MediaSession.ControllerInfo, items: List<MediaItem>, startIndex: Int, startPositionMs: Long): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
        val wanted = items.firstOrNull() ?: return Futures.immediateFailedFuture(UnsupportedOperationException())
        val words = wanted.requestMetadata.searchQuery
        if (words == null && wanted.mediaId.isEmpty()) return Futures.immediateFailedFuture(UnsupportedOperationException())
        val asked = words?.let { asked(it, wanted.requestMetadata.extras) }
        val n = ++picks
        // "Play music": on with what there was.
        if (asked != null && asked == Asked("")) parts.player.handAgain()?.let { return Futures.immediateFuture(it) }
        val done = SettableFuture.create<MediaSession.MediaItemsWithStartPosition>()
        readers.execute {
            val (found, why) = try {
                (if (asked == null) parts.menu.pick(wanted.mediaId) else parts.menu.find(asked)) to "Nothing in your library is called that."
            } catch (e: IOException) {
                parts.log.add("car", "$e")
                null to (e.message ?: "Can't reach your Plex server.")
            }
            // The queue and the player change together, on the main thread.
            main.post {
                when {
                    n != picks -> done.setException(CancellationException("Something else was picked."))
                    found == null || found.songs.isEmpty() -> {
                        session.sendError(SessionError(SessionError.ERROR_BAD_VALUE, if (found == null) why else "There are no songs in it."))
                        done.setException(IOException(why))
                    }
                    else -> done.set(parts.player.hand(found))
                }
            }
        }
        return done
    }

    /**
     * What there was last time: for the card Android keeps in Quick Settings once the app is closed, and
     * for play without anything loaded. (Usually the player has it already, and this isn't asked.)
     */
    override fun onPlaybackResumption(session: MediaSession, controller: MediaSession.ControllerInfo, isForPlayback: Boolean): ListenableFuture<MediaSession.MediaItemsWithStartPosition> =
        parts.player.handAgain()?.let { Futures.immediateFuture(it) } ?: Futures.immediateFailedFuture(UnsupportedOperationException("There's nothing to go on with."))

    private fun asked(words: String, extras: Bundle?): Asked {
        fun said(key: String) = extras?.getString(key).orEmpty().trim()
        val a = Asked(words.trim(), said(MediaStore.EXTRA_MEDIA_ARTIST), said(MediaStore.EXTRA_MEDIA_ALBUM), said(MediaStore.EXTRA_MEDIA_TITLE), said(MediaStore.EXTRA_MEDIA_PLAYLIST), said(MediaStore.EXTRA_MEDIA_GENRE))
        return if (a.words.isEmpty()) a.copy(words = said(SearchManager.QUERY)) else a
    }

    private companion object {
        const val ROOT = "plexora"
    }
}
