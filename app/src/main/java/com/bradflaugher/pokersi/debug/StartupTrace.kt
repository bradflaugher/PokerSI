package com.bradflaugher.pokersi.debug

/**
 * What a cold start did, for the debug console (so nothing unless SETTINGS >
 * DEBUG CONSOLE is on): when the menu was uncovered, when the engine settled,
 * every stretch the UI thread could not draw a frame for [STALL_MS] or more,
 * window focus, screen changes, and the first touches: how late each reached
 * the app and whether the system cancelled it. Times are milliseconds
 * since [begin]. It watches the first [WINDOW_MS] only. UI thread only.
 */
object StartupTrace {
    const val WINDOW_MS = 20_000L
    const val STALL_MS = 100L
    private const val MAX_TOUCHES = 30
    private const val SOURCE = "startup"

    private var started = false
    private var start = 0L
    private var lastFrame = 0L
    private var touches = 0

    /** A cold start began at [now] (any monotonic clock, used for every call). */
    fun begin(now: Long) {
        started = AiLog.enabled
        start = now
        lastFrame = -1L
        touches = 0
        AiLog.note(AiLogKind.ENGINE, SOURCE, "cold start")
    }

    private fun watching(now: Long) = started && AiLog.enabled && now - start <= WINDOW_MS

    /** Notes that [what] happened at [now]. */
    fun mark(what: String, now: Long) {
        if (watching(now)) AiLog.note(AiLogKind.ENGINE, SOURCE, "+${now - start} ms: $what")
    }

    /** A frame began at [now]; false once there is nothing left to watch. */
    fun frame(now: Long): Boolean {
        if (!watching(now)) return false
        val gap = now - lastFrame
        if (lastFrame >= 0L && gap >= STALL_MS) {
            AiLog.note(AiLogKind.ERROR, SOURCE, "+${now - start} ms: UI thread stalled for $gap ms")
        }
        lastFrame = now
        return true
    }

    /**
     * A touch event ([what]: down, up, or cancelled, which means the system took the
     * gesture away) reached the app [lagMs] after the screen felt it.
     */
    fun touch(what: String, lagMs: Long, now: Long) {
        if (!watching(now) || touches >= MAX_TOUCHES) return
        touches++
        AiLog.note(AiLogKind.TABLE, SOURCE, "+${now - start} ms: touch $what reached the app $lagMs ms late")
    }
}
