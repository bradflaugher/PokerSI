package com.bradflaugher.pokersi.ui.pixel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class LoungeMusicTest {
    @Test
    fun renderLoopProducesCozySeamlessAudio() {
        val pcm = LoungeSynth.renderLoop()
        assertEquals(LoungeSynth.LOOP_SAMPLES, pcm.size)
        // ~41.7 seconds at 22050 Hz.
        assertTrue("at least 35 seconds long: ${pcm.size}", pcm.size > LoungeSynth.RATE * 35)

        val peak = pcm.maxOf { abs(it.toInt()) }
        assertTrue("audible signal: peak=$peak", peak > 2_000)
        assertTrue("leaves plenty of headroom under SFX: peak=$peak", peak < 18_000)

        // Seamless wrap: no harsh click across the loop boundary.
        val seamJump = abs(pcm.first().toInt() - pcm.last().toInt())
        assertTrue("seamless loop boundary: jump=$seamJump", seamJump < 2_500)
    }
}
