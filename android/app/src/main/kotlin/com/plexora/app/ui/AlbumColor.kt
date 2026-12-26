package com.plexora.app.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.plexora.app.AppModel
import com.plexora.core.Track
import com.plexora.core.albumColorKey

/** Gives the album that's playing a colour of its own in the full-screen player, which shows behind this. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun AlbumColorSheet(model: AppModel, t: Track, onClose: () -> Unit) {
    val now = model.albumColors[t.albumColorKey]
    val palette = coverPalette(LocalContext.current, t.thumb).map { "#%06x".format(it.rgb) }
    var any by remember { mutableStateOf(false) }
    fun use(c: String?) = model.keepAlbumColors(if (c == null) model.albumColors - t.albumColorKey else model.albumColors + (t.albumColorKey to c))
    ModalBottomSheet(onClose, containerColor = Colors.raised, contentColor = Colors.text, scrimColor = Color.Transparent) {
        Column(Modifier.padding(horizontal = 20.dp).navigationBarsPadding().padding(bottom = 16.dp)) {
            OneLine("Colour behind this album", bold = true)
            OneLine(listOf(t.album.ifEmpty { t.title }, t.artist).filter { it.isNotEmpty() }.joinToString(" • "), color = Colors.text2, small = true)
            FlowRow(Modifier.padding(vertical = 10.dp)) {
                palette.forEachIndexed { i, c -> Swatch(c, "Colour ${i + 1} from the cover", c == now) { use(c) } }
                Swatch("#000000", "Black", now == "black") { use("black") }
                if (now != null && now != "black" && now !in palette) Swatch(now, "Your own colour", true) {}
            }
            Row {
                TextButton({ any = true }) { Text("Any colour") }
                TextButton({ use(null) }, enabled = now != null) { Text("The usual colour") }
            }
        }
    }
    if (any) ColorDialog("Colour behind this album", now?.takeIf { it != "black" } ?: palette.firstOrNull() ?: "#2f6fed", { any = false }) { use(it) }
}
