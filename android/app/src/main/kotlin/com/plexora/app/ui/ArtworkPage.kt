package com.plexora.app.ui

import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.Offset
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.plexora.app.AppModel
import com.plexora.app.ArtOf
import com.plexora.app.Cover
import com.plexora.app.Load
import com.plexora.app.jpegOf
import com.plexora.core.Album
import com.plexora.core.ArtChoice
import com.plexora.core.ArtKind
import com.plexora.core.ArtSource
import com.plexora.core.Look
import java.io.IOException
import kotlinx.coroutines.launch

/** The picture picked to take the place of the one there is: from Plex or a site, or the person's own ([own], with where it is on the phone). */
private class NewArt(val choice: ArtChoice?, val own: Uri? = null, val from: String)

/** Another cover or photo: one Plex has, one from this phone, or one found online. Tapped, it shows big at the top; Use this picture makes it Plex's (artPicker in ui/js/11-album.js). */
@Composable
fun ArtPicker(model: AppModel, of: ArtOf, onClose: () -> Unit) {
    val art = model.parts.artwork
    val context = LocalContext.current
    val person = of.kind == ArtKind.ARTIST
    val read = { art.inPlex(of.key) }
    val inPlex by model.load("art/${of.key}", read = read).collectAsState()
    val start = listOf(of.artist, of.title).filter { it.isNotEmpty() }.joinToString(" ")
    var words by rememberSaveable { mutableStateOf(start) }
    var asked by rememberSaveable { mutableStateOf(start) }
    var picked by remember { mutableStateOf<NewArt?>(null) }
    val keyboard = LocalFocusManager.current
    val scroll = rememberScrollState()
    val scope = rememberCoroutineScope()
    val pickPhoto = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri -> if (uri != null) picked = NewArt(null, uri, "Your own picture") }
    fun use(p: NewArt) = model.changeArt(of) {
        val c = p.choice
        if (c?.inPlex == true) art.use(of.kind, of.key, c)
        else if (c != null) art.send(of.kind, of.key, jpegOf(art.picture(c)))
        else {
            val bytes = try {
                context.contentResolver.openInputStream(p.own!!)?.use { it.readBytes() }
            } catch (e: SecurityException) {
                null
            } ?: throw IOException("That image couldn't be read. Try a JPEG or PNG.")
            art.send(of.kind, of.key, jpegOf(bytes))
        }
    }
    fun pick(c: ArtChoice) {
        picked = if (c.on) null else NewArt(c, from = "From ${when (c.from) { "Added by you" -> "your own pictures"; "From your files" -> "your files"; else -> c.from }}")
        scope.launch { scroll.animateScrollTo(0) }
    }
    val there = (inPlex as? Load.Ready)?.value
    Modal(if (person) "Change photo" else "Change cover", onClose, wide = 860.dp, scrolls = false, foot = {
        Words("Changes it in Plex, for every Plex app.", Modifier.weight(1f), 13f, color = Colors.text2)
        Btn("Cancel", kind = Kind.GHOST, onClick = onClose)
        Btn(if (model.changingArt) "Saving…" else "Use this picture", kind = Kind.PRIMARY, enabled = picked != null && !model.changingArt) { picked?.let(::use) }
    }) {
        Column(Modifier.verticalScroll(scroll)) {
            Row(Modifier.padding(bottom = 16.dp), Arrangement.spacedBy(if (LocalNarrow.current) 14.dp else 18.dp), Alignment.CenterVertically) {
                val shape = if (person) CircleShape else RoundedCornerShape(14.dp)
                Box(Modifier.size(if (LocalNarrow.current) 120.dp else 168.dp).clip(shape).background(Colors.raised), Alignment.Center) {
                    Icon(if (person) Icons.Artist else Icons.Album, null, Modifier.size(44.dp), Colors.text3)
                    val shown = picked?.choice?.thumb ?: there?.find { it.on }?.thumb
                    val own = picked?.own
                    if (own != null) AsyncImage(own, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                    else if (shown != null) AsyncImage(Cover(shown, 600), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                }
                Column(Modifier.weight(1f), Arrangement.spacedBy(4.dp)) {
                    Words(of.title, size = 19f, weight = 700, line = 1.3f, lines = 1)
                    Words(picked?.from ?: "Now", size = 14f, color = Colors.text2)
                    Btn("From this phone", Modifier.padding(top = 8.dp), Icons.Image, small = true) { pickPhoto.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
                }
            }
            val sources = ArtSource.entries.filter { of.kind in it.kinds }
            if (sources.isNotEmpty()) PillBox(words, { words = it }, "Look for pictures of", Modifier.fillMaxWidth()) {
                keyboard.clearFocus()
                asked = words.trim()
            }
            when (val s = inPlex) {
                is Load.Ready -> if (s.value.isNotEmpty()) Found("In Plex", s.value, picked?.choice, ::pick)
                is Load.Failed -> Words(s.message, Modifier.padding(top = 16.dp), color = Colors.text2)
                is Load.Loading -> {}
            }
            if (sources.isEmpty() || asked.isEmpty()) return@Column
            val same = asked == start
            val all = sources.map { s -> s to model.load("art/${of.key}/${s.name}/$asked") { art.search(of.kind, s, asked, if (same) of.artist else "", if (same) of.title else "") }.collectAsState().value }
            for ((s, found) in all) (found as? Load.Ready)?.value?.takeIf { it.isNotEmpty() }?.let { Found(s.title, it, picked?.choice, ::pick) }
            if (all.any { it.second is Load.Loading }) Row(Modifier.padding(top = 20.dp, bottom = 4.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
                Turning()
                Words("Looking for pictures…", color = Colors.text2)
            } else if (all.none { (it.second as? Load.Ready)?.value?.isNotEmpty() == true }) {
                val failed = all.filter { it.second is Load.Failed }.map { it.first.title }
                Words(if (failed.isEmpty()) "No pictures found. Try other words." else "Couldn't reach ${failed.joinToString(" or ")}. Check the connection and search again.", Modifier.padding(top = 20.dp, bottom = 6.dp), color = Colors.text2)
            }
        }
    }
}

/** The pictures of one place (.ap-grid): three to a row on a phone. */
@Composable
private fun Found(title: String, list: List<ArtChoice>, picked: ArtChoice?, pick: (ArtChoice) -> Unit) {
    Words(title, Modifier.padding(top = 20.dp, bottom = 10.dp), 15f, 700)
    BoxWithConstraints {
        val n = if (LocalNarrow.current) 3 else ((maxWidth + 12.dp) / 136.dp).toInt().coerceAtLeast(3)
        Column(verticalArrangement = Arrangement.spacedBy(if (LocalNarrow.current) 12.dp else 14.dp)) {
            for (row in list.chunked(n)) Row(horizontalArrangement = Arrangement.spacedBy(if (LocalNarrow.current) 10.dp else 12.dp)) {
                for (c in row) Column(Modifier.weight(1f).clickable(remember { MutableInteractionSource() }, null, onClickLabel = "Pick this picture") { pick(c) }) {
                    val ring = if (c == picked) Colors.text else Color.Transparent
                    Box(Modifier.padding(bottom = 6.dp).drawBehind {
                        // (around it, 2 dp off)
                        val out = 3.5.dp.toPx()
                        drawRoundRect(ring, Offset(-out, -out), Size(size.width + out * 2, size.height + out * 2), CornerRadius(13.5.dp.toPx()), Stroke(3.dp.toPx()))
                    }) {
                        CoverImage(c.thumb, 400, Modifier.fillMaxWidth().aspectRatio(1f), 10.dp, Icons.Image)
                        if (c.on) Box(Modifier.align(Alignment.BottomEnd).padding(6.dp).size(24.dp).background(Color.White, CircleShape), Alignment.Center) { Icon(Icons.Check, null, Modifier.size(15.dp), Color(0xFF111111)) }
                    }
                    Words(c.name.ifEmpty { c.from }, size = 12.5f, weight = 500, lines = 1, line = 1.4f)
                    val about = if (c.on) "In use now" else c.about
                    if (about.isNotEmpty()) Words(about, size = 12f, weight = 500, color = Colors.text2, lines = 1, line = 1.4f)
                }
                repeat(n - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}
