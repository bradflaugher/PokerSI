package com.bradflaugher.pokersi.ui.pixel

import com.bradflaugher.pokersi.game.MusicTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class LoungeMusicTest {
    @Test
    fun everyTrackProducesCozySeamlessAudio() {
        for (track in MusicTrack.entries) {
            val pcm = LoungeSynth.renderLoop(track)
            if (track == MusicTrack.LOUNGE) {
                assertEquals(LoungeSynth.LOOP_SAMPLES, pcm.size)
            }
            // At least 25 seconds so no loop feels repetitive.
            assertTrue("$track at least 25s long: ${pcm.size}", pcm.size > LoungeSynth.RATE * 25)

            val peak = pcm.maxOf { abs(it.toInt()) }
            assertTrue("$track audible signal: peak=$peak", peak > 2_000)
            assertTrue("$track leaves plenty of headroom under SFX: peak=$peak", peak < 18_000)

            // Seamless wrap: no harsh click across the loop boundary.
            val seamJump = abs(pcm.first().toInt() - pcm.last().toInt())
            assertTrue("$track seamless loop boundary: jump=$seamJump", seamJump < 3_000)
        }
    }
}
