package com.bradflaugher.pokersi.ui

import android.app.Application
import android.content.Context
import androidx.compose.runtime.mutableStateListOf
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.bradflaugher.pokersi.AppServices
import com.bradflaugher.pokersi.debug.AiLog
import com.bradflaugher.pokersi.engine.GameVariant
import com.bradflaugher.pokersi.game.DailyRecord
import com.bradflaugher.pokersi.game.GameController
import com.bradflaugher.pokersi.game.Guide
import com.bradflaugher.pokersi.game.Pacing
import com.bradflaugher.pokersi.game.PrefsRunSaver
import com.bradflaugher.pokersi.game.QuickGameSetup
import com.bradflaugher.pokersi.game.Settings
import com.bradflaugher.pokersi.game.Stats
import com.bradflaugher.pokersi.llm.ModelStore
import com.bradflaugher.pokersi.run.RunPhase
import com.bradflaugher.pokersi.run.RunState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.LocalDate
import kotlin.random.Random

/** The app's screens. */
enum class Screen { Title, Picker, Table, Run, Models, HowTo, Settings, Stats }

/** Holds settings, the saved run, the game picker and the one [GameController]. */
class PokerViewModel(app: Application) : AndroidViewModel(app) {
    private val prefs = app.getSharedPreferences("pokersi", Context.MODE_PRIVATE)
    val settings = Settings(prefs)
    val runSaver = PrefsRunSaver(prefs)
    val daily = DailyRecord(prefs)
    val stats = Stats(prefs)
    val brains = AppServices.brains(app)
    val controller = GameController(viewModelScope, brains, Pacing(), settings.speed, settings.fastFold, settings.tableTalk, settings.handBlur, runSaver = runSaver, recorder = stats)


    /** The first-run tour and the one-time table hints. */
    val guide = Guide(prefs)

    private val _console = MutableStateFlow(false)

    /** The debug console is dropped down (only ever while SETTINGS > DEBUG CONSOLE is on). */
    val console: StateFlow<Boolean> = _console.asStateFlow()

    private val _booted = MutableStateFlow(false)

    /** True once the brief cold-start cabinet boot screen has finished (survives rotation). */
    val booted: StateFlow<Boolean> = _booted.asStateFlow()

    /** The back stack; the last entry is showing. */
    val backStack = mutableStateListOf(Screen.Title)

    private val _picker = MutableStateFlow(QuickGameSetup(seed = Random.nextLong()))
    val picker: StateFlow<QuickGameSetup> = _picker.asStateFlow()

    init {
        // Before an old download job can finish: drop leftovers of models replaced in the catalog.
        // Runs on IO so WorkManager startup never blocks the main thread on cold launch.
        viewModelScope.launch(Dispatchers.IO) { ModelStore.retireLeftovers(app) }
        // The console records nothing unless it is switched on (and forgets everything when switched off).
        viewModelScope.launch {
            settings.debugConsole.collect { on ->
                AiLog.enabled = on
                if (!on) _console.value = false
            }
        }
        // Today's daily tour: played, finished, best result (for the title screen).
        viewModelScope.launch {
            controller.run.collect { ui ->
                ui?.state?.let {
                    daily.update(it)
                    stats.runChanged(it)
                }
            }
        }
    }

    // ---------------------------------------------------------------- debug console

    /** Opens or closes the console ("~"); a no-op while the setting is off. */
    fun toggleConsole() {
        _console.value = !_console.value && settings.debugConsole.value
    }

    fun closeConsole() {
        _console.value = false
    }

    // ---------------------------------------------------------------- tour

    /** SETTINGS > REPLAY TOUR: back to the title screen, the tour up, every table hint fresh. */
    fun showTips() {
        toTitle()
        guide.replay()
    }

    /** HOW TO > TAKE THE TOUR: the tour over the screen you are on. */
    fun openTour() = guide.openTour()

    fun dismissTips() = guide.closeTour()

    /** Marks the cold-start boot screen done for this process/ViewModel lifetime. */
    fun finishBoot() {
        _booted.value = true
    }

    /** Screenshot and test launches start without the tour, boot screen or table hints, and still see them next launch. */
    fun skipTips() {
        _booted.value = true
        guide.skipForLaunch()
    }

    fun go(screen: Screen) {
        if (screen == Screen.Title) daily.refresh()
        backStack += screen
    }

    /** Pops one screen; false at the title (let the system handle Back). */
    fun back(): Boolean {
        if (backStack.size <= 1) return false
        val leaving = backStack.removeAt(backStack.lastIndex)
        if (leaving == Screen.Table || leaving == Screen.Run) controller.stop()
        return true
    }

    fun toTitle() {
        controller.stop()
        daily.refresh()
        backStack.clear()
        backStack += Screen.Title
    }

    // ---------------------------------------------------------------- quick game

    fun setVariant(v: GameVariant) = _picker.update { it.copy(variant = v) }
    fun setOpponents(n: Int) = _picker.update { it.copy(opponentCount = n.coerceIn(1, 5)) }
    fun setStack(n: Int) = _picker.update { it.copy(stack = n) }
    fun shuffleOpponents() = _picker.update { it.copy(seed = Random.nextLong()) }

    fun deal() {
        controller.startQuick(_picker.value.config().copy(seed = Random.nextLong()))
        go(Screen.Table)
    }

    fun newQuickTable() = controller.playAgain()

    // ---------------------------------------------------------------- run

    fun newRun() = openRun(RunState.new(Random.nextLong()), started = true)

    /** Today's daily tour: picks up a saved one in progress instead of dealing it again. */
    fun dailyRun() {
        val today = LocalDate.now()
        val saved = runSaver.load(daily = true)
        if (saved != null && saved.seed == RunState.dailySeed(today) && saved.phase != RunPhase.GAME_OVER) {
            openRun(saved)
        } else {
            openRun(RunState.daily(today), started = true)
        }
    }

    fun continueRun() {
        val saved = runSaver.load() ?: return newRun()
        openRun(saved)
    }

    private fun openRun(state: RunState, started: Boolean = false) {
        if (started) stats.tourStarted()
        controller.startRun(state)
        backStack.removeAll { it == Screen.Run }
        go(Screen.Run)
    }

    fun resetRun() {
        runSaver.clear()
        runSaver.clear(daily = true)
    }

    override fun onCleared() {
        controller.stop()
    }

}
