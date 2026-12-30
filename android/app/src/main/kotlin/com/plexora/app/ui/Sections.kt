package com.plexora.app.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.plexora.app.AppModel
import com.plexora.app.Page
import kotlinx.coroutines.delay

/** A part of a page like Settings: a list of them, and each on a page of its own. */
class Part(val id: String, val icon: ImageVector, val title: String, val about: String, /** The heading it's under. */ val under: String = "")

/** A setting that can be found: the part it's in, its name there, and other words for it. */
class Findable(val part: String, val name: String, val words: String)

/** What was just found, so that it's scrolled to and pointed at. */
val LocalFound = compositionLocalOf { "" }

/** Scrolled to, and lit for a moment, when it's what was just found. */
@Composable
fun Modifier.found(name: String): Modifier {
    if (name.isEmpty() || LocalFound.current != name) return this
    val view = remember { BringIntoViewRequester() }
    val light = remember { Animatable(0.3f) }
    LaunchedEffect(Unit) {
        view.bringIntoView()
        light.animateTo(0f, tween(1800, 700))
    }
    val c = Colors.accent
    return bringIntoViewRequester(view).drawBehind { drawRect(c, alpha = light.value) }
}

/** The settings with every word of [asked] in their names, then those with them in their part's name or the words for them. */
fun find(finds: List<Findable>, parts: List<Part>, asked: String): List<Findable> {
    val want = asked.lowercase().replace("color", "colour").replace("gray", "grey").split(Regex("\\s+")).filter { it.isNotEmpty() }
    fun has(text: String) = want.all { it in text.lowercase() }
    val all = parts.filter { !it.id.startsWith("@") }.map { Findable(it.id, "", it.about) } + finds
    return all.mapNotNull { f ->
        val part = parts.first { it.id == f.part }.title
        val rank = if (has(f.name.ifEmpty { part })) 0 else if (has("${f.name} $part")) 1 else if (has("${f.name} $part ${f.words}")) 2 else return@mapNotNull null
        rank to f
    }.sortedBy { it.first }.map { it.second }.take(14)
}

/** Whether the list of parts stays on the left, beside the one that's open. */
@Composable
fun partsBeside(): Boolean = LocalConfiguration.current.screenWidthDp >= 900

/** A page in parts: the list of them, the one that's open ([at]), or both (secHtml). [open] opens one; in place of the last from beside the list, so that Back goes to the list. */
@Composable
fun PartsPage(
    model: AppModel, title: String, icon: ImageVector, parts: List<Part>, at: String, page: (String) -> Page, /** How a part is set now. */ now: (String) -> String = { "" }, finds: List<Findable> = emptyList(), actions: (@Composable RowScope.() -> Unit)? = null, body: @Composable ColumnScope.(String) -> Unit,
) {
    val part = parts.find { it.id == at }
    val wide = partsBeside()
    val shown = part ?: if (wide) parts.first { !it.id.startsWith("@") } else null
    var asked by remember { mutableStateOf("") }
    val sought = model.sought
    // (what was found is lit once)
    LaunchedEffect(sought) {
        if (sought.isNotEmpty()) {
            delay(2600)
            model.sought = ""
        }
    }
    fun open(id: String) = when {
        id == "@customize" -> model.open(Page.Customize())
        id == at -> {}
        part == null -> model.open(page(id))
        else -> model.swap(page(id))
    }
    fun go(f: Findable) {
        asked = ""
        model.sought = f.name
        open(f.part)
    }
    val found = if (asked.isBlank()) emptyList() else find(finds, parts, asked)
    val list: @Composable ColumnScope.() -> Unit = {
        if (finds.isNotEmpty()) SearchBox(asked, { asked = it }, Modifier.fillMaxWidth().padding(bottom = if (wide) 10.dp else 18.dp), "Find a setting") { found.firstOrNull()?.let(::go) }
        if (asked.isNotBlank()) {
            if (found.isEmpty()) Words("No setting has that in its name.", Modifier.padding(horizontal = 12.dp, vertical = 10.dp), color = Colors.text2)
            else Items(wide) {
                for (f in found) {
                    val p = parts.first { it.id == f.part }
                    Item(p.icon, f.name.ifEmpty { p.title }, if (f.name.isEmpty()) "" else p.title, wide, last = f === found.last()) { go(f) }
                }
            }
        } else for ((under, some) in parts.groupBy { it.under }) {
            if (under.isNotEmpty()) Words(under, Modifier.padding(start = if (wide) 12.dp else 4.dp, bottom = if (wide) 4.dp else 8.dp), 13f, 600, Colors.text2)
            Items(wide) {
                for (p in some) Item(p.icon, p.title, if (wide) "" else p.about, wide, now = now(p.id), dot = if (p.id == "colours") Colors.accent else null, on = p == shown, last = p == some.last()) { open(p.id) }
            }
            if (some.last() != parts.last()) Spacer(Modifier.height(if (wide) 12.dp else 22.dp))
        }
    }
    Paged(model, part?.title ?: title, if (part != null) title else "", part?.icon ?: icon, back = part != null, actions = actions) {
        CompositionLocalProvider(LocalFound provides sought) {
            if (wide) Row(Modifier.fillMaxSize().padding(pageEdges()).widthIn(max = 1240.dp), Arrangement.spacedBy(32.dp)) {
                Column(Modifier.width(240.dp).verticalScroll(rememberScrollState()), content = list)
                BoxWithConstraints(Modifier.weight(1f)) {
                    CompositionLocalProvider(LocalTight provides (maxWidth <= 660.dp)) { Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) { body(shown!!.id) } }
                }
            } else BoxWithConstraints {
                CompositionLocalProvider(LocalTight provides (maxWidth - pageSide * 2 <= 660.dp)) {
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(pageEdges())) { if (shown != null) body(shown.id) else list() }
                }
            }
        }
    }
}

/** The parts under one heading: in a pane, or plain beside the one that's open. */
@Composable
private fun Items(wide: Boolean, content: @Composable ColumnScope.() -> Unit) =
    if (wide) Column(verticalArrangement = Arrangement.spacedBy(2.dp), content = content)
    else Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Colors.surface), content = content)

@Composable
private fun Item(icon: ImageVector, title: String, about: String, wide: Boolean, now: String = "", dot: Color? = null, on: Boolean = false, last: Boolean, open: () -> Unit) = if (wide) Row(
    Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(if (on) Colors.raised else Color.Transparent).clickable(role = Role.Tab, onClick = open).semantics { selected = on }.padding(horizontal = 12.dp, vertical = 9.dp),
    Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
) {
    Icon(icon, null, Modifier.size(20.dp), if (on) Colors.text else Colors.text2)
    Column {
        Words(title, size = 14.5f, weight = 500, line = 1.3f)
        if (about.isNotEmpty()) Words(about, size = 12.5f, color = Colors.text3)
    }
} else Row(Modifier.fillMaxWidth().ruled(last).clickable(role = Role.Button, onClick = open).padding(horizontal = 16.dp, vertical = 15.dp), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
    Icon(icon, null, Modifier.size(20.dp), Colors.text2)
    Column(Modifier.weight(1f)) {
        Words(title, size = 15.5f, weight = 600)
        if (about.isNotEmpty()) Words(about, Modifier.padding(top = 2.dp), 13f, color = Colors.text3, line = 1.35f)
    }
    if (now.isNotEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        if (dot != null) Box(Modifier.size(14.dp).background(dot, CircleShape))
        Words(now, Modifier.widthIn(max = 110.dp), 13.5f, color = Colors.text2, lines = 1)
    }
    Icon(Icons.Forward, null, Modifier.size(16.dp), Colors.text3)
}

/** A few settings in a pane, under a name and what they're about. */
@Composable
fun SettingGroup(title: String, about: String = "", content: @Composable ColumnScope.() -> Unit) = Group(title, about) { Panel(content = content) }
