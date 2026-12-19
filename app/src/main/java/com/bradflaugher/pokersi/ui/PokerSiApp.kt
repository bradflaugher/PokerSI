package com.bradflaugher.pokersi.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bradflaugher.pokersi.game.AttractLines
import com.bradflaugher.pokersi.game.GameController
import com.bradflaugher.pokersi.game.TitleFacts
import androidx.compose.runtime.remember
import com.bradflaugher.pokersi.game.GameSpeed
import com.bradflaugher.pokersi.game.MusicTrack
import com.bradflaugher.pokersi.game.PauseReason
import com.bradflaugher.pokersi.game.RunScreen
import com.bradflaugher.pokersi.game.RunUiState
import com.bradflaugher.pokersi.game.Settings
import com.bradflaugher.pokersi.game.SoundVolume
import com.bradflaugher.pokersi.game.TableFelt
import com.bradflaugher.pokersi.ui.pixel.LocalSoundPlayer
import com.bradflaugher.pokersi.ui.pixel.PixelButton
import com.bradflaugher.pokersi.ui.pixel.PixelButtonVariant
import com.bradflaugher.pokersi.ui.pixel.PixelPanel
import com.bradflaugher.pokersi.ui.pixel.PixelPalette
import com.bradflaugher.pokersi.ui.pixel.PixelSpacing
import com.bradflaugher.pokersi.ui.pixel.LARGER_TEXT_SCALE
import com.bradflaugher.pokersi.ui.pixel.Mood
import com.bradflaugher.pokersi.ui.pixel.formatChips
import com.bradflaugher.pokersi.ui.pixel.PixelTheme
import com.bradflaugher.pokersi.ui.pixel.PixelText
import com.bradflaugher.pokersi.ui.pixel.PixelType
import com.bradflaugher.pokersi.ui.pixel.Sfx
import com.bradflaugher.pokersi.ui.pixel.rememberChiptuneSound
import com.bradflaugher.pokersi.ui.pixel.rememberLoungeMusic
import com.bradflaugher.pokersi.ui.screens.BodyText
import com.bradflaugher.pokersi.ui.screens.BootOverlay
import com.bradflaugher.pokersi.ui.screens.ChoiceRow
import com.bradflaugher.pokersi.ui.screens.ChooseTableScreen
import com.bradflaugher.pokersi.ui.screens.ConfirmDialog
import com.bradflaugher.pokersi.ui.screens.DebugConsole
import com.bradflaugher.pokersi.debug.AiLog
import com.bradflaugher.pokersi.ui.screens.HowToPlayScreen
import com.bradflaugher.pokersi.ui.screens.LocalCardSway
import com.bradflaugher.pokersi.ui.screens.LocalTableFelt
import com.bradflaugher.pokersi.ui.models.ModelsScreen
import com.bradflaugher.pokersi.ui.screens.PickerCallbacks
import com.bradflaugher.pokersi.ui.screens.PickerScreen
import com.bradflaugher.pokersi.ui.screens.RunClearedScreen
import com.bradflaugher.pokersi.ui.screens.RunIntroScreen
import com.bradflaugher.pokersi.ui.screens.RunOverScreen
import com.bradflaugher.pokersi.ui.screens.SettingsCallbacks
import com.bradflaugher.pokersi.ui.screens.SettingsScreen
import com.bradflaugher.pokersi.ui.screens.SettingsUi
import com.bradflaugher.pokersi.ui.screens.TableCallbacks
import com.bradflaugher.pokersi.ui.screens.ConsoleToggle
import com.bradflaugher.pokersi.ui.screens.TableScreen
import com.bradflaugher.pokersi.ui.screens.TitleCallbacks
import com.bradflaugher.pokersi.ui.screens.TitleScreen
import com.bradflaugher.pokersi.ui.screens.StatsScreen
import com.bradflaugher.pokersi.ui.screens.TourOverlay
import com.bradflaugher.pokersi.ui.screens.modalBehind
import com.bradflaugher.pokersi.ui.screens.onAnyTouch
import com.bradflaugher.pokersi.ui.screens.rememberCoach
import com.bradflaugher.pokersi.game.CoachMarks
import com.bradflaugher.pokersi.BuildConfig
import com.bradflaugher.pokersi.Links
import com.bradflaugher.pokersi.openWeb
import com.bradflaugher.pokersi.rateApp
import com.bradflaugher.pokersi.sendFeedback
import com.bradflaugher.pokersi.shareApp
import androidx.compose.ui.platform.LocalContext
import androidx.activity.compose.LocalActivity
import com.bradflaugher.pokersi.game.TablePhase

private object NoHaptics : HapticFeedback {
    override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) = Unit
}

/** The whole app: theme from the settings, and state-based navigation over [PokerViewModel.backStack]. */
@Composable
fun PokerSiApp(vm: PokerViewModel) {
    val s = vm.settings
    val sound by s.sound.collectAsStateWithLifecycle()
    val music by s.music.collectAsStateWithLifecycle()
    val musicTrack by s.musicTrack.collectAsStateWithLifecycle()
    val volume by s.volume.collectAsStateWithLifecycle()
    val musicVolume by s.musicVolume.collectAsStateWithLifecycle()
    val tableFelt by s.tableFelt.collectAsStateWithLifecycle()
    val largerText by s.largerText.collectAsStateWithLifecycle()
    val highContrast by s.highContrast.collectAsStateWithLifecycle()
    val haptics by s.haptics.collectAsStateWithLifecycle()
    val crt by s.crt.collectAsStateWithLifecycle()
    val sway by s.cardSway.collectAsStateWithLifecycle()
    val debug by s.debugConsole.collectAsStateWithLifecycle()
    val console by vm.console.collectAsStateWithLifecycle()
    val player = rememberChiptuneSound(sound, volume.gain)
    var inForeground by remember { mutableStateOf(true) }
    rememberLoungeMusic(music, musicVolume.gain, playing = inForeground, track = musicTrack)
    val haptic = LocalHapticFeedback.current
    // Bots (and their model) don't play on while nobody is looking, and music pauses too.
    LifecycleStartEffect(vm.controller, vm.brains) {
        inForeground = true
        vm.brains.onForeground()
        vm.controller.setPaused(PauseReason.Background, false)
        onStopOrDispose {
            inForeground = false
            vm.controller.setPaused(PauseReason.Background, true)
            vm.brains.onBackground()
        }
    }
    PixelTheme(
        palette = if (highContrast) PixelPalette.HighContrast else PixelPalette.Default,
        crtEnabled = crt,
        sound = player,
        textScale = if (largerText) LARGER_TEXT_SCALE else 1f,
    ) {
        CompositionLocalProvider(
            LocalHapticFeedback provides if (haptics) haptic else NoHaptics,
            LocalCardSway provides sway,
            LocalTableFelt provides tableFelt,
        ) {
            Box(Modifier.fillMaxSize().background(Color.Black)) {
                val touring by vm.guide.tour.collectAsStateWithLifecycle()
                val booted by vm.booted.collectAsStateWithLifecycle()
                val bootLabel by vm.brains.label.collectAsStateWithLifecycle()
                val starting by vm.brains.starting.collectAsStateWithLifecycle()
                Box(Modifier.fillMaxSize().modalBehind(touring || !booted)) {
                when (vm.backStack.last()) {
                    Screen.Title -> TitleRoute(vm)
                    Screen.Picker -> PickerRoute(vm)
                    Screen.Table -> TableRoute(vm, run = null)
                    Screen.Run -> RunRoute(vm)
                    Screen.Models -> ModelsScreen(onBack = { vm.back() }, consoleSlot = debug)
                    Screen.HowTo -> HowToPlayScreen(onBack = { vm.back() }, onTour = vm::openTour)
                    Screen.Settings -> SettingsRoute(vm)
                    Screen.Stats -> StatsScreen(
                        vm.stats.stats.collectAsStateWithLifecycle().value,
                        onReset = vm.stats::reset,
                        onBack = { vm.back() },
                    )
                }
                }
                BackHandler(enabled = vm.backStack.size > 1 && vm.backStack.last() !in setOf(Screen.Table, Screen.Run)) { vm.back() }
                // The tour, over the title on first launch (or wherever TAKE THE TOUR was tapped).
                // On a cold start it is put together under the boot screen, so it is ready to
                // tap the moment that lifts; until then it is out of reach (touch, Back, TalkBack).
                if (touring) TourOverlay(onDismiss = { if (booted) vm.dismissTips() }, modifier = Modifier.modalBehind(!booted))
                BootOverlay(visible = !booted, brainLabel = bootLabel, onReady = vm::finishBoot, busy = starting)
                if (debug) {
                    val entries by AiLog.entries.collectAsStateWithLifecycle()
                    DebugConsole(entries, console, onClose = vm::closeConsole, onClear = AiLog::clear)
                    // One "~", top right, that opens and closes the console in the same place:
                    // at the table and in the model bay, and over the console wherever it is open.
                    val run by vm.controller.run.collectAsStateWithLifecycle()
                    val offered = when (vm.backStack.last()) {
                        Screen.Table, Screen.Models -> true
                        Screen.Run -> run?.screen == RunScreen.Table
                        else -> false
                    }
                    if (console || offered) ConsoleToggle(open = console, onToggle = vm::toggleConsole)
                    // Composed last, so Back closes the console before anything under it.
                    BackHandler(enabled = console) { vm.closeConsole() }
                }
            }
        }
    }
}

@Composable
private fun TitleRoute(vm: PokerViewModel) {
    val label by vm.brains.label.collectAsStateWithLifecycle()
    val saved by vm.runSaver.saved.collectAsStateWithLifecycle()
    val daily by vm.daily.result.collectAsStateWithLifecycle()
    val stats by vm.stats.stats.collectAsStateWithLifecycle()
    // The saved tour is read once per visit (and when one is saved or cleared).
    val tour = remember(saved) { if (saved) vm.runSaver.load() else null }
    val attract = remember(tour, daily, stats, label) { AttractLines.lines(TitleFacts(tour, daily, stats, label)) }
    val confirmExit by vm.settings.confirmExit.collectAsStateWithLifecycle()
    var exiting by rememberSaveable { mutableStateOf(false) }
    val activity = LocalActivity.current
    NewTourGuard(vm) { onNewRun, behind ->
        TitleScreen(
            modifier = behind.modalBehind(exiting),
            brainLabel = label,
            hasSavedRun = saved,
            dailyLabel = daily.label,
            attract = attract,
            callbacks = TitleCallbacks(
                onQuickGame = { vm.go(Screen.Picker) },
                onRunMode = onNewRun,
                onContinue = vm::continueRun,
                onDaily = vm::dailyRun,
                onModels = { vm.go(Screen.Models) },
                onHowTo = { vm.go(Screen.HowTo) },
                onSettings = { vm.go(Screen.Settings) },
                onStats = { vm.go(Screen.Stats) },
            ),
        )
        // Back at the bottom of the stack leaves the app: SETTINGS > CONFIRM EXIT asks first.
        // (In here, so the NEW TOUR question, composed after, takes Back before it.)
        BackHandler(enabled = confirmExit) { exiting = true }
        if (exiting) {
            ConfirmDialog(
                question = "LEAVE THE CABINET?",
                message = "The cards will miss you. Your tour and records are saved for next time.",
                confirmLabel = "EXIT",
                stayLabel = "STAY",
                onConfirm = { exiting = false; activity?.finish() },
                onStay = { exiting = false },
                mood = Mood.Sad,
            )
        }
    }
}

/**
 * Hands [content] the NEW TOUR action, wherever it is offered (the title, a
 * tour's end, victory): over a saved tour it asks first, since starting one
 * throws the saved one away. [content] puts the modifier on what the dialog covers.
 */
@Composable
private fun NewTourGuard(vm: PokerViewModel, content: @Composable (onNewRun: () -> Unit, behind: Modifier) -> Unit) {
    val saved by vm.runSaver.saved.collectAsStateWithLifecycle()
    var asking by rememberSaveable { mutableStateOf(false) }
    val open = asking && saved
    content({ if (saved) asking = true else vm.newRun() }, Modifier.modalBehind(open))
    if (open) {
        val tour = remember { vm.runSaver.load() }
        ConfirmDialog(
            question = "START A NEW TOUR?",
            message = tour?.let { "Your saved tour (table ${it.level}, ${formatChips(it.bankroll)} chips) is thrown away." }
                ?: "Your saved tour is thrown away.",
            confirmLabel = "NEW TOUR",
            stayLabel = "KEEP MY TOUR",
            onConfirm = { asking = false; vm.newRun() },
            onStay = { asking = false },
        )
    }
}

@Composable
private fun PickerRoute(vm: PokerViewModel) {
    val setup by vm.picker.collectAsStateWithLifecycle()
    PickerScreen(
        setup,
        PickerCallbacks(
            onVariant = vm::setVariant,
            onOpponents = vm::setOpponents,
            onStack = vm::setStack,
            onShuffle = vm::shuffleOpponents,
            onDeal = vm::deal,
            onBack = { vm.back() },
        ),
    )
}

@Composable
private fun SettingsRoute(vm: PokerViewModel) {
    val s = vm.settings
    val ui = SettingsUi(
        sound = s.sound.collectAsStateWithLifecycle().value,
        music = s.music.collectAsStateWithLifecycle().value,
        musicTrack = s.musicTrack.collectAsStateWithLifecycle().value,
        haptics = s.haptics.collectAsStateWithLifecycle().value,
        crt = s.crt.collectAsStateWithLifecycle().value,
        cardSway = s.cardSway.collectAsStateWithLifecycle().value,
        debugConsole = s.debugConsole.collectAsStateWithLifecycle().value,
        speed = s.speed.collectAsStateWithLifecycle().value,
        fastFold = s.fastFold.collectAsStateWithLifecycle().value,
        tableTalk = s.tableTalk.collectAsStateWithLifecycle().value,
        handBlur = s.handBlur.collectAsStateWithLifecycle().value,
        volume = s.volume.collectAsStateWithLifecycle().value,
        musicVolume = s.musicVolume.collectAsStateWithLifecycle().value,
        tableFelt = s.tableFelt.collectAsStateWithLifecycle().value,
        confirmExit = s.confirmExit.collectAsStateWithLifecycle().value,
        largerText = s.largerText.collectAsStateWithLifecycle().value,
        highContrast = s.highContrast.collectAsStateWithLifecycle().value,
        hasSavedRun = vm.runSaver.saved.collectAsStateWithLifecycle().value,
        version = BuildConfig.VERSION_NAME,
    )
    val context = LocalContext.current
    SettingsScreen(
        ui,
        SettingsCallbacks(
            onSound = s::setSound,
            onMusic = s::setMusic,
            onMusicTrack = s::setMusicTrack,
            onHaptics = s::setHaptics,
            onCrt = s::setCrt,
            onCardSway = s::setCardSway,
            onDebugConsole = s::setDebugConsole,
            onSpeed = s::setSpeed,
            onFastFold = s::setFastFold,
            onTableTalk = s::setTableTalk,
            onHandBlur = s::setHandBlur,
            onVolume = s::setVolume,
            onMusicVolume = s::setMusicVolume,
            onTableFelt = s::setTableFelt,
            onConfirmExit = s::setConfirmExit,
            onLargerText = s::setLargerText,
            onHighContrast = s::setHighContrast,
            onResetRun = vm::resetRun,
            onShowTips = vm::showTips,
            onShare = context::shareApp,
            onRate = context::rateApp,
            onFeedback = context::sendFeedback,
            onPrivacy = { context.openWeb(Links.PRIVACY_POLICY_URL) },
            onSource = { context.openWeb(Links.SOURCE_URL) },
            onBack = { vm.back() },
        ),
    )
}

@Composable
private fun RunRoute(vm: PokerViewModel) {
    val c = vm.controller
    val run by c.run.collectAsStateWithLifecycle()
    val ui = run ?: return
    when (ui.screen) {
        RunScreen.Intro -> {
            BackHandler { vm.toTitle() }
            RunIntroScreen(ui, onPlay = c::beginTable, onBack = vm::toTitle)
        }
        RunScreen.Table -> TableRoute(vm, ui)
        RunScreen.Cleared -> {
            BackHandler { c.toChoose() }
            RunClearedScreen(ui, onNext = c::toChoose)
        }
        RunScreen.Choose -> {
            BackHandler { vm.toTitle() }
            val coach = rememberCoach(
                CoachMarks.forRun(ui.screen),
                vm.guide.coachSeen.collectAsStateWithLifecycle().value,
                enabled = vm.guide.coaching.collectAsStateWithLifecycle().value,
                onShown = vm.guide::markCoachSeen,
            )
            ChooseTableScreen(ui, onChoose = { c.chooseTable(it) }, onBack = vm::toTitle, modifier = Modifier.onAnyTouch(coach::dismiss), coach = coach.showing)
        }
        RunScreen.Victory -> {
            BackHandler { c.continueEndless() }
            NewTourGuard(vm) { onNewRun, behind ->
                RunOverScreen(ui, victory = true, onNewRun = onNewRun, onMenu = vm::toTitle, modifier = behind, onContinue = c::continueEndless)
            }
        }
        RunScreen.GameOver -> {
            BackHandler { vm.toTitle() }
            NewTourGuard(vm) { onNewRun, behind ->
                RunOverScreen(ui, victory = false, onNewRun = onNewRun, onMenu = vm::toTitle, modifier = behind)
            }
        }
    }
}

@Composable
private fun TableRoute(vm: PokerViewModel, run: RunUiState?) {
    val c: GameController = vm.controller
    val table by c.table.collectAsStateWithLifecycle()
    var menu by rememberSaveable { mutableStateOf(false) }
    var quitting by rememberSaveable { mutableStateOf(false) }
    var raising by remember { mutableStateOf(false) }
    // One-time hints: one at a time, never while paused, gone at the next touch.
    val coach = rememberCoach(
        CoachMarks.forTable(table, raising),
        vm.guide.coachSeen.collectAsStateWithLifecycle().value,
        enabled = !menu && !quitting && vm.guide.coaching.collectAsStateWithLifecycle().value,
        onShown = vm.guide::markCoachSeen,
    )
    // The menu really pauses the table: no bot acts behind it.
    DisposableEffect(c, menu) {
        c.setPaused(PauseReason.Menu, menu)
        onDispose { c.setPaused(PauseReason.Menu, false) }
    }
    KeepScreenOn()
    BackHandler { menu = !menu }
    Box(Modifier.fillMaxSize().onAnyTouch(coach::dismiss)) {
        TableScreen(
            table,
            modifier = Modifier.modalBehind(menu),
            callbacks = TableCallbacks(
                onAct = c::act,
                onToggle = c::toggleSelect,
                onConfirmDiscard = c::confirmDiscard,
                onNext = c::next,
                onPlayAgain = vm::newQuickTable,
                onMenu = vm::toTitle,
                onPause = { menu = true },
                onRaising = { raising = it },
                onPreAction = c::togglePreAction,
                consoleSlot = vm.settings.debugConsole.collectAsStateWithLifecycle().value,
            ),
            run = run,
            coach = coach.showing,
        )
        // A tour is saved as it goes; a quick table's chips are not, so quitting one asks first
        // (unless it is already over: busted, or every opponent broke).
        val losesChips = run == null && table.phase != TablePhase.Busted && table.phase != TablePhase.TableWon
        if (menu && !quitting) {
            TableMenu(
                settings = vm.settings,
                onResume = { menu = false },
                onQuit = { if (losesChips) quitting = true else { menu = false; vm.toTitle() } },
                inRun = run != null,
            )
        }
        if (menu && quitting) {
            // Still paused (the menu is open underneath): KEEP PLAYING goes back to it.
            ConfirmDialog(
                question = "QUIT THIS TABLE?",
                message = "Your chips at this table are lost.",
                confirmLabel = "QUIT",
                stayLabel = "KEEP PLAYING",
                onConfirm = { quitting = false; menu = false; vm.toTitle() },
                onStay = { quitting = false },
            )
        }
    }
}

private val volumeChoices: List<SoundVolume?> = listOf(null) + SoundVolume.entries

@Composable
internal fun TableMenu(settings: Settings, onResume: () -> Unit, onQuit: () -> Unit, inRun: Boolean) {
    val speed by settings.speed.collectAsStateWithLifecycle()
    val sound by settings.sound.collectAsStateWithLifecycle()
    val volume by settings.volume.collectAsStateWithLifecycle()
    val music by settings.music.collectAsStateWithLifecycle()
    val musicTrack by settings.musicTrack.collectAsStateWithLifecycle()
    val musicVolume by settings.musicVolume.collectAsStateWithLifecycle()
    val tableFelt by settings.tableFelt.collectAsStateWithLifecycle()

    // Preview the new bleep volume immediately with a chip click (same as SettingsScreen).
    val player = LocalSoundPlayer.current
    var heardSound by remember { mutableStateOf(sound to volume) }
    LaunchedEffect(sound, volume) {
        if (sound && (sound to volume) != heardSound) player.play(Sfx.Chip)
        heardSound = sound to volume
    }

    val soundChoice: SoundVolume? = if (sound) volume else null
    val musicChoice: SoundVolume? = if (music) musicVolume else null
    val onSoundChoice: (SoundVolume?) -> Unit = { picked ->
        if (picked == null) {
            settings.setSound(false)
        } else {
            settings.setVolume(picked)
            settings.setSound(true)
        }
    }
    val onMusicChoice: (SoundVolume?) -> Unit = { picked ->
        if (picked == null) {
            settings.setMusic(false)
        } else {
            settings.setMusicVolume(picked)
            settings.setMusic(true)
        }
    }
    val note = if (inRun) "Your tour is saved. Quitting mid-hand folds the hand." else "Your chips at this table are lost."

    BoxWithConstraints(
        Modifier.fillMaxSize().background(Color(0xB0000000)).safeDrawingPadding(),
        contentAlignment = Alignment.Center,
    ) {
        val wide = maxWidth > maxHeight && maxWidth >= 560.dp
        val compact = wide && maxHeight < 440.dp
        val gap = if (compact) 6.dp else 10.dp
        PixelPanel(
            Modifier
                .widthIn(max = if (wide) 720.dp else 400.dp)
                .fillMaxWidth()
                .padding(horizontal = if (wide) 12.dp else 16.dp, vertical = if (compact) 6.dp else 12.dp),
            title = "PAUSED",
            paddingUnits = if (compact) 1 else 2,
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(gap)) {
                Column(
                    Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(gap),
                ) {
                    if (wide) {
                        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(gap)) {
                                PauseSetting("SOUND", compact) {
                                    ChoiceRow(volumeChoices, soundChoice, { it?.label ?: "OFF" }, onSoundChoice, sound = null)
                                }
                                PauseSetting("MUSIC", compact) {
                                    ChoiceRow(volumeChoices, musicChoice, { it?.label ?: "OFF" }, onMusicChoice, sound = null)
                                }
                                PauseSetting("MUSIC STYLE", compact) {
                                    ChoiceRow(MusicTrack.entries, musicTrack, { it.label }, settings::setMusicTrack, enabled = music)
                                }
                            }
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(gap)) {
                                PauseSetting("GAME SPEED", compact) {
                                    ChoiceRow(GameSpeed.entries, speed, { it.label }, settings::setSpeed)
                                }
                                PauseSetting("TABLE FELT", compact) {
                                    Column(verticalArrangement = Arrangement.spacedBy(PixelSpacing.Tap)) {
                                        TableFelt.entries.chunked(2).forEach { row ->
                                            ChoiceRow(row, tableFelt, { it.label }, settings::setTableFelt)
                                        }
                                    }
                                }
                            }
                        }
                    } else {
                        PauseSetting("GAME SPEED", compact = false) {
                            ChoiceRow(GameSpeed.entries, speed, { it.label }, settings::setSpeed)
                        }
                        PauseSetting("SOUND", compact = false) {
                            ChoiceRow(volumeChoices, soundChoice, { it?.label ?: "OFF" }, onSoundChoice, sound = null)
                        }
                        PauseSetting("MUSIC", compact = false) {
                            ChoiceRow(volumeChoices, musicChoice, { it?.label ?: "OFF" }, onMusicChoice, sound = null)
                        }
                        PauseSetting("MUSIC STYLE", compact = false) {
                            ChoiceRow(MusicTrack.entries, musicTrack, { it.label }, settings::setMusicTrack, enabled = music)
                        }
                        PauseSetting("TABLE FELT", compact = false) {
                            Column(verticalArrangement = Arrangement.spacedBy(PixelSpacing.Tap)) {
                                TableFelt.entries.chunked(2).forEach { row ->
                                    ChoiceRow(row, tableFelt, { it.label }, settings::setTableFelt)
                                }
                            }
                        }
                    }
                }
                if (wide) {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        PixelButton("RESUME", onResume, Modifier.weight(1f), variant = PixelButtonVariant.Call)
                        PixelButton("QUIT TO MENU", onQuit, Modifier.weight(1f), variant = PixelButtonVariant.Deal, textStyle = PixelType.Small)
                    }
                } else {
                    PixelButton("RESUME", onResume, Modifier.fillMaxWidth(), variant = PixelButtonVariant.Call)
                    PixelButton("QUIT TO MENU", onQuit, Modifier.fillMaxWidth(), variant = PixelButtonVariant.Deal, textStyle = PixelType.Small)
                }
                BodyText(note, small = true)
            }
        }
    }
}

@Composable
private fun PauseSetting(title: String, compact: Boolean, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(if (compact) 3.dp else 5.dp)) {
        PixelText(title, style = PixelType.Small, color = PixelTheme.palette.yellow)
        content()
    }
}

@Composable
private fun KeepScreenOn() {
    val view = LocalView.current
    DisposableEffect(view) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }
}

