package com.plexora.app

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.view.KeyEvent
import androidx.media3.common.Player
import com.plexora.app.player.MusicPlayer
import com.plexora.app.player.PlaybackService

/**
 * The tile in Quick Settings: a tap pauses what plays or goes on with it, and with nothing to go on
 * with, shuffles the library. It's lit while music plays. Android only asks it what to show when
 * [refresh] says there's something new (it's an "active" tile, see the manifest).
 */
class PlayingTile : TileService() {
    private val parts get() = (application as PlexoraApp).parts

    override fun onStartListening() {
        val tile = qsTile ?: return
        val face = face(parts).also { shown = it }
        tile.state = if (face.playing) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = getString(R.string.app_name)
        if (Build.VERSION.SDK_INT >= 29) tile.subtitle = face.about
        if (Build.VERSION.SDK_INT >= 30) tile.stateDescription = if (face.playing) "Playing" else "Paused"
        tile.updateTile()
    }

    override fun onClick() {
        val player = parts.player
        val has = player.state.value.track != null
        main.removeCallbacksAndMessages(CHECK)
        when {
            player.state.value.playing -> player.out.pause()
            starting -> Unit
            !has && !parts.connected -> open(null)
            refused -> {
                refused = false
                open(MainActivity.PLAY)
            }
            else -> try {
                startForegroundService(if (has) goOn(player) else Intent(this, PlaybackService::class.java).setAction(PlaybackService.SHUFFLE_LIBRARY))
                if (has) check(applicationContext)
            } catch (e: IllegalStateException) {
                // Android doesn't let it start from here: the app can, once it's on the screen.
                parts.log.add("tile", "$e")
                open(MainActivity.PLAY)
            }
        }
    }

    /** Wakes the playback service as a headset's play button does. */
    private fun goOn(player: MusicPlayer): Intent {
        // (after the last song, from the first again)
        if (player.out.playbackState == Player.STATE_ENDED) player.out.seekTo(0, 0)
        return Intent(Intent.ACTION_MEDIA_BUTTON).setClass(this, PlaybackService::class.java)
            .putExtra(Intent.EXTRA_KEY_EVENT, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY))
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    private fun open(page: String?) {
        val intent = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (page != null) intent.setAction(Intent.ACTION_VIEW).putExtra(MainActivity.PAGE, page)
        if (Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(PendingIntent.getActivity(this, 2, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }

    private data class Face(val playing: Boolean, val about: String)

    companion object {
        private val main = Handler(Looper.getMainLooper())
        private val CHECK = Any()
        private const val CHECK_MS = 3000L

        private var shown: Face? = null

        /** The library is being read, to shuffle it. */
        var starting = false

        /**
         * Android 17 may keep music silent that an app starts out of sight. The last tap came to
         * nothing, so the next one opens the app and plays there.
         */
        private var refused = false

        private fun face(parts: Parts): Face {
            val state = parts.player.state.value
            return Face(
                state.playing,
                when {
                    starting -> "Shuffling…"
                    state.track != null -> state.track!!.title
                    parts.connected -> "Shuffle my library"
                    else -> "Connect to Plex first"
                },
            )
        }

        /** Looks a little after a tap whether the music really started. */
        fun check(app: Context) {
            main.removeCallbacksAndMessages(CHECK)
            main.postAtTime({
                val parts = (app as PlexoraApp).parts
                if (!parts.player.out.playWhenReady) {
                    refused = true
                    parts.log.add("tile", "The music didn't start from Quick Settings.")
                }
            }, CHECK, SystemClock.uptimeMillis() + CHECK_MS)
        }

        fun follow(app: Context, player: MusicPlayer) = player.follow(object : Player.Listener {
            override fun onEvents(p: Player, events: Player.Events) {
                if (player.state.value.playing) refused = false
                if (events.containsAny(Player.EVENT_MEDIA_ITEM_TRANSITION, Player.EVENT_TIMELINE_CHANGED, Player.EVENT_PLAYBACK_STATE_CHANGED, Player.EVENT_PLAY_WHEN_READY_CHANGED)) refresh(app)
            }
        })

        /** Has the tile drawn again when it would show something else. */
        fun refresh(app: Context) {
            val face = face((app.applicationContext as PlexoraApp).parts)
            if (face == shown) return
            shown = face
            try {
                requestListeningState(app, ComponentName(app, PlayingTile::class.java))
            } catch (e: RuntimeException) {
                // (some phones throw when they have no such tiles: the music doesn't stop for that)
            }
        }
    }
}
