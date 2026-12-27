package com.plexora.app

import android.app.Application
import android.graphics.Bitmap
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
class BannerTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val files get() = app.filesDir.resolve("mine").list().orEmpty().toList()
    private val picture = ByteArrayOutputStream().also { Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()

    @Test
    fun aPictureOfYourOwnIsKept() {
        val banner = Banner(app)
        assertNull("nothing yet", banner.media)
        banner.use(banner.keep(ByteArrayInputStream(picture), "image/png", Banner.BANNER), Banner.BANNER)
        banner.use(banner.keep(ByteArrayInputStream(picture), "image/png", Banner.FACE), Banner.FACE)
        val again = Banner(app)
        assertArrayEquals("the next time", picture, again.media!!.file.readBytes())
        assertFalse(again.media!!.video)

        // Another one takes its place, and the one beside the name stays.
        Thread.sleep(5)
        again.use(again.keep(ByteArrayInputStream(picture), "video/mp4", Banner.BANNER), Banner.BANNER)
        assertTrue(Banner(app).media!!.video)
        assertEquals("only what's in use is kept", 2, files.size)
        again.use(null, Banner.BANNER)
        assertNull(Banner(app).media)
        assertTrue(Banner(app).face != null)
    }

    @Test
    fun whatCantBeShownIsRefused() {
        val banner = Banner(app)
        assertThrows(IOException::class.java) { banner.keep(ByteArrayInputStream(picture), "text/html", Banner.BANNER) }
        assertThrows(IOException::class.java) { banner.keep(ByteArrayInputStream(picture), "video/mp4", Banner.FACE) }
        val endless = object : InputStream() {
            override fun read() = 0
            override fun read(b: ByteArray, off: Int, len: Int) = len
        }
        assertThrows("too big", IOException::class.java) { banner.keep(endless, "image/png", Banner.BANNER) }
        assertEquals("nothing is left behind", emptyList<String>(), files)
    }
}
