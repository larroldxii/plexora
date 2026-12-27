package com.plexora.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.plexora.app.AppModel
import com.plexora.app.Gift
import com.plexora.app.Load
import com.plexora.app.Page
import com.plexora.app.Sharing
import com.plexora.app.openLink
import com.plexora.app.shareText
import com.plexora.core.Album
import com.plexora.core.Linked
import com.plexora.core.Music
import com.plexora.core.Service
import com.plexora.core.Track
import com.plexora.core.music
import com.plexora.core.wishId
import java.io.IOException
import kotlinx.coroutines.delay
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

/** A choice in a window along the bottom (.cast-row): an icon in a circle, what it does and more about it. [top]: the main one. */
@Composable
internal fun SheetRow(icon: ImageVector, name: String, about: String = "", modifier: Modifier = Modifier, top: Boolean = false, round: Boolean = true, onHold: (() -> Unit)? = null, trail: @Composable () -> Unit = {}, onClick: () -> Unit) = Row(
    modifier.padding(bottom = if (top) 6.dp else 0.dp).fillMaxWidth().heightIn(min = 54.dp).clip(RoundedCornerShape(10.dp)).background(if (top) Color.White.copy(alpha = 0.11f) else Color.Transparent).pressable(onClick, onHold).padding(horizontal = 12.dp, vertical = 7.dp),
    Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
) {
    if (round) Disc(icon, 19.dp) else Icon(icon, null, Modifier.size(22.dp), Colors.text2)
    RowWords(name, about, Modifier.weight(1f))
    trail()
}

@Composable
private fun Disc(icon: ImageVector, of: Dp) = Box(Modifier.size(40.dp).background(Color.White.copy(alpha = 0.14f), CircleShape), Alignment.Center) { Icon(icon, null, Modifier.size(of), Color.White) }

@Composable
private fun RowWords(name: String, about: String, modifier: Modifier = Modifier) = Column(modifier, Arrangement.spacedBy(2.dp)) {
    Words(name, weight = 600, lines = 1)
    if (about.isNotEmpty()) Words(about, size = 12.5f, color = Colors.text2)
}

/** A turning circle, as big as a word. */
@Composable
internal fun Turning(size: Dp = 16.dp) = CircularProgressIndicator(Modifier.size(size), Colors.text2, 2.dp)

/** A window along the bottom of a phone, with rows in it (.cast-panel). */
@Composable
internal fun Sheet(title: String, onClose: () -> Unit, thumb: String = "", foot: (@Composable RowScope.() -> Unit)? = null, content: LazyListScope.() -> Unit) =
    Modal(title, onClose, low = true, thumb = thumb, pad = PaddingValues(start = 12.dp, end = 12.dp, bottom = 12.dp), scrolls = false, foot = foot) { LazyColumn(content = content) }

/** What a window is about: its cover, its name, and a button that copies that (.shr-song). */
@Composable
private fun SheetTop(title: String, about: String, cover: String, icon: ImageVector = Icons.Tracks, copy: String = "", onCopy: (() -> Unit)? = null) = Row(
    Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 2.dp, bottom = 14.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
) {
    if (cover.isNotEmpty()) CoverImage(cover, 200, Modifier.size(58.dp), 9.dp, icon)
    Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) {
        Words(title, size = 16f, weight = 700, line = 1.3f)
        if (about.isNotEmpty()) Words(about, size = 13f, color = Colors.text2)
    }
    if (onCopy != null) {
        var copied by remember { mutableStateOf(false) }
        LaunchedEffect(copied) {
            delay(2000)
            copied = false
        }
        IconBtn(if (copied) Icons.Check else Icons.Copies, copy, size = 44.dp, tint = Color.White, back = Color.White.copy(alpha = 0.1f)) {
            copied = true
            onCopy()
        }
    }
}

private fun about(m: Music) = listOf(m.artist, m.album).filter { it.isNotEmpty() }.joinToString(" · ")

internal fun copy(context: Context, text: String) = (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Music", text))

/** Sends a song's or album's page on a streaming service, so a friend can play it on theirs (shareSheet). [sample]: only to look at. */
@Composable
fun ShareSheet(model: AppModel, what: Sharing, sample: Boolean = false, onClose: () -> Unit) {
    val m = what.music
    val kind = if (m.isAlbum) "album" else "song"
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var sending by remember { mutableStateOf<Service?>(null) }
    val pages = Service.entries.filter { !sample && canFind(model, it) }.associateWith { model.pageOn(it, m).collectAsState().value }
    fun hint(s: Service): String {
        val page = pages[s]
        return if (page is Load.Loading) "Looking…" else if ((page as? Load.Ready)?.value != null) "Straight to the $kind" else "Opens a search for it"
    }
    fun send(s: Service) {
        if (sample) return onClose()
        if (sending != null) return
        sending = s
        scope.launch {
            val found = if (s !in pages) null else withTimeoutOrNull(12_000) { (model.pageOn(s, m).first { it !is Load.Loading } as? Load.Ready)?.value }
            onClose()
            shareText(context, found ?: s.search(m))
        }
    }
    val look = model.look.popShare
    val order = Service.entries.sortedByDescending { it == model.shareFirst }
    val haptic = LocalHapticFeedback.current
    fun favour(s: Service) {
        if (sample) return
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        model.shareFirst(s)
    }
    Sheet("Share $kind", onClose, m.cover) {
        item {
            SheetTop(m.title, about(m), m.cover, copy = "Copy the title and artist") {
                copy(context, name(m))
                model.say("Copied ${name(m)}")
            }
        }
        if (what.gift != null || sample) item { SheetRow(Icons.People, "Friend on Plex", "Adds it to their Plex", top = true) { onClose(); what.gift?.let { model.giving = it } } }
        if (look == "grid") items(order.chunked(3)) { three ->
            Row(Modifier.padding(bottom = 8.dp), Arrangement.spacedBy(8.dp)) { for (s in three) Tile(s, hint(s), sending == s, s == model.shareFirst, Modifier.weight(1f), { favour(s) }) { send(s) } }
        } else items(order) { s ->
            Row(
                Modifier.fillMaxWidth().heightIn(min = 54.dp).clip(RoundedCornerShape(10.dp)).pressable({ send(s) }, { favour(s) }).padding(horizontal = 12.dp, vertical = 7.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
            ) {
                val back = when (look) {
                    "glass" -> Modifier.background(Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.2f), Color.White.copy(alpha = 0.07f))), CircleShape).border(1.dp, Color.White.copy(alpha = 0.12f), CircleShape)
                    "tiles" -> Modifier.background(Brush.verticalGradient(listOf(Color.White, Color(0xFFD9D9DE))), RoundedCornerShape(11.dp))
                    else -> Modifier
                }
                Box(Modifier.size(40.dp).then(back), Alignment.Center) { Icon(s.logo, null, Modifier.scale(if (look == "plain") 1.15f else 1f), if (look == "tiles") Color(0xFF111111) else Color.White) }
                RowWords(s.title, hint(s), Modifier.weight(1f))
                if (sending == s) Turning() else if (s == model.shareFirst) Icon(Icons.StarFull, "Your favourite", Modifier.size(19.dp), Colors.text)
            }
        }
        item {
            val none = Service.SPOTIFY.let { (pages[it] as? Load.Ready)?.value == null } && listOf(Service.APPLE, Service.DEEZER).all { s -> pages[s].let { it is Load.Ready && it.value == null } }
            Words("${if (none) "Not found on Apple Music or Deezer. " else ""}Hold a service to keep it at the top.", Modifier.padding(start = 12.dp, end = 12.dp, top = if (look == "grid") 0.dp else 8.dp), 12.5f, color = Colors.text2)
        }
    }
}

/** A service in the grid. */
@Composable
private fun Tile(s: Service, hint: String, busy: Boolean, first: Boolean, modifier: Modifier, onHold: () -> Unit, onClick: () -> Unit) = Box(
    modifier.clip(RoundedCornerShape(16.dp)).background(Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.12f), Color.White.copy(alpha = 0.05f)))).pressable(onClick, onHold).heightIn(min = 112.dp),
) {
    Column(Modifier.align(Alignment.Center).fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = 12.dp, bottom = 11.dp), Arrangement.spacedBy(7.dp), Alignment.CenterHorizontally) {
        Box(Modifier.size(40.dp), Alignment.Center) { Icon(s.logo, null, Modifier.scale(1.35f), Color.White) }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Words(s.title, size = 13.5f, weight = 600, lines = 1)
            Words(hint, Modifier.padding(top = 2.dp), 11.5f, color = Colors.text2, align = TextAlign.Center)
        }
    }
    Box(Modifier.align(Alignment.TopEnd).padding(8.dp)) { if (busy) Turning(15.dp) else if (first) Icon(Icons.StarFull, "Your favourite", Modifier.size(15.dp), Colors.text) }
}

/** A playlist or a mix has no page on the services: its songs as a list of names, or for a friend on Plex (shareList). */
@Composable
fun ShareListSheet(model: AppModel, kind: String, title: String, cover: String, about: String, songs: () -> List<Music>, gift: Gift?, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    fun list(then: (String) -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            val all = try {
                model.io(songs)
            } catch (e: IOException) {
                null
            }
            busy = false
            if (all.isNullOrEmpty()) model.say(if (all == null) "Couldn't get its songs. Try again in a moment." else "There are no songs in it.") else then(songList(title, all))
        }
    }
    Sheet("Share $kind", onClose, cover) {
        item {
            SheetTop(title, about, cover, Icons.Playlist, "Copy the song list") {
                list {
                    copy(context, it)
                    model.say("Copied the songs of “$title”")
                }
            }
        }
        if (gift != null) item { SheetRow(Icons.People, "Friend on Plex", "A new playlist in their Plex", top = true) { onClose(); model.giving = gift } }
        item {
            SheetRow(Icons.Share, if (gift != null) "Send the song list" else "Send the list", "Titles and artists, as text", top = gift == null, trail = { if (busy) Turning() }) {
                list {
                    onClose()
                    shareText(context, it)
                }
            }
        }
    }
}

/** What a link shared from another app is of, looked for in the library (linkSheet). */
@Composable
fun SharedSheet(model: AppModel, text: String) {
    val read = { model.parts.links.open(text) }
    val found by model.load("link/$text", read = read).collectAsState()
    val close = model::closeShared
    val context = LocalContext.current
    var keeping by remember { mutableStateOf<Linked.Songs?>(null) }
    fun follow(link: String) {
        close()
        if (!openLink(context, link)) model.say("There's no app to open that link with.")
    }
    keeping?.let { x ->
        val have = x.songs.mapNotNull { it.second }
        val miss = x.songs.size - have.size
        return NameDialog(
            "Save as a playlist", x.title, "Save", close,
            about = "A playlist in Plex with ${if (have.size == 1) "this song" else "these ${count(have.size, "song")}"}." + if (miss == 0) "" else " The ${if (miss == 1) "one you don't have is" else "$miss you don't have are"} left out.",
        ) { model.createPlaylist(it, have) }
    }
    Sheet("Find in your library", close, ((found as? Load.Ready)?.value as? Linked.Songs)?.cover.orEmpty()) {
        when (val f = found) {
            is Load.Loading -> item {
                Row(Modifier.padding(start = 12.dp, end = 12.dp, top = 6.dp, bottom = 14.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
                    Turning()
                    Words("Reading the link…", color = Colors.text2)
                }
            }
            is Load.Failed -> {
                item {
                    Verdict(f.message)
                    Words(
                        "Links to songs and albums on Spotify, Apple Music, Deezer, YouTube Music and Tidal work, and playlists on Spotify, Apple Music and Deezer.",
                        Modifier.padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 8.dp), 12.5f, color = Colors.text2,
                    )
                }
                item { SheetRow(Icons.Sync, "Try again") { model.reload("link/$text", read) } }
            }
            is Load.Ready -> when (val x = f.value) {
                is Linked.One -> one(model, x, close, ::follow)
                is Linked.Songs -> songs(model, x, close, { keeping = x }, ::follow)
            }
        }
    }
}

@Composable
private fun Verdict(text: String) = Words(text, Modifier.padding(start = 12.dp, end = 12.dp, bottom = 10.dp), weight = 600)

@Composable
private fun Under(text: String) = Words(text, Modifier.padding(start = 12.dp, end = 12.dp, top = 14.dp, bottom = 4.dp), 13f, color = Colors.text2)

private fun albumOf(t: Track) = Album(t.albumKey, t.album, t.artist, t.artistKey, t.year, thumb = t.thumb)

private fun LazyListScope.one(model: AppModel, x: Linked.One, close: () -> Unit, follow: (String) -> Unit) {
    fun row(icon: ImageVector, text: String, about: String = "", top: Boolean = false, does: () -> Unit) = item { SheetRow(icon, text, about, top = top) { close(); does() } }
    val m = x.what
    val kind = if (m.isAlbum) "album" else "song"
    val album = x.albums.firstOrNull()
    val song = x.songs.firstOrNull()
    val shown = album?.music() ?: song?.music() ?: m
    item {
        SheetTop(shown.title, about(shown), shown.cover.ifEmpty { m.cover }, if (m.isAlbum) Icons.Album else Icons.Tracks)
        Verdict(if (album != null || song != null) "You have this $kind" else "This $kind isn't in your library")
    }
    if (album != null || song != null) {
        val read = { if (album != null) model.parts.library.albumTracks(album.key) else listOf(song!!) }
        row(Icons.Play, "Play", top = true) { model.playFrom { read() } }
        row(Icons.Next, "Play next") { model.act { model.queueNext(model.io(read)) } }
        row(Icons.Queue, "Add to queue") { model.act { model.queueLast(model.io(read)) } }
        val home = album ?: albumOf(song!!)
        if (home.key.isNotEmpty()) row(Icons.Album, if (album != null) "Open album" else "Go to album", if (album == null) home.title else "") { model.open(Page.AlbumPage(home)) }
        return
    }
    item {
        val wishes by model.wishes.collectAsState()
        val on = m in wishes
        SheetRow(if (on) Icons.Check else Icons.Bookmark, if (on) "On your Wishlist" else "Save for later", if (on) "See the list" else "On your Wishlist, which tells you when you have it", top = true) {
            close()
            if (on) model.openMain(Page.Wishlist) else model.wish(listOf(m))
        }
    }
    if (x.others.isNotEmpty()) item { Under("Other versions you have") }
    for (t in x.others) row(Icons.Play, t.title, listOf(t.album, time(t.durationMs)).filter { it.isNotEmpty() }.joinToString(" · ")) { model.player.play(listOf(t)) }
    x.by?.takeIf { it.artistKey.isNotEmpty() }?.let { a -> row(Icons.Artist, "More by ${a.artist}", "In your library") { model.open(Page.ArtistPage(a.artistKey, a.artist)) } }
    row(Icons.Globe, "Open in ${x.service.title}") { follow(x.link) }
}

/** A friend's playlist: which of its songs you have (to play, or keep as a playlist), and the ones you don't, for the Wishlist (linkList). */
private fun LazyListScope.songs(model: AppModel, x: Linked.Songs, close: () -> Unit, keep: () -> Unit, follow: (String) -> Unit) {
    val have = x.songs.mapNotNull { it.second }
    val miss = x.songs.filter { it.second == null }.map { it.first.copy(url = it.first.url.ifEmpty { x.link }) }
    item {
        SheetTop(x.title, listOf(x.by, x.service.title, count(x.songs.size, "song")).filter { it.isNotEmpty() }.joinToString(" · "), x.cover, Icons.Playlist)
        Verdict(if (have.isEmpty()) "None of its songs are in your library" else if (miss.isEmpty()) "You have every song" else "You have ${have.size} of ${x.songs.size} songs")
        val cut = when {
            x.service == Service.SPOTIFY && x.songs.size >= 100 -> "Spotify shows other apps only the first 100 songs of a playlist."
            x.total > x.songs.size -> "${x.service.title} showed only ${x.songs.size} of its ${count(x.total, "song")}."
            else -> ""
        }
        if (cut.isNotEmpty()) Words(cut, Modifier.padding(start = 12.dp, end = 12.dp, bottom = 12.dp), 12.5f, color = Colors.text2)
    }
    if (have.isNotEmpty()) item {
        SheetRow(Icons.Play, if (miss.isEmpty()) "Play" else "Play the ones you have", top = true) { close(); model.player.play(have) }
        SheetRow(Icons.PlaylistAdd, "Make a Plex playlist", "With the ${count(have.size, "song")} you have", onClick = keep)
    }
    if (miss.isNotEmpty()) item {
        val wishes by model.wishes.collectAsState()
        val left = miss.filter { it !in wishes }
        SheetRow(
            if (left.isEmpty()) Icons.Check else Icons.Bookmark, if (left.isEmpty()) "The missing songs are on your Wishlist" else if (miss.size == 1) "Save the missing song" else "Save the missing songs",
            if (left.isEmpty()) "See the list" else "${left.size} for your Wishlist",
        ) {
            close()
            if (left.isEmpty()) model.openMain(Page.Wishlist) else model.wish(left)
        }
    }
    item { SheetRow(Icons.Globe, "Open in ${x.service.title}") { follow(x.link) } }
    if (miss.isNotEmpty()) item { Under("Not in your library (${miss.size})") }
    items(miss) { m ->
        val wishes by model.wishes.collectAsState()
        val on = m in wishes
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 4.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
            RowWords(m.title, m.artist, Modifier.weight(1f))
            // (stays open: there may be more to pick)
            IconBtn(if (on) Icons.Check else Icons.Bookmark, "${if (on) "Take off your Wishlist" else "Save for later"}: ${m.title}", size = 44.dp, tint = if (on) Colors.accentText else Colors.text2) {
                if (on) model.unwish(setOf(m.wishId), quiet = true) else model.wish(listOf(m), quiet = true)
            }
        }
    }
    if (have.isNotEmpty()) item { Under("In your library (${have.size})") }
    itemsIndexed(have) { i, t ->
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(10.dp)).clickable { close(); model.player.play(have, i) }.padding(horizontal = 12.dp, vertical = 4.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
            RowWords(t.title, t.artist, Modifier.weight(1f))
            Icon(Icons.Play, null, Modifier.padding(end = 13.dp).size(17.dp), Colors.text2)
        }
    }
}

/** This version's notes, once after an update. */
@Composable
fun WhatsNew(notes: String, onClose: () -> Unit) = Modal("What's new", onClose, wide = 560.dp, foot = { Btn("Got it", kind = Kind.PRIMARY, onClick = onClose) }) { Words(notes) }
