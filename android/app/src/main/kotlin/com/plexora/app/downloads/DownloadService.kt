package com.plexora.app.downloads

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
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.plexora.app.MainActivity
import com.plexora.app.PlexoraApp
import com.plexora.app.R
import com.plexora.core.DownloadsState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Keeps downloads going with the screen off or another app in front: a notification with how far
 * they are, and the CPU and Wi-Fi kept awake. The downloading itself is [Downloader]'s.
 */
class DownloadService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var wake: PowerManager.WakeLock
    private lateinit var wifi: WifiManager.WifiLock

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Downloads", NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) },
        )
        wake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Plexora:download").apply { setReferenceCounted(false) }
        @Suppress("DEPRECATION")
        wifi = applicationContext.getSystemService(WifiManager::class.java)
            .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "Plexora:download").apply { setReferenceCounted(false) }
        val state = (application as PlexoraApp).parts.downloader.state
        try {
            ServiceCompat.startForeground(this, ID, notification(state.value), if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0)
        } catch (e: IllegalStateException) {
            // The app is out of sight: it downloads for as long as Android lets it.
            stopSelf()
            return
        }
        wake.acquire(LONGEST_MS)
        wifi.acquire()
        scope.launch {
            var idle = 0
            // (looked at twice a second: Android drops notifications that change more often)
            while (idle < 10) {
                val s = state.value
                if (s.active == null) idle++ else idle = 0
                if (s.active != null) getSystemService(NotificationManager::class.java).notify(ID, notification(s))
                delay(500)
            }
            stopSelf()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_NOT_STICKY

    /** Android gives downloads six hours a day in the background: after that it must stop. */
    override fun onTimeout(startId: Int, fgsType: Int) = stopSelf()

    override fun onDestroy() {
        scope.cancel()
        if (wake.isHeld) wake.release()
        if (wifi.isHeld) wifi.release()
        super.onDestroy()
    }

    private fun notification(s: DownloadsState): Notification {
        val d = s.active?.let { s[it] }
        val total = d?.tracks?.size ?: 0
        val done = d?.let(s::savedOf) ?: 0
        val open = Intent(this, MainActivity::class.java).putExtra(MainActivity.PAGE, MainActivity.DOWNLOADS)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_plexora)
            .setContentTitle(if (d == null) "Downloading" else "Downloading ${d.title}")
            .setContentText(if (total > 0) "$done of $total songs" else "Starting…")
            .setProgress(total, done, total == 0)
            .setContentIntent(PendingIntent.getActivity(this, 1, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            .setCategory(Notification.CATEGORY_PROGRESS)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .build()
    }

    companion object {
        private const val CHANNEL = "downloads"
        private const val ID = 3
        private const val LONGEST_MS = 6 * 60 * 60 * 1000L

        fun start(app: Context) {
            try {
                app.startForegroundService(Intent(app, DownloadService::class.java))
            } catch (e: IllegalStateException) {
                // (as above)
            }
        }
    }
}
