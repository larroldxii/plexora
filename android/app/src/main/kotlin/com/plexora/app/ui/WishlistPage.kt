package com.plexora.app.ui

import android.Manifest
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import com.plexora.app.AppModel
import com.plexora.app.Sharing
import com.plexora.app.Load
import com.plexora.app.Page
import com.plexora.app.WishJob
import com.plexora.app.openLink
import com.plexora.app.shareText
import com.plexora.core.Album
import com.plexora.core.Owned
import com.plexora.core.Service
import com.plexora.core.Wish
import kotlinx.coroutines.delay

/** Songs and albums to get: looked up in a music service's catalogue, or saved from a link a friend sent. */
@Composable
fun WishlistPage(model: AppModel) {
    val state by model.wishes.collectAsState()
    val owned by model.parts.wishlist.owned.collectAsState()
    val context = LocalContext.current
    val keyboard = LocalFocusManager.current
    var words by rememberSaveable { mutableStateOf("") }
    var asked by rememberSaveable { mutableStateOf("") }
    var picked by remember { mutableStateOf<Set<String>?>(null) }
    var menuOf by remember { mutableStateOf<Wish?>(null) }
    var clearing by remember { mutableStateOf(false) }
    var sharing by remember { mutableStateOf(false) }
    BackHandler(picked != null) { picked = null }
    LaunchedEffect(Unit) {
        model.checkWishes()
        model.shareWishes()
    }
    LaunchedEffect(words) {
        if (words.isNotBlank()) delay(500)
        asked = words.trim()
    }
    fun search() {
        keyboard.clearFocus()
        // (a link pasted there)
        if (words.trim().startsWith("https://")) {
            model.openShared(words.trim())
            words = ""
        } else {
            asked = words.trim()
        }
    }

    val tell = tellSwitch(model, state.tell)
    Column {
        Row(Modifier.padding(horizontal = gap), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                words, { words = it }, Modifier.weight(1f), singleLine = true,
                placeholder = { Text("Find music to save") },
                leadingIcon = { Icon(Icons.Search, null) },
                trailingIcon = { if (words.isNotEmpty()) Action(Icons.Close, "Clear") { words = "" } },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions(onSearch = { search() }),
            )
            @Composable
            fun tint(on: Boolean) = if (on) Colors.accentText else Colors.text2
            Action(Icons.Sync, if (state.shared == true) "The same on all your devices" else "Keep it the same on all your devices", tint = tint(state.shared == true)) { sharing = true }
            Action(Icons.Bell, if (state.tell) "Notifications are on" else "Tell me when something turns up", tint = tint(state.tell), onClick = tell)
        }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(gap)) {
            if (asked.isNotEmpty() && !asked.startsWith("https://")) {
                item(asked) { Found(model, asked) }
                return@LazyColumn
            }
            if (state.list.isEmpty()) {
                item { Empty("Nothing on your Wishlist yet. Look up a song or an album above and tap it to save it. You can also share a song, album or playlist from a music app to Plexora: what isn't in your library can be saved here.") }
                return@LazyColumn
            }
            val sel = picked
            item("top") {
                SectionTitle(if (sel == null) count(state.list.size, "wish", "wishes") else "${sel.size} selected") {
                    if (sel == null) {
                        Action(Icons.Share, "Share your Wishlist") { shareText(context, songList("My Wishlist", state.list.filter { !it.have }.ifEmpty { state.list }.map { it.music })) }
                        TextButton({ picked = emptySet() }) { Text("Select") }
                        TextButton({ clearing = true }) { Text("Clear all") }
                    } else {
                        val all = sel.size == state.list.size
                        TextButton({ picked = if (all) emptySet() else state.list.mapTo(HashSet()) { it.id } }) { Text(if (all) "None" else "All") }
                        TextButton({ picked = null; model.unwish(sel) }, enabled = sel.isNotEmpty()) { Text("Remove") }
                        Action(Icons.Close, "Done selecting") { picked = null }
                    }
                }
            }
            // (one put back is a new row: the old one stays swiped away)
            fun rows(list: List<Wish>) = items(list, key = { "${it.id}/${it.on}" }) { w ->
                WishRow(w, owned[w.id], picked?.let { w.id in it }, Modifier.animateItem(), { model.unwish(setOf(w.id)) }, { picked = setOf(w.id) }, { menuOf = w }) {
                    val now = picked
                    if (now != null) picked = if (w.id in now) now - w.id else now + w.id
                    else if (!open(model, owned[w.id])) menuOf = w
                }
            }
            val (have, not) = state.list.partition { it.have }
            if (have.isNotEmpty()) {
                item("have") {
                    SectionTitle("In your library now") { if (sel == null) TextButton({ model.unwish(have.mapTo(HashSet()) { it.id }) }) { Text(if (have.size == 1) "Take it off" else "Take these off") } }
                }
                rows(have)
                if (not.isNotEmpty()) item("not") { SectionTitle("Not in your library yet") }
            }
            rows(not)
        }
    }

    menuOf?.let { w -> WishMenu(model, w, owned[w.id], { picked = setOf(w.id) }) { menuOf = null } }
    if (clearing) Sure("Clear your Wishlist?", "Everything comes off it. Nothing in your library changes.", "Clear all", { clearing = false }) { model.unwish(state.list.mapTo(HashSet()) { it.id }) }
    if (sharing) SameEverywhere(model, state.shared == true) { sharing = false }
}

/** Plays the song or opens the album, if it's in the library. */
private fun open(model: AppModel, has: Owned?): Boolean {
    has?.album?.let { model.open(Page.AlbumPage(it)) } ?: has?.song?.let { model.player.play(listOf(it)) } ?: return false
    return true
}

@Composable
private fun WishRow(w: Wish, has: Owned?, picked: Boolean?, modifier: Modifier, onRemove: () -> Unit, onHold: () -> Unit, onMenu: () -> Unit, onClick: () -> Unit) {
    val swipe = rememberSwipeToDismissBoxState()
    SwipeToDismissBox(
        swipe, {}, modifier, enableDismissFromStartToEnd = picked == null, enableDismissFromEndToStart = picked == null,
        onDismiss = { if (it != SwipeToDismissBoxValue.Settled) onRemove() },
    ) {
        ItemRow(
            w.title, listOf(if (w.isAlbum) "Album" else "", w.artist).filter { it.isNotEmpty() }.joinToString(" • "),
            lead = {
                if (picked == true) Icon(Icons.Check, "Selected", Modifier.size(46.dp).padding(10.dp), tint = Colors.accentText)
                else CoverImage(has?.album?.thumb ?: has?.song?.thumb ?: w.cover, 200, Modifier.size(46.dp), 6.dp, if (w.isAlbum) Icons.Album else Icons.Tracks)
            },
            onLongClick = onHold,
            trail = { if (picked == null) Action(Icons.More, "More about ${w.title}", tint = Colors.text2, onClick = onMenu) },
            onClick = onClick,
        )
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
            add(MenuItem(Icons.Share, "Share") { model.sharing = Sharing(w.music) })
            add(MenuItem(Icons.Check, "Select", onClick = onSelect))
            add(MenuItem(Icons.Trash, "Take off the Wishlist", danger = true) { model.unwish(setOf(w.id)) })
        },
        onClose,
    )
}

/** What a music service's catalogue has by these words. */
@Composable
private fun Found(model: AppModel, words: String) {
    val read = { model.parts.links.search(words) }
    val found by model.load("find/$words", read = read).collectAsState()
    Loaded(found, { model.reload("find/$words", read) }) { list ->
        Column {
            if (list.isEmpty()) Empty("Nothing found for \"$words\".")
            for ((title, part) in listOf("Albums" to list.filter { it.first.isAlbum }, "Songs" to list.filter { !it.first.isAlbum })) {
                if (part.isEmpty()) continue
                SectionTitle(title)
                for ((m, has) in part) {
                    val about = listOf(m.artist, if (m.isAlbum) (if (m.songs > 0) count(m.songs, "song") else "") else m.album).filter { it.isNotEmpty() }.joinToString(" • ")
                    if (!has.there) SaveRow(model, m, about = about)
                    else ItemRow(
                        m.title, about, lead = { CoverImage(m.cover, 200, Modifier.size(46.dp), 6.dp) },
                        trail = { OneLine("In your library", Modifier.padding(horizontal = 12.dp), Colors.text3, small = true) },
                    ) { open(model, has) }
                }
            }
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
        model.say(if (v) "You're told when something on your Wishlist is in your library. Plexora looks every few hours." else "No more notifications about your Wishlist")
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
    fun does(then: String, f: () -> Unit) {
        onClose()
        model.act {
            model.io(f)
            model.say(then)
        }
    }
    val wishes = model.parts.wishlist
    AlertDialog(
        onClose,
        title = { Text(if (on) "Same Wishlist everywhere" else "Same Wishlist everywhere?") },
        text = {
            Text(
                if (on) "It's on: this Wishlist is kept the same on every device where you use Plexora with this Plex account.\n\nTurning it off everywhere deletes the \"Plexora Wishlist\" playlist from Plex. Each device keeps the list it has now."
                else "What you save or take off on one device changes on the others too, the next time Plexora is opened there. That includes the Plexora you use now.\n\nYour list is kept in your own Plex, in a playlist named \"Plexora Wishlist\" with one song in it. Plexora hides it, but other Plex apps show it. Deleting it turns this off.",
            )
        },
        confirmButton = {
            if (on) {
                Column(horizontalAlignment = Alignment.End) {
                    TextButton({ does("This device keeps its own Wishlist now") { wishes.unshare(everywhere = false) } }) { Text("Turn off here") }
                    TextButton({ does("Every device keeps its own Wishlist now") { wishes.unshare(everywhere = true) } }) { Text("Turn off everywhere") }
                }
            } else {
                TextButton({ does("Your Wishlist is kept the same on all your devices") { wishes.share() } }) { Text("Turn on") }
            }
        },
        dismissButton = { TextButton(onClose) { Text(if (on) "Done" else "Not now") } },
    )
}
