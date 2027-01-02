package com.plexora.app

import com.plexora.core.OldPage
import com.plexora.app.ui.keepUses
import android.app.Application
import android.net.ConnectivityManager
import android.net.Network
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.core.content.edit
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.plexora.app.player.Conversion
import com.plexora.app.ui.Visual
import com.plexora.app.ui.playlistDownload
import com.plexora.core.Account
import com.plexora.core.Album
import com.plexora.core.ArtKind
import com.plexora.core.AutoDownload
import com.plexora.core.Backup
import com.plexora.core.Browsed
import com.plexora.core.Copied
import com.plexora.core.DeviceSetup
import com.plexora.core.DeletedPlaylist
import com.plexora.core.Download
import com.plexora.core.DownloadKind
import com.plexora.core.Draft
import com.plexora.core.Favourites
import com.plexora.core.Friend
import com.plexora.core.Invite
import com.plexora.core.Listening
import com.plexora.core.Look
import com.plexora.core.Mix
import com.plexora.core.MixedLists
import com.plexora.core.Music
import com.plexora.core.NewAlbums
import com.plexora.core.NoServerException
import com.plexora.core.Pinned
import com.plexora.core.Playlist
import com.plexora.core.Release
import com.plexora.core.SavedLook
import com.plexora.core.Searched
import com.plexora.core.Service
import com.plexora.core.SetupSync
import com.plexora.core.SmartRules
import com.plexora.core.Track
import com.plexora.core.isDraft
import com.plexora.core.music
import com.plexora.core.wishId
import com.plexora.core.with
import java.io.File
import java.io.IOException
import java.time.LocalDate
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Something that gets another cover or photo. */
data class ArtOf(val kind: ArtKind, val key: String, val title: String, val artist: String = "")

/** A page of the app. */
sealed interface Page {
    data object Home : Page
    data class Library(val tab: LibraryTab = LibraryTab.ALBUMS) : Page
    data object Playlists : Page
    data object Downloads : Page
    data object Search : Page
    /** The settings: the list of them, or one part. */
    data class Settings(val part: String = "") : Page
    /** The server, the music library on it, and who's signed in. */
    data object Plex : Page
    data object Wishlist : Page
    /** The songs the library has more than once. */
    data object Duplicates : Page
    data object Friends : Page
    data object Equalizer : Page
    data object Stats : Page
    data object Recap : Page
    /** The library's genres, moods, styles or years. */
    data class Browse(val field: String) : Page
    data class BrowseAlbums(val what: Browsed) : Page
    /** The songs played most ("most") rated highest ("rated") or added last ("new"). */
    data class TopSongs(val by: String) : Page
    /** Changing the look: the list of what can be, or one part of it. */
    data class Customize(val part: String = "") : Page
    data class MixPage(val mix: Mix) : Page
    /** Changing a picture. An album's [artist] helps to find it online. */
    data class AlbumPage(val album: Album) : Page
    data class ArtistPage(val key: String, val name: String) : Page
    data class PlaylistPage(val playlist: Playlist) : Page
}

/** Whether [list] stays beside [page] when it's opened from it. */
fun opensBeside(list: Page, page: Page): Boolean = when (list) {
    Page.Library(LibraryTab.ALBUMS), is Page.BrowseAlbums -> page is Page.AlbumPage
    Page.Library(LibraryTab.ARTISTS) -> page is Page.ArtistPage
    Page.Library(LibraryTab.BROWSE) -> page is Page.Browse || page == Page.Downloads || page == Page.Duplicates
    Page.Playlists, Page.Downloads -> page is Page.PlaylistPage
    Page.Search -> page is Page.AlbumPage || page is Page.ArtistPage || page is Page.PlaylistPage
    is Page.Browse -> page is Page.BrowseAlbums
    else -> false
}

/** The page a button of the bottom bar, or of the menu, opens. */
fun mainPage(id: String): Page? = when (id) {
    "home" -> Page.Home
    "library" -> Page.Library(LibraryTab.BROWSE)
    "albums" -> Page.Library(LibraryTab.ALBUMS)
    "artists" -> Page.Library(LibraryTab.ARTISTS)
    "tracks" -> Page.Library(LibraryTab.SONGS)
    "playlists" -> Page.Playlists
    "downloads" -> Page.Downloads
    "search" -> Page.Search
    "wishlist" -> Page.Wishlist
    "friends" -> Page.Friends
    "stats" -> Page.Stats
    "settings" -> Page.Settings()
    "customize" -> Page.Customize()
    "plex" -> Page.Plex
    else -> null
}

enum class LibraryTab(val title: String) { ALBUMS("Albums"), ARTISTS("Artists"), SONGS("Tracks"), BROWSE("Your Library") }

/** How a playlist's songs are listed. */
enum class PlaylistSort(val title: String, val order: Comparator<Track>?) {
    MINE("My order", null),
    TITLE("Title", compareBy { sortName(it.title) }),
    ARTIST("Artist", compareBy<Track> { sortName(it.artist) }.then(byAlbum)),
    ALBUM("Album", byAlbum),
    // (Plex numbers a playlist's entries as they're added)
    NEWEST("Newest added", compareByDescending { it.playlistItemId.toLongOrNull() ?: 0 }),

    /** The one in which they go together best, for a list that's mixed ([smoothest]). */
    MIX("Smoothest mix", null),
}

private val articles = Regex("^(the|an|a) ")
private fun sortName(s: String) = s.lowercase().replace(articles, "")
private val byAlbum get() = compareBy<Track>({ sortName(it.album) }, { it.disc }, { it.track })

sealed interface Load<out T> {
    data object Loading : Load<Nothing>
    data class Ready<T>(val value: T) : Load<T>
    data class Failed(val message: String) : Load<Nothing>
}

/** [button] does [run]: undoing, or going to see it. */
/** A song that isn't added, because the playlist has it. */
class AlreadyThere(val playlist: String, val title: String, val artist: String, val thumb: String)

class Message(val text: String, val button: String = "", val run: () -> Unit = {})

/** Songs for a friend's Plex: one, for the playlist of songs from you, or a list, as a new playlist. */
class Gift(val title: String, val one: Boolean, val songs: () -> List<String>)

/** Something to share: on the services, and when it's in the library, with a friend on Plex. */
class Sharing(val music: Music, val gift: Gift? = null)

/** A playlist on its way to Spotify. */
data class Copying(val title: String, val done: Int, val total: Int)

const val LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"

/** How far setting up has come. */
enum class Setup { SIGN_IN, SERVER, LIBRARY, DONE }

class AppModel(app: Application) : AndroidViewModel(app) {
    val parts = (app as PlexoraApp).parts
    val player get() = parts.player
    private val prefs = app.getSharedPreferences("plexora", Application.MODE_PRIVATE)

    /** Whether it looks for new versions. The ones on GitHub are Plexora's; the test version beside it doesn't. */
    val updating = BuildConfig.REAL

    /** The app under the old id tells of the new one, each time it's opened. */
    var tellOfNew by mutableStateOf(BuildConfig.OLD)

    // ---------- pages ----------

    /** A page that was opened. [n] tells it from the same page opened before; [beside] is the list on its left (a Fold on its side). */
    class Stop(val page: Page, val n: Int, val beside: Page? = null)

    private var stops by mutableStateOf(listOf(Stop(mainPage(parts.looks.look.start) ?: Page.Home, 0)))
    private var opened = 0

    /** The pages gone back from. */
    private var ahead by mutableStateOf(emptyList<Stop>())
    val stop: Stop get() = stops.last()
    val page: Page get() = stop.page
    val pages: List<Page> get() = stops.map { it.page }
    val canGoBack: Boolean get() = stops.size > 1
    val canGoForward: Boolean get() = ahead.isNotEmpty()

    /** Whether there's room for a list beside what's opened from it. */
    var roomBeside = false
    var playerOpen by mutableStateOf(false)

    /** Where Cover Flow was moved to, on each Home that was opened. (Not kept: the app starts with it in the middle.) */
    val flowAt = HashMap<String, Int>()

    /** The setting just found on the Customize page, to be pointed at. */
    var sought by mutableStateOf("")
    var menuOpen by mutableStateOf(false)

    /** What the full-screen player shows as it opens: "queue" or "lyrics", or "" for how it was. */
    var showBeside = ""

    /** Songs are rated with stars, not with a Like button. */
    var stars by mutableStateOf(parts.player.sound.stars)
        private set

    fun rateWithStars(on: Boolean) {
        player.sound = player.sound.copy(stars = on)
        stars = on
    }

    /** Puts the small player away: the music stops, and the queue is gone. */
    fun putAway() {
        playerOpen = false
        player.stop()
    }

    /** Opens a page on top of this one. */
    fun open(p: Page) {
        playerOpen = false
        menuOpen = false
        // (what's opened from a search is one of the recent ones)
        if (page == Page.Search && finding.isNotBlank()) when (p) {
            is Page.AlbumPage -> searched(Searched("album", p.album.key, p.album.title, "Album • ${p.album.artist}", p.album.thumb))
            is Page.ArtistPage -> searched(Searched("artist", p.key, p.name, "Artist", albumsNow.firstOrNull { it.artistKey == p.key }?.thumb.orEmpty()))
            is Page.PlaylistPage -> searched(Searched("playlist", p.playlist.key, p.playlist.title, "Playlist", p.playlist.thumb))
            else -> {}
        }
        if (page == p) return
        val from = stop.beside
        val beside = if (!roomBeside) null else if (opensBeside(page, p)) page else from?.takeIf { opensBeside(it, p) && opensBeside(it, page) }
        // From one item of the list beside it to another: in place of the last, so that Back goes to the list.
        val before = if (beside != null && beside == from) stops.dropLast(1) else stops.takeLast(99)
        stops = before + Stop(p, ++opened, beside)
        ahead = emptyList()
    }

    /** A page of sections: from one to another beside the list of them, in place of the last. */
    fun swap(p: Page) {
        stops = stops.dropLast(1) + Stop(p, ++opened)
        ahead = emptyList()
    }

    /** Opens one of the menu's pages. */
    fun openMain(p: Page) {
        if (p == Page.Search) finding = ""
        open(p)
    }

    fun back() {
        if (!canGoBack) return
        ahead = ahead + stop
        stops = stops.dropLast(1)
    }

    fun forward() {
        val to = ahead.lastOrNull() ?: return
        ahead = ahead.dropLast(1)
        stops = stops + to
    }

    /** Other pages in place of some: null for one that's gone. */
    private fun changePages(change: (Page) -> Page?) {
        fun all(l: List<Stop>) = l.mapNotNull { s -> change(s.page)?.let { if (it === s.page) s else Stop(it, s.n, s.beside) } }
        val left = all(stops)
        stops = left.ifEmpty { listOf(Stop(Page.Home, ++opened)) }
        ahead = all(ahead)
    }

    // ---------- how it looks ----------

    var look by mutableStateOf(parts.looks.look)
        private set
    var savedLooks by mutableStateOf(parts.looks.saved)
        private set

    /** The visualizer in the cover's place, if any, and the last one there was. */
    var visual by mutableStateOf(Visual.of(parts.looks.visual))
        private set
    var lastVisual = Visual.of(parts.looks.lastVisual) ?: Visual.SPECTRUM
        private set

    /** The full-screen player has the lyrics over the cover. */
    var lyricsOn by mutableStateOf(parts.looks.lyrics)
        private set

    fun showLyrics(on: Boolean) {
        lyricsOn = on
        keepLook()
    }

    /** The list under the full-screen player, or beside it: "queue", "lyrics", "related" or "history". */
    var playerTab by mutableStateOf(parts.looks.tab.ifEmpty { "queue" })
        private set

    fun showTab(id: String) {
        playerTab = id
        keepLook()
    }

    /** Takes a song out of the queue, with a way back. */
    fun unqueue(item: com.plexora.core.QueueItem) {
        val was = player.state.value.queue
        player.remove(item.id)
        say("Took “${item.track.title}” out of the queue.") { player.putBack(was, item.id) }
    }

    /** The visualizers' colour, or null for the cover's. */
    var visualColor by mutableStateOf(parts.looks.visualColor.ifEmpty { null })
        private set

    /** One at a time, so that what's picked last is what's kept. */
    private val keeper = Dispatchers.IO.limitedParallelism(1)

    private fun keepLook() {
        val (l, s) = look to savedLooks
        val rest = mapOf("visual" to visual?.id.orEmpty(), "lastVisual" to lastVisual.id, "visualColor" to visualColor.orEmpty(), "lyrics" to if (lyricsOn) "1" else "", "tab" to playerTab)
        act { withContext(keeper) { parts.looks.set(l, s, rest) } }
    }

    fun customize(change: (Look) -> Look) {
        val new = change(look).clean()
        if (new == look) return
        look = new
        keepLook()
    }

    fun saveLooks(looks: List<SavedLook>) {
        savedLooks = looks
        keepLook()
    }

    fun show(v: Visual?) {
        visual = v
        if (v != null) lastVisual = v
        keepLook()
    }

    fun colorVisuals(hex: String?) {
        visualColor = hex
        keepLook()
    }

    val banner = Banner(app)

    // ---------- pins and searches ----------

    private val albumsNow get() = (albums.value as? Load.Ready)?.value.orEmpty()

    var pins by mutableStateOf(parts.kept.pins)
        private set
    var searches by mutableStateOf(parts.kept.searches)
        private set

    /** What's typed on the Search page. */
    var finding by mutableStateOf("")

    /** Whether the Albums page shows only the ones without a cover. */
    var bareAlbums by mutableStateOf(false)

    /** The albums picked, by their keys in the order they were, while some are. */
    var chosen by mutableStateOf<List<String>?>(null)

    fun choose(key: String) {
        val now = chosen.orEmpty()
        chosen = (if (key in now) now - key else now + key)
    }

    /** Songs of a playlist are being picked: their buttons are where the player is. */
    var picking by mutableStateOf(false)

    /** The playlist what's playing was started from. */
    var playedFrom by mutableStateOf("")

    private fun keepPins(list: List<Pinned>) {
        pins = list
        act { withContext(keeper) { parts.kept.keep(pins = list) } }
    }

    fun isPinned(p: Pinned) = pins.any { it.t == p.t && it.id == p.id }

    /** Pins it to Home, or takes it off. */
    fun pin(p: Pinned) {
        val before = pins
        val rest = pins.filterNot { it.t == p.t && it.id == p.id }
        if (rest.size < pins.size) {
            keepPins(rest)
            say("${p.name} is unpinned.") { keepPins(before) }
        } else {
            keepPins(listOf(p) + rest)
            if (look.home.none { it.id == "pinned" && it.on }) customize { l -> l.copy(home = l.home.map { if (it.id == "pinned") it.copy(on = true) else it }) }
            say("${p.name} is pinned to Home.", "See Home") { openMain(Page.Home) }
        }
    }

    var favourites by mutableStateOf(parts.kept.favourites)
        private set

    private fun keepFavourites(f: Favourites) {
        favourites = f
        act {
            withContext(keeper) { parts.kept.keep(favourites = f) }
            if (autoDownload.on) reloadPlaylists()
        }
    }

    /** Makes it a favourite, or not one any more, without a word. */
    fun keepFavourite(p: Pinned) = keepFavourites(favourites.toggle(p))

    /** Makes it a favourite, or takes that away. Its section on Home comes on when it was off. */
    fun favour(p: Pinned) {
        val before = favourites
        keepFavourites(before.toggle(p))
        if (p in before) return say("${p.name} is out of your ${if (p.t == "album") "favourite albums" else "favourites"}.") { keepFavourites(before) }
        val section = when (p.t) { "playlist" -> "favorites"; "artist" -> "favArtists"; else -> null }
        if (section != null && look.home.none { it.id == section && it.on }) {
            customize { l -> l.copy(home = l.home.map { if (it.id == section) it.copy(on = true) else it }) }
        }
        if (p.t != "album") return say("${p.name} is in your favourites on Home.", "See Home") { openMain(Page.Home) }
        // Favourite albums show in Cover Flow on Home, when it's set to them.
        val flow = look.home.first { it.id == "flow" }
        val shown = flow.on && flow.src == "al" && (flow.pick ?: "fav") == "fav"
        say("${p.name} is in your favourite albums.", if (shown) "See Home" else "Show in Cover Flow") {
            if (!shown) customize { l -> l.copy(home = l.home.map { if (it.id == "flow") it.copy(on = true, src = "al", pick = "fav") else it }) }
            openMain(Page.Home)
        }
    }

    /** Whether favourite playlists are downloaded by themselves. */
    var autoDownload by mutableStateOf(parts.kept.auto)
        private set

    /** When the favourites were last looked at for what's new in them. */
    var autoChecked by mutableLongStateOf(0L)
        private set

    /** Looks for what's new in the favourites now. */
    fun checkFavourites() {
        act {
            reloadPlaylists()?.join()
            autoChecked = System.currentTimeMillis() / 1000
        }
    }

    fun keepFavouritesDownloaded(a: AutoDownload) {
        autoDownload = a
        act {
            withContext(keeper) { parts.kept.keep(auto = a) }
            if (a.on) reloadPlaylists()
        }
    }

    /** A song held and dragged, and where the finger is on the screen. Let go over [dropPlace], it plays next. */
    var dragged by mutableStateOf<Pair<Track, Offset>?>(null)
    var dropPlace by mutableStateOf<Rect?>(null)

    fun drop() {
        val (t, at) = dragged ?: return
        dragged = null
        if (dropPlace?.inflate(24f)?.contains(at) == true) queueNext(listOf(t))
    }

    /** The player's colour for the albums that were given one of their own. */
    var albumColors by mutableStateOf(parts.kept.colors)
        private set

    fun keepAlbumColors(map: Map<String, String>) {
        albumColors = map
        act { withContext(keeper) { parts.kept.keep(colors = map) } }
    }

    /** Songs whose lyrics were moved, and by how much (see [com.plexora.core.KeptStore.shifts]). */
    var lyricShifts by mutableStateOf(parts.kept.shifts)
        private set

    /** The song whose lyrics are being timed, by its number: the bar for it shows over them. */
    var timing by mutableStateOf("")

    fun shiftLyrics(song: String, ms: Int) = keepShifts(if (ms == 0) lyricShifts - song else lyricShifts + (song to ms))

    private fun keepShifts(map: Map<String, Int>) {
        lyricShifts = map
        act { withContext(keeper) { parts.kept.keep(shifts = map) } }
    }

    fun keepSearches(list: List<Searched>) {
        searches = list
        act { withContext(keeper) { parts.kept.keep(searches = list) } }
    }

    /** Something that was found was opened, or the words were searched for. */
    fun searched(what: Searched? = null) {
        val words = finding.trim()
        var list = searches
        if (words.isNotEmpty()) list = list.with(Searched("words", words.lowercase(), words))
        if (what != null) list = list.with(what)
        if (list != searches) keepSearches(list)
    }

    // ---------- settings that wait for Save ----------

    /** What was typed on the Settings page and isn't saved yet: "name" (this device's) and "spotify" (the app's Client ID). */
    var unsaved by mutableStateOf(emptyMap<String, String>())
        private set

    /** Goes up as settings kept outside this class change. */
    var settingsSaved by mutableIntStateOf(0)
        private set

    fun draft(id: String, value: String, was: String) {
        unsaved = if (value == was) unsaved - id else unsaved + (id to value)
    }

    fun saveSettings(all: Map<String, String> = unsaved) = act {
        io {
            all["name"]?.let { v -> parts.settings.update { it.copy(deviceName = v.trim().take(40)) } }
            all["spotify"]?.let { v -> parts.settings.updateSpotify { it.copy(clientId = v.trim()) } }
        }
        spotify = parts.settings.spotify
        unsaved = emptyMap()
        settingsSaved++
        say("Settings saved.")
    }

    /** Settings was left: what wasn't saved is dropped, with a way to keep it. */
    fun leaveSettings() {
        val was = unsaved
        if (was.isEmpty()) return
        unsaved = emptyMap()
        say("Your changes in Settings weren't saved.", "Save them") { saveSettings(was) }
    }

    // ---------- backing up ----------

    /** What was chosen here, as a file, and the names of what's too big to go with it. */
    suspend fun backUp(): Pair<String, List<String>> {
        val left = ArrayList<String>()
        val b = Backup(
            look, savedLooks, visual?.id.orEmpty(), lastVisual.id, visualColor.orEmpty(), player.sound, player.state.value.dj, pins, favourites, albumColors, lyricShifts, autoDownload,
            parts.wishlist.state.value.list.map { it.music }, parts.settings.lyricsOnline,
            io { banner.pictures(left) }, BuildConfig.VERSION_NAME, "Android", mixed = mixed.lists,
        )
        return io { b.write(parts.signIns()) } to left
    }

    /** Puts back what's in [b]. The Wishlist's are added to the ones here. */
    fun restore(b: Backup) = act {
        use(b)
        openMain(Page.Home)
        say("The backup is restored.")
    }

    private suspend fun use(b: Backup) {
        for (p in b.pictures) {
            val what = if (p.key == "banner") Banner.BANNER else Banner.FACE
            banner.use(io { banner.keep(p.bytes.inputStream(), p.type, what) }, what)
        }
        b.visual?.let { visual = Visual.of(it) }
        b.lastVisual?.let { v -> Visual.of(v)?.let { lastVisual = it } }
        b.visualColor?.let { visualColor = it.ifEmpty { null } }
        b.looks?.let { savedLooks = it }
        b.look?.let { look = it }
        keepLook()
        b.pins?.let(::keepPins)
        b.favourites?.let(::keepFavourites)
        b.colors?.let(::keepAlbumColors)
        b.shifts?.let(::keepShifts)
        b.auto?.let(::keepFavouritesDownloaded)
        b.mixed?.let { mix(MixedLists(it)) }
        b.sound?.let {
            player.sound = it
            stars = it.stars
        }
        b.dj?.let { player.setDj(it.mode, it.every) }
        b.lyricsOnline?.let { on -> io { parts.settings.setLyricsOnline(on) } }
        if (b.wishes.isNotEmpty()) wish(b.wishes, quiet = true)
    }

    // ---------- taking the old app's place ----------

    /** What the old app's page kept is being read, at the first start in its place. */
    var movingIn by mutableStateOf(parts.old.waiting)
        private set

    private fun moveIn() = viewModelScope.launch {
        try {
            val (page, pictures) = parts.old.read(parts.settings.plex) ?: return@launch
            bring(page, pictures)
            io { parts.old.done() }
            say("Welcome to the new Plexora. Your sign-in, looks, downloads and Wishlist came along.")
        } catch (e: IOException) {
            io { parts.log.add("moving in", "$e") }
        } finally {
            movingIn = false
        }
    }

    private suspend fun bring(old: OldPage, pictures: List<OldPicture>) {
        for (p in pictures) {
            val what = when (p.key) {
                "banner" -> Banner.BANNER
                "avatar" -> Banner.FACE
                else -> Banner.TILE + p.key.removePrefix("lib:")
            }
            try {
                banner.use(io { p.file.inputStream().use { banner.keep(it, p.type, what) } }, what)
            } catch (e: IOException) {
                io { parts.log.add("moving in", "a picture: $e") }
            }
        }
        lyricsOn = old.lyrics
        if (old.tab.isNotEmpty()) playerTab = old.tab
        use(old.backup)
        old.shareFirst?.let(::shareFirst)
        if (old.searches.isNotEmpty()) keepSearches(old.searches)
        if (old.drafts.isNotEmpty()) {
            keepDrafts(old.drafts)
            reloadPlaylists()
        }
        old.queue?.let { (q, at) -> player.takeUp(q, at) }
        io {
            if (old.played.isNotEmpty()) parts.playedLately.replace(old.played)
            old.wishes?.let(parts.wishlist::takeOver)
            keepUses(getApplication(), old.uses)
        }
        if (old.homeNetworkAsked) prefs.edit { putBoolean("home_network_intro", true) }
        WishJob.set(getApplication(), wishes.value.tell)
        shareWishes(join = true)
        mainPage(look.start)?.let(::openMain)
    }

    // ---------- when something's wrong ----------

    /** What to send when something's wrong: about this phone and app, and what went wrong lately. No sign-ins or addresses. */
    suspend fun diagnostics(): String {
        fun yes(b: Boolean) = if (b) "yes" else "no"
        val p = parts.settings.plex
        val d = downloads.value
        val s = player.state.value
        return io {
            parts.log.diagnostics(
                listOf(
                    "${getApplication<Application>().getString(R.string.app_name)} ${BuildConfig.VERSION_NAME} on Android ${android.os.Build.VERSION.RELEASE} (${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL})",
                    "Plex: signed in ${yes(p.token.isNotEmpty())}, server picked ${yes(p.base.isNotEmpty())}, reached via ${p.serverVia.ifEmpty { "unknown" }}, connection ${if (p.connect == "remote") "remote address" else "automatic"}, music library picked ${yes(p.sectionKey.isNotEmpty())}",
                    "Remote control set up: ${yes(p.playerToken.isNotEmpty())}",
                    "Spotify connected: ${yes(parts.settings.spotify.connected)}",
                    "Downloads: ${d.items.size}, ${d.saved.size} songs",
                    "Player: ${if (s.playing) "playing" else "not playing"}, ${s.track?.codec ?: "no song"}${if (s.cast != null) ", casting" else ""}, transitions ${player.sound.transition}",
                    "Mixing: ${player.mixFacts.value.count { it.value != null }} songs listened to${if (player.metered) ", on mobile data" else ""}${player.ear.now.value?.let { ", now ${it.second} seconds into one" }.orEmpty()}" + player.ear.why.values.groupingBy { it }.eachCount().map { (why, n) -> "; $n couldn't be: $why" }.joinToString(""),
                ),
            )
        }
    }

    /** Whether only the server's remote address is used. */
    var remoteOnly by mutableStateOf(parts.settings.plex.connect == "remote")
        private set

    fun useRemoteOnly(on: Boolean) = act {
        remoteOnly = on
        io {
            parts.settings.update { it.copy(connect = if (on) "remote" else "") }
            parts.plex.preferBest()
        }
        reached = parts.settings.plex.base
        val via = parts.settings.plex.serverVia
        say(
            when {
                on && via != "outside" -> "The server doesn't answer at its remote address now, so Plexora stays on this one. Is Remote Access on in Plex's settings?"
                on -> "Using your Plex server's remote address."
                via == "home" -> "Using your Plex server's home address."
                else -> "Plexora uses the home address once the server answers there."
            },
        )
    }

    /** Your name and picture on Plex. */
    val account: StateFlow<Load<Account>> get() = load("account") { parts.plex.account() }

    /** Picking what the music plays on. */
    var casting by mutableStateOf(false)

    /** How the song playing gets to the speakers is shown. */
    var pathOpen by mutableStateOf(false)

    /** Waiting for Plex's page to add this phone as a player. */
    var addingPlayer by mutableStateOf(false)
        private set
    private var adder: Job? = null

    /** Has other devices find this phone, so that they can play on it. [open] shows Plex's page, where that's approved. */
    fun addPlayer(open: (String) -> Unit) {
        adder?.cancel()
        adder = act {
            addingPlayer = true
            try {
                val pin = io { parts.plex.startPlayerPin() }
                open(pin.url)
                val end = SystemClock.elapsedRealtime() + 5 * 60_000
                while (SystemClock.elapsedRealtime() < end) {
                    delay(2000)
                    val done = try {
                        io { parts.plex.checkPlayerPin(pin.id) }
                    } catch (e: IOException) {
                        false // (offline for a moment, say)
                    }
                    if (done) {
                        parts.controlled.start()
                        say("Done. \"${parts.plex.deviceName}\" now shows up in Plexamp's cast list on your other devices.")
                        return@act
                    }
                }
                say("\"${parts.plex.deviceName}\" wasn't approved in time. Try Set up again.")
            } finally {
                addingPlayer = false
            }
        }
    }

    /** Has the music play on this phone again, and the other player stop. */
    fun castHome() {
        val name = player.state.value.cast?.name ?: return
        player.castHome()
        say("Playing on this phone. $name stopped.")
    }

    fun removePlayer() = act {
        adder?.cancel()
        parts.controlled.stop()
        io { parts.plex.removePlayer() }
        addingPlayer = false
    }

    /** Android 17 asks before an app may use the home network, where speakers and players are. */
    /** Asking for the home network: "" for the server, or the speaker to play on; null while it isn't asked. */
    var homeNetworkFor by mutableStateOf<String?>(null)

    /** Android's own question has been asked before. */
    var homeNetworkAsked: Boolean
        get() = prefs.getBoolean("home_network_asked", false)
        set(v) = prefs.edit { putBoolean("home_network_asked", v) }

    /** Once, when there's a server to reach (on the Plex page it can be allowed later). */
    fun introduceHomeNetwork() {
        if (setup == Setup.SIGN_IN || remoteOnly || homeNetworkAllowed() || prefs.getBoolean("home_network_intro", false)) return
        prefs.edit { putBoolean("home_network_intro", true) }
        homeNetworkFor = ""
    }

    fun homeNetworkAllowed() = android.os.Build.VERSION.SDK_INT < 37 ||
        getApplication<Application>().checkSelfPermission(LOCAL_NETWORK) == android.content.pm.PackageManager.PERMISSION_GRANTED

    // ---------- messages ----------

    private val _messages = Channel<Message>(Channel.BUFFERED)
    val messages = _messages.receiveAsFlow()

    fun say(text: String, undo: (() -> Unit)? = null) {
        _messages.trySend(if (undo == null) Message(text) else Message(text, "Undo", undo))
    }

    fun say(text: String, button: String, run: () -> Unit) {
        _messages.trySend(Message(text, button, run))
    }

    /** Does something with Plex away from the main thread, saying so when it fails. */
    fun act(work: suspend () -> Unit): Job = viewModelScope.launch {
        try {
            work()
        } catch (e: IOException) {
            note(e)
            say(e.message ?: "That didn't work.")
        }
    }

    /** Into the log, with what it came from. */
    private fun note(e: IOException) {
        val why = generateSequence<Throwable>(e) { it.cause }.take(4).joinToString(" < ") { "${it.javaClass.simpleName}: ${it.message}" }
        val at = e.stackTrace.firstOrNull { it.className.startsWith("com.plexora") }?.let { "${it.fileName}:${it.lineNumber}" }
        viewModelScope.launch(Dispatchers.IO) { parts.log.add(at ?: "app", why) }
    }

    suspend fun <T> io(f: () -> T): T = withContext(Dispatchers.IO) { f() }

    // ---------- what's read from Plex ----------

    private val loads = HashMap<String, MutableStateFlow<Load<Any?>>>()
    private val readAt = HashMap<String, Long>()

    /** Forgets what was read, so that pages read it again. */
    internal fun forget() = loads.clear()

    private fun forget(what: (String) -> Boolean) {
        loads.keys.removeAll(what)
    }

    /** Reads it again when it was read more than [minutes] ago. */
    fun <T> refreshAfter(minutes: Int, key: String, read: () -> T) {
        val at = readAt[key] ?: return
        if (SystemClock.elapsedRealtime() - at > minutes * 60_000L) reload(key, read)
    }

    /** Shows a change at once, before Plex has it. */
    private fun show(key: String, value: Any?) {
        loads[key]?.value = Load.Ready(value)
    }

    /** What a page shows, read once and kept while the app is open, until it's read again. [first] is shown until then, or what [kept] reads from this device. */
    @Suppress("UNCHECKED_CAST")
    fun <T> load(key: String, first: T? = null, kept: (() -> T?)? = null, read: () -> T): StateFlow<Load<T>> {
        loads[key]?.let { return it as StateFlow<Load<T>> }
        val flow = MutableStateFlow<Load<Any?>>(if (first == null) Load.Loading else Load.Ready(first))
        loads[key] = flow
        if (kept != null) viewModelScope.launch { io(kept)?.let { if (flow.value !is Load.Ready) flow.value = Load.Ready(it) } }
        read(key, flow, read)
        return flow as StateFlow<Load<T>>
    }

    /** Reads it again, showing what's there meanwhile. */
    fun <T> reload(key: String, read: () -> T): Job? = loads[key]?.let {
        if (it.value is Load.Failed) it.value = Load.Loading
        read(key, it, read)
    }

    private fun read(key: String, flow: MutableStateFlow<Load<Any?>>, read: () -> Any?) = viewModelScope.launch {
        flow.value = try {
            Load.Ready(io(read)).also { readAt[key] = SystemClock.elapsedRealtime() }
        } catch (e: IOException) {
            note(e)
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

    /** The ones from last time at once, then Plex's as they are now. */
    val playlists: StateFlow<Load<List<Playlist>>> get() = load("playlists", if ("playlists" in loads) null else parts.playlists.saved()?.let(::withDrafts), read = ::readPlaylists)
    fun reloadPlaylists() = reload("playlists", ::readPlaylists)

    /** Why the playlists are the ones from last time, when Plex didn't send them: to go before "this is your list from last time". */
    var playlistsOld by mutableStateOf("")
        private set

    private fun withDrafts(all: List<Playlist>) = parts.kept.drafts.map(Draft::playlist) + all

    private fun readPlaylists() = try {
        withDrafts(freshPlaylists()).also { playlistsOld = "" }
    } catch (e: IOException) {
        val old = parts.playlists.saved()
        playlistsOld = if (old == null) "" else if (e is NoServerException) "Plex can't be reached" else "Plex didn't send your playlists"
        withDrafts(old ?: throw e).also { note(e) }
    }

    /** Every song: the ones from last time as soon as they're read from this device, then Plex's as they are now. */
    val songs: StateFlow<Load<List<Track>>> get() = load("songs", kept = parts.library::savedSongs) { readSongs() }
    fun reloadSongs() = reload("songs") { readSongs(refresh = true) }

    /** Why the songs are the ones from last time, when Plex didn't send them. */
    private var songsOld by mutableStateOf("")

    /** Said where they're shown, when they are. */
    val songsNote get() = if (songsOld.isEmpty()) "" else "$songsOld: these are your songs from last time.${if (downloads.value.saved.isEmpty()) "" else " Downloaded ones still play."}"

    /** A page with them opens: asked for again, when they couldn't be had the last time. */
    fun retrySongs() {
        if (songsOld.isNotEmpty()) reloadSongs()
    }

    private fun readSongs(refresh: Boolean = false) = try {
        parts.library.songs(refresh).also { songsOld = "" }
    } catch (e: IOException) {
        val old = parts.library.savedSongs()
        songsOld = if (old == null) "" else if (e is NoServerException) "Plex can't be reached" else "Plex didn't send the songs"
        (old ?: throw e).also { note(e) }
    }

    /** Downloaded playlists that have changed are downloaded again. */
    private fun freshPlaylists() = parts.playlists.all().also {
        parts.downloads.follow(it)
        val auto = parts.kept.auto
        if (auto.on) for (key in parts.kept.favourites.pl) {
            val p = it.find { p -> p.key == key && p.songs > 0 }
            if (p != null && parts.downloads.state.items.none { d -> d.kind == DownloadKind.PLAYLIST && d.key == key }) parts.downloads.want(playlistDownload(p).copy(mp3 = auto.quality == "mp3"))
        }
        parts.downloader.go()
    }

    /** The server's address when it was last told, or picked. */
    private var reached = parts.settings.plex.base

    /** Says so when the server is reached another way than before. */
    private fun tellAddress() {
        val plex = parts.settings.plex
        val before = reached
        reached = plex.base
        if (before.isEmpty() || plex.base.isEmpty() || plex.base == before) return
        when {
            plex.serverVia == "home" -> "Back on your Plex server's home address: songs play the original files.".let {
                // A converted song can switch to its own file.
                if (player.state.value.conversion?.needed == true) say(it, "Play original", player::original) else say(it)
            }
            plex.serverVia == "relay" -> say("Away from home: reaching your Plex server through Plex's relay, so songs play as Plex's MP3 conversion.", "Details") { openMain(Page.Plex) }
            remoteOnly -> say("Using your Plex server's remote address.")
            else -> say("Away from home: reaching your Plex server from outside.")
        }
    }

    /** While the app is on the screen: looks for a better address of the server when it comes back to the front, and as the phone changes networks. */
    suspend fun watchNetwork() {
        val network = getApplication<Application>().getSystemService(ConnectivityManager::class.java)
        callbackFlow {
            val on = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(n: Network) {
                    trySend(Unit)
                }

                override fun onLost(n: Network) {
                    trySend(Unit)
                }
            }
            network.registerDefaultNetworkCallback(on)
            awaitClose { network.unregisterNetworkCallback(on) }
        }.collectLatest {
            delay(2500)
            if (setup != Setup.DONE) return@collectLatest
            try {
                io { if (!parts.plex.preferBest()) parts.plex.version() }
                if (playlistsOld.isNotEmpty()) reloadPlaylists()
                retrySongs()
            } catch (e: IOException) {
                // (offline: the next network is looked at again)
            }
            tellAddress()
        }
    }

    private val explained = HashSet<String>()

    /** Why Plex's MP3 plays and not the song's own file, once for each reason. (The signal path says it any time.) */
    fun sayWhy(c: Conversion) {
        if (!c.needed) return
        val relay = parts.settings.plex.serverVia == "relay"
        if (!explained.add(if (relay) "relay" else c.why)) return
        if (relay) {
            val kept = !remoteOnly && !homeNetworkAllowed()
            val more = if (kept) " Android is keeping it off your home network: allow local network access." else if (remoteOnly) " Your server's remote address isn't answering: check Remote Access in Plex." else " At home it switches to the home address once that answers."
            say("Playing Plex's MP3 conversion: Plexora is reaching your server through Plex's relay, which won't send the original files.$more", if (kept) "Allow" else "Details") { if (kept) homeNetworkFor = "" else { playerOpen = false; openMain(Page.Plex) } }
        } else say("Playing Plex's MP3 conversion: the original file couldn't be played.${if (c.why.isEmpty()) "" else " ${c.why.trimEnd('.')}."}")
    }

    /** The library is read again because it was asked for: how that goes is shown, and what came of it is said. */
    var reading by mutableStateOf(false)
        internal set
    private var refresh: Job? = null

    fun stopReading() {
        refresh?.cancel()
        say("Stopped refreshing.")
    }

    /** The albums kept from last time at once, then Plex's as they are now. [asked]: by a tap, not by the app itself. */
    fun refreshLibrary(asked: Boolean = true) {
        if (asked) reading = true
        if (refreshing) return
        refreshing = true
        refresh = viewModelScope.launch {
            try {
                if (_albums.value !is Load.Ready) {
                    io { parts.library.savedAlbums() }?.let { _albums.value = Load.Ready(it) } ?: run { _albums.value = Load.Loading }
                }
                io { parts.plex.preferBest() }
                tellAddress()
                val old = (_albums.value as? Load.Ready)?.value?.mapTo(HashSet()) { it.key }
                val now = io { parts.library.refreshAlbums() }
                _albums.value = Load.Ready(now)
                offline = false
                if (reading) {
                    val new = if (old == null) 0 else now.count { it.key !in old }
                    val gone = if (old == null) 0 else old.size - (now.size - new)
                    say("Library refreshed: ${if (now.size == 1) "1 album" else "%,d albums".format(now.size)}${if (new > 0) ", $new new" else ""}${if (gone > 0) ", $gone gone" else ""}.")
                }
                if (mixes.value is Load.Failed) reload("mixes/${LocalDate.now()}", ::readMixes)
                checkWishes()
            } catch (e: IOException) {
                offline = true
                val m = e.message.orEmpty()
                if (_albums.value is Load.Ready) say(m) else _albums.value = Load.Failed(m)
            } finally {
                refreshing = false
                reading = false
            }
        }
        reloadPlaylists()
        reloadSongs()
    }

    val duplicates = DuplicatesModel(this)

    /** Songs were deleted from the library: they leave the queue, except the one playing, and the lists are read again. */
    internal fun songsDeleted(keys: Set<String>) {
        val queue = player.state.value.queue
        for (item in queue.items) if (item.track.key in keys && item.id != queue.current?.id) player.remove(item.id)
        forget { it.startsWith("album/") || it.startsWith("artist/") || it.startsWith("playlist/") }
        refreshLibrary(asked = false)
    }

    /** The library couldn't be read the last time. */
    private var offline = false

    // ---------- downloads ----------

    val downloads get() = parts.downloader.state

    /** What to download, while it's asked how. */
    var downloading by mutableStateOf<Download?>(null)

    fun download(d: Download) = act {
        io { parts.downloads.want(d) }
        say("Downloading \"${d.title}\". It goes on with the screen off, or in another app.")
        parts.downloader.go()
    }

    fun stopDownload(d: Download) = act { io { parts.downloads.stop(d.id) } }

    fun removeDownload(d: Download) = act {
        io { parts.downloads.remove(d.id) }
        say("Removed the download of \"${d.title}\": it streams again.")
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

    private fun say(text: String) = say(text, null)

    /** Something in the setup was chosen: on to the next step. */
    fun setupChanged() {
        reached = parts.settings.plex.base
        val before = setup
        setup = whereSetupIs()
        parts.downloader.go()
        if (setup == Setup.DONE && before != Setup.DONE) {
            forget()
            player.serverChanged()
            _albums.value = Load.Loading
            openMain(Page.Home)
            refreshLibrary(asked = false)
        }
    }

    /** Back to choosing the server (and library) or, from there, to an earlier step. */
    fun setUpAgain(step: Setup) {
        setup = step
    }

    fun signOut() {
        together.stop()
        together.leave("")
        invites = emptyList()
        listening = emptyList()
        parts.controlled.stop()
        player.castHome(play = false)
        player.play(emptyList())
        act {
            io {
                parts.settings.signOut()
                parts.playlists.forget()
                parts.library.forgetSongs()
                parts.old.forget()
            }
            forget()
            _albums.value = Load.Loading
            setupChanged()
        }
    }

    // ---------- playing, rating and playlists ----------

    /** Plays the songs [read] gives. */
    fun playFrom(shuffle: Boolean = false, from: String = "", read: () -> List<Track>) = act {
        val list = io(read)
        if (list.isEmpty()) say("There are no songs to play.") else player.play(list, if (shuffle) null else 0, shuffle, from = from)
    }

    private var likeJob: Job? = null

    /** A whole queue of songs that sound like this one, after it. */
    fun playLike(t: Track) {
        likeJob?.cancel()
        say("Finding songs like “${t.title}”…")
        likeJob = act {
            val found = io { parts.songsLike.of(t.key) }
            val n = found.songs.size - 1
            if (n == 0) return@act say("Plex found no songs like “${t.title}”.")
            player.playOnFrom(found.songs)
            val songs = if (n == 1) "1 song" else "$n songs"
            say(if (found.alike) "Playing “${t.title}”, then $songs like it." else "Plex hasn't analysed how “${t.title}” sounds, so the $songs after it share its artist or genre.")
        }
    }

    fun queueNext(tracks: List<Track>) {
        player.addNext(tracks)
        say("Playing next: ${if (tracks.size == 1) tracks[0].title else "${"%,d".format(tracks.size)} tracks"}")
    }

    fun queueLast(tracks: List<Track>) {
        player.addLast(tracks)
        say("Added ${if (tracks.size == 1) "\"${tracks[0].title}\"" else "${"%,d".format(tracks.size)} tracks"} to the queue.")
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

    /**
     * What songs that mix well are looked for: the songs they're to go after, the playlist they can be
     * put [into], and the songs that are there already.
     */
    class MixSearch(val seeds: List<Track>, val into: Playlist? = null, val not: Set<String> = emptySet())

    var mixSearch by mutableStateOf<MixSearch?>(null)

    /** Looks for songs that mix well with one, or with all of a playlist's. [on]: the playlist it's in. */
    fun findMixing(seeds: List<Track>, on: Playlist? = null) {
        val there = on?.let { (playlistTracks(it.key).value as? Load.Ready)?.value }.orEmpty()
        mixSearch = MixSearch(seeds.distinctBy { it.key }, on?.takeIf { p -> !p.smart && there.all { it.playlistItemId.isNotEmpty() } }, there.mapTo(HashSet()) { it.key })
    }

    /** Puts [t] in the playlist just after the song [to]. */
    suspend fun addAfter(p: Playlist, t: Track, to: String): Boolean = try {
        moves.withLock { io { parts.playlists.addAfter(p.key, t.key, to) } }
        playlistChanged(p.key)
        true
    } catch (e: IOException) {
        say(e.message.orEmpty())
        false
    }

    /** A new playlist whose songs are mixed into each other. */
    fun createMix(title: String, tracks: List<Track>) = act {
        val key = io { parts.playlists.create(title, tracks.map { it.key }) }
        mix(mixed.switched(key, true))
        say("Saved \"${title.trim()}\" as a playlist.")
        reloadPlaylists()
    }

    /** Whether a song is being picked to build a playlist from, the song, and the building itself (SongBySong). */
    var buildPick by mutableStateOf(false)
    var buildFrom by mutableStateOf<Track?>(null)
    var building by mutableStateOf<SongBySong?>(null)

    /** Starts [building] one, after the end of one that's still going in the player bar. */
    fun build(seed: Track, title: String, to: Playlist? = null, have: List<Track> = emptyList()) {
        building?.finish(done = false)
        building = SongBySong(this, seed, title, to, have)
    }

    /** The songs waiting for a playlist to be picked, while that's asked. */
    var adding by mutableStateOf<List<Track>?>(null)

    /** What "Already in this playlist" is about, while that shows. */
    var already by mutableStateOf<AlreadyThere?>(null)

    fun addTo(p: Playlist, tracks: List<Track>) = act {
        val n = drafting.withLock {
            val d = parts.kept.drafts.find { it.key == p.key }
            if (d == null) io { parts.playlists.add(made[p.key] ?: p.key, tracks.map { it.key }) } else begin(d, tracks)
        }
        val had = tracks.size - n
        when {
            n == 0 && tracks.size == 1 -> already = tracks[0].let { AlreadyThere(p.title, it.title, it.artist, it.thumb) }
            n == 0 -> say("All ${"%,d".format(tracks.size)} songs are already in ${p.title}.")
            tracks.size == 1 -> say("Added \"${tracks[0].title}\" to ${p.title}.")
            else -> say("Added ${"%,d".format(n)} ${if (n == 1) "song" else "songs"} to ${p.title}." + if (had == 0) "" else " ${"%,d".format(had)} ${if (had == 1) "was" else "were"} already in it.")
        }
        playlistChanged(made[p.key] ?: p.key)
    }

    private val drafting = Mutex()

    /** The keys new playlists got in Plex with their first songs. */
    private val made = ConcurrentHashMap<String, String>()

    /** Makes a new playlist in Plex with its first songs; what knew it by its old key gets the new one. */
    private suspend fun begin(d: Draft, tracks: List<Track>): Int {
        val songs = tracks.map { it.key }.distinct()
        val key = io { parts.playlists.create(d.title, songs) }
        made[d.key] = key
        keepDrafts(parts.kept.drafts.filter { it.key != d.key })
        if (d.key in favourites.pl) keepFavourites(favourites.copy(pl = favourites.pl.map { if (it == d.key) key else it }))
        if (pins.any { it.id == d.key }) keepPins(pins.map { if (it.id == d.key) it.copy(id = key) else it })
        changePages { if ((it as? Page.PlaylistPage)?.playlist?.key == d.key) Page.PlaylistPage(it.playlist.copy(key = key, songs = songs.size)) else it }
        if (d.summary.isNotEmpty()) io { parts.playlists.describe(key, d.summary) }
        return songs.size
    }

    private suspend fun keepDrafts(list: List<Draft>) = withContext(keeper) { parts.kept.keep(drafts = list) }

    private fun changeDraft(p: Playlist, change: (Draft) -> Draft?) = act {
        keepDrafts(parts.kept.drafts.mapNotNull { if (it.key == p.key) change(it) else it })
        reloadPlaylists()
    }

    /** A new playlist with only a name: it opens empty, for songs to be added. */
    fun newPlaylist(title: String) = act {
        val d = Draft("new-${System.currentTimeMillis()}", title.trim())
        keepDrafts(listOf(d) + parts.kept.drafts)
        reloadPlaylists()
        open(Page.PlaylistPage(d.playlist()))
    }

    private fun songsOf(key: String) = if (key.startsWith("new-")) emptyList() else parts.playlists.tracks(key)

    fun createPlaylist(title: String, tracks: List<Track>) = act {
        io { parts.playlists.create(title, tracks.map { it.key }) }
        say("Made the playlist \"${title.trim()}\" with ${if (tracks.size == 1) "\"${tracks[0].title}\"" else "${"%,d".format(tracks.size)} songs"} in it.")
        reloadPlaylists()
    }

    fun playlistTracks(key: String) = load("playlist/$key", kept(DownloadKind.PLAYLIST, key)) { songsOf(key) }

    fun playlistChanged(key: String) {
        reload("playlist/$key") { songsOf(key) }
        reloadPlaylists()
    }

    /** The playlists whose songs are mixed into each other, and how. */
    var mixed by mutableStateOf(parts.mixed.lists)
        private set

    fun mix(lists: MixedLists) {
        mixed = lists
        player.mixing(lists)
    }

    /** The order each playlist is listed in, while the app is open. */
    val sorts = mutableStateMapOf<String, PlaylistSort>()

    /** Takes songs of the playlist's [list] out of it. */
    fun removeFrom(p: Playlist, list: List<Track>, songs: List<Track>) = act {
        val out = songs.mapTo(HashSet()) { it.playlistItemId }
        show("playlist/${p.key}", list.filter { it.playlistItemId !in out })
        val gone = try {
            io { parts.playlists.remove(p.key, songs) }
        } finally {
            playlistChanged(p.key)
        }
        val what = if (gone.size == 1) "\"${gone[0].title}\"" else "${gone.size} songs"
        say(if (gone.size < songs.size) "Plex removed only ${gone.size} of the ${songs.size} songs. Try the rest again." else "Removed $what from ${p.title}.") {
            act {
                try {
                    io { parts.playlists.putBack(p.key, list, gone) }
                } finally {
                    playlistChanged(p.key)
                }
            }
        }
    }

    /** Changes to a playlist's order go to Plex one after the other. */
    private val moves = Mutex()

    /** The song at [at] of the playlist's new order [list] was moved there. */
    fun moved(p: Playlist, list: List<Track>, at: Int) {
        show("playlist/${p.key}", list)
        act {
            moves.withLock {
                try {
                    io { parts.playlists.move(p.key, list[at].playlistItemId, list.getOrNull(at - 1)?.playlistItemId) }
                } catch (e: IOException) {
                    playlistChanged(p.key)
                    throw e
                }
            }
            reloadPlaylists()
        }
    }

    fun describe(p: Playlist, text: String) = act {
        if (p.isDraft) changeDraft(p) { it.copy(summary = text.trim()) } else io { parts.playlists.describe(p.key, text) }
        changePage(p.copy(summary = text.trim()))
        reloadPlaylists()
    }

    /** The playlist's page, if it's open, with what has changed. */
    private fun changePage(p: Playlist) {
        changePages { if ((it as? Page.PlaylistPage)?.playlist?.key == p.key) Page.PlaylistPage(p) else it }
    }

    /** [t]'s album, from it on. */
    fun playAlbumFrom(t: Track, all: List<Track>) {
        val album = if (t.albumKey.isEmpty()) listOf(t) else all.filter { it.albumKey == t.albumKey }.sortedWith(compareBy({ it.disc }, { it.track }))
        player.play(album, album.indexOf(t).coerceAtLeast(0))
    }

    /** Whether the rules of a new smart playlist are being set. */
    var smartNew by mutableStateOf(false)

    fun createSmart(title: String, rules: SmartRules) = act {
        val key = io { parts.playlists.createSmart(title, rules) }
        val made = io { parts.playlists.all() }.find { it.key == key }
        reloadPlaylists()
        smartNew = false
        say("Made the smart playlist \"$title\".")
        if (made != null) open(Page.PlaylistPage(made))
    }

    /** The smart playlist whose rules are being changed, and the ones it has. */
    var smartEdit by mutableStateOf<Pair<Playlist, SmartRules>?>(null)

    fun editRules(p: Playlist) = act { smartEdit = p to io { parts.playlists.smartRules(p.key) } }

    fun changeSmart(p: Playlist, title: String, rules: SmartRules) = act {
        io { parts.playlists.changeSmart(p.key, rules) }
        if (title != p.title) {
            io { parts.playlists.rename(p.key, title) }
            changePage(p.copy(title = title))
        }
        playlistChanged(p.key)
        smartEdit = null
        say("Changed the rules of \"$title\".")
    }

    // ---------- pictures ----------

    /** What's getting another cover or photo, while one is picked. */
    var artOf by mutableStateOf<ArtOf?>(null)

    /** Whether a new picture is on its way to Plex. */
    var changingArt by mutableStateOf(false)
        private set

    /** [change] gives Plex the picture and returns its path there. */
    fun changeArt(of: ArtOf, change: () -> String) {
        if (changingArt) return
        changingArt = true
        act {
            try {
                val thumb = io(change)
                artChanged(of, thumb)
                if (artOf == of) artOf = null
                say(if (of.kind == ArtKind.ARTIST) "Photo changed." else "Cover changed.")
            } finally {
                changingArt = false
            }
        }
    }

    private suspend fun artChanged(of: ArtOf, thumb: String) {
        forget { it == "art/${of.key}" }
        when (of.kind) {
            ArtKind.ALBUM -> {
                io { parts.library.coverChanged(of.key, thumb) }?.let { _albums.value = Load.Ready(it) }
                changePages { p -> if (p is Page.AlbumPage && p.album.key == of.key) Page.AlbumPage(p.album.copy(thumb = thumb)) else p }
                forget { it == "album/${of.key}" || it == "songs" || it.startsWith("artist/") || it.startsWith("playlist/") }
            }
            ArtKind.ARTIST -> forget { it == "artist/${of.key}" }
            ArtKind.PLAYLIST -> {
                pages.firstNotNullOfOrNull { (it as? Page.PlaylistPage)?.playlist?.takeIf { p -> p.key == of.key } }?.let { changePage(it.copy(thumb = thumb)) }
                reloadPlaylists()
            }
        }
    }

    // ---------- mixes and what was played ----------

    val mixes: StateFlow<Load<List<Mix>>> get() = load("mixes/${LocalDate.now()}", read = ::readMixes)
    private fun readMixes() = parts.mixes.of(LocalDate.now().toEpochDay())

    fun newMixes() = act {
        reload("mixes/${LocalDate.now()}") { parts.mixes.of(LocalDate.now().toEpochDay(), anew = true) }?.join()
        if (mixes.value is Load.Ready) say("New mixes are ready.")
    }

    fun clearHeard() {
        val was = player.heard.value
        player.replaceHeard(emptyList())
        say("History cleared.") { player.replaceHeard(was) }
    }

    // ---------- new from the favourite artists ----------

    /** Whether Deezer may be asked. */
    var newMusicOn by mutableStateOf(parts.settings.newMusic)
        private set

    /** What's out by the favourite artists that isn't in the library (null: not looked yet). */
    var newAlbums by mutableStateOf<NewAlbums?>(null)
        private set
    private var findingNew: Job? = null

    /** Shows what's known of it, and asks for the rest when it's time. Only Home's section calls this, while it's shown. */
    fun findNewAlbums() {
        if (!newMusicOn || favourites.ar.isEmpty() || findingNew?.isActive == true) return
        findingNew = viewModelScope.launch {
            do {
                val artists = favourites.ar
                newAlbums = try {
                    val known = io { parts.newMusic.by(artists, look = false) }
                    if (known.due && known.albums.isNotEmpty()) newAlbums = known
                    if (known.due) io { parts.newMusic.by(artists, look = true) } else known
                } catch (e: IOException) {
                    (newAlbums ?: NewAlbums()).copy(error = e.message.orEmpty())
                }
            } while (newMusicOn && favourites.ar.isNotEmpty() && artists != favourites.ar)
            if (!newMusicOn) newAlbums = null
        }
    }

    /** Turns it on or off, its section on Home with it. Off, what was found is forgotten. */
    fun showNewMusic(on: Boolean) = act {
        io { parts.settings.setNewMusic(on) }
        newMusicOn = on
        newAlbums = null
        customize { l -> l.copy(home = l.home.map { if (it.id == "newMusic") it.copy(on = on) else it }) }
        if (!on) io { parts.newMusic.by(emptyList(), look = false) }
    }

    // ---------- links and the Wishlist ----------

    /** The song or album being shared, while it's picked where. */
    var sharing by mutableStateOf<Sharing?>(null)

    fun share(t: Track) {
        sharing = Sharing(t.music(), Gift(t.title, one = true) { listOf(t.key) })
    }

    fun share(a: Album) {
        sharing = Sharing(a.music(), Gift(a.title, one = false) { parts.library.albumTracks(a.key).map { it.key } })
    }

    /** The service at the top of the list. */
    var shareFirst by mutableStateOf(prefs.getString("share_first", null)?.let { n -> Service.entries.find { it.name == n } } ?: Service.SPOTIFY)
        private set

    fun shareFirst(s: Service) {
        shareFirst = s
        prefs.edit { putString("share_first", s.name) }
    }

    /** Its page on a service, looked up once. */
    fun pageOn(s: Service, m: Music): StateFlow<Load<String?>> = load("share/$s/${m.wishId}|${m.album}") { parts.links.find(s, m) }

    /** What another app shared to Plexora, while its music is shown. */
    var shared by mutableStateOf<String?>(null)
        private set

    fun openShared(text: String) {
        playerOpen = false
        shared = text
    }

    fun closeShared() {
        shared?.let { t -> forget { it == "link/$t" } }
        shared = null
    }

    val wishes get() = parts.wishlist.state

    fun wish(items: List<Music>, quiet: Boolean = false) = act {
        val n = io { parts.wishlist.add(items) }
        if (!quiet && n > 0) say(if (n == 1) "\"${items[0].title}\" is on your Wishlist." else "${"%,d".format(n)} songs are on your Wishlist.", "See") { openMain(Page.Wishlist) }
        shareWishes()
    }

    fun unwish(ids: Set<String>, quiet: Boolean = false) = act {
        val off = io { parts.wishlist.remove(ids) }
        shareWishes()
        if (!quiet && off.isNotEmpty()) say(if (off.size == 1) "\"${off[0].title}\" is off your Wishlist." else "${off.size} are off your Wishlist.") {
            act {
                io { parts.wishlist.putBack(off) }
                shareWishes()
            }
        }
    }

    /** Looks for the wishes in the library, saying so when something has turned up. */
    fun checkWishes() {
        viewModelScope.launch {
            val new = try {
                io {
                    parts.wishlist.checkNews() + if (wishes.value.list.any { it.id !in parts.wishlist.owned.value }) parts.wishlist.check() else emptyList()
                }
            } catch (e: IOException) {
                return@launch // Plex isn't answering: next time
            }
            if (new.isEmpty() || page == Page.Wishlist) return@launch
            val one = new.singleOrNull()
            say(if (one != null) "\"${one.title}\" from your Wishlist is in your library now." else "${new.size} from your Wishlist are in your library now.", "See") { openMain(Page.Wishlist) }
        }
    }

    /** Brings the list and the other devices' together, when it's kept the same on all of them. */
    fun shareWishes(join: Boolean = false) {
        if (setup != Setup.DONE) return
        viewModelScope.launch {
            try {
                if (join && io { parts.wishlist.join() }) {
                    say("Your Wishlist is now the same here as on your other devices.", "See") { openMain(Page.Wishlist) }
                } else if (wishes.value.shared == true && !io { parts.wishlist.sync() }) {
                    say("Your Wishlist isn't shared between your devices any more: its playlist was deleted from Plex. The list stays here.")
                }
            } catch (e: IOException) {
                // (tried again at the next change, or when Plexora is next opened)
            }
        }
    }

    // ---------- the same setup on all devices ----------

    val sharedSetup get() = parts.setup.state

    /** The other devices share their setup: asked whether this one joins in. */
    var setupOffered by mutableStateOf(false)
        private set

    private fun setupHere() = DeviceSetup(look, visualColor, pins, favourites, albumColors, lyricShifts, mixed)

    /** What the other devices chose, put to use. */
    private fun useSetup(s: DeviceSetup) {
        if (s.look != look) customize { s.look }
        if (s.visualColor != visualColor) colorVisuals(s.visualColor)
        if (s.pins != pins) keepPins(s.pins)
        if (s.favourites != favourites) keepFavourites(s.favourites)
        if (s.colors != albumColors) keepAlbumColors(s.colors)
        if (s.shifts != lyricShifts) keepShifts(s.shifts)
        if (s.mixed != mixed) mix(s.mixed)
    }

    /** Keeps this device's setup the same as the others' from now on. */
    suspend fun shareSetup() {
        parts.setup.sync(create = true, ::setupHere, ::useSetup)
        setupOffered = false
    }

    /** Asked again at the next start. */
    fun laterSetup() {
        setupOffered = false
    }

    suspend fun unshareSetup(everywhere: Boolean) {
        parts.setup.unshare(everywhere)
        setupOffered = false
    }

    /** Brings this device's setup and the others' together, when it's shared. [soon]: not when that was just done. */
    fun matchSetup(soon: Boolean = false) {
        if (setup != Setup.DONE || sharedSetup.value.shared != true || soon && System.currentTimeMillis() - parts.setup.tried < 60_000) return
        viewModelScope.launch {
            try {
                if (parts.setup.sync(here = ::setupHere, use = ::useSetup) == SetupSync.Went.ENDED) {
                    say("Your setup isn't shared between your devices any more: its playlist was deleted from Plex. Everything stays as it is here.")
                }
            } catch (e: IOException) {
                // (tried again at the next change, or when Plexora is next opened)
            }
        }
    }

    /** At start: together with the others, or asks to join in when they share theirs. Colours would be replaced, so it asks. */
    private fun startSetup() {
        matchSetup()
        viewModelScope.launch {
            try {
                if (setup == Setup.DONE && parts.setup.offered()) setupOffered = true
            } catch (e: IOException) {
                // (the next time)
            }
        }
        viewModelScope.launch {
            snapshotFlow(::setupHere).conflate().collect {
                delay(2000) // (a colour being picked, say)
                if (parts.setup.changed(::setupHere)) matchSetup()
            }
        }
    }

    // ---------- friends ----------

    val together get() = parts.together
    val friends: StateFlow<Load<List<Friend>>> get() = load("friends", read = parts.friends::all)
    fun reloadFriends() = reload("friends", parts.friends::all)

    /** How the user's friends see who something is from. */
    val fromMe: StateFlow<Load<String>> get() = load("from me") { "From ${parts.friends.me()}" }

    /** What's being given to a friend, while it's picked whom. */
    var giving by mutableStateOf<Gift?>(null)

    fun give(g: Gift, to: Friend) = act {
        val title = io {
            val songs = g.songs()
            if (songs.isEmpty()) throw IOException("There are no songs to share.")
            val from = "From ${parts.friends.me()}"
            (if (g.one) from else "$from: ${g.title}").also { parts.friends.give(to.id, it, songs, append = g.one) }
        }
        say("Shared with ${to.name}: it's in their Plex as \"$title\".")
    }

    /** The listening sessions the user is invited to. */
    var invites by mutableStateOf<List<Invite>>(emptyList())
        private set

    /** What friends are playing from the server now, in any Plex app. */
    var listening by mutableStateOf<List<Listening>>(emptyList())
        private set

    private val told = HashSet<String>()

    /** While the app is on the screen: who's playing something, and new invites, each told once. */
    suspend fun watchFriends() {
        while (true) {
            if (setup == Setup.DONE) lookForFriends()
            delay(30_000)
        }
    }

    suspend fun lookForFriends() {
        fun <T> orNone(f: () -> List<T>) = try {
            f()
        } catch (e: IOException) {
            emptyList() // (offline, or not the server's owner)
        }
        listening = io { orNone(parts.friends::listening) }
        if (together.hosting != null || together.following != null) return
        invites = io { orNone(parts.friends::invites) }
        told.retainAll(invites.mapTo(HashSet()) { it.playlist })
        for (i in invites) if (told.add(i.playlist)) {
            val what = i.session.title.let { if (it.isEmpty()) "" else ": $it" }
            say("${i.session.host.ifEmpty { "A friend" }} is playing music$what. Listen along?", "Listen") { together.join(i) }
        }
    }

    fun invite(ids: List<String>) = act {
        val n = together.invite(ids)
        say(if (n < ids.size) "$n of ${ids.size} friends can listen along now. The others couldn't be reached." else "They can listen along now, in Plexora on their phone")
    }

    // ---------- Spotify ----------

    /** Waiting for the browser to come back from Spotify. */
    var connecting by mutableStateOf(false)
        private set
    var spotify by mutableStateOf(parts.settings.spotify)
        private set

    /** Connecting to Spotify is being explained; what to go on with once it's done. */
    var spotifySetup by mutableStateOf<(() -> Unit)?>(null)

    fun connectSpotify(clientId: String, open: (String) -> Unit) {
        if (connecting) return
        connecting = true
        viewModelScope.launch {
            try {
                if (io { parts.spotify.connect(clientId, { a -> viewModelScope.launch { open(a) } }, { connecting }) }) {
                    spotify = parts.settings.spotify
                    say("Connected to Spotify${spotify.userName.let { if (it.isEmpty()) "" else " as $it" }}.")
                    val next = spotifySetup
                    spotifySetup = null
                    next?.invoke()
                }
            } catch (e: IOException) {
                problem = e.message
            } finally {
                connecting = false
                spotify = parts.settings.spotify
            }
        }
    }

    fun stopConnecting() {
        connecting = false
    }

    fun disconnectSpotify() = act {
        io { parts.spotify.disconnect() }
        spotify = parts.settings.spotify
    }

    /** What went wrong, when it takes more than a line to say. */
    var problem by mutableStateOf<String?>(null)
    var copying by mutableStateOf<Copying?>(null)
        private set
    var copied by mutableStateOf<Copied?>(null)

    fun copyToSpotify(p: Playlist, songs: List<Track>) {
        if (copying != null) return
        if (!spotify.connected) {
            spotifySetup = { copyToSpotify(p, songs) }
            return
        }
        copying = Copying(p.title, 0, songs.size)
        viewModelScope.launch {
            try {
                copied = io { parts.spotify.copy(p.title, songs) { n -> copying?.also { copying = it.copy(done = n) } != null } }
                if (copied == null) say("Stopped. Nothing was added to Spotify.")
            } catch (e: IOException) {
                problem = e.message
            } finally {
                copying = null
            }
        }
    }

    fun stopCopying() {
        copying = null
    }

    // ---------- updates ----------

    /** A newer version, once it's been found. */
    var update by mutableStateOf<Release?>(null)
        private set

    /** This version's notes, while they're shown. */
    var news by mutableStateOf<String?>(null)

    private fun lookForUpdate() {
        viewModelScope.launch {
            try {
                news = io { parts.updates.news(fresh = setup == Setup.SIGN_IN) }
            } catch (e: IOException) {
                // (offline: the next time it's opened)
            }
            // (one that's downloaded is offered until it's installed, also when the app was closed for it)
            val waiting = io { parts.updates.waiting() }
            updateHere = waiting != null
            update = waiting
            try {
                io { parts.updates.lookDaily() }?.let { found(it) }
            } catch (e: IOException) {
                // (as above)
            }
        }
    }

    private suspend fun found(r: Release?) {
        updateHere = r != null && io { parts.updates.file(r) != null }
        update = r
    }

    /** How many percent of it are downloaded, while it is being. */
    var updateAt by mutableStateOf<Int?>(null)
        private set

    /** It's downloaded, and only has to be installed. */
    var updateHere by mutableStateOf(false)
        private set

    private val _installs = Channel<File>(Channel.CONFLATED)

    /** An update to ask Android to install. MainActivity does once it's on screen: Android shows nothing from an app that isn't. */
    val installs = _installs.receiveAsFlow()

    /** Downloads it, if it isn't yet, and has Android ask whether to install it. */
    fun installUpdate(r: Release) {
        if (updateAt != null) return
        updateAt = 0
        viewModelScope.launch {
            try {
                val file = io { parts.updates.fetch(r) { updateAt = it } }
                updateHere = true
                _installs.send(file)
            } catch (e: IOException) {
                note(e)
                say(e.message ?: "The update couldn't be downloaded.", "Use the browser") { openLink(getApplication(), r.download) }
            } finally {
                updateAt = null
            }
        }
    }

    fun lookForUpdateNow() = act {
        found(io { parts.updates.look() })
        if (update == null) say("This is the newest version.")
    }

    fun showNews() = act { news = io { parts.updates.notes() }.ifEmpty { "This version has no notes." } }

    fun rename(p: Playlist, title: String) = act {
        if (p.isDraft) changeDraft(p) { it.copy(title = title.trim()) } else io { parts.playlists.rename(p.key, title) }
        changePage(p.copy(title = title.trim()))
        reloadPlaylists()
    }

    fun delete(p: Playlist) = act {
        val kept = if (p.isDraft) {
            changeDraft(p) { null }
            null
        } else io {
            parts.deleted.delete(p.key).also { parts.downloads.remove("${DownloadKind.PLAYLIST}/${p.key}") }
        }
        changePages { if (it is Page.PlaylistPage && it.playlist.key == p.key) null else it }
        say("Deleted \"${p.title}\".", if (kept == null) null else ({ bringBack(kept) }))
        readDeleted()
        reloadPlaylists()
    }

    /** Playlists deleted here that can be brought back, the last first. */
    var deleted by mutableStateOf<List<DeletedPlaylist>>(emptyList())
        private set

    /** Whether they're listed. */
    var deletedOpen by mutableStateOf(false)

    /** The one that's being brought back. */
    var bringing by mutableStateOf("")
        private set

    private suspend fun readDeleted() {
        deleted = io { parts.deleted.all() }
    }

    fun refreshDeleted() = act { readDeleted() }

    /** Makes it again. Plex gives it another key: what's kept by key here (its ♥, its pin, how it's mixed) moves over to that one. */
    fun bringBack(d: DeletedPlaylist) {
        if (bringing.isNotEmpty()) return
        bringing = d.id
        act {
            try {
                val r = io { parts.deleted.bringBack(d.id) }
                if (pins.any { it.t == "playlist" && it.id == d.key }) keepPins(pins.map { if (it.t == "playlist" && it.id == d.key) it.copy(id = r.key) else it })
                if (d.key in favourites.pl) keepFavourites(favourites.renamed(d.key, r.key))
                if (d.key in mixed.lists) mix(mixed.renamed(d.key, r.key))
                deletedOpen = false
                val but = listOfNotNull(
                    if (r.missing == 0) null else "${if (r.missing == 1) "1 song isn't" else "${"%,d".format(r.missing)} songs aren't"} in your library any more",
                    if (r.cover) null else "Plex didn't take its cover",
                ).joinToString(", and ")
                say("\"${d.title}\" is back${if (but.isEmpty()) "" else ", but $but"}.", "Open") {
                    act { io { parts.playlists.all() }.find { it.key == r.key }?.let { open(Page.PlaylistPage(it)) } }
                }
                reloadPlaylists()
            } finally {
                bringing = ""
                readDeleted()
            }
        }
    }

    // Last, once everything above is there: some of it is used straight away.
    init {
        if (setup == Setup.DONE) refreshLibrary(asked = false)
        refreshDeleted()
        parts.controlled.start()
        player.onMessage = ::say
        viewModelScope.launch { player.state.map { it.conversion }.distinctUntilChanged().collect { if (it?.needed == true) sayWhy(it) } }
        viewModelScope.launch {
            var going = downloads.value.items.filter { it.pending }.map { it.id }
            downloads.collect { s ->
                for (d in s.items) if (!d.pending && d.id in going) {
                    say(if (d.error.isEmpty()) "\"${d.title}\" is downloaded: it plays without streaming, even with no connection." else "\"${d.title}\": some of it couldn't be downloaded (the rest plays offline). ${d.error}")
                }
                going = s.items.filter { it.pending }.map { it.id }
            }
        }
        together.onMessage = ::say
        if (setup == Setup.DONE) together.tidy()
        parts.downloader.go()
        shareWishes(join = true)
        startSetup()
        if (updating) lookForUpdate()
        if (movingIn) moveIn()
        parts.downloader.onNetwork = { if (offline && setup == Setup.DONE) refreshLibrary(asked = false) }
    }
}
