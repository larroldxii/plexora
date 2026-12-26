package com.plexora.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.plexora.app.AppModel
import com.plexora.app.Load
import com.plexora.app.Page
import com.plexora.core.Browsed
import com.plexora.core.Pinned
import com.plexora.core.Track
import com.plexora.core.various

private val fields = mapOf("genre" to "Genres", "mood" to "Moods", "style" to "Styles", "year" to "Years", "compilations" to "Compilations")

fun browseTitle(field: String) = fields[field].orEmpty()

/** The ways through the library besides its albums, artists and songs. */
@Composable
internal fun BrowseList(model: AppModel) = LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(gap)) {
    @Composable
    fun row(title: String, about: String, icon: androidx.compose.ui.graphics.vector.ImageVector, page: Page) = ItemRow(title, about, lead = { Icon(icon, null) }) { model.open(page) }
    item { row("Genres", "Rock, jazz and the rest", Icons.Tag, Page.Browse("genre")) }
    item { row("Moods", "Albums that suit how you feel", Icons.Heart, Page.Browse("mood")) }
    item { row("Styles", "Finer than genres", Icons.Palette, Page.Browse("style")) }
    item { row("Years", "Newest first", Icons.History, Page.Browse("year")) }
    item { row("Compilations", "Albums by several artists", Icons.Copies, Page.BrowseAlbums(Browsed("compilations", "", "Compilations"))) }
    item { row("New songs", "The ones added last", Icons.Sparkle, Page.TopSongs("new")) }
    item { row("Most played", "Songs", Icons.Chart, Page.TopSongs("most")) }
    item { row("Top rated", "Songs", Icons.Star, Page.TopSongs("rated")) }
}

/** Every genre (mood, style, year) there is among the albums. */
@Composable
fun BrowsePage(model: AppModel, field: String) {
    if (field == "year") {
        val albums by model.albums.collectAsState()
        Loaded(albums, model::refreshLibrary) { list ->
            val years = remember(list) { list.filter { it.year > 0 }.groupingBy { it.year }.eachCount().toSortedMap(reverseOrder()).map { (y, n) -> Browsed("year", "$y", "$y") to count(n, "album") } }
            Values(model, years, "Plex knows no years for your albums.")
        }
        return
    }
    val read = { model.parts.library.browse(field) }
    val values by model.load("browse/$field", read = read).collectAsState()
    Loaded(values, { model.reload("browse/$field", read) }) { list ->
        Values(model, remember(list) { list.map { Browsed(field, it.key, it.title) to "" } }, "Plex knows no ${browseTitle(field).lowercase()} for your albums.")
    }
}

/** A colour of its own for each name, always the same one. */
private fun hue(name: String) = name.fold(17) { h, c -> (h * 31 + c.code) % 360 }

@Composable
private fun Values(model: AppModel, list: List<Pair<Browsed, String>>, none: String) {
    if (list.isEmpty()) return Empty(none)
    LazyVerticalGrid(
        GridCells.Adaptive(150.dp), Modifier.fillMaxSize(), contentPadding = PaddingValues(gap),
        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        items(list, key = { it.first.key }) { (b, about) ->
            Column(
                Modifier.clip(RoundedCornerShape(10.dp)).background(Color.hsl(hue(b.name).toFloat(), 0.42f, 0.27f)).clickable { model.open(Page.BrowseAlbums(b)) }.heightIn(min = 64.dp).padding(12.dp),
                Arrangement.Center,
            ) {
                Text(b.name, color = Color.White, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (about.isNotEmpty()) Text(about, color = Color.White.copy(alpha = 0.75f), style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
fun BrowseAlbumsPage(model: AppModel, b: Browsed) {
    val albums by model.albums.collectAsState()
    val all = (albums as? Load.Ready)?.value.orEmpty()
    val read = { when (b.field) { "year" -> emptySet(); "compilations" -> model.parts.library.compilations(); else -> model.parts.library.browseAlbums(b.field, b.key) } }
    val keys by model.load("browse/${b.field}/${b.key}", read = read).collectAsState()
    if (albums !is Load.Ready) return Loaded(albums, model::refreshLibrary) {}
    Loaded(keys, { model.reload("browse/${b.field}/${b.key}", read) }) { set ->
        val list = remember(all, set) { all.filter { if (b.field == "year") "${it.year}" == b.key else it.key in set || b.field == "compilations" && it.various } }
        Column {
            Row(Modifier.padding(horizontal = gap), verticalAlignment = Alignment.CenterVertically) {
                Text(count(list.size, "album"), Modifier.weight(1f), color = Colors.text2)
                if (b.field != "compilations") {
                    val pin = Pinned.browse(b)
                    val pinned = model.isPinned(pin)
                    Action(Icons.Pin, if (pinned) "Unpin from Home" else "Pin to Home", tint = if (pinned) Colors.accentText else Colors.text) { model.pin(pin) }
                }
                Action(Icons.Shuffle, "Shuffle", enabled = list.isNotEmpty()) {
                    val mine = list.mapTo(HashSet()) { it.key }
                    model.playFrom(shuffle = true) { model.parts.library.songs().filter { it.albumKey in mine } }
                }
            }
            if (list.isEmpty()) Empty("There are no albums here now.") else AlbumGrid(model, list)
        }
    }
}

/** [songs] with the most plays ("most"), the best ratings ("rated") or the newest ("new") first. */
internal fun top(songs: List<Track>, by: String): List<Track> = when (by) {
    "new" -> songs.sortedByDescending { it.added }
    "most" -> songs.filter { it.plays > 0 }.sortedByDescending { it.plays }
    else -> songs.filter { it.rating > 0 }.sortedByDescending { it.rating }
}

/** The songs played most, rated highest or added last. */
@Composable
fun TopSongsPage(model: AppModel, by: String) {
    val read = { model.parts.library.songs() }
    val songs by model.load("songs", read = read).collectAsState()
    Loaded(songs, { model.reload("songs", read) }) { all ->
        val list = remember(all, by) {
            top(all, by).take(200)
        }
        if (list.isEmpty()) Empty(when (by) { "most" -> "Songs you play show here."; "new" -> "There are no songs in this library yet."; else -> "Songs you give stars show here." })
        else LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(gap)) {
            itemsIndexed(list, key = { _, t -> t.key }) { i, t ->
                SongRow(model, t, number = i + 1, subtitle = listOf(t.artist, when (by) { "most" -> count(t.plays, "play"); "new" -> t.album; else -> "${stars(t.rating)} stars" }).joinToString(" • ")) { model.player.play(list, i) }
            }
        }
    }
}
