package com.plexora.app.ui

import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.plexora.app.AlreadyThere
import com.plexora.app.AppModel
import com.plexora.app.Banner
import com.plexora.app.Load
import com.plexora.app.Page
import com.plexora.app.Sharing
import com.plexora.core.DjMode
import com.plexora.core.Look
import com.plexora.core.Music
import com.plexora.core.SavedLook
import com.plexora.core.Shades
import com.plexora.core.music
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

private val parts = listOf(
    Part("colours", Icons.Palette, "Colours", "Accent colour, background, and a colour for each part"),
    Part("layout", Icons.Copies, "Saved looks", "Keep how everything looks under a name, and switch"),
    Part("player", Icons.Expand, "Full-screen player", "Its colour, the tabs, and what lyrics tuck away"),
    Part("buttons", Icons.Play, "Player buttons", "Where each one goes, and their order"),
    Part("navigation", Icons.Menu, "Navigation", "Sidebar or bottom bar, glass, and the start page"),
    Part("bars", Icons.Grid, "Bottom bar and menu", "The pages in each, and their order"),
    Part("popups", Icons.Levels, "Pop-ups", "How menus, Guest DJ, Add to playlist and Play on look and open"),
    Part("banner", Icons.Image, "Home banner", "Your own picture or video, and its height"),
    Part("home", Icons.Home, "Home sections", "What shows on Home, its order and layout"),
    Part("library", Icons.Library, "Library", "Cover size, the Artists page, and the Library page's tiles"),
    Part("pages", Icons.Album, "Album, artist and playlist pages", "Background, and the glass behind the songs"),
)

/** The Customize page (14-customize.js). Everything on it shows straight away. */
@Composable
fun CustomizePage(model: AppModel, part: String) {
    val see = part == "player" || part == "buttons"
    val reset = part.isEmpty() || partsBeside()
    PartsPage(model, "Customize", Icons.Palette, parts, part, { Page.Customize(it) }, if (!see && !reset) null else ({
        if (see) SqueezeBtn("See the player", Icons.Expand) {
            if (model.player.state.value.track != null) model.playerOpen = true else model.say("Play a song first; the full-screen player shows what it plays.")
        }
        if (reset) Btn("Reset all", kind = Kind.GHOST) {
            val was = model.look
            model.customize { Look() }
            model.say("Everything is back to how it came.") { model.customize { was } }
        }
    })) {
        when (it) {
            "colours" -> Colours(model)
            "layout" -> Looks(model)
            "player" -> PlayerPart(model)
            "buttons" -> Buttons(model)
            "navigation" -> Navigation(model)
            "bars" -> Bars(model)
            "popups" -> Popups(model)
            "banner" -> BannerPart(model)
            "home" -> HomePart(model)
            "library" -> LibraryPart(model)
            "pages" -> PagesPart(model)
        }
    }
}

@Composable
private fun Hint(text: String, top: Int = 5) = Words(text, Modifier.padding(top = top.dp), 12.5f, color = Colors.text3)

// ---------- colours ----------

private val colourParts = listOf("bg" to "Background", "side" to "Menu", "dock" to "Player bar", "bar" to "Bottom bar", "card" to "Cards and buttons", "text" to "Text", "accent" to "Accent")

@Composable
private fun Colours(model: AppModel) {
    val look = model.look
    SettingGroup("Colours", "The colour of buttons, selections and highlights, and the background. Changes show straight away.") {
        fun accent(c: String) = model.customize { it.copy(accent = c) }
        Setting("Accent colour") {
            Dabs(look.accent, ::accent)
            AnyColor("Accent colour", look.accent, accents.none { it.first == look.accent }, ::accent)
        }
        Setting("Background", "Black suits phones with OLED screens. Tinted takes a dark shade of your accent colour.", last = true) {
            Seg(listOf("dark" to "Dark", "black" to "Black", "dim" to "Dim", "tint" to "Tinted"), look.base) { b -> model.customize { it.copy(base = b, colors = it.colors - "bg") } }
        }
    }
    SettingGroup("Colours of your own", "Any colour for each part of the app. The words, lines and buttons on it follow, so they stay readable. ↺ gives a part its usual colour back.") {
        fun now(id: String): String = if (id == "accent") look.accent else look.colors[id] ?: Shades.page(look).let { p ->
            "#%06x".format(when (id) { "bg" -> p.bg; "side" -> p.side; "dock" -> p.dock; "bar" -> p.raised; "card" -> p.surface; else -> p.text })
        }
        fun paint(id: String, c: String?) = model.customize {
            if (id == "accent") it.copy(accent = c ?: Look().accent) else it.copy(colors = if (c == null) it.colors - id else it.colors + (id to c))
        }
        // (the bottom bar's only when there's one)
        val shown = colourParts.filter { it.first != "bar" || look.navStyle == "bar" || "bar" in look.colors }
        Column(Modifier.padding(vertical = 8.dp).widthIn(max = 420.dp)) {
            for ((id, name) in shown) key(id) { ColourRow(name, now(id), if (id == "accent") look.accent != Look().accent else id in look.colors, { model.say("A colour code is # and six letters or numbers, like #1db954.") }) { paint(id, it) } }
            val text = look.colors["text"]
            val faint = if (text == null) emptyList() else shown.filter { (id, _) -> id in listOf("bg", "side", "dock", "bar") && Shades.contrast(Shades.rgb(text), Shades.rgb(now(id))) < 2.6 }
            if (faint.isNotEmpty()) Words("That text colour can't be read on the ${faint.joinToString(", ") { it.second.lowercase() }}, so black or white is used there.", Modifier.padding(top = 10.dp), 13f, color = Colors.text2)
        }
    }
}

@Composable
private fun ColourRow(name: String, now: String, own: Boolean, onOdd: () -> Unit, set: (String?) -> Unit) = Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
    var picking by remember { mutableStateOf(false) }
    var text by remember(now) { mutableStateOf(now) }
    var typing by remember { mutableStateOf(false) }
    val done = {
        val c = hexOf(text)
        if (c == null) {
            text = now
            onOdd()
        } else if (c != now) set(c)
    }
    val ring = Colors.text2
    Box(
        Modifier.size(34.dp).drawBehind { if (own) drawCircle(ring, size.minDimension / 2 + 3.dp.toPx(), style = Stroke(2.dp.toPx())) }.clip(CircleShape).background(colorOf(now)).then(if (own) Modifier else Modifier.border(1.dp, Colors.line2, CircleShape))
            .clickable { picking = true }.semantics { contentDescription = name },
    )
    Words(name, Modifier.weight(1f))
    Field(text, { text = it.take(7) }, Modifier.width(86.dp).onFocusChanged { if (typing && !it.isFocused) done(); typing = it.isFocused }, label = "$name, as a code", onDone = done)
    Box(Modifier.size(30.dp)) { if (own) IconBtn(Icons.Undo, "$name: back to the usual colour", size = 30.dp, of = 17.dp) { set(null) } }
    if (picking) ColorDialog(name, now, { picking = false }) { set(it) }
}

// ---------- saved looks ----------

@Composable
private fun Looks(model: AppModel) = SettingGroup("Saved looks", "Keep how everything looks now under a name, and switch between them.") {
    var name by remember { mutableStateOf("") }
    var renaming by remember { mutableStateOf<SavedLook?>(null) }
    var menu by remember { mutableStateOf<SavedLook?>(null) }
    val saved = model.savedLooks
    fun save(wanted: String) {
        val n = wanted.trim().take(40).ifEmpty { generateSequence(saved.size + 1) { it + 1 }.map { "Look $it" }.first { x -> saved.none { it.name == x } } }
        val look = SavedLook(n, model.look, System.currentTimeMillis() / 1000)
        val over = saved.any { it.name.equals(n, true) }
        model.saveLooks(if (over) saved.map { if (it.name.equals(n, true)) look else it } else saved + look)
        name = ""
        if (over) model.say("Saved over \"$n\".") { model.saveLooks(saved) } else model.say("Saved \"$n\".")
    }
    Row(Modifier.padding(top = 12.dp).widthIn(max = 420.dp).fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        Field(name, { name = it.take(40) }, Modifier.weight(1f), "Name this look", "Name of the look") { save(name) }
        Btn("Save", kind = Kind.PRIMARY, small = true) { save(name) }
    }
    Column(Modifier.padding(top = 10.dp, bottom = 12.dp).widthIn(max = 520.dp)) {
        for (l in saved) {
            val on = l.look == model.look
            Row(Modifier.fillMaxWidth().ruled(l === saved.last()).padding(vertical = 8.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                Preview(l.look)
                Column(Modifier.weight(1f)) {
                    Words(l.name, weight = 600, lines = 1)
                    val at = if (on) "In use" else if (l.at > 0) ago(l.at) else ""
                    if (at.isNotEmpty()) Words(at, size = 12.5f, color = if (on) Colors.accentText else Colors.text2)
                }
                if (!on) Btn("Use", small = true) {
                    val was = model.look
                    model.customize { l.look }
                    model.say("Using \"${l.name}\".") { model.customize { was } }
                }
                IconBtn(Icons.MoreV, "More for ${l.name}") { menu = l }
            }
        }
    }
    Words("A look keeps your colours, the layout, Home's sections and everything else on the Customize page.", Modifier.padding(bottom = 14.dp), 13f, color = Colors.text2)
    renaming?.let { l ->
        NameDialog("Rename the look", l.name, "Rename", { renaming = null }) { typed ->
            val n = typed.trim().take(40)
            if (saved.any { it !== l && it.name.equals(n, true) }) model.say("There's a look called \"$n\" already.") else model.saveLooks(saved.map { if (it === l) SavedLook(n, l.look, l.at) else it })
        }
    }
    menu?.let { l ->
        Menu(
            l.name, "",
            listOf(
                menuHead(l.name),
                MenuItem(Icons.Check, "Save over it", about = "With how things are now", mark = true) { save(l.name) },
                MenuItem(Icons.Edit, "Rename…") { renaming = l },
                MenuItem(Icons.Trash, "Delete") {
                    model.saveLooks(saved.filter { it !== l })
                    model.say("Deleted \"${l.name}\".") { model.saveLooks(saved) }
                },
            ),
            { menu = null },
        )
    }
}

/** A look in small: a phone's page, player and bottom bar in its colours (lookThumb). */
@Composable
private fun Preview(look: Look) {
    val page = remember(look) { Shades.page(look) }
    fun own(part: String, k: Float) = look.colors[part]?.let(::colorOf) ?: solid(Shades.mix(page.bg, page.text, k))
    Box(Modifier.size(34.dp, 56.dp).clip(RoundedCornerShape(6.dp)).background(solid(page.bg)).border(1.dp, Colors.line2, RoundedCornerShape(6.dp))) {
        Column(Modifier.padding(4.dp), Arrangement.spacedBy(3.dp)) {
            Box(Modifier.fillMaxWidth(0.45f).height(3.dp).background(solid(page.text), RoundedCornerShape(2.dp)))
            repeat(2) { Box(Modifier.fillMaxWidth().height(7.dp).background(own("card", 0.14f), RoundedCornerShape(2.dp))) }
        }
        Box(Modifier.align(Alignment.BottomCenter).padding(horizontal = 3.dp).offset(y = (-11).dp).fillMaxWidth().height(6.dp).background(own("dock", 0.05f), RoundedCornerShape(3.dp)), Alignment.Center) { Box(Modifier.fillMaxWidth(0.4f).height(1.5.dp).background(solid(page.accent))) }
        if (look.navStyle == "bar") Box(Modifier.align(Alignment.BottomCenter).padding(horizontal = 5.dp).offset(y = (-3).dp).fillMaxWidth().height(6.dp).background(own("bar", 0.12f), RoundedCornerShape(3.dp)))
    }
}

// ---------- the player ----------

@Composable
private fun PlayerPart(model: AppModel) = SettingGroup("Look", "The colour behind the full-screen player, and how it lays itself out.") {
    val look = model.look
    val colored = model.albumColors
    Setting("Colour") {
        Seg(listOf("cover" to "Cover", "accent" to "Accent", "plain" to "Plain", "black" to "Black"), look.npColor) { v -> model.customize { it.copy(npColor = v) } }
        Hint("The colour the cover fades into, and the Up next list below it. Cover takes a colour from each song's album cover, Accent is your accent colour (in Colours). To give one album its own colour, play it, tap ⋮ at the end of the full-screen player's buttons and choose Background colour.")
        if (colored.isNotEmpty()) FlowRow(Modifier.padding(top = 5.dp), Arrangement.spacedBy(10.dp), Arrangement.spacedBy(6.dp), itemVerticalAlignment = Alignment.CenterVertically) {
            val one = colored.size == 1
            Words(if (one) "1 album has its own colour." else "${"%,d".format(colored.size)} albums have their own colour.", size = 12.5f, color = Colors.text3)
            Btn("Give ${if (one) "it" else "them"} the usual colour", small = true) {
                model.keepAlbumColors(emptyMap())
                model.say(if (one) "The album now uses the usual colour." else "All ${"%,d".format(colored.size)} albums now use the usual colour.") { model.keepAlbumColors(colored) }
            }
        }
    }
    val lost = if (look.npTabs) emptyList() else look.spots("tab").filter { it !in listOf("queue", "lyrics", "history", "related") }.map(::spotTitle)
    Setting(
        "Tabs", "Off, the player moves down into their room. Pull the player up (or tap the arrow at the bottom) for Up next, Lyrics, History and Related." +
            if (lost.isEmpty()) "" else " ${lost.joinToString(" and ")} ${if (lost.size > 1) "are set to Tab, so they're out of reach: put them somewhere else" else "is set to Tab, so it's out of reach: put it somewhere else"}.",
    ) { Check("Show the tabs along the bottom", look.npTabs) { on -> model.customize { it.copy(npTabs = on) } } }
    Setting(
        "With lyrics", "As soon as the lyrics show, when the screen is taller than it's wide, so the lyrics get more room. The song's name moves to the top, and a tap brings everything back for a few seconds.", last = true,
    ) { Check("Tuck the title, the buttons and the progress bar away while lyrics play", look.lyrTuck) { on -> model.customize { it.copy(lyrTuck = on) } } }
}

private val tabbed = listOf("lyrics", "dj", "playlist", "history", "queue", "related")

@Composable
private fun Buttons(model: AppModel) = SettingGroup(
    "Player buttons",
    "Put each button beside the play controls (Button), in the top right corner (Top right) or in the player's ⋮ menu, or hide it. Some can also be a tab along the bottom (Tab), and the format can go under the progress bar, between the times (Progress bar). The arrows change the order.",
) {
    val look = model.look
    for ((i, x) in look.np.withIndex()) {
        val at = listOfNotNull(
            "row" to "Button", if (x.id in tabbed) "tab" to "Tab" else null, if (x.id == "format") "bar" to "Progress bar" else null, "top" to "Top right",
            if (x.id == "history" || x.id == "queue") null else "menu" to "⋮ Menu", "off" to "Hidden",
        )
        ArrangeRow(spotIcon(x.id), spotTitle(x.id), x.at != "off", i, look.np.size, { by -> model.customize { it.copy(np = it.np.moved(i, by)) } }, choices = {
            Seg(at, x.at) { v -> model.customize { l -> l.copy(np = l.np.map { if (it.id == x.id) it.copy(at = v) else it }) } }
        })
    }
    fun names(at: String) = look.spots(at).joinToString(" · ") { if (at == "tab") tabTitle(it) else spotTitle(it) }.ifEmpty { "none" }
    val sums = listOfNotNull(
        "Beside the controls" to names("row"), "Along the bottom" to if (look.npTabs) names("tab") else "none (tabs are off)",
        if (look.spots("bar").isEmpty()) null else "Under the progress bar" to names("bar"), if (look.spots("top").isEmpty()) null else "Top right" to names("top"),
        if (look.spots("menu").isEmpty()) null else "In the ⋮ menu" to names("menu"),
    )
    val strong = Colors.text
    Text(buildAnnotatedString {
        for ((i, s) in sums.withIndex()) {
            append("${s.first}: ")
            withStyle(SpanStyle(strong, fontWeight = FontWeight.SemiBold)) { append(s.second) }
            if (i < sums.lastIndex) append('\n')
        }
    }, Modifier.padding(vertical = 13.dp), Colors.text2, style = words(13f, line = 1.6f))
}

// ---------- getting around ----------

@Composable
private fun Navigation(model: AppModel) = SettingGroup(
    "Getting around",
    "The sidebar (on a phone, the menu behind ☰), or a bar of buttons along the bottom with the player above it. With the bar, ☰ and the name of the page leave the top bar: put Menu on the bar for everything in the sidebar, such as your playlists.",
) {
    val look = model.look
    val bar = look.navStyle == "bar"
    Setting("Style") { Seg(listOf("side" to "Sidebar", "bar" to "Bottom bar"), look.navStyle) { v -> model.customize { it.copy(navStyle = v) } } }
    Setting("Look", "The top bar, the menu, the player bar${if (bar) " and the bottom bar" else ""}. Glass lets the page show through, blurred, as it scrolls underneath: black glass darkens it, clear glass keeps its colours.") {
        Seg(listOf("off" to "Solid", "black" to "Black glass", "clear" to "Clear glass"), look.glass) { v -> model.customize { it.copy(glass = v) } }
    }
    Setting(
        "Bar colour", "From the cover of the song playing (or the colour you gave its album in the full-screen player), changing gently with each song: just the player bar, or the top bar, menu${if (bar) " and bottom bar" else ""} too. " +
            "${if (look.glass == "off") "Solid bars take a dark shade of it." else "The glass is tinted with it."} It goes over a colour of your own on those bars.",
    ) { Seg(listOf("off" to "Plain", "player" to "Player bar", "all" to "All bars"), look.glassTint) { v -> model.customize { it.copy(glassTint = v) } } }
    Setting(
        "Mini player", "The player above the bottom bar (and at the foot of a phone's screen). " +
            (if (look.miniTap == "play") "A tap plays or pauses, holding it stops the music and puts it away, and swiping it up opens the full-screen player." else "A tap opens the full-screen player; holding the play button stops the music and puts it away.") +
            " Swiping it sideways skips, and down puts it away.",
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Seg(listOf("next" to "Play, next", "both" to "Previous, play, next", "play" to "Play", "none" to "No buttons"), look.miniBtns) { v -> model.customize { it.copy(miniBtns = v) } }
            Seg(listOf("open" to "Tap opens the player", "play" to "Tap plays or pauses"), look.miniTap) { v -> model.customize { it.copy(miniTap = v) } }
            Check("Cast button (play on another Plex player; hold it to bring the music back)", look.miniCast) { on -> model.customize { it.copy(miniCast = on) } }
            Check("Sleep timer button (shows the time left)", look.miniSleep) { on -> model.customize { it.copy(miniSleep = on) } }
        }
    }
    Setting("Play button", "The player bar's play and pause button: a white circle, or an outline like the Next button beside it.") {
        Seg(listOf("round" to "Circle", "plain" to "Like Next"), look.playBtn) { v -> model.customize { it.copy(playBtn = v) } }
    }
    if (bar) {
        Setting("Shape", "The bottom bar and the player above it: round ends, or squares with softly rounded corners.") {
            Seg(listOf("round" to "Rounded", "soft" to "Rounded square"), look.barShape) { v -> model.customize { it.copy(barShape = v) } }
        }
        Setting("Button size") { Seg(sizes, look.barSize) { v -> model.customize { it.copy(barSize = v) } } }
        Setting("Names") { Check("Show each button's name under its icon", look.barLabels) { on -> model.customize { it.copy(barLabels = on) } } }
    }
    Setting("Start page", last = true) {
        val pages = listOf("home", "library", "albums", "artists", "tracks", "plex").let { if (look.start in it) it else it + look.start }
        Select("Start page", pages.map { s -> Choice(s, places.first { it.id == s }.title) }, look.start) { s -> model.customize { it.copy(start = s) } }
    }
}

private val sizes = listOf("s" to "Small", "m" to "Medium", "l" to "Large")

/** What there is in the menu that can be left out (NAV_ENTRIES). */
private val entries = listOf(
    Triple("library", Icons.Library, "Browse (genres, years, moods, downloads...)"), Triple("albums", Icons.Album, "Albums"), Triple("artists", Icons.Artist, "Artists"), Triple("tracks", Icons.Tracks, "Tracks"),
    Triple("wishlist", Icons.Bookmark, "Wishlist"), Triple("playlists", Icons.Playlist, "Playlists"), Triple("friends", Icons.People, "Friends"), Triple("stats", Icons.Chart, "Your stats"), Triple("plex", Icons.Plex, "Plex"),
)

@Composable
private fun Bars(model: AppModel) {
    val look = model.look
    if (look.navStyle == "bar") {
        val on = look.bar.filter { it.on }.map { b -> places.first { it.id == b.id }.title }
        SettingGroup("Bottom bar buttons", "The pages on the bar, left to right. Now: ${on.joinToString(" · ").ifEmpty { "nothing (use ☰ for the menu)" }}.") {
            for ((i, b) in look.bar.withIndex()) {
                val p = places.first { it.id == b.id }
                ArrangeRow(p.icon, p.title + if (p.about.isEmpty()) "" else " (${p.about})", b.on, i, look.bar.size, { by -> model.customize { it.copy(bar = it.bar.moved(i, by)) } }) {
                    Check("Show", b.on) { v -> if (!v && on.size == 1) model.say("The bar needs at least one button.") else model.customize { l -> l.copy(bar = l.bar.map { if (it.id == b.id) it.copy(on = v) else it }) } }
                }
            }
        }
    }
    SettingGroup("Menu", "The pages listed in the menu. Hidden ones are still there from Home and their buttons.") {
        for ((i, e) in entries.withIndex()) {
            val (id, icon, name) = e
            val on = id !in look.nav
            Row(Modifier.fillMaxWidth().ruled(i == entries.lastIndex).padding(vertical = 10.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                Icon(icon, null, Modifier.size(20.dp), if (on) Colors.text2 else Colors.text3)
                Words(name, Modifier.weight(1f), weight = 500, color = if (on) Colors.text else Colors.text3)
                Check("Show", on) { v -> model.customize { it.copy(nav = if (v) it.nav - id else it.nav + id) } }
            }
        }
    }
}

// ---------- pop-ups ----------

private val layouts = listOf("list" to "List", "quick" to "Quick row", "two" to "Two columns", "song" to "Song on top", "bubble" to "Bubble", "strip" to "Icon strip")

@Composable
private fun Popups(model: AppModel) {
    val look = model.look
    var trying by remember { mutableStateOf("") }
    SettingGroup("Pop-ups", "The menus behind ⋮ and holding, Guest DJ, Add to playlist, Play on and Share. Mix these any way you like, and try them here.") {
        Setting("Try it") {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                for ((id, name) in listOf("menu" to "A menu", "dj" to "Guest DJ", "pl" to "Add to playlist", "share" to "Share")) Btn(name, small = true) { trying = id }
            }
        }
        Setting("Look", "Album colour: from the cover of the song playing, or of what the menu is about.") {
            Seg(listOf("dark" to "Dark", "clear" to "Clear glass", "black" to "Black glass", "color" to "Album colour"), look.popLook) { v -> model.customize { it.copy(popLook = v) } }
        }
        Setting(
            "Layout", "Quick row: the three choices you use most on top, learnt as you go. Song on top: what it's about, which you can drag down to close. Bubble: small, in the middle of the screen. " +
                "Icon strip: slide along the icons, then tap the name (long menus, such as many playlists, show in two columns).",
        ) { Seg(layouts, look.popLayout) { v -> model.customize { it.copy(popLayout = v) } } }
        Setting("Size") { Seg(sizes, look.popSize) { v -> model.customize { it.copy(popSize = v) } } }
        Setting("Corners") { Seg(listOf("soft" to "Slight", "round" to "Round", "extra" to "Extra round"), look.popRound) { v -> model.customize { it.copy(popRound = v) } } }
        Setting("Icons") { Seg(listOf("plain" to "Plain", "color" to "Coloured", "none" to "None"), look.popIcons) { v -> model.customize { it.copy(popIcons = v) } } }
        Setting("Behind it") { Seg(listOf("clear" to "As it is", "dim" to "Darker", "blur" to "Blurred"), look.popBehind) { v -> model.customize { it.copy(popBehind = v) } } }
        Setting("Opens") { Seg(listOf("auto" to "Usual", "slide" to "Slides up", "pop" to "Pops out", "fade" to "Fades in", "unfold" to "Unfolds"), look.popOpen) { v -> model.customize { it.copy(popOpen = v) } } }
        Setting("Share icons", "How the streaming services look when you share a song.", last = true) {
            Seg(listOf("grid" to "Big grid", "glass" to "Glass circles", "tiles" to "White tiles", "plain" to "Plain"), look.popShare) { v -> model.customize { it.copy(popShare = v) } }
        }
    }
    SettingGroup("A layout of its own", "These can each have another layout than the rest, such as Quick row for your playlists.") {
        val own = listOf("same" to "Same") + layouts
        Setting("Guest DJ") { Seg(own, look.popDj) { v -> model.customize { it.copy(popDj = v) } } }
        Setting("Add to playlist") { Seg(own, look.popPl) { v -> model.customize { it.copy(popPl = v) } } }
        Setting("Play on", last = true) { Seg(own, look.popCast) { v -> model.customize { it.copy(popCast = v) } } }
    }
    val playlists by model.playlists.collectAsState()
    val lists = (playlists as? Load.Ready)?.value.orEmpty()
    SettingGroup("Already in this playlist", "What shows when you add a song to a playlist that has it already.") {
        Setting("Try it") {
            Btn("Show it", small = true) {
                val t = model.player.state.value.track
                model.already = AlreadyThere(lists.firstOrNull()?.title ?: "My playlist", t?.title ?: "A song", t?.artist ?: "Its artist", t?.thumb.orEmpty())
            }
        }
        Setting("Style", "The song isn't added a second time. Tap it to close it, or it goes away by itself after a few seconds.") {
            Seg(listOf("plain" to "Plain", "card" to "Card with cover", "sheet" to "From the bottom", "note" to "Small notice"), look.popDup) { v -> model.customize { it.copy(popDup = v) } }
        }
        Setting("Look", last = true) { Seg(listOf("color" to "From the artwork", "black" to "Black glass", "clear" to "Clear glass"), look.popDupLook) { v -> model.customize { it.copy(popDupLook = v) } } }
    }
    Btn("Usual pop-ups", kind = Kind.GHOST) {
        val d = Look()
        model.customize {
            it.copy(
                popLook = d.popLook, popLayout = d.popLayout, popDj = d.popDj, popPl = d.popPl, popCast = d.popCast, popSize = d.popSize, popRound = d.popRound, popIcons = d.popIcons, popBehind = d.popBehind,
                popOpen = d.popOpen, popDup = d.popDup, popDupLook = d.popDupLook, popShare = d.popShare,
            )
        }
    }
    val none = {}
    val close = { trying = "" }
    when (trying) {
        "menu" -> Menu(
            "A menu", "",
            listOf(
                menuHead("A menu"), MenuItem(Icons.Next, "Play next", onClick = none), MenuItem(Icons.Queue, "Add to queue", onClick = none), MenuItem(Icons.Moon, "Sleep timer", about = "Off", onClick = none),
                MenuItem(Icons.Dj, "Guest DJ", about = "On", onClick = none), MenuItem(Icons.Share, "Share", onClick = none), MenuItem(Icons.Album, "Go to album", onClick = none),
            ),
            close,
        )
        "dj" -> Menu("Guest DJ", "", listOf(MenuItem(Icons.Check, "Off", onClick = none)) + DjMode.entries.map { MenuItem(Icons.Blank, it.title, about = it.about, onClick = none) }, close, own = look.popDj)
        "pl" -> Menu("Add to playlist", "", listOf(MenuItem(Icons.Plus, "New playlist…", onClick = none), MenuLine) + lists.take(12).map { MenuItem(Icons.Playlist, it.title, about = count(it.songs, "song"), pic = it.thumb, onClick = none) }, close, own = look.popPl)
        "share" -> ShareSheet(model, Sharing(model.player.state.value.track?.music() ?: Music(false, "A song", "Its artist", "Its album")), sample = true, onClose = close)
    }
}

// ---------- Home and the library ----------

@Composable
private fun BannerPart(model: AppModel) = SettingGroup("Home banner", "Across the top of Home, with your picture, your name and your server's highlights on it.") {
    val look = model.look
    val mine = model.banner.media
    val albums by model.albums.collectAsState()
    val newest = (albums as? Load.Ready)?.value.orEmpty().filter { it.thumb.isNotEmpty() }.maxByOrNull { it.added }
    val done = {
        model.customize { it.copy(banner = true) }
        model.say("It's Home's banner now.", "See it") { model.openMain(Page.Home) }
    }
    val picture = mediaPicker(model, Banner.BANNER, PickVisualMedia.ImageOnly, done)
    val video = mediaPicker(model, Banner.BANNER, PickVisualMedia.VideoOnly, done)
    var linking by remember { mutableStateOf(false) }
    var pos by remember(look.bannerPos) { mutableFloatStateOf(look.bannerPos.toFloat()) }
    Setting(
        "Banner", (if (mine != null) "This one is yours${if (mine.video) " (it plays silently, on a loop)" else ""}. A copy is kept in the app, so it stays if the file is moved or its link stops working." else
            "Pick an image, an animated GIF or a video of your own, or paste a link to one. Until then it shows the cover of the album you added last.") +
            " It fades into the page, with your picture, your name and your server's highlights on it. On Home, ⋮ at its top right changes it, and a tap on your picture changes that.", last = !look.banner,
    ) {
        Check("Show a banner across the top of Home", look.banner) { on -> model.customize { it.copy(banner = on) } }
        FlowRow(Modifier.padding(top = 12.dp, bottom = 2.dp), Arrangement.spacedBy(12.dp), Arrangement.spacedBy(12.dp), itemVerticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(132.dp, 58.dp).clip(RoundedCornerShape(8.dp)).background(Colors.raised), Alignment.Center) {
                if (mine == null && newest == null) Icon(Icons.Image, null, Modifier.size(24.dp), Colors.text2) else BannerMedia(mine, newest, pos.roundToInt(), Modifier.fillMaxWidth().height(58.dp))
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Btn("Image or GIF", icon = Icons.Image, small = true, onClick = picture)
                Btn("Video", icon = Icons.Video, small = true, onClick = video)
                Btn("Paste a link", icon = Icons.Link, small = true) { linking = true }
                if (mine != null) Btn("Remove", icon = Icons.Trash, kind = Kind.GHOST, small = true) {
                    val aside = model.banner.remove(Banner.BANNER)
                    val text = "Banner removed" + if (look.banner) ": Home shows the cover of the album you added last." else "."
                    if (aside == null) model.say(text) else model.say(text) { model.banner.putBack(aside, Banner.BANNER) }
                }
            }
        }
    }
    if (look.banner) {
        var high by remember(look.bannerH) { mutableFloatStateOf(look.bannerH.toFloat()) }
        Setting("Banner height", "How much of the screen's height it takes. Shorter, your picture, name and highlights move up, and it goes no shorter than they need. To see it as you go, use ⋮ › Height on Home.") {
            Ranged(high, Look.BANNER_H, "Banner height, as a share of the screen", "${high.roundToInt()}%", { high = it }) { model.customize { it.copy(bannerH = high.roundToInt()) } }
        }
        Setting("Banner shows", "From its top to its bottom, when the picture or video is taller than the banner. The small picture above moves as you drag.", last = true) {
            Ranged(pos, 0..100, "The part of the banner that shows, from its top to its bottom", when (val at = pos.roundToInt()) { 0 -> "Top"; 50 -> "Middle"; 100 -> "Bottom"; else -> "$at%" }, { pos = it }) { model.customize { it.copy(bannerPos = pos.roundToInt()) } }
        }
    }
    if (linking) NameDialog("Banner from a link", "", "Use it", { linking = false }, "A link to an image, GIF or video") { model.bannerFrom(it.trim()) }
}

/** A slider with its value beside it. What it's set to is kept when it's let go. */
@Composable
private fun Ranged(value: Float, range: IntRange, name: String, says: String, set: (Float) -> Unit, keep: () -> Unit) = Row(Modifier.widthIn(max = 420.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
    val kept by rememberUpdatedState(keep)
    LaunchedEffect(value) {
        delay(250)
        kept()
    }
    Slide(value, range.first.toFloat()..range.last.toFloat(), name, Modifier.weight(1f), set = set)
    Words(says, Modifier.width(46.dp), 13f, color = Colors.text2, lines = 1, align = TextAlign.End)
}

@Composable
private fun HomePart(model: AppModel) = SettingGroup(
    "Home sections", "The sections of the Home page, top to bottom. ▦ changes a section's layout: a row that scrolls sideways or a grid, covers or a list, how many rows and columns. On Home, ⋮ beside a section's name does the same.",
) {
    var edit by remember { mutableStateOf<HomeEdit?>(null) }
    val favs = model.favourites
    fun n(i: Int) = if (i == 0) "" else " ($i)"
    Setting("Favourites", "For the Favourite playlists and Favourite artists sections. ♥ on a playlist's or an artist's page adds one too.") {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Btn("Playlists${n(favs.pl.size)}", icon = Icons.Heart, small = true) { edit = HomeEdit.Favourites(false, true) }
            Btn("Artists${n(favs.ar.size)}", icon = Icons.Heart, small = true) { edit = HomeEdit.Favourites(true, true) }
        }
    }
    HomeRows(model, favourites = false) { edit = it }
    edit?.let { e -> HomeEditor(model, e) { edit = it.takeIf { n -> n != HomeEdit.All } } }
}

@Composable
private fun LibraryPart(model: AppModel) {
    val look = model.look
    SettingGroup("Album covers", "How big they are on the Albums page and wherever albums show.") {
        Setting("Size", last = true) { Seg(sizes, look.covers) { v -> model.customize { it.copy(covers = v) } } }
    }
    SettingGroup("Artists", "How the Artists page looks. The button beside its search changes it with the page behind.") {
        ArtistChoices(model) { name, hint, body -> Setting(name, hint) { body() } }
    }
    SettingGroup("Library page", "The banner and the tiles on the Library page, top to bottom. On the page itself, hold a tile and drag it to move it, or hold it and let go to give it a picture of your own.") {
        Setting("Banner") { Check("Show the banner (how many songs you have)", look.libHero) { on -> model.customize { it.copy(libHero = on) } } }
        for ((i, x) in look.lib.withIndex()) {
            val t = libraryTile(x.id) ?: continue
            ArrangeRow(t.icon, t.name, x.on, i, look.lib.size, { by -> model.customize { it.copy(lib = it.lib.moved(i, by)) } }) {
                Check("Show", x.on) { v -> model.customize { l -> l.copy(lib = l.lib.map { if (it.id == x.id) it.copy(on = v) else it }) } }
            }
        }
    }
}

@Composable
private fun PagesPart(model: AppModel) = SettingGroup(
    "Album, artist and playlist pages", "What's behind a playlist, the glass panel behind the songs, and the colour of the glass. On a playlist, ⋮ › Background and glass changes them while you see it.",
) {
    val look = model.look
    Setting("Background", "Blurred top: the playlist's cover, blurred, behind its name, fading into the page. Blurred page: behind the whole page, staying as you scroll. Colour fade: a colour from the cover, fading down. Plain: none.") {
        Seg(listOf("blur" to "Blurred top", "wash" to "Blurred page", "fade" to "Colour fade", "plain" to "Plain"), look.plBg) { v -> model.customize { it.copy(plBg = v) } }
    }
    Setting("Song list", "On an album's, an artist's and a playlist's page. Off: the songs sit straight on the page.") { Check("Glass panel behind the songs", look.songsGlass) { on -> model.customize { it.copy(songsGlass = on) } } }
    Setting("Glass", "Auto takes the colour of each cover (or artist's photo). Clear and Dark are white and black glass.", last = true) {
        GlassColors(model, Brush.linearGradient(0f to Color(0xFF5B7BD5), 0.5f to Color(0xFFB15BD5), 1f to Color(0xFFD5A15B)))
    }
}
