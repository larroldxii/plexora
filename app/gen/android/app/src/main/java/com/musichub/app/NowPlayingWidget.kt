package com.musichub.app

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.util.Log
import android.widget.RemoteViews

/**
 * The Now playing widget, for the home screen and for lock screen hosts such as Good Lock's
 * LockStar: the cover, the song and artist, and previous, play / pause and next.
 *
 * It shows [PlaybackBridge.now], drawn again by [PlaybackService] whenever the notification is
 * ([refresh]). Its buttons come back here ([onReceive]) and go to the app's engine like the
 * notification's; with nothing playing (or the app closed) a tap anywhere opens Plexora.
 */
class NowPlayingWidget : AppWidgetProvider() {
  companion object {
    private const val TAG = "PlexHub"
    private const val ACTION = "com.musichub.app.WIDGET"
    private const val EXTRA = "do"
    private const val ART_MAX = 256

    /** The cover shown, made small enough for a widget (Android limits what a widget may carry). */
    private var art: Bitmap? = null
    private var artFrom: Bitmap? = null

    /** Draws every placed Now playing widget again, with [cover] (the notification's) if any. */
    fun refresh(ctx: Context, cover: Bitmap? = artFrom) {
      val app = ctx.applicationContext
      if (cover !== artFrom) {
        artFrom = cover
        art = cover?.let { small(it) }
      }
      try {
        val mgr = AppWidgetManager.getInstance(app)
        val ids = mgr.getAppWidgetIds(ComponentName(app, NowPlayingWidget::class.java))
        if (ids.isNotEmpty()) mgr.updateAppWidget(ids, views(app))
      } catch (e: Exception) {
        Log.w(TAG, "Couldn't update the widget: $e")
      }
    }

    private fun small(b: Bitmap): Bitmap {
      val big = maxOf(b.width, b.height)
      if (big <= ART_MAX) return b
      val k = ART_MAX.toFloat() / big
      return Bitmap.createScaledBitmap(b, maxOf(1, (b.width * k).toInt()), maxOf(1, (b.height * k).toInt()), true)
    }

    private fun views(ctx: Context): RemoteViews {
      val np = PlaybackBridge.now
      val active = np.state != "stopped" && np.title.isNotEmpty()
      val playing = np.state == "playing"
      val v = RemoteViews(ctx.packageName, R.layout.widget_now_playing)
      v.setTextViewText(R.id.w_title, if (active) np.title else ctx.getString(R.string.widget_idle))
      v.setTextViewText(R.id.w_artist, if (active) np.artist.ifEmpty { np.album } else ctx.getString(R.string.app_name))
      val cover = if (active) art else null
      if (cover != null) v.setImageViewBitmap(R.id.w_art, cover) else v.setImageViewResource(R.id.w_art, R.drawable.widget_note)
      v.setImageViewResource(R.id.w_play, if (playing) R.drawable.widget_pause else R.drawable.widget_play)
      v.setContentDescription(R.id.w_play, if (playing) "Pause" else "Play")

      val open = PendingIntent.getActivity(
        ctx, 0,
        Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
      )
      v.setOnClickPendingIntent(R.id.w_root, open)
      v.setOnClickPendingIntent(R.id.w_art, open)
      v.setOnClickPendingIntent(R.id.w_text, open)
      fun button(id: Int, action: String) =
        v.setOnClickPendingIntent(id, if (!active) open else PendingIntent.getBroadcast(
          ctx, ("widget-$action").hashCode(),
          Intent(ctx, NowPlayingWidget::class.java).setAction(ACTION).putExtra(EXTRA, action),
          PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        ))
      button(R.id.w_prev, "previous")
      button(R.id.w_play, if (playing) "pause" else "play")
      button(R.id.w_next, "next")
      return v
    }
  }

  override fun onUpdate(ctx: Context, mgr: AppWidgetManager, ids: IntArray) {
    mgr.updateAppWidget(ids, views(ctx.applicationContext))
  }

  override fun onReceive(ctx: Context, intent: Intent) {
    if (intent.action != ACTION) { super.onReceive(ctx, intent); return }
    val action = intent.getStringExtra(EXTRA) ?: return
    // Nothing to steer (the app was closed since it was drawn): show that, so a tap opens the app.
    if (PlaybackBridge.now.state == "stopped") { refresh(ctx); return }
    PlaybackBridge.action(action)
  }
}
