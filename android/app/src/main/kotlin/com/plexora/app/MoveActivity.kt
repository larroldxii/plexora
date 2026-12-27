package com.plexora.app

import android.app.Application
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.plexora.app.ui.MoveScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

/** Moving in from the app under the old id. */
class MoveModel(app: Application) : AndroidViewModel(app) {
    enum class At { LOOKING, OLD_FIRST, READY, COPYING, DONE }

    var move = Move(app as PlexoraApp)
    var at by mutableStateOf(if (Move.moved(app)) At.DONE else At.LOOKING)
        private set
    var found by mutableStateOf<Move.Found?>(null)
        private set
    /** Whether the downloads fit too, and whether the rest does. */
    var room by mutableStateOf(true)
        private set
    var roomForRest by mutableStateOf(true)
        private set
    var progress by mutableFloatStateOf(0f)
        private set
    var problem by mutableStateOf("")
        private set

    fun look() {
        if (at != At.LOOKING && at != At.OLD_FIRST) return
        viewModelScope.launch {
            at = try {
                found = withContext(Dispatchers.IO) { move.look()?.also { room = move.fits(it, true); roomForRest = move.fits(it, false) } }
                if (found == null) At.OLD_FIRST else At.READY
            } catch (e: IOException) {
                problem = e.message.orEmpty()
                At.OLD_FIRST
            }
        }
    }

    /** Copies everything, or all but the downloads, then [then]. */
    fun copy(music: Boolean, then: () -> Unit) {
        if (at != At.READY) return
        at = At.COPYING
        problem = ""
        progress = 0f
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    // (looked at again: something may have changed in the old app since)
                    val f = move.look() ?: throw IOException("The old Plexora doesn't answer.")
                    val all = maxOf(1, if (music) f.all else f.all - f.music)
                    move.copy(f, music) { progress = (it.toFloat() / all).coerceAtMost(1f) }
                }
                then()
            } catch (e: IOException) {
                problem = "It stopped: ${e.message} Try again, and it goes on from there."
                at = At.READY
            }
        }
    }
}

/** Shown in place of the app at its first start, when the one under the old id is on the phone. */
class MoveActivity : ComponentActivity() {
    private val model: MoveModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(SystemBarStyle.dark(Color.TRANSPARENT), SystemBarStyle.dark(Color.TRANSPARENT))
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContent { MoveScreen(model, ::again, ::skip, ::remove, ::go) }
    }

    /** Coming back from updating, opening or removing the old app. */
    override fun onResume() {
        super.onResume()
        if (model.at == MoveModel.At.DONE && !Move.has(this, OLD_ID)) go() else model.look()
    }

    /** What was copied is put in its place as the app starts (Move.finish). */
    private fun again() {
        startActivity(Intent.makeRestartActivityTask(android.content.ComponentName(this, MainActivity::class.java)))
        Runtime.getRuntime().exit(0)
    }

    private fun skip() {
        model.move.skip()
        go()
    }

    private fun remove() = startActivity(Intent(Intent.ACTION_DELETE, Uri.parse("package:$OLD_ID")))

    private fun go() {
        Move.told(this)
        startActivity(Intent(this, MainActivity::class.java))
        finish()
    }
}
