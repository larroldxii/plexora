package com.musichub.app

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.format.DateUtils
import android.util.Log
import android.view.View
import android.widget.RemoteViews
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

/**
 * The Now playing widget, for the home screen and for lock screen hosts such as Good Lock's
 * LockStar: the cover, where the song is and how long it is (a Chronometer, so it counts on its own
 * while the song plays), the song and artist, and previous, play / pause and next.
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

    /** The cover shown, made small enough for a widget (Android limits what a widget may carry);
     *  [artKey]: the link it's for. */
    private var art: Bitmap? = null
    private var artFrom: Bitmap? = null
    private var artKey = ""
    private val main = Handler(Looper.getMainLooper())

    /** Draws every placed Now playing widget again, with [cover] (the notification's) if there is
     *  one; otherwise the widget fetches the song's cover itself (the notification may not be up,
     *  say when the app has just started with the music paused). */
    fun refresh(ctx: Context, cover: Bitmap? = null) {
      val app = ctx.applicationContext
      val url = PlaybackBridge.now.artUrl
      if (cover != null) {
        if (cover !== artFrom) {
          artFrom = cover
          art = small(cover)
        }
        artKey = url
      } else if (url != artKey) {
        artFrom = null
        art = null
        artKey = url
        if (url.isNotEmpty()) load(app, url)
      }
      try {
        val mgr = AppWidgetManager.getInstance(app)
        val ids = mgr.getAppWidgetIds(ComponentName(app, NowPlayingWidget::class.java))
        if (ids.isNotEmpty()) mgr.updateAppWidget(ids, views(app))
      } catch (e: Exception) {
        Log.w(TAG, "Couldn't update the widget: $e")
      }
    }

    private fun load(app: Context, url: String) {
      thread(name = "PlexHub-widget-art", isDaemon = true) {
        val bmp = try {
          val c = URL(url).openConnection() as HttpURLConnection
          c.connectTimeout = 8000
          c.readTimeout = 8000
          c.inputStream.use { BitmapFactory.decodeStream(it) }
        } catch (e: Exception) {
          null
        }
        if (bmp != null) main.post { if (artKey == url && PlaybackBridge.now.artUrl == url) refresh(app, bmp) }
      }
    }

    private fun small(b: Bitmap): Bitmap {
      val big = maxOf(b.width, b.height)
      if (big <= ART_MAX) return b
      val k = ART_MAX.toFloat() / big
      return Bitmap.createScaledBitmap(b, maxOf(1, (b.width * k).toInt()), maxOf(1, (b.height * k).toInt()), true)
    }

    private fun views(ctx: Context): RemoteViews {
      val v = RemoteViews(ctx.packageName, R.layout.widget_now_playing)
      val np = PlaybackBridge.now
      val active = np.state != "stopped" && np.title.isNotEmpty()
      val playing = np.state == "playing"
      v.setTextViewText(R.id.w_title, if (active) np.title else ctx.getString(R.string.widget_idle))
      v.setTextViewText(R.id.w_artist, if (active) np.artist.ifEmpty { np.album } else ctx.getString(R.string.app_name))
      val cover = if (active) art else null
      if (cover != null) v.setImageViewBitmap(R.id.w_art, cover) else v.setImageViewResource(R.id.w_art, R.drawable.widget_note)
      v.setImageViewResource(R.id.w_play, if (playing) R.drawable.widget_pause else R.drawable.widget_play)
      v.setContentDescription(R.id.w_play, if (playing) "Pause" else "Play")

      // "1:05 - 3:26": where the song is, counting while it plays (paused, it stays put).
      if (active && np.durMs > 0) {
        val pos = np.posMs + if (playing) SystemClock.elapsedRealtime() - np.at else 0
        val dur = DateUtils.formatElapsedTime(np.durMs / 1000)
        v.setChronometer(R.id.w_time, SystemClock.elapsedRealtime() - pos, "%s - $dur", playing)
        v.setViewVisibility(R.id.w_time, View.VISIBLE)
      } else {
        v.setChronometer(R.id.w_time, SystemClock.elapsedRealtime(), null, false)
        v.setViewVisibility(R.id.w_time, View.GONE)
      }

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
