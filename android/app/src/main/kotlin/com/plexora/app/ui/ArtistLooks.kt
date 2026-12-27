package com.plexora.app.ui

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.unit.coerceAtMost
import androidx.compose.ui.unit.coerceIn
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.plexora.app.AppModel
import com.plexora.app.Cover
import com.plexora.app.Page
import com.plexora.core.Album
import com.plexora.core.Look
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

// The Artists page's looks (arDraw, arFit in ui/js/08-library.js). The page's sizes and colours are the same there.

private val looks = listOf("grid" to "Round", "records" to "Records", "shelf" to "Shelf", "glass" to "Glass", "posters" to "Posters", "list" to "List")

private val Look.artistsAs: String get() = if (libView == "list") "list" else arView

/** The artists in the look picked, as big as was picked. */
@Composable
internal fun ArtistsGrid(model: AppModel, artists: List<ArtistEntry>, others: @Composable () -> Unit) = BoxWithConstraints(Modifier.fillMaxSize()) {
    val look = model.look
    val view = look.artistsAs
    val narrow = LocalNarrow.current
    val (cols, rows) = look.artistGrid(narrow)
    if (artists.isEmpty() || view == "list" || view == "grid" && cols == 0 && rows == 0 && look.arSize == 100) return@BoxWithConstraints others()
    val edges = pageEdges()
    val bars = LocalBars.current
    val wide = maxWidth - pageSide * 2
    val size = look.arSize / 100f
    val covers = when (look.covers) { "s" -> 0.78f; "l" -> 1.35f; else -> 1f }
    if (view == "shelf") return@BoxWithConstraints Shelves(model, artists, wide, size * covers)
    val gap = if (view == "grid") (if (narrow) 14.dp else 22.dp) else if (narrow) 14.dp else if (view == "records") 20.dp else 16.dp
    fun fit(least: Dp) = max(1, ((wide + gap) / (least + gap)).toInt())
    // (the name and how many albums, under a round photo)
    val words = (if (narrow) 48.dp else 50.dp) * LocalDensity.current.fontScale.coerceAtLeast(1f)
    val own = view == "grid" && (cols > 0 || rows > 0)
    val down = when {
        own -> if (narrow) 18.dp else 24.dp
        view == "grid" -> if (narrow) 20.dp else 28.dp
        view == "records" -> if (narrow) 28.dp else 34.dp
        else -> gap
    }
    val high = maxHeight - edges.calculateTopPadding() - bars.calculateBottomPadding()
    val pic = if (own && rows > 0) ((high - down * (rows - 1)) / rows - words).coerceAtLeast(36.dp) else 0.dp
    val across = when {
        own -> if (cols > 0) cols else fit(pic).coerceAtMost(if (narrow) 8 else 12)
        view == "grid" -> fit(model.coverWidth * size)
        view == "records" -> fit((if (narrow) 108.dp else 132.dp) * covers * size)
        else -> fit((if (view == "glass") 150.dp else 152.dp) * covers * size)
    }
    val cell = (wide - gap * (across - 1)) / across
    LazyVerticalGrid(GridCells.Fixed(across), Modifier.fillMaxSize(), contentPadding = edges, horizontalArrangement = Arrangement.spacedBy(gap), verticalArrangement = Arrangement.spacedBy(down)) {
        items(artists, key = { it.key.ifEmpty { it.name } }) { a ->
            when (view) {
                "records" -> RecordCard(model, a, cell)
                "glass" -> GlassCard(model, a, cell)
                "posters" -> PosterCard(model, a, cell)
                else -> ArtistCard(model, a, if (pic > 0.dp) Modifier.height(pic + words) else Modifier, picture = if (pic > 0.dp) pic.coerceAtMost(cell) else null)
            }
        }
    }
}

private val ArtistEntry.first: Album get() = albums.firstOrNull { it.thumb.isNotEmpty() } ?: albums[0]
private val ArtistEntry.about: String get() = count(albums.size, "album")

/** A cover's colour; when that's nearly grey, its main one. */
@Composable
private fun hueOf(thumb: String): Hue = coverHues(LocalContext.current, thumb)?.let { f -> if (f.auto.s < 0.16f) f.more.firstOrNull() ?: f.auto else f.auto } ?: Hue(240f, 0.06f)

/** An artist to tap, or hold for their menu. */
@Composable
private fun Held(model: AppModel, a: ArtistEntry, modifier: Modifier, content: @Composable BoxScope.() -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Box(modifier.pressable({ model.openArtist(a) }) { menu = true }) { content() }
    if (menu) ArtistMenu(model, a) { menu = false }
}

internal fun AppModel.openArtist(a: ArtistEntry) = if (a.key.isNotEmpty()) open(Page.ArtistPage(a.key, a.name)) else open(Page.AlbumPage(a.albums[0]))

/** The cover square, a record in its colour looking out beside it, and two more of their albums behind. */
@Composable
private fun RecordCard(model: AppModel, a: ArtistEntry, cell: Dp) = Held(model, a, Modifier.padding(top = 12.dp)) {
    val first = a.first
    val disc = hueOf(first.thumb).at(0.42f)
    val side = cell * 0.83f
    Column {
        Box(
            Modifier.size(side).drawBehind {
                val r = size.width * 0.47f
                val mid = Offset(size.width * 0.73f, size.height / 2)
                drawCircle(disc, r, mid)
                val step = 3.5.dp.toPx()
                var x = step
                while (x < r) {
                    drawCircle(Color.Black.copy(alpha = 0.2f), x, mid, style = Stroke(1.dp.toPx()))
                    x += step
                }
                val shine = Color.White
                drawCircle(Brush.sweepGradient(0f to shine.copy(alpha = 0.36f), 0.08f to shine.copy(alpha = 0f), 0.3f to shine.copy(alpha = 0f), 0.42f to shine.copy(alpha = 0.22f), 0.55f to shine.copy(alpha = 0f), 0.9f to shine.copy(alpha = 0f), 1f to shine.copy(alpha = 0.36f), center = mid), r, mid)
                drawCircle(Color.White.copy(alpha = 0.19f), r, mid, style = Stroke(1.dp.toPx()))
            },
        ) {
            val back = a.albums.filter { it !== first }.take(2)
            for ((i, b) in back.withIndex().reversed()) CoverImage(
                b.thumb, 200,
                Modifier.fillMaxSize().graphicsLayer {
                    transformOrigin = TransformOrigin(0.5f, 1f)
                    translationY = -size.height * 0.13f * (i + 1)
                    scaleX = 1f - 0.08f * (i + 1)
                    scaleY = scaleX
                }.drawWithContent { drawContent(); drawRect(Color.Black.copy(alpha = 0.28f + 0.22f * i)) },
                4.dp, Icons.Artist,
            )
            CoverImage(first.thumb, 400, Modifier.fillMaxSize().border(1.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(4.dp)), 4.dp, Icons.Artist)
        }
        CardWords(a.name, if (a.albums.size > 1) a.about else "")
    }
}

/** A frosted card that glows with the cover. */
@Composable
private fun GlassCard(model: AppModel, a: ArtistEntry, cell: Dp) {
    val shape = RoundedCornerShape(24.dp)
    val lively = remember { ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(1.5f); timesAssign(ColorMatrix().apply { setToScale(0.6f, 0.6f, 0.6f, 1f) }) }) }
    Held(model, a, Modifier.clip(shape).background(Color(0xFF242427))) {
        val first = a.first
        if (first.thumb.isNotEmpty()) AsyncImage(Cover(first.thumb, 200), null, Modifier.matchParentSize().graphicsLayer { scaleX = 1.6f; scaleY = 1.6f }.blur(26.dp), contentScale = ContentScale.Crop, colorFilter = lively)
        Box(
            Modifier.matchParentSize().background(Brush.linearGradient(0f to Color.White.copy(alpha = 0.22f), 0.4f to Color.White.copy(alpha = 0.03f), 1f to Color.Black.copy(alpha = 0.2f)))
                .border(1.dp, Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.36f), Color.White.copy(alpha = 0.17f))), shape),
        )
        Column(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 20.dp, bottom = 15.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            val photo = (cell - 24.dp) * 0.62f
            CoverImage(first.thumb, 400, Modifier.size(photo).shadow(10.dp, CircleShape).border(3.dp, Color.White.copy(alpha = 0.25f), CircleShape).padding(3.dp), photo, Icons.Artist)
            Words(a.name, Modifier.fillMaxWidth().padding(top = 13.dp), 15.5f, 700, Color.White, 1, 1.3f, align = TextAlign.Center)
            Words(if (a.albums.size > 1 || first.genre.isEmpty()) a.about else first.genre, Modifier.fillMaxWidth(), 13f, color = Color.White.copy(alpha = 0.78f), lines = 1, align = TextAlign.Center)
        }
    }
}

/** How big a poster's name is, of the picture's width: its longest word, and all of it on two lines. */
internal fun posterSize(name: String): Float {
    fun long(s: String) = s.codePointCount(0, s.length)
    val word = name.split(Regex("\\s+")).maxOf(::long)
    return min(0.2f, min(1 / (word * 0.86f), 1.6f / (long(name) * 0.68f))).coerceAtLeast(0.085f)
}

/** A gig poster: some on paper, the others in the cover's colour. */
@Composable
private fun PosterCard(model: AppModel, a: ArtistEntry, cell: Dp) {
    val first = a.first
    val paper = remember(a.name) { a.name.codePoints().toArray().fold(7) { h, c -> (h * 31 + c) % 997 } % 3 == 0 }
    val ink = if (paper) Color(0xFF141210) else Color.White
    Held(model, a, Modifier.clip(RoundedCornerShape(4.dp)).background(if (paper) Color(0xFFEFE9DC) else hueOf(first.thumb).at(0.24f)).height(cell / 0.62f)) {
        val pad = (cell * 0.08f).coerceIn(6.dp, 12.dp)
        val small = cell < 130.dp
        val letters = (cell - pad * 2).value * posterSize(a.name) * if (small) 0.84f else 1f
        Column(Modifier.fillMaxSize().padding(pad)) {
            CoverImage(first.thumb, 400, Modifier.fillMaxWidth().aspectRatio(1f), 2.dp, Icons.Artist)
            // (sized to the poster, whatever size the phone's words are)
            val scale = LocalDensity.current.fontScale
            Words(a.name.uppercase(), Modifier.weight(1f).padding(top = if (small) 5.dp else 10.dp), letters / scale, 900, ink, 3, 0.98f, -0.04f * letters / scale)
            Row(
                Modifier.fillMaxWidth().alpha(0.75f).drawBehind { drawRect(ink, size = Size(size.width, 1.5.dp.toPx())) }.padding(top = 7.dp),
                Arrangement.spacedBy(8.dp),
            ) {
                if (!small) Words(first.genre, Modifier.weight(1f), 11.5f / scale, 600, ink, 1)
                Words(if (a.albums.size > 1 || first.year == 0) a.about else "${first.year}", size = 11.5f / scale, weight = 600, color = ink, lines = 1)
            }
        }
    }
}

// ---------- the shelf ----------

/** Who's pulled out of each shelf, by the first one on it. */
private val pulled = mutableStateMapOf<String, String>()

@Composable
private fun Shelves(model: AppModel, artists: List<ArtistEntry>, wide: Dp, size: Float) {
    val high = ((if (LocalNarrow.current) 184.dp else 190.dp) * size).coerceAtMost(wide * 0.7f)
    val per = max(2, 1 + ((wide - high - 12.dp) / ((43.dp * sqrt(size)).coerceAtLeast(26.dp) + 2.dp)).toInt())
    val spine = (wide - high - 10.dp) / (per - 1) - 2.dp
    val rows = remember(artists, per) { artists.chunked(per) }
    val side = pageSide
    val plank = Brush.verticalGradient(listOf(Colors.line2, Colors.raised))
    LazyColumn(Modifier.fillMaxSize(), contentPadding = pageEdges(12.dp)) {
        itemsIndexed(rows, key = { _, r -> r[0].key.ifEmpty { r[0].name } }) { i, row ->
            // (one of each row is out from the start)
            val out = row.firstOrNull { it.name == pulled[row[0].name] } ?: row[(i * 5 + 3) % row.size]
            Row(
                Modifier.fillMaxWidth().padding(bottom = 32.dp).height(high).drawBehind {
                    drawRect(plank, Offset(-side.toPx(), this.size.height), Size(this.size.width + side.toPx() * 2, 11.dp.toPx()))
                },
                Arrangement.spacedBy(2.dp), Alignment.Bottom,
            ) {
                for ((n, a) in row.withIndex()) Spine(model, a, a === out, high, spine, n == 0, n == row.lastIndex) { pulled[row[0].name] = a.name }
            }
        }
    }
}

/** An artist's spine on the shelf. A tap pulls it out, and then opens their page. */
@Composable
private fun Spine(model: AppModel, a: ArtistEntry, out: Boolean, high: Dp, wide: Dp, first: Boolean, last: Boolean, onPull: () -> Unit) {
    val thumb = a.first.thumb
    val k = (high.value / 184f).coerceIn(0.72f, 1.35f)
    val ease = tween<Dp>(280)
    val w by animateDpAsState(if (out) high else wide, ease, label = "spine")
    val h by animateDpAsState(if (out) high else high - ((a.name.length * 7) % 4 * 6 + 4).dp, ease, label = "spine's height")
    val foot by animateDpAsState(if (out) high else 34.dp * k, ease, label = "spine's picture")
    val start by animateDpAsState(if (!out || first) 0.dp else if (last) 10.dp else 5.dp, ease, label = "spine's left")
    val end by animateDpAsState(if (!out || last && !first) 0.dp else if (first) 10.dp else 5.dp, ease, label = "spine's right")
    val open by animateFloatAsState(if (out) 1f else 0f, tween(200), label = "pulled out")
    var menu by remember { mutableStateOf(false) }
    val scale = LocalDensity.current.fontScale
    Box(
        Modifier.padding(start = start, end = end).size(w, h).clip(RoundedCornerShape(3.dp)).background(hueOf(thumb).at(0.25f))
            .drawWithContent {
                drawContent()
                drawRect(Color.White.copy(alpha = 0.14f), size = Size(2.dp.toPx(), size.height))
                drawRect(Brush.horizontalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.36f)), size.width - 6.dp.toPx(), size.width), Offset(size.width - 6.dp.toPx(), 0f))
            }
            .pressable({ if (out) model.openArtist(a) else onPull() }) { menu = true }.semantics { contentDescription = a.name },
    ) {
        CoverImage(thumb, 400, Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(foot), 0.dp, Icons.Artist)
        if (open < 1f) Words(
            a.name, Modifier.fillMaxWidth().height(h).padding(top = 9.dp, bottom = 42.dp * k).alpha(1f - open).upwards().clearAndSetSemantics {},
            15f * k / scale, 700, Color.White, 1, 1.2f, align = TextAlign.End,
        )
        if (open > 0f) Column(
            Modifier.align(Alignment.BottomStart).width(high).alpha(open).background(Brush.verticalGradient(0f to Color.Transparent, 0.55f to Color.Black.copy(alpha = 0.8f), 1f to Color.Black.copy(alpha = 0.93f)))
                .padding(start = 12.dp, end = 12.dp, top = 54.dp * k, bottom = 10.dp).clearAndSetSemantics {},
        ) {
            Words(a.name, size = 18f * k, weight = 700, color = Color.White, lines = 1, line = 1.3f)
            if (a.albums.size > 1) Words(a.about, size = 13f, color = Color.White.copy(alpha = 0.77f), lines = 1)
        }
    }
    if (menu) ArtistMenu(model, a) { menu = false }
}

/** Turned to read from the bottom up. */
private fun Modifier.upwards() = layout { m, c ->
    val p = m.measure(Constraints(minWidth = c.maxHeight, maxWidth = c.maxHeight, maxHeight = c.maxWidth))
    layout(c.maxWidth, c.maxHeight) { p.place((c.maxWidth - p.width) / 2, (c.maxHeight - p.height) / 2) }
}.rotate(-90f)

// ---------- picking it ----------

/** The look and size of the artists, changed with the page behind (arLookPanel). */
@Composable
internal fun ArtistsLook(model: AppModel, onDone: () -> Unit) = Modal("Artists", onDone, aside = true, foot = { Btn("Done", kind = Kind.PRIMARY, onClick = onDone) }) {
    ArtistChoices(model) { name, hint, body ->
        LookRow(name) {
            Column {
                body()
                if (hint.isNotEmpty()) Words(hint, Modifier.padding(top = 5.dp), 12.5f, color = Colors.text3)
            }
        }
    }
    Words("It’s also in Customize › Library.", size = 12.5f, color = Colors.text3)
}

/** Each choice, in a [row] of its name, a hint and what to pick from. */
@Composable
internal fun ArtistChoices(model: AppModel, row: @Composable (String, String, @Composable () -> Unit) -> Unit) {
    val look = model.look
    val view = look.artistsAs
    val narrow = LocalNarrow.current
    val (cols, rows) = look.artistGrid(narrow)
    row("Look", "") { Seg(looks, view) { v -> model.customize { if (v == "list") it.copy(libView = v) else it.copy(libView = "covers", arView = v) } } }
    if (view == "list") return
    val own = view == "grid" && (cols > 0 || rows > 0)
    fun size(v: Float) = model.customize { l ->
        val sized = l.copy(arSize = (v / 5).roundToInt() * 5)
        if (view == "grid") sized.withArtistGrid(narrow, 0, 0) else sized
    }
    row("Size", if (own) "Your columns and rows set the size now. Move this to size them freely again." else "") {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            IconBtn(Icons.Minus, "Smaller", size = 36.dp, back = Colors.raised) { size(look.arSize - 10f) }
            Slide(look.arSize.toFloat(), Look.AR_SIZE.first.toFloat()..Look.AR_SIZE.last.toFloat(), "Size of the artists", Modifier.weight(1f)) { size(it) }
            IconBtn(Icons.Plus, "Bigger", size = 36.dp, back = Colors.raised) { size(look.arSize + 10f) }
            Words(if (own) "Auto" else "${look.arSize}%", Modifier.width(44.dp), 13f, color = Colors.text2, lines = 1, align = TextAlign.End)
        }
    }
    if (view != "grid") return
    fun some(most: Int) = listOf(0 to "Auto") + (1..most).map { it to "$it" }
    row("Columns", "") { Seg(some(if (narrow) Look.AR_COLS else Look.AR_COLS_WIDE), cols) { v -> model.customize { it.withArtistGrid(narrow, v, rows) } } }
    row("Rows on the screen", if (narrow) "For a small screen. A wider one, such as an open Fold, has its own." else "For a wide screen. A small one, such as a closed Fold, has its own.") {
        Seg(some(Look.AR_ROWS), rows) { v -> model.customize { it.withArtistGrid(narrow, cols, v) } }
    }
}
