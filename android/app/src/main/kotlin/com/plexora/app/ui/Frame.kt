package com.plexora.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.map

/** How the frame is laid out (ui/styles.css: .app, .glass, .nav-bar, .rail). */
internal class FramePlan(
    /** The page goes on under the bars. */
    val glass: Boolean,
    /** The bars along the bottom float, and the page goes on round them. */
    val floats: Boolean,
    /** The menu's width, 0 when it's in a drawer, and that of the list beside the page. */
    val side: Dp,
    val rail: Dp,
    /** Android's bar along the bottom. */
    val foot: Dp,
)

/**
 * The menu, the list beside the page, and the page with its bars. [LocalBars] tells the page what
 * the bars over it take.
 */
@Composable
internal fun Frame(
    plan: FramePlan,
    side: @Composable () -> Unit,
    rail: @Composable () -> Unit,
    dock: @Composable () -> Unit,
    bar: @Composable () -> Unit,
    /** Something going on, over the player. */
    activity: @Composable () -> Unit = {},
    page: @Composable () -> Unit,
) = SubcomposeLayout(Modifier) { c ->
    val w = c.maxWidth
    val h = c.maxHeight
    val sideW = plan.side.roundToPx()
    val railW = plan.rail.roundToPx()
    val x = sideW + railW
    val pageW = (w - x).coerceAtLeast(0)
    val foot = plan.foot.roundToPx()
    val edge = 12.dp.roundToPx()
    val barP = subcompose("bar", bar).map { it.measure(Constraints(maxWidth = (pageW - 2 * edge).coerceAtLeast(0), maxHeight = h)) }
    val barH = barP.maxOfOrNull { it.height } ?: 0
    val barW = barP.maxOfOrNull { it.width } ?: 0
    val dockW = if (plan.floats) (if (barW > 0) barW else pageW).coerceIn(minOf(280.dp.roundToPx(), pageW - 2 * edge), pageW - 2 * edge) else w
    val dockP = subcompose("dock", dock).map { it.measure(Constraints(minWidth = dockW, maxWidth = dockW, maxHeight = h)) }
    val dockH = dockP.maxOfOrNull { it.height } ?: 0
    val nowP = subcompose("activity", activity).map { it.measure(Constraints.fixedWidth((pageW - 36.dp.roundToPx()).coerceAtLeast(0))) }
    val nowH = nowP.maxOfOrNull { it.height } ?: 0
    val below = if (plan.glass || plan.floats) 0 else dockH + if (nowH > 0) nowH + 12.dp.roundToPx() else 0
    val pageH = (h - below).coerceAtLeast(0)
    // What floats: the bar 12 off the bottom, the player 8 above it, and the page ends 16 above that (28 is its own).
    val covered = when {
        plan.floats -> foot + (if (barH > 0) barH + 12.dp.roundToPx() else 0) + (if (dockH > 0) dockH + 8.dp.roundToPx() else 0) + 4.dp.roundToPx()
        plan.glass -> maxOf(dockH, foot)
        else -> if (dockH == 0) foot else 0
    }
    val bars = PaddingValues(bottom = covered.toDp())
    val pageP = subcompose("page") { CompositionLocalProvider(LocalBars provides bars) { Box { page() } } }.map { it.measure(Constraints.fixed(pageW, pageH)) }
    val sideP = if (sideW > 0) subcompose("side") { CompositionLocalProvider(LocalBars provides PaddingValues(bottom = if (plan.glass) dockH.toDp() else 0.dp), side) }
        .map { it.measure(Constraints.fixed(sideW, if (plan.glass) h else h - dockH)) } else emptyList()
    val railP = if (railW > 0) subcompose("rail", rail).map { it.measure(Constraints.fixed(railW, if (plan.glass || plan.floats) h else h - dockH)) } else emptyList()
    layout(w, h) {
        pageP.forEach { it.place(x, 0) }
        railP.forEach { it.place(sideW, 0) }
        sideP.forEach { it.place(0, 0) }
        val barY = h - foot - 12.dp.roundToPx() - barH
        dockP.forEach { it.place(if (plan.floats) x + (pageW - it.width) / 2 else 0, if (plan.floats) (if (barH > 0) barY - 8.dp.roundToPx() else h - foot - 12.dp.roundToPx()) - it.height else h - it.height) }
        barP.forEach { it.place(x + (pageW - it.width) / 2, barY) }
        val over = if (plan.floats) h - covered else h - maxOf(dockH, foot)
        nowP.forEach { it.place(x + 18.dp.roundToPx(), over - 12.dp.roundToPx() - nowH) }
    }
}
