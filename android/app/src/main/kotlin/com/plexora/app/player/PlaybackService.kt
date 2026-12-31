package com.plexora.app.player

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.graphics.drawable.toBitmap
import androidx.media3.common.util.BitmapLoader
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.CacheBitmapLoader
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import coil3.SingletonImageLoader
import coil3.asDrawable
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import com.plexora.app.Cover
import com.plexora.app.CoverProvider
import com.plexora.app.MainActivity
import com.plexora.app.PlayingTile
import com.plexora.app.PlexoraApp
import com.plexora.app.R
import com.plexora.core.Asked
import com.plexora.core.Track
import java.io.IOException
import kotlin.concurrent.thread

/**
 * Keeps the music playing with the screen off, with its notification, and gives the lock screen,
 * headsets and watches their controls, and cars the menus to pick music from ([CarMenus]). The
 * music itself is [MusicPlayer]'s.
 */
@OptIn(UnstableApi::class)
class PlaybackService : MediaLibraryService() {
    private var session: MediaLibrarySession? = null
    private var menus: CarMenus? = null

    override fun onCreate() {
        super.onCreate()
        val parts = (application as PlexoraApp).parts
        val player = parts.player
        val menus = CarMenus(this, parts).also { menus = it }
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        session = MediaLibrarySession.Builder(this, player.out, menus)
            .setSessionActivity(open)
            .setBitmapLoader(CacheBitmapLoader(CoverLoader()))
            .build()
        player.onSwitch = { session?.player = it }
        setMediaNotificationProvider(
            DefaultMediaNotificationProvider.Builder(this).build().apply { setSmallIcon(R.drawable.ic_stat_plexora) },
        )
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? = session

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == Intent.ACTION_MEDIA_BUTTON && !isPlaybackOngoing) {
            main.removeCallbacks(giveUp)
            main.postDelayed(giveUp, GIVE_UP_MS)
        }
        if (intent?.action != SHUFFLE_LIBRARY) return super.onStartCommand(intent, flags, startId)
        shuffleLibrary()
        return START_NOT_STICKY
    }

    private val main = Handler(Looper.getMainLooper())

    /**
     * A button started this, but the music didn't, as when Android refuses it before it has begun. Android
     * ends an app whose service doesn't show a notification in time, so it's shown, and taken away again.
     */
    private val giveUp = Runnable {
        val parts = (application as PlexoraApp).parts
        if (isPlaybackOngoing || parts.player.out.playWhenReady || PlayingTile.starting) return@Runnable
        parts.log.add("headset", "The music didn't start from a button.")
        try {
            foreground("Plexora")
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        } catch (e: IllegalStateException) {
            parts.log.add("headset", "$e")
        }
        stopSelf()
    }

    private fun foreground(title: String) =
        ServiceCompat.startForeground(this, NOTIFICATION, waiting(title), if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0)

    /**
     * Shuffles the whole library, for the Quick Settings tile. Android wants a notification within
     * seconds of the start, and reading a big library can take longer, so there's one for the wait.
     * Once music plays, the usual one takes its place.
     */
    private fun shuffleLibrary() {
        val parts = (application as PlexoraApp).parts
        val player = parts.player
        try {
            foreground("Shuffling your library…")
        } catch (e: IllegalStateException) {
            parts.log.add("tile", "$e")
            return stopSelf()
        }
        if (PlayingTile.starting) return
        session?.let { if (!isSessionAdded(it)) addSession(it) }
        starting(true)
        thread(name = "plexora-shuffle") {
            val (songs, why) = try {
                parts.menu.find(Asked(""))?.songs.orEmpty() to "There are no songs to play."
            } catch (e: IOException) {
                parts.log.add("tile", "$e")
                emptyList<Track>() to (e.message ?: "Can't reach your Plex server.")
            }
            main.post {
                starting(false)
                // (destroyed meanwhile, or something was picked in the app)
                if (session == null) return@post
                if (player.state.value.track == null && songs.isNotEmpty()) {
                    player.play(songs, null, shuffle = true)
                    PlayingTile.check(applicationContext)
                } else if (!player.state.value.playing) {
                    ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                    if (songs.isEmpty()) Toast.makeText(applicationContext, why, Toast.LENGTH_LONG).show()
                    stopSelf()
                }
            }
        }
    }

    private fun starting(on: Boolean) {
        PlayingTile.starting = on
        PlayingTile.refresh(this)
    }

    private fun waiting(title: String): Notification {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, getString(androidx.media3.session.R.string.default_notification_channel_name), NotificationManager.IMPORTANCE_LOW),
        )
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_plexora)
            .setContentTitle(title)
            .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
            .setShowWhen(false)
            .build()
    }

    /** Swiped away from the recent apps: the music plays on, but paused there's nothing to stay for. */
    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = session?.player
        if (player == null || !player.playWhenReady || player.mediaItemCount == 0) stopSelf()
    }

    override fun onDestroy() {
        main.removeCallbacks(giveUp)
        (application as PlexoraApp).parts.player.onSwitch = {}
        session?.release()
        session = null
        menus?.close()
        super.onDestroy()
    }

    companion object {
        const val SHUFFLE_LIBRARY = "com.plexora.app.SHUFFLE_LIBRARY"

        /** Android gives a service 5 seconds to show its notification, or 10 since Android 12. */
        private const val GIVE_UP_MS = 3000L

        // The playback notification's own, so that it takes over.
        private const val NOTIFICATION = DefaultMediaNotificationProvider.DEFAULT_NOTIFICATION_ID
        private const val CHANNEL = DefaultMediaNotificationProvider.DEFAULT_CHANNEL_ID
    }

    /**
     * Loads the covers of [CoverProvider]'s addresses. Songs carry those rather than real links, as
     * other apps can read what the session says is playing, and links have the Plex sign-in in them.
     */
    private inner class CoverLoader : BitmapLoader {
        override fun supportsMimeType(mimeType: String) = mimeType.startsWith("image/")

        override fun decodeBitmap(data: ByteArray): ListenableFuture<Bitmap> = SettableFuture.create<Bitmap>().apply {
            val b = BitmapFactory.decodeByteArray(data, 0, data.size)
            if (b != null) set(b) else setException(IllegalArgumentException("Not a picture"))
        }

        override fun loadBitmap(uri: Uri): ListenableFuture<Bitmap> {
            val done = SettableFuture.create<Bitmap>()
            val request = ImageRequest.Builder(this@PlaybackService)
                .data(Cover(uri.lastPathSegment.orEmpty(), 600))
                .allowHardware(false)
                .listener(
                    onSuccess = { _, r: SuccessResult -> done.set(r.image.asDrawable(resources).toBitmap()) },
                    onError = { _, r: ErrorResult -> done.setException(r.throwable) },
                )
                .build()
            SingletonImageLoader.get(this@PlaybackService).enqueue(request)
            return done
        }
    }
}
