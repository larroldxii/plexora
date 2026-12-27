package com.plexora.app.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import com.plexora.app.AppModel
import com.plexora.app.Gift
import com.plexora.app.Load
import com.plexora.app.writeTo
import com.plexora.app.Page
import com.plexora.app.PlaylistSort
import com.plexora.app.shareText
import com.plexora.core.ArtKind
import com.plexora.core.DownloadKind
import com.plexora.core.Genre
import com.plexora.core.PlayedRule
import com.plexora.core.Playlist
import com.plexora.core.SmartOrder
import com.plexora.core.SmartRules
import com.plexora.core.Track
import com.plexora.core.Pinned
import com.plexora.core.fileName
import com.plexora.core.music
import com.plexora.core.playlistCsv
import kotlinx.coroutines.delay
import java.io.IOException

/** Every Plex playlist, or without Plex the ones kept here (viewPlaylists in ui/js/07-home-extras.js). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlaylistsPage(model: AppModel) {
    var making by remember { mutableStateOf(false) }
    Paged(model, "Playlists", icon = Icons.Playlist, actions = {
        SqueezeBtn("Smart playlist", Icons.Sparkle) { model.open(Page.NewSmartPlaylist) }
        SqueezeBtn("New playlist", Icons.Plus) { making = true }
    }) {
        val downloads by model.downloads.collectAsState()
        val playlists by model.playlists.collectAsState()
        val here = downloads.items.filter { it.kind == DownloadKind.PLAYLIST }
        PullToRefreshBox(false, { model.reloadPlaylists() }, Modifier.fillMaxSize()) {
            val p = playlists
            when {
                p is Load.Ready && p.value.isEmpty() -> Nothing(Icons.Playlist, "No playlists yet", "Playlists you make here or in Plex show up here.", Modifier.padding(LocalBars.current)) { Btn("New playlist", kind = Kind.PRIMARY) { making = true } }
                p is Load.Ready -> PlaylistCards(p.value, { it.key }) { PlaylistCard(model, it) }
                p is Load.Failed && here.isNotEmpty() -> PlaylistCards(here, { it.id }, "Plex can't be reached: these are your downloaded playlists, which play from this device.") { DownloadRow(model, downloads, it) }
                else -> Loaded(p, { model.reloadPlaylists() }, Modifier.padding(LocalBars.current)) {}
            }
        }
    }
    if (making) NewPlaylistMenu(model) { making = false }
}

@Composable
private fun <T> PlaylistCards(all: List<T>, key: (T) -> String, note: String = "", card: @Composable (T) -> Unit) {
    val gap = if (LocalNarrow.current) 8.dp else 14.dp
    LazyVerticalGrid(if (LocalNarrow.current) GridCells.Fixed(1) else GridCells.Adaptive(300.dp), Modifier.fillMaxSize(), contentPadding = pageEdges(), horizontalArrangement = Arrangement.spacedBy(gap), verticalArrangement = Arrangement.spacedBy(gap)) {
        if (note.isNotEmpty()) item(span = { GridItemSpan(maxLineSpan) }) { Words(note, Modifier.padding(bottom = 8.dp), color = Colors.text2) }
        items(all, key = key) { card(it) }
    }
}

/** A playlist as a card: its picture, marked when it's kept on this device, and how much is in it. */
@Composable
fun PlaylistCard(model: AppModel, p: Playlist, modifier: Modifier = Modifier) {
    val downloads by model.downloads.collectAsState()
    var menu by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    Row(
        modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(Colors.surface).pressable({ model.open(Page.PlaylistPage(p)) }) { menu = true }.padding(10.dp),
        Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
    ) {
        Box {
            CoverImage(p.thumb, 300, Modifier.size(if (LocalNarrow.current) 56.dp else 72.dp), 6.dp, Icons.Playlist)
            if (downloads.items.any { it.kind == DownloadKind.PLAYLIST && it.key == p.key }) DownloadedMark(Modifier.align(Alignment.BottomEnd).padding(4.dp))
        }
        Column {
            Words(p.title, size = 15f, weight = 600, lines = 1)
            Words("${count(p.songs, "track")} • ${length(p.seconds)}", size = 13.5f, color = Colors.text2)
        }
    }
    if (menu) Menu(
        p.title, "",
        listOf(
            MenuItem(Icons.Playlist, "Open") { model.open(Page.PlaylistPage(p)) },
            pinItem(model, Pinned.playlist(p)),
            MenuItem(Icons.Edit, "Rename…", stays = true) { renaming = true },
            MenuItem(Icons.Trash, "Delete playlist…", stays = true) { deleting = true },
        ),
        { menu = false },
    )
    if (renaming) NameDialog("Rename playlist", p.title, "Rename", { renaming = false; menu = false }) { model.rename(p, it) }
    if (deleting) Sure("Delete this playlist?", "“${p.title}” is deleted from Plex. Its songs stay in your library.", "Delete", { deleting = false; menu = false }) { model.delete(p) }
}

/** On the cover of something kept on this device (.dl-badge). */
@Composable
fun DownloadedMark(modifier: Modifier = Modifier) = Box(modifier.size(22.dp).clip(CircleShape).background(Colors.accent), Alignment.Center) { Icon(Icons.Download, "Downloaded", Modifier.size(14.dp), Colors.onAccent) }

@Composable
fun PlaylistPageView(model: AppModel, p: Playlist) {
    val context = LocalContext.current
    val songs by model.playlistTracks(p.key).collectAsState()
    // (for tools that copy playlists to other services)
    val saveCsv = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { to ->
        if (to != null) model.act {
            val list = model.io { model.parts.playlists.tracks(p.key) }
            model.io { writeTo(context, to, playlistCsv(p.title, list)) }
            model.say("Saved ${count(list.size, "song")} from ${p.title}")
        }
    }
    var menu by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var describing by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    var sorting by remember { mutableStateOf(false) }
    var extras by remember { mutableStateOf<List<Track>?>(null) }
    var find by rememberSaveable { mutableStateOf<String?>(null) }
    /** The songs picked, by their entry, while picking. */
    var picked by remember { mutableStateOf<Set<String>?>(null) }
    var dropping by remember { mutableStateOf<List<Track>?>(null) }

    val list = (songs as? Load.Ready)?.value
    // The order while a song is dragged; Plex is told when it's let go.
    var dragged by remember { mutableStateOf<List<Track>?>(null) }
    LaunchedEffect(list) { dragged = null }
    val sort = model.sorts[p.key] ?: PlaylistSort.MINE
    val sorted = remember(list, sort) { sort.order?.let { list?.sortedWith(it) } ?: list }
    val words = find.orEmpty().lowercase().split(' ').filter { it.isNotEmpty() }
    val shown = dragged ?: remember(sorted, words) {
        if (words.isEmpty()) sorted else sorted?.filter { t -> "${t.title} ${t.artist} ${t.album}".lowercase().let { s -> words.all { it in s } } }
    }
    val state = rememberLazyListState()
    val movable = !p.smart && sort == PlaylistSort.MINE && words.isEmpty() && picked == null && (list?.size ?: 0) > 1 && list?.all { it.playlistItemId.isNotEmpty() } == true
    val mover = rememberRowMover(
        state,
        onDone = { key ->
            val now = dragged
            val at = now?.indexOfFirst { it.playlistItemId == key } ?: -1
            if (now != null && now != list && at >= 0) model.moved(p, now, at) else dragged = null
        },
    ) { from, to ->
        val now = dragged ?: list.orEmpty()
        val a = now.indexOfFirst { it.playlistItemId == from }
        val b = now.indexOfFirst { it.playlistItemId == to }
        (a >= 0 && b >= 0).also { if (it) dragged = now.toMutableList().apply { add(b, removeAt(a)) } }
    }
    BackHandler(picked != null) { picked = null }

    PageBack(model, p.thumb)
    Column {
        picked?.let { ids ->
            val chosen = sorted.orEmpty().filter { it.playlistItemId in ids }
            PickBar(
                chosen.size, chosen.size == shown?.size,
                onAll = { picked = if (chosen.size == shown?.size) emptySet() else shown.orEmpty().mapTo(HashSet()) { it.playlistItemId } },
                onPlaylist = { model.adding = chosen; picked = null },
                onNext = { model.queueNext(chosen); picked = null },
                onLast = { model.queueLast(chosen); picked = null },
                onRemove = if (p.smart) null else ({ if (chosen.size > 20) dropping = chosen else model.removeFrom(p, list.orEmpty(), chosen); picked = null }),
                onEnd = { picked = null },
            )
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state, contentPadding = PaddingValues(gap)) {
            item {
                Header(
                    p.title, p.thumb,
                    listOf(
                        if (list == null) count(p.songs, "song") else "${count(list.size, "song")} • ${length(list.sumOf(Track::durationMs) / 1000)}",
                        if (p.smart) "Smart playlist: Plex picks its songs" else "",
                        p.summary,
                    ),
                    icon = Icons.Playlist,
                    onPlay = sorted?.ifEmpty { null }?.let { { model.player.play(it) } },
                    onShuffle = list?.ifEmpty { null }?.let { { model.player.play(it, null, shuffle = true) } },
                    onMenu = { menu = true },
                    download = { DownloadButton(model, playlistDownload(p)) },
                )
                if ((list?.size ?: 0) > 1) Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton({ sorting = true }) {
                        Text(sort.title)
                        Icon(Icons.Down, null, Modifier.padding(start = 6.dp).size(16.dp))
                    }
                    Spacer(Modifier.weight(1f))
                    Action(if (find == null) Icons.Search else Icons.Close, if (find == null) "Find in this playlist" else "Stop finding", tint = Colors.text2) { find = if (find == null) "" else null }
                    Action(Icons.Check, "Select songs", tint = Colors.text2) { picked = emptySet() }
                }
                find?.let { OutlinedTextField(it, { new -> find = new }, Modifier.fillMaxWidth().padding(bottom = 8.dp), placeholder = { Text("Find in this playlist") }, singleLine = true) }
            }
            if (shown == null) {
                item { Loaded(songs, { model.playlistChanged(p.key) }) {} }
            } else {
                if (shown.isEmpty()) item { Empty(if (words.isEmpty()) "No songs yet. Choose Add to playlist in a song's menu." else "No songs here match \"${find.orEmpty().trim()}\".") }
                itemsIndexed(shown, key = { i, t -> t.playlistItemId.ifEmpty { "$i" } }) { i, t ->
                    val id = t.playlistItemId
                    val ids = picked
                    if (ids != null) {
                        ItemRow(
                            t.title, t.artist,
                            lead = { Icon(if (id in ids) Icons.Check else Icons.Blank, if (id in ids) "Selected" else null, Modifier.size(24.dp)); Spacer(Modifier.width(12.dp)); CoverImage(t.thumb, 200, Modifier.size(46.dp), 6.dp) },
                            highlight = id in ids,
                        ) { picked = if (id in ids) ids - id else ids + id }
                    } else {
                        val remove = if (p.smart) emptyList() else listOf(MenuItem(Icons.Trash, "Remove from playlist", danger = true) { model.removeFrom(p, list.orEmpty(), listOf(t)) })
                        Row(Modifier.moving(mover, id), verticalAlignment = Alignment.CenterVertically) {
                            if (movable) MoveHandle(mover, id, t.title)
                            // (playing a song found goes on through the whole playlist)
                            SongRow(model, t, Modifier.weight(1f), menu = remove) { sorted.orEmpty().let { model.player.play(it, it.indexOf(t)) } }
                        }
                    }
                }
            }
        }
    }

    if (menu) {
        Menu(
            p.title, count(list?.size ?: p.songs, "song"),
            buildList {
                if (!list.isNullOrEmpty()) {
                    add(MenuItem(Icons.Queue, "Play next") { model.queueNext(sorted.orEmpty()) })
                    add(MenuItem(Icons.Plus, "Add to queue") { model.queueLast(sorted.orEmpty()) })
                    if (!p.smart) add(MenuItem(Icons.Copies, "Find duplicates") {
                        val more = list.groupBy { it.key }.values.flatMap { it.drop(1) }
                        if (more.isEmpty()) model.say("No song is in ${p.title} more than once") else extras = more
                    })
                }
                if (!list.isNullOrEmpty()) add(MenuItem(Icons.Share, "Share the song list") { shareText(context, songList(p.title, sorted.orEmpty().map { it.music() })) })
                if (!list.isNullOrEmpty()) {
                    add(MenuItem(Icons.People, "Share with a friend") { model.giving = Gift(p.title, one = false) { sorted.orEmpty().map { it.key } } })
                    add(MenuItem(Icons.Globe, "Copy to Spotify") { model.copyToSpotify(p, sorted.orEmpty()) })
                }
                if (!list.isNullOrEmpty()) add(MenuItem(Icons.Download, "Save as a CSV file") { saveCsv.launch("${fileName(p.title)}.csv") })
                add(favourItem(model, Pinned.playlist(p)))
                add(pinItem(model, Pinned.playlist(p)))
                add(MenuItem(Icons.Edit, "Rename") { renaming = true })
                add(MenuItem(Icons.Edit, if (p.summary.isEmpty()) "Add a description" else "Edit the description") { describing = true })
                add(MenuItem(Icons.Image, "Change cover") { model.open(Page.ArtworkPage(ArtKind.PLAYLIST, p.key, p.title)) })
                add(MenuItem(Icons.Trash, "Delete playlist", danger = true) { deleting = true })
            },
            { menu = false }, p.thumb,
        )
    }
    if (sorting) {
        Menu("Sort by", "", PlaylistSort.entries.map { s -> MenuItem(if (s == sort) Icons.Check else Icons.Blank, s.title) { model.sorts[p.key] = s } }, { sorting = false })
    }
    if (renaming) NameDialog("Rename playlist", p.title, "Rename", { renaming = false }) { model.rename(p, it) }
    if (describing) NameDialog("Description", p.summary, "Save", { describing = false }, label = "Shown in every Plex app", long = true) { model.describe(p, it) }
    if (deleting) {
        Sure("Delete ${p.title}?", "It's deleted from Plex for good, on every device. Its songs stay in your library.", "Delete", { deleting = false }) { model.delete(p) }
    }
    dropping?.let { l ->
        Sure("Remove ${l.size} songs?", "They come out of ${p.title}. They stay in your library.", "Remove", { dropping = null }) { model.removeFrom(p, list.orEmpty(), l) }
    }
    extras?.let { l ->
        val names = l.distinctBy { it.key }.joinToString("\n") { "${it.title}, ${it.artist}" }
        Sure("In here more than once", names, if (l.size == 1) "Remove the extra one" else "Remove ${l.size} extras", { extras = null }) { model.removeFrom(p, list.orEmpty(), l) }
    }
}

/** Asks before something that can't be undone, or is easily done by accident. */
@Composable
fun Sure(title: String, text: String, button: String, onClose: () -> Unit, onYes: () -> Unit) = AlertDialog(
    onClose,
    title = { Text(title) },
    text = { Text(text, Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) },
    confirmButton = { TextButton({ onClose(); onYes() }) { Text(button, color = Colors.red) } },
    dismissButton = { TextButton(onClose) { Text("Cancel") } },
)

@Composable
private fun PickBar(
    n: Int,
    all: Boolean,
    onAll: () -> Unit,
    onPlaylist: () -> Unit,
    onNext: () -> Unit,
    onLast: () -> Unit,
    onRemove: (() -> Unit)?,
    onEnd: () -> Unit,
) = Column(Modifier.padding(horizontal = 4.dp)) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Action(Icons.Close, "Done selecting", onClick = onEnd)
        OneLine("$n selected", Modifier.weight(1f), bold = true)
        TextButton(onAll) { Text(if (all) "Select none" else "Select all") }
    }
    Row(Modifier.fillMaxWidth(), Arrangement.SpaceEvenly) {
        val on = n > 0
        Action(Icons.Playlist, "Add to playlist", enabled = on, onClick = onPlaylist)
        Action(Icons.Queue, "Play next", enabled = on, onClick = onNext)
        Action(Icons.Plus, "Add to queue", enabled = on, onClick = onLast)
        if (onRemove != null) Action(Icons.Trash, "Remove from playlist", tint = Colors.red, enabled = on, onClick = onRemove)
    }
}

private val ratings = listOf(Choice(0, "Any"), Choice(5, "5 stars"), Choice(4, "4 stars and up"), Choice(3, "3 stars and up"))
private val played = listOf(
    Choice(PlayedRule.ANY to 0, "Any"),
    Choice(PlayedRule.NEVER to 0, "Never"),
    Choice(PlayedRule.IDLE to 30, "Not in the last month"),
    Choice(PlayedRule.IDLE to 90, "Not in the last 3 months"),
    Choice(PlayedRule.IDLE to 180, "Not in the last 6 months"),
    Choice(PlayedRule.IDLE to 365, "Not in the last year"),
    Choice(PlayedRule.LATELY to 7, "In the last week"),
    Choice(PlayedRule.LATELY to 30, "In the last month"),
    Choice(PlayedRule.OFTEN to 5, "5 times or more"),
    Choice(PlayedRule.OFTEN to 10, "10 times or more"),
)
private val added = listOf(Choice(0, "Any time"), Choice(30, "In the last month"), Choice(90, "In the last 3 months"), Choice(365, "In the last year"))
private val limits = listOf(25, 50, 100, 200).map { Choice(it, "$it") } + Choice(0, "All of them")

/** Rules for a playlist that Plex fills by itself, with how many songs fit them. */
@Composable
fun SmartPlaylistPage(model: AppModel) {
    var r by remember { mutableStateOf(SmartRules()) }
    var from by rememberSaveable { mutableStateOf("") }
    var to by rememberSaveable { mutableStateOf("") }
    var name by rememberSaveable { mutableStateOf("") }
    val genres by model.load("genres") { model.parts.library.genres() }.collectAsState()
    fun year(s: String) = s.toIntOrNull()?.takeIf { it in 1900..2100 } ?: 0
    val rules = r.copy(fromYear = year(from), toYear = year(to))
    /** How many songs fit, or why that isn't known; null while they're counted. */
    var fits by remember { mutableStateOf<Result<Int>?>(null) }
    LaunchedEffect(rules) {
        fits = null
        delay(350)
        fits = try {
            Result.success(model.io { model.parts.playlists.smartCount(rules) })
        } catch (e: IOException) {
            Result.failure(e)
        }
    }
    val n = fits?.getOrNull() ?: 0
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(gap)) {
        Text("Set the rules. Plex puts in every song that fits and keeps the playlist up to date.", Modifier.padding(8.dp), color = Colors.text2)
        Pick("Rating", ratings, r.stars) { r = r.copy(stars = it) }
        Pick("Played", played, r.played to r.playedNumber) { (rule, number) -> r = r.copy(played = rule, playedNumber = number) }
        val list = (genres as? Load.Ready)?.value.orEmpty()
        Pick("Genre", listOf(Choice<Genre?>(null, "Any")) + list.map { Choice(it, it.title) }, r.genre) { r = r.copy(genre = it) }
        Row(Modifier.padding(8.dp), Arrangement.spacedBy(12.dp)) {
            val number = KeyboardOptions(keyboardType = KeyboardType.Number)
            OutlinedTextField(from, { from = it.take(4) }, Modifier.weight(1f), label = { Text("From year") }, singleLine = true, keyboardOptions = number)
            OutlinedTextField(to, { to = it.take(4) }, Modifier.weight(1f), label = { Text("To year") }, singleLine = true, keyboardOptions = number)
        }
        Pick("Added", added, r.addedDays) { r = r.copy(addedDays = it) }
        Pick("Songs", limits, r.limit) { r = r.copy(limit = it) }
        Pick("Order", SmartOrder.entries.map { Choice(it, it.title) }, r.order) { r = r.copy(order = it) }
        OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth().padding(8.dp), label = { Text("Name") }, placeholder = { Text(rules.name) }, singleLine = true)
        val said = when {
            fits == null -> "Counting…"
            fits?.isFailure == true -> fits?.exceptionOrNull()?.message.orEmpty()
            n == 0 -> "No songs fit these rules right now."
            else -> "${count(n, "song")} ${if (n == 1) "fits" else "fit"}" + if (rules.limit in 1 until n) ". The playlist holds ${rules.limit}." else "."
        }
        Text(said, Modifier.padding(8.dp), color = Colors.text2)
        Spacer(Modifier.height(8.dp))
        Button({ model.createSmart(name.trim().ifEmpty { rules.name }, rules) }, Modifier.padding(horizontal = 8.dp), enabled = n > 0) { Text("Create playlist") }
    }
}
