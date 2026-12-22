package com.musichub.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.VolumeProvider
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

/**
 * The music's foreground service: a media notification and a MediaSession, so the lock screen,
 * the notification shade, Bluetooth headsets and Android Auto-style controls can see and steer
 * what Plexora plays, and so Android keeps the app running with the screen off.
 *
 * The music itself plays in the app's Rust engine; this only mirrors [PlaybackBridge.now].
 */
class PlaybackService : Service() {
  companion object {
    private const val TAG = "PlexHub"
    private const val CHANNEL = "playback"
    private const val NOTIFICATION_ID = 1
    private const val CLOSE = "close"

    /** The running service, if any (used on the main thread only). */
    var current: PlaybackService? = null
      private set
  }

  private lateinit var session: MediaSession
  private var wake: PowerManager.WakeLock? = null
  private var wifi: WifiManager.WifiLock? = null
  private var artUrl = ""
  private var art: Bitmap? = null
  private var inForeground = false

  // Audio focus: other apps pause for Plexora. Plexora pauses for calls and other apps' music
  // (picking up again after a call), and only turns down for short sounds such as notifications
  // and navigation prompts, playing on under them.
  private lateinit var audio: AudioManager
  private lateinit var focusRequest: AudioFocusRequest
  private var hasFocus = false
  private var resumeOnGain = false
  private val onFocusChange = AudioManager.OnAudioFocusChangeListener { change ->
    when (change) {
      AudioManager.AUDIOFOCUS_LOSS -> {
        hasFocus = false
        resumeOnGain = false
        PlaybackBridge.duck(false)
        PlaybackBridge.action("pause")
      }
      AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
        resumeOnGain = PlaybackBridge.now.state == "playing"
        PlaybackBridge.duck(false)
        PlaybackBridge.action("pause")
      }
      AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> PlaybackBridge.duck(true)
      AudioManager.AUDIOFOCUS_GAIN -> {
        hasFocus = true
        PlaybackBridge.duck(false)
        if (resumeOnGain) PlaybackBridge.action("play")
        resumeOnGain = false
      }
    }
  }

  // Headphones pulled out or Bluetooth gone: pause rather than play out of the speaker.
  private val noisy = object : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
      if (intent.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY && PlaybackBridge.now.state == "playing" && !PlaybackBridge.away) {
        PlaybackBridge.action("pause")
      }
    }
  }

  override fun onBind(intent: Intent?): IBinder? = null

  override fun onCreate() {
    super.onCreate()
    current = this
    val nm = getSystemService(NotificationManager::class.java)
    nm.createNotificationChannel(
      NotificationChannel(CHANNEL, "Playback", NotificationManager.IMPORTANCE_LOW).apply {
        description = "What's playing, with play, pause and skip"
        setShowBadge(false)
      }
    )
    session = MediaSession(this, "Plexora").apply {
      setCallback(object : MediaSession.Callback() {
        override fun onPlay() = PlaybackBridge.action("play")
        override fun onPause() = PlaybackBridge.action("pause")
        override fun onSkipToNext() = PlaybackBridge.action("next")
        override fun onSkipToPrevious() = PlaybackBridge.action("previous")
        override fun onStop() = PlaybackBridge.action("stop")
        override fun onSeekTo(pos: Long) = PlaybackBridge.action("seek", pos)
        override fun onCustomAction(action: String, extras: android.os.Bundle?) {
          if (action == CLOSE) close()
        }
      })
      setSessionActivity(openAppIntent())
      isActive = true
    }
    syncVolume()
    val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
    wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PlexHub:playback").apply { setReferenceCounted(false) }
    val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
    @Suppress("DEPRECATION")
    val mode = if (Build.VERSION.SDK_INT >= 29) WifiManager.WIFI_MODE_FULL_LOW_LATENCY else WifiManager.WIFI_MODE_FULL_HIGH_PERF
    wifi = wm.createWifiLock(mode, "PlexHub:stream").apply { setReferenceCounted(false) }

    audio = getSystemService(AudioManager::class.java)
    focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
      .setAudioAttributes(
        AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
      )
      .setOnAudioFocusChangeListener(onFocusChange)
      // Ducking is done here (onFocusChange), not by Android: it can't turn down the engine's
      // AAudio output itself.
      .setWillPauseWhenDucked(true)
      .build()
    val filter = IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
    if (Build.VERSION.SDK_INT >= 33) registerReceiver(noisy, filter, Context.RECEIVER_NOT_EXPORTED)
    else registerReceiver(noisy, filter)
  }

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    when (val a = intent?.action) {
      null -> {}
      CLOSE -> { close(); return START_NOT_STICKY }
      else -> PlaybackBridge.action(a)
    }
    render()
    return START_NOT_STICKY
  }

  /** The music has moved to a speaker: other apps' sound is none of its business now. */
  fun dropFocus() {
    if (hasFocus) audio.abandonAudioFocusRequest(focusRequest)
    hasFocus = false
    resumeOnGain = false
  }

  /**
   * While a speaker plays, the phone's volume buttons (with the screen off too) and Android's volume
   * slider are the speaker's: the session says it plays elsewhere, at [PlaybackBridge.castVolume].
   */
  private var remote: VolumeProvider? = null

  fun syncVolume() {
    val v = if (PlaybackBridge.away) PlaybackBridge.castVolume else -1
    if (v < 0) {
      if (remote != null) session.setPlaybackToLocal(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build())
      remote = null
      return
    }
    val step = PlaybackBridge.VOLUME_STEP
    val at = (v + step / 2) / step
    val r = remote
    if (r != null) {
      if (r.currentVolume != at) r.currentVolume = at
      return
    }
    remote = object : VolumeProvider(VOLUME_CONTROL_ABSOLUTE, 100 / step, at) {
      override fun onSetVolumeTo(volume: Int) = PlaybackBridge.changeCastVolume(volume * step, false)
      override fun onAdjustVolume(direction: Int) {
        // (0 is the button let go; bigger ones are mute and unmute)
        if (direction == 1 || direction == -1) PlaybackBridge.changeCastVolume(PlaybackBridge.castVolume + direction * step, false)
      }
    }.also { session.setPlaybackToRemote(it) }
  }

  /** A volume button pressed in the app: the same, with Android's slider. False: nothing to change here. */
  fun adjustRemote(dir: Int): Boolean {
    if (remote == null) return false
    session.controller.adjustVolume(dir, AudioManager.FLAG_SHOW_UI)
    return true
  }

  /** Shows [PlaybackBridge.now]: the session's state and metadata, and the notification. */
  fun render() {
    val np = PlaybackBridge.now
    if (np.state == "stopped") { shutdown(); return }
    val playing = np.state == "playing"

    if (np.artUrl != artUrl) {
      artUrl = np.artUrl
      art = null
      loadArt(np.artUrl)
    }
    session.setMetadata(
      MediaMetadata.Builder()
        .putString(MediaMetadata.METADATA_KEY_TITLE, np.title)
        .putString(MediaMetadata.METADATA_KEY_ARTIST, np.artist)
        .putString(MediaMetadata.METADATA_KEY_ALBUM, np.album)
        .putLong(MediaMetadata.METADATA_KEY_DURATION, np.durMs)
        .apply { art?.let { putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, it) } }
        .build()
    )
    session.setPlaybackState(
      PlaybackState.Builder()
        .setActions(
          PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or
            PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS or
            PlaybackState.ACTION_SEEK_TO or PlaybackState.ACTION_STOP
        )
        .setState(if (playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED, np.posMs, if (playing) 1f else 0f, np.at)
        .addCustomAction(PlaybackState.CustomAction.Builder(CLOSE, "Close", android.R.drawable.ic_menu_close_clear_cancel).build())
        .build()
    )

    NowPlayingWidget.refresh(this, art)
    val n = notification(np, playing)
    if (!inForeground) {
      try {
        if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        else startForeground(NOTIFICATION_ID, n)
        inForeground = true
      } catch (e: Exception) {
        Log.w(TAG, "Couldn't show the playback notification: $e")
        stopSelf()
        return
      }
    } else {
      getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, n)
    }

    // Keep the CPU and Wi-Fi awake while music streams; let them sleep when it's paused.
    if (playing) {
      wake?.acquire(6 * 60 * 60 * 1000L)
      wifi?.acquire()
      if (!hasFocus && !PlaybackBridge.away) {
        hasFocus = audio.requestAudioFocus(focusRequest) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
      }
    } else {
      if (wake?.isHeld == true) wake?.release()
      if (wifi?.isHeld == true) wifi?.release()
    }
  }

  private fun notification(np: PlaybackBridge.NowPlaying, playing: Boolean): Notification {
    fun act(icon: Int, title: String, action: String) =
      Notification.Action.Builder(android.graphics.drawable.Icon.createWithResource(this, icon), title, serviceIntent(action)).build()
    return Notification.Builder(this, CHANNEL)
      .setSmallIcon(R.drawable.ic_stat_plexhub)
      .setContentTitle(np.title.ifEmpty { "Plexora" })
      .setContentText(listOf(np.artist, np.album).filter { it.isNotEmpty() }.joinToString(" • "))
      .setLargeIcon(art)
      .setContentIntent(openAppIntent())
      .setDeleteIntent(serviceIntent(CLOSE))
      .setVisibility(Notification.VISIBILITY_PUBLIC)
      .setCategory(Notification.CATEGORY_TRANSPORT)
      .setOngoing(playing)
      .setShowWhen(false)
      .addAction(act(android.R.drawable.ic_media_previous, "Previous", "previous"))
      .addAction(
        if (playing) act(android.R.drawable.ic_media_pause, "Pause", "pause")
        else act(android.R.drawable.ic_media_play, "Play", "play")
      )
      .addAction(act(android.R.drawable.ic_media_next, "Next", "next"))
      .setStyle(Notification.MediaStyle().setMediaSession(session.sessionToken).setShowActionsInCompactView(0, 1, 2))
      .build()
  }

  private fun serviceIntent(action: String): PendingIntent =
    PendingIntent.getService(
      this, action.hashCode(),
      Intent(this, PlaybackService::class.java).setAction(action),
      PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

  private fun openAppIntent(): PendingIntent =
    PendingIntent.getActivity(
      this, 0,
      Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
      PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

  /** The cover, fetched from Plex off the main thread; the notification is drawn again with it. */
  private fun loadArt(url: String) {
    if (url.isEmpty()) return
    thread(name = "PlexHub-art", isDaemon = true) {
      val bmp = try {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 8000
        c.readTimeout = 8000
        c.inputStream.use { BitmapFactory.decodeStream(it) }
      } catch (e: Exception) {
        null
      }
      if (bmp != null) {
        android.os.Handler(mainLooper).post {
          if (url == artUrl && current === this) {
            art = bmp
            render()
          }
        }
      }
    }
  }

  /** "Close" on the notification: pause, and take the notification away. */
  private fun close() {
    PlaybackBridge.action("pause")
    shutdown()
  }

  fun shutdown() {
    // Updates from now on start a new service (when music plays again) rather than this one.
    if (current === this) current = null
    NowPlayingWidget.refresh(this)
    if (wake?.isHeld == true) wake?.release()
    if (wifi?.isHeld == true) wifi?.release()
    if (inForeground) {
      stopForeground(STOP_FOREGROUND_REMOVE)
      inForeground = false
    }
    stopSelf()
  }

  override fun onDestroy() {
    if (current === this) current = null
    if (wake?.isHeld == true) wake?.release()
    if (wifi?.isHeld == true) wifi?.release()
    if (hasFocus) audio.abandonAudioFocusRequest(focusRequest)
    hasFocus = false
    PlaybackBridge.duck(false)
    try { unregisterReceiver(noisy) } catch (e: IllegalArgumentException) { }
    session.isActive = false
    session.release()
    super.onDestroy()
  }
}
