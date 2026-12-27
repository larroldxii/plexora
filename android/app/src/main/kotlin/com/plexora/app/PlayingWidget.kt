package com.plexora.app

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.SystemClock
import android.text.format.DateUtils
import android.view.KeyEvent
import android.view.View
import android.widget.RemoteViews
import androidx.annotation.OptIn
import androidx.core.graphics.drawable.toBitmap
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import coil3.SingletonImageLoader
import coil3.asDrawable
import coil3.request.ImageRequest
import coil3.request.allowHardware
import com.plexora.app.player.MusicPlayer
import com.plexora.app.player.PlaybackService

/**
 * The Now playing widget, for the home screen and for lock screen hosts such as Good Lock's LockStar:
 * the cover, where the song is and how long it is (a Chronometer, so it counts on its own while the
 * song plays), the song and artist, and previous, play / pause and next.
 */
abstract class PlayingWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = draw(context.applicationContext)

    override fun onReceive(context: Context, intent: Intent) {
        val player = { (context.applicationContext as PlexoraApp).parts.player }
        when (intent.action) {
            PREVIOUS -> player().previous()
            PAUSE -> player().exo.pause()
            NEXT -> player().next()
            else -> super.onReceive(context, intent)
        }
    }

    companion object {
        /** The widget's class in this app: Android knows it by its name (see the manifest). */
        internal val KIND: Class<out PlayingWidget> = if (BuildConfig.OLD) com.musichub.app.NowPlayingWidget::class.java else NowPlayingWidget::class.java

        private const val PREVIOUS = "com.plexora.app.PREVIOUS"
        private const val PAUSE = "com.plexora.app.PAUSE"
        private const val NEXT = "com.plexora.app.NEXT"

        /** Android limits what a widget may carry. */
        private const val COVER_SIZE = 256

        private var cover: Bitmap? = null
        private var coverOf = ""

        /** Draws the widgets again whenever [player] changes what it does. */
        @OptIn(UnstableApi::class)
        fun follow(app: Context, player: MusicPlayer) = player.follow(object : Player.Listener {
            override fun onEvents(p: Player, events: Player.Events) {
                if (events.containsAny(
                        Player.EVENT_MEDIA_ITEM_TRANSITION, Player.EVENT_TIMELINE_CHANGED, Player.EVENT_IS_PLAYING_CHANGED,
                        Player.EVENT_PLAY_WHEN_READY_CHANGED, Player.EVENT_POSITION_DISCONTINUITY,
                    )
                ) draw(app)
            }
        })

        private fun ids(app: Context) = AppWidgetManager.getInstance(app)?.getAppWidgetIds(ComponentName(app, KIND)) ?: IntArray(0)

        fun draw(app: Context) {
            val ids = ids(app)
            if (ids.isEmpty()) return
            val player = (app as PlexoraApp).parts.player
            val thumb = player.state.value.track?.thumb.orEmpty()
            if (thumb != coverOf) {
                coverOf = thumb
                cover = null
                if (thumb.isNotEmpty()) loadCover(app, thumb)
            }
            AppWidgetManager.getInstance(app).updateAppWidget(ids, views(app, player))
        }

        private fun loadCover(app: Context, thumb: String) {
            val request = ImageRequest.Builder(app).data(Cover(thumb, COVER_SIZE)).size(COVER_SIZE).allowHardware(false).target(
                onSuccess = {
                    if (coverOf == thumb) {
                        cover = it.asDrawable(app.resources).toBitmap()
                        draw(app)
                    }
                },
            ).build()
            SingletonImageLoader.get(app).enqueue(request)
        }

        private fun views(app: Context, player: MusicPlayer): RemoteViews {
            val v = RemoteViews(app.packageName, R.layout.widget_now_playing)
            val state = player.state.value
            val track = state.track
            v.setTextViewText(R.id.w_title, track?.title ?: app.getString(R.string.widget_idle))
            v.setTextViewText(R.id.w_artist, track?.artist ?: app.getString(R.string.app_name))
            val art = cover
            if (track != null && art != null) v.setImageViewBitmap(R.id.w_art, art) else v.setImageViewResource(R.id.w_art, R.drawable.widget_note)
            v.setImageViewResource(R.id.w_play, if (state.playing) R.drawable.widget_pause else R.drawable.widget_play)
            v.setContentDescription(R.id.w_play, if (state.playing) "Pause" else "Play")

            // "1:05 - 3:26": where the song is, counting while it plays (paused, it stays put).
            val length = if (track == null) 0 else player.durationMs
            val time = if (length > 0) "%s - ${DateUtils.formatElapsedTime(length / 1000)}" else null
            v.setChronometer(R.id.w_time, SystemClock.elapsedRealtime() - player.positionMs, time, time != null && player.out.isPlaying)
            v.setViewVisibility(R.id.w_time, if (time != null) View.VISIBLE else View.GONE)

            val open = PendingIntent.getActivity(app, 0, Intent(app, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
            for (id in listOf(R.id.w_root, R.id.w_art, R.id.w_text)) v.setOnClickPendingIntent(id, open)
            fun button(id: Int, does: () -> PendingIntent) = v.setOnClickPendingIntent(id, if (track == null) open else does())
            button(R.id.w_prev) { broadcast(app, PREVIOUS) }
            button(R.id.w_play) { if (state.playing) broadcast(app, PAUSE) else play(app) }
            button(R.id.w_next) { broadcast(app, NEXT) }
            return v
        }

        private fun broadcast(app: Context, action: String) =
            PendingIntent.getBroadcast(app, 0, Intent(app, KIND).setAction(action), PendingIntent.FLAG_IMMUTABLE)

        /** Music that starts needs the playback service, which this wakes as a headset's button does. */
        private fun play(app: Context): PendingIntent {
            val key = Intent(Intent.ACTION_MEDIA_BUTTON).setClass(app, PlaybackService::class.java)
                .putExtra(Intent.EXTRA_KEY_EVENT, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY))
            return PendingIntent.getForegroundService(app, 0, key, PendingIntent.FLAG_IMMUTABLE)
        }
    }
}

/** The Now playing widget. */
class NowPlayingWidget : PlayingWidget()
