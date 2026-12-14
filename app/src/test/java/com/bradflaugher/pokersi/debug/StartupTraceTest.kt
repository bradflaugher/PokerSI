package com.bradflaugher.pokersi.debug

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class StartupTraceTest {
    @Before
    fun setUp() {
        AiLog.enabled = true
        AiLog.clear()
    }

    @After
    fun tearDown() {
        AiLog.enabled = false
    }

    private fun titles() = AiLog.entries.value.map { it.title }

    @Test
    fun notesStallsMarksAndLateTouchesSinceTheStart() {
        StartupTrace.begin(1_000L)
        assertTrue(StartupTrace.frame(1_016L))
        assertTrue(StartupTrace.frame(1_032L))
        assertTrue(StartupTrace.frame(1_500L))
        StartupTrace.mark("boot screen lifted, menu live", 1_600L)
        StartupTrace.touch("down at 540,1300", lagMs = 320L, now = 1_700L)
        assertEquals(
            listOf(
                "cold start",
                "+500 ms: UI thread stalled for 468 ms",
                "+600 ms: boot screen lifted, menu live",
                "+700 ms: touch down at 540,1300 reached the app 320 ms late",
            ),
            titles(),
        )
    }

    @Test
    fun stopsWatchingAfterItsWindow() {
        StartupTrace.begin(0L)
        assertTrue(StartupTrace.frame(10L))
        assertFalse("frames are no longer watched", StartupTrace.frame(StartupTrace.WINDOW_MS + 500L))
        StartupTrace.touch("down at 1,1", lagMs = 900L, now = StartupTrace.WINDOW_MS + 600L)
        assertEquals(listOf("cold start"), titles())
    }

    @Test
    fun recordsNothingWithTheConsoleOff() {
        AiLog.enabled = false
        StartupTrace.begin(0L)
        assertFalse(StartupTrace.frame(10L))
        StartupTrace.mark("boot screen lifted, menu live", 20L)
        assertTrue(AiLog.entries.value.isEmpty())
    }
}
