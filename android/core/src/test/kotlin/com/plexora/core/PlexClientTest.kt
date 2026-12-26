package com.plexora.core

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ServerSocket

class PlexClientTest {
    /** An address nothing answers at. */
    private fun nobody() = ServerSocket(0).use { "http://127.0.0.1:${it.localPort}" }

    private fun identity(id: String) = """{"MediaContainer":{"machineIdentifier":"$id"}}"""

    private fun resources(vararg uris: String) =
        """[{"name":"NAS","provides":"server","owned":true,"clientIdentifier":"srv","accessToken":"srvtok","connections":[${
            uris.joinToString { """{"uri":"$it","local":true,"relay":false,"address":"","port":0}""" }
        }]}]"""

    @Test
    fun signsIn() = FakePlex {
        when (it.route) {
            "POST /api/v2/pins" -> """{"id":77,"code":"abc"}"""
            "GET /api/v2/pins/77" -> """{"id":77,"authToken":"NEW"}"""
            else -> null
        }
    }.use { plex ->
        val c = plex.client { it.copy(token = "", clientId = "me") }
        val pin = c.startPin()
        assertEquals("true", plex.asked[0].param("strong"))
        val q = ("https://x/?" + pin.url.substringAfter("#?")).toHttpUrl()
        assertTrue(pin.url.startsWith("https://app.plex.tv/auth#?"))
        assertEquals("me", q.queryParameter("clientID"))
        assertEquals("abc", q.queryParameter("code"))
        assertEquals("Plexora", q.queryParameter("context[device][product]"))
        assertTrue(c.checkPin(pin.id))
        assertEquals("NEW", c.settings.plex.token)
    }

    @Test
    fun aSignInNotApprovedYet() = FakePlex { """{"id":77,"authToken":null}""" }.use {
        assertFalse(it.client().checkPin(77))
    }

    @Test
    fun findsTheServerAtItsNewAddress() = FakePlex {
        if (it.route == "GET /identity") identity("srv") else """{"MediaContainer":{"Directory":[{"key":"1","title":"Music","type":"artist"},{"key":"2","title":"Films","type":"movie"}]}}"""
    }.use { server ->
        FakePlex { resources(server.url) }.use { tv ->
            val old = nobody()
            val c = server.client(tv.url) { it.copy(serverUrl = old) }
            assertEquals(listOf(Section("1", "Music")), c.sections())
            assertEquals(server.url, c.settings.plex.serverUrl)
            assertEquals(old, c.settings.plex.serverUrlBefore)
            assertEquals("srvtok", c.settings.plex.accessToken)
            assertEquals("1", c.settings.plex.sectionKey)
        }
    }

    @Test
    fun anotherServerAtAHomeAddressIsntUsedOrSentTheSignIn() = FakePlex { identity("stranger") }.use { server ->
        FakePlex { resources(server.url) }.use { tv ->
            val c = server.client(tv.url) { it.copy(serverUrl = nobody()) }
            assertThrows(PlexException::class.java) { c.sections() }
            assertTrue(server.asked.isNotEmpty())
            assertTrue(server.asked.all { it.getHeader("X-Plex-Token") == null })
        }
    }

    @Test
    fun aRejectedSignInSaysSo() = FakePlex { null }.use {
        val e = assertThrows(PlexException::class.java) { it.client().sections() }
        assertTrue(e.message!!, "404" in e.message!!)
    }

    @Test
    fun changingServerForgetsTheOldOnesLibrary() = FakePlex { identity("other") }.use { plex ->
        val c = plex.client { it.copy(serverUrl = "http://192.168.9.9:32400", homeUrls = listOf("http://192.168.9.9:32400"), serverToken = "old") }
        c.useServer(Server("other", "Other", true, "othertok", listOf(Connection(plex.url, true, false, "", 0))))
        val s = c.settings.plex
        assertEquals("other", s.serverId)
        assertEquals("", s.sectionKey)
        assertEquals("othertok", s.accessToken)
        assertEquals(listOf(plex.url), s.homeUrls)
        assertEquals("", s.serverUrlBefore)
    }

    @Test
    fun knowsHomeAddresses() {
        for (u in listOf("http://192.168.1.5:32400", "http://10.0.0.2", "https://192-168-1-20.abc.plex.direct:32400", "http://localhost:32400", "http://[fd00::1]:32400")) assertTrue(u, isHomeUrl(u))
        for (u in listOf("http://8.8.8.8", "https://1-2-3-4.abc.plex.direct:32400", "https://plex.example.com", "nonsense")) assertFalse(u, isHomeUrl(u))
        assertEquals(Via.RELAY, viaOf("https://1-2-3-4.abc.plex.direct:8443"))
        assertEquals(Via.OUTSIDE, viaOf("https://1-2-3-4.abc.plex.direct:32400"))
    }

    @Test
    fun ranksAddresses() {
        val auto = PlexSettings()
        assertEquals(listOf(Via.HOME, Via.OUTSIDE, Via.RELAY), Via.entries.sortedBy { auto.rank(it) })
        assertEquals(listOf(Via.OUTSIDE, Via.HOME, Via.RELAY), Via.entries.sortedBy { auto.copy(connect = "remote").rank(it) })
    }

    @Test
    fun linksCarryWhatPlexNeeds() = FakePlex { null }.use { plex ->
        val c = plex.client { it.copy(playerClientId = "player") }
        val t = song(5).copy(part = "/library/parts/9/1/a b.flac")
        val s = c.streamUrl(t).toHttpUrl()
        assertEquals("/library/parts/9/1/a%20b.flac", s.encodedPath)
        assertEquals("tok", s.queryParameter("X-Plex-Token"))
        assertEquals("player", s.queryParameter("X-Plex-Client-Identifier"))
        assertEquals("/library/metadata/5", c.transcodeUrl(t).toHttpUrl().queryParameter("path"))
        assertEquals("90", c.transcodeUrl(t, 90).toHttpUrl().queryParameter("offset"))
        assertThrows(PlexException::class.java) { c.photo("/a?b=1&c", 300) }
        assertEquals("/a?b=1&c", plex.asked.last().param("url"))
        assertEquals("", c.streamUrl(song(5)))
    }

    @Test
    fun reportsPlayingAndHearsAStop() {
        var answer = """{"MediaContainer":{"size":0}}"""
        FakePlex { answer }.use { plex ->
            val c = plex.client { it.copy(playerClientId = "player") }
            assertNull(c.timeline("5", PlexClient.PlayState.PLAYING, 1000, 2000))
            assertEquals("player", plex.asked[0].getHeader("X-Plex-Client-Identifier"))
            assertEquals("playing", plex.asked[0].param("state"))
            answer = """{"MediaContainer":{"terminationCode":2006,"terminationText":"Bedtime"}}"""
            assertEquals("Bedtime", c.timeline("5", PlexClient.PlayState.PLAYING, 1000, 2000))
        }
    }

    @Test
    fun rates() = FakePlex { "" }.use { plex ->
        val c = plex.client()
        c.rate("5", 7)
        c.rate("5", 0)
        assertEquals(listOf("7", "-1"), plex.asked.map { it.param("rating") })
        assertEquals("PUT /:/rate", plex.asked[0].route)
    }

    @Test
    fun aDeviceNameInAnyAlphabetIsSent() = FakePlex { "" }.use { plex ->
        plex.client { it.copy(deviceName = "  Téléphone 📱\n") }.scrobble("5")
        assertEquals(1, plex.asked.size)
    }
}
