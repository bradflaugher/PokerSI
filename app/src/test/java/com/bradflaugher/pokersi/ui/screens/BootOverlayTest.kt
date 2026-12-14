package com.bradflaugher.pokersi.ui.screens

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.runComposeUiTest
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.bradflaugher.pokersi.ui.pixel.LocalPixelRenderMode
import com.bradflaugher.pokersi.ui.pixel.PixelRenderMode
import com.bradflaugher.pokersi.ui.pixel.PixelTheme
import com.bradflaugher.pokersi.ui.screenshot.registerComponentActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w412dp-h800dp-xhdpi")
@OptIn(ExperimentalTestApi::class)
class BootOverlayTest {
    @Before
    fun setUp() {
        registerComponentActivity()
    }

    @Test
    fun staticRenderModeSkipsBootOverlayImmediately() = runComposeUiTest {
        var ready = false
        setContent {
            PixelTheme {
                BootOverlay(visible = !ready, brainLabel = "HOUSE BOT", onReady = { ready = true })
            }
        }
        waitForIdle()
        assertTrue("static renders skip straight past boot screen", ready)
    }

    @Test
    fun animatedBootScreenDisplaysAndCapsWaitWhenModelIsStillLoading() = runComposeUiTest {
        var ready by mutableStateOf(false)
        mainClock.autoAdvance = false
        setContent {
            CompositionLocalProvider(LocalPixelRenderMode provides PixelRenderMode.Animated) {
                PixelTheme {
                    BootOverlay(
                        visible = !ready,
                        brainLabel = "LOADING GENARO POKER 0.6B…",
                        busy = true,
                        onReady = { ready = true },
                        minDisplayMs = 200L,
                        maxWaitMs = 500L,
                    )
                }
            }
        }
        mainClock.advanceTimeBy(50L)
        onNodeWithContentDescription("Loading Poker S.I.").assertIsDisplayed()
        onNodeWithText("LOADING AI MODEL...").assertIsDisplayed()
        assertFalse("still booting before maxWaitMs", ready)

        // Even if the model keeps loading, boot never gets stuck past maxWaitMs.
        waitUntil(timeoutMillis = 5_000L) {
            mainClock.advanceTimeBy(100L)
            ready
        }
        assertTrue("boot finished cleanly at cap", ready)
    }

    @Test
    fun takesTapsOnlyWhileBootingAndLetsThemThroughTheMomentItIsDone() = runComposeUiTest {
        var booting by mutableStateOf(true)
        var taps = 0
        mainClock.autoAdvance = false
        setContent {
            CompositionLocalProvider(LocalPixelRenderMode provides PixelRenderMode.Animated) {
                PixelTheme {
                    Box(Modifier.fillMaxSize()) {
                        Box(Modifier.fillMaxSize().testTag("menu").clickable { taps++ })
                        BootOverlay(visible = booting, brainLabel = "HOUSE BOT", onReady = {}, minDisplayMs = 60_000L, maxWaitMs = 60_000L)
                    }
                }
            }
        }
        mainClock.advanceTimeBy(50L)
        onNodeWithTag("menu").performTouchInput { click() }
        assertEquals("the boot screen keeps stray taps off the menu it hides", 0, taps)

        // Done: the fade-out has only just begun, and the menu under it already takes the tap.
        booting = false
        mainClock.advanceTimeByFrame()
        onNodeWithTag("menu").performTouchInput { click() }
        assertEquals("the menu is live while the boot screen fades", 1, taps)
    }

    @Test
    fun staysUpWhileTheEngineIsStartingAndLiftsOnceItHasSettled() = runComposeUiTest {
        var ready by mutableStateOf(false)
        var starting by mutableStateOf(true)
        mainClock.autoAdvance = false
        setContent {
            CompositionLocalProvider(LocalPixelRenderMode provides PixelRenderMode.Animated) {
                PixelTheme {
                    // No "LOADING" label yet: the engine is still loading its native libraries.
                    BootOverlay(
                        visible = !ready,
                        brainLabel = "HOUSE BOT",
                        busy = starting,
                        onReady = { ready = true },
                        minDisplayMs = 200L,
                        maxWaitMs = 60_000L,
                    )
                }
            }
        }
        // Well past the minimum hold (and the card art, which renders on another thread).
        repeat(30) {
            mainClock.advanceTimeBy(100L)
            Thread.sleep(20L)
        }
        assertFalse("the menu stays covered while the model loads", ready)

        starting = false
        waitUntil(timeoutMillis = 5_000L) {
            mainClock.advanceTimeBy(100L)
            ready
        }
    }
}
