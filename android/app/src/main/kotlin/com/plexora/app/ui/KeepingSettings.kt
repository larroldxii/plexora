package com.plexora.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import coil3.SingletonImageLoader
import com.plexora.app.AppModel
import com.plexora.app.readFrom
import com.plexora.app.shareText
import com.plexora.app.writeTo
import com.plexora.core.Backup
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** Settings' part about backups, and for when something goes wrong. */
@Composable
fun KeepingSettings(model: AppModel) {
    val context = LocalContext.current
    var restoring by remember { mutableStateOf<Backup?>(null) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { to ->
        if (to != null) model.act {
            val (text, left) = model.backUp()
            model.io { writeTo(context, to, text) }
            model.say("The backup is saved." + if (left.isEmpty()) "" else " Not in it, as only pictures up to 8 MB are: ${left.joinToString(" and ")}.")
        }
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { from ->
        if (from != null) model.act { restoring = model.io { Backup.read(readFrom(context, from, Backup.MOST)) } }
    }
    SectionTitle("Backup")
    ItemRow("Back up", "Your look, saved looks, pins, sound settings, Wishlist and own pictures, in one file. Never your sign-ins.", lead = { Icon(Icons.Download, null) }, lines = 3) {
        save.launch("Plexora backup ${LocalDate.now()}.json")
    }
    // (some file apps don't know what a .json is)
    ItemRow("Restore", "From a backup made here or in Plexora on Windows or Android", lead = { Icon(Icons.Repeat, null) }, lines = 2) { pick.launch(arrayOf("application/json", "text/*", "application/octet-stream")) }
    restoring?.let { b -> RestoreDialog(b, { restoring = null }) { model.restore(b) } }

    SectionTitle("When something's wrong")
    ItemRow("Copy diagnostics", "About this phone and what went wrong lately, to paste into a message. No sign-ins or addresses.", lead = { Icon(Icons.Copies, null) }, lines = 3) {
        model.act {
            val text = model.diagnostics()
            (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Diagnostics", text))
            model.say("The diagnostics are copied")
        }
    }
    ItemRow("Send diagnostics", "", lead = { Icon(Icons.Share, null) }) { model.act { shareText(context, model.diagnostics()) } }
    val pictures = remember { SingletonImageLoader.get(context).diskCache }
    var size by remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) { size = model.io { pictures?.size ?: 0 } }
    ItemRow("Clear stored covers", "${size / 1_000_000} MB. They're fetched from Plex again when they're needed.", lead = { Icon(Icons.Image, null) }, lines = 2) {
        model.act {
            model.io { pictures?.clear() }
            size = 0
            model.say("The stored covers are cleared")
        }
    }
}

@Composable
private fun RestoreDialog(b: Backup, onClose: () -> Unit, onYes: () -> Unit) {
    val made = b.made?.atZone(ZoneId.systemDefault())?.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG))
    AlertDialog(
        onClose,
        title = { Text("Restore this backup?") },
        text = {
            Text(
                listOf(
                    "Made${if (made == null) "" else " on $made"} with Plexora ${b.version} on ${b.from.ifEmpty { "another device" }}.",
                    "Your look, saved looks, pins and sound settings here are replaced by the ones in it." +
                        (if (b.wishes.isEmpty()) "" else " Its Wishlist (${b.wishes.size}) is added to yours.") +
                        (if (b.pictures.isEmpty()) "" else " ${count(b.pictures.size, "picture")} of your own ${if (b.pictures.size == 1) "comes" else "come"} too."),
                    "You stay signed in. Pinned playlists and albums need the same Plex server.",
                ).joinToString("\n\n"),
            )
        },
        confirmButton = { TextButton({ onClose(); onYes() }) { Text("Restore") } },
        dismissButton = { TextButton(onClose) { Text("Cancel") } },
    )
}
