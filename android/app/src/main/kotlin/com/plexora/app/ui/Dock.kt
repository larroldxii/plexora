package com.plexora.app.ui

import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.EaseOut
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.round
import com.plexora.app.AppModel
import com.plexora.app.Load
import com.plexora.app.player.PlayerState
import com.plexora.core.Look
import com.plexora.core.Lyrics
import com.plexora.core.Repeat
import com.plexora.core.Track
import com.plexora.core.with
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Where the song is, read a few times a second while this is shown. */
@Composable
internal fun position(model: AppModel, state: PlayerState): Long {
    var ms by remember { mutableLongStateOf(model.player.positionMs) }
    LaunchedEffect(state.queue.current?.id, state.playing) {
        while (true) {
            ms = model.player.positionMs
            delay(if (state.playing) 250 else 1000)
        }
    }
    return ms
}

internal val PlayerState.sleeping get() = sleepAt != null || sleepAtEnd

/** The time left on the sleep timer, short: "12m", "40s", or "End" for the end of the song. */
@Composable
internal fun sleepLeft(state: PlayerState): String {
    val at = state.sleepAt ?: return if (state.sleepAtEnd) "End" else ""
    var now by remember { mutableLongStateOf(android.os.SystemClock.elapsedRealtime()) }
    LaunchedEffect(at) {
        while (true) {
            now = android.os.SystemClock.elapsedRealtime()
            delay(1000)
        }
    }
    val s = ((at - now + 999) / 1000).coerceAtLeast(0)
    return if (s > 60) "${(s + 59) / 60}m" else "${s}s"
}

/** The round play button, or the plain one like Next (see [Look.playBtn]). */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun PlayRound(state: PlayerState, size: Dp, icon: Dp, plain: Boolean = false, onHold: (() -> Unit)? = null, back: Color = Colors.text, front: Color = Colors.onText, onClick: () -> Unit) {
    val haptic = LocalHapticFeedback.current
    val ink = if (plain) Colors.text2 else front
    Box(
        Modifier.size(size).clip(CircleShape).background(if (plain) Color.Transparent else back).combinedClickable(
            role = Role.Button, onLongClickLabel = if (onHold != null) "Put the player away" else null,
            onLongClick = onHold?.let { { haptic.performHapticFeedback(HapticFeedbackType.LongPress); it() } }, onClick = onClick,
        ),
        Alignment.Center,
    ) {
        if (state.loading) CircularProgressIndicator(Modifier.size(icon), ink, 2.dp)
        else Icon(if (state.playing) Icons.Pause else Icons.Play, if (state.playing) "Pause" else "Play", Modifier.size(icon), ink)
    }
}

/** A button of the player bar (.ctl): lit with a dot under it when it's on. */
@Composable
internal fun Ctl(icon: ImageVector, label: String, size: Dp = 38.dp, on: Boolean = false, enabled: Boolean = true, under: String = "", onHold: (() -> Unit)? = null, onClick: () -> Unit) = Box(contentAlignment = Alignment.BottomCenter) {
    if (under.isEmpty()) IconBtn(icon, label, size = size, of = 22.dp, tint = if (on) Colors.text else Colors.text2, enabled = enabled, onHold = onHold, onClick = onClick)
    else Column(Modifier.size(size).clip(CircleShape).clickable(role = Role.Button, onClick = onClick), Arrangement.spacedBy(1.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
        Icon(icon, label, Modifier.size(17.dp), Colors.text)
        Words(under, size = 10.5f, weight = 600, line = 1f)
    }
    if (on && under.isEmpty()) Box(Modifier.padding(bottom = 3.dp).size(4.dp).clip(CircleShape).background(Colors.accentHi))
}

/** To the next song or the one before. Held, it runs through this one instead, faster and faster. */
@Composable
internal fun Skip(model: AppModel, to: Int, size: Dp = 38.dp, enabled: Boolean = true, of: Dp = 22.dp, tint: Color = Colors.text2, solid: Boolean = false) {
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val label = if (to > 0) "Next song" else "Previous song"
    fun tap() = if (to > 0) model.player.next() else model.player.previous()
    Box(
        Modifier.size(size).alpha(if (enabled) 1f else 0.35f).clip(CircleShape).semantics { role = Role.Button; onClick(label) { if (enabled) tap(); true } }.pointerInput(enabled) {
            detectTapGestures(
                onPress = {
                    var held = false
                    val run = scope.launch {
                        delay(380)
                        held = true
                        haptic.performHapticFeedback(HapticFeedbackType.ContextClick)
                        var at = model.player.positionMs.toFloat()
                        var n = 0
                        while (true) {
                            // (4 times as fast at first, up to 16)
                            at = (at + to * 300 * (4 + n++ * 0.3f * 6).coerceAtMost(16f)).coerceIn(0f, (model.player.durationMs - 1000f).coerceAtLeast(0f))
                            model.player.seek(at.toLong())
                            delay(300)
                        }
                    }
                    val up = tryAwaitRelease()
                    run.cancel()
                    if (up && !held && enabled) tap()
                },
            )
        },
        Alignment.Center,
    ) { Icon(if (to > 0) { if (solid) Icons.NextSolid else Icons.Next } else if (solid) Icons.PreviousSolid else Icons.Previous, label, Modifier.size(of), tint) }
}

/** How far a song is (.seek): a tap or a drag takes it there. */
@Composable
internal fun Seek(model: AppModel, state: PlayerState, at: Long, height: Dp, modifier: Modifier = Modifier, back: Color = Colors.track, fill: Color = Colors.text, onDrag: (Long?) -> Unit = {}, bar: (@Composable (Float) -> Unit)? = null) {
    val total = model.player.durationMs.coerceAtLeast(1)
    var dragged by remember(state.queue.current?.id) { mutableStateOf<Float?>(null) }
    var width by remember { mutableFloatStateOf(1f) }
    fun go(f: Float) = model.player.seek((f * total).toLong())
    Box(
        modifier.fillMaxWidth().height(if (bar == null) 24.dp else height).semantics {
            contentDescription = "Position"
            progressBarRangeInfo = ProgressBarRangeInfo((at.toFloat() / total).coerceIn(0f, 1f), 0f..1f)
            setProgress { go(it.coerceIn(0f, 1f)); true }
        }.onGloballyPositioned { width = it.size.width.coerceAtLeast(1).toFloat() }
            .pointerInput(total) { detectTapGestures { go((it.x / width).coerceIn(0f, 1f)) } }
            .pointerInput(total) {
                detectHorizontalDragGestures(
                    onDragStart = { dragged = (it.x / width).coerceIn(0f, 1f) },
                    onDragEnd = { dragged?.let(::go); dragged = null; onDrag(null) },
                    onDragCancel = { dragged = null; onDrag(null) },
                ) { c, _ ->
                    c.consume()
                    dragged = (c.position.x / width).coerceIn(0f, 1f)
                    onDrag((dragged!! * total).toLong())
                }
            },
        Alignment.CenterStart,
    ) {
        if (bar != null) return@Box bar(dragged ?: (at.toFloat() / total).coerceIn(0f, 1f))
        val h = if (dragged != null) height * 1.5f else height
        Box(Modifier.fillMaxWidth().height(h).clip(CircleShape).background(back)) {
            Box(Modifier.fillMaxWidth(dragged ?: (at.toFloat() / total).coerceIn(0f, 1f)).fillMaxHeight().background(fill))
        }
    }
}

@Composable
internal fun DjTag(modifier: Modifier = Modifier) = Words("DJ", modifier.clip(RoundedCornerShape(4.dp)).background(Colors.text.copy(alpha = 0.12f)).padding(horizontal = 5.dp), 10.5f, 700, spacing = 0.6f, line = 1.6f)

/** Stars that show a rating, and don't change it. */
@Composable
internal fun StarMarks(rating: Int, modifier: Modifier = Modifier, size: Dp = 15.dp) = Row(modifier.semantics { contentDescription = "${stars(rating)} stars" }, Arrangement.spacedBy(2.dp)) {
    for (i in 1..5) {
        val on = rating >= i * 2 - 1
        Icon(if (rating >= i * 2) Icons.StarFull else if (on) Icons.StarHalf else Icons.Star, null, Modifier.size(size), if (on) Colors.text else Colors.text3)
    }
}

/** A song's rating in a list: small and faint, so the names stand out. An unrated song's is fainter still. */
@Composable
internal fun ListStars(rating: Int, modifier: Modifier = Modifier, size: Dp = 10.dp) = StarMarks(rating, modifier.alpha(if (rating == 0) 0.45f else 0.6f), size)

/** The heart: a Like is five stars in Plex. */
@Composable
internal fun LikeButton(model: AppModel, t: Track, size: Dp = 26.dp, of: Dp = 18.dp, tint: Color = Colors.text2, on: Color = Colors.text) {
    val ratings by model.ratings.collectAsState()
    val liked = (ratings[t.key] ?: t.rating) >= 9
    IconBtn(if (liked) Icons.HeartFull else Icons.Heart, if (liked) "Unlike" else "Like", size = size, of = of, tint = if (liked) on else tint) { model.rate(t, if (liked) 0 else 10) }
}

/** The sheets the player's buttons open, wherever they are. */
internal enum class Sheet { DJ, SLEEP, VISUALS, COLOR, SAVE, MORE }

/** The player along the bottom: on a narrow screen, or floating over a bottom bar, the small one. */
@Composable
fun Dock(model: AppModel, mini: Boolean, modifier: Modifier = Modifier) {
    val state by model.player.state.collectAsState()
    val t = state.track
    var sheet by remember { mutableStateOf<Sheet?>(null) }
    DisposableEffect(Unit) { onDispose { model.dropPlace = null } }
    val place = modifier.onGloballyPositioned { model.dropPlace = it.boundsInRoot() }
    if (mini) {
        if (t != null) MiniPlayer(model, state, t, place) { sheet = it }
    } else WideDock(model, state, t, place) { sheet = it }
    when (sheet) {
        Sheet.DJ -> DjMenu(model, state) { sheet = null }
        Sheet.SLEEP -> SleepMenu(model, state) { sheet = null }
        else -> {}
    }
}

@Composable
private fun MiniPlayer(model: AppModel, state: PlayerState, t: Track, modifier: Modifier, open: (Sheet) -> Unit) {
    val look = model.look
    val floats = look.navStyle == "bar"
    val round = floats && look.barShape == "round"
    val at = position(model, state)
    val hop = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val parts = LocalSheet.current?.barParts ?: Modifier
    Box(Modifier.graphicsLayer { translationY = hop.value * density }.then(modifier).then(parts)) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 64.dp).combinedClickable(
                remember { androidx.compose.foundation.interaction.MutableInteractionSource() }, null, onClickLabel = if (look.miniTap == "play") "Play or pause" else "Open the player",
                // (with a tap that plays or pauses, holding it puts it away)
                onLongClick = if (look.miniTap == "play") model::putAway else null,
            ) {
                if (look.miniTap == "play") {
                    model.player.toggle()
                    scope.launch {
                        hop.animateTo(0f, keyframes {
                            durationMillis = 560
                            3f at 100 using EaseOut
                            -9f at 280 using EaseOut
                            1f at 448 using EaseOut
                        })
                    }
                } else model.playerOpen = true
            }.padding(horizontal = if (round) 12.dp else 10.dp, vertical = 8.dp),
            Arrangement.spacedBy(10.dp), Alignment.CenterVertically,
        ) {
            CoverImage(t.thumb, 200, Modifier.twin("cover", with(LocalDensity.current) { (if (round) 10.dp else 6.dp).toPx() }).size(46.dp), if (round) 10.dp else 6.dp)
            Column(Modifier.weight(1f)) {
                Words(t.title, Modifier.twin("title", 14.5f), size = 14.5f, weight = 600, lines = 1)
                PlayedOn(state, t, 13f)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                if (look.miniBtns == "both") Box(Modifier.twin("prev")) { Skip(model, -1, 44.dp) }
                if (look.miniBtns != "none") Box(Modifier.twin("play")) { PlayRound(state, 44.dp, if (look.playBtn == "plain") 22.dp else 20.dp, look.playBtn == "plain", model::putAway) { model.player.toggle() } }
                if (look.miniBtns == "both" || look.miniBtns == "next") Box(Modifier.twin("next")) { Skip(model, 1, 44.dp, enabled = state.queue.next() != null) }
                if (look.miniSleep) Ctl(Icons.Moon, if (state.sleeping) "Sleep timer (on)" else "Sleep timer", 44.dp, state.sleeping, under = sleepLeft(state)) { open(Sheet.SLEEP) }
                if (look.miniCast) Ctl(Icons.Cast, state.cast?.let { "Playing on ${it.name}" } ?: "Play on something else", 44.dp, state.cast != null, onHold = if (state.cast != null) model::castHome else null) { model.casting = true }
            }
        }
        val total = model.player.durationMs
        Box(Modifier.fillMaxWidth().height(2.dp).background(Colors.track)) {
            Box(Modifier.fillMaxWidth(if (total > 0) (at.toFloat() / total).coerceIn(0f, 1f) else 0f).fillMaxHeight().background(Colors.text))
        }
    }
}

/** The artist, after what it plays on when that isn't this phone. */
@Composable
private fun PlayedOn(state: PlayerState, t: Track, size: Float) = Row(verticalAlignment = Alignment.CenterVertically) {
    state.cast?.let {
        Icon(Icons.Cast, null, Modifier.size(14.dp), Colors.accentText)
        Words(it.name, Modifier.padding(start = 4.dp, end = 8.dp).weight(1f, false), size, 600, Colors.accentText, 1)
    }
    Words(t.artist, Modifier.weight(1f, false).twin("artist", size), size, color = Colors.text2, lines = 1)
}

@Composable
private fun WideDock(model: AppModel, state: PlayerState, t: Track?, modifier: Modifier, open: (Sheet) -> Unit) = Row(
    modifier.then(LocalSheet.current?.barParts ?: Modifier).fillMaxWidth().heightIn(min = 96.dp).padding(horizontal = 24.dp, vertical = 14.dp), Arrangement.spacedBy(20.dp), Alignment.CenterVertically,
) {
    val plain = model.look.playBtn == "plain"
    Row(Modifier.weight(1f), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
        if (t == null) {
            val albums by model.albums.collectAsState()
            val all = (albums as? Load.Ready)?.value.orEmpty()
            Box(Modifier.size(64.dp).clip(RoundedCornerShape(6.dp)).background(Colors.raised), Alignment.Center) { Icon(Icons.Tracks, null, Modifier.size(26.dp), Colors.text2) }
            Column {
                Words("Nothing playing", size = 15f, weight = 600, lines = 1)
                Words(if (all.isEmpty()) "No albums yet" else "${count(all.size, "album")} • ${count(all.sumOf { it.songs }, "track")}", size = 13.5f, color = Colors.text2, lines = 1)
            }
            return@Row
        }
        val ratings by model.ratings.collectAsState()
        CoverImage(t.thumb, 200, Modifier.twin("cover", with(LocalDensity.current) { 6.dp.toPx() }).size(64.dp).clickable(onClickLabel = "Full screen") { model.playerOpen = true }, 6.dp)
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Words(t.title, Modifier.weight(1f, false).twin("title", 15f), 15f, 600, lines = 1)
                if (!model.stars) LikeButton(model, t)
            }
            PlayedOn(state, t, 13.5f)
            Row(Modifier.padding(top = 5.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                val f = format(t, state)
                if (f.isNotEmpty()) FormatMark(f, t.hires && state.conversion == null, Modifier.weight(1f, false).clickable(onClickLabel = "Signal path") { model.pathOpen = true })
                if (model.stars) StarMarks(ratings[t.key] ?: t.rating)
                if (state.queue.current?.dj == true) DjTag()
            }
        }
    }
    Column(Modifier.weight(1.25f).alpha(if (t == null) 0.6f else 1f), Arrangement.spacedBy(2.dp), Alignment.CenterHorizontally) {
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
            if (t == null) PlayRound(state, 46.dp, if (plain) 22.dp else 20.dp, plain, onClick = model::shuffleAll)
            else {
                Box(Modifier.twin("shuffle")) { Ctl(Icons.Shuffle, if (state.queue.shuffled) "Shuffle is on" else "Shuffle is off", on = state.queue.shuffled, onClick = model.player::toggleShuffle) }
                Box(Modifier.twin("prev")) { Skip(model, -1) }
                Box(Modifier.twin("play")) { PlayRound(state, 46.dp, if (plain) 22.dp else 20.dp, plain, onClick = model.player::toggle) }
                Box(Modifier.twin("next")) { Skip(model, 1, enabled = state.queue.next() != null) }
                val r = state.queue.repeat
                Box(Modifier.twin("repeat")) { Ctl(if (r == Repeat.ONE) Icons.RepeatOne else Icons.Repeat, repeatName(r), on = r != Repeat.OFF, onClick = model.player::cycleRepeat) }
            }
        }
        if (t != null) Row(Modifier.widthIn(max = 560.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            val at = position(model, state)
            var dragged by remember { mutableStateOf<Long?>(null) }
            Words(time(dragged ?: at), size = 12.5f, color = Colors.text2, lines = 1)
            Seek(model, state, at, 4.dp, Modifier.weight(1f), onDrag = { dragged = it })
            Words(time(model.player.durationMs), size = 12.5f, color = Colors.text2, lines = 1)
        }
    }
    Row(Modifier.weight(1f), Arrangement.spacedBy(6.dp, Alignment.End), Alignment.CenterVertically) {
        if (t != null) {
            Ctl(Icons.Dj, "Guest DJ", on = state.dj.mode != null) { open(Sheet.DJ) }
            Ctl(Icons.Queue, "Up next") { model.showBeside = "queue"; model.playerOpen = true }
            if (model.look.miniSleep) Ctl(Icons.Moon, if (state.sleeping) "Sleep timer (on)" else "Sleep timer", on = state.sleeping, under = sleepLeft(state)) { open(Sheet.SLEEP) }
            Ctl(Icons.Cast, state.cast?.let { "Playing on ${it.name}" } ?: "Play on something else", on = state.cast != null, onHold = if (state.cast != null) model::castHome else null) { model.casting = true }
            Ctl(Icons.Lyrics, "Lyrics") { model.showBeside = "lyrics"; model.playerOpen = true }
            Ctl(Icons.Expand, "Full screen") { model.playerOpen = true }
        }
    }
}

internal fun repeatName(r: Repeat) = when (r) { Repeat.OFF -> "Repeat is off"; Repeat.ALL -> "Repeating the queue"; Repeat.ONE -> "Repeating this song" }

internal val Track.hires: Boolean get() = lossless && (bitDepth > 16 || sampleRate > 48_000)
