package com.plexora.app.downloads

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.os.Handler
import android.os.Looper
import androidx.core.content.edit
import com.plexora.core.Downloads
import com.plexora.core.DownloadsState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.Executors

/** Has [Downloads] fetch what's pending whenever it can. [first] is done before it looks. */
class Downloader(private val app: Application, private val downloads: Downloads, private val first: () -> Unit) {
    private val network = app.getSystemService(ConnectivityManager::class.java)
    private val saved = app.getSharedPreferences("downloads", Context.MODE_PRIVATE)
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "plexora-downloads").apply { priority = Thread.MIN_PRIORITY } }

    private val _state = MutableStateFlow(DownloadsState())
    val state: StateFlow<DownloadsState> = _state

    /** A network is there again. */
    var onNetwork: () -> Unit = {}

    var wifiOnly: Boolean
        get() = saved.getBoolean(WIFI_ONLY, true)
        set(on) {
            saved.edit { putBoolean(WIFI_ONLY, on) }
            go()
        }

    private val again = Runnable { start() }
    private var wait = FIRST_WAIT

    init {
        downloads.onChange = { _state.value = it }
        downloads.holdOff = { if (wifiOnly && network.isActiveNetworkMetered) "Waiting for Wi-Fi" else "" }
        network.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(n: Network) {
                main.post {
                    go()
                    onNetwork()
                }
            }
        })
    }

    /** Fetches what's pending, if anything is. */
    fun go() {
        main.post {
            wait = FIRST_WAIT
            start()
        }
    }

    private fun start() {
        main.removeCallbacks(again)
        worker.execute {
            first()
            downloads.refresh()
            if (state.value.items.none { it.pending }) {
                downloads.saveLyrics()
                return@execute
            }
            if (downloads.holdOff().isEmpty()) DownloadService.start(app)
            downloads.work()
            // The server may be back before the network changes: looked for now and then, less and less often.
            if (state.value.waiting.isNotEmpty()) main.post {
                main.removeCallbacks(again)
                main.postDelayed(again, wait)
                wait = minOf(wait * 2, LONGEST_WAIT)
            } else downloads.saveLyrics()
        }
    }

    private companion object {
        const val WIFI_ONLY = "wifi_only"
        const val FIRST_WAIT = 30_000L
        const val LONGEST_WAIT = 30 * 60_000L
    }
}
