package com.plexora.app.ui

import com.plexora.core.music
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.plexora.app.AppModel
import com.plexora.app.ArtOf
import com.plexora.app.Cover
import com.plexora.app.Gift
import com.plexora.app.Load
import com.plexora.app.Page
import com.plexora.core.Album
import com.plexora.core.ArtKind
import com.plexora.core.Mix
import com.plexora.core.Pinned
import com.plexora.core.TopBy
import com.plexora.core.Track
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/* The pages of an album, an artist, a playlist and a mix (viewAlbum, viewArtist, viewPlaylist and
   viewMix in ui/js): their picture on a backdrop in its colour, the name and buttons, and the songs on
   a panel of glass, with a top bar that's clear until the name has gone under it. */

/** A page's own colour: its picture's, or the one picked for the album in the full-screen player. */
class Tint(private val h: Float, private val s: Float) {
    fun at(light: Float, alpha: Float = 1f) = Color.hsl(h, s, light, alpha)
}

@Composable
internal fun tintOf(thumb: String, own: String? = null): Tint {
    val c = coverColor(LocalContext.current, thumb)
    val hsl = FloatArray(3)
    androidx.core.graphics.ColorUtils.colorToHSL(if (own == null) c.toArgb() else if (own == "black") 0xFF000000.toInt() else colorOf(own).toArgb(), hsl)
    return Tint(hsl[0], hsl[1].coerceAtMost(0.55f))
}

/** The glass's colours: the panel behind the songs, the buttons and their edges (plGlassVars). */
class SongGlass(val panel: Color, val button: Color, val line: Color)

fun songGlass(how: String, t: Tint): SongGlass = when {
    how == "clear" -> Color.White.let { SongGlass(it.copy(alpha = 0.07f), it.copy(alpha = 0.12f), it.copy(alpha = 0.15f)) }
    how == "dark" -> SongGlass(Color.Black.copy(alpha = 0.32f), Color.Black.copy(alpha = 0.4f), Color.White.copy(alpha = 0.09f))
    how.startsWith("#") -> {
        val hsl = FloatArray(3).also { androidx.core.graphics.ColorUtils.colorToHSL(colorOf(how).toArgb(), it) }
        val l = hsl[2].coerceIn(0.42f, 0.62f)
        SongGlass(Color.hsl(hsl[0], hsl[1], l, 0.17f), Color.hsl(hsl[0], hsl[1], l, 0.3f), Color.hsl(hsl[0], hsl[1], (l + 0.22f).coerceAtMost(0.9f), 0.3f))
    }
    else -> SongGlass(t.at(0.62f, 0.13f), t.at(0.62f, 0.2f), t.at(0.82f, 0.17f))
}

private val white = Color.White
private fun white(a: Float) = Color.White.copy(alpha = a)
private val shade = TextStyle(shadow = Shadow(Color.Black.copy(alpha = 0.4f), Offset(0f, 2f), 18f))

/** What the parts of such a page share. */
class MusicLook(val tint: Tint, val glass: SongGlass, val panel: Boolean, val under: UnderTop, val wide: Dp = 0.dp) {
    fun at(wide: Dp) = MusicLook(tint, glass, panel, under, wide)

    /** Too slim for the picture beside the name: a phone, or a page beside a list. */
    val slim: Boolean get() = wide < 520.dp
}

/** How far a list has been scrolled, from the heights of what's gone by. */
@Composable
private fun scrolledBy(state: LazyListState): () -> Float {
    val sizes = remember { HashMap<Int, Int>() }
    return {
        val info = state.layoutInfo
        for (i in info.visibleItemsInfo) sizes[i.index] = i.size
        (0 until state.firstVisibleItemIndex).sumOf { sizes[it] ?: 60 } + state.firstVisibleItemScrollOffset.toFloat()
    }
}

/** The page itself. [back]: what's behind it, "fade" for a colour, or as picked for playlists. */
@Composable
internal fun MusicPage(
    model: AppModel, title: String, parent: String, icon: ImageVector, thumb: String, back: String, own: String? = null, state: LazyListState = rememberLazyListState(),
    actions: @Composable RowScope.(UnderTop) -> Unit = {}, over: @Composable (MusicLook) -> Unit = {}, content: LazyListScope.(MusicLook) -> Unit,
) {
    val under = remember { UnderTop() }
    val tint = tintOf(thumb, own)
    val look = MusicLook(tint, songGlass(model.look.plGlass, tint), model.look.songsGlass, under)
    under.color = tint.at(0.15f)
    LaunchedEffect(state) { androidx.compose.runtime.snapshotFlow { state.firstVisibleItemIndex > 0 }.collect { if (it) under.solid = true } }
    Shaded(remember(model.look) { com.plexora.core.Shades.player(model.look) }) {
        Paged(model, title, parent, icon, thumb, back = true, under = under, actions = { actions(under) }) {
            BoxWithConstraints(Modifier.fillMaxSize().clipToBounds()) {
                val look = look.at(maxWidth)
                Backdrop(if (thumb.isEmpty() && back != "plain" || back != "fade" && back != "plain" && Build.VERSION.SDK_INT < 31) "fade" else back, thumb, tint, scrolledBy(state))
                val edges = pageEdges()
                CompositionLocalProvider(LocalNarrow provides (LocalNarrow.current || look.slim)) {
                    LazyColumn(Modifier.fillMaxSize(), state, contentPadding = PaddingValues(bottom = edges.calculateBottomPadding())) { content(look) }
                }
                over(look)
            }
        }
    }
}

/** The picture blurred across the top ("blur") or behind the whole page ("wash"), or a colour that fades down ("fade"). */
@Composable
private fun Backdrop(how: String, thumb: String, tint: Tint, scrolled: () -> Float) {
    val bg = Colors.bg
    if (how == "plain") return
    if (how == "fade") return Box(
        Modifier.fillMaxSize().drawBehind {
            val high = 1150.dp.toPx()
            val y = -scrolled()
            if (y > -high) drawRect(Brush.verticalGradient(0f to tint.at(0.2f), 260 / 1150f to tint.at(0.2f), 640 / 1150f to tint.at(0.12f), 1050 / 1150f to bg, startY = y, endY = y + high), Offset(0f, y), Size(size.width, high))
        },
    )
    val wash = how == "wash"
    val sat = LocalBars.current.calculateTopPadding() - 56.dp
    val lively = remember { ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(1.6f); timesAssign(ColorMatrix().apply { setToScale(0.8f, 0.8f, 0.8f, 1f) }) }) }
    Box(
        Modifier.fillMaxWidth().then(if (wash) Modifier.fillMaxSize() else Modifier.height((if (LocalNarrow.current) 440.dp else 560.dp) + sat.coerceAtLeast(0.dp)).offset { androidx.compose.ui.unit.IntOffset(0, -scrolled().toInt()) }).clipToBounds(),
    ) {
        AsyncImage(Cover(thumb, 200), null, Modifier.fillMaxSize().graphicsLayer { scaleX = 1.3f; scaleY = 1.3f }.blur(48.dp), contentScale = ContentScale.Crop, colorFilter = lively)
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to bg.copy(alpha = if (wash) 0.15f else 0.1f), 0.55f to bg.copy(alpha = if (wash) 0.48f else 0.4f), 1f to bg.copy(alpha = if (wash) 0.8f else 1f))))
    }
}

/** The page's name: once it's under the top bar, the bar turns solid and says it. */
@Composable
private fun BigName(text: String, size: Float, look: MusicLook, modifier: Modifier = Modifier, weight: Int = 700, line: Float = 1.06f, align: TextAlign? = null) {
    val bar = with(LocalDensity.current) { LocalBars.current.calculateTopPadding().toPx() }
    val now by rememberUpdatedState(bar)
    Words(text, modifier.onGloballyPositioned { look.under.solid = it.positionInRoot().y + it.size.height < now }, size, weight, white, line = line, align = align, style = shade)
}

private val vw: Float @Composable get() = LocalConfiguration.current.screenWidthDp / 100f

/** A long text, two or three lines of it until More is tapped (.ar-bio). */
@Composable
private fun Story(text: String, modifier: Modifier = Modifier) {
    if (text.isEmpty()) return
    var all by rememberSaveable { mutableStateOf(false) }
    var long by rememberSaveable { mutableStateOf(false) }
    Column(modifier.widthIn(max = 760.dp).fillMaxWidth()) {
        androidx.compose.material3.Text(
            text, color = white(0.72f), style = words(14f, line = 1.5f), maxLines = if (all) Int.MAX_VALUE else if (LocalNarrow.current) 2 else 3,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, onTextLayout = { if (it.hasVisualOverflow) long = true },
        )
        if (long) Words(if (all) "LESS" else "MORE", Modifier.padding(top = 4.dp).clickable { all = !all }.padding(vertical = 4.dp), 12.5f, 700, white, spacing = 0.5f)
    }
}

/** A round button of an album's or artist's page. */
@Composable
private fun RoundAct(icon: ImageVector, label: String, enabled: Boolean = true, tint: Color = white, back: Color = white(0.13f), line: Color? = null, onClick: () -> Unit) =
    IconBtn(icon, label, if (line == null) Modifier else Modifier.border(1.dp, line, CircleShape), 46.dp, 20.dp, tint, back, enabled, onClick = onClick)

/** The big white Play. */
@Composable
private fun PlayAct(modifier: Modifier, enabled: Boolean, onClick: () -> Unit) = Row(
    modifier.height(46.dp).alpha(if (enabled) 1f else 0.5f).clip(CircleShape).background(white).clickable(enabled, onClick = onClick), Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), Alignment.CenterVertically,
) {
    Icon(Icons.Play, null, Modifier.size(18.dp), Color(0xFF0B0B0C))
    Words("Play", size = 15.5f, weight = 600, color = Color(0xFF0B0B0C), lines = 1)
}

@Composable
private fun FavAct(model: AppModel, p: Pinned, look: MusicLook, glass: Boolean = false) = (p in model.favourites).let { on ->
    RoundAct(if (on) Icons.HeartFull else Icons.Heart, if (on) "Remove from favourites" else "Add to favourites", tint = if (on) Colors.accentText else white, back = if (glass) look.glass.button else white(0.13f), line = if (glass) look.glass.line else null) { model.favour(p) }
}

/** The top of an album's or artist's page: the picture fading into the backdrop on a phone, whole beside the name on a wider screen. */
@Composable
private fun Hero(thumb: String, person: Boolean, name: String, look: MusicLook, buttons: @Composable RowScope.() -> Unit, story: String, about: @Composable ColumnScope.() -> Unit) {
    val bars = LocalBars.current.calculateTopPadding()
    val icon = if (person) Icons.Artist else Icons.Album
    val picture: @Composable (Modifier) -> Unit = { m ->
        Box(m.background(look.tint.at(0.26f)), Alignment.Center) {
            Icon(icon, null, Modifier.fillMaxSize(0.3f), white(0.35f))
            if (thumb.isNotEmpty()) AsyncImage(Cover(thumb, 800), null, Modifier.fillMaxSize(), alignment = if (person) BiasAlignment(0f, -0.5f) else Alignment.Center, contentScale = ContentScale.Crop)
        }
    }
    if (look.slim) Column(horizontalAlignment = Alignment.CenterHorizontally) {
        val screen = LocalConfiguration.current
        picture(
            Modifier.fillMaxWidth().height(minOf(look.wide.value * 0.5f, screen.screenHeightDp * 0.33f).dp + (bars - if (LocalNarrow.current) 56.dp else 68.dp).coerceAtLeast(0.dp)).graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }.drawWithContent {
                drawContent()
                drawRect(Brush.verticalGradient(0.55f to Color.Black, 1f to Color.Transparent), blendMode = BlendMode.DstIn)
            },
        )
        Column(Modifier.lifted(44.dp).padding(horizontal = pageSide).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            BigName(name, if (person) (look.wide.value * 0.08f).coerceIn(28f, 40f) else (look.wide.value * 0.07f).coerceIn(24f, 34f), look, align = TextAlign.Center)
            about()
            Row(Modifier.padding(top = 18.dp, bottom = 4.dp), Arrangement.spacedBy(if (look.wide < 340.dp) 8.dp else 14.dp), Alignment.CenterVertically, buttons)
            Story(story, Modifier.padding(top = 14.dp))
        }
    } else Row(Modifier.padding(horizontal = pageSide).padding(top = bars + 8.dp), Arrangement.spacedBy((vw * 3).coerceIn(20f, 40f).dp)) {
        val shape = if (person) CircleShape else RoundedCornerShape(10.dp)
        picture(Modifier.size((vw * 24).coerceIn(180f, 300f).dp).shadow(24.dp, shape).clip(shape))
        Column(Modifier.weight(1f)) {
            BigName(name, if (person) (vw * 4).coerceIn(34f, 64f) else (vw * 3.4f).coerceIn(30f, 54f), look, Modifier.offset(y = (-4).dp))
            about()
            Row(Modifier.padding(top = 18.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically, buttons)
            Story(story, Modifier.padding(top = 14.dp))
        }
    }
}

/** Over what's above it by so much. */
private fun Modifier.lifted(by: Dp) = layout { m, c ->
    val up = by.roundToPx()
    val p = m.measure(c)
    layout(p.width, (p.height - up).coerceAtLeast(0)) { p.place(0, -up) }
}

/** A row of the panel of glass behind the songs: its first has the top corners, its last the bottom ones. */
internal fun Modifier.slab(look: MusicLook, first: Boolean, last: Boolean): Modifier = if (!look.panel) this else drawBehind {
    val r = 22.dp.toPx()
    val top = if (first) 0f else -2 * r
    val bottom = if (last) size.height else size.height + 2 * r
    val line = 1.dp.toPx()
    clipRect {
        drawRoundRect(look.glass.panel, Offset(0f, top), Size(size.width, bottom - top), CornerRadius(r))
        drawRoundRect(look.glass.line, Offset(line / 2, top + line / 2), Size(size.width - line, bottom - top - line), CornerRadius(r), style = Stroke(line))
    }
}.padding(start = 4.dp, end = 2.dp, top = if (first) 6.dp else 0.dp, bottom = if (last) 6.dp else 0.dp)

internal enum class RowKind { ALBUM, ARTIST, PLAYLIST }

/** A song on such a page (.ar-song, .al-song, .pl-song). [picked]: whether it's picked, while songs are being picked. */
@Composable
internal fun SongLine(
    model: AppModel, t: Track, kind: RowKind, number: Int, sub: String, look: MusicLook, first: Boolean, last: Boolean, modifier: Modifier = Modifier,
    extra: List<MenuItem> = emptyList(), picked: Boolean? = null, mover: RowMover? = null, new: Boolean = false,
    /** Beside its length, or where there's little room, before the artist and without the length. */
    tags: (@Composable () -> Unit)? = null, onClick: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    val player by model.player.state.collectAsState()
    val ratings by model.ratings.collectAsState()
    val downloads by model.downloads.collectAsState()
    val rating = ratings[t.key] ?: t.rating
    val narrow = LocalNarrow.current
    val playing = player.track?.key == t.key
    val ink = if (playing) Colors.accentText else white
    val key = t.playlistItemId.ifEmpty { t.key }
    val lifted = mover != null && mover.row == key
    val touch = if (picked != null) Modifier else Modifier.held(model, t, if (mover != null) mover to key else null) { menu = true }
    Box(modifier.slab(look, first, last)) {
        Row(
            Modifier.graphicsLayer { translationY = if (lifted) mover!!.shift else 0f }.then(if (lifted) Modifier.shadow(12.dp, RoundedCornerShape(14.dp)) else Modifier).clip(RoundedCornerShape(if (kind == RowKind.PLAYLIST) 14.dp else 8.dp))
                .background(if (lifted) Colors.raised else if (picked == true) white(0.1f) else Color.Transparent).then(touch).clickable(onClick = onClick).semantics { if (picked != null) stateDescription = if (picked) "Selected" else "Not selected" }
                .fillMaxWidth().heightIn(min = when (kind) { RowKind.ALBUM -> 52.dp; RowKind.PLAYLIST -> 60.dp; else -> 0.dp }).padding(
                    when (kind) {
                        RowKind.ALBUM -> PaddingValues(start = if (narrow) 2.dp else 8.dp, end = 4.dp, top = 4.dp, bottom = 4.dp)
                        RowKind.ARTIST -> PaddingValues(start = if (narrow) 4.dp else 10.dp, end = 6.dp, top = 6.dp, bottom = 6.dp)
                        RowKind.PLAYLIST -> PaddingValues(start = 6.dp, end = if (picked != null) 14.dp else 0.dp)
                    },
                ),
            Arrangement.spacedBy(if (kind == RowKind.PLAYLIST) 12.dp else if (narrow) 10.dp else if (kind == RowKind.ALBUM) 14.dp else 12.dp), Alignment.CenterVertically,
        ) {
            if (picked != null) Box(Modifier.size(24.dp).clip(CircleShape).then(if (picked) Modifier.background(white) else Modifier.border(2.dp, white(0.45f), CircleShape)), Alignment.Center) { if (picked) Icon(Icons.Check, null, Modifier.size(14.dp), Color(0xFF111111)) }
            if (kind != RowKind.PLAYLIST) Words("$number", Modifier.width(if (kind == RowKind.ALBUM) if (narrow) 20.dp else 24.dp else if (narrow) 18.dp else 22.dp), 14f, color = if (playing) ink else white(0.5f), lines = 1, align = TextAlign.End, style = TextStyle(fontFeatureSettings = "tnum"))
            if (kind != RowKind.ALBUM) CoverImage(t.thumb, 200, Modifier.size(44.dp), if (kind == RowKind.PLAYLIST) 9.dp else 5.dp)
            Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (kind == RowKind.PLAYLIST && t.key in downloads.saved) Icon(Icons.Download, "On this device", Modifier.size(13.dp), Colors.accentText)
                    Words(t.title, size = 15f, weight = 600, color = ink, lines = 1)
                }
                val stars = kind == RowKind.PLAYLIST && model.stars && rating > 0
                if (sub.isNotEmpty() || stars) Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (narrow) tags?.invoke()
                    Words(sub, Modifier.weight(1f, false), 13f, color = white(0.55f), lines = 1)
                    if (new) Words("New to you", Modifier.background(look.glass.button, RoundedCornerShape(9.dp)).padding(horizontal = 7.dp, vertical = 1.dp), 11f, 700, Color(0xFFDBE6FF), 1)
                    if (stars) StarMarks(rating, size = 12.dp)
                }
            }
            val stars = kind == RowKind.ALBUM && model.stars && picked == null
            if (stars) StarMarks(rating, Modifier.alpha(if (rating == 0) 0.45f else 1f), if (narrow) 13.dp else 15.dp)
            if (!narrow) tags?.invoke()
            if (!(kind == RowKind.ARTIST && narrow) && !(stars && narrow) && !(tags != null && narrow)) Words(time(t.durationMs), size = 13f, color = white(if (kind == RowKind.PLAYLIST) 0.62f else 0.5f), lines = 1, style = TextStyle(fontFeatureSettings = "tnum"))
            if (picked == null) IconBtn(Icons.MoreV, "More about ${t.title}", size = if (narrow && kind == RowKind.ARTIST) 32.dp else 36.dp, tint = white(0.7f)) { menu = true }
        }
    }
    if (menu) SongMenu(model, t, extra, onPlay = onClick) { menu = false }
}

/** Grey bars where the songs go, while Plex is asked. */
internal fun LazyListScope.waiting(n: Int, look: MusicLook, kind: RowKind, side: Dp) = items(n.coerceIn(1, 12)) { i ->
    Row(Modifier.padding(horizontal = side).slab(look, i == 0, i == n.coerceIn(1, 12) - 1).fillMaxWidth().height(if (kind == RowKind.PLAYLIST) 60.dp else 52.dp).padding(horizontal = 8.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        if (kind == RowKind.ALBUM) Spacer(Modifier.width(18.dp)) else Box(Modifier.size(44.dp).clip(RoundedCornerShape(9.dp)).background(white(0.08f)))
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Box(Modifier.fillMaxWidth(0.42f).height(14.dp).clip(RoundedCornerShape(4.dp)).background(white(0.08f)))
            if (kind != RowKind.ALBUM) Box(Modifier.fillMaxWidth(0.26f).height(11.dp).clip(RoundedCornerShape(4.dp)).background(white(0.08f)))
        }
    }
}

/** Why the songs aren't there, with a way to try again. */
@Composable
internal fun Failed(why: String, retry: () -> Unit) = Column(Modifier.fillMaxWidth().padding(28.dp), Arrangement.spacedBy(14.dp), Alignment.CenterHorizontally) {
    Words(why, color = Colors.text2, align = TextAlign.Center)
    Btn("Try again", onClick = retry)
}

@Composable
internal fun PageHeading(text: String) = Words(text, Modifier.padding(horizontal = pageSide).padding(top = if (LocalNarrow.current) 24.dp else 30.dp, bottom = 10.dp), if (LocalNarrow.current) 19f else 21f, 700, white, 1)

/** The albums under a page's songs. */
@Composable
private fun TheirAlbums(model: AppModel, albums: List<Album>) = Fitted(albums, model.coverWidth, if (LocalNarrow.current) 14.dp else 22.dp, if (LocalNarrow.current) 20.dp else 28.dp, Modifier.padding(horizontal = pageSide)) { a, m -> AlbumCard(model, a, m, subtitle = "") }

@Composable
private fun Meta(text: String, top: Dp, look: MusicLook) = Words(text, Modifier.padding(top = top), 13.5f, color = white(0.7f), align = if (look.slim) TextAlign.Center else null, style = shade)

private fun dots(vararg parts: String) = parts.filter { it.isNotEmpty() }.joinToString(" · ")

@Composable
fun AlbumPageView(model: AppModel, given: Album) {
    val readSongs = { model.parts.library.albumTracks(given.key) }
    val readInfo = { model.parts.library.albumInfo(given.key) }
    val songs by model.albumTracks(given.key).collectAsState()
    val info by model.load("album-info/${given.key}", read = readInfo).collectAsState()
    val albums by model.albums.collectAsState()
    val all = (albums as? Load.Ready)?.value.orEmpty()
    val a = remember(all, given) { all.find { it.key == given.key } ?: given }
    var menu by remember { mutableStateOf(false) }
    val list = (songs as? Load.Ready)?.value
    val about = (info as? Load.Ready)?.value
    val more = remember(all, a) { if (a.artist.isEmpty()) emptyList() else all.filter { it.artist == a.artist && it.key != a.key }.sortedWith(compareByDescending<Album> { it.year }.thenBy { it.title }) }
    val side = pageSide
    val foot = remember(about) {
        val day = about?.released?.take(10)?.let { runCatching { LocalDate.parse(it) }.getOrNull() }?.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG))
        listOfNotNull(day?.let { "Released $it" }, about?.label?.ifEmpty { null }).joinToString("\n")
    }
    MusicPage(model, a.title, a.artist.ifEmpty { "Albums" }, Icons.Album, a.thumb, "fade", model.albumColors["k:${a.key}"], actions = { RoundBtn(Icons.Share, "Share", it) { model.share(a) } }) { look ->
        item {
            Hero(a.thumb, false, a.title, look, story = about?.summary.orEmpty(), buttons = {
                RoundAct(Icons.Shuffle, "Shuffle", !list.isNullOrEmpty()) { model.player.play(list.orEmpty(), null, shuffle = true) }
                PlayAct(Modifier.weight(1f, false).widthIn(max = 230.dp).fillMaxWidth(), !list.isNullOrEmpty()) { model.player.play(list.orEmpty()) }
                FavAct(model, Pinned.album(a), look)
                RoundAct(Icons.MoreV, "More") { menu = true }
            }) {
                if (a.artist.isNotEmpty()) Words(a.artist, Modifier.padding(top = 6.dp).clip(RoundedCornerShape(4.dp)).clickable(enabled = a.artistKey.isNotEmpty()) { model.open(Page.ArtistPage(a.artistKey, a.artist)) }, 17f, 600, white, style = shade)
                val n = list?.size ?: a.songs
                val formats = list.orEmpty().mapTo(HashSet()) { it.codec }
                Meta(
                    dots(
                        about?.genres?.take(2)?.joinToString(", ").orEmpty(), if (a.year > 0) "${a.year}" else "", if (n > 0) count(n, "song") else "",
                        list?.sumOf(Track::durationMs)?.takeIf { it > 0 }?.let { length(it / 1000) }.orEmpty(), if (formats.size == 1) format(list!![0]) else "",
                    ),
                    2.dp, look,
                )
            }
        }
        item { Spacer(Modifier.height(if (side < 20.dp) 18.dp else 26.dp)) }
        when (val s = songs) {
            is Load.Ready -> {
                val discs = s.value.map { it.disc }.distinct().size > 1
                if (s.value.isEmpty()) item { Words("Plex has no songs on this album.", Modifier.padding(horizontal = side + 8.dp), color = Colors.text2) }
                itemsIndexed(s.value, key = { _, t -> t.key }) { i, t ->
                    Column(Modifier.padding(horizontal = side)) {
                        val disc = discs && (i == 0 || s.value[i - 1].disc != t.disc)
                        if (disc) Box(Modifier.slab(look, i == 0, false).fillMaxWidth()) { Words("DISC ${t.disc}", Modifier.padding(start = 8.dp, top = if (i == 0) 8.dp else 20.dp, bottom = 4.dp), 12.5f, 700, white(0.55f), spacing = 0.75f) }
                        SongLine(model, t, RowKind.ALBUM, if (t.track > 0) t.track else i + 1, if (t.artist == a.artist) "" else t.artist, look, i == 0 && !disc, i == s.value.lastIndex) { model.player.play(s.value, i) }
                    }
                }
            }
            is Load.Loading -> waiting(if (a.songs > 0) a.songs else 6, look, RowKind.ALBUM, side)
            is Load.Failed -> item { Failed(s.message) { model.reload("album/${a.key}", readSongs) } }
        }
        if (foot.isNotEmpty() && list != null) item { Words(foot, Modifier.padding(horizontal = side).padding(start = 8.dp, top = 18.dp), 13f, color = white(0.5f), line = 1.6f) }
        if (more.isNotEmpty()) {
            item { PageHeading("More by ${a.artist}") }
            item { TheirAlbums(model, more) }
        }
    }
    if (menu) AlbumMenu(model, a) { menu = false }
}

@Composable
fun ArtistPageView(model: AppModel, p: Page.ArtistPage) {
    val read = { model.parts.library.artist(p.key) }
    val all = { model.parts.library.artistTracks(p.key) }
    val loaded by model.load("artist/${p.key}", read = read).collectAsState()
    val albums by model.albums.collectAsState()
    val theirs = remember(albums) { (albums as? Load.Ready)?.value.orEmpty().filter { it.artistKey == p.key }.sortedWith(compareByDescending<Album> { it.year }.thenBy { it.title }) }
    val a = (loaded as? Load.Ready)?.value
    val name = a?.name?.ifEmpty { null } ?: p.name
    val thumb = a?.thumb.orEmpty().ifEmpty { theirs.firstOrNull { it.thumb.isNotEmpty() }?.thumb.orEmpty() }
    val side = pageSide
    MusicPage(model, name, "Artists", Icons.Artist, thumb, "fade", actions = { RoundBtn(Icons.Image, "Change photo", it) { model.artOf = ArtOf(ArtKind.ARTIST, p.key, name) } }) { look ->
        item {
            Hero(thumb, true, name, look, story = a?.summary.orEmpty(), buttons = {
                RoundAct(Icons.Shuffle, "Shuffle") { model.playFrom(shuffle = true) { all() } }
                PlayAct(Modifier.weight(1f, false).widthIn(max = 230.dp).fillMaxWidth(), true) { model.playFrom { all() } }
                FavAct(model, Pinned.artist(name), look)
                val pin = Pinned.artist(name)
                val on = model.isPinned(pin)
                RoundAct(if (on) Icons.PinFull else Icons.Pin, if (on) "Unpin from Home" else "Pin to Home", tint = if (on) Colors.accentText else white) { model.pin(pin) }
            }) {
                val years = theirs.map { it.year }.filter { it > 0 }
                val span = if (years.isEmpty()) "" else if (years.min() == years.max()) "${years[0]}" else "${years.min()}–${years.max()}"
                val songs = a?.songs?.takeIf { it > 0 } ?: theirs.sumOf { it.songs }
                Meta(dots(a?.genres?.take(2)?.joinToString(", ").orEmpty(), if (theirs.isEmpty()) "" else count(theirs.size, "album"), if (songs > 0) count(songs, "song") else "", span), 6.dp, look)
            }
        }
        if (loaded is Load.Loading || a?.top?.isNotEmpty() == true) item { PageHeading(when (a?.topBy) { TopBy.PLAYED -> "Your top songs"; else -> "Top songs" }) }
        if (loaded is Load.Loading) waiting(5, look, RowKind.ARTIST, side)
        a?.top?.let { top ->
            itemsIndexed(top, key = { _, t -> t.key }) { i, t ->
                SongLine(model, t, RowKind.ARTIST, i + 1, dots(t.album, if (t.artist == name) "" else t.artist), look, i == 0, i == top.lastIndex, Modifier.padding(horizontal = side)) { model.player.play(top, i) }
            }
        }
        if (theirs.isNotEmpty()) {
            item { PageHeading("Albums") }
            item { TheirAlbums(model, theirs) }
        }
    }
}

/** The top of a playlist's page: its cover, with its name and how much is in it beside it, and what it's about (.pl-head). */
@Composable
internal fun ListHead(art: @Composable (Modifier) -> Unit, kind: String, name: String, meta: String, about: String, look: MusicLook, buttons: @Composable RowScope.() -> Unit) {
    val narrow = look.slim
    val shape = RoundedCornerShape(10.dp)
    val wide = (if (narrow) look.wide.value * 0.34f else vw * 30).coerceIn(if (narrow) 110f else 132f, 232f).dp
    var all by rememberSaveable { mutableStateOf(false) }
    val picture: @Composable () -> Unit = { art(Modifier.size(wide).shadow(20.dp, shape).clip(shape).background(look.tint.at(0.26f))) }
    val names: @Composable () -> Unit = {
        Column {
            Words(kind.uppercase(), size = 11f, weight = 700, color = white(0.75f), lines = 1, spacing = 1.5f)
            BigName(name, (vw * 3.4f).coerceIn(28f, 54f), look, Modifier.padding(top = 6.dp), 800, 1.08f)
            if (meta.isNotEmpty()) Words(meta, Modifier.padding(top = 8.dp), 13.5f, color = white(0.75f))
        }
    }
    val say: @Composable () -> Unit = { if (about.isNotEmpty()) Words(about, Modifier.widthIn(max = 680.dp).clickable(remember { MutableInteractionSource() }, null) { all = !all }, 13f, color = white(0.7f), lines = if (all) Int.MAX_VALUE else 2, line = 1.4f) }
    val bars = LocalBars.current.calculateTopPadding()
    if (narrow) Column(Modifier.padding(horizontal = pageSide)) {
        Row(Modifier.padding(start = 6.dp, end = 6.dp, top = bars + if (LocalShell.current.toggle || !LocalNarrow.current) 4.dp else 0.dp), Arrangement.spacedBy(18.dp)) {
            picture()
            // (as tall as the cover: the name at its top, what it's about at its foot)
            Column(Modifier.weight(1f).heightIn(min = wide).padding(top = 2.dp), Arrangement.SpaceBetween) {
                names()
                if (about.isNotEmpty()) Box(Modifier.padding(top = 10.dp)) { say() }
            }
        }
        Row(Modifier.fillMaxWidth().padding(top = 24.dp), Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally), Alignment.CenterVertically, buttons)
    } else Row(Modifier.padding(horizontal = pageSide).padding(top = bars + 16.dp), Arrangement.spacedBy(26.dp)) {
        picture()
        Column(Modifier.weight(1f).padding(top = 2.dp), Arrangement.spacedBy(18.dp)) {
            names()
            FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) { buttons() }
            say()
        }
    }
}

/** A round button of glass (.pl-gbtn). */
@Composable
internal fun GlassAct(icon: ImageVector, label: String, look: MusicLook, enabled: Boolean = true, tint: Color = white, onClick: () -> Unit) = RoundAct(icon, label, enabled, tint, look.glass.button, look.glass.line, onClick)

@Composable
internal fun GlassFav(model: AppModel, p: Pinned, look: MusicLook) = FavAct(model, p, look, true)

@Composable
internal fun GlassPlay(modifier: Modifier, enabled: Boolean, onClick: () -> Unit) = PlayAct(modifier.width(170.dp), enabled, onClick)

@Composable
fun MixPageView(model: AppModel, m: Mix) {
    val key = "mix/${m.songs.hashCode()}"
    val read = { model.parts.library.songs(m.songs) }
    val songs by model.load(key, read = read).collectAsState()
    val list = (songs as? Load.Ready)?.value
    var menu by remember { mutableStateOf(false) }
    var naming by remember { mutableStateOf(false) }
    val side = pageSide
    var sharing by remember { mutableStateOf(false) }
    val gift = Gift(m.title, one = false) { m.songs }
    MusicPage(model, m.title, "Home", Icons.Copies, m.thumb, model.look.plBg, actions = { RoundBtn(Icons.Share, "Share", it) { sharing = true } }) { look ->
        item {
            ListHead(
                { CoverImage(m.thumb, 800, it, 10.dp, Icons.Copies) }, "Mix for you", m.title, dots(count(list?.size ?: m.songs.size, "song"), list?.sumOf(Track::durationMs)?.let { length(it / 1000) }.orEmpty()),
                "${listOf(m.title.removeSuffix(" Mix"), m.artists).filter { it.isNotEmpty() }.joinToString(", ")}, and songs that sound like them${if (list?.any { it.plays == 0 } == true) " that you've hardly played" else ""}. A new mix every day.", look,
            ) {
                GlassAct(Icons.Shuffle, "Shuffle", look, !list.isNullOrEmpty()) { model.player.play(list.orEmpty(), null, shuffle = true) }
                GlassPlay(if (look.slim) Modifier.weight(1f, false) else Modifier, !list.isNullOrEmpty()) { model.player.play(list.orEmpty()) }
                GlassAct(Icons.PlaylistAdd, "Save as a playlist", look, !list.isNullOrEmpty()) { naming = true }
                GlassAct(Icons.Sync, "Make new mixes", look) { model.newMixes() }
                GlassAct(Icons.MoreV, "More", look) { menu = true }
            }
        }
        item { Spacer(Modifier.height(22.dp)) }
        when (val s = songs) {
            is Load.Ready -> itemsIndexed(s.value, key = { _, t -> t.key }) { i, t -> SongLine(model, t, RowKind.PLAYLIST, i, t.artist, look, i == 0, i == s.value.lastIndex, Modifier.padding(horizontal = side), new = t.plays == 0) { model.player.play(s.value, i) } }
            is Load.Loading -> waiting(10, look, RowKind.PLAYLIST, side)
            is Load.Failed -> item { Failed(s.message) { model.reload(key, read) } }
        }
    }
    if (menu) Menu(
        m.title, m.artists,
        listOf(
            MenuItem(Icons.Next, "Play next") { list?.let(model::queueNext) },
            MenuItem(Icons.Queue, "Add to queue") { list?.let(model::queueLast) },
            MenuLine,
            MenuItem(Icons.PlaylistAdd, "Save as a playlist…") { naming = true },
            MenuItem(Icons.People, "Share with a friend…") { model.giving = gift },
        ),
        { menu = false }, m.thumb,
    )
    if (sharing) ShareListSheet(model, "mix", m.title, m.thumb, count(m.songs.size, "song"), { list.orEmpty().map { it.music() } }, gift) { sharing = false }
    if (naming) NameDialog("Save as a playlist", m.title, "Save", { naming = false }) { n -> list?.let { model.createPlaylist(n, it) } }
}

/** Downloads the playlist, or says how far that is (.dl-btn). */
@Composable
internal fun DownloadAct(model: AppModel, wanted: com.plexora.core.Download, look: MusicLook) {
    val state by model.downloads.collectAsState()
    var menu by remember { mutableStateOf(false) }
    val d = state[wanted.id]
    val tap = { if (d == null) model.downloading = wanted else menu = true }
    if (d?.pending == true) Row(
        Modifier.height(46.dp).clip(CircleShape).background(look.glass.button).border(1.dp, look.glass.line, CircleShape).clickable(onClickLabel = state.statusOf(d), onClick = tap).padding(horizontal = 16.dp), Arrangement.spacedBy(7.dp), Alignment.CenterVertically,
    ) {
        CircularProgressIndicator(Modifier.size(16.dp), Colors.accentText, 2.dp)
        Words(if (d.tracks.isEmpty()) "…" else "${state.savedOf(d)}/${d.tracks.size}", size = 13.5f, weight = 600, color = Colors.accentText, lines = 1)
    } else GlassAct(Icons.Download, if (d == null) "Download" else state.statusOf(d), look, tint = if (d == null) white else Colors.accentText, onClick = tap)
    if (menu && d != null) Menu(state.statusOf(d), "", downloadItems(model, state, wanted), { menu = false }, wanted.thumb)
}
