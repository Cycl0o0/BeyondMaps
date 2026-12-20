package org.beyondmaps

import android.app.PictureInPictureParams
import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.os.SystemClock
import android.util.Rational
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.beyondmaps.data.ThemeChoice
import org.beyondmaps.guidance.Phase
import org.beyondmaps.palette.Palettes
import org.beyondmaps.ui.App
import org.beyondmaps.ui.AppModel
import org.beyondmaps.ui.theme.BeyondTheme

class MainActivity : ComponentActivity() {
    private val model: AppModel by viewModels { viewModelFactory { initializer { AppModel((application as BeyondMapsApp).graph) } } }

    /** The app is in a small window over another one. */
    private var small by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Known before the map is made: it starts in the right colors.
        val night = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        model.night(when (model.settings.value.theme) { ThemeChoice.System -> night; ThemeChoice.Light -> false; ThemeChoice.Dark -> true })
        if (savedInstanceState == null) asked()?.let(::open)
        setContent {
            val settings by model.settings.collectAsStateWithLifecycle()
            val system = isSystemInDarkTheme()
            val dark = when (settings.theme) {
                ThemeChoice.System -> system
                ThemeChoice.Light -> false
                ThemeChoice.Dark -> true
            }
            LaunchedEffect(dark) {
                model.night(dark)
                val bars = if (dark) SystemBarStyle.dark(android.graphics.Color.TRANSPARENT) else SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)
                enableEdgeToEdge(bars, bars)
                window.isNavigationBarContrastEnforced = false
            }
            BeyondTheme(Palettes.of(settings.palette), dark) { App(model, small) }
        }
        lifecycleScope.launch {
            // While guiding, the screen stays on, and leaving the app shrinks it into a corner.
            model.guidance.map { it != null && it.phase != Phase.Arrived }.distinctUntilChanged().collect { on ->
                if (on) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                setPictureInPictureParams(PictureInPictureParams.Builder().setAspectRatio(Rational(3, 4)).setAutoEnterEnabled(on).setSeamlessResizeEnabled(false).build())
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        open(intent)
    }

    private fun open(intent: Intent) {
        latest = intent to SystemClock.elapsedRealtime()
        model.open(intent)
    }

    /**
     * What this start asks for. Android also starts a task again by itself, from the recent apps or after an update, with
     * the intent the task began with: a link opened days before, which nobody asks for now. After an update, that start
     * may even sweep away a link opened a moment before: then it is this one that is wanted.
     */
    private fun asked(): Intent? {
        val link = (intent.dataString ?: intent.getStringExtra(Intent.EXTRA_TEXT) ?: intent.action).hashCode().toString()
        val prefs = getSharedPreferences("links", MODE_PRIVATE)
        val begun = prefs.getString("begun", null)?.split(' ').orEmpty()
        val history = intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0
        val again = intent.flags and Intent.FLAG_ACTIVITY_CLEAR_TASK != 0 && link in begun
        if (history || again) return latest?.takeIf { (_, at) -> SystemClock.elapsedRealtime() - at < 10_000 }?.first
        prefs.edit().clear().putString("begun", (listOf(link) + (begun - link)).take(40).joinToString(" ")).apply()
        return intent
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        small = isInPictureInPictureMode
    }

    private companion object {
        /** What was asked last, and when: only as long as the app runs. */
        var latest: Pair<Intent, Long>? = null
    }
}
