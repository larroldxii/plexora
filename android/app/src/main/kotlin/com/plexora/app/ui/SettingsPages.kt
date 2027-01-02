package com.plexora.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import coil3.SingletonImageLoader
import com.plexora.app.AppModel
import com.plexora.app.BuildConfig
import com.plexora.app.Page
import com.plexora.app.openLink
import com.plexora.app.readFrom
import com.plexora.app.writeTo
import com.plexora.core.Backup
import com.plexora.core.EqSettings
import com.plexora.core.Levelling
import com.plexora.core.SoundSettings
import com.plexora.core.Transition
import kotlinx.coroutines.delay
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlin.math.roundToInt

private val parts = listOf(
    Part("@customize", Icons.Palette, "Customize", "Colours, the player's buttons, Home, the menu and more"),
    Part("playback", Icons.Speaker, "Playback", "Fades, volume levelling and the equalizer"),
    Part("songs", Icons.Heart, "Ratings, lyrics and new music", "Stars or Like, lyrics online, and new albums by your favourite artists"),
    Part("remote", Icons.Cast, "Remote control", "Let Plexamp on your other devices control this one"),
    Part("spotify", Icons.Share, "Spotify", "For copying Plex playlists to your Spotify"),
    Part("backup", Icons.Sync, "Sync and backup", "The same setup on all your devices, and everything in one file"),
    Part("updates", Icons.Download, "Updates", "This version, what's new, and new versions"),
    Part("diagnostics", Icons.Pulse, "Diagnostics and storage", "For when something goes wrong, and stored pictures"),
)

/** The Settings page (13-settings.js). Most apply as they're changed; those that are typed wait for Save. */
@Composable
fun SettingsPage(model: AppModel, part: String) {
    DisposableEffect(Unit) { onDispose { if (model.page !is Page.Settings) model.leaveSettings() } }
    val waits = model.unsaved.isNotEmpty()
    val save = part == "remote" || part == "spotify" || waits
    PartsPage(model, "Settings", Icons.Settings, parts, part, { Page.Settings(it) }, actions = if (!save) null else ({ Btn("Save settings", kind = Kind.PRIMARY, enabled = waits) { model.saveSettings() } })) {
        when (it) {
            "playback" -> Playback(model)
            "songs" -> {
                Songs(model)
                NewMusicSetting(model)
            }
            "remote" -> Remote(model)
            "spotify" -> Spotify(model)
            "backup" -> {
                Everywhere(model)
                Backups(model)
            }
            "updates" -> Updating(model)
            "diagnostics" -> Diagnostics(model)
        }
    }
}

@Composable
private fun ColumnScope.Playback(model: AppModel) {
    var s by remember { mutableStateOf(model.player.sound) }
    fun set(new: SoundSettings) {
        s = new
        model.player.sound = new
    }
    SettingGroup("Streaming quality", "What Plex sends for songs that aren't downloaded. Changes apply from the next song.") {
        val all = listOf(Choice(0, "Original", "About 30 MB a song when lossless"), Choice(320, "MP3 320", "About 10 MB a song"), Choice(192, "MP3 192", "About 6 MB a song"), Choice(128, "MP3 128", "About 4 MB a song"))
        Setting("On Wi-Fi") { Select("On Wi-Fi", all, s.wifiKbps) { set(s.copy(wifiKbps = it)) } }
        Setting("On mobile data") { Select("On mobile data", all, s.mobileKbps) { set(s.copy(mobileKbps = it)) } }
        Setting(
            "", "A lossless original is about 30 MB a song. For MP3, your Plex server makes a smaller copy as you listen; songs that are already that small are sent as they are. " +
                "A hotspot counts as mobile data when Android knows it is one. Downloads and playing on another player aren't changed.", last = true,
        ) {}
    }
    SettingGroup("Playback", "How songs follow each other and how loud they play. Changes apply straight away.") {
        Setting(
            "Between songs", when (s.transition) {
                Transition.SWEET -> "A song that fades out overlaps the next one as it fades, using Plex's loudness analysis of each song. Songs that end abruptly, and songs from the same album, follow on with no gap. Songs Plex hasn't analysed yet play gaplessly."
                Transition.CROSSFADE -> "Every song overlaps the next by the length below, one fading out as the other fades in. Songs from the same album still follow on with no gap."
                Transition.GAPLESS -> "Each song starts the instant the one before ends, with no gap and no fade."
            },
        ) {
            Select("Between songs", listOf(Choice(Transition.SWEET, "Sweet fades"), Choice(Transition.CROSSFADE, "Crossfade"), Choice(Transition.GAPLESS, "Gapless, no fades")), s.transition) { set(s.copy(transition = it)) }
        }
        val fade = if (s.transition == Transition.CROSSFADE) "Crossfade length" else "Longest fade"
        Setting(fade) {
            var at by remember { mutableFloatStateOf(s.fadeSeconds.toFloat()) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Slide(at, 1f..12f, fade, Modifier.width(220.dp), s.transition != Transition.GAPLESS) {
                    at = it.roundToInt().toFloat()
                    if (at.roundToInt() != s.fadeSeconds) set(s.copy(fadeSeconds = at.roundToInt()))
                }
                Words("${at.roundToInt()} seconds", color = Colors.text2)
            }
        }
        Setting(
            "Volume levelling", when (s.levelling) {
                Levelling.AUTO -> "Plays songs at about the same loudness, from Plex's analysis of them. An album played in order keeps its own quiet and loud songs; shuffles and playlists are evened out song by song."
                Levelling.SONG -> "Every song at about the same loudness, from Plex's analysis of them, even within an album."
                Levelling.ALBUM -> "Every album at about the same loudness, from Plex's analysis, with its quiet and loud songs as the artist made them."
                Levelling.OFF -> "Songs play as loud as they were made."
            } + if (s.levelling == Levelling.OFF) "" else " Songs Plex hasn't analysed yet play as they are.",
        ) {
            Select("Volume levelling", listOf(Choice(Levelling.AUTO, "Automatic"), Choice(Levelling.SONG, "Every song alike"), Choice(Levelling.ALBUM, "Every album alike"), Choice(Levelling.OFF, "Off")), s.levelling) { set(s.copy(levelling = it)) }
        }
        Setting("Equalizer", "Ten bands from deep bass to the highest treble, with presets and presets of your own.", last = true) {
            Btn(if (s.eq.on) s.eq.title else "Off", icon = Icons.Equalizer) { model.open(Page.Equalizer) }
        }
    }
}

/** The preset it's on, or "Custom". */
internal val EqSettings.title: String get() = (EqSettings.PRESETS + mine).find { it.bands == bands }?.name ?: "Custom"

@Composable
private fun ColumnScope.Songs(model: AppModel) = SettingGroup("Ratings and lyrics", "Changes apply straight away.") {
    var online by remember { mutableStateOf(model.parts.settings.lyricsOnline) }
    Setting(
        "Song ratings", "Stars show each song's Plex rating, half stars too, in the player, the full-screen view and its queue, playlists and the Tracks list (which can be sorted by it). Tap a star to rate a song, " +
            "or tap its rating again to clear it. Ratings are kept in Plex, so Plexamp shows the same ones. Like sets 5 stars.",
    ) { Select("Song ratings", listOf(Choice(true, "Stars"), Choice(false, "Like button")), model.stars) { model.rateWithStars(it) } }
    Setting(
        "Lyrics", "The Lyrics button in the full-screen player shows the words of the song playing, lit line by line when they're synced. They come from Plex first: .lrc or .txt lyrics files beside your songs, or LyricFind with Plex Pass. " +
            "Otherwise Plexora looks on LRCLIB (lrclib.net), a free lyrics library, which is sent the song's title, artist, album and length. Downloads keep their lyrics, for when there's no connection.", last = true,
    ) {
        Check("Look up lyrics online when Plex has none", online) { on ->
            online = on
            model.act {
                model.io { model.parts.settings.setLyricsOnline(on) }
                model.parts.downloader.go() // (for the downloads without)
            }
        }
    }
}

@Composable
private fun ColumnScope.NewMusicSetting(model: AppModel) = SettingGroup("New music", "Albums by your favourite artists that you don't have yet.") {
    Setting(
        "New albums", "$NEW_MUSIC_SENT While this is off, nothing is sent. The albums are from the last year, and one tap puts one on your Wishlist.", last = true,
    ) { Check("Show new albums by my ♥ artists on Home", model.newMusicOn && model.look.home.any { it.id == "newMusic" && it.on }) { model.showNewMusic(it) } }
}

@Composable
private fun ColumnScope.Remote(model: AppModel) = SettingGroup("Remote control", "Music on this device, chosen and controlled from another one.") {
    val context = LocalContext.current
    val remote = model.parts.controlled.remote
    val saved = key(model.settingsSaved) { model.parts.settings.plex.deviceName }
    Setting(
        "Name", "What this phone is called in Plexamp's cast list, in Plex's Now Playing, and in the cast list of Plexora on your other devices. Give each device its own, such as \"Fold\" and \"Desktop\". " +
            "Plexamp has the new name within a minute: close its cast list and open it again.",
    ) { Field(model.unsaved["name"] ?: saved, { model.draft("name", it.take(40), saved) }, Modifier.fillMaxWidth(), "Plexora", "Name") }
    var on by remember(model.addingPlayer) { mutableStateOf(remote.setUp) }
    var problem by remember { mutableStateOf(remote.problem) }
    var address by remember { mutableStateOf(remote.address) }
    LaunchedEffect(on) {
        while (on) {
            problem = remote.problem
            address = remote.address
            delay(1000)
        }
    }
    Setting(
        "Remote control", "Shows this phone in the cast list of Plexamp (and the Plex apps) on your other devices, so they can choose what it plays and control it. Set it up once: Plex asks you to approve this phone as a player on your account. " +
            "Both need to be on the same Wi-Fi.", last = true,
    ) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically) {
            val name = model.parts.plex.deviceName
            when {
                model.addingPlayer -> {
                    Badge("Waiting")
                    Words("Approve \"$name\" in the browser window that opened (sign in to Plex if it asks).", size = 13f, color = Colors.text2)
                    Btn("Cancel", kind = Kind.GHOST, small = true) { model.removePlayer() }
                }
                !on -> {
                    Badge("Off")
                    Btn("Set up…", small = true) { model.addPlayer { url -> if (!openLink(context, url)) model.say("There's no browser to approve it with.") } }
                }
                else -> {
                    Badge(if (problem.isEmpty()) "On" else "Problem", tone = if (problem.isEmpty()) BadgeTone.OK else BadgeTone.BAD)
                    Words(problem.ifEmpty { "Shows up as \"$name\"${if (address.isEmpty()) "" else " · $address"}" }, size = 13f, color = Colors.text2)
                    Btn("Turn off", kind = Kind.GHOST, small = true) {
                        on = false
                        model.removePlayer()
                        model.say("$name no longer shows up in Plexamp.")
                    }
                }
            }
        }
    }
}

@Composable
private fun ColumnScope.Spotify(model: AppModel) =
    SettingGroup("Spotify", "Copy Plex playlists to your Spotify with the Export button on a playlist. Uses a free Spotify developer app of your own, which needs Spotify Premium.") {
        Setting("Account") {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                if (model.spotify.connected) {
                    Badge("Connected", tone = BadgeTone.OK)
                    if (model.spotify.userName.isNotEmpty()) Words("as ${model.spotify.userName}", color = Colors.text2)
                    Btn("Disconnect", kind = Kind.GHOST, small = true) { model.disconnectSpotify() }
                } else {
                    Badge("Not connected")
                    Btn("Connect…", small = true) { model.spotifySetup = {} }
                }
            }
        }
        val saved = model.spotify.clientId
        Setting("App Client ID", "From your app at developer.spotify.com. The app's Redirect URI must be ${model.parts.spotify.redirect}", last = true) {
            Field(model.unsaved["spotify"] ?: saved, { model.draft("spotify", it, saved) }, Modifier.fillMaxWidth(), label = "App Client ID")
        }
    }

@Composable
private fun ColumnScope.Everywhere(model: AppModel) = SettingGroup("Same on all your devices", "Between your phone and your computer, through your own Plex.") {
    val now by model.sharedSetup.collectAsState()
    var asking by remember { mutableStateOf(false) }
    val on = now.shared == true
    val how = when {
        !on -> ""
        now.error.isNotEmpty() -> " Couldn't be matched just now: ${now.error}"
        now.at > 0 -> " Matched with your other devices at ${DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).format(Instant.ofEpochMilli(now.at).atZone(ZoneId.systemDefault()))}."
        else -> ""
    }
    Setting("Your setup", "Pins, favourites, colours, mixed playlists and lyrics timing: change one on a device and it changes on the others. The layout, Home, the player's buttons and the sound stay as they are on each.$how") {
        Btn(if (on) "On" else "Turn on", icon = Icons.Sync, kind = if (on) Kind.NORMAL else Kind.PRIMARY) { asking = true }
    }
    Setting("Your Wishlist", "It's shared with the button at the top of its page.", last = true) {
        Btn("Open the Wishlist") { model.openMain(Page.Wishlist) }
    }
    if (asking) SameSetup(model, on) { asking = false }
}

/** Turns on or off that the setup is the same on all devices (setupTap in 13-settings.js). */
@Composable
private fun SameSetup(model: AppModel, on: Boolean, onClose: () -> Unit) {
    var busy by remember { mutableStateOf(false) }
    fun does(then: String, f: suspend () -> Unit) {
        busy = true
        model.act {
            try {
                f()
                onClose()
                model.say(then)
            } finally {
                busy = false
            }
        }
    }
    Modal(if (on) "Same setup everywhere" else "Same setup everywhere?", onClose, wide = 480.dp, foot = {
        if (on) {
            Btn("Turn off everywhere", kind = Kind.GHOST, enabled = !busy) { does("Every device keeps its own setup now.") { model.unshareSetup(everywhere = true) } }
            Btn("Turn off here", kind = Kind.GHOST, enabled = !busy) { does("This device keeps its own setup now.") { model.unshareSetup(everywhere = false) } }
        } else {
            Btn("Not now", kind = Kind.GHOST, onClick = onClose)
            Btn("Turn on", kind = Kind.PRIMARY, enabled = !busy) { does("Your setup is kept the same on your devices.", model::shareSetup) }
        }
    }) {
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            if (on) {
                Words("It's on. Your pins, favourites, colours, mixes and lyrics timing are kept the same on every device where you turned this on.")
                Words("Turning it off everywhere deletes the \"Plexora Setup\" playlist from Plex. Each device keeps what it has now.", color = Colors.text2)
            } else {
                Words("Pin something, pick a colour or change a mix on one device, and it changes on the others too. Your other devices ask to join in the next time Plexora is opened there.")
                Words("If another device has this on already, the colours here change to its colours, and the rest is put together.")
                Words(
                    "It's kept in your own Plex, in a playlist named \"Plexora Setup\". Plexora hides it, but you will see it in Plexamp and other Plex apps, with one song in it. Leave it there: deleting it turns this off.",
                    color = Colors.text2,
                )
            }
        }
    }
}

/** At start, when the user's other devices share their setup. */
@Composable
internal fun SetupOffer(model: AppModel) {
    var busy by remember { mutableStateOf(false) }
    fun does(f: suspend () -> Unit) {
        busy = true
        model.act { try { f() } finally { busy = false } }
    }
    Modal("Use your setup here too?", model::laterSetup, wide = 480.dp, foot = {
        Btn("Not now", kind = Kind.GHOST, enabled = !busy) { does { model.unshareSetup(everywhere = false) } }
        Btn("Use it here", kind = Kind.PRIMARY, enabled = !busy) { does { model.shareSetup(); model.say("Your setup is kept the same on your devices.") } }
    }) {
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Words("Your other devices share their pins, favourites, colours, mixes and lyrics timing. This one can join in.")
            Words("The colours here change to theirs. Pins, favourites, mixes and lyrics timing are put together. You can turn this on or off later in Settings › Sync and backup.", color = Colors.text2)
        }
    }
}

@Composable
private fun ColumnScope.Backups(model: AppModel) = SettingGroup("Back up and restore", "One file to keep, or to set up another device the same way. It works between Android and Windows.") {
    val context = LocalContext.current
    var restoring by remember { mutableStateOf<Backup?>(null) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { to ->
        if (to != null) model.act {
            val (text, left) = model.backUp()
            model.io { writeTo(context, to, text) }
            model.say("Backup saved." + if (left.isEmpty()) "" else " Not in it, as only pictures up to 8 MB are taken along: ${left.joinToString(", ")}.")
        }
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { from ->
        if (from != null) model.act { restoring = model.io { Backup.read(readFrom(context, from, Backup.MOST)) } }
    }
    Setting("Back up", "Colours, layout, saved looks, Home, the menu, pins, favourites, player settings, the equalizer, your Wishlist and your own pictures. Your Plex and Spotify sign-ins, downloads and queue aren't in it.") {
        Btn("Save a backup", icon = Icons.Download, kind = Kind.PRIMARY) { save.launch("Plexora backup ${LocalDate.now()}.json") }
    }
    Setting("Restore", "You see what's in it before anything changes.", last = true) {
        // (some file apps don't know what a .json is)
        Btn("Open a backup", icon = Icons.Folder) { pick.launch(arrayOf("application/json", "text/*", "application/octet-stream")) }
    }
    restoring?.let { b -> RestoreDialog(b, { restoring = null }) { model.restore(b) } }
}

@Composable
private fun RestoreDialog(b: Backup, onClose: () -> Unit, onYes: () -> Unit) = Modal("Restore this backup?", onClose, foot = {
    Btn("Cancel", kind = Kind.GHOST, onClick = onClose)
    Btn("Restore", kind = Kind.PRIMARY) { onClose(); onYes() }
}) {
    val made = b.made?.atZone(ZoneId.systemDefault())?.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG))
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Words("Made ${if (made == null) "" else "on $made "}with Plexora ${b.version} on ${b.from.ifEmpty { "another device" }}.")
        Words(
            "Your colours, layout, saved looks, pins, favourites and player settings here are replaced by the ones in it." + (if (b.wishes.isEmpty()) "" else " Its Wishlist (${b.wishes.size}) is added to yours.") +
                if (b.pictures.isEmpty()) "" else " ${count(b.pictures.size, "picture")} of your own ${if (b.pictures.size == 1) "comes" else "come"} too.",
        )
        Words("You stay signed in. Pins and favourite playlists need the same Plex server.", color = Colors.text2)
    }
}

@Composable
private fun ColumnScope.Updating(model: AppModel) = SettingGroup("Updates", "New versions of Plexora, from its releases page on GitHub.") {
    var hint by remember { mutableStateOf("") }
    val new = model.update
    Setting("This version", if (!model.updating) "This is a test version, so it doesn't look for new ones. It starts to when it replaces the Plexora you use now." else if (new != null) "" else hint) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically) {
            Words(BuildConfig.VERSION_NAME)
            Btn("Check for updates", small = true, enabled = model.updating) {
                hint = "Checking…"
                model.act {
                    try {
                        model.lookForUpdateNow().join()
                    } finally {
                        hint = if (model.update == null) "This is the newest version." else ""
                    }
                }
            }
            Btn("What's new", kind = Kind.GHOST, small = true) { model.showNews() }
        }
        if (new != null && model.updating) UpdateRow(model, new)
    }
    var auto by remember { mutableStateOf(model.parts.updates.auto) }
    Setting("Automatically", "Plexora asks GitHub once a day for the newest version. Nothing about you or your music is sent.", last = true) {
        Check("Tell me when a new version is out", auto, enabled = model.updating) { on ->
            auto = on
            model.act { model.io { model.parts.updates.auto = on } }
        }
    }
}

@Composable
private fun ColumnScope.Diagnostics(model: AppModel) {
    val context = LocalContext.current
    SettingGroup("Diagnostics", "When something goes wrong.") {
        Setting("Diagnostics", "Copies what's needed to look into a problem: this version, how Plexora is set up (yes or no answers, no addresses or sign-ins) and its recent errors. Paste it into a message.", last = true) {
            Btn("Copy diagnostics") {
                model.act {
                    val text = model.diagnostics()
                    (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Diagnostics", text))
                    model.say("Diagnostics copied. Paste them into a message.")
                }
            }
        }
    }
    SettingGroup("Storage", "Small copies of covers, kept so pages open quickly. They're made again as they're needed.") {
        val pictures = remember { SingletonImageLoader.get(context).diskCache }
        var size by remember { mutableLongStateOf(0L) }
        LaunchedEffect(Unit) { size = model.io { pictures?.size ?: 0 } }
        Setting("Thumbnail cache", "${size / 1_000_000} MB", last = true) {
            Btn("Clear thumbnail cache") {
                model.act {
                    model.io { pictures?.clear() }
                    model.say("Cleared ${size / 1_000_000} MB.")
                    size = 0
                }
            }
        }
    }
    Group("On your phone", "Plexora for Android plays and manages the music on your Plex server: albums, artists, songs, playlists, ratings and Spotify copies. Library folders, imports, cleanup and syncing to players work on files, so they're in Plexora on Windows.") {}
}
