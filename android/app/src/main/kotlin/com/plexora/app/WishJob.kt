package com.plexora.app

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
import com.plexora.core.Wish
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * Looks every few hours whether something on the Wishlist has turned up in the Plex library, and says
 * so in a notification. Android runs it with the app closed too, when it suits the phone's battery.
 */
class WishJob : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onStartJob(params: JobParameters): Boolean {
        val wishes = (application as PlexoraApp).parts.wishlist
        scope.launch {
            val found = try {
                withContext(Dispatchers.IO) { wishes.checkNews() }
            } catch (e: IOException) {
                emptyList() // Plex isn't answering: next time
            }
            if (found.isNotEmpty()) tell(found)
            jobFinished(params, false)
        }
        return true
    }

    override fun onStopJob(params: JobParameters) = true

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun tell(found: List<Wish>) {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, "Wishlist", NotificationManager.IMPORTANCE_DEFAULT).apply { description = "When something on your Wishlist is in your Plex library" },
        )
        val open = Intent(this, MainActivity::class.java).putExtra(MainActivity.PAGE, MainActivity.WISHLIST)
        val one = found.singleOrNull()
        manager.notify(
            found.hashCode(),
            Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat_plexora)
                .setContentTitle(if (one != null) "${one.title} is in your library" else "${found.size} from your Wishlist are in your library")
                .setContentText(if (one != null) "It was on your Wishlist" else found.joinToString(", ") { it.title })
                .setContentIntent(PendingIntent.getActivity(this, 2, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
                .setAutoCancel(true)
                .build(),
        )
    }

    companion object {
        private const val CHANNEL = "wishlist"
        private const val ID = 7

        /** Looks from now on, or stops. */
        fun set(context: Context, on: Boolean) {
            val jobs = context.getSystemService(JobScheduler::class.java)
            if (!on) return jobs.cancel(ID)
            if (jobs.getPendingJob(ID) != null) return // (setting it again would start its wait over)
            jobs.schedule(
                JobInfo.Builder(ID, ComponentName(context, WishJob::class.java))
                    .setPeriodic(3 * 60 * 60 * 1000L)
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .setPersisted(true)
                    .build(),
            )
        }
    }
}
