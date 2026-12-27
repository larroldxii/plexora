package com.plexora.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.plexora.app.AppModel
import com.plexora.app.Copying
import com.plexora.app.openLink
import com.plexora.core.Copied

private const val DASHBOARD = "https://developer.spotify.com/dashboard"

/** Connecting to Spotify, which takes a developer app of the user's own (spotifySetup). */
@Composable
fun SpotifySetup(model: AppModel) {
    val context = LocalContext.current
    var id by rememberSaveable { mutableStateOf(model.spotify.clientId) }
    val redirect = model.parts.spotify.redirect
    val close = {
        model.stopConnecting()
        model.spotifySetup = null
    }
    Modal("Connect to Spotify", close, foot = {
        if (model.connecting) {
            Row(Modifier.weight(1f), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(18.dp), Colors.text2, 2.dp)
                Words("Waiting for you to allow it in the browser", size = 13f, color = Colors.text2)
            }
            Btn("Cancel", kind = Kind.GHOST, onClick = model::stopConnecting)
        } else {
            Btn("Cancel", kind = Kind.GHOST, onClick = close)
            Btn("Connect", kind = Kind.PRIMARY) {
                if (!Regex("[0-9a-fA-F]{32}").matches(id.trim())) return@Btn model.say("That doesn't look like a Client ID. It's 32 letters and numbers, on your app's Settings page at Spotify.")
                model.connectSpotify(id.trim()) {
                    if (!openLink(context, it)) {
                        model.stopConnecting()
                        model.say("There's no browser on this device.")
                    }
                }
            }
        }
    }) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Words("Spotify only lets apps add playlists through a developer app that you own. Setting one up is free, takes a few minutes and is done once. The account that owns it needs Spotify Premium.", color = Colors.text2)
            Step(1) {
                Words("Open the Spotify developer dashboard and sign in with the Spotify account you listen with (the one with Premium). Choose Create app, or open the app you already have there.")
                Btn("Open the dashboard", icon = Icons.Globe, small = true) { if (!openLink(context, DASHBOARD)) model.say("There's no browser on this device.") }
            }
            Step(2) {
                Words("Give it any name and description. Under Redirect URIs, add exactly this address:")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Words(redirect, Modifier.weight(1f, false).clip(RoundedCornerShape(6.dp)).background(Colors.raised).padding(horizontal = 8.dp, vertical = 4.dp), 13f, 600)
                    Btn("Copy", kind = Kind.GHOST, small = true) {
                        (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Redirect URI", redirect))
                        model.say("Copied.")
                    }
                }
            }
            Step(3) { Words("If it asks which APIs you'll use, choose Web API. Accept the terms and save.") }
            Step(4) { Words("In the app's Settings, copy the Client ID and paste it here:") }
            Field(id, { id = it }, Modifier.fillMaxWidth(), "Client ID")
            Words(
                "Then choose Connect. Your browser asks you to allow Plexora on your Spotify account: approve it with the same account that owns the developer app (or one added under the app's User Management), and come back here.",
                size = 13f, color = Colors.text2,
            )
        }
    }
}

@Composable
private fun Step(n: Int, content: @Composable () -> Unit) = Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    Words("$n.", Modifier.width(20.dp))
    Column(Modifier.weight(1f), Arrangement.spacedBy(8.dp)) { content() }
}

/** How far something has come (.bar). */
@Composable
fun Meter(at: Float, modifier: Modifier = Modifier) = Box(modifier.fillMaxWidth().height(6.dp).clip(CircleShape).background(Colors.track)) { Box(Modifier.fillMaxWidth(at.coerceIn(0f, 1f)).fillMaxHeight().background(Colors.accent, CircleShape)) }

@Composable
fun CopyingDialog(c: Copying, onStop: () -> Unit) = Modal("Copying to Spotify", {}, wide = 480.dp, foot = { Btn("Stop", enabled = c.done < c.total, onClick = onStop) }) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Words(if (c.done < c.total) "Finding the songs of ${c.title}: ${c.done} of ${c.total}" else "Making the playlist")
        Meter(c.done.toFloat() / c.total.coerceAtLeast(1))
    }
}

@Composable
fun CopiedDialog(model: AppModel, c: Copied) {
    val context = LocalContext.current
    val close = { model.copied = null }
    Modal("Copied to Spotify", close, scrolls = false, foot = {
        Btn("Close", kind = Kind.GHOST, onClick = close)
        if (c.url.isNotEmpty()) Btn("Open in Spotify", kind = Kind.PRIMARY) { close(); if (!openLink(context, c.url)) model.say("There's no app to open it with.") }
    }) {
        LazyColumn(Modifier.heightIn(max = 420.dp)) {
            item {
                Words("${"%,d".format(c.added)} of ${count(c.added + c.missing.size, "song")} from \"${c.name}\" are in a new private playlist on your Spotify.")
                if (c.missing.isNotEmpty()) Words("${count(c.missing.size, "song")} couldn't be found on Spotify. Edits, remixes and uploads often aren't on streaming services.", Modifier.padding(vertical = 12.dp), color = Colors.text2)
            }
            items(c.missing) {
                Row(Modifier.fillMaxWidth().ruled(it === c.missing.last()).padding(vertical = 8.dp), Arrangement.spacedBy(8.dp)) {
                    Words(it.title, Modifier.weight(1f, false), 13f, 700, lines = 1)
                    Words(it.artist, Modifier.weight(1f, false), 13f, color = Colors.text2, lines = 1)
                }
            }
        }
    }
}

/** Something that went wrong and takes more than a line to explain. */
@Composable
fun Problem(text: String, onClose: () -> Unit) = Modal("That didn't work", onClose, foot = { Btn("Close", kind = Kind.PRIMARY, onClick = onClose) }) { Words(text) }
