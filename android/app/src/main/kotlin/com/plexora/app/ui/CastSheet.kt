package com.plexora.app.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.plexora.app.AppModel
import com.plexora.app.LOCAL_NETWORK
import com.plexora.app.Load
import com.plexora.core.CastTarget
import kotlinx.coroutines.delay

private const val TARGETS = "cast/targets"

/** What the music plays on: this phone, a Plex player or a speaker. */
@Composable
fun CastSheet(model: AppModel, onClose: () -> Unit) {
    val state by model.player.state.collectAsState()
    val read = { model.parts.casting.targets() }
    val found by model.load(TARGETS, read = read).collectAsState()
    var looking by remember { mutableStateOf(false) }
    var allowed by remember { mutableStateOf(model.homeNetworkAllowed()) }
    var again by remember { mutableStateOf(0) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        allowed = it
        if (it) again++ else model.say("Android didn't ask. Allow \"Nearby devices\" for Plexora in the phone's settings.")
    }
    LaunchedEffect(again) {
        if (again == 0) model.refreshAfter(1, TARGETS, read)
        else {
            looking = true
            model.reload(TARGETS, read)?.join()
            looking = false
        }
    }
    val on = state.cast
    val list = (found as? Load.Ready)?.value.orEmpty().let { l -> if (on == null || l.any { it.id == on.id }) l else listOf(on) + l }
    val busy = looking || found is Load.Loading
    Sheet(onClose) {
        item { SectionTitle("Play on", Modifier.padding(horizontal = 20.dp)) }
        item {
            ItemRow(
                "This phone", if (on != null) "Bring the music back here" else "", rowPadding, lead = { Icon(Icons.Phone, null) },
                trail = { if (on == null) Icon(Icons.Check, "Playing here", tint = Colors.accentText) },
            ) { model.player.castHome() }
        }
        items(list, key = { it.id }) { t ->
            val here = t.id == on?.id
            val hint = when {
                here -> "Playing now"
                state.connecting == t.id -> "Connecting…"
                t.uris.isEmpty() -> "Can't be reached from here"
                !t.online -> "May be off"
                else -> ""
            }
            ItemRow(
                t.name.ifEmpty { t.product }, listOf(t.product, hint).filter { it.isNotEmpty() }.joinToString(" • "), rowPadding,
                lead = { Icon(if (t.isSpeaker || t.product == "Plexamp") Icons.Speaker else Icons.Cast, null, tint = if (t.uris.isEmpty()) Colors.text3 else Colors.text) },
                trail = {
                    if (state.connecting == t.id) CircularProgressIndicator(Modifier.size(20.dp))
                    else if (here) Icon(Icons.Check, "Playing there", tint = Colors.accentText)
                },
            ) {
                if (t.uris.isEmpty()) model.say("Plex doesn't know where ${t.name} is. Is it on, and signed in to your Plex account?") else model.player.castTo(t)
            }
        }
        if (on != null) item { Volume(model, on) }
        if (busy) item {
            Row(rowPadding.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                Text("Looking for players and speakers…", Modifier.padding(start = 12.dp), color = Colors.text2)
            }
        } else item { ItemRow("Look again", "", rowPadding, lead = { Icon(Icons.Sync, null) }) { again++ } }
        (found as? Load.Failed)?.let { f -> item { Text(f.message, rowPadding.padding(12.dp), color = Colors.text2) } }
        if (!allowed) item {
            ItemRow("Allow the home network", "Android hasn't let Plexora reach it, so speakers such as a WiiM can't be found", rowPadding, lead = { Icon(Icons.Globe, null) }, lines = 3) { ask.launch(LOCAL_NETWORK) }
        } else if (!busy && list.none { it.isSpeaker }) item {
            Text(
                "Speakers such as a WiiM show up while this phone is on the same home network. Plexamp, Plexora on a computer and Plex apps on TVs show up while they're on and signed in to your Plex account.",
                Modifier.padding(horizontal = 20.dp, vertical = 12.dp), color = Colors.text3, style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

@Composable
private fun Volume(model: AppModel, on: CastTarget) {
    val out = model.player.out
    var at by remember(on.id) { mutableFloatStateOf(out.deviceVolume / 100f) }
    var dragging by remember { mutableStateOf(false) }
    LaunchedEffect(on.id, dragging) {
        while (!dragging) {
            at = model.player.out.deviceVolume / 100f
            delay(500)
        }
        // (while it's dragged, a few times a second rather than at each step)
        while (true) {
            model.player.volume((at * 100).toInt())
            delay(250)
        }
    }
    Row(Modifier.padding(horizontal = 24.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Volume, null, Modifier.padding(end = 14.dp))
        Slider(
            at, { dragging = true; at = it },
            Modifier.semantics { contentDescription = "Volume on ${on.name}" },
            onValueChangeFinished = { model.player.volume((at * 100).toInt()); dragging = false },
        )
    }
}
