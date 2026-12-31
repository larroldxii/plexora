package com.plexora.app

import android.app.ForegroundServiceStartNotAllowedException
import android.content.Context
import android.content.Intent
import androidx.annotation.OptIn
import androidx.annotation.RequiresApi
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaButtonReceiver

/**
 * A headset's play button while Plexora is closed. Android sends it here when Plexora was the last to
 * play, and the queue from last time goes on. (While it's open, the button goes to its session.)
 */
@OptIn(UnstableApi::class)
class HeadsetButton : MediaButtonReceiver() {
    /** Once the playback service is started it has to play, so with nothing to go on with it isn't. */
    override fun shouldStartForegroundService(context: Context, intent: Intent): Boolean {
        val player = (context.applicationContext as PlexoraApp).parts.player
        if (player.state.value.track == null) return false
        player.rewindIfOver()
        return true
    }

    @RequiresApi(31)
    override fun onForegroundServiceStartNotAllowedException(context: Context, intent: Intent, e: ForegroundServiceStartNotAllowedException) =
        (context.applicationContext as PlexoraApp).parts.log.add("headset", "$e")
}
