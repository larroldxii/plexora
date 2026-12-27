package com.plexora.app.ui

import androidx.compose.foundation.layout.IntrinsicSize
import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.plexora.app.AppModel
import com.plexora.app.Gift
import com.plexora.app.Load
import com.plexora.app.Page
import com.plexora.app.RecapCard
import com.plexora.app.decode
import com.plexora.app.jpeg
import com.plexora.app.share
import com.plexora.core.Album
import com.plexora.core.Bar
import com.plexora.core.Period
import com.plexora.core.Played
import com.plexora.core.Stats
import com.plexora.core.statsOf
import java.io.IOException
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale

/* What's played most, and the year's recap (viewStats and viewRecap in ui/js/07-home-extras.js). */

fun hours(seconds: Long): String = when {
    seconds >= 36_000 -> "%,d h".format((seconds + 1800) / 3600)
    seconds >= 3600 -> "%.1f h".format(Locale.ROOT, seconds / 3600.0).replace(".0 ", " ")
    else -> "${(seconds + 30) / 60} min"
}

private val hero = Color(0xFF141B2E)

private fun title(p: Period) = when (p) {
    Period.WEEK -> "Week"
    Period.MONTH -> "Month"
    Period.YEAR -> "${LocalDate.now().year}"
    Period.ALL -> "All time"
}

private fun readStats(model: AppModel, period: Period, now: ZonedDateTime): Stats {
    val end = now.toEpochSecond()
    val plays = model.parts.history.since(period.start(now)).filter { it.at <= end }
    return statsOf(plays, model.parts.library.songs().associate { it.key to it.durationMs }, period, now)
}

@Composable
fun StatsPage(model: AppModel) {
    var period by rememberSaveable { mutableStateOf(Period.YEAR) }
    val read = { readStats(model, period, ZonedDateTime.now()) }
    val key = "stats/$period"
    val stats by model.load(key, read = read).collectAsState()
    LaunchedEffect(period) { model.refreshAfter(10, key, read) }
    val s = (stats as? Load.Ready)?.value
    var sharing by remember { mutableStateOf(false) }
    Paged(model, "Your stats", icon = Icons.Chart, actions = {
        if (!s?.artists.isNullOrEmpty()) IconBtn(Icons.Share, "Share these as a picture", size = 40.dp, tint = Colors.text) { sharing = true }
        IconBtn(Icons.Sparkle, "Your ${LocalDate.now().year} recap", size = 40.dp, tint = Colors.text) { model.open(Page.Recap) }
    }) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(pageEdges())) {
            Row(Modifier.widthIn(max = 520.dp).fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Colors.raised).padding(3.dp), Arrangement.spacedBy(2.dp)) {
                for (p in Period.entries) Box(
                    Modifier.weight(1f).height(36.dp).clip(RoundedCornerShape(13.dp)).background(if (p == period) Colors.text else Color.Transparent).clickable(role = Role.Tab) { period = p }.semantics { selected = p == period }, Alignment.Center,
                ) { Words(title(p), size = 13.5f, weight = if (p == period) 800 else 400, color = if (p == period) Colors.onText else Colors.text2, lines = 1) }
            }
            when {
                stats is Load.Failed -> Nothing(Icons.Chart, "No play history", "Plex didn't send its play history. Stats need the server's owner account. ${(stats as Load.Failed).message}") { Btn("Try again") { model.reload(key, read) } }
                s == null -> Waiting(Modifier.padding(top = 16.dp))
                s.plays == 0 -> Nothing(
                    Icons.Chart, "Nothing played ${when (period) { Period.WEEK -> "this week"; Period.MONTH -> "this month"; Period.YEAR -> "this year"; Period.ALL -> "yet" }}", "Songs you play from Plex, here or in Plexamp, show up here.",
                )
                else -> Column(Modifier.widthIn(max = 980.dp)) { Told(model, s, period) }
            }
        }
    }
    if (sharing && s != null) ShareStats(model, s, period) { sharing = false }
}

@Composable
private fun ColumnScope.Told(model: AppModel, s: Stats, period: Period) {
    val narrow = LocalNarrow.current
    Column(Modifier.padding(top = 16.dp).fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(hero).padding(18.dp)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Words(hours(s.seconds), Modifier.alignByBaseline(), if (narrow) 44f else 50f, 800, Color.White, line = 1f, spacing = -1f)
            Words("of music " + when (period) { Period.WEEK -> "in the last 7 days"; Period.MONTH -> "in the last 30 days"; Period.YEAR -> "this year"; Period.ALL -> "in all" }, Modifier.alignByBaseline(), 15f, color = Colors.text2)
        }
        Row(Modifier.padding(top = 16.dp).height(IntrinsicSize.Min), Arrangement.spacedBy(10.dp)) {
            for ((n, what) in listOf(s.plays to "plays", s.songs.size to "different songs", s.artists.size to "artists")) Column(Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(14.dp)).background(Color.White.copy(alpha = 0.06f)).padding(horizontal = 12.dp, vertical = 10.dp)) {
                Words("%,d".format(n), size = 18f, weight = 800, color = Color.White)
                Words(what, size = 12f, color = Colors.text2, line = 1.8f)
            }
        }
    }
    Row(
        Modifier.padding(top = 12.dp).fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Colors.accent).clickable { model.open(Page.Recap) }.padding(horizontal = 14.dp, vertical = 12.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
    ) {
        Box(Modifier.size(54.dp, 50.dp)) {
            for ((i, p) in s.songs.take(2).withIndex()) if (p.play.thumb.isNotEmpty()) CoverImage(
                p.play.thumb, 200, Modifier.align(if (i == 0) Alignment.TopStart else Alignment.TopEnd).padding(top = if (i == 0) 7.dp else 0.dp).rotate(if (i == 0) -8f else 6f).size(40.dp), 7.dp,
            )
        }
        Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) {
            Words("Your ${LocalDate.now().year} recap", size = 16f, weight = 800, color = Colors.onAccent)
            Words("Your year in music, ready to share", size = 13f, color = Colors.onAccent.copy(alpha = 0.9f))
        }
        Icon(Icons.Right, null, Modifier.size(20.dp), Colors.onAccent)
    }
    Bars(s.bars, period)
    Title("Top artists")
    Row(horizontalArrangement = Arrangement.spacedBy(if (narrow) 8.dp else 12.dp)) {
        for ((i, a) in s.artists.take(5).withIndex()) Column(Modifier.weight(1f).pressable({ if (a.play.artistKey.isNotEmpty()) model.open(Page.ArtistPage(a.play.artistKey, a.play.artist)) }), horizontalAlignment = Alignment.CenterHorizontally) {
            Box {
                CoverImage(a.play.thumb, 400, Modifier.fillMaxWidth().aspectRatio(1f), 500.dp, Icons.Artist)
                Box(Modifier.offset((-2).dp, (-2).dp).size(24.dp).background(Colors.text, CircleShape), Alignment.Center) { Words("${i + 1}", size = 12f, weight = 800, color = Colors.onText) }
            }
            Words(a.play.artist, Modifier.padding(top = 8.dp), 13f, 700, lines = 1)
            Words(count(a.times, "play"), size = 12f, color = Colors.text2, lines = 1, line = 1.8f)
        }
        repeat(5 - s.artists.take(5).size) { Spacer(Modifier.weight(1f)) }
    }
    Title("Top songs")
    val songs = s.songs.take(10)
    for ((i, p) in songs.withIndex()) Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp).clip(RoundedCornerShape(8.dp)).clickable { playFrom(model, songs, i) }, Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
    ) {
        Words("${i + 1}", Modifier.width(22.dp), 14f, 800, Colors.text2, 1, align = TextAlign.End)
        CoverImage(p.play.thumb, 200, Modifier.size(48.dp), 7.dp)
        Column(Modifier.weight(1f).padding(end = 6.dp), Arrangement.spacedBy(3.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Words(p.play.title, Modifier.weight(1f).alignByBaseline(), 15f, 600, lines = 1)
                Words(count(p.times, "play"), Modifier.alignByBaseline(), 12.5f, color = Colors.text2, lines = 1)
            }
            Words(p.play.artist, size = 12.5f, color = Colors.text2, lines = 1)
            Box(Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)).background(Color.White.copy(alpha = 0.08f))) {
                Box(Modifier.fillMaxWidth(p.times.toFloat() / songs[0].times).fillMaxHeight().background(Colors.accent, RoundedCornerShape(2.dp)))
            }
        }
    }
    Title("Top albums")
    @Composable
    fun one(p: Played, m: Modifier) {
        val a = p.play
        Column(m.pressable({ model.open(Page.AlbumPage(Album(a.albumKey, a.album, a.artist, a.artistKey, thumb = a.thumb))) })) {
            CoverImage(a.thumb, 400, Modifier.fillMaxWidth().aspectRatio(1f), 4.dp, Icons.Album)
            Words(a.album, Modifier.padding(top = 8.dp), 14f, 600, lines = 1)
            Words("${a.artist} · ${count(p.times, "play")}", size = 12.5f, color = Colors.text2, lines = 1)
        }
    }
    // (three to a row on a phone)
    if (!narrow) Fitted(s.albums.take(6), 140.dp, 12.dp, 16.dp) { p, m -> one(p, m) }
    else Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        for (row in s.albums.take(6).chunked(3)) Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            for (p in row) one(p, Modifier.weight(1f))
            repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
        }
    }
}

/** Plays songs of the history from one of them, leaving out any that are gone from the library. */
private fun playFrom(model: AppModel, songs: List<Played>, at: Int) = model.act {
    val keys = songs.map { it.play.key }
    val tracks = model.io { model.parts.library.songs(keys) }
    if (tracks.isEmpty()) model.say("Those songs aren't in Plex any more.") else model.player.play(tracks, tracks.indexOfFirst { it.key == keys[at] }.coerceAtLeast(0))
}

/** Listening time as bars. The most is lit and named, so the rest can be read against it. */
@Composable
private fun Bars(bars: List<Bar>, period: Period) {
    val most = bars.maxBy { it.seconds }
    Column(Modifier.padding(top = 16.dp).fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(Colors.surface).padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 12.dp)) {
        val long = period == Period.YEAR || period == Period.ALL
        FlowRow(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
            Words(when (period) { Period.YEAR -> "Each month"; Period.ALL -> "Each year"; else -> "Each day" }, Modifier.alignByBaseline().padding(end = 10.dp), 14f, 700)
            Words("Most ${if (long) "in" else "on"} ${most.name}: ${hours(most.seconds)}", Modifier.alignByBaseline(), 12.5f, color = Colors.text2)
        }
        Row(Modifier.padding(top = 14.dp).fillMaxWidth().height(110.dp), Arrangement.spacedBy(4.dp), Alignment.Bottom) {
            for (b in bars) Box(
                Modifier.weight(1f).fillMaxHeight(if (most.seconds == 0L) 0.02f else (b.seconds.toFloat() / most.seconds).coerceAtLeast(0.02f))
                    .background(if (b === most) Colors.accent else Color.White.copy(alpha = 0.2f), RoundedCornerShape(4.dp, 4.dp, 2.dp, 2.dp)).clearAndSetSemantics { contentDescription = "${b.name}: ${hours(b.seconds)}" },
            )
        }
        Row(Modifier.padding(top = 6.dp).fillMaxWidth().clearAndSetSemantics {}, Arrangement.spacedBy(4.dp)) {
            for (b in bars) Box(Modifier.weight(1f), Alignment.Center) { Words(b.label, Modifier.wrapContentWidth(unbounded = true), 11f, color = Colors.text2) }
        }
    }
}

/** This year, or in the first fortnight of January still the last one. */
private fun recapYear(): Int = LocalDate.now().let { if (it.monthValue == 1 && it.dayOfMonth < 15) it.year - 1 else it.year }

/** What the picture shows, with its covers. */
private class Recap(val stats: Stats, val card: RecapCard, private val cover: Bitmap?, private val covers: List<Bitmap?>, val text: String) {
    val shown: Bitmap = card.draw(cover, covers, page = true)
    fun picture() = card.draw(cover, covers)
}

/** The covers are fetched and drawn here, so not on the main thread. */
private fun recapOf(model: AppModel, s: Stats, over: String, big: String, words: String): Recap? {
    val artist = s.artists.firstOrNull() ?: return null
    fun picture(path: String, size: Int) = if (path.isEmpty()) null else try {
        decode(model.parts.plex.photo(path, size), size)
    } catch (e: IOException) {
        null
    }
    val songs = s.songs.take(4)
    val card = RecapCard(
        over, big, artist.play.artist, count(artist.times, "play"),
        listOf(hours(s.seconds) to "of music", "%,d".format(s.songs.size) to "different songs"),
        songs.map { it.play.title to it.play.artist },
    )
    return Recap(s, card, picture(artist.play.thumb, 900), songs.map { picture(it.play.thumb, 200) }, "$words in music: ${hours(s.seconds)}, and ${artist.play.artist} most of all.")
}

private fun yearOver(year: Int) = if (year == LocalDate.now().year && LocalDate.now().monthValue < 12) "MY YEAR IN MUSIC SO FAR" else "MY YEAR IN MUSIC"

private fun readRecap(model: AppModel, year: Int): Recap? {
    val now = ZonedDateTime.now()
    // (a year that's over ends with its last day)
    val end = if (year == now.year) now else LocalDate.of(year, 12, 31).atTime(LocalTime.MAX).atZone(ZoneId.systemDefault())
    return recapOf(model, readStats(model, Period.YEAR, end), yearOver(year), "$year", "My $year")
}

/** The page's numbers as a picture, shown first (statsShare). */
@Composable
private fun ShareStats(model: AppModel, s: Stats, period: Period, onClose: () -> Unit) {
    val year = LocalDate.now().year
    val (over, big, words) = when (period) {
        Period.WEEK -> Triple("MY MUSIC IN THE LAST", "7 days", "My last 7 days")
        Period.MONTH -> Triple("MY MUSIC IN THE LAST", "30 days", "My last 30 days")
        Period.YEAR -> Triple(yearOver(year), "$year", "My $year")
        Period.ALL -> Triple("MY MUSIC", "All time", "All my listening")
    }
    val context = LocalContext.current
    var made by remember { mutableStateOf<Pair<Recap, Bitmap>?>(null) }
    LaunchedEffect(s) { model.act { made = model.io { recapOf(model, s, over, big, words)?.let { it to it.picture() } } } }
    Modal("Share your stats", onClose, foot = {
        Btn("Cancel", kind = Kind.GHOST, onClick = onClose)
        Btn("Share picture", icon = Icons.Share, kind = Kind.PRIMARY, enabled = made != null) {
            val (r, picture) = made!!
            onClose()
            model.act { share(context, model.io { jpeg(picture) }, "$words in music", r.text) }
        }
    }) {
        Box(Modifier.fillMaxWidth().heightIn(min = 200.dp), Alignment.Center) {
            made?.let { (r, picture) -> Image(picture.asImageBitmap(), r.text, Modifier.heightIn(max = (LocalConfiguration.current.screenHeightDp * 0.58f).dp).clip(RoundedCornerShape(18.dp))) } ?: Waiting()
        }
    }
}

@Composable
fun RecapPage(model: AppModel) {
    val year = recapYear()
    val read = { readRecap(model, year) }
    val recap by model.load("recap/$year", read = read).collectAsState()
    LaunchedEffect(Unit) { model.refreshAfter(10, "recap/$year", read) }
    val context = LocalContext.current
    Paged(model, "Your $year recap", "Your stats", Icons.Sparkle) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(pageEdges()), horizontalAlignment = Alignment.CenterHorizontally) {
            @Composable
            fun back() = Btn("Your stats") { model.openMain(Page.Stats) }
            val now = recap
            if (now is Load.Loading) return@Column Waiting()
            if (now is Load.Failed) return@Column Nothing(Icons.Sparkle, "No play history", "Plex didn't send its play history. ${now.message}") { back() }
            val r = (now as Load.Ready).value ?: return@Column Nothing(Icons.Sparkle, "Nothing played in $year yet", "Your recap fills up as you listen.") { back() }
            val shape = RoundedCornerShape(26.dp)
            Image(r.shown.asImageBitmap(), r.text, Modifier.padding(top = 4.dp).widthIn(max = 404.dp).fillMaxWidth().aspectRatio(r.shown.width.toFloat() / r.shown.height).shadow(24.dp, shape).clip(shape))
            val top = r.stats.songs.take(25).map { it.play.key }
            Row(Modifier.padding(top = 18.dp).widthIn(max = 404.dp).fillMaxWidth(), Arrangement.spacedBy(10.dp)) {
                val tall = Modifier.weight(1f).height(46.dp)
                Btn("Send to friends", tall, Icons.People, Kind.PRIMARY) { model.giving = Gift("My $year top songs", one = false) { top } }
                Btn("Share image", tall, Icons.Share) { model.act { share(context, model.io { jpeg(r.picture()) }, "My $year in music", r.text) } }
            }
            Words("Send to friends puts your ${top.size} top songs in their Plex as a playlist.", Modifier.padding(top = 10.dp).widthIn(max = 404.dp), 13f, color = Colors.text2, align = TextAlign.Center)
        }
    }
}
