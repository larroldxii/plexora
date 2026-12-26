package com.plexora.app.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import coil3.compose.AsyncImage
import com.plexora.app.AppModel
import com.plexora.app.Cover
import com.plexora.app.Load
import com.plexora.app.Page
import com.plexora.core.Album
import com.plexora.core.Pinned
import com.plexora.core.ArtKind
import com.plexora.core.Track
import java.util.Locale

fun time(ms: Long): String {
    val s = ms / 1000
    return if (s >= 3600) "%d:%02d:%02d".format(Locale.ROOT, s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(Locale.ROOT, s / 60, s % 60)
}

fun length(seconds: Long): String {
    val m = (seconds + 30) / 60
    return if (m >= 60) "${m / 60} h ${m % 60} min" else "$m min"
}

fun count(n: Int, one: String, many: String = "${one}s") = if (n == 1) "1 $one" else "%,d %s".format(n, many)

/** "FLAC 96/24", "MP3 320". */
fun format(t: Track): String = when {
    t.codec.isEmpty() -> ""
    t.bitDepth > 0 && t.sampleRate > 0 -> {
        val khz = t.sampleRate / 1000.0
        "${t.codec.uppercase()} ${if (khz % 1 == 0.0) khz.toInt() else khz}/${t.bitDepth}"
    }
    t.bitrate > 0 -> "${t.codec.uppercase()} ${t.bitrate}"
    else -> t.codec.uppercase()
}

@Composable
fun CoverImage(path: String, size: Int, modifier: Modifier = Modifier, corner: Dp = 8.dp, placeholder: ImageVector = Icons.Tracks) {
    Box(modifier.clip(RoundedCornerShape(corner)).background(Colors.raised), contentAlignment = Alignment.Center) {
        Icon(placeholder, null, Modifier.fillMaxSize(0.4f), tint = Colors.text3)
        if (path.isNotEmpty()) AsyncImage(Cover(path, size), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
    }
}

@Composable
fun Action(icon: ImageVector, label: String, modifier: Modifier = Modifier, tint: Color = Colors.text, enabled: Boolean = true, onClick: () -> Unit) =
    IconButton(onClick, modifier, enabled) { Icon(icon, label, tint = if (enabled) tint else Colors.text3.copy(alpha = 0.5f)) }

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier, action: @Composable RowScope.() -> Unit = {}) =
    Row(modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        action()
    }

/** What's loaded, or a spinner, or why it couldn't be with a way to try again. */
@Composable
fun <T> Loaded(state: Load<T>, retry: () -> Unit, modifier: Modifier = Modifier, content: @Composable (T) -> Unit) = when (state) {
    is Load.Ready -> content(state.value)
    is Load.Loading -> Box(modifier.fillMaxWidth().padding(48.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
    is Load.Failed -> Column(
        modifier.fillMaxWidth().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(state.message, color = Colors.text2, textAlign = TextAlign.Center)
        Button(retry) { Text("Try again") }
    }
}

@Composable
fun Empty(text: String, modifier: Modifier = Modifier) =
    Text(text, modifier.fillMaxWidth().padding(32.dp), color = Colors.text2, textAlign = TextAlign.Center)

@Composable
fun OneLine(text: String, modifier: Modifier = Modifier, color: Color = Color.Unspecified, bold: Boolean = false, small: Boolean = false) = Text(
    text, modifier, color, maxLines = 1, overflow = TextOverflow.Ellipsis,
    fontWeight = if (bold) FontWeight.SemiBold else null,
    style = if (small) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodyLarge,
)

/** A row with a picture or number, two lines, and something at its end. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ItemRow(
    title: String,
    subtitle: String,
    modifier: Modifier = Modifier,
    lead: (@Composable () -> Unit)? = null,
    highlight: Boolean = false,
    /** How many lines the subtitle may take. */
    lines: Int = 1,
    onLongClick: (() -> Unit)? = null,
    trail: @Composable RowScope.() -> Unit = {},
    onClick: () -> Unit,
) = Row(
    modifier
        .fillMaxWidth()
        .clip(RoundedCornerShape(8.dp))
        .combinedClickable(onLongClickLabel = if (onLongClick != null) "More" else null, onLongClick = onLongClick, onClick = onClick)
        .heightIn(min = 60.dp)
        .padding(start = 8.dp, top = 6.dp, bottom = 6.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    if (lead != null) {
        lead()
        Spacer(Modifier.width(14.dp))
    }
    Column(Modifier.weight(1f)) {
        OneLine(title, color = if (highlight) Colors.accentText else Colors.text, bold = highlight)
        if (subtitle.isNotEmpty()) Text(subtitle, color = Colors.text2, style = MaterialTheme.typography.bodyMedium, maxLines = lines, overflow = TextOverflow.Ellipsis)
    }
    trail()
}

/** A song. [menu] adds its own entries to the song's menu. */
@Composable
fun SongRow(
    model: AppModel,
    t: Track,
    modifier: Modifier = Modifier,
    number: Int? = null,
    subtitle: String = t.artist,
    menu: List<MenuItem> = emptyList(),
    onClick: () -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    val player by model.player.state.collectAsState()
    val ratings by model.ratings.collectAsState()
    val rating = ratings[t.key] ?: t.rating
    val downloads by model.downloads.collectAsState()
    ItemRow(
        t.title, subtitle, modifier,
        lead = {
            if (number != null) {
                Text(if (number > 0) "$number" else "", Modifier.width(28.dp), color = Colors.text3, textAlign = TextAlign.Center)
            } else {
                CoverImage(t.thumb, 200, Modifier.size(46.dp), 6.dp)
            }
        },
        highlight = player.track?.key == t.key,
        onLongClick = { open = true },
        trail = {
            if (t.key in downloads.saved) Icon(Icons.Download, "Downloaded", Modifier.size(16.dp), tint = Colors.text3)
            if (rating > 0) OneLine("★ ${stars(rating)}", Modifier.padding(horizontal = 6.dp), Colors.text2, small = true)
            OneLine(time(t.durationMs), color = Colors.text3, small = true)
            Action(Icons.More, "More about ${t.title}", tint = Colors.text2) { open = true }
        },
        onClick = onClick,
    )
    if (open) SongMenu(model, t, menu) { open = false }
}

fun stars(rating: Int): String = if (rating % 2 == 0) "${rating / 2}" else "${rating / 2}½"

class MenuItem(val icon: ImageVector, val text: String, val danger: Boolean = false, val about: String = "", val onClick: () -> Unit)

/** The song's menu: rating it, the queue, playlists, and its album and artist. */
@Composable
fun SongMenu(model: AppModel, t: Track, extra: List<MenuItem> = emptyList(), onClose: () -> Unit) {
    val ratings by model.ratings.collectAsState()
    val items = buildList {
        add(MenuItem(Icons.Queue, "Play next") { model.queueNext(listOf(t)) })
        add(MenuItem(Icons.Plus, "Add to queue") { model.queueLast(listOf(t)) })
        add(MenuItem(Icons.Playlist, "Add to playlist") { model.adding = listOf(t) })
        if (t.albumKey.isNotEmpty() && (model.page as? Page.AlbumPage)?.album?.key != t.albumKey) {
            add(MenuItem(Icons.Album, "Go to album") {
                model.open(Page.AlbumPage(Album(t.albumKey, t.album, t.artist, t.artistKey, t.year, thumb = t.thumb)))
            })
        }
        if (t.artistKey.isNotEmpty() && (model.page as? Page.ArtistPage)?.key != t.artistKey) {
            add(MenuItem(Icons.Artist, "Go to artist") { model.open(Page.ArtistPage(t.artistKey, t.artist)) })
        }
        add(downloadItem(model, songDownload(t)))
        add(MenuItem(Icons.Share, "Share") { model.share(t) })
        addAll(extra)
    }
    Menu(t.title, listOf(t.artist, format(t)).filter { it.isNotEmpty() }.joinToString(" • "), items, onClose) {
        Stars(ratings[t.key] ?: t.rating) { model.rate(t, it) }
    }
}

/** Five stars. Tapping the last one lit makes it half, then takes the rating away. */
@Composable
fun Stars(rating: Int, onRate: (Int) -> Unit) = Row {
    for (i in 1..5) {
        val on = rating >= i * 2
        val half = rating == i * 2 - 1
        IconButton({ onRate(if (rating == i * 2) i * 2 - 1 else if (half) 0 else i * 2) }) {
            Icon(
                if (on) Icons.StarFull else if (half) Icons.StarHalf else Icons.Star,
                if (i == 1) "1 star" else "$i stars",
                tint = if (on || half) Colors.accentText else Colors.text3,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Menu(title: String, subtitle: String, items: List<MenuItem>, onClose: () -> Unit, top: (@Composable () -> Unit)? = null) =
    ModalBottomSheet(onClose, containerColor = Colors.raised, contentColor = Colors.text) {
        LazyColumn(Modifier.navigationBarsPadding()) {
            item {
                Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 8.dp)) {
                    OneLine(title, bold = true)
                    if (subtitle.isNotEmpty()) OneLine(subtitle, color = Colors.text2, small = true)
                }
                if (top != null) Box(Modifier.padding(horizontal = 8.dp)) { top() }
            }
            items(items) { m ->
                val color = if (m.danger) Colors.red else Colors.text
                ItemRow(
                    m.text, m.about, Modifier.padding(horizontal = 12.dp),
                    lead = { Icon(m.icon, null, tint = color) },
                    lines = 4,
                ) {
                    onClose()
                    m.onClick()
                }
            }
        }
    }

class Choice<T>(val value: T, val name: String, val about: String = "")

/** A setting with a few choices, picked from a list. */
@Composable
fun <T> Pick(title: String, choices: List<Choice<T>>, value: T, set: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val now = choices.first { it.value == value }
    ItemRow(title, now.name) { open = true }
    if (open) Menu(title, now.about, choices.map { c -> MenuItem(if (c.value == value) Icons.Check else Icons.Blank, c.name, about = c.about) { set(c.value) } }, { open = false })
}

/**
 * For a dialog with a text field: a width of its own. At the usual one Android tries two widths each
 * time, the field asks to be laid out again after each, and that goes on for as long as it's open.
 */
val fieldDialog = DialogProperties(usePlatformDefaultWidth = false)
val fieldDialogWidth = Modifier.padding(horizontal = 28.dp).widthIn(max = 480.dp)

@Composable
fun NameDialog(title: String, start: String, button: String, onClose: () -> Unit, label: String = "Name", long: Boolean = false, onDone: (String) -> Unit) {
    var name by remember { mutableStateOf(start) }
    AlertDialog(
        onClose, modifier = fieldDialogWidth, properties = fieldDialog,
        title = { Text(title) },
        text = { OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), label = { Text(label) }, singleLine = !long, minLines = if (long) 3 else 1) },
        confirmButton = { TextButton({ onClose(); onDone(name) }, enabled = long || name.isNotBlank()) { Text(button) } },
        dismissButton = { TextButton(onClose) { Text("Cancel") } },
    )
}

@Composable
fun AlbumCard(model: AppModel, a: Album, modifier: Modifier = Modifier, subtitle: String = a.artist) {
    var open by remember { mutableStateOf(false) }
    Tile(a.title, listOf(subtitle, if (a.year > 0) "${a.year}" else "").filter { it.isNotEmpty() }.joinToString(" • "), a.thumb, modifier, { open = true }) {
        model.open(Page.AlbumPage(a))
    }
    if (open) AlbumMenu(model, a) { open = false }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun Tile(title: String, subtitle: String, thumb: String, modifier: Modifier = Modifier, onLongClick: (() -> Unit)? = null, onClick: () -> Unit) =
    Column(
        modifier.clip(RoundedCornerShape(8.dp)).combinedClickable(onLongClick = onLongClick, onClick = onClick),
    ) {
        CoverImage(thumb, 400, Modifier.fillMaxWidth().aspectRatio(1f))
        OneLine(title, Modifier.padding(top = 8.dp), bold = true, small = true)
        OneLine(subtitle, Modifier.padding(bottom = 4.dp), Colors.text2, small = true)
    }

@Composable
fun AlbumMenu(model: AppModel, a: Album, onClose: () -> Unit) {
    val songs = { model.parts.library.albumTracks(a.key) }
    Menu(
        a.title, a.artist,
        buildList {
            add(MenuItem(Icons.Play, "Play") { model.playFrom { songs() } })
            add(MenuItem(Icons.Shuffle, "Shuffle") { model.playFrom(shuffle = true) { songs() } })
            add(MenuItem(Icons.Queue, "Play next") { model.act { model.queueNext(model.io(songs)) } })
            add(MenuItem(Icons.Plus, "Add to queue") { model.act { model.queueLast(model.io(songs)) } })
            add(MenuItem(Icons.Playlist, "Add to playlist") { model.act { model.adding = model.io(songs) } })
            if (a.artistKey.isNotEmpty() && model.page !is Page.ArtistPage) {
                add(MenuItem(Icons.Artist, "Go to artist") { model.open(Page.ArtistPage(a.artistKey, a.artist)) })
            }
            add(downloadItem(model, albumDownload(a)))
            add(MenuItem(Icons.Share, "Share") { model.share(a) })
            add(pinItem(model, Pinned.album(a)))
            add(MenuItem(Icons.Image, "Change cover") { model.open(Page.ArtworkPage(ArtKind.ALBUM, a.key, a.title, a.artist)) })
        },
        onClose,
    )
}
