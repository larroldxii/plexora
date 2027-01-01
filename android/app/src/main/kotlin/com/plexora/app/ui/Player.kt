package com.plexora.app.ui

import android.content.Context
import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.boundsInParent
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.round
import androidx.lifecycle.compose.LifecycleStartEffect
import coil3.compose.AsyncImage
import com.plexora.app.AppModel
import com.plexora.app.Cover
import com.plexora.app.Page
import com.plexora.app.SongBySong
import com.plexora.app.player.PlayerState
import com.plexora.app.share
import com.plexora.core.Album
import com.plexora.core.DjMode
import com.plexora.core.Lyrics
import com.plexora.core.shiftWords
import com.plexora.core.Playlist
import com.plexora.core.Repeat
import com.plexora.core.Track
import com.plexora.core.albumColorKey
import com.plexora.core.with
import kotlin.math.abs
import kotlin.math.sign
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/* The full-screen player (04-now-playing.js): the cover runs edge to edge and fades into a colour
   taken from it. Tall screens: cover across the top, controls underneath, and Up next below them, a
   scroll away. On their side: the cover down the left. Nearly square ones (a Fold open): the cover as
   a card with the controls under it, and Up next in a panel beside it. */

/** The player's colour: a hue, and how light ([k]: 0 is black, 1 is usual). */
class PlayerTone(val hue: Hue, val k: Float) {
    fun at(light: Float, alpha: Float = 1f) = hue.at((light * k).coerceIn(0f, 1f), alpha)
    val dark: Boolean get() = k < 0.4f
}

internal fun usualTone(model: AppModel, found: CoverHues?): PlayerTone = when (model.look.npColor) {
    "black" -> PlayerTone(Hue(0f, 0f), 0f)
    "plain" -> PlayerTone(Hue(240f, 0.04f), 1f)
    "accent" -> hueOf(model.look.accent).let { (h, _) -> PlayerTone(Hue(h.h, h.s.coerceAtMost(0.6f)), 1f) }
    else -> PlayerTone(found?.auto ?: Hue(240f, 0.06f), 1f)
}

private fun hueOf(hex: String): Pair<Hue, Float> {
    val hsl = FloatArray(3)
    androidx.core.graphics.ColorUtils.colorToHSL(colorOf(hex).rgb or 0xFF000000.toInt(), hsl)
    return Hue(hsl[0], hsl[1]) to hsl[2]
}

@Composable
private fun toneOf(model: AppModel, t: Track): PlayerTone {
    val found = coverHues(LocalContext.current, t.thumb)
    var last by remember { mutableStateOf<CoverHues?>(null) }
    LaunchedEffect(found) { if (found != null) last = found }
    val own = model.albumColors[t.albumColorKey] ?: return usualTone(model, found ?: last)
    if (own == "black") return PlayerTone(Hue(0f, 0f), 0f)
    // (very light colours are darkened, so white words stay readable)
    return hueOf(own).let { (h, l) -> PlayerTone(h, l.coerceAtMost(0.36f) / 0.26f) }
}

/** How the player is laid out. */
internal enum class Lay { TALL, FLAT, SIDE }

/** The player's sizes, which grow with the screen. */
internal class Fit(val lay: Lay, val w: Dp, val h: Dp, val top: Dp, val foot: Dp) {
    val vw = w.value / 100
    val vh = h.value / 100
    val tall = lay == Lay.TALL
    /** A phone on its side: there's little height. */
    val low = h <= 520.dp && w.value / h.value >= 1.25f
    fun by(least: Float, now: Float, most: Float): Dp = now.coerceIn(least, most).dp
    val pill = if (low) 36.dp else if (tall) by(40f, 5 * vw, 60f) else by(40f, 2.9f * vw, 52f)
    val pillText = if (tall) (1.9f * vw).coerceIn(13f, 18f) else (0.95f * vw).coerceIn(13f, 16f)
    val gap = if (low) 10.dp else if (lay == Lay.SIDE) 18.dp else if (tall) by(16f, 2.6f * vh, 40f) else by(18f, 3 * vh, 36f)
    val art = minOf(h, w * 0.52f)
}

internal val faint = Color.White.copy(alpha = 0.65f)

@Composable
internal fun PlayerScreen(model: AppModel, sheet: PlayerSheet) {
    val state by model.player.state.collectAsState()
    val t = state.track
    if (t == null) {
        LaunchedEffect(Unit) { model.playerOpen = false }
        return
    }
    // The sound is read while this is open: the progress bar moves with it.
    val listener = model.player.listener
    LifecycleStartEffect(listener) {
        listener.on = true
        onStopOrDispose { listener.on = false }
    }
    val context = LocalContext.current
    LaunchedEffect(Unit) {
        if (model.building != null) return@LaunchedEffect
        val hints = context.getSharedPreferences("hints", Context.MODE_PRIVATE)
        if (hints.getBoolean("visuals", false)) return@LaunchedEffect
        delay(900)
        hints.edit().putBoolean("visuals", true).apply()
        model.say("Tip: swipe the cover sideways to skip a song. Hold it for a visualizer: then a swipe picks another one, and holding it again lists them.")
    }
    val scope = rememberCoroutineScope()
    val tone = toneOf(model, t)
    val ground by animateColorAsState(tone.at(0.26f), tween(800), label = "player colour")
    val list = rememberLazyListState()
    var asked by remember { mutableStateOf<Sheet?>(null) }
    // (something else makes the sound while casting: there's nothing here to draw)
    val visual = model.visual.takeIf { state.cast == null }
    sheet.coverShows = visual == null && !model.lyricsOn

    val shade = remember { Brush.verticalGradient(0.5f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.4f)) }
    BoxWithConstraints(sheet.whole.fillMaxSize().drawBehind {
        drawRect(ground, alpha = sheet.ground)
        drawRect(shade, alpha = sheet.ground)
    }.pointerInput(Unit) {}) {
        val edges = WindowInsets.safeDrawing.asPaddingValues()
        val shape = maxWidth / maxHeight
        val fit = Fit(
            if (shape <= 0.8f) Lay.TALL else if (shape <= 1.5f && maxHeight >= 521.dp && !model.lyricsOn && visual == null && model.building == null) Lay.SIDE else Lay.FLAT,
            maxWidth, maxHeight, edges.calculateTopPadding(), edges.calculateBottomPadding(),
        )
        val full = with(LocalDensity.current) { maxHeight.toPx() }
        // Back goes up to the player from what's under it, before it closes.
        val low by remember { derivedStateOf { list.firstVisibleItemIndex > 0 || list.firstVisibleItemScrollOffset > 40 } }
        BackHandler(model.playerOpen && low && fit.lay != Lay.SIDE) { scope.launch { list.animateScrollToItem(0) } }
        val dense = LocalDensity.current.density
        fun dragOver(l: LazyListState) = SheetDrag(sheet, dense, { l.firstVisibleItemIndex == 0 && l.firstVisibleItemScrollOffset == 0 }) { sheet.release(it, model) }
        val drag = remember(sheet, list) { dragOver(list) }
        sheet.inView = { fit.lay == Lay.SIDE || list.firstVisibleItemIndex == 0 && list.firstVisibleItemScrollOffset < full / 2 }
        fun show(tab: String) {
            model.showTab(tab)
            if (fit.lay != Lay.SIDE) scope.launch { list.animateScrollToItem(1) }
        }
        fun press(id: String) {
            when (id) {
                "playlist" -> model.adding = listOf(t)
                "cast" -> model.casting = true
                "dj" -> asked = Sheet.DJ
                "lyrics" -> model.showLyrics(!model.lyricsOn)
                "sleep" -> asked = Sheet.SLEEP
                "visual" -> asked = Sheet.VISUALS
                "more" -> asked = Sheet.MORE
                else -> show(id)
            }
        }
        LaunchedEffect(Unit) {
            when (model.showBeside) {
                "lyrics" -> if (!model.lyricsOn) model.showLyrics(true)
                "queue" -> {
                    model.showTab("queue")
                    if (fit.lay != Lay.SIDE) list.scrollToItem(1)
                }
            }
            model.showBeside = ""
        }
        val stage: @Composable (Modifier) -> Unit = { m -> Stage(model, state, t, tone, fit, visual, m, ::press) { scope.launch { list.animateScrollToItem(1) } } }
        FlyingCover(sheet, t, tone, fit.lay)
        if (fit.lay == Lay.SIDE) Row(sheet.riding.fillMaxSize()) {
            val beside = rememberLazyListState()
            stage(Modifier.fillMaxWidth(0.5f).fillMaxHeight().draggable(rememberDraggableState { drag.by(it) }, Orientation.Vertical, onDragStopped = { drag.end(it) }))
            val panel = RoundedCornerShape(22.dp)
            Box(
                Modifier.sheetFades().padding(top = fit.top + 20.dp, bottom = fit.foot + 20.dp, end = 24.dp).fillMaxSize().nestedScroll(remember(sheet, beside) { dragOver(beside) }).clip(panel).fades(bottom = 36.dp).background(tone.at(0.17f)),
            ) { Lower(model, state, t, tone, fit, beside, null) { asked = it } }
        } else {
            // It stops at the player, or with what's under it at the top.
            LaunchedEffect(list) {
                snapshotFlow { list.isScrollInProgress }.collect { moving ->
                    if (moving || list.firstVisibleItemIndex != 0 || list.firstVisibleItemScrollOffset == 0) return@collect
                    if (list.firstVisibleItemScrollOffset < full / 2) list.animateScrollToItem(0) else list.animateScrollToItem(1)
                }
            }
            Box(sheet.riding.then(sheet.fades { !sheet.inView() }).fillMaxSize().nestedScroll(drag)) { Lower(model, state, t, tone, fit, list, stage) { asked = it } }
        }
    }
    val close = { asked = null }
    when (asked) {
        Sheet.DJ -> DjMenu(model, state, close)
        Sheet.SLEEP -> SleepMenu(model, state, close)
        Sheet.VISUALS -> VisualMenu(model, close)
        Sheet.COLOR -> AlbumColorSheet(model, t, close)
        Sheet.SAVE -> {
            val now = state.queue
            val songs = remember { (now.items.drop(now.index) + if (now.repeat == Repeat.ALL) now.items.take(now.index) else emptyList()).map { it.track } }
            NameDialog("Save as a playlist", "", "Create playlist", close, "Playlist name", about = "A new Plex playlist with ${if (songs.size == 1) "“${songs[0].title}”" else "these ${count(songs.size, "song")}"}.") { model.createPlaylist(it, songs) }
        }
        Sheet.MORE -> MoreMenu(model, state, t, { if (asked == Sheet.MORE) asked = null }) { id ->
            when (id) {
                "color" -> asked = Sheet.COLOR
                "sleep" -> asked = Sheet.SLEEP
                "dj" -> asked = Sheet.DJ
                "cast" -> model.casting = true
                "playlist" -> model.adding = listOf(t)
                "lyrics" -> model.showLyrics(!model.lyricsOn)
                else -> model.showTab(id)
            }
        }
        null -> {}
    }
}

/** Dragged down from its top, the whole player follows the finger into the bar, and back up. */
private class SheetDrag(private val sheet: PlayerSheet, private val density: Float, private val atTop: () -> Boolean, private val release: (open: Boolean) -> Unit) : NestedScrollConnection {
    fun by(dy: Float) = sheet.by(dy)

    fun end(speed: Float) {
        if (sheet.held) release(!sheet.closes(speed / density / 1000))
    }

    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
        // (while it's down, the finger moves the sheet and not the list)
        if (!sheet.held || sheet.at <= 0f || source != NestedScrollSource.UserInput) return Offset.Zero
        by(available.y)
        return Offset(0f, available.y)
    }

    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
        if (available.y <= 0 || source != NestedScrollSource.UserInput || !atTop()) return Offset.Zero
        by(available.y)
        return Offset(0f, available.y)
    }

    override suspend fun onPreFling(available: Velocity): Velocity {
        if (!sheet.held) return Velocity.Zero
        val away = sheet.at > 0f
        end(available.y)
        return if (away) available else Velocity.Zero
    }
}

/** Fades out at its edges, over this much of them. */
internal fun Modifier.fades(top: Dp = 0.dp, bottom: Dp = 0.dp, from: Dp = 0.dp): Modifier = graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }.drawWithContent {
    drawContent()
    val h = size.height.coerceAtLeast(1f)
    drawRect(
        Brush.verticalGradient(
            0f to if (top > 0.dp) Color.Transparent else Color.Black, (from.toPx() / h).coerceIn(0f, 1f) to if (top > 0.dp) Color.Transparent else Color.Black, ((from + top).toPx() / h).coerceIn(0f, 1f) to Color.Black,
            (1 - bottom.toPx() / h).coerceIn(0f, 1f) to Color.Black, 1f to if (bottom > 0.dp) Color.Transparent else Color.Black,
        ),
        blendMode = BlendMode.DstIn,
    )
}

/** The cover, the song's name and the controls. */
@Composable
private fun Stage(model: AppModel, state: PlayerState, t: Track, tone: PlayerTone, fit: Fit, visual: Visual?, modifier: Modifier, press: (String) -> Unit, onPull: () -> Unit) {
    val look = model.look
    val scope = rememberCoroutineScope()
    val lyrics = model.lyricsOn
    val words = rememberLyrics(model, t, lyrics)
    // While lyrics play, the title and the progress bar fold away; a tap brings them back for a few seconds.
    var peek by remember { mutableLongStateOf(0L) }
    LaunchedEffect(peek) {
        if (peek == 0L) return@LaunchedEffect
        delay(4000)
        peek = 0L
    }
    val tucked = fit.tall && lyrics && look.lyrTuck && peek == 0L && words !is Sung.None
    var place by remember { mutableStateOf<Rect?>(null) }
    val swipe = remember { Swipe() }
    // (building a playlist, there's nothing up next, so nothing below)
    val tabs = if (look.npTabs && model.building == null) look.spots("tab") else emptyList()
    // Where the tabs would be, the controls go down to.
    val low = if (model.building != null) if (fit.low) 14.dp else fit.by(24f, 3 * fit.vh, 40f) else null
    val over = visual != null || lyrics

    Box(modifier.pointerInput(Unit) { detectTapGestures { peek = SystemClock.uptimeMillis() } }) {
        if (visual != null) Visualizer(model, state, t, visual, place, swipe.turn, Modifier.sheetFades().matchParentSize().graphicsLayer {
            translationX = swipe.drawn.value * 0.45f
            alpha = (if (lyrics) 0.5f else 1f) * (1 - abs(swipe.drawn.value) / 420.dp.toPx()).coerceAtLeast(0.3f)
        })
        val art: @Composable (Modifier) -> Unit = { m ->
            CoverPlace(model, state, t, tone, fit, visual, m.spot("cover").then(LocalSheet.current?.coverPlace ?: Modifier).onGloballyPositioned { place = it.boundsInParent() }, swipe, { press("visual") }) {
                if (lyrics) LyricsOver(model, state, words, tone, fit, visual != null)
            }
        }
        val info: @Composable (Modifier) -> Unit = { m ->
            Column(m) {
                AnimatedVisibility(!tucked, enter = expandVertically(fold(), clip = lyrics) + fadeIn(tween(550, 200)), exit = shrinkVertically(fold(120), clip = lyrics) + fadeOut(tween(450))) {
                    Column {
                        Named(model, state, t, fit, tone, visual != null, swipe, press)
                        Box(Modifier.height(fit.gap))
                        Progress(model, state, t, fit, tone, press)
                        Box(Modifier.height(fit.gap))
                    }
                }
                val b = model.building
                if (b == null) Buttons(model, state, fit, tone) else BuildButtons(b, model, state, fit, tone, swipe)
            }
        }
        when (fit.lay) {
            Lay.TALL -> {
                val pad = PaddingValues(start = fit.w * 0.07f, end = fit.w * 0.07f, bottom = (low ?: if (tabs.isEmpty()) fit.by(62f, 7 * fit.vh, 88f) else fit.by(96f, 9 * fit.vh, 150f)) + fit.foot)
                Layout({
                    art(Modifier)
                    info(Modifier.padding(pad).fillMaxWidth())
                }, Modifier.fillMaxSize()) { (a, b), c ->
                    val main = b.measure(c.copy(minWidth = 0, minHeight = 0))
                    val least = (c.maxHeight * 0.36f).toInt()
                    val high = if (over) (c.maxHeight - main.height - 8.dp.roundToPx()).coerceAtLeast(least)
                    else {
                        val lap = minOf(c.maxWidth * 0.16f, c.maxHeight * 0.1f).toInt()
                        (c.maxHeight - main.height + lap).coerceIn(least, minOf(c.maxWidth.toFloat(), c.maxHeight * 0.66f).toInt().coerceAtLeast(least))
                    }
                    val cover = a.measure(c.copy(minWidth = c.maxWidth, minHeight = high, maxHeight = high))
                    layout(c.maxWidth, c.maxHeight) {
                        cover.place(0, 0)
                        main.place(0, c.maxHeight - main.height)
                    }
                }
            }
            Lay.FLAT -> {
                art(Modifier.size(fit.art, fit.h))
                Box(
                    Modifier.fillMaxSize().padding(
                        start = fit.art - fit.w * 0.02f, end = fit.by(24f, 5 * fit.vw, 120f), top = if (fit.low) 52.dp + fit.top else 0.dp,
                        bottom = fit.foot + (low ?: if (fit.low) if (tabs.isEmpty()) 42.dp else 50.dp else if (tabs.isEmpty()) fit.by(58f, 7 * fit.vh, 76f) else fit.by(76f, 10 * fit.vh, 120f)),
                    ),
                    Alignment.CenterStart,
                ) { info(Modifier.widthIn(max = 760.dp).fillMaxWidth()) }
            }
            Lay.SIDE -> {
                val pad = fit.w * 0.045f
                val side = minOf(fit.w / 2 - pad * 2, fit.h - fit.top - fit.foot - 390.dp).coerceAtLeast(140.dp)
                art(Modifier.padding(start = pad, top = fit.top + 24.dp).size(side))
                info(Modifier.padding(start = pad, end = fit.w * 0.03f, top = fit.top + 46.dp + side, bottom = fit.foot + 20.dp).fillMaxWidth())
            }
        }
        // The top bar: a soft shade so it stays visible on light covers, and the song's name while the title below is folded away.
        val shade = if (fit.lay == Lay.SIDE) Color.Transparent.let { Brush.verticalGradient(listOf(it, it)) } else if (visual != null) Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.4f), Color.Transparent))
        else Brush.verticalGradient(0f to Color.Black.copy(alpha = 0.65f), 0.55f to Color.Black.copy(alpha = 0.3f), 1f to Color.Transparent)
        val corner = model.spots("top")
        val high = fit.top + if (visual != null) 14.dp else if (fit.low) 70.dp else 92.dp
        if (fit.lay != Lay.SIDE) Box(Modifier.sheetFades(true).fillMaxWidth().height(high).background(shade))
        model.building?.let { BuildTop(it, model, swipe, t, tucked, fit, if (fit.tall) (44 * corner.size.coerceAtMost(3)).dp else 0.dp) }
        Box(Modifier.sheetFades(true).fillMaxWidth().padding(top = fit.top + if (fit.w <= 760.dp) 10.dp else 18.dp, start = if (fit.w <= 760.dp) 8.dp else 24.dp, end = if (fit.w <= 760.dp) 8.dp else 24.dp)) {
            if (model.building == null) AnimatedVisibility(tucked, Modifier.align(Alignment.TopCenter), enter = fadeIn(tween(600, 300)), exit = fadeOut(tween(400))) {
                Column(Modifier.padding(horizontal = 56.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Words(t.title, size = 15.5f, weight = 600, color = Color.White, lines = 1, line = 1.35f)
                    Words(t.artist, size = 13.5f, color = Color.White.copy(alpha = 0.7f), lines = 1, line = 1.35f)
                }
            }
            if (corner.isNotEmpty()) FlowRow(Modifier.align(Alignment.TopEnd).padding(start = 96.dp), Arrangement.spacedBy(4.dp, Alignment.End), itemVerticalAlignment = Alignment.CenterVertically) {
                for (id in corner) Corner(id, model, state, t, fit) { press(id) }
            }
        }
        if (fit.lay != Lay.SIDE && model.building == null) Tabs(
            tabs, fit, lyrics, state,
            Modifier.align(Alignment.BottomStart).sheetFades().then(if (fit.lay == Lay.FLAT) Modifier.offset(x = fit.art - fit.w * 0.02f).size(fit.w - fit.art - fit.by(24f, 5 * fit.vw, 120f) + fit.w * 0.02f, fit.foot + if (fit.low) 48.dp else 74.dp) else Modifier.fillMaxWidth()), press,
        ) { scope.launch { onPull() } }
    }
}

/** What a finger swiping the cover's place moves. */
private class Swipe {
    val cover = Animatable(0f)
    val drawn = Animatable(0f)

    /** The song's name after a skip, from 1 (the right) or -1 (the left) to 0. */
    val name = Animatable(0f)
    var came = 0

    /** Which way the visualizers go round. */
    var turn by mutableIntStateOf(1)

    /** The song tried for a playlist, on its way to be added (1) or skipped (-1): the cover and the play button follow it. */
    val pick = Animatable(0f)

    /** How far its cover is faded in. */
    val fresh = Animatable(1f)
    private var choosing = false

    suspend fun drag(b: SongBySong, by: Float) {
        if (choosing) return
        val to = pick.value + by
        // (where it can't go, it only gives a little)
        pick.snapTo(if (if (to > 0) b.can else b.canSkip) to.coerceIn(-1f, 1f) else (pick.value + by * 0.2f).coerceIn(-0.2f, 0.2f))
    }

    /** Let go of: past [far], or flicked that way, it's chosen. */
    suspend fun letGo(b: SongBySong, model: AppModel, far: Float, speed: Float, chosen: () -> Unit) {
        if (choosing) return
        val at = pick.value
        val to = sign(at).toInt()
        if (to != 0 && (if (to > 0) b.can else b.canSkip) && speed * to > -1f && (abs(at) > far || abs(at) > 0.15f && speed * to > 2.5f)) {
            chosen()
            choose(b, model, to)
        } else pick.animateTo(0f, tween(260))
    }

    suspend fun choose(b: SongBySong, model: AppModel, to: Int) {
        if (choosing || !(if (to > 0) b.can else b.canSkip)) return
        choosing = true
        try {
            val was = b.now
            pick.animateTo(to.toFloat(), tween(240, easing = CubicBezierEasing(0.2f, 0.8f, 0.2f, 1f)))
            if (to > 0) b.add() else b.next()
            snapshotFlow { b.busy }.first { !it }
            if (b.now?.key == was?.key) return pick.animateTo(0f, tween(260)).let {}
            model.player.state.first { it.track?.key == b.now?.key }
            fresh.snapTo(0f)
            pick.snapTo(0f)
        } finally {
            choosing = false
        }
        fresh.animateTo(1f, tween(320))
    }

    /** The song skipped last is back, from the side it went to. */
    suspend fun undo(b: SongBySong, model: AppModel) {
        if (choosing || !b.canUndo) return
        choosing = true
        try {
            b.undo()
            model.player.state.first { it.track?.key == b.now?.key }
            fresh.snapTo(1f)
            pick.snapTo(-1f)
            pick.animateTo(0f, tween(320, easing = CubicBezierEasing(0.2f, 0.8f, 0.2f, 1f)))
        } finally {
            choosing = false
        }
    }
}

private fun <T> fold(after: Int = 0) = tween<T>(650, after, CubicBezierEasing(0.4f, 0f, 0.2f, 1f))

/**
 * The cover, or the open space a visualizer draws in. Swiped sideways the next song's cover comes in
 * beside it, or the next visualizer. Held, the cover becomes a visualizer, and a visualizer shows the list of them.
 */
@Composable
private fun CoverPlace(model: AppModel, state: PlayerState, t: Track, tone: PlayerTone, fit: Fit, visual: Visual?, modifier: Modifier, swipe: Swipe, onList: () -> Unit, over: @Composable () -> Unit) {
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val q = state.queue
    val next = q.next()?.current?.takeIf { it.id != q.current?.id }
    val before = q.previous().current?.takeIf { it.id != q.current?.id }
    val now by rememberUpdatedState(Triple(before, next, visual))
    val holding by rememberUpdatedState { if (visual == null && state.cast == null && !model.lyricsOn) model.show(model.lastVisual) else onList() }
    var slides by remember { mutableStateOf(false) }
    val at = swipe.cover
    val build by rememberUpdatedState(model.building.takeIf { visual == null })
    val ease = CubicBezierEasing(0.2f, 0.8f, 0.2f, 1f)
    LaunchedEffect(q.current?.id) {
        val from = swipe.came
        swipe.came = 0
        if (from != 0) swipe.name.snapTo(from.toFloat())
        at.snapTo(0f)
        if (from != 0) swipe.name.animateTo(0f, tween(280, easing = ease)) else swipe.name.snapTo(0f)
    }
    // Between one cover and the next, where they don't reach the screen's edges.
    val gap = with(LocalDensity.current) { if (fit.tall) 0f else 24.dp.toPx() }
    Box(
        modifier.then(if (gap > 0) Modifier.drawWithContent { if (at.value == 0f) drawContent() else clipRect(-gap, -size.height, size.width + gap, size.height * 2) { this@drawWithContent.drawContent() } } else Modifier).semantics { onLongClick(if (visual == null) "Show a visualizer" else "Pick a visualizer") { holding(); true } }.pointerInput(Unit) {
            detectTapGestures(onLongPress = {
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                holding()
            })
        }.pointerInput(Unit) {
            var moved = 0f
            var began = 0L
            val speeds = VelocityTracker()
            detectHorizontalDragGestures(
                onDragStart = {
                    moved = 0f
                    began = SystemClock.uptimeMillis()
                    slides = build == null
                    speeds.resetTracking()
                },
                onDragCancel = {
                    scope.launch { build?.let { swipe.letGo(it, model, 2f, 0f) {} } }
                    scope.launch { swipe.drawn.animateTo(0f, tween(260)) }
                    scope.launch { at.animateTo(0f, tween(260)); slides = false }
                },
                onDragEnd = {
                    build?.let { b ->
                        scope.launch { swipe.letGo(b, model, 0.3f, speeds.calculateVelocity().x / size.width) { haptic.performHapticFeedback(HapticFeedbackType.ContextClick) } }
                        return@detectHorizontalDragGestures
                    }
                    val (back, on, drawn) = now
                    val fast = abs(moved) / (SystemClock.uptimeMillis() - began).coerceAtLeast(1) > 0.5f * density && abs(moved) > 40.dp.toPx()
                    val far = abs(moved) > size.width * 0.3f || fast
                    scope.launch {
                        if (drawn != null) {
                            if (abs(moved) > 50.dp.toPx() || fast) {
                                swipe.turn = if (moved < 0) 1 else -1
                                model.show(drawn.step(swipe.turn))
                            }
                            swipe.drawn.animateTo(0f, tween(260, easing = ease))
                        } else if (far && (if (moved < 0) on else back) != null) {
                            haptic.performHapticFeedback(HapticFeedbackType.ContextClick)
                            swipe.came = if (moved < 0) 1 else -1
                            at.animateTo(sign(moved) * (size.width + gap), tween(260, easing = ease))
                            if (moved < 0) model.player.next() else model.player.back()
                        } else at.animateTo(0f, tween(260))
                        slides = false
                    }
                },
            ) { c, by ->
                c.consume()
                moved += by
                build?.let { b ->
                    speeds.addPosition(c.uptimeMillis, c.position)
                    scope.launch { swipe.drag(b, by / size.width) }
                    return@detectHorizontalDragGestures
                }
                val (back, on, drawn) = now
                val some = drawn == null && (if (moved < 0) on else back) != null
                scope.launch { if (drawn != null) swipe.drawn.snapTo(moved) else at.snapTo(if (some) moved.coerceIn(-size.width.toFloat(), size.width.toFloat()) else moved * 0.25f) }
            }
        },
    ) {
        if (visual == null) {
            if (slides || at.value != 0f) {
                before?.let { Picture(it.track, tone, fit, model.lyricsOn, Modifier.graphicsLayer { translationX = at.value - size.width - gap }) }
                next?.let { Picture(it.track, tone, fit, model.lyricsOn, Modifier.graphicsLayer { translationX = at.value + size.width + gap }) }
            } else next?.let { AsyncImage(Cover(it.track.thumb, 1200), null, Modifier.size(1.dp).graphicsLayer { alpha = 0f }) }
            Picture(t, tone, fit, model.lyricsOn, Modifier.graphicsLayer {
                // (beside the controls it fades out on its way under them)
                translationX = at.value + swipe.pick.value * size.width * if (fit.tall) 1.15f else 0.6f
                rotationZ = swipe.pick.value * 9
                transformOrigin = TransformOrigin(0.5f, 1.3f)
                alpha = swipe.fresh.value * if (fit.tall) 1f else 1 - abs(swipe.pick.value) * 0.9f
            })
        }
        over()
        if (model.building != null) for (to in listOf(-1, 1)) Row(
            Modifier.align(if (to > 0) Alignment.CenterStart else Alignment.CenterEnd).padding(horizontal = 26.dp).graphicsLayer {
                alpha = ((swipe.pick.value * to - 0.06f) / 0.2f).coerceIn(0f, 1f)
                scaleX = 0.8f + 0.2f * alpha
                scaleY = scaleX
            }.clip(CircleShape).background(if (to > 0) Color.White else Color(0xFF1A1A1C)).padding(start = 16.dp, end = 22.dp, top = 12.dp, bottom = 12.dp).clearAndSetSemantics {},
            Arrangement.spacedBy(8.dp), Alignment.CenterVertically,
        ) {
            val ink = if (to > 0) Color(0xFF151515) else Color.White
            Icon(if (to > 0) Icons.Plus else Icons.Close, null, Modifier.size(24.dp), ink)
            Words(if (to > 0) "Add" else "Skip", size = 18f, weight = 700, color = ink, lines = 1)
        }
    }
}

/** A cover, fading into the colour towards the controls. */
@Composable
private fun Picture(t: Track, tone: PlayerTone, fit: Fit, lyrics: Boolean, modifier: Modifier) {
    val card = RoundedCornerShape(14.dp)
    val shape = if (fit.lay == Lay.SIDE) modifier.shadow(28.dp, card).clip(card) else modifier.graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }.drawWithContent {
        drawContent()
        drawRect(
            if (fit.tall) Brush.verticalGradient((if (lyrics) 1 - 72.dp.toPx() / size.height.coerceAtLeast(1f) else 0.66f).coerceIn(0f, 1f) to Color.Black, 1f to Color.Transparent)
            else Brush.horizontalGradient((if (!lyrics) 0.58f else if (fit.low) 0.88f else 0.8f) to Color.Black, 1f to Color.Transparent),
            blendMode = BlendMode.DstIn,
        )
    }
    Box(shape.fillMaxSize().background(tone.at(0.2f)), Alignment.Center) {
        Icon(Icons.Tracks, null, Modifier.fillMaxSize(0.26f), Color.White.copy(alpha = 0.35f))
        val from = if (fit.tall) Alignment.TopCenter else Alignment.Center
        // (the small one until the big one is there)
        if (t.thumb.isNotEmpty()) for (size in listOf(200, 1200)) AsyncImage(Cover(t.thumb, size), null, Modifier.fillMaxSize(), alignment = from, contentScale = ContentScale.Crop)
    }
}

/** The song's name, its artist, and the row of buttons under them. */
@Composable
private fun Named(model: AppModel, state: PlayerState, t: Track, fit: Fit, tone: PlayerTone, drawn: Boolean, swipe: Swipe, press: (String) -> Unit) {
    val half = with(LocalDensity.current) { fit.w.toPx() } / 2
    val moves = Modifier.graphicsLayer {
        // (after a skip the new one slides in from the side it came from)
        translationX = swipe.cover.value * 0.35f + swipe.name.value * 40.dp.toPx() + swipe.pick.value * half * 0.5f
        alpha = ((1 - abs(swipe.cover.value) / half) * (1 - abs(swipe.name.value)) * (1 - abs(swipe.pick.value)) * swipe.fresh.value).coerceIn(0f, 1f)
    }
    Column {
        val size = if (fit.low) 26f else if (fit.tall) (6 * fit.vw).coerceIn(28f, 80f) else (3.4f * fit.vw).coerceIn(30f, 72f)
        val small = if (fit.low) 15f else if (fit.tall) (3 * fit.vw).coerceIn(17f, 38f) else (1.5f * fit.vw).coerceIn(17f, 28f)
        Words(t.title, moves.flies("title", size = size), size = size, weight = 700, color = Color.White, lines = if (fit.low || fit.lay == Lay.SIDE) 1 else 2, line = 1.14f, spacing = -0.01f * size, style = TextStyle(shadow = Shadow(Color.Black.copy(alpha = if (drawn) 0.66f else 0.4f), Offset(0f, 4f), 36f)))
        Row(Modifier.padding(top = if (fit.low) 2.dp else (small * 0.3f).dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) { Words(t.artist, moves.flies("artist", size = small), small, color = Color.White.copy(alpha = 0.75f), lines = 1) }
            // Building a playlist, the songs in it so far: they stay when this one is swiped.
            model.building?.let { Kept(it, if (fit.low) 24.dp else 30.dp, Modifier.sheetFades().widthIn(max = (fit.w * if (fit.tall) 0.47f else 0.23f).coerceAtMost(280.dp))) }
        }
    }
    Box(Modifier.height(fit.gap))
    val row = model.spots("row")
    Row(Modifier.flies("actions", "title"), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = if (fit.lay == Lay.SIDE) Alignment.CenterVertically else Alignment.Top) {
        FlowRow(Modifier.weight(1f), Arrangement.spacedBy(10.dp), Arrangement.spacedBy(10.dp), itemVerticalAlignment = Alignment.CenterVertically) {
            for (id in row) SpotButton(id, model, state, t, fit, tone) { press(id) }
            if (state.sleeping) Pod(fit, tone, false, "Sleep timer", Modifier.padding(start = 13.dp, end = 16.dp), { press("sleep") }) {
                Icon(Icons.Moon, null, Modifier.size(20.dp), Color.White)
                Words(sleepWords(state), size = fit.pillText, weight = 600, color = Color.White, lines = 1, style = TextStyle(fontFeatureSettings = "tnum"))
            }
        }
        Chip(Icons.MoreV, "More options", fit, tone) { press("more") }
    }
}

private val iconSize = 20.dp

private fun back(tone: PlayerTone, on: Boolean) = if (tone.dark) Color.White.copy(alpha = if (on) 0.22f else 0.09f) else if (on) Color.White.copy(alpha = 0.2f) else Color.Black.copy(alpha = 0.28f)

@Composable
private fun Chip(icon: ImageVector, label: String, fit: Fit, tone: PlayerTone, on: Boolean = false, onClick: () -> Unit) = IconBtn(icon, label, size = fit.pill, of = iconSize, tint = Color.White, back = back(tone, on), onClick = onClick)

@Composable
private fun Pod(fit: Fit, tone: PlayerTone, on: Boolean, label: String, pad: Modifier, onClick: (() -> Unit)?, onHold: (() -> Unit)? = null, content: @Composable () -> Unit) = Row(
    Modifier.height(fit.pill).clip(CircleShape).background(back(tone, on)).then(if (onClick != null) Modifier.combinedClickable(onClickLabel = label, onLongClick = onHold, onClick = onClick) else Modifier).then(pad), Arrangement.spacedBy(8.dp), Alignment.CenterVertically,
) { content() }

/** A button in the row beside the song's name. */
@Composable
private fun SpotButton(id: String, model: AppModel, state: PlayerState, t: Track, fit: Fit, tone: PlayerTone, onClick: () -> Unit) {
    when (id) {
        "like" -> {
            val ratings by model.ratings.collectAsState()
            val rating = ratings[t.key] ?: t.rating
            val liked = rating >= 9
            val like = { model.rate(t, if (liked) 0 else 10) }
            if (model.stars) Pod(fit, tone, false, "Rating", Modifier.padding(horizontal = 10.dp), null) { Stars(rating, 28.dp, 20.dp) { model.rate(t, it) } }
            else if (fit.tall && fit.w <= 560.dp) Chip(if (liked) Icons.HeartFull else Icons.Heart, if (liked) "Unlike" else "Like", fit, tone, onClick = like)
            else Pod(fit, tone, false, if (liked) "Unlike" else "Like", Modifier.padding(start = 14.dp, end = 18.dp), like) {
                Icon(if (liked) Icons.HeartFull else Icons.Heart, null, Modifier.size(iconSize), Color.White)
                Words(if (liked) "Liked" else "Like", size = fit.pillText, weight = 600, color = Color.White, lines = 1)
            }
        }
        "format" -> FormatPill(model, state, t, fit, tone)
        "cast" -> state.cast?.let { c ->
            Pod(fit, tone, true, "Playing on ${c.name}", Modifier.padding(start = 14.dp, end = 18.dp), onClick, model::castHome) {
                Icon(Icons.Cast, null, Modifier.size(iconSize), Color.White)
                Words(c.name, Modifier.widthIn(max = 160.dp), fit.pillText, 600, Color.White, 1)
            }
        } ?: Chip(Icons.Cast, "Play on another player", fit, tone, onClick = onClick)
        else -> Chip(spotIcon(id), spotTitle(id), fit, tone, lit(id, model, state), onClick)
    }
}

@Composable
private fun FormatPill(model: AppModel, state: PlayerState, t: Track, fit: Fit, tone: PlayerTone) {
    val text = format(t, state)
    val why = state.conversion
    if (text.isNotEmpty()) Pod(fit, tone, false, "Signal path", Modifier.padding(horizontal = 14.dp), { model.pathOpen = true }) {
        Words(text, size = if (fit.tall) (1.6f * fit.vw).coerceIn(12f, 16f) else (0.85f * fit.vw).coerceIn(12f, 14f), weight = 600, color = if (why == null && t.hires) Color(0xFFCFE0FF) else Color.White.copy(alpha = 0.85f), lines = 1)
    }
}

private fun lit(id: String, model: AppModel, state: PlayerState) = when (id) {
    "dj" -> state.dj.mode != null
    "lyrics" -> model.lyricsOn
    "cast" -> state.cast != null
    else -> false
}

/** A button in the top right corner: lit like shuffle and repeat while it's on. */
@Composable
private fun Corner(id: String, model: AppModel, state: PlayerState, t: Track, fit: Fit, onClick: () -> Unit) = when (id) {
    "format" -> FormatPill(model, state, t, fit, PlayerTone(Hue(0f, 0f), 1f))
    "like" -> if (model.stars) SpotButton(id, model, state, t, fit, PlayerTone(Hue(0f, 0f), 1f), onClick) else LikeButton(model, t, 44.dp, 22.dp, faint, Color.White)
    else -> Lit(spotIcon(id), spotTitle(id), lit(id, model, state), 44.dp, 22.dp, onClick, if (id == "cast" && state.cast != null) model::castHome else null)
}

/** Quieter white when it's off; white with a dot under it when it's on. */
@Composable
private fun Lit(icon: ImageVector, label: String, on: Boolean, size: Dp, of: Dp, onClick: () -> Unit, onHold: (() -> Unit)? = null) = Box(contentAlignment = Alignment.BottomCenter) {
    IconBtn(icon, label, size = size, of = of, tint = if (on) Color.White else faint, onHold = onHold, onClick = onClick)
    if (on) Box(Modifier.padding(bottom = size * 0.06f).size(4.dp).clip(CircleShape).background(Color.White))
}

/** How far the song is: a thick line whose played part swells with the music, and the times under it. */
@Composable
private fun Progress(model: AppModel, state: PlayerState, t: Track, fit: Fit, tone: PlayerTone, press: (String) -> Unit) = Column(Modifier.flies("progress", "play"), Arrangement.spacedBy(8.dp)) {
    val at = position(model, state)
    var dragged by remember { mutableStateOf<Long?>(null) }
    Seek(model, state, at, if (fit.low) 28.dp else fit.by(36f, 3.6f * fit.vh, 54f), onDrag = { dragged = it }) { Hill(model, state, it, tone) }
    val size = if (fit.low) 12f else if (fit.tall) (1.7f * fit.vw).coerceIn(12f, 18f) else (0.85f * fit.vw).coerceIn(12f, 15f)
    val figures = TextStyle(fontFeatureSettings = "tnum")
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
        Words(time(dragged ?: at), Modifier.weight(1f), size, color = Color.White.copy(alpha = 0.7f), lines = 1, style = figures)
        if ("format" in model.look.spots("bar") && format(t).isNotEmpty()) Words(format(t, state), Modifier.clip(CircleShape).background(back(tone, false)).clickable(onClickLabel = "Signal path") { model.pathOpen = true }.padding(horizontal = 10.dp, vertical = 2.dp), size, 600, Color.White.copy(alpha = 0.85f), 1)
        Words(time(model.player.durationMs.takeIf { it > 0 } ?: t.durationMs), Modifier.weight(1f), size, color = Color.White.copy(alpha = 0.7f), lines = 1, align = androidx.compose.ui.text.style.TextAlign.End, style = figures)
    }
}

/** Previous, a big play button and next in the middle; shuffle and repeat quieter at the ends. */
@Composable
private fun Buttons(model: AppModel, state: PlayerState, fit: Fit, tone: PlayerTone) = Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
    val size = if (fit.low) 40.dp else if (fit.tall) fit.by(44f, 6.5f * fit.vw, 84f) else fit.by(42f, 3.2f * fit.vw, 60f)
    val of = if (fit.tall) fit.by(22f, 3.2f * fit.vw, 40f) else fit.by(22f, 1.7f * fit.vw, 32f)
    val round = if (fit.low) 56.dp else if (fit.tall) fit.by(72f, 11 * fit.vw, 136f) else fit.by(68f, 5.6f * fit.vw, 104f)
    val gap = if (fit.tall) fit.by(24f, 6 * fit.vw, 72f) else fit.by(22f, 3 * fit.vw, 56f)
    val q = state.queue
    Box(Modifier.flies("shuffle", "play")) { Lit(Icons.Shuffle, if (q.shuffled) "Shuffle is on" else "Shuffle is off", q.shuffled, size, of, model.player::toggleShuffle) }
    Row(horizontalArrangement = Arrangement.spacedBy(gap), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.flies("prev", "play")) { Skip(model, -1, size, of = of, tint = Color.White, solid = true) }
        Box(Modifier.flies("play").shadow(10.dp, CircleShape)) {
            PlayRound(state, round, if (fit.tall) fit.by(26f, 3.8f * fit.vw, 46f) else fit.by(24f, 2 * fit.vw, 38f), back = Color.hsl(tone.hue.h, tone.hue.s * 0.7f, 0.92f), front = tone.hue.at(0.28f), onClick = model.player::toggle)
        }
        Box(Modifier.flies("next", "play")) { Skip(model, 1, size, enabled = q.next() != null, of = of, tint = Color.White, solid = true) }
    }
    Box(Modifier.flies("repeat", "play")) { Lit(if (q.repeat == Repeat.ONE) Icons.RepeatOne else Icons.Repeat, repeatName(q.repeat), q.repeat != Repeat.OFF, size, of, model.player::cycleRepeat) }
}

/**
 * The same while a playlist is built song by song: the songs in it so far, and the play button on a track.
 * It's slid to the right to add the song or to the left to skip it, and the cover goes along ([Swipe.pick]).
 */
@Composable
private fun BuildButtons(b: SongBySong, model: AppModel, state: PlayerState, fit: Fit, tone: PlayerTone, swipe: Swipe) = Box(Modifier.fillMaxWidth(), Alignment.Center) {
    val scope = rememberCoroutineScope()
    val round = if (fit.low) 48.dp else if (fit.tall) fit.by(64f, 11 * fit.vw, 110f) else fit.by(62f, 5.6f * fit.vw, 96f)
    Column(Modifier.widthIn(max = 440.dp).fillMaxWidth()) {
        PickTrack(b, model, state, tone, swipe, round, Modifier.fillMaxWidth())
        // (their names; where there's no room, only the signs)
        if (!fit.low) Box(Modifier.fillMaxWidth().sheetFades(), Alignment.Center) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp).clearAndSetSemantics {}, Arrangement.SpaceBetween) {
                for (name in listOf(b.skips, "Add")) Box(Modifier.width(round), Alignment.Center) {
                    Words(name, Modifier.wrapContentWidth(unbounded = true), 13f, 600, Color.White.copy(alpha = 0.8f), 1)
                }
            }
            // (taller than the names, without moving what's above when it comes)
            if (b.hasSkipped) UndoSkip(b, Modifier.matchParentSize().wrapContentSize(unbounded = true).offset(y = 6.dp)) { scope.launch { swipe.undo(b, model) } }
        }
    }
}

/**
 * Brings back the song skipped last: under the play button, or only its sign at the top where there's no room there.
 * (It's gone once none are left, so the cover's way back can't be moved from in here.)
 */
@Composable
private fun UndoSkip(b: SongBySong, modifier: Modifier = Modifier, sign: Boolean = false, onClick: () -> Unit) {
    val ink = Color.White.copy(alpha = 0.85f)
    Row(
        modifier.clip(CircleShape).background(if (sign) onCover else Color.White.copy(alpha = 0.12f))
            .clickable(b.canUndo, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = "Undo skip" }
            .then(if (sign) Modifier.padding(9.dp) else Modifier.padding(start = 11.dp, end = 14.dp, top = 7.dp, bottom = 7.dp)),
        Arrangement.spacedBy(6.dp), Alignment.CenterVertically,
    ) {
        Icon(Icons.Undo, null, Modifier.size(if (sign) 18.dp else 15.dp), ink)
        if (!sign) Words("Undo skip", Modifier.clearAndSetSemantics {}, 13f, 600, ink, 1)
    }
}

/**
 * Building a playlist, at the top left over the cover: which one it is, with its cover ([t]'s while the title
 * below is folded away), and End. [end] is kept free beside them.
 */
@Composable
private fun BuildTop(b: SongBySong, model: AppModel, swipe: Swipe, t: Track, tucked: Boolean, fit: Fit, end: Dp) {
    val scope = rememberCoroutineScope()
    val dark = TextStyle(shadow = Shadow(Color.Black.copy(alpha = 0.8f), Offset(0f, 2f), 14f))
    val side = if (fit.tall) fit.w * 0.07f else 24.dp
    Row(
        Modifier.sheetFades(true).padding(start = side, top = fit.top + if (fit.w <= 760.dp) 10.dp else 18.dp).width(if (fit.tall) fit.w - side * 2 else fit.art - side * 2).padding(end = end),
        Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
    ) {
        Crossfade(tucked, Modifier.weight(1f), tween(400), label = "names") { song ->
            // (or why there's no song to add or skip)
            val about = b.says.ifEmpty { if (song) t.artist else b.what }
            Row(if (song) Modifier else Modifier.clearAndSetSemantics { contentDescription = "$about ${b.title}" }, Arrangement.spacedBy(11.dp), Alignment.CenterVertically) {
                CoverImage(if (song) t.thumb else b.cover, 200, Modifier.size(42.dp), 8.dp, if (song) Icons.Tracks else Icons.Playlist)
                Column {
                    Words(if (song) t.title else b.title, size = 15.5f, weight = 600, color = Color.White, lines = 1, line = 1.35f, style = dark)
                    Words(about, size = 12.5f, color = Color.White.copy(alpha = 0.85f), lines = 2, line = 1.35f, style = dark)
                }
            }
        }
        if (fit.low && b.hasSkipped) UndoSkip(b, sign = true) { scope.launch { swipe.undo(b, model) } }
        Words("End", Modifier.clip(CircleShape).background(onCover).clickable(role = Role.Button, onClick = b::finish).padding(horizontal = 18.dp, vertical = 9.dp), 14f, 650, Color.White, 1)
    }
}

/** Behind what's over the cover, to stay readable on any. */
private val onCover = Color.Black.copy(alpha = 0.5f)

@Composable
private fun PickTrack(b: SongBySong, model: AppModel, state: PlayerState, tone: PlayerTone, swipe: Swipe, round: Dp, modifier: Modifier) {
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val rim = 6.dp
    var width by remember { mutableIntStateOf(0) }
    val travel = ((width - with(LocalDensity.current) { (round + rim * 2).toPx() }) / 2).coerceAtLeast(1f)
    Box(
        modifier.height(round + rim * 2).onSizeChanged { width = it.width }.draggable(rememberDraggableState { by -> scope.launch { swipe.drag(b, by / travel) } }, Orientation.Horizontal, onDragStopped = { speed ->
            scope.launch { swipe.letGo(b, model, 0.5f, speed / travel) { haptic.performHapticFeedback(HapticFeedbackType.ContextClick) } }
        }),
        Alignment.Center,
    ) {
        // (the play button slides onto them: the one it's on its way to grows, the other fades)
        val side: @Composable (Int, Boolean, ImageVector, String) -> Unit = { to, can, icon, label ->
            Box(
                Modifier.align(if (to < 0) Alignment.CenterStart else Alignment.CenterEnd).padding(horizontal = rim).size(round).sheetFades().graphicsLayer {
                    val p = swipe.pick.value * to
                    alpha = if (can) (1 + p * 1.5f).coerceIn(0.15f, 1f) else 0.45f
                    scaleX = 1 + 0.12f * p.coerceIn(0f, 1f)
                    scaleY = scaleX
                }.clip(CircleShape).background(if (to < 0) Color.White.copy(alpha = 0.12f) else Color.White)
                    .clickable(can, onClickLabel = label, role = Role.Button) { scope.launch { swipe.choose(b, model, to) } }
                    .semantics { contentDescription = label },
                Alignment.Center,
            ) { Icon(icon, null, Modifier.size(round * 0.42f), if (to < 0) Color.White else Color(0xFF151515)) }
        }
        side(-1, b.canSkip, if (b.problem.isEmpty()) Icons.Close else Icons.Repeat, b.skips)
        side(1, b.can, Icons.Plus, "Add")
        Box(Modifier.offset { IntOffset((swipe.pick.value.coerceIn(-1f, 1f) * travel).toInt(), 0) }.flies("play").shadow(10.dp, CircleShape)) {
            PlayRound(state, round, round * 0.36f, back = Color.hsl(tone.hue.h, tone.hue.s * 0.7f, 0.92f), front = tone.hue.at(0.28f), onClick = model.player::toggle)
        }
    }
}

/** The covers of the songs in the playlist so far, the last ones where they don't all fit, and an empty place for the next. */
@Composable
private fun Kept(b: SongBySong, size: Dp, modifier: Modifier) = BoxWithConstraints(modifier.semantics { contentDescription = b.count }) {
    val gap = 6.dp
    val round = 7.dp
    val fits = ((maxWidth + gap) / (size + gap)).toInt() - 1
    val shown = if (b.kept.size <= minOf(fits, 3)) b.kept else b.kept.takeLast((fits - 1).coerceIn(0, 3)) // (three at most)
    val tile = Modifier.size(size)
    Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
        if (shown.size < b.kept.size) Box(tile.clip(RoundedCornerShape(round)).background(Color.White.copy(alpha = 0.18f)), Alignment.Center) {
            Words("+${b.kept.size - shown.size}", size = if (b.kept.size > 99) 9.5f else 11.5f, weight = 650, color = Color.White, lines = 1)
        }
        for (t in shown) key(t.key) {
            val grown = remember { Animatable(0.5f) }
            LaunchedEffect(Unit) { grown.animateTo(1f, tween(320, easing = CubicBezierEasing(0.3f, 1.5f, 0.5f, 1f))) }
            CoverImage(t.thumb, 200, tile.graphicsLayer { scaleX = grown.value; scaleY = grown.value }, round)
        }
        Box(tile.clip(RoundedCornerShape(round)).drawBehind {
            val line = 1.2.dp.toPx()
            drawRoundRect(Color.White.copy(alpha = 0.6f), Offset(line / 2, line / 2), Size(this.size.width - line, this.size.height - line), CornerRadius(round.toPx()), Stroke(line, pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 3.dp.toPx()))))
        }, Alignment.Center) { Icon(Icons.Plus, null, Modifier.size(13.dp), Color.White.copy(alpha = 0.8f)) }
    }
}

/** Along the bottom: Up next, Lyrics and the others, under a small arrow that hints there's more below. */
@Composable
private fun Tabs(ids: List<String>, fit: Fit, lyrics: Boolean, state: PlayerState, modifier: Modifier, press: (String) -> Unit, onPull: () -> Unit) {
    val nudge by rememberInfiniteTransition(label = "arrow").animateFloat(0f, -3f, infiniteRepeatable(tween(1200), RepeatMode.Reverse), label = "arrow")
    val narrow = fit.w <= 760.dp
    // (by itself it's a button with room round it already, low enough to be clear of the play button)
    val foot = fit.foot + if (ids.isEmpty()) 0.dp else if (fit.low) 2.dp else if (narrow) 8.dp else fit.by(10f, 2 * fit.vh, 26f)
    Box(modifier.padding(bottom = foot), Alignment.BottomCenter) {
        if (ids.isEmpty()) IconBtn(Icons.Up, "Up next, lyrics, history and related songs", Modifier.graphicsLayer { translationY = nudge.dp.toPx() }, 44.dp, 18.dp, Color.White, onClick = onPull)
        else Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(Icons.Up, null, Modifier.graphicsLayer { translationY = nudge.dp.toPx() }.size(18.dp), Color.White.copy(alpha = 0.7f))
            val gap = if (fit.tall) fit.by(36f, 14 * fit.vw, 200f) else fit.by(28f, 9 * fit.vw - 50, 170f)
            Row(
                if (narrow) Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).widthIn(min = fit.w - 16.dp).padding(horizontal = 8.dp) else Modifier.wrapContentWidth(unbounded = true),
                if (narrow) Arrangement.SpaceEvenly else Arrangement.spacedBy(gap),
            ) {
                for (id in ids) {
                    val on = id == "lyrics" && lyrics || id == "dj" && state.dj.mode != null
                    Box(contentAlignment = Alignment.BottomCenter) {
                        Words(
                            tabTitle(id).uppercase(), Modifier.clip(RoundedCornerShape(10.dp)).clickable(remember { MutableInteractionSource() }, null) { press(id) }.padding(horizontal = 14.dp, vertical = if (fit.low) 6.dp else 10.dp),
                            if (fit.low) 12f else if (narrow) 12.5f else fit.pillText, 700, if (on) Color.White else faint, 1, spacing = if (narrow) 0.6f else 1f,
                        )
                        if (on) Box(Modifier.padding(bottom = 1.dp).size(4.dp).clip(CircleShape).background(Color.White))
                    }
                }
            }
        }
    }
}

/** The buttons placed there. (Building a playlist, the songs are found by that, so no Guest DJ.) */
private fun AppModel.spots(at: String) = look.spots(at).filter { it != "dj" || building == null }

/** The names of the player's buttons, and their icons. */
internal fun spotTitle(id: String): String = when (id) {
    "like" -> "Like or rating"
    "format" -> "Format"
    "playlist" -> "Add to playlist"
    "cast" -> "Play on another player"
    "dj" -> "Guest DJ"
    "related" -> "Related songs"
    else -> tabTitle(id)
}

internal fun tabTitle(id: String): String = when (id) {
    "history" -> "History"
    "queue" -> "Up next"
    "lyrics" -> "Lyrics"
    "related" -> "Related"
    else -> spotTitle(id)
}

internal fun spotIcon(id: String) = when (id) {
    "like" -> Icons.Heart
    "format" -> Icons.Tracks
    "playlist" -> Icons.PlaylistAdd
    "cast" -> Icons.Cast
    "dj" -> Icons.Dj
    "history" -> Icons.History
    "queue" -> Icons.Queue
    "lyrics" -> Icons.Lyrics
    else -> Icons.Related
}

/** The time left on the sleep timer: "12:30", or "End of song". */
@Composable
internal fun sleepWords(state: PlayerState): String {
    val at = state.sleepAt ?: return if (state.sleepAtEnd) "End of song" else ""
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(at) {
        while (true) {
            now = SystemClock.elapsedRealtime()
            delay(1000 - (now % 1000).coerceAtMost(900))
        }
    }
    return time((at - now).coerceAtLeast(0))
}

/** The ⋮ button's menu. */
@Composable
private fun MoreMenu(model: AppModel, state: PlayerState, t: Track, onClose: () -> Unit, press: (String) -> Unit) {
    val ratings by model.ratings.collectAsState()
    val rating = ratings[t.key] ?: t.rating
    val placed = model.spots("menu")
    val rate = "like" in placed && model.stars
    val timed = (rememberLyrics(model, t, model.lyricsOn) as? Sung.Words)?.l?.synced == true
    val items = buildList {
        for (id in placed) when (id) {
            "like" -> if (!model.stars) add(MenuItem(if (rating >= 9) Icons.HeartFull else Icons.Heart, if (rating >= 9) "Unlike" else "Like") { model.rate(t, if (rating >= 9) 0 else 10) })
            "format" -> {} // (it's with the signal path)
            else -> add(
                MenuItem(
                    spotIcon(id), spotTitle(id), stays = id == "dj", about = when (id) { "dj" -> state.dj.mode?.title ?: "Off"; "lyrics" -> if (model.lyricsOn) "On" else "Off"; "cast" -> state.cast?.let { "Playing on ${it.name}" }.orEmpty(); else -> "" },
                ) { press(id) },
            )
        }
        // (its tab isn't there then)
        if (model.building != null && "lyrics" !in placed) add(MenuItem(Icons.Lyrics, "Lyrics", about = if (model.lyricsOn) "On" else "Off") { press("lyrics") })
        if (isNotEmpty()) add(MenuLine)
        add(MenuItem(Icons.Related, "Play songs like this") { model.playLike(t) })
        add(MenuItem(Icons.Mix, "Find songs that mix well…") { model.findMixing(listOf(t)) })
        add(MenuItem(Icons.Playlist, "Build a playlist from this…") { model.buildFrom = t })
        add(MenuItem(Icons.Palette, "Background colour", stays = true) { press("color") })
        if (timed) add(MenuItem(Icons.Lyrics, "Lyrics timing", about = shiftWords(model.lyricShifts[t.key] ?: 0)) { model.showLyrics(true); model.timing = t.key })
        add(MenuItem(Icons.Moon, "Sleep timer", stays = true, about = if (!state.sleeping) "Off" else if (state.sleepAtEnd) "At the end of this song" else "Pauses in ${sleepWords(state)}") { press("sleep") })
        add(MenuItem(Icons.Equalizer, "Equalizer", about = if (model.player.sound.eq.on) "On" else "Off") { model.open(Page.Equalizer) })
        add(MenuItem(Icons.Pulse, "Signal path", about = format(t, state)) { model.pathOpen = true })
        add(MenuItem(Icons.Share, "Share") { model.share(t) })
        add(MenuLine)
        if (t.albumKey.isNotEmpty()) add(MenuItem(Icons.Album, "Go to album") { model.open(Page.AlbumPage(Album(t.albumKey, t.album, t.artist, t.artistKey, t.year, thumb = t.thumb))) })
        if (t.artistKey.isNotEmpty()) add(MenuItem(Icons.Artist, "Go to artist") { model.open(Page.ArtistPage(t.artistKey, t.artist)) })
    }
    Menu(t.title, t.artist, items, onClose, t.thumb, top = if (!rate) null else ({
        Row(Modifier.padding(horizontal = 6.dp), Arrangement.spacedBy(11.dp), Alignment.CenterVertically) {
            Icon(Icons.Heart, null, Modifier.size(17.dp), Colors.text2)
            Words("Rating", Modifier.weight(1f))
            Stars(rating) { model.rate(t, it) }
        }
    }))
}

@Composable
internal fun SleepMenu(model: AppModel, state: PlayerState, onClose: () -> Unit) {
    val times = listOf(15 to "15 minutes", 30 to "30 minutes", 45 to "45 minutes", 60 to "1 hour", 120 to "2 hours")
    Menu(
        if (!state.sleeping) "Sleep timer" else if (state.sleepAtEnd) "Sleep timer: at the end of this song" else "Sleep timer: ${sleepWords(state)} left", "",
        buildList {
            for ((m, name) in times) add(MenuItem(Icons.Blank, name) {
                model.player.sleep(m)
                model.say("The music will fade out and pause in $name.")
            })
            add(MenuItem(if (state.sleepAtEnd) Icons.Check else Icons.Blank, "End of this song") {
                model.player.sleepAtEnd()
                model.say("The music will stop at the end of this song.")
            })
            if (state.sleeping) {
                add(MenuLine)
                add(MenuItem(Icons.Close, "Turn off the sleep timer") {
                    model.player.sleep(null)
                    model.say("The sleep timer is off.")
                })
            }
        },
        onClose, state.track?.thumb.orEmpty(),
    )
}

private fun djIcon(m: DjMode) = when (m) {
    DjMode.TWIN -> Icons.Levels
    DjMode.BRIDGE -> Icons.Shuffle
    DjMode.ERA -> Icons.Clock
    DjMode.ARTIST -> Icons.Artist
    DjMode.FAVORITES -> Icons.Star
    DjMode.REDISCOVER -> Icons.History
}

/** Which DJ, and how often it plays. */
@Composable
internal fun DjMenu(model: AppModel, state: PlayerState, onClose: () -> Unit) {
    val (mode, every) = state.dj
    fun mark(on: Boolean) = if (on) Icons.Check else Icons.Blank
    Menu(
        "Guest DJ", "",
        buildList {
            add(MenuItem(mark(mode == null), "Off", alt = Icons.Close) { model.player.setDj(null) })
            for (m in DjMode.entries) add(MenuItem(mark(m == mode), m.title, about = m.about, alt = djIcon(m)) { model.player.setDj(m) })
            add(MenuLine)
            add(menuHead("How often"))
            for (n in 1..3) add(MenuItem(mark(n == every), if (n == 1) "After each of your songs" else "Every $n songs") { model.player.setDj(mode, n) })
        },
        onClose, state.track?.thumb.orEmpty(), own = model.look.popDj,
    )
}
