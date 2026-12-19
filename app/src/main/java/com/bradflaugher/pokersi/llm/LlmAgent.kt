package com.bradflaugher.pokersi.llm

import com.bradflaugher.pokersi.debug.AiLog
import com.bradflaugher.pokersi.debug.AiLogKind
import com.bradflaugher.pokersi.engine.AgentReply
import com.bradflaugher.pokersi.engine.BotLines
import com.bradflaugher.pokersi.engine.Decision
import com.bradflaugher.pokersi.engine.DecisionContext
import com.bradflaugher.pokersi.engine.PlayerAgent
import com.bradflaugher.pokersi.engine.TableTalk
import com.bradflaugher.pokersi.engine.TalkMoment
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import java.util.Locale
import kotlin.random.Random

/**
 * A seat played by the local model as [persona]. Decisions and table talk are
 * separated into two grammar-constrained steps:
 *  1. [decide] runs the decision only (short, quiet prompt, no `say`),
 *     stopping as soon as a fixed-amount action closes (fold/check/call/allin)
 *     or the JSON object closes (raise/discard), and returns immediately so
 *     the game never waits on chatter.
 *  2. [talk] runs the optional table-talk follow-up (`{"say": "..."}`) only
 *     when the caller has idle engine time (e.g. while the human thinks or
 *     between hands), reusing the decision's KV cache and cancelling cleanly
 *     the moment the next decision is needed.
 *
 * Anything that goes wrong during the decision step (no model, timeout, an
 * unusable reply) hands the decision to [fallback].
 *
 * [talk] is the table's shared memory of what was said: the follow-up shows the
 * latest lines and a hint of what to talk about (see [TalkPlan]), and a line
 * that repeats something already said is held back while it streams and then
 * swapped for a fresh House Bot line, or silence.
 */
class LlmAgent(
    private val engine: LlmBackend,
    val persona: Persona,
    val fallback: PlayerAgent,
    private val talk: TableTalk = TableTalk(),
    private val maxTokens: Int = 96,
    private val timeoutMs: Long = 25_000,
    private val random: Random = Random(persona.seed),
    /** Talk every turn instead of now and then (tests). */
    private val alwaysTalks: Boolean = false,
    /** SETTINGS > TABLE TALK, asked at each decision: when off, every turn is a quiet one. */
    private val talks: () -> Boolean = { true },
    /** Token cap for the decision-only first pass. */
    private val decisionMaxTokens: Int = 24,
    /** Token cap for the optional table-talk follow-up pass. */
    private val talkMaxTokens: Int = 36,
    /** Safety budget for background table talk (runs only while idle and cancels on human input). */
    private val talkTimeoutMs: Long = 8_000,
) : PlayerAgent {
    private val who = persona.name

    /** The kind of the last talk hint, so the next one differs. */
    @Volatile private var lastHintKind: String? = null

    private data class PendingTalk(
        val decisionMessages: List<ChatMessage>,
        val decisionRaw: String,
        val plan: TalkPlan,
        val context: DecisionContext,
        val decision: Decision,
        val avoid: List<String>,
    )

    private val pendingLock = Any()
    private var pendingTalk: PendingTalk? = null

    override suspend fun decide(context: DecisionContext, onChatter: (String) -> Unit): AgentReply {
        val start = now()
        synchronized(pendingLock) { pendingTalk = null }
        if (!engine.awaitReady()) return fallBack(context, onChatter, null, "no model")

        val plan = TalkPlan.make(context, persona, talk, random, lastHintKind, alwaysSpeak = alwaysTalks)
            .let { if (talks()) it else it.copy(speak = false, catchphraseOk = false) }
        lastHintKind = plan.kind
        // Off-turn, the catchphrase counts as already said.
        val avoid = if (plan.catchphraseOk || persona.catchphrase.isBlank()) emptyList() else listOf(persona.catchphrase)

        // Step 1: decision only (quiet prompt, compact grammar).
        val quietPlan = plan.copy(speak = false, catchphraseOk = false)
        val decisionMessages = PokerPrompt.build(context, persona, quietPlan)
        val decisionGrammar = PokerGrammar.forContext(context, speak = false)
        // Fixed-amount actions (fold, check, call, allin) need no extra tokens once the action word closes.
        val fixedAmounts = if (context.legal.discard == null) {
            PokerGrammar.actionMenu(context).filter { it.range == null }.associate { it.word to it.amount }
        } else {
            emptyMap()
        }
        AiLog.add(AiLogKind.PROMPT, who, { "hand ${context.handNumber}, ${context.street}: decision" }) {
            decisionMessages.joinToString("\n\n") { "[${it.role}]\n${it.content.trimEnd()}" }
        }
        AiLog.add(AiLogKind.GRAMMAR, who, { "grammar (${decisionGrammar.lines().size} rules)" }) { decisionGrammar }
        val replyId = AiLog.add(AiLogKind.REPLY, who, { "streaming…" })

        var firstTokenAt = 0L
        var tokens = 0
        var lastSoFar = ""
        val raw = try {
            engine.generate(
                messages = decisionMessages,
                grammar = decisionGrammar,
                maxTokens = minOf(maxTokens, decisionMaxTokens),
                temperature = persona.temperature,
                seed = random.nextInt(Int.MAX_VALUE),
                timeoutMs = timeoutMs,
            ) { soFar ->
                tokens++
                if (firstTokenAt == 0L) firstTokenAt = now()
                val completed = completeFixedAction(soFar, fixedAmounts)
                lastSoFar = completed ?: soFar
                AiLog.update(replyId, body = lastSoFar)
                // Stop the moment a fixed-amount action or the full JSON closes.
                completed == null && !soFar.trimEnd().endsWith("}")
            }
        } catch (e: TimeoutCancellationException) {
            AiLog.update(replyId, title = "timed out")
            // If a complete decision JSON (or a parseable betting decision like a partial raise)
            // already arrived before the timeout, salvage it rather than falling back to House Bot.
            val candidate = completeFixedAction(lastSoFar, fixedAmounts) ?: lastSoFar
            val salvaged = candidate.takeIf {
                it.trimEnd().endsWith("}") ||
                    (context.legal.discard == null && LlmReply.parse(it, context.legal, context.holeCards.size).decision != null)
            }
            salvaged ?: return fallBack(context, onChatter, null, "timed out after ${timeoutMs / 1000} s", start, avoid, quiet = !plan.speak)
        } catch (e: CancellationException) {
            AiLog.update(replyId, title = "cancelled")
            throw e
        } catch (e: Exception) {
            AiLog.update(replyId, title = "failed")
            return fallBack(context, onChatter, null, "error: ${e.message}", start, avoid, quiet = !plan.speak)
        }
        val decisionEnd = now()
        val decisionRaw = completeFixedAction(raw, fixedAmounts) ?: raw
        AiLog.update(replyId, title = "${decisionRaw.length} chars", body = decisionRaw)

        val decisionReply = LlmReply.parse(decisionRaw, context.legal, context.holeCards.size)
        val decision = decisionReply.decision
            ?: return fallBack(context, onChatter, null, "unusable reply: $decisionRaw", start, avoid, quiet = !plan.speak)

        if (talks()) {
            synchronized(pendingLock) {
                pendingTalk = PendingTalk(decisionMessages, decisionRaw, plan.copy(speak = true), context, decision, avoid)
            }
        }

        AiLog.add(AiLogKind.DECISION, who, {
            val coerced = if (decisionReply.parsed != null && decisionReply.parsed != decision) " (model said ${describe(decisionReply.parsed)})" else ""
            "${describe(decision)}$coerced · ${timing(start, firstTokenAt, decisionEnd, tokens)}"
        }) { if (talks()) "say: (idle)" else "say: (quiet)" }
        return AgentReply(decision, null)
    }

    /**
     * Generates optional table talk while the engine is idle. Reuses the most
     * recent decision's KV cache when available; otherwise, if [context] is
     * provided, runs a compact standalone banter prompt so opponents can still
     * chime in when the human is first to act or answering another speaker.
     */
    override suspend fun talk(context: DecisionContext?, onChatter: (String) -> Unit): String? {
        val pending = synchronized(pendingLock) { pendingTalk.also { pendingTalk = null } }
        if (!engine.isReady || !talks()) return null
        val freshPending = pending?.takeIf { p ->
            context == null || (
                p.context.handNumber == context.handNumber &&
                    p.context.street == context.street &&
                    context.history.size <= p.context.history.size + 1
                )
        }
        if (freshPending != null) {
            val talkMessages = freshPending.decisionMessages +
                ChatMessage.assistant(freshPending.decisionRaw) +
                ChatMessage.user(PokerPrompt.talkFollowUp(persona, freshPending.plan))
            val (rawSay, _) = generateTalk(
                talkMessages = talkMessages,
                logBody = "[user]\n${talkMessages.last().content.trimEnd()}",
                plan = freshPending.plan,
                avoid = freshPending.avoid,
                decisionLabel = describe(freshPending.decision),
                onChatter = onChatter,
            )
            return fresh(rawSay, freshPending.decision, freshPending.context, freshPending.avoid)?.also(onChatter)
        }
        if (context == null) return null
        // Before anyone has made a play on Hand #1, use an in-character canned greeting
        // instead of asking a small model to improvise poker banter (which can hallucinate
        // mid-hand or post-hand reactions like "What a play!" or "That was a bad hand").
        if (TalkPlan.isTableOpening(context)) {
            val intro = persona.greeting.takeIf { it.isNotBlank() && !talk.isRepeat(it, who) }
                ?: BotLines.pickFresh(TalkMoment.GREETING, random, talk)
            return intro?.also(onChatter)
        }
        val plan = TalkPlan.make(context, persona, talk, random, lastHintKind, alwaysSpeak = true)
        lastHintKind = plan.kind
        val avoid = if (plan.catchphraseOk || persona.catchphrase.isBlank()) emptyList() else listOf(persona.catchphrase)
        val talkMessages = PokerPrompt.standaloneTalk(context, persona, plan)
        val (rawSay, _) = generateTalk(
            talkMessages = talkMessages,
            logBody = talkMessages.joinToString("\n\n") { "[${it.role}]\n${it.content.trimEnd()}" },
            plan = plan,
            avoid = avoid,
            decisionLabel = "idle banter",
            onChatter = onChatter,
        )
        return fresh(rawSay, Decision.Check, context, avoid)?.also(onChatter)
    }

    /**
     * Generates optional table talk. Returns the raw line (or whatever whole
     * words streamed before a timeout/failure) and a timing summary for the
     * debug console.
     */
    private suspend fun generateTalk(
        talkMessages: List<ChatMessage>,
        logBody: String,
        plan: TalkPlan,
        avoid: List<String>,
        decisionLabel: String,
        onChatter: (String) -> Unit,
    ): Pair<String?, String> {
        val talkStart = now()
        val talkGrammar = PokerGrammar.talk()
        val talkTimeout = minOf(timeoutMs, talkTimeoutMs)
        AiLog.add(AiLogKind.PROMPT, who, { "table talk: ${plan.hint}" }) { logBody }
        AiLog.add(AiLogKind.GRAMMAR, who, { "talk grammar (${talkGrammar.lines().size} rules)" }) { talkGrammar }
        val talkReplyId = AiLog.add(AiLogKind.REPLY, who, { "streaming…" })

        var shown: String? = null
        var firstTokenAt = 0L
        var tokens = 0
        val talkRaw = try {
            engine.generate(
                messages = talkMessages,
                grammar = talkGrammar,
                maxTokens = minOf(maxTokens, talkMaxTokens),
                temperature = persona.temperature,
                seed = random.nextInt(Int.MAX_VALUE),
                timeoutMs = talkTimeout,
            ) { soFar ->
                tokens++
                if (firstTokenAt == 0L) firstTokenAt = now()
                AiLog.update(talkReplyId, body = soFar)
                val full = LlmReply.sayPrefix(soFar, Int.MAX_VALUE)
                val say = full?.let { LlmReply.sayPrefix(soFar) }
                // Whole words only until the say is closed: a cut-off word can't be judged yet. Punctuation
                // ends a word too ("Yeehaw!").
                val words = if (say.isNullOrEmpty() || sayClosed.containsMatchIn(soFar) || say.last() in wordEnds) say
                    else say.substringBeforeLast(' ', "").trimEnd(' ', ',', ';', ':', '-')
                // Held back while it could still turn out to be a line already said. The bubble shows
                // [words], which may end sooner than [say]: both are checked.
                if (!words.isNullOrEmpty() && words != shown && !talk.mightRepeat(say!!, avoid, who, PokerGrammar.SAY_MAX) &&
                    !talk.isRepeat(words, who, avoid)
                ) {
                    shown = words
                    onChatter(words)
                }
                // Stop as soon as the say closes, or if it has run past the display cap.
                !sayClosed.containsMatchIn(soFar) && (full == null || full.length <= PokerGrammar.SAY_MAX + 10)
            }
        } catch (e: TimeoutCancellationException) {
            val elapsed = now() - talkStart
            AiLog.update(talkReplyId, title = "stopped (${elapsed} ms)")
            return shown to "${elapsed} ms (stopped)"
        } catch (e: CancellationException) {
            AiLog.update(talkReplyId, title = "interrupted")
            throw e
        } catch (e: Exception) {
            val elapsed = now() - talkStart
            AiLog.update(talkReplyId, title = "failed")
            AiLog.add(AiLogKind.ERROR, who, { "table talk failed — keeping $decisionLabel" }) {
                "after $elapsed ms\n${e.message}"
            }
            return shown to "${elapsed} ms (failed)"
        }
        val talkEnd = now()
        AiLog.update(talkReplyId, title = "${talkRaw.length} chars · ${timing(talkStart, firstTokenAt, talkEnd, tokens)}", body = talkRaw)

        // A say cut off by the token limit keeps only its whole words, as the bubble showed it.
        val parsedSay = if (sayClosed.containsMatchIn(talkRaw)) LlmReply.sayPrefix(talkRaw)?.takeIf { it.isNotEmpty() } else shown
        return (parsedSay ?: shown) to timing(talkStart, firstTokenAt, talkEnd, tokens)
    }

    /**
     * [say], unless it repeats something said at the table: then a House Bot
     * line for [decision] nobody said lately, or nothing at all.
     */
    private fun fresh(say: String?, decision: Decision, context: DecisionContext, avoid: List<String>): String? {
        if (say == null) return null
        if (!talk.isRepeat(say, who, avoid)) return say
        val instead = BotLines.pickFresh(BotLines.momentFor(decision, context.legal.canCheck), random, talk)
        AiLog.add(AiLogKind.ERROR, who, { "dropped a repeat: \"$say\"" }) { instead?.let { "said instead: \"$it\"" } ?: "said nothing instead" }
        return instead
    }

    private suspend fun fallBack(
        context: DecisionContext,
        onChatter: (String) -> Unit,
        say: String?,
        why: String,
        start: Long = now(),
        avoid: List<String> = emptyList(),
        /** A quiet turn ([TalkPlan.speak] false) stays quiet, whoever ends up deciding. */
        quiet: Boolean = false,
    ): AgentReply {
        // The House Bot's own line is not streamed: the model's line may still be kept,
        // and a bubble must not flash the one that loses.
        val decided = fallback.decide(context) {}
        val reply = if (quiet) decided.copy(say = null) else decided
        AiLog.add(AiLogKind.ERROR, who, { "House Bot decides (${why.lineSequence().first().take(80)}): ${describe(reply.decision)}" }) {
            "after ${now() - start} ms\n$why"
        }
        val kept = say?.takeUnless { quiet }?.let { fresh(it, reply.decision, context, avoid) }
        val final = if (kept != null) reply.copy(say = kept) else reply
        final.say?.let(onChatter)
        return final
    }

    private fun timing(start: Long, firstTokenAt: Long, end: Long, tokens: Int): String {
        val total = end - start
        if (firstTokenAt == 0L || tokens < 2 || end <= firstTokenAt) return "$total ms"
        val rate = (tokens - 1) * 1000.0 / (end - firstTokenAt)
        return String.format(Locale.US, "%d ms (prompt %d ms) · %d tok · %.1f tok/s", total, firstTokenAt - start, tokens, rate)
    }

    private fun now(): Long = System.nanoTime() / 1_000_000

    companion object {
        /** Characters after which the last word of a streaming say is complete. */
        private const val wordEnds = ".!?,;:…)]}"

        /** A finished say field (the grammar allows no quotes inside it). */
        private val sayClosed = Regex(""""say"\s*:\s*"[^"]*"""")

        /** Matches a closed action word in a betting decision before its fixed amount is generated. */
        private val closedAction = Regex("""^\s*\{\s*"action"\s*:\s*"([a-z]+)"""")

        /**
         * Completes a fixed-amount betting decision (`fold`, `check`, `call`, `allin`)
         * as soon as the action word closes, avoiding 7-10 deterministic tokens.
         * Returns null when the JSON is already closed or the action needs an amount (`raise`).
         */
        internal fun completeFixedAction(soFar: String, fixedAmounts: Map<String, Int>): String? {
            if (fixedAmounts.isEmpty() || soFar.trimEnd().endsWith("}")) return null
            val word = closedAction.find(soFar)?.groupValues?.get(1) ?: return null
            val amount = fixedAmounts[word] ?: return null
            return """{"action": "$word", "amount": $amount}"""
        }

        /** A decision in console words: "RAISE 120", "DISCARD 1 3". */
        fun describe(d: Decision): String = when (d) {
            Decision.Fold -> "FOLD"
            Decision.Check -> "CHECK"
            Decision.Call -> "CALL"
            Decision.AllIn -> "ALL IN"
            is Decision.RaiseTo -> "RAISE ${d.total}"
            is Decision.Discard -> if (d.indices.isEmpty()) "STAND PAT" else "DISCARD " + d.indices.joinToString(" ") { "${it + 1}" }
        }
    }
}
