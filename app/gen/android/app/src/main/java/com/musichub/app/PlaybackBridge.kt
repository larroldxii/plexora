package com.musichub.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log

/**
 * Where the Rust side (app/src/android.rs) meets Android. Rust calls [update] whenever the song
 * or play state changes and [openUrl] for sign-in pages; buttons on the notification, lock
 * screen or headset go back to Rust through [nativeMediaAction].
 */
object PlaybackBridge {
  private const val TAG = "PlexHub"
  private val main = Handler(Looper.getMainLooper())

  /** What's playing, as Rust last said. Read by [PlaybackService]. */
  class NowPlaying(
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val artUrl: String = "",
    /** "playing", "paused" or "stopped". */
    val state: String = "stopped",
    val posMs: Long = 0,
    val durMs: Long = 0,
    /** When [posMs] was true (SystemClock.elapsedRealtime). */
    val at: Long = 0,
  )

  @Volatile
  var now = NowPlaying()
    private set

  @JvmStatic
  fun update(ctx: Context, title: String, artist: String, album: String, art: String, state: String, posMs: Long, durMs: Long) {
    val app = ctx.applicationContext
    main.post {
      now = NowPlaying(title, artist, album, art, state, posMs, durMs, android.os.SystemClock.elapsedRealtime())
      val svc = PlaybackService.current
      when {
        state == "stopped" -> svc?.shutdown()
        svc != null -> svc.render()
        // The service starts with the music. Android may refuse while the app is in the
        // background (for instance when Plexamp starts the music); it then plays on without it.
        state == "playing" -> try {
          app.startForegroundService(Intent(app, PlaybackService::class.java))
        } catch (e: Exception) {
          Log.w(TAG, "Couldn't start the playback service: $e")
        }
      }
      // With no service to draw it (paused before it started, or Android refused it), the widget
      // still follows.
      if (PlaybackService.current == null) NowPlayingWidget.refresh(app)
    }
  }

  /** The music plays on a speaker (casting), not on this phone: its calls and headphones don't matter to it. */
  @Volatile
  var away = false
    private set

  @JvmStatic
  fun setAway(on: Boolean) {
    main.post {
      away = on
      PlaybackService.current?.let {
        if (on) it.dropFocus()
        it.syncVolume()
      }
    }
  }

  /** The volume of the player being cast to (0 to 100), or -1: not casting, or it hasn't said. Main thread only. */
  var castVolume = -1
    private set
  private var setAt = 0L

  @JvmStatic
  fun setCastVolume(v: Int) {
    main.post {
      // (just changed here: what the player says may be from before)
      if (v >= 0 && castVolume >= 0 && android.os.SystemClock.elapsedRealtime() - setAt < 2000) return@post
      castVolume = v
      PlaybackService.current?.syncVolume()
    }
  }

  /** Sets the volume there. [show]: the page shows it (Android's own slider isn't up). */
  fun changeCastVolume(v: Int, show: Boolean) {
    if (castVolume < 0) return
    castVolume = v.coerceIn(0, 100)
    setAt = android.os.SystemClock.elapsedRealtime()
    PlaybackService.current?.syncVolume()
    try {
      nativeCastVolume(castVolume, show)
    } catch (e: UnsatisfiedLinkError) {
    }
  }

  /** A volume button pressed in the app while casting: [dir] is 1 or -1. */
  fun volumeKey(dir: Int) {
    if (PlaybackService.current?.adjustRemote(dir) != true) changeCastVolume(castVolume + dir * VOLUME_STEP, true)
  }

  /** How much one press changes it (of 100). */
  const val VOLUME_STEP = 2

  /** A playlist is downloading ([done] of [total] songs), or no longer is (no title). */
  @JvmStatic
  fun download(ctx: Context, title: String, done: Int, total: Int) {
    val app = ctx.applicationContext
    main.post { DownloadService.tell(app, title, done, total) }
  }

  @JvmStatic
  fun openUrl(ctx: Context, url: String) {
    val app = ctx.applicationContext
    main.post {
      try {
        app.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
      } catch (e: Exception) {
        Log.w(TAG, "Couldn't open $url: $e")
      }
    }
  }

  /** A media button: "play", "pause", "toggle", "next", "previous", "stop" or "seek". */
  fun action(name: String, posMs: Long = 0) {
    try {
      nativeMediaAction(name, posMs)
    } catch (e: UnsatisfiedLinkError) {
      // The app's Rust library isn't loaded (the app was closed): nothing to control.
    }
  }

  /** Turns the music down (true) under another app's short sound, or back up (false). */
  fun duck(on: Boolean) {
    try {
      nativeDuck(on)
    } catch (e: UnsatisfiedLinkError) {
    }
  }

  @JvmStatic
  external fun nativeMediaAction(action: String, posMs: Long)

  @JvmStatic
  external fun nativeDuck(on: Boolean)

  @JvmStatic
  external fun nativeCastVolume(volume: Int, show: Boolean)
}
