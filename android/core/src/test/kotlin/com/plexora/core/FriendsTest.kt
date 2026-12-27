package com.plexora.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class FriendsTest {
    /** A pretend plex.tv and server, with a set of playlists for each account's sign-in. */
    private class Server {
        inner class Kept(val title: String, var summary: String = "", var songs: String = "")
        val accounts = HashMap<String, HashMap<String, Kept>>()
        private var ids = 10
        val plex = FakePlex { r ->
            val who = r.getHeader("X-Plex-Token").orEmpty()
            val lists = accounts.getOrPut(who) { HashMap() }
            val id = r.requestUrl!!.pathSegments.getOrNull(1).orEmpty()
            fun item(k: String, p: Kept) = """{"ratingKey":"$k","title":"${p.title}","summary":${kotlinx.serialization.json.JsonPrimitive(p.summary)}}"""
            when {
                r.route == "GET /api/servers/srv/shared_servers" -> """<?xml version="1.0"?><MediaContainer size="3">
                    <SharedServer id="11" username="sam_r" email="sam@example.com" userID="501" accessToken="tokSam" name="Home"/>
                    <SharedServer id="12" username="" email="jo@example.com" userID="502" accessToken="tokJo"><Section id="1" title="Music"/></SharedServer>
                    <SharedServer id="13" username="nobody" userID="503" accessToken=""/></MediaContainer>"""
                r.route == "GET /api/users" -> """<MediaContainer><User id="501" title="Sam &amp; Co" username="sam_r" thumb="https://plex.tv/a" home="1"><Server id="1"/></User><User id="502" title="" username="" home="0"/></MediaContainer>"""
                r.route == "GET /identity" -> """{"MediaContainer":{"machineIdentifier":"srv"}}"""
                r.route == "GET /playlists" -> """{"MediaContainer":{"Metadata":[${lists.entries.joinToString(",") { item(it.key, it.value) }}]}}"""
                r.route == "POST /playlists" -> "${ids++}".let { lists[it] = Kept(r.param("title")!!, songs = r.param("uri")!!.substringAfterLast('/')); """{"MediaContainer":{"Metadata":[{"ratingKey":"$it"}]}}""" }
                r.route == "GET /status/sessions" -> """{"MediaContainer":{"Metadata":[
                    {"type":"track","ratingKey":"7","title":"Video Tape","grandparentTitle":"Castle","viewOffset":61000,"User":{"id":"501","title":"Alex"},"Player":{"state":"playing","title":"Alex's phone"}},
                    {"type":"track","ratingKey":"8","title":"Mine","User":{"id":"1","title":"Owner"},"Player":{"state":"playing"}},
                    {"type":"movie","ratingKey":"9","title":"A film","User":{"id":"502","title":"Jo"}}]}}"""
                id !in lists -> null
                r.path!!.contains("/items") && r.method == "GET" -> """{"MediaContainer":{"Metadata":[${lists[id]!!.songs.split(',').joinToString(",") { """{"ratingKey":"$it"}""" }}]}}"""
                r.path!!.contains("/items") -> "".also { lists[id]!!.songs += "," + r.param("uri")!!.substringAfterLast('/') }
                r.method == "GET" -> """{"MediaContainer":{"Metadata":[${item(id, lists[id]!!)}]}}"""
                r.method == "PUT" -> "".also { lists[id]!!.summary = r.param("summary")!! }
                else -> "".also { lists.remove(id) }
            }
        }
        var time = 1_000_000L
        fun person(token: String) = Friends(plex.client { it.copy(token = token) }) { time }
        fun lists(token: String) = accounts[token].orEmpty().values.map { it.title to it.songs }
    }

    @Test
    fun readsWhoTheServerIsSharedWith() {
        assertEquals(
            listOf(Friend("502", "jo@example.com", "", "", false), Friend("501", "Sam & Co", "sam_r", "https://plex.tv/a", true)),
            Server().person("tok").all(),
        )
    }

    @Test
    fun songsGoIntoTheFriendsOwnPlaylists() {
        val s = Server()
        val me = s.person("tok")
        me.give("501", "From Ann", listOf("7"), append = true)
        me.give("501", "From Ann", listOf("7", "8"), append = true)
        me.give("501", "From Ann: Mix", listOf("1", "2"), append = false)
        assertEquals(setOf("From Ann" to "7,8", "From Ann: Mix" to "1,2"), s.lists("tokSam").toSet())
        assertTrue(s.lists("tok").isEmpty())
        assertThrows(PlexException::class.java) { me.give("503", "x", listOf("1"), false) }
    }

    @Test
    fun aListenerHearsWhatTheHostPlaysAndIsSeen() {
        val s = Server()
        val host = s.person("tok")
        val sam = s.person("tokSam")
        val playing = Session("Ann", 5, s.time, "7", "Say \"hi\"", "Band", 61_234, playing = true, next = "8")
        val lists = host.open(listOf("501", "503"), playing)
        assertEquals(setOf("501"), lists.keys)
        val invite = sam.invites().single()
        assertEquals("Say \"hi\"", invite.session.title)
        assertEquals(61_200L + 2000, invite.session.positionAt(s.time + 2000))
        assertTrue("it isn't among the friend's playlists", Playlists(s.plex.client { it.copy(token = "tokSam") }).all().isEmpty())
        assertTrue(host.push(lists, playing.copy(n = 6)).isEmpty())
        sam.checkIn(invite.playlist)
        assertEquals(mapOf("501" to s.time), host.push(lists, playing.copy(n = 7)))
        assertEquals(7L, sam.read(invite.playlist)!!.n)
        s.time += 30_000
        assertTrue("the host has gone quiet", sam.invites().isEmpty())
        host.close(lists, "Ann")
        assertNull(sam.read(invite.playlist))
        assertTrue(s.lists("tokSam").isEmpty())
    }

    @Test
    fun theTauriAppsStateIsRead() {
        val s = Session.read("""{"plexhub":1,"host":"Ann","n":1766780000001,"at":1766780000000,"key":"77","title":"T","artist":"A","pos":12.3,"playing":true,"next":"","heard":5}""")!!
        assertEquals(Session("Ann", 1766780000001, 1766780000000, "77", "T", "A", 12_300, true), s)
        assertEquals(s, Session.read(s.write()))
        assertNull(Session.read("My own notes"))
        assertNull(Session.read("{}"))
    }

    @Test
    fun onlyFriendsPlayingMusicAreListed() {
        assertEquals(listOf(Listening("501", "Alex", "7", "Video Tape", "Castle", "", 61_000, true, "Alex's phone")), Server().person("tok").listening())
    }
}
