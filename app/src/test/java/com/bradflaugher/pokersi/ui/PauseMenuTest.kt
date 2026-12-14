package com.bradflaugher.pokersi.ui

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.bradflaugher.pokersi.game.GameSpeed
import com.bradflaugher.pokersi.game.MusicTrack
import com.bradflaugher.pokersi.game.Settings
import com.bradflaugher.pokersi.game.SoundVolume
import com.bradflaugher.pokersi.game.TableFelt
import com.bradflaugher.pokersi.ui.pixel.LARGER_TEXT_SCALE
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
@Config(sdk = [36], qualifiers = "w800dp-h800dp-xhdpi")
@OptIn(ExperimentalTestApi::class)
class PauseMenuTest {
    @Before
    fun setUp() {
        registerComponentActivity()
    }

    private fun freshSettings(): Settings {
        val prefs = ApplicationProvider.getApplicationContext<Context>()
            .getSharedPreferences("pause-menu-test", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        return Settings(prefs)
    }

    @Test
    fun landscapePauseMenuFitsInTwoColumnsWithoutScrolling() = runComposeUiTest {
        val settings = freshSettings()
        var resumed = false
        setContent {
            PixelTheme {
                Box(Modifier.size(800.dp, 390.dp)) {
                    TableMenu(settings = settings, onResume = { resumed = true }, onQuit = {}, inRun = false)
                }
            }
        }
        // Every section and both buttons are visible inside the 390dp-tall landscape viewport with no scrolling.
        for (label in listOf("SOUND", "MUSIC", "MUSIC STYLE", "GAME SPEED", "TABLE FELT", "RESUME", "QUIT TO MENU")) {
            val bounds = onNodeWithText(label).assertIsDisplayed().getBoundsInRoot()
            assertTrue("$label fits inside landscape height: $bounds", bounds.top >= 0.dp && bounds.bottom <= 390.dp)
            assertTrue("$label fits inside landscape width: $bounds", bounds.left >= 0.dp && bounds.right <= 800.dp)
        }
        // RESUME and QUIT TO MENU sit side-by-side in landscape.
        val resumeBounds = onNodeWithText("RESUME").getBoundsInRoot()
        val quitBounds = onNodeWithText("QUIT TO MENU").getBoundsInRoot()
        assertEquals("RESUME and QUIT TO MENU share one row in landscape", resumeBounds.top, quitBounds.top)
        assertTrue("QUIT TO MENU is to the right of RESUME", quitBounds.left > resumeBounds.right)

        // Two-column layout: GAME SPEED sits in the right column beside SOUND.
        val soundBounds = onNodeWithText("SOUND").getBoundsInRoot()
        val speedBounds = onNodeWithText("GAME SPEED").getBoundsInRoot()
        assertTrue("GAME SPEED is in the right column: sound=$soundBounds speed=$speedBounds", speedBounds.left > soundBounds.right)

        // Unified OFF / LOW / MED / HIGH controls mute and adjust sound & music independently.
        onAllNodesWithText("OFF")[0].performClick()
        assertFalse("sound muted", settings.sound.value)
        assertTrue("music still on", settings.music.value)

        onAllNodesWithText("LOW")[0].performClick()
        assertTrue("sound re-enabled at LOW", settings.sound.value)
        assertEquals(SoundVolume.LOW, settings.volume.value)
        assertEquals(SoundVolume.HIGH, settings.musicVolume.value)

        onAllNodesWithText("OFF")[1].performClick()
        assertFalse("music muted", settings.music.value)
        onNodeWithText("TECHNO").assertIsNotEnabled()

        onAllNodesWithText("MED")[1].performClick()
        assertTrue("music re-enabled at MED", settings.music.value)
        assertEquals(SoundVolume.MED, settings.musicVolume.value)

        onNodeWithText("TECHNO").performClick()
        assertEquals(MusicTrack.TECHNO, settings.musicTrack.value)

        onNodeWithText("FAST").performClick()
        assertEquals(GameSpeed.FAST, settings.speed.value)

        onNodeWithText("CRIMSON").performClick()
        assertEquals(TableFelt.CRIMSON, settings.tableFelt.value)

        onNodeWithText("RESUME").performClick()
        assertTrue(resumed)
    }

    @Test
    fun portraitPauseMenuFitsWithoutScrolling() = runComposeUiTest {
        val settings = freshSettings()
        setContent {
            PixelTheme {
                Box(Modifier.size(412.dp, 800.dp)) {
                    TableMenu(settings = settings, onResume = {}, onQuit = {}, inRun = true)
                }
            }
        }
        for (label in listOf("GAME SPEED", "SOUND", "MUSIC", "MUSIC STYLE", "TABLE FELT", "RESUME", "QUIT TO MENU")) {
            val bounds = onNodeWithText(label).assertIsDisplayed().getBoundsInRoot()
            assertTrue("$label fits inside portrait viewport: $bounds", bounds.top >= 0.dp && bounds.bottom <= 800.dp)
        }
    }

    @Test
    fun smallPortraitWithLargerTextKeepsActionsPinnedAndControlsUsable() = runComposeUiTest {
        val settings = freshSettings()
        var resumed = false
        setContent {
            PixelTheme(textScale = LARGER_TEXT_SCALE) {
                Box(Modifier.size(320.dp, 568.dp)) {
                    TableMenu(settings = settings, onResume = { resumed = true }, onQuit = {}, inRun = false)
                }
            }
        }
        val resumeBounds = onNodeWithText("RESUME").assertIsDisplayed().getBoundsInRoot()
        val quitBounds = onNodeWithText("QUIT TO MENU").assertIsDisplayed().getBoundsInRoot()
        assertTrue("RESUME fits inside small screen: $resumeBounds", resumeBounds.bottom <= 568.dp)
        assertTrue("QUIT TO MENU fits inside small screen: $quitBounds", quitBounds.bottom <= 568.dp)

        onNodeWithText("FAST").performScrollTo().performClick()
        assertEquals(GameSpeed.FAST, settings.speed.value)
        onNodeWithText("ROYAL").performScrollTo().performClick()
        assertEquals(TableFelt.ROYAL, settings.tableFelt.value)
        onNodeWithText("RESUME").performClick()
        assertTrue(resumed)
    }
}
