package com.plexora.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** What the Tauri app leaves, as its own code writes it. */
class OldAppTest {
    private fun song(n: Int, codec: String = "flac", more: String = "") = """{"key":"$n","item_id":"5$n","queue_item_id":"","title":"Song $n","artist":"Juno Field","album":"Harbour Lights","track":$n,"disc":1,
        "duration":201,"server_path":"/music/$n.$codec","local_path":"","in_library":false,"codec":"$codec","sample_rate":96000,"bit_depth":24,"bitrate":2900,"channels":2,"album_key":"103","liked":true,"rating":9.0,
        "stream_url":"http://10.0.0.2:32400/library/parts/$n/17/file.$codec?X-Plex-Client-Identifier=c&X-Plex-Token={plex-server-token}",
        "transcode_url":"http://10.0.0.2:32400/music/:/transcode/universal/start.mp3?path=%2Flibrary%2Fmetadata%2F$n&X-Plex-Token=t",
        "art_url":"http://10.0.0.2:32400/photo/:/transcode?width=300&height=300&minSize=1&upscale=1&url=%2Flibrary%2Fmetadata%2F103%2Fthumb%2F17&X-Plex-Token=t","art_hd_url":""$more}"""

    private val plex = PlexSettings(serverUrl = "http://10.0.0.2:32400", serverId = "srv", serverUrlBefore = "http://10.0.0.9:32400")
    private fun read(vararg kept: Pair<String, String>) = OldPage.read(mapOf(*kept), plex)

    @Test
    fun aSongKeepsWhatItNeeds() {
        val t = oldTrack(json.parseToJsonElement(song(7)))!!
        assertEquals(
            Track("7", "Song 7", "Juno Field", "Harbour Lights", "103", track = 7, disc = 1, durationMs = 201_000, part = "/library/parts/7/17/file.flac", codec = "flac", bitrate = 2900, sampleRate = 96000, bitDepth = 24, channels = 2, thumb = "/library/metadata/103/thumb/17", rating = 9),
            t,
        )
    }

    @Test
    fun whatPlayedPlaysOn() {
        val songs = (1..3).joinToString(",") { song(it, more = if (it == 2) ""","dj":"twin"""" else "") }
        val pos = """{"idx":2,"time":42,"shuffle":true,"repeat":"all","back":[],"fwd":[]}"""
        val (q, at) = read("mh-queue" to """{"server":"http://10.0.0.9:32400/","queue":[$songs],"order":[1,2,0]}""", "mh-pos" to pos).queue!!
        assertEquals(listOf("2", "3", "1"), q.items.map { it.track.key })
        assertEquals("3", q.current!!.track.key)
        assertEquals(42_000L, at)
        assertEquals(Repeat.ALL, q.repeat)
        assertEquals(listOf(true, false, false), q.items.map { it.dj })
        assertEquals(listOf("1", "2", "3"), q.unshuffle().items.map { it.track.key })
        assertEquals("a new song gets a number of its own", 4, q.addLast(listOf(q.items[0].track)).items.map { it.id }.distinct().size)
        assertNull("another server's", read("mh-queue" to """{"server":"http://10.0.0.7:32400","queue":[$songs],"order":[]}""").queue)
        assertNull(read("mh-queue" to "nonsense").queue)
    }

    @Test
    fun theRestOfThePageComesAlong() {
        val p = read(
            "mh-custom" to """{"accent":"#22c55e"}""", "mh-viz" to "aurora", "mh-lyrics" to "1", "mh-np-tab" to "history", "mh-share-fav" to "tidal", "mh-lan-intro" to "1",
            "mh-wish" to """[{"kind":"album","title":"Undertow","artist":"Vela Park","tracks":9,"cover":"https://x.example/a.jpg","url":"","at":5,"on":6,"have":{"album":{"id":"plex:1"}},"id":"x"},{"kind":"song","title":"Tide","artist":"Vela Park","duration":200,"at":4}]""",
            "mh-wish-sync" to "1", "mh-wish-tell" to "1", "mh-wish-gone" to """{"song|a|b":1700000000000}""",
            "mh-new-playlists" to """[{"key":"new-1","title":"Drive"}]""",
            "mh-searches" to """[{"k":"q","id":"rain","name":"Rain"},{"k":"album","id":"plex:103","name":"Harbour Lights","sub":"Album · Juno Field"},{"k":"artist","id":"Rain","name":"Rain"},{"k":"playlist","id":"900","name":"Focus"}]""",
            "mh-pop-uses" to """{"menu":{"Play next":3,"Share":1},"dj":{"Share":2}}""",
            "mh-history" to """{"server":"http://10.0.0.2:32400","list":[{"t":${song(7)},"at":1766000000}]}""",
        )
        assertEquals("#22c55e", p.backup.look!!.accent)
        assertEquals("aurora", p.backup.visual)
        assertEquals(listOf(true, "history", Service.TIDAL, true), listOf(p.lyrics, p.tab, p.shareFirst, p.homeNetworkAsked))
        assertEquals(
            WishState(listOf(Wish(true, "Undertow", "Vela Park", songs = 9, cover = "https://x.example/a.jpg", at = 5, on = 6, have = true), Wish(false, "Tide", "Vela Park", seconds = 200.0, at = 4)), true, true, mapOf("song|a|b" to 1700000000000)),
            p.wishes,
        )
        assertEquals(listOf(Draft("new-1", "Drive")), p.drafts)
        assertEquals(listOf("words rain", "album 103", "playlist 900"), p.searches.map { "${it.kind} ${it.id}" })
        assertEquals(mapOf("Play next" to 3, "Share" to 3), p.uses)
        assertEquals("7" to 1766000000L, p.played.single().let { it.track.key to it.at })
    }

    @Test
    fun nothingKeptIsFine() {
        val p = read()
        assertNull(p.backup.look)
        assertNull(p.wishes)
        assertNull(p.queue)
        assertTrue(p.played.isEmpty() && p.searches.isEmpty() && p.uses.isEmpty())
    }

    @Test
    fun downloadsAreTakenOverWithoutFetchingAgain() {
        val server = FakePlex { r ->
            when {
                "transcode/universal" in r.route -> "small ${r.param("path")!!.substringAfterLast('/')}"
                r.route.startsWith("GET /library/parts/") -> "original"
                "/photo/" in r.route -> "picture"
                r.route == "GET /identity" -> """{"MediaContainer":{"machineIdentifier":"srv"}}"""
                else -> null
            }
        }
        val old = tempDir()
        val files = File(old, "offline").apply { mkdirs() }
        File(files, "1.flac").writeText("one")
        File(files, "2.mp3").writeText("two")
        File(files, "3.m4a").writeText("only the old player plays it")
        File(old, "offline.json").writeText(
            """{"playlists":[{"key":"900","title":"Focus","art_url":"http://10.0.0.2:32400/photo/:/transcode?width=300&url=%2Fplaylists%2F900%2Fcomposite%2F1&X-Plex-Token={plex-token}","quality":"original","tracks":[${song(1)},${song(2, "mp3")},${song(3, "alac")}],"complete":true,"saved_at":1,"listed":3}],
            "files":{"1":{"file":"1.flac","size":3,"quality":"original"},"2":{"file":"2.mp3","size":3,"quality":"mp3"},"3":{"file":"3.m4a","size":3,"quality":"original"}}}""",
        )
        val downloads = Downloads(server.client(), tempDir()) { it.tracks }
        downloads.takeOver(old)
        val d = downloads.state.items.single()
        assertEquals("PLAYLIST/900 Focus /playlists/900/composite/1 3", "${d.id} ${d.title} ${d.thumb} ${d.listed}")
        assertEquals("they play straight away", setOf("1", "2"), downloads.state.saved.keys)
        assertEquals("1.original.flac 2.small.mp3", "${downloads.file("1")!!.name} ${downloads.file("2")!!.name}")
        assertFalse(File(old, "offline.json").exists() || files.exists())
        downloads.work()
        assertEquals("one", downloads.file("1")!!.readText())
        assertEquals("small 3", downloads.file("3")!!.readText())
        assertTrue(server.asked.none { "/library/parts/1/" in it.route })
        assertFalse(downloads.state.items.single().pending)
        downloads.takeOver(old)
        assertEquals(1, downloads.state.items.size)
        server.close()
    }
}
