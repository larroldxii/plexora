package com.plexora.core

import java.net.URLDecoder
import java.net.URLEncoder

enum class PlayedRule { ANY, NEVER, IDLE, LATELY, OFTEN }

enum class SmartOrder(val title: String, internal val sort: String) {
    RANDOM("Shuffled", "random"),
    RATING("Highest rated first", "userRating:desc"),
    PLAYS("Most played first", "viewCount:desc"),
    OLDEST("Longest since played first", "lastViewedAt:asc"),
    ADDED("Newest first", "addedAt:desc"),
}

data class Genre(val key: String, val title: String)

/** The rules of a smart playlist, which Plex keeps filled by itself. 0, null or empty: any. */
data class SmartRules(
    /** At least this many stars, 1 to 5. */
    val stars: Int = 0,
    val genre: Genre? = null,
    val fromYear: Int = 0,
    val toYear: Int = 0,
    val played: PlayedRule = PlayedRule.ANY,
    /** Days for [PlayedRule.IDLE] and [PlayedRule.LATELY], times for [PlayedRule.OFTEN]. */
    val playedNumber: Int = 0,
    /** Added in the last this many days. */
    val addedDays: Int = 0,
    val order: SmartOrder = SmartOrder.RANDOM,
    /** Another order, set in another Plex app, as Plex has it (empty: none). It goes before [order]. */
    val ownOrder: String? = null,
    val limit: Int = 100,
) {
    /** What it's called unless it's given a name. */
    val name: String
        get() = listOf(
            genre?.title.orEmpty(),
            when {
                fromYear > 0 && toYear > 0 -> if (fromYear == toYear) "$fromYear" else "$fromYear to $toYear"
                fromYear > 0 -> "$fromYear on"
                toYear > 0 -> "Up to $toYear"
                else -> ""
            },
            if (stars == 5) "5 stars" else if (stars == 1) "1 star and up" else if (stars > 0) "$stars stars and up" else "",
            when (played) {
                PlayedRule.ANY -> ""
                PlayedRule.NEVER -> "Never played"
                PlayedRule.IDLE -> "Not played lately"
                PlayedRule.LATELY -> "Played lately"
                PlayedRule.OFTEN -> "Most played"
            },
            if (addedDays > 0) "Added lately" else "",
        ).filter { it.isNotEmpty() }.joinToString(", ").ifEmpty { "Shuffled library" }

    /** As Plex's filters: "userRating>>=7" is "more than 7, of 10". */
    internal fun filters(): List<Pair<String, String>> = buildList {
        if (fromYear > 0 && toYear in 1 until fromYear) throw PlexException("The first year is after the last one.")
        if (stars > 0) add("userRating>>" to "${stars.coerceAtMost(5) * 2 - 1}")
        genre?.let { add("album.genre" to it.key) }
        if (fromYear > 0) add("album.year>>" to "${fromYear - 1}")
        if (toYear > 0) add("album.year<<" to "${toYear + 1}")
        val ago = "-${playedNumber.coerceAtLeast(1)}d"
        when (played) {
            PlayedRule.ANY -> {}
            PlayedRule.NEVER -> add("viewCount" to "0")
            // (a song never played has no last time, so it's asked for beside it)
            PlayedRule.IDLE -> addAll(listOf("push" to "1", "lastViewedAt<<" to ago, "or" to "1", "viewCount" to "0", "pop" to "1"))
            PlayedRule.LATELY -> add("lastViewedAt>>" to ago)
            PlayedRule.OFTEN -> add("viewCount>>" to "${playedNumber.coerceAtLeast(1) - 1}")
        }
        if (addedDays > 0) add("addedAt>>" to "-${addedDays}d")
    }

    /** The address of its songs, as a playlist keeps it. */
    internal fun address(section: String): String {
        val q = listOf("type" to "10", "sort" to (ownOrder ?: order.sort)).filter { it.second.isNotEmpty() } + filters() + if (limit > 0) listOf("limit" to "$limit") else emptyList()
        return "/library/sections/$section/all?" + q.joinToString("&") { (k, v) -> "$k=" + URLEncoder.encode(v, "UTF-8").replace("+", "%20") }
    }

    internal companion object {
        private val idle = listOf("push", "lastViewedAt<<", "or", "viewCount", "pop")

        /**
         * A playlist's own rules, from the address Plex keeps ("content": the address of its songs, encoded
         * once more behind "library://x/directory/"), after the library they're for. The genre has no title yet.
         * Null when there's anything in them that [SmartRules] can't say, so that saving never drops a rule set
         * in another Plex app. (core/src/smart.rs has the same.)
         */
        internal fun read(content: String): Pair<String, SmartRules>? {
            val at = "/library/sections/"
            val whole = if (at in content) content else decode(content)
            val section = whole.substringAfter(at, "").substringBefore("/all?", "")
            if (section.isEmpty() || !section.all { it in '0'..'9' }) return null
            var r = SmartRules(ownOrder = "", limit = 0)
            var ofSongs = false
            val left = ArrayList<Pair<String, String>>()
            for (part in whole.substringAfter(at).substringAfter("/all?").split('&').filter { it.isNotEmpty() }) {
                if ('=' !in part) return null
                val v = decode(part.substringAfter('='))
                when (val k = decode(part.substringBefore('=')).removePrefix("track.")) {
                    "type" -> ofSongs = v == "10"
                    "limit" -> r = r.copy(limit = v.number() ?: return null)
                    "sort" -> r = SmartOrder.entries.find { it.sort == v }?.let { r.copy(order = it, ownOrder = null) } ?: r.copy(ownOrder = v)
                    // (rules side by side all count anyway)
                    "and" -> {}
                    else -> left += k to v
                }
            }
            if (!ofSongs) return null
            // "Not lately, or never" is a group of its own.
            val i = left.windowed(5).indexOfFirst { w -> w.map { it.first } == idle && w[3].second == "0" }
            if (i >= 0) {
                r = r.copy(played = PlayedRule.IDLE, playedNumber = days(left[i + 1].second) ?: return null)
                left.subList(i, i + 5).clear()
            }
            // One around everything changes nothing. (Any other is refused below.)
            if (left.size > 1 && left.first().first == "push" && left.last().first == "pop") {
                left.removeAt(left.lastIndex)
                left.removeAt(0)
            }
            for ((k, v) in left) {
                val n = v.number()
                val any = r.played == PlayedRule.ANY
                // (each once: Plex would want both of two)
                r = when {
                    k == "userRating>>" && r.stars == 0 && n != null && n % 2 == 1 && n < 10 -> r.copy(stars = (n + 1) / 2)
                    k == "album.genre" && r.genre == null && n != null -> r.copy(genre = Genre(v, ""))
                    k == "album.year>>" && r.fromYear == 0 && n in 1899..2099 -> r.copy(fromYear = n!! + 1)
                    k == "album.year<<" && r.toYear == 0 && n in 1901..2101 -> r.copy(toYear = n!! - 1)
                    k == "viewCount" && any && n == 0 -> r.copy(played = PlayedRule.NEVER)
                    k == "viewCount>>" && any && n != null -> r.copy(played = PlayedRule.OFTEN, playedNumber = n + 1)
                    k == "lastViewedAt>>" && any -> r.copy(played = PlayedRule.LATELY, playedNumber = days(v) ?: return null)
                    k == "addedAt>>" && r.addedDays == 0 -> r.copy(addedDays = days(v) ?: return null)
                    else -> return null
                }
            }
            return section to r
        }

        private fun String.number() = takeIf { s -> s.isNotEmpty() && s.length < 9 && s.all { it in '0'..'9' } }?.toInt()

        private fun days(v: String) = v.takeIf { it.startsWith('-') && it.endsWith('d') }?.drop(1)?.dropLast(1)?.number()?.takeIf { it > 0 }

        private fun decode(v: String): String = try {
            URLDecoder.decode(v.replace("+", "%2B"), "UTF-8")
        } catch (e: IllegalArgumentException) {
            v
        }
    }
}
