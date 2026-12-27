package com.plexora.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.plexora.app.AppModel
import com.plexora.app.Page

/** A part of a page like Settings: a list of them, and each on a page of its own. */
class Part(val id: String, val icon: ImageVector, val title: String, val about: String)

/** Whether the list of parts stays on the left, beside the one that's open. */
@Composable
fun partsBeside(): Boolean = LocalConfiguration.current.screenWidthDp >= 900

/** A page in parts: the list of them, the one that's open ([at]), or both (secHtml). [open] opens one; in place of the last from beside the list, so that Back goes to the list. */
@Composable
fun PartsPage(
    model: AppModel, title: String, icon: ImageVector, parts: List<Part>, at: String, page: (String) -> Page, actions: (@Composable RowScope.() -> Unit)? = null, body: @Composable ColumnScope.(String) -> Unit,
) {
    val part = parts.find { it.id == at }
    val wide = partsBeside()
    val now = part ?: if (wide) parts.first { !it.id.startsWith("@") } else null
    fun open(p: Part) = when {
        p.id == "@customize" -> model.open(Page.Customize())
        p.id == at -> {}
        part == null -> model.open(page(p.id))
        else -> model.swap(page(p.id))
    }
    Paged(model, part?.title ?: title, if (part != null) title else "", part?.icon ?: icon, back = part != null, actions = actions) {
        if (wide) Row(Modifier.fillMaxSize().padding(pageEdges()).widthIn(max = 1240.dp), Arrangement.spacedBy(32.dp)) {
            Column(Modifier.width(240.dp).verticalScroll(rememberScrollState()), Arrangement.spacedBy(2.dp)) {
                for (p in parts) Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(if (p == now) Colors.raised else androidx.compose.ui.graphics.Color.Transparent).clickable(role = Role.Tab) { open(p) }.semantics { selected = p == now }.padding(horizontal = 12.dp, vertical = 10.dp),
                    Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
                ) {
                    Icon(p.icon, null, Modifier.size(20.dp), if (p == now) Colors.text else Colors.text2)
                    Words(p.title, size = 14.5f, weight = 500, line = 1.3f)
                }
            }
            BoxWithConstraints(Modifier.weight(1f)) {
                CompositionLocalProvider(LocalTight provides (maxWidth <= 660.dp)) { Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) { body(now!!.id) } }
            }
        } else BoxWithConstraints {
            CompositionLocalProvider(LocalTight provides (maxWidth - pageSide * 2 <= 660.dp)) {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(pageEdges())) {
                    if (now != null) body(now.id)
                    else Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Colors.surface)) {
                        for (p in parts) Row(
                            Modifier.fillMaxWidth().ruled(p == parts.last()).clickable(role = Role.Button) { open(p) }.padding(horizontal = 16.dp, vertical = 15.dp), Arrangement.spacedBy(16.dp), Alignment.CenterVertically,
                        ) {
                            Icon(p.icon, null, Modifier.size(20.dp), Colors.text2)
                            Column(Modifier.weight(1f)) {
                                Words(p.title, size = 15.5f, weight = 600)
                                Words(p.about, Modifier.padding(top = 2.dp), 13f, color = Colors.text3, line = 1.35f)
                            }
                            Icon(Icons.Forward, null, Modifier.size(16.dp), Colors.text3)
                        }
                    }
                }
            }
        }
    }
}

/** A few settings in a pane, under a name and what they're about. */
@Composable
fun SettingGroup(title: String, about: String = "", content: @Composable ColumnScope.() -> Unit) = Group(title, about) { Panel(content = content) }
