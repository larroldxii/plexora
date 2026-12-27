package com.plexora.app.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.BoxWithConstraintsScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import com.plexora.app.AppModel
import com.plexora.app.LibraryTab
import com.plexora.app.Load
import com.plexora.app.Page
import com.plexora.app.Setup
import com.plexora.app.mainPage
import com.plexora.core.ArtKind
import com.plexora.core.Look
import com.plexora.core.Shades
import kotlinx.coroutines.flow.collectLatest

/** A button of the bottom bar (BAR_ITEMS in ui/js/02-shell.js). */
internal class Place(val id: String, val title: String, val icon: ImageVector, val about: String = "")

internal val places = listOf(
    Place("home", "Home", Icons.Home),
    Place("library", "Library", Icons.Library, "Genres, years, moods, downloads..."),
    Place("albums", "Albums", Icons.Album),
    Place("artists", "Artists", Icons.Artist),
    Place("tracks", "Tracks", Icons.Tracks),
    Place("playlists", "Playlists", Icons.Playlist),
    Place("downloads", "Downloads", Icons.Download, "Playlists kept on this device"),
    Place("search", "Search", Icons.Search),
    Place("wishlist", "Wishlist", Icons.Bookmark, "Music saved for later"),
    Place("friends", "Friends", Icons.People, "Sharing and listening together"),
    Place("stats", "Stats", Icons.Chart, "And the year's recap"),
    Place("nowplaying", "Playing", Icons.Queue, "The full-screen player"),
    Place("plex", "Plex", Icons.Plex),
    Place("customize", "Customize", Icons.Palette),
    Place("settings", "Settings", Icons.Settings),
    Place("menu", "Menu", Icons.Menu, "Everything in the side menu"),
)

/** The bar's buttons. Menu is one unless Settings or Customize is, so that the rest is never out of reach. */
private fun Look.places(): List<Place> = if (navStyle != "bar") emptyList() else bar.filter { it.on }.mapNotNull { b -> places.find { it.id == b.id } }.let { l ->
    if (l.isEmpty() || l.any { it.id in listOf("menu", "settings", "customize") }) l else l + places.last()
}

/** Whether a page is under a button: an album, artist or playlist lights that of the page it's from. */
private fun lit(id: String, page: Page, downloads: Boolean): Boolean = when (page) {
    is Page.AlbumPage -> id == "albums"
    is Page.ArtistPage -> id == "artists"
    is Page.PlaylistPage -> id == "playlists"
    is Page.Settings, is Page.Sound, is Page.Spotify -> id == "settings"
    is Page.Customize -> id == "customize"
    Page.Downloads -> id == if (downloads) "downloads" else "library"
    is Page.Browse, is Page.BrowseAlbums, is Page.TopSongs -> id == "library"
    else -> mainPage(id) == page
}

@Composable
fun PlexoraUi(model: AppModel) = Shaded(remember(model.look) { Shades.page(model.look) }) {
    val playing by model.player.state.collectAsState()
    CompositionLocalProvider(LocalMenuStyle provides MenuStyle(model.look, playing.track?.thumb.orEmpty())) { Whole(model) }
}

@Composable
private fun Whole(model: AppModel) {
    StatusIcons(!model.playerOpen && LocalShades.current.light)
    Surface(Modifier.fillMaxSize(), color = Colors.bg) {
        if (model.setup != Setup.DONE) Box {
            SetupScreen(model)
            Toasts(model, Modifier.align(Alignment.BottomCenter).windowInsetsPadding(WindowInsets.safeDrawing).padding(10.dp))
        } else Everything(model)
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
private fun Everything(model: AppModel) {
    val focus = LocalFocusManager.current
    val look = model.look
    BackHandler(model.canGoBack || model.playerOpen || model.menuOpen) { if (model.menuOpen) model.menuOpen = false else if (model.playerOpen) model.playerOpen = false else model.back() }
    LaunchedEffect(model.playerOpen, model.menuOpen) { if (model.playerOpen || model.menuOpen) focus.clearFocus() }
    val playing by model.player.state.collectAsState()
    val floats = look.navStyle == "bar"
    val glass = look.glass != "off"
    val cover = if (look.glassTint == "off") null else playing.track?.let { coverColor(LocalContext.current, it.thumb).rgb }
    val all = cover.takeIf { look.glassTint == "all" }
    val dock = remember(look, cover) { Shades.bar(look, "dock", cover) }
    val below = remember(look, all) { Shades.bar(look, "bar", all) }
    val sideShades = remember(look, all) { Shades.bar(look, "side", all) }
    val behind = rememberBehind()
    val density = LocalDensity.current
    val typing = WindowInsets.ime.getBottom(density) > 0
    val foot = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val bar = look.places()
    BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)).imePadding()) {
        val narrow = maxWidth <= 760.dp
        val docked = !narrow && !floats
        val screen = LocalWindowInfo.current.containerSize
        val shape = screen.width.toFloat() / screen.height.coerceAtLeast(1)
        // A Fold open on its side: the list a page was opened from stays beside it.
        model.roomBeside = shape in 0.8f..1.5f && with(density) { screen.height.toDp() } >= 521.dp
        val beside = model.stop.beside?.takeIf { model.roomBeside }
        val rail = when { beside == null -> 0.dp; beside is Page.Browse || beside == Page.Library(LibraryTab.BROWSE) -> maxWidth * 0.27f; else -> maxWidth * 0.38f }
        val page = model.page
        val mini = narrow || floats
        val shown = !typing && (playing.track != null || !mini)
        CompositionLocalProvider(
            LocalNarrow provides narrow,
            LocalShell provides Shell(toggle = !floats && narrow, named = floats && (page is Page.TopSongs || places.any { mainPage(it.id) == page }), cover = all, tinted = all != null),
        ) {
            Frame(
                FramePlan(glass, floats, if (docked) 248.dp else 0.dp, rail, if (typing) 0.dp else foot),
                side = { Shaded(sideShades) { SideMenu(model, Modifier.bar(look, "side", sideShades, all != null, behind, RectangleShape, false).edge(look).statusBarsPadding().padding(LocalBars.current)) } },
                rail = { if (beside != null) CompositionLocalProvider(LocalNarrow provides false) { Rail(model, beside) } },
                dock = {
                    Column {
                        TogetherBar(model)
                        if (shown) Shaded(dock) {
                            val round = if (floats) RoundedCornerShape(if (look.barShape == "soft") 16.dp else 100.dp) else RectangleShape
                            val top = if (floats) Color.Transparent else if (glass) Color.White.copy(alpha = if (look.glass == "clear") 0.22f else 0.1f) else Colors.line
                            Dock(
                                model, mini,
                                Modifier.then(if (floats) Modifier.shadow(14.dp, round) else Modifier).bar(look, "dock", dock, cover != null, behind, round, floats)
                                    .drawBehind { drawLine(top, Offset.Zero, Offset(size.width, 0f), 1.dp.toPx()) }.padding(bottom = if (floats) 0.dp else foot),
                            )
                        }
                    }
                },
                bar = {
                    if (bar.isNotEmpty() && !typing) Shaded(below) {
                        val round = RoundedCornerShape(if (look.barShape == "soft") 16.dp else 100.dp)
                        BottomBar(model, bar, Modifier.shadow(14.dp, round).bar(look, "bar", below, all != null, behind, round, true))
                    }
                },
            ) { Box(if (glass) Modifier.seenThrough(behind) else Modifier) { Pages(model) } }
            Drawer(model, !docked && model.menuOpen) { Shaded(sideShades) { SideMenu(model, Modifier.background(if (glass) Color.Black.copy(alpha = 0.86f) else Colors.bg).edge(look).safeDrawingPadding()) } }
        }
        model.dragged?.let { (t, at) -> Dragged(model, t, at) }
        AnimatedVisibility(model.playerOpen, enter = slideInVertically { it }, exit = slideOutVertically { it }) {
            Shaded(remember(look) { Shades.player(look) }) { PlayerScreen(model) }
        }
        val barHeight = if (!mini) 120.dp else (if (playing.track != null) 72.dp else 0.dp) + (if (bar.isNotEmpty()) 84.dp else 0.dp) + 12.dp
        Toasts(
            model,
            if (narrow) Modifier.align(if (model.playerOpen) Alignment.TopCenter else Alignment.BottomCenter).then(if (model.playerOpen) Modifier.statusBarsPadding().padding(top = 12.dp) else Modifier.padding(bottom = if (typing) 10.dp else barHeight + foot)).padding(horizontal = 10.dp)
            else Modifier.align(Alignment.TopEnd).statusBarsPadding().padding(16.dp),
        )
    }
}

/** The line down the menu's side. */
@Composable
private fun Modifier.edge(look: Look): Modifier {
    val c = if (look.glass == "off") if (look.navStyle == "bar") Colors.line else return this else Color.White.copy(alpha = if (look.glass == "clear") 0.16f else 0.08f)
    return drawBehind { drawLine(c, Offset(size.width, 0f), Offset(size.width, size.height), 1.dp.toPx()) }
}

/** The menu, slid in from the side over the page. */
@Composable
private fun BoxWithConstraintsScope.Drawer(model: AppModel, open: Boolean, menu: @Composable () -> Unit) {
    val wide = minOf(300.dp, maxWidth * 0.84f)
    AnimatedVisibility(open, enter = fadeIn(), exit = fadeOut()) {
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.6f)).clickable(remember { MutableInteractionSource() }, null, onClickLabel = "Close the menu") { model.menuOpen = false })
    }
    AnimatedVisibility(open, enter = slideInHorizontally(tween(220)) { -it }, exit = slideOutHorizontally(tween(220)) { -it }) {
        Box(Modifier.width(wide).fillMaxHeight().pointerInput(Unit) { detectHorizontalDragGestures { c, by -> if (by < -12) { c.consume(); model.menuOpen = false } } }) { menu() }
    }
}

/** The chosen pages as buttons, floating along the bottom (.navbar): an icon over its name, the page's own lit with a dot under it. */
@Composable
private fun BottomBar(model: AppModel, bar: List<Place>, modifier: Modifier) {
    val look = model.look
    val many = bar.size > 6
    val names = look.barLabels
    class Sizes(val min: Dp, val side: Dp, val top: Dp, val end: Dp, val gap: Dp, val icon: Dp, val text: Float)
    val z = when (look.barSize) {
        "s" -> if (names) Sizes(48.dp, 9.dp, 6.dp, 8.dp, 3.dp, 19.dp, 10f) else Sizes(0.dp, 11.dp, 9.dp, 11.dp, 0.dp, 19.dp, 10f)
        "l" -> if (names) Sizes(72.dp, 16.dp, 10.dp, 12.dp, 5.dp, 26.dp, 12.5f) else Sizes(0.dp, 18.dp, 13.dp, 15.dp, 0.dp, 26.dp, 12.5f)
        else -> if (names) Sizes(58.dp, 12.dp, 8.dp, 10.dp, 4.dp, 22.dp, 11f) else Sizes(0.dp, 14.dp, 11.dp, 13.dp, 0.dp, 22.dp, 11f)
    }
    val shape = RoundedCornerShape(if (look.barShape == "soft") 10.dp else 100.dp)
    val here = model.pages.asReversed()
    Row(modifier.horizontalScroll(rememberScrollState()).padding(6.dp), Arrangement.spacedBy(2.dp), Alignment.CenterVertically) {
        for (p in bar) {
            val on = here.first().let { lit(p.id, it, bar.any { b -> b.id == "downloads" }) }
            val ink = if (on) Colors.text else Colors.text.copy(alpha = if (look.glass == "clear") 0.8f else 0.65f)
            Box(
                Modifier.clip(shape).clickable(role = Role.Tab) {
                    when (p.id) {
                        "menu" -> model.menuOpen = true
                        "nowplaying" -> if (model.player.state.value.track != null) model.playerOpen = true else model.say("Nothing is playing yet.")
                        else -> mainPage(p.id)?.let(model::openMain)
                    }
                }.semantics { selected = on; if (!names) contentDescription = p.title },
                Alignment.BottomCenter,
            ) {
                Column(
                    Modifier.widthIn(min = if (many) 0.dp else z.min).padding(start = if (many) 7.dp else z.side, end = if (many) 7.dp else z.side, top = z.top, bottom = z.end),
                    Arrangement.spacedBy(z.gap), Alignment.CenterHorizontally,
                ) {
                    Icon(p.icon, null, Modifier.size(z.icon), ink)
                    if (names) Words(p.title, size = if (many) 10.5f else z.text, weight = 600, color = ink, lines = 1, line = 1.1f)
                }
                if (on) Box(Modifier.padding(bottom = 2.dp).size(4.dp).clip(CircleShape).background(ink))
            }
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

/** The page on top. The ones under it keep where they were scrolled to. */
@Composable
private fun Pages(model: AppModel) {
    val holder = rememberSaveableStateHolder()
    val stop = model.stop
    val page = stop.page
    holder.SaveableStateProvider(stop.n) {
        when (page) {
            Page.Home -> HomePage(model)
            is Page.Library -> LibraryPage(model, page.tab)
            Page.Playlists -> PlaylistsPage(model)
            Page.Downloads -> Plain(model, "Downloads", "Library") { DownloadsPage(model) }
            Page.Search -> SearchPage(model)
            Page.Settings -> Plain(model, "Settings") { SettingsPage(model) }
            Page.Plex -> Plain(model, "Plex") { SettingsPage(model) }
            Page.Wishlist -> Plain(model, "Wishlist") { WishlistPage(model) }
            Page.Friends -> Plain(model, "Friends") { FriendsPage(model) }
            Page.Spotify -> Plain(model, "Spotify", "Settings") { SpotifyPage(model) }
            Page.Sound -> Plain(model, "Sound", "Settings") { SoundPage(model) }
            Page.Stats -> Plain(model, "Your stats") { StatsPage(model) }
            Page.Recap -> Plain(model, "Your year", "Your stats") { RecapPage(model) }
            Page.NewSmartPlaylist -> Plain(model, "New smart playlist", "Playlists") { SmartPlaylistPage(model) }
            is Page.Browse -> BrowsePage(model, page.field)
            is Page.BrowseAlbums -> BrowseAlbumsPage(model, page.what)
            is Page.TopSongs -> TracksPage(model, page.by)
            is Page.Customize -> Plain(model, customizeTitle(page.part), if (page.part.isEmpty()) "" else "Customize") { CustomizePage(model, page.part) }
            is Page.MixPage -> Plain(model, page.mix.title, "Home") { MixPageView(model, page.mix) }
            is Page.ArtworkPage -> Plain(model, if (page.kind == ArtKind.ARTIST) "Change photo" else "Change cover", page.title) { ArtworkPageView(model, page) }
            is Page.AlbumPage -> Plain(model, page.album.title, page.album.artist) { AlbumPageView(model, page.album) }
            is Page.ArtistPage -> Plain(model, page.name, "Artists") { ArtistPageView(model, page) }
            is Page.PlaylistPage -> Plain(model, page.playlist.title, "Playlists") { PlaylistPageView(model, page.playlist) }
        }
    }
}

/** A page that keeps clear of the bars. */
@Composable
internal fun Plain(model: AppModel, title: String, parent: String = "", content: @Composable () -> Unit) = Paged(model, title, parent, back = parent.isNotEmpty()) {
    Box(Modifier.padding(LocalBars.current)) { CompositionLocalProvider(LocalBars provides PaddingValues(), content = content) }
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
