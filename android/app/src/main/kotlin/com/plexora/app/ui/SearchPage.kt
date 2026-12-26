package com.plexora.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.plexora.app.AppModel
import com.plexora.app.Load
import com.plexora.app.Page
import com.plexora.core.Searched

@Composable
fun SearchPage(model: AppModel) {
    val words = model.finding
    val read = { model.parts.library.songs() }
    val songs by model.load("songs", read = read).collectAsState()
    val albums by model.albums.collectAsState()
    val playlists by model.playlists.collectAsState()
    val focus = remember { FocusRequester() }
    val keyboard = LocalFocusManager.current
    LaunchedEffect(Unit) { if (model.finding.isEmpty()) focus.requestFocus() }
    Column {
        OutlinedTextField(
            words, { model.finding = it },
            Modifier.fillMaxWidth().padding(gap).focusRequester(focus),
            placeholder = { Text("Search your music") },
            leadingIcon = { Icon(Icons.Search, null) },
            trailingIcon = { if (words.isNotEmpty()) Action(Icons.Close, "Clear") { model.finding = "" } },
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = {
                keyboard.clearFocus()
                model.searched()
            }),
        )
        val wanted = words.lowercase().split(' ').filter { it.isNotEmpty() }
        if (wanted.isEmpty()) {
            Recent(model)
            return@Column
        }
        fun has(vararg s: String) = s.joinToString(" ").lowercase().let { text -> wanted.all { it in text } }
        val allAlbums = (albums as? Load.Ready)?.value.orEmpty()
        val artists = remember(wanted, allAlbums) {
            allAlbums.filter { has(it.artist) && it.artistKey.isNotEmpty() }.groupBy { it.artistKey }.map { (k, a) -> ArtistEntry(k, a[0].artist, a) }.take(5)
        }
        val foundAlbums = remember(wanted, allAlbums) { allAlbums.filter { has(it.title, it.artist) }.sortedByDescending { has(it.title) }.take(20) }
        val foundLists = (playlists as? Load.Ready)?.value.orEmpty().filter { has(it.title) }.take(5)
        val allSongs = (songs as? Load.Ready)?.value.orEmpty()
        val foundSongs = remember(wanted, allSongs) { allSongs.filter { has(it.title, it.artist, it.album) }.sortedByDescending { has(it.title) }.take(100) }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = gap)) {
            items(artists, key = { "artist${it.key}" }) { ArtistRow(model, it) }
            if (foundAlbums.isNotEmpty()) item {
                SectionTitle("Albums")
                LazyRow(horizontalArrangement = Arrangement.spacedBy(gap)) { items(foundAlbums, key = { it.key }) { AlbumCard(model, it, Modifier.width(132.dp)) } }
            }
            if (foundLists.isNotEmpty()) {
                item { SectionTitle("Playlists") }
                items(foundLists, key = { "playlist${it.key}" }) { PlaylistRow(model, it) }
            }
            if (foundSongs.isNotEmpty()) item { SectionTitle("Songs") }
            itemsIndexed(foundSongs, key = { _, t -> t.key }) { i, t ->
                SongRow(model, t) {
                    model.searched(Searched("song", t.key, t.title, "Song • ${t.artist}", t.thumb, t))
                    model.player.play(foundSongs, i)
                }
            }
            if (songs !is Load.Ready) item { Loaded(songs, { model.reload("songs", read) }) {} }
            else if (artists.isEmpty() && foundAlbums.isEmpty() && foundLists.isEmpty() && foundSongs.isEmpty()) item { Empty("Nothing found for \"${words.trim()}\".") }
        }
    }
}

/** The last searches and what was opened from them, before anything is typed. */
@Composable
private fun Recent(model: AppModel) {
    val list = model.searches
    if (list.isEmpty()) return
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = gap)) {
        item {
            SectionTitle("Recent searches") {
                TextButton({
                    model.keepSearches(emptyList())
                    model.say("Recent searches are cleared") { model.keepSearches(list) }
                }) { Text("Clear all") }
            }
        }
        items(list, key = { "${it.kind}/${it.id}" }) { s ->
            ItemRow(
                s.name, s.about,
                lead = {
                    if (s.kind == "words") Box(Modifier.size(48.dp), Alignment.Center) { Icon(Icons.Search, null, tint = Colors.text2) }
                    else CoverImage(s.thumb, 200, Modifier.size(48.dp), if (s.kind == "artist") 24.dp else 6.dp)
                },
                trail = { Action(Icons.Close, "Remove ${s.name}", tint = Colors.text2) { model.keepSearches(list - s) } },
            ) { open(model, s) }
        }
    }
}

private fun open(model: AppModel, s: Searched) {
    val gone = { model.say("${s.name} isn't in the library any more.") }
    when (s.kind) {
        "words" -> model.finding = s.name
        "artist" -> model.open(Page.ArtistPage(s.id, s.name))
        "album" -> (model.albums.value as? Load.Ready)?.value?.find { it.key == s.id }?.let { model.open(Page.AlbumPage(it)) } ?: gone()
        "playlist" -> (model.playlists.value as? Load.Ready)?.value?.find { it.key == s.id }?.let { model.open(Page.PlaylistPage(it)) } ?: gone()
        else -> s.song?.let { model.player.play(listOf(it)) } ?: gone()
    }
    if (s.kind != "words") model.searched(s)
}
