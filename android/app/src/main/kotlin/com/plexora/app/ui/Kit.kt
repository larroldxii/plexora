package com.plexora.app.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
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
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp

/* The pieces every page is made of, with the sizes and shapes of the Tauri app's (ui/styles.css). */

/** Whether the screen is as narrow as a phone's (the page's 760 px). */
val LocalNarrow = compositionLocalOf { true }

/** What the bars that float over the page take of it. */
val LocalBars = compositionLocalOf { PaddingValues() }

/** The page's own edges (.view), clear of the bars over it. */
@Composable
fun pageEdges(top: Dp = if (LocalNarrow.current) 4.dp else 6.dp): PaddingValues {
    val bars = LocalBars.current
    val dir = LocalLayoutDirection.current
    val side = pageSide
    return PaddingValues(
        bars.calculateStartPadding(dir) + side, bars.calculateTopPadding() + top,
        bars.calculateEndPadding(dir) + side, bars.calculateBottomPadding() + if (LocalNarrow.current) 28.dp else 48.dp,
    )
}

val pageSide: Dp @Composable get() = if (LocalNarrow.current) 14.dp else 32.dp

fun words(size: Float, weight: Int = 400, line: Float = 1.45f, spacing: Float = 0f) = TextStyle(
    fontSize = size.sp, fontWeight = FontWeight(weight), lineHeight = line.em, letterSpacing = spacing.sp,
    lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None),
)

/** Words: their size in px as the page has it, how bold, and on how many lines at most. */
@Composable
fun Words(
    text: String,
    modifier: Modifier = Modifier,
    size: Float = if (LocalNarrow.current) 15f else 14f,
    weight: Int = 400,
    color: Color = LocalContentColor.current,
    lines: Int = Int.MAX_VALUE,
    line: Float = 1.45f,
    spacing: Float = 0f,
    align: TextAlign? = null,
    style: TextStyle = TextStyle.Default,
) = Text(text, modifier, color, textAlign = align, maxLines = lines, overflow = TextOverflow.Ellipsis, style = words(size, weight, line, spacing).merge(style))

/** Darker or lighter under a finger, as the page's buttons are. */
enum class Kind { NORMAL, PRIMARY, BLUE, GHOST, DANGER, GHOST_DANGER }

/** A pill-shaped button (.btn), small (.sm), as usual, or large (.lg). */
@Composable
fun Btn(text: String, modifier: Modifier = Modifier, icon: ImageVector? = null, kind: Kind = Kind.NORMAL, small: Boolean = false, large: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
    val back = when (kind) {
        Kind.PRIMARY -> Colors.text
        Kind.BLUE -> Colors.accent
        Kind.GHOST, Kind.GHOST_DANGER -> Color.Transparent
        else -> Colors.raised
    }
    val ink = when (kind) {
        Kind.PRIMARY -> Colors.onText
        Kind.BLUE -> Colors.onAccent
        Kind.GHOST -> Colors.text2
        Kind.DANGER, Kind.GHOST_DANGER -> Colors.red
        else -> Colors.text
    }
    val size = if (small) 13f else if (large) 14.5f else 13.5f
    Row(
        modifier.alpha(if (enabled) 1f else 0.4f).clip(RoundedCornerShape(if (large) 22.dp else 18.dp)).background(back)
            .clickable(enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = if (small) 12.dp else if (large) 22.dp else 15.dp, vertical = if (small) 5.dp else if (large) 11.dp else 8.dp),
        Arrangement.spacedBy(7.dp, Alignment.CenterHorizontally), Alignment.CenterVertically,
    ) {
        if (icon != null) Icon(icon, null, Modifier.size(17.dp), ink)
        Words(text, size = size, weight = 600, color = ink, lines = 1)
    }
}

/** A round button with just an icon (.iconbtn). */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun IconBtn(
    icon: ImageVector,
    label: String,
    modifier: Modifier = Modifier,
    size: Dp = 34.dp,
    of: Dp = 20.dp,
    tint: Color = Colors.text2,
    back: Color = Color.Transparent,
    enabled: Boolean = true,
    onHold: (() -> Unit)? = null,
    onClick: () -> Unit,
) = Box(
    modifier.size(size).alpha(if (enabled) 1f else 0.35f).clip(CircleShape).background(back)
        .combinedClickable(enabled, role = Role.Button, onLongClick = onHold, onClick = onClick),
    Alignment.Center,
) { Icon(icon, label, Modifier.size(of), tint) }

/** A row of choices, one of them lit (.pills), that scrolls sideways when it's long. */
@Composable
fun <T> Pills(all: List<Pair<T, String>>, now: T?, modifier: Modifier = Modifier, pick: (T) -> Unit) = Row(modifier.horizontalScroll(rememberScrollState()), Arrangement.spacedBy(6.dp)) {
    for ((v, name) in all) Pill(name, v == now) { pick(v) }
}

@Composable
fun Pill(name: String, on: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) = Words(
    name,
    modifier.clip(CircleShape).background(if (on) Colors.text else Colors.surface).clickable(role = Role.Tab, onClick = onClick).padding(horizontal = 13.dp, vertical = 5.dp),
    13f, 500, if (on) Colors.onText else Colors.text2, 1,
)

/** The same in one bar (.seg), on more lines when it doesn't fit. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun <T> Seg(all: List<Pair<T, String>>, now: T?, modifier: Modifier = Modifier, pick: (T) -> Unit) = FlowRow(
    modifier.clip(RoundedCornerShape(18.dp)).background(Colors.raised).padding(3.dp), Arrangement.spacedBy(2.dp),
) {
    for ((v, name) in all) Words(
        name,
        Modifier.clip(RoundedCornerShape(15.dp)).background(if (v == now) Colors.text else Color.Transparent).clickable(role = Role.RadioButton) { pick(v) }
            .padding(horizontal = if (LocalNarrow.current) 11.dp else 14.dp, vertical = 6.dp),
        13.5f, 500, if (v == now) Colors.onText else Colors.text2, 1,
    )
}

enum class BadgeTone { PLAIN, OK, WARN, BAD, BLUE }

/** A word in a small box (.pill). */
@Composable
fun Badge(text: String, modifier: Modifier = Modifier, tone: BadgeTone = BadgeTone.PLAIN) {
    val (back, ink) = when (tone) {
        BadgeTone.PLAIN -> Colors.raised to Colors.text2
        BadgeTone.OK -> Colors.green.copy(alpha = 0.12f) to Colors.green
        BadgeTone.WARN -> Colors.amber.copy(alpha = 0.12f) to Colors.amber
        BadgeTone.BAD -> Color(0x1FFF5F57) to Color(0xFFFF8A84)
        BadgeTone.BLUE -> Colors.accent.copy(alpha = 0.2f) to Colors.accentText
    }
    Words(text, modifier.clip(RoundedCornerShape(6.dp)).background(back).padding(horizontal = 7.dp, vertical = 1.dp), 12f, 600, ink, 1)
}

/** A song's format in a thin frame (.fmt), blue when it's hi-res. */
@Composable
fun FormatMark(text: String, hires: Boolean, modifier: Modifier = Modifier) = Words(
    text, modifier.border(1.dp, if (hires) Colors.accentHi else Colors.line2, RoundedCornerShape(5.dp)).padding(horizontal = 6.dp),
    11.5f, 600, if (hires) Colors.accentText else Colors.text2, 1, 18 / 11.5f,
)

/** A heading over part of a page (h2.sec-title). */
@Composable
fun Title(text: String, modifier: Modifier = Modifier, first: Boolean = false) {
    val narrow = LocalNarrow.current
    Words(text, modifier.padding(top = if (first) 10.dp else if (narrow) 24.dp else 34.dp, bottom = if (narrow) 10.dp else 14.dp), if (narrow) 19f else 22f, 700, line = 1.33f, spacing = -0.2f)
}

/** Settings that go together: a name, what they're about, and a panel of rows (.group). */
@Composable
fun Group(title: String, about: String = "", modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) = Column(modifier.fillMaxWidth().widthIn(max = 980.dp).padding(bottom = if (LocalNarrow.current) 24.dp else 30.dp)) {
    if (title.isNotEmpty()) Words(title, Modifier.found(title).padding(bottom = if (about.isEmpty()) 10.dp else 4.dp), 18f, 700, line = 1.33f)
    if (about.isNotEmpty()) Words(about, Modifier.padding(bottom = 12.dp), color = Colors.text2)
    content()
}

@Composable
fun Panel(modifier: Modifier = Modifier, pad: Boolean = false, content: @Composable ColumnScope.() -> Unit) =
    Column(modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Colors.surface).padding(horizontal = if (LocalNarrow.current && !pad) 14.dp else 18.dp, vertical = if (pad) 16.dp else 4.dp), content = content)

/** A line under a row, except the last. */
@Composable
fun Modifier.ruled(last: Boolean): Modifier {
    val c = Colors.line
    return if (last) this else drawBehind { drawLine(c, Offset(0f, size.height), Offset(size.width, size.height), 1.dp.toPx()) }
}

/** A setting (.prow): its name beside what changes it, or over it where there's little room, and a hint. */
@Composable
fun Setting(name: String, hint: String = "", last: Boolean = false, content: @Composable ColumnScope.() -> Unit) {
    val body: @Composable ColumnScope.() -> Unit = {
        content()
        if (hint.isNotEmpty()) Words(hint, Modifier.padding(top = 5.dp), 12.5f, color = Colors.text3)
    }
    if (LocalNarrow.current || LocalTight.current) Column(Modifier.fillMaxWidth().found(name).ruled(last).padding(vertical = 13.dp), Arrangement.spacedBy(6.dp)) {
        if (name.isNotEmpty()) Words(name, color = Colors.text2)
        Column(content = body)
    } else Row(Modifier.fillMaxWidth().found(name).ruled(last).padding(vertical = 13.dp), Arrangement.spacedBy(18.dp), Alignment.CenterVertically) {
        Words(name, Modifier.width(220.dp), color = Colors.text2)
        Column(Modifier.weight(1f), content = body)
    }
}

/** Beside the list of a page's sections there's less room. */
val LocalTight = compositionLocalOf { false }

/** A box to tick, with words beside it (label.check). */
@Composable
fun Check(text: String, on: Boolean, modifier: Modifier = Modifier, enabled: Boolean = true, set: (Boolean) -> Unit) = Row(
    modifier.clip(RoundedCornerShape(6.dp)).clickable(enabled, role = Role.Checkbox) { set(!on) }.padding(vertical = 3.dp), Arrangement.spacedBy(9.dp), Alignment.CenterVertically,
) {
    Box(
        Modifier.size(16.dp).clip(RoundedCornerShape(3.dp)).background(if (on) Colors.accent else Color.Transparent).border(1.dp, if (on) Colors.accent else Colors.text3, RoundedCornerShape(3.dp)),
        Alignment.Center,
    ) { if (on) Icon(Icons.Check, null, Modifier.size(13.dp), Colors.onAccent) }
    if (text.isNotEmpty()) Words(text)
}

/** A choice from a list that opens from it (select). */
@Composable
fun <T> Select(name: String, choices: List<Choice<T>>, value: T?, modifier: Modifier = Modifier, enabled: Boolean = true, set: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val now = choices.find { it.value == value }
    Row(
        modifier.alpha(if (enabled) 1f else 0.5f).clip(RoundedCornerShape(8.dp)).background(Colors.surface).border(1.dp, Colors.line2, RoundedCornerShape(8.dp))
            .clickable(enabled, "Choose", Role.DropdownList) { open = true }.semantics { contentDescription = "$name: ${now?.name.orEmpty()}" }.padding(start = 10.dp, end = 8.dp, top = 7.dp, bottom = 7.dp),
        Arrangement.spacedBy(8.dp), Alignment.CenterVertically,
    ) {
        Words(now?.name.orEmpty(), Modifier.weight(1f, false), lines = 1)
        Icon(Icons.Down, null, Modifier.size(16.dp), Colors.text2)
    }
    if (open) Menu(name, "", choices.map { c -> MenuItem(if (c.value == value) Icons.Check else Icons.Blank, c.name, about = c.about) { set(c.value) } }, { open = false })
}

/** A box to type in (input). */
@Composable
fun Field(
    value: String, set: (String) -> Unit, modifier: Modifier = Modifier, hint: String = "", label: String = hint, secret: Boolean = false, lines: Int = 1, number: Boolean = false, onDone: (() -> Unit)? = null,
) {
    var on by remember { mutableStateOf(false) }
    BasicTextField(
        value, set, modifier.onFocusChanged { on = it.isFocused }.semantics { if (label.isNotEmpty()) contentDescription = label },
        textStyle = words(if (LocalNarrow.current) 15f else 14f).copy(color = Colors.text), singleLine = lines == 1, minLines = lines,
        cursorBrush = SolidColor(Colors.text), visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(keyboardType = if (secret) KeyboardType.Password else if (number) KeyboardType.Number else KeyboardType.Text, imeAction = if (lines > 1) ImeAction.Default else ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = onDone?.let { f -> { f() } }),
        decorationBox = { inner ->
            Box(Modifier.clip(RoundedCornerShape(8.dp)).background(Colors.surface).border(1.dp, if (on) Colors.accent else Colors.line2, RoundedCornerShape(8.dp)).padding(horizontal = 10.dp, vertical = 7.dp)) {
                if (value.isEmpty()) Words(hint, color = Colors.text3, lines = 1)
                inner()
            }
        },
    )
}

/** The search box of the top bar (.search). */
@Composable
fun SearchBox(value: String, set: (String) -> Unit, modifier: Modifier = Modifier, hint: String = "Search", onDone: () -> Unit = {}) {
    val narrow = LocalNarrow.current
    BasicTextField(
        value, set, modifier.semantics { contentDescription = hint }, textStyle = words(13.5f).copy(color = Colors.text), singleLine = true, cursorBrush = SolidColor(Colors.text),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions(onSearch = { onDone() }),
        decorationBox = { inner ->
            Row(
                Modifier.height(if (narrow) 38.dp else 34.dp).clip(CircleShape).background(Colors.surface).border(1.dp, Colors.line, CircleShape).padding(start = 10.dp, end = 12.dp),
                Arrangement.spacedBy(6.dp), Alignment.CenterVertically,
            ) {
                Icon(Icons.Search, null, Modifier.size(16.dp), Colors.text3)
                Box(Modifier.weight(1f)) {
                    if (value.isEmpty()) Words(hint, size = 13.5f, color = Colors.text3, lines = 1)
                    inner()
                }
                if (value.isNotEmpty()) IconBtn(Icons.Close, "Clear", size = 24.dp, of = 14.dp) { set("") }
            }
        },
    )
}

/** Nothing here: a picture, what's missing, and what to do about it (.empty). */
@Composable
fun Nothing(icon: ImageVector, title: String, about: String, modifier: Modifier = Modifier, action: @Composable () -> Unit = {}) = Column(
    modifier.fillMaxWidth().padding(horizontal = if (LocalNarrow.current) 12.dp else 20.dp, vertical = if (LocalNarrow.current) 56.dp else 90.dp), horizontalAlignment = Alignment.CenterHorizontally,
) {
    Box(Modifier.size(64.dp).clip(RoundedCornerShape(14.dp)).background(Colors.raised), Alignment.Center) { Icon(icon, null, Modifier.size(28.dp), Colors.text2) }
    Words(title, Modifier.padding(top = 16.dp, bottom = 6.dp), 22f, 700, Colors.text, line = 1.33f, align = TextAlign.Center)
    Words(about, Modifier.widthIn(max = 480.dp).padding(bottom = 20.dp), color = Colors.text2, align = TextAlign.Center)
    action()
}

/** Written in [color], icons as well. */
@Composable
fun Inked(color: Color, content: @Composable () -> Unit) = CompositionLocalProvider(LocalContentColor provides color, content = content)

/** A heading with something to do at its end (.hs-head). */
@Composable
fun Heading(title: String, action: String = "", modifier: Modifier = Modifier, first: Boolean = false, onAction: () -> Unit = {}) = Row(
    modifier.fillMaxWidth().padding(top = if (first) 10.dp else if (LocalNarrow.current) 24.dp else 34.dp, bottom = if (LocalNarrow.current) 10.dp else 14.dp), Arrangement.spacedBy(4.dp), Alignment.CenterVertically,
) {
    Words(title, Modifier.weight(1f), if (LocalNarrow.current) 19f else 22f, 700, lines = 1, line = 1.33f, spacing = -0.2f)
    if (action.isNotEmpty()) Words(action, Modifier.clip(CircleShape).clickable(role = Role.Button, onClick = onAction).padding(horizontal = 8.dp, vertical = 6.dp), 13.5f, 600, Colors.text2, 1)
}

/** As many beside each other as fit at [min] wide (a page's grid whose things all show). */
@Composable
fun <T> Fitted(all: List<T>, min: Dp, gap: Dp, down: Dp = gap, modifier: Modifier = Modifier, one: @Composable (T, Modifier) -> Unit) = androidx.compose.foundation.layout.BoxWithConstraints(modifier) {
    val n = ((maxWidth + gap) / (min + gap)).toInt().coerceAtLeast(1)
    Column(verticalArrangement = Arrangement.spacedBy(down)) {
        for (row in all.chunked(n)) Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
            for (x in row) one(x, Modifier.weight(1f))
            repeat(n - row.size) { Box(Modifier.weight(1f)) }
        }
    }
}
