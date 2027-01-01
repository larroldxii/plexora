package com.plexora.app

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import androidx.core.net.toUri
import java.io.File

/** Opens Android's share sheet with a text. */
fun shareText(context: Context, text: String) =
    context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), null))

/** Opens a link in its app, or the browser. False when there's nothing to open it with. */
fun openLink(context: Context, link: String): Boolean = try {
    context.startActivity(Intent(Intent.ACTION_VIEW, link.toUri()).addFlags(if (context is Activity) 0 else Intent.FLAG_ACTIVITY_NEW_TASK))
    true
} catch (e: ActivityNotFoundException) {
    false
}

/**
 * Android asks whether to install this APK, and the first time, whether Plexora may install apps at
 * all. It only goes over this app when it's signed with the same key. False when nothing can install it.
 */
fun installApk(activity: Activity, apk: File): Boolean = try {
    val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.files", apk)
    activity.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
    true
} catch (e: ActivityNotFoundException) {
    false
}

/** Holding the app's icon: Shuffle, Search, Downloads and Wishlist. */
fun setShortcuts(context: Context) {
    var rank = 0
    fun shortcut(page: String, icon: Int, name: String, long: String = name) = ShortcutInfoCompat.Builder(context, page)
        .setShortLabel(name)
        .setLongLabel(long)
        .setRank(rank++)
        .setIcon(IconCompat.createWithResource(context, icon))
        .setIntent(Intent(context, MainActivity::class.java).setAction(Intent.ACTION_VIEW).putExtra(MainActivity.PAGE, page))
        .build()
    ShortcutManagerCompat.setDynamicShortcuts(
        context,
        listOf(
            shortcut(MainActivity.SHUFFLE, R.drawable.sc_shuffle, "Shuffle", "Shuffle my library"),
            shortcut(MainActivity.SEARCH, R.drawable.sc_search, "Search"),
            shortcut(MainActivity.DOWNLOADS, R.drawable.sc_downloads, "Downloads"),
            shortcut(MainActivity.WISHLIST, R.drawable.sc_wishlist, "Wishlist"),
        ),
    )
}
