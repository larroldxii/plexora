package com.plexora.core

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
            if (stars == 5) "5 stars" else if (stars > 0) "$stars stars and up" else "",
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
        val q = listOf("type" to "10", "sort" to order.sort) + filters() + if (limit > 0) listOf("limit" to "$limit") else emptyList()
        return "/library/sections/$section/all?" + q.joinToString("&") { (k, v) -> "$k=" + URLEncoder.encode(v, "UTF-8").replace("+", "%20") }
    }
}
