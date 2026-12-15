package com.musichub.app

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.webkit.JavascriptInterface
import android.widget.RemoteViews
import org.json.JSONArray
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

/**
 * The Now playing widget, for the home screen and for lock screen hosts such as Good Lock's
 * LockStar: the cover, the song and artist, and previous, play / pause and next; and, when it's
 * tall enough, four favourite playlists under them (a tap opens Plexora and plays one).
 *
 * It shows [PlaybackBridge.now], drawn again by [PlaybackService] whenever the notification is
 * ([refresh]). Its buttons come back here ([onReceive]) and go to the app's engine like the
 * notification's; with nothing playing (or the app closed) a tap anywhere opens Plexora. The
 * playlists come from the page ([WidgetBridge]) and are kept (names and small covers, not their
 * links) so the widget shows them while the app is closed.
 */
class NowPlayingWidget : AppWidgetProvider() {
  companion object {
    private const val TAG = "PlexHub"
    private const val ACTION = "com.musichub.app.WIDGET"
    private const val EXTRA = "do"
    private const val ART_MAX = 256
    /** Shorter than this (dp) and the playlists are left out. */
    private const val BIG_MIN_HEIGHT = 120
    const val PLAY_PLAYLIST = "com.musichub.app.PLAY_PLAYLIST"
    const val EXTRA_PLAYLIST = "playlist"
    const val PLAYLISTS = 4

    /** The cover shown, made small enough for a widget (Android limits what a widget may carry),
     *  and the same cover blurred, behind the card ("cover glow"); [artKey]: the link they're for. */
    private var art: Bitmap? = null
    private var glow: Bitmap? = null
    private var artFrom: Bitmap? = null
    private var artKey = ""
    private val main = Handler(Looper.getMainLooper())

    private val TILES = listOf(R.id.w_pl0, R.id.w_pl1, R.id.w_pl2, R.id.w_pl3)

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
          glow = blur(art!!)
        }
        artKey = url
      } else if (url != artKey) {
        artFrom = null
        art = null
        glow = null
        artKey = url
        if (url.isNotEmpty()) load(app, url)
      }
      try {
        val mgr = AppWidgetManager.getInstance(app)
        for (id in mgr.getAppWidgetIds(ComponentName(app, NowPlayingWidget::class.java))) draw(app, mgr, id)
      } catch (e: Exception) {
        Log.w(TAG, "Couldn't update the widget: $e")
      }
    }

    private fun draw(ctx: Context, mgr: AppWidgetManager, id: Int) {
      // Tall enough for the playlists, or a host that doesn't say how tall it is.
      val h = mgr.getAppWidgetOptions(id)?.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 0) ?: 0
      val big = h == 0 || h >= BIG_MIN_HEIGHT
      mgr.updateAppWidget(id, views(ctx, big))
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

    /** A soft blur, cheaply: the cover shrunk to a few pixels and grown back, smoothed each way. */
    private fun blur(b: Bitmap): Bitmap {
      val tiny = Bitmap.createScaledBitmap(b, 10, 10, true)
      val mid = Bitmap.createScaledBitmap(tiny, 40, 40, true)
      return Bitmap.createScaledBitmap(mid, 200, 200, true)
    }

    fun small(b: Bitmap): Bitmap {
      val big = maxOf(b.width, b.height)
      if (big <= ART_MAX) return b
      val k = ART_MAX.toFloat() / big
      return Bitmap.createScaledBitmap(b, maxOf(1, (b.width * k).toInt()), maxOf(1, (b.height * k).toInt()), true)
    }

    private fun openIntent(ctx: Context): PendingIntent = PendingIntent.getActivity(
      ctx, 0,
      Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
      PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    private fun views(ctx: Context, big: Boolean): RemoteViews {
      val pls = WidgetBridge.saved(ctx)
      val v = RemoteViews(ctx.packageName, if (big && pls.isNotEmpty()) R.layout.widget_now_playing_big else R.layout.widget_now_playing)
      val np = PlaybackBridge.now
      val active = np.state != "stopped" && np.title.isNotEmpty()
      val playing = np.state == "playing"
      v.setTextViewText(R.id.w_title, if (active) np.title else ctx.getString(R.string.widget_idle))
      v.setTextViewText(R.id.w_artist, if (active) np.artist.ifEmpty { np.album } else ctx.getString(R.string.app_name))
      val cover = if (active) art else null
      if (cover != null) v.setImageViewBitmap(R.id.w_art, cover) else v.setImageViewResource(R.id.w_art, R.drawable.widget_note)
      val g = if (active) glow else null
      if (g != null) {
        v.setImageViewBitmap(R.id.w_glow, g)
        v.setViewVisibility(R.id.w_glow, android.view.View.VISIBLE)
      } else {
        v.setViewVisibility(R.id.w_glow, android.view.View.GONE)
      }
      v.setImageViewResource(R.id.w_play, if (playing) R.drawable.widget_pause else R.drawable.widget_play)
      v.setContentDescription(R.id.w_play, if (playing) "Pause" else "Play")

      val open = openIntent(ctx)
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

      if (big && pls.isNotEmpty()) {
        TILES.forEachIndexed { i, box ->
          val p = pls.getOrNull(i)
          if (p == null) {
            // Fewer than four favourites: the empty places keep the others the same size.
            v.setViewVisibility(box, android.view.View.INVISIBLE)
            return@forEachIndexed
          }
          v.setViewVisibility(box, android.view.View.VISIBLE)
          val bmp = WidgetBridge.cover(ctx, i)
          if (bmp != null) v.setImageViewBitmap(box, bmp) else v.setImageViewResource(box, R.drawable.widget_note)
          v.setContentDescription(box, "Play ${p.title}")
          v.setOnClickPendingIntent(box, PendingIntent.getActivity(
            ctx, 100 + i,
            Intent(ctx, MainActivity::class.java)
              .setAction(PLAY_PLAYLIST)
              .setData(Uri.parse("plexora-widget://playlist/$i"))
              .putExtra(EXTRA_PLAYLIST, p.key)
              .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
          ))
        }
      }
      return v
    }
  }

  override fun onUpdate(ctx: Context, mgr: AppWidgetManager, ids: IntArray) {
    for (id in ids) draw(ctx.applicationContext, mgr, id)
  }

  // Resized: with or without the playlists.
  override fun onAppWidgetOptionsChanged(ctx: Context, mgr: AppWidgetManager, id: Int, options: Bundle) {
    draw(ctx.applicationContext, mgr, id)
  }

  override fun onReceive(ctx: Context, intent: Intent) {
    if (intent.action != ACTION) { super.onReceive(ctx, intent); return }
    val action = intent.getStringExtra(EXTRA) ?: return
    // Nothing to steer (the app was closed since it was drawn): show that, so a tap opens the app.
    if (PlaybackBridge.now.state == "stopped") { refresh(ctx); return }
    PlaybackBridge.action(action)
  }
}

/**
 * The page's side of the widget's playlists (window.PlexHubWidget): [setPlaylists] with the first
 * four favourite playlists, and [takePending] for one tapped on the widget that opened the app.
 */
class WidgetBridge(private val ctx: Context) {
  class Playlist(val key: String, val title: String)

  companion object {
    private const val TAG = "PlexHub"
    private const val PREFS = "widget"
    private val main = Handler(Looper.getMainLooper())

    /** A playlist tapped on the widget, until the page takes it. */
    @Volatile var pending = ""

    fun saved(ctx: Context): List<Playlist> = try {
      val a = JSONArray(ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("playlists", "[]"))
      (0 until a.length()).map { a.getJSONObject(it) }.map { Playlist(it.optString("key"), it.optString("title")) }
        .filter { it.key.isNotEmpty() }
    } catch (e: Exception) {
      emptyList()
    }

    private fun coverFile(ctx: Context, i: Int) = File(File(ctx.filesDir, "widget"), "playlist$i.png")

    fun cover(ctx: Context, i: Int): Bitmap? = try {
      coverFile(ctx, i).takeIf { it.exists() }?.let { BitmapFactory.decodeFile(it.path) }
    } catch (e: Exception) {
      null
    }

    /** The intent that opened (or came back to) the app: a playlist tapped on the widget. */
    fun fromIntent(intent: Intent?): Boolean {
      if (intent?.action != NowPlayingWidget.PLAY_PLAYLIST) return false
      val key = intent.getStringExtra(NowPlayingWidget.EXTRA_PLAYLIST) ?: return false
      pending = key
      return true
    }
  }

  @JavascriptInterface
  fun takePending(): String {
    val k = pending
    pending = ""
    return k
  }

  /** [{ key, title, art }]: kept (key and title), and their covers fetched and kept as small pictures. */
  @JavascriptInterface
  fun setPlaylists(json: String) {
    val app = ctx.applicationContext
    thread(name = "PlexHub-widget", isDaemon = true) {
      try {
        val a = JSONArray(json)
        val keep = JSONArray()
        File(app.filesDir, "widget").mkdirs()
        for (i in 0 until minOf(a.length(), NowPlayingWidget.PLAYLISTS)) {
          val o = a.getJSONObject(i)
          keep.put(org.json.JSONObject().put("key", o.optString("key")).put("title", o.optString("title")))
          val bmp = o.optString("art").takeIf { it.isNotEmpty() }?.let { url ->
            try {
              val c = URL(url).openConnection() as HttpURLConnection
              c.connectTimeout = 8000
              c.readTimeout = 8000
              c.inputStream.use { BitmapFactory.decodeStream(it) }
            } catch (e: Exception) {
              null
            }
          }
          val f = coverFile(app, i)
          if (bmp != null) f.outputStream().use { NowPlayingWidget.small(bmp).compress(Bitmap.CompressFormat.PNG, 100, it) }
          else f.delete()
        }
        for (i in a.length() until NowPlayingWidget.PLAYLISTS) coverFile(app, i).delete()
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("playlists", keep.toString()).apply()
        main.post { NowPlayingWidget.refresh(app) }
      } catch (e: Exception) {
        Log.w(TAG, "Couldn't keep the widget's playlists: $e")
      }
    }
  }
}
