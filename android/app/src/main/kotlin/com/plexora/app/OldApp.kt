package com.plexora.app

import android.annotation.SuppressLint
import android.app.Application
import android.app.NotificationManager
import android.app.job.JobScheduler
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.core.content.edit
import com.plexora.core.OldPage
import com.plexora.core.PlexSettings
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException

/** A picture of the user's own from the old app's page: [key] is "banner", "avatar" or "lib:" and the tile. */
class OldPicture(val key: String, val type: String, val file: File)

/** What the old app's page kept: its storage by name, and its pictures. */
class OldStorage(val kept: Map<String, String>, val pictures: List<OldPicture>)

/**
 * The Tauri app that this one takes the place of, under the same id: its files are still in [dir].
 * Nothing is there on a phone that never had it, nor for the test version beside it.
 */
class OldApp(private val app: Application) {
    val dir: File = app.dataDir
    private val prefs = app.getSharedPreferences("old-app", Context.MODE_PRIVATE)

    /** Where the settings are: at the first start, a copy of the old app's (they're written alike). */
    fun settings(): File {
        val file = File(app.filesDir, SETTINGS)
        val old = File(dir, SETTINGS)
        if (!file.exists() && old.isFile) {
            val part = File(app.filesDir, "$SETTINGS.old")
            old.copyTo(part, overwrite = true)
            prefs.edit(commit = true) { putInt(TRIES, TRIES_MOST) }
            part.renameTo(file)
            // Its look through the library is set up under the same number as WishJob's.
            app.getSystemService(JobScheduler::class.java).cancelAll()
            app.getSystemService(NotificationManager::class.java).deleteNotificationChannel("playback")
        }
        return file
    }

    /** Whether its page's storage is still to be read. */
    val waiting: Boolean get() = prefs.getInt(TRIES, 0) > 0

    /** How the page's storage is read (by tests, otherwise). */
    var storage: suspend (Context, File) -> OldStorage? = ::readPage

    /** All of it is here now. The covers it kept are of no use to this one. */
    fun done() {
        prefs.edit { remove(TRIES) }
        for (kept in listOf("covers", "thumbs", "old-app")) File(app.cacheDir, kept).deleteRecursively()
    }

    /** It wasn't signed in, so it can't be told which server its downloads are from: they stay out. */
    fun leaveDownloads() {
        File(dir, "offline.json").renameTo(File(dir, "offline.json.left"))
    }

    /** Reads the page's storage. Null when that didn't work: it's tried again at the next starts. */
    suspend fun read(plex: PlexSettings): Pair<OldPage, List<OldPicture>>? {
        // (counted first: whatever goes wrong, the app opens in the end)
        prefs.edit { putInt(TRIES, prefs.getInt(TRIES, 0) - 1) }
        val s = storage(app, File(app.cacheDir, "old-app")) ?: return null
        return withContext(Dispatchers.Default) { OldPage.read(s.kept, plex) } to s.pictures
    }

    /** Signed out: the old app's files, which have the sign-in in them, go too. */
    fun forget() {
        done()
        File(dir, SETTINGS).delete()
        File(dir, "app_webview").deleteRecursively()
    }

    private companion object {
        const val SETTINGS = "settings.json"
        const val TRIES = "tries"
        const val TRIES_MOST = 3
    }
}

/** Where the Tauri app showed its page. Its storage opens only for a page that's from there. */
private const val PAGE = "http://tauri.localhost/"

/** The biggest picture or film that's taken along, and how much of it goes over at a time. */
private const val MOST = 100_000_000
private const val PIECE = 768 * 1024

private const val SCRIPT = """
(async () => {
  const kept = {};
  for (let i = 0; i < localStorage.length; i++) { const k = localStorage.key(i); if (k.startsWith('mh-')) kept[k] = localStorage.getItem(k); }
  out.kept(JSON.stringify(kept));
  try {
    const db = await new Promise((ok, no) => {
      const o = indexedDB.open('mh-media', 1);
      o.onupgradeneeded = () => o.result.createObjectStore('files');
      o.onsuccess = () => ok(o.result);
      o.onerror = () => no(o.error);
    });
    const ask = (r) => new Promise((ok, no) => { r.onsuccess = () => ok(r.result); r.onerror = () => no(r.error); });
    const store = () => db.transaction('files').objectStore('files');
    for (const key of await ask(store().getAllKeys())) {
      const it = await ask(store().get(key));
      const blob = it && it.blob;
      if (!blob || !blob.size || blob.size > $MOST) continue;
      if (!out.picture(String(key), it.type || blob.type || '')) continue;
      for (let at = 0; at < blob.size; at += $PIECE) {
        const url = await new Promise((ok, no) => {
          const r = new FileReader();
          r.onload = () => ok(r.result);
          r.onerror = () => no(r.error);
          r.readAsDataURL(blob.slice(at, at + $PIECE));
        });
        out.piece(url.slice(url.indexOf(',') + 1));
      }
      out.whole();
    }
  } catch (e) { out.failed(String(e)); }
  out.end();
})();
"""

/** Opens an empty page at the old one's address, out of sight, and has it hand over what was kept there. Pictures go into [into]. */
@SuppressLint("SetJavaScriptEnabled")
private suspend fun readPage(context: Context, into: File): OldStorage? {
    into.deleteRecursively()
    val main = Handler(Looper.getMainLooper())
    val end = CompletableDeferred<OldStorage?>()

    // (called on a thread of the WebView's, one call at a time)
    val out = object {
        private var kept: Map<String, String>? = null
        private val pictures = ArrayList<OldPicture>()
        private var now: OldPicture? = null

        @JavascriptInterface
        fun kept(all: String) {
            kept = Json.decodeFromString<Map<String, String>>(all)
        }

        @JavascriptInterface
        fun picture(key: String, type: String): Boolean {
            if (key != "banner" && key != "avatar" && !key.startsWith("lib:")) return false
            into.mkdirs()
            now = OldPicture(key, type, File(into, "${pictures.size}"))
            return true
        }

        @JavascriptInterface
        fun piece(data: String) {
            try {
                now?.file?.appendBytes(Base64.decode(data, Base64.DEFAULT))
            } catch (e: IOException) {
                now = null // (no room)
            }
        }

        @JavascriptInterface
        fun whole() {
            now?.let(pictures::add)
            now = null
        }

        @JavascriptInterface
        fun failed(why: String) {
            android.util.Log.w("Plexora", "The old app's pictures couldn't be read: $why")
        }

        @JavascriptInterface
        fun end() {
            end.complete(soFar())
        }

        fun soFar() = kept?.let { OldStorage(it, pictures.toList()) }
    }
    val web = try {
        WebView(context)
    } catch (e: RuntimeException) {
        return null // (Android's WebView is off, or being updated)
    }
    try {
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.addJavascriptInterface(out, "out")
        web.webViewClient = object : WebViewClient() {
            // Nothing is ever asked of the network.
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest) =
                WebResourceResponse("text/html", "utf-8", (if ("${request.url}" == PAGE) "<!doctype html><title>Plexora</title>" else "").byteInputStream())

            override fun onPageFinished(view: WebView, url: String) {
                if (url == PAGE) view.evaluateJavascript(SCRIPT, null)
            }

            override fun onRenderProcessGone(view: WebView, detail: android.webkit.RenderProcessGoneDetail): Boolean {
                end.complete(null)
                return true
            }
        }
        web.loadUrl(PAGE)
        return if (withTimeoutOrNull(60_000) { end.join() } == null) out.soFar() else end.await()
    } finally {
        main.post { web.destroy() }
    }
}
