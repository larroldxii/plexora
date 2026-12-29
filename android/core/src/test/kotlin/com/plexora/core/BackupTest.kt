package com.plexora.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.time.Instant

class BackupTest {
    @Test
    fun whatWasSavedComesBack() {
        val look = Look(accent = "#22c55e", base = "tint", colors = mapOf("dock" to "#ffe08a"), start = "playlists")
        val sound = SoundSettings(Transition.CROSSFADE, 5, Levelling.ALBUM, 320, 128, EqSettings(true, List(10) { it / 2f }, -3f, false, listOf(EqPreset("Car", List(10) { 1f }))))
        val pins = listOf(Pinned("album", "plex:103", "Harbour Lights", "Juno Field"), Pinned("artist", "Vela Park", "Vela Park"))
        val text = Backup(
            look, listOf(SavedLook("Beach", Look(base = "dim"))), "aurora", "aurora", "#ff0000", sound, DjSettings(DjMode.ERA, 2), pins, Favourites(listOf("900"), listOf("Vela Park")), mapOf("k:103" to "black"), mapOf("1061" to -750), AutoDownload(true, "mp3"),
            listOf(Music(true, "Undertow", "Vela Park", songs = 9, cover = "https://x.example/a.jpg?t=secret-token")), false,
            listOf(OwnPicture("banner", "image/png", byteArrayOf(1, 2, 3))), "0.8.0", "Android", Instant.parse("2026-12-26T12:00:00Z"),
            mixed = mapOf("900" to MixedLists.Mixed(true, mapOf("1>2" to MixAsk(MixStyle.RISE, 16)))),
        ).write(listOf("secret-token"))
        assertFalse("no sign-ins", "secret-token" in text)
        val b = Backup.read(text)
        assertEquals("the look", look.clean(), b.look)
        assertEquals("Beach", b.looks!!.single().name)
        assertEquals("dim", b.looks.single().look.base)
        assertEquals("the visualizer", listOf("aurora", "aurora", "#ff0000"), listOf(b.visual, b.lastVisual, b.visualColor))
        assertEquals("the sound", sound, b.sound)
        assertEquals("the DJ", DjSettings(DjMode.ERA, 2), b.dj)
        assertEquals("pins", pins, b.pins)
        assertEquals("favourites", Favourites(listOf("900"), listOf("Vela Park")), b.favourites)
        assertEquals("favourites kept downloaded", AutoDownload(true, "mp3"), b.auto)
        assertEquals("albums' colours", mapOf("k:103" to "black"), b.colors)
        assertEquals("mixed playlists", MixAsk(MixStyle.RISE, 16), b.mixed!!["900"]!!.own["1>2"])
        assertEquals("moved lyrics", mapOf("1061" to -750), b.shifts)
        assertEquals("wishes", listOf(Music(true, "Undertow", "Vela Park", songs = 9, cover = "https://x.example/a.jpg?t=")), b.wishes)
        assertEquals("lyrics", false, b.lyricsOnline)
        assertArrayEquals(byteArrayOf(1, 2, 3), b.pictures.single().bytes)
        assertEquals(Instant.parse("2026-12-26T12:00:00Z"), b.made)
    }

    /** One as the Tauri app writes it, with things only that one has. */
    @Test
    fun aBackupFromTheOtherAppIsRead() {
        val b = Backup.read(
            """{"app":"Plexora","backup":1,"version":"0.4.60","made":"2026-12-20T10:00:00.000Z","from":"Windows",
            "page":{"mh-custom":"{\"accent\":\"#EC4899\",\"side\":\"left\",\"home\":[{\"id\":\"flow\",\"on\":true},{\"id\":\"pinned\",\"on\":false},{\"id\":\"mixes\",\"on\":true}]}",
            "mh-viz":"off","mh-viz-color":"cover","mh-favs":"{\"pl\":[\"5\"],\"ar\":[],\"al\":[\"plex:7\",3]}","mh-np-colors":"{\"k:1\":\"#ABCDEF\",\"k:2\":\"red\"}",
            "mh-playback":"{\"transition\":\"gapless\",\"secs\":\"6\",\"ratings\":\"like\",\"level\":\"song\",\"qWifi\":0,\"qMobile\":256}",
            "mh-mix":"{\"5\":{\"on\":true,\"own\":{\"7>8\":{\"style\":\"cut\",\"beats\":0}}},\"6\":{\"on\":true,\"own\":{\"7>8\":{\"style\":\"later\"}}}}",
            "mh-dj":"{\"mode\":\"off\",\"every\":1}",
            "mh-pins":"[{\"t\":\"browse\",\"id\":\"browse:genre:5\",\"name\":\"Jazz\",\"sub\":\"\",\"icon\":\"tag\"},{\"t\":\"playlist\",\"id\":\"900\",\"name\":\"Kitchen\"}]"},
            "wish":[{"id":"song|a|b","kind":"song","title":"A","artist":"B","duration":200,"at":5,"cover":"javascript:x"}],"settings":{"lyrics_online":true},
            "pics":[{"key":"lib:x","type":"image/png","data":"AQID"},{"key":"avatar","type":"image/jpeg","data":"AQID"}]}""",
        )
        assertEquals("#ec4899", b.look!!.accent)
        assertFalse(b.look.home.first { it.id == "pinned" }.on)
        assertEquals(mapOf("5" to MixedLists.Mixed(true, mapOf("7>8" to MixAsk(MixStyle.CUT))), "6" to MixedLists.Mixed(true, mapOf("7>8" to MixAsk()))), b.mixed)
        assertEquals("the cover", "", b.visual)
        assertEquals("", b.visualColor)
        assertEquals(SoundSettings(Transition.GAPLESS, 6, Levelling.SONG, 0, 256), b.sound)
        assertNull(b.dj!!.mode)
        assertEquals(listOf("browse", "playlist"), b.pins!!.map { it.t })
        assertEquals(listOf(Music(false, "A", "B", seconds = 200.0)), b.wishes)
        assertEquals("avatar", b.pictures.single().key)
        assertEquals(Favourites(pl = listOf("5"), al = listOf("plex:7", "3")), b.favourites)
        assertEquals(mapOf("k:1" to "#abcdef"), b.colors)
        assertNull("what isn't in it stays as it is", b.looks)
    }

    @Test
    fun otherFilesAreRefused() {
        for (t in listOf("", "hello", "[]", """{"app":"Other","backup":1,"page":{}}""", """{"app":"Plexora","backup":2,"page":{}}""")) {
            assertThrows(t, IOException::class.java) { Backup.read(t) }
        }
    }

    @Test
    fun aPlaylistIsSavedForOtherTools() {
        val t = Track(key = "1", title = "Hello, \"World\"", artist = "A & B", album = "X", durationMs = 125_000)
        assertEquals("Track name,Artist name,Album,Playlist name,ISRC,Duration\r\n\"Hello, \"\"World\"\"\",A & B,X,My list,,2:05\r\n", playlistCsv("My list", listOf(t)))
        assertEquals("AC DC what", fileName("AC/DC: what?."))
        assertEquals("Playlist", fileName("???"))
    }

    @Test
    fun theLogHoldsNoSignIns() {
        val dir = File.createTempFile("log", "").apply { delete(); mkdirs() }
        val log = Log(File(dir, "plexora.log")) { listOf("accountTOKEN1") }
        log.add("servers", "GET https://192-168-1-5.abc.plex.direct:32400/x?X-Plex-Token=other&a=1 failed (accountTOKEN1)")
        repeat(3) { log.add("songs", "Can't reach 192.168.1.5") }
        log.add("songs", "back")
        val d = log.diagnostics(listOf("Plexora 1"))
        for (s in listOf("accountTOKEN1", "192", "=other")) assertFalse("$s is in\n$d", s in d)
        assertTrue(d, "that came 2 more times" in d && d.startsWith("Plexora 1") && d.trimEnd().endsWith("songs: back"))
    }

    @Test
    fun pinsAndSearchesAreKept() {
        val file = File.createTempFile("kept", ".json").apply { delete() }
        val words = List(14) { Searched("words", "w$it", "w$it") }
        KeptStore(file).keep(listOf(Pinned("artist", "A")), words.fold(emptyList<Searched>()) { l, s -> l.with(s) }.with(words[5]))
        val again = KeptStore(file)
        assertEquals("A", again.pins.single().id)
        assertEquals(12, again.searches.size)
        assertEquals("the last one is first", "w5", again.searches[0].id)
    }
}
