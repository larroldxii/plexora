package com.plexora.app.ui

import androidx.compose.foundation.border
import androidx.annotation.OptIn
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.plexora.app.AppModel
import com.plexora.app.ArtOf
import com.plexora.app.Cover
import com.plexora.app.LibraryTab
import com.plexora.app.Load
import com.plexora.app.Page
import com.plexora.app.player.PlayerState
import com.plexora.app.share
import com.plexora.core.Album
import com.plexora.core.ArtKind
import com.plexora.core.Library
import com.plexora.core.Pinned
import com.plexora.core.Playlist
import com.plexora.core.Track
import com.plexora.core.with
import java.util.Locale
import kotlin.math.ceil

fun time(ms: Long): String {
    val s = ms / 1000
    return if (s >= 3600) "%d:%02d:%02d".format(Locale.ROOT, s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(Locale.ROOT, s / 60, s % 60)
}

fun length(seconds: Long): String {
    val m = (seconds + 30) / 60
    return if (m >= 60) "${m / 60} h ${m % 60} min" else "$m min"
}

fun count(n: Int, one: String, many: String = "${one}s") = if (n == 1) "1 $one" else "%,d %s".format(n, many)

/** The format of the song playing, or what Plex makes of it. */
fun format(t: Track, state: PlayerState): String = state.conversion?.takeIf { state.track?.key == t.key }?.let { if (it.needed) "MP3 ${it.kbps} (converted by Plex)" else "MP3 ${it.kbps}" } ?: format(t)

/** "FLAC 96/24", "FLAC 1097 kbps" until Plex has said more, "MP3 320 kbps", "FLAC 48/24 5.1". */
fun format(t: Track): String {
    if (t.codec.isEmpty()) return ""
    val name = t.codec.uppercase()
    val layout = when (t.channels) { 0, 1, 2 -> ""; 3 -> " 2.1"; 4 -> " 4.0"; 5 -> " 5.0"; 6 -> " 5.1"; 7 -> " 6.1"; 8 -> " 7.1"; else -> " ${t.channels} ch" }
    return when {
        t.lossless && t.sampleRate > 0 -> {
            val khz = "%.1f".format(Locale.ROOT, t.sampleRate / 1000.0).removeSuffix(".0")
            "$name $khz/${if (t.bitDepth > 0) t.bitDepth else 16}$layout"
        }
        t.bitrate > 0 -> "$name ${t.bitrate} kbps$layout"
        else -> name + layout
    }
}

@Composable
fun CoverImage(path: String, size: Int, modifier: Modifier = Modifier, corner: Dp = 8.dp, placeholder: ImageVector = Icons.Tracks) {
    Box(modifier.clip(RoundedCornerShape(corner)).background(Colors.raised), contentAlignment = Alignment.Center) {
        Icon(placeholder, null, Modifier.fillMaxSize(0.4f), tint = Colors.text3)
        if (path.isNotEmpty()) AsyncImage(Cover(path, size), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
    }
}

/** What's loaded, or a spinner, or why it couldn't be with a way to try again. */
@Composable
fun <T> Loaded(state: Load<T>, retry: () -> Unit, modifier: Modifier = Modifier, content: @Composable (T) -> Unit) = when (state) {
    is Load.Ready -> content(state.value)
    is Load.Loading -> Waiting(modifier.padding(top = 24.dp))
    is Load.Failed -> Column(modifier.fillMaxWidth().padding(32.dp), Arrangement.spacedBy(16.dp), Alignment.CenterHorizontally) {
        Words(state.message, color = Colors.text2, align = TextAlign.Center)
        Btn("Try again", onClick = retry)
    }
}

fun stars(rating: Int): String = if (rating % 2 == 0) "${rating / 2}" else "${rating / 2}½"

class MenuItem(
    val icon: ImageVector, val text: String, val danger: Boolean = false, val about: String = "",
    /** The menu stays open. */
    val stays: Boolean = false,
    /** Shown in place of the icon: something's cover ("" for one without). */
    val pic: String? = null,
    /** The ✓ is only its icon, not what's chosen now. */
    val mark: Boolean = false,
    /** Not to pick: the heading of those after it. */
    val head: Boolean = false,
    /** Its icon in the menus that have a look of their own, where the ✓ is at the end. */
    val alt: ImageVector? = null,
    val onClick: () -> Unit,
) {
    fun plainIcon() = MenuItem(icon, text, danger, about, stays, pic, true, false, alt, onClick)
}

/** The song's menu: playing it [onPlay], the queue, playlists, sharing it, its album and artist, and what its page adds. */
@Composable
fun SongMenu(model: AppModel, t: Track, extra: List<MenuItem> = emptyList(), onPlay: (() -> Unit)? = null, ofAlbum: Boolean = false, onClose: () -> Unit) {
    var naming by remember { mutableStateOf(false) }
    if (naming) return NewFromAlbum(model, t.albumKey, onClose)
    val ratings by model.ratings.collectAsState()
    val download = downloadItem(model, songDownload(t))
    val items = buildList {
        if (onPlay != null) add(MenuItem(Icons.Play, if (model.page is Page.AlbumPage || model.page is Page.PlaylistPage) "Play from here" else "Play", onClick = onPlay))
        add(MenuItem(Icons.Next, "Play next") { model.queueNext(listOf(t)) })
        add(MenuItem(Icons.Queue, "Add to queue") { model.queueLast(listOf(t)) })
        add(MenuItem(Icons.Related, "Play songs like this") { model.playLike(t) })
        add(MenuItem(Icons.Mix, "Find songs that mix well…") { model.findMixing(listOf(t), (model.page as? Page.PlaylistPage)?.playlist) })
        add(MenuItem(Icons.Playlist, "Build a playlist from this…") { model.buildFrom = t })
        add(MenuItem(Icons.PlaylistAdd, "Add to playlist…") { model.adding = listOf(t) })
        if (ofAlbum && t.albumKey.isNotEmpty()) add(MenuItem(Icons.Playlist, "New Plex playlist from album…", stays = true) { naming = true })
        add(MenuItem(Icons.Share, "Share") { model.share(t) })
        add(download)
        val on = model.page
        val album = t.albumKey.isNotEmpty() && (on as? Page.AlbumPage)?.album?.key != t.albumKey
        val artist = t.artistKey.isNotEmpty() && (on as? Page.ArtistPage)?.key != t.artistKey
        if (album || artist) add(MenuLine)
        if (album) add(MenuItem(Icons.Album, "Go to album") { model.open(Page.AlbumPage(Album(t.albumKey, t.album, t.artist, t.artistKey, t.year, thumb = t.thumb))) })
        if (artist) add(MenuItem(Icons.Artist, "Go to artist") { model.open(Page.ArtistPage(t.artistKey, t.artist)) })
        if (extra.isNotEmpty()) add(MenuLine)
        addAll(extra)
    }
    Menu(t.title, listOf(t.artist, format(t)).filter { it.isNotEmpty() }.joinToString(" • "), items, onClose, t.thumb, top = if (!model.stars) null else ({
        Row(Modifier.padding(horizontal = 6.dp), Arrangement.spacedBy(11.dp), Alignment.CenterVertically) {
            Icon(Icons.Heart, null, Modifier.size(17.dp), Colors.text2)
            Words("Rating", Modifier.weight(1f))
            Stars(ratings[t.key] ?: t.rating) { model.rate(t, it) }
        }
    }))
}

/** Five stars. The left half of one is half a star, and a tap on the rating it has clears it. */
@Composable
fun Stars(rating: Int, box: Dp = 36.dp, of: Dp = 26.dp, onRate: (Int) -> Unit) {
    val now by rememberUpdatedState(rating)
    val rate by rememberUpdatedState(onRate)
    // (what's under the finger shows until it's lifted)
    var over by remember { mutableStateOf<Int?>(null) }
    Row(Modifier.pointerInput(Unit) {
        fun under(x: Float) = ceil(x / size.width.coerceAtLeast(1) * 10).toInt().coerceIn(1, 10)
        fun set(r: Int) = rate(if (r == now) 0 else r)
        awaitEachGesture {
            val down = awaitFirstDown()
            down.consume()
            over = under(down.position.x)
            var x = down.position.x
            val whole = drag(down.id) {
                it.consume()
                x = it.position.x
                over = under(x)
            }
            over = null
            if (whole) set(under(x))
        }
    }) {
      for (i in 1..5) {
        val shown = over ?: rating
        val on = shown >= i * 2
        val half = shown == i * 2 - 1
        Box(Modifier.size(box).semantics { role = Role.Button; onClick { onRate(if (rating == i * 2) 0 else i * 2); true } }, Alignment.Center) {
            Icon(
                if (on) Icons.StarFull else if (half) Icons.StarHalf else Icons.Star,
                if (i == 1) "1 star" else "$i stars", Modifier.size(of),
                tint = if (on || half) Colors.text else Colors.text3,
            )
        }
      }
    }
}

class Choice<T>(val value: T, val name: String, val about: String = "")

/** Asks for a name, or something longer. */
@Composable
fun NameDialog(title: String, start: String, button: String, onClose: () -> Unit, label: String = "Name", long: Boolean = false, about: String = "", onDone: (String) -> Unit) {
    var name by remember { mutableStateOf(start) }
    val go = { if (long || name.isNotBlank()) { onClose(); onDone(name) } }
    Modal(title, onClose, wide = 480.dp, foot = {
        Btn("Cancel", kind = Kind.GHOST, onClick = onClose)
        Btn(button, kind = Kind.PRIMARY, enabled = long || name.isNotBlank(), onClick = go)
    }) {
        Field(name, { name = it }, Modifier.fillMaxWidth(), label, title, lines = if (long) 4 else 1, onDone = go)
        if (about.isNotEmpty()) Words(about, Modifier.padding(top = 8.dp), 12.5f, color = Colors.text2)
    }
}

@Composable
fun AlbumCard(model: AppModel, a: Album, modifier: Modifier = Modifier, subtitle: String = a.artist) {
    var open by remember { mutableStateOf(false) }
    val chosen = model.chosen
    if (chosen != null) {
        val on = a.key in chosen
        val blue = Colors.accent
        Tile(a.title, listOf(subtitle, if (a.year > 0) "${a.year}" else "").filter { it.isNotEmpty() }.joinToString(" • "), a.thumb, modifier.semantics { selected = on }, { open = true }, over = {
            Box(Modifier.matchParentSize().then(if (on) Modifier.border(3.dp, blue, RoundedCornerShape(4.dp)) else Modifier)) {
                Box(Modifier.padding(8.dp).size(26.dp).clip(CircleShape).background(if (on) blue else Color.Black.copy(alpha = 0.6f)).border(2.dp, if (on) blue else Color.White, CircleShape), Alignment.Center) {
                    if (on) Icon(Icons.Check, null, Modifier.size(16.dp), Color.White)
                }
            }
        }) { model.choose(a.key) }
    } else Tile(a.title, listOf(subtitle, if (a.year > 0) "${a.year}" else "").filter { it.isNotEmpty() }.joinToString(" • "), a.thumb, modifier, { open = true }) {
        model.open(Page.AlbumPage(a))
    }
    if (open) AlbumMenu(model, a) { open = false }
}

/** Something with a cover over its name (.album). */
@Composable
fun Tile(title: String, subtitle: String, thumb: String, modifier: Modifier = Modifier, onLongClick: (() -> Unit)? = null, over: (@Composable BoxScope.() -> Unit)? = null, onClick: () -> Unit) = Column(modifier.pressable(onClick, onLongClick)) {
    Box {
        CoverImage(thumb, 400, Modifier.fillMaxWidth().aspectRatio(1f), 4.dp, Icons.Album)
        over?.invoke(this)
    }
    CardWords(title, subtitle)
}

/** Tapped, or held for more. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun Modifier.pressable(onClick: () -> Unit, onHold: (() -> Unit)? = null): Modifier =
    combinedClickable(onLongClickLabel = if (onHold != null) "More" else null, onLongClick = onHold, onClick = onClick)

@Composable
internal fun NewFromAlbums(model: AppModel, keys: List<String>, onClose: () -> Unit) =
    NameDialog("New Plex playlist", "", "Create playlist", onClose, "Playlist name", about = "A Plex playlist with ${count(keys.size, "album")}, in the order you picked them.") { n -> model.act { model.createPlaylist(n, model.io { songsOf(model, keys) }) } }

private fun songsOf(model: AppModel, keys: List<String>) = keys.flatMap(model.parts.library::albumTracks)

/** For the albums picked. */
@Composable
private fun ChosenMenu(model: AppModel, keys: List<String>, onClose: () -> Unit) {
    var naming by remember { mutableStateOf(false) }
    if (naming) return NewFromAlbums(model, keys, onClose)
    Menu(
        count(keys.size, "album"), "",
        listOf(
            MenuItem(Icons.Play, "Play ${keys.size} albums") { model.playChosen(keys) },
            MenuItem(Icons.Shuffle, "Shuffle") { model.playFrom(shuffle = true) { songsOf(model, keys) } },
            MenuItem(Icons.Next, "Play next") { model.act { model.queueNext(model.io { songsOf(model, keys) }) } },
            MenuItem(Icons.Queue, "Add to queue") { model.act { model.queueLast(model.io { songsOf(model, keys) }) } },
            MenuLine,
            MenuItem(Icons.Playlist, "New Plex playlist…", stays = true) { naming = true },
        ),
        { if (!naming) onClose() },
    )
}

/** Over the albums while some are picked (.selbar). */
@Composable
internal fun ChosenBar(model: AppModel, keys: List<String>) {
    var naming by remember { mutableStateOf(false) }
    FlowRow(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Color(0xF01C1C1F)).padding(start = 16.dp, end = 10.dp, top = 8.dp, bottom = 8.dp),
        Arrangement.spacedBy(8.dp), Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Words("${count(keys.size, "album")} selected", Modifier.weight(1f), weight = 600, color = Color.White, lines = 1)
        Btn("Play", icon = Icons.Play, small = true, enabled = keys.isNotEmpty()) { model.playChosen(keys) }
        Btn("Create Plex playlist", icon = Icons.Playlist, small = true, enabled = keys.isNotEmpty()) { naming = true }
        Btn("Clear", kind = Kind.GHOST, small = true) { model.chosen = null }
    }
    if (naming) NewFromAlbums(model, keys) { naming = false }
}

private fun AppModel.playChosen(keys: List<String>) = playFrom { songsOf(this, keys) }

@Composable
private fun NewFromAlbum(model: AppModel, key: String, onClose: () -> Unit) =
    NameDialog("New Plex playlist", "", "Create playlist", onClose, "Playlist name", about = "A Plex playlist with this album's songs, in their order.") { n -> model.act { model.createPlaylist(n, model.io { model.parts.library.albumTracks(key) }) } }

@Composable
fun AlbumMenu(model: AppModel, a: Album, onClose: () -> Unit) {
    model.chosen?.let { if (it.size > 1 && a.key in it) return ChosenMenu(model, it, onClose) }
    val wide = LocalConfiguration.current.screenWidthDp > 760
    val songs = { model.parts.library.albumTracks(a.key) }
    var naming by remember { mutableStateOf(false) }
    if (naming) return NewFromAlbum(model, a.key, onClose)
    val here = (model.page as? Page.AlbumPage)?.album?.key == a.key
    val download = downloadItem(model, albumDownload(a))
    Menu(
        a.title, a.artist,
        buildList {
            if (!here) {
                add(MenuItem(Icons.Play, "Play") { model.playFrom { songs() } })
                add(MenuItem(Icons.Shuffle, "Shuffle") { model.playFrom(shuffle = true) { songs() } })
            }
            add(MenuItem(Icons.Next, "Play next") { model.act { model.queueNext(model.io(songs)) } })
            add(MenuItem(Icons.Queue, "Add to queue") { model.act { model.queueLast(model.io(songs)) } })
            add(MenuLine)
            add(MenuItem(Icons.Playlist, "New Plex playlist…", stays = true) { naming = true })
            add(MenuItem(Icons.PlaylistAdd, "Add to playlist…") { model.act { model.adding = model.io(songs) } })
            add(download)
            add(pinItem(model, Pinned.album(a)))
            if (!here) {
                add(favourItem(model, Pinned.album(a)))
                add(MenuItem(Icons.Share, "Share") { model.share(a) })
            }
            add(MenuItem(Icons.Image, "Change cover…") { model.artOf = ArtOf(ArtKind.ALBUM, a.key, a.title, a.artist) })
            add(MenuLine)
            if (wide && model.chosen == null && model.page == Page.Library(LibraryTab.ALBUMS) && model.look.libView != "list") add(MenuItem(Icons.Copies, "Select several…") { model.chosen = listOf(a.key) })
            if (!here) add(MenuItem(Icons.Album, "Open album") { model.open(Page.AlbumPage(a)) })
            if (a.artistKey.isNotEmpty() && model.page !is Page.ArtistPage) add(MenuItem(Icons.Artist, "Go to artist") { model.open(Page.ArtistPage(a.artistKey, a.artist)) })
        },
        onClose, a.thumb,
    )
}
