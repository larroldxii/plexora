package com.plexora.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp
import com.plexora.app.AppModel
import com.plexora.core.MixFinder
import com.plexora.core.MixFit
import com.plexora.core.Track
import com.plexora.core.smoothest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.io.IOException

private class Found(val t: Track, val fit: MixFit)

/** Of a playlist, at least so many songs are listened to before others are looked for. */
private const val SEEDS = 8

/**
 * Songs from the whole library that go well after a song, or after one of a playlist's: the beats fall
 * together, and best of all the keys go together too. It knows that of the songs it has listened to, so
 * while this is open it listens to more, those that sound most like them first. (mixFinder in
 * ui/js/10-playlists.js is the same.)
 */
@Composable
internal fun MixFindSheet(model: AppModel, find: AppModel.MixSearch, onClose: () -> Unit) {
    val player = model.player
    val finder = model.parts.mixFinder
    val facts by player.mixFacts.collectAsState()
    val one = find.seeds.singleOrNull()
    var near by remember { mutableStateOf<MixFinder.Near?>(null) }
    // What was found, each staying where it is: new ones come under those that are there.
    var found by remember { mutableStateOf(emptyList<Found>()) }
    var added by remember { mutableStateOf(emptySet<String>()) }
    var why by remember { mutableStateOf("Looking through your library…") }
    var naming by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    fun nameOf(t: Track) = plain("${t.artist}|${t.title}")

    suspend fun look(n: MixFinder.Near) {
        val alike = if (n.alike) n.songs.mapTo(HashSet()) { it.key } else emptySet()
        val fits = model.io { finder.fits(find.seeds.map { it.key }, alike, find.not) }
        val there = found.mapTo(HashSet()) { it.t.key }
        val fresh = fits.groupBy { it.keys }.values.flatMap { it.take(60) }.filter { it.key !in there }
        if (fresh.isEmpty()) return
        val songs = n.songs.associateByTo(HashMap()) { it.key }
        val more = fresh.map { it.key }.filter { it !in songs }
        if (more.isNotEmpty()) model.io { finder.songs(more) }.associateByTo(songs) { it.key }
        // (not one rated low, nor another version of a song that's here)
        val names = (find.seeds + found.map { it.t }).mapTo(HashSet(), ::nameOf)
        found = found + fresh.mapNotNull { f -> songs[f.key]?.takeIf { it.rating !in 1..4 && names.add(nameOf(it)) }?.let { Found(it, f) } }
    }

    LaunchedEffect(Unit) {
        fun steady(t: Track) = finder.facts(t.key)?.let { it.bpm > 0 } == true
        val known = model.io { find.seeds.count(::steady) }
        val first = if (one != null) find.seeds else model.io { find.seeds.filter { finder.facts(it.key) == null } }.take((SEEDS - known).coerceAtLeast(0))
        player.lookThrough(first)
        val unknown = model.io { first.filter { finder.facts(it.key) == null } }
        if (unknown.isNotEmpty() && !player.metered) {
            why = if (one != null) "Listening to “${one.title}” for its tempo and key…" else "Listening to some of its songs for their tempo and key…"
            player.mixFacts.first { f -> unknown.all { it.key in f } }
        }
        val from = model.io { find.seeds.filter(::steady) }
        if (from.isEmpty()) {
            val missing = model.io { find.seeds.any { finder.facts(it.key) == null } }
            why = when {
                missing && player.metered -> "Plexora has to listen to ${if (one != null) "“${one.title}”" else "these songs"} first. It waits for Wi-Fi with that, as this connection counts as mobile data."
                missing && one != null -> "Plexora couldn’t listen to “${one.title}”, so it can’t tell what mixes well with it."
                else -> "Plexora hears no steady beat in ${if (one != null) "“${one.title}”, so it can’t tell what mixes well with it." else "these songs, so it can’t tell what mixes well with them."}"
            }
            return@LaunchedEffect
        }
        why = "Looking through your library…"
        val n = try {
            model.io { finder.near(from.map { it.key }) }
        } catch (e: IOException) {
            why = e.message.orEmpty()
            return@LaunchedEffect
        }
        why = ""
        try {
            look(n)
        } catch (e: IOException) {
            // (it's tried again with the next song)
        }
        near = n
        player.lookThrough(n.songs)
        var had = 0
        player.mixFacts.collect { f ->
            val now = n.songs.count { f[it.key]?.let { x -> x.bpm > 0 } == true }
            if (now == had) return@collect
            try {
                look(n)
                had = now
            } catch (e: IOException) {
                // (so it is here)
            }
        }
    }
    DisposableEffect(Unit) { onDispose { player.lookThrough(emptyList()) } }

    val best = found.filter { it.fit.keys }
    val beats = found.filter { !it.fit.keys }
    val n = near
    val done = n?.songs?.count { it.key in facts } ?: 0
    val say = when {
        n == null -> why
        done < n.songs.size && player.metered -> "These are from the songs Plexora has listened to. It listens to more once you’re on Wi-Fi."
        done < n.songs.size -> "Listening to songs ${if (n.alike) "that sound like ${if (one != null) "it" else "them"}" else "by the same artist or of the same genre"}: $done of ${n.songs.size}. What fits shows up here."
        found.isEmpty() -> "None of the songs Plexora has listened to go well with this. It finds more as you mix more playlists."
        else -> "Plexora picks from every song it has listened to, so it finds more as you mix more playlists."
    }
    Modal("Songs that mix well", onClose, wide = 600.dp, scrolls = false, foot = {
        if (one != null && find.into == null && found.isNotEmpty()) Btn("Save as a playlist…", kind = Kind.GHOST) { naming = true }
        Btn("Done", kind = Kind.PRIMARY, onClick = onClose)
    }) {
        if (one != null) MixSong(one, facts[one.key])
        Words(say, Modifier.padding(top = 6.dp), 13f, color = Colors.text2)
        LazyColumn(Modifier.weight(1f, false).height((LocalConfiguration.current.screenHeightDp * 0.56f).dp)) {
            for ((title, list) in listOf("Beats and keys go together" to best, "Only the beats go together" to beats)) if (list.isNotEmpty()) {
                item(key = title) { Words(title, Modifier.padding(top = 16.dp, bottom = 4.dp), 14f, 600, Colors.text2) }
                items(list, key = { it.t.key }) { f ->
                    val after = if (one != null) null else find.seeds.find { it.key == f.fit.to }?.title
                    MixFound(f, if (after != null) "After “$after” · ${f.fit.how}" else f.fit.how.replaceFirstChar(Char::uppercase), find.into?.title, f.t.key in added, { model.queueNext(listOf(f.t)) }) {
                        val into = find.into
                        if (into == null) model.adding = listOf(f.t) else if (f.t.key !in added) {
                            added += f.t.key
                            scope.launch { if (!model.addAfter(into, f.t, f.fit.to)) added -= f.t.key }
                        }
                    }
                }
            }
        }
    }
    if (naming && one != null) NameDialog("Save as a playlist", "${one.title} mix", "Save", { naming = false }, about = "They run into each other when you play it: Mix is on for it.") { title ->
        val songs = best.ifEmpty { beats }
        model.createMix(title, smoothest(listOf(one) + songs.map { it.t }, songs.associate { it.t.key to it.fit.facts } + (one.key to facts[one.key])))
        onClose()
    }
}

@Composable
private fun MixFound(f: Found, how: String, into: String?, added: Boolean, onNext: () -> Unit, onAdd: () -> Unit) = Row(
    Modifier.fillMaxWidth().padding(vertical = 7.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
) {
    val narrow = LocalNarrow.current
    CoverImage(f.t.thumb, 200, Modifier.size(44.dp), 6.dp)
    Column(Modifier.weight(1f)) {
        Words(f.t.title, size = 15f, weight = 600, lines = 1)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (narrow) MixTags(f.fit.facts)
            Words(f.t.artist, size = 13f, color = Colors.text2, lines = 1)
        }
        Words(how, size = 13f, color = Colors.text2, lines = 3)
    }
    if (!narrow) MixTags(f.fit.facts)
    Row {
        IconBtn(Icons.Next, "Play ${f.t.title} next", onClick = onNext)
        IconBtn(
            if (added) Icons.Check else if (into != null) Icons.Plus else Icons.PlaylistAdd,
            if (added) "Added ${f.t.title}" else "Add ${f.t.title} to ${into ?: "a playlist"}", tint = if (added) Colors.accent else Colors.text2, onClick = onAdd,
        )
    }
}
