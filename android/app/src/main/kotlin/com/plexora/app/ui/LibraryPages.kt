package com.plexora.app.ui

import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.animation.core.animateIntOffsetAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.round
import androidx.compose.ui.zIndex
import coil3.compose.AsyncImage
import coil3.request.Options
import com.plexora.app.AppModel
import com.plexora.app.ArtOf
import com.plexora.app.Banner
import com.plexora.app.Cover
import com.plexora.app.LibraryTab
import com.plexora.app.Load
import com.plexora.app.Page
import com.plexora.core.Album
import com.plexora.core.ArtKind
import com.plexora.core.Browsed
import com.plexora.core.Download
import com.plexora.core.DownloadKind
import com.plexora.core.Downloads
import com.plexora.core.Library
import com.plexora.core.Pinned
import com.plexora.core.Playlist
import com.plexora.core.Playlists
import com.plexora.core.Stats
import com.plexora.core.Track
import com.plexora.core.Wishlist
import com.plexora.core.matching
import com.plexora.core.names
import com.plexora.core.various
import com.plexora.core.with
import java.text.Collator
import java.text.Normalizer
import java.time.LocalDate
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

internal class ArtistEntry(val key: String, val name: String, val albums: List<Album>)

internal fun artistsOf(all: List<Album>): List<ArtistEntry> {
    val order = Collator.getInstance()
    return all.groupBy { it.artistKey.ifEmpty { it.artist } }.values.map { ArtistEntry(it[0].artistKey, it[0].artist, it) }.sortedWith { a, b -> order.compare(a.name, b.name) }
}

/** The narrowest a cover may get, from the size picked, and the room between two. */
internal val AppModel.coverWidth: Dp @Composable get() = if (LocalNarrow.current) when (look.covers) { "s" -> 104.dp; "l" -> 200.dp; else -> 140.dp } else when (look.covers) { "s" -> 132.dp; "l" -> 230.dp; else -> 176.dp }
private val gapAcross: Dp @Composable get() = if (LocalNarrow.current) 14.dp else 22.dp
private val gapDown: Dp @Composable get() = if (LocalNarrow.current) 20.dp else 28.dp

@Composable
fun LibraryPage(model: AppModel, tab: LibraryTab) = when (tab) {
    LibraryTab.ALBUMS -> AlbumsPage(model)
    LibraryTab.ARTISTS -> ArtistsPage(model)
    LibraryTab.SONGS -> TracksPage(model, "")
    LibraryTab.BROWSE -> LibraryHome(model)
}

// ---------- the Library page ----------

/** A way into the music. */
class LibraryTile(val id: String, val name: String, val icon: ImageVector, val page: Page)

private val tiles = listOf(
    LibraryTile("artists", "Artists", Icons.Artist, Page.Library(LibraryTab.ARTISTS)),
    LibraryTile("albums", "Albums", Icons.Album, Page.Library(LibraryTab.ALBUMS)),
    LibraryTile("tracks", "Tracks", Icons.Tracks, Page.Library(LibraryTab.SONGS)),
    LibraryTile("recent", "Recently added", Icons.Clock, Page.TopSongs("new")),
    LibraryTile("genres", "Genres", Icons.Tag, Page.Browse("genre")),
    LibraryTile("playlists", "Playlists", Icons.Playlist, Page.Playlists),
    LibraryTile("compilations", "Compilations", Icons.Copies, Page.BrowseAlbums(Browsed("compilations", "", "Compilations"))),
    LibraryTile("years", "Years", Icons.Calendar, Page.Browse("year")),
    LibraryTile("moods", "Moods", Icons.Smile, Page.Browse("mood")),
    LibraryTile("styles", "Styles", Icons.Layers, Page.Browse("style")),
    LibraryTile("downloaded", "Downloaded", Icons.Download, Page.Downloads),
    LibraryTile("wishlist", "Wishlist", Icons.Bookmark, Page.Wishlist),
    LibraryTile("duplicates", "Duplicates", Icons.Cleanup, Page.Duplicates),
)

fun libraryTile(id: String): LibraryTile? = tiles.find { it.id == id }

fun libraryTiles(model: AppModel): List<LibraryTile> = model.look.lib.filter { it.on }.mapNotNull { libraryTile(it.id) }

/** The tiles' pictures when they have none of the user's own: each another album's cover, and others every day. */
private fun usualPictures(all: List<Album>, lists: List<Playlist>, downloaded: String, day: Long): Map<String, String> {
    val with = all.filter { it.thumb.isNotEmpty() }.sortedWith(compareBy({ hue("plex:${it.key}") }, { it.key }))
    val out = HashMap<String, String>()
    val used = HashSet<String>()
    var at = if (with.isEmpty()) 0 else (day % with.size).toInt()
    fun next(): String? {
        for (i in with.indices) {
            val a = with[(at + i) % with.size]
            if (used.add(a.key)) {
                at = (at + i + 1) % with.size
                return a.thumb
            }
        }
        return null
    }
    fun next(want: (Album) -> Boolean): String? = with.indices.map { with[(at + it) % with.size] }.firstOrNull { it.key !in used && want(it) }?.also { used += it.key }?.thumb ?: next()
    val most = all.groupingBy { it.artist }.eachCount().maxByOrNull { it.value }?.key
    val latest = with.maxByOrNull { it.added }?.key
    val newest = all.maxOfOrNull { it.year }
    next()?.let { out["hero"] = it }
    next { it.key == latest }?.let { out["recent"] = it }
    next { it.artist == most }?.let { out["artists"] = it }
    next { it.various }?.let { out["compilations"] = it }
    next { it.year == newest }?.let { out["years"] = it }
    for (t in tiles) if (t.id !in out) next()?.let { out[t.id] = it }
    lists.firstOrNull { it.thumb.isNotEmpty() }?.let { out["playlists"] = it.thumb }
    if (downloaded.isNotEmpty()) out["downloaded"] = downloaded
    return out
}

@Composable
private fun LibraryHome(model: AppModel) = Paged(model, "Your Library", icon = Icons.Library, big = true, actions = {
    ViewBtn(model)
    MyPicture(model, 32.dp)
}) {
    val albums by model.albums.collectAsState()
    val playlists by model.playlists.collectAsState()
    val downloads by model.downloads.collectAsState()
    val wishes by model.wishes.collectAsState()
    val lists = (playlists as? Load.Ready)?.value.orEmpty()
    var menu by remember { mutableStateOf<String?>(null) }
    Refreshable(model) {
        LoadedAlbums(model, albums) { all ->
            val artists = remember(all) { all.distinctBy { it.artist }.size }
            val songs = all.sumOf { it.songs }
            val here = downloads.items.filter { it.kind == com.plexora.core.DownloadKind.PLAYLIST }
            val pictures = remember(all, lists, here.firstOrNull()?.thumb) { usualPictures(all, lists, here.firstOrNull { it.thumb.isNotEmpty() }?.thumb.orEmpty(), LocalDate.now().toEpochDay()) }
            val counts = mapOf(
                "artists" to count(artists, "artist"), "albums" to count(all.size, "album"), "tracks" to count(songs, "track"), "playlists" to count(lists.size, "playlist"),
                "years" to count(all.map { it.year }.filter { it > 0 }.distinct().size, "year"),
                "wishlist" to if (wishes.list.isEmpty()) "Nothing yet" else "${wishes.list.size} saved",
                "downloaded" to if (here.isEmpty()) "Nothing yet" else "${count(here.size, "playlist")} • ${size(downloads.bytes)}",
            )
            val picture = { id: String -> model.banner.tiles[id]?.file ?: pictures[id]?.let { Cover(it, if (id == "hero") 1200 else 640) } }
            val shown = libraryTiles(model)
            LazyColumn(Modifier.fillMaxSize(), contentPadding = pageEdges()) {
                if (model.look.libHero) item { Hero(model, songs, listOf(count(all.size, "album"), count(artists, "artist"), if (lists.isEmpty()) "" else count(lists.size, "playlist")), picture("hero")) { menu = "hero" } }
                item {
                    if (shown.isEmpty()) Column(Modifier.fillMaxWidth().padding(40.dp), Arrangement.spacedBy(16.dp), Alignment.CenterHorizontally) {
                        Words("Every tile is hidden.", color = Colors.text2)
                        Btn("Choose the tiles", kind = Kind.PRIMARY) { model.open(Page.Customize("library")) }
                    } else if (model.look.libView == "list") Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        for ((i, t) in shown.withIndex()) ListTile(model, t, i, counts[t.id].orEmpty(), picture(t.id)) { menu = t.id }
                    } else Tiles(model, shown, counts, picture) { menu = it }
                }
            }
        }
    }
    menu?.let { TileMenu(model, it) { menu = null } }
}

/** The user's picture, round: their own, Plex's, or their name's first letter. */
@Composable
fun MyPicture(model: AppModel, size: Dp, ring: Dp = 1.5.dp) {
    val account by model.account.collectAsState()
    val me = (account as? Load.Ready)?.value
    var menu by remember { mutableStateOf(false) }
    val pick = mediaPicker(model, Banner.FACE)
    val name = me?.name?.ifEmpty { null } ?: model.parts.settings.plex.serverName.ifEmpty { "Plexora" }
    Box(
        Modifier.size(size + ring * 2).clip(CircleShape).background(Color.White.copy(alpha = 0.8f)).clickable(role = Role.Button) { menu = true }.semantics { contentDescription = "Your picture" }.padding(ring).clip(CircleShape).background(Colors.accent),
        Alignment.Center,
    ) {
        Words(name.take(1).uppercase(), Modifier.clearAndSetSemantics { }, if (size > 50.dp) 28f else 14f, 700, Colors.onAccent, line = 1f)
        val picture: Any? = model.banner.face?.file ?: me?.thumb?.ifEmpty { null }?.let { Cover(it, 400) }
        if (picture != null) AsyncImage(picture, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
    }
    if (menu) Menu(
        name, "",
        buildList {
            add(MenuItem(Icons.Chart, "Your stats", about = "What you play most, and your year's recap") { model.open(Page.Stats) })
            add(MenuItem(Icons.Image, "Change your picture", about = "An image or GIF from this device", onClick = pick))
            if (model.banner.face != null) add(MenuItem(Icons.Plex, if (me?.thumb.isNullOrEmpty()) "Remove your picture" else "Use your Plex picture") { model.act { model.io { model.banner.use(null, Banner.FACE) } } })
        },
        { menu = false },
    )
}

private val vw: Float @Composable get() = LocalConfiguration.current.screenWidthDp / 100f

/** The banner over the tiles (.lib-hero): how many songs there are, and a tap goes to them. */
@Composable
private fun Hero(model: AppModel, songs: Int, about: List<String>, picture: Any?, onMenu: () -> Unit) {
    val w = vw
    val accent = Colors.accent
    val dark = lerp(accent, Color.Black, 0.28f)
    val wave = lerp(Colors.accentHi, Color.White, 0.3f)
    Box(
        Modifier.padding(bottom = 14.dp).fillMaxWidth().heightIn(min = (w * 26).coerceIn(150f, 230f).dp).clip(RoundedCornerShape(16.dp)).background(lerp(accent, Color.Black, 0.6f))
            .clickable(onClickLabel = "All ${count(songs, "track")}") { model.open(Page.Library(LibraryTab.SONGS)) },
        Alignment.CenterStart,
    ) {
        AsyncImage(picture, null, Modifier.matchParentSize(), contentScale = ContentScale.Crop)
        Box(Modifier.matchParentSize().background(Brush.horizontalGradient(0f to dark, 0.55f to accent.copy(alpha = 0.46f), 1f to accent.copy(alpha = 0.22f))))
        Canvas(Modifier.matchParentSize()) {
            // (the library's wave: lines rising and falling across its lower right)
            val left = size.width * 0.28f
            val top = size.height * 0.42f
            val sx = (size.width - left) / 600f
            val sy = (size.height - top) / 160f
            for (i in 0 until 9) {
                val y = 120f - i * 5
                val p = Path().apply {
                    fun x(v: Float) = left + v * sx
                    fun y(v: Float) = top + v * sy
                    moveTo(x(0f), y(150f - i * 2))
                    cubicTo(x(120f), y(140f - i * 3), x(200f), y(y + 30), x(300f), y(y + 10))
                    cubicTo(x(400f), y(y - 10), x(470f), y(40f + i * 6), x(600f), y(70f - i * 4))
                }
                drawPath(p, wave.copy(alpha = 0.9f - i * 0.08f), style = Stroke(1.2.dp.toPx()))
            }
        }
        Column(Modifier.padding(horizontal = (w * 4).coerceIn(18f, 40f).dp, vertical = 22.dp)) {
            Row(Modifier.clip(CircleShape).background(Color.White.copy(alpha = 0.14f)).padding(start = 5.dp, end = 14.dp, top = 5.dp, bottom = 5.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                Box(Modifier.size(26.dp).clip(CircleShape).background(lerp(accent, Color.White, 0.12f)), Alignment.Center) { Icon(Icons.Layers, null, Modifier.size(16.dp), Color.White) }
                Words("Your Library", size = 14f, weight = 600, color = Color.White, lines = 1)
            }
            Words("%,d %s".format(songs, if (songs == 1) "Track" else "Tracks"), Modifier.padding(top = 12.dp, bottom = 4.dp), (w * 6.4f).coerceIn(30f, 54f), 800, Color.White, 1, 1.05f, -0.4f)
            Words(about.filter { it.isNotEmpty() }.joinToString(" • "), size = 13.5f, color = Color.White.copy(alpha = 0.8f), lines = 1)
        }
        IconBtn(Icons.MoreV, "Banner options", Modifier.align(Alignment.TopEnd).padding(8.dp), tint = Color.White, onClick = onMenu)
    }
}

private fun tileHue(i: Int) = ((i * 37 + 200) % 360).toFloat()

@Composable
private fun ListTile(model: AppModel, t: LibraryTile, i: Int, about: String, picture: Any?, onMenu: () -> Unit) = Row(
    Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).pressable({ model.open(t.page) }, onMenu).padding(horizontal = 10.dp, vertical = 8.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
) {
    Box(Modifier.size(46.dp).clip(RoundedCornerShape(8.dp)).background(Color.hsl(tileHue(i), 0.45f, 0.32f))) { AsyncImage(picture, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
    Words(t.name, Modifier.weight(1f), 15.5f, 600, lines = 1)
    Words(about, size = 13.5f, color = Colors.text2, lines = 1)
}

/** The tiles, each with a picture. Held and let go: its menu. Held and dragged: it moves, and the others step aside. */
@Composable
private fun Tiles(model: AppModel, shown: List<LibraryTile>, counts: Map<String, String>, picture: (String) -> Any?, onMenu: (String) -> Unit) = BoxWithConstraints(Modifier.fillMaxWidth()) {
    val small = vw <= 6f
    val gap = if (small) 10.dp else 12.dp
    val across = if (small) 3 else ((maxWidth + gap) / (156.dp + gap)).toInt().coerceAtLeast(1)
    val wide = (maxWidth - gap * (across - 1)) / across
    val high = wide / if (small) 1.1f else 1.55f
    var held by remember { mutableStateOf<String?>(null) }
    var pull by remember { mutableStateOf(Offset.Zero) }
    var order by remember(shown.map { it.id }) { mutableStateOf(shown.map { it.id }) }
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    fun place(slot: Int) = with(density) { IntOffset(((wide + gap) * (slot % across)).roundToPx(), ((high + gap) * (slot / across)).roundToPx()) }
    val rows = (shown.size + across - 1) / across
    Box(Modifier.fillMaxWidth().height(high * rows + gap * (rows - 1).coerceAtLeast(0))) {
        for ((i, t) in shown.withIndex()) {
            val slot = order.indexOf(t.id).coerceAtLeast(0)
            val lifted = held == t.id
            val at by animateIntOffsetAsState(place(slot), label = "tile")
            val home = place(i)
            val open by rememberUpdatedState { model.open(t.page) }
            Box(
                Modifier.zIndex(if (lifted) 1f else 0f).offset { if (lifted) home + pull.round() else at }.size(wide, high)
                    .graphicsLayer { if (lifted) { scaleX = 1.05f; scaleY = 1.05f } }
                    .then(if (lifted) Modifier.shadow(18.dp, RoundedCornerShape(12.dp)).border(2.dp, Color.White.copy(alpha = 0.55f), RoundedCornerShape(12.dp)) else Modifier)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Brush.linearGradient(listOf(Color.hsl(tileHue(i), 0.52f, 0.38f), Color.hsl((tileHue(i) + 40) % 360, 0.58f, 0.22f))))
                    .semantics { onLongClick("Options") { onMenu(t.id); true } }
                    .clickable(role = Role.Button) { open() }
                    .pointerInput(shown.map { it.id }, across) {
                        var moved = false
                        detectDragGesturesAfterLongPress(
                            onDragStart = {
                                moved = false
                                pull = Offset.Zero
                                held = t.id
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            },
                            onDragCancel = {
                                held = null
                                order = shown.map { it.id }
                            },
                            onDragEnd = {
                                held = null
                                if (!moved) onMenu(t.id) else if (order != shown.map { it.id }) model.customize { l ->
                                    // Into the places the shown ones had, so that the hidden ones keep theirs.
                                    val ids = ArrayDeque(order)
                                    l.copy(lib = l.lib.map { e -> if (e.id in order) l.lib.first { it.id == ids.first() }.also { ids.removeFirst() } else e })
                                }
                            },
                        ) { change, by ->
                            change.consume()
                            pull += by
                            if (pull.getDistance() > 6.dp.toPx()) moved = true
                            if (moved) {
                                val x = home.x + pull.x + size.width / 2
                                val y = home.y + pull.y + size.height / 2
                                val col = (x / (wide + gap).toPx()).toInt().coerceIn(0, across - 1)
                                val to = ((y / (high + gap).toPx()).toInt().coerceAtLeast(0) * across + col).coerceIn(0, shown.lastIndex)
                                order = shown.map { it.id }.toMutableList().apply { remove(t.id); add(to, t.id) }
                            }
                        }
                    },
                Alignment.Center,
            ) {
                AsyncImage(picture(t.id), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.22f), Color.Black.copy(alpha = 0.46f)))))
                Column(Modifier.padding(horizontal = if (small) 6.dp else 10.dp, vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Words(t.name, size = if (small) 15f else (vw * 2.2f).coerceIn(17f, 22f), weight = 800, color = Color.White, line = 1.15f, align = TextAlign.Center)
                    val n = counts[t.id].orEmpty()
                    if (n.isNotEmpty()) Words(n, Modifier.padding(top = 3.dp), if (small) 11.5f else 12.5f, color = Color.White.copy(alpha = 0.85f), line = 1.3f, align = TextAlign.Center)
                }
            }
        }
    }
}

/** A tile's menu, or the banner's: its picture, or hiding it. */
@Composable
private fun TileMenu(model: AppModel, id: String, onClose: () -> Unit) {
    val name = if (id == "hero") "The banner" else libraryTile(id)?.name.orEmpty()
    val what = Banner.TILE + id
    var linking by remember { mutableStateOf(false) }
    val pick = mediaPicker(model, what, onDone = onClose)
    fun show(on: Boolean) = model.customize { l -> if (id == "hero") l.copy(libHero = on) else l.copy(lib = l.lib.map { if (it.id == id) it.copy(on = on) else it }) }
    if (linking) return NameDialog("Picture from a link", "", "Use it", onClose, label = "A link to an image or GIF") { model.pictureFrom(it.trim(), what) }
    Menu(
        name, "",
        buildList {
            add(MenuItem(Icons.Image, "Change the picture", about = "An image or GIF from this device", stays = true, onClick = pick))
            add(MenuItem(Icons.Link, "Paste a link", about = "To an image or GIF online", stays = true) { linking = true })
            if (id in model.banner.tiles) add(MenuItem(Icons.Album, "Use the usual picture", about = "A cover from your library") { model.banner.use(null, what) })
            if (id != "hero") add(MenuItem(Icons.Up, "Move it", about = "Hold it, then drag it where you want it") { model.say("Hold a tile, then drag it where you want it.") })
            add(MenuItem(Icons.Close, if (id == "hero") "Hide the banner" else "Hide this tile") {
                show(false)
                model.say("$name is hidden. Customize › Library brings ${if (id == "hero") "it" else "tiles"} back.") { show(true) }
            })
            add(MenuItem(Icons.Palette, "Show, hide and order them", about = "Customize › Library and artists") { model.open(Page.Customize("library")) })
        },
        onClose,
    )
}

// ---------- albums and artists ----------

/** The library's albums once they're there. */
@Composable
internal fun LoadedAlbums(model: AppModel, albums: Load<List<Album>>, content: @Composable (List<Album>) -> Unit) =
    Loaded(albums, model::refreshLibrary, Modifier.padding(LocalBars.current)) { if (it.isEmpty()) Nothing(Icons.Album, "No albums yet", "Refresh to load your Plex library.", Modifier.padding(LocalBars.current)) { Btn("Refresh", kind = Kind.PRIMARY) { model.refreshLibrary() } } else content(it) }

/** Pulled down, the library is read again. */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
internal fun Refreshable(model: AppModel, content: @Composable () -> Unit) {
    val albums by model.albums.collectAsState()
    androidx.compose.material3.pulltorefresh.PullToRefreshBox(model.refreshing && albums is Load.Ready, model::refreshLibrary, Modifier.fillMaxSize()) { content() }
}

/** Albums as covers, or as rows with a small one. [top] comes before them. */
@Composable
internal fun AlbumGrid(model: AppModel, albums: List<Album>, none: String = "No albums match.", subtitle: (Album) -> String = { it.artist }, top: (@Composable () -> Unit)? = null) = CardGrid(model, albums, { it.key }, none, top) { a, list -> if (list) AlbumLine(model, a, subtitle(a)) else AlbumCard(model, a, subtitle = subtitle(a)) }

@Composable
private fun <T> CardGrid(model: AppModel, all: List<T>, key: (T) -> String, none: String, top: (@Composable () -> Unit)?, card: @Composable (T, Boolean) -> Unit) {
    val list = model.look.libView == "list"
    LazyVerticalGrid(
        if (list) GridCells.Fixed(1) else GridCells.Adaptive(model.coverWidth), Modifier.fillMaxSize(), contentPadding = pageEdges(),
        horizontalArrangement = Arrangement.spacedBy(gapAcross), verticalArrangement = Arrangement.spacedBy(if (list) 2.dp else gapDown),
    ) {
        if (top != null) item(span = { GridItemSpan(maxLineSpan) }) { top() }
        if (all.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) { Words(none, Modifier.fillMaxWidth().padding(vertical = 56.dp, horizontal = 12.dp), color = Colors.text2, align = TextAlign.Center) }
        items(all, key = key) { card(it, list) }
    }
}

@Composable
private fun AlbumsPage(model: AppModel) = Paged(model, "Albums", "Library", Icons.Album, actions = {
    TopSearch(model)
    ViewBtn(model)
    SqueezeBtn("Refresh", Icons.Sync) { model.refreshLibrary() }
}) {
    val albums by model.albums.collectAsState()
    val bare = model.bareAlbums
    val q = model.finding.trim()
    val chosen = model.chosen
    BackHandler(chosen != null) { model.chosen = null }
    val narrow = LocalNarrow.current
    // (only a wide screen's covers can be picked)
    LaunchedEffect(narrow, model.look.libView) { if (narrow || model.look.libView == "list") model.chosen = null }
    DisposableEffect(Unit) { onDispose { model.chosen = null } }
    Refreshable(model) {
        LoadedAlbums(model, albums) { all ->
            val shown = remember(all, q, bare) { all.filter { !bare || it.thumb.isEmpty() }.matching(q) { "${it.artist} ${it.title} ${it.genre} ${it.year}" } }
            Box {
                AlbumGrid(model, shown) {
                    Row(Modifier.padding(top = if (chosen != null) 60.dp else 4.dp, bottom = 2.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                        Pills(listOf(false to "All", true to "No cover"), bare) { model.bareAlbums = it }
                        if (shown.size != all.size) Words("%,d of %,d".format(shown.size, all.size), size = 12.5f, color = Colors.text2)
                    }
                }
                if (chosen != null) Box(Modifier.padding(LocalBars.current).padding(horizontal = 18.dp, vertical = 8.dp)) { ChosenBar(model, chosen) }
            }
        }
    }
}

@Composable
private fun ArtistsPage(model: AppModel) {
    var looking by remember { mutableStateOf(false) }
    Paged(model, "Artists", "Library", Icons.Artist, actions = {
        TopSearch(model)
        IconBtn(Icons.Grid, "Look and size", size = if (LocalNarrow.current) 38.dp else 34.dp, tint = Colors.text) { looking = true }
    }) {
        val albums by model.albums.collectAsState()
        val q = model.finding.trim()
        Refreshable(model) {
            LoadedAlbums(model, albums) { all ->
                val shown = remember(all, q) { artistsOf(all).matching(q) { it.name } }
                ArtistsGrid(model, shown) { CardGrid(model, shown, { it.key.ifEmpty { it.name } }, "No artists match.", null) { a, list -> ArtistCard(model, a, list = list) } }
            }
        }
    }
    if (looking) ArtistsLook(model) { looking = false }
}

/** An artist: their picture round ([picture] wide, or as wide as there's room), and how many albums. */
@Composable
internal fun ArtistCard(model: AppModel, a: ArtistEntry, modifier: Modifier = Modifier, list: Boolean = false, picture: Dp? = null) {
    var menu by remember { mutableStateOf(false) }
    val open = { model.openArtist(a) }
    val thumb = (a.albums.firstOrNull { it.thumb.isNotEmpty() } ?: a.albums[0]).thumb
    if (list) LineCard(a.name, count(a.albums.size, "album"), thumb, 100.dp, Icons.Artist, { menu = true }, open)
    else Column(modifier.pressable(open) { menu = true }, horizontalAlignment = Alignment.CenterHorizontally) {
        CoverImage(thumb, 400, if (picture != null) Modifier.size(picture) else Modifier.fillMaxWidth().aspectRatio(1f), 400.dp, Icons.Artist)
        CardWords(a.name, count(a.albums.size, "album"), TextAlign.Center)
    }
    if (menu) ArtistMenu(model, a) { menu = false }
}

@Composable
internal fun ArtistMenu(model: AppModel, a: ArtistEntry, onClose: () -> Unit) {
    val songs = { if (a.key.isEmpty()) a.albums.flatMap { model.parts.library.albumTracks(it.key) } else model.parts.library.artistTracks(a.key) }
    val pin = Pinned.artist(a.name)
    Menu(
        a.name, count(a.albums.size, "album"),
        buildList {
            add(MenuItem(Icons.Play, "Play") { model.playFrom { songs() } })
            add(MenuItem(Icons.Shuffle, "Shuffle") { model.playFrom(shuffle = true) { songs() } })
            add(pinItem(model, pin))
            add(favourItem(model, pin))
            if (a.key.isNotEmpty()) {
                add(MenuItem(Icons.Image, "Change photo") { model.artOf = ArtOf(ArtKind.ARTIST, a.key, a.name) })
                add(MenuItem(Icons.Artist, "Open artist") { model.open(Page.ArtistPage(a.key, a.name)) })
            }
        },
        onClose, a.albums[0].thumb,
    )
}

@Composable
private fun AlbumLine(model: AppModel, a: Album, subtitle: String) {
    var menu by remember { mutableStateOf(false) }
    LineCard(a.title, listOf(subtitle, if (a.year > 0) "${a.year}" else "").filter { it.isNotEmpty() }.joinToString(" • "), a.thumb, 4.dp, Icons.Album, { menu = true }) { model.open(Page.AlbumPage(a)) }
    if (menu) AlbumMenu(model, a) { menu = false }
}

/** A row of a library page shown as a list (.lib-list .album). */
@Composable
private fun LineCard(title: String, about: String, thumb: String, corner: Dp, icon: ImageVector, onMenu: () -> Unit, onClick: () -> Unit) =
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).pressable(onClick, onMenu).padding(horizontal = 8.dp, vertical = 6.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
        CoverImage(thumb, 200, Modifier.size(56.dp), corner, icon)
        Column {
            Words(title, size = 14.5f, weight = 600, lines = 1, line = 1.3f)
            Words(about, Modifier.padding(top = 2.dp), 13.5f, color = Colors.text2, lines = 1)
        }
    }

/** The two lines under a cover. */
@Composable
internal fun CardWords(title: String, about: String, align: TextAlign? = null) {
    val narrow = LocalNarrow.current
    Words(title, Modifier.fillMaxWidth().padding(top = 10.dp), if (narrow) 14f else 14.5f, 600, lines = 1, line = 1.3f, align = align)
    if (about.isNotEmpty()) Words(about, Modifier.fillMaxWidth().padding(top = 1.dp), if (narrow) 13f else 13.5f, color = Colors.text2, lines = 1, align = align)
}

// ---------- genres, moods, styles and years ----------

private val fields = mapOf("genre" to "Genres", "mood" to "Moods", "style" to "Styles", "year" to "Years", "compilations" to "Compilations")
private val fieldIcons = mapOf("genre" to Icons.Tag, "mood" to Icons.Smile, "style" to Icons.Layers, "year" to Icons.Calendar, "compilations" to Icons.Copies)

fun browseTitle(field: String) = fields[field].orEmpty()

/** A colour of its own for each name, always the same one. */
internal fun hue(name: String) = name.fold(17) { h, c -> (h * 31 + c.code) % 360 }

/** Every genre (mood, style, year) there is among the albums, with how many albums when that's known; null until Plex has said. */
@Composable
internal fun browseValues(model: AppModel, field: String, all: List<Album>): List<Pair<Browsed, Int>>? {
    if (field == "year") return remember(all) { all.filter { it.year > 0 }.groupingBy { it.year }.eachCount().toSortedMap(reverseOrder()).map { (y, n) -> Browsed("year", "$y", "$y") to n } }
    val values by model.load("browse/$field") { model.parts.library.browse(field) }.collectAsState()
    return (values as? Load.Ready)?.value?.map { Browsed(field, it.key, it.title) to 0 }
}

/** The albums with a genre, mood, style or year, or that are compilations; null until Plex has said. */
@Composable
internal fun browsedAlbums(model: AppModel, b: Browsed, all: List<Album>): List<Album>? {
    if (b.field == "year") return remember(all, b) { all.filter { "${it.year}" == b.key } }
    val keys by model.load("browse/${b.field}/${b.key}") { browsedKeys(model, b) }.collectAsState()
    val set = (keys as? Load.Ready)?.value ?: return null
    return remember(all, set) { all.filter { it.key in set || b.field == "compilations" && it.various } }
}

private fun browsedKeys(model: AppModel, b: Browsed): Set<String> = if (b.field == "compilations") model.parts.library.compilations() else model.parts.library.browseAlbums(b.field, b.key)

@Composable
internal fun ValueTile(model: AppModel, b: Browsed, albums: Int, modifier: Modifier = Modifier) {
    val h = hue(b.name).toFloat()
    Column(
        modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(Brush.linearGradient(listOf(Color.hsl(h, 0.48f, 0.36f), Color.hsl((h + 35) % 360, 0.55f, 0.21f)))).clickable { model.open(Page.BrowseAlbums(b)) }.heightIn(min = 80.dp).padding(horizontal = 14.dp, vertical = 12.dp),
        Arrangement.Bottom,
    ) {
        Words(b.name, size = 15.5f, weight = 700, color = Color.White, line = 1.25f)
        if (albums > 0) Words(count(albums, "album"), Modifier.padding(top = 3.dp), 12.5f, 500, Color.White.copy(alpha = 0.7f))
    }
}

@Composable
fun BrowsePage(model: AppModel, field: String) = Paged(model, browseTitle(field), "Library", fieldIcons.getValue(field), actions = { ViewBtn(model) }) {
    val albums by model.albums.collectAsState()
    LoadedAlbums(model, albums) { all ->
        val values = browseValues(model, field, all)
        if (values == null) {
            val read = { model.parts.library.browse(field) }
            val state by model.load("browse/$field", read = read).collectAsState()
            Loaded(state, { model.reload("browse/$field", read) }, Modifier.padding(LocalBars.current)) {}
        } else if (values.isEmpty()) {
            val what = browseTitle(field).lowercase()
            Nothing(fieldIcons.getValue(field), "No $what yet", if (field == "mood" || field == "style") "Plex adds $what to albums it has matched online. Refresh the library's metadata in Plex to get them." else "Your albums don't say.", Modifier.padding(LocalBars.current))
        } else if (model.look.libView == "list") LazyColumn(Modifier.fillMaxSize(), contentPadding = pageEdges(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            items(values, key = { it.first.key }) { (b, n) ->
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable { model.open(Page.BrowseAlbums(b)) }.padding(horizontal = 10.dp, vertical = 13.dp), Arrangement.spacedBy(14.dp)) {
                    Words(b.name, Modifier.weight(1f), 15.5f, 600)
                    if (n > 0) Words(count(n, "album"), size = 13.5f, color = Colors.text2)
                }
            }
        } else LazyVerticalGrid(GridCells.Adaptive(150.dp), Modifier.fillMaxSize(), contentPadding = pageEdges(), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            items(values, key = { it.first.key }) { (b, n) -> ValueTile(model, b, n) }
        }
    }
}

@Composable
fun BrowseAlbumsPage(model: AppModel, b: Browsed) {
    val whole = b.field == "compilations"
    Paged(model, b.name, if (whole) "Library" else browseTitle(b.field), fieldIcons.getValue(b.field), actions = {
        if (!whole) {
            val pin = Pinned.browse(b)
            val on = model.isPinned(pin)
            IconBtn(if (on) Icons.PinFull else Icons.Pin, if (on) "Unpin from Home" else "Pin to Home", tint = if (on) Colors.accentText else Colors.text) { model.pin(pin) }
        }
        ViewBtn(model)
    }) {
        val albums by model.albums.collectAsState()
        LoadedAlbums(model, albums) { all ->
            val list = browsedAlbums(model, b, all)
            if (list == null) {
                val read = { browsedKeys(model, b) }
                val state by model.load("browse/${b.field}/${b.key}", read = read).collectAsState()
                Loaded(state, { model.reload("browse/${b.field}/${b.key}", read) }, Modifier.padding(LocalBars.current)) {}
            } else if (list.isEmpty()) Nothing(Icons.Album, "No albums", if (whole) "No compilations: albums by Various Artists, or ones Plex calls compilations, show here." else "No albums with ${b.name} yet.", Modifier.padding(LocalBars.current))
            else AlbumGrid(model, list) {
                val play = { shuffle: Boolean ->
                    val mine = list.mapTo(HashSet()) { it.key }
                    val at = list.withIndex().associate { (i, a) -> a.key to i }
                    model.playFrom(shuffle) { model.parts.library.songs().filter { it.albumKey in mine }.sortedWith(compareBy({ at[it.albumKey] }, { it.disc }, { it.track })) }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Words("${count(list.size, "album")} • ", color = Colors.text2)
                    LinkWords("Play all") { play(false) }
                    Words(" • ", color = Colors.text2)
                    LinkWords("Shuffle") { play(true) }
                }
            }
        }
    }
}

/** Words to tap, in the accent colour (.linkbtn). */
@Composable
fun LinkWords(text: String, modifier: Modifier = Modifier, size: Float = if (LocalNarrow.current) 15f else 14f, onClick: () -> Unit) =
    Words(text, modifier.clip(RoundedCornerShape(3.dp)).clickable(role = Role.Button, onClick = onClick), size, 600, Colors.accentText, 1)

// ---------- songs ----------

/** [songs] with the most plays ("most"), the best ratings ("rated") or the newest ("new") first. */
internal fun top(songs: List<Track>, by: String): List<Track> = when (by) {
    "new" -> songs.sortedByDescending { it.added }.take(1000)
    "most" -> songs.filter { it.plays > 0 }.sortedByDescending { it.plays }
    else -> songs.filter { it.rating > 0 }.sortedByDescending { it.rating }
}

private class SongSet(val name: String, val words: String, val none: String)

private val songSets = mapOf(
    "new" to SongSet("Recently added", "newest first", "Songs you add to your library show here."),
    "most" to SongSet("Most played", "most played first", "Songs you play show here."),
    "rated" to SongSet("Top rated", "best rated first", "Songs you rate show here."),
)

private val songSorts = listOf(
    Triple("title", "Title", "A to Z" to "Z to A"), Triple("artist", "Artist", "by artist, A to Z" to "by artist, Z to A"), Triple("album", "Album", "by album, A to Z" to "by album, Z to A"),
    Triple("plays", "Plays", "most played first" to "least played first"), Triple("rating", "Rating", "best rated first" to "lowest rated first"),
)
private val songFilters = listOf("lossless" to "Lossless", "rated" to "Rated", "unplayed" to "Never played")
private val lossless = setOf("flac", "alac", "wav", "aiff", "pcm", "ape", "wavpack")
private const val LETTERS = "#ABCDEFGHIJKLMNOPQRSTUVWXYZ"
private val marks = Regex("\\p{Mn}+")

/** The letter a name is under: # for numbers and symbols. */
internal fun letter(s: String): Char = Normalizer.normalize(s, Normalizer.Form.NFD).replace(marks, "").trim().firstOrNull()?.uppercaseChar()?.takeIf { it in 'A'..'Z' } ?: '#'

private sealed interface TrackRow {
    class Head(val letter: Char) : TrackRow
    class Song(val at: Int) : TrackRow
}

/** Every song ([set] is ""), or those of one of [songSets]. */
@Composable
fun TracksPage(model: AppModel, set: String) {
    val def = songSets[set]
    Paged(model, def?.name ?: "Tracks", "Library", Icons.Tracks) {
        val songs by model.songs.collectAsState()
        LaunchedEffect(Unit) { model.retrySongs() }
        val ratings by model.ratings.collectAsState()
        var sort by rememberSaveable { mutableStateOf("title") }
        var up by rememberSaveable { mutableStateOf(true) }
        var only by rememberSaveable { mutableStateOf(emptyList<String>()) }
        var own by rememberSaveable { mutableStateOf("") }
        val finding = if (def == null) model.finding else own
        val q = finding.trim()
        Loaded(songs, { model.reloadSongs() }, Modifier.padding(LocalBars.current)) { all ->
            val rated = { t: Track -> ratings[t.key] ?: t.rating }
            val from = remember(all, set) { if (def == null) all else top(all, set) }
            val list = remember(from, q, sort, up, only) {
                val found = from.matching(q) { it.names }.filter { t ->
                    ("lossless" !in only || t.codec.lowercase() in lossless) && ("rated" !in only || rated(t) > 0) && ("unplayed" !in only || t.plays == 0)
                }
                if (def != null) found else sorted(found, sort, up, rated)
            }
            val lettered = def == null && sort in listOf("title", "artist", "album")
            val rows = remember(list, lettered, sort) {
                buildList {
                    var last: Char? = null
                    list.forEachIndexed { i, t ->
                        if (lettered) letter(when (sort) { "artist" -> t.artist; "album" -> t.album; else -> t.title }).let { if (it != last) { last = it; add(TrackRow.Head(it)) } }
                        add(TrackRow.Song(i))
                    }
                }
            }
            val scroll = rememberLazyListState()
            val above = 3
            val play = { shuffle: Boolean -> if (list.isNotEmpty()) model.player.play(if (shuffle) list.shuffled().take(200) else list.take(200), 0, shuffle) }
            Box {
                LazyColumn(Modifier.fillMaxSize(), scroll, contentPadding = pageEdges()) {
                    item {
                        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
                            if (LocalNarrow.current) IconBtn(Icons.Back, "Back", size = 44.dp, of = 22.dp, tint = Colors.text) { if (model.canGoBack) model.back() else model.openMain(Page.Library(LibraryTab.BROWSE)) }
                            Column(Modifier.weight(1f)) {
                                Words(def?.name ?: "Tracks", size = 22f, weight = 800, line = 1.15f, lines = 1)
                                val order = def?.words ?: songSorts.first { it.first == sort }.third.let { if (up) it.first else it.second }
                                Words((if (list.size == from.size) count(list.size, "song") else "%,d of %s".format(list.size, count(from.size, "song"))) + " · $order", Modifier.padding(top = 2.dp), 12.5f, color = Colors.text2, lines = 1)
                            }
                            IconBtn(Icons.Shuffle, "Shuffle these songs", size = 44.dp, tint = Colors.text, back = Colors.raised) { play(true) }
                            IconBtn(Icons.Play, "Play these songs", Modifier.padding(start = 4.dp), size = 44.dp, tint = Colors.text, back = Colors.raised) { play(false) }
                        }
                    }
                    item { FindBox(finding, { if (def == null) model.finding = it else own = it }, "Search songs, artists and albums", Modifier.padding(top = 12.dp)) }
                    item {
                        if (def != null) Spacer(Modifier.height(20.dp))
                        else Sorts(sort, only, { k -> if (k == sort) up = !up else { sort = k; up = true } }) { k -> only = if (k in only) only - k else only + k }
                        if (model.songsNote.isNotEmpty()) Words(model.songsNote, Modifier.padding(vertical = 8.dp), color = Colors.text2)
                    }
                    if (list.isEmpty()) item { Words(if (def != null && from.isEmpty()) def.none else "No songs match.", Modifier.fillMaxWidth().padding(vertical = 56.dp), color = Colors.text2, align = TextAlign.Center) }
                    items(rows.size, key = { i -> when (val r = rows[i]) { is TrackRow.Head -> "head ${r.letter} $i"; is TrackRow.Song -> list[r.at].key } }, contentType = { rows[it] is TrackRow.Head }) { i ->
                        val end = Modifier.padding(end = if (lettered) 22.dp else 0.dp)
                        when (val r = rows[i]) {
                            is TrackRow.Head -> Box(end.fillMaxWidth().height(34.dp).ruled(false).padding(start = 2.dp, bottom = 5.dp), Alignment.BottomStart) { Words("${r.letter}", size = 14f, weight = 800, color = Colors.accentText, spacing = 0.5f) }
                            is TrackRow.Song -> TrackLine(model, list[r.at], end) { if (def == null) model.playAlbumFrom(list[r.at], all) else model.player.play(list, r.at) }
                        }
                    }
                }
                if (lettered && list.isNotEmpty()) Letters(scroll, rows, above, Modifier.align(Alignment.CenterEnd).padding(LocalBars.current).padding(top = 150.dp, bottom = 24.dp, end = 3.dp))
            }
        }
    }
}

private fun sorted(list: List<Track>, sort: String, up: Boolean, rated: (Track) -> Int): List<Track> {
    val order = Collator.getInstance().apply { strength = Collator.PRIMARY }
    val keys = HashMap<String, java.text.CollationKey>()
    fun key(s: String) = keys.getOrPut(s) { order.getCollationKey(s) }
    fun by(f: (Track) -> String) = Comparator<Track> { a, b -> key(f(a)).compareTo(key(f(b))) }
    fun Comparator<Track>.way() = if (up) this else reversed()
    val title = by { it.title }.then(by { it.artist })
    val inAlbum = compareBy<Track>({ it.disc }, { it.track }).then(title)
    return list.sortedWith(
        when (sort) {
            "artist" -> by { it.artist }.way().then(by { it.album }).then(inAlbum)
            "album" -> by { it.album }.way().then(inAlbum)
            "plays" -> compareByDescending<Track> { it.plays }.way().then(title)
            "rating" -> compareByDescending(rated).way().then(title)
            else -> title.way()
        },
    )
}

/** A search box within a page (.tr-search). */
@Composable
fun FindBox(value: String, set: (String) -> Unit, hint: String, modifier: Modifier = Modifier, onDone: () -> Unit = {}) = BasicTextField(
    value, set, modifier.fillMaxWidth().semantics { contentDescription = hint }, textStyle = words(15f).copy(color = Colors.text), singleLine = true, cursorBrush = SolidColor(Colors.text),
    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Search), keyboardActions = androidx.compose.foundation.text.KeyboardActions(onSearch = { onDone(); defaultKeyboardAction(androidx.compose.ui.text.input.ImeAction.Done) }),
    decorationBox = { inner ->
        Row(Modifier.height(46.dp).clip(CircleShape).background(Colors.raised).padding(start = 16.dp, end = 8.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
            Icon(Icons.Search, null, Modifier.size(19.dp), Colors.text2)
            Box(Modifier.weight(1f)) {
                if (value.isEmpty()) Words(hint, size = 15f, color = Colors.text3, lines = 1)
                inner()
            }
            if (value.isNotEmpty()) IconBtn(Icons.Close, "Clear", size = 32.dp, of = 16.dp) { set("") }
        }
    },
)

@Composable
private fun Sorts(sort: String, only: List<String>, onSort: (String) -> Unit, onFilter: (String) -> Unit) = Row(
    // (it fades at its end: there's more that way)
    Modifier.padding(top = 14.dp, bottom = 8.dp).fillMaxWidth().graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }.drawWithContent {
        drawContent()
        drawRect(Brush.horizontalGradient(0.86f to Color.Black, 1f to Color.Transparent), blendMode = BlendMode.DstIn)
    }.horizontalScroll(rememberScrollState()).padding(end = 40.dp),
    Arrangement.spacedBy(8.dp), Alignment.CenterVertically,
) {
    Row(Modifier.clip(RoundedCornerShape(14.dp)).background(Colors.raised).padding(3.dp), Arrangement.spacedBy(2.dp)) {
        for ((k, name) in songSorts) {
            val on = k == sort
            Box(Modifier.height(32.dp).clip(RoundedCornerShape(11.dp)).background(if (on) Color.White else Color.Transparent).clickable(role = Role.Button) { onSort(k) }.padding(horizontal = 10.dp), Alignment.Center) {
                Words(name, size = 12.5f, weight = if (on) 700 else 500, color = if (on) Color(0xFF0B0B0C) else Colors.text2, lines = 1)
            }
        }
    }
    Box(Modifier.width(1.dp).height(22.dp).background(Colors.line2))
    for ((k, name) in songFilters) {
        val on = k in only
        Box(Modifier.height(34.dp).clip(CircleShape).background(if (on) Colors.accent else Color.Transparent).border(1.dp, if (on) Colors.accent else Colors.line2, CircleShape).clickable(role = Role.Checkbox) { onFilter(k) }.padding(horizontal = 12.dp), Alignment.Center) {
            Words(name, size = 12.5f, color = if (on) Colors.onAccent else Colors.text, lines = 1)
        }
    }
}

/** A song of the Tracks page (.tr-row). */
@Composable
private fun TrackLine(model: AppModel, t: Track, modifier: Modifier, onClick: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    val player by model.player.state.collectAsState()
    val ratings by model.ratings.collectAsState()
    val rating = ratings[t.key] ?: t.rating
    val line = Colors.line
    Row(
        modifier.fillMaxWidth().height(64.dp).drawBehind { drawLine(line, Offset(0f, size.height), Offset(size.width, size.height), 1.dp.toPx()) }.held(model, t) { menu = true }.clickable(onClick = onClick), Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
    ) {
        CoverImage(t.thumb, 200, Modifier.size(44.dp), 6.dp)
        Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) {
            Words(t.title, size = 15f, weight = 600, color = if (player.track?.key == t.key) Colors.accentText else Colors.text, lines = 1, line = 1.35f)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Words(t.artist, Modifier.weight(1f, false), 12.5f, color = Colors.text2, lines = 1)
                if (model.stars && rating > 0) ListStars(rating)
            }
        }
        Words(time(t.durationMs), size = 12.5f, color = Colors.text2, lines = 1)
        IconBtn(Icons.MoreV, "More about ${t.title}", size = 32.dp) { menu = true }
    }
    if (menu) SongMenu(model, t, ofAlbum = true) { menu = false }
}

/** A to Z down the right edge: a touch on a letter, or sliding along them, jumps to its songs. */
@Composable
private fun Letters(scroll: androidx.compose.foundation.lazy.LazyListState, rows: List<TrackRow>, above: Int, modifier: Modifier) {
    val heads = remember(rows) { rows.withIndex().mapNotNull { (i, r) -> (r as? TrackRow.Head)?.let { it.letter to i } }.toMap() }
    val lit by remember(rows) { derivedStateOf { rows.take((scroll.firstVisibleItemIndex - above + 1).coerceAtLeast(1)).lastOrNull { it is TrackRow.Head }?.let { (it as TrackRow.Head).letter } } }
    val scope = rememberCoroutineScope()
    var last by remember { mutableStateOf<Char?>(null) }
    var holding by remember { mutableStateOf(false) }
    val top = with(LocalDensity.current) { LocalBars.current.calculateTopPadding().roundToPx() }
    fun jump(y: Float, height: Int) {
        val i = (y / height.coerceAtLeast(1) * LETTERS.length).toInt().coerceIn(0, LETTERS.lastIndex)
        val c = (LETTERS.drop(i) + LETTERS.take(i).reversed()).first { it in heads }
        if (c == last) return
        last = c
        scope.launch { scroll.scrollToItem(heads.getValue(c) + above, -top) }
    }
    Column(
        modifier.fillMaxHeight().clearAndSetSemantics { }.width(22.dp), Arrangement.Center, Alignment.CenterHorizontally,
    ) {
        Column(
            Modifier.weight(1f, false).height((19 * LETTERS.length).dp).clip(RoundedCornerShape(11.dp)).background(if (holding) Color.White.copy(alpha = 0.06f) else Color.Transparent)
                .pointerInput(rows) { detectTapGestures(onPress = { last = null; holding = true; jump(it.y, size.height); tryAwaitRelease(); holding = false }) }
                .pointerInput(rows) { detectDragGestures(onDragStart = { holding = true }, onDragEnd = { holding = false }, onDragCancel = { holding = false }) { c, _ -> c.consume(); jump(c.position.y, size.height) } },
        ) {
            for (c in LETTERS) Box(Modifier.weight(1f).width(22.dp).clip(RoundedCornerShape(9.dp)).background(if (c == lit) Colors.accent else Color.Transparent), Alignment.Center) {
                Words("$c", size = 10.5f, weight = 700, color = if (c == lit) Colors.onAccent else if (c in heads) Colors.accentText else Colors.text3, line = 1f)
            }
        }
    }
}
