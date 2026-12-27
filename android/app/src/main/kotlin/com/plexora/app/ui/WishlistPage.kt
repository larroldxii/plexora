package com.plexora.app.ui

import android.Manifest
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.round
import androidx.core.app.NotificationManagerCompat
import com.plexora.app.AppModel
import com.plexora.app.Load
import com.plexora.app.Page
import com.plexora.app.Sharing
import com.plexora.app.WishJob
import com.plexora.app.openLink
import com.plexora.core.Album
import com.plexora.core.Copied
import com.plexora.core.Look
import com.plexora.core.Music
import com.plexora.core.Owned
import com.plexora.core.Service
import com.plexora.core.Wish
import com.plexora.core.Wishlist
import com.plexora.core.wishId
import com.plexora.core.with
import kotlinx.coroutines.delay

/** Songs and albums to get: looked up in a music service's catalogue, or saved from a link a friend sent (viewWish in ui/js/04-now-playing.js). */
@Composable
fun WishlistPage(model: AppModel) {
    val state by model.wishes.collectAsState()
    val owned by model.parts.wishlist.owned.collectAsState()
    val keyboard = LocalFocusManager.current
    var words by rememberSaveable { mutableStateOf("") }
    var asked by rememberSaveable { mutableStateOf("") }
    var picked by remember { mutableStateOf<Set<String>?>(null) }
    var menuOf by remember { mutableStateOf<Wish?>(null) }
    var clearing by remember { mutableStateOf(false) }
    var sharing by remember { mutableStateOf(false) }
    var syncing by remember { mutableStateOf(false) }
    BackHandler(picked != null) { picked = null }
    LaunchedEffect(Unit) {
        model.checkWishes()
        model.shareWishes()
    }
    LaunchedEffect(words) {
        if (words.isNotBlank()) delay(450)
        asked = words.trim()
    }
    fun search() {
        keyboard.clearFocus()
        // (a link pasted there)
        if (words.trim().startsWith("https://")) {
            model.openShared(words.trim())
            words = ""
        } else asked = words.trim()
    }
    val list = state.list
    val sel = picked?.filterTo(HashSet()) { id -> list.any { it.id == id } }?.takeIf { list.isNotEmpty() }
    Paged(model, if (sel != null) "${sel.size} selected" else "Wishlist", icon = Icons.Bookmark, big = true, actions = {
        val all = sel?.size == list.size
        if (list.isEmpty()) return@Paged
        if (sel != null) {
            Btn(if (all) "None" else "All") { picked = if (all) emptySet() else list.mapTo(HashSet()) { it.id } }
            Btn("Remove${if (sel.isEmpty()) "" else " ${sel.size}"}", kind = Kind.PRIMARY, enabled = sel.isNotEmpty()) { picked = null; model.unwish(sel) }
            IconBtn(Icons.Close, "Stop selecting") { picked = null }
        } else {
            IconBtn(Icons.Share, "Share your Wishlist") { sharing = true }
            Btn("Select") { words = ""; asked = ""; picked = emptySet() }
            Btn("Clear all") { clearing = true }
        }
    }) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = pageEdges()) {
            if (sel == null) item(key = "find") {
                val tell = tellSwitch(model, state.tell)
                Row(Modifier.padding(top = 2.dp, bottom = 14.dp).widthIn(max = 620.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                    PillBox(words, { words = it }, "Find music to save", Modifier.weight(1f), ::search)
                    @Composable
                    fun round(icon: ImageVector, label: String, on: Boolean, onClick: () -> Unit) = IconBtn(icon, label, size = 46.dp, tint = if (on) Color(0xFF111111) else Colors.text2, back = if (on) Color.White else Color.Transparent, onClick = onClick)
                    round(Icons.Sync, if (state.shared == true) "The same on all your devices" else "Keep it the same on all your devices", state.shared == true) { syncing = true }
                    round(Icons.Bell, if (state.tell) "Notifications are on" else "Tell me when something turns up", state.tell, tell)
                }
            }
            if (asked.isNotEmpty() && !asked.startsWith("https://")) {
                item(key = "found") { Found(model, asked) }
                return@LazyColumn
            }
            if (list.isEmpty()) {
                item(key = "none") {
                    Nothing(
                        Icons.Bookmark, "Nothing on your Wishlist",
                        "Look up a song or an album above and save it. You can also share a song, album or playlist from a music app to Plexora. If it isn't in your library, choose Save for later and it's kept here.",
                    )
                }
                return@LazyColumn
            }
            // (one put back is a new row: the old one stays swiped away)
            fun rows(some: List<Wish>) = items(some, key = { "${it.id}/${it.on}" }) { w ->
                WishRow(w, owned[w.id], sel?.let { w.id in it }, Modifier.animateItem(), { model.unwish(setOf(w.id)) }, { if (sel == null) picked = setOf(w.id) }, { menuOf = w }) {
                    if (sel != null) picked = if (w.id in sel) sel - w.id else sel + w.id
                    else if (!open(model, owned[w.id])) menuOf = w
                }
            }
            val (have, not) = list.partition { it.have }
            if (have.isNotEmpty()) {
                item(key = "have") { WishHead("In your library now", if (sel != null) "" else if (have.size == 1) "Take it off" else "Take these off") { model.unwish(have.mapTo(HashSet()) { it.id }) } }
                rows(have)
            }
            if (not.isNotEmpty()) item(key = "not") { WishHead("Not in your library yet", modifier = Modifier.padding(top = if (have.isEmpty()) 0.dp else 12.dp)) }
            rows(not)
        }
    }

    menuOf?.let { w -> WishMenu(model, w, owned[w.id], { picked = setOf(w.id) }) { menuOf = null } }
    if (clearing) Sure("Clear your Wishlist?", "${if (list.size == 1) "The one thing on it comes" else "All ${"%,d".format(list.size)} come"} off. Nothing in your library changes.", "Clear all", { clearing = false }) { model.unwish(list.mapTo(HashSet()) { it.id }) }
    if (syncing) SameEverywhere(model, state.shared == true) { syncing = false }
    if (sharing) {
        // (what isn't in the library yet, or all of it when it all is)
        val some = list.filter { !it.have }.ifEmpty { list }
        val albums = some.count { it.isAlbum }
        val about = listOf(if (albums > 0) count(albums, "album") else "", if (some.size > albums) count(some.size - albums, "song") else "").filter { it.isNotEmpty() }.joinToString(", ")
        ShareListSheet(model, "Wishlist", "My Wishlist", some.firstOrNull { it.cover.isNotEmpty() }?.cover.orEmpty(), about, { some.map { it.music } }, null) { sharing = false }
    }
}

/** A tall round box to look things up in (.wf-box). */
@Composable
internal fun PillBox(value: String, set: (String) -> Unit, hint: String, modifier: Modifier = Modifier, onDone: () -> Unit) {
    var on by remember { mutableStateOf(false) }
    BasicTextField(
        value, set, modifier.onFocusChanged { on = it.isFocused }.semantics { contentDescription = hint }, textStyle = words(16f).copy(color = Colors.text), singleLine = true, cursorBrush = SolidColor(Colors.text),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions(onSearch = { onDone() }),
        decorationBox = { inner ->
            Row(
                Modifier.height(46.dp).clip(CircleShape).background(Colors.raised).border(2.dp, if (on) Colors.text2 else Color.Transparent, CircleShape).padding(start = 16.dp, end = 10.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically,
            ) {
                Icon(Icons.Search, null, Modifier.size(18.dp), Colors.text2)
                Box(Modifier.weight(1f)) {
                    if (value.isEmpty()) Words(hint, size = 16f, color = Colors.text3, lines = 1)
                    inner()
                }
                if (value.isNotEmpty()) IconBtn(Icons.Close, "Clear", size = 28.dp, of = 16.dp) { set("") }
            }
        },
    )
}

/** A heading in the list, with something to do for all under it (.wish-h). */
@Composable
private fun WishHead(title: String, action: String = "", modifier: Modifier = Modifier, onAction: () -> Unit = {}) = Row(modifier.padding(top = 6.dp, bottom = 8.dp).fillMaxWidth().heightIn(min = 40.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
    Words(title, Modifier.weight(1f), 18f, 700, line = 1.33f)
    if (action.isNotEmpty()) Btn(action, onClick = onAction)
}

/** Plays the song or opens the album, if it's in the library. */
private fun open(model: AppModel, has: Owned?): Boolean {
    has?.album?.let { model.open(Page.AlbumPage(it)) } ?: has?.song?.let { model.player.play(listOf(it)) } ?: return false
    return true
}

/** A song or an album with its cover (.sr-song), a little past the page's edges when it's lit. */
@Composable
private fun WishLine(title: String, about: String, cover: String, isAlbum: Boolean, modifier: Modifier, trail: @Composable () -> Unit) = Row(
    modifier.padding(horizontal = 8.dp, vertical = 6.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
) {
    CoverImage(cover, 200, Modifier.size(44.dp), 6.dp, if (isAlbum) Icons.Album else Icons.Tracks)
    Column(Modifier.weight(1f)) {
        Words(title, size = 14.5f, weight = 600, lines = 1)
        Words(about, size = 13f, color = Colors.text2, lines = 1)
    }
    trail()
}

/** As wide as the page and 8 more on each side. */
private fun Modifier.wider(by: Dp = 8.dp) = layout { m, c ->
    val more = by.roundToPx() * 2
    val p = m.measure(c.copy(minWidth = c.maxWidth + more, maxWidth = c.maxWidth + more))
    layout(c.maxWidth, p.height) { p.place(-more / 2, 0) }
}

@Composable
private fun WishRow(w: Wish, has: Owned?, picked: Boolean?, modifier: Modifier, onRemove: () -> Unit, onHold: () -> Unit, onMenu: () -> Unit, onClick: () -> Unit) = WishLine(
    w.title, listOf(if (w.isAlbum) "Album" else "", w.artist).filter { it.isNotEmpty() }.joinToString(" · "), has?.album?.thumb ?: has?.song?.thumb ?: w.cover, w.isAlbum,
    modifier.padding(bottom = 2.dp).wider().then(if (picked == null) Modifier.swipedAway(onRemove) else Modifier).clip(RoundedCornerShape(8.dp)).background(if (picked == true) Colors.active else Color.Transparent)
        .pressable(onClick, onHold).then(if (picked != null) Modifier.semantics { selected = picked } else Modifier),
) {
    if (picked == null) IconBtn(Icons.MoreV, "More for ${w.title}", onClick = onMenu)
    else Box(Modifier.padding(8.dp).size(24.dp).background(if (picked) Color.White else Color.Transparent, CircleShape).border(2.dp, if (picked) Color.White else Colors.text2, CircleShape), Alignment.Center) {
        if (picked) Icon(Icons.Check, "Selected", Modifier.size(15.dp), Color(0xFF111111))
    }
}

@Composable
private fun WishMenu(model: AppModel, w: Wish, has: Owned?, onSelect: () -> Unit, onClose: () -> Unit) {
    val context = LocalContext.current
    Menu(
        w.title, w.artist,
        buildList {
            has?.song?.let { t ->
                add(MenuItem(Icons.Play, "Play") { model.player.play(listOf(t)) })
                if (t.albumKey.isNotEmpty()) add(MenuItem(Icons.Album, "Go to album") { model.open(Page.AlbumPage(Album(t.albumKey, t.album, t.artist, t.artistKey, t.year, thumb = t.thumb))) })
            }
            has?.album?.let { a -> add(MenuItem(Icons.Album, "Open album") { model.open(Page.AlbumPage(a)) }) }
            if (w.url.isNotEmpty()) add(MenuItem(Icons.Globe, Service.of(w.url)?.let { "Open in ${it.title}" } ?: "Open the link") { if (!openLink(context, w.url)) model.say("There's no app to open that link with.") })
            add(MenuItem(Icons.Copy, "Copy the title and artist") {
                copy(context, name(w.music))
                model.say("Copied.")
            })
            add(MenuItem(Icons.Share, "Share") { model.sharing = Sharing(w.music) })
            add(MenuLine)
            add(MenuItem(Icons.Check, "Select", mark = true, onClick = onSelect))
            add(MenuItem(Icons.Trash, "Take off the Wishlist") { model.unwish(setOf(w.id)) })
        },
        onClose, w.cover,
    )
}

/** What a music service's catalogue has by these words: tapped, it's saved, or opened when the library has it (wishHits). */
@Composable
private fun Found(model: AppModel, words: String) {
    val state by model.wishes.collectAsState()
    val found by model.load("find/$words") { model.parts.links.search(words) }.collectAsState()
    // (what was found before stays till the next is in)
    var last by remember { mutableStateOf<List<Pair<Music, Owned>>>(emptyList()) }
    (found as? Load.Ready)?.let { last = it.value }
    val note = Modifier.padding(horizontal = 4.dp, vertical = 14.dp)
    val now = found
    when {
        now is Load.Loading && last.isEmpty() -> return Row(note, Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
            Turning()
            Words("Looking…", color = Colors.text2)
        }
        now is Load.Failed -> return Words("Couldn't look that up. ${now.message}", note, color = Colors.text2)
        last.isEmpty() -> return Words("Nothing found for \"$words\".", note, color = Colors.text2)
    }
    Column {
        for ((title, part) in listOf("Albums" to last.filter { it.first.isAlbum }, "Songs" to last.filter { !it.first.isAlbum })) {
            if (part.isEmpty()) continue
            WishHead(title)
            for ((m, has) in part) {
                val on = !has.there && m in state
                val about = listOf(m.artist, if (m.isAlbum) (if (m.songs > 0) count(m.songs, "song") else "") else m.album, if (m.seconds > 0) time((m.seconds * 1000).toLong()) else "").filter { it.isNotEmpty() }.joinToString(" · ")
                WishLine(m.title, about, m.cover, m.isAlbum, Modifier.padding(bottom = 2.dp).wider().clip(RoundedCornerShape(8.dp)).clickable { if (has.there) open(model, has) else if (on) model.unwish(setOf(m.wishId), quiet = true) else model.wish(listOf(m), quiet = true) }) {
                    if (has.there) Words("In your library", Modifier.padding(horizontal = 8.dp), 12.5f, color = Colors.text2)
                    else Box(Modifier.padding(end = 4.dp).size(36.dp).background(if (on) Color.White else Colors.raised, CircleShape), Alignment.Center) {
                        Icon(if (on) Icons.Check else Icons.Plus, if (on) "On your Wishlist" else "Save", Modifier.size(18.dp), if (on) Color(0xFF111111) else Colors.text)
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}

/** Turns the notifications on or off, asking Android to allow them first. */
@Composable
private fun tellSwitch(model: AppModel, on: Boolean): () -> Unit {
    val context = LocalContext.current
    fun set(v: Boolean) {
        model.parts.wishlist.tell(v)
        WishJob.set(context, v)
        model.say(if (v) "You get a notification when something on your Wishlist is in your library. Plexora looks every few hours." else "No more notifications about your Wishlist.")
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        if (allowed) set(true) else {
            model.say("Android isn't letting Plexora show notifications. Allow them in its settings.")
            context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
        }
    }
    return {
        if (on || NotificationManagerCompat.from(context).areNotificationsEnabled()) set(!on)
        else if (Build.VERSION.SDK_INT >= 33) ask.launch(Manifest.permission.POST_NOTIFICATIONS)
        else context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
    }
}

@Composable
private fun SameEverywhere(model: AppModel, on: Boolean, onClose: () -> Unit) {
    var busy by remember { mutableStateOf(false) }
    fun does(then: String, f: () -> Unit) {
        busy = true
        model.act {
            try {
                model.io(f)
                onClose()
                model.say(then)
            } finally {
                busy = false
            }
        }
    }
    val wishes = model.parts.wishlist
    Modal(if (on) "Same Wishlist everywhere" else "Same Wishlist everywhere?", onClose, wide = 480.dp, foot = {
        if (on) {
            Btn("Turn off everywhere", kind = Kind.GHOST, enabled = !busy) { does("Every device keeps its own Wishlist now.") { wishes.unshare(everywhere = true) } }
            Btn("Turn off here", kind = Kind.GHOST, enabled = !busy) { does("This device keeps its own Wishlist now.") { wishes.unshare(everywhere = false) } }
            Btn("Done", kind = Kind.PRIMARY, onClick = onClose)
        } else {
            Btn("Not now", kind = Kind.GHOST, onClick = onClose)
            Btn("Turn on", kind = Kind.PRIMARY, enabled = !busy) { does("Your Wishlist is kept the same on all your devices.") { wishes.share() } }
        }
    }) {
        Words(
            if (on) "It's on. This Wishlist is kept the same on every device where you use Plexora with this Plex account."
            else "What you save or take off on one device changes on the others too. They join in by themselves the next time Plexora is opened there.",
        )
        Words(
            if (on) "Turning it off everywhere deletes the \"Plexora Wishlist\" playlist from Plex. Each device keeps the list it has now."
            else "Your list is kept in your own Plex, in a playlist named \"Plexora Wishlist\". Plexora hides it, but you will see it in Plexamp and other Plex apps, with one song in it. Leave it there: deleting it turns this off.",
            Modifier.padding(top = 14.dp), color = Colors.text2,
        )
    }
}
