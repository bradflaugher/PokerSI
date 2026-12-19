package com.bradflaugher.pokersi

import android.content.pm.ActivityInfo
import android.graphics.Color
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.lifecycle.lifecycleScope
import com.bradflaugher.pokersi.ui.PokerSiApp
import com.bradflaugher.pokersi.ui.PokerViewModel
import com.bradflaugher.pokersi.ui.pixel.CardArt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val vm: PokerViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        if (intent.getBooleanExtra(EXTRA_SKIP_TIPS, false)) vm.skipTips()
        // Draw the 52 faces and the back off the main thread after cold start settles,
        // so it never competes with initial title-screen frames or first taps.
        lifecycleScope.launch(Dispatchers.Default) {
            delay(1_200L)
            CardArt.prewarm()
        }
        setContent { PokerSiApp(vm) }
        unlockRotation()
    }

    /**
     * The manifest starts the activity in portrait only so that Play services' Game
     * Dashboard overlay lets touches through at once (see the manifest); this gives
     * rotation back. A phone waits for the boot screen to lift, well after the overlay
     * has made up its mind. A tablet, foldable or desktop window, which may well start
     * in landscape, gets it back straight away.
     */
    private fun unlockRotation() {
        val unlock = { requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED }
        if (resources.configuration.smallestScreenWidthDp >= LARGE_SCREEN_DP) return unlock()
        lifecycleScope.launch {
            vm.booted.first { it }
            unlock()
        }
    }

    /** A hardware keyboard's backtick opens the debug console, as in Quake (when it is enabled). */
    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_GRAVE && vm.settings.debugConsole.value) {
            vm.toggleConsole()
            return true
        }
        return super.onKeyUp(keyCode, event)
    }

    companion object {
        /** From this smallest width (dp) up the screen is a tablet's, not a phone's. */
        private const val LARGE_SCREEN_DP = 600

        /** `am start --ez com.bradflaugher.pokersi.SKIP_TIPS true`: open without the first-run tips. */
        const val EXTRA_SKIP_TIPS = "com.bradflaugher.pokersi.SKIP_TIPS"
    }
}
