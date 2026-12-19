package com.bradflaugher.pokersi.game

import com.bradflaugher.pokersi.engine.AgentReply
import com.bradflaugher.pokersi.engine.BlindLevel
import com.bradflaugher.pokersi.engine.BlindSchedule
import com.bradflaugher.pokersi.engine.BotLines
import com.bradflaugher.pokersi.engine.BotStyle
import com.bradflaugher.pokersi.engine.Card
import com.bradflaugher.pokersi.engine.Decision
import com.bradflaugher.pokersi.engine.DecisionContext
import com.bradflaugher.pokersi.engine.GameVariant
import com.bradflaugher.pokersi.engine.Hand
import com.bradflaugher.pokersi.engine.HandBlur
import com.bradflaugher.pokersi.engine.HouseBot
import com.bradflaugher.pokersi.engine.Match
import com.bradflaugher.pokersi.engine.PlayerAgent
import com.bradflaugher.pokersi.engine.TableTalk
import com.bradflaugher.pokersi.engine.TalkMoment
import com.bradflaugher.pokersi.debug.AiLog
import com.bradflaugher.pokersi.debug.AiLogKind
import com.bradflaugher.pokersi.engine.isDraw
import com.bradflaugher.pokersi.engine.mustUseTwoHoleCards
import com.bradflaugher.pokersi.engine.usesShortDeck
import com.bradflaugher.pokersi.run.HandOutcome
import com.bradflaugher.pokersi.run.RunPhase
import com.bradflaugher.pokersi.run.RunState
import com.bradflaugher.pokersi.run.TableStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.random.Random

/** How fast the table plays. */
enum class GameSpeed(val factor: Double, val label: String) {
    NORMAL(1.0, "NORMAL"),
    FAST(0.4, "FAST"),
}

/** Pauses between table events so the UI can animate them (milliseconds, at [GameSpeed.NORMAL]). */
data class Pacing(
    val dealMs: Long = 700,
    val streetMs: Long = 500,
    val actionMs: Long = 350,
    /** Bots never answer faster than this, so their turn reads. */
    val thinkMinMs: Long = 450,
    val runOutMs: Long = 750,
    /** How long a finished line of table talk stays up: a base, a little more per character, a cap. 0 keeps lines until the street ends. */
    val chatterHoldMs: Long = 2500,
    val chatterPerCharMs: Long = 35,
    val chatterMaxMs: Long = 6000,
) {
    /** How long [text] stays up once it has finished streaming (at [GameSpeed.NORMAL]). */
    fun chatterHold(text: String): Long =
        if (chatterHoldMs <= 0) 0 else minOf(chatterMaxMs, chatterHoldMs + chatterPerCharMs * text.length)

    /**
     * The real time [text] stays up at [speedFactor]: the hold, scaled, but
     * never less than the bubble takes to type it out plus a moment to read
     * its end (the typewriter runs at a fixed pace, whatever the game speed).
     */
    fun chatterHoldAt(text: String, speedFactor: Double): Long {
        val hold = chatterHold(text)
        if (hold <= 0) return 0
        return maxOf((hold * speedFactor).toLong(), TYPE_MS_PER_CHAR * text.length + READ_END_MS)
    }

    /**
     * Real time to let a sit-down greeting type out and be read before the
     * first turn starts (0 in [Instant]).
     */
    fun greetingHoldAt(text: String, speedFactor: Double): Long {
        if (dealMs <= 0) return 0
        return maxOf((dealMs * speedFactor).toLong(), minOf(GREETING_MAX_MS, TYPE_MS_PER_CHAR * text.length + READ_END_MS))
    }

    companion object {
        /** No pauses at all, and table talk stays until the street ends: tests. */
        val Instant = Pacing(0, 0, 0, 0, 0, chatterHoldMs = 0)

        /** The speech bubble's typewriter pace (SpeechBubble's 40 characters a second). */
        const val TYPE_MS_PER_CHAR = 25L
        private const val READ_END_MS = 800L
        private const val GREETING_MAX_MS = 2_200L
    }
}

/** A quick game: one table, a variant, 1 to 5 opponents, a starting stack. */
data class QuickGameConfig(
    val variant: GameVariant,
    val opponents: List<OpponentProfile>,
    val startingStack: Int,
    val seed: Long,
) {
    init {
        require(opponents.size in 1..5) { "1 to 5 opponents" }
    }

    /** Fifty big blinds deep, blinds up every ten hands. */
    val bigBlind: Int get() = (startingStack / 50).coerceAtLeast(2)
    val schedule: BlindSchedule get() = BlindSchedule(BlindLevel(bigBlind / 2, bigBlind), handsPerLevel = 10, growth = 1.5)
}

/** Where a run is kept between launches. */
interface RunSaver {
    /** Saves [state] in its own slot: the daily tour never overwrites a regular one. */
    fun save(state: RunState)
    fun load(daily: Boolean = false): RunState?
    fun clear(daily: Boolean = false)

    /** Keeps the runs in memory only (tests). */
    class InMemory : RunSaver {
        var saved: RunState? = null
        var savedDaily: RunState? = null
        override fun save(state: RunState) { if (state.daily) savedDaily = state else saved = state }
        override fun load(daily: Boolean): RunState? = if (daily) savedDaily else saved
        override fun clear(daily: Boolean) { if (daily) savedDaily = null else saved = null }
    }
}

/** Why the table is paused (several can hold at once). */
enum class PauseReason {
    /** The table menu is open. */
    Menu,

    /** The app is not visible. */
    Background,
}

/**
 * Runs a poker table for the UI: deals hands from a [Match], asks each seat's
 * agent to act (the human through [act]/[confirmDiscard], opponents through
 * [OpponentBrains] with a [HouseBot] fallback), paces events for the
 * animations and publishes everything as [table] (and [run] in Run mode).
 *
 * Single-threaded: call every method from the thread of [scope] (Main in the
 * app, the test thread in tests). Only agent decisions run on [compute],
 * while the hand is not changing; table talk an agent streams from another
 * thread is posted back to [scope] before it touches any state.
 *
 * Leaving a Poker Tour table in the middle of a hand counts as folding it:
 * the chips the player has put in are lost and the hand counts as played.
 * The saved run always holds that "folded now" result while a hand is in
 * play, so killing the app mid-hand can't be used to dodge a bad hand (or
 * replay it, since a table's deals are seeded by hand number) either.
 */
class GameController(
    private val scope: CoroutineScope,
    private val brains: OpponentBrains = HouseOnlyBrains,
    private val pacing: Pacing = Pacing(),
    private val speed: StateFlow<GameSpeed> = MutableStateFlow(GameSpeed.NORMAL),
    /** SETTINGS > FAST FOLD: once the player has folded, the rest of the hand plays out at once ([outOfIt]). */
    private val fastFold: StateFlow<Boolean> = MutableStateFlow(false),
    /** SETTINGS > TABLE TALK: when off, opponents say nothing (no bubbles, no catchphrases). */
    private val tableTalk: StateFlow<Boolean> = MutableStateFlow(true),
    /** SETTINGS > HAND BLUR: words of table talk that give the speaker's hand away are blurred ([HandBlur]). */
    private val handBlur: StateFlow<Boolean> = MutableStateFlow(false),
    private val compute: CoroutineDispatcher = Dispatchers.Default,
    private val runSaver: RunSaver? = null,
    /** Plays the human seat and skips every wait (tests, attract mode). */
    private val autopilot: PlayerAgent? = null,
    private val houseBotIterations: Int = 250,
    /** Longest an opponent agent may think before its House Bot fallback decides. */
    private val agentTimeoutMs: Long = 45_000,
    /** Quick games: a busted opponent's seat is taken by a newcomer after this many hands (null: never). */
    private val replaceBustedAfterHands: Int? = 1,
    /** Lifetime stats: told about each hand the human finishes (never in autopilot). */
    private val recorder: HandRecorder? = null,
    /** Monotonic millisecond clock for decision timing and thermal cooldown (tests override). */
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    private val _table = MutableStateFlow(TableUiState())
    val table: StateFlow<TableUiState> = _table.asStateFlow()

    private val _run = MutableStateFlow<RunUiState?>(null)

    /** Run mode only. */
    val run: StateFlow<RunUiState?> = _run.asStateFlow()

    private val pauses = MutableStateFlow<Set<PauseReason>>(emptySet())

    /** True while something holds the table still (the bots wait; the human may still act). */
    val paused: StateFlow<Set<PauseReason>> = pauses.asStateFlow()

    private var job: Job? = null
    private var match: Match? = null
    private var hand: Hand? = null
    private var quick: QuickGameConfig? = null
    private var runState: RunState? = null

    /** Run mode: the hand in play has been scored into [runState]. */
    private var handScored = true

    private var profiles: List<OpponentProfile?> = emptyList()
    private var agents: List<PlayerAgent> = emptyList()
    private var fallbacks: List<HouseBot> = emptyList()

    /** What has been said at this table (by every seat); a new table starts a new one. */
    var talk = TableTalk()
        private set

    /** Quick game: seat -> the match's hand count when that opponent went broke. */
    private val bustedAt = HashMap<Int, Int>()
    private var replacements = 0

    /** Table news ("Mo has left the table") shown in the log next to the hand's history. */
    private var news: List<String> = emptyList()

    // Decorations of the hand in play.
    private val chatter = LinkedHashMap<Int, String>()
    /** Each shown line's countdown ([expireChatter]), by seat. */
    private val chatterExpiry = HashMap<Int, Job>()
    /**
     * Parent of the countdowns: not the game loop's job, so they never keep a
     * finished table "running", and they start even before that job is assigned.
     */
    private val chatterJobs = SupervisorJob(scope.coroutineContext[Job])
    private var streamingSeat: Int? = null
    private var thinkingSeat: Int? = null

    /** Bumps with every bot decision, so late table talk from an earlier one is dropped. */
    private var decisionId = 0

    private data class PendingBotTalk(
        val seat: Int,
        val hand: Hand,
        val ctx: DecisionContext,
    )

    /** Most recent bot turn eligible for background table talk while the engine is idle. */
    private var pendingBotTalk: PendingBotTalk? = null
    /** Currently running background table talk job (cancelled as soon as the next decision is needed). */
    private var talkJob: Job? = null
    /** Bumps with every background talk launch or cancel, so stale callbacks are dropped. */
    private var talkId = 0
    /** True once any opponent has spoken during the current hand. */
    private var handHadTalk = false
    /** True after a sit-down greeting on this hand until a player acts, so we don't stack extra greetings at table start. */
    private var openingGreeted = false
    /** Until this monotonic timestamp (ms), skip background idle talk so a warm phone can cool down. */
    private var talkCooldownUntilMs = 0L
    /** Number of [Hand.history] lines already mirrored to [AiLog] for the current hand. */
    private var handLogged = 0

    private var phase = TablePhase.Idle
    private var humanTurn: HumanTurn? = null
    /** The advance action picked while waiting ([togglePreAction]); cleared when it plays, is cancelled, or the street ends. */
    private var preAction: PreAction? = null
    private var preActionNote: String? = null
    /** Counts the human's decisions (by hand or advance action), so the waiting row knows it is a new one. */
    private var humanActs = 0
    private var selected: Set<Int> = emptySet()
    private var boardLimit: Int? = null
    private var celebrate = 0

    private var humanDecision: CompletableDeferred<Decision>? = null
    private var proceed: CompletableDeferred<Unit>? = null

    val isRunning: Boolean get() = job?.isActive == true

    /** Holds (or releases, with [on] false) the table for [reason]. Bots wait at their next step. */
    fun setPaused(reason: PauseReason, on: Boolean) {
        pauses.update { if (on) it + reason else it - reason }
        if (on && reason == PauseReason.Background) cancelIdleTalk()
    }

    // ---------------------------------------------------------------- quick game

    /** Sits down at a quick game table and starts dealing. */
    fun startQuick(config: QuickGameConfig) {
        stop()
        quick = config
        runState = null
        _run.value = null
        bustedAt.clear()
        replacements = 0
        news = emptyList()
        val names = listOf(PLAYER_NAME) + config.opponents.map { it.name }
        match = Match(names, List(names.size) { config.startingStack }, config.variant, config.schedule, config.seed)
        setUpAgents(listOf<OpponentProfile?>(null) + config.opponents, config.seed)
        job = scope.launch { quickLoop() }
    }

    /** Busted in a quick game: buy back in for a starting stack. */
    fun rebuy() {
        val config = quick ?: return
        val m = match ?: return
        if (phase != TablePhase.Busted) return
        m.adjustChips(0, config.startingStack)
        release()
    }

    /** After winning (or leaving) a quick table: a fresh table with the same game and opponents. */
    fun playAgain() {
        val config = quick ?: return
        startQuick(config.copy(seed = Random(config.seed).nextLong()))
    }

    private suspend fun quickLoop() {
        val m = match!!
        while (true) {
            when {
                m.chips[0] <= 0 -> {
                    phase = TablePhase.Busted
                    publish(showBanner = true)
                    if (autopilot != null) return // Autopilot can't press REBUY: the game is over.
                    awaitProceed()
                    continue
                }
                m.isOver -> {
                    phase = TablePhase.TableWon
                    publish(showBanner = true)
                    if (autopilot != null) return
                    awaitProceed()
                    return
                }
            }
            // Everyone at a fresh table sits down with a hello; later, only newcomers.
            val arrivals = seatNewcomers(m) + if (m.handsPlayed == 0) seatedOpponents(m) else emptySet()
            val h = m.startNextHand()
            playHand(h, arrivals)
            m.settle()
            noteBusts(m)
            phase = TablePhase.HandOver
            publish()
            if (m.chips[0] > 0 && !m.isOver) awaitProceed()
        }
    }

    /** Quick game: "X has left the table" for every opponent who just went broke. */
    private fun noteBusts(m: Match) {
        if (replaceBustedAfterHands == null) return
        val gone = (1 until m.chips.size).filter { m.chips[it] <= 0 && it !in bustedAt }
        gone.forEach { bustedAt[it] = m.handsPlayed }
        if (gone.isNotEmpty()) news = news + gone.map { "${m.names[it]} has left the table" }
    }

    /**
     * Quick game: seats a fresh random opponent in each seat that has been empty
     * for [replaceBustedAfterHands] hands, so a table never runs dry. Returns
     * the seats that changed hands.
     */
    /** The opponent seats with chips: who sits down at a fresh table. */
    private fun seatedOpponents(m: Match): Set<Int> = m.chips.indices.filter { it != 0 && m.chips[it] > 0 }.toSet()

    private fun seatNewcomers(m: Match): Set<Int> {
        val config = quick ?: return emptySet()
        val after = replaceBustedAfterHands ?: return emptySet()
        news = emptyList()
        val due = bustedAt.filter { (seat, at) -> m.chips[seat] <= 0 && m.handsPlayed - at >= after }.keys.sorted()
        for (seat in due) {
            bustedAt.remove(seat)
            val taken = m.names.toSet()
            var profile: OpponentProfile
            var attempt = 0
            do {
                profile = OpponentGenerator.profile(Match.mix(config.seed, 50_000 + replacements * 31 + attempt++))
            } while (profile.name in taken && attempt < 20)
            replacements++
            m.replaceSeat(seat, profile.name, config.startingStack)
            profiles = profiles.toMutableList().also { it[seat] = profile }
            val fallback = HouseBot(profile.style, Match.mix(config.seed, 1000 + seat + 7 * replacements), houseBotIterations, tableTalk = talk)
            fallbacks = fallbacks.toMutableList().also { it[seat] = fallback }
            agents = agents.toMutableList().also { it[seat] = brains.agentFor(seat, profile, fallback, talk, tableTalk::value) }
            news = news + "${profile.name} sits down"
        }
        return due.toSet()
    }

    // ---------------------------------------------------------------- run mode

    /** Opens a run (new or resumed): the table intro, the table choice or the game over screen. */
    fun startRun(state: RunState) {
        stop()
        quick = null
        runState = state
        save(state)
        match = null
        hand = null
        news = emptyList()
        phase = TablePhase.Idle
        _table.value = TableUiState(brainLabel = brains.label.value)
        val screen = when (state.phase) {
            RunPhase.TABLE -> RunScreen.Intro
            RunPhase.CHOOSE -> RunScreen.Choose
            RunPhase.GAME_OVER -> RunScreen.GameOver
        }
        _run.value = runUi(state, screen)
    }

    private fun runUi(state: RunState, screen: RunScreen) = RunUiState(
        state,
        screen,
        reward = state.lastReward,
        opponents = runProfiles(state),
        offerOpponents = offerProfiles(state),
    )

    private fun offerProfiles(state: RunState): List<List<OpponentProfile>> =
        state.offers.map { OpponentGenerator.forTable(it, state.seed).filterNotNull() }

    /** From the table intro: sit down and deal. */
    fun beginTable() {
        val state = runState ?: return
        if (state.phase != RunPhase.TABLE || isRunning) return
        val ps = runProfiles(state)
        // The table as the run would deal it, with the players' display names.
        val p = state.progress
        val m = Match(
            names = listOf(PLAYER_NAME) + ps.drop(1).map { it!!.name },
            startingChips = p.chips,
            variant = state.table.variant,
            schedule = state.table.schedule,
            seed = state.table.seed,
            button = p.button,
            handsPlayed = p.handsPlayed,
        )
        match = m
        setUpAgents(ps, state.table.seed)
        _run.update { it?.copy(screen = RunScreen.Table, opponents = ps) }
        job = scope.launch { runTableLoop() }
    }

    private fun runProfiles(state: RunState): List<OpponentProfile?> = OpponentGenerator.forRunTable(state)

    private suspend fun runTableLoop() {
        val m = match!!
        while (true) {
            val state = runState!!
            val arrivals = if (m.handsPlayed == 0) seatedOpponents(m) else emptySet()
            val h = state.startNextHand(m)
            handScored = false
            hand = h
            saveForfeit(h)
            playHand(h, arrivals)
            val status = scoreRunHand(h)

            when (status) {
                TableStatus.IN_PROGRESS -> {
                    phase = TablePhase.HandOver
                    publish()
                    awaitProceed()
                }
                TableStatus.CLEARED, TableStatus.FAILED -> {
                    phase = TablePhase.RunTableDone
                    publish()
                    awaitProceed()
                    val next = runState!!
                    _run.update {
                        it?.copy(
                            state = next,
                            reward = next.lastReward,
                            offerOpponents = offerProfiles(next),
                            screen = if (status == TableStatus.CLEARED) RunScreen.Cleared else RunScreen.GameOver,
                        )
                    }
                    return
                }
            }
        }
    }

    /** Scores the finished run hand [h] (once), saves the run and returns how the table stands. */
    private fun scoreRunHand(h: Hand): TableStatus {
        val m = match!!
        m.settle()
        val scoring = runState!!.applyHandResult(HandOutcome.from(h), m.chips, m.button)
        handScored = true
        runState = scoring.state
        save(scoring.state)
        _run.update { it?.copy(state = scoring.state) }
        return scoring.status
    }

    /**
     * The run as it stands if the player folded [h] right now: the chips they put
     * in go to the opponents still in the hand and the hand counts as played.
     */
    private fun forfeitState(h: Hand): RunState? {
        val state = runState ?: return null
        val m = match ?: return null
        if (h.isFinished) return null
        val seats = h.snapshot(0).seats
        val committed = (m.chips[0] - seats[0].chips).coerceAtLeast(0)
        val stacks = m.chips.toMutableList()
        stacks[0] -= committed
        val takers = seats.filter { it.seat != 0 && !it.folded && !it.sittingOut }.map { it.seat }
            .ifEmpty { seats.filter { it.seat != 0 && !it.sittingOut }.map { it.seat } }
        if (takers.isNotEmpty()) {
            takers.forEachIndexed { i, seat -> stacks[seat] += committed / takers.size + if (i < committed % takers.size) 1 else 0 }
        }
        return state.applyHandResult(HandOutcome.forfeit(committed, h.pot), stacks, h.button).state
    }

    /** Keeps the "folded now" result of [h] as the saved run while it is in play (see the class doc). */
    private fun saveForfeit(h: Hand) {
        if (runSaver == null || autopilot != null) return
        forfeitState(h)?.let(::save)
    }

    /** From the cleared-table screen: on to choosing the next table (via the victory screen after the final stop). */
    fun toChoose() {
        val ui = _run.value ?: return
        val firstVictory = ui.screen == RunScreen.Cleared && ui.state.victory &&
            ui.state.level == com.bradflaugher.pokersi.run.TableSpec.FINAL_LEVEL
        _run.value = ui.copy(screen = if (firstVictory) RunScreen.Victory else RunScreen.Choose)
    }

    /** Victory screen: keep going in endless mode. */
    fun continueEndless() {
        _run.update { it?.copy(screen = RunScreen.Choose) }
    }

    /** Picks table [index] from the offers: on to its intro. */
    fun chooseTable(index: Int): Boolean {
        val state = runState ?: return false
        val next = state.choose(index) ?: return false
        runState = next
        save(next)
        hand = null
        _table.value = TableUiState(brainLabel = brains.label.value)
        _run.value = runUi(next, RunScreen.Intro)
        return true
    }

    private fun save(state: RunState) {
        if (state.phase == RunPhase.GAME_OVER) runSaver?.clear(state.daily) else runSaver?.save(state)
    }

    // ---------------------------------------------------------------- human input

    /** The human's betting decision (ignored when it is not their turn). */
    fun act(decision: Decision) {
        val d = humanDecision ?: return
        if (humanTurn?.isDiscard == true && decision !is Decision.Discard) return
        cancelIdleTalk()
        humanDecision = null
        humanTurn = null
        preActionNote = null
        d.complete(decision)
    }

    /** Active interruptible wait in [playHand]/[botAct] (cancelled on early fold). */
    private var handWaitJob: Job? = null

    /**
     * Picks [choice] as the advance action to play when the turn comes round,
     * or un-picks it if it is already picked. Ignored unless the toggles are on
     * offer ([TableUiState.preAction]) and [choice] is one of them.
     *
     * Tapping FOLD while already facing a bet ([PreAction.CheckFold] with
     * `toCall > 0`, e.g. small blind preflop) folds immediately instead of
     * waiting for the opponents ahead to finish thinking; when checking is
     * free (`toCall == 0`, e.g. big blind), CHECK/FOLD stays armed and waits
     * so you can still check for free if nobody raises.
     */
    fun togglePreAction(choice: PreAction) {
        val h = hand ?: return
        val ui = preActionUi(h) ?: return
        if (choice !in ui.options) return
        if (choice == PreAction.CheckFold && ui.toCall > 0) {
            foldEarlyNow(h)
            return
        }
        preAction = if (preAction == choice) null else choice
        preActionNote = null
        publish()
    }

    /**
     * Folds seat 0 ahead of their turn (only when facing a bet) and, when fast
     * fold is on or the hand ended, cancels any in-flight opponent thinking so
     * House Bot finishes the hand at once.
     */
    private fun foldEarlyNow(h: Hand) {
        if (!h.foldEarly(0)) return
        humanActs++
        clearPreAction()
        openingGreeted = false
        if (runState != null) saveForfeit(h)
        flushHandLog(h)
        if (h.isFinished || outOfIt(h) || (thinkingSeat != null && h.toAct != thinkingSeat)) {
            interruptHandWait()
        }
        publish()
    }

    private fun interruptHandWait() {
        handWaitJob?.cancel()
        handWaitJob = null
    }

    private suspend fun <T> runInterruptible(block: suspend () -> T): T? {
        val game = currentCoroutineContext()[Job]
        val waitJob = Job(game)
        handWaitJob = waitJob
        return try {
            withContext(waitJob) { block() }
        } catch (e: CancellationException) {
            if (game?.isActive == false) throw e
            null
        } finally {
            if (handWaitJob === waitJob) handWaitJob = null
            waitJob.cancel()
        }
    }

    /**
     * What the advance-action toggles show, or null when there are none: the
     * player is to act (or folded, all in, out), the hand is over, it's a
     * discard round, or autopilot plays the seat.
     */
    private fun preActionUi(h: Hand): PreActionUi? {
        if (autopilot != null || phase != TablePhase.Playing || h.isFinished || humanTurn != null) return null
        val toAct = h.toAct ?: return null
        if (toAct == 0) return null
        val me = h.snapshot(0).seats.firstOrNull { it.seat == 0 } ?: return null
        if (me.folded || me.allIn || me.sittingOut || me.chips <= 0) return null
        val legal = h.legalActions(0)
        if (legal.discard != null) return null
        // Whether a raise will be allowed can't be known while waiting (a bet that comes round reopens it),
        // so ALL IN stays on offer; if raising is closed when the turn comes, it is cancelled, never a call.
        return PreActionUi(legal.toCall, me.chips, preAction, topBet(h), revision = humanActs)
    }

    /** After someone else acts: a CHECK or CALL picked for a bet that has since changed is cancelled. */
    private fun revalidatePreAction(h: Hand) {
        val picked = preAction ?: return
        if (h.isFinished) return
        val legal = h.legalActions(0)
        // Armed CHECK/FOLD waited to see if we could check for free; once a bet/raise
        // comes in with more opponents still ahead, fold at once so fast-fold takes over.
        if (picked == PreAction.CheckFold && legal.toCall > 0 && fastFold.value && h.toAct != 0) {
            foldEarlyNow(h)
            return
        }
        if (picked.stillValid(legal.toCall, topBet(h))) return
        preAction = null
        preActionNote = when (picked) {
            PreAction.Check -> "A BET CAME IN: CHECK CANCELLED"
            else -> "RAISED: CALL CANCELLED"
        }
        AiLog.add(AiLogKind.TABLE, TABLE, { "advance action cancelled: $picked, now ${legal.toCall} to call" })
    }

    /** The biggest bet in front of any seat this betting round. */
    private fun topBet(h: Hand): Int = h.snapshot(0).seats.maxOfOrNull { it.bet } ?: 0

    private fun clearPreAction() {
        preAction = null
        preActionNote = null
    }

    /** Draw games: HOLD / un-HOLD a card. Pineapple: pick the card to toss. */
    fun toggleSelect(index: Int) {
        val turn = humanTurn ?: return
        if (!turn.isDiscard) return
        val h = hand ?: return
        if (index !in h.holeCards(0).indices) return
        selected = if (h.variant.isDraw) {
            if (index in selected) selected - index else selected + index
        } else {
            if (index in selected) emptySet() else setOf(index)
        }
        publish()
    }

    /** Draw: discard every card not HELD. Pineapple: toss the picked card. */
    fun confirmDiscard() {
        val turn = humanTurn ?: return
        val rule = turn.legal.discard ?: return
        val h = hand ?: return
        val count = h.holeCards(0).size
        val discard = if (h.variant.isDraw) (0 until count).toSet() - selected else selected
        if (discard.size !in rule.min..rule.max) return
        act(Decision.Discard(discard))
    }

    /** NEXT HAND / REBUY / continue after a decided run table. */
    fun next() {
        if (phase == TablePhase.Busted) {
            rebuy()
            return
        }
        release()
    }

    private fun release() {
        cancelIdleTalk()
        proceed?.complete(Unit)
        proceed = null
    }

    /**
     * Stops dealing (leaving the table) and cancels any opponent still thinking
     * (an LLM generation in flight stops at its next token). In a run, a hand
     * already decided is scored; a hand still in play is folded (see the class doc).
     */
    fun stop() {
        cancelIdleTalk()
        interruptHandWait()
        pendingBotTalk = null
        job?.cancel()
        job = null
        clearChatter()
        humanDecision = null
        humanTurn = null
        clearPreAction()
        proceed = null
        thinkingSeat = null
        streamingSeat = null
        val h = hand
        if (runState != null && h != null && !handScored && match != null) {
            if (h.isFinished) {
                scoreRunHand(h)
            } else if (autopilot == null) {
                forfeitState(h)?.let { folded ->
                    runState = folded
                    save(folded)
                    _run.update { it?.copy(state = folded) }
                }
                handScored = true
            }
        }
    }

    // ---------------------------------------------------------------- the hand

    private fun setUpAgents(ps: List<OpponentProfile?>, seed: Long) {
        profiles = ps
        talk = TableTalk()
        fallbacks = ps.mapIndexed { seat, p ->
            HouseBot(p?.style ?: BotStyle.BALANCED, Match.mix(seed, 1000 + seat), houseBotIterations, tableTalk = talk)
        }
        agents = ps.mapIndexed { seat, p -> if (p == null) fallbacks[seat] else brains.agentFor(seat, p, fallbacks[seat], talk, tableTalk::value) }
        AiLog.add(AiLogKind.TABLE, TABLE, { "new table: " + ps.filterNotNull().joinToString { it.name } })
    }

    private suspend fun playHand(h: Hand, arrivals: Set<Int> = emptySet()) {
        cancelIdleTalk()
        pendingBotTalk = null
        handHadTalk = false
        openingGreeted = false
        hand = h
        clearChatter()
        streamingSeat = null
        thinkingSeat = null
        humanTurn = null
        clearPreAction()
        selected = emptySet()
        boardLimit = null
        phase = TablePhase.Playing
        // One newcomer says hello (preferring someone not immediately first to act,
        // so the greeting isn't erased mid-typewriter before the player can read it).
        // Uses an in-character sit-down greeting (never an action catchphrase like "What a play!").
        var greeting: String? = null
        if (tableTalk.value && arrivals.isNotEmpty()) {
            val candidates = arrivals.sorted().mapNotNull { seat ->
                val p = profiles.getOrNull(seat) ?: return@mapNotNull null
                val phrase = p.greeting.takeIf { it.isNotBlank() }
                    ?: BotLines.pickFresh(TalkMoment.GREETING, Random(p.avatarSeed xor h.handNumber.toLong()), talk)
                    ?: return@mapNotNull null
                Triple(seat, p.name, phrase)
            }
            val greeter = candidates.firstOrNull { it.first != h.toAct } ?: candidates.firstOrNull()
            if (greeter != null) {
                val (seat, name, phrase) = greeter
                setChatter(seat, phrase)
                talk.record(name, phrase)
                greeting = phrase
                handHadTalk = true
                openingGreeted = true
            }
        }
        AiLog.add(AiLogKind.TABLE, TABLE, { "hand ${h.handNumber}: ${h.variant.displayName}, blinds ${h.stakes.smallBlind}/${h.stakes.bigBlind}" })
        handLogged = h.history.size
        publish()
        if (greeting != null) {
            awaitUnpaused()
            val wait = pacing.greetingHoldAt(greeting, speed.value.factor)
            if (wait > 0 && !outOfIt(h) && !h.isFinished) runInterruptible { delay(wait) }
        } else {
            if (!outOfIt(h) && !h.isFinished) runInterruptible { pause(pacing.dealMs) }
        }

        var street = h.street
        var shownBoard = h.board.size
        while (true) {
            val seat = h.toAct ?: break
            if (h.street != street) {
                street = h.street
                shownBoard = h.board.size
                // Advance actions last one betting round.
                clearPreAction()
                // When bubbles expire on their own hold, let a just-finished line stay
                // readable across the street deal instead of flashing away after 350 ms.
                if (pacing.chatterHoldMs <= 0) clearChatter()
                publish()
                if (!outOfIt(h) && !h.isFinished) runInterruptible { pause(pacing.streetMs) }
            }
            if (seat == 0) humanAct(h) else {
                botAct(h, seat)
                revalidatePreAction(h)
            }
            flushHandLog(h)
            publish()
            if (!outOfIt(h) && !h.isFinished) runInterruptible { pause(pacing.actionMs) }
        }

        // All-in run-outs: turn the remaining board cards one street at a time.
        if (h.board.size > shownBoard + 1 && shownBoard < 5) {
            val steps = listOf(3, 4, 5).filter { it > shownBoard && it <= h.board.size }
            for (n in steps) {
                boardLimit = n
                publish()
                if (!outOfIt(h)) pause(pacing.runOutMs)
            }
            boardLimit = null
        }
        thinkingSeat = null
        streamingSeat = null
        if ((h.result?.collected?.get(0) ?: 0) > 0) celebrate++
        if (autopilot == null) recorder?.handFinished(h)
        phase = TablePhase.HandOver
        publish()
        // Between hands, only spend inference if we have a hot KV cache or nobody spoke yet this hand.
        if (pendingBotTalk != null || !handHadTalk) startIdleTalk(h)
    }

    private suspend fun humanAct(h: Hand) {
        val legal = h.legalActions(0)
        val snap = h.snapshot(0).seats[0]
        if (legal.discard != null) {
            selected = if (h.variant.isDraw) suggestHolds(h.holeCards(0)) else emptySet()
        }
        val auto = autopilot
        if (auto != null) {
            val reply = auto.decide(h.context(0))
            h.apply(0, reply.decision)
            return
        }
        // An advance action picked while waiting plays at once (if it still applies).
        val picked = preAction
        preAction = null
        val early = picked?.decide(legal, snap.bet + snap.chips)
        if (early != null) {
            preActionNote = null
            AiLog.add(AiLogKind.TABLE, TABLE, { "advance action: $picked -> $early" })
            openingGreeted = false
            h.apply(0, early)
            humanActs++
            selected = emptySet()
            if (runState != null) saveForfeit(h)
            return
        }
        if (picked != null && preActionNote == null) {
            preActionNote = if (picked == PreAction.AllIn) "NO RAISE LEFT: YOUR CALL" else "BET CHANGED: YOUR CALL"
        }
        val deferred = CompletableDeferred<Decision>()
        humanDecision = deferred
        humanTurn = HumanTurn(
            legal = legal,
            pot = h.pot,
            bigBlind = h.stakes.bigBlind,
            betThisRound = snap.bet,
            stack = snap.chips,
            winnable = winnablePot(h),
        )
        publish()
        startIdleTalk(h, allowFollowUp = true)
        val decision = deferred.await()
        cancelIdleTalk()
        humanTurn = null
        openingGreeted = false
        h.apply(0, decision)
        humanActs++
        selected = emptySet()
        if (runState != null) saveForfeit(h)
    }

    /** The chips a call by the human could win now ([HumanTurn.winnable]). */
    private fun winnablePot(h: Hand): Int = winnablePot(h.snapshot(0).seats.map { it.committed }, me = 0, toCall = h.legalActions(0).toCall)

    /**
     * Fast fold: the player has folded this hand (and the setting is on), so
     * how the others finish it doesn't matter to them. The rest plays out at
     * once: each opponent's House Bot decides, silently, with no pauses.
     */
    private fun outOfIt(h: Hand): Boolean =
        fastFold.value && autopilot == null && h.snapshot(0).seats.firstOrNull { it.seat == 0 }?.folded == true

    private suspend fun fastBotAct(h: Hand, seat: Int) {
        thinkingSeat = null
        streamingSeat = null
        removeChatter(seat)
        // The House Bot's equity sampling is real work: off the table's thread, like any agent.
        val ctx = h.context(seat)
        val reply = withContext(compute) { fallbacks[seat].decideNow(ctx) }
        // A pause that began while it was deciding holds the hand, as for any opponent.
        awaitUnpaused()
        if (h.isFinished || h.toAct != seat) return
        h.apply(seat, reply.decision)
    }

    private suspend fun botAct(h: Hand, seat: Int) {
        cancelIdleTalk()
        pendingBotTalk = null
        openingGreeted = false
        awaitUnpaused()
        if (h.isFinished || h.toAct != seat) return
        if (outOfIt(h)) {
            fastBotAct(h, seat)
            return
        }
        val id = ++decisionId
        thinkingSeat = seat
        removeChatter(seat)
        publish()
        val ctx = h.context(seat)
        val started = clockMs()
        // Table talk streams in on the agent's thread (the LLM's inference thread):
        // hop back to the table's thread, as a child of this wait so leaving or an
        // early fold cancels it.
        val talks = tableTalk.value
        val blur = blurFor(h, seat, ctx)
        val blurStreaming = blurFor(h, seat, ctx, streaming = true)
        val reply = runInterruptible {
            val waitCtx = currentCoroutineContext()[Job]
            val onChatter: (String) -> Unit = { text ->
                if (talks) scope.launch(waitCtx ?: Job()) { streamChatter(id, seat, blurStreaming(text)) }
            }
            val r = decideSafely(agents[seat], fallbacks[seat], ctx, onChatter)
            val elapsed = (clockMs() - started).coerceAtLeast(0L)
            if (elapsed >= SLOW_DECISION_MS) {
                talkCooldownUntilMs = clockMs() + THERMAL_COOLDOWN_MS
                AiLog.note(AiLogKind.TABLE, TABLE, "slow decision (${elapsed} ms) — pausing idle talk to cool down")
            }
            pause((pacing.thinkMinMs - elapsed).coerceAtLeast(0))
            r
        }
        if (h.isFinished || h.toAct != seat) {
            thinkingSeat = null
            streamingSeat = null
            removeChatter(seat)
            return
        }
        if (reply == null || outOfIt(h)) {
            fastBotAct(h, seat)
            return
        }
        awaitUnpaused()
        if (h.isFinished || h.toAct != seat) {
            thinkingSeat = null
            streamingSeat = null
            removeChatter(seat)
            return
        }
        if (outOfIt(h)) {
            fastBotAct(h, seat)
            return
        }
        val decision = reply.decision
        thinkingSeat = null
        streamingSeat = null
        val talksNow = tableTalk.value
        val raw = reply.say?.takeIf { talksNow }
        val say = raw?.let(blur)?.let(::tidySay)
        if (say != null && HandBlur.blurred(say)) {
            val name = ctx.seats.firstOrNull { it.seat == seat }?.name ?: "Seat $seat"
            AiLog.add(AiLogKind.TABLE, name, { "hand blur: \"$say\"" }) { "said: \"$raw\"" }
        }
        if (say != null) {
            handHadTalk = true
            setChatter(seat, say)
            // The unblurred line only for spotting repeats; prompts see what the table heard.
            talk.record(ctx.seats.firstOrNull { it.seat == seat }?.name ?: "Seat $seat", say, raw?.let(HandBlur::clean)?.let(::tidySay) ?: say)
        } else {
            // A line that streamed and was then dropped (a repeat) must not linger.
            removeChatter(seat)
            if (talksNow && !outOfIt(h) && clockMs() >= talkCooldownUntilMs) pendingBotTalk = PendingBotTalk(seat, h, ctx)
        }
        h.apply(seat, decision, say)
    }

    /**
     * Runs optional LLM table talk while the engine is idle (while the human
     * is deciding or between hands), so table talk never delays a bot's move.
     * Prefers the most recent bot who just acted (reusing its hot KV cache),
     * and falls back to any seated opponent when the human is first to act.
     * While the human keeps thinking ([allowFollowUp]), a second opponent can
     * chime in after a short beat. Preempted immediately by [cancelIdleTalk]
     * when the next decision is needed.
     */
    private fun startIdleTalk(currentHand: Hand, allowFollowUp: Boolean = false) {
        if (!tableTalk.value || autopilot != null || outOfIt(currentHand) || clockMs() < talkCooldownUntilMs) {
            pendingBotTalk = null
            return
        }
        val pending = pendingBotTalk?.takeIf { it.hand === currentHand }
        pendingBotTalk = null
        // One opponent already greeted at the start of this hand and nobody has acted yet:
        // don't pile on extra table talk before the first play.
        if (pending == null && openingGreeted) return
        val first = pending ?: pickIdleSpeaker(currentHand, excludeSeat = null) ?: return
        cancelIdleTalk()
        val id = ++talkId
        talkJob = scope.launch {
            val spoke = runOneIdleTalk(id, currentHand, first)
            if (allowFollowUp && spoke && pacing.chatterHoldMs > 0 && id == talkId && hand === currentHand && humanTurn != null && tableTalk.value) {
                pause(FOLLOW_UP_DELAY_MS)
                if (id == talkId && hand === currentHand && humanTurn != null && tableTalk.value) {
                    val second = pickIdleSpeaker(currentHand, excludeSeat = first.seat)
                    if (second != null) runOneIdleTalk(id, currentHand, second)
                }
            }
            if (id == talkId) talkJob = null
        }
    }

    /** Picks a seated opponent for idle banter (preferring live seats that didn't speak most recently). */
    private fun pickIdleSpeaker(currentHand: Hand, excludeSeat: Int?): PendingBotTalk? {
        val snap = currentHand.snapshot(0).seats
        val lastSpeaker = talk.recent(1).lastOrNull()?.speaker
        val candidates = snap.filter { it.seat != 0 && !it.sittingOut && it.seat != excludeSeat && it.seat in agents.indices }
        val pool = candidates.filter { !it.folded }.ifEmpty { candidates }
        if (pool.isEmpty()) return null
        val pick = pool.firstOrNull { it.name != lastSpeaker } ?: pool.first()
        return PendingBotTalk(pick.seat, currentHand, currentHand.context(pick.seat))
    }

    /** Runs one background [PlayerAgent.talk] call and publishes its result; returns true if a line was spoken. */
    private suspend fun runOneIdleTalk(id: Int, currentHand: Hand, speaker: PendingBotTalk): Boolean {
        val seat = speaker.seat
        val ctx = speaker.ctx
        val agent = agents.getOrNull(seat) ?: return false
        val blur = blurFor(currentHand, seat, ctx)
        val blurStreaming = blurFor(currentHand, seat, ctx, streaming = true)
        var lastStreamed: String? = null
        val onChatter: (String) -> Unit = { text ->
            if (tableTalk.value) {
                scope.launch {
                    if (id == talkId && hand === currentHand) {
                        val tidy = tidySay(blurStreaming(text)) ?: return@launch
                        lastStreamed = tidy
                        streamingSeat = seat
                        setChatter(seat, tidy, expires = false)
                        publish()
                    }
                }
            }
        }
        val raw = try {
            withContext(compute) { agent.talk(ctx, onChatter) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        if (id != talkId || hand !== currentHand) return false
        if (streamingSeat == seat) streamingSeat = null
        val say = raw?.takeIf { tableTalk.value }?.let(blur)?.let(::tidySay)
        if (say != null) {
            handHadTalk = true
            val name = ctx.seats.firstOrNull { it.seat == seat }?.name ?: "Seat $seat"
            if (HandBlur.blurred(say)) {
                AiLog.add(AiLogKind.TABLE, name, { "hand blur: \"$say\"" }) { "said: \"$raw\"" }
            }
            setChatter(seat, say)
            talk.record(name, say, raw.let(HandBlur::clean).let(::tidySay) ?: say)
            currentHand.recordChat(seat, say)
            flushHandLog(currentHand)
            publish()
            return true
        } else if (lastStreamed != null && chatter[seat] == lastStreamed) {
            // A line that streamed and was then dropped (a repeat) must not linger.
            removeChatter(seat)
        }
        publish()
        return false
    }

    /** Cancels any background table talk in flight and lets partial streamed text fade cleanly. */
    private fun cancelIdleTalk() {
        talkId++
        val active = talkJob ?: return
        talkJob = null
        val seat = streamingSeat
        if (seat != null && thinkingSeat == null) {
            streamingSeat = null
            chatter[seat]?.let { expireChatter(seat, it) }
        }
        active.cancel()
    }

    private fun flushHandLog(h: Hand) {
        if (AiLog.enabled) {
            h.history.drop(handLogged).forEach { AiLog.note(AiLogKind.TABLE, TABLE, it) }
        }
        handLogged = h.history.size
    }

    /**
     * What [seat] says in [ctx], as the table hears it: with HAND BLUR on, the
     * words that give its hand away blurred ([HandBlur]); always without a
     * model's own censor marks. A [streaming] line holds back a last word that
     * may yet become a giveaway.
     */
    private fun blurFor(h: Hand, seat: Int, ctx: DecisionContext, streaming: Boolean = false): (String) -> String {
        if (!handBlur.value) return HandBlur::clean
        // The seat's own view shows all its cards; the snapshot knows which are face up (stud).
        val mine = h.snapshot(seat).seats[seat]
        val faceUp = mine.cards.filterIndexed { k, _ -> mine.faceUp.getOrElse(k) { false } }.filterNotNull()
        return { HandBlur.blur(it, ctx.holeCards, faceUp, ctx.madeHand, streaming, ctx.board, ctx.variant.usesShortDeck, !ctx.variant.mustUseTwoHoleCards) }
    }

    /**
     * [agent]'s reply, or [fallback]'s when the agent throws, times out after
     * [agentTimeoutMs] or hangs. The hand never stalls on an opponent.
     */
    private suspend fun decideSafely(agent: PlayerAgent, fallback: HouseBot, ctx: DecisionContext, onChatter: (String) -> Unit): AgentReply =
        try {
            withTimeoutOrNull(agentTimeoutMs) {
                withContext(compute) { agent.decide(ctx, onChatter) }
            } ?: fallback.decideNow(ctx)
        } catch (e: CancellationException) {
            // Our own cancellation (leaving the table) propagates; an agent's stray one doesn't.
            currentCoroutineContext()[Job]?.let { if (!it.isActive) throw e }
            fallback.decideNow(ctx)
        } catch (_: Exception) {
            fallback.decideNow(ctx)
        }

    private fun streamChatter(id: Int, seat: Int, text: String) {
        if (id != decisionId || thinkingSeat != seat) return
        streamingSeat = seat
        setChatter(seat, tidySay(text) ?: return, expires = false)
        publish()
    }

    /**
     * Shows [text] in [seat]'s bubble, keeping the two most recent speakers'
     * lines (bubbles crowd a phone). A finished line ([expires]; not one still
     * streaming in) goes away on its own after a short hold.
     */
    private fun setChatter(seat: Int, text: String, expires: Boolean = true) {
        removeChatter(seat)
        chatter[seat] = text
        while (chatter.size > 2) removeChatter(chatter.keys.first())
        if (expires) expireChatter(seat, text)
    }

    private fun removeChatter(seat: Int) {
        chatter.remove(seat)
        chatterExpiry.remove(seat)?.cancel()
    }

    private fun clearChatter() {
        chatter.clear()
        chatterExpiry.values.forEach { it.cancel() }
        chatterExpiry.clear()
    }

    /**
     * Takes [seat]'s [text] down after its hold ([Pacing.chatterHoldAt]: scaled
     * by the game speed, but never before it has finished typing). The countdown stops while the table is paused, and a
     * newer line from the same seat replaces this one (and its countdown).
     */
    private fun expireChatter(seat: Int, text: String) {
        val hold = pacing.chatterHoldAt(text, speed.value.factor)
        if (hold <= 0) return
        chatterExpiry[seat] = scope.launch(chatterJobs) {
            var left = hold
            while (left > 0) {
                awaitUnpaused()
                val step = minOf(left, 100L)
                delay(step)
                // Only time spent unpaused counts: a pause that began mid-step keeps the step.
                if (autopilot != null || pauses.value.isEmpty()) left -= step
            }
            awaitUnpaused()
            if (chatter[seat] == text) {
                chatter.remove(seat)
                chatterExpiry.remove(seat)
                publish()
            }
        }
    }

    private fun publish(showBanner: Boolean = true) {
        val h = hand
        if (h == null) {
            _table.update { it.copy(phase = phase, brainLabel = brains.label.value) }
            return
        }
        val extras = TableExtras(
            profiles = profiles,
            chatter = chatter.toMap(),
            streamingSeat = streamingSeat,
            thinkingSeat = thinkingSeat,
            brainLabel = brains.label.value,
        )
        _table.value = TableStates.fromHand(
            h, extras, phase, humanTurn, selected, boardLimit, celebrate,
            showBanner = showBanner && phase != TablePhase.Playing,
        ).copy(preAction = preActionUi(h), preActionNote = preActionNote).let { ui ->
            // The match's stacks are the truth between hands (rebuys, newcomers).
            val m = match
            val seated = if (m != null && h.isFinished) {
                ui.copy(seats = ui.seats.map { s -> s.copy(chips = m.chips[s.seat], busted = m.chips[s.seat] <= 0 && !s.isWinner) })
            } else ui
            if (news.isEmpty()) seated
            else seated.copy(log = (seated.log + news).takeLast(4))
        }
    }

    private suspend fun awaitProceed() {
        if (autopilot != null) return
        val d = CompletableDeferred<Unit>()
        proceed = d
        d.await()
    }

    private suspend fun awaitUnpaused() {
        if (autopilot != null) return
        pauses.first { it.isEmpty() }
    }

    private suspend fun pause(ms: Long) {
        awaitUnpaused()
        val scaled = (ms * speed.value.factor).toLong()
        if (scaled > 0) delay(scaled)
    }

    companion object {
        const val PLAYER_NAME = "You"
        private const val TABLE = "TABLE"

        /** Longest speech bubble, whatever an agent says. */
        const val SAY_MAX = 120

        /** Beat before a second opponent chimes in while the human is still thinking (at NORMAL speed). */
        private const val FOLLOW_UP_DELAY_MS = 2_200L

        /** A bot decision at or above this duration pauses background idle talk so the phone can cool down. */
        internal const val SLOW_DECISION_MS = 8_000L

        /** How long background idle talk stays paused after a slow decision. */
        internal const val THERMAL_COOLDOWN_MS = 30_000L

        /** A speech line trimmed to one bubble, or null when there is nothing to say. */
        fun tidySay(text: String): String? {
            val line = text.replace(Regex("\\s+"), " ").trim()
            if (line.isEmpty()) return null
            return if (line.length <= SAY_MAX) line else line.take(SAY_MAX - 1).trimEnd() + "…"
        }

        /**
         * What a call of [toCall] by seat [me] could win, given every seat's
         * [committed] chips this hand: the others' chips only up to what [me]
         * will have in after calling, plus [me]'s own (not counting the call).
         */
        fun winnablePot(committed: List<Int>, me: Int, toCall: Int): Int {
            val cap = committed[me] + toCall
            return committed.indices.sumOf { if (it == me) committed[it] else minOf(committed[it], cap) }
        }

        /** Video poker courtesy: pre-HOLD pairs and better, else the two highest cards. */
        fun suggestHolds(cards: List<Card>): Set<Int> {
            val byRank = cards.indices.groupBy { cards[it].rank }
            val made = byRank.values.filter { it.size >= 2 }.flatten().toSet()
            if (made.isNotEmpty()) return made
            val flush = cards.indices.groupBy { cards[it].suit }.values.firstOrNull { it.size >= 4 }
            if (flush != null) return flush.toSet()
            return cards.indices.sortedByDescending { cards[it].rank.value }.take(2).toSet()
        }
    }
}
