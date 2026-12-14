package com.bradflaugher.pokersi.ui.screens

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.runComposeUiTest
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.bradflaugher.pokersi.ui.pixel.LocalPixelRenderMode
import com.bradflaugher.pokersi.ui.pixel.PixelRenderMode
import com.bradflaugher.pokersi.ui.pixel.PixelTheme
import com.bradflaugher.pokersi.ui.screenshot.registerComponentActivity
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
}
