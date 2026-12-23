package com.musichub.app

import android.app.NotificationManager
import android.content.ClipData
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.Base64
import android.view.KeyEvent
import android.webkit.JavascriptInterface
import android.webkit.WebView
import androidx.activity.OnBackPressedCallback
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import java.io.File

class MainActivity : TauriActivity() {
  private var web: WebView? = null
  /** Local network access as the page was last told (see [tellLocalNetwork]). */
  private var lanSeen = ""
  private val askLan = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
    tellLocalNetwork(always = true)
  }

  override fun onCreate(savedInstanceState: Bundle?) {
    // See-through status and navigation bars with light icons: the page draws behind them, so
    // each screen's own colours run under the bars (the full-screen player's colour, an album
    // panel, the menu). No grey shade behind three-button navigation either.
    enableEdgeToEdge(
      statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
      navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
    )
    super.onCreate(savedInstanceState)
    window.decorView.setBackgroundColor(BG)
    if (Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
    // (not again when Android makes the activity anew)
    if (savedInstanceState == null) {
      takeShared(intent)
      takePage(intent)
    }
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    if (takePage(intent)) web?.evaluateJavascript("window.plexHubGo && window.plexHubGo()", null)
    if (takeShared(intent)) web?.evaluateJavascript("window.plexHubShared && window.plexHubShared()", null)
  }

  /** While casting, the volume buttons are the other player's. */
  override fun dispatchKeyEvent(event: KeyEvent): Boolean {
    val dir = when (event.keyCode) {
      KeyEvent.KEYCODE_VOLUME_UP -> 1
      KeyEvent.KEYCODE_VOLUME_DOWN -> -1
      else -> 0
    }
    if (dir == 0 || PlaybackBridge.castVolume < 0) return super.dispatchKeyEvent(event)
    if (event.action == KeyEvent.ACTION_DOWN) PlaybackBridge.volumeKey(dir)
    return true
  }

  /** Text shared to Plexora from another app (a song's link), until the page takes it (Share.taken). */
  @Volatile private var shared = ""

  private fun takeShared(i: Intent?): Boolean {
    if (i?.action != Intent.ACTION_SEND || i.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return false
    shared = i.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()?.take(4000) ?: ""
    return shared.isNotEmpty()
  }

  /** What a shortcut or one of our notifications opens, until the page takes it (Go.taken). */
  @Volatile private var page = ""

  private fun takePage(i: Intent?): Boolean {
    if (i?.action != GO || i.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return false
    page = i.getStringExtra("page") ?: ""
    return page.isNotEmpty()
  }

  fun pageWanted(): String = page.also { page = "" }

  private val askNotify = registerForActivityResult(ActivityResultContracts.RequestPermission()) { tellNotify() }

  private fun tellNotify() {
    web?.evaluateJavascript("window.plexHubNotify && window.plexHubNotify('${Notify.state(this)}')", null)
  }

  /** Ask to show notifications, or (Android won't ask again) open the app's settings for them. */
  fun askNotifications() {
    if (Notify.state(this) == "blocked") {
      startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
      return
    }
    getSharedPreferences(LocalNetwork.PREFS, Context.MODE_PRIVATE).edit().putBoolean("asked-notify", true).apply()
    askNotify.launch(Notify.PERMISSION)
  }

  // The backup waits in the cache folder while Android asks where to keep it (the app may be closed
  // meanwhile).
  private val keptBackup get() = File(cacheDir, "backup.json")
  private val askWhere = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { to ->
    val from = keptBackup
    if (to == null) {
      from.delete()
    } else {
      Thread {
        val ok = try {
          contentResolver.openOutputStream(to, "wt")!!.use { out -> from.inputStream().use { it.copyTo(out) } }
          true
        } catch (e: Exception) {
          false
        }
        from.delete()
        tellFile(ok)
      }.start()
    }
  }

  private fun tellFile(ok: Boolean) = runOnUiThread {
    web?.evaluateJavascript("window.plexHubFile && window.plexHubFile('${if (ok) "saved" else "failed"}')", null)
  }

  /** Ask where to keep a file with this text; the page hears how it went (window.plexHubFile). */
  fun saveText(name: String, text: String) {
    try {
      keptBackup.writeText(text)
    } catch (e: Exception) {
      tellFile(false)
      return
    }
    runOnUiThread {
      try {
        askWhere.launch(name)
      } catch (e: Exception) {
        tellFile(false)
      }
    }
  }

  fun sharedText(): String = shared.also { shared = "" }

  override fun onResume() {
    super.onResume()
    // Back from the phone's settings, where local network access may have been switched.
    tellLocalNetwork(always = false)
    tellNotify()
  }

  /** Ask for local network access, or (Android won't ask again) open the app's settings page. */
  fun askLocalNetwork() {
    if (LocalNetwork.state(this) == "blocked") {
      startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
      return
    }
    getSharedPreferences(LocalNetwork.PREFS, Context.MODE_PRIVATE).edit().putBoolean("asked", true).apply()
    askLan.launch(LocalNetwork.PERMISSION)
  }

  /** Tell the page (window.plexHubLan) about local network access: after asking, or when it changed. */
  private fun tellLocalNetwork(always: Boolean) {
    val s = LocalNetwork.state(this)
    val changed = lanSeen.isNotEmpty() && s != lanSeen
    lanSeen = s
    if (always || changed) web?.evaluateJavascript("window.plexHubLan && window.plexHubLan('$s')", null)
  }

  override fun onWebViewCreate(webView: WebView) {
    web = webView
    webView.setBackgroundColor(BG)
    // Before the page loads, so it can read the bars' sizes as it starts.
    webView.addJavascriptInterface(SystemBars, "PlexHubBars")
    webView.addJavascriptInterface(LocalNetwork(this), "PlexHubLan")
    webView.addJavascriptInterface(Share(this), "PlexHubShare")
    webView.addJavascriptInterface(SaveFile(this), "PlexHubFile")
    webView.addJavascriptInterface(Net(this), "PlexHubNet")
    webView.addJavascriptInterface(Look(this), "PlexHubLook")
    webView.addJavascriptInterface(Go(this), "PlexHubGo")
    webView.addJavascriptInterface(Notify(this), "PlexHubNotify")
    // The page keeps its controls clear of the status and navigation bars and a camera cutout
    // itself, from their sizes (SystemBars), and draws its own colours under them. The view is
    // padded only for the keyboard, which covers the bottom bar.
    val content = findViewById<android.view.View>(android.R.id.content)
    ViewCompat.setOnApplyWindowInsetsListener(content) { v, insets ->
      val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
      val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
      val typing = ime.bottom > bars.bottom
      v.setPadding(0, 0, 0, if (typing) ime.bottom else 0)
      val d = resources.displayMetrics.density
      SystemBars.update(webView, bars.top / d, if (typing) 0f else bars.bottom / d, bars.left / d, bars.right / d, typing)
      WindowInsetsCompat.CONSUMED
    }
    ViewCompat.requestApplyInsets(content)

    // Back closes what's open in the page (a menu, the album panel, the full-screen player) or
    // goes back a page. With nothing left to go back to, the app goes to the background like
    // the home button, so the music keeps playing.
    onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
      override fun handleOnBackPressed() {
        webView.evaluateJavascript("(window.plexHubBack ? window.plexHubBack() : false)") { handled ->
          if (handled != "true") moveTaskToBack(true)
        }
      }
    })
  }

  companion object {
    /** Opens the page named by the extra "page" (res/xml/shortcuts.xml, notifications). */
    const val GO = "com.musichub.app.GO"

    /** The app's near-black (--bg in ui/styles.css), shown before the page has drawn. */
    val BG = Color.rgb(0x0b, 0x0b, 0x0c)
  }
}

/**
 * Android 17 keeps apps off the home network (a Plex server at 192.168.x.x, say) until the user
 * allows "local network" access (it's under Nearby devices in the app's permissions). Without it
 * Plexora can only reach the server through Plex's relay, which won't send the original files.
 * The page reads [state] and calls [ask] (window.PlexHubLan); it hears back through
 * window.plexHubLan(state).
 */
class LocalNetwork(private val activity: MainActivity) {
  /** "na" (not needed: before Android 17), "granted", "ask" (can ask), or "blocked" (Android won't ask again). */
  @JavascriptInterface
  fun state(): String = state(activity)

  @JavascriptInterface
  fun ask() {
    activity.runOnUiThread { activity.askLocalNetwork() }
  }

  companion object {
    const val PERMISSION = "android.permission.ACCESS_LOCAL_NETWORK"
    const val PREFS = "plexhub"

    fun state(a: MainActivity): String = when {
      Build.VERSION.SDK_INT < 37 -> "na"
      ContextCompat.checkSelfPermission(a, PERMISSION) == PackageManager.PERMISSION_GRANTED -> "granted"
      !a.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("asked", false) -> "ask"
      a.shouldShowRequestPermissionRationale(PERMISSION) -> "ask"
      else -> "blocked"
    }
  }
}

/** What a shortcut (holding the app's icon) or a notification wants opened, once (window.PlexHubGo). */
class Go(private val activity: MainActivity) {
  @JavascriptInterface
  fun taken(): String = activity.pageWanted()
}

/**
 * Notifications, for the Wishlist (window.PlexHubNotify): may they show, and the Wishlist's
 * check while the app is closed. The page hears back through window.plexHubNotify(state).
 */
class Notify(private val activity: MainActivity) {
  /** "granted", "ask" (can ask) or "blocked" (Android won't ask again, or they were turned off). */
  @JavascriptInterface
  fun state(): String = state(activity)

  @JavascriptInterface
  fun ask() {
    activity.runOnUiThread { activity.askNotifications() }
  }

  @JavascriptInterface
  fun wish(on: Boolean) = WishJob.set(activity.applicationContext, on)

  companion object {
    const val PERMISSION = "android.permission.POST_NOTIFICATIONS"

    fun state(a: MainActivity): String = when {
      a.getSystemService(NotificationManager::class.java).areNotificationsEnabled() -> "granted"
      Build.VERSION.SDK_INT < 33 -> "blocked"
      !a.getSharedPreferences(LocalNetwork.PREFS, Context.MODE_PRIVATE).getBoolean("asked-notify", false) -> "ask"
      a.shouldShowRequestPermissionRationale(PERMISSION) -> "ask"
      else -> "blocked"
    }
  }
}

/**
 * The connection, for downloads kept up to date "over Wi-Fi only" (window.PlexHubNet.kind):
 * "wifi" (Wi-Fi, or any network that isn't charged by the megabyte), "metered" (mobile data, or a
 * hotspot Android knows is metered) or "none".
 */
class Net(private val activity: MainActivity) {
  @JavascriptInterface
  fun kind(): String = try {
    val cm = activity.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    val caps = cm.activeNetwork?.let { cm.getNetworkCapabilities(it) }
    when {
      caps == null || !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) -> "none"
      caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) -> "wifi"
      else -> "metered"
    }
  } catch (e: Exception) {
    "metered"
  }
}

/**
 * Android's share sheet, for the full-screen player's Share (window.PlexHubShare.share): the
 * song's name, with its cover as a picture when the page could read it (a JPEG, base64).
 */
class Share(private val activity: MainActivity) {
  /** What another app shared to Plexora (once; empty: nothing). The page is told by window.plexHubShared. */
  @JavascriptInterface
  fun taken(): String = activity.sharedText()

  @JavascriptInterface
  fun share(text: String, jpegBase64: String) {
    val cover = if (jpegBase64.isEmpty()) null else try {
      val dir = File(activity.cacheDir, "share").apply { mkdirs() }
      val f = File(dir, "cover.jpg")
      f.writeBytes(Base64.decode(jpegBase64, Base64.DEFAULT))
      FileProvider.getUriForFile(activity, "${activity.packageName}.fileprovider", f)
    } catch (e: Exception) {
      null
    }
    activity.runOnUiThread {
      val send = Intent(Intent.ACTION_SEND).apply {
        putExtra(Intent.EXTRA_TEXT, text)
        if (cover != null) {
          type = "image/jpeg"
          putExtra(Intent.EXTRA_STREAM, cover)
          // The preview at the top of the share sheet, and read access for the app picked.
          clipData = ClipData.newRawUri("", cover)
          addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } else {
          type = "text/plain"
        }
      }
      try {
        // (Plexora takes shared links too: not its own)
        activity.startActivity(Intent.createChooser(send, null).apply {
          putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, arrayOf(ComponentName(activity, MainActivity::class.java)))
        })
      } catch (e: Exception) {
        // No app takes it: nothing to do.
      }
    }
  }
}

/** A backup kept where you choose (window.PlexHubFile.save; Settings, Back up and restore). */
class SaveFile(private val activity: MainActivity) {
  @JavascriptInterface
  fun save(name: String, text: String) = activity.saveText(name, text)
}

/**
 * The status and navigation bars' icons (the clock, battery, gesture line): dark over a light page
 * (a background of the user's own), light otherwise (as the app starts). The page says which
 * (window.PlexHubLook.icons, from ui/js/01-base.js statusIcons).
 */
class Look(private val activity: MainActivity) {
  @JavascriptInterface
  fun icons(dark: Boolean) {
    activity.runOnUiThread {
      WindowCompat.getInsetsController(activity.window, activity.window.decorView).apply {
        isAppearanceLightStatusBars = dark
        isAppearanceLightNavigationBars = dark
      }
    }
  }
}

/**
 * How far the status bar (top), navigation bar (bottom, or a side on a phone turned sideways) and
 * a camera cutout reach into the screen, in CSS pixels, for the page (ui/js/01-base.js): it reads them as
 * it starts (window.PlexHubBars.insets()) and is told when they change (turning the phone, the
 * keyboard) through window.plexHubInsets.
 */
object SystemBars {
  @Volatile private var json = "{\"top\":0,\"bottom\":0,\"left\":0,\"right\":0}"

  @JavascriptInterface
  fun insets(): String = json

  /** `keyboard`: whether the on-screen keyboard is up (the page's text box keeps the focus when it's closed). */
  fun update(webView: WebView, top: Float, bottom: Float, left: Float, right: Float, keyboard: Boolean) {
    val next = "{\"top\":$top,\"bottom\":$bottom,\"left\":$left,\"right\":$right,\"keyboard\":$keyboard}"
    if (next == json) return
    json = next
    webView.evaluateJavascript("window.plexHubInsets && window.plexHubInsets($next)", null)
  }
}
