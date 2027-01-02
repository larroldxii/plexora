package com.plexora.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.plexora.app.AppModel
import com.plexora.app.Load
import com.plexora.core.HomePart
import com.plexora.core.Pinned
import com.plexora.core.Track
import java.text.Collator
import kotlin.math.roundToInt

/** A slider, as the page's are (input[type=range]). */
@Composable
fun Slide(value: Float, range: ClosedFloatingPointRange<Float>, name: String, modifier: Modifier = Modifier, enabled: Boolean = true, set: (Float) -> Unit) {
    val accent = Colors.accent
    val track = Colors.track
    val span = range.endInclusive - range.start
    val change by rememberUpdatedState(set)
    fun at(x: Float, w: Int, r: Float) = range.start + ((x - r) / (w - 2 * r)).coerceIn(0f, 1f) * span
    Box(
        modifier.height(28.dp).fillMaxWidth().semantics {
            contentDescription = name
            progressBarRangeInfo = ProgressBarRangeInfo(value, range)
            setProgress { change(it.coerceIn(range)); true }
        }.pointerInput(range) { detectTapGestures { change(at(it.x, size.width, 8.dp.toPx())) } }
            .pointerInput(range) { detectHorizontalDragGestures { c, _ -> c.consume(); change(at(c.position.x, size.width, 8.dp.toPx())) } }
            .drawBehind {
                val r = 8.dp.toPx()
                val h = 6.dp.toPx()
                val x = r + (value.coerceIn(range) - range.start) / span * (size.width - 2 * r)
                val y = size.height / 2
                drawRoundRect(track, Offset(0f, y - h / 2), Size(size.width, h), CornerRadius(h / 2))
                drawRoundRect(accent, Offset(0f, y - h / 2), Size(x, h), CornerRadius(h / 2))
                drawCircle(accent, r, Offset(x, y))
            },
    )
}

/** A name over a choice, as in the windows that change a layout (.pl-look-row). */
@Composable
fun ColumnScope.LookRow(name: String, content: @Composable () -> Unit) = Column(Modifier.padding(bottom = 16.dp), Arrangement.spacedBy(8.dp)) {
    Words(name, size = 13f, color = Colors.text2)
    content()
}

/** Changes a section of Home. */
fun AppModel.changeHome(id: String, f: (HomePart) -> HomePart) = customize { l -> l.copy(home = l.home.map { if (it.id == id) f(it) else it }) }

/** The windows that change Home; [go] to another of them, or null when done. */
@Composable
fun HomeEditor(model: AppModel, e: HomeEdit, go: (HomeEdit?) -> Unit) = when (e) {
    HomeEdit.All -> Modal("Edit Home", { go(null) }, foot = { Btn("Done", kind = Kind.PRIMARY) { go(null) } }) {
        Words("Turn sections on or off and put them in order. ▦ changes a section's layout: a row or a grid, covers or a list, its rows and columns.", Modifier.padding(bottom = 6.dp), 12.5f, color = Colors.text2)
        HomeRows(model, go = go)
    }
    is HomeEdit.One -> LayoutSheet(model, e.id) { go(if (e.fromAll) HomeEdit.All else null) }
    is HomeEdit.Favourites -> FavouritePicker(model, e.artists) { go(if (e.fromAll) HomeEdit.All else null) }
}

/** Every section, on or off, in order, and each one's layout (homeRowsHtml). */
@Composable
fun HomeRows(model: AppModel, favourites: Boolean = true, go: (HomeEdit) -> Unit) {
    val all = model.look.home
    for ((i, h) in all.withIndex()) {
        val s = homeSection(h.id)
        val name = h.title ?: s.long
        ArrangeRow(s.icon, name, h.on, i, all.size, { by -> model.customize { l -> l.copy(home = l.home.moved(i, by)) } }) {
            Check("Show", h.on) { on -> model.changeHome(h.id) { it.copy(on = on) } }
            IconBtn(Icons.Grid, "Layout of $name", size = 32.dp) { go(HomeEdit.One(h.id, true)) }
        }
    }
    if (favourites) FlowRow(Modifier.padding(top = 14.dp), Arrangement.spacedBy(8.dp), Arrangement.spacedBy(8.dp)) {
        Btn("Favourite playlists", icon = Icons.Heart, small = true) { go(HomeEdit.Favourites(false, true)) }
        Btn("Favourite artists", icon = Icons.Heart, small = true) { go(HomeEdit.Favourites(true, true)) }
    }
}

fun <T> List<T>.moved(i: Int, by: Int): List<T> = toMutableList().apply { if (i + by in indices) add(i + by, removeAt(i)) }

/** Something to put in order: its name, what else there is to set, and arrows (.cu-item). */
@Composable
fun ArrangeRow(icon: androidx.compose.ui.graphics.vector.ImageVector, name: String, on: Boolean, i: Int, of: Int, move: (Int) -> Unit, choices: (@Composable () -> Unit)? = null, controls: @Composable () -> Unit = {}) = Column(Modifier.fillMaxWidth().found(name).ruled(i == of - 1).padding(vertical = 10.dp), Arrangement.spacedBy(8.dp)) {
    val under = LocalNarrow.current || LocalTight.current
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(if (under) 8.dp else 12.dp), Alignment.CenterVertically) {
        Icon(icon, null, Modifier.size(20.dp), if (on) Colors.text2 else Colors.text3)
        Words(name, Modifier.weight(1f), 14f, 500, if (on) Colors.text else Colors.text3)
        if (!under) choices?.invoke()
        controls()
        Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            IconBtn(Icons.Up, "Move $name up", size = 32.dp, enabled = i > 0) { move(-1) }
            IconBtn(Icons.Down, "Move $name down", size = 32.dp, enabled = i < of - 1) { move(1) }
        }
    }
    // (under the name where there's little room)
    if (under && choices != null) Box(Modifier.padding(start = 28.dp)) { choices() }
}

/** A section's layout, changed while it's seen on Home behind (hsEdit). */
@Composable
private fun LayoutSheet(model: AppModel, id: String, onDone: () -> Unit) {
    val part = model.look.home.first { it.id == id }
    val def = homeSection(id)
    val l = HomeLook(part, LocalNarrow.current)
    fun set(f: (HomePart) -> HomePart) = model.changeHome(id, f)
    fun dim(key: String, v: Float) = set { p ->
        val x = ((v * 20).roundToInt() / 20f).coerceIn(l.range(key))
        when (key) { "size" -> p.copy(size = x, cols = null); "wide" -> p.copy(wide = x, cols = 0); else -> p.copy(tall = x) }
    }

    Modal(part.title ?: def.name, onDone, aside = true, foot = {
        Btn("Usual layout", kind = Kind.GHOST) { set { HomePart(id, it.on) } }
        Btn("Done", kind = Kind.PRIMARY, onClick = onDone)
    }) {
        @Composable
        fun Slider(key: String, name: String, less: String, more: String, value: Float) = LookRow(name) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                IconBtn(Icons.Minus, less, size = 36.dp, back = Colors.raised) { dim(key, value - 0.1f) }
                Slide(value, l.range(key), name, Modifier.weight(1f)) { dim(key, it) }
                IconBtn(Icons.Plus, more, size = 36.dp, back = Colors.raised) { dim(key, value + 0.1f) }
                Words("${(value * 100).roundToInt()}%", Modifier.width(44.dp), 13f, color = Colors.text2, align = TextAlign.End)
            }
        }
        LookRow("Name") {
            var name by remember { mutableStateOf(part.title.orEmpty()) }
            Field(name, { n -> name = n.take(60); set { it.copy(title = n.trim().take(60).ifEmpty { null }) } }, Modifier.fillMaxWidth(), def.name, "Name")
        }
        val flow = def.kind == "flow"
        if (flow) {
            Slider("size", "Size", "Smaller", "Bigger", l.size)
            LookRow("Shows") { Seg(listOf("pl" to "Playlists", "ar" to "Artists", "al" to "Albums"), l.src) { v -> set { it.copy(src = v) } } }
            LookRow("Tap the middle cover") { Seg(listOf("open" to "Opens it", "menu" to "Flips it over", "play" to "Plays it"), l.tap) { v -> set { it.copy(tap = v) } } }
            if (l.tap == "menu") LookRow("Pop-up") { Seg(listOf("clear" to "Glass", "black" to "Black glass", "color" to "Cover’s colour"), l.glass) { v -> set { it.copy(glass = v) } } }
            LookRow("Which") { Seg(listOf("fav" to "Favourites", "all" to "All"), l.pick) { v -> set { it.copy(pick = v) } } }
            LookRow("Heading") { Seg(listOf("on" to "Show", "off" to "Hide"), if (l.head) "on" else "off") { v -> set { it.copy(head = v) } } }
            LookRow("Names") { Seg(listOfNotNull("on" to "Under", if (l.head) "top" to "In the title" else null, "off" to "Hide"), l.cap) { v -> set { it.copy(cap = v) } } }
            if (l.cap == "on") LookRow("Details") { Seg(listOf("on" to "Show", "off" to "Hide"), if (l.sub) "on" else "off") { v -> set { it.copy(sub = v) } } }
        } else {
            Slider("tall", "Height", "Shorter", "Taller", l.tall)
            Slider("wide", "Width", "Narrower", "Wider", l.wide)
            if ("look" in def.can) LookRow("Style") { Seg(listOf(true to "Row", false to "Grid"), l.row) { v -> set { it.copy(look = if (v) "row" else "grid") } } }
            if ("card" in def.can) LookRow("Show as") { Seg(listOf(false to "Covers", true to "List"), l.list) { v -> set { it.copy(card = if (v) "list" else "cover", tall = if (v) it.tall else it.tall?.coerceAtMost(2f)) } } }
            if ("rows" in def.can) LookRow("Rows") { Seg((1..6).map { it to "$it" }, l.rows) { v -> set { it.copy(rows = v) } } }
            if ("cols" in def.can) LookRow(if (l.row) "Across the screen" else "Columns") { Seg(listOf(0 to "Auto") + (1..if (def.kind == "hero") 3 else 6).map { it to "$it" }, l.cols) { v -> set { it.copy(cols = v) } } }
            LookRow("Scroll style") { Seg(homeMoves, if (l.row) l.move.orEmpty() else "") { v -> set { if (v.isEmpty()) it.copy(move = null) else it.copy(move = v, look = "row") } } }
        }
        Words(
            if (flow) (if (l.src == "al" && l.pick == "fav") "Favourite albums: the ones with ♥ on their page. " else "") +
                "Size makes the covers bigger or smaller. Shows and Which: what it flips through (All: A to Z). Heading: the row with its name and ⋮ (hidden: hold the covers for its menu). Names: the middle cover’s name under it, in place of the section’s title, or not at all. Details: the line under the name. Swipe to flip, tap a side cover to bring it to the middle, tap the middle one to open it, play it, or flip it over (its first songs, with Play, Shuffle and Open); hold for the section’s menu. What’s playing has a marker, and Cover Flow starts on it."
            else "Scroll style: how the cards move as the row is scrolled${if (l.row) "" else " (choosing one makes this a Row, as a Grid doesn’t scroll sideways)"}. " +
                (if (l.row) "A row scrolls sideways. Rows: how many rows it has. Across the screen: how many show before the rest scrolls on (Auto: the usual size)." else "A grid: ${count(l.rows, "row")}, ${if (l.cols > 0) count(l.cols, "column") else "as many columns as fit"}, with nothing to scroll sideways.") +
                (if (l.list && "card" in def.can) " Height makes the pictures bigger or smaller; names go under them when there’s no room beside. Width makes the cards wider or narrower." else " Height makes its cards taller or shorter; Width makes them wider or narrower."),
            size = 12.5f, color = Colors.text3,
        )
    }
}

/** Picks favourites from a list, with a search box when it's long. They show in the order they're picked (favPick). */
@Composable
internal fun FavouritePicker(model: AppModel, artists: Boolean, onDone: () -> Unit) {
    val albums by model.albums.collectAsState()
    val playlists by model.playlists.collectAsState()
    val all = remember(albums, playlists, artists) {
        if (artists) artistsOf((albums as? Load.Ready)?.value.orEmpty()).map { Triple(Pinned.artist(it.name), count(it.albums.size, "album"), it.albums[0].thumb) }
        else (playlists as? Load.Ready)?.value.orEmpty().map { Triple(Pinned.playlist(it), count(it.songs, "song"), it.thumb) }
    }
    var q by remember { mutableStateOf("") }
    val favs = model.favourites
    val order = remember { Collator.getInstance() }
    val shown = remember(all, q, favs) {
        val mine = if (artists) favs.ar else favs.pl
        all.filter { q.isBlank() || it.first.name.contains(q.trim(), true) }.sortedWith(compareBy<Triple<Pinned, String, String>> { mine.indexOf(it.first.id).let { i -> if (i < 0) Int.MAX_VALUE else i } }.then { a, b -> order.compare(a.first.name, b.first.name) }).take(300)
    }
    Modal(if (artists) "Favourite artists" else "Favourite playlists", onDone, scrolls = false, foot = { Btn("Done", kind = Kind.PRIMARY, onClick = onDone) }) {
        if (all.size > 10) Field(q, { q = it }, Modifier.fillMaxWidth().padding(bottom = 10.dp), if (artists) "Find an artist" else "Find a playlist")
        LazyColumn(Modifier.weight(1f, false), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            if (shown.isEmpty()) item { Words(if (all.isEmpty()) if (artists) "There are no artists yet." else "There are no playlists yet." else "Nothing matches.", color = Colors.text2) }
            items(shown, key = { it.first.id }) { (p, about, thumb) ->
                val on = p in favs
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable { model.keepFavourite(p) }.semantics { contentDescription = "${p.name}, ${if (on) "a favourite" else "not a favourite"}" }.padding(vertical = 6.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                    CoverImage(thumb, 200, Modifier.size(42.dp), if (artists) 21.dp else 6.dp, if (artists) Icons.Artist else Icons.Playlist)
                    Column(Modifier.weight(1f)) {
                        Words(p.name, size = 14.5f, weight = 600, lines = 1)
                        Words(about, size = 12.5f, color = Colors.text2)
                    }
                    Box(Modifier.size(34.dp), Alignment.Center) { Icon(if (on) Icons.HeartFull else Icons.Heart, null, Modifier.size(20.dp), if (on) Colors.accentText else Colors.text3) }
                }
            }
        }
        Words("Tap ♥ to keep ${if (artists) "an artist" else "a playlist"} on Home. They show in the order you pick them.", Modifier.padding(top = 8.dp), 12.5f, color = Colors.text3)
    }
}

/** A section's ⋮ (hsMenu). */
@Composable
internal fun SectionMenu(model: AppModel, part: HomePart, title: String, songs: List<Track>, onEdit: (HomeEdit) -> Unit, onLayout: () -> Unit, onTurn: () -> Unit, onClose: () -> Unit) {
    val id = part.id
    val flow = homeSection(id).kind == "flow"
    val shown = model.look.home.filter { it.on }
    val at = shown.indexOfFirst { it.id == id }
    fun move(by: Int) = model.customize { l ->
        val a = l.home.indexOfFirst { it.id == id }
        val b = l.home.indexOfFirst { it.id == shown[at + by].id }
        l.copy(home = l.home.toMutableList().apply { add(b, removeAt(a)) })
    }
    Menu(
        title, "",
        buildList {
            if (songs.isNotEmpty()) {
                add(MenuItem(Icons.Play, "Play all") { model.player.play(songs, 0) })
                add(MenuItem(Icons.Shuffle, "Shuffle") { model.player.play(songs, null, shuffle = true) })
            }
            if (id == "favorites") add(MenuItem(Icons.Heart, "Choose playlists…") { onEdit(HomeEdit.Favourites(false)) })
            if (id == "favArtists" || id == "newMusic") add(MenuItem(Icons.Heart, "Choose artists…") { onEdit(HomeEdit.Favourites(true)) })
            if (id == "rediscover") add(MenuItem(Icons.Shuffle, "Pick other albums", onClick = onTurn))
            if (id == "mixes") add(MenuItem(Icons.Sync, "Make new mixes", about = "Around other artists you play") { model.newMixes() })
            add(MenuItem(Icons.Grid, "Size and layout…", about = if (flow) "Size, what it shows, heading and names" else "Bigger or smaller, row or grid, rows, columns", onClick = onLayout))
            if (at > 0) add(MenuItem(Icons.Up, "Move up") { move(-1) })
            if (at in 0 until shown.lastIndex) add(MenuItem(Icons.Down, "Move down") { move(1) })
            add(MenuItem(Icons.Close, "Hide this section") {
                model.changeHome(id) { it.copy(on = false) }
                model.say("$title is hidden. Edit Home at the bottom brings it back.") { model.changeHome(id) { it.copy(on = true) } }
            })
            add(MenuItem(Icons.Plus, "Add or change sections…") { onEdit(HomeEdit.All) })
        },
        onClose,
    )
}
