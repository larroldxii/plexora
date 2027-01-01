package com.plexora.app.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import com.plexora.app.AppModel
import com.plexora.app.Setup
import com.plexora.app.openLink
import com.plexora.core.Album
import com.plexora.core.Download
import com.plexora.core.Library
import com.plexora.core.Release
import com.plexora.core.Server
import com.plexora.core.with
import java.io.IOException
import kotlinx.coroutines.delay

/** Before there's a library to show: signing in, then the server and its music library. */
@Composable
fun SetupScreen(model: AppModel) = BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding(), contentAlignment = Alignment.Center) {
    CompositionLocalProvider(LocalNarrow provides (maxWidth <= 760.dp), LocalTight provides true) {
        Column(Modifier.widthIn(max = 560.dp).verticalScroll(rememberScrollState()).padding(horizontal = pageSide, vertical = 28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            when (model.setup) {
                Setup.SIGN_IN -> SignIn(model)
                Setup.SERVER -> PickServer(model)
                else -> PickLibrary(model)
            }
        }
    }
}

@Composable
internal fun Head(icon: ImageVector, title: String, text: String) {
    Box(Modifier.size(64.dp).clip(RoundedCornerShape(14.dp)).background(Colors.raised), Alignment.Center) { Icon(icon, null, Modifier.size(28.dp), Colors.text2) }
    Words(title, Modifier.padding(top = 16.dp, bottom = 6.dp), 22f, 700, line = 1.33f, align = TextAlign.Center)
    Words(text, Modifier.widthIn(max = 480.dp).padding(bottom = 20.dp), color = Colors.text2, align = TextAlign.Center)
}

@Composable
private fun SignIn(model: AppModel) {
    val context = LocalContext.current
    // (kept while the browser is on top and Android closes this page)
    var pin by rememberSaveable { mutableStateOf<Long?>(null) }
    Head(Icons.Plex, "Connect Plex", "Sign in with your Plex account to play your music. Your browser opens to approve it; then come back here.")
    Btn("Sign in with Plex", kind = Kind.PRIMARY, large = true) {
        model.act {
            val p = model.io { model.parts.plex.startPin() }
            pin = p.id
            try {
                context.startActivity(Intent(Intent.ACTION_VIEW, p.url.toUri()))
            } catch (e: ActivityNotFoundException) {
                model.say("There's no browser on this device to sign in with.")
            }
        }
    }
    val id = pin
    if (id == null) return Manual(model)
    Row(Modifier.padding(top = 20.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
        Turning()
        Words("Waiting for you to approve it in the browser", color = Colors.text2)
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

/** By the server's address and a token, without Plex's sign-in page. */
@Composable
private fun Manual(model: AppModel) {
    var url by rememberSaveable { mutableStateOf("") }
    var token by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    Column(Modifier.padding(top = 40.dp).fillMaxWidth()) {
        SettingGroup("Connect manually") {
            Setting("Server address") { Field(url, { url = it }, Modifier.fillMaxWidth(), "http://192.168.1.20:32400", "Server address") }
            Setting("Token", last = true) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Field(token, { token = it }, Modifier.weight(1f), "X-Plex-Token", "Token", secret = true)
                    Btn("Connect", enabled = !busy && url.isNotBlank() && token.isNotBlank()) {
                        busy = true
                        model.act {
                            try {
                                model.io { model.parts.plex.useAddress(url, token) }
                                model.say("Connected to Plex.")
                                model.setupChanged()
                            } finally {
                                busy = false
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PickServer(model: AppModel) {
    Head(Icons.Plex, "Pick your server", "Plexora finds the best way to reach it, at home and away.")
    Panel(pad = true) { Servers(model) {} }
    Row(Modifier.padding(top = 14.dp), Arrangement.spacedBy(8.dp)) {
        if (model.parts.settings.plex.sectionKey.isNotEmpty()) Btn("Cancel", kind = Kind.GHOST, onClick = model::setupChanged)
        Btn("Sign in with another account", kind = Kind.GHOST, onClick = model::signOut)
    }
}

@Composable
private fun PickLibrary(model: AppModel) {
    val read = { model.parts.plex.sections() }
    val key = "sections/${model.parts.settings.plex.serverId}"
    val sections by model.load(key, read = read).collectAsState()
    Head(Icons.Library, "Pick your music library", "On ${model.parts.settings.plex.serverName.ifEmpty { "your server" }}.")
    Loaded(sections, { model.reload(key, read) }) { list ->
        if (list.isEmpty()) Words("This server has no music library.", color = Colors.text2)
        else Panel {
            for (s in list) Row(
                Modifier.fillMaxWidth().ruled(s === list.last()).clickable {
                    model.act {
                        model.io { model.parts.plex.useSection(s) }
                        model.setupChanged()
                    }
                }.padding(vertical = 15.dp),
                Arrangement.spacedBy(16.dp), Alignment.CenterVertically,
            ) {
                Icon(Icons.Album, null, Modifier.size(20.dp), Colors.text2)
                Words(s.title, Modifier.weight(1f), 15.5f, 600)
                Icon(Icons.Right, null, Modifier.size(16.dp), Colors.text3)
            }
        }
    }
    Btn("Use another server", Modifier.padding(top = 14.dp), kind = Kind.GHOST) { model.setUpAgain(Setup.SERVER) }
}

/** A newer version, with its download. */
@Composable
internal fun UpdateRow(model: AppModel, r: Release) {
    val context = LocalContext.current
    Row(Modifier.fillMaxWidth().padding(bottom = 14.dp).clip(RoundedCornerShape(12.dp)).background(Colors.surface).padding(16.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
        Icon(Icons.Download, null, Modifier.size(22.dp), Colors.accentText)
        Column(Modifier.weight(1f)) {
            Words("Plexora ${r.version} is out", size = 15.5f, weight = 600)
            if (r.notes.isNotEmpty()) Words(r.notes, Modifier.padding(top = 2.dp), 13f, color = Colors.text2, lines = 6)
        }
        if (r.checkable) {
            val at = model.updateAt
            Btn(if (at != null) "Downloading $at%" else if (model.updateHere) "Install" else "Update", kind = Kind.PRIMARY, small = true, enabled = at == null) { model.installUpdate(r) }
        } else Btn("Download", kind = Kind.PRIMARY, small = true) {
            // (GitHub doesn't say what the file should be, so Plexora couldn't check it)
            if (openLink(context, r.download.ifEmpty { r.page })) model.say("Once it has downloaded, open it to install the update. Your settings are kept.")
            else model.say("There's no browser to download it with.")
        }
    }
}
