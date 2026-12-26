package com.plexora.app.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import com.plexora.app.AppModel
import com.plexora.app.BuildConfig
import com.plexora.app.Page
import com.plexora.app.Setup
import com.plexora.app.openLink
import com.plexora.core.Release
import kotlinx.coroutines.delay
import java.io.IOException

@Composable
fun SetupScreen(model: AppModel) = Box(Modifier.fillMaxSize().safeDrawingPadding(), contentAlignment = Alignment.Center) {
    Column(
        Modifier.widthIn(max = 480.dp).verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        when (model.setup) {
            Setup.SIGN_IN -> SignIn(model)
            Setup.SERVER -> PickServer(model)
            else -> PickLibrary(model)
        }
    }
}

@Composable
private fun Title(title: String, text: String) {
    Text(title, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
    Text(text, color = Colors.text2)
}

@Composable
private fun SignIn(model: AppModel) {
    val context = LocalContext.current
    // (kept while the browser is on top and Android closes this page)
    var pin by rememberSaveable { mutableStateOf<Long?>(null) }
    Title("Welcome to Plexora", "Sign in with your Plex account to play your music. Your browser opens to approve it; then come back here.")
    Button({
        model.act {
            val p = model.io { model.parts.plex.startPin() }
            pin = p.id
            try {
                context.startActivity(Intent(Intent.ACTION_VIEW, p.url.toUri()))
            } catch (e: ActivityNotFoundException) {
                model.say("There's no browser on this device to sign in with.")
            }
        }
    }) { Text("Sign in with Plex") }
    val id = pin ?: return
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        CircularProgressIndicator()
        Text("Waiting for you to approve it in the browser", color = Colors.text2)
    }
    LaunchedEffect(id) {
        // Plex's codes last 30 minutes.
        repeat(900) {
            delay(2000)
            val done = try {
                model.io { model.parts.plex.checkPin(id) }
            } catch (e: IOException) {
                false // offline for a moment, say
            }
            if (done) {
                model.setupChanged()
                return@LaunchedEffect
            }
        }
        pin = null
    }
}

@Composable
private fun PickServer(model: AppModel) {
    val read = { model.parts.plex.servers() }
    val servers by model.load("servers", read = read).collectAsState()
    var busy by remember { mutableStateOf(false) }
    var address by rememberSaveable { mutableStateOf("") }
    fun use(f: () -> Unit) {
        busy = true
        model.act {
            try {
                model.io(f)
                model.setupChanged()
            } finally {
                busy = false
            }
        }
    }
    Title("Pick your server", "Plexora finds the best way to reach it, at home and away.")
    if (busy) {
        CircularProgressIndicator()
        return
    }
    Loaded(servers, { model.reload("servers", read) }) { list ->
        Column {
            if (list.isEmpty()) Empty("Your Plex account has no servers. Type yours in below.")
            for (s in list) ItemRow(s.name, if (s.owned) "Your server" else "Shared with you", lead = { Icon(Icons.Plex, null) }) { use { model.parts.plex.useServer(s) } }
        }
    }
    OutlinedTextField(address, { address = it }, Modifier.fillMaxWidth(), label = { Text("Or type its address") }, placeholder = { Text("192.168.1.20:32400") }, singleLine = true)
    if (address.isNotBlank()) Button({ use { model.parts.plex.useAddress(address) } }) { Text("Connect") }
    if (model.parts.settings.plex.sectionKey.isNotEmpty()) TextButton(model::setupChanged) { Text("Cancel") }
    TextButton(model::signOut) { Text("Sign in with another account") }
}

@Composable
private fun PickLibrary(model: AppModel) {
    val read = { model.parts.plex.sections() }
    val key = "sections/${model.parts.settings.plex.serverId}"
    val sections by model.load(key, read = read).collectAsState()
    Title("Pick your music library", "On ${model.parts.settings.plex.serverName.ifEmpty { "your server" }}.")
    Loaded(sections, { model.reload(key, read) }) { list ->
        Column {
            if (list.isEmpty()) Empty("This server has no music library.")
            for (s in list) ItemRow(s.title, "", lead = { Icon(Icons.Album, null) }) {
                model.act {
                    model.io { model.parts.plex.useSection(s) }
                    model.setupChanged()
                }
            }
        }
    }
    TextButton({ model.setUpAgain(Setup.SERVER) }) { Text("Use another server") }
}

@Composable
fun SettingsPage(model: AppModel) {
    val plex = model.parts.settings.plex
    var online by remember { mutableStateOf(model.parts.settings.lyricsOnline) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(14.dp)) {
        SectionTitle("Plex")
        val via = when (plex.serverVia) {
            "home" -> "On your home network"
            "outside" -> "From outside your home"
            "relay" -> "Through Plex's relay, which is slower and converts songs to MP3"
            else -> ""
        }
        ItemRow(plex.serverName.ifEmpty { "Your server" }, via, lead = { Icon(Icons.Plex, null) }) { model.setUpAgain(Setup.SERVER) }
        ItemRow(plex.sectionTitle.ifEmpty { "Music library" }, "Tap to pick another library", lead = { Icon(Icons.Album, null) }) { model.setUpAgain(Setup.LIBRARY) }
        ItemRow("Refresh the library", "Reads it from Plex again", lead = { Icon(Icons.Repeat, null) }) { model.refreshLibrary() }
        ItemRow(
            "Remote address only", "Never uses the home network's address, for a network that blocks it. It needs Remote Access on in Plex.",
            trail = { Switch(model.remoteOnly, { model.useRemoteOnly(it) }) }, lines = 3,
        ) { model.useRemoteOnly(!model.remoteOnly) }
        ItemRow("Sign out of Plex", "", lead = { Icon(Icons.Close, null) }) { model.signOut() }
        SectionTitle("Look")
        ItemRow("Customize", "Colours, the player's buttons, Home, the bar and more", lead = { Icon(Icons.Palette, null) }) { model.open(Page.Customize()) }
        SectionTitle("Playback")
        ItemRow("Sound", "Fades, volume levelling, streaming quality and the equalizer", lead = { Icon(Icons.Tracks, null) }) { model.open(Page.Sound) }
        RemoteSettings(model)
        SectionTitle("Lyrics")
        fun set(on: Boolean) {
            online = on
            model.act { model.io { model.parts.settings.setLyricsOnline(on) } }
        }
        ItemRow("Look on LRCLIB", "When Plex has no lyrics in time with the song. It's sent the title, artist, album and length.", lines = 3, trail = { Switch(online, ::set) }) { set(!online) }
        SectionTitle("Other services")
        ItemRow(
            "Spotify", if (model.spotify.connected) listOf("Connected", model.spotify.userName).filter { it.isNotEmpty() }.joinToString(" as ") else "To copy your playlists there",
            lead = { Icon(Icons.Globe, null) },
        ) { model.open(Page.Spotify) }
        KeepingSettings(model)
        SectionTitle("Updates")
        if (model.updating) {
            var auto by remember { mutableStateOf(model.parts.updates.auto) }
            fun look(on: Boolean) {
                auto = on
                model.act { model.io { model.parts.updates.auto = on } }
            }
            val new = model.update
            if (new != null) UpdateRow(model, new)
            else ItemRow("Look for a new version", "This is ${BuildConfig.VERSION_NAME}", lead = { Icon(Icons.Repeat, null) }) { model.lookForUpdateNow() }
            ItemRow("Look once a day", "Asks GitHub, where Plexora is published", trail = { Switch(auto, ::look) }) { look(!auto) }
            ItemRow("What's new", "In this version", lead = { Icon(Icons.Sparkle, null) }) { model.showNews() }
        } else {
            Text("This is a test version, so it doesn't look for new ones. It starts to when it replaces the Plexora you use now.", Modifier.padding(8.dp), color = Colors.text2)
        }
        SectionTitle("About")
        Text("Plexora Kotlin ${BuildConfig.VERSION_NAME}", Modifier.padding(8.dp), color = Colors.text2)
    }
}

/** Being found and controlled by Plexamp and other Plex apps. */
@Composable
private fun RemoteSettings(model: AppModel) {
    val context = LocalContext.current
    val remote = model.parts.controlled.remote
    var name by remember { mutableStateOf(model.parts.plex.deviceName) }
    var naming by remember { mutableStateOf(false) }
    var on by remember(model.addingPlayer) { mutableStateOf(remote.setUp) }
    var problem by remember { mutableStateOf(remote.problem) }
    LaunchedEffect(on) {
        while (on) {
            problem = remote.problem
            delay(1000)
        }
    }
    SectionTitle("Remote control")
    val about = when {
        model.addingPlayer -> "Waiting for you to approve it on Plex's page"
        on && problem.isNotEmpty() -> problem
        on -> "It shows in the cast list of Plexamp on your other devices, while Plexora is open or playing"
        else -> "Let Plexamp and other Plex apps play music on this phone. Plex asks you to approve it."
    }
    fun set(to: Boolean) {
        if (to) model.addPlayer { url -> if (!openLink(context, url)) model.say("There's no browser to approve it with.") } else {
            on = false
            model.removePlayer()
        }
    }
    ItemRow("Control this phone from others", about, lines = 3, trail = { Switch(on || model.addingPlayer, ::set) }) { set(!(on || model.addingPlayer)) }
    ItemRow("This phone's name", name, lead = { Icon(Icons.Edit, null) }) { naming = true }
    if (naming) NameDialog("What other devices call this phone", name, "Save", { naming = false }) { new ->
        model.act {
            model.io { model.parts.settings.update { it.copy(deviceName = new.trim()) } }
            name = model.parts.plex.deviceName
        }
    }
}

/** A newer version, with its download. */
@Composable
internal fun UpdateRow(model: AppModel, r: Release) {
    val context = LocalContext.current
    ItemRow("Plexora ${r.version} is out", "Tap to download it. ${r.notes}".trim(), lead = { Icon(Icons.Download, null, tint = Colors.accentText) }, lines = 6) {
        if (openLink(context, r.download.ifEmpty { r.page })) model.say("Once it has downloaded, open it to install the update. Your settings are kept.")
        else model.say("There's no browser to download it with.")
    }
}
