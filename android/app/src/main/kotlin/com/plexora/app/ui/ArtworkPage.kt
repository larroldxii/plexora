package com.plexora.app.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.plexora.app.AppModel
import com.plexora.app.Load
import com.plexora.app.Page
import com.plexora.app.jpegOf
import com.plexora.core.ArtChoice
import com.plexora.core.ArtKind
import com.plexora.core.ArtSource
import java.io.IOException

/** Another cover or photo: one Plex has, one from this phone, or one found online. */
@Composable
fun ArtworkPageView(model: AppModel, page: Page.ArtworkPage) {
    val art = model.parts.artwork
    val context = LocalContext.current
    val read = { art.inPlex(page.key) }
    val inPlex by model.load("art/${page.key}", read = read).collectAsState()
    val own = listOf(page.artist, page.title).filter { it.isNotEmpty() }.joinToString(" ")
    var words by rememberSaveable { mutableStateOf(own) }
    /** What was looked for, and where. Nothing goes to these sites until one is tapped. */
    var asked by remember { mutableStateOf<Pair<ArtSource, String>?>(null) }
    val pickPhoto = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) model.changeArt(page) {
            val bytes = try {
                context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            } catch (e: SecurityException) {
                null
            } ?: throw IOException("That picture couldn't be read.")
            art.send(page.kind, page.key, jpegOf(bytes))
        }
    }
    fun use(c: ArtChoice) {
        if (!c.on) model.changeArt(page) { if (c.inPlex) art.use(page.kind, page.key, c) else art.send(page.kind, page.key, jpegOf(art.picture(c))) }
    }

    LazyVerticalGrid(
        GridCells.Adaptive(110.dp), Modifier.fillMaxSize(), contentPadding = PaddingValues(gap),
        horizontalArrangement = Arrangement.spacedBy(gap), verticalArrangement = Arrangement.spacedBy(gap),
    ) {
        fun wide(key: String, content: @Composable () -> Unit) = item(key, span = { GridItemSpan(maxLineSpan) }) { content() }
        wide("top") {
            Column {
                OneLine(page.title, bold = true)
                Text("The picture you tap shows in every Plex app.", color = Colors.text2)
                Button({ pickPhoto.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }, Modifier.padding(top = 10.dp), enabled = !model.changingArt) {
                    Icon(Icons.Image, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("From your photos")
                }
                if (model.changingArt) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 10.dp))
            }
        }
        when (val s = inPlex) {
            is Load.Ready -> if (s.value.isNotEmpty()) {
                wide("plex") { SectionTitle("In Plex") }
                items(s.value, key = { "plex/${it.id}" }) { Choice(it) { use(it) } }
            }
            else -> wide("plex") { Loaded(s, { model.reload("art/${page.key}", read) }) {} }
        }
        val sources = ArtSource.entries.filter { page.kind in it.kinds }
        if (sources.isEmpty()) return@LazyVerticalGrid
        wide("find") {
            Column {
                SectionTitle("Find one online")
                fun look(s: ArtSource) {
                    asked = s to words.trim()
                }
                OutlinedTextField(
                    words, { words = it }, Modifier.fillMaxWidth(), singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions(onSearch = { look(asked?.first ?: sources[0]) }),
                )
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(top = 8.dp), Arrangement.spacedBy(8.dp)) {
                    for (s in sources) FilterChip(asked?.first == s, { look(s) }, { Text(s.title) })
                }
            }
        }
        asked?.let { (source, q) -> item("found", span = { GridItemSpan(maxLineSpan) }) { Found(model, page, source, q, if (q == own) page else null, ::use) } }
    }
}

@Composable
private fun Found(model: AppModel, page: Page.ArtworkPage, source: ArtSource, q: String, exact: Page.ArtworkPage?, use: (ArtChoice) -> Unit) {
    val read = { model.parts.artwork.search(page.kind, source, q, exact?.artist.orEmpty(), exact?.title.orEmpty()) }
    val key = "art/${page.key}/${source.name}/$q"
    val found by model.load(key, read = read).collectAsState()
    Loaded(found, { model.reload(key, read) }) { list ->
        if (list.isEmpty()) Empty("${source.title} has nothing like that. Try fewer words.")
        Column(verticalArrangement = Arrangement.spacedBy(gap)) {
            for (row in list.chunked(3)) Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                for (c in row) Column(Modifier.weight(1f)) { Choice(c) { use(c) } }
                repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun Choice(c: ArtChoice, onClick: () -> Unit) = Column(
    Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClickLabel = "Use this picture", onClick = onClick),
) {
    CoverImage(c.thumb, 400, Modifier.fillMaxWidth().aspectRatio(1f).border(3.dp, if (c.on) Colors.accent else Color.Transparent, RoundedCornerShape(8.dp)), placeholder = Icons.Image)
    OneLine(if (c.on) "In use" else c.name.ifEmpty { c.from }, Modifier.padding(top = 4.dp), bold = c.on, small = true)
    if (c.about.isNotEmpty()) OneLine(c.about, color = Colors.text2, small = true)
}
