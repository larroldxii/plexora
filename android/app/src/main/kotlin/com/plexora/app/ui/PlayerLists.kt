package com.plexora.app.ui

import androidx.compose.animation.core.animate
import androidx.compose.runtime.mutableFloatStateOf
import android.content.Context
import android.os.SystemClock
import android.text.format.DateUtils
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.withInfiniteAnimationFrameNanos
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import com.plexora.app.AppModel
import com.plexora.app.Load
import com.plexora.app.player.PlayerState
import com.plexora.core.Lyrics
import com.plexora.core.shiftWords
import com.plexora.core.QueueItem
import com.plexora.core.Repeat
import com.plexora.core.Spectrum
import com.plexora.core.Track
import com.plexora.core.better
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sign
import kotlin.math.sin
import kotlinx.coroutines.launch

// ---------- the lists under the player, or beside it ----------

private val pages = listOf("history", "queue", "lyrics", "related")

/** Up next, the lyrics, related songs or the history, under their tabs; above them the player itself ([stage]), unless they're beside it. */
@Composable
internal fun Lower(model: AppModel, state: PlayerState, t: Track, tone: PlayerTone, fit: Fit, list: LazyListState, stage: (@Composable (Modifier) -> Unit)?, open: (Sheet) -> Unit) {
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val tab = model.playerTab.takeIf { it in pages } ?: "queue"
    val ids = model.look.np.filter { it.id in pages && (it.at != "off" || it.id == "queue" || it.id == tab) }.map { it.id }
    val heard by model.player.heard.collectAsState()
    val related = if (tab == "related") model.load("related/${t.key}") { model.parts.library.related(t) }.collectAsState().value else null
    val hints = LocalContext.current.getSharedPreferences("hints", Context.MODE_PRIVATE)
    var hint by remember { mutableStateOf(!hints.getBoolean("queue", false)) }
    val mover = rememberRowMover(list, {
        hint = false
        hints.edit().putBoolean("queue", true).apply()
    }) { from, to ->
        val items = model.player.state.value.queue.items
        val a = items.indexOfFirst { it.id == from }
        val b = items.indexOfFirst { it.id == to }
        (a >= 0 && b >= 0 && items[b].id != model.player.state.value.queue.current?.id).also { if (it) model.player.move(a, b) }
    }
    val beside = stage == null
    val ground = tone.at(if (beside) 0.17f else 0.14f)
    val side = if (beside) 8.dp else if (fit.w <= 760.dp) 8.dp else maxOf((fit.w - 920.dp) / 2, (5 * fit.vw).coerceIn(16f, 80f).dp)
    val row = Modifier.background(if (beside) Color.Transparent else ground).padding(horizontal = side)
    LazyColumn(Modifier.fillMaxSize(), list, overscrollEffect = null, contentPadding = PaddingValues(bottom = if (beside) 16.dp else 0.dp)) {
        if (stage != null) item(key = "stage") { stage(Modifier.fillParentMaxWidth().fillParentMaxHeight()) }
        // (building a playlist, each song plays by itself: there's nothing to list)
        if (stage != null && model.building != null) return@LazyColumn
        stickyHeader(key = "tabs") {
            Row(
                Modifier.fillMaxWidth().then(if (beside) Modifier.background(ground) else Modifier.drawBehind { drawRect(Brush.verticalGradient(0f to ground.copy(alpha = 0f), 0.12f to ground, 1f to ground)) })
                    .padding(top = if (beside) 16.dp else 22.dp + fit.top, bottom = if (beside) 10.dp else 14.dp, start = if (beside) 16.dp else side + 8.dp, end = if (beside) 16.dp else side + 4.dp),
                Arrangement.spacedBy(if (fit.w <= 760.dp) 6.dp else 16.dp), Alignment.CenterVertically,
            ) {
                Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), Arrangement.spacedBy(if (beside) 18.dp else if (fit.w <= 760.dp) 15.dp else 22.dp)) {
                    for (id in ids) Words(
                        tabTitle(id), Modifier.semantics { selected = id == tab }.clickable(remember { MutableInteractionSource() }, null) { model.showTab(id) }, if (fit.w <= 760.dp || beside) 20f else (2 * fit.vw).coerceIn(22f, 34f), 700,
                        Color.White.copy(alpha = if (id == tab) 1f else 0.4f), 1,
                    )
                }
                if (!beside) IconBtn(Icons.Up, "Back to now playing", size = 44.dp, of = 22.dp, tint = Color.White) { scope.launch { list.animateScrollToItem(0) } }
            }
        }
        when (tab) {
            "queue" -> {
                val q = state.queue
                val next = q.upNext
                val wrap = if (q.repeat == Repeat.ALL) q.items.take(q.index.coerceAtLeast(0)) else emptyList()
                val total = next.size + wrap.size
                item {
                    Column(row.fillMaxWidth()) {
                        Note(if (total == 0) "Nothing queued after this track" else "${count(total, "track")} after this one • ${length((next + wrap).sumOf { it.track.durationMs } / 1000)}")
                        if (total > 0) Row(
                            Modifier.padding(top = 8.dp, bottom = 10.dp).height(44.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.12f)).clickable { open(Sheet.SAVE) }.padding(start = 14.dp, end = 18.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically,
                        ) {
                            Icon(Icons.PlaylistAdd, null, Modifier.size(18.dp), Color.White)
                            Words("Save as a playlist", size = 14f, weight = 600, color = Color.White, lines = 1)
                        }
                        if (hint && total > 0) Note("Swipe a song sideways to take it out, or press and hold one to move it.")
                        Label("Now playing")
                    }
                }
                q.current?.let { now -> item(key = "now") { Line(model, now.track, row, now = true, dj = now.dj) {} } }
                val note = if (q.repeat == Repeat.ONE) "Repeat one is on, so this track plays again." else if (q.shuffled && total > 0) "Shuffle is on: they play in this order." else ""
                item { Column(row.fillMaxWidth()) { if (note.isNotEmpty()) Note(note); if (next.isNotEmpty()) Label("Next") } }
                fun rows(l: List<QueueItem>) = itemsIndexed(l, key = { _, x -> x.id }) { _, x ->
                    val gone = {
                        hint = false
                        hints.edit().putBoolean("queue", true).apply()
                        model.unqueue(x)
                    }
                    Line(
                        model, x.track, row.moving(mover, x.id).swipedAway(gone).pointerInput(x.id) {
                            detectDragGesturesAfterLongPress({
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                mover.start(x.id)
                            }, mover::end, mover::end) { c, by ->
                                c.consume()
                                mover.drag(by.y)
                            }
                        },
                        dj = x.dj,
                    ) { model.player.jump(x.id) }
                }
                rows(next)
                if (wrap.isNotEmpty()) item { Column(row.fillMaxWidth()) { Label("Then from the start") } }
                rows(wrap)
            }
            "history" -> {
                val before = if (heard.firstOrNull()?.track?.key == t.key) heard.drop(1) else heard
                item { Column(row.fillMaxWidth()) { Note(if (before.isEmpty()) "Songs you play show here, newest first." else "${count(before.size, "song")} played before this one. Tap one to play it now, or + to play it next.") } }
                itemsIndexed(before) { _, h -> Line(model, h.track, row, ago(h.at), plus = true) { model.player.playNow(h.track) } }
                if (before.isNotEmpty()) item {
                    Box(row.fillMaxWidth()) { Words("Clear history", Modifier.padding(start = 8.dp, top = 12.dp).clickable(onClick = model::clearHeard).padding(vertical = 12.dp), 13f, color = faint, style = TextStyle(textDecoration = TextDecoration.Underline)) }
                }
            }
            "related" -> {
                val songs = (related as? Load.Ready)?.value
                item {
                    Column(row.fillMaxWidth()) {
                        Note(
                            when {
                                related is Load.Failed -> "Couldn't get related songs from Plex: ${related.message}"
                                songs == null -> "Finding songs that sound like this one…"
                                songs.isEmpty() -> "Plex didn't find songs that sound like this one. Its sonic analysis may not have reached this song yet."
                                else -> "${count(songs.size, "song")} that sound like “${t.title}”. Tap one to play it now, or + to play it next."
                            },
                        )
                    }
                }
                itemsIndexed(songs.orEmpty()) { _, s -> Line(model, s, row, plus = true) { model.player.playNow(s) } }
            }
            else -> item {
                Box(row.fillMaxWidth().height((fit.h - fit.top - fit.foot - 128.dp).coerceAtLeast(120.dp)).drawWithContent {
                    drawContent()
                    val clear = ground.copy(alpha = 0f)
                    drawRect(Brush.verticalGradient(listOf(ground, clear), endY = 40.dp.toPx()), size = size.copy(height = 40.dp.toPx()))
                    drawRect(Brush.verticalGradient(listOf(clear, ground), size.height - 56.dp.toPx(), size.height), Offset(0f, size.height - 56.dp.toPx()), size.copy(height = 56.dp.toPx()))
                }) {
                    val words = rememberLyrics(model, t, true)
                    LyricsLines(model, state, words, if (fit.tall) (5 * fit.vw).coerceIn(22f, 46f) else (2.1f * fit.vw).coerceIn(22f, 40f), 0.4f, PaddingValues(start = 8.dp, end = 8.dp, top = fit.h * 0.06f, bottom = fit.h * 0.38f))
                    TimingBar(model, state, words, Modifier.align(Alignment.BottomCenter).padding(bottom = 60.dp))
                }
            }
        }
        // (the page is at least a screen long, so that it can be pulled all the way up)
        if (!beside) item { Box(Modifier.fillMaxWidth().background(ground).height(fit.foot + 48.dp)) }
        val rows = when (tab) { "queue" -> state.queue.items.size; "history" -> heard.size; "related" -> (related as? Load.Ready)?.value.orEmpty().size; else -> -1 }
        if (!beside) item { Box(Modifier.fillMaxWidth().height(if (rows < 0) 24.dp else (fit.h - fit.top - 80.dp - 62.dp * rows).coerceAtLeast(0.dp)).background(ground)) }
    }
    // (another list starts at its top)
    var was by remember { mutableStateOf(tab) }
    LaunchedEffect(tab) {
        if (was != tab && (beside || list.firstVisibleItemIndex > 0)) list.scrollToItem(if (beside) 0 else 1)
        was = tab
    }
}

@Composable
private fun Note(text: String) = Words(text, Modifier.padding(start = 8.dp, end = 8.dp, top = 14.dp), 13.5f, color = faint)

@Composable
private fun Label(text: String) = Words(text.uppercase(), Modifier.padding(start = 8.dp, end = 8.dp, top = 18.dp, bottom = 6.dp), 12f, 600, faint, 1, spacing = 1.2f)

/** A song in the lists: its title, then the artist with its rating, and its length, or [end] in place of that. */
@Composable
private fun Line(model: AppModel, t: Track, modifier: Modifier, end: String = time(t.durationMs), now: Boolean = false, dj: Boolean = false, plus: Boolean = false, onClick: () -> Unit) = Row(
    modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(if (now) Color.White.copy(alpha = 0.13f) else Color.Transparent).clickable(!now, onClickLabel = "Play this", onClick = onClick).padding(horizontal = 8.dp, vertical = 7.dp),
    Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
) {
    val ratings by model.ratings.collectAsState()
    val rating = ratings[t.key] ?: t.rating
    CoverImage(t.thumb, 200, Modifier.size(48.dp), 5.dp)
    Column(Modifier.weight(1f)) {
        Row(horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.CenterVertically) {
            if (dj) DjTag()
            Words(t.title, weight = 600, color = Color.White, lines = 1)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Words(t.artist, Modifier.weight(1f, false), 13f, color = faint, lines = 1)
            if (model.stars && rating > 0) StarMarks(rating, size = 12.dp)
        }
    }
    Words(end, size = 13f, color = faint, lines = 1, style = TextStyle(fontFeatureSettings = "tnum"))
    if (plus) IconBtn(Icons.Plus, "Play ${t.title} next", size = 32.dp, of = 18.dp, tint = faint) { model.queueNext(listOf(t)) }
}

/** Swiped far enough to a side, a song goes out that way. */
@Composable
internal fun Modifier.swipedAway(gone: () -> Unit): Modifier {
    var x by remember { mutableFloatStateOf(0f) }
    var wide by remember { mutableFloatStateOf(1f) }
    return draggable(
        rememberDraggableState { x += it }, Orientation.Horizontal,
        onDragStopped = { speed ->
            if (abs(x) > wide * 0.35f || abs(speed) > 1500 && sign(speed) == sign(x)) {
                animate(x, sign(x) * wide, animationSpec = tween(160)) { v, _ -> x = v }
                gone()
            } else animate(x, 0f, animationSpec = tween(180)) { v, _ -> x = v }
        },
    ).graphicsLayer {
        wide = size.width.coerceAtLeast(1f)
        translationX = x
        alpha = 1 - (abs(x) / wide).coerceIn(0f, 1f) * 0.7f
    }
}

internal fun ago(at: Long): String {
    val now = System.currentTimeMillis()
    return if (now - at * 1000 < 60_000) "just now" else DateUtils.getRelativeTimeSpanString(at * 1000, now, DateUtils.MINUTE_IN_MILLIS, DateUtils.FORMAT_ABBREV_RELATIVE).toString()
}

// ---------- lyrics ----------

/** What there is to show of a song's words. */
internal sealed interface Sung {
    data object Off : Sung
    data object Looking : Sung
    /** None, or no words to sing. */
    class None(val text: String, val about: String = "") : Sung
    class Words(val l: Lyrics) : Sung
}

/** The ones saved with a download at once, else Plex's as soon as they're there, then LRCLIB's when those are better. */
@Composable
internal fun rememberLyrics(model: AppModel, t: Track, on: Boolean): Sung {
    if (!on) return Sung.Off
    val downloads = model.parts.downloads
    val saved by model.load("lyrics-saved/${t.key}") { downloads.lyrics(t.key) }.collectAsState()
    if (saved is Load.Loading) return Sung.Looking
    val kept = (saved as? Load.Ready)?.value
    val fromPlex by model.load("lyrics/${t.key}") { model.parts.lyrics.fromPlex(t)?.also { downloads.foundLyrics(t.key, it, online = false) } }.collectAsState()
    val plex = (fromPlex as? Load.Ready)?.value
    var best: Lyrics? = plex
    var waiting = fromPlex is Load.Loading
    val ask = model.parts.settings.lyricsOnline
    if (!waiting && plex?.synced != true && ask && kept?.lyrics?.let { it.synced || it.instrumental } != true) {
        val online by model.load("lyrics-online/${t.key}") { model.parts.lyrics.online(t)?.also { downloads.foundLyrics(t.key, it, online = true) } }.collectAsState()
        waiting = online is Load.Loading
        best = better(plex, (online as? Load.Ready)?.value)
    }
    // (the saved ones stay until all is known, so that the words don't change back and forth)
    val l = if (waiting) kept?.lyrics ?: best else better(best, kept?.lyrics)
    return when {
        l == null && waiting -> Sung.Looking
        l == null && fromPlex is Load.Failed && kept == null -> Sung.None("Couldn't look for lyrics.", (fromPlex as Load.Failed).message)
        l == null -> Sung.None("No lyrics for this song.", if (ask) "Plex and LRCLIB have none." else "Plex has none. Looking them up online is off in Settings.")
        l.instrumental -> Sung.None("Instrumental")
        else -> Sung.Words(l)
    }
}

/** The lyrics over the cover, which is dimmed under them. */
@Composable
internal fun LyricsOver(model: AppModel, state: PlayerState, s: Sung, tone: PlayerTone, fit: Fit, drawn: Boolean) = Box(Modifier.fillMaxSize()) {
    val dim = tone.at(0.11f, if (drawn) 0.4f else 0.82f)
    Box(
        Modifier.fillMaxSize().then(
            if (fit.tall) Modifier.drawBehind { drawRect(Brush.verticalGradient(1 - 72.dp.toPx() / size.height.coerceAtLeast(73.dp.toPx()) to dim, 1f to dim.copy(alpha = 0f))) }
            else Modifier.background(Brush.horizontalGradient((if (fit.low) 0.88f else 0.8f) to dim, 1f to dim.copy(alpha = 0f))),
        ),
    )
    val top = fit.top + if (model.building != null) buildRow else 0.dp // (the covers of the songs added are there)
    val fadeFrom = top + if (fit.tall) 52.dp else 64.dp
    val pad = if (fit.tall) PaddingValues(start = fit.w * 0.07f, end = fit.w * 0.07f, top = top + 84.dp, bottom = fit.h * 0.45f)
    else PaddingValues(start = fit.art * 0.07f, end = fit.art * if (fit.low) 0.1f else 0.22f, top = top + if (fit.low) 70.dp else 110.dp, bottom = fit.h * 0.5f)
    Box(Modifier.fillMaxSize().fades(top = if (fit.tall) 64.dp else 86.dp, bottom = if (fit.tall) 72.dp else 0.dp, from = fadeFrom)) {
        LyricsLines(model, state, s, if (fit.low) 22f else if (fit.tall) (5 * fit.vw).coerceIn(22f, 46f) else (2.1f * fit.vw).coerceIn(22f, 40f), if (fit.tall) 0.5f else 0.42f, pad)
    }
    TimingBar(model, state, s, Modifier.align(Alignment.BottomCenter).padding(start = 12.dp, end = if (fit.tall) 12.dp else fit.art * 0.12f, bottom = if (fit.tall) 4.dp else 16.dp + fit.foot))
}

/** The words: the line being sung is lit and kept at [at] of the height, unless they've just been scrolled by hand; a tap on a line plays from there. */
@Composable
private fun LyricsLines(model: AppModel, state: PlayerState, s: Sung, size: Float, at: Float, pad: PaddingValues) {
    if (s is Sung.Looking || s is Sung.None) return Column(Modifier.fillMaxSize().padding(horizontal = 24.dp), Arrangement.spacedBy(10.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
        Words(if (s is Sung.None) s.text else "Looking for lyrics…", Modifier.widthIn(max = 560.dp), 17f, 600, Color.White.copy(alpha = 0.85f), line = 1.4f, align = TextAlign.Center)
        if (s is Sung.None && s.about.isNotEmpty()) Words(s.about, Modifier.widthIn(max = 480.dp), 14f, color = Color.White.copy(alpha = 0.6f), align = TextAlign.Center)
    }
    val l = (s as? Sung.Words)?.l ?: return
    val shown = remember(l) { Animatable(0f) }
    LaunchedEffect(l) { shown.animateTo(1f, tween(800)) }
    val t = state.queue.current?.track
    val shift = model.lyricShifts[t?.key] ?: 0
    val timing = l.synced && t != null && model.timing == t.key
    val on = if (l.synced) l.lineAt(position(model, state) + 200, shift) else -1
    val list = remember(l) { LazyListState() }
    val held by list.interactionSource.collectIsDraggedAsState()
    var touched by remember { mutableLongStateOf(-10_000L) }
    LaunchedEffect(held) { touched = SystemClock.uptimeMillis() }
    BoxWithConstraints(Modifier.fillMaxSize().graphicsLayer { alpha = shown.value }) {
        val high = constraints.maxHeight
        LaunchedEffect(on, l, high) {
            if (on < 0 || held || SystemClock.uptimeMillis() - touched < 4000) return@LaunchedEffect
            val before = list.layoutInfo.beforeContentPadding
            val tall = list.layoutInfo.visibleItemsInfo.find { it.index == on }?.size ?: 0
            list.animateScrollToItem(on, -(high * at - tall / 2f - before).roundToInt())
        }
        LazyColumn(Modifier.fillMaxSize(), list, contentPadding = pad) {
            itemsIndexed(l.lines) { i, line ->
                val ms = line.ms
                if (l.synced) Words(
                    line.text.ifEmpty { "♪" },
                    Modifier.fillMaxWidth().then(
                        if (ms == null) Modifier else Modifier.clickable(remember { MutableInteractionSource() }, null) {
                            touched = -10_000L
                            // (it's tapped a moment after it's heard)
                            if (timing) return@clickable model.shiftLyrics(t.key, ((model.player.positionMs - 250 - ms) / 50f).roundToInt() * 50)
                            model.player.seek((ms + shift).coerceAtLeast(0))
                            if (!state.playing) model.player.toggle()
                        },
                    ).padding(bottom = (size * 0.55f).dp),
                    if (line.text.isEmpty()) size * 0.8f else size, 700, Color.White.copy(alpha = if (i == on) 1f else if (i < on) 0.55f else 0.3f), line = 1.28f,
                ) else if (line.text.isEmpty()) Box(Modifier.height((size * 0.6f).dp)) else Words(line.text, Modifier.fillMaxWidth().padding(bottom = 5.dp), size * 0.77f, 600, Color.White.copy(alpha = 0.9f))
            }
            if (l.source.isNotEmpty()) item { Words("Lyrics from ${l.source}", Modifier.padding(top = 28.dp), 12.5f, color = Color.White.copy(alpha = 0.5f)) }
            if (l.synced && t != null) item { Words("Fix the timing", Modifier.padding(top = 6.dp).clip(RoundedCornerShape(8.dp)).clickable { model.timing = t.key }.padding(vertical = 8.dp), 13.5f, 600, Color.White.copy(alpha = 0.75f)) }
        }
    }
}

/** Moves a song's lyrics until they fit, over them: a quarter of a second at a time, or by tapping the line being sung. */
@Composable
private fun TimingBar(model: AppModel, state: PlayerState, s: Sung, modifier: Modifier) {
    val song = state.queue.current?.track?.key ?: return
    if (model.timing != song || (s as? Sung.Words)?.l?.synced != true) return
    val shift = model.lyricShifts[song] ?: 0
    Column(
        // (a tap on it isn't one on the lyrics behind it)
        modifier.widthIn(max = 420.dp).fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Color(0xF5232328)).clickable(remember { MutableInteractionSource() }, null) {}.padding(14.dp),
        Arrangement.spacedBy(12.dp), Alignment.CenterHorizontally,
    ) {
        Words("Tap the line being sung now, or move the words:", size = 13.5f, color = Color.White.copy(alpha = 0.75f), align = TextAlign.Center)
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            Nudge("Earlier") { model.shiftLyrics(song, shift - 250) }
            Words(shiftWords(shift), Modifier.weight(1f), 14.5f, 600, Color.White, lines = 1, align = TextAlign.Center)
            Nudge("Later") { model.shiftLyrics(song, shift + 250) }
        }
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            Btn("Reset", kind = Kind.GHOST) { model.shiftLyrics(song, 0) }
            Btn("Done", kind = Kind.PRIMARY) { model.timing = "" }
        }
    }
}

@Composable
private fun Nudge(text: String, onClick: () -> Unit) = Box(
    Modifier.width(92.dp).height(44.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.16f)).clickable(role = Role.Button, onClick = onClick), Alignment.Center,
) { Words(text, size = 14.5f, weight = 600, color = Color.White, lines = 1) }

// ---------- the progress bar ----------

private const val BANDS = 8
private val rest = floatArrayOf(0.62f, 0.62f, 0.16f, 0.16f, 0.16f, 0.16f, 0.06f, 0.06f)

/** Soft bumps added together make the hill: where each is, how wide, how much it counts, and the bands that lift it. */
private val bumps = arrayOf(floatArrayOf(0f, 0.17f, 1f, 0f, 1f), floatArrayOf(-0.2f, 0.11f, 0.7f, 2f, 3f), floatArrayOf(0.2f, 0.11f, 0.7f, 4f, 5f), floatArrayOf(-0.37f, 0.08f, 0.5f, 6f, 6f), floatArrayOf(0.37f, 0.08f, 0.5f, 7f, 7f))

/** How high each part of the hill is: up quickly on a beat, down smoothly after it. */
private class Swell {
    val now = rest.copyOf()
    var drift = 0f
    private val to = rest.copyOf()
    private val spectrum = Spectrum()
    private val sound = FloatArray(Spectrum.SIZE)
    private var peak = 0f
    private var edges = IntArray(0)
    private var edgesFor = 0

    /** [ms] have gone by. Whether it still moves. */
    fun step(model: AppModel, playing: Boolean, at: Long, ms: Float): Boolean {
        val listener = model.player.listener
        if (playing && listener.hear(sound)) {
            spectrum.read(sound)
            val rate = listener.tape.rate
            if (edgesFor != rate) {
                edges = IntArray(BANDS + 1) { (40 * (10000f / 40).pow(it / BANDS.toFloat()) / (rate / 2f) * Spectrum.BINS).roundToInt().coerceIn(1, Spectrum.BINS - 1) }
                edgesFor = rate
            }
            var top = 0f
            for (i in 0 until BANDS) {
                var sum = 0f
                for (b in edges[i] until edges[i + 1]) sum += spectrum.levels[b]
                to[i] = (sum / max(1, edges[i + 1] - edges[i])).pow(2.5f) * (1 + 0.35f * i)
                top = max(top, to[i])
            }
            // (levelled to the song, so that quiet ones move as much as loud ones)
            peak = max(0.12f, max(top, peak * 0.998f))
            for (i in to.indices) to[i] = (to[i] / peak).coerceAtMost(1f)
        } else for (i in to.indices) to[i] = rest[i] * if (playing) 1 + 0.2f * sin(at / 800f + i * 0.9f) else 1f
        val rise = 1 - 0.5f.pow(ms / 16.7f)
        val fall = 1 - 0.9f.pow(ms / 16.7f)
        var moves = playing
        for (i in now.indices) {
            now[i] += (to[i] - now[i]) * if (to[i] > now[i]) rise else fall
            if (abs(to[i] - now[i]) > 0.002f) moves = true
        }
        if (playing) drift += ms
        return moves
    }
}

/** The song as a thick line; the part played swells into a soft hill that moves with the music. */
@Composable
internal fun Hill(model: AppModel, state: PlayerState, played: Float, tone: PlayerTone) {
    val swell = remember { Swell() }
    var frame by remember { mutableLongStateOf(0L) }
    LaunchedEffect(state.playing) {
        var last = 0L
        while (true) {
            val ms = withInfiniteAnimationFrameNanos { it / 1_000_000 }
            // (30 a second is plenty for it)
            if (last != 0L && ms - last < 30) continue
            val by = if (last == 0L) 16f else (ms - last).coerceAtMost(100).toFloat()
            last = ms
            val more = swell.step(model, state.playing, ms, by)
            frame = ms
            if (!more) break
        }
    }
    val color = Color.hsl(tone.hue.h, tone.hue.s.coerceAtMost(0.3f), 0.9f)
    val path = remember { Path() }
    Canvas(Modifier.fillMaxSize()) {
        frame
        val thick = (size.height * 0.2f).coerceIn(6.dp.toPx(), 12.dp.toPx())
        val y = size.height - thick / 2 - 3.dp.toPx()
        val room = y - thick / 2 - 2.dp.toPx()
        val end = size.width * played.coerceIn(0f, 1f)
        drawLine(Color.White.copy(alpha = 0.28f), Offset(0f, y), Offset(size.width, y), thick, StrokeCap.Round)
        if (end <= 0) return@Canvas
        drawLine(color, Offset(0f, y), Offset(end, y), thick, StrokeCap.Round)
        val high = room * (end / 90.dp.toPx()).coerceAtMost(1f)
        val middle = 0.5f + 0.08f * sin(swell.drift / 2300)
        val soft = 1 - exp(-1.5f)
        fun ease(a: Float, b: Float, v: Float) = ((v - a) / (b - a)).coerceIn(0f, 1f).let { it * it * (3 - 2 * it) }
        path.rewind()
        path.moveTo(0f, y)
        val steps = max(8, (end / 3.dp.toPx()).roundToInt())
        for (i in 0..steps) {
            val u = i / steps.toFloat()
            var sum = 0f
            for ((off, width, weight, a, b) in bumps) sum += weight * (swell.now[a.toInt()] + swell.now[b.toInt()]) / 2 * exp(-(u - middle - off).pow(2) / (2 * width * width))
            path.lineTo(end * u, y - thick / 2 - high * ((1 - exp(-1.5f * sum)) / soft).coerceAtMost(1f) * ease(0f, 0.1f, u) * ease(1f, 0.9f, u))
        }
        path.lineTo(end, y)
        path.close()
        drawPath(path, color)
    }
}
