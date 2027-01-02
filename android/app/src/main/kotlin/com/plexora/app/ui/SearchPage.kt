package com.plexora.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.dp
import com.plexora.app.AppModel
import com.plexora.app.Load
import com.plexora.app.Page
import com.plexora.core.Search
import com.plexora.core.Searched
import com.plexora.core.Track
import com.plexora.core.names
import java.text.Collator

/** The whole library at once, as it's typed: what starts with the words first (viewSearch in ui/js/07-home-extras.js). */
@Composable
fun SearchPage(model: AppModel) {
    val focus = remember { FocusRequester() }
    val keyboard = LocalFocusManager.current
    LaunchedEffect(Unit) {
        if (model.finding.isEmpty()) focus.requestFocus()
        model.retrySongs()
    }
    Paged(model, "Search", icon = Icons.Search, actions = {
        val across = if (LocalNarrow.current) Modifier.weight(1f) else Modifier.width(260.dp)
        SearchBox(model.finding, { model.finding = it }, across.focusRequester(focus), "Artists, albums, songs, playlists") {
            keyboard.clearFocus()
            model.searched()
        }
    }) {
        val q = model.finding.trim()
        if (q.isEmpty()) Start(model) else Results(model, q)
    }
}

/** What to look for on the Search page and beside it: as it's typed, or with typos when nothing at all has that in its name (once the songs are there to tell). */
@Composable
internal fun searchFor(model: AppModel, q: String): Search {
    val songs by model.songs.collectAsState()
    val albums by model.albums.collectAsState()
    val playlists by model.playlists.collectAsState()
    return remember(q, songs, albums, playlists) {
        val library = (songs as? Load.Ready)?.value
        Search.best(q) { s ->
            library == null || library.any { s.finds(it.names) } || (albums as? Load.Ready)?.value.orEmpty().any { s.finds("${it.title} ${it.artist}") } ||
                (playlists as? Load.Ready)?.value.orEmpty().any { s.finds(it.title) }
        }
    }
}

@Composable
private fun Results(model: AppModel, q: String) {
    val songs by model.songs.collectAsState()
    val albums by model.albums.collectAsState()
    val playlists by model.playlists.collectAsState()
    val order = remember { Collator.getInstance() }
    val all = (albums as? Load.Ready)?.value.orEmpty()
    val named = (playlists as? Load.Ready)?.value.orEmpty()
    val library = (songs as? Load.Ready)?.value
    val s = searchFor(model, q)
    fun <T> List<T>.best(n: Int, name: (T) -> String) = map { it to s.rank(name(it)) }.sortedWith { a, b -> a.second.compareTo(b.second).takeIf { it != 0 } ?: order.compare(name(a.first), name(b.first)) }.take(n).map { it.first }
    val artists = remember(s, all) { artistsOf(all.filter { s.finds(it.artist) }).best(12) { it.name } }
    val found = remember(s, all) { all.filter { s.finds("${it.title} ${it.artist}") }.best(24) { if (s.finds(it.title) || !s.finds(it.artist)) it.title else it.artist } }
    val lists = remember(s, named) { named.filter { s.finds(it.title) }.best(8) { it.title } }
    val tracks = remember(s, library) { library?.filter { s.finds(it.names) }?.best(60) { it.title } }
    if (artists.isEmpty() && found.isEmpty() && lists.isEmpty() && tracks?.isEmpty() == true) {
        Nothing(Icons.Search, "Nothing matches", "No artist, album, song or playlist has “${model.finding.trim()}” in its name.${model.songsNote.let { if (it.isEmpty()) "" else "\n\n$it" }}", Modifier.padding(LocalBars.current))
        return
    }
    val edges = pageEdges()
    val side = pageSide
    val between = Arrangement.spacedBy(if (LocalNarrow.current) 14.dp else 22.dp)
    val wide = if (LocalNarrow.current) 136.dp else 170.dp
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = edges.calculateTopPadding(), bottom = edges.calculateBottomPadding())) {
        if (s.typos) item(key = "near") { Words("Nothing is called exactly “${model.finding.trim()}”. These come close.", Modifier.padding(start = side, end = side, bottom = 14.dp), color = Colors.text2) }
        if (artists.isNotEmpty()) item(key = "artists") {
            Title("Artists", Modifier.padding(horizontal = side), first = true)
            LazyRow(horizontalArrangement = between, contentPadding = PaddingValues(horizontal = side)) { items(artists, key = { it.key.ifEmpty { it.name } }) { ArtistCard(model, it, Modifier.width(wide)) } }
        }
        if (found.isNotEmpty()) item(key = "albums") {
            Title("Albums", Modifier.padding(horizontal = side), first = artists.isEmpty())
            LazyRow(horizontalArrangement = between, contentPadding = PaddingValues(horizontal = side)) { items(found, key = { it.key }) { AlbumCard(model, it, Modifier.width(wide)) } }
        }
        if (lists.isNotEmpty()) {
            item(key = "playlists") { Title("Playlists", Modifier.padding(horizontal = side), first = artists.isEmpty() && found.isEmpty()) }
            items(lists, key = { "playlist${it.key}" }) { PlaylistCard(model, it, Modifier.padding(start = side, end = side, bottom = 14.dp)) }
        }
        item(key = "songs") {
            Title("Songs", Modifier.padding(horizontal = side))
            if (model.songsNote.isNotEmpty()) Words(model.songsNote, Modifier.padding(start = side, end = side, bottom = 10.dp), color = Colors.text2)
        }
        when {
            tracks == null -> item { Loaded(songs, { model.reloadSongs() }) {} }
            tracks.isEmpty() -> item { Words("No songs match.", Modifier.padding(horizontal = side), color = Colors.text2) }
            else -> itemsIndexed(tracks, key = { _, t -> t.key }) { _, t ->
                FoundSong(model, t, Modifier.padding(horizontal = side - 8.dp)) {
                    model.searched(Searched("song", t.key, t.title, "Song · ${t.artist}", t.thumb, t))
                    model.playAlbumFrom(t, library.orEmpty())
                }
            }
        }
    }
}

/** A song found (.sr-song). */
@Composable
private fun FoundSong(model: AppModel, t: Track, modifier: Modifier, onClick: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Row(
        modifier.fillMaxWidth().padding(bottom = 2.dp).clip(RoundedCornerShape(8.dp)).held(model, t) { menu = true }.clickable(onClick = onClick).padding(horizontal = 8.dp, vertical = 6.dp),
        Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
    ) {
        CoverImage(t.thumb, 200, Modifier.size(44.dp), 6.dp)
        Column(Modifier.weight(1f)) {
            Words(t.title, size = 14.5f, weight = 600, lines = 1)
            Words(listOf(t.artist, t.album).filter { it.isNotEmpty() }.joinToString(" • "), size = 13f, color = Colors.text2, lines = 1)
        }
        Words(time(t.durationMs), size = 13f, color = Colors.text2, lines = 1)
    }
    if (menu) SongMenu(model, t) { menu = false }
}

/** Before anything is typed: the last searches and what was opened from them, then genres and moods. */
@Composable
private fun Start(model: AppModel) {
    val list = model.searches
    val albums by model.albums.collectAsState()
    val all = (albums as? Load.Ready)?.value.orEmpty()
    val genres = browseValues(model, "genre", all).orEmpty()
    val moods = browseValues(model, "mood", all).orEmpty()
    if (list.isEmpty() && genres.isEmpty() && moods.isEmpty()) {
        Nothing(Icons.Search, "Search your music", "Artists, albums, songs and playlists in your Plex library.", Modifier.padding(LocalBars.current))
        return
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = pageEdges()) {
        if (list.isNotEmpty()) {
            item {
                Heading("Recent searches", "Clear", first = true) {
                    model.keepSearches(emptyList())
                    model.say("Recent searches cleared.") { model.keepSearches(list) }
                }
            }
            items(list, key = { "${it.kind}/${it.id}" }) { s ->
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable { open(model, s) }.padding(start = 4.dp, top = 5.dp, bottom = 5.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                    if (s.kind == "words") Box(Modifier.size(48.dp), Alignment.Center) { Icon(Icons.Search, null, Modifier.size(20.dp), Colors.text2) }
                    else CoverImage(s.thumb, 200, Modifier.size(48.dp), if (s.kind == "artist") 24.dp else 6.dp)
                    Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) {
                        Words(s.name, size = 15f, weight = 600, lines = 1)
                        if (s.about.isNotEmpty()) Words(s.about, size = 13f, color = Colors.text2, lines = 1)
                    }
                    IconBtn(Icons.Close, "Remove ${s.name}", of = 16.dp, tint = Colors.text3) { model.keepSearches(list - s) }
                }
            }
        }
        for ((field, title, values) in listOf(Triple("genre", "Browse genres", genres), Triple("mood", "Moods", moods))) if (values.isNotEmpty()) item(key = field) {
            Heading(title, if (values.size > 12) "See all" else "", first = list.isEmpty() && field == "genre") { model.open(Page.Browse(field)) }
            Fitted(values.take(12), 150.dp, 10.dp) { (b, _), m -> ValueTile(model, b, 0, m) }
        }
    }
}

private fun open(model: AppModel, s: Searched) {
    val gone = { model.say("${s.name} isn't in the library any more.") }
    when (s.kind) {
        "words" -> model.finding = s.name
        "artist" -> model.open(Page.ArtistPage(s.id, s.name))
        "album" -> (model.albums.value as? Load.Ready)?.value?.find { it.key == s.id }?.let { model.open(Page.AlbumPage(it)) } ?: gone()
        "playlist" -> (model.playlists.value as? Load.Ready)?.value?.find { it.key == s.id }?.let { model.open(Page.PlaylistPage(it)) } ?: gone()
        else -> s.song?.let { model.player.play(listOf(it)) } ?: gone()
    }
    if (s.kind != "words") model.searched(s)
}
