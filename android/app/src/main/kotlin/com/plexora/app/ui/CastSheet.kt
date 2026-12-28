package com.plexora.app.ui

import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.plexora.app.AppModel
import com.plexora.app.LOCAL_NETWORK
import com.plexora.app.Load
import com.plexora.core.CastTarget
import com.plexora.core.Look
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.map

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
    fun hint(t: CastTarget) = listOf(
        t.product, when { t.id == on?.id -> "Playing now"; state.connecting == t.id -> "Connecting…"; t.uris.isEmpty() -> "Can't be reached from here"; !t.online -> "May be off"; else -> "" },
    ).filter { it.isNotEmpty() }.joinToString(" · ")
    fun name(t: CastTarget) = t.name.ifEmpty { t.product.ifEmpty { "Plex player" } }
    fun icon(t: CastTarget) = if (t.isSpeaker && !t.screen || t.product == "Plexamp") Icons.Speaker else Icons.Cast
    fun play(t: CastTarget) = if (t.uris.isEmpty()) model.say("Plex doesn't know where ${t.name} is. Is it on, and signed in to your Plex account?") else if (t.isSpeaker && !model.homeNetworkAllowed()) model.homeNetworkFor = t.name.ifEmpty { "your speaker" } else model.player.castTo(t)
    val home = if (on != null) "Bring the music back here (or hold the cast button)" else ""
    val look = model.look
    // (in a layout of its own, as the other menus have)
    val layout = if (look.popCast == "same") look.popLayout else look.popCast
    if (layout != "list") return Menu(
        "Play on", "",
        listOf(MenuItem(if (on == null) Icons.Check else Icons.Phone, "This phone", about = home, mark = true) { model.player.castHome() }) + list.map { t -> MenuItem(if (t.id == on?.id) Icons.Check else icon(t), name(t), about = hint(t), stays = true, mark = true) { play(t) } } +
            MenuLine + MenuItem(Icons.Sync, if (busy) "Looking…" else "Look again", stays = true) { again++ },
        onClose, own = layout, top = on?.let { { Volume(model, it) } },
    )
    Sheet("Play on", onClose, foot = {
        Btn("Look again", kind = Kind.GHOST, enabled = !busy) { again++ }
        Btn("Done", kind = Kind.PRIMARY, onClick = onClose)
    }) {
        item { Target(Icons.Phone, "This phone", home, on == null, false, true) { model.player.castHome() } }
        items(list, key = { it.id }) { t -> Target(icon(t), name(t), hint(t), t.id == on?.id, state.connecting == t.id, t.uris.isNotEmpty()) { play(t) } }
        if (busy) item {
            Row(note, Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
                Turning()
                Words("Looking for your Plex players…", size = 12.5f, color = Colors.text2)
            }
        }
        (found as? Load.Failed)?.let { f -> item { Words("Couldn't ask Plex for your players. ${f.message}", note, 12.5f, color = Colors.red) } }
        if (!busy && list.none { it.isSpeaker }) item {
            if (allowed) Words("Chromecasts and speakers such as a Google Nest or a WiiM show up while this phone is on the same home network.", note, 12.5f, color = Colors.text2)
            else Row(note, Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
                Words("Android hasn't let Plexora reach your home network, so Chromecasts and speakers such as a Google Nest or a WiiM can't be found.", Modifier.weight(1f), 12.5f, color = Colors.text2)
                Btn("Allow it", small = true) { ask.launch(LOCAL_NETWORK) }
            }
        }
        if (!busy && found is Load.Ready && list.isEmpty()) item {
            Words("No other Plex players found. Plexamp, Plexora on a computer (Settings → Remote control) and Plex apps on TVs show up here while they're on and signed in to your Plex account.", note, 12.5f, color = Colors.text2)
        }
        if (on != null) item { Volume(model, on) }
    }
}

private val note = Modifier.padding(start = 14.dp, end = 14.dp, top = 10.dp, bottom = 4.dp)

/** Something the music can play on (.cast-row). */
@Composable
private fun Target(icon: ImageVector, name: String, about: String, on: Boolean, busy: Boolean, there: Boolean, onClick: () -> Unit) = Row(
    Modifier.padding(bottom = 4.dp).fillMaxWidth().heightIn(min = 58.dp).alpha(if (there) 1f else 0.55f).clip(RoundedCornerShape(10.dp)).background(if (on) Colors.accent.copy(alpha = 0.2f) else Color.Transparent).clickable(onClick = onClick).semantics { selected = on }.padding(horizontal = 14.dp, vertical = 10.dp),
    Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
) {
    Icon(icon, null, Modifier.size(24.dp), if (on) Colors.accentText else Colors.text2)
    Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) {
        Words(name, weight = 600, lines = 1)
        if (about.isNotEmpty()) Words(about, size = 12.5f, color = Colors.text3)
    }
    if (busy) Turning() else if (on) Icon(Icons.Check, "Playing there", Modifier.size(20.dp), Colors.accentText)
}

@Composable
private fun Volume(model: AppModel, on: CastTarget) {
    val out = model.player.out
    var at by remember(on.id) { mutableFloatStateOf(out.deviceVolume / 100f) }
    var touched by remember { mutableIntStateOf(0) }
    LaunchedEffect(on.id, touched) {
        // (while it's dragged, a little after each step rather than at once)
        if (touched > 0) {
            delay(120)
            model.player.volume((at * 100).toInt())
            delay(1500)
        }
        while (true) {
            at = model.player.out.deviceVolume / 100f
            delay(500)
        }
    }
    Row(Modifier.padding(start = 14.dp, end = 14.dp, top = 14.dp, bottom = 4.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        Icon(Icons.Volume, null, Modifier.size(22.dp), Colors.text2)
        Slide(at, 0f..1f, "Volume on ${on.name}", Modifier.weight(1f)) {
            touched++
            at = it
        }
    }
}
