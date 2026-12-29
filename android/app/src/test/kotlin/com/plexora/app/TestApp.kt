package com.plexora.app

import coil3.PlatformContext
import coil3.disk.DiskCache
import com.plexora.core.SecretBox
import kotlinx.coroutines.Dispatchers
import okio.Path.Companion.toOkioPath
import java.io.File

/** The app without the Keystore, which these tests don't have, and never asking the real plex.tv. */
class TestApp : PlexoraApp() {
    /** The pretend server also answers for plex.tv and other sites. */
    private var site = "http://127.0.0.1:1"
    override val box: SecretBox get() = Open

    /** The first is the one music is heard on. */
    val speakers = ArrayList<SilentSink>()
    override val parts by lazy { Parts(this, Open, plexTv = site, sink = { _, _, _ -> SilentSink().also { speakers += it } }, sites = { "$site/${it.substringAfter("://")}" }) }

    /**
     * Pictures are decoded on the main thread: Robolectric crashes now and then when that's done on others.
     * They're kept in this test's own folder, not in one it shares with the tests running beside it.
     */
    override fun newImageLoader(context: PlatformContext) =
        super.newImageLoader(context).newBuilder().decoderCoroutineContext(Dispatchers.Main.immediate)
            .diskCache { DiskCache.Builder().directory(File(cacheDir, "covers").toOkioPath()).build() }.build()

    private object Open : SecretBox {
        override fun seal(plain: ByteArray) = plain
        override fun open(sealed: ByteArray) = sealed
    }

    fun signIn(plex: SamplePlex) {
        site = plex.url
        parts.settings.update { it.copy(token = "tok", serverUrl = plex.url, serverId = "sample", serverName = "Attic", serverVia = "home", sectionKey = "1", sectionTitle = "Music") }
    }
}
