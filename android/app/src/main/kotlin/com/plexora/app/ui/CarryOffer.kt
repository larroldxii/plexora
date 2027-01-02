package com.plexora.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.plexora.app.AppModel
import com.plexora.core.LeftOff
import com.plexora.core.Track

/** Another device was played on since this one: to go on with that here (carryShow in ui/js/13-settings.js). It stays until it's answered or something plays. */
@Composable
internal fun CarryOffer(model: AppModel, o: LeftOff, t: Track) {
    val q = o.queue ?: return
    val shape = RoundedCornerShape(14.dp)
    val left = q.songs.size - q.index - 1
    val now = o.playing && System.currentTimeMillis() / 1000 - o.at < 90
    Row(
        Modifier.widthIn(max = 440.dp).fillMaxWidth().shadow(14.dp, shape).background(Colors.raised, shape).border(1.dp, Colors.line2, shape)
            // (taps beside its buttons aren't for the page under it)
            .pointerInput(Unit) {}.semantics { liveRegion = LiveRegionMode.Polite }.padding(14.dp),
        Arrangement.spacedBy(14.dp),
    ) {
        CoverImage(t.thumb, 300, Modifier.size(92.dp))
        Column(Modifier.weight(1f)) {
            Words(if (now) "Playing on ${o.from}. Carry on here?" else "Carry on from ${o.from}?", size = 13f, color = Colors.text2)
            Words(t.title, weight = 600, lines = 1)
            Words(t.artist, size = 13f, color = Colors.text2, lines = 1)
            Words("At ${time(q.positionMs)}" + if (left > 0) ", then ${"%,d".format(left)} more song${if (left == 1) "" else "s"}" else "", size = 13f, color = Colors.text3, lines = 1)
            Row(Modifier.padding(top = 9.dp), Arrangement.spacedBy(8.dp)) {
                Btn("Carry on", icon = Icons.Play, kind = Kind.PRIMARY, small = true, onClick = model::takeCarry)
                Btn("Not now", kind = Kind.GHOST, small = true, onClick = model::noCarry)
            }
        }
    }
}
