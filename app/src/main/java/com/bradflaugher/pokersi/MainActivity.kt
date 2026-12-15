package com.bradflaugher.pokersi

import android.content.pm.ActivityInfo
import android.graphics.Color
import android.os.Bundle
import android.os.SystemClock
import android.view.Choreographer
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.lifecycleScope
import com.bradflaugher.pokersi.debug.AiLog
import com.bradflaugher.pokersi.debug.StartupTrace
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
        if (savedInstanceState == null) traceStartup()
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

    /** With the debug console on, notes this cold start in it (see [StartupTrace]). */
    private fun traceStartup() {
        // Reading the setting makes the view model, which switches the console's log on.
        if (!vm.settings.debugConsole.value || !AiLog.enabled) return
        StartupTrace.begin(SystemClock.uptimeMillis())
        val choreographer = Choreographer.getInstance()
        choreographer.postFrameCallback(object : Choreographer.FrameCallback {
            override fun doFrame(frameTimeNanos: Long) {
                if (StartupTrace.frame(SystemClock.uptimeMillis())) choreographer.postFrameCallback(this)
            }
        })
        lifecycleScope.launch {
            vm.brains.starting.first { !it }
            StartupTrace.mark("engine settled (${vm.brains.label.value})", SystemClock.uptimeMillis())
        }
        lifecycleScope.launch {
            snapshotFlow { vm.backStack.last() }.collect { StartupTrace.mark("showing $it", SystemClock.uptimeMillis()) }
        }
        window.decorView.post { StartupTrace.mark("first frame laid out", SystemClock.uptimeMillis()) }
        lifecycleScope.launch {
            vm.booted.first { it }
            StartupTrace.mark("boot screen lifted, menu live", SystemClock.uptimeMillis())
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        StartupTrace.mark(if (hasFocus) "window focused" else "window lost focus", SystemClock.uptimeMillis())
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        val what = when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> "down"
            MotionEvent.ACTION_UP -> "up"
            MotionEvent.ACTION_CANCEL -> "cancelled by the system"
            else -> null
        }
        if (what != null) {
            val now = SystemClock.uptimeMillis()
            StartupTrace.touch("$what at ${ev.x.toInt()},${ev.y.toInt()}", now - ev.eventTime, now)
        }
        return super.dispatchTouchEvent(ev)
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
