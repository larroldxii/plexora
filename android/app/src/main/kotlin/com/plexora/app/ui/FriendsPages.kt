package com.plexora.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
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
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.plexora.app.AppModel
import com.plexora.app.Cover
import com.plexora.app.Gift
import com.plexora.app.Load
import com.plexora.app.Page
import com.plexora.core.Friend
import com.plexora.core.Session

private const val NOBODY = "Your Plex server isn't shared with anyone yet. Share it from Plex (Settings › Manage Library Access) and they show up here."

/** Their picture, or their first letter (.fr-av). */
@Composable
private fun Face(f: Friend) = Box(Modifier.size(44.dp).clip(CircleShape).background(Colors.raised), Alignment.Center) {
    if (f.thumb.isEmpty()) Words(f.name.trim().take(1).ifEmpty { "?" }.uppercase(), size = 17f, weight = 700, color = Colors.text2) else AsyncImage(Cover(f.thumb, 200), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
}

private fun songOf(s: Session?) = s?.let { listOf(it.title, it.artist).filter { x -> x.isNotEmpty() }.joinToString(" · ") }.orEmpty()

/** The people the server is shared with, and listening together with them (viewFriends). */
@Composable
fun FriendsPage(model: AppModel) = Paged(model, "Friends", icon = Icons.People, actions = { Btn("Refresh", icon = Icons.Sync) { model.reloadFriends() } }) {
    val friends by model.friends.collectAsState()
    val from by model.fromMe.collectAsState()
    val together = model.together
    var picking by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { model.lookForFriends() }
    val list = (friends as? Load.Ready)?.value
    val f = together.following
    val h = together.hosting
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(pageEdges())) {
        Column(Modifier.widthIn(max = 760.dp).fillMaxWidth().padding(bottom = 26.dp), Arrangement.spacedBy(10.dp)) {
            when {
                f != null -> Live("Listening along with ${f.host}", if (f.held) "Paused here: play to catch up" else songOf(f.session).ifEmpty { "Waiting for the music" }) { Btn("Leave") { together.leave("") } }
                h != null -> Live("Listening together", "They hear what you play, as you play it.", {
                    if (h.playlists.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                        for (id in h.playlists.keys) {
                            Words(list?.find { it.id == id }?.name ?: "A friend", size = 13f, color = Colors.text2)
                            Badge(if (h.isHere(id)) "listening" else "invited", tone = if (h.isHere(id)) BadgeTone.OK else BadgeTone.PLAIN)
                        }
                    }
                }) { Btn("Stop", onClick = together::stop) }
                model.invites.isNotEmpty() -> for (i in model.invites) Live("${i.session.host.ifEmpty { "A friend" }} is playing music", songOf(i.session).ifEmpty { "Now" }) { Btn("Listen along", kind = Kind.PRIMARY) { together.join(i) } }
                !list.isNullOrEmpty() -> Live("Listen together", "Your friends hear what you play, as you play it, in Plexora on their phone.") { Btn("Start", kind = Kind.PRIMARY) { picking = true } }
                else -> Words("When a friend starts listening together with you, it shows up here.", color = Colors.text2)
            }
        }
        Column(Modifier.widthIn(max = 760.dp).fillMaxWidth().padding(bottom = 26.dp), Arrangement.spacedBy(2.dp)) {
            Words("Your friends", Modifier.padding(bottom = 8.dp), 19f, 700, line = 1.33f)
            Listed(friends)
            for (x in list.orEmpty()) {
                val invited = x.id in h?.playlists.orEmpty()
                val about = listOf(if (x.home) "Plex Home" else "", if (h?.isHere(x.id) == true) "Listening with you" else if (invited) "Invited to listen" else "").filter { it.isNotEmpty() }.joinToString(" · ")
                One(x, about.ifEmpty { x.username.ifEmpty { "Has your server" } }) { if (!invited && f == null) Btn("Listen together", icon = Icons.People, small = true) { model.invite(listOf(x.id)) } }
            }
        }
        Words(
            "Friends are the people your Plex server is shared with. Share a song, album or playlist with one from its ⋮ or share button: it shows up in their Plex apps as a playlist" +
                "${(from as? Load.Ready)?.value?.let { " \"$it\"" }.orEmpty()}. To listen together they need Plexora on their phone, signed in to their own Plex account with your server picked.",
            Modifier.widthIn(max = 760.dp), 12.5f, color = Colors.text2, line = 1.5f,
        )
    }
    if (picking) Invite(model, list.orEmpty()) { picking = false }
}

/** While they're looked for, or when there are none. */
@Composable
private fun Listed(friends: Load<List<Friend>>) = when (friends) {
    is Load.Loading -> Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        Turning()
        Words("Finding your friends…", color = Colors.text2)
    }
    is Load.Failed -> Words(friends.message, color = Colors.text2)
    is Load.Ready -> if (friends.value.isEmpty()) Words(NOBODY, color = Colors.text2) else Unit
}

/** A friend (.fr-row). */
@Composable
private fun One(f: Friend, about: String, onClick: (() -> Unit)? = null, lead: @Composable () -> Unit = {}, trail: @Composable () -> Unit = {}) = Row(
    Modifier.fillMaxWidth().heightIn(min = 60.dp).clip(RoundedCornerShape(12.dp)).then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier).padding(horizontal = 8.dp, vertical = 6.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
) {
    lead()
    Face(f)
    Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) {
        Words(f.name, size = 15f, weight = 600, lines = 1)
        if (about.isNotEmpty()) Words(about, size = 12.5f, color = Colors.text2, lines = 1)
    }
    trail()
}

/** What's going on with listening together (.fr-live). */
@Composable
private fun Live(title: String, about: String, more: @Composable ColumnScope.() -> Unit = {}, button: @Composable () -> Unit) = Row(
    Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Brush.linearGradient(listOf(Colors.accent.copy(alpha = 0.24f).compositeOver(Colors.surface), Colors.surface))).border(1.dp, Colors.line2, RoundedCornerShape(16.dp)).padding(16.dp),
    Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
) {
    Box(Modifier.size(44.dp).background(Colors.accent.copy(alpha = 0.35f), CircleShape), Alignment.Center) { Icon(Icons.People, null, Modifier.size(20.dp), Color.White) }
    Column(Modifier.weight(1f), Arrangement.spacedBy(4.dp)) {
        Words(title, size = 15.5f, weight = 700)
        Words(about, size = 13f, color = Colors.text2, line = 1.6f)
        more()
    }
    button()
}

/** Who to invite: everyone, to start with (tgPickStart). */
@Composable
private fun Invite(model: AppModel, friends: List<Friend>, onClose: () -> Unit) {
    var picked by remember { mutableStateOf(friends.mapTo(HashSet()) { it.id } as Set<String>) }
    Modal("Listen together", onClose, foot = {
        Btn("Cancel", kind = Kind.GHOST, onClick = onClose)
        Btn("Start", kind = Kind.PRIMARY) {
            if (picked.isEmpty()) model.say("Pick someone to invite.") else {
                onClose()
                model.invite(picked.toList())
            }
        }
    }) {
        Words("They get an invite in Plexora on their phone, and hear what you play as you play it.", Modifier.padding(bottom = 10.dp), 12.5f, color = Colors.text2)
        for (f in friends) {
            fun set() {
                picked = if (f.id in picked) picked - f.id else picked + f.id
            }
            One(f, if (f.home) "Plex Home" else "", ::set, lead = { Check("", f.id in picked) { set() } })
        }
    }
}

/** Which friend gets it (shareWithFriend). */
@Composable
fun GiveSheet(model: AppModel, g: Gift) {
    val friends by model.friends.collectAsState()
    val from by model.fromMe.collectAsState()
    val close = { model.giving = null }
    Modal("Share \"${g.title}\"", close, foot = { Btn("Cancel", kind = Kind.GHOST, onClick = close) }) {
        Listed(friends)
        val list = (friends as? Load.Ready)?.value.orEmpty()
        val name = (from as? Load.Ready)?.value
        if (list.isNotEmpty() && name != null) Words(if (g.one) "Added to their playlist \"$name\", in all their Plex apps." else "A new playlist in their Plex, \"$name: ${g.title}\", in all their Plex apps.", Modifier.padding(bottom = 10.dp), 12.5f, color = Colors.text2)
        for (f in list) One(f, if (f.home) "Plex Home" else "", { close(); model.give(g, f) }) { Box(Modifier.size(36.dp), Alignment.Center) { Icon(Icons.Share, null, Modifier.size(20.dp), Colors.text2) } }
    }
}

/** While listening together, along the top: with whom, and the way out (tgChip). */
@Composable
fun TogetherChip(model: AppModel, modifier: Modifier = Modifier) {
    val f = model.together.following
    val h = model.together.hosting
    if (f == null && h == null) return
    val here = h?.playlists.orEmpty().keys.count { h!!.isHere(it) }
    Row(
        modifier.widthIn(max = 420.dp).shadow(10.dp, CircleShape).clip(CircleShape).background(Color(0xF0141418)).border(1.dp, Color.White.copy(alpha = 0.14f), CircleShape).clickable { model.playerOpen = false; model.openMain(Page.Friends) }.padding(start = 12.dp, end = 6.dp, top = 5.dp, bottom = 5.dp),
        Arrangement.spacedBy(8.dp), Alignment.CenterVertically,
    ) {
        Icon(Icons.People, null, Modifier.size(17.dp), Colors.accentText)
        Words(
            if (f != null) if (f.held) "Paused here" else "With ${f.host}" else if (here > 0) "${count(here, "friend")} listening" else "Listening together",
            Modifier.weight(1f, false).padding(end = 6.dp, top = 3.dp, bottom = 3.dp), 13f, 600, Color.White, 1,
        )
        if (f?.held == true) Words("Catch up", Modifier.clip(CircleShape).background(Color.White.copy(alpha = 0.14f)).clickable(onClick = model.together::catchUp).padding(horizontal = 10.dp, vertical = 4.dp), 12.5f, 600, Color.White, 1)
        if (f != null) IconBtn(Icons.Close, "Leave the listening session", size = 26.dp, of = 15.dp, tint = Color.White, back = Color.White.copy(alpha = 0.14f)) { model.together.leave("") }
    }
}
