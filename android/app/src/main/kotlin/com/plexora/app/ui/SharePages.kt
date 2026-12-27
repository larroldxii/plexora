package com.plexora.app.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.plexora.app.AppModel
import com.plexora.app.Sharing
import com.plexora.app.Load
import com.plexora.app.Page
import com.plexora.app.openLink
import com.plexora.app.shareText
import com.plexora.core.Album
import com.plexora.core.Linked
import com.plexora.core.Music
import com.plexora.core.Service
import com.plexora.core.Track
import com.plexora.core.music
import com.plexora.core.wishId
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Whether the service can be asked for a song's own page; the rest get a link that searches. */
private fun canFind(model: AppModel, s: Service) = s == Service.APPLE || s == Service.DEEZER || s == Service.SPOTIFY && model.spotify.connected

/** The most songs in a list sent as text: more is too much for other apps to take. */
private const val LIST_MAX = 1000

/** A list of songs as text. */
fun songList(title: String, songs: List<Music>): String = buildString {
    appendLine(title).appendLine()
    songs.take(LIST_MAX).forEachIndexed { i, m -> appendLine("${i + 1}. ${name(m)}${if (m.isAlbum) " (album)" else ""}") }
    if (songs.size > LIST_MAX) append("…and ${songs.size - LIST_MAX} more")
}.trimEnd()

internal fun name(m: Music) = listOf(m.title, m.artist).filter { it.isNotEmpty() }.joinToString(" - ")

@Composable
private fun MusicTop(m: Music, icon: androidx.compose.ui.graphics.vector.ImageVector = if (m.isAlbum) Icons.Album else Icons.Tracks, about: String = "") =
    Row(Modifier.padding(horizontal = 20.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        CoverImage(m.cover, 200, Modifier.size(64.dp), placeholder = icon)
        Spacer(Modifier.width(14.dp))
        Column {
            OneLine(m.title, bold = true)
            OneLine(about.ifEmpty { listOf(m.artist, m.album).filter { it.isNotEmpty() }.joinToString(" • ") }, color = Colors.text2, small = true)
        }
    }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun Sheet(onClose: () -> Unit, content: androidx.compose.foundation.lazy.LazyListScope.() -> Unit) =
    ModalBottomSheet(onClose, sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded)), containerColor = Colors.raised, contentColor = Colors.text) {
        LazyColumn(Modifier.navigationBarsPadding(), content = content)
    }

internal val rowPadding = Modifier.padding(horizontal = 12.dp)

/** Sends a song's or album's page on a streaming service, so a friend can play it on theirs. */
@Composable
fun ShareSheet(model: AppModel, what: Sharing, sample: Boolean = false, onClose: () -> Unit) {
    val m = what.music
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var sending by remember { mutableStateOf<Service?>(null) }
    Sheet(onClose) {
        item { MusicTop(m) }
        what.gift?.let { g ->
            item { ItemRow("A friend on Plex", "Adds it to their Plex", rowPadding, lead = { Icon(Icons.People, null) }) { onClose(); model.giving = g } }
        }
        items(Service.entries.sortedByDescending { it == model.shareFirst }) { s ->
            val page = if (canFind(model, s)) model.pageOn(s, m).collectAsState().value else null
            val hint = when {
                page is Load.Loading -> "Looking…"
                (page as? Load.Ready)?.value != null -> "Straight to the ${if (m.isAlbum) "album" else "song"}"
                else -> "Opens a search for it"
            }
            ItemRow(
                s.title, hint, rowPadding, lead = { Icon(Icons.Share, null) },
                onLongClick = { model.shareFirst(s) },
                trail = {
                    if (sending == s) CircularProgressIndicator(Modifier.size(20.dp))
                    else if (s == model.shareFirst) Icon(Icons.StarFull, "Kept at the top", Modifier.size(18.dp), tint = Colors.accentText)
                },
            ) {
                if (sending == null) {
                    sending = s
                    scope.launch {
                        val found = if (page == null) null else withTimeoutOrNull(12_000) { (model.pageOn(s, m).first { it !is Load.Loading } as? Load.Ready)?.value }
                        onClose()
                        shareText(context, found ?: s.search(m))
                    }
                }
            }
        }
        item {
            ItemRow("The title and artist", "As text", rowPadding, lead = { Icon(Icons.Copies, null) }) {
                onClose()
                shareText(context, name(m))
            }
            Text("Hold a service to keep it at the top.", Modifier.padding(horizontal = 20.dp, vertical = 12.dp), color = Colors.text3, style = MaterialTheme.typography.bodySmall)
        }
    }
}

/** What a link shared from another app is of, looked for in the library. */
@Composable
fun SharedSheet(model: AppModel, text: String) {
    val read = { model.parts.links.open(text) }
    val found by model.load("link/$text", read = read).collectAsState()
    val close = model::closeShared
    val context = LocalContext.current
    fun follow(link: String) {
        close()
        if (!openLink(context, link)) model.say("There's no app to open that link with.")
    }
    Sheet(close) {
        when (val f = found) {
            is Load.Loading -> item {
                Row(Modifier.padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(22.dp))
                    Text("Looking for it in your library…", Modifier.padding(start = 14.dp), color = Colors.text2)
                }
            }
            is Load.Failed -> item {
                Verdict(f.message)
                Text(
                    "Links to songs and albums on Spotify, Apple Music, Deezer, YouTube Music and Tidal work, and playlists on Spotify, Apple Music and Deezer.",
                    Modifier.padding(horizontal = 20.dp), color = Colors.text2, style = MaterialTheme.typography.bodyMedium,
                )
                ItemRow("Try again", "", rowPadding, lead = { Icon(Icons.Repeat, null) }) { model.reload("link/$text", read) }
            }
            is Load.Ready -> when (val x = f.value) {
                is Linked.One -> one(model, x, close, ::follow)
                is Linked.Songs -> songs(model, x, close, ::follow)
            }
        }
    }
}

@Composable
private fun Verdict(text: String) = Text(text, Modifier.padding(horizontal = 20.dp, vertical = 10.dp), fontWeight = FontWeight.SemiBold)

private fun albumOf(t: Track) = Album(t.albumKey, t.album, t.artist, t.artistKey, t.year, thumb = t.thumb)

private fun androidx.compose.foundation.lazy.LazyListScope.one(model: AppModel, x: Linked.One, close: () -> Unit, follow: (String) -> Unit) {
    fun row(icon: androidx.compose.ui.graphics.vector.ImageVector, text: String, about: String = "", does: () -> Unit) = item {
        ItemRow(text, about, rowPadding, lead = { Icon(icon, null) }) { close(); does() }
    }
    val m = x.what
    val kind = if (m.isAlbum) "album" else "song"
    val album = x.albums.firstOrNull()
    val song = x.songs.firstOrNull()
    item { MusicTop(album?.music() ?: song?.music() ?: m) }
    if (album != null || song != null) {
        item { Verdict("You have this $kind") }
        val read = { if (album != null) model.parts.library.albumTracks(album.key) else listOf(song!!) }
        row(Icons.Play, "Play") { model.playFrom { read() } }
        row(Icons.Queue, "Play next") { model.act { model.queueNext(model.io(read)) } }
        row(Icons.Plus, "Add to queue") { model.act { model.queueLast(model.io(read)) } }
        val home = album ?: albumOf(song!!)
        if (home.key.isNotEmpty()) row(Icons.Album, if (album != null) "Open album" else "Go to album", if (album == null) home.title else "") { model.open(Page.AlbumPage(home)) }
        return
    }
    item {
        Verdict("This $kind isn't in your library")
        val wishes by model.wishes.collectAsState()
        val on = m in wishes
        ItemRow(
            if (on) "On your Wishlist" else "Save for later", if (on) "See the list" else "On your Wishlist, which tells you when you have it", rowPadding,
            lead = { Icon(if (on) Icons.Check else Icons.Bookmark, null) },
        ) {
            close()
            if (on) model.openMain(Page.Wishlist) else model.wish(listOf(m))
        }
    }
    if (x.others.isNotEmpty()) item { Text("Other versions you have", Modifier.padding(horizontal = 20.dp, vertical = 8.dp), color = Colors.text2) }
    items(x.others) { t -> ItemRow(t.title, listOf(t.album, time(t.durationMs)).joinToString(" • "), rowPadding, lead = { Icon(Icons.Play, null) }) { close(); model.player.play(listOf(t)) } }
    x.by?.takeIf { it.artistKey.isNotEmpty() }?.let { a -> row(Icons.Artist, "More by ${a.artist}", "In your library") { model.open(Page.ArtistPage(a.artistKey, a.artist)) } }
    row(Icons.Globe, "Open in ${x.service.title}") { follow(x.link) }
}

/** A friend's playlist: which of its songs you have (to play, or keep as a playlist), and the ones you don't (for the Wishlist). */
private fun androidx.compose.foundation.lazy.LazyListScope.songs(model: AppModel, x: Linked.Songs, close: () -> Unit, follow: (String) -> Unit) {
    val have = x.songs.mapNotNull { it.second }
    val miss = x.songs.filter { it.second == null }.map { it.first.copy(url = it.first.url.ifEmpty { x.link }) }
    item {
        MusicTop(Music(false, x.title, x.by, cover = x.cover), Icons.Playlist, listOf(x.by, x.service.title, count(x.songs.size, "song")).filter { it.isNotEmpty() }.joinToString(" • "))
        Verdict(if (have.isEmpty()) "None of its songs are in your library" else if (miss.isEmpty()) "You have every song" else "You have ${have.size} of ${x.songs.size} songs")
        val cut = when {
            x.service == Service.SPOTIFY && x.songs.size >= 100 -> "Spotify shows other apps only the first 100 songs of a playlist."
            x.total > x.songs.size -> "${x.service.title} showed only ${x.songs.size} of its ${count(x.total, "song")}."
            else -> ""
        }
        if (cut.isNotEmpty()) Text(cut, Modifier.padding(horizontal = 20.dp).padding(bottom = 8.dp), color = Colors.text2, style = MaterialTheme.typography.bodyMedium)
    }
    if (have.isNotEmpty()) item {
        ItemRow(if (miss.isEmpty()) "Play" else "Play the ones you have", "", rowPadding, lead = { Icon(Icons.Play, null) }) { close(); model.player.play(have) }
        ItemRow("Add to a playlist", "The ${count(have.size, "song")} you have", rowPadding, lead = { Icon(Icons.Playlist, null) }) { close(); model.adding = have }
    }
    if (miss.isNotEmpty()) item {
        val wishes by model.wishes.collectAsState()
        val left = miss.filter { it !in wishes }
        ItemRow(
            if (left.isEmpty()) "The missing songs are on your Wishlist" else if (miss.size == 1) "Save the missing song" else "Save the missing songs",
            if (left.isEmpty()) "See the list" else "${left.size} for your Wishlist", rowPadding, lead = { Icon(if (left.isEmpty()) Icons.Check else Icons.Bookmark, null) },
        ) {
            close()
            if (left.isEmpty()) model.openMain(Page.Wishlist) else model.wish(left)
        }
    }
    item { ItemRow("Open in ${x.service.title}", "", rowPadding, lead = { Icon(Icons.Globe, null) }) { follow(x.link) } }
    if (miss.isNotEmpty()) item { SectionTitle("Not in your library", Modifier.padding(horizontal = 20.dp)) }
    items(miss) { m -> SaveRow(model, m, rowPadding) }
    if (have.isNotEmpty()) item { SectionTitle("In your library", Modifier.padding(horizontal = 20.dp)) }
    itemsIndexed(have) { i, t -> ItemRow(t.title, t.artist, rowPadding, lead = { CoverImage(t.thumb, 200, Modifier.size(46.dp), 6.dp) }) { close(); model.player.play(have, i) } }
}

/** Something that isn't in the library: a tap puts it on the Wishlist, or takes it off. */
@Composable
internal fun SaveRow(model: AppModel, m: Music, modifier: Modifier = Modifier, about: String = m.artist) {
    val wishes by model.wishes.collectAsState()
    val on = m in wishes
    ItemRow(
        m.title, about, modifier,
        lead = { CoverImage(m.cover, 200, Modifier.size(46.dp), 6.dp, if (m.isAlbum) Icons.Album else Icons.Tracks) },
        trail = { Icon(if (on) Icons.Check else Icons.Plus, if (on) "On your Wishlist" else "Save to your Wishlist", Modifier.padding(horizontal = 12.dp), tint = if (on) Colors.accentText else Colors.text2) },
    ) { if (on) model.unwish(setOf(m.wishId), quiet = true) else model.wish(listOf(m), quiet = true) }
}

/** This version's notes, once after an update. */
@Composable
fun WhatsNew(notes: String, onClose: () -> Unit) = AlertDialog(
    onClose,
    title = { Text("What's new") },
    text = { Text(notes, Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) },
    confirmButton = { TextButton(onClose) { Text("Got it") } },
)
