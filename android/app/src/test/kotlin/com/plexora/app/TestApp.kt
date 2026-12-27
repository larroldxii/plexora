package com.plexora.app

import coil3.PlatformContext
import com.plexora.core.SecretBox
import kotlinx.coroutines.Dispatchers

/** The app without the Keystore, which these tests don't have, and never asking the real plex.tv. */
class TestApp : PlexoraApp() {
    /** The pretend server also answers for plex.tv and other sites. */
    private var site = "http://127.0.0.1:1"
    override val box: SecretBox get() = Open
    override val parts by lazy { Parts(this, Open, plexTv = site, sink = { _, _ -> SilentSink() }, sites = { "$site/${it.substringAfter("://")}" }) }

    /** Pictures are decoded on the main thread: Robolectric crashes now and then when that's done on others. */
    override fun newImageLoader(context: PlatformContext) =
        super.newImageLoader(context).newBuilder().decoderCoroutineContext(Dispatchers.Main.immediate).build()

    private object Open : SecretBox {
        override fun seal(plain: ByteArray) = plain
        override fun open(sealed: ByteArray) = sealed
    }

    fun signIn(plex: SamplePlex) {
        site = plex.url
        parts.settings.update { it.copy(token = "tok", serverUrl = plex.url, serverId = "sample", serverName = "Attic", serverVia = "home", sectionKey = "1", sectionTitle = "Music") }
    }
}
