package com.plexora.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventTimeoutCancellationException
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.plexora.app.AppModel
import com.plexora.core.Track

/** Held and let go: the song's menu. Held and dragged: it's taken along, to be dropped on the small player, or it's moved in its list by a [mover]. */
internal fun Modifier.held(model: AppModel, t: Track, mover: Pair<RowMover, Any>? = null, menu: () -> Unit): Modifier = composed {
    val open by rememberUpdatedState(menu)
    val song by rememberUpdatedState(t)
    val moving by rememberUpdatedState(mover)
    val haptic = LocalHapticFeedback.current
    val place = androidx.compose.runtime.remember { arrayOfNulls<LayoutCoordinates>(1) }
    semantics { onLongClick("More") { open(); true } }.onGloballyPositioned { place[0] = it }.pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            // (moved or let go before it's held: a tap, or the list being scrolled)
            val held = try {
                withTimeout(viewConfiguration.longPressTimeoutMillis) {
                    while (true) {
                        val e = awaitPointerEvent(PointerEventPass.Final)
                        val c = e.changes.find { it.id == down.id } ?: break
                        if (!c.pressed || c.previousPressed && c.isConsumed || (c.position - down.position).getDistance() > viewConfiguration.touchSlop) break
                    }
                    false
                }
            } catch (e: PointerEventTimeoutCancellationException) {
                true
            }
            if (!held) return@awaitEachGesture
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            var moved = false
            val list = moving
            list?.first?.start(list.second)
            try {
                while (true) {
                    val e = awaitPointerEvent(PointerEventPass.Initial)
                    val c = e.changes.find { it.id == down.id } ?: break
                    c.consume()
                    if (!c.pressed) {
                        if (!moved) open() else if (list == null) model.drop()
                        break
                    }
                    if ((c.position - down.position).getDistance() > viewConfiguration.touchSlop) moved = true
                    if (moved && list != null) list.first.drag((c.position - c.previousPosition).y)
                    else if (moved) model.dragged = song to (place[0]?.takeIf { it.isAttached }?.positionInRoot() ?: Offset.Zero) + c.position
                }
            } finally {
                model.dragged = null
                list?.first?.end()
            }
        }
    }
}

/** The song under the finger, and where it can go. */
@Composable
internal fun Dragged(model: AppModel, t: Track, at: Offset) {
    val density = LocalDensity.current
    model.dropPlace?.let { r ->
        val hot = r.inflate(24f).contains(at)
        with(density) {
            Row(
                Modifier.offset { IntOffset(r.left.toInt(), r.top.toInt()) }.size(r.width.toDp(), r.height.toDp()).background(if (hot) Colors.accent else Colors.active),
                Arrangement.Center, Alignment.CenterVertically,
            ) {
                val color = if (hot) Colors.onAccent else Colors.text
                Icon(Icons.Queue, null, tint = color)
                Text("Drop here to play next", Modifier.padding(start = 10.dp), color = color, fontWeight = FontWeight.SemiBold)
            }
        }
    }
    Box(Modifier.offset { IntOffset((at.x - 40.dp.toPx()).toInt(), (at.y - 76.dp.toPx()).toInt()) }.clip(RoundedCornerShape(12.dp)).background(Colors.raised).widthIn(max = 240.dp).padding(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            CoverImage(t.thumb, 200, Modifier.size(40.dp), 6.dp)
            OneLine(t.title, Modifier.padding(horizontal = 10.dp), bold = true, small = true)
        }
    }
}
