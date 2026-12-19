package com.bradflaugher.pokersi.llm

/**
 * Pure lifecycle and error-recovery policy for [LlamaEngine].
 *
 * Tracks backgrounding, Android memory trims, and consecutive generation failures
 * so the engine can proactively release native memory when trimmed in the
 * background, reload a fresh model/context/threadpool after sitting idle in the
 * background or hitting timeouts/decode errors, and avoid reload storms.
 */
internal class EngineRecovery(
    /** Reload proactively on foreground return after this long in the background / sleep. */
    private val backgroundReloadMs: Long = DEFAULT_BACKGROUND_RELOAD_MS,
    /** Minimum gap between automatic error-driven recovery reloads. */
    private val recoveryCooldownMs: Long = DEFAULT_RECOVERY_COOLDOWN_MS,
) {
    enum class FailureKind {
        /** Generation timed out before producing a single token (stalled prompt/threadpool/mmap). */
        TIMEOUT_NO_TOKENS,

        /** Generation timed out after streaming some tokens. */
        TIMEOUT_PARTIAL,

        /** Native generate returned empty without caller cancellation (e.g. prompt decode failure). */
        EMPTY_REPLY,

        /** Unexpected native exception during generation. */
        NATIVE_ERROR,

        /** Native handle was unexpectedly zero while a model was expected to be loaded. */
        HANDLE_MISSING,
    }

    private var inForeground = true
    private var backgroundedAtMs = 0L
    private var suspendedForMemory = false
    private var needsReload = false
    private var consecutiveFailures = 0
    private var lastRecoveryAttemptMs = 0L
    private var recoveryInFlight = false

    @Synchronized
    fun isRecovering(): Boolean = recoveryInFlight

    @Synchronized
    fun isInForeground(): Boolean = inForeground

    @Synchronized
    fun markForeground(nowMs: Long) {
        inForeground = true
        backgroundedAtMs = 0L
        // Keep nowMs referenced for symmetry and future diagnostics.
        if (nowMs < 0L) backgroundedAtMs = 0L
    }

    @Synchronized
    fun onBackground(nowMs: Long) {
        if (inForeground) {
            inForeground = false
            backgroundedAtMs = nowMs
        }
    }

    /**
     * Called when Android reports background memory pressure (e.g. `TRIM_MEMORY_BACKGROUND`
     * or `onLowMemory`). Returns true when the engine should release its native handle now
     * and reload automatically on the next foreground return.
     */
    @Synchronized
    fun onBackgroundMemoryTrim(): Boolean {
        if (inForeground) return false
        suspendedForMemory = true
        return true
    }

    /**
     * Called when the app returns to the foreground. Returns a non-null reason string
     * when the engine should reload its expected model now, or null if no reload is needed.
     */
    @Synchronized
    fun onForeground(nowMs: Long, hasLoadedHandle: Boolean, hasExpectedModel: Boolean): String? {
        val awayMs = if (!inForeground && backgroundedAtMs > 0L) (nowMs - backgroundedAtMs).coerceAtLeast(0L) else 0L
        inForeground = true
        backgroundedAtMs = 0L
        if (!hasExpectedModel || recoveryInFlight) return null

        val reason = when {
            suspendedForMemory -> "resumed after memory trim"
            !hasLoadedHandle -> "resumed with model unloaded"
            needsReload -> "resumed after earlier error"
            awayMs >= backgroundReloadMs -> "resumed after ${awayMs / 1000}s in background"
            else -> null
        } ?: return null

        suspendedForMemory = false
        needsReload = false
        recoveryInFlight = true
        lastRecoveryAttemptMs = nowMs
        return reason
    }

    @Synchronized
    fun onGenerationSuccess() {
        consecutiveFailures = 0
        needsReload = false
    }

    /**
     * Records a non-cancelled generation failure. Returns a non-null reason string when
     * the engine should immediately schedule a recovery reload, or null if no reload
     * should run right now (for instance, during cooldown or on a single partial timeout).
     */
    @Synchronized
    fun onGenerationFailure(nowMs: Long, kind: FailureKind, hasExpectedModel: Boolean): String? {
        consecutiveFailures++
        val shouldRecover = when (kind) {
            FailureKind.TIMEOUT_NO_TOKENS,
            FailureKind.EMPTY_REPLY,
            FailureKind.NATIVE_ERROR,
            FailureKind.HANDLE_MISSING,
            -> true
            FailureKind.TIMEOUT_PARTIAL -> consecutiveFailures >= 2
        }
        if (!shouldRecover || !hasExpectedModel) return null

        needsReload = true
        if (recoveryInFlight) return null

        val bypassCooldown = kind == FailureKind.HANDLE_MISSING
        val cooledDown = lastRecoveryAttemptMs == 0L || (nowMs - lastRecoveryAttemptMs) >= recoveryCooldownMs
        if (!bypassCooldown && !cooledDown) return null

        needsReload = false
        recoveryInFlight = true
        lastRecoveryAttemptMs = nowMs
        return when (kind) {
            FailureKind.TIMEOUT_NO_TOKENS -> "timed out with no tokens"
            FailureKind.TIMEOUT_PARTIAL -> "repeated timeouts ($consecutiveFailures in a row)"
            FailureKind.EMPTY_REPLY -> "empty native reply"
            FailureKind.NATIVE_ERROR -> "native generation error"
            FailureKind.HANDLE_MISSING -> "native handle missing"
        }
    }

    @Synchronized
    fun onLoadStarted() {
        suspendedForMemory = false
        needsReload = false
    }

    @Synchronized
    fun onLoadFinished(success: Boolean) {
        recoveryInFlight = false
        if (success) {
            consecutiveFailures = 0
            suspendedForMemory = false
            needsReload = false
        } else {
            needsReload = true
        }
    }

    @Synchronized
    fun onRecoveryAborted() {
        recoveryInFlight = false
    }

    @Synchronized
    fun onExplicitUnload() {
        suspendedForMemory = false
        needsReload = false
        consecutiveFailures = 0
        recoveryInFlight = false
        lastRecoveryAttemptMs = 0L
        backgroundedAtMs = 0L
    }

    companion object {
        const val DEFAULT_BACKGROUND_RELOAD_MS = 60_000L
        const val DEFAULT_RECOVERY_COOLDOWN_MS = 15_000L
    }
}
