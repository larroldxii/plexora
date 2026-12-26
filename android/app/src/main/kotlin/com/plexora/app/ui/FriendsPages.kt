package com.plexora.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.plexora.app.AppModel
import com.plexora.app.Gift
import com.plexora.app.Load
import com.plexora.app.Page
import com.plexora.core.Friend
import com.plexora.core.Listening
import com.plexora.core.Session

private const val NOBODY = "Your Plex server isn't shared with anyone yet. Share it from Plex, under Settings and Manage Library Access, and they show up here."

@Composable
private fun Face(f: Friend) = CoverImage(f.thumb, 200, Modifier.size(44.dp), 22.dp, Icons.Artist)

private fun songOf(title: String, artist: String) = listOf(title, artist).filter { it.isNotEmpty() }.joinToString(" • ")
private fun songOf(s: Session?) = s?.let { songOf(it.title, it.artist) }.orEmpty()

/** The people the server is shared with, and listening together with them. */
@Composable
fun FriendsPage(model: AppModel) {
    val friends by model.friends.collectAsState()
    val together = model.together
    var picking by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { model.lookForFriends() }
    val list = (friends as? Load.Ready)?.value
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(gap)) {
        item {
            val f = together.following
            val h = together.hosting
            when {
                f != null -> Live("Listening along with ${f.host}", if (f.held) "Paused here" else songOf(f.session).ifEmpty { "Waiting for the music" }) {
                    FilledTonalButton({ together.leave("") }) { Text("Leave") }
                }
                h != null -> Live("Listening together", "They hear what you play, as you play it.") { FilledTonalButton(together::stop) { Text("Stop") } }
                model.invites.isNotEmpty() -> for (i in model.invites) {
                    Live("${i.session.host} is playing music", songOf(i.session)) { Button({ together.join(i) }) { Text("Listen along") } }
                }
                !list.isNullOrEmpty() -> Live("Listen together", "Friends hear what you play, as you play it, in Plexora on their phone.") { Button({ picking = true }) { Text("Start") } }
                else -> Text("When a friend starts listening together with you, it shows up here.", Modifier.padding(8.dp), color = Colors.text2)
            }
        }
        if (model.listening.isNotEmpty()) {
            item { SectionTitle("Listening now") }
            items(model.listening, key = { "${it.userId}/${it.player}" }) { ListeningRow(model, it) }
        }
        item { SectionTitle("Your friends") { TextButton({ model.reloadFriends() }) { Text("Refresh") } } }
        if (list == null) item { Loaded(friends, { model.reloadFriends() }) {} }
        else {
            if (list.isEmpty()) item { Empty(NOBODY) }
            items(list, key = { it.id }) { x ->
                val h = together.hosting
                val invited = x.id in h?.playlists.orEmpty()
                val about = when {
                    h?.isHere(x.id) == true -> "Listening with you"
                    invited -> "Invited to listen"
                    x.home -> "Plex Home"
                    else -> x.username.takeIf { it != x.name }.orEmpty()
                }
                ItemRow(
                    x.name, about, lead = { Face(x) }, highlight = h?.isHere(x.id) == true,
                    trail = { if (!invited && together.following == null) TextButton({ model.invite(listOf(x.id)) }) { Text("Listen together") } },
                ) {}
            }
        }
        item {
            val from by model.fromMe.collectAsState()
            Text(
                "These are the people your Plex server is shared with. Share a song, an album or a playlist with one from its menu, and it shows up in their Plex apps" +
                    "${(from as? Load.Ready)?.value?.let { " as a playlist \"$it\"" }.orEmpty()}. To listen together, they need Plexora on their phone, signed in to their own Plex account with your server picked.",
                Modifier.padding(8.dp), color = Colors.text3, style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
    if (picking) Invite(model, list.orEmpty()) { picking = false }
}

@Composable
private fun Live(title: String, about: String, button: @Composable () -> Unit) = Row(
    Modifier.fillMaxWidth().padding(bottom = 8.dp).clip(RoundedCornerShape(16.dp)).background(Colors.raised).padding(16.dp),
    Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
) {
    Column(Modifier.weight(1f)) {
        Text(title, fontWeight = FontWeight.SemiBold)
        if (about.isNotEmpty()) Text(about, color = Colors.text2, style = MaterialTheme.typography.bodyMedium)
    }
    button()
}

/** What a friend is playing now, to play along with. */
@Composable
fun ListeningRow(model: AppModel, l: Listening) {
    val on = model.together.following.let { it != null && it.playlist.isEmpty() && it.friend == l.userId }
    ItemRow(
        l.user, songOf(l.title, l.artist), highlight = on,
        lead = { CoverImage(l.thumb, 200, Modifier.size(46.dp), 6.dp) },
        trail = { TextButton({ if (on) model.together.leave("") else model.together.join(l) }) { Text(if (on) "Leave" else "Listen along") } },
    ) {}
}

/** Who to invite: everyone, to start with. */
@Composable
private fun Invite(model: AppModel, friends: List<Friend>, onClose: () -> Unit) {
    var picked by remember { mutableStateOf(friends.mapTo(HashSet()) { it.id } as Set<String>) }
    Sheet(onClose) {
        item {
            Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 8.dp)) {
                Text("Listen together", fontWeight = FontWeight.SemiBold)
                Text("They get an invite in Plexora on their phone, and hear what you play as you play it.", color = Colors.text2, style = MaterialTheme.typography.bodyMedium)
            }
        }
        items(friends) { f ->
            fun set() {
                picked = if (f.id in picked) picked - f.id else picked + f.id
            }
            ItemRow(f.name, "", rowPadding, lead = { Face(f) }, trail = { Checkbox(f.id in picked, { set() }) }) { set() }
        }
        item {
            Button({ onClose(); model.invite(picked.toList()) }, Modifier.padding(20.dp).fillMaxWidth(), enabled = picked.isNotEmpty()) { Text("Start") }
        }
    }
}

/** Which friend gets it. */
@Composable
fun GiveSheet(model: AppModel, g: Gift) {
    val friends by model.friends.collectAsState()
    val from by model.fromMe.collectAsState()
    val close = { model.giving = null }
    Sheet(close) {
        item {
            Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 8.dp)) {
                OneLine("Share ${g.title}", bold = true)
                val name = (from as? Load.Ready)?.value
                if (name != null) Text(
                    if (g.one) "It's added to a playlist \"$name\" in their Plex." else "It's a new playlist in their Plex, \"$name: ${g.title}\".",
                    color = Colors.text2, style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
        val list = (friends as? Load.Ready)?.value
        if (list == null) item { Loaded(friends, { model.reloadFriends() }) {} }
        else {
            if (list.isEmpty()) item { Empty(NOBODY) }
            items(list) { f -> ItemRow(f.name, if (f.home) "Plex Home" else "", rowPadding, lead = { Face(f) }) { close(); model.give(g, f) } }
        }
    }
}

/** While listening together: with whom, and the way out. */
@Composable
fun TogetherBar(model: AppModel) {
    val f = model.together.following
    val h = model.together.hosting
    if (f == null && h == null) return
    Row(
        Modifier.fillMaxWidth().background(Colors.raised).clickable { if (model.page != Page.Friends) model.open(Page.Friends) }.heightIn(min = 44.dp).padding(start = 16.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.People, null, Modifier.size(20.dp), tint = Colors.accentText)
        val here = h?.playlists.orEmpty().keys.count { h!!.isHere(it) }
        val text = if (f != null) (if (f.held) "Paused here" else "Listening with ${f.host}") else if (here > 0) "${count(here, "friend")} listening with you" else "Waiting for friends to listen"
        OneLine(text, Modifier.weight(1f).padding(horizontal = 12.dp), small = true)
        if (f?.held == true) TextButton(model.together::catchUp) { Text("Catch up") }
        TextButton({ if (f != null) model.together.leave("") else model.together.stop() }) { Text(if (f != null) "Leave" else "Stop") }
    }
}
