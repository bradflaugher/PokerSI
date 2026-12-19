package com.bradflaugher.pokersi.llm

import com.bradflaugher.pokersi.engine.BotStyle
import com.bradflaugher.pokersi.engine.Decision
import com.bradflaugher.pokersi.engine.HouseBot
import com.bradflaugher.pokersi.llm.EngineRecovery.FailureKind
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EngineRecoveryTest {
    @Test
    fun briefBackgroundDipWithHealthyHandleDoesNotReload() {
        val r = EngineRecovery(backgroundReloadMs = 60_000L, recoveryCooldownMs = 15_000L)
        r.onBackground(nowMs = 10_000L)
        assertFalse(r.isInForeground())
        assertNull(r.onForeground(nowMs = 45_000L, hasLoadedHandle = true, hasExpectedModel = true))
        assertTrue(r.isInForeground())
        assertFalse(r.isRecovering())
    }

    @Test
    fun foregroundWithNoModelUpdatesStateSoLaterBriefDipDoesNotSpuriouslyReload() {
        val r = EngineRecovery(backgroundReloadMs = 60_000L, recoveryCooldownMs = 15_000L)
        // Return from SAF picker before any model is loaded.
        r.onBackground(nowMs = 1_000L)
        assertNull(r.onForeground(nowMs = 5_000L, hasLoadedHandle = false, hasExpectedModel = false))
        assertTrue(r.isInForeground())

        // User loads a model, plays for 2 minutes, briefly backgrounds for 5s, and returns.
        r.onLoadStarted()
        r.onLoadFinished(success = true)
        r.onBackground(nowMs = 125_000L)
        assertNull(r.onForeground(nowMs = 130_000L, hasLoadedHandle = true, hasExpectedModel = true))
    }

    @Test
    fun longBackgroundIdleTriggersProactiveReloadOnForeground() {
        val r = EngineRecovery(backgroundReloadMs = 60_000L, recoveryCooldownMs = 15_000L)
        r.onBackground(nowMs = 10_000L)
        val reason = r.onForeground(nowMs = 75_000L, hasLoadedHandle = true, hasExpectedModel = true)
        assertNotNull("should reload after 65s in background", reason)
        assertTrue(reason!!.contains("65s"))
        assertTrue(r.isRecovering())
        // Duplicate foreground callback while recovery is in flight does not double-trigger.
        assertNull(r.onForeground(nowMs = 76_000L, hasLoadedHandle = false, hasExpectedModel = true))
        r.onLoadFinished(success = true)
        assertFalse(r.isRecovering())
    }

    @Test
    fun backgroundMemoryTrimForcesReloadEvenAfterBriefTrip() {
        val r = EngineRecovery(backgroundReloadMs = 60_000L, recoveryCooldownMs = 15_000L)
        assertFalse("memory trim ignored while in foreground", r.onBackgroundMemoryTrim())
        r.onBackground(nowMs = 5_000L)
        assertTrue("memory trim accepted while backgrounded", r.onBackgroundMemoryTrim())
        val reason = r.onForeground(nowMs = 8_000L, hasLoadedHandle = false, hasExpectedModel = true)
        assertNotNull("must reload after background memory release", reason)
        assertTrue(reason!!.contains("memory trim"))
        r.onLoadFinished(success = true)
    }

    @Test
    fun unloadedHandleOnForegroundTriggersReload() {
        val r = EngineRecovery(backgroundReloadMs = 60_000L, recoveryCooldownMs = 15_000L)
        r.onBackground(nowMs = 1_000L)
        val reason = r.onForeground(nowMs = 2_000L, hasLoadedHandle = false, hasExpectedModel = true)
        assertNotNull(reason)
        assertTrue(reason!!.contains("unloaded"))
    }

    @Test
    fun timeoutWithNoTokensAndEmptyReplyTriggerImmediateRecoveryWithCooldown() {
        val r = EngineRecovery(backgroundReloadMs = 60_000L, recoveryCooldownMs = 15_000L)
        val first = r.onGenerationFailure(nowMs = 10_000L, kind = FailureKind.TIMEOUT_NO_TOKENS, hasExpectedModel = true)
        assertNotNull(first)
        assertTrue(r.isRecovering())
        r.onLoadFinished(success = true)

        // Within cooldown: marks needsReload without immediately thrashing.
        assertNull(r.onGenerationFailure(nowMs = 15_000L, kind = FailureKind.EMPTY_REPLY, hasExpectedModel = true))
        assertFalse(r.isRecovering())

        // Missing native handle bypasses cooldown so an unloaded engine recovers at once.
        val missing = r.onGenerationFailure(nowMs = 16_000L, kind = FailureKind.HANDLE_MISSING, hasExpectedModel = true)
        assertNotNull(missing)
        r.onLoadFinished(success = true)

        // After cooldown elapses: native error triggers reload again.
        val afterCooldown = r.onGenerationFailure(nowMs = 35_000L, kind = FailureKind.NATIVE_ERROR, hasExpectedModel = true)
        assertNotNull(afterCooldown)
    }

    @Test
    fun partialTimeoutNeedsTwoConsecutiveFailuresAndResetsOnSuccess() {
        val r = EngineRecovery(backgroundReloadMs = 60_000L, recoveryCooldownMs = 15_000L)
        assertNull(r.onGenerationFailure(nowMs = 10_000L, kind = FailureKind.TIMEOUT_PARTIAL, hasExpectedModel = true))
        r.onGenerationSuccess()
        assertNull(r.onGenerationFailure(nowMs = 20_000L, kind = FailureKind.TIMEOUT_PARTIAL, hasExpectedModel = true))
        val second = r.onGenerationFailure(nowMs = 25_000L, kind = FailureKind.TIMEOUT_PARTIAL, hasExpectedModel = true)
        assertNotNull("second consecutive partial timeout should reload", second)
    }

    @Test
    fun failedRecoveryRetriesOnNextForegroundReturnUnlessExplicitlyUnloaded() {
        val r = EngineRecovery(backgroundReloadMs = 60_000L, recoveryCooldownMs = 15_000L)
        assertNotNull(r.onGenerationFailure(nowMs = 10_000L, kind = FailureKind.TIMEOUT_NO_TOKENS, hasExpectedModel = true))
        r.onLoadFinished(success = false)
        assertFalse(r.isRecovering())

        // Coming back to foreground retries because needsReload stayed armed.
        r.onBackground(nowMs = 12_000L)
        assertNotNull(r.onForeground(nowMs = 13_000L, hasLoadedHandle = false, hasExpectedModel = true))
        r.onLoadFinished(success = false)

        // Explicit unload clears everything and prevents further reloads.
        r.onExplicitUnload()
        r.onBackground(nowMs = 20_000L)
        assertNull(r.onForeground(nowMs = 120_000L, hasLoadedHandle = false, hasExpectedModel = false))
    }

    @Test
    fun llmAgentAwaitsReloadingBackendBeforeFallingBackToHouseBot() = runTest {
        var ready = false
        var awaited = false
        var generated = false
        val backend = object : LlmBackend {
            override val isReady: Boolean get() = ready
            override suspend fun awaitReady(maxWaitMs: Long): Boolean {
                awaited = true
                ready = true
                return true
            }
            override suspend fun generate(
                messages: List<ChatMessage>,
                grammar: String?,
                maxTokens: Int,
                temperature: Float,
                seed: Int,
                timeoutMs: Long,
                onText: (String) -> Boolean,
            ): String {
                generated = true
                val reply = """{"action": "fold", "amount": 0}"""
                onText(reply)
                return reply
            }
        }
        val agent = LlmAgent(
            engine = backend,
            persona = Personas.handWritten.first(),
            fallback = HouseBot(BotStyle.ROCK, seed = 1L),
            talks = { false },
        )
        val reply = agent.decide(Fixtures.preflopAces)
        assertTrue("agent should await in-flight reload", awaited)
        assertTrue("agent should invoke backend once reload finishes", generated)
        assertEquals(Decision.Fold, reply.decision)
    }
}
