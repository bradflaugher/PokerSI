package com.bradflaugher.pokersi.ui

import android.app.Application
import android.content.Context
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runComposeUiTest
import androidx.core.content.edit
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.bradflaugher.pokersi.ui.screenshot.registerComponentActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * A cold start of the whole app, as a player gets it (animated, boot screen
 * and all), stepped one frame at a time: the frame the menu is uncovered is
 * the frame its buttons take a tap.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w412dp-h800dp-xhdpi")
@OptIn(ExperimentalTestApi::class)
class ColdStartTest {
    private val app: Application get() = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() {
        registerComponentActivity()
    }

    private fun launch(tourSeen: Boolean): PokerViewModel {
        app.getSharedPreferences("pokersi", Context.MODE_PRIVATE).edit(commit = true) {
            clear()
            putBoolean("tips_seen", tourSeen)
        }
        return PokerViewModel(app)
    }

    /** Steps frames until the boot screen says it is done, then the one frame that takes it off. */
    private fun ComposeUiTest.bootUp(vm: PokerViewModel) {
        mainClock.autoAdvance = false
        setContent { PokerSiApp(vm) }
        mainClock.advanceTimeByFrame()
        assertFalse("the boot screen is up on the first frame", vm.booted.value)
        waitUntil(timeoutMillis = 20_000L) {
            mainClock.advanceTimeByFrame()
            vm.booted.value
        }
        mainClock.advanceTimeByFrame()
    }

    @Test
    fun titleMenuTakesATapOnTheFrameTheBootScreenLifts() = runComposeUiTest {
        val vm = launch(tourSeen = true)
        bootUp(vm)
        onNodeWithText("QUICK GAME").performClick()
        assertEquals("QUICK GAME opened the picker", Screen.Picker, vm.backStack.last())
    }

    @Test
    fun everyTitleButtonWorksStraightAfterBoot() {
        val opens = mapOf(
            "MODELS" to Screen.Models,
            "STATS" to Screen.Stats,
            "HOW TO" to Screen.HowTo,
            "SETUP" to Screen.Settings,
            "POKER TOUR" to Screen.Run,
        )
        for ((button, screen) in opens) runComposeUiTest {
            val vm = launch(tourSeen = true)
            bootUp(vm)
            onNodeWithText(button).performClick()
            assertEquals("$button opened its screen", screen, vm.backStack.last())
        }
    }

    @Test
    fun firstLaunchTourTakesATapOnTheFrameTheBootScreenLifts() = runComposeUiTest {
        val vm = launch(tourSeen = false)
        bootUp(vm)
        onNodeWithText("SKIP").performClick()
        assertFalse("SKIP closed the tour", vm.guide.tour.value)
    }
}
