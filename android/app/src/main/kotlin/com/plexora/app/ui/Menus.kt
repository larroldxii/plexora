package com.plexora.app.ui

import androidx.compose.ui.layout.onSizeChanged
import androidx.core.content.edit
import android.content.Context
import android.os.Build
import android.view.WindowManager
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import com.plexora.core.Look
import com.plexora.core.Shades
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** How menus look, and the cover of the song playing for the ones that aren't about something with a cover. */
data class MenuStyle(val look: Look = Look(), val thumb: String = "", /** Where the screen was touched last: a wide screen's menus open there. */ val touch: Touch = Touch())

class Touch { var at: Offset = Offset.Zero }

val LocalMenuStyle = staticCompositionLocalOf { MenuStyle() }

private val hues = listOf(0xFFD9408F, 0xFF5B63E6, 0xFF129AA0, 0xFFD9702A, 0xFF7D4BE0, 0xFF2B9553).map { Color(it) }

/** Whether menus look other than they come. */
internal val Look.dressesMenus: Boolean get() = Look().let { d -> listOf(Look::popLook, Look::popSize, Look::popRound, Look::popIcons, Look::popBehind, Look::popOpen).any { it.get(this) != it.get(d) } }

/** A line between a menu's choices. */
val MenuLine = MenuItem(Icons.Blank, "") {}

/** The heading of the choices after it. */
fun menuHead(text: String) = MenuItem(Icons.Blank, text, head = true) {}

private class Looks(val rich: Boolean, val layout: String, val look: Look) {
    val text = when { !rich -> 0f; look.popSize == "s" -> 13.5f; look.popSize == "l" -> 17.5f; else -> 0f }
    val small = if (!rich) 12f else when (look.popSize) { "s" -> 11f; "l" -> 14f; else -> 12f }
    val icon = if (!rich) 17.dp else when (look.popSize) { "s" -> 15.dp; "l" -> 23.dp; else -> 17.dp }
    val icons = if (rich) look.popIcons else "plain"
}

/**
 * A menu of choices, laid out as picked under Customize (contextMenu and popDress in ui/js): along the
 * bottom of a phone's screen, where it was asked for on a wide one. [title] only shows over a few
 * choices to pick one of, or with the song on top. [own]: the layout picked for just this kind.
 */
@Composable
fun Menu(title: String, subtitle: String, items: List<MenuItem>, onClose: () -> Unit, thumb: String = "", own: String = "same", top: (@Composable () -> Unit)? = null) {
    val style = LocalMenuStyle.current
    val look = style.look
    val picking = items.any { it.icon === Icons.Check && !it.mark || it.icon === Icons.Blank && it !== MenuLine && !it.head }
    val wide = LocalConfiguration.current.screenWidthDp > 760
    val wanted = if (picking && own == "same") if (look.popLayout == "bubble") "bubble" else "list" else if (own == "same") look.popLayout else own
    val choices = items.filter { it !== MenuLine && !it.head }
    val layout = when {
        wanted == "strip" && (choices.size !in 3..10 || look.popIcons == "none") -> "two"
        wanted == "quick" && choices.size < 3 -> "list"
        else -> wanted
    }
    val rich = layout != "list" || look.dressesMenus
    val z = Looks(rich, layout, look)
    val cover = if (rich && look.popLook == "color") coverColor(LocalContext.current, thumb.ifEmpty { style.thumb }) else Color.Black
    val context = LocalContext.current
    val uses = remember { Uses(context) }
    val pick: (MenuItem) -> Unit = {
        uses.add(it.text)
        if (!it.stays) onClose()
        it.onClick()
    }
    val bubble = layout == "bubble"
    val corner = when {
        !rich -> if (wide) 10.dp else 14.dp
        look.popRound == "soft" -> 8.dp
        look.popRound == "extra" -> 30.dp
        else -> 18.dp
    }
    val shape = RoundedCornerShape(corner)
    val back = if (rich) popGlass(look.popLook, cover) else Modifier.background(Colors.menu)
    val edge = if (!rich) Colors.line2 else Color.White.copy(alpha = if (look.popLook == "black") 0.12f else 0.17f)

    Dialog(onClose, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        val blur = rich && look.popBehind == "blur"
        SideEffect {
            window?.setWindowAnimations(0)
            window?.setDimAmount(if (!rich || look.popBehind == "clear") 0f else if (blur) 0.25f else 0.55f)
            if (blur && Build.VERSION.SDK_INT >= 31) window?.run {
                addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
                attributes = attributes.apply { blurBehindRadius = 40 }
            }
        }
        val open = if (!rich) "" else if (look.popOpen == "auto") if (bubble) "pop" else "" else look.popOpen
        val density = LocalDensity.current.density
        val opened = remember { Animatable(if (open.isEmpty()) 1f else 0f) }
        LaunchedEffect(Unit) { opened.animateTo(1f, tween(if (open == "unfold") 300 else 260, easing = if (open == "pop") CubicBezierEasing(0.25f, 1.35f, 0.45f, 1f) else CubicBezierEasing(0.2f, 0.8f, 0.3f, 1f))) }
        val shades = LocalShades.current
        // Pulled down by its head, it goes away.
        val pulled = remember { Animatable(0f) }
        val scope = rememberCoroutineScope()
        var tall by remember { mutableIntStateOf(0) }
        val grip = Modifier.draggable(rememberDraggableState { by -> scope.launch { pulled.snapTo((pulled.value + by).coerceAtLeast(0f)) } }, Orientation.Vertical, onDragStopped = { speed ->
            if (pulled.value > 90 * density || pulled.value > 24 * density && speed > 500 * density) {
                pulled.animateTo(tall * 1.1f, tween(190))
                onClose()
            } else pulled.animateTo(0f, tween(200))
        })
        CompositionLocalProvider(LocalNarrow provides !wide, LocalTight provides true) {
            Shaded(if (rich) remember(look) { com.plexora.core.Shades.player(look) } else shades) {
                Box(Modifier.fillMaxSize().clickable(remember { MutableInteractionSource() }, null, onClickLabel = "Close", onClick = onClose).safeDrawingPadding().padding(8.dp)) {
                    val place = when {
                        bubble -> Modifier.align(Alignment.Center).widthIn(max = 300.dp).fillMaxWidth().height(284.dp)
                        !wide -> Modifier.align(Alignment.BottomCenter).fillMaxWidth().heightIn(max = (LocalConfiguration.current.screenHeightDp * 0.72f).dp)
                        else -> Modifier.at(style.touch.at).widthIn(230.dp, when (layout) { "song", "quick", "strip" -> 390.dp; "two" -> 430.dp; else -> 330.dp }).then(if (layout in listOf("song", "quick", "strip", "two")) Modifier.fillMaxWidth() else Modifier)
                            .heightIn(max = (LocalConfiguration.current.screenHeightDp * 0.74f).dp)
                    }
                    Box(
                        place.onSizeChanged { tall = it.height }.graphicsLayer { translationY = pulled.value }.graphicsLayer {
                            val by = opened.value
                            if (open.isNotEmpty()) alpha = by.coerceIn(0f, 1f)
                            when (open) {
                                "slide" -> translationY = size.height * 0.6f * (1 - by)
                                "pop" -> { scaleX = 0.6f + 0.4f * by; scaleY = scaleX }
                                "unfold" -> { transformOrigin = TransformOrigin(0.5f, if (bubble) 0.5f else 1f); rotationX = -70 * (1 - by); scaleY = 0.5f + 0.5f * by }
                            }
                        }.shadow(20.dp, shape).clip(shape).then(back).border(1.dp, edge, shape).clickable(remember { MutableInteractionSource() }, null) {}.semantics { paneTitle = title }
                            .padding(if (rich && look.popRound == "extra") 9.dp else if (wide || bubble) 5.dp else 6.dp),
                    ) { Inside(z, title, subtitle, thumb, items, choices, picking, wide, corner, pick, top, uses.all, grip) }
                }
            }
        }
    }
}

/** How often each choice is picked (mh-pop-uses). */
private class Uses(context: Context) {
    private val kept = context.getSharedPreferences("menus", Context.MODE_PRIVATE)
    val all: Map<String, Int> = kept.all.mapNotNull { (k, v) -> (v as? Int)?.let { k to it } }.toMap()

    fun add(name: String) = kept.edit {
        val n = (all[name] ?: 0) + 1
        putInt(name, n)
        // (halved now and then, so what's used lately counts for more)
        if (n > 30) for ((k, v) in all + (name to n)) if (v / 2 == 0) remove(k) else putInt(k, v / 2)
    }
}

/** Goes on counting from what the old app had. */
internal fun keepUses(context: Context, uses: Map<String, Int>) = context.getSharedPreferences("menus", Context.MODE_PRIVATE).edit { for ((name, n) in uses) putInt(name, n) }

/** The glass of the menus: "clear", "black", "color" (from a [cover]) or the usual dark one. */
internal fun popGlass(kind: String, cover: Color): Modifier {
    fun sheen(from: Float, to: Float) = Brush.verticalGradient(listOf(Color.White.copy(alpha = from), Color.White.copy(alpha = to)))
    return when (kind) {
        "clear" -> Modifier.background(Color(0xE0101013)).background(sheen(0.12f, 0.03f))
        "black" -> Modifier.background(Color(0xF0000000)).background(sheen(0.055f, 0f))
        "color" -> Modifier.background(cover.copy(alpha = 0.95f)).background(sheen(0.11f, 0.02f))
        else -> Modifier.background(Brush.verticalGradient(listOf(Color(0xFF27272B), Color(0xFF161618))))
    }
}

/** Under where it was asked for and in line with it, or over it when there's no room there. */
private fun Modifier.at(touch: Offset) = layout { m, c ->
    val p = m.measure(c.copy(minWidth = 0, minHeight = 0))
    layout(c.maxWidth, c.maxHeight) {
        // (from the screen's corner to this box's, clear of the bars)
        val from = coordinates?.localToRoot(Offset.Zero) ?: Offset.Zero
        val x = touch.x - from.x + 18.dp.toPx() - p.width
        val y = touch.y - from.y + 22.dp.toPx()
        p.place(x.roundToInt().coerceIn(0, (c.maxWidth - p.width).coerceAtLeast(0)), (if (y + p.height <= c.maxHeight) y else touch.y - from.y - 22.dp.toPx() - p.height).roundToInt().coerceIn(0, (c.maxHeight - p.height).coerceAtLeast(0)))
    }
}

@Composable
private fun Inside(z: Looks, title: String, subtitle: String, thumb: String, items: List<MenuItem>, choices: List<MenuItem>, picking: Boolean, wide: Boolean, corner: androidx.compose.ui.unit.Dp, pick: (MenuItem) -> Unit, top: (@Composable () -> Unit)?, uses: Map<String, Int>, grip: Modifier) = Column {
    val white = Color.White
    if (z.layout == "song") {
        Column(grip) {
            Box(Modifier.align(Alignment.CenterHorizontally).padding(top = 5.dp, bottom = 9.dp).size(40.dp, 5.dp).clip(CircleShape).background(white.copy(alpha = 0.34f)))
            Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 2.dp, bottom = 12.dp), Arrangement.spacedBy(13.dp), Alignment.CenterVertically) {
                if (thumb.isNotEmpty()) CoverImage(thumb, 200, Modifier.size(54.dp), 9.dp)
                Column {
                    Words(title, size = 17f, weight = 700, color = white, lines = 1, line = 1.3f)
                    if (subtitle.isNotEmpty()) Words(subtitle, size = 13.5f, color = white.copy(alpha = 0.66f), lines = 1)
                }
            }
        }
        Rule(z)
    }
    val state = rememberLazyListState(if (z.layout == "bubble") choices.indexOfFirst { it.icon === Icons.Check }.coerceAtLeast(0) else 0)
    LazyColumn(Modifier.weight(1f, fill = false), state, verticalArrangement = if (z.layout == "bubble") Arrangement.Center else Arrangement.Top) {
        if ((picking || top != null && title.isNotEmpty()) && z.layout != "song" && title.isNotEmpty()) item {
            Words(title, Modifier.padding(start = 10.dp, end = 10.dp, top = 7.dp, bottom = 3.dp), if (z.rich) 13f else 12f, 600, if (z.rich) white.copy(alpha = 0.62f) else Colors.text3, spacing = 0.24f)
        }
        if (top != null) item { Box(Modifier.padding(horizontal = 4.dp)) { top() } }
        when (z.layout) {
            "strip" -> item { Strip(z, choices, pick) }
            "two" -> items(choices.chunked(2)) { pair ->
                Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    for (m in pair) OneChoice(z, m, choices.indexOf(m), wide, corner, Modifier.weight(1f), pick)
                    if (pair.size == 1) Spacer(Modifier.weight(1f))
                }
            }
            else -> {
                // The three used most, in the menu's own order; the first few until it's known.
                val quick = if (z.layout != "quick") emptyList() else if (choices.size == 3) choices else choices.filter { it.icon !== Icons.Trash && it.icon !== Icons.Close && it.icon !== Icons.Check }
                    .sortedByDescending { (uses[it.text] ?: 0) - if (it.icon === Icons.Plus) 0.5f else 0f }.take(3).takeIf { it.size == 3 }.orEmpty().sortedBy(choices::indexOf)
                if (quick.isNotEmpty()) item { Quick(z, quick, pick) }
                val rest = items.filter { it !in quick }.let { l -> l.filterIndexed { i, m -> m !== MenuLine || i > 0 && i < l.lastIndex && l[i - 1] !== MenuLine } }
                items(rest) { if (it === MenuLine) Rule(z) else if (it.head) Words(it.text, Modifier.padding(start = 12.dp, end = 12.dp, top = 10.dp, bottom = 4.dp), 12f, 600, Colors.text3, 1) else OneChoice(z, it, choices.indexOf(it), wide, corner, Modifier, pick) }
            }
        }
    }
}

@Composable
private fun Rule(z: Looks) = Box(Modifier.padding(horizontal = 6.dp, vertical = 5.dp).fillMaxWidth().height(1.dp).background(if (z.rich) Color.White.copy(alpha = 0.13f) else Color(0xFF333338)))

@Composable
private fun OneIcon(z: Looks, m: MenuItem, i: Int, size: androidx.compose.ui.unit.Dp = z.icon) = (m.alt.takeIf { z.rich } ?: m.icon).let { icon -> when {
    m.pic != null -> CoverImage(m.pic, 100, Modifier.size(if (!z.rich) 26.dp else when (z.look.popSize) { "s" -> 28.dp; "l" -> 50.dp; else -> 38.dp }), if (z.look.popRound == "extra") 14.dp else 7.dp, m.icon)
    z.icons == "color" && icon !== Icons.Check && icon !== Icons.Blank -> Box(Modifier.clip(RoundedCornerShape(10.dp)).background(hues[i.coerceAtLeast(0) % hues.size]).padding(6.dp)) { Icon(icon, null, Modifier.size(size), Color.White) }
    else -> Icon(icon, null, Modifier.size(size), if (z.rich) Color.White.copy(alpha = 0.8f) else Colors.text2)
} }

@Composable
private fun OneChoice(z: Looks, m: MenuItem, i: Int, wide: Boolean, corner: androidx.compose.ui.unit.Dp, modifier: Modifier, pick: (MenuItem) -> Unit) {
    val on = m.icon === Icons.Check && !m.mark
    val tight = z.layout == "bubble"
    val side = if (tight) 11.dp else if (wide) 10.dp else 12.dp
    val up = if (tight) 9.dp else when { !z.rich || z.look.popSize == "m" -> if (wide) 7.dp else 12.dp; z.look.popSize == "s" -> 7.dp; else -> 16.dp }
    Row(
        modifier.fillMaxWidth().clip(RoundedCornerShape(if (!z.rich) 6.dp else if (corner == 8.dp) 5.dp else if (corner == 30.dp) 22.dp else 12.dp)).background(if (on && z.rich) Color.White.copy(alpha = 0.13f) else Color.Transparent)
            .clickable { pick(m) }.semantics { if (on) selected = true }.padding(horizontal = side, vertical = up),
        Arrangement.spacedBy(if (z.rich && !tight) 14.dp else 11.dp), Alignment.CenterVertically,
    ) {
        if (!(z.icons == "none" && !on && m.icon !== Icons.Blank) && !(z.rich && m.alt == null && (on || m.icon === Icons.Blank))) OneIcon(z, m, i)
        Column(Modifier.weight(1f)) {
            Words(m.text, size = if (z.text > 0) z.text else if (tight || z.layout == "two") 14.5f else if (wide) 14f else 15f, color = if (z.rich) Color.White else Colors.text, lines = if (z.layout == "two") 2 else 3)
            if (m.about.isNotEmpty()) Words(m.about, size = z.small, color = if (z.rich) Color.White.copy(alpha = 0.64f) else Colors.text2, line = 1.35f, lines = 4)
        }
        if (z.rich && on && z.layout != "two") Icon(Icons.Check, "Chosen now", Modifier.size(z.icon), Color.White)
    }
}

/** The first few, big, beside each other. */
@Composable
private fun Quick(z: Looks, items: List<MenuItem>, pick: (MenuItem) -> Unit) = Row(Modifier.padding(start = 6.dp, end = 6.dp, top = 6.dp, bottom = 8.dp), Arrangement.spacedBy(8.dp)) {
    items.forEachIndexed { i, m ->
        Column(
            Modifier.weight(1f).clip(RoundedCornerShape(17.dp)).background(Color.White.copy(alpha = 0.11f)).clickable { pick(m) }.heightIn(min = when (z.look.popSize) { "s" -> 82.dp; "l" -> 126.dp; else -> 104.dp }).padding(horizontal = 7.dp, vertical = 13.dp),
            Arrangement.spacedBy(9.dp, Alignment.CenterVertically), Alignment.CenterHorizontally,
        ) {
            if (z.icons != "none") OneIcon(z, m, i, when (z.look.popSize) { "s" -> 22.dp; "l" -> 34.dp; else -> 28.dp })
            Words(m.text, size = when (z.look.popSize) { "s" -> 12.5f; "l" -> 16.5f; else -> 14f }, weight = 600, color = Color.White, lines = 2, line = 1.25f, align = TextAlign.Center)
        }
    }
}

/** The choices as a row of their icons, slid sideways, with the name of the middle one, tapped to choose it, under them. */
@Composable
private fun Strip(z: Looks, items: List<MenuItem>, pick: (MenuItem) -> Unit) = Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
    val state = rememberLazyListState(items.indexOfFirst { it.icon === Icons.Check }.let { if (it < 0) (items.size - 1) / 2 else it })
    val scope = rememberCoroutineScope()
    val at by remember { derivedStateOf { state.layoutInfo.run { val mid = (viewportStartOffset + viewportEndOffset) / 2; visibleItemsInfo.minByOrNull { kotlin.math.abs(it.offset + it.size / 2 - mid) }?.index ?: state.firstVisibleItemIndex } } }
    val now = items[at.coerceIn(items.indices)]
    BoxWithConstraints(Modifier.padding(start = 4.dp, end = 4.dp, top = 2.dp).fillMaxWidth().height(74.dp)) {
        Box(Modifier.align(Alignment.TopCenter).padding(top = 9.dp).size(56.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.2f)).border(1.5.dp, Color.White.copy(alpha = 0.75f), CircleShape))
        LazyRow(
            Modifier.fillMaxSize().graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }.drawWithContent {
                drawContent()
                drawRect(Brush.horizontalGradient(0f to Color.Transparent, 0.14f to Color.Black, 0.86f to Color.Black, 1f to Color.Transparent), blendMode = BlendMode.DstIn)
            },
            state, contentPadding = PaddingValues(horizontal = (maxWidth - 62.dp) / 2), flingBehavior = rememberSnapFlingBehavior(state),
        ) {
            itemsIndexed(items) { i, m ->
                Box(
                    Modifier.size(62.dp, 74.dp).clip(CircleShape).clickable(remember { MutableInteractionSource() }, null) {
                        val info = state.layoutInfo
                        val me = info.visibleItemsInfo.find { it.index == i }
                        if (i == at) pick(m) else if (me != null) scope.launch { state.animateScrollBy(me.offset + me.size / 2f - (info.viewportStartOffset + info.viewportEndOffset) / 2f) }
                    }.semantics { contentDescription = m.text; selected = i == at },
                    Alignment.Center,
                ) { OneIcon(z, m, i, 24.dp) }
            }
        }
    }
    Column(
        Modifier.padding(start = 10.dp, end = 10.dp, top = 2.dp, bottom = 6.dp).fillMaxWidth().heightIn(min = 52.dp).clip(RoundedCornerShape(18.dp)).background(Color.White.copy(alpha = 0.11f)).clickable { pick(now) }.padding(horizontal = 14.dp, vertical = 7.dp),
        Arrangement.Center, Alignment.CenterHorizontally,
    ) {
        Words(now.text, size = when (z.look.popSize) { "s" -> 14f; "l" -> 18f; else -> 15.5f }, weight = 600, color = Color.White, align = TextAlign.Center)
        val say = now.about.ifEmpty { if (now.icon === Icons.Check) "Chosen now" else "" }
        if (say.isNotEmpty()) Words(say, size = 12f, color = Color.White.copy(alpha = 0.66f), align = TextAlign.Center)
    }
}
