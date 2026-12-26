package com.plexora.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.plexora.app.AppModel
import com.plexora.app.Banner
import com.plexora.app.Load
import com.plexora.app.Page
import com.plexora.core.HomePart
import com.plexora.core.Look
import com.plexora.core.SavedLook
import com.plexora.core.Shades
import kotlin.math.roundToInt

private class Part(val id: String, val icon: ImageVector, val title: String, val about: String)

private val parts = listOf(
    Part("colours", Icons.Palette, "Colours", "The accent colour, the background, and a colour for each part"),
    Part("looks", Icons.Copies, "Saved looks", "Keep how everything looks under a name, and switch"),
    Part("player", Icons.Up, "Player", "The full-screen player's colour and tabs, and the small player"),
    Part("buttons", Icons.Play, "Player buttons", "Where each one goes, and their order"),
    Part("bar", Icons.Menu, "Bottom bar", "Its buttons, their order, and the page Plexora opens on"),
    Part("banner", Icons.Image, "Home banner", "Your own picture or video across the top of Home"),
    Part("home", Icons.Home, "Home sections", "What shows on Home, its order and layout"),
    Part("menus", Icons.More, "Menus", "How the menus that come up look and are laid out"),
    Part("pages", Icons.Album, "Covers and pages", "How big covers are, and what's behind an album or playlist"),
)

fun customizeTitle(part: String) = parts.find { it.id == part }?.title ?: "Customize"

@Composable
fun CustomizePage(model: AppModel, part: String) {
    when (part) {
        "colours" -> Colours(model)
        "looks" -> Looks(model)
        "player" -> PlayerPart(model)
        "buttons" -> Buttons(model)
        "bar" -> BarPart(model)
        "banner" -> BannerPart(model)
        "home" -> HomeParts(model)
        "menus" -> MenusPart(model)
        "pages" -> PagesPart(model)
        else -> LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(gap)) {
            items(parts) { p -> ItemRow(p.title, p.about, lead = { Icon(p.icon, null) }, lines = 2) { model.open(Page.Customize(p.id)) } }
            item {
                ItemRow("Reset everything", "Back to how Plexora comes. Your saved looks stay.", lead = { Icon(Icons.Repeat, null) }) {
                    val was = model.look
                    model.customize { Look() }
                    model.say("Everything is back to how it came.") { model.customize { was } }
                }
            }
        }
    }
}

@Composable
private fun Plain(content: @Composable () -> Unit) = Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(gap)) { content() }

@Composable
private fun Toggle(title: String, about: String, on: Boolean, set: (Boolean) -> Unit) = ItemRow(title, about, lines = 3, trail = { Switch(on, set) }) { set(!on) }

@Composable
private fun Note(text: String) = Text(text, Modifier.padding(8.dp), color = Colors.text2, style = MaterialTheme.typography.bodyMedium)

// ---------- colours ----------

private val accents = listOf(
    "#2f6fed" to "Blue", "#8b5cf6" to "Purple", "#d946ef" to "Magenta", "#ec4899" to "Pink", "#ef4444" to "Red", "#f97316" to "Orange",
    "#eab308" to "Yellow", "#22c55e" to "Green", "#14b8a6" to "Teal", "#06b6d4" to "Cyan", "#64748b" to "Slate",
)

private fun colorOf(hex: String) = solid(Shades.rgb(hex))

@Composable
internal fun Swatch(hex: String, name: String, on: Boolean, onClick: () -> Unit) = Box(
    Modifier.size(48.dp).clip(CircleShape).clickable(onClick = onClick).semantics { contentDescription = name; selected = on }.padding(5.dp)
        .background(colorOf(hex), CircleShape).then(if (on) Modifier.border(3.dp, Colors.text, CircleShape) else Modifier),
    contentAlignment = Alignment.Center,
) { if (on) Icon(Icons.Check, null, Modifier.size(18.dp), tint = solid(Shades.readsOn(Shades.rgb(hex)))) }

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Swatches(value: String, set: (String) -> Unit) = FlowRow(Modifier.padding(horizontal = 4.dp)) {
    for ((hex, name) in accents) Swatch(hex, name, hex == value) { set(hex) }
}

private val colourParts = listOf(
    Triple("bg", "Background", "Behind every page"),
    Triple("dock", "Small player", "The song playing, above the bottom bar"),
    Triple("bar", "Bottom bar", ""),
    Triple("card", "Cards and menus", ""),
    Triple("text", "Text", "Where it can't be read on a colour, Plexora uses black or white"),
)

@Composable
private fun Colours(model: AppModel) = Plain {
    val look = model.look
    var picking by remember { mutableStateOf<String?>(null) }
    SectionTitle("Accent colour")
    Swatches(look.accent) { c -> model.customize { it.copy(accent = c) } }
    ItemRow("Any colour", if (accents.none { it.first == look.accent }) "In use: ${look.accent}" else "For switches, sliders and what's playing", lead = { Dot(look.accent) }) { picking = "accent" }
    SectionTitle("Background")
    val bases = listOf(
        Choice("dark", "Dark"), Choice("black", "Black", "Suits OLED screens"), Choice("dim", "Dim", "A softer grey"), Choice("tint", "Tinted", "A dark shade of your accent colour"),
    )
    Pick("Background", bases, look.base) { b -> model.customize { it.copy(base = b, colors = it.colors - "bg") } }
    SectionTitle("Colours of your own")
    Note("Words and buttons follow each colour, so they stay readable.")
    for ((id, name, about) in colourParts) {
        val own = look.colors[id]
        ItemRow(
            name, own ?: about, lines = 2, lead = { Dot(own) },
            trail = { if (own != null) Action(Icons.Close, "Use the usual colour for $name", tint = Colors.text2) { model.customize { it.copy(colors = it.colors - id) } } },
        ) { picking = id }
    }
    SectionTitle("From the cover")
    Pick(
        "Bars in the colour of what's playing",
        listOf(Choice("off", "Off"), Choice("player", "The small player"), Choice("all", "The small player and the bottom bar")), look.glassTint,
    ) { v -> model.customize { it.copy(glassTint = v) } }
    picking?.let { id ->
        val now = if (id == "accent") look.accent else look.colors[id] ?: Shades.page(look).let { if (id == "text") it.text else if (id == "card") it.surface else it.bg }.let { "#%06x".format(it) }
        ColorDialog(if (id == "accent") "Accent colour" else colourParts.first { it.first == id }.second, now, { picking = null }) { c ->
            model.customize { if (id == "accent") it.copy(accent = c) else it.copy(colors = it.colors + (id to c)) }
        }
    }
}

@Composable
private fun Dot(hex: String?) = Box(
    Modifier.size(28.dp).then(if (hex != null) Modifier.background(colorOf(hex), CircleShape) else Modifier).border(1.5.dp, Colors.text3, CircleShape),
)

/** Any colour, by its hue, strength and lightness or its number. [other]: a way to not have one. */
@Composable
fun ColorDialog(title: String, start: String, onClose: () -> Unit, other: String = "", onOther: () -> Unit = {}, onPick: (String) -> Unit) {
    val first = remember { Tone.of(colorOf(start).rgb or 0xFF000000.toInt()) }
    var h by remember { mutableFloatStateOf(first.h) }
    var s by remember { mutableFloatStateOf(first.s) }
    var l by remember { mutableFloatStateOf(first.l) }
    var text by remember { mutableStateOf(start) }
    fun set(tone: Tone) {
        h = tone.h
        s = tone.s
        l = tone.l
        text = "#%06x".format(tone.color() and 0xFFFFFF)
    }
    val typed = text.trim().lowercase().let { if (it.startsWith("#")) it else "#$it" }.takeIf { Regex("#[0-9a-f]{6}").matches(it) }
    AlertDialog(
        onClose, modifier = fieldDialogWidth, properties = fieldDialog,
        title = { Text(title) },
        text = {
            Column {
                Column(Modifier.weight(1f, false).verticalScroll(rememberScrollState())) {
                    Box(Modifier.fillMaxWidth().height(56.dp).background(colorOf(typed ?: start), RoundedCornerShape(12.dp)))
                    Swatches(typed.orEmpty()) { set(Tone.of(colorOf(it).rgb or 0xFF000000.toInt())); text = it }
                    for ((name, value, top) in listOf(Triple("Colour", h, 360f), Triple("Strength", s, 100f), Triple("Lightness", l, 100f))) {
                        Text(name, style = MaterialTheme.typography.labelLarge)
                        Slider(value.coerceIn(0f, top), { v -> set(if (name == "Colour") Tone(v, s, l) else if (name == "Strength") Tone(h, v, l) else Tone(h, s, v)) }, Modifier.semantics { contentDescription = name }, valueRange = 0f..top)
                    }
                }
                OutlinedTextField(text, { t ->
                    text = t
                    Regex("#?[0-9a-fA-F]{6}").matchEntire(t.trim())?.let { m -> Tone.of(colorOf("#" + m.value.removePrefix("#")).rgb or 0xFF000000.toInt()).let { h = it.h; s = it.s; l = it.l } }
                }, Modifier.fillMaxWidth(), label = { Text("Its number") }, singleLine = true)
            }
        },
        confirmButton = { TextButton({ onClose(); typed?.let(onPick) }, enabled = typed != null) { Text("Use it") } },
        dismissButton = { Row { if (other.isNotEmpty()) TextButton({ onClose(); onOther() }) { Text(other) }; TextButton(onClose) { Text("Cancel") } } },
    )
}

// ---------- saved looks ----------

@Composable
private fun Looks(model: AppModel) {
    var naming by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf<SavedLook?>(null) }
    var menu by remember { mutableStateOf<SavedLook?>(null) }
    val saved = model.savedLooks
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(gap)) {
        item {
            Note("A look is everything on the Customize page. Save this one, change things as you like, and come back to it with a tap.")
            Button({ naming = true }, Modifier.padding(8.dp)) { Text("Save this look") }
        }
        items(saved) { l ->
            val on = l.look == model.look
            ItemRow(
                l.name, if (on) "In use" else "Tap to use it", lead = { Preview(l.look) }, highlight = on,
                trail = { Action(Icons.More, "More about ${l.name}") { menu = l } },
            ) {
                val was = model.look
                model.customize { l.look }
                model.say("Now using ${l.name}") { model.customize { was } }
            }
        }
    }
    fun save(name: String) = model.saveLooks(saved.filter { !it.name.equals(name.trim(), true) } + SavedLook(name.trim(), model.look))
    if (naming) NameDialog("Save this look", "Look ${saved.size + 1}", "Save", { naming = false }) { save(it) }
    renaming?.let { l -> NameDialog("Rename", l.name, "Rename", { renaming = null }) { n -> model.saveLooks(saved.map { if (it === l) SavedLook(n.trim(), l.look) else it }) } }
    menu?.let { l ->
        Menu(
            l.name, "",
            listOf(
                MenuItem(Icons.Edit, "Rename") { renaming = l },
                MenuItem(Icons.Copies, "Save the look you have now over it") { model.saveLooks(saved.map { if (it === l) SavedLook(l.name, model.look) else it }) },
                MenuItem(Icons.Trash, "Delete", danger = true) {
                    model.saveLooks(saved - l)
                    model.say("Deleted ${l.name}") { model.saveLooks(saved) }
                },
            ),
            { menu = null },
        )
    }
}

/** A small picture of a look: its background, a card and its accent. */
@Composable
private fun Preview(look: Look) {
    val page = remember(look) { Shades.page(look) }
    val bar = remember(look) { Shades.bar(look, "bar") }
    Column(Modifier.size(34.dp, 52.dp).clip(RoundedCornerShape(6.dp)).background(solid(page.bg)).border(1.dp, Colors.text3, RoundedCornerShape(6.dp)).padding(1.dp), Arrangement.SpaceBetween) {
        Box(Modifier.padding(4.dp).fillMaxWidth().height(5.dp).background(solid(page.text), CircleShape))
        Box(Modifier.padding(horizontal = 4.dp).fillMaxWidth().height(12.dp).background(solid(page.raised), RoundedCornerShape(3.dp)))
        Box(Modifier.padding(horizontal = 4.dp).size(12.dp, 6.dp).background(solid(page.accent), CircleShape))
        Box(Modifier.fillMaxWidth().height(8.dp).background(solid(bar.bg)))
    }
}

// ---------- the player ----------

@Composable
private fun PlayerPart(model: AppModel) = Plain {
    val look = model.look
    SectionTitle("Full-screen player")
    Pick(
        "Colour behind it",
        listOf(Choice("cover", "From the cover"), Choice("accent", "Your accent colour"), Choice("plain", "Plain"), Choice("black", "Black")), look.npColor,
    ) { v -> model.customize { it.copy(npColor = v) } }
    val colored = model.albumColors
    if (colored.isNotEmpty()) ItemRow("Forget the colours of ${count(colored.size, "album")}", "The ones you gave a colour of their own in the player", lines = 2, lead = { Icon(Icons.Close, null) }) {
        model.keepAlbumColors(emptyMap())
        model.say("Every album has the usual colour again") { model.keepAlbumColors(colored) }
    }
    Toggle("Tabs along the bottom", "Up next, Lyrics and the rest. Off, an arrow there opens them.", look.npTabs) { on -> model.customize { it.copy(npTabs = on) } }
    var visuals by remember { mutableStateOf(false) }
    ItemRow("Visualizer", model.visual?.title ?: "Off. Hold the cover in the player to turn it on.", lines = 2) { visuals = true }
    if (visuals) VisualMenu(model) { visuals = false }
    SectionTitle("Small player")
    Pick(
        "Its buttons",
        listOf(Choice("next", "Play and next"), Choice("both", "Previous, play and next"), Choice("play", "Play"), Choice("none", "None")), look.miniBtns,
    ) { v -> model.customize { it.copy(miniBtns = v) } }
    Pick(
        "A tap on it", listOf(Choice("open", "Opens the full-screen player"), Choice("play", "Plays or pauses", "Swipe it up to open the full-screen player")), look.miniTap,
    ) { v -> model.customize { it.copy(miniTap = v) } }
    Toggle("Cast button", "", look.miniCast) { on -> model.customize { it.copy(miniCast = on) } }
    Toggle("Sleep timer button", "", look.miniSleep) { on -> model.customize { it.copy(miniSleep = on) } }
    Note("Swipe the small player sideways to skip, or up to open the full-screen player.")
}

/** A list whose rows are moved by their handles. */
@Composable
private fun <T> Moving(list: List<T>, id: (T) -> String, name: (T) -> String, onMoved: (List<T>) -> Unit, before: LazyListScope.() -> Unit, row: @Composable (T, Modifier) -> Unit) {
    val state = rememberLazyListState()
    var dragged by remember { mutableStateOf<List<T>?>(null) }
    val shown = dragged ?: list
    val mover = rememberRowMover(state, onDone = {
        dragged?.let(onMoved)
        dragged = null
    }) { from, to ->
        val a = shown.indexOfFirst { id(it) == from }
        val b = shown.indexOfFirst { id(it) == to }
        (a >= 0 && b >= 0).also { if (it) dragged = shown.toMutableList().apply { add(b, removeAt(a)) } }
    }
    LazyColumn(Modifier.fillMaxSize(), state, contentPadding = PaddingValues(gap)) {
        before()
        items(shown, key = { id(it) }) { x ->
            Row(Modifier.moving(mover, id(x)), verticalAlignment = Alignment.CenterVertically) {
                MoveHandle(mover, id(x), name(x))
                row(x, Modifier.weight(1f))
            }
        }
    }
}

private val spots = listOf(
    Choice("row", "Under the song's name"), Choice("bar", "Between the times"), Choice("top", "Top right"), Choice("tab", "A tab along the bottom"), Choice("menu", "In the ⋮ menu"), Choice("off", "Hidden"),
)

@Composable
private fun Buttons(model: AppModel) {
    var placing by remember { mutableStateOf<String?>(null) }
    // (stars and the format have no room to be a tab, and the song's menu always has them)
    fun choices(id: String) = when (id) {
        "like", "format" -> spots.filter { it.value != "tab" }
        else -> spots
    }
    Moving(
        model.look.np, { it.id }, { spotTitle(it.id) }, { l -> model.customize { it.copy(np = l) } },
        { item { Note("Tap a button to put it somewhere else. Drag it by its handle to change the order.") } },
    ) { x, m ->
        ItemRow(spotTitle(x.id), spots.first { it.value == x.at }.name, m, lead = { Icon(spotIcon(x.id), null, tint = if (x.at == "off") Colors.text3 else Colors.text) }) { placing = x.id }
    }
    placing?.let { id ->
        val now = model.look.np.first { it.id == id }.at
        Menu(spotTitle(id), "", choices(id).map { c ->
            MenuItem(if (c.value == now) Icons.Check else Icons.Blank, c.name) { model.customize { l -> l.copy(np = l.np.map { if (it.id == id) it.copy(at = c.value) else it }) } }
        }, { placing = null })
    }
}

@Composable
private fun BarPart(model: AppModel) {
    val look = model.look
    val shown = look.bar.count { it.on }
    fun set(id: String, on: Boolean) = when {
        on && shown >= Look.BAR_MAX -> model.say("The bar has room for ${Look.BAR_MAX} buttons. Turn another one off first.")
        !on && shown == 1 -> model.say("The bar needs at least one button.")
        else -> model.customize { l -> l.copy(bar = l.bar.map { if (it.id == id) it.copy(on = on) else it }) }
    }
    Moving(
        look.bar, { it.id }, { b -> places.first { it.id == b.id }.title }, { l -> model.customize { it.copy(bar = l) } },
        {
            item {
                Toggle("Names under the buttons", "", look.barLabels) { on -> model.customize { it.copy(barLabels = on) } }
                Pick("Plexora opens on", Look.STARTS.map { s -> Choice(s, places.first { it.id == s }.title) }, look.start) { s -> model.customize { it.copy(start = s) } }
                SectionTitle("Buttons")
            }
        },
    ) { b, m ->
        val p = places.first { it.id == b.id }
        ItemRow(p.title, p.about, m, lead = { Icon(p.icon, null, tint = if (b.on) Colors.text else Colors.text3) }, trail = { Switch(b.on, { set(b.id, it) }) }) { set(b.id, !b.on) }
    }
}

// ---------- menus ----------

@Composable
private fun MenusPart(model: AppModel) = Plain {
    val look = model.look
    var trying by remember { mutableStateOf(false) }
    Note("For the menus you open with \u22ee or by holding something.")
    Pick(
        "Colour", listOf(Choice("dark", "As the page"), Choice("clear", "Clear", "What's behind shows through"), Choice("black", "Black"), Choice("color", "The cover's", "From what the menu is about, or the song playing")), look.popLook,
    ) { v -> model.customize { it.copy(popLook = v) } }
    Pick(
        "Layout",
        listOf(
            Choice("list", "List"), Choice("quick", "Three big buttons", "The first three choices on top, the rest under them"), Choice("two", "Two columns"), Choice("song", "Cover on top", "What it's about, with its cover"),
            Choice("bubble", "Bubble", "Small, in the middle of the screen"), Choice("strip", "Row of icons", "Tap an icon to see what it does, then tap its name"),
        ),
        look.popLayout,
    ) { v -> model.customize { it.copy(popLayout = v) } }
    val layouts = listOf(
        Choice("same", "As the others"), Choice("list", "List"), Choice("quick", "Three big buttons"), Choice("two", "Two columns"), Choice("song", "Cover on top"), Choice("bubble", "Bubble"), Choice("strip", "Row of icons"),
    )
    Pick("Layout of Add to playlist", layouts, look.popPl) { v -> model.customize { it.copy(popPl = v) } }
    Pick("Layout of Guest DJ", layouts, look.popDj) { v -> model.customize { it.copy(popDj = v) } }
    Pick("Size", listOf(Choice("s", "Small"), Choice("m", "Medium"), Choice("l", "Large")), look.popSize) { v -> model.customize { it.copy(popSize = v) } }
    Pick("Corners", listOf(Choice("soft", "Slightly round"), Choice("round", "Round"), Choice("extra", "Extra round")), look.popRound) { v -> model.customize { it.copy(popRound = v) } }
    Pick("Icons", listOf(Choice("plain", "Plain"), Choice("color", "Coloured"), Choice("none", "None")), look.popIcons) { v -> model.customize { it.copy(popIcons = v) } }
    Pick("Behind it", listOf(Choice("dim", "Darker"), Choice("clear", "As it is")), look.popBehind) { v -> model.customize { it.copy(popBehind = v) } }
    Button({ trying = true }, Modifier.padding(8.dp)) { Text("Try a menu") }
    if (trying) {
        val none = { }
        Menu(
            "A menu", "This is how they look now",
            listOf(
                MenuItem(Icons.Queue, "Play next", onClick = none), MenuItem(Icons.Plus, "Add to queue", onClick = none), MenuItem(Icons.Playlist, "Add to playlist", onClick = none),
                MenuItem(Icons.Album, "Go to album", onClick = none), MenuItem(Icons.Artist, "Go to artist", onClick = none), MenuItem(Icons.Share, "Share", onClick = none),
            ),
            { trying = false },
        )
    }
}

// ---------- Home ----------

private val moves = listOf(
    "" to "Plain", "spot" to "Spotlight", "deck" to "Deck", "curve" to "Curved wall", "ferris" to "Ferris wheel", "fold" to "Folding doors",
    "wave" to "Wave", "focus" to "Focus", "rise" to "Rise", "elastic" to "Elastic", "zip" to "Zipper",
)

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
private fun HomeParts(model: AppModel) {
    var editing by remember { mutableStateOf<String?>(null) }
    fun change(id: String, f: (HomePart) -> HomePart) = model.customize { l -> l.copy(home = l.home.map { if (it.id == id) f(it) else it }) }
    Moving(
        model.look.home, { it.id }, { it.title ?: homeSection(it.id).title }, { l -> model.customize { it.copy(home = l) } },
        { item { Note("Tap a section to change its layout or its name. Drag it by its handle to move it.") } },
    ) { h, m ->
        val s = homeSection(h.id)
        ItemRow(
            h.title ?: s.title, s.about, m, lead = { Icon(s.icon, null, tint = if (h.on) Colors.text else Colors.text3) },
            trail = { Switch(h.on, { on -> change(h.id) { it.copy(on = on) } }) },
        ) { if (s.fixed) change(h.id) { it.copy(on = !it.on) } else editing = h.id }
    }
    editing?.let { id ->
        val h = model.look.home.first { it.id == id }
        val s = homeSection(id)
        var naming by remember { mutableStateOf(false) }
        ModalBottomSheet({ editing = null }, containerColor = Colors.raised, contentColor = Colors.text) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 14.dp).padding(bottom = 24.dp)) {
                SectionTitle(h.title ?: s.title)
                if (id == "flow") {
                    Chips("Shows", listOf("pl" to "Playlists", "ar" to "Artists", "al" to "Albums"), h.src ?: "pl") { v -> change(id) { it.copy(src = v) } }
                    Chips("Which", listOf("fav" to "Your favourites", "all" to "All of them"), h.pick ?: "fav") { v -> change(id) { it.copy(pick = v) } }
                } else {
                    Chips("Layout", listOf("row" to "Scrolls sideways", "grid" to "Grid"), h.look ?: s.look) { v -> change(id) { it.copy(look = v) } }
                    Chips("Shown as", listOf("cover" to "Covers", "list" to "List"), h.card ?: s.card) { v -> change(id) { it.copy(card = v) } }
                    Chips("Rows", (1..6).map { it to "$it" }, h.rows ?: s.rows) { v -> change(id) { it.copy(rows = v) } }
                    Chips("Across", (0..5).map { it to if (it == 0) "As many as fit" else "$it" }, h.cols ?: 0) { v -> change(id) { it.copy(cols = v) } }
                }
                if (id != "flow" && (h.look ?: s.look) == "row") Chips("As it scrolls", moves, h.move ?: "") { v -> change(id) { it.copy(move = v.ifEmpty { null }) } }
                Chips("Size", listOf(0.75f to "Small", 1f to "Medium", 1.4f to "Large"), h.wide ?: 1f) { v -> change(id) { it.copy(wide = v, cols = if (id == "flow") null else 0) } }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton({ naming = true }) { Text("Rename") }
                    TextButton({ change(id) { HomePart(id, it.on) } }) { Text("As it comes") }
                }
            }
        }
        if (naming) NameDialog("Name this section", h.title ?: s.title, "Save", { naming = false }) { n -> change(id) { it.copy(title = n.trim().takeIf { t -> t != s.title }) } }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun <T> Chips(title: String, choices: List<Pair<T, String>>, value: T, set: (T) -> Unit) {
    Text(title, Modifier.padding(top = 6.dp), color = Colors.text2, style = MaterialTheme.typography.labelLarge)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for ((v, name) in choices) androidx.compose.material3.FilterChip(v == value, { set(v) }, { Text(name) })
    }
}

@Composable
private fun BannerPart(model: AppModel) = Plain {
    val look = model.look
    val albums by model.albums.collectAsState()
    val newest = (albums as? Load.Ready)?.value.orEmpty().filter { it.thumb.isNotEmpty() }.maxByOrNull { it.added }
    val pick = mediaPicker(model, Banner.BANNER) { model.customize { it.copy(banner = true) } }
    val face = mediaPicker(model, Banner.FACE)
    var linking by remember { mutableStateOf(false) }
    Toggle("Show the banner", "Across the top of Home, with your name and what's in your library", look.banner) { on -> model.customize { it.copy(banner = on) } }
    BannerMedia(model.banner.media, newest, look.bannerPos, Modifier.padding(8.dp).fillMaxWidth().height(160.dp).clip(RoundedCornerShape(12.dp)))
    ItemRow("Picture or video", if (model.banner.media == null) "Now the cover of the album you added last" else "Now one of your own. A copy is kept in the app.", lead = { Icon(Icons.Image, null) }, lines = 2, onClick = pick)
    ItemRow("From a link", "To a picture, a GIF or a video", lead = { Icon(Icons.Globe, null) }) { linking = true }
    if (model.banner.media != null) ItemRow("Use the newest album's cover", "", lead = { Icon(Icons.Album, null) }) { model.banner.use(null, Banner.BANNER) }
    ItemRow("Your picture", "The round one beside your name", lead = { Icon(Icons.Artist, null) }, onClick = face)
    if (model.banner.face != null) ItemRow("Use your Plex picture", "", lead = { Icon(Icons.Plex, null) }) { model.banner.use(null, Banner.FACE) }
    Sliding("Height", look.bannerH, Look.BANNER_H, { "$it% of the screen" }) { v -> model.customize { it.copy(bannerH = v) } }
    Sliding("The part that shows", look.bannerPos, 0..100, { if (it < 5) "Its top" else if (it > 95) "Its bottom" else if (it in 48..52) "Its middle" else "$it%" }) { v -> model.customize { it.copy(bannerPos = v) } }
    if (linking) NameDialog("Banner from a link", "", "Use it", { linking = false }, "https://…") { model.bannerFrom(it) }
}

@Composable
private fun Sliding(title: String, value: Int, range: IntRange, says: (Int) -> String, set: (Int) -> Unit) {
    var at by remember(value) { mutableFloatStateOf(value.toFloat()) }
    Row(Modifier.padding(horizontal = 8.dp).padding(top = 8.dp)) {
        Text(title, Modifier.weight(1f))
        Text(says(at.roundToInt()), color = Colors.text2)
    }
    Slider(at, { at = it }, Modifier.padding(horizontal = 8.dp).semantics { contentDescription = title }, valueRange = range.first.toFloat()..range.last.toFloat(), onValueChangeFinished = { set(at.roundToInt()) })
}

@Composable
private fun PagesPart(model: AppModel) = Plain {
    val look = model.look
    SectionTitle("Covers")
    Pick("Size in the library", listOf(Choice("s", "Small"), Choice("m", "Medium"), Choice("l", "Large")), look.covers) { v -> model.customize { it.copy(covers = v) } }
    SectionTitle("Album, artist and playlist pages")
    Pick(
        "Behind the page",
        listOf(
            Choice("blur", "Its cover, blurred", "Across the top, fading into the page"), Choice("wash", "Its cover, behind the whole page", "Blurred, and it stays as you scroll"),
            Choice("fade", "A colour from its cover", "Fading down"), Choice("plain", "Nothing"),
        ),
        look.plBg,
    ) { v -> model.customize { it.copy(plBg = v) } }
}
