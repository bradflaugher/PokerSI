package com.bradflaugher.pokersi.game

import android.content.Context
import android.content.SharedPreferences
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** Defaults and persistence of the SETTINGS screen's choices. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36])
class SettingsTest {
    private lateinit var prefs: SharedPreferences

    @Before
    fun setUp() {
        prefs = ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("settings-test", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
    }

    @Test
    fun defaults() {
        val s = Settings(prefs)
        assertTrue("sound on", s.sound.value)
        assertTrue("music on", s.music.value)
        assertEquals("full volume, as before there was a choice", SoundVolume.HIGH, s.volume.value)
        assertEquals("music volume matches default", SoundVolume.HIGH, s.musicVolume.value)
        assertEquals("classic green felt by default", TableFelt.GREEN, s.tableFelt.value)
        assertEquals("lounge music by default", MusicTrack.LOUNGE, s.musicTrack.value)
        assertTrue("exit asks first", s.confirmExit.value)
        assertFalse(s.largerText.value)
        assertFalse(s.highContrast.value)
        assertTrue("table talk is on", s.tableTalk.value)
        assertTrue("with the hand blur", s.handBlur.value)
        assertTrue(s.fastFold.value)
        assertFalse(s.debugConsole.value)
        assertEquals(GameSpeed.NORMAL, s.speed.value)
    }

    @Test
    fun choicesPersist() {
        Settings(prefs).apply {
            setMusic(false)
            setVolume(SoundVolume.LOW)
            setMusicVolume(SoundVolume.MED)
            setTableFelt(TableFelt.CRIMSON)
            setMusicTrack(MusicTrack.TECHNO)
            setConfirmExit(false)
            setLargerText(true)
            setHighContrast(true)
        }
        val again = Settings(prefs)
        assertFalse(again.music.value)
        assertEquals(SoundVolume.LOW, again.volume.value)
        assertEquals(SoundVolume.MED, again.musicVolume.value)
        assertEquals(TableFelt.CRIMSON, again.tableFelt.value)
        assertEquals(MusicTrack.TECHNO, again.musicTrack.value)
        assertFalse(again.confirmExit.value)
        assertTrue(again.largerText.value)
        assertTrue(again.highContrast.value)
    }

    @Test
    fun aSetterUpdatesItsFlowAtOnce() {
        val s = Settings(prefs)
        s.setVolume(SoundVolume.MED)
        s.setHighContrast(true)
        assertEquals(SoundVolume.MED, s.volume.value)
        assertTrue(s.highContrast.value)
    }

    @Test
    fun anUnknownVolumeFallsBackToHigh() {
        prefs.edit().putString("volume", "ELEVEN").commit()
        assertEquals(SoundVolume.HIGH, Settings(prefs).volume.value)
    }

    @Test
    fun musicVolumeMigratesFromVolumeAndStaysIndependent() {
        // An existing user who only had the old shared volume keeps that level for music too.
        prefs.edit().putString("volume", "LOW").commit()
        val migrated = Settings(prefs)
        assertEquals(SoundVolume.LOW, migrated.volume.value)
        assertEquals(SoundVolume.LOW, migrated.musicVolume.value)

        // Changing only sound volume persists independently across restarts.
        migrated.setVolume(SoundVolume.HIGH)
        val reloaded = Settings(prefs)
        assertEquals(SoundVolume.HIGH, reloaded.volume.value)
        assertEquals(SoundVolume.LOW, reloaded.musicVolume.value)

        // Changing music volume does not affect sound volume.
        reloaded.setMusicVolume(SoundVolume.MED)
        assertEquals(SoundVolume.HIGH, reloaded.volume.value)
        assertEquals(SoundVolume.MED, reloaded.musicVolume.value)

        // Unknown music_volume falls back to HIGH.
        prefs.edit().putString("music_volume", "ELEVEN").commit()
        assertEquals(SoundVolume.HIGH, Settings(prefs).musicVolume.value)
    }

    @Test
    fun anUnknownTableFeltFallsBackToGreen() {
        prefs.edit().putString("table_felt", "NEON").commit()
        assertEquals(TableFelt.GREEN, Settings(prefs).tableFelt.value)
    }

    @Test
    fun anUnknownMusicTrackFallsBackToLounge() {
        prefs.edit().putString("music_track", "POLKA").commit()
        assertEquals(MusicTrack.LOUNGE, Settings(prefs).musicTrack.value)
    }

    @Test
    fun volumesRiseToFull() {
        val gains = SoundVolume.entries.map { it.gain }
        assertEquals(gains.sorted(), gains)
        assertEquals(1f, SoundVolume.HIGH.gain, 0f)
        assertTrue(gains.all { it > 0f })
    }
}
