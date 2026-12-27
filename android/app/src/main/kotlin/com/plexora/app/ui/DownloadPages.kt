package com.plexora.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.unit.dp
import com.plexora.app.AppModel
import com.plexora.app.Load
import com.plexora.app.Page
import com.plexora.app.share
import com.plexora.core.Album
import com.plexora.core.Download
import com.plexora.core.DownloadKind
import com.plexora.core.Downloads
import com.plexora.core.DownloadsState
import com.plexora.core.Favourites
import com.plexora.core.Library
import com.plexora.core.Playlist
import com.plexora.core.Track
import com.plexora.core.isDraft
import com.plexora.core.with
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

fun albumDownload(a: Album) = Download(DownloadKind.ALBUM, a.key, a.title, a.artist, a.thumb)

fun playlistDownload(p: Playlist) =
    Download(DownloadKind.PLAYLIST, p.key, p.title, thumb = p.thumb, smart = p.smart, listed = p.songs, updated = p.updated)

fun songDownload(t: Track) = Download(DownloadKind.SONG, t.key, t.title, t.artist, t.thumb, tracks = listOf(t))

fun size(bytes: Long): String {
    var n = bytes.toDouble()
    var i = 0
    while (n >= 1024 && i < 4) {
        n /= 1024
        i++
    }
    return "${(if (n >= 100 || i == 0) "%.0f" else "%.1f").format(Locale.ROOT, n)} ${listOf("B", "KB", "MB", "GB", "TB")[i]}"
}

/** How a download is getting on. */
internal fun DownloadsState.statusOf(d: Download): String {
    val n = savedOf(d)
    val total = d.tracks.size
    return when {
        d.id == active -> if (total == 0) "Starting…" else "Downloading $n of $total"
        d.pending -> waiting.ifEmpty { "Up next" }
        d.error.isNotEmpty() && d.failed == 0 -> d.error
        n < total -> "$n of ${count(total, "song")}"
        else -> "${count(total, "song")} • ${size(d.tracks.distinctBy { it.key }.sumOf { saved[it.key] ?: 0 })}"
    }
}

/** What a download's menu offers, whether it's asked for already or not. */
internal fun downloadItems(model: AppModel, state: DownloadsState, wanted: Download): List<MenuItem> {
    val d = state[wanted.id] ?: return listOf(MenuItem(Icons.Download, "Download") { model.downloading = wanted })
    return buildList {
        if (d.pending) {
            add(MenuItem(Icons.Stop, "Stop downloading", about = "The songs saved so far stay") { model.stopDownload(d) })
        } else {
            val done = state.savedOf(d) == d.tracks.size && d.error.isEmpty()
            if (!done || d.kind != DownloadKind.SONG) {
                add(MenuItem(Icons.Sync, if (done) "Update the download" else "Finish the download", about = "Fetches songs added since, and drops ones taken out") { model.download(d) })
            }
        }
        add(MenuItem(Icons.Close, "Remove the download", about = "It streams again") { model.removeDownload(d) })
    }
}

/** The one entry for downloading in the menu of an album or a song. */
@Composable
fun downloadItem(model: AppModel, wanted: Download): MenuItem {
    val state by model.downloads.collectAsState()
    return downloadItems(model, state, wanted).last()
}

@Composable
fun PickQuality(model: AppModel, d: Download) = Menu(
    "Download to play offline", d.title,
    listOf(
        MenuItem(Icons.Download, "Original quality", about = "The files as they are in Plex; lossless ones are big (about 30 MB a song)") { model.download(d) },
        MenuItem(Icons.Download, "MP3 320", about = "Smaller (about 10 MB a song)") { model.download(d.copy(mp3 = true)) },
    ),
    { model.downloading = null }, d.thumb, top = {},
)

/** How a download is getting on, as its row says it: an icon, a word about it, and how much is in while it's fetched. */
private class DlState(val icon: ImageVector, val text: String, val color: Color? = null, val done: Float? = null)

@Composable
private fun DownloadsState.shown(d: Download, more: Boolean): DlState {
    val n = savedOf(d)
    val total = d.tracks.size
    return when {
        d.id == active -> DlState(Icons.Download, if (total == 0) "Downloading…" else "Downloading $n of $total", Colors.accentText, if (total == 0) 0f else n.toFloat() / total)
        d.pending -> if (waiting.isEmpty()) DlState(Icons.Clock, "Next in line", Colors.accentText) else DlState(Icons.Wifi, waiting, amber)
        d.error.isNotEmpty() && d.failed == 0 -> DlState(Icons.Close, d.error, amber)
        n < total -> DlState(Icons.Download, "$n of ${count(total, "song")} saved${if (d.failed > 0) " · Plex can't find the rest" else ""}", if (d.failed > 0) amber else null)
        more -> DlState(Icons.Check, "${count(total, "song")} · up to date")
        else -> DlState(Icons.Check, "${count(total, "song")} · ${size(d.tracks.distinctBy { it.key }.sumOf { saved[it.key] ?: 0 })}${if (d.mp3) " · MP3" else ""}")
    }
}

private val amber = Color(0xFFF5C46B)

/** Something downloaded, or a favourite that will be (.dl-row). */
@Composable
private fun DlRow(d: Download, state: DlState, menu: () -> Unit, onClick: () -> Unit) = Row(Modifier.fillMaxWidth().heightIn(min = 68.dp).pressable(onClick, menu), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
    CoverImage(d.thumb, 200, Modifier.size(52.dp), 8.dp, when (d.kind) { DownloadKind.PLAYLIST -> Icons.Playlist; DownloadKind.ALBUM -> Icons.Album; DownloadKind.SONG -> Icons.Tracks })
    Column(Modifier.weight(1f), Arrangement.spacedBy(4.dp)) {
        Words(d.title, size = 15f, weight = 600, lines = 1)
        val ink = state.color ?: Colors.text2
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(state.icon, null, Modifier.size(14.dp), ink)
            Words(listOf(d.subtitle, state.text).filter { it.isNotEmpty() }.joinToString(" · "), size = 12.5f, color = ink, lines = 1)
        }
        if (state.done != null) Box(Modifier.fillMaxWidth().height(3.dp).background(Color.White.copy(alpha = 0.14f), RoundedCornerShape(2.dp))) { Box(Modifier.fillMaxWidth(state.done).height(3.dp).background(dlBlue, RoundedCornerShape(2.dp))) }
    }
    IconBtn(Icons.MoreV, "More for ${d.title}", size = 36.dp, onClick = menu)
}

private val dlBlue = Color(0xFF5B8FF5)

/** Opens what was downloaded, or plays the song. */
internal fun playlistOf(d: Download) = Playlist(d.key, d.title, d.tracks.size, d.tracks.sumOf(Track::durationMs) / 1000, d.smart, d.thumb, "", d.updated)

private fun open(model: AppModel, d: Download) {
    val t = d.tracks.firstOrNull()
    when (d.kind) {
        DownloadKind.PLAYLIST -> model.open(Page.PlaylistPage(playlistOf(d)))
        DownloadKind.ALBUM -> model.open(Page.AlbumPage(Album(d.key, d.title, d.subtitle, t?.artistKey.orEmpty(), t?.year ?: 0, thumb = d.thumb)))
        DownloadKind.SONG -> model.player.play(d.tracks)
    }
}

@Composable
fun DownloadRow(model: AppModel, state: DownloadsState, d: Download, favourite: Boolean = false) {
    var menu by remember { mutableStateOf(false) }
    DlRow(d, state.shown(d, favourite), { menu = true }) { open(model, d) }
    if (menu) Menu(d.title, state.statusOf(d), downloadItems(model, state, d), { menu = false }, d.thumb)
}

/** What's downloaded, how much room it takes, and favourites kept downloaded (browseDownloaded in ui/js/07-home-extras.js). */
@Composable
fun DownloadsPage(model: AppModel) = Paged(model, "Downloads", "Library", Icons.Download, back = true) {
    val state by model.downloads.collectAsState()
    val playlists by model.playlists.collectAsState()
    var wifiOnly by remember { mutableStateOf(model.parts.downloader.wifiOnly) }
    var choosing by remember { mutableStateOf(false) }
    val auto = model.autoDownload
    val favs = model.favourites.pl.mapNotNull { k -> (playlists as? Load.Ready)?.value?.find { it.key == k } }.filter { !it.isDraft }
    val favIds = favs.mapTo(HashSet()) { "${DownloadKind.PLAYLIST}/${it.key}" }
    val others = state.items.filter { it.id !in favIds }
    val favSize = remember(state.items, state.saved, favIds) { state.items.filter { it.id in favIds }.flatMap { it.tracks }.distinctBy { it.key }.sumOf { state.saved[it.key] ?: 0 } }
    val otherSize = state.bytes - favSize
    val context = LocalContext.current
    val free by produceState(0L, state.saved.size) { value = withContext(Dispatchers.IO) { context.filesDir.usableSpace } }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = pageEdges()) {
        fun part(key: String, content: @Composable () -> Unit) = item(key = key) { Column(Modifier.widthIn(max = 880.dp).fillMaxWidth()) { content() } }
        part("room") {
            val all = (state.bytes + free).coerceAtLeast(1)
            val other = Color(0xFF8E8E96)
            Row(Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp)).background(Colors.raised)) {
                fun Modifier.share(n: Long) = if (n <= 0) size(0.dp) else fillMaxWidth((n.toFloat() / all).coerceAtLeast(0.006f))
                Box(Modifier.fillMaxHeight().share(favSize).background(dlBlue))
                Box(Modifier.fillMaxHeight().share(otherSize).background(other))
            }
            FlowRow(Modifier.padding(top = 8.dp), Arrangement.spacedBy(16.dp), Arrangement.spacedBy(6.dp)) {
                @Composable
                fun key(c: Color?, text: String) = Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (c != null) Box(Modifier.size(9.dp).background(c, CircleShape))
                    Words(text, size = 12.5f, color = Colors.text2)
                }
                key(dlBlue, "Favourites ${size(favSize)}")
                key(other, "Other ${size(otherSize)}")
                if (free > 0) key(null, "${size(free)} free")
            }
        }
        part("auto") {
            Column(Modifier.padding(top = 18.dp).fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Colors.surface)) {
                fun set(on: Boolean) {
                    model.keepFavouritesDownloaded(auto.copy(on = on))
                    if (on && favs.isEmpty()) model.say("Tap ♥ on a playlist to make it a favourite: it downloads by itself.")
                }
                Row(Modifier.padding(16.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
                    Box(Modifier.size(42.dp).background(Color(0x334885EB), RoundedCornerShape(12.dp)), Alignment.Center) { Icon(Icons.Heart, null, Modifier.size(20.dp), Colors.accentText) }
                    Column(Modifier.weight(1f), Arrangement.spacedBy(3.dp)) {
                        Words("Keep favourites downloaded", size = 16f, weight = 700)
                        Words("Every ♥ playlist stays on this phone and picks up its new songs by itself", size = 12.5f, color = Colors.text2, line = 1.4f)
                    }
                    Toggle("Keep favourites downloaded", auto.on, set = ::set)
                }
                @Composable
                fun row(name: String, choices: List<Pair<String, String>>, now: String, pick: (String) -> Unit) {
                    val c = Colors.line
                    FlowRow(Modifier.fillMaxWidth().drawBehind { drawLine(c, Offset.Zero, Offset(size.width, 0f), 1.dp.toPx()) }.padding(horizontal = 16.dp, vertical = 12.dp), Arrangement.SpaceBetween, Arrangement.spacedBy(10.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                        Words(name, Modifier.padding(end = 10.dp), 14f)
                        Seg(choices, now, pick = pick)
                    }
                }
                // (it goes for all of the downloads)
                row("Download over", listOf("wifi" to "Wi-Fi only", "any" to "Any network"), if (wifiOnly) "wifi" else "any") {
                    wifiOnly = it == "wifi"
                    model.parts.downloader.wifiOnly = wifiOnly
                }
                if (auto.on) row("Quality", listOf("original" to "Original", "mp3" to "MP3 320"), auto.quality) { model.keepFavouritesDownloaded(auto.copy(quality = it)) }
            }
        }
        part("favourites") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Title("Favourites", Modifier.weight(1f))
                if (auto.on && model.autoChecked > 0) Words("Checked ${ago(model.autoChecked)}", size = 12.5f, color = Colors.text2)
                if (auto.on) Btn("Check now", kind = Kind.GHOST, small = true) {
                    model.checkFavourites()
                    model.say("Checking your favourites…")
                }
            }
            if (favs.isEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Heart, null, Modifier.size(18.dp), Colors.text3)
                Words("Tap ♥ on a playlist to make it a favourite${if (auto.on) ": it downloads by itself" else ""}.", Modifier.weight(1f), 13.5f, color = Colors.text3)
                Btn("Choose", small = true) { choosing = true }
            }
        }
        items(favs, key = { "fav${it.key}" }) { p ->
            Box(Modifier.widthIn(max = 880.dp)) {
                val d = state["${DownloadKind.PLAYLIST}/${p.key}"]
                if (d != null) DownloadRow(model, state, d, favourite = true)
                else DlRow(playlistDownload(p), DlState(if (auto.on) Icons.Clock else Icons.Download, "Not downloaded yet · ${if (auto.on) "next in line" else "⋮ to download"}", if (auto.on) Colors.accentText else null), { model.downloading = playlistDownload(p) }) { model.open(Page.PlaylistPage(p)) }
            }
        }
        if (others.isNotEmpty()) part("others") { Title("Other downloads") }
        items(others, key = { it.id }) { Box(Modifier.widthIn(max = 880.dp)) { DownloadRow(model, state, it) } }
        if (favs.isEmpty() && others.isEmpty()) part("none") { Words("Nothing is downloaded yet. Open a playlist and tap Download: its songs are saved here and play without streaming, even with no connection.", Modifier.padding(top = 16.dp), color = Colors.text2) }
    }
    if (choosing) FavouritePicker(model, artists = false) { choosing = false }
}
