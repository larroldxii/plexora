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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.withResumed
import kotlinx.coroutines.launch
import com.google.common.util.concurrent.ListenableFuture
import com.plexora.app.player.PlaybackService
import com.plexora.app.ui.PlexoraUi

class MainActivity : ComponentActivity() {
    private val model: AppModel by viewModels()
    private var controller: ListenableFuture<MediaController>? = null

    private val ask = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(SystemBarStyle.dark(Color.TRANSPARENT), SystemBarStyle.dark(Color.TRANSPARENT))
        super.onCreate(savedInstanceState)
        if (BuildConfig.REAL && !BuildConfig.OLD && Move.wanted(this)) {
            startActivity(Intent(this, MoveActivity::class.java))
            return finish()
        }
        if (Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
        setContent { PlexoraUi(model) }
        if (savedInstanceState == null) {
            askPermissions()
            goTo(intent)
            setShortcuts(this)
        }
        lifecycleScope.launch { repeatOnLifecycle(Lifecycle.State.STARTED) { model.watchFriends() } }
        lifecycleScope.launch { repeatOnLifecycle(Lifecycle.State.STARTED) { model.watchNetwork() } }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                model.installs.collect { if (!installApk(this@MainActivity, it)) model.say("This phone has nothing to install it with.") }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        goTo(intent)
    }

    /** What a notification or one of the icon's shortcuts was tapped for, or the link shared from another app. */
    private fun goTo(intent: Intent) {
        // (opened again from the recent apps, it was done already)
        if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        if (intent.action == Intent.ACTION_SEND) {
            intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.let { model.openShared("$it".take(4000)) }
            return
        }
        when (intent.getStringExtra(PAGE)) {
            DOWNLOADS -> model.openMain(Page.Downloads)
            SEARCH -> model.openMain(Page.Search)
            WISHLIST -> model.openMain(Page.Wishlist)
            PLAY -> lifecycleScope.launch { withResumed { playOn() } }
            SHUFFLE -> if (model.setup == Setup.DONE) model.shuffleAll()
        }
    }

    /** On with the queue there is, or without one, the library shuffled. */
    private fun playOn() {
        val state = model.player.state.value
        if (state.track == null) {
            if (model.setup == Setup.DONE) model.shuffleAll()
        } else if (!state.playing) {
            model.player.toggle()
        }
    }

    /** The notification with the playback controls (Android 13). */
    private fun askPermissions() {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) ask.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    // Connected while the app is on screen, so the playback service is there to take over when
    // music starts.
    override fun onStart() {
        super.onStart()
        model.matchSetup(soon = true)
        model.lookForCarry()
        controller = MediaController.Builder(this, SessionToken(this, ComponentName(this, PlaybackService::class.java))).buildAsync()
    }

    override fun onStop() {
        controller?.let(MediaController::releaseFuture)
        controller = null
        // (it may have been connected to Plex meanwhile)
        PlayingTile.refresh(this)
        super.onStop()
    }

    companion object {
        const val PAGE = "page"
        const val DOWNLOADS = "downloads"
        const val PLAY = "play"
        const val SEARCH = "search"
        const val SHUFFLE = "shuffle"
        const val WISHLIST = "wishlist"
    }
}
