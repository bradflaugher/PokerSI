package com.bradflaugher.pokersi.ui.screens

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runComposeUiTest
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.bradflaugher.pokersi.game.AttractLines
import com.bradflaugher.pokersi.game.TitleFacts
import com.bradflaugher.pokersi.ui.pixel.LocalPixelRenderMode
import com.bradflaugher.pokersi.ui.pixel.PixelRenderMode
import com.bradflaugher.pokersi.ui.pixel.PixelTheme
import com.bradflaugher.pokersi.ui.screenshot.registerComponentActivity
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
class TitleStartupTest {
    @Before
    fun setUp() {
        registerComponentActivity()
    }

    @Test
    fun quickGameIsImmediatelyClickableWhileModelLabelUpdatesAndAttractTypes() = runComposeUiTest {
        var label by mutableStateOf("HOUSE BOT")
        var quickClicked = false
        mainClock.autoAdvance = false
        setContent {
            CompositionLocalProvider(LocalPixelRenderMode provides PixelRenderMode.Animated) {
                PixelTheme {
                    TitleScreen(
                        brainLabel = label,
                        hasSavedRun = false,
                        attract = AttractLines.lines(TitleFacts(brainLabel = label)),
                        callbacks = TitleCallbacks(onQuickGame = { quickClicked = true }),
                    )
                }
            }
        }
        // Frame 1: before attract line finishes typing and while model is loading, QUICK GAME works immediately.
        mainClock.advanceTimeBy(16)
        onNodeWithText("QUICK GAME").performClick()
        assertTrue("QUICK GAME responded on first frame", quickClicked)

        // Advance mid-way through typing the first attract line, then transition brainLabel as LlamaEngine loads.
        mainClock.advanceTimeBy(400)
        label = "LOADING GENARO POKER 0.6B…"
        mainClock.advanceTimeBy(16)
        label = "GENARO POKER 0.6B"
        mainClock.advanceTimeBy(16)
        // First attract line stays active instead of resetting back to character 0.
        onNodeWithContentDescription("WELCOME, PLAYER ONE").assertExists()
    }
}
