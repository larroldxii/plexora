package com.musichub.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.util.Log

/**
 * Keeps playlists downloading with the screen off or another app in front: a notification with how
 * far it is, and the CPU and Wi-Fi kept awake. The downloading itself is Rust's (core/src/offline.rs),
 * which says how it goes through [PlaybackBridge.download].
 */
class DownloadService : Service() {
  private var wake: PowerManager.WakeLock? = null
  private var wifi: WifiManager.WifiLock? = null

  override fun onBind(intent: Intent?): IBinder? = null

  override fun onCreate() {
    super.onCreate()
    current = this
    getSystemService(NotificationManager::class.java).createNotificationChannel(
      NotificationChannel(CHANNEL, "Downloads", NotificationManager.IMPORTANCE_LOW).apply {
        description = "Playlists being saved on this phone"
        setShowBadge(false)
      }
    )
    wake = getSystemService(PowerManager::class.java)
      .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PlexHub:download").apply { setReferenceCounted(false) }
    @Suppress("DEPRECATION")
    wifi = applicationContext.getSystemService(WifiManager::class.java)
      .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "PlexHub:download").apply { setReferenceCounted(false) }
  }

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    try {
      if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIFICATION_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
      else startForeground(NOTIFICATION_ID, notification())
      wake?.acquire(6 * 60 * 60 * 1000L)
      wifi?.acquire()
    } catch (e: Exception) {
      Log.w(TAG, "Couldn't show the download notification: $e")
      stopSelf()
    }
    // (it may have ended before Android got round to starting this)
    if (title.isEmpty()) endSoon()
    return START_NOT_STICKY
  }

  /** Android gives downloads six hours a day in the background: after that it must stop. */
  override fun onTimeout(startId: Int, fgsType: Int) = stopSelf()

  override fun onDestroy() {
    if (current === this) current = null
    main.removeCallbacks(draw)
    drawing = false
    if (wake?.isHeld == true) wake?.release()
    if (wifi?.isHeld == true) wifi?.release()
    super.onDestroy()
  }

  private fun notification(): Notification {
    val open = Intent(this, MainActivity::class.java).setAction(MainActivity.GO).putExtra("page", "downloads").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    return Notification.Builder(this, CHANNEL)
      .setSmallIcon(R.drawable.ic_stat_plexhub)
      .setContentTitle(if (title.isEmpty()) "Downloading" else "Downloading $title")
      .setContentText(if (total > 0) "$done of $total songs" else "Starting\u2026")
      .setProgress(total, done, total == 0)
      .setContentIntent(PendingIntent.getActivity(this, 3, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
      .setCategory(Notification.CATEGORY_PROGRESS)
      .setOngoing(true)
      .setOnlyAlertOnce(true)
      .setShowWhen(false)
      .build()
  }

  /** All of this is used on the main thread only. */
  companion object {
    private const val TAG = "PlexHub"
    private const val CHANNEL = "downloads"
    private const val NOTIFICATION_ID = 3

    private val main = Handler(Looper.getMainLooper())
    private var current: DownloadService? = null
    private var title = ""
    private var done = 0
    private var total = 0

    private val end = Runnable { current?.stopSelf() }
    private var drawing = false
    private val draw = Runnable {
      drawing = false
      current?.let { if (title.isNotEmpty()) it.getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, it.notification()) }
    }

    /** Ends it, unless the next playlist starts first: Android won't let it start again with the app out of sight. */
    private fun endSoon() {
      main.removeCallbacks(end)
      main.postDelayed(end, 10_000)
    }

    fun tell(app: Context, title: String, done: Int, total: Int) {
      if (title.isEmpty()) {
        this.title = ""
        endSoon()
        return
      }
      main.removeCallbacks(end)
      this.title = title
      this.done = done
      this.total = total
      if (current == null) {
        try {
          app.startForegroundService(Intent(app, DownloadService::class.java))
        } catch (e: Exception) {
          // The app is out of sight: it downloads for as long as Android lets it.
          Log.w(TAG, "Couldn't start the download service: $e")
        }
      } else if (!drawing) {
        drawing = true
        // (Android drops notifications that change many times a second)
        main.postDelayed(draw, 500)
      }
    }
  }
}
