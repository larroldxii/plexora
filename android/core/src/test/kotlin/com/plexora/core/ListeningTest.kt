package com.plexora.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale
import kotlin.random.Random

class ListeningTest {
    private fun list(items: List<String>) = """{"MediaContainer":{"Metadata":[${items.joinToString(",")}]}}"""
    private val zone = ZoneId.of("America/Chicago")
    private val now = ZonedDateTime.of(2026, 3, 11, 9, 0, 0, 0, zone)

    @Test
    fun keepsWhatWasPlayedHerePerServer() {
        val file = File(tempDir(), "played.json")
        var server = "a"
        val p = PlayedLately(file) { server }
        p.note(song(1), 10)
        p.note(song(2), 20)
        p.note(song(2), 30)
        assertEquals(listOf("2" to 30L, "1" to 10L), p.songs.map { it.track.key to it.at })
        assertEquals(p.songs, PlayedLately(file) { "a" }.songs)
        server = "b"
        assertEquals(emptyList<Heard>(), p.songs)
        for (i in 1..150) p.note(song(i), i.toLong())
        assertEquals(100, p.songs.size)
        assertEquals("150", p.songs[0].track.key)
    }

    @Test
    fun readsHistoryUntilItIsTooOld() = FakePlex { r ->
        val start = r.param("X-Plex-Container-Start")!!.toInt()
        list((start until minOf(start + 1000, 2500)).map { """{"type":"${if (it == 3) "episode" else "track"}","key":"/library/metadata/$it","title":"T","viewedAt":${10_000 - it},"parentKey":"/library/metadata/7"}""" })
    }.use {
        val h = PlayHistory(it.client())
        val some = h.since(8800)
        assertEquals(1200, some.size)
        assertEquals("0", some[0].key)
        assertEquals("7", some[0].albumKey)
        assertEquals(2, it.asked.size)
        assertEquals("1", it.asked[0].param("accountID"))
        assertEquals(2499, h.since(0).size)
    }

    private fun play(key: Int, at: ZonedDateTime, artist: String = "A") = Play("$key", "T$key", artist, "", "Al", "9", at.toEpochSecond(), "")

    @Test
    fun addsUpTheStats() {
        val plays = listOf(play(1, now), play(1, now.minusDays(1)), play(2, now.withDayOfMonth(1).withMonth(1), "B"), play(3, now.minusYears(2)))
        val lengths = mapOf("1" to 60_000L, "2" to 120_000L)
        val year = statsOf(plays.take(3), lengths, Period.YEAR, now, Locale.US)
        assertEquals(240, year.seconds)
        assertEquals(listOf("1" to 2, "2" to 1), year.songs.map { it.play.key to it.times })
        assertEquals("A", year.artists[0].play.artist)
        assertEquals(12, year.bars.size)
        assertEquals(Bar("January", "J", 120), year.bars[0])
        assertEquals(Bar("March", "M", 120), year.bars[2])
        val all = statsOf(plays, lengths, Period.ALL, now, Locale.US)
        assertEquals(listOf("2024", "2025", "2026"), all.bars.map { it.name })
        assertEquals(210, all.bars[0].seconds)
        val week = statsOf(plays.take(2), lengths, Period.WEEK, now, Locale.US)
        assertEquals(listOf(0L, 0, 0, 0, 0, 60, 60), week.bars.map { it.seconds })
        assertEquals("Wednesday 11 March", week.bars.last().name)
        assertEquals(ZonedDateTime.of(2026, 3, 5, 0, 0, 0, 0, zone).toEpochSecond(), Period.WEEK.start(now))
        assertEquals(30, statsOf(plays, lengths, Period.MONTH, now, Locale.US).bars.size)
    }

    private fun s(key: Int, artist: Int = 5, album: Int = 50, more: String = "") =
        """{"ratingKey":"$key","title":"T$key","grandparentRatingKey":"$artist","parentRatingKey":"$album"$more,"Media":[{"audioCodec":"mp3","Part":[{"key":"/p/$key"}]}]}"""

    private fun dj(answer: (String, (String) -> String?) -> String?, test: (GuestDj, FakePlex) -> Unit) = FakePlex { r ->
        answer(r.requestUrl!!.encodedPath) { r.param(it) }
    }.use { test(GuestDj(it.client(), File(tempDir(), "dj.json"), Random(1)), it) }

    @Test
    fun theDjPicksSongsThatSoundAlike() = dj({ path, _ ->
        when {
            path.endsWith("/nearest") -> list(listOf(s(1), s(2), s(3, more = ""","userRating":4"""), s(4, artist = 6)))
            else -> list(listOf(s(path.substringAfterLast('/').toInt())))
        }
    }) { dj, plex ->
        // 2 was played lately, 3 is rated low, and 1 is the song itself.
        assertEquals("4", dj.pick(DjMode.TWIN, "1", null, setOf("2"))?.key)
        assertNull(dj.pick(DjMode.TWIN, "1", null, setOf("2", "4")))
        assertEquals("50", plex.asked.first { "nearest" in it.path!! }.param("excludeParentID"))
    }

    @Test
    fun theDjBridgesTwoSongs() = dj({ path, param ->
        when {
            path.endsWith("/computePath") -> list(listOf(s(1), s(11), s(12), s(13), s(2))).takeIf { param("startID") == "1" && param("endID") == "2" }
            path.endsWith("/nearest") -> null
            else -> list(listOf(s(path.substringAfterLast('/').toInt())))
        }
    }) { dj, _ ->
        assertEquals("12", dj.pick(DjMode.BRIDGE, "1", "2", emptySet())?.key)
        assertNull(dj.pick(DjMode.BRIDGE, "1", null, emptySet()))
    }

    @Test
    fun theDjFallsBackToTheLibrary() = dj({ path, param ->
        when {
            path.endsWith("/nearest") -> list(emptyList())
            path.endsWith("/allLeaves") -> list(listOf(s(1), s(20), s(21, album = 51)))
            path == "/library/sections/1/all" -> if (param("album.year>>") == "1986") list(listOf(s(30))) else if (param("userRating>>") == "7") list(listOf(s(31))) else null
            else -> list(listOf(s(path.substringAfterLast('/').toInt(), more = ""","parentYear":1990""")))
        }
    }) { dj, _ ->
        assertEquals("30", dj.pick(DjMode.ERA, "1", null, emptySet())?.key)
        assertEquals("31", dj.pick(DjMode.FAVORITES, "1", null, emptySet())?.key)
        assertEquals("21", dj.pick(DjMode.ARTIST, "1", null, emptySet())?.key)
        assertEquals("20", dj.pick(DjMode.ARTIST, "1", null, setOf("21"))?.key)
        assertNull(dj.pick(DjMode.REDISCOVER, "1", null, emptySet()))
    }

    @Test
    fun theQueueKnowsTheDjsSongs() {
        val q = Queue().play(listOf(song(1), song(2))).addFromDj(song(9))
        assertEquals(listOf("1", "9", "2"), q.items.map { it.track.key })
        assertEquals(listOf(false, true, false), q.items.map { it.dj })
        assertEquals(listOf("1", "2"), q.withoutDj().items.map { it.track.key })
        assertEquals(q, q.jump(q.items[1].id).withoutDj().copy(index = 0))
    }

    @Test
    fun makesTheDaysMixesOnce() = FakePlex { r ->
        val path = r.requestUrl!!.encodedPath
        when {
            path == "/library/sections/1/albums" -> list((1..12).map { """{"ratingKey":"${100 + it}","title":"Al$it","parentTitle":"Artist $it","parentRatingKey":"$it","leafCount":10,"Genre":[{"tag":"${if (it % 2 == 0) "Rock" else "Pop"}"}]}""" })
            path == "/library/sections/1/all" -> list((0 until 120).map { """{"ratingKey":"${1000 + it}","title":"T$it","grandparentTitle":"Artist ${it / 10 + 1}","grandparentRatingKey":"${it / 10 + 1}","parentRatingKey":"${101 + it / 10}","viewCount":${it % 7}}""" })
            path.endsWith("/nearest") -> list((0 until 10).map { s(5000 + it, artist = 70) })
            else -> list(listOf("""{"thumb":"/photo"}"""))
        }
    }.use {
        val c = it.client()
        val library = Library(c, File(tempDir(), "albums.json"))
        val file = File(tempDir(), "mixes.json")
        val mixes = Mixes(c, library, file).of(20_000)
        assertEquals(3, mixes.size)
        for (m in mixes) {
            assertTrue(m.songs.size in 8..50)
            assertEquals(m.songs.distinct(), m.songs)
            assertEquals("/photo", m.thumb)
            assertTrue(m.title.endsWith(" Mix"))
        }
        val asked = it.asked.size
        assertEquals(mixes, Mixes(c, library, file).of(20_000))
        assertEquals(asked, it.asked.size)
        assertTrue(mixes != Mixes(c, library, file).of(20_000, anew = true))
    }

    private fun by(key: Int, artist: Int, more: String = "") = s(key, artist, 900, ""","grandparentTitle":"A$artist"$more""")

    /** What Plex says about the songs asked for by key. */
    private fun whole(path: String) = list(path.substringAfterLast('/').split(',').map { by(it.toInt(), it.toInt() % 100) })

    private fun like(key: String, answer: (String) -> String?, test: (Likes, FakePlex) -> Unit) = FakePlex { r -> answer(r.requestUrl!!.encodedPath) }.use {
        val c = it.client()
        test(SongsLike(c, Library(c, File(tempDir(), "albums.json")), Random(1)).of(key), it)
    }

    @Test
    fun makesAQueueOfSongsLikeOne() = like("100", { path ->
        // 100 songs by 20 artists, one of them rated low.
        if (path.endsWith("/nearest")) list((0 until 100).map { by(1000 + it / 20 * 100 + it % 20, it % 20, if (it == 0) ""","userRating":4""" else "") }) else whole(path)
    }) { l, plex ->
        assertTrue(l.alike)
        assertEquals(50, l.songs.size)
        assertEquals("100", l.songs[0].key)
        assertTrue(l.songs.none { it.key == "1000" })
        // (only the last few can run out of others to put between)
        assertTrue(l.songs.zipWithNext().count { (a, b) -> a.artist == b.artist } <= 2)
        assertTrue(l.songs.groupBy { it.artist }.all { it.value.size <= 3 })
        assertEquals("900", plex.asked.first { "nearest" in it.path!! }.param("excludeParentID"))
    }

    private fun near(keys: List<String>, answer: (String) -> String?, test: (MixFinder.Near, FakePlex) -> Unit) = FakePlex { r -> answer(r.requestUrl!!.encodedPath) }.use {
        val c = it.client()
        val library = Library(c, File(tempDir(), "albums.json"))
        test(MixFinder(c, library, SongsLike(c, library, Random(1)), MixFactsStore(File(tempDir(), "mixing.json")) { "s" }, Random(1)).near(keys), it)
    }

    @Test
    fun findsSongsToListenToForAMix() = near(listOf("1", "2"), { path ->
        when (path) {
            "/library/metadata/1/nearest" -> list(listOf(by(10, 1), by(2, 1), by(11, 1)))
            "/library/metadata/2/nearest" -> list(listOf(by(20, 1), by(12, 1, ""","userRating":4"""), by(10, 1), by(21, 1)))
            else -> whole(path)
        }
    }) { n, plex ->
        assertTrue(n.alike)
        assertEquals(listOf("10", "20", "11", "21"), n.songs.map { it.key })
        assertEquals("100", plex.asked.first { "nearest" in it.path!! }.param("limit"))
    }

    @Test
    fun songsLikeOneWithoutSonicAnalysisShareItsArtistAndGenre() = like("107", { path ->
        when {
            path.endsWith("/nearest") -> null
            path == "/library/metadata/7/allLeaves" -> list((1..20).map { by(it * 100 + 7, 7) })
            path == "/library/metadata/900" -> list(listOf("""{"ratingKey":"900","Genre":[{"id":12,"tag":"Rock"}]}"""))
            path == "/library/sections/1/all" -> list((0 until 60).map { by(5000 + it, it) })
            else -> whole(path)
        }
    }) { l, plex ->
        assertTrue(!l.alike)
        assertEquals(25, l.songs.size)
        assertEquals(8, l.songs.count { it.artist == "A7" })
        assertEquals("12", plex.asked.first { it.path!!.startsWith("/library/sections/1/all") }.param("album.genre"))
    }

    @Test
    fun picksSongsLikeOneForAPlaylist() = FakePlex { r ->
        val path = r.requestUrl!!.encodedPath
        when {
            // 60 songs like the first; one more like the song that's added, and one there twice.
            path == "/library/metadata/100/nearest" -> list((0 until 60).map { by(1000 + it, it) })
            path.endsWith("/nearest") -> list(listOf(by(1003, 3), by(5077, 77), by(100, 0)))
            path.endsWith("/allLeaves") || path.startsWith("/library/sections/") -> list(emptyList())
            else -> whole(path)
        }
    }.use {
        val c = it.client()
        val seed = song(100)
        val p = SongPicker(SongsLike(c, Library(c, File(tempDir(), "albums.json")), Random(1)), seed, Random(1))
        val first = List(49) { p.next()!! }
        assertTrue(p.alike)
        assertTrue(first.map { t -> t.key }.let { k -> k != k.sorted() && seed.key !in k })
        p.added(first[5])
        // (those like the song that was added, then what's left of the first one's)
        assertEquals("5077", p.next()!!.key)
        val rest = generateSequence { p.next() }.toList()
        assertEquals(11, rest.size)
        assertEquals(61, (first + rest).distinctBy { t -> t.key }.size + 1)
        assertNull(p.next())
        assertTrue(it.asked.last { r -> "/library/metadata/100/nearest" in r.path!! }.param("limit")!!.toInt() > 200)
        // For a playlist that's there already: like several of its songs, and none of them.
        val have = first.take(10) + seed
        it.asked.clear()
        val more = SongPicker(SongsLike(c, Library(c, File(tempDir(), "albums.json")), Random(1)), seed, Random(1), have)
        val found = generateSequence { more.next() }.toList().map { t -> t.key }
        assertEquals(51, found.toSet().size)
        assertEquals(51, found.size)
        assertTrue(found.none { k -> have.any { t -> t.key == k } })
        assertEquals(have.map { t -> t.key }.toSet(), it.asked.filter { r -> r.path!!.substringBefore('?').endsWith("/nearest") }.map { r -> r.path!!.split('/')[3] }.toSet())
    }

    @Test
    fun goesBackToAnEarlierQueue() {
        val was = Queue(repeat = Repeat.ALL).play(listOf(song(1), song(2)), 1)
        val back = was.play(listOf(song(9))).copy(repeat = Repeat.ONE).backTo(was)
        assertEquals(was.items, back.items)
        assertEquals(1 to Repeat.ALL, back.index to back.repeat)
        assertEquals(4, back.addLast(listOf(song(3))).items.last().id)
    }

    @Test
    fun goesOnWithOtherSongs() {
        val q = Queue().play(listOf(song(1), song(2), song(3)), 1, shuffle = true)
        val on = q.goOnWith(listOf(song(8), song(9)))
        assertEquals(listOf("2", "8", "9"), on.items.map { it.track.key })
        assertEquals(q.current, on.current)
        assertTrue(!on.shuffled)
        assertEquals(3, on.items.distinctBy { it.id }.size)
    }
}
