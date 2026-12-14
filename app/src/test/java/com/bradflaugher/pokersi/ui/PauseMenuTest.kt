package com.bradflaugher.pokersi.ui

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w320dp-h568dp-xhdpi")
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
    fun pauseMenuFitsSmallScreenAndUpdatesSettingsLive() = runComposeUiTest {
        val settings = freshSettings()
        var resumed = false
        setContent {
            PixelTheme(textScale = LARGER_TEXT_SCALE) {
                Box(Modifier.size(320.dp, 568.dp)) {
                    TableMenu(settings = settings, onResume = { resumed = true }, onQuit = {}, inRun = false)
                }
            }
        }
        // RESUME and QUIT TO MENU stay pinned inside the small 320x568 viewport even with LARGER TEXT.
        val resumeBounds = onNodeWithText("RESUME").assertIsDisplayed().getBoundsInRoot()
        val quitBounds = onNodeWithText("QUIT TO MENU").assertIsDisplayed().getBoundsInRoot()
        assertTrue("RESUME fits inside small screen: $resumeBounds", resumeBounds.bottom <= 568.dp)
        assertTrue("QUIT TO MENU fits inside small screen: $quitBounds", quitBounds.bottom <= 568.dp)

        // Speed, sound volume, music style, music volume, and felt all update live.
        onNodeWithText("FAST").performScrollTo().performClick()
        assertEquals(GameSpeed.FAST, settings.speed.value)

        // First LOW is Sound Volume; second LOW is Music Volume.
        onAllNodesWithText("LOW")[0].performScrollTo().performClick()
        assertEquals(SoundVolume.LOW, settings.volume.value)
        assertEquals(SoundVolume.HIGH, settings.musicVolume.value)

        onNodeWithText("TECHNO").performScrollTo().performClick()
        assertEquals(MusicTrack.TECHNO, settings.musicTrack.value)

        onAllNodesWithText("MED")[1].performScrollTo().performClick()
        assertEquals(SoundVolume.MED, settings.musicVolume.value)
        assertEquals(SoundVolume.LOW, settings.volume.value)

        onNodeWithText("CRIMSON").performScrollTo().performClick()
        assertEquals(TableFelt.CRIMSON, settings.tableFelt.value)

        onNodeWithText("RESUME").performClick()
        assertTrue(resumed)
    }
}
