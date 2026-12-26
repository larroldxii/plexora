package com.plexora.app

import androidx.test.core.app.ApplicationProvider
import com.plexora.app.player.MusicPlayer
import com.plexora.core.Track
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.random.Random

@RunWith(RobolectricTestRunner::class)
@Config(application = TestApp::class, sdk = [36])
class MusicPlayerTest {
    private val plex = SamplePlex()
    private lateinit var player: MusicPlayer
    private fun songs(from: Int, n: Int) = List(n) { Track(key = "${1000 + from + it}", title = "Song ${from + it}", artist = "x", codec = "flac", part = "/p") }

    @Before
    fun start() {
        val app = ApplicationProvider.getApplicationContext<TestApp>()
        app.signIn(plex)
        player = app.parts.player
    }

    @After
    fun stop() = plex.close()

    private val queue get() = player.state.value.queue

    /** ExoPlayer has the queue's songs, in its order, with the same one on. */
    private fun same(what: String) {
        assertEquals(what, queue.items.map { "${it.id}" }, (0 until player.exo.mediaItemCount).map { player.exo.getMediaItemAt(it).mediaId })
        if (queue.items.isNotEmpty()) assertEquals(what, queue.index, player.exo.currentMediaItemIndex)
    }

    @Test
    fun exoPlayersListFollowsEveryChange() {
        val random = Random(7)
        player.play(songs(0, 8), 3)
        player.exo.pause()
        same("start")
        repeat(400) { i ->
            val q = queue
            val what = when (random.nextInt(9)) {
                0 -> "next".also { player.addNext(songs(random.nextInt(90), 2)) }
                1 -> "last".also { player.addLast(songs(random.nextInt(90), 1)) }
                2, 3 -> "remove".also { q.items.randomOrNull(random)?.let { player.remove(it.id) } }
                4 -> "move".also { if (q.items.size > 1) player.move(random.nextInt(q.items.size), random.nextInt(q.items.size)) }
                5 -> "shuffle".also { player.toggleShuffle() }
                6 -> "skip".also { player.next() }
                7 -> "jump".also { q.items.randomOrNull(random)?.let { player.jump(it.id) } }
                else -> "back".also { player.previous() }
            }
            player.exo.pause()
            same("$i: $what")
        }
    }

    @Test
    fun whatOtherAppsCanReadHoldsNoSignIn() {
        player.play(songs(0, 1).map { it.copy(thumb = "/library/thumb/1") })
        val item = player.exo.getMediaItemAt(0)
        assertEquals("plexora:1000", item.localConfiguration!!.uri.toString())
        assertEquals("/library/thumb/1", item.mediaMetadata.artworkUri!!.schemeSpecificPart)
        assertEquals("plexora-cover", item.mediaMetadata.artworkUri!!.scheme)
    }
}
