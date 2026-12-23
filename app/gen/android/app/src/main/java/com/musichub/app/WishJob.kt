package com.musichub.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.util.Log
import org.json.JSONArray
import kotlin.concurrent.thread

/**
 * Looks every few hours whether something on the Wishlist has turned up in the Plex library, and says
 * so in a notification. The looking is Rust's (wish_check in app/src/android.rs), on the list the page
 * keeps for it; Android runs this with the app closed too, when it suits the phone's battery.
 */
class WishJob : JobService() {
  override fun onStartJob(params: JobParameters): Boolean {
    thread(name = "wish-check") {
      val got = try {
        Aside.wishCheck(applicationContext, Aside.dir(this))
      } catch (e: Throwable) {
        Log.w("PlexHub", "Couldn't check the wishlist: $e")
        ""
      }
      if (got.isNotEmpty()) tell(JSONArray(got).let { a -> List(a.length()) { a.getString(it) } })
      jobFinished(params, false)
    }
    return true
  }

  override fun onStopJob(params: JobParameters) = true

  private fun tell(titles: List<String>) {
    if (titles.isEmpty()) return
    val nm = getSystemService(NotificationManager::class.java)
    nm.createNotificationChannel(NotificationChannel(CHANNEL, "Wishlist", NotificationManager.IMPORTANCE_DEFAULT).apply {
      description = "When something on your Wishlist is in your Plex library"
    })
    val open = Intent(this, MainActivity::class.java).setAction(MainActivity.GO).putExtra("page", "wishlist").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    nm.notify(titles.hashCode(), Notification.Builder(this, CHANNEL)
      .setSmallIcon(R.drawable.ic_stat_plexhub)
      .setContentTitle(if (titles.size == 1) "${titles[0]} is in your library" else "${titles.size} from your Wishlist are in your library")
      .setContentText(if (titles.size == 1) "It was on your Wishlist" else titles.joinToString(", "))
      .setContentIntent(PendingIntent.getActivity(this, 2, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
      .setAutoCancel(true)
      .build())
  }

  companion object {
    private const val CHANNEL = "wishlist"
    private const val ID = 7

    fun set(ctx: Context, on: Boolean) {
      val js = ctx.getSystemService(JobScheduler::class.java)
      if (!on) { js.cancel(ID); return }
      if (js.getPendingJob(ID) != null) return // (setting it again would start its wait over)
      js.schedule(JobInfo.Builder(ID, ComponentName(ctx, WishJob::class.java))
        .setPeriodic(3 * 60 * 60 * 1000L)
        .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
        .setPersisted(true)
        .build())
    }
  }
}
