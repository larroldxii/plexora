package com.plexora.app.ui

import android.graphics.ColorMatrix as Matrix
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.gestures.snapping.SnapPosition
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.plexora.app.AppModel
import com.plexora.app.Cover
import com.plexora.app.LibraryTab
import com.plexora.app.Load
import com.plexora.app.Page
import com.plexora.app.openLink
import com.plexora.core.Album
import com.plexora.core.DownloadKind
import com.plexora.core.HomePart
import com.plexora.core.Listening
import com.plexora.core.Mix
import com.plexora.core.Music
import com.plexora.core.NewAlbum
import com.plexora.core.Pinned
import com.plexora.core.Playlist
import com.plexora.core.Track
import com.plexora.core.wishId
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import kotlin.math.ceil
import kotlin.random.Random

/** One thing in a section. */
internal class Card(
    val key: String, val title: String, val about: String, val thumb: String, val icon: ImageVector = Icons.Tracks,
    val round: Boolean = false,
    /** Without a picture: a tile in a colour of its own. */
    val hue: Int? = null,
    /** It's kept on this device. */
    val saved: Boolean = false,
    /** A song, with its stars where that's what the section is about. */
    val song: Track? = null, val stars: Int = 0,
    /** An album to get: a button puts it on the Wishlist. */
    val wish: Music? = null,
    val menu: (@Composable (() -> Unit) -> Unit)? = null,
    val open: () -> Unit,
)

private fun albumCard(model: AppModel, a: Album) =
    Card(a.key, a.title, listOf(a.artist, if (a.year > 0) "${a.year}" else "").filter { it.isNotEmpty() }.joinToString(" • "), a.thumb, Icons.Album, menu = { AlbumMenu(model, a, it) }) { model.open(Page.AlbumPage(a)) }

private fun playlistCard(model: AppModel, p: Playlist, list: Boolean, saved: Boolean) =
    Card("playlist${p.key}", p.title, listOf(count(p.songs, "song"), if (list && p.seconds > 0) length(p.seconds) else "").filter { it.isNotEmpty() }.joinToString(" • "), p.thumb, Icons.Playlist, saved = saved, menu = { PinnedMenu(model, Pinned.playlist(p), p.thumb, it) }) { model.open(Page.PlaylistPage(p)) }

private fun artistCard(model: AppModel, name: String, albums: List<Album>) = (albums.firstOrNull { it.thumb.isNotEmpty() } ?: albums[0]).let { a ->
    Card("artist$name", name, count(albums.size, "album"), a.thumb, Icons.Artist, round = true, menu = { PinnedMenu(model, Pinned.artist(name), a.thumb, it) }) {
        model.open(if (a.artistKey.isNotEmpty()) Page.ArtistPage(a.artistKey, name) else Page.AlbumPage(a))
    }
}

private fun songCards(model: AppModel, list: List<Track>, id: String, ratings: Map<String, Int>) = list.mapIndexed { i, t ->
    Card("song${t.key}", t.title, t.artist + if (id == "most") " · ${count(t.plays, "play")}" else "", t.thumb, song = t, stars = if (id == "rated") ratings[t.key] ?: t.rating else 0, menu = { SongMenu(model, t, onClose = it) }) { model.player.play(list, i) }
}

/** What Deezer is sent, and when: said wherever it can be turned on. */
internal const val NEW_MUSIC_SENT = "Plexora asks Deezer, a music service, about once a day. Deezer is sent the names of your favourite (♥) artists, and nothing about you or your library."

private fun newCard(model: AppModel, a: NewAlbum) =
    Card("new${a.artist}|${a.title}|${a.url}", a.title, listOf(outOn(a.date), a.artist).filter { it.isNotEmpty() }.joinToString(" • "), a.cover, Icons.Album, wish = a.music, menu = { NewMenu(model, a, it) }) { if (a.url.isNotEmpty()) model.openShared(a.url) }

@Composable
private fun NewMenu(model: AppModel, a: NewAlbum, onClose: () -> Unit) {
    val wishes by model.wishes.collectAsState()
    val context = LocalContext.current
    Menu(a.title, a.artist, buildList {
        add(wishItem(model, a.music, a.music in wishes))
        if (a.url.isNotEmpty()) add(MenuItem(Icons.Globe, "Open in Deezer") { openLink(context, a.url) })
    }, onClose, a.cover)
}

private fun wishItem(model: AppModel, m: Music, on: Boolean) =
    MenuItem(if (on) Icons.Check else Icons.Bookmark, if (on) "Take off your Wishlist" else "Add to your Wishlist") { if (on) model.unwish(setOf(m.wishId)) else model.wish(listOf(m)) }

/** "4 Dec", or "Out 30 Jan" when it's still to come. (No year: they're all from the last one.) */
internal fun outOn(date: String, today: LocalDate = LocalDate.now()): String {
    val d = try { LocalDate.parse(date) } catch (e: DateTimeParseException) { return "" }
    val text = d.format(DateTimeFormatter.ofPattern("d MMM"))
    return if (d > today) "Out $text" else text
}

/** The round button that puts a card's album on the Wishlist, or takes it off. */
@Composable
private fun WishButton(model: AppModel, m: Music, modifier: Modifier = Modifier) {
    val wishes by model.wishes.collectAsState()
    val item = wishItem(model, m, m in wishes)
    val on = m in wishes
    Box(modifier.size(48.dp).clip(CircleShape).clickable(onClickLabel = null, role = Role.Button, onClick = item.onClick), Alignment.Center) {
        Box(Modifier.size(36.dp).background(if (on) Color.White else Color(0xAA000000), CircleShape), Alignment.Center) {
            Icon(item.icon, "${item.text}: ${m.title}", Modifier.size(18.dp), if (on) Color(0xFF111111) else Color.White)
        }
    }
}

/** What the section says when it has no new albums to show. */
@Composable
private fun NoNewAlbums(model: AppModel, side: Dp, onEdit: (HomeEdit) -> Unit) {
    val error = model.newAlbums?.error.orEmpty()
    val (text, button) = when {
        !model.newMusicOn -> "See new albums by your ♥ artists that you don't have yet. $NEW_MUSIC_SENT" to "Turn on"
        model.favourites.ar.isEmpty() -> "No favourite artists yet: tap ♥ on their page." to "Choose"
        error.isNotEmpty() -> "Couldn't look for new albums. $error${if (error.last() in ".?!") "" else "."}" to ""
        else -> "Nothing new in the last year that you don't have." to ""
    }
    Row(Modifier.padding(horizontal = side), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
        Icon(if (button == "Choose") Icons.Heart else Icons.Bell, null, Modifier.size(18.dp), Colors.text3)
        Words(text, Modifier.weight(1f), 13.5f, color = Colors.text3)
        if (button.isNotEmpty()) Btn(button, small = true) { if (button == "Turn on") model.showNewMusic(true) else onEdit(HomeEdit.Favourites(true)) }
    }
}

/** What's pinned, while it's in the library. */
private fun pinCard(model: AppModel, p: Pinned, all: List<Album>, lists: List<Playlist>): Card? {
    fun menu(thumb: String): @Composable (() -> Unit) -> Unit = { PinnedMenu(model, p, thumb, it) }
    return when (p.t) {
        "album" -> all.find { it.key == p.key }?.let { a -> Card("pin${p.id}", a.title, "Album · ${a.artist}", a.thumb, Icons.Album, menu = menu(a.thumb)) { model.open(Page.AlbumPage(a)) } }
        "playlist" -> lists.find { it.key == p.id }?.let { l -> Card("pin${p.id}", l.title, "Playlist · ${count(l.songs, "song")}", l.thumb, Icons.Playlist, menu = menu(l.thumb)) { model.open(Page.PlaylistPage(l)) } }
        "artist" -> all.filter { it.artist == p.id }.ifEmpty { null }?.let { a -> artistCard(model, p.id, a).run { Card("pin${p.id}", title, "Artist", thumb, icon, true, menu = menu(thumb), open = open) } }
        else -> p.browsed?.let { b -> Card("pin${p.id}", p.name, p.sub, "", if (b.field == "mood") Icons.Smile else if (b.field == "style") Icons.Layers else if (b.field == "year") Icons.Calendar else Icons.Tag, hue = hue(p.name), menu = menu("")) { model.open(Page.BrowseAlbums(b)) } }
    }
}

/** The menu of something pinned, or of a favourite. */
@Composable
private fun PinnedMenu(model: AppModel, p: Pinned, thumb: String, onClose: () -> Unit) =
    Menu(p.name, "", if (p.t == "playlist" || p.t == "artist") listOf(favourItem(model, p), pinItem(model, p)) else listOf(pinItem(model, p)), onClose, thumb)

/** The menu's choice to make it a favourite, or not one any more. */
fun favourItem(model: AppModel, p: Pinned) = (p in model.favourites).let { on ->
    MenuItem(Icons.Heart, if (on) "Remove from favourites" else "Add to favourites") { model.favour(p) }
}

/** The menu's choice to pin it to Home, or take it off. */
fun pinItem(model: AppModel, p: Pinned) = MenuItem(Icons.Pin, if (model.isPinned(p)) "Unpin from Home" else "Pin to Home") { model.pin(p) }

/** Changing Home: one section's layout, all of them, or what's a favourite. */
sealed interface HomeEdit {
    data object All : HomeEdit
    data class One(val id: String, val fromAll: Boolean = false) : HomeEdit
    data class Favourites(val artists: Boolean, val fromAll: Boolean = false) : HomeEdit
}

@Composable
fun HomePage(model: AppModel) {
    val look = model.look
    val albums by model.albums.collectAsState()
    val playlists by model.playlists.collectAsState()
    val downloads by model.downloads.collectAsState()
    val all = (albums as? Load.Ready)?.value.orEmpty()
    val lists = (playlists as? Load.Ready)?.value.orEmpty()
    val glass = look.glass != "off"
    val under = remember(look.banner && glass) { if (look.banner && glass) UnderTop(soft = true) else null }
    var bannerMenu by remember { mutableStateOf(false) }
    var sizing by remember { mutableStateOf(false) }
    var edit by remember { mutableStateOf<HomeEdit?>(null) }
    val scroll = rememberLazyListState()
    val card = LocalTurnedCard.current
    val scope = rememberCoroutineScope()
    // (a list keeps its place when something comes in above it)
    LaunchedEffect(look.banner) { if (look.banner && scroll.firstVisibleItemIndex == 1) scroll.scrollToItem(0) }
    LaunchedEffect(model.update != null) { if (model.update != null && !look.banner && scroll.firstVisibleItemIndex <= 1 && scroll.firstVisibleItemScrollOffset == 0) scroll.scrollToItem(0) }
    Paged(
        model, "Home", icon = Icons.Home, beside = true, under = under,
        actions = if (!look.banner) null else ({
            IconBtn(Icons.Search, "Search", size = 40.dp, tint = Colors.text) { model.finding = ""; model.open(Page.Search) }
            IconBtn(Icons.MoreV, "Banner options", size = 40.dp, tint = Colors.text) { bannerMenu = true }
        }),
    ) {
        Refreshable(model) {
            LoadedAlbums(model, albums) {
                val side = pageSide
                val edges = pageEdges()
                val shown = look.home.filter { it.on }
                val first = (if (look.banner) 1 else 0) + if (model.update != null) 1 else 0
                fun showSection(id: String) {
                    val i = shown.indexOfFirst { it.id == id }
                    if (i >= 0) scope.launch { scroll.animateScrollToItem(first + i) }
                }
                LazyColumn(Modifier.fillMaxSize().turnsBack(card), scroll, contentPadding = PaddingValues(top = if (look.banner) 0.dp else edges.calculateTopPadding(), bottom = edges.calculateBottomPadding())) {
                    if (look.banner) item(key = "banner") { HomeBanner(model, all, lists, downloads.items.count { it.kind == DownloadKind.PLAYLIST }, under, scroll) }
                    model.update?.let { item(key = "update") { Box(Modifier.padding(horizontal = side)) { UpdateRow(model, it) } } }
                    if (shown.isEmpty() && !look.banner) item { Nothing(Icons.Home, "Home is empty", "Every section of Home is turned off.") { Btn("Choose what Home shows", kind = Kind.PRIMARY) { edit = HomeEdit.All } } }
                    for ((i, part) in shown.withIndex()) item(key = part.id) {
                        Section(model, part, all, lists, i == 0 && !look.banner, { edit = it }) { edit = HomeEdit.One(part.id); showSection(part.id) }
                    }
                    if (shown.isNotEmpty() || look.banner) item(key = "edit") {
                        Box(Modifier.fillMaxWidth().padding(top = if (LocalNarrow.current) 26.dp else 34.dp, bottom = 6.dp), Alignment.Center) { Btn("Edit Home", icon = Icons.Grid, kind = Kind.GHOST) { edit = HomeEdit.All } }
                    }
                }
            }
        }
        if (sizing) BannerHeight(model) { sizing = false }
    }
    if (bannerMenu) BannerMenu(model, { sizing = true; scope.launch { scroll.animateScrollToItem(0) } }) { bannerMenu = false }
    edit?.let { HomeEditor(model, it) { e -> edit = e } }
}

/** What a section shows ([n] at most), or null while it's loading. */
@Composable
private fun cardsOf(model: AppModel, id: String, n: Int, list: Boolean, all: List<Album>, lists: List<Playlist>, turn: Int): List<Card>? {
    val downloads by model.downloads.collectAsState()
    val here = downloads.items.filter { it.kind == DownloadKind.PLAYLIST }.map { it.key }
    fun card(p: Playlist) = playlistCard(model, p, list, p.key in here)
    return when (id) {
        "quick" -> {
            val heard by model.player.heard.collectAsState()
            val favs = if (model.look.home.any { it.id == "favorites" && it.on }) model.favourites.pl else emptyList()
            remember(heard, all, lists, favs, n) {
                val by = all.associateBy { it.key }
                val albums = ArrayDeque((heard.map { it.track.albumKey }.distinct().mapNotNull(by::get).take(n) + all.sortedByDescending { it.added }.take(n)).distinct())
                val more = ArrayDeque(lists.filter { it.key !in favs })
                buildList {
                    // (a playlist after every two albums)
                    while (size < n && (albums.isNotEmpty() || more.isNotEmpty())) {
                        if (more.isNotEmpty() && (size % 3 == 2 || albums.isEmpty())) add(card(more.removeFirst()))
                        else if (albums.isNotEmpty()) add(albumCard(model, albums.removeFirst()))
                        else break
                    }
                }
            }
        }
        "favorites" -> model.favourites.pl.mapNotNull { k -> lists.find { it.key == k } }.map(::card)
        "playlists" -> lists.map(::card)
        "downloaded" -> here.mapNotNull { k -> lists.find { it.key == k } ?: downloads.items.find { it.key == k }?.let { Playlist(it.key, it.title, it.tracks.size, it.tracks.sumOf { t -> t.durationMs } / 1000, it.smart, it.thumb, "", 0) } }.map(::card)
        "favArtists" -> model.favourites.ar.mapNotNull { name -> all.filter { it.artist == name }.ifEmpty { null }?.let { artistCard(model, name, it) } }
        "newMusic" -> {
            LaunchedEffect(model.newMusicOn, model.favourites.ar, all) { model.findNewAlbums() }
            if (!model.newMusicOn || model.favourites.ar.isEmpty()) emptyList() else model.newAlbums?.albums?.map { newCard(model, it) }
        }
        "pinned" -> model.pins.mapNotNull { pinCard(model, it, all, lists) }
        "again", "played" -> {
            val heard by model.player.heard.collectAsState()
            remember(heard, all, id) {
                if (id == "played") songCards(model, heard.map { it.track }.distinctBy { it.key }.take(n), id, emptyMap())
                else all.associateBy { it.key }.let { by -> heard.map { it.track.albumKey }.distinct().mapNotNull(by::get).map { albumCard(model, it) } }
            }
        }
        "rediscover" -> {
            val today = LocalDate.now().toEpochDay()
            remember(all, today, turn, n) {
                val newest = all.sortedByDescending { it.added }.take(24).toSet()
                val pool = all.filter { it.thumb.isNotEmpty() && it !in newest }.takeIf { it.size >= n } ?: all
                pool.sortedBy { it.key }.shuffled(Random(today + turn * 7919L)).take(n).map { albumCard(model, it) }
            }
        }
        "recent", "most", "rated" -> {
            val songs by model.load("songs") { model.parts.library.songs() }.collectAsState()
            val ratings by model.ratings.collectAsState()
            when (val s = songs) {
                is Load.Ready -> remember(s, id, n, ratings) { songCards(model, top(s.value, if (id == "recent") "new" else id).take(n), id, ratings) }
                is Load.Loading -> null
                else -> emptyList()
            }
        }
        else -> emptyList()
    }?.take(n)
}

@Composable
private fun Section(model: AppModel, part: HomePart, all: List<Album>, lists: List<Playlist>, first: Boolean, onEdit: (HomeEdit) -> Unit, onLayout: () -> Unit) {
    val def = homeSection(part.id)
    val narrow = LocalNarrow.current
    val l = HomeLook(part, narrow)
    val side = pageSide
    var menu by remember { mutableStateOf(false) }
    var turn by rememberSaveable { mutableIntStateOf(0) }
    var songs by remember { mutableStateOf(emptyList<Track>()) }
    val title = part.title ?: def.name

    @Composable
    fun Head(name: String = title) = Row(
        Modifier.fillMaxWidth().padding(horizontal = side).padding(top = if (first) 10.dp else if (narrow) 24.dp else 34.dp, bottom = if (narrow) 10.dp else 14.dp), Arrangement.spacedBy(4.dp), Alignment.CenterVertically,
    ) {
        Words(name, Modifier.weight(1f), if (narrow) 19f else 22f, 700, lines = 1, line = 1.33f, spacing = -0.2f)
        if (def.all != null) Words("See all", Modifier.clip(CircleShape).clickable { model.open(def.all) }.padding(horizontal = 8.dp, vertical = 6.dp), 13.5f, 600, Colors.text2, 1)
        IconBtn(Icons.MoreV, "$title: layout and more") { menu = true }
    }
    if (def.kind == "flow") {
        val items = flowItems(model, l, all, lists)
        if (items.isEmpty()) return
        var now by remember { mutableStateOf("") }
        Column {
            if (l.head) Head(if (l.cap == "top") now.ifEmpty { title } else title) else if (!first) Spacer(Modifier.height(if (narrow) 26.dp else 34.dp))
            CoverFlow(model, items, l, { now = it }) { menu = true }
        }
    } else BoxWithConstraints(Modifier.fillMaxWidth()) {
        val room = maxWidth - side * 2
        val wide = Wide(l, part.id, room, narrow, model.look.covers)
        when (def.kind) {
            "hero" -> Column {
                if (part.title != null) Head() else if (!first) Spacer(Modifier.height(if (narrow) 24.dp else 30.dp))
                Heroes(model, l, all, lists, room, Modifier.padding(horizontal = side))
            }
            "mix" -> {
                val mixes by model.mixes.collectAsState()
                val list = (mixes as? Load.Ready)?.value.orEmpty().take(wide.count)
                if (list.isEmpty() && mixes !is Load.Loading) return@BoxWithConstraints
                Column {
                    Head()
                    if (list.isEmpty()) Wait("Making your mixes…")
                    else Laid(l, wide, list, { it.title }, false) { m, w -> if (l.list) ListCard(Card(m.title, m.title, m.artists, m.thumb) { model.open(Page.MixPage(m)) }, l, w, false) else MixCard(m, l, w) { model.open(Page.MixPage(m)) } }
                }
            }
            "friend" -> if (model.listening.isNotEmpty()) Column {
                Head()
                Laid(l, wide, model.listening.take(wide.count), { it.userId }, false) { f, _ -> LiveCard(model, f) }
            }
            "short" -> Column {
                Head()
                Laid(l, wide, shortcuts(model, all).take(wide.count), { it.key }, false) { c, w -> ListCard(c, l, w, true) }
            }
            else -> {
                val cards = cardsOf(model, part.id, wide.count, l.list, all, lists, turn)
                songs = cards.orEmpty().mapNotNull { it.song }
                val none = when (part.id) {
                    "favorites" -> if (lists.isEmpty()) null else "No favourite playlists yet: tap ♥ on one."
                    "favArtists" -> "No favourite artists yet: tap ♥ on their page."
                    "pinned" -> "Nothing pinned yet: use Pin to Home in any ⋮ menu."
                    else -> null
                }
                if (cards?.isEmpty() == true && none == null && def.kind != "new") return@BoxWithConstraints
                Column {
                    Head()
                    if (cards == null) Wait(if (def.kind == "new") "Looking for new albums…" else "Reading your songs…")
                    else if (cards.isEmpty() && def.kind == "new") NoNewAlbums(model, side, onEdit)
                    else if (cards.isEmpty()) Row(Modifier.padding(horizontal = side), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
                        Icon(if (part.id == "pinned") Icons.Pin else Icons.Heart, null, Modifier.size(18.dp), Colors.text3)
                        Words(none.orEmpty(), Modifier.weight(1f), 13.5f, color = Colors.text3)
                        if (part.id != "pinned") Btn("Choose", small = true) { onEdit(HomeEdit.Favourites(part.id == "favArtists")) }
                    } else Laid(l, wide, cards, { it.key }, def.kind == "quick") { c, w ->
                        if (def.kind == "quick") QuickCard(c, l) else if (!l.list) CoverCard(model, c, l) else if (c.song != null) SongCard(model, c, l, w) else ListCard(c, l, w, false, model)
                    }
                }
            }
        }
    }
    if (menu) SectionMenu(model, part, title, songs, onEdit, onLayout, { turn++ }) { menu = false }
}

@Composable
private fun Wait(text: String) = Row(Modifier.padding(horizontal = pageSide, vertical = 8.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
    CircularProgressIndicator(Modifier.size(16.dp), Colors.text2, 2.dp)
    Words(text, size = 14f, color = Colors.text2)
}

/** How wide a section's cards are in [room], and how many it shows (hsCols and hsCount). */
private class Wide(l: HomeLook, id: String, room: Dp, narrow: Boolean, covers: String) {
    private val quick = id == "quick"
    private val k = l.size * l.wide
    val gap = if (quick) 14.dp else if (l.list) if (narrow) 8.dp else 12.dp else if (narrow) 14.dp else 22.dp
    val cols: Int = if (l.cols > 0) l.cols else {
        val min = if (l.list) (if (quick) if (narrow) 150 else 240 else if (narrow) 280 else 320) * k
        else (if (narrow) 130 else 170) * k * when (covers) { "s" -> 0.8f; "l" -> 1.35f; else -> 1f }
        val g = if (l.list) 12 else if (narrow) 14 else 22
        ((room.value + g) / (min + g)).toInt().coerceAtLeast(1)
    }
    val card: Dp = when {
        !l.row -> (room - gap * (cols - 1)) / cols
        l.cols > 0 -> (room - gap * l.cols) / (l.cols + if (l.list) 0.12f else 0.3f)
        id == "mixes" && !l.list -> if (narrow) minOf(room * 0.96f, room * 0.46f * k) else 300.dp * k
        l.list -> if (narrow) minOf(room * 0.96f, room * 0.88f * k) else minOf(room, 340.dp * k)
        narrow -> (when (covers) { "s" -> 108; "l" -> 200; else -> 136 } * k).dp
        else -> (when (covers) { "s" -> 140; "l" -> 230; else -> 176 } * k).dp
    }
    val count = if (!l.row) l.rows * cols else (l.rows * if (l.list) maxOf(5, ceil(room.value / 300).toInt() + 1) else 16).coerceAtMost(60)
}

/** A section's cards, in a row that scrolls sideways or in a grid. */
@Composable
private fun <T> Laid(l: HomeLook, wide: Wide, all: List<T>, key: (T) -> String, quick: Boolean, one: @Composable (T, Dp) -> Unit) {
    val side = pageSide
    if (!l.row) Column(Modifier.padding(horizontal = side), Arrangement.spacedBy(wide.gap)) {
        for (row in all.chunked(wide.cols)) Row(horizontalArrangement = Arrangement.spacedBy(wide.gap)) { for (x in row) Box(Modifier.width(wide.card)) { one(x, wide.card) } }
    } else {
        val state = rememberLazyListState()
        val lean = if (l.move == "elastic") leaning(state) else null
        val middle = l.move in listOf("spot", "focus", "vinyl")
        val fling = rememberSnapFlingBehavior(state, if (middle) SnapPosition.Center else SnapPosition.Start)
        val (above, below) = moveRoom(l.move)
        LazyRow(
            // (its cards stop at the page's edge, except where they turn or grow over it)
            Modifier.padding(horizontal = side).fillMaxWidth(), state, contentPadding = PaddingValues(top = above, bottom = below + 6.dp), horizontalArrangement = Arrangement.spacedBy(wide.gap), flingBehavior = fling,
        ) {
            itemsIndexed(all.chunked(l.rows), key = { _, c -> key(c[0]) }) { i, column ->
                Column(Modifier.width(wide.card).moves(l.move, state, i, lean), Arrangement.spacedBy(wide.gap)) { for (x in column) Moving(l.move, state, i) { one(x, wide.card) } }
            }
        }
    }
}

/** A picture of a card. */
@Composable
private fun Pic(c: Card, size: Int, corner: Dp, modifier: Modifier) =
    if (c.hue != null) Box(modifier.clip(RoundedCornerShape(corner)).background(Color.hsl(c.hue.toFloat(), 0.45f, 0.34f)), Alignment.Center) { Icon(c.icon, null, Modifier.fillMaxSize(0.38f), Color.White) }
    else CoverImage(c.thumb, size, modifier.then(LocalWindow.current), corner, c.icon)

@Composable
private fun held(c: Card): Pair<(() -> Unit)?, @Composable () -> Unit> {
    var open by remember { mutableStateOf(false) }
    return (if (c.menu == null) null else ({ open = true })) to { if (open) c.menu?.invoke { open = false } }
}

@Composable
private fun CoverCard(model: AppModel, c: Card, l: HomeLook) {
    val (hold, menu) = held(c)
    val player by model.player.state.collectAsState()
    val align = if (c.round) androidx.compose.ui.text.style.TextAlign.Center else null
    val held = if (c.song != null) Modifier.held(model, c.song) { hold?.invoke() }.clickable(onClick = c.open) else Modifier.pressable(c.open, hold)
    Column(held, horizontalAlignment = Alignment.CenterHorizontally) {
        Box(if (c.round) Modifier.fillMaxWidth((l.tall / l.wide).coerceAtMost(1f)).aspectRatio(1f) else Modifier.fillMaxWidth().aspectRatio(l.wide / l.tall)) {
            Pic(c, 400, if (c.round) 400.dp else 4.dp, Modifier.fillMaxSize())
            if (c.saved) DownloadedMark(Modifier.align(Alignment.BottomEnd).padding(8.dp))
            if (c.wish != null) WishButton(model, c.wish, Modifier.align(Alignment.TopEnd))
        }
        Inked(if (c.song != null && player.track?.key == c.song.key) Colors.accentText else Colors.text) { CardWords(c.title, c.about, align) }
    }
    menu()
}

/** A card with a small picture (.hcard). Its words go under the picture when there's no room beside it. */
@Composable
private fun ListCard(c: Card, l: HomeLook, width: Dp, short: Boolean, model: AppModel? = null) {
    val (hold, menu) = held(c)
    val snug = l.row || l.cols in 2..3 || width < 420.dp && !LocalNarrow.current
    val pad = if (snug) 8.dp else 10.dp
    val gap = if (snug) 12.dp else 14.dp
    val tile = minOf((if (LocalNarrow.current) 56.dp else 72.dp) * l.size * l.tall, width - pad * 2)
    val beside = width - pad * 2 - tile - gap >= 96.dp
    val modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(Colors.surface).pressable(c.open, hold).padding(pad)
    val picture: @Composable () -> Unit = {
        if (short) Box(Modifier.size(tile).clip(RoundedCornerShape(6.dp)).background(Colors.raised), Alignment.Center) { Icon(c.icon, null, Modifier.size(26.dp), Colors.text2) }
        else Box { Pic(c, 300, if (c.round) 400.dp else 6.dp, Modifier.size(tile)); if (c.saved) DownloadedMark(Modifier.align(Alignment.BottomEnd).padding(4.dp)) }
    }
    val words: @Composable (Modifier) -> Unit = { m ->
        Column(m) {
            Words(c.title, size = 15f, weight = 600, lines = if (short) 2 else 1)
            if (c.about.isNotEmpty()) Words(c.about, size = 13.5f, color = Colors.text2, lines = if (short) 2 else 1)
        }
    }
    if (beside) Row(modifier, Arrangement.spacedBy(gap), Alignment.CenterVertically) { picture(); words(Modifier.weight(1f)); if (model != null && c.wish != null) WishButton(model, c.wish) }
    else Column(modifier, Arrangement.spacedBy(8.dp)) { picture(); words(Modifier) }
    menu()
}

/** Quick picks: the cover flush with its tile. */
@Composable
private fun QuickCard(c: Card, l: HomeLook) {
    val (hold, menu) = held(c)
    val narrow = LocalNarrow.current
    val shape = RoundedCornerShape(if (narrow) 8.dp else 10.dp)
    Row(Modifier.fillMaxWidth().clip(shape).background(Colors.raised.copy(alpha = 0.86f)).pressable(c.open, hold).padding(end = if (narrow) 8.dp else 16.dp), Arrangement.spacedBy(if (narrow) 10.dp else 16.dp), Alignment.CenterVertically) {
        Pic(c, 300, 0.dp, Modifier.size((if (narrow) 56.dp else 72.dp) * l.size * l.tall))
        Words(c.title, Modifier.weight(1f), if (narrow) 13f else 15f, 600, lines = if (narrow) 2 else 1, line = if (narrow) 1.25f else 1.45f)
    }
    menu()
}

/** A song in a list: its cover, its name, its artist (and plays or stars), ⋮. */
@Composable
private fun SongCard(model: AppModel, c: Card, l: HomeLook, width: Dp) {
    val (hold, menu) = held(c)
    val t = c.song ?: return
    val player by model.player.state.collectAsState()
    val art = minOf(48.dp * l.size * l.tall, width - 4.dp)
    val beside = width - 4.dp - art - 12.dp >= 130.dp
    val modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).held(model, t) { hold?.invoke() }.clickable(onClick = c.open).padding(start = 4.dp, top = 4.dp, bottom = 4.dp)
    val words: @Composable (Modifier) -> Unit = { m ->
        Row(m, verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) {
                Words(c.title, size = 15f, weight = 600, color = if (player.track?.key == t.key) Colors.accentText else Colors.text, lines = 1)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Words(c.about, Modifier.weight(1f, false), 13f, color = Colors.text2, lines = 1)
                    if (c.stars > 0) ListStars(c.stars)
                }
            }
            IconBtn(Icons.MoreV, "More about ${c.title}") { hold?.invoke() }
        }
    }
    if (beside) Row(modifier, Arrangement.spacedBy(12.dp), Alignment.CenterVertically) { Pic(c, 200, 6.dp, Modifier.size(art)); words(Modifier.weight(1f)) }
    else Column(modifier, Arrangement.spacedBy(8.dp)) { Pic(c, 300, 6.dp, Modifier.size(art)); words(Modifier) }
    menu()
}

/** A friend playing music (.hs-live). */
@Composable
internal fun LiveCard(model: AppModel, f: Listening) = Row(
    Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(Colors.surface).padding(start = 12.dp, top = 10.dp, end = 10.dp, bottom = 10.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
) {
    val along = model.together.following.let { it != null && it.playlist.isEmpty() && it.friend == f.userId }
    val on = Color(0xFF3DDC84)
    Box(Modifier.size(44.dp)) {
        Box(Modifier.fillMaxSize().clip(CircleShape).background(Color(0xFF5B4BC4)), Alignment.Center) { Words(f.user.trim().take(1).uppercase().ifEmpty { "?" }, size = 17f, weight = 800, color = Color.White) }
        Box(Modifier.align(Alignment.BottomEnd).offset(1.dp, 1.dp).size(12.dp).clip(CircleShape).background(Colors.surface).padding(2.dp).clip(CircleShape).background(if (f.playing) on else Color(0xFF8E8E96)))
    }
    Column(Modifier.weight(1f), Arrangement.spacedBy(3.dp)) {
        Words(f.user, size = 15f, weight = 700, lines = 1)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(if (f.playing) Icons.Levels else Icons.Pause, null, Modifier.size(14.dp), on)
            Words(listOf(f.title, f.artist).filter { it.isNotEmpty() }.joinToString(" · "), size = 12.5f, color = Colors.text2, lines = 1)
        }
    }
    if (f.thumb.isNotEmpty()) CoverImage(f.thumb, 200, Modifier.size(42.dp), 8.dp)
    Btn(if (along) "Leave" else "Join", kind = if (along) Kind.NORMAL else Kind.PRIMARY, small = true) { if (along) model.together.leave("") else model.together.join(f) }
}

/** Jump back in: shuffle everything, and the library's loose ends. */
private fun shortcuts(model: AppModel, all: List<Album>): List<Card> {
    val bare = all.count { it.thumb.isEmpty() }
    return listOfNotNull(
        Card("shuffle", "Shuffle my library", "${count(all.distinctBy { it.artist }.size, "artist")}, ${count(all.size, "album")}", "", Icons.Shuffle) { model.shuffleAll() },
        if (bare > 0) Card("bare", "Albums without a cover", count(bare, "album"), "", Icons.Image) { model.bareAlbums = true; model.open(Page.Library(LibraryTab.ALBUMS)) } else null,
        Card("songs", "All songs", "Every track in your Plex library", "", Icons.Tracks) { model.open(Page.Library(LibraryTab.SONGS)) },
    )
}

// ---------- mixes ----------

/** The wave along the top of a mix's glass, in a box 200 by 40. */
private fun wave(w: Float, h: Float) = Path().apply {
    fun x(v: Float) = v / 200 * w
    fun y(v: Float) = v / 40 * h
    moveTo(0f, y(26f))
    cubicTo(x(50f), y(12f), x(110f), y(40f), x(160f), y(24f))
    cubicTo(x(176f), y(18f), x(190f), y(15f), x(200f), y(15f))
}

/** A mix's card: its artist's photo with its name, and over its foot a pane of glass with a wavy edge, in the photo's colour, naming the others in it. */
@Composable
internal fun MixCard(m: Mix, l: HomeLook, width: Dp, onClick: () -> Unit) {
    val narrow = LocalNarrow.current
    val hsl = FloatArray(3).also { androidx.core.graphics.ColorUtils.colorToHSL(coverColor(LocalContext.current, m.thumb).toArgb(), it) }
    val sat = hsl[1].coerceAtMost(0.48f)
    val high = (if (narrow) 136.dp else 204.dp) * l.size * l.tall
    val crest = (if (narrow) 17.dp else 26.dp) * l.size
    val drop = if (narrow) 5.dp else 6.dp
    val inside = if (narrow) 12.dp else 14.dp
    val px = LocalDensity.current
    Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(if (narrow) 18.dp else 22.dp)).background(Color.hsl(hsl[0], sat, 0.29f)).clickable(onClick = onClick)) {
        val top = BiasAlignment(0f, -0.5f) // (heads rather than chests)
        val photo = @Composable { mod: Modifier -> AsyncImage(Cover(m.thumb, 600), null, mod.fillMaxWidth().height(high), alignment = top, contentScale = ContentScale.Crop) }
        photo(LocalWindow.current)
        Column {
            Box(Modifier.fillMaxWidth().height(high), Alignment.BottomStart) {
                Words(
                    m.title, Modifier.padding(start = inside, end = 12.dp, bottom = crest * 0.62f + 2.dp - drop), (width.value * 0.068f).coerceIn(11.5f, 17f), 800, Color.White, 1, 1.15f,
                    style = TextStyle(shadow = Shadow(Color.Black.copy(alpha = 0.65f), blurRadius = with(px) { 5.dp.toPx() })),
                )
            }
            Box(Modifier.fillMaxWidth()) {
                val rise = crest - drop
                // The glass: the photo and its mirror image under it, blurred, cut to the wave.
                Box(
                    Modifier.matchParentSize().glassAbove(rise).clip(GenericShape { s, _ ->
                        addPath(wave(s.width, with(px) { crest.toPx() }))
                        lineTo(s.width, s.height)
                        lineTo(0f, s.height)
                        close()
                    }),
                ) {
                    Box(Modifier.fillMaxSize().blur(12.dp).clipToBounds()) {
                        photo(Modifier.offsetUp(high - rise))
                        photo(Modifier.offsetUp(-rise).graphicsLayer { scaleY = -1f })
                    }
                    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.22f)).background(Color.hsl(hsl[0], sat, 0.22f).copy(alpha = 0.46f)).background(Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.16f), Color.White.copy(alpha = 0.03f)))))
                }
                Canvas(Modifier.matchParentSize().glassAbove(rise)) { drawPath(wave(size.width, crest.toPx()), Color.White.copy(alpha = 0.5f), style = Stroke(1.dp.toPx())) }
                Words(m.artists, Modifier.padding(start = inside, end = inside, top = if (narrow) 8.dp else 10.dp, bottom = if (narrow) 10.dp else 12.dp), (width.value * 0.063f).coerceIn(11f, 14f), color = Color.White.copy(alpha = 0.88f), lines = 1, line = 1.35f)
            }
        }
    }
}

/** As big as its box and [by] higher, over what's above it. */
private fun Modifier.glassAbove(by: Dp) = layout { m, c ->
    val up = by.roundToPx()
    val p = m.measure(androidx.compose.ui.unit.Constraints.fixed(c.maxWidth, c.maxHeight + up))
    layout(c.maxWidth, c.maxHeight) { p.place(0, -up) }
}

/** Moved up, without its own size mattering to what it's in. */
private fun Modifier.offsetUp(by: Dp) = layout { m, c ->
    val p = m.measure(c.copy(minHeight = 0, maxHeight = androidx.compose.ui.unit.Constraints.Infinity))
    layout(c.maxWidth, 0) { p.place(0, -by.roundToPx()) }
}

// ---------- the highlights ----------

private fun matrix(vararg parts: Matrix) = ColorMatrix(Matrix().apply { parts.forEach { postConcat(it) } }.array.copyOf())
private fun grey(by: Float) = Matrix().apply { setSaturation(1 - by) }
private fun bright(by: Float, add: Float = 0f) = Matrix(floatArrayOf(by, 0f, 0f, 0f, add, 0f, by, 0f, 0f, add, 0f, 0f, by, 0f, add, 0f, 0f, 0f, 1f, 0f))
private fun contrast(by: Float) = bright(by, 127.5f * (1 - by))

/** The highlights' pictures: nearly grey, or a cold tint (.hero .bg). */
private val greyed = matrix(grey(0.85f), contrast(1.1f), bright(0.8f))
private val tinted = matrix(
    grey(0.6f),
    Matrix(floatArrayOf(0.818f, 0.231f, 0.057f, 0f, 0f, 0.105f, 0.906f, 0.05f, 0f, 0f, 0.082f, 0.16f, 0.739f, 0f, 0f, 0f, 0f, 0f, 1f, 0f)), // sepia .3
    Matrix(floatArrayOf(-0.8096f, 1.2952f, 0.5144f, 0f, 0f, 0.3973f, 0.6044f, -0.0017f, 0f, 0f, 0.5837f, 1.4169f, -1.0006f, 0f, 0f, 0f, 0f, 0f, 1f, 0f)), // turned by 170°
    Matrix().apply { setSaturation(2.2f) }, bright(0.75f),
)

/** Big cards: the library, its Plex server and its artists. */
@Composable
private fun Heroes(model: AppModel, l: HomeLook, all: List<Album>, lists: List<Playlist>, room: Dp, modifier: Modifier) {
    class Big(val kind: String, val title: String, val about: String, val open: () -> Unit)
    val artists = remember(all) { all.map { it.artist }.distinct() }
    val cards = buildList {
        add(Big("LIBRARY", count(all.size, "album"), artists.take(8).joinToString(", ")) { model.open(Page.Library(LibraryTab.ALBUMS)) })
        if (lists.isNotEmpty()) add(Big("PLEX", model.parts.settings.plex.serverName.ifEmpty { "Plex" }, lists.joinToString(", ") { it.title }) { model.open(Page.Plex) })
        add(Big("ARTISTS", count(artists.size, "artist"), artists.drop(8).take(8).joinToString(", ").ifEmpty { "Browse by artist" }) { model.open(Page.Library(LibraryTab.ARTISTS)) })
    }
    val covers = remember(all) { all.filter { it.thumb.isNotEmpty() } }
    val narrow = LocalNarrow.current
    val gap = if (narrow) 10.dp else 18.dp
    val k = l.size * l.wide
    val cols = when {
        l.row -> 0
        l.cols > 0 -> l.cols
        narrow -> if (k >= 1.3f) 1 else 2
        else -> if (LocalConfiguration.current.screenWidthDp <= 1100) 2 else 3
    }
    val small = narrow && !l.row && cols >= 2 || narrow && l.cols >= 2
    val width = when {
        !l.row -> (room - gap * (cols - 1)) / cols
        l.cols > 0 -> (room - gap * l.cols) / (l.cols + if (l.cols == 1) 0.12f else 0.2f)
        else -> minOf(room, 460.dp * k, room * 0.86f * k)
    }
    val shape = if (small) 1.6f / (l.size * l.tall) else (if (narrow) 2.6f else 2.1f) * l.wide / (l.tall * if (l.row) 1f else l.size)
    val size = if (small) 18f else if (narrow) 24f else (LocalConfiguration.current.screenWidthDp * 0.026f).coerceIn(24f, 34f)
    val side = if (small) 12.dp else if (narrow) 16.dp else 22.dp
    val one: @Composable (Int, Big) -> Unit = { i, c ->
        Box(Modifier.width(width).aspectRatio(shape).heightIn(min = 84.dp).clip(RoundedCornerShape(12.dp)).background(Color(0xFF1A1A1D)).clickable(onClick = c.open)) {
            if (covers.isNotEmpty()) AsyncImage(Cover(covers[(i * 7 + 3) % covers.size].thumb, 800), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, colorFilter = ColorFilter.colorMatrix(if (i % 3 == 1) tinted else greyed))
            Canvas(Modifier.fillMaxSize()) {
                val step = 4.dp.toPx()
                val dots = ArrayList<androidx.compose.ui.geometry.Offset>()
                var y = step / 2
                while (y < this.size.height) {
                    var x = step / 2
                    while (x < this.size.width) { dots += androidx.compose.ui.geometry.Offset(x, y); x += step }
                    y += step
                }
                drawPoints(dots, androidx.compose.ui.graphics.PointMode.Points, Color.Black.copy(alpha = 0.2f), 2.dp.toPx(), androidx.compose.ui.graphics.StrokeCap.Round)
                drawRect(Brush.verticalGradient(0.3f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.67f)))
            }
            Words(c.kind, Modifier.padding(start = side, top = if (small) 10.dp else if (narrow) 14.dp else 18.dp), if (small) 11f else 13f, 600, Color.White.copy(alpha = 0.8f), 1, spacing = 0.6f)
            Words(c.title, Modifier.padding(start = side, end = side, top = if (small) 28.dp else if (narrow) 34.dp else 40.dp), size, 700, Color.White, 1, 1.1f, -0.4f)
            Words(c.about, Modifier.align(Alignment.BottomStart).padding(start = side, end = side, bottom = if (small) 10.dp else if (narrow) 14.dp else 18.dp), if (small) 12f else 13.5f, color = Color.White.copy(alpha = 0.85f), lines = 1)
        }
    }
    if (l.row) LazyRow(modifier, horizontalArrangement = Arrangement.spacedBy(gap)) { itemsIndexed(cards) { i, c -> one(i, c) } }
    else Column(modifier, Arrangement.spacedBy(gap)) {
        val shown = cards.take(if (l.cols > 0) l.cols * ceil(3f / l.cols).toInt() else if (cols == 1) 2 else cols)
        for ((r, row) in shown.chunked(cols).withIndex()) Row(horizontalArrangement = Arrangement.spacedBy(gap)) { for ((i, c) in row.withIndex()) one(r * cols + i, c) }
    }
}
