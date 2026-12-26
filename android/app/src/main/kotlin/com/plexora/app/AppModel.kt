package com.plexora.app

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.plexora.core.Album
import com.plexora.core.Download
import com.plexora.core.DownloadKind
import com.plexora.core.NoServerException
import com.plexora.core.Playlist
import com.plexora.core.Track
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

/** A page of the app. */
sealed interface Page {
    data object Home : Page
    data class Library(val tab: LibraryTab = LibraryTab.ALBUMS) : Page
    data object Playlists : Page
    data object Downloads : Page
    data object Search : Page
    data object Settings : Page
    data object Sound : Page
    data class AlbumPage(val album: Album) : Page
    data class ArtistPage(val key: String, val name: String) : Page
    data class PlaylistPage(val playlist: Playlist) : Page
}

enum class LibraryTab(val title: String) { ALBUMS("Albums"), ARTISTS("Artists"), SONGS("Songs") }

sealed interface Load<out T> {
    data object Loading : Load<Nothing>
    data class Ready<T>(val value: T) : Load<T>
    data class Failed(val message: String) : Load<Nothing>
}

class Message(val text: String, val undo: (() -> Unit)? = null)

/** How far setting up has come. */
enum class Setup { SIGN_IN, SERVER, LIBRARY, DONE }

class AppModel(app: Application) : AndroidViewModel(app) {
    val parts = (app as PlexoraApp).parts
    val player get() = parts.player

    // ---------- pages ----------

    val pages = mutableStateListOf<Page>(Page.Home)
    val page: Page get() = pages.last()
    var playerOpen by mutableStateOf(false)

    /** Opens a page on top of this one. */
    fun open(p: Page) {
        playerOpen = false
        if (page != p) pages += p
    }

    /** Opens one of the menu's pages: Back goes from it to Home. */
    fun openMain(p: Page) {
        playerOpen = false
        pages.clear()
        pages += Page.Home
        if (p != Page.Home) pages += p
    }

    fun back() {
        if (pages.size > 1) pages.removeAt(pages.lastIndex)
    }

    // ---------- messages ----------

    private val _messages = Channel<Message>(Channel.BUFFERED)
    val messages = _messages.receiveAsFlow()

    fun say(text: String, undo: (() -> Unit)? = null) {
        _messages.trySend(Message(text, undo))
    }

    /** Does something with Plex away from the main thread, saying so when it fails. */
    fun act(work: suspend () -> Unit): Job = viewModelScope.launch {
        try {
            work()
        } catch (e: IOException) {
            say(e.message ?: "That didn't work.")
        }
    }

    suspend fun <T> io(f: () -> T): T = withContext(Dispatchers.IO) { f() }

    // ---------- what's read from Plex ----------

    private val loads = HashMap<String, MutableStateFlow<Load<Any?>>>()

    /** Forgets what was read, so that pages read it again. */
    internal fun forget() = loads.clear()

    /** What a page shows, read once and kept while the app is open, until it's read again. [first] is shown until then. */
    @Suppress("UNCHECKED_CAST")
    fun <T> load(key: String, first: T? = null, read: () -> T): StateFlow<Load<T>> {
        loads[key]?.let { return it as StateFlow<Load<T>> }
        val flow = MutableStateFlow<Load<Any?>>(if (first == null) Load.Loading else Load.Ready(first))
        loads[key] = flow
        read(flow, read)
        return flow as StateFlow<Load<T>>
    }

    /** Reads it again, showing what's there meanwhile. */
    fun <T> reload(key: String, read: () -> T): Job? = loads[key]?.let {
        if (it.value is Load.Failed) it.value = Load.Loading
        read(it, read)
    }

    private fun read(flow: MutableStateFlow<Load<Any?>>, read: () -> Any?) = viewModelScope.launch {
        flow.value = try {
            Load.Ready(io(read))
        } catch (e: IOException) {
            // (what was there is better than an error in its place)
            if (flow.value is Load.Ready) {
                say(e.message.orEmpty())
                flow.value
            } else {
                Load.Failed(e.message.orEmpty())
            }
        }
    }

    private val _albums = MutableStateFlow<Load<List<Album>>>(Load.Loading)
    val albums: StateFlow<Load<List<Album>>> = _albums
    var refreshing by mutableStateOf(false)
        private set

    val playlists: StateFlow<Load<List<Playlist>>> get() = load("playlists", read = ::readPlaylists)
    fun reloadPlaylists() = reload("playlists", ::readPlaylists)

    /** Downloaded playlists that have changed are downloaded again. */
    private fun readPlaylists() = parts.playlists.all().also {
        parts.downloads.follow(it)
        parts.downloader.go()
    }

    /** The albums kept from last time at once, then Plex's as they are now. */
    fun refreshLibrary() {
        if (refreshing) return
        refreshing = true
        viewModelScope.launch {
            try {
                if (_albums.value !is Load.Ready) {
                    io { parts.library.savedAlbums() }?.let { _albums.value = Load.Ready(it) } ?: run { _albums.value = Load.Loading }
                }
                io { parts.plex.preferBest() }
                _albums.value = Load.Ready(io { parts.library.refreshAlbums() })
                offline = false
            } catch (e: IOException) {
                offline = true
                val m = e.message.orEmpty()
                if (_albums.value is Load.Ready) say(m) else _albums.value = Load.Failed(m)
            } finally {
                refreshing = false
            }
        }
        reloadPlaylists()
        reload("songs") { parts.library.songs(refresh = true) }
    }

    /** The library couldn't be read the last time. */
    private var offline = false

    // ---------- downloads ----------

    val downloads get() = parts.downloader.state

    /** What to download, while it's asked how. */
    var downloading by mutableStateOf<Download?>(null)

    fun download(d: Download) = act {
        io { parts.downloads.want(d) }
        parts.downloader.go()
    }

    fun stopDownload(d: Download) = act { io { parts.downloads.stop(d.id) } }

    fun removeDownload(d: Download) = act {
        io { parts.downloads.remove(d.id) }
        say("Removed the download of ${d.title}")
    }

    /** What's downloaded of it, to show at once and without the server. */
    private fun kept(kind: DownloadKind, key: String): List<Track>? = downloads.value["$kind/$key"]?.tracks?.ifEmpty { null }

    fun albumTracks(key: String) = load("album/$key", kept(DownloadKind.ALBUM, key)) { parts.library.albumTracks(key) }

    /** The whole library shuffled, or without the server, what's downloaded. */
    fun shuffleAll() = playFrom(shuffle = true) {
        try {
            parts.library.songs()
        } catch (e: NoServerException) {
            downloads.value.items.flatMap { it.tracks }.distinctBy { it.key }.filter { it.key in downloads.value.saved }.ifEmpty { throw e }
        }
    }

    // ---------- setting up ----------

    var setup by mutableStateOf(whereSetupIs())
        private set

    private fun whereSetupIs(): Setup = parts.settings.plex.let {
        when {
            it.token.isEmpty() -> Setup.SIGN_IN
            it.base.isEmpty() -> Setup.SERVER
            it.sectionKey.isEmpty() -> Setup.LIBRARY
            else -> Setup.DONE
        }
    }

    init {
        if (setup == Setup.DONE) refreshLibrary()
        player.onMessage = ::say
        parts.downloader.go()
        parts.downloader.onNetwork = { if (offline && setup == Setup.DONE) refreshLibrary() }
    }

    private fun say(text: String) = say(text, null)

    /** Something in the setup was chosen: on to the next step. */
    fun setupChanged() {
        val before = setup
        setup = whereSetupIs()
        parts.downloader.go()
        if (setup == Setup.DONE && before != Setup.DONE) {
            forget()
            _albums.value = Load.Loading
            openMain(Page.Home)
            refreshLibrary()
        }
    }

    /** Back to choosing the server (and library) or, from there, to an earlier step. */
    fun setUpAgain(step: Setup) {
        setup = step
    }

    fun signOut() {
        player.play(emptyList())
        act {
            io { parts.settings.signOut() }
            forget()
            _albums.value = Load.Loading
            setupChanged()
        }
    }

    // ---------- playing, rating and playlists ----------

    /** Plays the songs [read] gives. */
    fun playFrom(shuffle: Boolean = false, read: () -> List<Track>) = act {
        val list = io(read)
        if (list.isEmpty()) say("There are no songs to play.") else player.play(list, if (shuffle) null else 0, shuffle)
    }

    fun queueNext(tracks: List<Track>) {
        player.addNext(tracks)
        say(if (tracks.size == 1) "Playing next" else "${tracks.size} songs play next")
    }

    fun queueLast(tracks: List<Track>) {
        player.addLast(tracks)
        say(if (tracks.size == 1) "Added to the queue" else "${tracks.size} songs added to the queue")
    }

    /** Ratings given here, shown at once wherever the song is. */
    val ratings = MutableStateFlow<Map<String, Int>>(emptyMap())

    fun rate(t: Track, rating: Int) {
        val before = ratings.value[t.key] ?: t.rating
        fun show(r: Int) {
            ratings.value += t.key to r
            player.rated(t.key, r)
        }
        show(rating)
        viewModelScope.launch {
            try {
                io { parts.plex.rate(t.key, rating) }
            } catch (e: IOException) {
                show(before)
                say(e.message.orEmpty())
            }
        }
    }

    /** The songs waiting for a playlist to be picked, while that's asked. */
    var adding by mutableStateOf<List<Track>?>(null)

    fun addTo(p: Playlist, tracks: List<Track>) = act {
        val n = io { parts.playlists.add(p.key, tracks.map { it.key }) }
        say(
            when {
                n == 0 && tracks.size == 1 -> "Already in ${p.title}"
                n == 0 -> "They're all in ${p.title} already"
                n == 1 -> "Added to ${p.title}"
                else -> "$n songs added to ${p.title}"
            },
        )
        playlistChanged(p.key)
    }

    fun createPlaylist(title: String, tracks: List<Track>) = act {
        io { parts.playlists.create(title, tracks.map { it.key }) }
        say("Made ${title.trim()}")
        reloadPlaylists()
    }

    fun playlistTracks(key: String) = load("playlist/$key", kept(DownloadKind.PLAYLIST, key)) { parts.playlists.tracks(key) }

    fun playlistChanged(key: String) {
        reload("playlist/$key") { parts.playlists.tracks(key) }
        reloadPlaylists()
    }

    fun removeFrom(key: String, tracks: List<Track>, at: Int) = act {
        val t = tracks[at]
        io { parts.playlists.remove(key, t.playlistItemId) }
        playlistChanged(key)
        say("Removed ${t.title}") {
            act {
                io { parts.playlists.putBack(key, t.key, tracks.getOrNull(at - 1)?.playlistItemId) }
                playlistChanged(key)
            }
        }
    }

    fun rename(p: Playlist, title: String) = act {
        io { parts.playlists.rename(p.key, title) }
        val i = pages.indexOfFirst { it is Page.PlaylistPage && it.playlist.key == p.key }
        if (i >= 0) pages[i] = Page.PlaylistPage(p.copy(title = title.trim()))
        reloadPlaylists()
    }

    fun delete(p: Playlist) = act {
        io {
            parts.playlists.delete(p.key)
            parts.downloads.remove("${DownloadKind.PLAYLIST}/${p.key}")
        }
        pages.removeAll { it is Page.PlaylistPage && it.playlist.key == p.key }
        say("Deleted ${p.title}")
        reloadPlaylists()
    }
}
