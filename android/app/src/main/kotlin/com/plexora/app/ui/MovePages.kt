package com.plexora.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.plexora.app.AppModel
import com.plexora.app.MoveModel
import com.plexora.app.NEW_APK
import com.plexora.app.OLD_APK
import com.plexora.app.openLink
import com.plexora.core.Look
import com.plexora.core.Shades

/** The new app's first start on a phone that has the old one. */
@Composable
fun MoveScreen(model: MoveModel, again: () -> Unit, skip: () -> Unit, remove: () -> Unit, go: () -> Unit) = Shaded(remember { Shades.page(Look()) }) {
    BoxWithConstraints(Modifier.fillMaxSize().background(Colors.bg).safeDrawingPadding(), Alignment.Center) {
        CompositionLocalProvider(LocalNarrow provides (maxWidth <= 760.dp), LocalTight provides true) {
            Column(Modifier.widthIn(max = 560.dp).verticalScroll(rememberScrollState()).padding(horizontal = pageSide, vertical = 28.dp), Arrangement.spacedBy(10.dp), Alignment.CenterHorizontally) {
                val context = LocalContext.current
                val found = model.found
                when (model.at) {
                    MoveModel.At.LOOKING -> Turning()
                    MoveModel.At.OLD_FIRST -> {
                        Head(Icons.Download, "Update your old Plexora first", "It has to hand over your sign-in, looks and downloads. Get its last update, open it once, then come back here. Don't uninstall it.")
                        Btn("Get the update", kind = Kind.PRIMARY, large = true) { openLink(context, OLD_APK) }
                        Btn("Check again") { model.look() }
                        Fresh(skip)
                    }
                    MoveModel.At.READY -> {
                        val music = found?.music ?: 0
                        val songs = found?.songs ?: 0
                        Head(
                            Icons.Download, "Move your things across?",
                            "Your sign-in, looks, pins, Wishlist and settings are copied from the old Plexora" + (if (songs == 0) "." else ", and ${count(songs, "downloaded song")} (${size(music)}).") + " Nothing is taken out of the old one.",
                        )
                        if (!model.room && songs > 0) Words("There isn't enough free space to copy the downloads. Make some room and open this again, or go on without them and download them again later.", color = Colors.text2, align = TextAlign.Center)
                        if (!model.roomForRest) Words("This phone is out of free space.", color = Colors.text2, align = TextAlign.Center)
                        else if (model.room) Btn("Move my things", kind = Kind.PRIMARY, large = true) { model.copy(true, again) }
                        else Btn("Move all but the downloads", kind = Kind.PRIMARY, large = true) { model.copy(false, again) }
                        Fresh(skip)
                    }
                    MoveModel.At.COPYING -> {
                        Head(Icons.Download, "Moving your things", "Keep Plexora open until it's done. It starts again by itself.")
                        Box(Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)).background(Colors.raised)) {
                            Box(Modifier.fillMaxWidth(model.progress).fillMaxHeight().background(Colors.accent))
                        }
                        Words("${(model.progress * 100).toInt()}%", color = Colors.text2)
                    }
                    MoveModel.At.DONE -> {
                        Head(Icons.Check, "Everything is here", "You can remove the old Plexora now. If you had its widget or icon on your home screen, add the new one's.")
                        Btn("Remove the old Plexora", kind = Kind.PRIMARY, large = true, onClick = remove)
                        Btn("Look around first", kind = Kind.GHOST, onClick = go)
                    }
                }
                if (model.problem.isNotEmpty()) Words(model.problem, color = Colors.text2, align = TextAlign.Center)
            }
        }
    }
}

@Composable
private fun Fresh(skip: () -> Unit) {
    var sure by remember { mutableStateOf(false) }
    Btn(if (sure) "Yes, start without my things" else "Start fresh", kind = Kind.GHOST) { if (sure) skip() else sure = true }
}

/** In the old app: where the new one is. */
@Composable
internal fun NewApp(model: AppModel) {
    val context = LocalContext.current
    Modal("Plexora has a new app", { model.tellOfNew = false }, foot = {
        Btn("Later", kind = Kind.GHOST) { model.tellOfNew = false }
        Btn("Get the new Plexora", kind = Kind.PRIMARY) {
            model.tellOfNew = false
            if (openLink(context, NEW_APK)) model.say("Once it has downloaded, open it to install the new Plexora.") else model.say("There's no browser to download it with.")
        }
    }) {
        Words("This is the old one. Install the new one and open it: it copies your sign-in, looks, Wishlist and downloads from here.")
        Words("Don't remove this one before that.", Modifier.padding(top = 10.dp), color = Colors.text2)
    }
}
