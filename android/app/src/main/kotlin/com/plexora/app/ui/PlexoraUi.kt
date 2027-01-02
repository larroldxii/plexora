package com.plexora.app.ui

import androidx.compose.foundation.border
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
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
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.round
import androidx.compose.ui.unit.toSize
import androidx.core.view.WindowCompat
import com.plexora.app.AppModel
import com.plexora.app.LibraryTab
import com.plexora.app.Load
import com.plexora.app.Page
import com.plexora.app.Setup
import com.plexora.app.Sharing
import com.plexora.app.mainPage
import com.plexora.core.Album
import com.plexora.core.Download
import com.plexora.core.Downloads
import com.plexora.core.Friends
import com.plexora.core.Library
import com.plexora.core.Look
import com.plexora.core.Music
import com.plexora.core.Playlist
import com.plexora.core.Playlists
import com.plexora.core.Shades
import com.plexora.core.Stats
import com.plexora.core.Track
import com.plexora.core.Wishlist
import com.plexora.core.with
import kotlinx.coroutines.flow.map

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
    is Page.Settings, Page.Equalizer -> id == "settings"
    is Page.Customize -> id == "customize"
    Page.Downloads -> id == if (downloads) "downloads" else "library"
    is Page.Browse, is Page.BrowseAlbums, is Page.TopSongs, Page.Duplicates -> id == "library"
    else -> mainPage(id) == page
}

@Composable
fun PlexoraUi(model: AppModel) = Shaded(remember(model.look) { Shades.page(model.look) }) {
    val playing by model.player.state.collectAsState()
    val touch = remember { Touch() }
    CompositionLocalProvider(LocalMenuStyle provides MenuStyle(model.look, playing.track?.thumb.orEmpty(), touch)) {
        Box(Modifier.pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.changedToDownIgnoreConsumed() }?.let { touch.at = it.position } } }) { Whole(model) }
    }
}

@Composable
private fun Whole(model: AppModel) {
    StatusIcons(!model.playerOpen && LocalShades.current.light)
    Surface(Modifier.fillMaxSize(), color = Colors.bg) {
        if (model.movingIn) return@Surface Column(Modifier.fillMaxSize(), Arrangement.Center, Alignment.CenterHorizontally) {
            Waiting()
            Words("Bringing over your looks, Wishlist and the rest…", color = Colors.text2)
        }
        if (model.setup != Setup.DONE) Box {
            SetupScreen(model)
            Toasts(model, Modifier.align(Alignment.BottomCenter).windowInsetsPadding(WindowInsets.safeDrawing).padding(10.dp))
        } else Everything(model)
        model.already?.let { x ->
            AlreadyIn(model, x) { model.already = null }
            Box(Modifier.fillMaxSize(), Alignment.BottomCenter) { AlreadyNote(model, x, Modifier.safeDrawingPadding().padding(bottom = if (model.playerOpen) 16.dp else if (model.look.navStyle == "bar") 164.dp else 120.dp)) { model.already = null } }
        }
        model.mixSearch?.let { f -> key(f) { MixFindSheet(model, f) { model.mixSearch = null } } }
        if (model.buildPick) AddSongs(model, "Pick a song to start from", { model.buildPick = false }, one = true) { model.buildFrom = it[0] }
        model.buildFrom?.let { t ->
            NameDialog(
                "Build a playlist song by song", "Songs like ${t.title}", "Start", { model.buildFrom = null },
                about = "“${t.title}” goes in first. Then songs like it play one at a time. Each one repeats until you add it or skip it.",
            ) { model.build(t, it.trim()) }
        }
        // (with the first song it goes on in the full-screen player)
        model.building?.let { if (!model.playerOpen && it.now == null) BuildWait(it) }
        model.adding?.let { AddToPlaylist(model, it) }
        model.artOf?.let { ArtPicker(model, it) { model.artOf = null } }
        if (model.smartNew) SmartRulesDialog(model) { model.smartNew = false }
        model.smartEdit?.let { (p, rules) -> SmartRulesDialog(model, p, rules) { model.smartEdit = null } }
        model.downloading?.let { PickQuality(model, it) }
        model.sharing?.let { ShareSheet(model, it) { model.sharing = null } }
        if (model.casting) CastSheet(model) { model.casting = false }
        if (model.pathOpen) SignalPathSheet(model) { model.pathOpen = false }
        HomeNetworkAsk(model)
        model.giving?.let { GiveSheet(model, it) }
        model.copying?.let { CopyingDialog(it, model::stopCopying) }
        model.copied?.let { CopiedDialog(model, it) }
        if (model.spotifySetup != null) SpotifySetup(model)
        model.problem?.let { Problem(it) { model.problem = null } }
        if (model.setup == Setup.DONE) model.shared?.let { SharedSheet(model, it) }
        model.news?.let { WhatsNew(it) { model.news = null } }
        if (model.tellOfNew) NewApp(model)
        if (model.setupOffered && !model.playerOpen) SetupOffer(model)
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
    val cover = if (look.glassTint == "off") null else playing.track?.let { barColor(LocalContext.current, it.thumb)?.rgb }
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
        val scope = rememberCoroutineScope()
        val sheet = remember { PlayerSheet(scope, density.density, model.playerOpen) }
        LaunchedEffect(model.playerOpen) { sheet.go(model.playerOpen) }
        val shown = !typing && !(model.picking && mini) && (playing.track != null || !mini)
        CompositionLocalProvider(
            LocalNarrow provides narrow,
            LocalSheet provides sheet,
            LocalShell provides Shell(toggle = !floats && narrow, named = floats && (page is Page.TopSongs || places.any { mainPage(it.id) == page }), cover = all, tinted = all != null),
        ) {
            Frame(
                FramePlan(glass, floats, if (docked) 248.dp else 0.dp, rail, if (typing) 0.dp else foot),
                side = { Shaded(sideShades) { SideMenu(model, Modifier.bar(look, "side", sideShades, all != null, behind, RectangleShape, false).edge(look).statusBarsPadding().padding(LocalBars.current)) } },
                rail = { if (beside != null) CompositionLocalProvider(LocalNarrow provides false) { Rail(model, beside) } },
                dock = {
                    Column {
                        if (shown) Shaded(dock) {
                            val round = if (floats) RoundedCornerShape(if (look.barShape == "soft") 16.dp else 100.dp) else RectangleShape
                            val top = if (floats) Color.Transparent else if (glass) Color.White.copy(alpha = if (look.glass == "clear") 0.22f else 0.1f) else Colors.line
                            Dock(
                                model, mini,
                                Modifier.pulled(model, sheet, mini, if (!floats) 0f else if (look.barShape == "soft") with(density) { 16.dp.toPx() } else null)
                                    .then(if (floats) Modifier.shadow(14.dp, round) else Modifier).bar(look, "dock", dock, cover != null, behind, round, floats)
                                    .drawBehind { drawLine(top, Offset.Zero, Offset(size.width, 0f), 1.dp.toPx()) }.padding(bottom = if (floats) 0.dp else foot),
                            )
                        }
                    }
                },
                bar = {
                    if (bar.isNotEmpty() && !typing && !model.picking) Shaded(below) {
                        val round = RoundedCornerShape(if (look.barShape == "soft") 16.dp else 100.dp)
                        DisposableEffect(Unit) { onDispose { sheet.navBar = null } }
                        BottomBar(model, bar, Modifier.onGloballyPositioned { sheet.navBar = Rect(it.positionInRoot(), it.size.toSize()) }.shadow(14.dp, round).bar(look, "bar", below, all != null, behind, round, true))
                    }
                },
                activity = { if (model.reading) Refreshing(model, narrow) },
            ) { Box(if (glass) Modifier.seenThrough(behind) else Modifier) { Pages(model) } }
            Drawer(model, !docked && model.menuOpen) { Shaded(sideShades) { SideMenu(model, Modifier.background(if (glass) Color.Black.copy(alpha = 0.86f) else Colors.bg).edge(look).safeDrawingPadding()) } }
        }
        model.dragged?.let { (t, at) -> Dragged(model, t, at) }
        val up by remember { derivedStateOf { model.playerOpen || sheet.held || sheet.at < 1f } }
        if (up) CompositionLocalProvider(LocalSheet provides sheet) { Shaded(remember(look) { Shades.player(look) }) { PlayerScreen(model, sheet) } }
        TogetherChip(model, Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = 10.dp).widthIn(max = maxWidth * 0.56f))
        val barHeight = if (!mini) 120.dp else (if (playing.track != null) 72.dp else 0.dp) + (if (bar.isNotEmpty()) 84.dp else 0.dp) + 12.dp
        // (over the open player at the top, but not over End there while a playlist is built)
        val said = if (narrow) Modifier.align(if (model.playerOpen) Alignment.TopCenter else Alignment.BottomCenter).then(if (model.playerOpen) Modifier.statusBarsPadding().padding(top = if (model.building != null) 66.dp else 12.dp) else Modifier.padding(bottom = if (typing) 10.dp else barHeight + foot)).padding(horizontal = 10.dp)
        else Modifier.align(Alignment.TopEnd).statusBarsPadding().padding(16.dp)
        Column(said, Arrangement.spacedBy(8.dp), if (narrow) Alignment.CenterHorizontally else Alignment.End) {
            // (the offer stays where it is when something is said)
            if (narrow) Toasts(model, Modifier)
            if (!model.playerOpen && !typing && !model.picking) model.carry?.let { (o, t) -> CarryOffer(model, o, t) }
            if (!narrow) Toasts(model, Modifier)
        }
    }
}

/** How reading the library again goes (.activity). */
@Composable
private fun Refreshing(model: AppModel, narrow: Boolean) {
    val shape = RoundedCornerShape(14.dp)
    Row(
        Modifier.fillMaxWidth().clip(shape).background(Colors.surface).border(1.dp, Colors.line, shape).padding(start = 16.dp, end = 10.dp, top = 9.dp, bottom = 9.dp),
        Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
    ) {
        Turning()
        FlowRow(Modifier.weight(1f), Arrangement.spacedBy(10.dp), itemVerticalAlignment = Alignment.CenterVertically) {
            Words("Refreshing from Plex", weight = 600, lines = 1)
            Words("Reading your Plex library", size = 13f, color = Colors.text2, lines = 1)
        }
        val by = rememberInfiniteTransition(label = "reading").animateFloat(-1f, 3.6f, infiniteRepeatable(tween(1300)), label = "reading")
        val track = Colors.track
        val blue = Colors.accent
        Box(Modifier.size(if (narrow) 56.dp else 240.dp, 4.dp).clip(CircleShape).drawBehind {
            drawRect(track)
            val w = size.width * 0.28f
            drawRect(blue, Offset(w * by.value, 0f), size.copy(width = w))
        })
        Btn("Stop", kind = Kind.GHOST, small = true, onClick = model::stopReading)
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
            Page.Downloads -> DownloadsPage(model)
            Page.Search -> SearchPage(model)
            is Page.Settings -> SettingsPage(model, page.part)
            Page.Plex -> PlexPage(model)
            Page.Wishlist -> WishlistPage(model)
            Page.Duplicates -> DuplicatesPage(model)
            Page.Friends -> FriendsPage(model)
            Page.Equalizer -> EqualizerPage(model)
            Page.Stats -> StatsPage(model)
            Page.Recap -> RecapPage(model)
            is Page.Browse -> BrowsePage(model, page.field)
            is Page.BrowseAlbums -> BrowseAlbumsPage(model, page.what)
            is Page.TopSongs -> TracksPage(model, page.by)
            is Page.Customize -> CustomizePage(model, page.part)
            is Page.MixPage -> MixPageView(model, page.mix)
            is Page.AlbumPage -> AlbumPageView(model, page.album)
            is Page.ArtistPage -> ArtistPageView(model, page)
            is Page.PlaylistPage -> PlaylistPageView(model, page.playlist)
        }
    }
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
        listOf(MenuItem(Icons.Plus, "New playlist…", stays = true) { naming = true }) +
            mine.map { p -> MenuItem(Icons.Playlist, p.title, about = count(p.songs, "song"), pic = p.thumb) { model.addTo(p, tracks) } },
        { if (!naming) close() }, tracks.firstOrNull()?.thumb.orEmpty(), own = model.look.popPl, top = {},
    )
}
