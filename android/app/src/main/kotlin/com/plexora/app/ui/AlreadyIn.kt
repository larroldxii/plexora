package com.plexora.app.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import com.plexora.app.AppModel
import com.plexora.app.AlreadyThere
import kotlinx.coroutines.delay

private const val STAYS = 4000L

private val dim = Color.White.copy(alpha = 0.76f)

/** The song is in that playlist already, so it isn't added: this says so, and goes by itself or with a tap (npAlreadyIn). As a small notice, see [AlreadyNote]. */
@Composable
fun AlreadyIn(model: AppModel, x: AlreadyThere, onClose: () -> Unit) {
    val kind = model.look.popDup
    if (kind == "note") return
    LaunchedEffect(x) {
        delay(STAYS)
        onClose()
    }
    val cover = coverColor(LocalContext.current, x.thumb)
    val song = listOf(x.title, x.artist).filter { it.isNotEmpty() }.joinToString(" · ")
    Dialog(onClose, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        SideEffect {
            window?.setWindowAnimations(0)
            window?.setDimAmount(0.34f)
        }
        val sheet = kind == "sheet"
        val shape = if (sheet) RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp) else RoundedCornerShape(if (kind == "card") 28.dp else 24.dp)
        val up = remember { Animatable(if (sheet) 1f else 0f) }
        LaunchedEffect(Unit) { up.animateTo(0f, tween(240)) }
        val close = Modifier.clickable(remember { MutableInteractionSource() }, null, onClickLabel = "Close", onClick = onClose)
        Box(Modifier.fillMaxSize().then(close), if (sheet) Alignment.BottomCenter else Alignment.Center) {
            Box(
                Modifier.graphicsLayer { translationY = size.height * up.value }.padding(horizontal = if (sheet) 0.dp else if (kind == "card") 20.dp else 14.dp).widthIn(max = when (kind) { "card" -> 330.dp; "sheet" -> 560.dp; else -> 420.dp }).fillMaxWidth()
                    .shadow(20.dp, shape).clip(shape).then(popGlass(model.look.popDupLook, cover)).border(1.dp, Color.White.copy(alpha = 0.17f), shape).semantics { liveRegion = LiveRegionMode.Polite },
            ) {
                when (kind) {
                    "plain" -> Column(Modifier.padding(horizontal = 22.dp, vertical = 24.dp)) {
                        Words("Already in this playlist", size = 19f, weight = 700, color = Color.White, line = 1.3f)
                        Words("\"${x.title}\" is already in ${x.playlist}.", Modifier.padding(top = 10.dp), color = Color.White)
                    }
                    "sheet" -> {
                        Box(Modifier.align(Alignment.TopCenter).padding(top = 12.dp).size(38.dp, 4.dp).background(Color.White.copy(alpha = 0.4f), CircleShape))
                        Row(Modifier.navigationBarsPadding().padding(start = 22.dp, end = 22.dp, top = 34.dp, bottom = 28.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
                            CoverImage(x.thumb, 200, Modifier.size(64.dp), 12.dp, Icons.Tracks)
                            Column {
                                Words("This song is already in ${x.playlist}", size = 19f, weight = 700, color = Color.White, line = 1.3f)
                                Words(song, Modifier.padding(top = 4.dp), color = dim, line = 1.4f)
                            }
                        }
                    }
                    else -> Column(Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        CoverImage(x.thumb, 400, Modifier.padding(top = 4.dp, bottom = 18.dp).size(136.dp), 16.dp, Icons.Tracks)
                        Words("Already in ${x.playlist}", size = 19f, weight = 700, color = Color.White, line = 1.3f, align = TextAlign.Center)
                        Words(song, Modifier.padding(top = 4.dp), color = dim, line = 1.4f, align = TextAlign.Center)
                    }
                }
            }
        }
    }
}

/** The same as a small notice over the page. */
@Composable
fun AlreadyNote(model: AppModel, x: AlreadyThere, modifier: Modifier, onClose: () -> Unit) {
    if (model.look.popDup != "note") return
    LaunchedEffect(x) {
        delay(STAYS)
        onClose()
    }
    val up = remember(x) { Animatable(1f) }
    LaunchedEffect(x) { up.animateTo(0f, tween(220)) }
    val shape = RoundedCornerShape(18.dp)
    Row(
        modifier.offset(y = 40.dp * up.value).graphicsLayer { alpha = 1 - up.value }.padding(horizontal = 12.dp).widthIn(max = 440.dp).fillMaxWidth().shadow(14.dp, shape).clip(shape)
            .then(popGlass(model.look.popDupLook, coverColor(LocalContext.current, x.thumb))).border(1.dp, Color.White.copy(alpha = 0.17f), shape).clickable(onClickLabel = "Close", onClick = onClose).semantics { liveRegion = LiveRegionMode.Polite }.padding(12.dp),
        Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
    ) {
        CoverImage(x.thumb, 200, Modifier.size(44.dp), 9.dp, Icons.Tracks)
        Column(Modifier.weight(1f)) {
            Words("Already in ${x.playlist}", size = 15f, weight = 700, color = Color.White, line = 1.3f)
            Words(x.title, Modifier.padding(top = 1.dp), 13f, color = dim, lines = 1)
        }
    }
}
