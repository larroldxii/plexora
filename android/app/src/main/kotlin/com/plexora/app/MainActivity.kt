package com.plexora.app

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import com.plexora.app.player.PlaybackService
import com.plexora.app.ui.PlexoraUi

class MainActivity : ComponentActivity() {
    private val model: AppModel by viewModels()
    private var controller: ListenableFuture<MediaController>? = null

    private val ask = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { answers ->
        if (answers[LOCAL_NETWORK] == true && model.setup == Setup.DONE) model.refreshLibrary()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(SystemBarStyle.dark(Color.TRANSPARENT), SystemBarStyle.dark(Color.TRANSPARENT))
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
        setContent { PlexoraUi(model) }
        if (savedInstanceState == null) {
            askPermissions()
            goTo(intent)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        goTo(intent)
    }

    /** The page a notification was tapped for. */
    private fun goTo(intent: Intent) {
        if (intent.getStringExtra(PAGE) == DOWNLOADS) model.openMain(Page.Downloads)
    }

    /** The home network (Android 17), and the notification with the playback controls (Android 13). */
    private fun askPermissions() {
        val wanted = listOfNotNull(
            LOCAL_NETWORK.takeIf { Build.VERSION.SDK_INT >= 37 },
            Manifest.permission.POST_NOTIFICATIONS.takeIf { Build.VERSION.SDK_INT >= 33 },
        ).filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (wanted.isNotEmpty()) ask.launch(wanted.toTypedArray())
    }

    // Connected while the app is on screen, so the playback service is there to take over when
    // music starts.
    override fun onStart() {
        super.onStart()
        controller = MediaController.Builder(this, SessionToken(this, ComponentName(this, PlaybackService::class.java))).buildAsync()
    }

    override fun onStop() {
        controller?.let(MediaController::releaseFuture)
        controller = null
        super.onStop()
    }

    companion object {
        const val PAGE = "page"
        const val DOWNLOADS = "downloads"
        private const val LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
    }
}
