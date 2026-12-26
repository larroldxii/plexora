package com.plexora.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import java.time.ZonedDateTime
import java.time.format.TextStyle
import java.time.temporal.ChronoUnit
import java.util.Locale

/** A song played on this device, and when (seconds since 1970). */
@Serializable
data class Heard(val track: Track, val at: Long)

/** The songs played here lately, newest first. They belong to one server; another's start afresh. */
class PlayedLately(private val file: File, private val server: () -> String) {
    @Serializable
    private data class Kept(val server: String, val songs: List<Heard>)

    private var kept = try {
        json.decodeFromString<Kept>(file.readText())
    } catch (e: IOException) {
        Kept("", emptyList())
    } catch (e: IllegalArgumentException) {
        Kept("", emptyList())
    }

    val songs: List<Heard> @Synchronized get() = kept.songs.takeIf { kept.server == server() }.orEmpty()

    /** The same song again straight after only moves its time. */
    @Synchronized
    fun note(t: Track, at: Long): List<Heard> {
        val before = songs.let { if (it.firstOrNull()?.track?.key == t.key) it.drop(1) else it }
        return replace(listOf(Heard(t.copy(playlistItemId = ""), at)) + before)
    }

    @Synchronized
    fun replace(songs: List<Heard>): List<Heard> {
        kept = Kept(server(), songs.take(MOST))
        try {
            writeAtomic(file, json.encodeToString(Kept.serializer(), kept))
        } catch (e: IOException) {
            // Out of space, say: it's kept until the app closes.
        }
        return kept.songs
    }

    private companion object {
        const val MOST = 100
    }
}

/** One play from Plex's history, by any Plex app. */
data class Play(
    val key: String,
    val title: String,
    val artist: String,
    val artistKey: String,
    val album: String,
    val albumKey: String,
    /** Seconds since 1970. */
    val at: Long,
    val thumb: String,
)

/** What was played under the owner's account on the server. */
class PlayHistory(private val plex: PlexClient) {
    /** The plays since then (0 for all of them), newest first. */
    fun since(since: Long): List<Play> {
        val out = ArrayList<Play>()
        var start = 0
        while (true) {
            val items = plex.itemsOf(
                plex.get(
                    "/status/sessions/history/all",
                    "sort" to "viewedAt:desc", "accountID" to OWNER, "librarySectionID" to plex.section,
                    "X-Plex-Container-Start" to "$start", "X-Plex-Container-Size" to "$PAGE",
                ),
            )
            val plays = items.filter { it["type"].text == "track" }.map(::play)
            // (one with no time could be from any time, so it doesn't end the reading)
            val old = plays.indexOfFirst { since > 0 && it.at in 1 until since }
            out += if (old < 0) plays else plays.take(old)
            start += items.size
            if (old >= 0 || items.size < PAGE || out.size >= MOST) return out
        }
    }

    private fun play(t: JsonElement): Play {
        fun key(rating: String, path: String) = t[rating].text.ifEmpty { t[path].text.substringAfterLast('/') }
        return Play(
            key = key("ratingKey", "key"),
            title = t["title"].text,
            artist = t["grandparentTitle"].text,
            artistKey = key("grandparentRatingKey", "grandparentKey"),
            album = t["parentTitle"].text,
            albumKey = key("parentRatingKey", "parentKey"),
            at = t["viewedAt"].long,
            thumb = listOf("parentThumb", "thumb", "grandparentThumb").map { t[it].text }.firstOrNull { it.isNotEmpty() }.orEmpty(),
        )
    }

    private companion object {
        /** Plex numbers the owner's account on their own server 1. */
        const val OWNER = "1"
        const val PAGE = 1000
        const val MOST = 40_000
    }
}

enum class Period {
    WEEK, MONTH, YEAR, ALL;

    /** When it starts, in seconds since 1970. A week and a month end today; a year starts in January. */
    fun start(now: ZonedDateTime): Long = when (this) {
        WEEK, MONTH -> now.toLocalDate().minusDays(days - 1L).atStartOfDay(now.zone).toEpochSecond()
        YEAR -> LocalDate.of(now.year, 1, 1).atStartOfDay(now.zone).toEpochSecond()
        ALL -> 0
    }

    internal val days: Int get() = if (this == WEEK) 7 else 30
}

/** Something played a number of times; [play] is one of them. */
data class Played(val play: Play, val times: Int)

/** Listening time in a day, month or year. [label] is short enough to go under a bar. */
data class Bar(val name: String, val label: String, val seconds: Long)

data class Stats(
    val seconds: Long,
    val plays: Int,
    val songs: List<Played>,
    val artists: List<Played>,
    val albums: List<Played>,
    val bars: List<Bar>,
)

/**
 * Totals, what was played most, and the listening time over the period ending [now]. [lengths] has
 * the songs' lengths in milliseconds; one that's gone from the library counts 3½ minutes.
 */
fun statsOf(plays: List<Play>, lengths: Map<String, Long>, period: Period, now: ZonedDateTime, locale: Locale = Locale.getDefault()): Stats {
    fun seconds(p: Play) = lengths[p.key]?.takeIf { it > 0 }?.let { it / 1000 } ?: 210
    fun rank(by: (Play) -> String) = plays.groupBy(by).filterKeys { it.isNotEmpty() }.values
        .map { Played(it[0], it.size) }.sortedByDescending { it.times }
    fun date(p: Play) = Instant.ofEpochSecond(p.at).atZone(now.zone).toLocalDate()

    val dated = plays.filter { it.at > 0 }.map { date(it) to seconds(it) }
    fun bars(places: List<Triple<String, String, Int>>, place: (LocalDate) -> Int): List<Bar> {
        val sums = dated.groupBy({ place(it.first) }, { it.second }).mapValues { it.value.sum() }
        return places.map { (name, label, at) -> Bar(name, label, sums[at] ?: 0) }
    }
    val today = now.toLocalDate()
    val bars = when (period) {
        Period.YEAR -> bars(
            java.time.Month.entries.map { Triple(it.getDisplayName(TextStyle.FULL_STANDALONE, locale), it.getDisplayName(TextStyle.NARROW_STANDALONE, locale), it.value) },
        ) { if (it.year == now.year) it.monthValue else 0 }
        Period.ALL -> {
            val first = (dated.minOfOrNull { it.first.year } ?: now.year).coerceIn(now.year - 9, now.year)
            bars((first..now.year).map { Triple("$it", "’%02d".format(Locale.ROOT, it % 100), it) }) { it.year }
        }
        else -> {
            val start = today.minusDays(period.days - 1L)
            val name = java.time.format.DateTimeFormatter.ofPattern("EEEE d MMMM", locale)
            bars(
                (0 until period.days).map { i ->
                    val d = start.plusDays(i.toLong())
                    val label = if (period == Period.WEEK) d.dayOfWeek.getDisplayName(TextStyle.NARROW, locale) else if (i % 5 == 4) "${d.dayOfMonth}" else ""
                    Triple(d.format(name), label, i)
                },
            ) { ChronoUnit.DAYS.between(start, it).toInt() }
        }
    }
    return Stats(plays.sumOf(::seconds), plays.size, rank { it.key }, rank { it.artistKey.ifEmpty { it.artist } }, rank { it.albumKey }, bars)
}
