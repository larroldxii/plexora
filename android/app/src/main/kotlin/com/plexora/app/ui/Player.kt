package com.plexora.app.ui

import android.text.format.DateUtils
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.plexora.app.AppModel
import com.plexora.app.Load
import com.plexora.app.player.PlayerState
import com.plexora.core.DjMode
import com.plexora.core.Lyrics
import com.plexora.core.Repeat
import com.plexora.core.Track
import com.plexora.core.albumColorKey
import com.plexora.core.better
import kotlinx.coroutines.delay

/** Where the song is, read a few times a second while this is shown. */
@Composable
private fun position(model: AppModel, state: PlayerState): Long {
    var ms by remember { mutableLongStateOf(model.player.positionMs) }
    LaunchedEffect(state.queue.current?.id, state.playing) {
        while (true) {
            ms = model.player.positionMs
            delay(if (state.playing) 250 else 1000)
        }
    }
    return ms
}

@Composable
fun MiniPlayer(model: AppModel, modifier: Modifier = Modifier) {
    val state by model.player.state.collectAsState()
    val t = state.track ?: return
    val look = model.look
    val at = position(model, state)
    var sleeping by remember { mutableStateOf(false) }
    DisposableEffect(Unit) { onDispose { model.dropPlace = null } }
    Column(modifier.fillMaxWidth().onGloballyPositioned { model.dropPlace = it.boundsInRoot() }) {
        val total = model.player.durationMs
        LinearProgressIndicator(
            { if (total > 0) (at.toFloat() / total).coerceIn(0f, 1f) else 0f },
            Modifier.fillMaxWidth().height(2.dp), Colors.text, Colors.active, drawStopIndicator = {}, gapSize = 0.dp,
        )
        ItemRow(
            t.title, state.cast?.let { "On ${it.name} • ${t.artist}" } ?: t.artist,
            Modifier.padding(horizontal = 6.dp).swipes(onSide = { if (it > 0) model.player.next() else model.player.previous() }, onUp = { model.playerOpen = true }),
            lead = { CoverImage(t.thumb, 200, Modifier.size(46.dp), 6.dp) },
            trail = {
                if (look.miniSleep) SleepButton(state) { sleeping = true }
                if (look.miniCast) CastButton(model, state)
                if (look.miniBtns == "both") Action(Icons.Previous, "Previous song", onClick = model.player::previous)
                if (look.miniBtns != "none") PlayButton(state, 44, model.player::toggle)
                if (look.miniBtns == "both" || look.miniBtns == "next") Action(Icons.Next, "Next song", enabled = state.queue.next() != null, onClick = model.player::next)
            },
        ) { if (look.miniTap == "play") model.player.toggle() else model.playerOpen = true }
    }
    if (sleeping) SleepMenu(model, state) { sleeping = false }
}

@Composable
private fun PlayButton(state: PlayerState, size: Int, onClick: () -> Unit) = Box(
    Modifier.size(size.dp).clip(CircleShape).background(Colors.text).clickable(onClickLabel = if (state.playing) "Pause" else "Play", onClick = onClick),
    contentAlignment = Alignment.Center,
) {
    if (state.loading) CircularProgressIndicator(Modifier.size((size * 0.5f).dp), Colors.bg, 2.dp)
    else Icon(if (state.playing) Icons.Pause else Icons.Play, if (state.playing) "Pause" else "Play", Modifier.size((size * 0.45f).dp), Colors.bg)
}

private val PlayerState.sleeping get() = sleepAt != null || sleepAtEnd

@Composable
private fun SleepButton(state: PlayerState, onClick: () -> Unit) =
    Action(Icons.Moon, if (state.sleeping) "Sleep timer (on)" else "Sleep timer", tint = if (state.sleeping) Colors.accentText else Colors.text, onClick = onClick)

@Composable
private fun CastButton(model: AppModel, state: PlayerState) = Action(
    Icons.Cast, state.cast?.let { "Playing on ${it.name}" } ?: "Play on something else",
    tint = if (state.cast != null) Colors.accentText else Colors.text,
) { model.casting = true }

private enum class Side(val title: String, val icon: ImageVector) {
    QUEUE("Up next", Icons.Queue), LYRICS("Lyrics", Icons.Lyrics), RELATED("Related", Icons.Sparkle), HISTORY("History", Icons.History);

    val id: String get() = name.lowercase()
}

/** What the player's own buttons open. */
private enum class Sheet { DJ, SLEEP, VISUALS, COLOR }

@Composable
fun PlayerScreen(model: AppModel) {
    val state by model.player.state.collectAsState()
    val t = state.track
    if (t == null) {
        LaunchedEffect(Unit) { model.playerOpen = false }
        return
    }
    val look = model.look
    val cover = coverColor(LocalContext.current, t.thumb)
    val own = model.albumColors[t.albumColorKey]
    val (top, bottom) = if (own != null) albumColor(own).let { it to lerpDark(it, 0.55f) } else when (look.npColor) {
        "accent" -> deep(Colors.accent).let { it to lerpDark(it, 0.55f) }
        "plain" -> Colors.bg to Colors.bg
        "black" -> Color.Black to Color.Black
        else -> cover to lerpDark(cover, 0.55f)
    }
    var side by rememberSaveable { mutableStateOf<Side?>(null) }
    var sheet by remember { mutableStateOf<Sheet?>(null) }
    /** Where the cover goes: the visualizer takes its place, and spreads round it. */
    var place by remember { mutableStateOf<Rect?>(null) }
    fun side(id: String) = Side.entries.find { it.id == id }
    fun press(id: String) {
        when (id) {
            "playlist" -> model.adding = listOf(t)
            "cast" -> model.casting = true
            "dj" -> sheet = Sheet.DJ
            "sleep" -> sheet = Sheet.SLEEP
            "visual" -> sheet = Sheet.VISUALS
            "color" -> sheet = Sheet.COLOR
            else -> side(id)?.let { side = if (side == it) null else it }
        }
    }
    BoxWithConstraints(
        Modifier.fillMaxSize()
            .background(Brush.verticalGradient(listOf(top, bottom)))
            .pointerInput(Unit) {} // (taps don't fall through to the page under it)
    ) {
        val wide = maxWidth >= 600.dp
        // (something else makes the sound while casting: there's nothing here to draw)
        val visual = model.visual.takeIf { state.cast == null }
        if (visual != null && (wide || side == null)) Visualizer(model, state, t, visual, place, Modifier.matchParentSize())
        Column(Modifier.safeDrawingPadding()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Action(Icons.Down, "Close the player") { model.playerOpen = false }
                OneLine(if (!wide && side != null) "${t.title} • ${t.artist}" else t.album, Modifier.weight(1f).padding(horizontal = 8.dp), Colors.text2, small = true)
                for (id in look.spots("top")) SpotButton(id, model, state, t, side?.id == id) { press(id) }
                PlayerMenu(model, t, state, ::press)
            }
            val coverPlace: @Composable (Modifier) -> Unit = { m ->
                CoverPlace(model, state, t, visual, m.onGloballyPositioned { place = it.boundsInRoot() }) { sheet = Sheet.VISUALS }
            }
            val tabs = look.spots("tab")
            if (wide) {
                // (there's always something beside the player)
                val ids = tabs.takeIf { look.npTabs && it.any { id -> side(id) != null } } ?: Side.entries.map { it.id }
                val shown = side ?: ids.firstNotNullOf(::side)
                Row(Modifier.weight(1f).padding(horizontal = 24.dp).padding(bottom = 16.dp), horizontalArrangement = Arrangement.spacedBy(28.dp)) {
                    Column(Modifier.weight(1f).fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally) {
                        coverPlace(Modifier.weight(1f))
                        Controls(model, state, t, press = ::press)
                    }
                    Column(Modifier.weight(1f)) {
                        Tabs(ids, shown) { id -> side(id)?.let { side = it } ?: press(id) }
                        SideList(model, state, t, shown, Modifier.weight(1f))
                    }
                }
            } else {
                Column(Modifier.weight(1f).padding(horizontal = 22.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    val s = side
                    if (s == null) coverPlace(Modifier.weight(1f)) else SideList(model, state, t, s, Modifier.weight(1f))
                    Controls(model, state, t, names = s == null, press = ::press)
                    val ids = if (look.npTabs) tabs else if (s != null) Side.entries.map { it.id } else emptyList()
                    if (ids.isEmpty()) Action(Icons.Up, "Up next, lyrics and more") { side = Side.QUEUE }
                    // (one opened from elsewhere has a tab while it's open, to close it with)
                    else Tabs(if (s == null || s.id in ids) ids else ids + s.id, s, ::press)
                }
            }
        }
    }
    when (sheet) {
        Sheet.DJ -> DjMenu(model, state) { sheet = null }
        Sheet.SLEEP -> SleepMenu(model, state) { sheet = null }
        Sheet.VISUALS -> VisualMenu(model) { sheet = null }
        Sheet.COLOR -> AlbumColorSheet(model, t) { sheet = null }
        null -> {}
    }
}

/** The names of the player's buttons, and their icons. */
internal fun spotTitle(id: String) = Side.entries.find { it.id == id }?.title ?: when (id) {
    "like" -> "Rating"
    "format" -> "Format"
    "playlist" -> "Add to playlist"
    "cast" -> "Play on something else"
    "dj" -> "Guest DJ"
    "sleep" -> "Sleep timer"
    else -> "Visualizer"
}

internal fun spotIcon(id: String) = Side.entries.find { it.id == id }?.icon ?: when (id) {
    "like" -> Icons.Star
    "format" -> Icons.Tracks
    "playlist" -> Icons.Playlist
    "cast" -> Icons.Cast
    "dj" -> Icons.Dj
    "sleep" -> Icons.Moon
    else -> Icons.Chart
}

@Composable
private fun SpotButton(id: String, model: AppModel, state: PlayerState, t: Track, open: Boolean, onClick: () -> Unit) {
    val ratings by model.ratings.collectAsState()
    when (id) {
        "like" -> Stars(ratings[t.key] ?: t.rating) { model.rate(t, it) }
        "format" -> OneLine(format(t), Modifier.padding(horizontal = 6.dp), Color.White.copy(alpha = 0.75f), small = true)
        "cast" -> CastButton(model, state)
        "sleep" -> SleepButton(state, onClick)
        else -> {
            val on = open || id == "dj" && state.dj.mode != null || id == "visual" && model.visual != null
            Action(spotIcon(id), spotTitle(id), tint = if (on) Colors.accentText else Color.White, onClick = onClick)
        }
    }
}

/**
 * The cover, or the open space a visualizer draws in. Swiped sideways, the cover skips and a visualizer
 * gives way to the next one; swiped down, the player closes. Held, the cover becomes a visualizer, and
 * a visualizer shows the list of them.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun CoverPlace(model: AppModel, state: PlayerState, t: Track, visual: Visual?, modifier: Modifier, onList: () -> Unit) = Box(
    modifier.fillMaxWidth().padding(vertical = 12.dp)
        .swipes(
            onSide = { if (visual != null) model.show(visual.step(it)) else if (it > 0) model.player.next() else model.player.previous() },
            onDown = { model.playerOpen = false },
        )
        .combinedClickable(
            remember { MutableInteractionSource() }, null,
            onLongClickLabel = if (visual == null) "Show a visualizer" else "Pick a visualizer",
            onLongClick = { if (visual == null && state.cast == null) model.show(model.lastVisual) else onList() },
        ) {},
    contentAlignment = Alignment.Center,
) {
    if (visual == null) CoverImage(t.thumb, 1200, Modifier.widthIn(max = 560.dp).aspectRatio(1f, matchHeightConstraintsFirst = false).fillMaxSize(), 14.dp)
}

@Composable
private fun Tabs(ids: List<String>, on: Side?, onPick: (String) -> Unit) = Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = 4.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
    for (id in ids) TextButton({ onPick(id) }) {
        Text(spotTitle(id), color = if (id == on?.id) Color.White else Color.White.copy(alpha = 0.7f), fontWeight = if (id == on?.id) FontWeight.Bold else FontWeight.Medium)
    }
}

@Composable
private fun PlayerMenu(model: AppModel, t: Track, state: PlayerState, press: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Action(Icons.More, "More") { open = true }
    if (!open) return
    val mine = model.look.spots("menu")
    // (the song's menu has its rating, its format and playlists already)
    val more = mine.filter { it !in listOf("like", "format", "playlist") }.map { id ->
        val now = when (id) {
            "dj" -> state.dj.mode?.let { ": ${it.title}" }.orEmpty()
            "sleep" -> if (state.sleeping) " (on)" else ""
            "visual" -> model.visual?.let { ": ${it.title}" }.orEmpty()
            else -> ""
        }
        MenuItem(spotIcon(id), spotTitle(id) + now) { press(id) }
    } + MenuItem(Icons.Drop, "Colour behind this album") { press("color") } + MenuItem(Icons.Playlist, "Save the queue as a playlist") { model.adding = state.queue.items.map { it.track } } +
        MenuItem(Icons.Palette, "Customize the player") { model.open(com.plexora.app.Page.Customize("buttons")) }
    SongMenu(model, t, more) { open = false }
}

@Composable
private fun SleepMenu(model: AppModel, state: PlayerState, onClose: () -> Unit) {
    val times = listOf(15, 30, 45, 60, 90, 120).map { m -> MenuItem(Icons.Moon, "$m minutes") { model.player.sleep(m) } } +
        MenuItem(Icons.Moon, "At the end of this song") { model.player.sleepAtEnd() }
    val off = if (state.sleeping) listOf(MenuItem(Icons.Close, "Turn off") { model.player.sleep(null) }) else emptyList()
    Menu("Stop the music in", "", off + times, onClose)
}

@Composable
private fun Controls(model: AppModel, state: PlayerState, t: Track, names: Boolean = true, press: (String) -> Unit) = Column(Modifier.widthIn(max = 560.dp).fillMaxWidth()) {
    val look = model.look
    if (names) {
        Text(t.title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
        OneLine(t.artist, color = Color.White.copy(alpha = 0.75f))
        val row = look.spots("row")
        if (row.isNotEmpty()) Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).heightIn(min = 48.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            for (id in row) SpotButton(id, model, state, t, false) { press(id) }
        }
    }
    val at = position(model, state)
    val total = model.player.durationMs.coerceAtLeast(1)
    var dragged by remember(state.queue.current?.id) { mutableStateOf<Float?>(null) }
    Slider(
        value = dragged ?: (at.toFloat() / total).coerceIn(0f, 1f),
        onValueChange = { dragged = it },
        onValueChangeFinished = {
            dragged?.let { model.player.seek((it * total).toLong()) }
            dragged = null
        },
        colors = SliderDefaults.colors(thumbColor = Color.White, activeTrackColor = Color.White, inactiveTrackColor = Color.White.copy(alpha = 0.3f)),
    )
    Row(verticalAlignment = Alignment.CenterVertically) {
        val shown = dragged?.let { (it * total).toLong() } ?: at
        OneLine(time(shown), Modifier.weight(1f), Color.White.copy(alpha = 0.75f), small = true)
        for (id in look.spots("bar")) SpotButton(id, model, state, t, false) { press(id) }
        Text(time(total), Modifier.weight(1f), Color.White.copy(alpha = 0.75f), textAlign = TextAlign.End, style = MaterialTheme.typography.bodyMedium)
    }
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
        val dim = Color.White.copy(alpha = 0.6f)
        Action(Icons.Shuffle, if (state.queue.shuffled) "Shuffle is on" else "Shuffle is off", tint = if (state.queue.shuffled) Color.White else dim, onClick = model.player::toggleShuffle)
        Action(Icons.Previous, "Previous song", onClick = model.player::previous)
        PlayButton(state, 68, model.player::toggle)
        Action(Icons.Next, "Next song", enabled = state.queue.next() != null, onClick = model.player::next)
        val r = state.queue.repeat
        Action(
            if (r == Repeat.ONE) Icons.RepeatOne else Icons.Repeat,
            when (r) { Repeat.OFF -> "Repeat is off"; Repeat.ALL -> "Repeating the queue"; Repeat.ONE -> "Repeating this song" },
            tint = if (r == Repeat.OFF) dim else Color.White, onClick = model.player::cycleRepeat,
        )
    }
}

@Composable
private fun SideList(model: AppModel, state: PlayerState, t: Track, side: Side, modifier: Modifier) = Box(modifier.fillMaxWidth()) {
    when (side) {
        Side.QUEUE -> UpNext(model, state)
        Side.LYRICS -> LyricsView(model, state, t)
        Side.RELATED -> Related(model, t)
        Side.HISTORY -> HeardBefore(model, t)
    }
}

/** Which DJ, and how often it plays. */
@Composable
private fun DjMenu(model: AppModel, state: PlayerState, onClose: () -> Unit) {
    val (mode, every) = state.dj
    fun mark(on: Boolean) = if (on) Icons.Check else Icons.Blank
    Menu(
        "Guest DJ", "Plays songs of its own choosing between yours",
        listOf(MenuItem(mark(mode == null), "Off") { model.player.setDj(null) }) +
            DjMode.entries.map { m -> MenuItem(mark(m == mode), m.title, about = m.about) { model.player.setDj(m) } },
        onClose, own = model.look.popDj,
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (n in 1..3) FilterChip(n == every, { model.player.setDj(mode, n) }, { Text(if (n == 1) "After each song" else "Every $n songs") })
        }
    }
}

/** The songs to come. Drag one by its handle to move it. */
@Composable
private fun UpNext(model: AppModel, state: PlayerState) {
    val queue = state.queue
    val list = rememberLazyListState()
    val first = queue.index + 1
    val next = queue.upNext
    var dj by remember { mutableStateOf(false) }
    val mover = rememberRowMover(list) { from, to ->
        val items = model.player.state.value.queue.items
        val a = items.indexOfFirst { it.id == from }
        val b = items.indexOfFirst { it.id == to }
        (a >= 0 && b >= 0).also { if (it) model.player.move(a, b) }
    }
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            val left = next.sumOf { it.track.durationMs } / 1000
            OneLine(if (next.isEmpty()) "Nothing after this song" else "${count(next.size, "song")} • ${length(left)}", Modifier.weight(1f), Color.White.copy(alpha = 0.75f), small = true)
            val mode = state.dj.mode
            TextButton({ dj = true }) {
                Icon(Icons.Dj, null, Modifier.size(18.dp), Color.White)
                Text(mode?.title ?: "Guest DJ", Modifier.padding(start = 6.dp), color = Color.White, fontWeight = if (mode != null) FontWeight.Bold else null)
            }
            if (next.isNotEmpty()) TextButton(model.player::clearUpNext) { Text("Clear", color = Color.White) }
        }
        LazyColumn(Modifier.fillMaxSize(), list) {
            itemsIndexed(next, key = { _, i -> i.id }) { _, item ->
                Row(Modifier.moving(mover, item.id), verticalAlignment = Alignment.CenterVertically) {
                    MoveHandle(mover, item.id, item.track.title)
                    ItemRow(
                        item.track.title, if (item.dj) "Guest DJ • ${item.track.artist}" else item.track.artist, Modifier.weight(1f),
                        lead = { CoverImage(item.track.thumb, 200, Modifier.size(42.dp), 6.dp) },
                        trail = { Action(Icons.Close, "Remove ${item.track.title}", tint = Color.White.copy(alpha = 0.6f)) { model.player.remove(item.id) } },
                    ) { model.player.jump(item.id) }
                }
            }
        }
    }
    LaunchedEffect(first) { if (!mover.busy) list.scrollToItem(0) }
    if (dj) DjMenu(model, state) { dj = false }
}

/** The songs played here before this one. Tapped, one plays now and the queue goes on after it. */
@Composable
private fun HeardBefore(model: AppModel, t: Track) {
    val heard by model.player.heard.collectAsState()
    val before = if (heard.firstOrNull()?.track?.key == t.key) heard.drop(1) else heard
    if (before.isEmpty()) {
        Empty("Songs you play show here, newest first.")
        return
    }
    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                OneLine("Tap a song to play it now", Modifier.weight(1f), Color.White.copy(alpha = 0.75f), small = true)
                TextButton(model::clearHeard) { Text("Clear", color = Color.White) }
            }
        }
        items(before) { h -> SongRow(model, h.track, subtitle = "${h.track.artist} • ${ago(h.at)}") { model.player.playNow(h.track) } }
    }
}

private fun ago(at: Long): String {
    val now = System.currentTimeMillis()
    return if (now - at * 1000 < 60_000) "just now" else DateUtils.getRelativeTimeSpanString(at * 1000, now, DateUtils.MINUTE_IN_MILLIS).toString()
}

@Composable
private fun Related(model: AppModel, t: Track) {
    val read = { model.parts.library.related(t) }
    val songs by model.load("related/${t.key}", read = read).collectAsState()
    Loaded(songs, { model.reload("related/${t.key}", read) }) { list ->
        if (list.isEmpty()) Empty("Plex hasn't found songs like this one. It needs sonic analysis turned on in your server's settings.")
        LazyColumn(Modifier.fillMaxSize()) {
            itemsIndexed(list, key = { _, s -> s.key }) { _, s -> SongRow(model, s) { model.player.playNow(s) } }
        }
    }
}

/** Plex's lyrics as soon as they're there, then LRCLIB's when those are better. */
@Composable
private fun LyricsView(model: AppModel, state: PlayerState, t: Track) {
    val readPlex = { model.parts.lyrics.fromPlex(t) }
    val fromPlex by model.load("lyrics/${t.key}", read = readPlex).collectAsState()
    val plex = (fromPlex as? Load.Ready)?.value
    var best: Lyrics? = plex
    var waiting = fromPlex is Load.Loading
    if (!waiting && plex?.synced != true) {
        val online by model.load("lyrics-online/${t.key}") { model.parts.lyrics.online(t) }.collectAsState()
        waiting = online is Load.Loading
        best = better(plex, (online as? Load.Ready)?.value)
    }
    val l = best
    when {
        l == null && waiting -> Loaded(Load.Loading, {}) {}
        l == null -> Empty("No lyrics found for this song.")
        l.instrumental -> Empty("This song has no words.")
        else -> LyricLines(model, state, l)
    }
}

@Composable
private fun LyricLines(model: AppModel, state: PlayerState, l: Lyrics) {
    val on = if (l.synced) l.lineAt(position(model, state) + 200) else -1
    val list = rememberLazyListState()
    BoxWithConstraints {
        val half = maxHeight / 2
        LaunchedEffect(on, l) {
            // (not while the list is being read further along)
            if (on >= 0 && !list.isScrollInProgress) list.animateScrollToItem(on)
        }
        LazyColumn(Modifier.fillMaxSize(), list, contentPadding = if (l.synced) PaddingValues(top = half * 0.7f, bottom = half) else PaddingValues(vertical = 16.dp)) {
            itemsIndexed(l.lines) { i, line ->
                val ms = line.ms
                Text(
                    line.text,
                    Modifier.fillMaxWidth()
                        .then(if (ms != null) Modifier.clickable { model.player.seek(ms) } else Modifier)
                        .padding(vertical = if (l.synced) 8.dp else 3.dp),
                    color = Color.White.copy(alpha = if (!l.synced || i == on) 1f else 0.5f),
                    style = if (l.synced) MaterialTheme.typography.titleLarge else MaterialTheme.typography.bodyLarge,
                    fontWeight = if (l.synced) FontWeight.Bold else null,
                )
            }
            item { Text("Lyrics from ${l.source}", Modifier.fillMaxWidth().padding(16.dp), Color.White.copy(alpha = 0.6f), textAlign = TextAlign.Center, style = MaterialTheme.typography.bodySmall) }
        }
    }
}
