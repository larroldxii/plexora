package com.plexora.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import okio.ByteString.Companion.encodeUtf8
import java.io.ByteArrayOutputStream
import java.time.LocalDate
import java.util.concurrent.CopyOnWriteArrayList

/** What the newest version's APK holds. */
const val NEW_APP = "the new app"

/** A pretend Plex server with made-up music, whose covers are drawn here. */
class SamplePlex : AutoCloseable {
    private val albums = listOf(
        "Paper Lanterns" to "The Slow Harbour", "Night Bus" to "Odd Weather", "Kitchen Radio" to "Mara Quill", "Glasshouse" to "Odd Weather",
        "Low Tide Letters" to "The Slow Harbour", "Neon Orchard" to "Vela Park", "Small Hours" to "Juno Field", "Copper Sky" to "Vela Park",
        "Long Way Round" to "Bramble & Sons", "Static Garden" to "Kite Season", "Second Summer" to "Mara Quill", "Harbour Lights" to "Juno Field",
    )
    private val artists = albums.map { it.second }.distinct()
    private val playlists = linkedMapOf(900 to "Late drive", 901 to "Sunday morning", 902 to "Running")
    val inPlaylist = CopyOnWriteArrayList((1..14).map { 1000 + it * 7 % 120 })
    /** What Plexora keeps in the description of a playlist of its own, 904. */
    @Volatile var setup: String? = null
    private fun setupList() = """{"ratingKey":"904","title":"Plexora Setup","leafCount":1,"summary":${kotlinx.serialization.json.JsonPrimitive(setup)}}"""
    /** What the friend's session says, for someone listening along. */
    @Volatile var session: String? = null
    /** What each friend's playlist says, by the friend's sign-in and its key. */
    val theirs = java.util.concurrent.ConcurrentHashMap<String, String>()
    /** The song a friend is playing in another app. */
    @Volatile var friendPlays: Int? = null
    /** Another Plex player on the account: what it plays, and what it was told. */
    val desk = Desk()

    class Desk {
        /** Plex's number for each song in its queue, and the song. */
        @Volatile var queue = listOf<Pair<Int, Int>>()
        @Volatile var version = 1
        @Volatile var on = 0
        @Volatile var state = "stopped"
        @Volatile var volume = 40
        /** A Plexora only says that it's shuffled: whoever casts to it puts the songs in order. */
        @Volatile var shuffled = false
        @Volatile var repeat = "0"
        private var since = 0L
        val told = CopyOnWriteArrayList<String>()

        fun next() {
            on++
            since = System.currentTimeMillis()
        }

        internal fun does(what: String, of: (String) -> String?) {
            told += what
            of("shuffled")?.let { shuffled = it == "1" }
            of("repeat")?.let { repeat = it }
            when (what) {
                "playMedia" -> { on = 0; state = "playing"; since = System.currentTimeMillis() - of("offset")!!.toLong() }
                "skipTo" -> { on = queue.indexOfFirst { "${it.first}" == of("playQueueItemID") }; state = "playing"; since = System.currentTimeMillis() }
                "play" -> state = "playing"
                "pause" -> state = "paused"
                "stop" -> state = "stopped"
                "setParameters" -> of("volume")?.let { volume = it.toInt() }
            }
        }

        internal fun says() = queue.getOrNull(on)?.takeIf { state != "stopped" }.let { q ->
            if (q == null) """<MediaContainer><Timeline type="music" state="stopped"/></MediaContainer>"""
            else """<MediaContainer><Timeline type="music" state="$state" time="${System.currentTimeMillis() - since}" ratingKey="${q.second}" playQueueItemID="${q.first}" playQueueID="7" playQueueVersion="$version" volume="$volume" shuffle="${if (shuffled) 1 else 0}" repeat="$repeat"/></MediaContainer>"""
        }
    }

    /** Doesn't answer, as when the phone is offline. */
    @Volatile var down = false
    val asked = CopyOnWriteArrayList<String>()
    /** Covers changed by the app. */
    val picked = java.util.concurrent.ConcurrentHashMap<Int, Int>()

    /** Plays over this year, more of some songs and months than of others. */
    private fun history(): List<String> {
        val now = System.currentTimeMillis() / 1000
        return (0 until 400).map { i ->
            val s = 1000 + (i * i * 7 + i) % 120 / (1 + i % 4)
            val a = (s - 1000) / 10
            """{"type":"track","ratingKey":"$s","title":"${words[(s - 1000) % 10]}","grandparentTitle":"${albums[a].second}","grandparentKey":"/library/metadata/${artist(a)}","parentTitle":"${albums[a].first}","parentKey":"/library/metadata/${100 + a}","parentThumb":"/cover/$a","viewedAt":${now - i.toLong() * i * 180}}"""
        }
    }

    private val server = MockWebServer().apply {
        dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                asked += "${request.method} ${request.path}"
                if (!down && breaks && request.requestUrl!!.encodedPath.let { "/library/parts/" in it || "/transcode/universal/" in it }) {
                    breaks = false
                    down = true
                    return answer(request).setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY)
                }
                return if (down) MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST) else answer(request)
            }
        }
        start()
    }
    /** The next song breaks off halfway, and the server is [down] from then on. */
    @Volatile var breaks = false

    /** What a conversion is, from a second of the song on, when it isn't just the song. */
    @Volatile var mp3: ((Int) -> Buffer)? = null
    val url = "http://127.0.0.1:${server.port}"

    private fun artist(i: Int) = 500 + artists.indexOf(albums[i].second)

    private fun album(i: Int) = """{"ratingKey":"${100 + i}","title":"${albums[i].first}","parentTitle":"${albums[i].second}","parentRatingKey":"${artist(i)}",
        "year":${2009 + i},"leafCount":10,"addedAt":${1700000000 + i * 5000},"thumb":"/cover/${picked[100 + i] ?: i}","Genre":[{"tag":"Indie pop"}],
        "summary":"Recorded over one winter in a borrowed house by the sea, with the windows open. The rain on the third song is real, and so is the dog. It was made quickly, on old machines, and mixed to be played loud in small rooms with friends around.","studio":"Tin Roof","originallyAvailableAt":"${2009 + i}-03-14"}"""

    fun titleOf(key: Int) = words[(key - 1000) % 10]
    private val words = listOf("Morning Static", "Paper Boats", "Half a Mile", "Winter Coat", "The Long Exhale", "Signal Fires", "Blue Hour", "Undertow", "Telephone Wire", "Leave the Light On")

    /** (lists leave out how a song was sampled, as Plex's do: only asked for alone does it say) */
    private fun song(key: Int, item: Int? = null, whole: Boolean = false): String {
        val a = (key - 1000) / 10
        val n = (key - 1000) % 10
        return """{"ratingKey":"$key","title":"${words[n]}","grandparentTitle":"${albums[a].second}","grandparentRatingKey":"${artist(a)}","parentTitle":"${albums[a].first}","parentRatingKey":"${100 + a}",
            "parentYear":${2009 + a},"index":${n + 1},"parentIndex":1,"duration":${150000 + key * 37 % 160 * 1000},"thumb":"/cover/$a","userRating":${if (n % 4 == 0) 9 else 0},"viewCount":${n * 3}
            ${if (item != null) ""","playlistItemID":$item""" else ""},
            "Media":[{"audioCodec":"flac","container":"flac","audioChannels":2,"bitrate":900,"Part":[{"key":"/library/parts/$key/1/file.flac","Stream":[{"streamType":2${if (whole) ""","samplingRate":96000,"bitDepth":24""" else ""}},{"streamType":4,"key":"/lyrics","codec":"lrc"}]}]}]}"""
    }

    /** A copy of a song: another file of it, on an album of its own or on the same one. */
    class Double(val of: Int, val album: String, val bitrate: Int)

    /** The copies there are of songs, by their keys, and the songs deleted. */
    @Volatile var doubles = mapOf<Int, Double>()
    val deleted = CopyOnWriteArrayList<Int>()

    /** The songs whose copies are all to be kept. */
    val labelled = CopyOnWriteArrayList<Int>()

    /** The song with its file, as the server has it. */
    private fun filed(key: Int): String {
        val d = doubles[key]
        val of = d?.of ?: key
        val a = (of - 1000) / 10
        val album = d?.album?.ifEmpty { null } ?: albums[a].first
        val name = "/music/${albums[a].second}/$album/%02d ${titleOf(of)}.${if (d == null) "flac" else "mp3"}".format((of - 1000) % 10 + 1)
        val s = song(of).replace("\"Media\":[{", "\"Media\":[{\"id\":$key,").replace("\"Part\":[{", "\"Part\":[{\"file\":\"$name\",\"size\":${(d?.bitrate ?: 900) * 25_000},\"exists\":true,")
        if (d == null) return s
        return s.replace("\"ratingKey\":\"$of\"", "\"ratingKey\":\"$key\"").replace("\"viewCount\":\\d+".toRegex(), "\"viewCount\":0").replace("\"bitrate\":900", "\"bitrate\":${d.bitrate}").replace("\"flac\"", "\"mp3\"")
            .let { if (d.album.isEmpty()) it else it.replace("\"parentTitle\":\"${albums[a].first}\",\"parentRatingKey\":\"${100 + a}\"", "\"parentTitle\":\"$album\",\"parentRatingKey\":\"9$key\"") }
    }

    private fun list(items: List<String>) = MockResponse().setBody("""{"MediaContainer":{"totalSize":${items.size},"Metadata":[${items.joinToString(",")}]}}""")

    private fun answer(r: RecordedRequest): MockResponse {
        val u = r.requestUrl!!
        val p = u.pathSegments
        val none = MockResponse().setResponseCode(404)
        r.getHeader("X-Plex-Token")?.takeIf { it.startsWith("friend") }?.let { return friends(it, r) }
        return when {
            u.encodedPath == "/api.github.com/repos/larroldxii/plexora/releases/latest" -> MockResponse().setBody(
                """{"tag_name":"v9.0.0","html_url":"https://p","body":"Songs start faster, and the widget shows the next one.","assets":[{"name":"Plexora-9.0.0.apk","size":${NEW_APP.length},
                "digest":"sha256:${NEW_APP.encodeUtf8().sha256().hex()}","browser_download_url":"https://github.com/larroldxii/plexora/releases/download/v9.0.0/Plexora-9.0.0.apk"}]}""",
            )
            // (broken the first time)
            u.encodedPath == "/github.com/larroldxii/plexora/releases/download/v9.0.0/Plexora-9.0.0.apk" -> MockResponse().setBody(if (asked.count { u.encodedPath in it } == 1) "half" else NEW_APP)
            u.encodedPath == "/api.deezer.com/playlist/77" -> MockResponse().setBody("""{"title":"Kitchen dancing","creator":{"name":"Noor"},"nb_tracks":5}""")
            u.encodedPath == "/api.deezer.com/playlist/77/tracks" -> MockResponse().setBody(
                listOf("Blue Hour" to "Juno Field", "Paper Boats" to "Mara Quill", "Tin Moon" to "Ada Lark", "Undertow" to "Vela Park", "Cold Tea" to "The Pylons")
                    .joinToString(",", """{"data":[""", "]}") { (t, a) -> """{"title":"$t","artist":{"name":"$a"},"album":{"title":""},"duration":0,"link":"https://www.deezer.com/track/1"}""" },
            )
            u.encodedPath == "/api.deezer.com/search/artist" -> MockResponse().setBody("""{"data":[{"id":${if (u.queryParameter("q") == "Vela Park") 61 else 62},"name":"${u.queryParameter("q")}","nb_fan":10}]}""")
            u.encodedPath == "/api.deezer.com/artist/61/albums" -> MockResponse().setBody(
                """{"data":[{"title":"Breakwater","record_type":"album","release_date":"${LocalDate.now().minusDays(20)}","link":"https://www.deezer.com/album/61"}]}""",
            )
            u.encodedPath == "/api.deezer.com/artist/62/albums" -> MockResponse().setBody("""{"data":[{"title":"Harbour Lights (Deluxe)","record_type":"album","release_date":"${LocalDate.now()}","link":"https://www.deezer.com/album/60"},{"title":"Long Shadows","record_type":"ep","release_date":"${LocalDate.now().minusDays(200)}","link":"https://www.deezer.com/album/62"}]}""")
            u.encodedPath == "/api.deezer.com/search/album" -> MockResponse().setBody("""{"data":[{"title":"Small Hours","artist":{"name":"Juno Field"},"nb_tracks":10,"link":"https://www.deezer.com/album/5"},{"title":"Pylon Songs","artist":{"name":"The Pylons"},"nb_tracks":9,"link":"https://www.deezer.com/album/6"}]}""")
            u.encodedPath == "/api.deezer.com/search/track" -> MockResponse().setBody("""{"data":[{"title":"Cold Tea","artist":{"name":"The Pylons"},"album":{"title":"Pylon Songs"},"duration":200,"link":"https://www.deezer.com/track/8"}]}""")
            u.encodedPath == "/itunes.apple.com/search" -> MockResponse().setBody("""{"results":[]}""")
            u.encodedPath == "/accounts.spotify.com/api/token" -> MockResponse().setBody("""{"access_token":"a","expires_in":3600}""")
            u.encodedPath == "/api.spotify.com/v1/search" -> MockResponse().setBody(
                """{"tracks":{"items":[${listOf("Undertow" to "Vela Park", "Undertow" to "Juno Field", "Undertow" to "Mara Quill", "Undertow" to "Odd Weather", "Undertow" to "The Slow Harbour")
                    .joinToString(",") { (t, a) -> """{"name":"$t","artists":[{"name":"$a"}],"external_urls":{"spotify":"https://open.spotify.com/track/u"}}""" }}]}}""",
            )
            u.encodedPath == "/api.spotify.com/v1/me/playlists" -> MockResponse().setBody("""{"id":"new","external_urls":{"spotify":"https://open.spotify.com/playlist/new"}}""")
            u.encodedPath == "/api.spotify.com/v1/playlists/new/items" -> MockResponse().setBody("{}")
            u.encodedPath == "/api/v2/resources" -> MockResponse().setBody(
                """[{"clientIdentifier":"desk","name":"Desk","product":"Plexora","provides":"player","presence":true,"connections":[{"uri":"$url","local":true}]},
                {"clientIdentifier":"tv","name":"Living room TV","product":"Plex for Android (TV)","provides":"player","presence":false,"connections":[{"uri":"http://127.0.0.1:1","local":true}]}]""",
            )
            u.encodedPath == "/resources" -> MockResponse()
            u.encodedPath == "/api/v2/pins" -> MockResponse().setBody("""{"id":5,"code":"abc"}""")
            u.encodedPath == "/api/v2/pins/5" -> MockResponse().setBody("""{"authToken":"ptok"}""")
            u.encodedPath == "/devices.xml" -> MockResponse().setBody("""<MediaContainer><Device id="33" clientIdentifier="${r.getHeader("X-Plex-Client-Identifier")}"/></MediaContainer>""")
            u.encodedPath.startsWith("/devices/") -> MockResponse()
            u.encodedPath == "/player/timeline/poll" -> MockResponse().setBody(desk.says())
            p[0] == "player" -> MockResponse().also { desk.does(p.last(), u::queryParameter) }
            p[0] == "playQueues" && r.method == "GET" -> list(desk.queue.map { (i, k) -> song(k).replaceFirst("{", """{"playQueueItemID":$i,""") }).let {
                it.setBody(it.getBody()!!.readUtf8().replaceFirst("{\"totalSize\"", "{\"playQueueID\":7,\"playQueueVersion\":${desk.version},\"totalSize\""))
            }
            p[0] == "playQueues" && (r.method == "DELETE" || p.last() == "move") -> {
                val playing = desk.queue.getOrNull(desk.on)
                val e = desk.queue.first { "${it.first}" == p[3] }
                val left = desk.queue - e
                desk.queue = if (r.method == "DELETE") left else (left.indexOfFirst { "${it.first}" == u.queryParameter("after") } + 1).let { left.take(it) + e + left.drop(it) }
                desk.on = desk.queue.indexOf(playing)
                desk.version++
                MockResponse()
            }
            p[0] == "playQueues" -> {
                val songs = u.queryParameter("uri")!!.substringAfterLast('/').split(',').mapIndexed { i, k -> desk.version * 100 + i to k.toInt() }
                desk.queue = if (r.method == "POST") songs else desk.queue + songs
                desk.version++
                MockResponse().setBody("""{"MediaContainer":{"playQueueID":7}}""")
            }
            u.encodedPath == "/api/v2/user" -> MockResponse().setBody("""{"title":"Robin","username":"robin","thumb":"$url/avatar.png"}""")
            u.encodedPath.startsWith("/api/servers/") -> MockResponse().setBody("""<MediaContainer><SharedServer userID="501" username="sam" accessToken="friend1"/><SharedServer userID="502" username="noor" accessToken="friend2"/></MediaContainer>""")
            u.encodedPath == "/api/users" -> MockResponse().setBody("""<MediaContainer><User id="501" title="Sam" username="sam" home="1"/><User id="502" title="Noor" username="noor.k"/></MediaContainer>""")
            u.encodedPath == "/status/sessions" -> list(
                listOfNotNull(friendPlays).map { song(it).replaceFirst("{", """{"type":"track","viewOffset":30000,"User":{"id":"502","title":"Noor"},"Player":{"state":"playing","title":"Noor's phone"},""") },
            )
            u.encodedPath == "/playlists/950" -> session?.let { list(listOf(sessionList(it))) }.let { if (r.method == "PUT") MockResponse() else it ?: none }
            u.encodedPath == "/playlists/904" && setup != null -> when (r.method) {
                "PUT" -> MockResponse().also { setup = u.queryParameter("summary") }
                "DELETE" -> MockResponse().also { setup = null }
                else -> list(listOf(setupList()))
            }
            u.encodedPath == "/playlists" && r.method == "POST" && u.queryParameter("title") == "Plexora Setup" -> list(listOf("""{"ratingKey":"904"}""")).also { setup = "" }
            u.encodedPath == "/:/timeline" -> MockResponse()
            u.encodedPath == "/identity" -> MockResponse().setBody("""{"MediaContainer":{"machineIdentifier":"sample"}}""")
            u.encodedPath == "/avatar.png" -> cover("7", 200)
            u.encodedPath == "/photo/:/transcode" -> cover(u.queryParameter("url")!!, u.queryParameter("width")!!.toInt())
            u.encodedPath.startsWith("/music/:/transcode/") && mp3 != null -> MockResponse().setChunkedBody(mp3!!(u.queryParameter("offset")?.toInt() ?: 0), 8000)
            u.encodedPath.endsWith(".wav") && drums != null -> drums!!(u.encodedPath.removePrefix("/library/parts/").substringBefore('/').toInt()).let { w ->
                val from = r.getHeader("Range")?.substringAfter('=')?.substringBefore('-')?.toLong() ?: 0
                val left = w.size - from
                w.skip(from)
                MockResponse().setResponseCode(if (from > 0) 206 else 200).setHeader("Accept-Ranges", "bytes")
                    .apply { if (from > 0) setHeader("Content-Range", "bytes $from-${from + left - 1}/${from + left}") }.setBody(w)
            }
            u.encodedPath.endsWith(".wav") -> MockResponse().setBody(wav(20))
            "/library/parts/" in u.encodedPath || u.encodedPath.startsWith("/music/:/transcode/") -> MockResponse().setBody(song.clone())
            u.encodedPath == "/lyrics" -> MockResponse().setBody(
                listOf("Static on the morning line", "I can hear the kettle sing", "All the boats are made of paper", "", "Fold the map and throw it in", "Half a mile and we'll be home", "Leave the light on, leave the light on")
                    .mapIndexed { i, l -> "[00:%02d.00]%s".format(i * 5, l) }.joinToString("\n"),
            )
            u.encodedPath == "/library/sections" -> MockResponse().setBody("""{"MediaContainer":{"Directory":[{"key":"1","title":"Music","type":"artist"},{"key":"2","title":"Audiobooks","type":"artist"}]}}""")
            u.encodedPath == "/library/sections/1/albums" -> list(albums.indices.map(::album))
            u.encodedPath == "/status/sessions/history/all" -> list(history())
            u.encodedPath == "/library/sections/1/genre" -> MockResponse().setBody("""{"MediaContainer":{"Directory":[{"key":"7","title":"Indie pop"},{"key":"8","title":"Folk"}]}}""")
            u.encodedPath == "/library/sections/1/subformat" -> MockResponse().setBody("""{"MediaContainer":{"Directory":[{"key":"40","title":"Compilation"},{"key":"41","title":"Live"}]}}""")
            u.encodedPath == "/library/sections/1/all" && r.method == "GET" && u.queryParameter("subformat") == "40" -> list(listOf(2, 5).map(::album))
            u.encodedPath == "/library/sections/1/mood" -> MockResponse().setBody("""{"MediaContainer":{"Directory":[${listOf("Wistful", "Bright", "Late night", "Restless", "Warm").withIndex().joinToString(",") { (i, m) -> """{"key":"${20 + i}","title":"$m"}""" }}]}}""")
            u.encodedPath == "/library/sections/1/all" && r.method == "GET" && u.queryParameter("mood") != null -> list(listOf(1, 3, 4).map(::album))
            u.encodedPath == "/library/sections/1/all" && r.method == "GET" && u.queryParameter("X-Plex-Container-Size") == "0" -> MockResponse().setBody("""{"MediaContainer":{"size":0,"totalSize":37}}""")
            u.encodedPath == "/library/sections/1/all" && r.method == "GET" && u.queryParameter("label") != null -> list(labelled.map(::filed))
            u.encodedPath == "/library/sections/1/all" && r.method == "PUT" && u.queryParameterNames.any { it.startsWith("label") } -> MockResponse().also {
                val ids = u.queryParameter("id")!!.split(',').map(String::toInt)
                if (u.queryParameter("label[0].tag.tag") != null) labelled += ids else labelled -= ids.toSet()
            }
            u.encodedPath == "/library/sections/1/all" && r.method == "GET" -> list(((1000 until 1120) + doubles.keys - deleted.toSet()).map { if (doubles.isEmpty()) song(it) else filed(it) })
            u.encodedPath == "/" && doubles.isNotEmpty() -> MockResponse().setBody("""{"MediaContainer":{"allowMediaDeletion":true}}""")
            r.method == "DELETE" && u.encodedPath.startsWith("/library/metadata/") && p.size == 3 -> MockResponse().also { deleted += p[2].toInt(); inPlaylist -= p[2].toInt() }
            u.queryParameter("checkFiles") == "1" -> list((p[2].split(',').map(String::toInt) - deleted.toSet()).map(::filed))
            u.encodedPath == "/playlists" && r.method == "GET" -> list(
                playlists.map { (k, t) -> """{"ratingKey":"$k","title":"$t","leafCount":${inPlaylist.size},"duration":3400000,"smart":${k == 902},"thumb":"/cover/${k - 890}","updatedAt":$k}""" } + listOfNotNull(session?.let(::sessionList), setup?.let { setupList() }),
            )
            u.encodedPath == "/playlists" && r.method == "POST" -> {
                playlists[903] = u.queryParameter("title")!!
                list(listOf("""{"ratingKey":"903"}"""))
            }
            p[0] == "playlists" && p.last() == "move" -> {
                val song = p[3].toInt() - 5000
                inPlaylist -= song
                inPlaylist.add(u.queryParameter("after")?.let { inPlaylist.indexOf(it.toInt() - 5000) + 1 } ?: 0, song)
                MockResponse()
            }
            p.last() == "posters" && r.method == "GET" -> list(
                (20..24).map { """{"ratingKey":"${if (it == 20) "upload" else "media"}://posters/$it","thumb":"/cover/$it","selected":${it == 20}}""" },
            )
            p[0] == "playlists" && p.last() == "items" && r.method == "GET" -> list(inPlaylist.map { song(doubles[it]?.of ?: it, it + 5000).replaceFirst("\"ratingKey\":\"${doubles[it]?.of}\"", "\"ratingKey\":\"$it\"") })
            p[0] == "playlists" && p.size == 2 && r.method == "DELETE" -> MockResponse().also { playlists.remove(p[1].toInt()) }
            p[0] == "playlists" && p.size == 2 && r.method == "GET" && p[1].toInt() !in playlists -> none
            p[0] == "playlists" && p.size == 2 && r.method == "GET" && p[1] != "902" -> list(listOf("""{"ratingKey":"${p[1]}","title":"${playlists[p[1].toInt()]}","leafCount":${inPlaylist.size}}"""))
            u.encodedPath == "/playlists/902" && r.method == "GET" -> list(listOf("""{"ratingKey":"902","title":"Running","smart":true,"leafCount":14,"content":"library://x/directory/%2Flibrary%2Fsections%2F1%2Fall%3Ftype%3D10%26sort%3DtitleSort%26album%2Egenre%3D8%26addedAt%3E%3E%3D-60d%26limit%3D75"}"""))
            u.encodedPath == "/playlists/902/items" && r.method == "PUT" -> MockResponse()
            p[0] == "playlists" && p.last() == "items" && r.method == "PUT" -> {
                inPlaylist += u.queryParameter("uri")!!.substringAfterLast('/').split(',').map(String::toInt)
                MockResponse()
            }
            p[0] == "playlists" && r.method == "DELETE" && p.size == 4 -> MockResponse().also { inPlaylist -= p[3].toInt() - 5000 }
            p.last() == "poster" -> MockResponse().also { picked[p[2].toInt()] = u.queryParameter("url")!!.substringAfterLast('/').toInt() }
            r.method == "PUT" -> MockResponse()
            p.size >= 3 && p[1] == "metadata" -> {
                if (',' in p[2]) return list(p[2].split(',').map { song(it.toInt()) })
                val k = p[2].toInt()
                when {
                    p.last() == "children" -> list((0 until 10).map { song(1000 + (k - 100) * 10 + it) })
                    p.last() == "allLeaves" -> list(albums.indices.filter { artist(it) == k }.flatMap { a -> (0 until 10).map { song(1000 + a * 10 + it) } })
                    p.last() == "nearest" -> list((0 until 12).map { song(1003 + it * 9) })
                    k >= 1000 -> list(listOf(song(k, whole = true)))
                    k >= 500 -> list(listOf("""{"title":"${artists[k - 500]}","summary":"Two friends and a tape machine.","thumb":"/cover/${k - 480}","Genre":[{"tag":"Indie pop"}],"Country":[{"tag":"Ireland"}]}"""))
                    else -> list(listOf(album(k - 100)))
                }
            }
            else -> none
        }
    }

    private fun sessionList(says: String) = """{"ratingKey":"950","title":"Listening with Ann","summary":${kotlinx.serialization.json.JsonPrimitive(says)}}"""

    /** A friend's own account: their playlists. */
    private fun friends(who: String, r: RecordedRequest): MockResponse {
        val u = r.requestUrl!!
        val key = u.pathSegments.getOrNull(1)
        fun one(k: String) = """{"ratingKey":"${k.substringAfter('/')}","title":"","summary":${kotlinx.serialization.json.JsonPrimitive(theirs[k])}}"""
        return when {
            u.encodedPath == "/identity" -> MockResponse().setBody("""{"MediaContainer":{"machineIdentifier":"sample"}}""")
            r.method == "POST" -> list(listOf("""{"ratingKey":"70"}""")).also { theirs["$who/70"] = "" }
            key == null -> list(emptyList())
            !theirs.containsKey("$who/$key") -> MockResponse().setResponseCode(404)
            r.method == "DELETE" -> MockResponse().also { theirs.remove("$who/$key") }
            r.method == "PUT" -> MockResponse().also { theirs["$who/$key"] = u.queryParameter("summary").orEmpty() }
            else -> list(listOf(one("$who/$key")))
        }
    }

    /** Seconds of a low hum, 8 kHz mono. */
    /** (longer than any of the songs says it is) */
    private val song by lazy { wav(320) }

    /** Real songs, by number, in place of the hum. */
    var drums: ((Int) -> Buffer)? = null

    fun wav(seconds: Int): Buffer {
        val size = seconds * 16_000
        val b = Buffer().writeUtf8("RIFF").writeIntLe(36 + size).writeUtf8("WAVEfmt ").writeIntLe(16).writeShortLe(1).writeShortLe(1)
            .writeIntLe(8000).writeIntLe(16_000).writeShortLe(2).writeShortLe(16).writeUtf8("data").writeIntLe(size)
        for (i in 0 until size / 2) b.writeShortLe((8000 * kotlin.math.sin(i * 0.2)).toInt())
        return b
    }

    private fun cover(path: String, size: Int): MockResponse {
        val n = path.substringAfterLast('/').toInt()
        val b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        val s = size.toFloat()
        fun color(h: Int, sat: Float, v: Float) = Color.HSVToColor(floatArrayOf(((n * 47 + h) % 360).toFloat(), sat, v))
        c.drawPaint(Paint().apply { shader = LinearGradient(0f, 0f, s, s, color(0, 0.75f, 0.85f), color(50, 0.8f, 0.35f), Shader.TileMode.CLAMP) })
        c.drawCircle(s * (0.3f + n % 4 * 0.13f), s * 0.45f, s * 0.24f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = color(160, 0.4f, 0.95f) })
        val out = ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return MockResponse().setBody(Buffer().write(out.toByteArray()))
    }

    override fun close() = server.shutdown()
}
