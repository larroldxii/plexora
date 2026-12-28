package com.plexora.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import com.plexora.app.AppModel
import com.plexora.app.Load
import com.plexora.core.Duplicate
import com.plexora.core.FoundDuplicates
import com.plexora.core.SongCopy

private enum class Shown(val title: String) { ALL("All"), SAME("On the same album"), OTHER("On different albums"), KEPT("Kept") }

private val Duplicate.shown get() = if (sameAlbum) Shown.SAME else Shown.OTHER

/** The songs the library has more than once, and which copies to delete (viewDuplicates in ui/js/12-manage.js). */
@Composable
fun DuplicatesPage(model: AppModel) {
    val dups = model.duplicates
    LaunchedEffect(Unit) { dups.open() }
    var sure by remember { mutableStateOf(false) }
    var show by rememberSaveable { mutableStateOf(Shown.ALL) }
    val state = dups.found
    Paged(model, "Duplicates", "Library", Icons.Cleanup, actions = {
        if (state !is Load.Loading && dups.busy == null) Btn("Search again") { dups.search() }
    }) {
        when (state) {
            null, Load.Loading -> Column(Modifier.fillMaxWidth().padding(pageEdges()).padding(top = 40.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Waiting()
                Words("Looking through every song in your Plex library…", color = Colors.text2)
            }
            is Load.Failed -> Box(Modifier.padding(pageEdges())) { Nothing(Icons.Cleanup, "Couldn't look for duplicates", state.message) { Btn("Try again", kind = Kind.PRIMARY) { dups.search() } } }
            is Load.Ready -> if (state.value.songs.isEmpty() && state.value.kept.isEmpty()) Box(Modifier.padding(pageEdges())) {
                Nothing(Icons.Check, "No duplicates", "Plexora looked through ${count(state.value.checked, "song")} and none is in your library more than once.")
            } else if (state.value.songs.isEmpty() && show != Shown.KEPT) Box(Modifier.padding(pageEdges())) {
                val kept = state.value.kept.size
                Nothing(Icons.Check, "No duplicates left to go through", "You kept every copy of ${count(kept, "song")}. ${if (kept == 1) "It" else "They"} won't come up again.") { Btn("Show what you kept") { show = Shown.KEPT } }
            } else Found(model, state.value, if (state.value.kept.isEmpty() && show == Shown.KEPT) Shown.ALL else show, { show = it }) { sure = true }
        }
    }
    if (sure) SureDelete(dups.marked, { sure = false }) { sure = false; dups.delete() }
}

@Composable
private fun Found(model: AppModel, found: FoundDuplicates, show: Shown, onShow: (Shown) -> Unit, onDelete: () -> Unit) {
    val dups = model.duplicates
    val list = remember(found, show) { if (show == Shown.KEPT) found.kept else found.songs.filter { show == Shown.ALL || it.shown == show } }
    val busy = dups.busy
    val wide = Modifier.widthIn(max = 980.dp).fillMaxWidth()
    val edges = pageEdges()
    val bar = busy != null || dups.marked.isNotEmpty()
    val dir = LocalLayoutDirection.current
    var roomy by remember { mutableStateOf(false) } // for Keep and Delete beside a copy, not under it
    val density = LocalDensity.current
    Column(Modifier.fillMaxSize().onSizeChanged { roomy = with(density) { it.width.toDp() } >= 600.dp }) {
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = if (!bar) edges else PaddingValues(edges.calculateStartPadding(dir), edges.calculateTopPadding(), edges.calculateEndPadding(dir), 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item(key = "about") {
                Column(wide, Arrangement.spacedBy(14.dp)) {
                    Words(
                        if (show == Shown.KEPT) "You kept every copy of these, so they don't come up any more, on any of your devices." else "${if (found.songs.size == 1) "1 song is" else "%,d songs are".format(found.songs.size)} in your library more than once: same artist, same title and about the same length. The best sounding copy is at the top. Nothing is deleted until you confirm it.",
                        Modifier.widthIn(max = 720.dp), color = Colors.text2,
                    )
                    if (!found.allowed) Words(
                        "Your Plex server doesn't let apps delete files. Its owner can change that in Plex: Settings, then Library, then \"Allow media deletion\". Then search again.",
                        Modifier.clip(RoundedCornerShape(12.dp)).background(Colors.amber.copy(alpha = 0.12f)).padding(horizontal = 14.dp, vertical = 11.dp), color = Colors.amber,
                    )
                    val same = found.songs.count { it.sameAlbum }
                    Pills(Shown.entries.filter { it != Shown.KEPT || found.kept.isNotEmpty() }.map { it to "${it.title} (${"%,d".format(when (it) { Shown.ALL -> found.songs.size; Shown.SAME -> same; Shown.OTHER -> found.songs.size - same; Shown.KEPT -> found.kept.size })})" }, show) { onShow(it) }
                    if (list.size > 1 && show != Shown.KEPT) Btn("Keep only the top one of all ${"%,d".format(list.size)}", small = true, enabled = busy == null) { dups.keepTop(list) }
                    if (show == Shown.OTHER && list.isNotEmpty()) Words("These are often on a single or a greatest hits as well as on the album. Deleting one leaves a gap on the album it was on.", size = 12.5f, color = Colors.text2)
                }
            }
            if (list.isEmpty()) item(key = "none") { Words("None of these.", color = Colors.text2) }
            items(list, key = { d -> d.copies[0].id.let { "${it.key}/${it.media}" } }) { Song(model, it, show == Shown.KEPT, roomy, wide) }
        }
        if (bar) Bar(model, found.allowed, onDelete)
    }
}

/** Under the list: how much is to be deleted, or how far that is. */
@Composable
private fun Bar(model: AppModel, allowed: Boolean, onDelete: () -> Unit) {
    val dups = model.duplicates
    val busy = dups.busy
    val marked = dups.marked
    val bars = LocalBars.current
    Row(
        Modifier.padding(start = pageSide, end = pageSide, bottom = bars.calculateBottomPadding() + 8.dp).widthIn(max = 980.dp).fillMaxWidth()
            .clip(RoundedCornerShape(14.dp)).background(Colors.raised).padding(start = 16.dp, end = 10.dp, top = 8.dp, bottom = 8.dp),
        Arrangement.spacedBy(6.dp), Alignment.CenterVertically,
    ) {
        if (busy != null) {
            Words("Deleting ${"%,d".format(busy.done)} of ${count(busy.total, "file")}…", Modifier.weight(1f), weight = 600)
            Btn(if (busy.stopping) "Stopping…" else "Stop", small = true, enabled = !busy.stopping) { dups.stop() }
        } else {
            Words("${count(marked.size, "file")} to delete • ${size(marked.sumOf { it.size })}", Modifier.weight(1f), weight = 600)
            Btn("Keep all", kind = Kind.GHOST, small = true) { dups.keepAll() }
            Btn("Delete…", kind = Kind.GHOST_DANGER, small = true, enabled = allowed, onClick = onDelete)
        }
    }
}

@Composable
private fun Song(model: AppModel, d: Duplicate, kept: Boolean, roomy: Boolean, modifier: Modifier) = Column(modifier.clip(RoundedCornerShape(12.dp)).background(Colors.surface).padding(start = 14.dp, end = 14.dp, top = 12.dp, bottom = 4.dp)) {
    val dups = model.duplicates
    val whole: @Composable () -> Unit = {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            if (kept) Btn("Bring up again", small = true, enabled = dups.busy == null) { dups.keepBoth(d, false) } else {
                Btn(if (d.copies.size == 2) "Keep both" else "Keep all ${d.copies.size}", small = true, enabled = dups.busy == null) { dups.keepBoth(d, true) }
                Btn("Keep only the top one", kind = Kind.GHOST, small = true, enabled = dups.busy == null) { dups.keepTop(listOf(d)) }
            }
        }
    }
    Row(Modifier.fillMaxWidth().padding(bottom = 10.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Words(d.title, size = 15f, weight = 600)
            Words(d.artist, size = 13f, color = Colors.text2, lines = 1)
        }
        if (roomy) whole()
    }
    if (!roomy) Box(Modifier.padding(bottom = 10.dp)) { whole() }
    for ((i, c) in d.copies.withIndex()) {
        Box(Modifier.fillMaxWidth().ruled(false))
        Copy(model, d, c, i == 0 && d.better, kept, roomy)
    }
}

@Composable
private fun Copy(model: AppModel, d: Duplicate, c: SongCopy, best: Boolean, kept: Boolean, roomy: Boolean) {
    val dups = model.duplicates
    val out = c.id in dups.out
    val faint = Modifier.alpha(if (out) 0.5f else 1f)
    val playing by model.player.state.collectAsState()
    val here = playing.track?.let { it.key == c.song.key && it.part == c.song.part } == true
    val on = here && playing.playing
    val play = { if (here) model.player.toggle() else model.player.play(listOf(c.song)) }
    val keepOrNot: @Composable () -> Unit = {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Btn(if (on) "Pause" else "Play", Modifier.widthIn(min = 100.dp).semantics { contentDescription = "${if (on) "Pause" else "Play"} this copy, from ${c.song.album}" }, icon = if (on) Icons.Pause else Icons.Play, onClick = play)
            if (!kept) KeepOrDelete(out, dups.busy == null) { dups.mark(d, c, it) }
        }
    }
    Column(Modifier.fillMaxWidth().padding(vertical = 10.dp), Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            CoverImage(c.song.thumb, 150, faint.size(48.dp), 6.dp)
            Column(faint.weight(1f), Arrangement.spacedBy(2.dp)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                    Words(c.song.album.ifEmpty { "No album" }, size = 14.5f, weight = 600, style = TextStyle(textDecoration = if (out) TextDecoration.LineThrough else null))
                    if (c.song.year > 0) Words("${c.song.year}", size = 14.5f, color = Colors.text2)
                    if (best) Badge("Best quality", tone = BadgeTone.OK)
                }
                if (c.song.title != d.title) Words(c.song.title, size = 12.5f, color = Colors.text2)
                Words(
                    listOfNotNull(
                        format(c.song).ifEmpty { null }, size(c.size).takeIf { c.size > 0 }, time(c.song.durationMs), c.song.plays.takeIf { it > 0 }?.let { count(it, "play") },
                        c.song.rating.takeIf { it > 0 }?.let { "★ ${stars(it)}" },
                    ).joinToString(" • "), size = 12.5f, color = Colors.text2,
                )
                Words(c.id.file, size = 12.5f, color = Colors.text3)
            }
            if (roomy) keepOrNot()
        }
        if (!roomy) Box(Modifier.padding(start = 60.dp)) { keepOrNot() }
    }
}

@Composable
private fun KeepOrDelete(out: Boolean, enabled: Boolean, set: (Boolean) -> Unit) = Row(
    Modifier.alpha(if (enabled) 1f else 0.4f).clip(RoundedCornerShape(18.dp)).background(Colors.raised).padding(3.dp), Arrangement.spacedBy(2.dp),
) {
    for ((v, name) in listOf(false to "Keep", true to "Delete")) {
        val on = v == out
        Words(
            name,
            Modifier.clip(RoundedCornerShape(15.dp)).background(if (!on) Color.Transparent else if (v) Color(0xFFC43C3C) else Colors.text)
                .clickable(enabled, role = Role.RadioButton) { set(v) }.semantics { selected = on }.padding(horizontal = 14.dp, vertical = 6.dp),
            13.5f, 500, if (!on) Colors.text2 else if (v) Color.White else Colors.onText, 1,
        )
    }
}

@Composable
private fun SureDelete(marked: List<SongCopy>, onClose: () -> Unit, onYes: () -> Unit) {
    val files = count(marked.size, "file")
    Modal("Delete $files?", onClose, wide = 560.dp, scrolls = false, foot = {
        Btn("Cancel", kind = Kind.GHOST, onClick = onClose)
        Btn("Delete $files", kind = Kind.DANGER, onClick = onYes)
    }) {
        Words("${if (marked.size == 1) "It goes" else "They go"} from your Plex library and from the server's disk (${size(marked.sumOf { it.size })}), for every app and device.")
        Words("This can't be undone.", weight = 700)
        Words("One copy of each song stays, and takes the deleted ones' place in your playlists. A deleted copy's rating and plays go with it.", Modifier.padding(vertical = 10.dp), color = Colors.text2)
        LazyColumn(Modifier.weight(1f, false).fillMaxWidth().heightIn(max = 340.dp).clip(RoundedCornerShape(10.dp)).background(Colors.surface)) {
            items(marked, key = { "${it.id.key}/${it.id.media}" }) { c ->
                Row(Modifier.fillMaxWidth().ruled(false).padding(horizontal = 12.dp, vertical = 9.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Words(c.song.title, size = 14f, weight = 600, lines = 1)
                        Words(listOf(c.song.artist, c.song.album).filter { it.isNotEmpty() }.joinToString(" • "), size = 12.5f, color = Colors.text2, lines = 1)
                    }
                    Words(format(c.song), size = 12.5f, color = Colors.text3, lines = 1)
                }
            }
        }
    }
}
