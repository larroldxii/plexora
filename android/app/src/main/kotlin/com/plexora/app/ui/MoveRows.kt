package com.plexora.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.flow.collectLatest

/**
 * Moves the rows of a list by their handles: a row dragged over another takes its place, and the
 * list scrolls when it's held near an end. [move] gets both rows' keys and says whether it moved it.
 */
class RowMover internal constructor(private val list: LazyListState, private val move: (Any, Any) -> Boolean, private val done: (Any) -> Unit) {
    internal var row by mutableStateOf<Any?>(null)
        private set
    internal var shift by mutableFloatStateOf(0f)
        private set
    val busy: Boolean get() = row != null

    /** The layout the last move was made in. */
    private var movedIn: LazyListLayoutInfo? = null

    internal fun start(key: Any) {
        row = key
        shift = 0f
    }

    internal fun end() {
        val key = row ?: return
        row = null
        done(key)
    }

    internal fun drag(by: Float) {
        shift += by
        // (after a move, the rows' places are the old ones until they're laid out again)
        if (list.layoutInfo === movedIn) return
        val rows = list.layoutInfo.visibleItemsInfo
        val me = rows.find { it.key == row } ?: return
        val middle = me.offset + shift + me.size / 2
        val over = rows.find { it.key != row && middle >= it.offset && middle < it.offset + it.size } ?: return
        // (the list would follow its first row to wherever it's moved)
        val top = list.firstVisibleItemIndex
        val offset = list.firstVisibleItemScrollOffset
        if (!move(me.key, over.key)) return
        movedIn = list.layoutInfo
        shift += if (over.index > me.index) (me.offset - (over.offset + over.size - me.size)) else (me.offset - over.offset)
        if (me.index == top || over.index == top) list.requestScrollToItem(top, offset)
    }

    /** How far to scroll this frame, for a row held near the top or bottom. */
    private fun pull(): Float {
        val info = list.layoutInfo
        val me = info.visibleItemsInfo.find { it.key == row } ?: return 0f
        val above = info.viewportStartOffset + me.size - (me.offset + shift)
        val below = me.offset + shift + me.size - (info.viewportEndOffset - me.size)
        return if (above > 0) -(above / 8).coerceAtMost(30f) else if (below > 0) (below / 8).coerceAtMost(30f) else 0f
    }

    internal suspend fun scroll() = snapshotFlow { pull() != 0f }.collectLatest { held ->
        while (held) {
            withFrameNanos {}
            val by = list.scrollBy(pull())
            if (by == 0f) break // (that's its end)
            drag(by)
        }
    }
}

@Composable
fun rememberRowMover(list: LazyListState, onDone: (Any) -> Unit = {}, onMove: (Any, Any) -> Boolean): RowMover {
    val move by rememberUpdatedState(onMove)
    val done by rememberUpdatedState(onDone)
    val mover = remember(list) { RowMover(list, { a, b -> move(a, b) }, { done(it) }) }
    LaunchedEffect(mover.busy) { if (mover.busy) mover.scroll() }
    return mover
}

/** The row with this key, lifted while it's moved. */
@Composable
fun Modifier.moving(mover: RowMover, key: Any): Modifier {
    val mine = mover.row == key
    return zIndex(if (mine) 1f else 0f)
        .graphicsLayer { translationY = if (mine) mover.shift else 0f }
        .clip(RoundedCornerShape(8.dp))
        .background(if (mine) Colors.active else Color.Transparent)
}

@Composable
fun MoveHandle(mover: RowMover, key: Any, name: String) = Icon(
    Icons.Menu, "Drag to move $name",
    Modifier.size(44.dp).padding(11.dp).pointerInput(key) {
        detectDragGestures({ mover.start(key) }, mover::end, mover::end) { change, by ->
            change.consume()
            mover.drag(by.y)
        }
    },
    tint = Color.White.copy(alpha = 0.6f),
)
