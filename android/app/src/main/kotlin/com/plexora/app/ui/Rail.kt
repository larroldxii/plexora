package com.plexora.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.plexora.app.AppModel
import com.plexora.app.LibraryTab
import com.plexora.app.Load
import com.plexora.app.Page
import com.plexora.core.Album

/** The list a page was opened from, smaller, beside it on a Fold on its side (railHtml in ui/js/02-shell.js). */
@Composable
internal fun Rail(model: AppModel, list: Page) {
    val albums by model.albums.collectAsState()
    val all = (albums as? Load.Ready)?.value.orEmpty()
    val q = model.finding.trim().lowercase()
    val line = Colors.line
    val playlists by model.playlists.collectAsState()
    val lists = (playlists as? Load.Ready)?.value.orEmpty()
    val browsed = (list as? Page.BrowseAlbums)?.let { browsedAlbums(model, it.what, all) }
    val values = (list as? Page.Browse)?.let { browseValues(model, it.field, all) }
    val tiles = if (list == Page.Library(LibraryTab.BROWSE)) libraryTiles(model) else null
    LazyColumn(
        Modifier.fillMaxSize().background(Colors.bg).drawBehind { drawLine(line, Offset(size.width, 0f), Offset(size.width, size.height), 1.dp.toPx()) }.statusBarsPadding().navigationBarsPadding(),
        contentPadding = PaddingValues(start = 14.dp, end = 12.dp, top = 14.dp, bottom = 40.dp),
    ) {
        when {
            list == Page.Library(LibraryTab.ALBUMS) -> {
                val l = all.filter { q.isEmpty() || q in it.title.lowercase() || q in it.artist.lowercase() }
                head("Albums", count(l.size, "album"))
                covers(l.map { it.card(model) })
            }
            list == Page.Library(LibraryTab.ARTISTS) -> {
                val l = artistsOf(all).filter { q.isEmpty() || q in it.name.lowercase() }
                head("Artists", count(l.size, "artist"))
                covers(l.map { it.card(model) }, round = true)
            }
            tiles != null -> {
                head("Library", "")
                items(tiles) { t -> Named(t.name, model.page == t.page, t.icon) { model.open(t.page) } }
            }
            values != null -> {
                head(browseTitle((list as Page.Browse).field), "%,d".format(values.size))
                items(values) { (v, _) -> Named(v.name, (model.page as? Page.BrowseAlbums)?.what == v, dash = hue(v.name)) { model.open(Page.BrowseAlbums(v)) } }
            }
            browsed != null -> {
                head((list as Page.BrowseAlbums).what.name, count(browsed.size, "album"))
                covers(browsed.map { it.card(model) })
            }
            list == Page.Playlists || list == Page.Downloads -> {
                head(if (list == Page.Playlists) "Playlists" else "Downloads", count(lists.size, "playlist"))
                rows(model, lists)
            }
            else -> {
                head("Search", if (q.isEmpty()) "" else "“${model.finding.trim()}”")
                if (q.isEmpty()) return@LazyColumn
                val artists = artistsOf(all).filter { q in it.name.lowercase() }.take(12)
                val found = all.filter { q in it.title.lowercase() || q in it.artist.lowercase() }.take(24)
                val pls = lists.filter { q in it.title.lowercase() }.take(8)
                if (artists.isNotEmpty()) { section("Artists"); covers(artists.map { it.card(model) }, round = true) }
                if (found.isNotEmpty()) { section("Albums"); covers(found.map { it.card(model) }) }
                if (pls.isNotEmpty()) { section("Playlists"); rows(model, pls) }
            }
        }
    }
}

private class RailCard(val title: String, val about: String, val thumb: String, val on: Boolean, val open: () -> Unit)

private fun Album.card(model: AppModel) = RailCard(title, artist, thumb, (model.page as? Page.AlbumPage)?.album?.key == key) { model.open(Page.AlbumPage(this)) }
private fun ArtistEntry.card(model: AppModel) = RailCard(name, count(albums.size, "album"), albums.last().thumb, (model.page as? Page.ArtistPage)?.key == key) { if (key.isNotEmpty()) model.open(Page.ArtistPage(key, name)) }

private fun LazyListScope.head(title: String, n: String) = item {
    Row(Modifier.padding(start = 4.dp, end = 4.dp, top = 8.dp, bottom = 14.dp), Arrangement.spacedBy(10.dp)) {
        Words(title, Modifier.weight(1f, false).alignByBaseline(), 20f, 700, lines = 1)
        Words(n, Modifier.alignByBaseline(), 13f, color = Colors.text3, lines = 1)
    }
}

private fun LazyListScope.section(title: String) = item { Words(title.uppercase(), Modifier.padding(start = 4.dp, end = 4.dp, top = 14.dp, bottom = 10.dp), 12f, 600, Colors.text3, spacing = 1f) }

private fun LazyListScope.covers(all: List<RailCard>, round: Boolean = false) = items(all.chunked(3)) { row ->
    Row(Modifier.padding(bottom = 14.dp), Arrangement.spacedBy(10.dp)) {
        for (c in row) Column(
            Modifier.weight(1f).clip(RoundedCornerShape(10.dp)).background(if (c.on) Colors.raised else Color.Transparent).clickable(onClick = c.open).padding(4.dp),
            horizontalAlignment = if (round) Alignment.CenterHorizontally else Alignment.Start,
        ) {
            val corner = if (round) 200.dp else 8.dp
            CoverImage(c.thumb, 200, Modifier.fillMaxWidth().aspectRatio(1f).then(if (c.on) Modifier.border(2.dp, Colors.text, RoundedCornerShape(corner)) else Modifier), corner, if (round) Icons.Artist else Icons.Album)
            Words(c.title, Modifier.padding(top = 6.dp), 12.5f, 600, lines = 1, align = if (round) TextAlign.Center else null)
            Words(c.about, size = 11.5f, color = Colors.text3, lines = 1)
        }
        repeat(3 - row.size) { Box(Modifier.weight(1f)) }
    }
}

private fun LazyListScope.rows(model: AppModel, all: List<com.plexora.core.Playlist>) = items(all) { p ->
    val on = (model.page as? Page.PlaylistPage)?.playlist?.key == p.key
    Row(
        Modifier.fillMaxWidth().padding(bottom = 2.dp).clip(RoundedCornerShape(10.dp)).background(if (on) Colors.raised else Color.Transparent).clickable { model.open(Page.PlaylistPage(p)) }.padding(horizontal = 8.dp, vertical = 7.dp),
        Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
    ) {
        CoverImage(p.thumb, 200, Modifier.size(48.dp), 8.dp, Icons.Playlist)
        Column {
            Words(p.title, size = 14f, weight = 600, lines = 1)
            Words(count(p.songs, "song"), size = 12.5f, color = Colors.text3, lines = 1)
        }
    }
}

@Composable
private fun Named(name: String, on: Boolean, icon: ImageVector? = null, dash: Int? = null, open: () -> Unit) = Row(
    Modifier.fillMaxWidth().padding(bottom = 2.dp).clip(RoundedCornerShape(10.dp)).background(if (on) Colors.raised else Color.Transparent).clickable(onClick = open).heightIn(min = 46.dp).padding(horizontal = 10.dp, vertical = 7.dp),
    Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
) {
    if (icon != null) Icon(icon, null, Modifier.size(20.dp), if (on) Colors.text else Colors.text2)
    if (dash != null) Box(Modifier.width(4.dp).height(20.dp).clip(RoundedCornerShape(2.dp)).background(Color.hsl(dash.toFloat(), 0.55f, 0.55f)))
    Words(name, size = 14.5f, weight = 600, lines = 1)
}
