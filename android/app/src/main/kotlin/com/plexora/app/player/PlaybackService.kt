package com.plexora.app.player

import android.app.PendingIntent
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.annotation.OptIn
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
import com.plexora.app.PlexoraApp
import com.plexora.app.R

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

    /** Swiped away from the recent apps: the music plays on, but paused there's nothing to stay for. */
    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = session?.player
        if (player == null || !player.playWhenReady || player.mediaItemCount == 0) stopSelf()
    }

    override fun onDestroy() {
        (application as PlexoraApp).parts.player.onSwitch = {}
        session?.release()
        session = null
        menus?.close()
        super.onDestroy()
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
