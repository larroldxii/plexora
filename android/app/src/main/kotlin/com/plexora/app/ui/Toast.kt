package com.plexora.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.plexora.app.AppModel
import com.plexora.app.Message
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest

/** What the app has to say for a moment (.toast). A new one takes the place of the last: waiting its turn, an Undo would come too late. */
@Composable
internal fun Toasts(model: AppModel, modifier: Modifier) {
    var now by remember { mutableStateOf<Message?>(null) }
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        model.messages.collectLatest {
            now = it
            shown = true
            delay(if (it.button.isNotEmpty()) 8000 else 4500)
            shown = false
        }
    }
    AnimatedVisibility(shown, modifier, enter = fadeIn() + scaleIn(initialScale = 0.97f), exit = fadeOut()) {
        val m = now ?: return@AnimatedVisibility
        val shape = RoundedCornerShape(8.dp)
        val edge = Colors.accent
        Row(
            Modifier.widthIn(max = 440.dp).clip(shape).background(Colors.raised).border(1.dp, Colors.line2, shape).drawBehind { drawRect(edge, size = Size(4.dp.toPx(), size.height)) }
                .clickable(onClickLabel = "Close") { shown = false }.semantics { liveRegion = LiveRegionMode.Polite }.padding(start = 18.dp, end = 14.dp, top = 10.dp, bottom = 10.dp),
            Arrangement.spacedBy(6.dp), Alignment.CenterVertically,
        ) {
            Words(m.text, Modifier.weight(1f, false))
            if (m.button.isNotEmpty()) Words(m.button, Modifier.clip(RoundedCornerShape(6.dp)).clickable { shown = false; m.run() }.padding(8.dp), weight = 600, color = Colors.accentHi, lines = 1)
        }
    }
}
