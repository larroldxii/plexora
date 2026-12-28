package com.plexora.app.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.unit.dp
import com.plexora.app.AppModel
import com.plexora.app.LOCAL_NETWORK
import com.plexora.app.Load
import com.plexora.app.Page
import com.plexora.app.Setup
import com.plexora.core.Album
import com.plexora.core.Library
import com.plexora.core.Music
import com.plexora.core.Server
import com.plexora.core.with
import java.io.IOException
import kotlinx.coroutines.flow.map

private const val HOW = "In Plex on the server, open Settings, then Remote Access: it should say \"Fully accessible outside your network\" (Enable Remote Access if it's off)."

@Composable
fun Waiting(modifier: Modifier = Modifier) = Box(modifier.fillMaxWidth().padding(24.dp), Alignment.Center) { CircularProgressIndicator(Modifier.size(28.dp), Colors.text2, 3.dp) }

/** The server, how it's reached, and the music library on it (viewPlex). */
@Composable
fun PlexPage(model: AppModel) = Paged(model, "Plex", icon = Icons.Plex) {
    var asked by remember { mutableIntStateOf(0) }
    var version by remember { mutableStateOf<String?>(null) }
    var failed by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(asked) {
        failed = null
        version = null
        try {
            version = model.io { model.parts.plex.version() }
        } catch (e: IOException) {
            failed = e.message.orEmpty()
        }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(pageEdges())) {
        if (version == null && failed == null) return@Column Waiting()
        val on = version != null
        val plex = model.parts.settings.plex
        val far = model.remoteOnly
        val again = { model.act { model.io { model.parts.plex.preferBest() }; asked++ } }
        if (!far) HomeNetwork(model, plex.serverVia == "relay") { model.refreshLibrary(asked = false); asked++ }
        Group("Server") {
            Panel(pad = true) {
                var change by rememberSaveable { mutableStateOf(false) }
                val name: @Composable () -> Unit = {
                    Column {
                        Words(plex.serverName.ifEmpty { "Plex" }, size = 20f, weight = 700)
                        FlowRow(Modifier.padding(top = 4.dp), Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                            if (on) Badge("Connected", tone = BadgeTone.OK) else Badge("Can't reach the server", tone = BadgeTone.BAD)
                            val where = when (plex.serverVia) { "relay" -> " • through Plex's relay"; "outside" -> if (far) " • remote address" else " • from outside your home network"; else -> "" }
                            Words(if (on) "${plex.base} • Plex $version$where" else failed.orEmpty().ifEmpty { plex.base }, color = Colors.text2)
                        }
                    }
                }
                val buttons: @Composable () -> Unit = {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Btn("Change server", kind = Kind.GHOST) { change = true }
                        Btn("Sign out", kind = Kind.GHOST_DANGER, onClick = model::signOut)
                    }
                }
                if (LocalNarrow.current) Column(verticalArrangement = Arrangement.spacedBy(10.dp)) { name(); buttons() }
                else Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) { Box(Modifier.weight(1f)) { name() }; buttons() }
                if (change || !on) Box(Modifier.padding(top = 14.dp)) { Servers(model) { change = false; asked++ } }
            }
        }
        Group("Connection", "Which of the server's addresses Plexora uses when more than one answers.") {
            Panel { Setting("Connect using", last = true) { Select("Connect using", listOf(Choice(false, "Automatic"), Choice(true, "Remote address only")), far) { v -> model.act { model.useRemoteOnly(v).join(); asked++ } } } }
            val note = when {
                !far -> "Automatic uses the home address at home and the remote one away. Remote address only uses Remote Access everywhere: it needs Remote Access on the server, and at home a router that lets devices reach its own public address."
                !on -> ""
                plex.serverVia == "outside" -> "Connected at the remote address."
                else -> "The remote address isn't answering from here, so Plexora is using ${if (plex.serverVia == "relay") "Plex's relay (songs play as MP3s)" else "the home address"} for now. $HOW"
            }
            if (note.isNotEmpty()) Words(note, Modifier.padding(top = 10.dp), color = Colors.text2)
            if (far && plex.serverVia != "outside") Btn("Try again", Modifier.padding(top = 8.dp), small = true) { again() }
        }
        if (on && plex.serverVia == "relay" && !far) Group("Why songs play as MP3") {
            Panel(pad = true) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Words("Plexora can't reach your server directly from this network, so it goes through Plex's relay. The relay is slower, and Plex won't send the original files through it, so songs play as Plex's MP3 conversion (320 kbps).")
                    Words("At home: Plexora switches to the server's home address by itself once it answers. If the server has another address, type it under Change server, for example http://192.168.1.20:32400.")
                    Words("Away from home: turn on Remote Access. $HOW Plexora can then reach the server directly and play the original files.")
                    Btn("Try again") { again() }
                }
            }
        }
        if (!on) return@Column
        val sections by model.load("sections/${plex.serverId}") { model.parts.plex.sections() }.collectAsState()
        SettingGroup("Music library", "Which Plex library holds your music. Its albums, artists and songs fill the Library pages.") {
            Setting("Plex library") {
                val all = (sections as? Load.Ready)?.value
                if (all == null) Words((sections as? Load.Failed)?.message ?: "Loading…", color = Colors.text2)
                else Select("Plex library", all.map { Choice(it.key, it.title) }, plex.sectionKey) { k ->
                    model.act {
                        val s = all.first { it.key == k }
                        model.io { model.parts.plex.useSection(s) }
                        model.setupChanged()
                        asked++
                        model.say("Using \"${s.title}\".")
                    }
                }
            }
            Setting("Maintenance", last = true) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Btn("Scan library now", icon = Icons.Sync) { model.act { model.io { model.parts.plex.scan() }; model.say("Plex is scanning your music library.") } }
                    Btn("Empty trash") { model.act { model.io { model.parts.plex.emptyTrash() }; model.say("Plex trash emptied.") } }
                    Btn("Find duplicate songs", icon = Icons.Cleanup) { model.open(Page.Duplicates) }
                    Btn("Read it again", kind = Kind.GHOST) { model.refreshLibrary() }
                }
            }
        }
        BareAlbums(model)
    }
}

/** Before Android asks for the home network, why (lanIntro in ui/js/03-player.js). */
@Composable
internal fun HomeNetworkAsk(model: AppModel) {
    val activity = LocalActivity.current
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (it) { if (model.setup == Setup.DONE) model.refreshLibrary(asked = false) }
        else model.say("Without local network access, Plexora reaches your server through Plex's relay and songs play as MP3s. You can allow it on the Plex page.")
    }
    LaunchedEffect(model.setup) { model.introduceHomeNetwork() }
    val player = model.homeNetworkFor ?: return
    val blocked = model.homeNetworkAsked && activity?.shouldShowRequestPermissionRationale(LOCAL_NETWORK) != true
    val close = { model.homeNetworkFor = null }
    Modal("Let Plexora reach your home network", close, wide = 480.dp, foot = {
        Btn("Not now", kind = Kind.GHOST, onClick = close)
        Btn(if (blocked) "Open settings" else "Continue", kind = Kind.PRIMARY) {
            close()
            if (blocked) activity?.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", activity.packageName, null)))
            else {
                model.homeNetworkAsked = true
                ask.launch(LOCAL_NETWORK)
            }
        }
    }) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Words("Android now asks before an app can reach devices on your home network" + if (player.isEmpty()) ", and your Plex server is one of them." else ", and $player is one of them. Plexora needs to reach it to play music there.")
            Words(if (player.isEmpty()) "Without it, Plexora can only reach the server through Plex's relay, which is slower and won't send the original files: songs play as Plex's MP3 conversion." else "Once that's allowed, pick it again.")
            Words(if (blocked) "Android won't ask again, so this opens Plexora's settings: Permissions → Nearby devices → Allow." else "Android asks next. It may call it \"Nearby devices\".", size = 12.5f, color = Colors.text2)
        }
    }
}

/** Android 17 keeps apps off the home network until it's allowed. */
@Composable
fun HomeNetwork(model: AppModel, relayed: Boolean, onAllowed: () -> Unit) {
    val activity = LocalActivity.current
    var allowed by remember { mutableStateOf(model.homeNetworkAllowed()) }
    var blocked by remember { mutableStateOf(false) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        allowed = it
        if (it) onAllowed() else blocked = activity?.shouldShowRequestPermissionRationale(LOCAL_NETWORK) != true
    }
    if (allowed) return
    Group("Home network access") {
        Panel(pad = true) {
            Words("Android is keeping Plexora off your home network, so it can't reach your Plex server at its home address${if (relayed) " and goes through Plex's relay instead, where songs play as MP3s" else ""}. Allow local network access (Android may call it \"Nearby devices\").")
            Btn(if (blocked) "Open settings" else "Allow", Modifier.padding(top = 12.dp), kind = Kind.PRIMARY) {
                if (blocked) activity?.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", activity.packageName, null))) else ask.launch(LOCAL_NETWORK)
            }
            if (blocked) Words("Android won't ask again. In the settings, open Permissions, then Nearby devices, and choose Allow.", Modifier.padding(top = 12.dp), 13f, color = Colors.text2)
        }
    }
}

/** The account's servers, and each one's addresses (loadServers). */
@Composable
fun Servers(model: AppModel, onUsed: () -> Unit) {
    val read = { model.parts.plex.servers() }
    val servers by model.load("servers", read = read).collectAsState()
    var busy by remember { mutableStateOf(false) }
    var address by rememberSaveable { mutableStateOf("") }
    fun use(name: String, f: () -> Unit) {
        busy = true
        model.act {
            try {
                model.io(f)
                model.say("Connected to ${name.ifEmpty { model.parts.settings.plex.serverName.ifEmpty { "Plex" } }}.")
                model.setupChanged()
                onUsed()
            } finally {
                busy = false
            }
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        when (val s = servers) {
            is Load.Loading -> Waiting()
            is Load.Failed -> Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                Words(s.message, Modifier.weight(1f), color = Colors.text2)
                Btn("Try again", small = true) { model.reload("servers", read) }
            }
            is Load.Ready -> {
                if (s.value.isEmpty()) Words("No servers found on your Plex account.", color = Colors.text2)
                for (x in s.value) OneServer(x, busy, { use(x.name) { model.parts.plex.useServer(x) } }) { c -> use(x.name) { model.parts.plex.useServer(x, c) } }
            }
        }
        if (busy) Waiting()
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Field(address, { address = it }, Modifier.weight(1f), "Or type an address: http://192.168.1.20:32400", "Server address")
            Btn("Connect", enabled = !busy && address.isNotBlank()) { use("") { model.parts.plex.useAddress(address) } }
        }
    }
}

@Composable
private fun OneServer(s: Server, busy: Boolean, best: () -> Unit, at: (com.plexora.core.Connection) -> Unit) = Column(Modifier.fillMaxWidth().ruled(false).padding(bottom = 12.dp), Arrangement.spacedBy(6.dp)) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Words(s.name, weight = 700)
        if (!s.owned) Badge("Shared")
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Btn("Use this server", kind = Kind.PRIMARY, small = true, enabled = !busy, onClick = best)
        for (c in s.connections) Btn("${if (c.local) "Local" else if (c.relay) "Relay" else "Remote"}: ${c.uri.replace(Regex("^https?://"), "").take(46)}", small = true, enabled = !busy) { at(c) }
    }
}

/** Albums Plex shows without a cover (loadMissingArt). */
@Composable
private fun BareAlbums(model: AppModel) = Group("Albums without artwork", "Albums Plex shows without a cover. Ask Plex to refresh them.") {
    val albums by model.albums.collectAsState()
    var found by remember { mutableStateOf<List<Album>?>(null) }
    var asked by remember { mutableStateOf(emptySet<String>()) }
    fun refresh(list: List<Album>, said: String = "") = model.act {
        for (a in list) {
            asked = asked + a.key
            model.io { model.parts.plex.refreshItem(a.key) }
        }
        if (said.isNotEmpty()) model.say(said)
    }
    Panel(pad = true) {
        Btn("Find albums without artwork", icon = Icons.Image) { found = (albums as? Load.Ready)?.value.orEmpty().filter { it.thumb.isEmpty() } }
        val list = found ?: return@Panel
        if (list.isEmpty()) return@Panel Words("Every album in Plex has artwork.", Modifier.padding(top = 12.dp), color = Colors.text2)
        Row(Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 8.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            Words("${count(list.size, "album")} without artwork", color = Colors.text2)
            Btn("Refresh all", small = true, enabled = !asked.containsAll(list.map { it.key })) { refresh(list, "Plex is refreshing those albums. If covers still don't appear, pick one with Change cover on the album's page.") }
        }
        Column(Modifier.heightIn(max = 340.dp).verticalScroll(rememberScrollState())) {
            for (a in list) Row(Modifier.fillMaxWidth().ruled(a === list.last()).padding(vertical = 8.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Words(a.title, weight = 700, lines = 1)
                    Words(a.artist + if (a.year > 0) " (${a.year})" else "", size = 13f, color = Colors.text2, lines = 1)
                }
                Btn(if (a.key in asked) "Asked" else "Refresh", small = true, enabled = a.key !in asked) { refresh(listOf(a)) }
            }
        }
    }
}
