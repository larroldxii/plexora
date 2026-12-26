package com.plexora.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.dp
import com.plexora.app.AppModel
import com.plexora.app.Load
import com.plexora.app.Page
import com.plexora.app.Setup
import com.plexora.core.ArtKind

private class Place(val title: String, val icon: ImageVector, val page: Page, val has: (Page) -> Boolean)

private val places = listOf(
    Place("Home", Icons.Home, Page.Home) { it is Page.Home },
    Place("Library", Icons.Album, Page.Library()) { it is Page.Library },
    Place("Playlists", Icons.Playlist, Page.Playlists) { it is Page.Playlists },
    Place("Downloads", Icons.Download, Page.Downloads) { it is Page.Downloads },
    Place("Search", Icons.Search, Page.Search) { it is Page.Search },
)

@Composable
fun PlexoraUi(model: AppModel) = PlexoraTheme {
    val snack = remember { SnackbarHostState() }
    LaunchedEffect(Unit) {
        model.messages.collect {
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
    val place = places.lastOrNull { p -> model.pages.any(p.has) }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth >= 600.dp
        val sides = WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top)
        Column {
            Row(Modifier.weight(1f).windowInsetsPadding(sides)) {
                if (wide) {
                    NavigationRail(containerColor = Colors.bg, windowInsets = WindowInsets(0)) {
                        for (p in places) NavigationRailItem(p === place, { model.openMain(p.page) }, { Icon(p.icon, null) }, label = { Text(p.title) })
                    }
                }
                Column(Modifier.weight(1f)) {
                    TopBar(model)
                    Pages(model)
                }
            }
            TogetherBar(model)
            val bottom = WindowInsets.navigationBars.union(WindowInsets.ime)
            if (wide) {
                MiniPlayer(model, Modifier.windowInsetsPadding(bottom.only(WindowInsetsSides.Bottom)))
            } else {
                val typing = WindowInsets.ime.getBottom(androidx.compose.ui.platform.LocalDensity.current) > 0
                MiniPlayer(model, if (typing) Modifier.windowInsetsPadding(WindowInsets.ime) else Modifier)
                if (!typing) {
                    NavigationBar(containerColor = Colors.dock) {
                        for (p in places) NavigationBarItem(p === place, { model.openMain(p.page) }, { Icon(p.icon, null) }, label = { Text(p.title) })
                    }
                }
            }
        }
        AnimatedVisibility(model.playerOpen, enter = slideInVertically { it }, exit = slideOutVertically { it }) { PlayerScreen(model) }
    }
}

@Composable
private fun TopBar(model: AppModel) = Row(Modifier.padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
    if (places.none { it.has(model.page) }) Action(Icons.Back, "Back", onClick = model::back)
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
    is Page.Library -> "library"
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
        close,
    )
}
