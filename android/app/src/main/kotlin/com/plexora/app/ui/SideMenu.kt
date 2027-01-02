package com.plexora.app.ui

import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.plexora.app.AppModel
import com.plexora.app.LibraryTab
import com.plexora.app.Load
import com.plexora.app.Page
import com.plexora.app.mainPage
import com.plexora.core.Album
import com.plexora.core.DownloadKind
import com.plexora.core.Friends
import com.plexora.core.Library
import com.plexora.core.Playlist
import com.plexora.core.Playlists
import com.plexora.core.Wishlist
import com.plexora.core.with
import kotlinx.coroutines.flow.map

/** The menu down the side, or in a drawer (renderNav in ui/js/02-shell.js). */
@Composable
internal fun SideMenu(model: AppModel, modifier: Modifier = Modifier) = BoxWithConstraints(modifier.fillMaxSize()) {
    val full = maxHeight
    val shown = { id: String -> id !in model.look.nav }
    val narrow = LocalNarrow.current
    Column(Modifier.verticalScroll(rememberScrollState()).heightIn(min = full).padding(start = 12.dp, end = 12.dp, top = if (narrow) 14.dp else 18.dp, bottom = 12.dp)) {
        Entry(model, "home", Icons.Home, "Home")
        val library = listOf(Triple("library", Icons.Library, "Browse"), Triple("albums", Icons.Album, "Albums"), Triple("artists", Icons.Artist, "Artists"), Triple("tracks", Icons.Tracks, "Tracks"), Triple("wishlist", Icons.Bookmark, "Wishlist")).filter { shown(it.first) }
        if (library.isNotEmpty()) {
            Label("Library")
            for ((id, icon, name) in library) Entry(model, id, icon, name)
        }
        if (shown("playlists")) {
            var making by remember { mutableStateOf(false) }
            Label("Playlists") { IconBtn(Icons.Plus, "New playlist", size = if (narrow) 32.dp else 22.dp, of = 16.dp, tint = Colors.text3) { making = true } }
            val all by model.playlists.collectAsState()
            val kept by model.downloads.collectAsState()
            // (the downloaded ones when Plex can't be reached)
            val lists = (all as? Load.Ready)?.value ?: if (all is Load.Failed) kept.items.filter { it.kind == DownloadKind.PLAYLIST }.map(::playlistOf) else emptyList()
            val why = if (all is Load.Failed) "Plex can't be reached" else model.playlistsOld
            if (lists.isNotEmpty() && why.isNotEmpty()) Words("$why. ${if (all is Load.Failed) "Your downloads:" else "Your list from last time:"}", Modifier.padding(horizontal = 10.dp).padding(bottom = 6.dp), size = 12.5f, color = Colors.text3)
            for (p in lists.take(40)) Row(Item((model.page as? Page.PlaylistPage)?.playlist?.key == p.key) { model.openMain(Page.PlaylistPage(p)) }, Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                CoverImage(p.thumb, 200, Modifier.size(if (narrow) 26.dp else 22.dp), 5.dp, Icons.Playlist)
                Words(p.title, weight = 500, lines = 1)
            }
            if (lists.isEmpty() && all !is Load.Loading) Words(why.ifEmpty { "No playlists yet" }, Modifier.padding(horizontal = 10.dp, vertical = 7.dp), color = Colors.text3)
            if (making) NewPlaylistMenu(model) { making = false }
        }
        Spacer(Modifier.weight(1f).heightIn(min = 16.dp))
        if (shown("friends")) Entry(model, "friends", Icons.People, "Friends")
        if (shown("stats")) Entry(model, "stats", Icons.Chart, "Your stats")
        if (shown("plex")) Entry(model, "plex", Icons.Plex, "Plex")
        Entry(model, "customize", Icons.Palette, "Customize")
        Entry(model, "settings", Icons.Settings, "Settings")
    }
}

@Composable
private fun Label(name: String, action: @Composable () -> Unit = {}) = Row(Modifier.fillMaxWidth().padding(start = 10.dp, end = 10.dp, top = 18.dp, bottom = 4.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
    Words(name, size = 13f, weight = 500, color = Colors.text3)
    action()
}

@Composable
private fun Item(on: Boolean, onClick: () -> Unit): Modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(if (on) Colors.active else androidx.compose.ui.graphics.Color.Transparent)
    .clickable(role = Role.Tab, onClick = onClick).semantics { selected = on }.padding(horizontal = 10.dp, vertical = if (LocalNarrow.current) 12.dp else 7.dp)

@Composable
private fun Entry(model: AppModel, id: String, icon: ImageVector, name: String) {
    val page = mainPage(id) ?: return
    val now = model.page
    val on = now == page || page is Page.Customize && now is Page.Customize || page is Page.Settings && (now is Page.Settings || now == Page.Equalizer)
    Row(Item(on) { model.openMain(page) }, Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        Icon(icon, null, Modifier.size(20.dp), Colors.text)
        Words(name, weight = 500, lines = 1)
    }
}

/** What kind of playlist to make. */
@Composable
internal fun NewPlaylistMenu(model: AppModel, onClose: () -> Unit) {
    var naming by remember { mutableStateOf(false) }
    val narrow = LocalConfiguration.current.screenWidthDp <= 760
    if (naming) NameDialog("New playlist", "", "Create playlist", onClose) { model.newPlaylist(it) }
    else Menu(
        "New playlist", "",
        listOfNotNull(
            MenuItem(Icons.Playlist, "New playlist…", about = "Name it, then add songs yourself", stays = true) { naming = true },
            MenuItem(Icons.Related, "Song by song…", about = "Pick a song, then add or skip others like it") { model.buildPick = true },
            MenuItem(Icons.Sparkle, "Smart playlist…", about = "Set the rules, Plex keeps it filled") { model.smartNew = true },
            MenuItem(Icons.Album, "From albums…", about = "Pick them on the Albums page") {
                model.openMain(Page.Library(LibraryTab.ALBUMS))
                if (!narrow) model.chosen = emptyList()
                model.say(if (narrow) "Long-press an album, then choose New Plex playlist." else "Select albums with the circle on each cover, then choose Create Plex playlist.")
            },
            if (model.deleted.isEmpty()) null else MenuItem(Icons.Undo, "Recently deleted…", about = "Bring back a playlist you deleted") { model.deletedOpen = true },
        ),
        { if (!naming) onClose() },
    )
}
