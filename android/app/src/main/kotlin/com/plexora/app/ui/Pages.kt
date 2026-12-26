package com.plexora.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridItemSpanScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.plexora.app.AppModel
import com.plexora.app.LibraryTab
import com.plexora.app.Load
import com.plexora.app.Page
import com.plexora.core.Album
import com.plexora.core.DownloadKind
import com.plexora.core.Playlist
import com.plexora.core.TopBy
import com.plexora.core.Track

private val gap = 14.dp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomePage(model: AppModel) {
    val albums by model.albums.collectAsState()
    val playlists by model.playlists.collectAsState()
    PullToRefreshBox(model.refreshing && albums is Load.Ready, model::refreshLibrary) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(gap)) {
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(model::shuffleAll) {
                        Icon(Icons.Shuffle, null, Modifier.size(20.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Shuffle my library")
                    }
                }
                Spacer(Modifier.height(12.dp))
            }
            item {
                SectionTitle("Recently added") { TextButton({ model.openMain(Page.Library()) }) { Text("See all") } }
                Loaded(albums, model::refreshLibrary) { list ->
                    val recent = remember(list) { list.sortedByDescending { it.added }.take(30) }
                    if (recent.isEmpty()) Empty("There are no albums in this library yet.")
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(gap)) {
                        items(recent, key = { it.key }) { AlbumCard(model, it, Modifier.width(148.dp)) }
                    }
                }
                Spacer(Modifier.height(12.dp))
            }
            item { SectionTitle("Playlists") { TextButton({ model.openMain(Page.Playlists) }) { Text("See all") } } }
            when (val p = playlists) {
                is Load.Ready -> items(p.value.sortedByDescending { it.updated }.take(6), key = { it.key }) { PlaylistRow(model, it) }
                else -> item { Loaded(p, { model.reloadPlaylists() }) {} }
            }
        }
    }
}

@Composable
private fun PlaylistRow(model: AppModel, p: Playlist) = ItemRow(
    p.title,
    listOf(count(p.songs, "song"), length(p.seconds)).joinToString(" • "),
    lead = { CoverImage(p.thumb, 200, Modifier.size(56.dp), placeholder = Icons.Playlist) },
) { model.open(Page.PlaylistPage(p)) }

private class ArtistEntry(val key: String, val name: String, val albums: List<Album>)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryPage(model: AppModel, start: LibraryTab) {
    var tab by rememberSaveable { mutableStateOf(start) }
    val albums by model.albums.collectAsState()
    Column {
        PrimaryTabRow(tab.ordinal) {
            for (t in LibraryTab.entries) Tab(t == tab, { tab = t }, text = { Text(t.title) })
        }
        PullToRefreshBox(model.refreshing && albums is Load.Ready, model::refreshLibrary, Modifier.fillMaxSize()) {
            when (tab) {
                LibraryTab.ALBUMS -> Loaded(albums, model::refreshLibrary) { AlbumGrid(model, it) }
                LibraryTab.ARTISTS -> Loaded(albums, model::refreshLibrary) { list ->
                    val artists = remember(list) {
                        list.groupBy { it.artistKey.ifEmpty { it.artist } }.values.map { ArtistEntry(it[0].artistKey, it[0].artist, it) }
                    }
                    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(gap)) {
                        items(artists, key = { it.key.ifEmpty { it.name } }) { ArtistRow(model, it) }
                    }
                }
                LibraryTab.SONGS -> {
                    val read = { model.parts.library.songs() }
                    val songs by model.load("songs", read = read).collectAsState()
                    Loaded(songs, { model.reload("songs", read) }) { list ->
                        val sorted = remember(list) { list.sortedBy { it.title.lowercase() } }
                        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(gap)) {
                            itemsIndexed(sorted, key = { _, t -> t.key }) { i, t -> SongRow(model, t) { model.player.play(sorted, i) } }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ArtistRow(model: AppModel, a: ArtistEntry) = ItemRow(
    a.name, count(a.albums.size, "album"),
    lead = { CoverImage(a.albums.last().thumb, 200, Modifier.size(46.dp), 23.dp, Icons.Artist) },
) { if (a.key.isNotEmpty()) model.open(Page.ArtistPage(a.key, a.name)) else model.open(Page.AlbumPage(a.albums[0])) }

@Composable
private fun AlbumGrid(model: AppModel, albums: List<Album>) = LazyVerticalGrid(
    GridCells.Adaptive(148.dp),
    Modifier.fillMaxSize(),
    contentPadding = PaddingValues(gap),
    horizontalArrangement = Arrangement.spacedBy(gap),
    verticalArrangement = Arrangement.spacedBy(gap),
) { items(albums, key = { it.key }) { AlbumCard(model, it) } }

/** The top of an album's, artist's or playlist's page: its picture beside its name and buttons. */
@Composable
private fun Header(
    title: String,
    thumb: String,
    lines: List<String>,
    round: Boolean = false,
    icon: androidx.compose.ui.graphics.vector.ImageVector = Icons.Album,
    onSubtitle: (() -> Unit)? = null,
    onPlay: (() -> Unit)?,
    onShuffle: (() -> Unit)?,
    onMenu: (() -> Unit)?,
    download: (@Composable () -> Unit)? = null,
) = Column(Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        CoverImage(thumb, 800, Modifier.weight(0.4f, fill = false).widthIn(max = 220.dp).aspectRatio(1f), if (round) 200.dp else 12.dp, icon)
        Spacer(Modifier.width(18.dp))
        Column(Modifier.weight(0.6f)) {
            Text(title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, maxLines = 3, overflow = TextOverflow.Ellipsis)
            lines.filter { it.isNotEmpty() }.forEachIndexed { i, l ->
                if (i == 0 && onSubtitle != null) {
                    TextButton(onSubtitle, contentPadding = PaddingValues(0.dp)) { OneLine(l) }
                } else {
                    Text(l, color = Colors.text2, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
    Spacer(Modifier.height(14.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        Button({ onPlay?.invoke() }, enabled = onPlay != null) {
            Icon(Icons.Play, null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("Play")
        }
        FilledTonalButton({ onShuffle?.invoke() }, enabled = onShuffle != null) {
            Icon(Icons.Shuffle, null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("Shuffle")
        }
        download?.invoke()
        if (onMenu != null) Action(Icons.More, "More", onClick = onMenu)
    }
}

/** A long text, three lines of it until it's tapped. */
@Composable
private fun Story(text: String) {
    if (text.isEmpty()) return
    var all by rememberSaveable { mutableStateOf(false) }
    var long by rememberSaveable { mutableStateOf(false) }
    Column(if (long) Modifier.clickable { all = !all } else Modifier) {
        Text(
            text, color = Colors.text2, style = MaterialTheme.typography.bodyMedium,
            maxLines = if (all) Int.MAX_VALUE else 3, overflow = TextOverflow.Ellipsis,
            onTextLayout = { if (it.hasVisualOverflow) long = true },
        )
        if (long) Text(if (all) "Less" else "More", Modifier.padding(vertical = 8.dp), fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
fun AlbumPageView(model: AppModel, a: Album) {
    val readSongs = { model.parts.library.albumTracks(a.key) }
    val readInfo = { model.parts.library.albumInfo(a.key) }
    val songs by model.albumTracks(a.key).collectAsState()
    val info by model.load("album-info/${a.key}", read = readInfo).collectAsState()
    var menu by remember { mutableStateOf(false) }
    val list = (songs as? Load.Ready)?.value
    val about = (info as? Load.Ready)?.value
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(gap)) {
        item {
            Header(
                a.title, a.thumb,
                listOf(
                    a.artist,
                    listOf(if (a.year > 0) "${a.year}" else "", about?.genres?.take(2)?.joinToString(", ").orEmpty()).filter { it.isNotEmpty() }.joinToString(" • "),
                    list?.let { "${count(it.size, "song")} • ${length(it.sumOf(Track::durationMs) / 1000)}" }.orEmpty(),
                    list?.firstOrNull()?.let(::format).orEmpty(),
                ),
                onSubtitle = if (a.artistKey.isEmpty()) null else ({ model.open(Page.ArtistPage(a.artistKey, a.artist)) }),
                onPlay = list?.let { { model.player.play(it) } },
                onShuffle = list?.let { { model.player.play(it, null, shuffle = true) } },
                onMenu = { menu = true },
                download = { DownloadButton(model, albumDownload(a)) },
            )
            Story(about?.summary.orEmpty())
        }
        when (val s = songs) {
            is Load.Ready -> {
                val discs = s.value.map { it.disc }.distinct().size > 1
                s.value.forEachIndexed { i, t ->
                    if (discs && (i == 0 || s.value[i - 1].disc != t.disc)) item(key = "disc${t.disc}-$i") {
                        Text("Disc ${t.disc}", Modifier.padding(8.dp), color = Colors.text2, fontWeight = FontWeight.SemiBold)
                    }
                    item(key = t.key) {
                        SongRow(model, t, number = t.track, subtitle = if (t.artist == a.artist) "" else t.artist) { model.player.play(s.value, i) }
                    }
                }
            }
            else -> item { Loaded(s, { model.reload("album/${a.key}", readSongs) }) {} }
        }
        about?.let {
            val end = listOf(it.released, it.label).filter(String::isNotEmpty).joinToString(" • ")
            if (end.isNotEmpty()) item { Text(end, Modifier.padding(8.dp), color = Colors.text3, style = MaterialTheme.typography.bodySmall) }
        }
    }
    if (menu) AlbumMenu(model, a) { menu = false }
}

@Composable
fun ArtistPageView(model: AppModel, p: Page.ArtistPage) {
    val read = { model.parts.library.artist(p.key) }
    val all = { model.parts.library.artistTracks(p.key) }
    val artist by model.load("artist/${p.key}", read = read).collectAsState()
    val albums by model.albums.collectAsState()
    val theirs = remember(albums) { (albums as? Load.Ready)?.value.orEmpty().filter { it.artistKey == p.key }.sortedByDescending { it.year } }
    LazyVerticalGrid(
        GridCells.Adaptive(148.dp),
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(gap),
        horizontalArrangement = Arrangement.spacedBy(gap),
    ) {
        val wide: LazyGridItemSpanScope.() -> GridItemSpan = { GridItemSpan(maxLineSpan) }
        item(span = wide) {
            Loaded(artist, { model.reload("artist/${p.key}", read) }) { a ->
                Column {
                    Header(
                        a.name.ifEmpty { p.name }, a.thumb.ifEmpty { theirs.firstOrNull()?.thumb.orEmpty() },
                        listOf((a.genres.take(3) + a.country).filter { it.isNotEmpty() }.joinToString(" • "), "${count(theirs.size, "album")} • ${count(a.songs, "song")}"),
                        round = true, icon = Icons.Artist,
                        onPlay = { model.playFrom { all() } },
                        onShuffle = { model.playFrom(shuffle = true) { all() } },
                        onMenu = null,
                    )
                    Story(a.summary)
                    if (a.top.isNotEmpty()) {
                        SectionTitle(if (a.topBy == TopBy.PLAYED) "Your top songs" else "Top songs")
                        a.top.forEachIndexed { i, t -> SongRow(model, t, subtitle = t.album) { model.player.play(a.top, i) } }
                    }
                }
            }
        }
        if (theirs.isNotEmpty()) item(span = wide) { SectionTitle("Albums", Modifier.padding(top = 8.dp)) }
        items(theirs, key = { it.key }) { AlbumCard(model, it, Modifier.padding(bottom = gap), subtitle = "") }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlaylistsPage(model: AppModel) {
    val downloads by model.downloads.collectAsState()
    val playlists by model.playlists.collectAsState()
    PullToRefreshBox(false, { model.reloadPlaylists() }, Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(gap)) {
            when (val p = playlists) {
                is Load.Ready -> {
                    if (p.value.isEmpty()) item { Empty("No playlists yet. Choose Add to playlist in a song's menu to make one.") }
                    items(p.value, key = { it.key }) { PlaylistRow(model, it) }
                }
                else -> {
                    item { Loaded(p, { model.reloadPlaylists() }) {} }
                    val here = downloads.items.filter { it.kind == DownloadKind.PLAYLIST }
                    if (p is Load.Failed && here.isNotEmpty()) {
                        item { SectionTitle("On this phone") }
                        items(here, key = { it.id }) { DownloadRow(model, downloads, it) }
                    }
                }
            }
        }
    }
}

@Composable
fun PlaylistPageView(model: AppModel, p: Playlist) {
    val songs by model.playlistTracks(p.key).collectAsState()
    var menu by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    val list = (songs as? Load.Ready)?.value
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(gap)) {
        item {
            Header(
                p.title, p.thumb,
                listOf(
                    if (list == null) count(p.songs, "song") else "${count(list.size, "song")} • ${length(list.sumOf(Track::durationMs) / 1000)}",
                    if (p.smart) "Smart playlist: Plex picks its songs" else "",
                    p.summary,
                ),
                icon = Icons.Playlist,
                onPlay = list?.ifEmpty { null }?.let { { model.player.play(it) } },
                onShuffle = list?.ifEmpty { null }?.let { { model.player.play(it, null, shuffle = true) } },
                onMenu = { menu = true },
                download = { DownloadButton(model, playlistDownload(p)) },
            )
        }
        when (val s = songs) {
            is Load.Ready -> playlistSongs(model, p, s.value)
            else -> item { Loaded(s, { model.playlistChanged(p.key) }) {} }
        }
    }
    if (menu) {
        Menu(
            p.title, count(list?.size ?: p.songs, "song"),
            buildList {
                if (!list.isNullOrEmpty()) {
                    add(MenuItem(Icons.Queue, "Play next") { model.queueNext(list) })
                    add(MenuItem(Icons.Plus, "Add to queue") { model.queueLast(list) })
                }
                add(MenuItem(Icons.Edit, "Rename") { renaming = true })
                add(MenuItem(Icons.Trash, "Delete playlist", danger = true) { deleting = true })
            },
            { menu = false },
        )
    }
    if (renaming) NameDialog("Rename playlist", p.title, "Rename", { renaming = false }) { model.rename(p, it) }
    if (deleting) {
        AlertDialog(
            { deleting = false },
            title = { Text("Delete ${p.title}?") },
            text = { Text("It's deleted from Plex for good, on every device. Its songs stay in your library.") },
            confirmButton = { TextButton({ deleting = false; model.delete(p) }) { Text("Delete", color = Colors.red) } },
            dismissButton = { TextButton({ deleting = false }) { Text("Cancel") } },
        )
    }
}

private fun LazyListScope.playlistSongs(model: AppModel, p: Playlist, list: List<Track>) {
    if (list.isEmpty()) item { Empty("No songs yet. Choose Add to playlist in a song's menu.") }
    itemsIndexed(list, key = { i, t -> t.playlistItemId.ifEmpty { "$i" } }) { i, t ->
        val remove = if (p.smart) emptyList() else listOf(MenuItem(Icons.Trash, "Remove from playlist", danger = true) { model.removeFrom(p.key, list, i) })
        SongRow(model, t, menu = remove) { model.player.play(list, i) }
    }
}

@Composable
fun SearchPage(model: AppModel) {
    var words by rememberSaveable { mutableStateOf("") }
    val read = { model.parts.library.songs() }
    val songs by model.load("songs", read = read).collectAsState()
    val albums by model.albums.collectAsState()
    val focus = remember { FocusRequester() }
    val keyboard = LocalFocusManager.current
    LaunchedEffect(Unit) { if (words.isEmpty()) focus.requestFocus() }
    Column {
        OutlinedTextField(
            words, { words = it },
            Modifier.fillMaxWidth().padding(gap).focusRequester(focus),
            placeholder = { Text("Songs, albums and artists") },
            leadingIcon = { Icon(Icons.Search, null) },
            trailingIcon = { if (words.isNotEmpty()) Action(Icons.Close, "Clear") { words = "" } },
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { keyboard.clearFocus() }),
        )
        val wanted = words.lowercase().split(' ').filter { it.isNotEmpty() }
        if (wanted.isEmpty()) return@Column
        fun has(vararg s: String) = s.joinToString(" ").lowercase().let { text -> wanted.all { it in text } }
        val allAlbums = (albums as? Load.Ready)?.value.orEmpty()
        val artists = remember(wanted, allAlbums) {
            allAlbums.filter { has(it.artist) && it.artistKey.isNotEmpty() }.groupBy { it.artistKey }.map { (k, a) -> ArtistEntry(k, a[0].artist, a) }.take(5)
        }
        val foundAlbums = remember(wanted, allAlbums) { allAlbums.filter { has(it.title, it.artist) }.sortedByDescending { has(it.title) }.take(20) }
        val allSongs = (songs as? Load.Ready)?.value.orEmpty()
        val foundSongs = remember(wanted, allSongs) { allSongs.filter { has(it.title, it.artist, it.album) }.sortedByDescending { has(it.title) }.take(100) }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = gap)) {
            items(artists, key = { "artist${it.key}" }) { ArtistRow(model, it) }
            if (foundAlbums.isNotEmpty()) item {
                SectionTitle("Albums")
                LazyRow(horizontalArrangement = Arrangement.spacedBy(gap)) { items(foundAlbums, key = { it.key }) { AlbumCard(model, it, Modifier.width(132.dp)) } }
            }
            if (foundSongs.isNotEmpty()) item { SectionTitle("Songs") }
            itemsIndexed(foundSongs, key = { _, t -> t.key }) { i, t -> SongRow(model, t) { model.player.play(foundSongs, i) } }
            if (songs !is Load.Ready) item { Loaded(songs, { model.reload("songs", read) }) {} }
            else if (artists.isEmpty() && foundAlbums.isEmpty() && foundSongs.isEmpty()) item { Empty("Nothing found for \"${words.trim()}\".") }
        }
    }
}
