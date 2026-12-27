package com.plexora.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.plexora.core.Look
import com.plexora.core.Shades

/** How menus look, and the cover of the song playing for the ones that aren't about something with a cover. */
data class MenuStyle(val look: Look = Look(), val thumb: String = "")

val LocalMenuStyle = staticCompositionLocalOf { MenuStyle() }

private val hues = listOf(0xFF5B9CFF, 0xFF2FC5CC, 0xFFA98BFF, 0xFFFF9D5C, 0xFFF77FB4, 0xFF6FD08C, 0xFFEBC454).map { Color(it) }

/** A menu of choices, laid out as picked under Customize. [thumb]: the cover of what it's about. [own]: the layout picked for just this kind, unless "same". */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Menu(title: String, subtitle: String, items: List<MenuItem>, onClose: () -> Unit, thumb: String = "", own: String = "same", top: (@Composable () -> Unit)? = null) {
    val style = LocalMenuStyle.current
    val look = style.look
    // (picking one of a few is a list or a bubble: its marks say which it is now)
    val picking = items.any { it.icon === Icons.Check || it.icon === Icons.Blank }
    val wanted = if (own == "same") look.popLayout else own
    val layout = when {
        wanted == "bubble" -> "bubble"
        picking && own == "same" -> "list"
        wanted == "strip" && (items.size < 3 || look.popIcons == "none") -> "list"
        wanted == "quick" && items.size < 4 -> "list"
        else -> wanted
    }
    val cover = if (look.popLook == "color") coverColor(LocalContext.current, thumb.ifEmpty { style.thumb }) else Color.Black
    val shades = if (look.popLook == "dark") LocalShades.current else Shades.on(cover.rgb, Colors.accent.rgb)
    val back = when (look.popLook) {
        "clear" -> Color.Black.copy(alpha = 0.8f)
        "black" -> Color.Black.copy(alpha = 0.92f)
        "color" -> cover.copy(alpha = 0.96f)
        else -> Colors.raised
    }
    val corner = when (look.popRound) { "soft" -> 8.dp; "extra" -> 40.dp; else -> 28.dp }
    val usual = LocalDensity.current
    val scale = when (look.popSize) { "s" -> 0.88f; "l" -> 1.14f; else -> 1f }
    val pick: (MenuItem) -> Unit = {
        if (!it.stays) onClose()
        it.onClick()
    }

    @Composable
    fun Inside(modifier: Modifier) = CompositionLocalProvider(LocalDensity provides Density(usual.density * scale, usual.fontScale)) {
        Column(modifier) {
            Row(Modifier.padding(horizontal = 20.dp).padding(bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (layout == "song" && thumb.isNotEmpty()) {
                    CoverImage(thumb, 200, Modifier.size(56.dp))
                    Spacer(Modifier.width(14.dp))
                }
                Column {
                    if (layout == "song") Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis) else OneLine(title, bold = true)
                    if (subtitle.isNotEmpty()) OneLine(subtitle, color = Colors.text2, small = true)
                }
            }
            LazyColumn(Modifier.weight(1f, fill = false)) {
                if (top != null) item { Box(Modifier.padding(horizontal = 8.dp)) { top() } }
                when (layout) {
                    "strip" -> item { Strip(items, look.popIcons, pick) }
                    "two" -> items(items.chunked(2)) { pair ->
                        Row(Modifier.padding(horizontal = 12.dp)) {
                            for (m in pair) OneChoice(m, items.indexOf(m), look.popIcons, Modifier.weight(1f), pick)
                            if (pair.size == 1) Spacer(Modifier.weight(1f))
                        }
                    }
                    else -> {
                        if (layout == "quick") item { Quick(items.take(3), look.popIcons, pick) }
                        items(if (layout == "quick") items.drop(3) else items) { OneChoice(it, items.indexOf(it), look.popIcons, Modifier.padding(horizontal = 12.dp), pick) }
                    }
                }
            }
        }
    }
    Shaded(shades) {
        if (layout == "bubble") {
            Dialog(onClose) {
                Surface(
                    Modifier.widthIn(max = 300.dp).heightIn(max = 460.dp), RoundedCornerShape(corner.coerceAtMost(32.dp)), color = if (look.popLook == "clear") Color.Black.copy(alpha = 0.86f) else back, contentColor = Colors.text,
                    border = BorderStroke(1.dp, Colors.text3.copy(alpha = 0.35f)),
                ) { Inside(Modifier.padding(vertical = 18.dp)) }
            }
        } else {
            ModalBottomSheet(
                onClose, containerColor = back, contentColor = Colors.text, shape = RoundedCornerShape(topStart = corner, topEnd = corner),
                scrimColor = if (look.popBehind == "clear") Color.Transparent else BottomSheetDefaults.ScrimColor,
            ) { Inside(Modifier.navigationBarsPadding()) }
        }
    }
}

@Composable
private fun tintOf(m: MenuItem, i: Int, icons: String) = if (m.danger) Colors.red else if (icons == "color") hues[i.coerceAtLeast(0) % hues.size] else Colors.text

@Composable
private fun OneChoice(m: MenuItem, i: Int, icons: String, modifier: Modifier, pick: (MenuItem) -> Unit) = ItemRow(
    m.text, m.about, modifier,
    lead = if (icons == "none" && m.icon !== Icons.Check && m.icon !== Icons.Blank) null else ({ Icon(m.icon, null, tint = tintOf(m, i, icons)) }),
    lines = 4,
) { pick(m) }

/** The first few, big, beside each other. */
@Composable
private fun Quick(items: List<MenuItem>, icons: String, pick: (MenuItem) -> Unit) = Row(Modifier.padding(horizontal = 16.dp, vertical = 6.dp), Arrangement.spacedBy(8.dp)) {
    items.forEachIndexed { i, m ->
        Column(
            Modifier.weight(1f).clip(RoundedCornerShape(14.dp)).background(Colors.active).clickable { pick(m) }.heightIn(min = 96.dp).padding(8.dp),
            Arrangement.spacedBy(8.dp, Alignment.CenterVertically), Alignment.CenterHorizontally,
        ) {
            if (icons != "none") Icon(m.icon, null, Modifier.size(28.dp), tintOf(m, i, icons))
            Text(m.text, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

/** A row of icons. Tapped, one says what it does on the button under them. */
@Composable
private fun Strip(items: List<MenuItem>, icons: String, pick: (MenuItem) -> Unit) = Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
    var at by remember { mutableIntStateOf(0) }
    val now = items[at.coerceIn(items.indices)]
    Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp), Arrangement.spacedBy(8.dp)) {
        items.forEachIndexed { i, m ->
            Box(
                Modifier.size(56.dp).clip(CircleShape).background(if (m === now) Colors.active else Color.Transparent).clickable { at = i }.semantics { contentDescription = m.text; selected = m === now },
                Alignment.Center,
            ) { Icon(m.icon, null, tint = tintOf(m, i, icons)) }
        }
    }
    if (now.about.isNotEmpty()) Text(now.about, Modifier.padding(horizontal = 20.dp), color = Colors.text2, style = MaterialTheme.typography.bodyMedium)
    Button({ pick(now) }, Modifier.padding(16.dp).heightIn(min = 52.dp)) { Text(now.text) }
}
