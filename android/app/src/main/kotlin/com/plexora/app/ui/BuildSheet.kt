package com.plexora.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.plexora.app.AppModel
import com.plexora.app.SongBySong

/** The song to add to the playlist or not, while one is built song by song. */
@Composable
internal fun BuildSheet(model: AppModel, b: SongBySong) = Modal(b.title, b::finish, wide = 460.dp, firm = true, foot = {
    val can = !b.busy && b.now != null && !b.over && b.problem.isEmpty()
    Btn("Not this one", Modifier.weight(1f), Icons.Next, enabled = can, onClick = b::next)
    Btn("Add", Modifier.weight(1f), Icons.Plus, Kind.PRIMARY, enabled = can, onClick = b::add)
}) {
    val state by model.player.state.collectAsState()
    Row(verticalAlignment = Alignment.CenterVertically) {
        Words(if (b.songs == 0) "Starts with “${b.seed.title}”" else "${b.songs} songs in the playlist", Modifier.weight(1f), 13f, color = Colors.text2, lines = 1)
        Btn("Done", small = true, onClick = b::finish)
    }
    val t = b.now
    val tall = LocalConfiguration.current.screenHeightDp
    if (t == null || b.over || b.problem.isNotEmpty()) return@Modal Column(Modifier.fillMaxWidth().heightIn(min = (tall * 0.4f).dp), Arrangement.spacedBy(14.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
        if (!b.over && b.problem.isEmpty()) Waiting()
        Words(
            b.problem.ifEmpty { if (b.over) "Plex has no more songs like ${if (b.songs > 0) "these" else "“${b.seed.title}”"}." else "Finding a song like it…" },
            color = Colors.text2, align = TextAlign.Center,
        )
        if (b.problem.isNotEmpty()) Btn("Try again", onClick = b::next)
    }
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.padding(top = 12.dp, bottom = 14.dp).width((tall * 0.34f).coerceAtMost(280f).dp)) { CoverImage(t.thumb, 800, Modifier.fillMaxWidth().aspectRatio(1f), 10.dp) }
        Words(t.title, size = 20f, weight = 700, lines = 2, align = TextAlign.Center)
        Words(listOf(t.artist, t.album).filter { it.isNotEmpty() }.joinToString(" • "), Modifier.padding(top = 3.dp), 14f, color = Colors.text2, lines = 2, align = TextAlign.Center)
        Row(Modifier.fillMaxWidth().padding(top = 12.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
            val at = position(model, state)
            var dragged by remember { mutableStateOf<Long?>(null) }
            IconBtn(if (state.playing) Icons.Pause else Icons.Play, if (state.playing) "Pause" else "Play", tint = Colors.text, onClick = model.player::toggle)
            Words(time(dragged ?: at), size = 12.5f, color = Colors.text2, lines = 1)
            Seek(model, state, at, 5.dp, Modifier.weight(1f), onDrag = { dragged = it })
            Words(time(model.player.durationMs), size = 12.5f, color = Colors.text2, lines = 1)
        }
        if (!b.alike) Words("Plex hasn’t analysed how this music sounds, so these songs share its artist or genre.", Modifier.padding(top = 10.dp), 12.5f, color = Colors.text2, align = TextAlign.Center)
    }
}
