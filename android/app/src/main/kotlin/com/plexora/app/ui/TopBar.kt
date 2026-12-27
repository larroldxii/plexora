package com.plexora.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.plexora.app.AppModel
import com.plexora.core.Shades

/** What the shell tells a page's top bar. */
class Shell(
    /** The menu is in a drawer, and the bottom bar has no button for it: ☰. */
    val toggle: Boolean = false,
    /** The bottom bar has a button for this page, so its name isn't said again. */
    val named: Boolean = false,
    /** The colour of what's playing, when the bars take it. */
    val cover: Int? = null,
    /** The page runs to the edge of the screen on top (no bar of the app's over it). */
    val tinted: Boolean = false,
)

val LocalShell = compositionLocalOf { Shell() }

/** The top bar of a page that starts under it: clear until the page's own name has gone under it, then [color]. */
class UnderTop(
    /** Over a banner: a lighter shade, and the name still shows. */
    val soft: Boolean = false,
) {
    var solid by mutableStateOf(false)
    var color by mutableStateOf<Color?>(null)
}

private val statusTop: Dp @Composable get() = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()

/**
 * A page with its top bar: Back and Forward, or ☰, then its name (after [parent]'s, over it) and its
 * [actions]: on a line of their own on a phone, unless [beside]. With glass, or an [under], the page
 * goes on under it, and [LocalBars] says how far.
 */
@Composable
fun Paged(
    model: AppModel,
    title: String,
    parent: String = "",
    icon: ImageVector = Icons.Album,
    cover: String = "",
    /** A big name, that shows with the bottom bar as well. */
    big: Boolean = false,
    /** Back is in it on a phone too. */
    back: Boolean = false,
    beside: Boolean = big || back,
    under: UnderTop? = null,
    actions: (@Composable RowScope.() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    val glass = model.look.glass != "off"
    val behind = rememberBehind()
    val outer = LocalBars.current
    SubcomposeLayout(Modifier.fillMaxSize()) { c ->
        val w = c.maxWidth
        val h = c.maxHeight
        val top = subcompose("top") { Top(model, title, parent, icon, cover, big, back || under?.soft == false, beside || under != null, under, behind, actions) }.map { it.measure(Constraints(minWidth = w, maxWidth = w, maxHeight = h)) }
        val topH = top.maxOfOrNull { it.height } ?: 0
        val over = glass || under != null
        val bars = PaddingValues(top = if (over) topH.toDp() else 0.dp, bottom = outer.calculateBottomPadding())
        val page = subcompose("page") {
            CompositionLocalProvider(LocalBars provides bars) { Box(if (glass) Modifier.seenThrough(behind) else Modifier) { content() } }
        }.map { it.measure(Constraints.fixed(w, (h - if (over) 0 else topH).coerceAtLeast(0))) }
        layout(w, h) {
            page.forEach { it.place(0, if (over) 0 else topH) }
            top.forEach { it.place(0, 0) }
        }
    }
}

@Composable
private fun Top(
    model: AppModel, title: String, parent: String, icon: ImageVector, cover: String, big: Boolean, back: Boolean, beside: Boolean, under: UnderTop?, behind: Behind, actions: (@Composable RowScope.() -> Unit)?,
) {
    val shell = LocalShell.current
    val narrow = LocalNarrow.current
    val look = model.look
    val sat = statusTop
    val clear = under != null && !under.solid
    val shades = remember(look, shell.cover) { Shades.bar(look, "top", shell.cover) }
    val glass = look.glass != "off"
    val line = if (!glass || clear) Color.Transparent else Color.White.copy(alpha = if (look.glass == "clear") 0.18f else 0.07f)
    val back1 = when {
        clear && under!!.soft -> Modifier.background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.42f), Color.Transparent)))
        clear -> Modifier.background(Brush.verticalGradient(0f to Color.Black.copy(alpha = 0.72f), 0.55f to Color.Black.copy(alpha = 0.33f), 1f to Color.Transparent))
        under?.color != null && !glass -> Modifier.background(under.color!!)
        under?.color != null -> Modifier.frosted(behind, RectangleShape, 24.dp, 1.6f, Brush.verticalGradient(List(2) { under.color!!.copy(alpha = 0.62f) }))
        else -> Modifier.bar(look, "top", shades, shell.tinted, behind, RectangleShape, false)
    }
    val frame = Modifier.fillMaxWidth().then(back1).drawBehind { drawLine(line, Offset(0f, size.height), Offset(size.width, size.height), 1.dp.toPx()) }
    val nameless = shell.named && !big
    // (with the bottom bar, a page it has a button for and with nothing up here has no top bar)
    if (narrow && nameless && actions == null) {
        Spacer(frame.heightIn(min = sat))
        return
    }
    val round = under?.soft == false
    Shaded(if (under == null || under.soft && under.solid) shades else remember(look) { Shades.player(look) }) {
        if (narrow) Column(frame.padding(start = 6.dp, end = 12.dp, top = 8.dp + sat, bottom = 8.dp).heightIn(min = 40.dp), Arrangement.Center) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (shell.toggle) IconBtn(Icons.Menu, "Menu", size = 42.dp, tint = Colors.text) { model.menuOpen = true }
                if (back) IconBtn(Icons.Back, "Back", Modifier.padding(start = if (shell.toggle) 4.dp else 0.dp), size = 40.dp, tint = Colors.text, back = if (round && clear) Color.Black.copy(alpha = 0.32f) else Color.Transparent, onClick = model::back)
                if (!nameless) Crumb(model, title, parent, icon, cover, big, Modifier.weight(1f).padding(start = if (back || shell.toggle) 8.dp else 8.dp).alpha(if (clear && round) 0f else 1f))
                else Spacer(Modifier.weight(1f))
                if (beside) Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) { actions?.invoke(this) }
            }
            if (!beside && actions != null) Row(Modifier.fillMaxWidth().padding(start = 6.dp, top = if (nameless && !shell.toggle) 0.dp else 6.dp, bottom = 2.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) { actions() }
        } else Row(frame.padding(start = 18.dp, end = 28.dp, top = 14.dp + sat, bottom = 10.dp).heightIn(min = 44.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
            if (shell.toggle) IconBtn(Icons.Menu, "Menu", size = 42.dp, tint = Colors.text) { model.menuOpen = true }
            Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                IconBtn(Icons.Back, "Back", size = if (round) 40.dp else 34.dp, enabled = model.canGoBack, back = if (clear && round) Color.Black.copy(alpha = 0.32f) else Color.Transparent, onClick = model::back)
                IconBtn(Icons.Forward, "Forward", size = if (round) 40.dp else 34.dp, enabled = model.canGoForward, onClick = model::forward)
            }
            if (!nameless) Crumb(model, title, parent, icon, cover, big, Modifier.weight(1f).alpha(if (clear && round) 0f else 1f)) else Spacer(Modifier.weight(1f))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) { actions?.invoke(this) }
        }
    }
}

@Composable
private fun Crumb(model: AppModel, title: String, parent: String, icon: ImageVector, cover: String, big: Boolean, modifier: Modifier) = Row(modifier, Arrangement.spacedBy(if (LocalNarrow.current) 10.dp else 12.dp), Alignment.CenterVertically) {
    val narrow = LocalNarrow.current
    if (big) {
        Words(title, size = (LocalConfiguration.current.screenWidthDp * 0.026f).coerceIn(22f, 28f), weight = 700, line = 1.15f, lines = 1)
        return@Row
    }
    val size = if (narrow) 36.dp else 42.dp
    if (cover.isNotEmpty()) CoverImage(cover, 200, Modifier.size(size), if (narrow) 8.dp else 10.dp)
    else if (!narrow) Box(Modifier.size(size).clip(RoundedCornerShape(10.dp)).background(Colors.raised), Alignment.Center) { Icon(icon, null, Modifier.size(18.dp), Colors.text2) }
    Column {
        if (parent.isNotEmpty()) Words(parent, size = 13f, color = Colors.text2, lines = 1, line = 1.2f)
        Words(title, size = 16f, weight = 600, lines = 1, line = 1.3f)
    }
}

/** A round button of a top bar over a picture (.tb-round). */
@Composable
fun RoundBtn(icon: ImageVector, label: String, under: UnderTop?, tint: Color = Color.White, onClick: () -> Unit) =
    IconBtn(icon, label, size = 40.dp, tint = tint, back = if (under != null && !under.solid) Color.Black.copy(alpha = 0.32f) else Color.Transparent, onClick = onClick)

/** A top bar's button that's just its icon where there's little room (.tb-squeeze). */
@Composable
fun SqueezeBtn(text: String, icon: ImageVector, onClick: () -> Unit) {
    if (!LocalNarrow.current) return Btn(text, icon = icon, onClick = onClick)
    Box(Modifier.size(40.dp).clip(CircleShape).background(Colors.raised)) { IconBtn(icon, text, size = 40.dp, of = 17.dp, tint = Colors.text, onClick = onClick) }
}

/** The search box in the top bar: as wide as there's room for on a phone. */
@Composable
fun RowScope.TopSearch(model: AppModel, hint: String = "Search", onDone: () -> Unit = {}) =
    SearchBox(model.finding, { model.finding = it }, if (LocalNarrow.current) Modifier.weight(1f) else Modifier.width(if (LocalConfiguration.current.screenWidthDp < 900) 180.dp else 260.dp), hint, onDone)

/** Covers, or a list (libViewBtn). */
@Composable
fun ViewBtn(model: AppModel) {
    val list = model.look.libView == "list"
    IconBtn(if (list) Icons.Grid else Icons.List, if (list) "Show as covers" else "Show as a list", size = if (LocalNarrow.current) 38.dp else 34.dp, tint = Colors.text) {
        model.customize { it.copy(libView = if (list) "covers" else "list") }
    }
}
