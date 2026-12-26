package com.plexora.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.plexora.app.AppModel
import com.plexora.app.Page
import com.plexora.core.Album
import com.plexora.core.Download
import com.plexora.core.DownloadKind
import com.plexora.core.DownloadsState
import com.plexora.core.Playlist
import com.plexora.core.Track
import java.util.Locale

fun albumDownload(a: Album) = Download(DownloadKind.ALBUM, a.key, a.title, a.artist, a.thumb)

fun playlistDownload(p: Playlist) =
    Download(DownloadKind.PLAYLIST, p.key, p.title, thumb = p.thumb, smart = p.smart, listed = p.songs, updated = p.updated)

fun songDownload(t: Track) = Download(DownloadKind.SONG, t.key, t.title, t.artist, t.thumb, tracks = listOf(t))

fun size(bytes: Long): String {
    val mb = bytes / 1e6
    return if (mb >= 1000) "%.1f GB".format(Locale.ROOT, mb / 1000) else "%.0f MB".format(Locale.ROOT, mb)
}

/** How a download is getting on. */
private fun DownloadsState.statusOf(d: Download): String {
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
private fun downloadItems(model: AppModel, state: DownloadsState, wanted: Download): List<MenuItem> {
    val d = state[wanted.id] ?: return listOf(MenuItem(Icons.Download, "Download") { model.downloading = wanted })
    return buildList {
        if (d.pending) {
            add(MenuItem(Icons.Pause, "Stop downloading") { model.stopDownload(d) })
        } else {
            val done = state.savedOf(d) == d.tracks.size && d.error.isEmpty()
            if (!done || d.kind != DownloadKind.SONG) {
                add(MenuItem(Icons.Repeat, if (done) "Update the download" else "Finish the download") { model.download(d) })
            }
        }
        add(MenuItem(Icons.Trash, "Remove the download") { model.removeDownload(d) })
    }
}

/** The one entry for downloading in the menu of an album or a song. */
@Composable
fun downloadItem(model: AppModel, wanted: Download): MenuItem {
    val state by model.downloads.collectAsState()
    return downloadItems(model, state, wanted).last()
}

/** The round button beside Play: downloads it, or shows how far that is. */
@Composable
fun DownloadButton(model: AppModel, wanted: Download) {
    val state by model.downloads.collectAsState()
    var menu by remember { mutableStateOf(false) }
    val d = state[wanted.id]
    if (d == null) {
        Action(Icons.Download, "Download") { model.downloading = wanted }
        return
    }
    val total = d.tracks.size
    val done = state.savedOf(d)
    Box(contentAlignment = Alignment.Center) {
        if (d.pending) {
            if (total > 0) CircularProgressIndicator({ done.toFloat() / total }, Modifier.size(36.dp), color = Colors.accentText, strokeWidth = 2.dp)
            else CircularProgressIndicator(Modifier.size(36.dp), strokeWidth = 2.dp)
        }
        Action(if (d.pending || done < total) Icons.Download else Icons.Check, state.statusOf(d), tint = Colors.accentText) { menu = true }
    }
    if (menu) Menu(d.title, state.statusOf(d), downloadItems(model, state, wanted), { menu = false })
}

@Composable
fun PickQuality(model: AppModel, d: Download) = Menu(
    "Download ${d.title}", "Plays with no connection",
    listOf(
        MenuItem(Icons.Download, "Original quality") { model.download(d) },
        MenuItem(Icons.Download, "MP3 320, smaller") { model.download(d.copy(mp3 = true)) },
    ),
    { model.downloading = null },
) {
    Text("A lossless original is about 30 MB a song. An MP3 is about 10 MB.", Modifier.padding(horizontal = 12.dp, vertical = 4.dp), color = Colors.text2)
}

@Composable
fun DownloadRow(model: AppModel, state: DownloadsState, d: Download) {
    var menu by remember { mutableStateOf(false) }
    val icon = when (d.kind) {
        DownloadKind.PLAYLIST -> Icons.Playlist
        DownloadKind.ALBUM -> Icons.Album
        DownloadKind.SONG -> Icons.Tracks
    }
    ItemRow(
        d.title, listOf(d.subtitle, state.statusOf(d)).filter { it.isNotEmpty() }.joinToString(" • "),
        lead = { CoverImage(d.thumb, 200, Modifier.size(56.dp), placeholder = icon) },
        onLongClick = { menu = true },
        trail = { Action(Icons.More, "More about ${d.title}", tint = Colors.text2) { menu = true } },
    ) {
        val t = d.tracks.firstOrNull()
        when (d.kind) {
            DownloadKind.PLAYLIST ->
                model.open(Page.PlaylistPage(Playlist(d.key, d.title, d.tracks.size, d.tracks.sumOf(Track::durationMs) / 1000, d.smart, d.thumb, "", d.updated)))
            DownloadKind.ALBUM ->
                model.open(Page.AlbumPage(Album(d.key, d.title, d.subtitle, t?.artistKey.orEmpty(), t?.year ?: 0, thumb = d.thumb)))
            DownloadKind.SONG -> model.player.play(d.tracks)
        }
    }
    if (menu) Menu(d.title, state.statusOf(d), downloadItems(model, state, d), { menu = false })
}

@Composable
fun DownloadsPage(model: AppModel) {
    val state by model.downloads.collectAsState()
    var wifiOnly by remember { mutableStateOf(model.parts.downloader.wifiOnly) }
    val songs = remember(state.items, state.saved.keys) { state.items.flatMap { it.tracks }.distinctBy { it.key }.filter { it.key in state.saved } }
    fun set(on: Boolean) {
        wifiOnly = on
        model.parts.downloader.wifiOnly = on
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(14.dp)) {
        if (songs.isNotEmpty()) item {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                Button({ model.player.play(songs) }) {
                    Icon(Icons.Play, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Play")
                }
                FilledTonalButton({ model.player.play(songs, null, shuffle = true) }) {
                    Icon(Icons.Shuffle, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Shuffle")
                }
            }
            Text("${count(songs.size, "song")} • ${size(state.bytes)} on this phone", Modifier.padding(horizontal = 8.dp, vertical = 10.dp), color = Colors.text2)
        }
        item {
            val auto = model.autoDownload
            ItemRow("Keep favourite playlists downloaded", "Each one you make a favourite, and again when it changes", lines = 2, trail = { Switch(auto.on, { model.keepFavouritesDownloaded(auto.copy(on = it)) }) }) { model.keepFavouritesDownloaded(auto.copy(on = !auto.on)) }
            if (auto.on) Pick("Their quality", listOf(Choice("original", "Original quality"), Choice("mp3", "MP3 320, smaller")), auto.quality) { model.keepFavouritesDownloaded(auto.copy(quality = it)) }
            ItemRow("Download on Wi-Fi only", "Mobile data isn't used for downloads", trail = { Switch(wifiOnly, ::set) }) { set(!wifiOnly) }
            Spacer(Modifier.height(8.dp))
        }
        if (state.items.isEmpty()) item { Empty("Nothing is downloaded yet. Open a playlist or an album and tap the download button, and it plays here with no connection.") }
        for ((kind, title) in listOf(DownloadKind.PLAYLIST to "Playlists", DownloadKind.ALBUM to "Albums", DownloadKind.SONG to "Songs")) {
            val list = state.items.filter { it.kind == kind }
            if (list.isEmpty()) continue
            item(key = title) { SectionTitle(title) }
            items(list, key = { it.id }) { DownloadRow(model, state, it) }
        }
    }
}
