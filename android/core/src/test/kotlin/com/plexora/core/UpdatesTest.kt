package com.plexora.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.security.MessageDigest

class UpdatesTest {
    private val day = 24 * 3600_000L

    @Test
    fun versionsCompareAsNumbers() {
        assertTrue(isNewer("v0.3.73", "0.3.72") && isNewer("0.3.100", "0.3.99") && isNewer("0.4.0", "0.3.99"))
        assertFalse(isNewer("0.3.72", "0.3.72") || isNewer("v0.3.7", "0.3.72") || isNewer("", "0.3.72"))
    }

    @Test
    fun aNewVersionIsLookedForOnceADay() = FakePlex { r ->
        when (r.requestUrl!!.encodedPath) {
            "/api.github.com/repos/larroldxii/plexora/releases/latest" -> """{"tag_name":"v0.5.0","html_url":"https://p","body":" Better \n","assets":[
                {"name":"x-setup.exe","browser_download_url":"https://e"},{"name":"Plexora-0.5.0-old-android.apk","browser_download_url":"https://o"},{"name":"Plexora-0.5.0.apk","browser_download_url":"https://a"}]}"""
            "/api.github.com/repos/larroldxii/plexora/releases/tags/v0.4.0" -> """{"tag_name":"v0.4.0","body":"Widget"}"""
            else -> null
        }
    }.use {
        val dir = tempDir()
        fun updates(v: String) = Updates(it.online(it.client()), File(dir, "updates.json"), v)
        val u = updates("0.4.0")
        assertEquals(Release("0.5.0", "Better", "https://p", "https://a"), u.lookDaily(now = 10 * day))
        assertNull(u.lookDaily(now = 10 * day + 1000))
        // The app under the old id gets its own.
        assertEquals("https://o", Updates(it.online(it.client()), File(dir, "old.json"), "0.4.0", old = true).look()?.download)
        u.auto = false
        assertNull(updates("0.4.0").lookDaily(now = 12 * day))
        assertNull(updates("0.5.0").look())
        // What's new is shown once after an update, not to a new install.
        assertEquals("Widget", u.news(fresh = false))
        assertNull(u.news(fresh = false))
        File(dir, "updates.json").delete()
        assertNull(updates("0.4.0").news(fresh = true))
        assertNull(updates("0.4.0").news(fresh = false))
    }

    @Test
    fun anUpdateIsKeptOnlyWhenItsTheRightFile() = FakePlex { r -> if (r.requestUrl!!.encodedPath.endsWith("/Plexora-0.5.0.apk")) "the new app" else null }.use {
        val dir = tempDir()
        fun updates(v: String) = Updates(it.online(it.client()), File(dir, "updates.json"), v)
        val sha = MessageDigest.getInstance("SHA-256").digest("the new app".toByteArray()).joinToString("") { b -> "%02x".format(b) }
        val good = Release("0.5.0", "Better", "https://p", "https://github.com/larroldxii/plexora/releases/download/v0.5.0/Plexora-0.5.0.apk", 11, sha)
        assertTrue(good.checkable)
        assertFalse(good.copy(sha256 = "").checkable || good.copy(size = 0).checkable || good.copy(download = "https://github.com/other/plexora/releases/download/a.apk").checkable)
        // Another file, one that's cut short or too long, or none: nothing stays behind.
        for (bad in listOf(good.copy(sha256 = sha.reversed()), good.copy(size = 12), good.copy(size = 5), good.copy(download = good.download + "x"))) {
            assertThrows(PlexException::class.java) { updates("0.4.0").fetch(bad) }
            assertEquals(emptyList<String>(), File(dir, "update").list()!!.toList())
            assertNull(updates("0.4.0").waiting())
        }
        val at = ArrayList<Int>()
        assertEquals("the new app", updates("0.4.0").fetch(good) { p -> at += p }.readText())
        assertEquals(100, at.last())
        // It waits, also after a restart, and isn't downloaded twice.
        assertEquals(good, updates("0.4.0").waiting())
        val asked = it.asked.size
        updates("0.4.0").fetch(good)
        assertEquals(asked, it.asked.size)
        // Once it's installed, it goes.
        assertNull(updates("0.5.0").waiting())
        assertFalse(File(dir, "update").exists())
    }
}
