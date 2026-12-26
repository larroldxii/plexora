package com.plexora.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.plexora.app.AppModel
import com.plexora.app.Copying
import com.plexora.app.openLink
import com.plexora.core.Copied

private const val DASHBOARD = "https://developer.spotify.com/dashboard"

/** Connecting to Spotify, which takes a developer app of the user's own. */
@Composable
fun SpotifyPage(model: AppModel) = Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(22.dp), Arrangement.spacedBy(16.dp)) {
    val context = LocalContext.current
    if (model.spotify.connected) {
        Text("Connected${model.spotify.userName.let { if (it.isEmpty()) "" else " as $it" }}", fontWeight = FontWeight.Bold)
        Text("To copy a playlist to your Spotify, open it here in Plexora and choose Copy to Spotify in its menu. Sharing a song also goes straight to its page on Spotify now.", color = Colors.text2)
        FilledTonalButton({ model.disconnectSpotify() }) { Text("Disconnect") }
        return@Column
    }
    var id by rememberSaveable { mutableStateOf(model.spotify.clientId) }
    val redirect = model.parts.spotify.redirect
    Text("Copy your playlists to Spotify", fontWeight = FontWeight.Bold)
    Text("Spotify only lets apps add playlists through a developer app that you own. Making one is free, takes a few minutes and is done once. The account that owns it needs Spotify Premium.", color = Colors.text2)
    Step(1, "Open Spotify's developer dashboard and sign in with the account you listen with. Choose Create app, or open the one you have.")
    FilledTonalButton({ if (!openLink(context, DASHBOARD)) model.say("There's no browser on this device.") }) { Text("Open the dashboard") }
    Step(2, "Give it any name and description. Under Redirect URIs, add exactly this address:")
    Text(redirect, fontWeight = FontWeight.SemiBold)
    FilledTonalButton({
        context.getSystemService(Context.CLIPBOARD_SERVICE).let { (it as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Redirect URI", redirect)) }
        model.say("Copied")
    }) { Text("Copy the address") }
    Step(3, "If it asks which APIs you'll use, choose Web API. Accept the terms and save.")
    Step(4, "Copy the Client ID from the app's settings, and paste it here:")
    OutlinedTextField(id, { id = it }, Modifier.fillMaxWidth(), label = { Text("Client ID") }, singleLine = true)
    if (model.connecting) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            CircularProgressIndicator()
            Text("Waiting for you to allow it in the browser", Modifier.weight(1f), color = Colors.text2)
            TextButton(model::stopConnecting) { Text("Cancel") }
        }
    } else {
        Text("Your browser then asks you to allow Plexora. Come back here once it says you're connected.", color = Colors.text2)
        Button({
            model.connectSpotify(id) {
                if (!openLink(context, it)) {
                    model.stopConnecting()
                    model.say("There's no browser on this device.")
                }
            }
        }, enabled = id.isNotBlank()) { Text("Connect") }
    }
}

@Composable
private fun Step(n: Int, text: String) = Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
    Text("$n", color = Colors.accentText, fontWeight = FontWeight.Bold)
    Text(text)
}

@Composable
fun CopyingDialog(c: Copying, onStop: () -> Unit) = AlertDialog(
    {},
    title = { Text("Copying to Spotify") },
    text = {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(if (c.done < c.total) "Finding the songs of ${c.title}: ${c.done} of ${c.total}" else "Making the playlist")
            LinearProgressIndicator({ c.done.toFloat() / c.total.coerceAtLeast(1) }, Modifier.fillMaxWidth())
        }
    },
    confirmButton = { TextButton(onStop, enabled = c.done < c.total) { Text("Stop") } },
)

@Composable
fun CopiedDialog(model: AppModel, c: Copied) {
    val context = LocalContext.current
    val close = { model.copied = null }
    AlertDialog(
        close,
        title = { Text("Copied to Spotify") },
        text = {
            LazyColumn(Modifier.heightIn(max = 420.dp)) {
                item {
                    Text("${c.added} of ${count(c.added + c.missing.size, "song")} from ${c.name} are in a new private playlist on your Spotify.")
                    if (c.missing.isNotEmpty()) Text(
                        "${count(c.missing.size, "song")} couldn't be found there. Edits, remixes and uploads often aren't on streaming services.",
                        Modifier.padding(vertical = 12.dp), color = Colors.text2,
                    )
                }
                items(c.missing) { OneLine("${it.title} • ${it.artist}", Modifier.padding(vertical = 4.dp), small = true) }
            }
        },
        confirmButton = { if (c.url.isNotEmpty()) TextButton({ close(); if (!openLink(context, c.url)) model.say("There's no app to open it with.") }) { Text("Open in Spotify") } },
        dismissButton = { TextButton(close) { Text("Close") } },
    )
}

/** Something that went wrong and takes more than a line to explain. */
@Composable
fun Problem(text: String, onClose: () -> Unit) = AlertDialog(
    onClose,
    title = { Text("That didn't work") },
    text = { Text(text, Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) },
    confirmButton = { TextButton(onClose) { Text("Close") } },
)
