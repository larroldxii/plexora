package com.plexora.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider

/**
 * A window over the page (modal() in ui/js/01-base.js): its name with ×, what's in it, and buttons along its [foot].
 * [aside]: at the foot of a phone's screen, or in a corner of a wide one, with the page clear behind it, to see what it changes.
 */
@Composable
fun Modal(
    title: String,
    onClose: () -> Unit,
    wide: Dp = 720.dp,
    aside: Boolean = false,
    foot: (@Composable RowScope.() -> Unit)? = null,
    /** Without it, [content] scrolls by itself. */
    scrolls: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) = Dialog(onClose, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
    val window = (LocalView.current.parent as? DialogWindowProvider)?.window
    SideEffect { window?.setDimAmount(if (aside) 0f else 0.67f) }
    val screen = LocalConfiguration.current
    val narrow = screen.screenWidthDp <= 760
    val shape = RoundedCornerShape(14.dp)
    CompositionLocalProvider(LocalNarrow provides narrow, LocalTight provides true) {
        Box(
            Modifier.fillMaxSize().clickable(remember { MutableInteractionSource() }, null, onClickLabel = "Close", onClick = onClose).safeDrawingPadding().imePadding()
                .padding(if (narrow && aside) 8.dp else if (aside) 20.dp else 10.dp),
            if (!aside) Alignment.Center else if (narrow) Alignment.BottomCenter else Alignment.TopEnd,
        ) {
            Column(
                Modifier.widthIn(max = if (aside && !narrow) 400.dp else wide).fillMaxWidth().heightIn(max = (screen.screenHeightDp * if (aside && narrow) 0.64f else 0.86f).dp).clip(shape).background(Colors.modal).border(1.dp, Colors.line2, shape)
                    .clickable(remember { MutableInteractionSource() }, null) {},
            ) {
                Inked(Colors.text) {
                    Row(Modifier.padding(start = 20.dp, end = 12.dp, top = 11.dp, bottom = 11.dp), verticalAlignment = Alignment.CenterVertically) {
                        Words(title, Modifier.weight(1f), 18f, 700, line = 1.3f)
                        IconBtn(Icons.Close, "Close", size = 32.dp, of = 18.dp, onClick = onClose)
                    }
                    Column(Modifier.weight(1f, false).then(if (scrolls) Modifier.verticalScroll(rememberScrollState()) else Modifier).padding(start = 20.dp, end = 20.dp, top = 4.dp, bottom = if (aside) 8.dp else 16.dp), content = content)
                    if (foot != null) Column {
                        Box(Modifier.fillMaxWidth().ruled(false))
                        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 14.dp), Arrangement.spacedBy(8.dp, Alignment.End), Alignment.CenterVertically, foot)
                    }
                }
            }
        }
    }
}
