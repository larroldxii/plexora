package com.plexora.app.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.plexora.app.AppModel
import com.plexora.app.ArtOf
import com.plexora.app.Gift
import com.plexora.app.Load
import com.plexora.app.Page
import com.plexora.app.PlaylistSort
import com.plexora.app.writeTo
import com.plexora.core.Album
import com.plexora.core.ArtKind
import com.plexora.core.DeletedPlaylist
import com.plexora.core.Download
import com.plexora.core.DownloadKind
import com.plexora.core.Genre
import com.plexora.core.Order
import com.plexora.core.Pinned
import com.plexora.core.PlayedRule
import com.plexora.core.Playlist
import com.plexora.core.Playlists
import com.plexora.core.SmartOrder
import com.plexora.core.SmartRules
import com.plexora.core.Spotify
import com.plexora.core.Track
import com.plexora.core.fileName
import com.plexora.core.isDraft
import com.plexora.core.music
import com.plexora.core.playlistCsv
import com.plexora.core.smoothest
import java.io.IOException
import java.text.Normalizer
import kotlinx.coroutines.delay

/** Every Plex playlist, or without Plex the ones kept here (viewPlaylists in ui/js/07-home-extras.js). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlaylistsPage(model: AppModel) {
    var making by remember { mutableStateOf(false) }
    Paged(model, "Playlists", icon = Icons.Playlist, actions = {
        if (model.deleted.isNotEmpty()) Btn("Recently deleted", icon = Icons.Undo, kind = Kind.GHOST) { model.deletedOpen = true }
        Btn("New playlist", icon = Icons.Plus) { making = true }
    }) {
        val downloads by model.downloads.collectAsState()
        val playlists by model.playlists.collectAsState()
        val here = downloads.items.filter { it.kind == DownloadKind.PLAYLIST }
        PullToRefreshBox(false, { model.reloadPlaylists() }, Modifier.fillMaxSize()) {
            val p = playlists
            when {
                p is Load.Ready && p.value.isEmpty() -> Nothing(Icons.Playlist, "No playlists yet", "Playlists you make here or in Plex show up here.", Modifier.padding(LocalBars.current)) { Btn("New playlist", kind = Kind.PRIMARY) { making = true } }
                p is Load.Ready -> PlaylistCards(p.value, { it.key }, model.playlistsOld.let { if (it.isEmpty()) "" else "$it: this is your list from last time.${if (here.isEmpty()) "" else " Downloaded playlists still play."}" }) { PlaylistCard(model, it) }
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
        ) + if (model.playlistsOld.isNotEmpty()) emptyList() else listOf(
            MenuItem(Icons.Edit, "Rename…", stays = true) { renaming = true },
            MenuItem(Icons.Trash, "Delete playlist…", stays = true) { deleting = true },
        ),
        { menu = false },
    )
    if (renaming) NameDialog("Rename playlist", p.title, "Rename", { renaming = false; menu = false }) { model.rename(p, it) }
    if (deleting) Sure("Delete this playlist?", sureDelete(p), "Delete", { deleting = false; menu = false }) { model.delete(p) }
}

/** On the cover of something kept on this device (.dl-badge). */
@Composable
fun DownloadedMark(modifier: Modifier = Modifier) = Box(modifier.size(22.dp).clip(CircleShape).background(Colors.accent), Alignment.Center) { Icon(Icons.Download, "Downloaded", Modifier.size(14.dp), Colors.onAccent) }

@Composable
fun PlaylistPageView(model: AppModel, given: Playlist) {
    val context = LocalContext.current
    val songs by model.playlistTracks(given.key).collectAsState()
    val lists by model.playlists.collectAsState()
    val p = remember(lists, given) { (lists as? Load.Ready)?.value?.find { it.key == given.key } ?: given }
    // (for tools that copy playlists to other services)
    val saveCsv = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { to ->
        if (to != null) model.act {
            val list = model.io { model.parts.playlists.tracks(p.key) }
            model.io { writeTo(context, to, playlistCsv(p.title, list)) }
            model.say("Saved ${count(list.size, "song")} from ${p.title}")
        }
    }
    var ask by remember { mutableStateOf(Ask.NOTHING) }
    var extras by remember { mutableStateOf<List<Track>?>(null) }
    var find by rememberSaveable { mutableStateOf("") }
    /** The songs picked, by their entry, while picking. */
    var picked by remember { mutableStateOf<Set<String>?>(null) }
    var dropping by remember { mutableStateOf<List<Track>?>(null) }

    val list = (songs as? Load.Ready)?.value
    // The order while a song is dragged; Plex is told when it's let go.
    var dragged by remember { mutableStateOf<List<Track>?>(null) }
    LaunchedEffect(list) { dragged = null }
    val sort = model.sorts[p.key] ?: PlaylistSort.MINE
    val mixing = model.mixed.on(p.key)
    val facts by model.player.mixFacts.collectAsState()
    // (the order for mixing stays as it is while more songs are listened to, until they all are)
    val all = list.orEmpty().all { it.key in facts }
    val sorted = remember(list, sort, sort == PlaylistSort.MIX && all) { if (sort == PlaylistSort.MIX) list?.let { smoothest(it, facts) } else sort.order?.let { list?.sortedWith(it) } ?: list }
    val words = plain(find).split(' ').filter { it.isNotEmpty() }
    val shown = dragged ?: remember(sorted, words) { if (words.isEmpty()) sorted else sorted?.filter { t -> plain("${t.title} ${t.artist} ${t.album}").let { s -> words.all { it in s } } } }
    val state = rememberLazyListState()
    val mine = !p.smart && list?.all { it.playlistItemId.isNotEmpty() } == true
    val movable = mine && sort == PlaylistSort.MINE && words.isEmpty() && picked == null && list.orEmpty().size > 1
    fun move(from: Int, to: Int) {
        val now = list.orEmpty().toMutableList().apply { add(to, removeAt(from)) }
        model.moved(p, now, to)
    }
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
    val picking = picked != null
    DisposableEffect(picking) {
        model.picking = picking
        onDispose { model.picking = false }
    }
    DisposableEffect(mixing, list) {
        if (mixing) model.player.listenTo(list.orEmpty())
        onDispose { if (mixing) model.player.listenTo(emptyList()) }
    }
    /** The two songs whose transition is being changed. */
    var between by remember { mutableStateOf<Pair<Track, Track>?>(null) }
    // (those two are listened to before the others)
    LaunchedEffect(between) { between?.let { (a, b) -> if (mixing) model.player.listenTo(listOf(a, b) + list.orEmpty()) } }
    fun play(shuffle: Boolean) {
        model.playedFrom = p.key
        model.player.play(sorted.orEmpty(), if (shuffle) null else 0, shuffle, from = p.key)
    }
    fun duplicates() {
        val more = list.orEmpty().groupBy { it.key }.values.flatMap { it.drop(1) }
        if (more.isEmpty()) model.say("No song is in ${p.title} more than once.") else extras = more
    }
    val side = pageSide

    Box {
        MusicPage(
            model, p.title, "Playlists", Icons.Playlist, p.thumb, model.look.plBg, state = state,
            actions = { if (!p.isDraft) RoundBtn(Icons.Share, "Share", it) { ask = Ask.SHARE } },
        ) { look ->
            item {
                val n = list?.size ?: p.songs
                val long = list?.sumOf(Track::durationMs)?.div(1000) ?: p.seconds
                ListHead(
                    { CoverImage(p.thumb, 800, it, 10.dp, Icons.Playlist) }, if (p.smart) "Smart playlist" else "Playlist", p.title,
                    listOf(if (n > 0) count(n, "song") else "", if (long > 0) length(long) else "").filter { it.isNotEmpty() }.joinToString(" · "), p.summary, look,
                ) {
                    val on = !list.isNullOrEmpty()
                    GlassAct(Icons.Shuffle, "Shuffle", look, on) { play(true) }
                    GlassPlay(if (look.slim) Modifier.weight(1f, false) else Modifier, on) { play(false) }
                    GlassFav(model, Pinned.playlist(p), look)
                    if (!p.isDraft) DownloadAct(model, playlistDownload(p), look)
                    GlassAct(Icons.MoreV, "More", look) { ask = Ask.MENU }
                }
            }
            val hint = if (p.smart) "Plex picks a smart playlist's songs, so they can't be moved or removed here." else if (movable) "Hold a song, then drag it up or down to move it." else ""
            item {
                Column(Modifier.padding(horizontal = side).padding(start = 8.dp)) {
                    if (hint.isNotEmpty() && list != null) Words(hint, Modifier.padding(top = 18.dp), 13f, color = Color.White.copy(alpha = 0.5f))
                    if (mixing && list != null) Words(mixHint(model, list, facts), Modifier.padding(top = if (hint.isNotEmpty()) 4.dp else 18.dp), 13f, color = Color.White.copy(alpha = 0.5f))
                }
            }
            if ((list?.size ?: 0) > 1) item {
                Row(Modifier.padding(horizontal = side).padding(vertical = 14.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
                    FindPill(find, { find = it }, "Find in this playlist", look.glass.button, Modifier.weight(1f))
                    Row(Modifier.height(46.dp).clip(CircleShape).background(look.glass.button).clickable { ask = Ask.SORT }.padding(start = 14.dp, end = 18.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                        Icon(Icons.Down, "Sort by", Modifier.size(18.dp), Color.White)
                        Words(sort.title, size = 14f, weight = 600, color = Color.White, lines = 1)
                    }
                    MixButton(mixing, look) {
                        model.mix(model.mixed.switched(p.key, !mixing))
                        if (mixing && sort == PlaylistSort.MIX) model.sorts -= p.key
                        if (!mixing && model.player.state.value.queue.from != p.key) model.say("Mix is on. Press Play to hear it.")
                    }
                }
            } else item { Spacer(Modifier.height(22.dp)) }
            when (val s = songs) {
                is Load.Ready -> {
                    val now = shown.orEmpty()
                    if (now.isEmpty()) item {
                        Column(Modifier.padding(horizontal = side).slab(look, true, true).fillMaxWidth().padding(horizontal = 10.dp, vertical = 28.dp), Arrangement.spacedBy(12.dp), Alignment.CenterHorizontally) {
                            Words(if (words.isEmpty()) "This playlist has no songs${if (p.smart) "" else " yet"}." else "No songs here match “${find.trim()}”.", color = Colors.text2, align = TextAlign.Center)
                            if (words.isEmpty() && !p.smart) Btn("Add songs", icon = Icons.Plus, kind = Kind.PRIMARY) { ask = Ask.ADD }
                            if (p.isDraft) Words("Your other Plex apps show it once it has a song.", size = 13f, color = Colors.text2, align = TextAlign.Center)
                        }
                    }
                    itemsIndexed(now, key = { i, t -> t.playlistItemId.ifEmpty { "$i" } }) { i, t ->
                        val id = t.playlistItemId
                        val at = if (mine) list.orEmpty().indexOfFirst { it.playlistItemId == id } else -1
                        val extra = buildList {
                            add(MenuItem(Icons.Check, "Select") { picked = setOf(id) }.plainIcon())
                            if (movable && at > 0) add(MenuItem(Icons.Up, "Move to top") { move(at, 0) })
                            if (movable && at in 0 until list.orEmpty().lastIndex) add(MenuItem(Icons.Down, "Move to bottom") { move(at, list.orEmpty().lastIndex) })
                            if (mine) add(MenuItem(Icons.Stop, "Remove from playlist") { model.removeFrom(p, list.orEmpty(), listOf(t)) })
                        }
                        val ids = picked
                        Column {
                            SongLine(
                                model, t, RowKind.PLAYLIST, i, t.artist, look, i == 0, i == now.lastIndex, Modifier.zIndex(if (mover.row == id) 1f else 0f).padding(horizontal = side - if (side < 20.dp) 2.dp else 0.dp), extra,
                                picked = ids?.let { id in it }, mover = mover.takeIf { movable }, tags = facts[t.key]?.takeIf { mixing && (it.bpm > 0 || it.key >= 0) }?.let { f -> { MixTags(f) } },
                            ) {
                                if (ids != null) picked = if (id in ids) ids - id else ids + id
                                else {
                                    // (playing a song found goes on through the whole playlist)
                                    model.playedFrom = p.key
                                    sorted.orEmpty().let { model.player.play(it, it.indexOf(t), from = p.key) }
                                }
                            }
                            val next = now.getOrNull(i + 1)
                            if (mixing && next != null && words.isEmpty() && ids == null) MixChip(model.mixed.own(p.key, t, next), t, next, Modifier.padding(horizontal = side - if (side < 20.dp) 2.dp else 0.dp).slab(look, false, false)) { between = t to next }
                        }
                    }
                }
                is Load.Loading -> waiting(if (p.songs > 0) p.songs else 6, look, RowKind.PLAYLIST, side)
                is Load.Failed -> item { Failed(s.message) { model.playlistChanged(p.key) } }
            }
        }
        picked?.let { ids ->
            val chosen = sorted.orEmpty().filter { it.playlistItemId in ids }
            val every = shown.orEmpty().isNotEmpty() && shown.orEmpty().all { it.playlistItemId in ids }
            PickTop(chosen.size, every, { val these = shown.orEmpty().mapTo(HashSet()) { it.playlistItemId }; picked = if (every) ids - these else ids + these }) { picked = null }
            PickBar(
                Modifier.align(Alignment.BottomCenter), chosen.isNotEmpty(),
                listOfNotNull(
                    Triple(Icons.PlaylistAdd, "Playlist") { model.adding = chosen; picked = null },
                    Triple(Icons.Next, "Play next") { model.queueNext(chosen); picked = null },
                    Triple(Icons.Queue, "Queue") { model.queueLast(chosen); picked = null },
                    if (!mine) null else Triple(Icons.Trash, "Remove") { if (chosen.size > 20) dropping = chosen else model.removeFrom(p, list.orEmpty(), chosen); picked = null },
                ),
            )
        }
    }

    val done = { ask = Ask.NOTHING }
    when (ask) {
        Ask.NOTHING -> {}
        Ask.MENU -> Menu(
            p.title, count(list?.size ?: p.songs, "song"),
            buildList {
                val some = !list.isNullOrEmpty()
                if (mine || list?.isEmpty() == true && !p.smart) add(MenuItem(Icons.Plus, "Add songs…", stays = true) { ask = Ask.ADD })
                if (some && mine) add(MenuItem(Icons.Related, "Add song by song…", about = "Add or skip songs like these as they play") { model.build(list.orEmpty().random(), p.title, p, list.orEmpty()) })
                if (some) {
                    add(MenuItem(Icons.Next, "Play next") { model.queueNext(sorted.orEmpty()) })
                    add(MenuItem(Icons.Queue, "Add to queue") { model.queueLast(sorted.orEmpty()) })
                    add(MenuItem(Icons.Check, "Select songs") { picked = emptySet() }.plainIcon())
                    add(MenuItem(Icons.Mix, "Find songs that mix well…") { model.findMixing(list.orEmpty(), p) })
                    if (mine) add(MenuItem(Icons.Cleanup, "Find duplicates…", onClick = ::duplicates))
                    add(MenuLine)
                }
                add(pinItem(model, Pinned.playlist(p)))
                add(MenuItem(Icons.Palette, "Background and glass…", about = "For every playlist", stays = true) { ask = Ask.LOOK })
                if (p.smart) add(MenuItem(Icons.Sparkle, "Edit rules…") { model.editRules(p) })
                add(MenuItem(Icons.Edit, "Rename…", stays = true) { ask = Ask.RENAME })
                add(MenuItem(Icons.Edit, if (p.summary.isEmpty()) "Add a description…" else "Edit description…", stays = true) { ask = Ask.DESCRIBE })
                if (!p.isDraft) add(MenuItem(Icons.Image, "Change cover…") { model.artOf = ArtOf(ArtKind.PLAYLIST, p.key, p.title) })
                if (some) {
                    add(MenuItem(Icons.Share, "Copy to Spotify…") { model.copyToSpotify(p, sorted.orEmpty()) })
                    add(MenuItem(Icons.Import, "Save as CSV file…") { saveCsv.launch("${fileName(p.title)}.csv") })
                }
                add(MenuLine)
                add(MenuItem(Icons.Trash, "Delete playlist…", danger = true, stays = true) { ask = Ask.DELETE })
            },
            { if (ask == Ask.MENU) done() }, p.thumb,
        )
        Ask.SHARE -> ShareListSheet(model, "playlist", p.title, p.thumb, count(list?.size ?: p.songs, "song"), { sorted.orEmpty().map { it.music() } }, Gift(p.title, one = false) { sorted.orEmpty().map { it.key } }, done)
        Ask.SORT -> Menu("Sort by", "", PlaylistSort.entries.filter { it != PlaylistSort.MIX || mixing }.map { s -> MenuItem(if (s == sort) Icons.Check else Icons.Blank, s.title) { model.sorts[p.key] = s } }, done, p.thumb)
        Ask.RENAME -> NameDialog("Rename playlist", p.title, "Rename", done) { model.rename(p, it) }
        Ask.DESCRIBE -> NameDialog("Description", p.summary, "Save", done, "What's in this playlist", long = true, about = "Saved in Plex, so its other apps show it too. Leave it empty for none.") { model.describe(p, it) }
        Ask.DELETE -> Sure("Delete this playlist?", sureDelete(p), "Delete", done) { model.delete(p) }
        Ask.ADD -> AddSongs(model, "Add songs", done) { model.addTo(p, it) }
        Ask.LOOK -> GlassLook(model, p.thumb, done)
    }
    between?.let { (a, b) ->
        MixSheet(model, p.key, a, b, facts, { between = null }) { at, next ->
            model.playedFrom = p.key
            sorted.orEmpty().let { model.player.hearMix(it, it.indexOf(a), at, next, p.key) }
        }
    }
    dropping?.let { l -> Sure("Remove ${l.size} songs?", "They come out of ${p.title}. They stay in your library.", "Remove ${l.size}", { dropping = null }) { model.removeFrom(p, list.orEmpty(), l) } }
    extras?.let { l ->
        val close = { extras = null }
        Modal("In here more than once", close, foot = {
            Btn("Cancel", kind = Kind.GHOST, onClick = close)
            Btn(if (l.size == 1) "Remove the extra" else "Remove ${l.size} extras", kind = Kind.PRIMARY) { close(); model.removeFrom(p, list.orEmpty(), l) }
        }) {
            for ((_, more) in l.groupBy { it.key }) Row(Modifier.fillMaxWidth().padding(vertical = 7.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                val t = more[0]
                CoverImage(t.thumb, 200, Modifier.size(44.dp), 9.dp)
                Column(Modifier.weight(1f)) {
                    Words(t.title, size = 15f, weight = 600, lines = 1)
                    Words(t.artist, size = 13f, color = Colors.text2, lines = 1)
                }
                Words(if (more.size == 1) "Twice" else "${more.size + 1} times", Modifier.clip(CircleShape).background(Colors.active).padding(horizontal = 11.dp, vertical = 5.dp), 13f, 600)
            }
            Words("Keeps the first of each and removes the ${if (l.size == 1) "other" else "other ${l.size}"}. You can undo it.", Modifier.padding(top = 12.dp), color = Colors.text2)
        }
    }
}

private enum class Ask { NOTHING, MENU, SHARE, SORT, RENAME, DESCRIBE, DELETE, ADD, LOOK }

/** Letters without their accents, small, to look for words in. */
internal fun plain(s: String) = java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFD).replace(marks, "").lowercase()
private val marks = Regex("\\p{Mn}+")

/** A search box in glass (.pl-find). */
@Composable
fun FindPill(value: String, set: (String) -> Unit, hint: String, back: Color, modifier: Modifier = Modifier) = Row(
    modifier.height(46.dp).clip(CircleShape).background(back).padding(horizontal = 16.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically,
) {
    Icon(Icons.Search, null, Modifier.size(18.dp), Colors.text.copy(alpha = 0.7f))
    BasicTextField(
        value, set, Modifier.weight(1f).semantics { contentDescription = hint }, textStyle = words(15f).copy(color = Colors.text), singleLine = true, cursorBrush = SolidColor(Colors.text), keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        decorationBox = { inner -> Box { if (value.isEmpty()) Words(hint, size = 15f, color = Colors.text.copy(alpha = 0.6f), lines = 1); inner() } },
    )
    if (value.isNotEmpty()) IconBtn(Icons.Close, "Clear", size = 28.dp, of = 16.dp) { set("") }
}

/** Songs from the library, looked for and ticked (addSongs), or just [one]. */
@Composable
fun AddSongs(model: AppModel, title: String, onClose: () -> Unit, one: Boolean = false, onAdd: (List<Track>) -> Unit) {
    val songs by model.songs.collectAsState()
    var find by remember { mutableStateOf("") }
    var picked by remember { mutableStateOf(emptyMap<String, Track>()) }
    val all = (songs as? Load.Ready)?.value
    val names = remember(all) { all?.map { plain("${it.title} ${it.artist} ${it.album}") }.orEmpty() }
    val words = plain(find).split(' ').filter { it.isNotEmpty() }
    val shown = remember(all, words) {
        if (all == null) emptyList() else if (words.isEmpty()) top(all, "new").take(40)
        else all.indices.filter { i -> words.all { it in names[i] } }.sortedWith(compareBy({ !names[it].startsWith(words[0]) }, { names[it] })).take(80).map { all[it] }
    }
    Modal(title, onClose, scrolls = false, foot = {
        Btn("Cancel", kind = Kind.GHOST, onClick = onClose)
        if (!one) Btn(if (picked.isEmpty()) "Add songs" else "Add ${count(picked.size, "song")}", kind = Kind.PRIMARY, enabled = picked.isNotEmpty()) { onClose(); onAdd(picked.values.toList()) }
    }) {
        FindPill(find, { find = it }, "Songs, artists, albums", Colors.raised, Modifier.fillMaxWidth())
        val head = when { all == null -> ""; words.isNotEmpty() -> if (shown.isEmpty()) "No songs match." else ""; shown.isEmpty() -> "Your library has no songs yet."; else -> "Newest in your library" }
        Words(head, Modifier.padding(top = 12.dp, bottom = 6.dp), 13f, color = Colors.text2)
        when (val s = songs) {
            is Load.Loading -> Box(Modifier.fillMaxWidth().padding(30.dp), Alignment.Center) { CircularProgressIndicator(Modifier.size(24.dp), Colors.text2, 2.dp) }
            is Load.Failed -> Words(s.message, color = Colors.text2)
            is Load.Ready -> LazyColumn(Modifier.weight(1f, false).height((LocalConfiguration.current.screenHeightDp * 0.52f).dp)) {
                items(shown, key = { it.key }) { t ->
                    val on = t.key in picked
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable { if (one) { onClose(); onAdd(listOf(t)) } else picked = if (on) picked - t.key else picked + (t.key to t) }.semantics { selected = on }.padding(horizontal = 8.dp, vertical = 6.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                        CoverImage(t.thumb, 200, Modifier.size(44.dp), 5.dp)
                        Column(Modifier.weight(1f)) {
                            Words(t.title, size = 15f, weight = 600, lines = 1)
                            Words("${t.artist} · ${t.album}", size = 13f, color = Colors.text2, lines = 1)
                        }
                        if (!one) Box(Modifier.size(28.dp).clip(CircleShape).then(if (on) Modifier.background(Colors.text) else Modifier.border(1.dp, Colors.line2, CircleShape)), Alignment.Center) { Icon(if (on) Icons.Check else Icons.Plus, null, Modifier.size(15.dp), if (on) Colors.onText else Colors.text2) }
                    }
                }
            }
        }
    }
}

/** A playlist's background and glass, changed with the page behind it (plLookPanel). */
@Composable
private fun GlassLook(model: AppModel, thumb: String, onDone: () -> Unit) = Modal("Background and glass", onDone, aside = true, foot = { Btn("Done", kind = Kind.PRIMARY, onClick = onDone) }) {
    GlassChoices(model, thumb)
    Words("For every playlist (the song panel and its colour for albums and artists too). It’s also in Customize › Album, artist and playlist pages.", size = 12.5f, color = Colors.text3)
}

@Composable
fun ColumnScope.GlassChoices(model: AppModel, thumb: String) {
    val look = model.look
    LookRow("Background") { Seg(listOf("blur" to "Blurred top", "wash" to "Blurred page", "fade" to "Colour fade", "plain" to "Plain"), look.plBg) { v -> model.customize { it.copy(plBg = v) } } }
    LookRow("Glass") { GlassColors(model, plain(tintOf(thumb).at(0.4f))) }
    Check("Glass panel behind the songs", look.songsGlass, Modifier.padding(bottom = 16.dp)) { on -> model.customize { it.copy(songsGlass = on) } }
}

/** The colours of the glass behind songs and buttons (plGlassSwatches). [auto] is what a cover gives. */
@Composable
fun GlassColors(model: AppModel, auto: Brush) = Column {
    val now = model.look.plGlass
    fun glass(v: String) = model.customize { it.copy(plGlass = v) }
    Dabs(now, ::glass) {
        Dab(auto, "From the cover", now == "art", "Auto") { glass("art") }
        Dab(Brush.linearGradient(listOf(Color.White.copy(alpha = 0.4f), Color.White.copy(alpha = 0.07f))), "Clear", now == "clear") { glass("clear") }
        Dab(plain(Color.Black), "Dark", now == "dark") { glass("dark") }
    }
    AnyColor("Glass", now.takeIf { it.startsWith("#") } ?: "#7a8aa6", now.startsWith("#") && accents.none { it.first == now }, ::glass)
}

/** A round colour to pick (.vc-sw), with a ring around the one that's picked. */
@Composable
fun Dab(brush: Brush, name: String, on: Boolean, inner: String = "", onClick: () -> Unit) = Box(
    Modifier.size(38.dp).drawBehind { if (on) drawCircle(Color.White, size.minDimension / 2 + 4.5.dp.toPx(), style = Stroke(3.dp.toPx())) }.clip(CircleShape).background(brush)
        .border(1.dp, Color.White.copy(alpha = 0.15f), CircleShape).clickable(onClick = onClick).semantics { contentDescription = name; selected = on },
    Alignment.Center,
) { if (inner.isNotEmpty()) Words(inner, size = 10.5f, weight = 700, color = Color.White.copy(alpha = 0.85f), lines = 1) }

internal fun plain(c: Color): Brush = SolidColor(c)

/** The accent colours, and others before them. */
@Composable
fun Dabs(value: String, set: (String) -> Unit, before: @Composable () -> Unit = {}) = FlowRow(Modifier.padding(bottom = 12.dp), Arrangement.spacedBy(10.dp), Arrangement.spacedBy(10.dp)) {
    before()
    for ((hex, name) in accents) Dab(plain(colorOf(hex)), name, hex == value) { set(hex) }
}

/** Any other colour, by the one there is now (.vc-any). */
@Composable
fun AnyColor(title: String, now: String, own: Boolean, set: (String) -> Unit) {
    var any by remember { mutableStateOf(false) }
    Row(Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClickLabel = "Pick any colour") { any = true }, Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        Words("Any colour", color = Colors.text2)
        Box(Modifier.size(54.dp, 34.dp).clip(RoundedCornerShape(8.dp)).border(1.dp, Colors.line2, RoundedCornerShape(8.dp)).padding(4.dp).background(colorOf(now)))
        if (own) Badge("In use", tone = BadgeTone.BLUE)
    }
    if (any) ColorDialog(title, now, { any = false }, onPick = set)
}

private fun sureDelete(p: Playlist) =
    if (p.isDraft) "“${p.title}” has no songs yet. It can't be brought back."
    else "“${p.title}” is deleted from Plex. Its songs stay in your library. You can bring it back on this device for ${DeletedPlaylist.DAYS} days."

/** The playlists deleted on this device that can be brought back (showDeleted in ui/js/10-playlists.js). */
@Composable
internal fun DeletedSheet(model: AppModel, onClose: () -> Unit) = Modal("Recently deleted", onClose, wide = 520.dp) {
    val all = model.deleted
    Words(if (all.isEmpty()) "There are no deleted playlists to bring back." else "Playlists deleted in Plexora on this device. Each can be brought back for ${DeletedPlaylist.DAYS} days.", Modifier.padding(bottom = 8.dp), color = Colors.text2)
    val now = System.currentTimeMillis() / 1000
    for (d in all) Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        Icon(if (d.smart) Icons.Sparkle else Icons.Playlist, null, Modifier.size(22.dp), Colors.text2)
        Column(Modifier.weight(1f)) {
            Words(d.title, size = 15f, weight = 600, lines = 1)
            Words("${if (d.smart) "Smart playlist" else count(d.count, "song")} • ${count(d.daysLeft(now), "day")} left", size = 13.5f, color = Colors.text2)
        }
        Btn(if (model.bringing == d.id) "Bringing back…" else "Bring back", enabled = model.bringing.isEmpty()) { model.bringBack(d) }
    }
}

/** Asks before something that can't be undone, or is easily done by accident. */
@Composable
fun Sure(title: String, text: String, button: String, onClose: () -> Unit, onYes: () -> Unit) = Modal(title, onClose, wide = 480.dp, foot = {
    Btn("Cancel", kind = Kind.GHOST, onClick = onClose)
    Btn(button, kind = Kind.PRIMARY) { onClose(); onYes() }
}) { Words(text) }

/** Over the top bar while songs are picked: how many are (.ps-top). */
@Composable
private fun PickTop(n: Int, all: Boolean, onAll: () -> Unit, onEnd: () -> Unit) = Row(
    Modifier.fillMaxWidth().background(Color(0xFF0D0D0F)).clickable(remember { MutableInteractionSource() }, null) {}.statusBarsPadding().padding(horizontal = 6.dp, vertical = 6.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically,
) {
    IconBtn(Icons.Close, "Done picking", size = 44.dp, tint = Color.White, onClick = onEnd)
    Words("$n selected", Modifier.weight(1f), 19f, 700, Color.White, 1)
    Words(if (all) "Select none" else "Select all", Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClick = onAll).padding(horizontal = 10.dp, vertical = 12.dp), 15f, 600, Color.White, 1)
}

/** What to do with the songs picked, where the player is (.ps-bar). */
@Composable
private fun PickBar(modifier: Modifier, on: Boolean, all: List<Triple<ImageVector, String, () -> Unit>>) {
    val shape = RoundedCornerShape(24.dp)
    Row(
        modifier.padding(LocalBars.current).padding(horizontal = 14.dp).padding(bottom = 16.dp).widthIn(max = 520.dp).fillMaxWidth().shadow(14.dp, shape).clip(shape).background(Color(0xF20E0E11)).background(Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.1f), Color.White.copy(alpha = 0.02f))))
            .border(1.dp, Color.White.copy(alpha = 0.16f), shape).padding(8.dp),
    ) {
        for ((icon, name, act) in all) Column(Modifier.weight(1f).heightIn(min = 58.dp).clip(RoundedCornerShape(16.dp)).alpha(if (on) 1f else 0.4f).clickable(enabled = on, onClick = act), Arrangement.spacedBy(6.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
            Icon(icon, null, Modifier.size(22.dp), Color.White)
            Words(name, size = 13f, weight = 600, color = Color.White, lines = 1)
        }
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
    Choice(PlayedRule.OFTEN to 25, "25 times or more"),
)
private fun playedName(p: Pair<PlayedRule, Int>) = when (p.first) {
    PlayedRule.IDLE -> "Not in the last ${count(p.second, "day")}"
    PlayedRule.LATELY -> "In the last ${count(p.second, "day")}"
    else -> "${count(p.second, "time")} or more"
}
private val added = listOf(Choice(0, "Any time"), Choice(30, "In the last month"), Choice(90, "In the last 3 months"), Choice(365, "In the last year"))
private val limits = listOf(25, 50, 100, 200).map { Choice(it, "$it") } + Choice(0, "All of them")

/** The choices with the one a playlist has now, when it isn't among them (set in another Plex app). */
private fun <T> List<Choice<T>>.with(value: T, name: (T) -> String) = if (any { it.value == value }) this else this + Choice(value, name(value))

/** Rules for a playlist that Plex fills by itself, with how many songs fit them: a new one, or [of], which has the rules [was]. */
@Composable
fun SmartRulesDialog(model: AppModel, of: Playlist? = null, was: SmartRules = SmartRules(), onClose: () -> Unit) {
    var r by remember { mutableStateOf(was) }
    fun shown(year: Int) = if (year > 0) "$year" else ""
    var from by rememberSaveable { mutableStateOf(shown(was.fromYear)) }
    var to by rememberSaveable { mutableStateOf(shown(was.toYear)) }
    // (one named after its rules goes on being; any other name stays)
    var name by rememberSaveable { mutableStateOf(of?.title?.takeIf { it != was.name }.orEmpty()) }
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
    val said = when {
        fits == null -> "Counting…"
        fits?.isFailure == true -> fits?.exceptionOrNull()?.message.orEmpty()
        n == 0 -> "No songs fit these rules right now."
        else -> "${count(n, "song")} ${if (n == 1) "fits" else "fit"}${if (rules.limit in 1 until n) "; the playlist holds ${rules.limit}" else ""}."
    }
    Modal(if (of == null) "New smart playlist" else "Edit rules", onClose, foot = {
        Words(said, Modifier.weight(1f), 13f, color = Colors.text2)
        Btn("Cancel", kind = Kind.GHOST, onClick = onClose)
        Btn(if (of == null) "Create playlist" else "Save", kind = Kind.PRIMARY, enabled = n > 0) {
            val title = name.trim().ifEmpty { rules.name }
            if (of == null) model.createSmart(title, rules) else model.changeSmart(of, title, rules)
        }
    }) {
        Words("Set the rules. Plex puts in every song that fits and keeps it up to date.", Modifier.padding(bottom = 6.dp), color = Colors.text2)
        Setting("Rating") { Select("Rating", ratings.with(was.stars) { if (it == 1) "1 star and up" else "$it stars and up" }, r.stars) { r = r.copy(stars = it) } }
        Setting("Played") { Select("Played", played.with(was.played to was.playedNumber, ::playedName), r.played to r.playedNumber) { (rule, number) -> r = r.copy(played = rule, playedNumber = number) } }
        Setting("Genre") { Select("Genre", (listOf(Choice<Genre?>(null, "Any")) + (genres as? Load.Ready)?.value.orEmpty().map { Choice<Genre?>(it, it.title) }).with(was.genre) { it?.title.orEmpty() }, r.genre) { r = r.copy(genre = it) } }
        Setting("Years") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Field(from, { from = it.take(4) }, Modifier.width(96.dp), "From", "From year", number = true)
                Words("to", color = Colors.text2)
                Field(to, { to = it.take(4) }, Modifier.width(96.dp), "To", "To year", number = true)
            }
        }
        Setting("Added") { Select("Added", added.with(was.addedDays) { "In the last ${count(it, "day")}" }, r.addedDays) { r = r.copy(addedDays = it) } }
        Setting("Songs") {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Select("Songs", limits.with(was.limit) { "$it" }, r.limit) { r = r.copy(limit = it) }
                val orders = SmartOrder.entries.map { Choice<SmartOrder?>(it, it.title) }
                Select("Order", if (was.ownOrder == null) orders else orders + Choice(null, "As set in Plex"), r.order.takeIf { r.ownOrder == null }) {
                    r = if (it == null) r.copy(ownOrder = was.ownOrder) else r.copy(order = it, ownOrder = null)
                }
            }
        }
        Setting("Name", last = true) { Field(name, { name = it.take(100) }, Modifier.fillMaxWidth(), rules.name, "Name") }
    }
}
