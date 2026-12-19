package com.bradflaugher.pokersi.game

import com.bradflaugher.pokersi.engine.AgentReply
import com.bradflaugher.pokersi.engine.BotStyle
import com.bradflaugher.pokersi.engine.Decision
import com.bradflaugher.pokersi.engine.DecisionContext
import com.bradflaugher.pokersi.engine.GameVariant
import com.bradflaugher.pokersi.engine.HouseBot
import com.bradflaugher.pokersi.engine.PlayerAgent
import com.bradflaugher.pokersi.engine.HandBlur
import com.bradflaugher.pokersi.engine.TableTalk
import com.bradflaugher.pokersi.engine.isDraw
import com.bradflaugher.pokersi.run.Risk
import com.bradflaugher.pokersi.run.RunPhase
import com.bradflaugher.pokersi.run.RunState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class GameControllerTest {
    private fun TestScope.controller(
        autopilot: PlayerAgent? = null,
        saver: RunSaver? = null,
        brains: OpponentBrains = HouseOnlyBrains,
        replaceAfter: Int? = 1,
        pacing: Pacing = Pacing.Instant,
        recorder: HandRecorder? = null,
        fastFold: Boolean = false,
        tableTalk: Boolean = true,
        handBlur: Boolean = false,
        clockMs: () -> Long = { System.nanoTime() / 1_000_000 },
    ) = GameController(
        scope = backgroundScope,
        brains = brains,
        pacing = pacing,
        speed = MutableStateFlow(GameSpeed.NORMAL),
        fastFold = MutableStateFlow(fastFold),
        tableTalk = MutableStateFlow(tableTalk),
        handBlur = MutableStateFlow(handBlur),
        compute = Dispatchers.Unconfined,
        runSaver = saver,
        autopilot = autopilot,
        houseBotIterations = 40,
        agentTimeoutMs = 5_000,
        replaceBustedAfterHands = replaceAfter,
        recorder = recorder,
        clockMs = clockMs,
    )

    private fun agentOf(block: suspend (DecisionContext, (String) -> Unit) -> AgentReply) = object : PlayerAgent {
        override suspend fun decide(context: DecisionContext, onChatter: (String) -> Unit): AgentReply = block(context, onChatter)
    }

    /** Every opponent seat played by [agent]. */
    private fun brainsOf(agent: (seat: Int, fallback: PlayerAgent) -> PlayerAgent) = object : OpponentBrains {
        override val label = MutableStateFlow("TEST")
        override fun agentFor(seat: Int, opponent: OpponentProfile, fallback: PlayerAgent, talk: TableTalk, talks: () -> Boolean) = agent(seat, fallback)
    }

    /** Plays the human seat by checking or calling (holding the suggested cards, tossing the first) until [done]. */
    private fun TestScope.drive(c: GameController, steps: Int = 2000, done: () -> Boolean) {
        var guard = 0
        while (!done() && guard++ < steps) {
            runCurrent()
            val state = c.table.value
            val turn = state.humanTurn
            when {
                turn != null && turn.isDiscard -> {
                    if (!state.variant.isDraw && state.selected.isEmpty()) c.toggleSelect(0)
                    c.confirmDiscard()
                }
                turn != null -> c.act(if (turn.legal.canCheck) Decision.Check else Decision.Call)
                state.phase == TablePhase.HandOver || state.phase == TablePhase.Busted -> c.next()
            }
        }
    }

    private fun config(variant: GameVariant = GameVariant.TEXAS_HOLDEM, opponents: Int = 2, seed: Long = 7L) =
        QuickGameConfig(variant, OpponentGenerator.table(seed, opponents), startingStack = 1000, seed = seed)

    @Test
    fun everyFinishedHandIsRecordedOnce() = runTest {
        val hands = mutableListOf<com.bradflaugher.pokersi.engine.Hand>()
        val c = controller(recorder = { hands += it })
        c.startQuick(config(opponents = 2, seed = 5L))
        drive(c) { c.table.value.handNumber >= 4 && c.table.value.phase == TablePhase.HandOver }
        c.stop()
        assertTrue("hands recorded", hands.size >= 4)
        assertTrue("only finished hands", hands.all { it.isFinished })
        assertEquals("each hand once", hands.size, hands.map { it.handNumber }.toSet().size)
        val stats = hands.mapNotNull { HandRecord.from(it) }.fold(LifetimeStats()) { s, r -> s.withHand(r) }
        assertEquals(hands.size, stats.handsPlayed)
        assertEquals(GameVariant.TEXAS_HOLDEM, stats.favoriteGame)
    }

    @Test
    fun autopilotHandsAreNotRecorded() = runTest {
        var recorded = 0
        val c = controller(autopilot = HouseBot(BotStyle.BALANCED, seed = 2, iterations = 30, talk = false), recorder = { recorded++ })
        c.startQuick(config(opponents = 1, seed = 9L))
        runCurrent()
        assertTrue(c.table.value.handNumber > 0)
        assertEquals(0, recorded)
        c.stop()
    }

    @Test
    fun humanInputDrivesTheHand() = runTest {
        val c = controller()
        c.startQuick(config(opponents = 1, seed = 3L))
        var guard = 0
        // Play a few hands by always checking or calling.
        while (c.table.value.handNumber < 3 && guard++ < 500) {
            runCurrent()
            val state = c.table.value
            val turn = state.humanTurn
            when {
                turn != null && turn.isDiscard -> c.confirmDiscard()
                turn != null -> {
                    assertEquals(0, state.seats.first { it.isToAct }.seat)
                    assertNotNull(state.human)
                    c.act(if (turn.legal.canCheck) Decision.Check else Decision.Call)
                }
                state.phase == TablePhase.HandOver -> {
                    assertNotNull("a finished hand has a banner", state.banner)
                    c.next()
                }
                state.phase == TablePhase.Busted -> c.next()
            }
        }
        assertTrue("reached hand 3", c.table.value.handNumber >= 3)
        c.stop()
    }

    @Test
    fun actIsIgnoredWhenItIsNotTheHumansTurn() = runTest {
        val c = controller()
        c.startQuick(config(opponents = 1, seed = 11L))
        runCurrent()
        val before = c.table.value
        if (before.humanTurn == null) {
            c.act(Decision.Fold)
            runCurrent()
            assertFalse(c.table.value.seats[0].folded)
        }
        c.stop()
    }

    @Test
    fun drawGameHoldsAndDraws() = runTest {
        val c = controller()
        c.startQuick(config(variant = GameVariant.FIVE_CARD_DRAW, opponents = 1, seed = 5L))
        var sawDraw = false
        var guard = 0
        while (!sawDraw && guard++ < 400) {
            runCurrent()
            val state = c.table.value
            val turn = state.humanTurn
            when {
                turn != null && turn.isDiscard -> {
                    // Hold the first two cards only: draw three.
                    state.selected.forEach { c.toggleSelect(it) }
                    c.toggleSelect(0)
                    c.toggleSelect(1)
                    assertEquals(setOf(0, 1), c.table.value.selected)
                    c.confirmDiscard()
                    runCurrent()
                    assertEquals(5, c.table.value.human!!.cards.size)
                    sawDraw = true
                }
                turn != null -> c.act(if (turn.legal.canCheck) Decision.Check else Decision.Call)
                state.phase == TablePhase.HandOver || state.phase == TablePhase.Busted -> c.next()
            }
        }
        assertTrue(sawDraw)
        c.stop()
    }

    @Test
    fun quickGameWithHouseBotsRunsToTheEnd() = runTest {
        val c = controller(autopilot = HouseBot(BotStyle.MANIAC, seed = 1, iterations = 40, talk = false), replaceAfter = null)
        c.startQuick(config(opponents = 3, seed = 21L))
        runCurrent()
        val end = c.table.value
        assertTrue("game over: ${end.phase}", end.phase == TablePhase.TableWon || end.phase == TablePhase.Busted)
        assertFalse(c.isRunning)
        val withChips = end.seats.count { it.chips > 0 }
        if (end.phase == TablePhase.TableWon) assertEquals(1, withChips)
        assertEquals(4 * 1000, end.seats.sumOf { it.chips })
    }

    @Test
    fun everyVariantPlaysAHand() = runTest {
        GameVariant.entries.forEach { variant ->
            val c = controller(autopilot = HouseBot(BotStyle.BALANCED, seed = 2, iterations = 30, talk = false))
            c.startQuick(config(variant = variant, opponents = 2, seed = 99L))
            runCurrent()
            assertTrue("$variant dealt hands", c.table.value.handNumber > 1)
        }
    }

    @Test
    fun dailyTourKeepsItsOwnSaveSlot() = runTest {
        val saver = RunSaver.InMemory()
        val regular = RunState.new(7)
        saver.save(regular)
        val c = controller(saver = saver)
        c.startRun(RunState.daily(java.time.LocalDate.of(2026, 10, 11)))
        assertEquals("the regular tour is untouched", regular, saver.saved)
        assertNotNull(saver.savedDaily)
        assertTrue(saver.load(daily = true)!!.daily)
    }

    @Test
    fun runTableLeadsToTheTableChoiceAndOn() = runTest {
        val saver = RunSaver.InMemory()
        // A shark on autopilot until a table is cleared (or the run ends).
        var seed = 1L
        var cleared = false
        while (!cleared && seed < 30) {
            val c = controller(autopilot = HouseBot(BotStyle.SHARK, seed = seed, iterations = 60, talk = false), saver = saver)
            c.startRun(RunState.new(seed))
            assertEquals(RunScreen.Intro, c.run.value!!.screen)
            assertNotNull(saver.saved)
            c.beginTable()
            runCurrent()
            val ui = c.run.value!!
            if (ui.screen == RunScreen.Cleared) {
                cleared = true
                assertEquals(RunPhase.CHOOSE, ui.state.phase)
                assertNotNull(ui.reward)
                c.toChoose()
                val choosing = c.run.value!!
                assertEquals(RunScreen.Choose, choosing.screen)
                assertEquals(2, choosing.state.offers.size)
                assertEquals(2, choosing.offerOpponents.size)
                assertEquals(choosing.state.offers[1].opponents.size, choosing.offerOpponents[1].size)
                assertTrue(!c.chooseTable(2))
                assertTrue(c.chooseTable(1))
                val next = c.run.value!!
                assertEquals(RunScreen.Intro, next.screen)
                assertEquals(RunPhase.TABLE, next.state.phase)
                assertEquals(2, next.state.level)
                assertEquals(Risk.HIGH, next.state.table.risk)
                // Every opponent at the table is one of the table's own, by name.
                assertEquals(next.state.table.opponents.map { it.name }, next.opponents.drop(1).map { it!!.name })
                assertEquals(next.state, saver.saved)
            } else {
                assertEquals(RunScreen.GameOver, ui.screen)
                assertNull("a lost run is not kept", saver.saved)
            }
            seed++
        }
        assertTrue("some seed clears the first table", cleared)
    }

    @Test
    fun suggestedHoldsKeepPairs() {
        val cards = com.bradflaugher.pokersi.engine.Card.parseList("Ks 7d Kh 2c 9s")
        assertEquals(setOf(0, 2), GameController.suggestHolds(cards))
        val nothing = com.bradflaugher.pokersi.engine.Card.parseList("As 7d Kh 2c 9s")
        assertEquals(setOf(0, 2), GameController.suggestHolds(nothing))
    }

    @Test
    fun generatorIsDeterministicAndDistinct() {
        val a = OpponentGenerator.table(42L, 5)
        assertEquals(a, OpponentGenerator.table(42L, 5))
        assertEquals(5, a.map { it.name }.toSet().size)
    }

    // ---------------------------------------------------------------- misbehaving agents

    @Test
    fun hungAgentTimesOutToTheHouseBotAndIsCancelled() = runTest {
        var cancelled = 0
        val hung = agentOf { _, _ ->
            try {
                awaitCancellation()
            } finally {
                cancelled++
            }
        }
        val c = controller(brains = brainsOf { _, _ -> hung })
        c.startQuick(config(opponents = 2, seed = 4L))
        drive(c) { advanceTimeBy(1_000); c.table.value.handNumber >= 3 }
        assertTrue("the table kept dealing: hand ${c.table.value.handNumber}", c.table.value.handNumber >= 3)
        assertTrue("every timed-out decision was cancelled", cancelled > 0)
        c.stop()
    }

    @Test
    fun throwingAgentFallsBack() = runTest {
        val broken = agentOf { _, _ -> error("model on fire") }
        val c = controller(brains = brainsOf { _, _ -> broken })
        c.startQuick(config(opponents = 3, seed = 6L))
        drive(c) { c.table.value.handNumber >= 3 }
        assertTrue(c.table.value.handNumber >= 3)
        c.stop()
    }

    @Test
    fun tableTalkIsSharedBySeatsRecordedAndNewForEachTable() = runTest {
        val memories = mutableListOf<TableTalk>()
        var n = 0
        val brains = object : OpponentBrains {
            override val label = MutableStateFlow("TEST")
            override fun agentFor(seat: Int, opponent: OpponentProfile, fallback: PlayerAgent, talk: TableTalk, talks: () -> Boolean): PlayerAgent {
                memories += talk
                return agentOf { ctx, _ -> AgentReply(if (ctx.legal.canCheck) Decision.Check else Decision.Call, "line ${n++}") }
            }
        }
        val c = controller(brains = brains)
        c.startQuick(config(opponents = 3, seed = 4L))
        drive(c) { c.table.value.handNumber >= 2 }
        assertEquals(3, memories.size)
        assertTrue("one memory per table", memories.all { it === memories[0] })
        assertTrue("the controller holds it", c.talk === memories[0])
        val said = memories[0].recent(100)
        assertTrue(said.isNotEmpty())
        assertTrue("with the speakers' names", said.all { line -> c.table.value.opponents.any { it.name == line.speaker } })
        // One opponent sits down with their greeting, then the agents talk.
        val hellos = c.table.value.opponents.mapNotNull { it.profile?.greeting?.takeIf(String::isNotBlank) }.toSet()
        assertTrue("first line is one opponent's greeting", said.first().text in hellos)
        assertEquals("line 0", said[1].text)

        c.playAgain()
        runCurrent()
        assertEquals(6, memories.size)
        assertTrue("a new table, a new memory", memories[3] !== memories[0] && memories.drop(3).all { it === memories[3] })
        c.stop()
    }

    private val talkyPacing = Pacing.Instant.copy(chatterHoldMs = 1_000, chatterPerCharMs = 0, chatterMaxMs = 1_000)

    /** A table whose opponents always say something, with a 1s hold on every line (or longer, while a line types out). */
    private fun TestScope.talkyTable(): GameController {
        val brains = brainsOf { _, _ -> agentOf { ctx, _ -> AgentReply(if (ctx.legal.canCheck) Decision.Check else Decision.Call, "hi") } }
        val c = controller(brains = brains, pacing = talkyPacing)
        c.startQuick(config(opponents = 2, seed = 4L))
        var guard = 0
        while (c.table.value.humanTurn == null && guard++ < 100) runCurrent()
        return c
    }

    private fun GameController.talking() = table.value.opponents.filter { !it.chatter.isNullOrEmpty() }.map { it.seat }

    /** The longest hold among the lines showing now. */
    private fun GameController.longestHold() = table.value.opponents.mapNotNull { it.chatter }.maxOf { talkyPacing.chatterHoldAt(it, 1.0) }

    @Test
    fun aFastHoldNeverCutsALineOffBeforeItHasTypedOut() {
        val p = Pacing()
        val long = "x".repeat(120)
        assertTrue("fast speed shortens short lines", p.chatterHoldAt("hi", GameSpeed.FAST.factor) < p.chatterHoldAt("hi", GameSpeed.NORMAL.factor))
        assertTrue("but a long one stays until it has typed out", p.chatterHoldAt(long, GameSpeed.FAST.factor) > Pacing.TYPE_MS_PER_CHAR * long.length)
        assertEquals(0, Pacing.Instant.chatterHoldAt(long, 1.0))
    }

    /** Plays the human seat by folding whenever it can, until [done]. */
    private fun TestScope.foldEverything(c: GameController, done: () -> Boolean) {
        var guard = 0
        while (!done() && guard++ < 2000) {
            runCurrent()
            val state = c.table.value
            val turn = state.humanTurn
            when {
                turn != null && turn.isDiscard -> c.confirmDiscard()
                turn != null -> c.act(if (turn.legal.canFold && !turn.legal.canCheck) Decision.Fold else Decision.Check)
                state.phase == TablePhase.HandOver || state.phase == TablePhase.Busted -> c.next()
            }
        }
    }

    private fun countingBrains(calls: MutableList<Int>) = brainsOf { seat, _ ->
        agentOf { ctx, _ -> calls += ctx.handNumber; AgentReply(if (ctx.legal.canCheck) Decision.Check else Decision.Call, null) }
    }

    @Test
    fun fastFoldFinishesTheHandWithoutTheModelOnceYouFold() = runTest {
        val calls = mutableListOf<Int>()
        val c = controller(brains = countingBrains(calls), fastFold = true)
        c.startQuick(config(opponents = 3, seed = 4L))
        foldEverything(c) { c.table.value.handNumber >= 4 }
        val slow = mutableListOf<Int>()
        val d = controller(brains = countingBrains(slow), fastFold = false)
        d.startQuick(config(opponents = 3, seed = 4L))
        foldEverything(d) { d.table.value.handNumber >= 4 }
        assertTrue("the model still plays before you fold: ${calls.size}", calls.isNotEmpty())
        assertTrue("but far less once you've folded: ${calls.size} vs ${slow.size}", calls.size < slow.size)
        c.stop(); d.stop()
    }

    @Test
    fun tableTalkExpiresAfterAShortHold() = runTest {
        val c = talkyTable()
        assertNotNull("waiting for the human", c.table.value.humanTurn)
        assertTrue("someone is talking", c.talking().isNotEmpty())
        val hold = c.longestHold()
        advanceTimeBy(hold - 100); runCurrent()
        assertTrue("still up before the hold ends", c.talking().isNotEmpty())
        advanceTimeBy(300); runCurrent()
        assertEquals("gone after it", emptyList<Int>(), c.talking())
        c.stop()
    }

    @Test
    fun aPauseThatStartsMidTickStillFreezesTheLastStretch() = runTest {
        val c = talkyTable()
        // Follow the line that runs out first: pause 50ms before it would.
        val (seat, hold) = c.table.value.opponents.filter { !it.chatter.isNullOrEmpty() }
            .map { it.seat to talkyPacing.chatterHoldAt(it.chatter!!, 1.0) }.minBy { it.second }
        advanceTimeBy(hold - 50); runCurrent()
        c.setPaused(PauseReason.Menu, true)
        advanceTimeBy(5_000); runCurrent()
        assertTrue("never expires behind the pause menu", seat in c.talking())
        c.setPaused(PauseReason.Menu, false)
        advanceTimeBy(300); runCurrent()
        assertFalse("then it goes", seat in c.talking())
        c.stop()
    }

    @Test
    fun tableTalkHoldsWhileThePauseMenuIsOpen() = runTest {
        val c = talkyTable()
        val speaking = c.talking()
        assertTrue(speaking.isNotEmpty())
        val hold = c.longestHold()
        advanceTimeBy(500); runCurrent()
        c.setPaused(PauseReason.Menu, true)
        advanceTimeBy(5_000); runCurrent()
        assertEquals("frozen while paused", speaking, c.talking())
        c.setPaused(PauseReason.Menu, false)
        advanceTimeBy(hold - 500 + 200); runCurrent()
        assertEquals("then the rest of the hold runs out", emptyList<Int>(), c.talking())
        c.stop()
    }

    @Test
    fun oneOpponentAtANewTableSaysTheirGreeting() = runTest {
        val c = controller()
        c.startQuick(config(opponents = 3, seed = 9L))
        runCurrent()
        val opponents = c.table.value.opponents
        assertEquals(1, c.table.value.handNumber)
        val phrases = opponents.mapNotNull { s -> s.profile?.greeting?.takeIf(String::isNotBlank)?.let { s.name to it } }
        assertTrue(phrases.isNotEmpty())
        val said = c.talk.recent(100).map { it.speaker to it.text }
        val greetings = said.filter { it in phrases }
        assertEquals("only one opponent greets at a fresh table: $said", 1, greetings.size)
        c.stop()

        // A tour table too, on its first hand only.
        val t = controller()
        t.startRun(RunState.new(5))
        t.beginTable()
        runCurrent()
        val tourSaid = t.talk.recent(100).map { it.speaker to it.text }
        val tourPhrases = t.table.value.opponents.mapNotNull { s -> s.profile?.greeting?.takeIf(String::isNotBlank)?.let { s.name to it } }
        val tourGreetings = tourSaid.filter { it in tourPhrases }
        assertEquals("only one tour opponent greets at a fresh table: $tourSaid", 1, tourGreetings.size)
        t.stop()
    }

    @Test
    fun aLineDroppedAfterStreamingLeavesNoBubble() = runTest {
        val streamer = agentOf { ctx, onChatter ->
            onChatter("Saddle up")
            AgentReply(if (ctx.legal.canCheck) Decision.Check else Decision.Call, null)
        }
        val c = controller(brains = brainsOf { _, _ -> streamer })
        c.startQuick(config(opponents = 2, seed = 3L))
        drive(c) { c.table.value.handNumber >= 3 }
        // Whenever the human is asked to act, no opponent's dropped line lingers.
        assertTrue(c.table.value.seats.none { it.chatter == "Saddle up" })
        c.stop()
    }

    @Test
    fun withTableTalkOffNobodySpeaks() = runTest {
        val asked = mutableListOf<Boolean>()
        val chatty = brainsOf { _, _ -> agentOf { ctx, onChatter ->
            onChatter("Yeehaw, I got pocket aces")
            AgentReply(if (ctx.legal.canCheck) Decision.Check else Decision.Call, "Yeehaw, I got pocket aces")
        } }
        val brains = object : OpponentBrains by chatty {
            override fun agentFor(seat: Int, opponent: OpponentProfile, fallback: PlayerAgent, talk: TableTalk, talks: () -> Boolean): PlayerAgent {
                asked += talks()
                return chatty.agentFor(seat, opponent, fallback, talk, talks)
            }
        }
        val c = controller(brains = brains, pacing = talkyPacing, tableTalk = false)
        c.startQuick(config(opponents = 3, seed = 5L))
        drive(c) {
            assertTrue("a bubble showed: ${c.table.value.seats.mapNotNull { it.chatter }}", c.table.value.seats.all { it.chatter.isNullOrEmpty() })
            c.table.value.handNumber >= 3
        }
        assertTrue("agents are told talk is off: $asked", asked.isNotEmpty() && asked.none { it })
        c.stop()
    }

    @Test
    fun handBlurHidesWhatGivesAHandAwayFromTheBubbleAndTheTable() = runTest {
        val leaks = mutableMapOf<Int, String>()
        val memories = mutableListOf<TableTalk>()
        val blabby = object : OpponentBrains {
            override val label = MutableStateFlow("TEST")
            override fun agentFor(seat: Int, opponent: OpponentProfile, fallback: PlayerAgent, talk: TableTalk, talks: () -> Boolean): PlayerAgent {
                memories += talk
                return agentOf { ctx, onChatter ->
                    val card = ctx.holeCards.first()
                    val line = "Howdy, I hold the ${card.rank.label.lowercase()} of ${card.suit.label}"
                    leaks[ctx.seat] = line
                    onChatter(line)
                    AgentReply(if (ctx.legal.canCheck) Decision.Check else Decision.Call, line)
                }
            }
        }
        val c = controller(brains = blabby, pacing = talkyPacing, handBlur = true)
        c.startQuick(config(opponents = 2, seed = 9L))
        var seen = 0
        drive(c) {
            c.table.value.seats.forEach { seat ->
                // Catchphrases when someone sits down are not ours.
                val said = seat.chatter?.takeIf { it.startsWith("Howdy") } ?: return@forEach
                assertTrue("a leak showed: $said", said.startsWith("Howdy, I hold the ") && HandBlur.blurred(said) && " of " !in said.removePrefix("Howdy, I hold the "))
                seen++
            }
            c.table.value.handNumber >= 3
        }
        assertTrue("someone spoke", seen > 0 && leaks.isNotEmpty())
        val heard = memories.flatMap { it.recent(40) }.map { it.text }
        assertTrue("the table remembers only the blurred lines: $heard", heard.isNotEmpty() && heard.filter { it.startsWith("Howdy") }.all(HandBlur::blurred))
        c.stop()
    }

    @Test
    fun garbageDecisionsAreCoercedInEveryVariant() = runTest {
        val garbage = listOf(Decision.RaiseTo(-5), Decision.RaiseTo(Int.MAX_VALUE), Decision.Discard(setOf(-1, 42)), Decision.Check, Decision.Fold, Decision.AllIn)
        GameVariant.entries.forEach { variant ->
            var n = 0
            val silly = agentOf { _, _ -> AgentReply(garbage[n++ % garbage.size], "x".repeat(500)) }
            val c = controller(brains = brainsOf { _, _ -> silly })
            c.startQuick(config(variant = variant, opponents = 2, seed = 12L))
            var longest = 0
            drive(c) {
                longest = maxOf(longest, (c.table.value.seats.maxOfOrNull { it.chatter?.length ?: 0 } ?: 0))
                c.table.value.handNumber >= 3 || c.table.value.phase == TablePhase.TableWon
            }
            assertTrue("$variant kept dealing: ${c.table.value.phase} #${c.table.value.handNumber}", c.table.value.handNumber >= 3 || c.table.value.phase == TablePhase.TableWon)
            assertTrue("$variant: a bubble holds at most ${GameController.SAY_MAX} chars, saw $longest", longest in 1..GameController.SAY_MAX)
            c.stop()
        }
    }

    @Test
    fun humanInputWorksInEveryVariant() = runTest {
        GameVariant.entries.forEach { variant ->
            val c = controller()
            c.startQuick(config(variant = variant, opponents = 2, seed = 31L))
            drive(c) { c.table.value.handNumber >= 4 }
            assertTrue("$variant: human-driven hands", c.table.value.handNumber >= 4)
            c.stop()
        }
    }

    @Test
    fun tableTalkFromAnotherThreadIsSafe() = runTest {
        val chatty = agentOf { ctx, onChatter ->
            // Like the LLM: table talk arrives on the inference thread.
            val t = Thread { onChatter("thinking about it...") }
            t.start()
            t.join()
            AgentReply(if (ctx.legal.canCheck) Decision.Check else Decision.Call, "done")
        }
        val c = controller(brains = brainsOf { _, _ -> chatty })
        c.startQuick(config(opponents = 2, seed = 8L))
        drive(c) { c.table.value.handNumber >= 3 }
        assertTrue(c.table.value.handNumber >= 3)
        c.stop()
    }

    // ---------------------------------------------------------------- pause, leave, cancel

    @Test
    fun pauseFreezesTheBots() = runTest {
        var decisions = 0
        val counting = agentOf { ctx, _ -> decisions++; AgentReply(if (ctx.legal.canCheck) Decision.Check else Decision.Call) }
        val c = controller(brains = brainsOf { _, _ -> counting })
        c.setPaused(PauseReason.Menu, true)
        c.startQuick(config(opponents = 3, seed = 9L))
        advanceTimeBy(10_000)
        runCurrent()
        assertEquals("no bot acts while paused", 0, decisions)
        assertEquals(TablePhase.Playing, c.table.value.phase)
        c.setPaused(PauseReason.Background, true)
        c.setPaused(PauseReason.Menu, false)
        runCurrent()
        assertEquals("still held by the other reason", 0, decisions)
        c.setPaused(PauseReason.Background, false)
        drive(c) { decisions > 0 }
        assertTrue(decisions > 0)
        c.stop()
    }

    @Test
    fun stoppingCancelsAThinkingOpponent() = runTest {
        var cancelled = false
        val slow = agentOf { _, _ ->
            try {
                awaitCancellation()
            } finally {
                cancelled = true
            }
        }
        val c = controller(brains = brainsOf { _, _ -> slow })
        c.startQuick(config(opponents = 2, seed = 10L))
        drive(c) { c.table.value.seats.any { it.thinking } }
        assertTrue(c.table.value.seats.any { it.thinking })
        c.stop()
        runCurrent()
        assertTrue("leaving the table cancels the decision in flight", cancelled)
        assertFalse(c.isRunning)
    }

    @Test
    fun leavingATourTableMidHandFoldsIt() = runTest {
        val saver = RunSaver.InMemory()
        val start = RunState.new(77)
        val c = controller(saver = saver)
        c.startRun(start)
        c.beginTable()
        drive(c) { c.table.value.humanTurn != null }
        val table = c.table.value
        assertNotNull(table.humanTurn)
        assertEquals(1, table.handNumber)
        // While the hand is in play the save already holds it as folded (process death can't dodge it).
        val committed = start.progress.chips[0] - table.human!!.chips
        val during = saver.saved!!
        assertEquals(1, during.progress.handsPlayed)
        assertEquals(start.progress.chips[0] - committed, during.progress.chips[0])

        c.stop()
        val saved = saver.saved!!
        assertEquals(1, saved.progress.handsPlayed)
        assertEquals(start.progress.chips[0] - committed, saved.progress.chips[0])
        assertEquals("chips are conserved", start.progress.chips.sum(), saved.progress.chips.sum())
        assertEquals(saved, c.run.value!!.state)

        // Resuming deals the next hand, not the same one again.
        c.startRun(saved)
        c.beginTable()
        runCurrent()
        assertEquals(2, c.table.value.handNumber)
        c.stop()
    }

    @Test
    fun leavingAfterFoldingKeepsTheTableConsistent() = runTest {
        val saver = RunSaver.InMemory()
        val start = RunState.new(78)
        // Slow run-outs so we can leave while the result is still animating.
        val c = controller(saver = saver, pacing = Pacing.Instant.copy(runOutMs = 10_000, actionMs = 10_000))
        c.startRun(start)
        c.beginTable()
        // Fold at once: the hand is decided, then we leave during the pause after our action.
        drive(c) { c.table.value.humanTurn != null }
        c.act(Decision.Fold)
        runCurrent()
        c.stop()
        val saved = saver.saved!!
        assertEquals(1, saved.progress.handsPlayed)
        assertEquals(start.progress.chips.sum(), saved.progress.chips.sum())
    }

    // ---------------------------------------------------------------- quick game newcomers

    @Test
    fun bustedOpponentsAreReplacedByNewcomers() = runTest {
        val shover = agentOf { ctx, _ -> AgentReply(if (ctx.legal.discard != null) Decision.Discard(emptySet()) else Decision.AllIn) }
        val folder = agentOf { ctx, _ -> AgentReply(if (ctx.legal.canCheck) Decision.Check else Decision.Fold) }
        val c = controller(brains = brainsOf { seat, _ -> if (seat == 1) shover else folder })
        val cfg = config(opponents = 2, seed = 13L)
        c.startQuick(cfg)
        val firstName = cfg.opponents[0].name
        var left = false
        drive(c, steps = 5000) {
            val log = c.table.value.log
            if (log.any { it == "$firstName has left the table" }) left = true
            left && log.any { it.endsWith("sits down") }
        }
        assertTrue("the busted opponent left", left)
        val seat1 = c.table.value.seats[1]
        assertNotEquals(firstName, seat1.name)
        assertEquals(seat1.name, seat1.profile!!.name)
        assertTrue("the newcomer has chips", seat1.chips > 0)
        assertTrue(c.isRunning)
        c.stop()
    }

    // ---------------------------------------------------------------- advance actions

    /** Opponents that think until the test answers: each decision waits on a deferred in [gate]. */
    private fun gatedBrains(gate: MutableList<CompletableDeferred<Decision>>) = brainsOf { _, _ ->
        agentOf { _, _ ->
            val d = CompletableDeferred<Decision>()
            gate += d
            AgentReply(d.await())
        }
    }

    /** Heads-up: checks/calls until an opponent is thinking and the advance-action toggles are up (preflop, nothing to call). */
    private fun TestScope.untilWaiting(c: GameController, gate: List<CompletableDeferred<Decision>>) {
        var guard = 0
        while (guard++ < 50) {
            runCurrent()
            val state = c.table.value
            val turn = state.humanTurn
            if (turn != null) c.act(if (turn.legal.canCheck) Decision.Check else Decision.Call)
            else if (state.preAction != null && gate.lastOrNull()?.isActive == true) return
        }
        error("never waited on an opponent")
    }

    private fun TestScope.waitingTable(): Pair<GameController, MutableList<CompletableDeferred<Decision>>> {
        val gate = mutableListOf<CompletableDeferred<Decision>>()
        val c = controller(brains = gatedBrains(gate))
        c.startQuick(config(opponents = 1, seed = 21L))
        untilWaiting(c, gate)
        return c to gate
    }

    private fun GameController.calledAtLeast(min: Int) = table.value.log.any { line ->
        Regex("^You call (\\d+)").find(line)?.groupValues?.get(1)?.toInt()?.let { it >= min } == true
    }

    @Test
    fun advanceActionsAreOfferedOnlyWhileWaiting() = runTest {
        val (c, _) = waitingTable()
        val pre = c.table.value.preAction
        assertNotNull(pre)
        assertEquals(0, pre!!.toCall)
        assertEquals(listOf(PreAction.CheckFold, PreAction.Check, PreAction.CallAny, PreAction.AllIn), pre.options)
        assertNull(pre.selected)
        c.togglePreAction(PreAction.CallAny)
        assertEquals(PreAction.CallAny, c.table.value.preAction?.selected)
        c.togglePreAction(PreAction.CallAny)
        assertNull("tapping the lit one clears it", c.table.value.preAction?.selected)
        // Not on offer: ignored.
        c.togglePreAction(PreAction.Call(40))
        assertNull(c.table.value.preAction?.selected)
        c.stop()
    }

    @Test
    fun callAnyCallsARaiseWithoutAsking() = runTest {
        val (c, gate) = waitingTable()
        c.togglePreAction(PreAction.CallAny)
        gate.last().complete(Decision.RaiseTo(200))
        runCurrent()
        val state = c.table.value
        assertFalse("you were never asked about the raise", state.humanTurn != null && state.street == "Preflop")
        assertFalse(state.human!!.folded)
        assertTrue("you called the raise: ${state.log}", c.calledAtLeast(100))
        c.stop()
    }

    @Test
    fun aBetCancelsAPickedCheck() = runTest {
        val (c, gate) = waitingTable()
        c.togglePreAction(PreAction.Check)
        gate.last().complete(Decision.RaiseTo(200))
        runCurrent()
        val state = c.table.value
        assertNotNull("you decide yourself", state.humanTurn)
        assertEquals("A BET CAME IN: CHECK CANCELLED", state.preActionNote)
        assertNull(state.preAction)
        c.act(Decision.Call)
        runCurrent()
        assertNull("the note goes once you act", c.table.value.preActionNote)
        c.stop()
    }

    @Test
    fun checkFoldChecksForFreeAndFoldsToABet() = runTest {
        val (c, gate) = waitingTable()
        c.togglePreAction(PreAction.CheckFold)
        gate.last().complete(Decision.Check)
        runCurrent()
        assertFalse("never folds for free", c.table.value.human!!.folded)
        // A new street clears the pick: tick it again, and this time the opponent bets.
        untilWaiting(c, gate)
        assertNull(c.table.value.preAction?.selected)
        c.togglePreAction(PreAction.CheckFold)
        gate.last().complete(Decision.RaiseTo(300))
        runCurrent()
        assertTrue("folded to the bet", c.table.value.human!!.folded)
        c.stop()
    }

    @Test
    fun tappingFoldWhileFacingABetFoldsImmediatelyAndHandsToHouseBot() = runTest {
        val gate = mutableListOf<CompletableDeferred<Decision>>()
        var started = 0
        var cancelled = 0
        val brains = brainsOf { _, _ ->
            agentOf { _, _ ->
                started++
                val d = CompletableDeferred<Decision>()
                gate += d
                try {
                    AgentReply(d.await())
                } catch (e: kotlinx.coroutines.CancellationException) {
                    cancelled++
                    throw e
                }
            }
        }
        val c = controller(brains = brains, fastFold = true)
        // 4-handed: advance until the human is waiting AND facing a bet (e.g. small blind preflop).
        c.startQuick(config(opponents = 3, seed = 21L))
        var guard = 0
        while (guard++ < 100) {
            runCurrent()
            val state = c.table.value
            val pre = state.preAction
            if (pre != null && pre.toCall > 0 && gate.lastOrNull()?.isActive == true) break
            when {
                state.humanTurn != null -> c.act(if (state.humanTurn.legal.canCheck) Decision.Check else Decision.Call)
                state.phase == TablePhase.HandOver -> c.next()
                gate.lastOrNull()?.isActive == true -> gate.last().complete(Decision.Call)
            }
        }
        val pre = c.table.value.preAction
        assertNotNull("waiting while facing a bet", pre)
        assertTrue("facing a bet (button shows FOLD)", pre!!.toCall > 0)
        val startedBeforeFold = started

        // Tapping FOLD folds right away, cancels the thinking LLM, and House Bot finishes the hand.
        c.togglePreAction(PreAction.CheckFold)
        assertTrue("folded immediately", c.table.value.human!!.folded)
        runCurrent()
        assertEquals("in-flight LLM decision cancelled immediately", 1, cancelled)
        assertEquals("no additional LLM calls after folding", startedBeforeFold, started)
        assertEquals("House Bot finished the hand immediately", TablePhase.HandOver, c.table.value.phase)
        c.stop()
    }

    @Test
    fun tappingCheckFoldWhenFreeWaitsForLlmAndChecksIfNoBet() = runTest {
        val gate = mutableListOf<CompletableDeferred<Decision>>()
        var cancelled = 0
        val brains = brainsOf { _, _ ->
            agentOf { _, _ ->
                val d = CompletableDeferred<Decision>()
                gate += d
                try {
                    AgentReply(d.await())
                } catch (e: kotlinx.coroutines.CancellationException) {
                    cancelled++
                    throw e
                }
            }
        }
        val c = controller(brains = brains, fastFold = true)
        c.startQuick(config(opponents = 3, seed = 21L))
        // Advance until the human is waiting with nothing to call (e.g. big blind preflop or checked to post-flop).
        var guard = 0
        while (guard++ < 200) {
            runCurrent()
            val state = c.table.value
            val pre = state.preAction
            if (pre != null && pre.toCall == 0 && gate.lastOrNull()?.isActive == true) break
            when {
                state.humanTurn != null -> c.act(if (state.humanTurn.legal.canCheck) Decision.Check else Decision.Call)
                state.phase == TablePhase.HandOver -> c.next()
                gate.lastOrNull()?.isActive == true -> gate.last().complete(Decision.Call)
            }
        }
        val pre = c.table.value.preAction
        assertNotNull("waiting with free check", pre)
        assertEquals("nothing to call (button shows CHECK/FOLD)", 0, pre!!.toCall)
        val streetBefore = c.table.value.street

        // Tapping CHECK/FOLD does NOT fold immediately — it waits for the LLM bots to think.
        c.togglePreAction(PreAction.CheckFold)
        runCurrent()
        assertFalse("not folded while waiting for free check", c.table.value.human!!.folded)
        assertEquals("CHECK/FOLD toggle stays armed", PreAction.CheckFold, c.table.value.preAction?.selected)
        assertEquals("in-flight LLM NOT cancelled", 0, cancelled)

        // Bots limp/check around without raising -> human checks for free and sees the next street.
        var steps = 0
        while (c.table.value.street == streetBefore && c.table.value.phase == TablePhase.Playing && steps++ < 20) {
            gate.lastOrNull()?.takeIf { it.isActive }?.complete(Decision.Call)
            runCurrent()
        }
        assertFalse("played for free instead of folding", c.table.value.human!!.folded)
        assertNotEquals("advanced past $streetBefore", streetBefore, c.table.value.street)
        c.stop()
    }

    @Test
    fun armedCheckFoldFoldsAndFastFoldsOnceABetComesIn() = runTest {
        val gate = mutableListOf<CompletableDeferred<Decision>>()
        var started = 0
        val brains = brainsOf { _, _ ->
            agentOf { _, _ ->
                started++
                val d = CompletableDeferred<Decision>()
                gate += d
                AgentReply(d.await())
            }
        }
        val c = controller(brains = brains, fastFold = true)
        c.startQuick(config(opponents = 3, seed = 21L))
        // Find a spot where human is waiting with toCall == 0 and at least 2 bots act before them (e.g. BB preflop).
        var guard = 0
        while (guard++ < 200) {
            runCurrent()
            val state = c.table.value
            val pre = state.preAction
            // Human is BB preflop (bet == bigBlind, toCall == 0) while UTG (seat 1) is thinking,
            // so seats 2 and 3 still have to act after UTG.
            if (pre != null && pre.toCall == 0 && state.human?.bet == state.blinds.bigBlind &&
                state.street == "Pre-flop" && state.seats.firstOrNull { it.thinking }?.seat == 1 &&
                gate.lastOrNull()?.isActive == true
            ) break
            when {
                state.humanTurn != null -> c.act(if (state.humanTurn.legal.canCheck) Decision.Check else Decision.Call)
                state.phase == TablePhase.HandOver -> c.next()
                gate.lastOrNull()?.isActive == true -> gate.last().complete(Decision.Call)
            }
        }
        val pre = c.table.value.preAction
        assertNotNull("human is BB waiting preflop", pre)
        assertEquals(0, pre!!.toCall)

        // Arm CHECK/FOLD: waits for UTG LLM to think.
        c.togglePreAction(PreAction.CheckFold)
        runCurrent()
        assertFalse("waits for UTG LLM", c.table.value.human!!.folded)
        val startedWhenUtgThinking = started

        // UTG raises: now BB cannot check for free, so BB folds immediately and House Bot finishes the hand.
        gate.last().complete(Decision.RaiseTo(60))
        runCurrent()
        assertTrue("folded once the raise landed", c.table.value.human!!.folded)
        assertEquals("remaining bots played by House Bot, not LLM", startedWhenUtgThinking, started)
        assertEquals("hand finished immediately via fast fold", TablePhase.HandOver, c.table.value.phase)
        c.stop()
    }

    @Test
    fun earlyFoldWithFastFoldOffFoldsImmediatelyAndLetsBotsFinish() = runTest {
        val gate = mutableListOf<CompletableDeferred<Decision>>()
        var started = 0
        val brains = brainsOf { _, _ ->
            agentOf { _, _ ->
                started++
                val d = CompletableDeferred<Decision>()
                gate += d
                AgentReply(d.await())
            }
        }
        val c = controller(brains = brains, fastFold = false)
        c.startQuick(config(opponents = 3, seed = 21L))
        var guard = 0
        while (guard++ < 100) {
            runCurrent()
            val state = c.table.value
            val pre = state.preAction
            if (pre != null && pre.toCall > 0 && gate.lastOrNull()?.isActive == true) break
            when {
                state.humanTurn != null -> c.act(if (state.humanTurn.legal.canCheck) Decision.Check else Decision.Call)
                state.phase == TablePhase.HandOver -> c.next()
                gate.lastOrNull()?.isActive == true -> gate.last().complete(Decision.Call)
            }
        }
        val pre = c.table.value.preAction
        assertNotNull(pre)
        assertTrue(pre!!.toCall > 0)
        val startedBeforeFold = started

        c.togglePreAction(PreAction.CheckFold)
        runCurrent()
        assertTrue("human folded immediately even with fastFold off", c.table.value.human!!.folded)
        assertEquals("bots continue playing out with fastFold off", TablePhase.Playing, c.table.value.phase)

        // Bots finish the hand normally via their LLM agents.
        var steps = 0
        while (c.table.value.phase == TablePhase.Playing && steps++ < 60) {
            gate.lastOrNull()?.takeIf { it.isActive }?.complete(Decision.Call)
            runCurrent()
        }
        assertTrue("bots kept using their agents after early fold when fastFold is off", started > startedBeforeFold)
        assertEquals(TablePhase.HandOver, c.table.value.phase)
        c.stop()
    }

    @Test
    fun earlyFoldInTourRunPreservesChipConservationAndSavesForfeit() = runTest {
        val gate = mutableListOf<CompletableDeferred<Decision>>()
        val saver = RunSaver.InMemory()
        val base = RunState.new(91)
        val table = com.bradflaugher.pokersi.run.TableSpec.generate(91L, 4, com.bradflaugher.pokersi.run.Risk.HIGH, base.bankroll)
            .copy(variant = GameVariant.TEXAS_HOLDEM)
        val start = base.copy(
            table = table,
            progress = com.bradflaugher.pokersi.run.TableProgress(List(table.opponents.size + 1) { base.bankroll }, handsPlayed = 0),
        )
        val c = controller(brains = gatedBrains(gate), saver = saver, fastFold = true)
        c.startRun(start)
        c.beginTable()
        var guard = 0
        while (guard++ < 150) {
            runCurrent()
            val state = c.table.value
            val pre = state.preAction
            if (pre != null && pre.toCall > 0 && gate.lastOrNull()?.isActive == true) break
            when {
                state.humanTurn != null -> c.act(if (state.humanTurn.legal.canCheck) Decision.Check else Decision.Call)
                state.phase == TablePhase.HandOver -> c.next()
                gate.lastOrNull()?.isActive == true -> gate.last().complete(Decision.Call)
            }
        }
        val beforeTotal = start.progress.chips.sum()
        val pre = c.table.value.preAction
        assertNotNull("reached waiting state facing a bet in tour mode", pre)
        assertTrue(pre!!.toCall > 0)

        c.togglePreAction(PreAction.CheckFold)
        runCurrent()
        assertTrue("folded immediately in tour mode", c.table.value.human!!.folded)
        assertEquals("hand finished immediately via fast fold", TablePhase.HandOver, c.table.value.phase)
        val saved = saver.saved!!
        assertEquals("tour chips conserved after early fold", beforeTotal, saved.progress.chips.sum())
        c.stop()
    }

    @Test
    fun earlyFoldDuringGreetingHoldCancelsGreetingAndFastFolds() = runTest {
        val slowGreeting = Pacing(dealMs = 700, streetMs = 500, actionMs = 350, thinkMinMs = 450, runOutMs = 750, chatterHoldMs = 2500)
        var botCalls = 0
        val brains = brainsOf { _, _ ->
            agentOf { ctx, _ ->
                botCalls++
                AgentReply(if (ctx.legal.canCheck) Decision.Check else Decision.Call)
            }
        }
        // Seed 21L with 3 opponents starts with human NOT first to act and facing the big blind.
        val c = controller(brains = brains, pacing = slowGreeting, fastFold = true)
        c.startQuick(config(opponents = 3, seed = 21L))
        runCurrent()
        val pre = c.table.value.preAction
        assertNotNull("pre-action bar is already visible during opening greeting hold", pre)
        assertTrue("facing a bet during greeting hold", pre!!.toCall > 0)

        // Tap FOLD right during the greeting hold (before any bot even starts thinking).
        c.togglePreAction(PreAction.CheckFold)
        runCurrent()
        assertTrue("folded immediately during greeting hold", c.table.value.human!!.folded)
        assertEquals("hand finished immediately without waiting out greeting hold", TablePhase.HandOver, c.table.value.phase)
        assertEquals("no LLM calls made", 0, botCalls)
        c.stop()
    }

    @Test
    fun allInShoves() = runTest {
        val (c, gate) = waitingTable()
        c.togglePreAction(PreAction.AllIn)
        gate.last().complete(Decision.RaiseTo(200))
        runCurrent()
        val me = c.table.value.human!!
        assertTrue("all in: $me", me.allIn)
        c.stop()
    }

    @Test
    fun idleTableTalkStreamsWhileHumanThinksWithoutBlockingDecision() = runTest {
        val talkGate = CompletableDeferred<String?>()
        var talkStarted = false
        val agent = object : PlayerAgent {
            override suspend fun decide(context: DecisionContext, onChatter: (String) -> Unit): AgentReply =
                AgentReply(if (context.legal.canCheck) Decision.Check else Decision.Call, null)

            override suspend fun talk(context: DecisionContext?, onChatter: (String) -> Unit): String? {
                talkStarted = true
                onChatter("Nice chips")
                return talkGate.await()
            }
        }
        val c = controller(brains = brainsOf { _, _ -> agent })
        c.startQuick(config(opponents = 1, seed = 7L))
        // Advance until a bot has acted and it is the human's turn.
        var guard = 0
        while (guard++ < 20) {
            runCurrent()
            if (talkStarted && c.table.value.humanTurn != null) break
            c.table.value.humanTurn?.let { c.act(if (it.legal.canCheck) Decision.Check else Decision.Call) }
        }
        assertTrue("idle talk started while human thinks", talkStarted)
        assertNotNull("human turn is live before talk finishes", c.table.value.humanTurn)
        assertEquals("streamed bubble shows while waiting", "Nice chips", c.table.value.opponents.first().chatter)
        talkGate.complete("Nice chips, partner!")
        runCurrent()
        assertEquals("Nice chips, partner!", c.table.value.opponents.first().chatter)
        assertTrue("recorded in TableTalk", c.talk.recent(5).any { it.text == "Nice chips, partner!" })
        c.stop()
    }

    @Test
    fun humanActionCancelsInFlightIdleTalkImmediately() = runTest {
        var talkStarted = false
        var talkCancelled = false
        val agent = object : PlayerAgent {
            override suspend fun decide(context: DecisionContext, onChatter: (String) -> Unit): AgentReply =
                AgentReply(if (context.legal.canCheck) Decision.Check else Decision.Call, null)

            override suspend fun talk(context: DecisionContext?, onChatter: (String) -> Unit): String? {
                talkStarted = true
                try {
                    awaitCancellation()
                } finally {
                    talkCancelled = true
                }
            }
        }
        val c = controller(brains = brainsOf { _, _ -> agent })
        c.startQuick(config(opponents = 1, seed = 7L))
        var guard = 0
        while (guard++ < 20) {
            runCurrent()
            if (talkStarted && c.table.value.humanTurn != null) break
            c.table.value.humanTurn?.let { c.act(if (it.legal.canCheck) Decision.Check else Decision.Call) }
        }
        assertTrue("idle talk started", talkStarted)
        assertFalse("not cancelled yet", talkCancelled)
        val turn = c.table.value.humanTurn!!
        c.act(if (turn.legal.canCheck) Decision.Check else Decision.Call)
        runCurrent()
        assertTrue("human action cancelled in-flight talk", talkCancelled)
        c.stop()
    }

    @Test
    fun backgroundPauseCancelsInFlightIdleTalkImmediately() = runTest {
        var talkStarted = false
        var talkCancelled = false
        val agent = object : PlayerAgent {
            override suspend fun decide(context: DecisionContext, onChatter: (String) -> Unit): AgentReply =
                AgentReply(if (context.legal.canCheck) Decision.Check else Decision.Call, null)

            override suspend fun talk(context: DecisionContext?, onChatter: (String) -> Unit): String? {
                talkStarted = true
                try {
                    awaitCancellation()
                } finally {
                    talkCancelled = true
                }
            }
        }
        val c = controller(brains = brainsOf { _, _ -> agent })
        c.startQuick(config(opponents = 1, seed = 7L))
        var guard = 0
        while (guard++ < 20) {
            runCurrent()
            if (talkStarted && c.table.value.humanTurn != null) break
            c.table.value.humanTurn?.let { c.act(if (it.legal.canCheck) Decision.Check else Decision.Call) }
        }
        assertTrue("idle talk started", talkStarted)
        assertFalse("not cancelled yet", talkCancelled)
        c.setPaused(PauseReason.Background, true)
        runCurrent()
        assertTrue("background pause cancelled in-flight talk", talkCancelled)
        c.stop()
    }

    @Test
    fun botToBotTurnsNeverInvokeTalkBetweenBots() = runTest {
        val talkSeats = mutableListOf<Int>()
        val decideSeats = mutableListOf<Int>()
        val c = controller(brains = brainsOf { seat, _ ->
            object : PlayerAgent {
                override suspend fun decide(context: DecisionContext, onChatter: (String) -> Unit): AgentReply {
                    decideSeats += seat
                    return AgentReply(if (context.legal.canCheck) Decision.Check else Decision.Call, null)
                }

                override suspend fun talk(context: DecisionContext?, onChatter: (String) -> Unit): String? {
                    talkSeats += seat
                    return "Hello from seat $seat"
                }
            }
        })
        c.startQuick(config(opponents = 3, seed = 11L))
        // Play until at least 2 bots act consecutively before a human turn or hand over.
        drive(c) { c.table.value.handNumber >= 2 && c.table.value.phase == TablePhase.HandOver }
        // In every hand with 3 bots, bots act more times than idle talk runs (never between two bots).
        assertTrue("many bot decisions ran: ${decideSeats.size}", decideSeats.size >= 4)
        assertTrue("talk ran only on idle windows (${talkSeats.size} < ${decideSeats.size})", talkSeats.size < decideSeats.size)
        c.stop()
    }

    @Test
    fun idleTableTalkFiresEvenWhenHumanActsFirstInHand() = runTest {
        var botDecisions = 0
        val talkSeats = mutableListOf<Int>()
        val c = controller(brains = brainsOf { seat, _ ->
            object : PlayerAgent {
                override suspend fun decide(context: DecisionContext, onChatter: (String) -> Unit): AgentReply {
                    botDecisions++
                    return AgentReply(if (context.legal.canCheck) Decision.Check else Decision.Call, null)
                }

                override suspend fun talk(context: DecisionContext?, onChatter: (String) -> Unit): String? {
                    talkSeats += seat
                    return "Waiting on you!"
                }
            }
        })
        // Heads-up: seat 0 (button/SB) acts FIRST pre-flop on Hand #1.
        // Only the single sit-down greeting shows before the first play — no stacked chatter flood.
        c.startQuick(config(opponents = 1, seed = 7L))
        runCurrent()
        assertNotNull("human is first to act on Hand #1", c.table.value.humanTurn)
        assertEquals("no bot has decided yet", 0, botDecisions)
        assertEquals("no extra idle talk stacked on top of sit-down greeting", emptyList<Int>(), talkSeats)
        assertEquals("only the single sit-down greeting recorded", 1, c.talk.recent(10).size)

        // Advance to a later hand where the human again acts first (button rotates every 2 hands in heads-up).
        var guard = 0
        while (guard++ < 40) {
            val state = c.table.value
            if (state.handNumber >= 3 && state.humanTurn != null) break
            when {
                state.humanTurn != null -> c.act(if (state.humanTurn.legal.canFold && !state.humanTurn.legal.canCheck) Decision.Fold else Decision.Check)
                state.phase == TablePhase.HandOver -> c.next()
            }
            runCurrent()
        }
        assertTrue("reached Hand #3+ with human acting first", c.table.value.handNumber >= 3 && c.table.value.humanTurn != null)
        assertTrue("opponent talked while human thinks when acting first", talkSeats.isNotEmpty())
        assertEquals("Waiting on you!", c.table.value.opponents.first().chatter)
        c.stop()
    }

    @Test
    fun secondOpponentChimesInWhileHumanKeepsThinking() = runTest {
        val talkSeats = mutableListOf<Int>()
        val c = controller(
            pacing = Pacing(dealMs = 0, streetMs = 0, actionMs = 0, thinkMinMs = 0, runOutMs = 0, chatterHoldMs = 4_000),
            brains = brainsOf { seat, _ ->
                object : PlayerAgent {
                    override suspend fun decide(context: DecisionContext, onChatter: (String) -> Unit): AgentReply =
                        AgentReply(if (context.legal.canCheck) Decision.Check else Decision.Call, null)

                    override suspend fun talk(context: DecisionContext?, onChatter: (String) -> Unit): String? {
                        talkSeats += seat
                        return "Line from seat $seat"
                    }
                }
            },
        )
        c.startQuick(config(opponents = 2, seed = 7L))
        runCurrent()
        // Play the opening human action on Hand #1 so we are past the single sit-down greeting.
        val openingTurn = c.table.value.humanTurn
        if (openingTurn != null) {
            c.act(if (openingTurn.legal.canCheck) Decision.Check else Decision.Call)
            runCurrent()
        }
        // Wait for the next human turn (e.g. flop) after bots have acted.
        var guard = 0
        while (c.table.value.humanTurn == null && guard++ < 50) {
            if (c.table.value.phase == TablePhase.HandOver) c.next()
            advanceTimeBy(100)
            runCurrent()
        }
        assertNotNull("human turn active", c.table.value.humanTurn)
        assertEquals("first opponent spoke right away", 1, talkSeats.size)
        // Human keeps thinking past the 2.2 s follow-up beat: a second distinct opponent chimes in.
        advanceTimeBy(2_500)
        runCurrent()
        assertEquals("second opponent chimed in", 2, talkSeats.size)
        assertNotEquals("two different speakers", talkSeats[0], talkSeats[1])
        // No third speaker spam even if human thinks much longer.
        advanceTimeBy(10_000)
        runCurrent()
        assertEquals("capped at two speakers per human turn", 2, talkSeats.size)
        c.stop()
    }

    @Test
    fun slowDecisionPausesIdleTalkUntilThermalCooldownElapses() = runTest {
        var fakeClock = 1_000L
        var slowNext = true
        var botDecisions = 0
        var talkCalls = 0
        val c = controller(
            clockMs = { fakeClock },
            brains = brainsOf { _, _ ->
                object : PlayerAgent {
                    override suspend fun decide(context: DecisionContext, onChatter: (String) -> Unit): AgentReply {
                        botDecisions++
                        if (slowNext) {
                            fakeClock += GameController.SLOW_DECISION_MS + 500
                            slowNext = false
                        } else {
                            fakeClock += 300
                        }
                        return AgentReply(if (context.legal.canCheck) Decision.Check else Decision.Call, null)
                    }

                    override suspend fun talk(context: DecisionContext?, onChatter: (String) -> Unit): String? {
                        talkCalls++
                        return "Chatter #$talkCalls"
                    }
                }
            },
        )
        // 3 opponents (4-handed): UTG (seat 3) acts before the human (seat 0), triggering the slow decision.
        c.startQuick(config(opponents = 3, seed = 7L))
        runCurrent()
        var guard = 0
        while (c.table.value.humanTurn == null && guard++ < 20) {
            runCurrent()
        }
        assertTrue("at least one bot decided before human turn", botDecisions > 0)
        assertNotNull("human turn reached", c.table.value.humanTurn)
        assertEquals("idle talk skipped during thermal cooldown", 0, talkCalls)

        // Advance past the thermal cooldown and play on: idle talk resumes.
        fakeClock += GameController.THERMAL_COOLDOWN_MS + 1_000
        drive(c) { talkCalls > 0 || c.table.value.handNumber >= 3 }
        assertTrue("idle talk resumed after cooldown", talkCalls > 0)
        c.stop()
    }
}

class SecondPersonTest {
    @org.junit.Test
    fun youGetsSecondPersonVerbs() {
        org.junit.Assert.assertEquals("You call 105", secondPerson("You calls 105"))
        org.junit.Assert.assertEquals("You raise to 300 and are all-in", secondPerson("You raises to 300 and is all-in"))
        org.junit.Assert.assertEquals("Mo calls 105", secondPerson("Mo calls 105"))
        org.junit.Assert.assertEquals("Youngblood calls 5", secondPerson("Youngblood calls 5"))
    }

}
