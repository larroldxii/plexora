package com.plexora.app

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.ParcelFileDescriptor
import coil3.SingletonImageLoader
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import com.plexora.core.Downloads
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import java.io.File
import java.io.FileNotFoundException

/**
 * Covers for a car's screen, which takes them only from an address on the phone. The address has the
 * cover's path on the Plex server, never a link or the sign-in.
 */
class CoverProvider : ContentProvider() {
    override fun onCreate() = true

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val path = uri.lastPathSegment.orEmpty()
        // (not found, rather than not allowed: that would be a crash in some that ask)
        if (mode != "r" || !path.startsWith("/") || !mayLook(callingPackage)) throw FileNotFoundException("$uri")
        val app = context!!.applicationContext as PlexoraApp
        // On the main thread, where the app has started before anything else gets its turn.
        val parts = runBlocking(Dispatchers.Main) { app.parts }
        val cover = Cover(path, SIZE)
        return open(parts.downloads.cover(path)) ?: open(app, parts, cover) ?: run {
            // Loading it leaves it in the covers kept on disk.
            val request = ImageRequest.Builder(app).data(cover).size(SIZE).memoryCachePolicy(CachePolicy.DISABLED).build()
            runBlocking { SingletonImageLoader.get(app).execute(request) }
            open(app, parts, cover)
        } ?: throw FileNotFoundException("$uri")
    }

    private fun open(f: File?) = f?.let { ParcelFileDescriptor.open(it, ParcelFileDescriptor.MODE_READ_ONLY) }

    private fun open(app: PlexoraApp, parts: Parts, c: Cover) =
        SingletonImageLoader.get(app).diskCache?.openSnapshot(coverKey(parts.plex, c))?.use { open(it.data.toFile()) }

    /** This app, Android Auto, and what came with the phone, such as its notifications. */
    private fun mayLook(who: String?): Boolean = who != null && (who == context!!.packageName || who == ANDROID_AUTO || try {
        context!!.packageManager.getApplicationInfo(who, 0).flags and ApplicationInfo.FLAG_SYSTEM != 0
    } catch (e: PackageManager.NameNotFoundException) {
        false
    })

    override fun getType(uri: Uri) = "image/*"
    override fun query(uri: Uri, columns: Array<String>?, where: String?, args: Array<String>?, order: String?) = null
    override fun insert(uri: Uri, values: ContentValues?) = null
    override fun update(uri: Uri, values: ContentValues?, where: String?, args: Array<String>?) = 0
    override fun delete(uri: Uri, where: String?, args: Array<String>?) = 0

    companion object {
        private const val ANDROID_AUTO = "com.google.android.projection.gearhead"
        private const val SIZE = 400

        /** Where the cover with this path on the server is for other apps, or null without one. */
        fun address(app: Context, path: String): Uri? =
            if (path.isEmpty()) null else Uri.Builder().scheme("content").authority("${app.packageName}.covers").appendPath(path).build()
    }
}
