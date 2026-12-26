package com.plexora.app.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import com.plexora.app.LibraryTab
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import com.plexora.app.AppModel
import com.plexora.app.Load
import com.plexora.app.Page
import com.plexora.core.Album
import com.plexora.core.DownloadKind
import com.plexora.core.Favourites
import com.plexora.core.HomePart
import com.plexora.core.Pinned
import com.plexora.core.Playlist
import com.plexora.core.Track
import java.time.LocalDate
import kotlin.random.Random

/** A section of Home: its name, what it's for on the Customize page, and how it comes. */
class HomeSection(val title: String, val about: String, val icon: ImageVector, val look: String = "row", val card: String = "cover", val rows: Int = 1, val fixed: Boolean = false)

fun homeSection(id: String): HomeSection = when (id) {
    "shortcuts" -> HomeSection("Buttons", "Shuffle, stats, Wishlist and friends", Icons.Shuffle, fixed = true)
    "live" -> HomeSection("Friends listening now", "When there are any", Icons.People, fixed = true)
    "mixes" -> HomeSection("Mixes for you", "New every day", Icons.Sparkle)
    "pinned" -> HomeSection("Pinned", "What you pin with its \u22ee menu", Icons.Pin)
    "quick" -> HomeSection("Quick picks", "What you played lately, and what's new", Icons.Grid, "grid", "list", 4)
    "heroes" -> HomeSection("Highlights", "Big cards about your library", Icons.Image, fixed = true)
    "songs" -> HomeSection("New songs", "The ones added last", Icons.Tracks, "row", "list", 4)
    "flow" -> HomeSection("Cover Flow", "Covers to flick through: favourites, or all of them", Icons.Album)
    "favorites" -> HomeSection("Favourite playlists", "What you make a favourite with its \u22ee menu", Icons.Heart, "grid", "list", 4)
    "favArtists" -> HomeSection("Favourite artists", "What you make a favourite with its \u22ee menu", Icons.Heart)
    "recent" -> HomeSection("Recently added", "Albums", Icons.Album)
    "played" -> HomeSection("Played lately", "Songs", Icons.History)
    "playlists" -> HomeSection("Playlists", "The ones changed last", Icons.Playlist, "grid", "list", 6)
    "again" -> HomeSection("Albums you played lately", "", Icons.History)
    "most" -> HomeSection("Most played", "Songs", Icons.Chart, "row", "list", 4)
    "rated" -> HomeSection("Top rated", "Songs", Icons.Star, "row", "list", 4)
    "rediscover" -> HomeSection("Rediscover", "Other albums every day", Icons.Copies)
    else -> HomeSection("Downloaded", "Playlists and albums on this phone", Icons.Download, "grid", "list", 4)
}

/** One thing in a section. */
internal class Card(val key: String, val title: String, val about: String, val thumb: String, val icon: ImageVector = Icons.Tracks, val menu: (@Composable (() -> Unit) -> Unit)? = null, val open: () -> Unit)

private fun albumCards(model: AppModel, list: List<Album>) = list.map { a ->
    Card(a.key, a.title, listOf(a.artist, if (a.year > 0) "${a.year}" else "").filter { it.isNotEmpty() }.joinToString(" • "), a.thumb, Icons.Album, { AlbumMenu(model, a, it) }) { model.open(Page.AlbumPage(a)) }
}

private fun songCards(model: AppModel, list: List<Track>) = list.mapIndexed { i, t ->
    Card(t.key, t.title, t.artist, t.thumb, menu = { SongMenu(model, t, onClose = it) }) { model.player.play(list, i) }
}

private fun playlistCards(model: AppModel, list: List<Playlist>) = list.map { p ->
    Card(p.key, p.title, listOf(count(p.songs, "song"), length(p.seconds)).joinToString(" • "), p.thumb, Icons.Playlist, { close -> Pinned.playlist(p).let { x -> Menu(p.title, "", listOf(favourItem(model, x), pinItem(model, x)), close, p.thumb) } }) { model.open(Page.PlaylistPage(p)) }
}

/** What's pinned, while it's in the library. */
private fun pinCard(model: AppModel, p: Pinned, all: List<Album>, lists: List<Playlist>): Card? = when (p.t) {
    "album" -> all.find { it.key == p.key }?.let { albumCards(model, listOf(it)).single() }
    "playlist" -> lists.find { it.key == p.id }?.let { playlistCards(model, listOf(it)).single() }
    "artist" -> all.find { it.artist == p.id && it.artistKey.isNotEmpty() }?.let { artistCard(model, it) }
    else -> p.browsed?.let { b ->
        Card(p.id, p.name, p.sub, "", Icons.Tag, { close -> Menu(p.name, "", listOf(pinItem(model, p)), close) }) { model.open(Page.BrowseAlbums(b)) }
    }
}

private fun artistCard(model: AppModel, a: Album) = Card(
    a.artistKey, a.artist, "Artist", a.thumb, Icons.Artist,
    { close -> Pinned.artist(a.artist).let { x -> Menu(a.artist, "", listOf(favourItem(model, x), pinItem(model, x)), close, a.thumb) } },
) { model.open(Page.ArtistPage(a.artistKey, a.artist)) }

/** The menu's choice to make it a favourite, or not one any more. */
fun favourItem(model: AppModel, p: Pinned) = (p in model.favourites).let { on ->
    MenuItem(Icons.Heart, if (on) "Remove from favourites" else "Add to favourites") { model.favour(p) }
}

/** What Cover Flow shows. With no favourites yet, all of them. */
private fun flowCards(model: AppModel, part: HomePart, favs: Favourites, all: List<Album>, lists: List<Playlist>): List<Card> {
    val fav = part.pick != "all"
    return when (part.src) {
        "al" -> favs.al.mapNotNull { k -> all.find { "plex:${it.key}" == k } }.takeIf { fav && it.isNotEmpty() }.let { albumCards(model, it ?: all) }
        "ar" -> all.filter { it.artistKey.isNotEmpty() }.distinctBy { it.artistKey }.let { a ->
            (favs.ar.mapNotNull { n -> a.find { it.artist == n } }.takeIf { fav && it.isNotEmpty() } ?: a).map { artistCard(model, it) }
        }
        else -> playlistCards(model, favs.pl.mapNotNull { k -> lists.find { it.key == k } }.takeIf { fav && it.isNotEmpty() } ?: lists)
    }
}

/** The menu's choice to pin it to Home, or take it off. */
fun pinItem(model: AppModel, p: Pinned) = MenuItem(Icons.Pin, if (model.isPinned(p)) "Unpin from Home" else "Pin to Home") { model.pin(p) }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomePage(model: AppModel) {
    val albums by model.albums.collectAsState()
    val playlists by model.playlists.collectAsState()
    val downloads by model.downloads.collectAsState()
    val look = model.look
    val all = (albums as? Load.Ready)?.value.orEmpty()
    val lists = (playlists as? Load.Ready)?.value.orEmpty()
    PullToRefreshBox(model.refreshing && albums is Load.Ready, model::refreshLibrary) {
        LazyColumn(Modifier.fillMaxSize()) {
            if (look.banner) item(key = "banner") { HomeBanner(model, all, lists, downloads.items) }
            item(key = "top") { Spacer(Modifier.height(gap)) }
            model.update?.let { item(key = "update") { Column(Modifier.padding(horizontal = gap)) { UpdateRow(model, it) } } }
            for (part in look.home) if (part.on) item(key = part.id) {
                Section(model, part, all, lists)
            }
            item(key = "edit") {
                TextButton({ model.open(Page.Customize("home")) }, Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                    Icon(Icons.Grid, null, Modifier.size(18.dp), tint = Colors.text2)
                    Text("Edit Home", Modifier.padding(start = 8.dp), color = Colors.text2)
                }
            }
        }
    }
}

@Composable
private fun Section(model: AppModel, part: HomePart, all: List<Album>, lists: List<Playlist>) {
    val title = part.title ?: homeSection(part.id).title
    when (part.id) {
        "shortcuts" -> Shortcuts(model)
        "live" -> if (model.listening.isNotEmpty()) Column(Modifier.padding(horizontal = gap)) {
            SectionTitle(title)
            for (l in model.listening) ListeningRow(model, l)
        }
        "quick" -> {
            val heard by model.player.heard.collectAsState()
            val favs = if (model.look.home.any { it.id == "favorites" && it.on }) model.favourites.pl else emptyList()
            Cards(part, title, remember(heard, all, lists, favs) {
                val by = all.associateBy { it.key }
                val albums = ArrayDeque((heard.map { it.track.albumKey }.distinct().mapNotNull(by::get).take(12) + all.sortedByDescending { it.added }.take(24)).distinct())
                val more = ArrayDeque(lists.filter { it.key !in favs })
                buildList {
                    // (a playlist after every two albums)
                    while (size < 24 && (albums.isNotEmpty() || more.isNotEmpty())) {
                        if (more.isNotEmpty() && (size % 3 == 2 || albums.isEmpty())) add(playlistCards(model, listOf(more.removeFirst())).single())
                        else if (albums.isNotEmpty()) add(albumCards(model, listOf(albums.removeFirst())).single())
                        else break
                    }
                }
            })
        }
        "heroes" -> if (all.isNotEmpty()) Highlights(model, part, all, lists)
        "flow" -> {
            val favs = model.favourites
            CoverFlow(remember(part.src, part.pick, favs, all, lists) { flowCards(model, part, favs, all, lists).distinctBy { it.key }.take(200) }, title, part.wide ?: 1f)
        }
        "favorites" -> {
            val favs = model.favourites.pl
            Cards(part, title, remember(favs, lists) { playlistCards(model, favs.mapNotNull { k -> lists.find { it.key == k } }) }, "All playlists") { model.openMain(Page.Playlists) }
        }
        "favArtists" -> {
            val favs = model.favourites.ar
            Cards(part, title, remember(favs, all) { favs.mapNotNull { n -> all.find { it.artist == n && it.artistKey.isNotEmpty() } }.map { artistCard(model, it) } })
        }
        "mixes" -> {
            val mixes by model.mixes.collectAsState()
            val list = (mixes as? Load.Ready)?.value.orEmpty()
            Cards(part, title, list.map { m -> Card(m.title, m.title, m.artists, m.thumb) { model.open(Page.MixPage(m)) } }, "New mixes") { model.newMixes() }
        }
        "recent" -> {
            val albums by model.albums.collectAsState()
            if (albums is Load.Ready) {
                val recent = remember(all) { albumCards(model, all.sortedByDescending { it.added }.take(30)) }
                Cards(part, title, recent, "See all") { model.openMain(Page.Library()) }
                if (all.isEmpty()) Empty("There are no albums in this library yet.")
            } else {
                SectionTitle(title, Modifier.padding(horizontal = gap))
                Loaded(albums, model::refreshLibrary) {}
            }
        }
        "pinned" -> {
            val pins = model.pins
            Cards(part, title, remember(pins, all, lists) { pins.mapNotNull { pinCard(model, it, all, lists) } })
        }
        "rediscover" -> {
            val today = LocalDate.now().toEpochDay()
            Cards(part, title, remember(all, today) { albumCards(model, all.sortedBy { it.key }.shuffled(Random(today)).take(24)) })
        }
        "played", "again" -> {
            val heard by model.player.heard.collectAsState()
            val cards = remember(heard, all, part.id) {
                if (part.id == "played") songCards(model, heard.map { it.track }.distinctBy { it.key }.take(24))
                else all.associateBy { it.key }.let { by -> albumCards(model, heard.map { it.track.albumKey }.distinct().mapNotNull(by::get).take(24)) }
            }
            Cards(part, title, cards)
        }
        "most", "rated", "songs" -> {
            val read = { model.parts.library.songs() }
            val songs by model.load("songs", read = read).collectAsState()
            val list = (songs as? Load.Ready)?.value.orEmpty()
            Cards(part, title, remember(list, part.id) {
                songCards(model, top(list, if (part.id == "songs") "new" else part.id).take(24))
            }, "See all") { model.open(Page.TopSongs(if (part.id == "songs") "new" else part.id)) }
        }
        "playlists" -> {
            val playlists by model.playlists.collectAsState()
            if (playlists is Load.Ready) {
                Cards(part, title, remember(lists) { playlistCards(model, lists.sortedByDescending { it.updated }.take(24)) }, "See all") { model.openMain(Page.Playlists) }
            } else {
                SectionTitle(title, Modifier.padding(horizontal = gap))
                Loaded(playlists, { model.reloadPlaylists() }) {}
            }
        }
        else -> {
            val downloads by model.downloads.collectAsState()
            val cards = remember(downloads.items, all, lists) {
                playlistCards(model, downloads.items.filter { it.kind == DownloadKind.PLAYLIST }.mapNotNull { d -> lists.find { it.key == d.key } }) +
                    albumCards(model, downloads.items.filter { it.kind == DownloadKind.ALBUM }.mapNotNull { d -> all.find { it.key == d.key } })
            }
            Cards(part, title, cards, "See all") { model.openMain(Page.Downloads) }
        }
    }
}

@Composable
private fun Shortcuts(model: AppModel) = Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = gap).padding(bottom = 12.dp), Arrangement.spacedBy(8.dp)) {
    @Composable
    fun one(icon: ImageVector, text: String, page: Page) = FilledTonalButton({ model.open(page) }, contentPadding = PaddingValues(horizontal = 16.dp)) {
        Icon(icon, null, Modifier.size(20.dp))
        Spacer(Modifier.width(8.dp))
        Text(text)
    }
    Button(model::shuffleAll, contentPadding = PaddingValues(horizontal = 16.dp)) {
        Icon(Icons.Shuffle, null, Modifier.size(20.dp))
        Spacer(Modifier.width(8.dp))
        Text("Shuffle")
    }
    one(Icons.Chart, "Stats", Page.Stats)
    one(Icons.Bookmark, "Wishlist", Page.Wishlist)
    one(Icons.People, "Friends", Page.Friends)
}

/** Big cards: the library, its playlists and its artists. */
@Composable
private fun Highlights(model: AppModel, part: HomePart, all: List<Album>, lists: List<Playlist>) {
    class Big(val kind: String, val title: String, val about: String, val thumb: String, val open: () -> Unit)
    val cards = remember(all, lists) {
        val artists = all.distinctBy { it.artist }
        val newest = all.maxBy { it.added }
        listOfNotNull(
            Big("Library", count(all.size, "album"), artists.take(8).joinToString(", ") { it.artist }, newest.thumb) { model.openMain(Page.Library()) },
            lists.firstOrNull()?.let { l -> Big("Playlists", count(lists.size, "playlist"), lists.take(8).joinToString(", ") { it.title }, l.thumb) { model.openMain(Page.Playlists) } },
            Big("Artists", count(artists.size, "artist"), artists.drop(8).ifEmpty { artists }.take(8).joinToString(", ") { it.artist }, artists.last().thumb) { model.openMain(Page.Library(LibraryTab.ARTISTS)) },
        )
    }
    if (part.title != null) SectionTitle(part.title.orEmpty(), Modifier.padding(horizontal = gap))
    BoxWithConstraints(Modifier.padding(bottom = 18.dp)) {
        val width = minOf(maxWidth * 0.86f, 420.dp)
        LazyRow(contentPadding = PaddingValues(horizontal = gap), horizontalArrangement = Arrangement.spacedBy(gap)) {
            items(cards, key = { it.kind }) { c ->
                Box(Modifier.size(width, width * 0.46f).clip(RoundedCornerShape(16.dp)).clickable(onClick = c.open)) {
                    CoverImage(c.thumb, 800, Modifier.fillMaxSize(), 0.dp)
                    Column(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.25f), Color.Black.copy(alpha = 0.85f)))).padding(16.dp), Arrangement.Bottom) {
                        Text(c.kind, color = Color.White.copy(alpha = 0.8f), style = MaterialTheme.typography.labelLarge)
                        Text(c.title, color = Color.White, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                        OneLine(c.about, color = Color.White.copy(alpha = 0.8f), small = true)
                    }
                }
            }
        }
    }
}

/** A section's cards in the layout picked for it. */
@Composable
private fun Cards(part: HomePart, title: String, cards: List<Card>, more: String = "", onMore: () -> Unit = {}) {
    if (cards.isEmpty()) return
    val usual = homeSection(part.id)
    val list = (part.card ?: usual.card) == "list"
    val rows = part.rows ?: usual.rows
    val wide = part.wide ?: 1f
    Column(Modifier.padding(bottom = 12.dp)) {
        SectionTitle(title, Modifier.padding(horizontal = gap)) { if (more.isNotEmpty()) TextButton(onMore) { Text(more) } }
        BoxWithConstraints {
            val room = maxWidth - gap * 2
            val best = (if (list) 300.dp else 148.dp) * wide
            val fit = part.cols?.takeIf { it > 0 } ?: ((room + gap) / (best + gap)).toInt().coerceAtLeast(if (list) 1 else 2)
            if ((part.look ?: usual.look) == "grid") {
                Column(Modifier.padding(horizontal = gap), Arrangement.spacedBy(if (list) 0.dp else gap)) {
                    for (line in cards.take(rows * fit).chunked(fit)) Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                        for (c in line) One(c, list, Modifier.weight(1f))
                        repeat(fit - line.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            } else {
                // (a card that ends past the edge shows there's more to the side)
                val width = part.cols?.takeIf { it > 0 }?.let { (room - gap * it) / (it + 0.25f) } ?: minOf(best, room * 0.86f)
                val state = rememberLazyListState()
                val lean = if (part.move == "elastic") leaning(state) else null
                LazyRow(state = state, contentPadding = PaddingValues(horizontal = gap), horizontalArrangement = Arrangement.spacedBy(gap)) {
                    itemsIndexed(cards.chunked(rows), key = { _, c -> c[0].key }) { i, column ->
                        Column(Modifier.width(width).moves(part.move, state, i, lean), Arrangement.spacedBy(if (list) 0.dp else gap)) { for (c in column) One(c, list, Modifier.fillMaxWidth()) }
                    }
                }
            }
        }
    }
}

@Composable
private fun One(c: Card, list: Boolean, modifier: Modifier) {
    var menu by remember { mutableStateOf(false) }
    val hold = if (c.menu == null) null else ({ menu = true })
    if (list) ItemRow(c.title, c.about, modifier, lead = { CoverImage(c.thumb, 200, Modifier.size(52.dp), placeholder = c.icon) }, onLongClick = hold, onClick = c.open)
    else Tile(c.title, c.about, c.thumb, modifier, hold, c.open)
    if (menu) c.menu?.invoke { menu = false }
}
