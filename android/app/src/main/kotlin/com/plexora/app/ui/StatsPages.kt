package com.plexora.app.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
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
import com.plexora.app.shareText
import com.plexora.core.Album
import com.plexora.core.Bar
import com.plexora.core.Mix
import com.plexora.core.Period
import com.plexora.core.Played
import com.plexora.core.Stats
import com.plexora.core.music
import com.plexora.core.statsOf
import java.io.IOException
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale

fun hours(seconds: Long): String = when {
    seconds >= 36_000 -> "%,d h".format((seconds + 1800) / 3600)
    seconds >= 3600 -> "%.1f h".format(Locale.ROOT, seconds / 3600.0).replace(".0 ", " ")
    else -> "${(seconds + 30) / 60} min"
}

private fun title(p: Period) = when (p) {
    Period.WEEK -> "7 days"
    Period.MONTH -> "30 days"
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
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(gap)) {
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (p in Period.entries) FilterChip(p == period, { period = p }, { Text(title(p)) })
            }
        }
        val s = (stats as? Load.Ready)?.value
        if (s == null) {
            item { Loaded(stats, { model.reload(key, read) }) {} }
            if (stats is Load.Failed) item { Text("Stats need the account that owns the server.", Modifier.fillMaxWidth(), Colors.text3, textAlign = TextAlign.Center) }
            return@LazyColumn
        }
        if (s.plays == 0) {
            item { Empty("Nothing played yet. Songs you play from Plex, here or in Plexamp, show up here.") }
            return@LazyColumn
        }
        item { Totals(s, period) }
        item {
            ItemRow("Your ${recapYear()} recap", "Your year in music, ready to share", lead = { Icon(Icons.Sparkle, null) }) { model.open(Page.Recap) }
        }
        item { Bars(s.bars, period) }
        item {
            SectionTitle("Top artists")
            LazyRow(horizontalArrangement = Arrangement.spacedBy(gap)) {
                items(s.artists.take(10)) { a ->
                    Tile(a.play.artist, count(a.times, "play"), a.play.thumb, Modifier.width(120.dp)) {
                        if (a.play.artistKey.isNotEmpty()) model.open(Page.ArtistPage(a.play.artistKey, a.play.artist))
                    }
                }
            }
        }
        item { SectionTitle("Top songs", Modifier.padding(top = 8.dp)) }
        val songs = s.songs.take(10)
        itemsIndexed(songs, key = { _, p -> "song${p.play.key}" }) { i, p ->
            SongCount(i + 1, p, songs[0].times) { playFrom(model, songs, i) }
        }
        item {
            SectionTitle("Top albums", Modifier.padding(top = 8.dp))
            LazyRow(horizontalArrangement = Arrangement.spacedBy(gap)) {
                items(s.albums.take(10)) { (a, n) ->
                    Tile(a.album, "${a.artist} • ${count(n, "play")}", a.thumb, Modifier.width(132.dp)) {
                        model.open(Page.AlbumPage(Album(a.albumKey, a.album, a.artist, a.artistKey, thumb = a.thumb)))
                    }
                }
            }
        }
    }
}

/** Plays songs of the history from one of them, leaving out any that are gone from the library. */
private fun playFrom(model: AppModel, songs: List<Played>, at: Int) = model.act {
    val keys = songs.map { it.play.key }
    val tracks = model.io { model.parts.library.songs(keys) }
    if (tracks.isEmpty()) model.say("Those songs aren't in Plex any more.") else model.player.play(tracks, tracks.indexOfFirst { it.key == keys[at] }.coerceAtLeast(0))
}

@Composable
private fun Totals(s: Stats, period: Period) = Column(
    Modifier.fillMaxWidth().padding(vertical = 10.dp).clip(RoundedCornerShape(14.dp)).background(Colors.raised).padding(18.dp),
) {
    Text(hours(s.seconds), style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.Bold)
    Text(
        "of music " + when (period) {
            Period.WEEK -> "in the last 7 days"
            Period.MONTH -> "in the last 30 days"
            Period.YEAR -> "this year"
            Period.ALL -> "in all"
        },
        color = Colors.text2,
    )
    Row(Modifier.padding(top = 14.dp), Arrangement.spacedBy(12.dp)) {
        for ((n, what) in listOf(s.plays to "plays", s.songs.size to "different songs", s.artists.size to "artists")) Column(Modifier.weight(1f)) {
            Text("%,d".format(n), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Text(what, color = Colors.text2, style = MaterialTheme.typography.bodySmall)
        }
    }
}

/** Listening time as bars. The most is lit and named, so the rest can be read against it. */
@Composable
private fun Bars(bars: List<Bar>, period: Period) {
    val most = bars.maxBy { it.seconds }
    if (most.seconds == 0L) return
    Column(Modifier.fillMaxWidth().padding(vertical = 10.dp).clip(RoundedCornerShape(14.dp)).background(Colors.raised).padding(18.dp)) {
        Text(when (period) { Period.YEAR -> "Each month"; Period.ALL -> "Each year"; else -> "Each day" }, fontWeight = FontWeight.Bold)
        val on = if (period == Period.YEAR || period == Period.ALL) "in" else "on"
        Text("Most $on ${most.name}: ${hours(most.seconds)}", color = Colors.text2, style = MaterialTheme.typography.bodyMedium)
        val between = if (bars.size > 12) 2.dp else 6.dp
        Row(Modifier.fillMaxWidth().height(110.dp).padding(top = 14.dp), Arrangement.spacedBy(between), Alignment.Bottom) {
            for (b in bars) Box(
                Modifier.weight(1f).fillMaxHeight((b.seconds.toFloat() / most.seconds).coerceAtLeast(0.02f))
                    .clip(RoundedCornerShape(topStart = 4.dp, topEnd = 4.dp)).background(if (b === most) Colors.accent else Colors.accent.copy(alpha = 0.45f))
                    .clearAndSetSemantics { contentDescription = "${b.name}: ${hours(b.seconds)}" },
            )
        }
        Row(Modifier.fillMaxWidth().padding(top = 6.dp).clearAndSetSemantics {}, Arrangement.spacedBy(between)) {
            for (b in bars) Text(b.label, Modifier.weight(1f), Colors.text2, textAlign = TextAlign.Center, softWrap = false, maxLines = 1, style = MaterialTheme.typography.labelSmall)
        }
    }
}

@Composable
private fun SongCount(place: Int, p: Played, most: Int, onClick: () -> Unit) = Column {
    ItemRow(
        p.play.title, p.play.artist,
        lead = {
            Text("$place", Modifier.width(28.dp), color = Colors.text3, textAlign = TextAlign.Center)
            CoverImage(p.play.thumb, 200, Modifier.size(46.dp), 6.dp)
        },
        trail = { OneLine(count(p.times, "play"), Modifier.padding(end = 8.dp), Colors.text2, small = true) },
        onClick = onClick,
    )
    Box(Modifier.padding(start = 96.dp, end = 8.dp, bottom = 4.dp).fillMaxWidth().height(3.dp).clip(RoundedCornerShape(2.dp)).background(Colors.active)) {
        Box(Modifier.fillMaxWidth(p.times.toFloat() / most).fillMaxHeight().background(Colors.accent))
    }
}

/** This year, or in the first fortnight of January still the last one. */
private fun recapYear(): Int = LocalDate.now().let { if (it.monthValue == 1 && it.dayOfMonth < 15) it.year - 1 else it.year }

private class Recap(val stats: Stats, val picture: Bitmap, val text: String)

private fun readRecap(model: AppModel, year: Int): Recap? {
    val zone = ZoneId.systemDefault()
    val now = ZonedDateTime.now()
    // (a year that's over ends with its last day)
    val end = if (year == now.year) now else LocalDate.of(year, 12, 31).atTime(LocalTime.MAX).atZone(zone)
    val s = readStats(model, Period.YEAR, end)
    val artist = s.artists.firstOrNull() ?: return null
    fun picture(path: String, size: Int) = if (path.isEmpty()) null else try {
        decode(model.parts.plex.photo(path, size), size)
    } catch (e: IOException) {
        null
    }
    val songs = s.songs.take(4)
    val soFar = year == now.year && now.monthValue < 12
    val card = RecapCard(
        if (soFar) "MY YEAR IN MUSIC SO FAR" else "MY YEAR IN MUSIC", "$year", artist.play.artist, count(artist.times, "play"),
        listOf(hours(s.seconds) to "of music", "%,d".format(s.songs.size) to "different songs"),
        songs.map { "${it.play.title} · ${it.play.artist}" },
    )
    val drawn = card.draw(picture(artist.play.thumb, 900), songs.map { picture(it.play.thumb, 200) })
    return Recap(s, drawn, "My $year in music: ${hours(s.seconds)}, and ${artist.play.artist} most of all.")
}

@Composable
fun RecapPage(model: AppModel) {
    val year = recapYear()
    val read = { readRecap(model, year) }
    val recap by model.load("recap/$year", read = read).collectAsState()
    LaunchedEffect(Unit) { model.refreshAfter(10, "recap/$year", read) }
    val context = LocalContext.current
    Loaded(recap, { model.reload("recap/$year", read) }) { r ->
        if (r == null) {
            Empty("Nothing played in $year yet. Your recap fills up as you listen.")
            return@Loaded
        }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(gap), horizontalAlignment = Alignment.CenterHorizontally) {
            Image(
                r.picture.asImageBitmap(), r.text,
                Modifier.widthIn(max = 420.dp).fillMaxWidth().aspectRatio(r.picture.width.toFloat() / r.picture.height).clip(RoundedCornerShape(22.dp)),
            )
            Row(Modifier.padding(top = 16.dp), Arrangement.spacedBy(10.dp)) {
                Button({ model.act { share(context, model.io { jpeg(r.picture) }, "My $year in music", r.text) } }) {
                    Icon(Icons.Share, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Share picture")
                }
                val top = r.stats.songs.take(25).map { it.play.key }
                FilledTonalButton({ model.act { model.createPlaylist("My $year top songs", model.io { model.parts.library.songs(top) }) } }) { Text("Save top ${top.size}") }
            }
            Text("Save makes a playlist of your top songs in Plex.", Modifier.padding(12.dp), color = Colors.text3, style = MaterialTheme.typography.bodySmall)
        }
    }
}

/** A mix's card: the picture of the artist it's made around, and who else is in it. */
@Composable
fun MixCard(m: Mix, onClick: () -> Unit) = Tile(m.title, m.artists, m.thumb, Modifier.width(168.dp), onClick = onClick)

@Composable
fun MixPageView(model: AppModel, m: Mix) {
    val key = "mix/${m.songs.hashCode()}"
    val context = LocalContext.current
    val read = { model.parts.library.songs(m.songs) }
    val songs by model.load(key, read = read).collectAsState()
    val list = (songs as? Load.Ready)?.value
    var menu by androidx.compose.runtime.remember { mutableStateOf(false) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(gap)) {
        item {
            Header(
                m.title, m.thumb,
                listOf(if (list == null) count(m.songs.size, "song") else "${count(list.size, "song")} • ${length(list.sumOf { it.durationMs } / 1000)}", m.artists),
                onPlay = list?.ifEmpty { null }?.let { { model.player.play(it) } },
                onShuffle = list?.ifEmpty { null }?.let { { model.player.play(it, null, shuffle = true) } },
                onMenu = { menu = true },
            )
        }
        if (list == null) item { Loaded(songs, { model.reload(key, read) }) {} }
        else itemsIndexed(list, key = { _, t -> t.key }) { i, t -> SongRow(model, t) { model.player.play(list, i) } }
    }
    if (menu) {
        Menu(
            m.title, m.artists,
            listOf(
                MenuItem(Icons.Queue, "Play next") { list?.let(model::queueNext) },
                MenuItem(Icons.Plus, "Add to queue") { list?.let(model::queueLast) },
                MenuItem(Icons.Playlist, "Save as a playlist") { list?.let { model.createPlaylist(m.title, it) } },
                MenuItem(Icons.Share, "Share the song list") { list?.let { l -> shareText(context, songList(m.title, l.map { it.music() })) } },
                MenuItem(Icons.People, "Share with a friend") { model.giving = Gift(m.title, one = false) { m.songs } },
            ),
            { menu = false },
        )
    }
}
