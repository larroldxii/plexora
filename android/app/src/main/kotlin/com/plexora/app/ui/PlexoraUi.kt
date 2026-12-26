package com.plexora.app.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import com.plexora.app.AppModel
import com.plexora.app.Load
import com.plexora.app.Page
import com.plexora.app.Setup
import com.plexora.app.mainPage
import com.plexora.core.ArtKind
import com.plexora.core.Look
import com.plexora.core.Shades
import kotlinx.coroutines.flow.collectLatest

/** A button of the bar along the bottom (or down the side of a wide screen). */
internal class Place(val id: String, val title: String, val icon: ImageVector, val about: String = "")

internal val places = listOf(
    Place("home", "Home", Icons.Home),
    Place("library", "Library", Icons.Album, "Albums, artists and songs"),
    Place("artists", "Artists", Icons.Artist),
    Place("tracks", "Songs", Icons.Tracks),
    Place("playlists", "Playlists", Icons.Playlist),
    Place("downloads", "Downloads", Icons.Download),
    Place("search", "Search", Icons.Search),
    Place("wishlist", "Wishlist", Icons.Bookmark),
    Place("friends", "Friends", Icons.People),
    Place("stats", "Stats", Icons.Chart),
    Place("settings", "Settings", Icons.Settings),
)

private fun AppModel.bar(): List<Place> = look.bar.filter { it.on }.mapNotNull { b -> places.find { it.id == b.id } }.take(Look.BAR_MAX)

/** Which of [bar] a page is under. */
private fun placeOf(page: Page, bar: List<Place>): Place? = bar.find { mainPage(it.id) == page } ?: if (page is Page.Library) bar.find { it.id == "library" } else null

@Composable
fun PlexoraUi(model: AppModel) = Shaded(remember(model.look) { Shades.page(model.look) }) {
    val playing by model.player.state.collectAsState()
    CompositionLocalProvider(LocalMenuStyle provides MenuStyle(model.look, playing.track?.thumb.orEmpty())) { Whole(model) }
}

@Composable
private fun Whole(model: AppModel) {
    StatusIcons(!model.playerOpen && LocalShades.current.light)
    val snack = remember { SnackbarHostState() }
    LaunchedEffect(Unit) {
        // (a new one takes the place of the last: waiting its turn, an Undo would come too late)
        model.messages.collectLatest {
            snack.currentSnackbarData?.dismiss()
            val has = it.button.isNotEmpty()
            val r = snack.showSnackbar(it.text, if (has) it.button else null, duration = if (has) SnackbarDuration.Long else SnackbarDuration.Short)
            if (r == SnackbarResult.ActionPerformed) it.run()
        }
    }
    Surface(Modifier.fillMaxSize(), color = Colors.bg) {
        Box {
            if (model.setup != Setup.DONE) SetupScreen(model) else Shell(model)
            SnackbarHost(snack, Modifier.align(Alignment.BottomCenter).windowInsetsPadding(WindowInsets.safeDrawing).padding(bottom = 130.dp))
        }
        model.adding?.let { AddToPlaylist(model, it) }
        model.downloading?.let { PickQuality(model, it) }
        model.sharing?.let { ShareSheet(model, it) { model.sharing = null } }
        if (model.casting) CastSheet(model) { model.casting = false }
        model.giving?.let { GiveSheet(model, it) }
        model.copying?.let { CopyingDialog(it, model::stopCopying) }
        model.copied?.let { CopiedDialog(model, it) }
        model.problem?.let { Problem(it) { model.problem = null } }
        if (model.setup == Setup.DONE) model.shared?.let { SharedSheet(model, it) }
        model.news?.let { WhatsNew(it) { model.news = null } }
    }
}

@Composable
private fun Shell(model: AppModel) {
    val focus = LocalFocusManager.current
    BackHandler(model.pages.size > 1 || model.playerOpen) { if (model.playerOpen) model.playerOpen = false else model.back() }
    LaunchedEffect(model.playerOpen) { if (model.playerOpen) focus.clearFocus() }
    val bar = model.bar()
    val place = model.pages.asReversed().firstNotNullOfOrNull { placeOf(it, bar) }
    val look = model.look
    val playing by model.player.state.collectAsState()
    val cover = if (look.glassTint == "off") null else playing.track?.let { coverColor(LocalContext.current, it.thumb).rgb }
    val dock = remember(look, cover) { Shades.bar(look, "dock", cover) }
    val below = remember(look, cover) { Shades.bar(look, "bar", cover) }
    @Composable
    fun Label(p: Place): (@Composable () -> Unit)? = if (look.barLabels) ({ Text(p.title, maxLines = 1) }) else null
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth >= 600.dp
        val sides = WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top)
        // (a banner runs up under the clock)
        val under = !wide && look.banner && model.page == Page.Home
        Column {
            Row(Modifier.weight(1f)) {
                if (wide) Shaded(below) {
                    NavigationRail(containerColor = if (look.colors["bar"] == null && cover == null) Color.Transparent else Colors.bg, windowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Start + WindowInsetsSides.Top)) {
                        for (p in bar) NavigationRailItem(p === place, { mainPage(p.id)?.let(model::openMain) }, { Icon(p.icon, p.title.takeIf { !look.barLabels }) }, label = Label(p))
                    }
                }
                Column(Modifier.weight(1f).windowInsetsPadding(if (wide) WindowInsets.safeDrawing.only(WindowInsetsSides.End + WindowInsetsSides.Top) else if (under) sides.only(WindowInsetsSides.Horizontal) else sides)) {
                    if (!under) TopBar(model, bar)
                    Box(Modifier.weight(1f)) { Pages(model) }
                }
            }
            TogetherBar(model)
            val bottom = WindowInsets.navigationBars.union(WindowInsets.ime)
            val typing = WindowInsets.ime.getBottom(androidx.compose.ui.platform.LocalDensity.current) > 0
            Shaded(dock) {
                val back = Modifier.background(Colors.bg)
                MiniPlayer(model, if (wide) back.windowInsetsPadding(bottom.only(WindowInsetsSides.Bottom)) else if (typing) back.windowInsetsPadding(WindowInsets.ime) else back)
            }
            if (!wide && !typing) Shaded(below) {
                NavigationBar(containerColor = Colors.bg) {
                    for (p in bar) NavigationBarItem(p === place, { mainPage(p.id)?.let(model::openMain) }, { Icon(p.icon, p.title.takeIf { !look.barLabels }) }, label = Label(p))
                }
            }
        }
        model.dragged?.let { (t, at) -> Dragged(model, t, at) }
        AnimatedVisibility(model.playerOpen, enter = slideInVertically { it }, exit = slideOutVertically { it }) {
            Shaded(remember(look) { Shades.player(look) }) { PlayerScreen(model) }
        }
    }
}

/** The clock and the icons beside it: dark over a light page, light over a dark one. */
@Composable
private fun StatusIcons(dark: Boolean) {
    val window = LocalActivity.current?.window ?: return
    androidx.compose.runtime.SideEffect {
        WindowCompat.getInsetsController(window, window.decorView).run {
            isAppearanceLightStatusBars = dark
            isAppearanceLightNavigationBars = dark
        }
    }
}

@Composable
private fun TopBar(model: AppModel, bar: List<Place>) = Row(Modifier.padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
    if (model.pages.size > 1 && placeOf(model.page, bar) == null) Action(Icons.Back, "Back", onClick = model::back)
    val title = when (val p = model.page) {
        Page.Home -> "Home"
        is Page.Library -> "Library"
        Page.Playlists -> "Playlists"
        Page.Downloads -> "Downloads"
        Page.Search -> "Search"
        Page.Settings -> "Settings"
        Page.Wishlist -> "Wishlist"
        Page.Friends -> "Friends"
        Page.Spotify -> "Spotify"
        Page.Sound -> "Sound"
        Page.Stats -> "Your stats"
        Page.Recap -> "Your year"
        Page.NewSmartPlaylist -> "New smart playlist"
        is Page.Browse -> browseTitle(p.field)
        is Page.BrowseAlbums -> p.what.name
        is Page.TopSongs -> when (p.by) { "most" -> "Most played"; "new" -> "New songs"; else -> "Top rated" }
        is Page.Customize -> customizeTitle(p.part)
        is Page.ArtworkPage -> if (p.kind == ArtKind.ARTIST) "Change photo" else "Change cover"
        is Page.AlbumPage, is Page.ArtistPage, is Page.PlaylistPage, is Page.MixPage -> ""
    }
    OneLine(title, Modifier.weight(1f).padding(12.dp), bold = true)
    if (model.page != Page.Settings) Action(Icons.Settings, "Settings", tint = Colors.text2) { model.open(Page.Settings) }
}

/** The page on top. The ones under it keep where they were scrolled to. */
@Composable
private fun Pages(model: AppModel) {
    val holder = rememberSaveableStateHolder()
    val page = model.page
    holder.SaveableStateProvider("${model.pages.size}/${id(page)}") {
        when (page) {
            Page.Home -> HomePage(model)
            is Page.Library -> LibraryPage(model, page.tab)
            Page.Playlists -> PlaylistsPage(model)
            Page.Downloads -> DownloadsPage(model)
            Page.Search -> SearchPage(model)
            Page.Settings -> SettingsPage(model)
            Page.Wishlist -> WishlistPage(model)
            Page.Friends -> FriendsPage(model)
            Page.Spotify -> SpotifyPage(model)
            Page.Sound -> SoundPage(model)
            Page.Stats -> StatsPage(model)
            Page.Recap -> RecapPage(model)
            Page.NewSmartPlaylist -> SmartPlaylistPage(model)
            is Page.Browse -> BrowsePage(model, page.field)
            is Page.BrowseAlbums -> BrowseAlbumsPage(model, page.what)
            is Page.TopSongs -> TopSongsPage(model, page.by)
            is Page.Customize -> CustomizePage(model, page.part)
            is Page.MixPage -> MixPageView(model, page.mix)
            is Page.ArtworkPage -> ArtworkPageView(model, page)
            is Page.AlbumPage -> AlbumPageView(model, page.album)
            is Page.ArtistPage -> ArtistPageView(model, page)
            is Page.PlaylistPage -> PlaylistPageView(model, page.playlist)
        }
    }
}

private fun id(p: Page): String = when (p) {
    is Page.AlbumPage -> "album/${p.album.key}"
    is Page.ArtistPage -> "artist/${p.key}"
    is Page.PlaylistPage -> "playlist/${p.playlist.key}"
    is Page.Library -> "library/${p.tab}"
    is Page.MixPage -> "mix/${p.mix.title}"
    is Page.ArtworkPage -> "artwork/${p.key}"
    else -> p.toString()
}

@Composable
private fun AddToPlaylist(model: AppModel, tracks: List<com.plexora.core.Track>) {
    val playlists by model.playlists.collectAsState()
    var naming by remember { mutableStateOf(false) }
    val close = { model.adding = null }
    if (naming) {
        NameDialog("New playlist", "", "Create", close) { model.createPlaylist(it, tracks) }
        return
    }
    val mine = (playlists as? Load.Ready)?.value.orEmpty().filter { !it.smart }
    Menu(
        "Add to playlist", if (tracks.size == 1) tracks[0].title else count(tracks.size, "song"),
        listOf(MenuItem(Icons.Plus, "New playlist") { naming = true; model.adding = tracks }) +
            mine.map { p -> MenuItem(Icons.Playlist, p.title) { model.addTo(p, tracks) } },
        close, own = model.look.popPl,
    )
}
