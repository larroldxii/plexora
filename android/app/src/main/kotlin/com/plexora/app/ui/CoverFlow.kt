package com.plexora.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.input.pointer.PointerEventPass
import android.graphics.Matrix
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.StartOffset
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventTimeoutCancellationException
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.plexora.app.AppModel
import com.plexora.app.Page
import com.plexora.core.Album
import com.plexora.core.Playlist
import com.plexora.core.Track
import java.text.Collator
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sign
import kotlin.math.sin
import kotlinx.coroutines.launch

/** A cover of Cover Flow: what a tap does, and the first lines of what's in it, for its back. */
internal class FlowItem(
    val key: String, val name: String, val about: String, val thumb: String, val round: Boolean, val icon: androidx.compose.ui.graphics.vector.ImageVector,
    val songs: () -> List<Track>, val lines: () -> List<Pair<String, String>>, val playing: (Track) -> Boolean, val play: (Boolean) -> Unit, val open: () -> Unit,
)

/** What Cover Flow shows: favourites, in the order they were picked, or all of them, A to Z. With no favourites yet, all of them. */
@Composable
internal fun flowItems(model: AppModel, l: HomeLook, all: List<Album>, lists: List<Playlist>): List<FlowItem> {
    val favs = model.favourites
    return remember(all, lists, favs, l.src, l.pick) {
        val order = Collator.getInstance()
        val fav = l.pick != "all"
        when (l.src) {
            "ar" -> all.groupBy { it.artist }.let { by ->
                (favs.ar.filter { it in by }.takeIf { fav && it.isNotEmpty() } ?: by.keys.sortedWith(order)).map { name ->
                    val mine = by.getValue(name)
                    val a = mine.firstOrNull { it.thumb.isNotEmpty() } ?: mine[0]
                    val songs = { if (a.artistKey.isEmpty()) mine.sortedBy { it.year }.flatMap { model.parts.library.albumTracks(it.key) } else model.parts.library.artistTracks(a.artistKey) }
                    FlowItem(
                        name, name, count(mine.size, "album"), a.thumb, true, Icons.Artist, songs, { mine.sortedByDescending { it.year }.map { (if (it.year > 0) "${it.year}" else "") to it.title } }, { it.artist == name || it.artistKey == a.artistKey },
                        { model.playFrom(it, read = songs) },
                    ) { model.open(if (a.artistKey.isNotEmpty()) Page.ArtistPage(a.artistKey, name) else Page.AlbumPage(a)) }
                }
            }
            "al" -> (favs.al.mapNotNull { k -> all.find { "plex:${it.key}" == k } }.takeIf { fav && it.isNotEmpty() } ?: all.sortedWith { a, b -> order.compare(a.artist, b.artist).takeIf { it != 0 } ?: order.compare(a.title, b.title) }).map { a ->
                val songs = { model.parts.library.albumTracks(a.key) }
                FlowItem(a.key, a.title, a.artist, a.thumb, false, Icons.Album, songs, { songs().mapIndexed { i, t -> "${if (t.track > 0) t.track else i + 1}" to t.title } }, { it.albumKey == a.key }, { model.playFrom(it, read = songs) }) { model.open(Page.AlbumPage(a)) }
            }
            else -> (favs.pl.mapNotNull { k -> lists.find { it.key == k } }.takeIf { fav && it.isNotEmpty() } ?: lists.sortedWith { a, b -> order.compare(a.title, b.title) }).map { p ->
                val songs = { model.parts.playlists.tracks(p.key) }
                FlowItem(p.key, p.title, count(p.songs, "song"), p.thumb, false, Icons.Playlist, songs, { songs().mapIndexed { i, t -> "${i + 1}" to t.title + if (t.artist.isEmpty()) "" else " · ${t.artist}" } }, { it.playlistItemId.isNotEmpty() && model.playedFrom == p.key }, {
                    model.playedFrom = p.key
                    model.playFrom(it, p.key, songs)
                }) { model.open(Page.PlaylistPage(p)) }
            }
        }.distinctBy { it.key }
    }
}

/**
 * Covers to flick through in 3D, the middle one facing you, with reflections (flowInit in ui/js/07-home-extras.js).
 * A tap on one at a side brings it to the middle; on the middle one it opens it, plays it, or turns it over.
 */
@Composable
internal fun CoverFlow(model: AppModel, items: List<FlowItem>, l: HomeLook, onName: (String) -> Unit, onMenu: () -> Unit) = BoxWithConstraints(Modifier.fillMaxWidth()) {
    val vw = LocalConfiguration.current.screenWidthDp.dp
    val cf = minOf(vw * 0.46f, 240.dp) * l.size
    val player by model.player.state.collectAsState()
    val playing = remember(items, player.track, model.playedFrom) { player.track?.let { t -> items.indexOfFirst { it.playing(t) } } ?: -1 }
    // It starts in the middle of the list each time Home is opened, and stays there as the list comes in, until it's
    // moved. Then it keeps its place, for Back and for scrolling down Home and up again.
    val here = remember(l.src, l.pick) { "${model.stop.n}/${l.src}/${l.pick}" }
    fun start() = (model.flowAt[here] ?: (items.size / 2)).coerceIn(0, items.lastIndex).toFloat()
    val pos = remember(here) { Animatable(start()) }
    LaunchedEffect(here, items.size) { if (here !in model.flowAt || pos.value > items.lastIndex) pos.snapTo(start()) }
    val at by remember(pos, items.size) { derivedStateOf { pos.value.roundToInt().coerceIn(0, items.lastIndex) } }
    LaunchedEffect(at, items) { onName(items[at.coerceIn(0, items.lastIndex)].name) }
    var turned by remember { mutableIntStateOf(-1) }
    val turn by animateFloatAsState(if (turned >= 0) 180f else 0f, tween(620, easing = CubicBezierEasing(0.3f, 0.75f, 0.25f, 1f)), label = "turn")
    var back by remember { mutableIntStateOf(0) }
    if (turned >= 0) back = turned
    val card = LocalTurnedCard.current
    DisposableEffect(card, turned >= 0) {
        if (turned >= 0) card.close = { turned = -1 }
        onDispose { card.close = null }
    }
    BackHandler(turned >= 0) { turned = -1 }
    var bump by remember { mutableIntStateOf(0) }
    val push = remember { Animatable(1f) }
    LaunchedEffect(bump) {
        if (bump == 0) return@LaunchedEffect
        push.animateTo(0.93f, tween(168))
        push.animateTo(1f, tween(252))
    }
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    fun goTo(to: Int) {
        val i = to.coerceIn(0, items.lastIndex)
        model.flowAt[here] = i
        scope.launch { pos.animateTo(i.toFloat(), tween(260 + (abs(i - pos.value) * 70).toInt().coerceAtMost(700), easing = CubicBezierEasing(0.33f, 1f, 0.68f, 1f))) }
    }
    fun middle(i: Int) = when (l.tap) {
        "menu" -> turned = if (turned == i) -1 else i
        "play" -> { items[i].play(false); bump++ }
        else -> items[i].open()
    }
    val tapped by rememberUpdatedState { i: Int -> if (i < 0) turned = -1 else if (i != at) { turned = -1; goTo(i) } else middle(i) }
    val held by rememberUpdatedState { haptic.performHapticFeedback(HapticFeedbackType.LongPress); onMenu() }
    val named = l.cap == "on"
    val high by animateDpAsState((cf * if (named) 1.45f else 1.22f).let { if (turned >= 0) maxOf(it, cf * 0.07f + 190.dp) else it }, tween(350), label = "room")
    val bg = Colors.bg
    Column {
        Box(
            Modifier.padding(top = 6.dp).fillMaxWidth().height(high).drawWithContent { clipRectX { this@drawWithContent.drawContent() } }.pointerInput(items, l.size) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    val w = cf.toPx()
                    val from = pos.value
                    val speed = VelocityTracker().apply { addPosition(down.uptimeMillis, down.position) }
                    var moved = false
                    var taken = false
                    var last = down.position
                    try {
                        withTimeout(520) {
                            while (true) {
                                val c = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: return@withTimeout
                                last = c.position
                                taken = c.isConsumed
                                if (taken || !c.pressed) return@withTimeout
                                val d = c.position - down.position
                                if (maxOf(abs(d.x), abs(d.y)) > viewConfiguration.touchSlop) {
                                    moved = true
                                    return@withTimeout
                                }
                            }
                        }
                    } catch (_: PointerEventTimeoutCancellationException) {
                        held()
                        // (nothing more until it's let go)
                        while (true) { val e = awaitPointerEvent(); e.changes.forEach { it.consume() }; if (e.changes.none { it.pressed }) break }
                        return@awaitEachGesture
                    }
                    if (taken) return@awaitEachGesture
                    if (!moved) {
                        if (last == down.position || (last - down.position).getDistance() < viewConfiguration.touchSlop) tapped(hit(last, pos.value, w, size.width.toFloat(), size.height.toFloat(), items.size))
                        return@awaitEachGesture
                    }
                    if (abs(last.y - down.position.y) > abs(last.x - down.position.x)) return@awaitEachGesture // (scrolling the page)
                    turned = -1
                    model.flowAt[here] = at
                    while (true) {
                        val c = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                        if (!c.pressed) break
                        speed.addPosition(c.uptimeMillis, c.position)
                        if (c.positionChanged()) c.consume()
                        val to = (from - (c.position.x - down.position.x) / (w * 0.32f)).coerceIn(-0.4f, items.size - 0.6f)
                        scope.launch { pos.snapTo(to) }
                    }
                    goTo((pos.value - speed.calculateVelocity().x / density / 1000 * 2.2f).roundToInt())
                }
            },
        ) {
            for (i in (at - 9).coerceAtLeast(0)..(at + 9).coerceAtMost(items.lastIndex)) key(items[i].key) {
                val x = items[i]
                Column(
                    Modifier.zIndex(1000f - abs(i - at) * 10).align(Alignment.TopCenter).semantics {
                        contentDescription = x.name
                        onClick { tapped(i); true }
                        onLongClick { held(); true }
                    }.requiredSize(cf, cf * 1.38f + 3.dp).drawWithContent {
                        val w = cf.toPx()
                        drawIntoCanvas { c ->
                            c.save()
                            c.nativeCanvas.concat(place(i - pos.value, w, size.height, if (i == back) turn else 0f, if (i == at) push.value else 1f))
                            if (i != back || turn < 90f) drawContent()
                            c.restore()
                        }
                    },
                ) {
                    val corner = if (x.round) cf else 4.dp
                    Box(Modifier.size(cf)) {
                        CoverImage(x.thumb, 600, Modifier.fillMaxSize(), corner, x.icon)
                        if (i == playing) PlayingMark(Modifier.align(Alignment.BottomEnd).padding(end = cf * 0.06f, bottom = cf * 0.06f), (cf * 0.15f).coerceIn(18.dp, 34.dp))
                    }
                    Spacer(Modifier.height(3.dp))
                    // Its reflection.
                    Box(
                        Modifier.size(cf, cf * 0.38f).graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen; clip = true }.drawWithContent {
                            drawContent()
                            drawRect(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.32f), Color.Transparent)), blendMode = BlendMode.DstIn)
                        },
                        Alignment.TopCenter,
                    ) { CoverImage(x.thumb, 600, Modifier.requiredSize(cf).offset(y = cf * 0.31f).graphicsLayer { scaleY = -1f }, corner, x.icon) }
                }
            }
            // It fades into the page at both sides, behind a turned card.
            Spacer(Modifier.zIndex(1500f).matchParentSize().drawBehind {
                val f = minOf(size.width * 0.12f, 110.dp.toPx())
                val stops = arrayOf(0f to bg, 0.5f to bg.copy(alpha = 0.58f), 1f to bg.copy(alpha = 0f))
                drawRect(Brush.horizontalGradient(*stops, startX = 0f, endX = f), size = size.copy(width = f))
                drawRect(Brush.horizontalGradient(*stops, startX = size.width, endX = size.width - f), Offset(size.width - f, 0f), size.copy(width = f))
            })
            if (turn > 90f && back <= items.lastIndex) FlowBack(items[back], l.glass, Modifier.zIndex(2000f).align(Alignment.TopCenter).padding(top = cf * 0.07f).graphicsLayer {
                rotationY = turn - 180
                cameraDistance = cf.toPx() * 3.4f / 72
                transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0.5f, 0f)
                scaleX = minOf(1.14f, (maxOf(size.width, 1f) + 8) / size.width.coerceAtLeast(1f)); scaleY = scaleX
            }.onGloballyPositioned { card.at = it }) { turned = -1 }
        }
        if (named) {
            val x = items[at.coerceIn(0, items.lastIndex)]
            val shadow = TextStyle(shadow = Shadow(Color.Black.copy(alpha = 0.85f), Offset(0f, 2f), 12f))
            Column(
                Modifier.fillMaxWidth().padding(horizontal = pageSide).liftedBy(cf * 0.38f - 14.dp).graphicsLayer { alpha = 1 - (turn / 90).coerceAtMost(1f) }.heightIn(min = if (l.sub) 42.dp else 24.dp), horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Words(x.name, size = 16f, weight = 700, lines = 1, align = TextAlign.Center, style = shadow)
                if (l.sub) Words(x.about, Modifier.padding(top = 1.dp), 13.5f, color = Colors.text2, lines = 1, align = TextAlign.Center, style = shadow)
            }
        }
    }
}

/** Over what's above it by so much, which it takes from its own room. */
private fun Modifier.liftedBy(by: Dp) = layout { m, c ->
    val up = by.roundToPx()
    val p = m.measure(c)
    layout(p.width, (p.height - up).coerceAtLeast(0)) { p.place(0, -up) }
}

/** Clipped at the sides only: a turned card may reach below. */
private fun androidx.compose.ui.graphics.drawscope.DrawScope.clipRectX(draw: () -> Unit) = drawIntoCanvas {
    it.save()
    it.clipRect(0f, -size.height, size.width, size.height * 3)
    draw()
    it.restore()
}

/** Where a cover [d] places from the middle goes: the middle one flat and forward, the rest turned and packed. For a cover [w] big, in a box as wide, [high] tall. */
private fun place(d: Float, w: Float, high: Float, turn: Float, push: Float): Matrix {
    val a = abs(d).coerceAtMost(1f)
    val x = if (abs(d) <= 1) d * w * 0.98f else sign(d) * (w * 0.98f + (abs(d) - 1) * w * 0.22f)
    val angle = Math.toRadians((-sign(d) * a * 68 + turn).toDouble()).toFloat()
    val s = (1 + 0.14f * (1 - a)) * push
    val far = w * 3.4f
    // The eye is before the middle of the stage, which is 1.45 covers high, at 40% of that; the covers start at 0.07.
    val eye = w * 1.45f * 0.4f
    val mid = w * 0.57f
    val m = Matrix().apply { setValues(floatArrayOf(s * cos(angle), 0f, x, 0f, s, mid - eye, s * sin(angle) / far, 0f, 1 + a * w * 0.42f / far)) }
    m.preTranslate(-w / 2, -w / 2)
    m.postTranslate(w / 2, eye)
    return m
}

/** Which cover is at [p], the ones in front first; -1 for none. */
private fun hit(p: Offset, pos: Float, w: Float, wide: Float, high: Float, n: Int): Int {
    val back = Matrix()
    for (i in (0 until n).filter { abs(it - pos) < 9.5f }.sortedBy { abs(it - pos) }) {
        if (!place(i - pos, w, high, 0f, 1f).invert(back)) continue
        val at = floatArrayOf(p.x - (wide - w) / 2, p.y)
        back.mapPoints(at)
        if (at[0] in 0f..w && at[1] in 0f..w) return i
    }
    return -1
}

/** Three bars that move, on the cover of what's playing. */
@Composable
private fun PlayingMark(modifier: Modifier, b: Dp) {
    val move = rememberInfiniteTransition(label = "playing")
    val bars = listOf(0, 350, 600).map { move.animateFloat(0.16f, 0.46f, infiniteRepeatable(tween(900, easing = FastOutSlowInEasing), RepeatMode.Reverse, StartOffset(it)), label = "bar") }
    Canvas(modifier.size(b).clip(CircleShape).background(Color.Black.copy(alpha = 0.62f))) {
        val w = size.width * 0.11f
        val gap = size.width * 0.08f
        bars.forEachIndexed { i, h ->
            val tall = size.height * h.value
            drawRoundRect(Color.White, Offset(size.width / 2 - w * 1.5f - gap + i * (w + gap), size.height * 0.73f - tall), androidx.compose.ui.geometry.Size(w, tall), androidx.compose.ui.geometry.CornerRadius(2.dp.toPx()))
        }
    }
}

/** The card that's turned over on Home, if one is: where it is, and what turns it back. */
internal class TurnedCard {
    var at: LayoutCoordinates? = null
    var close: (() -> Unit)? = null
}

internal val LocalTurnedCard = staticCompositionLocalOf { TurnedCard() }

/** A tap anywhere in here but on the turned card turns it back, and does nothing else. */
internal fun Modifier.turnsBack(card: TurnedCard): Modifier {
    var here: LayoutCoordinates? = null
    return onGloballyPositioned { here = it }.pointerInput(card) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            val close = card.close ?: return@awaitEachGesture
            val at = card.at?.takeIf { it.isAttached } ?: return@awaitEachGesture
            val p = at.localPositionOf(here ?: return@awaitEachGesture, down.position)
            if (p.x in 0f..at.size.width.toFloat() && p.y in 0f..at.size.height.toFloat()) return@awaitEachGesture
            while (true) {
                val c = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id } ?: break
                if ((c.position - down.position).getDistance() > viewConfiguration.touchSlop) break // (scrolling)
                if (!c.pressed) {
                    c.consume()
                    close()
                    break
                }
            }
        }
    }
}

/** The back of a cover that's turned over: its first songs (an artist's: albums), with Play and Shuffle. A tap on its picture opens it. */
@Composable
private fun FlowBack(x: FlowItem, glass: String, modifier: Modifier, onTurn: () -> Unit) {
    val vw = LocalConfiguration.current.screenWidthDp.dp
    val model by rememberUpdatedState(x)
    val lines by produceState<List<Pair<String, String>>?>(null, x.key) { value = runCatching { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { model.lines() } }.getOrDefault(emptyList()) }
    val shape = RoundedCornerShape(16.dp)
    val tint = if (glass == "color") coverColor(LocalContext.current, x.thumb).copy(alpha = 0.86f) else if (glass == "black") Color(0xF0060607) else Color(0xDB1A1A1E)
    Row(
        modifier.width(minOf(385.dp, (vw - 36.dp) / 1.14f)).height(176.dp).clip(shape).background(tint).background(Brush.verticalGradient(listOf(Color.White.copy(alpha = if (glass == "black") 0.045f else 0.1f), Color.White.copy(alpha = 0.01f))))
            .border(1.dp, Color.White.copy(alpha = if (glass == "black") 0.12f else 0.17f), shape).clickable(remember { MutableInteractionSource() }, null, onClickLabel = "Turn it back", onClick = onTurn).padding(9.dp),
        Arrangement.spacedBy(11.dp), Alignment.CenterVertically,
    ) {
        CoverImage(x.thumb, 300, Modifier.size(minOf(385.dp, (vw - 36.dp) / 1.14f) * 0.31f).clickable(onClickLabel = if (x.round) "Go to artist" else "Open") { onTurn(); x.open() }.semantics { contentDescription = "Open ${x.name}" }, if (x.round) 200.dp else 6.dp, x.icon)
        Column(Modifier.weight(1f).fillMaxHeight(), Arrangement.spacedBy(3.6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Words(x.name, Modifier.weight(1f, false), 13.4f, 700, Color.White, 1)
                Words(x.about, size = 9.6f, color = Color.White.copy(alpha = 0.72f), lines = 1)
            }
            Column(Modifier.weight(1f).clipToBounds()) {
                val shown = lines
                if (shown == null) repeat(3) { Box(Modifier.padding(vertical = 1.2.dp).fillMaxWidth().height(17.dp).clip(RoundedCornerShape(4.dp)).background(Color.White.copy(alpha = 0.06f))) }
                else if (shown.isEmpty()) Words("Nothing here yet.", size = 12f, color = Color.White.copy(alpha = 0.5f))
                else for ((n, t) in shown.take(4)) Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    Words(n, Modifier.widthIn(min = 16.dp), 12f, color = Color.White.copy(alpha = 0.6f), lines = 1, line = 1.75f, align = TextAlign.End)
                    Words(t, size = 12f, color = Color(0xFFECECEC), lines = 1, line = 1.75f)
                }
            }
            Row(Modifier.padding(bottom = 4.dp), Arrangement.spacedBy(6.dp)) {
                for ((shuffle, name) in listOf(false to "Play", true to "Shuffle")) {
                    val ink = if (shuffle) Color.White else Color.Black
                    Row(
                        Modifier.weight(1f).height(26.dp).clip(CircleShape).background(if (shuffle) Color.White.copy(alpha = 0.12f) else Color.White).clickable { onTurn(); x.play(shuffle) }, Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally), Alignment.CenterVertically,
                    ) {
                        Icon(if (shuffle) Icons.Shuffle else Icons.Play, null, Modifier.size(13.dp), ink)
                        Words(name, size = 11.4f, weight = 700, color = ink, lines = 1)
                    }
                }
            }
        }
    }
}
