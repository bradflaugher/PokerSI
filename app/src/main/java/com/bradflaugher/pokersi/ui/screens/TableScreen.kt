package com.bradflaugher.pokersi.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import kotlin.math.roundToInt
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import com.bradflaugher.pokersi.ui.pixel.cardDescription
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.toSize
import com.bradflaugher.pokersi.engine.HandBlur
import com.bradflaugher.pokersi.engine.HandCategory
import com.bradflaugher.pokersi.ui.pixel.FeltColors
import com.bradflaugher.pokersi.ui.pixel.PayRow
import com.bradflaugher.pokersi.ui.pixel.PayTable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.ui.input.pointer.pointerInput
import com.bradflaugher.pokersi.ui.pixel.pxRect
import com.bradflaugher.pokersi.ui.pixel.cardScaleFor
import com.bradflaugher.pokersi.ui.pixel.PixelPanel
import com.bradflaugher.pokersi.ui.pixel.PanelStyle
import com.bradflaugher.pokersi.game.HumanTurn
import com.bradflaugher.pokersi.game.PreAction
import com.bradflaugher.pokersi.game.PreActionUi
import com.bradflaugher.pokersi.engine.BettingStructure
import com.bradflaugher.pokersi.ui.pixel.LocalSoundPlayer
import android.os.SystemClock
import kotlinx.coroutines.delay
import com.bradflaugher.pokersi.run.RunPhase
import com.bradflaugher.pokersi.engine.Decision
import com.bradflaugher.pokersi.engine.hasBoard
import com.bradflaugher.pokersi.engine.isDraw
import com.bradflaugher.pokersi.game.CardUi
import com.bradflaugher.pokersi.game.Coach
import com.bradflaugher.pokersi.game.RunUiState
import com.bradflaugher.pokersi.game.SeatUi
import com.bradflaugher.pokersi.game.TablePhase
import com.bradflaugher.pokersi.game.TableUiState
import com.bradflaugher.pokersi.game.formatChips
import com.bradflaugher.pokersi.ui.pixel.AnimatedPixelCard
import com.bradflaugher.pokersi.ui.pixel.BigBanner
import com.bradflaugher.pokersi.ui.pixel.BubbleTail
import com.bradflaugher.pokersi.ui.pixel.ConfettiBurst
import com.bradflaugher.pokersi.ui.pixel.LedColor
import com.bradflaugher.pokersi.ui.pixel.LedCounter
import com.bradflaugher.pokersi.ui.pixel.LocalPixelUnit
import com.bradflaugher.pokersi.ui.pixel.Mood
import com.bradflaugher.pokersi.ui.pixel.PixelAvatar
import com.bradflaugher.pokersi.ui.pixel.PixelButton
import com.bradflaugher.pokersi.ui.pixel.PixelButtonVariant
import com.bradflaugher.pokersi.ui.pixel.PixelGlyph
import com.bradflaugher.pokersi.ui.pixel.PixelCardDefaults
import com.bradflaugher.pokersi.ui.pixel.PixelText
import com.bradflaugher.pokersi.ui.pixel.PixelTheme
import com.bradflaugher.pokersi.ui.pixel.PixelType
import com.bradflaugher.pokersi.ui.pixel.PixelSpacing
import com.bradflaugher.pokersi.ui.pixel.Sfx
import com.bradflaugher.pokersi.ui.pixel.signRed
import com.bradflaugher.pokersi.ui.pixel.SpeechBubble
import com.bradflaugher.pokersi.ui.pixel.shake

/** What the table screen can ask the game to do. Defaults do nothing (screenshots, previews). */
class TableCallbacks(
    val onAct: (Decision) -> Unit = {},
    val onToggle: (Int) -> Unit = {},
    val onConfirmDiscard: () -> Unit = {},
    val onNext: () -> Unit = {},
    val onPlayAgain: () -> Unit = {},
    val onMenu: () -> Unit = {},
    val onPause: () -> Unit = {},
    /** The raise panel opened (true) or closed: for the one-time raise hint. */
    val onRaising: (Boolean) -> Unit = {},
    /** An advance-action toggle was tapped while waiting ([PreAction]). */
    val onPreAction: (PreAction) -> Unit = {},
    /** False while the action bar's tap guard is up ([guarded]): for taps that only change the screen, like opening the raise panel. */
    val isArmed: () -> Boolean = { true },
    /** Keep the header's top right free for the debug console's "~" ([ConsoleToggle]); the setting is on. */
    val consoleSlot: Boolean = false,
) {
    /**
     * These callbacks with the action bar's taps dropped while [armed] says no:
     * the tap guard that keeps a tap meant for one bar from landing on the next.
     */
    fun guarded(armed: () -> Boolean) = TableCallbacks(
        onAct = { if (armed()) onAct(it) },
        onToggle = onToggle,
        onConfirmDiscard = { if (armed()) onConfirmDiscard() },
        onNext = { if (armed()) onNext() },
        onPlayAgain = { if (armed()) onPlayAgain() },
        onMenu = { if (armed()) onMenu() },
        onPause = onPause,
        onRaising = onRaising,
        onPreAction = { if (armed()) onPreAction(it) },
        isArmed = armed,
        consoleSlot = consoleSlot,
    )
}

/**
 * How long the action bar ignores taps after it changes (your turn arrives,
 * the hand ends): a thumb already on its way to an advance-action toggle
 * must not land on FOLD or CALL instead.
 */
internal const val TAP_GUARD_MS = 400L

/** A turn that comes after at least this long waiting on opponents gets a buzz: you may have looked away. */
internal const val TURN_BUZZ_AFTER_MS = 2500L

/** Sizes for one table layout, from the window size. */
data class TableMetrics(
    val wide: Boolean,
    val big: Boolean,
    val seatsPerRow: Int,
    val avatar: Dp,
    val seatCard: Dp,
    val boardCard: Dp,
    val handCard: Dp,
)

fun tableMetrics(
    width: Dp,
    height: Dp,
    opponents: Int,
    holeCards: Int,
    hasBoard: Boolean = true,
    hasRunHud: Boolean = false,
): TableMetrics {
    val wide = width > height * 1.15f
    val big = width >= 600.dp && height >= 600.dp
    val effectiveH = if (!wide && hasRunHud) (height - 76.dp).coerceAtLeast(360.dp) else height
    val area = if (wide) width * 0.58f else width
    val perRow = when {
        opponents <= 3 -> opponents.coerceAtLeast(1)
        area >= 700.dp -> opponents
        opponents == 4 -> 2
        else -> 3
    }
    val cards = holeCards.coerceAtLeast(2)
    val handW = if (wide) width * 0.42f else width
    val boardCard = min((area - 36.dp) / 5 - 6.dp, effectiveH * (if (wide) 0.2f else 0.14f) / 1.4f)
    val rows = (opponents + perRow - 1) / perRow.coerceAtLeast(1)
    val share = when {
        wide -> 0.3f
        rows <= 1 || !hasBoard -> 0.2f
        else -> 0.17f
    }
    val compact = !wide && effectiveH < 600.dp && rows > 1
    val handCard = min((handW - 28.dp - 3.dp * (cards - 1)) / cards, effectiveH * share / 1.4f)
    return TableMetrics(
        wide = wide,
        big = big,
        seatsPerRow = perRow,
        avatar = when {
            big -> 60.dp
            compact -> 32.dp
            else -> 40.dp
        },
        seatCard = when {
            big -> 50.dp
            compact -> 28.dp
            else -> 35.dp
        },
        boardCard = boardCard,
        handCard = handCard,
    )
}

/**
 * The poker table: opponents across the top, the board and pot in the
 * middle, your cards and the action buttons at the bottom; banners,
 * confetti and screen shake at showdown. [run] adds the Run mode HUD.
 */
@Composable
fun TableScreen(
    state: TableUiState,
    callbacks: TableCallbacks,
    modifier: Modifier = Modifier,
    run: RunUiState? = null,
    /** The one-time hint to show ([CoachLayer]), if any. */
    coach: Coach? = null,
    /** Start with the raise sheet open (screenshots and tests). */
    initialRaising: Boolean = false,
) {
    val turn = state.humanTurn
    val bar = when {
        turn != null && turn.isDiscard -> Bar.Discard
        turn != null -> Bar.Betting
        state.phase == TablePhase.Playing || state.phase == TablePhase.Idle -> Bar.Waiting
        else -> Bar.Over
    }
    val canOpenRaise = turn != null && !turn.isDiscard &&
        turn.legal.minRaiseTo != null && turn.legal.maxRaiseTo != null &&
        turn.legal.minRaiseTo != turn.legal.maxRaiseTo
    var raising by remember(state.handNumber, state.street, turn?.legal) { mutableStateOf(initialRaising && canOpenRaise) }
    if (!canOpenRaise && raising) raising = false
    // A new waiting row or opening/closing the raise sheet re-arms the tap guard so a second tap can't submit or fold.
    val armed = rememberArmed(bar, turn, raising, state.handNumber, state.street, state.preAction?.revision, state.preAction?.options)
    val guarded = remember(callbacks, armed) { callbacks.guarded { armed.value } }
    YourTurnBuzz(turn != null, state.phase == TablePhase.Playing)
    val onRaising by rememberUpdatedState(callbacks.onRaising)
    DisposableEffect(raising) {
        onRaising(raising)
        onDispose { if (raising) onRaising(false) }
    }
    BackHandler(enabled = raising) { raising = false }

    ArcadeScreen(modifier, isTable = true) {
        BoxWithConstraints(Modifier.fillMaxSize().shake(state.celebrate.takeIf { it > 0 }, strength = 10.dp)) {
            val m = tableMetrics(
                maxWidth, maxHeight, state.opponents.size,
                state.human?.cards?.size ?: state.variant.holeCards, state.variant.hasBoard,
                hasRunHud = run != null,
            )
            // Where things landed (relative to this box), for the bubbles and the banner.
            val spots = remember { mutableStateMapOf<Int, Rect>() }
            val screenWidth = maxWidth
            val origin = remember { mutableStateOf(Offset.Zero) }
            val roomForOdds = !state.variant.hasBoard && (
                m.wide || (maxHeight > (if (run != null) 760.dp else 680.dp) && (state.opponents.size <= m.seatsPerRow || maxHeight > 860.dp))
                )
            Box(Modifier.fillMaxSize().onGloballyPositioned { origin.value = it.positionInRoot() }) {
                val track = { key: Int -> Modifier.onGloballyPositioned { c -> spots[key] = Rect(c.positionInRoot() - origin.value, c.size.toSize()) } }
                if (m.wide) {
                    Row(Modifier.fillMaxSize().modalBehind(raising).padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Column(Modifier.weight(1.4f).fillMaxHeight()) {
                            TableHeader(state, callbacks, consoleSlot = false, track)
                            if (run != null) RunHud(run, Modifier.padding(bottom = 6.dp))
                            OpponentsArea(state, m, track, track(SPOT_OPPONENTS))
                            Spacer(Modifier.weight(1f))
                            BoardArea(state, m, roomForOdds, track(SPOT_BOARD))
                            Spacer(Modifier.weight(1f))
                        }
                        Column(Modifier.weight(1f).fillMaxHeight().padding(bottom = 6.dp), verticalArrangement = Arrangement.Bottom) {
                            // The console's "~" ([ConsoleToggle]) sits at the top of this column.
                            if (callbacks.consoleSlot) Spacer(Modifier.height(CONSOLE_SLOT + 4.dp))
                            LogPanel(state, Modifier.weight(1f).padding(top = 8.dp))
                            HumanArea(state, m, callbacks, track(SPOT_HUMAN))
                            ActionArea(state, bar, guarded, run, raising = raising, onOpenRaise = { raising = true })
                        }
                    }
                } else {
                    Column(Modifier.fillMaxSize().modalBehind(raising).padding(horizontal = 8.dp).padding(bottom = 6.dp)) {
                        TableHeader(state, callbacks, consoleSlot = callbacks.consoleSlot, track)
                        if (run != null) RunHud(run, Modifier.padding(bottom = 6.dp))
                        // Opponents sit in the flexible slot so board, pot, player cards, and action buttons are always measured first and never clipped.
                        Box(
                            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                            contentAlignment = Alignment.TopCenter,
                        ) {
                            OpponentsArea(state, m, track, track(SPOT_OPPONENTS))
                        }
                        BoardArea(state, m, roomForOdds, track(SPOT_BOARD).padding(vertical = 4.dp))
                        HumanArea(state, m, callbacks, track(SPOT_HUMAN))
                        ActionArea(state, bar, guarded, run, raising = raising, onOpenRaise = { raising = true })
                    }
                }
                TableAnnouncer(state)
                BubbleLayer(state, spots, compact = !m.big, wide = m.wide)
                BannerLayer(state, screenWidth, spots, m.wide)
                if (raising && turn != null) {
                    RaiseOverlay(
                        state = state,
                        turn = turn,
                        wide = m.wide,
                        maxPanelWidth = if (m.wide) min(420.dp, screenWidth * 0.44f) else 460.dp,
                        onCancel = { raising = false },
                        onConfirm = { decision ->
                            if (guarded.isArmed()) {
                                raising = false
                                guarded.onAct(decision)
                            }
                        },
                        trackPanel = track(SPOT_RAISE),
                    )
                }
                CoachLayer(coach, spots, m.wide)
                ConfettiBurst(state.celebrate.takeIf { it > 0 && state.banner?.humanWon == true }, Modifier.fillMaxSize().zIndex(5f))
            }
        }
    }
}

internal const val SPOT_BOARD = -1
internal const val SPOT_HUMAN = -2
internal const val SPOT_PAUSE = -3
internal const val SPOT_OPPONENTS = -4
internal const val SPOT_RAISE = -5

// ---------------------------------------------------------------- header

@Composable
private fun TableHeader(state: TableUiState, callbacks: TableCallbacks, consoleSlot: Boolean, track: (Int) -> Modifier = { Modifier }) {
    val p = PixelTheme.palette
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        PixelButton("PAUSE", callbacks.onPause, track(SPOT_PAUSE).size(48.dp, 48.dp).semantics { contentDescription = "Pause" }, variant = PixelButtonVariant.Gray, icon = PixelGlyph.Pause)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            PixelText(state.variant.displayName.uppercase(), style = PixelType.Small, color = p.yellow, maxLines = 1)
            val blinds = state.blinds
            val stakes = if (blinds.smallBlind > 0) "${formatChips(blinds.smallBlind)}/${formatChips(blinds.bigBlind)}" else "BET ${formatChips(blinds.bigBlind)}"
            val hand = if (state.handNumber > 0) "HAND ${state.handNumber}  " else ""
            PixelText("$hand$stakes  ${state.street.uppercase()}", style = PixelType.Label.copy(fontSize = 11.sp), color = p.white, shadowUnits = 1, maxLines = 1)
        }
        Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(2.dp)) {
            PixelText("AI", style = PixelType.Label.copy(fontSize = 9.sp), color = p.gray, shadowUnits = 0)
            PixelText(state.brainLabel.uppercase(), Modifier.widthIn(max = 130.dp), style = PixelType.Label.copy(fontSize = 10.sp), color = p.teal, maxLines = 2, textAlign = TextAlign.End)
        }
        if (consoleSlot) Spacer(Modifier.size(CONSOLE_SLOT))
    }
}

// ---------------------------------------------------------------- opponents

@Composable
private fun OpponentsArea(state: TableUiState, m: TableMetrics, track: (Int) -> Modifier, modifier: Modifier = Modifier) {
    val opponents = state.opponents
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        opponents.chunked(m.seatsPerRow).forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally)) {
                row.forEach { seat ->
                    OpponentSeat(
                        seat, m, state,
                        Modifier
                            .weight(1f, fill = true)
                            .widthIn(max = 220.dp)
                            .then(track(seat.seat)),
                    )
                }
                // Keep a lone last-row seat the same width as the others.
                repeat(m.seatsPerRow - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

private fun moodFor(seat: SeatUi): Mood = when {
    seat.isWinner -> Mood.Happy
    seat.busted || seat.folded -> Mood.Sad
    seat.thinking -> Mood.Thinking
    seat.allIn -> Mood.Shocked
    (seat.net ?: 0) < 0 -> Mood.Angry
    seat.lastAction?.startsWith("Raise") == true || seat.lastAction?.startsWith("Bet") == true -> Mood.Smug
    else -> Mood.Neutral
}

@Composable
private fun OpponentSeat(seat: SeatUi, m: TableMetrics, state: TableUiState, modifier: Modifier = Modifier) {
    val p = PixelTheme.palette
    val unit = LocalPixelUnit.current
    val glow = if (seat.isToAct || seat.thinking) pulse() else 1f
    val border = when {
        seat.isWinner -> p.gold
        seat.isToAct || seat.thinking -> lerp(p.goldDark, p.yellow, glow)
        else -> p.inkSoft
    }
    val dim = seat.folded || seat.busted
    val spoken = seatDescription(seat)
    Column(
        modifier
            .clearAndSetSemantics { contentDescription = spoken }
            .alpha(if (dim) 0.55f else 1f)
            .drawBehind {
                val w = size.width.toInt(); val h = size.height.toInt()
                if (seat.isWinner) pxBox(-unit * 2, -unit * 2, w + unit * 4, h + unit * 4, unit, p.yellow.copy(alpha = 0.35f), p.yellow.copy(alpha = 0.35f))
                pxBox(0, 0, w, h, unit, p.ink, border)
                pxBox(unit, unit, w - 2 * unit, h - 2 * unit, unit, p.ink, Color(0xD00A1030))
            }
            .padding(horizontal = 6.dp, vertical = 5.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        PixelText(
            seat.name.uppercase(),
            style = PixelType.LabelBold.copy(fontSize = (if (m.big) 13f else 10f).let { if (seat.name.length > 12) it * 0.84f else it }.sp),
            color = p.yellow,
            maxLines = 1,
        )
        Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            Box {
                PixelAvatar(seat.profile?.avatarSeed ?: seat.seat.toLong(), moodFor(seat), size = m.avatar)
                if (seat.isDealer) DealerPuck(Modifier.align(Alignment.BottomEnd).offset(4.dp, 4.dp))
            }
            SeatCards(seat.cards, m.seatCard, state.handNumber, Modifier.weight(1f), dim = seat.folded)
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            PixelText(formatChips(seat.chips), style = PixelType.Small.copy(fontSize = if (m.big) 11.sp else 8.sp), color = p.white, maxLines = 1)
            val net = seat.net
            if (net != null && net != 0) {
                PixelText(if (net > 0) "+${formatChips(net)}" else "-${formatChips(-net)}", style = PixelType.Small.copy(fontSize = 8.sp), color = if (net > 0) p.green else p.red, maxLines = 1)
            }
        }
        when {
            seat.busted -> PixelTag("BUSTED", p.redDark)
            seat.shownHand != null -> PixelText(seat.shownHand.uppercase(), style = PixelType.Label.copy(fontSize = 9.sp), color = if (seat.isWinner) p.yellow else p.cardShade, maxLines = 2)
            seat.lastAction != null -> ActionTag(seat)
            else -> Box(Modifier.height(16.dp))
        }
    }
}

/** What TalkBack says for an opponent's seat: who, chips, what they did, what they show and say. */
internal fun seatDescription(seat: SeatUi): String = buildList {
    add(seat.profile?.spoken ?: seat.name)
    if (seat.isDealer) add("dealer")
    add(if (seat.busted) "busted" else "${formatChips(seat.chips)} chips")
    if (seat.bet > 0) add("bet ${formatChips(seat.bet)}")
    seat.net?.takeIf { it != 0 }?.let { add(if (it > 0) "won ${formatChips(it)}" else "lost ${formatChips(-it)}") }
    when {
        seat.folded -> add("folded")
        seat.allIn -> add("all in")
        seat.thinking -> add("thinking")
        seat.isToAct -> add("to act")
    }
    seat.lastAction?.takeIf { !seat.folded && !seat.allIn }?.let { add("last action ${it.lowercase()}") }
    val shown = seat.cards.mapNotNull { it.card }
    if (shown.isNotEmpty()) add("shows " + shown.joinToString(", ") { cardDescription(it, faceUp = true) })
    seat.shownHand?.let { add(it) }
    if (seat.isWinner) add("winner")
    seat.chatter?.takeIf { it.isNotBlank() && !seat.chatterStreaming }?.let { add("says: ${HandBlur.spoken(it)}") }
}.joinToString(", ")

/**
 * Reads the table's news aloud for TalkBack: the latest history line (who bet,
 * who folded, who won) and the showdown banner, as a polite live region.
 */
@Composable
private fun TableAnnouncer(state: TableUiState) {
    val news = listOfNotNull(state.log.lastOrNull(), state.banner?.let { b -> listOfNotNull(b.text, b.subtitle).joinToString(". ") })
        .joinToString(". ")
    Box(
        Modifier
            .size(1.dp)
            .semantics {
                liveRegion = LiveRegionMode.Polite
                contentDescription = news
            },
    )
}

@Composable
private fun ActionTag(seat: SeatUi) {
    val p = PixelTheme.palette
    val a = seat.lastAction ?: return
    val (label, color, text) = when {
        a == "Fold" -> Triple("FOLD", p.grayDark, p.white)
        a == "Check" -> Triple("CHECK", p.cabinetLight, p.white)
        a == "Call" -> Triple(if (seat.bet > 0) "CALL ${formatChips(seat.bet)}" else "CALL", p.greenDark, p.white)
        a == "All-in" -> Triple("ALL IN!", p.signRed, p.yellow)
        a.startsWith("Raise") -> Triple("RAISE ${a.removePrefix("Raise ").toIntOrNull()?.let(::formatChips) ?: ""}", p.gold, p.ink)
        a.startsWith("Bet") -> Triple("BET ${a.removePrefix("Bet ").toIntOrNull()?.let(::formatChips) ?: ""}", p.gold, p.ink)
        a == "Small blind" -> Triple("SB ${formatChips(seat.bet)}", p.purpleDark, p.white)
        a == "Big blind" -> Triple("BB ${formatChips(seat.bet)}", p.purple, p.white)
        a == "Bring-in" -> Triple("BRING-IN", p.purple, p.white)
        else -> Triple(a.uppercase(), p.cabinet, p.white)
    }
    PixelTag(label.trim(), color, textColor = text)
}

@Composable
private fun DealerPuck(modifier: Modifier = Modifier) {
    val p = PixelTheme.palette
    val unit = LocalPixelUnit.current
    Box(
        modifier.size(18.dp).drawBehind {
            val w = size.width.toInt()
            pxBox(0, 0, w, w, unit, p.ink, p.white)
        },
        contentAlignment = Alignment.Center,
    ) {
        PixelText("D", style = PixelType.Small.copy(fontSize = 8.sp), color = p.ink, shadowUnits = 0)
    }
}

/** An opponent's cards: small and overlapped to fit. Face-down cards show the back. */
@Composable
private fun SeatCards(cards: List<CardUi>, cardSize: Dp, handNumber: Int, modifier: Modifier = Modifier, dim: Boolean) {
    val density = LocalDensity.current
    BoxWithConstraints(modifier.height(PixelCardDefaults.heightFor(cardSize) + 6.dp)) {
        if (cards.isEmpty()) return@BoxWithConstraints
        val scale = with(density) { cardScaleFor(cardSize.toPx()) }
        val cardW = with(density) { (scale * 45).toDp() }
        val n = cards.size
        val step = if (n <= 1) 0.dp else min(cardW + 2.dp, (maxWidth - cardW) / (n - 1))
        cards.forEachIndexed { i, c ->
            key(handNumber, i) {
                Box(Modifier.offset(x = step * i).zIndex(i.toFloat())) {
                    AnimatedPixelCard(
                        card = c.card,
                        faceUp = c.card != null,
                        size = cardSize,
                        sway = false,
                        dimmed = dim,
                        highlighted = c.highlighted,
                        dealFrom = DpOffset(0.dp, 120.dp),
                        dealDelayMillis = 60 * i,
                    )
                }
            }
        }
    }
}

// ---------------------------------------------------------------- bubbles

/**
 * Speech bubbles hang under their speaker's seat, tail pointing at the speaker.
 * They are laid out together so two opponents talking at once never overlap:
 * placed top to bottom, a bubble that would land on an earlier one drops just
 * below it ([stackBubbles]). If that would run them onto your cards, they get
 * narrower so they sit side by side ([fitBubbleWidth]), and as a last resort
 * are kept above your cards ([clampBubbles]).
 */
@Composable
private fun BubbleLayer(state: TableUiState, spots: Map<Int, Rect>, compact: Boolean, wide: Boolean) {
    val seatsRight = spots.filterKeys { it > 0 }.values.maxOfOrNull { it.right } ?: 0f
    val speakers = state.opponents.mapNotNull { seat ->
        val rect = spots[seat.seat] ?: return@mapNotNull null
        val text = seat.chatter
        val thinking = seat.thinking && text.isNullOrEmpty()
        if (text.isNullOrEmpty() && !thinking) return@mapNotNull null
        Triple(seat, rect, thinking)
    }
    if (speakers.isEmpty()) return
    Layout(
        content = {
            speakers.forEach { (seat, rect, thinking) ->
                // Keyed by seat: a bubble keeps its typewriter progress when others come and go.
                key(seat.seat) {
                    val onRight = rect.center.x > seatsRight / 2f + 1f
                    SpeechBubble(
                        text = seat.chatter.orEmpty(),
                        streaming = seat.chatterStreaming,
                        thinking = thinking,
                        tail = if (onRight) BubbleTail.TopEnd else BubbleTail.TopStart,
                        textStyle = if (compact) PixelType.BodySmall else PixelType.Body,
                    )
                }
            }
        },
        modifier = Modifier.fillMaxSize().zIndex(3f),
    ) { measurables, constraints ->
        val margin = 8.dp.roundToPx()
        // Wide layouts keep bubbles over the opponents' column, clear of your cards.
        val right = if (wide) (spots[SPOT_BOARD]?.right?.toInt() ?: constraints.maxWidth) + margin else constraints.maxWidth
        val maxW = minOf(right - 2 * margin, (if (compact) 230 else 300).dp.roundToPx())
        val minW = minOf(maxW, (if (compact) 120 else 150).dp.roundToPx())
        val nudge = 6.dp.roundToPx()
        val gap = 4.dp.roundToPx()
        // Bubbles stay above your cards (in wide layouts they have the whole column).
        val floor = (if (wide) constraints.maxHeight else spots[SPOT_HUMAN]?.top?.toInt() ?: constraints.maxHeight) - margin
        fun rectsFor(sizes: List<IntSize>) = speakers.mapIndexed { i, (_, rect, _) ->
            val size = sizes[i]
            val onRight = rect.center.x > seatsRight / 2f + 1f
            val x = if (onRight) rect.right.toInt() - size.width - nudge else rect.left.toInt() + nudge
            IntRect(IntOffset(x.coerceIn(margin, (right - size.width - margin).coerceAtLeast(margin)), rect.bottom.toInt() - 12.dp.roundToPx()), size)
        }
        // Narrower bubbles sit side by side instead of stacking: take the widest that fits.
        val width = fitBubbleWidth(listOf(1f, 0.8f, 0.65f, 0.5f).map { (maxW * it).toInt().coerceAtLeast(minW) }.distinct(), floor) { w ->
            stackBubbles(rectsFor(measurables.map { m -> m.maxIntrinsicWidth(Constraints.Infinity).coerceAtMost(w).let { bw -> IntSize(bw, m.maxIntrinsicHeight(bw)) } }), gap)
        }
        val placeables = measurables.map { it.measure(Constraints(maxWidth = width)) }
        val placed = clampBubbles(stackBubbles(rectsFor(placeables.map { IntSize(it.width, it.height) }), gap), floor, gap)
        layout(constraints.maxWidth, constraints.maxHeight) {
            placeables.forEachIndexed { i, bubble -> bubble.place(placed[i].topLeft) }
        }
    }
}

/**
 * The widest of [candidates] (widest first) whose stacked bubbles ([stack])
 * all end above [floor], or failing that the one whose stack ends highest.
 */
internal fun fitBubbleWidth(candidates: List<Int>, floor: Int, stack: (Int) -> List<IntRect>): Int {
    val tried = candidates.map { it to (stack(it).maxOfOrNull { r -> r.bottom } ?: 0) }
    return (tried.firstOrNull { it.second <= floor } ?: tried.minBy { it.second }).first
}

/**
 * Last resort when even the narrowest bubbles don't fit: lift the ones that
 * run past [floor] back above it, stacking upward from the bottom so a lifted
 * bubble stays [gap] above any bubble below it that it would touch. Nothing
 * goes above the top; only if there is truly no room left can bubbles meet.
 */
internal fun clampBubbles(rects: List<IntRect>, floor: Int, gap: Int = 0): List<IntRect> {
    val out = rects.toMutableList()
    val done = mutableListOf<IntRect>()
    for (i in rects.indices.sortedByDescending { rects[it].bottom }) {
        val r = rects[i]
        val below = done.filter { it.left < r.right && r.left < it.right }
        val limit = minOf(floor, below.minOfOrNull { it.top - gap } ?: floor)
        val moved = if (r.bottom > limit) r.translate(0, (limit - r.bottom).coerceAtLeast(-r.top)) else r
        out[i] = moved
        done += moved
    }
    return out
}

/**
 * Where each bubble goes so none overlap: each keeps its x and its wanted y
 * unless an already-placed bubble (taken top to bottom, then left to right)
 * is in the way, in which case it drops to just below that one, [gap] apart.
 * Returns the rectangles in the order given.
 */
internal fun stackBubbles(wanted: List<IntRect>, gap: Int): List<IntRect> {
    val order = wanted.indices.sortedWith(compareBy({ wanted[it].top }, { wanted[it].left }))
    val placed = arrayOfNulls<IntRect>(wanted.size)
    val done = mutableListOf<IntRect>()
    for (i in order) {
        var r = wanted[i]
        while (true) {
            val hit = done.filter { it.left < r.right && r.left < it.right && it.top < r.bottom + gap && r.top < it.bottom + gap }
            if (hit.isEmpty()) break
            r = r.translate(0, hit.maxOf { it.bottom } + gap - r.top)
        }
        placed[i] = r
        done += r
    }
    return placed.map { it!! }
}

// ---------------------------------------------------------------- board

@Composable
private fun BoardArea(state: TableUiState, m: TableMetrics, showOdds: Boolean, modifier: Modifier = Modifier) {
    val p = PixelTheme.palette
    Column(modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (showOdds) OddsTable(state.madeCategory, Modifier.widthIn(max = 360.dp))
        if (state.variant.hasBoard || state.board.isNotEmpty()) {
            Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                for (i in 0 until 5) {
                    val card = state.board.getOrNull(i)
                    if (card != null) {
                        key(state.handNumber, i) {
                            AnimatedPixelCard(
                                card, faceUp = true, size = m.boardCard,
                                sway = LocalCardSway.current, swayPhase = i * 0.9f,
                                highlighted = card in state.winningCards,
                                dealFrom = DpOffset(0.dp, (-60).dp), flipOnDeal = true, dealDelayMillis = (i % 3) * 110,
                            )
                        }
                    } else {
                        EmptyCardSlot(m.boardCard)
                    }
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            LedCounter(state.pot, label = "POT", color = LedColor.Amber, minDigits = 5, segmentUnits = if (m.big) 2 else 1, sound = Sfx.Chip)
            if (!state.variant.hasBoard) {
                PixelTag(state.street.uppercase().ifEmpty { "DEAL" }, p.purple, style = PixelType.Small)
            }
        }
    }
}

/** Video poker's pay table, as five-card odds: your current hand flashes. */
@Composable
private fun OddsTable(made: HandCategory?, modifier: Modifier = Modifier) {
    val rows = listOf(
        HandCategory.ROYAL_FLUSH to "1 IN 649,740",
        HandCategory.STRAIGHT_FLUSH to "1 IN 72,193",
        HandCategory.FOUR_OF_A_KIND to "1 IN 4,165",
        HandCategory.FULL_HOUSE to "1 IN 694",
        HandCategory.FLUSH to "1 IN 509",
        HandCategory.STRAIGHT to "1 IN 255",
        HandCategory.THREE_OF_A_KIND to "1 IN 47",
        HandCategory.TWO_PAIR to "1 IN 21",
        HandCategory.PAIR to "1 IN 2.4",
    )
    PayTable(
        rows.map { PayRow(it.first.label.uppercase(), it.second) },
        modifier,
        highlight = rows.indexOfFirst { it.first == made }.takeIf { it >= 0 },
    )
}

@Composable
private fun EmptyCardSlot(size: Dp) {
    val felt = FeltColors.forFelt(LocalTableFelt.current, isTable = true)
    val unit = LocalPixelUnit.current
    val density = LocalDensity.current
    val scale = with(density) { cardScaleFor(size.toPx()) }
    val w = with(density) { (scale * 45).toDp() }
    val h = with(density) { (scale * 63).toDp() }
    Canvas(Modifier.size(w, h)) {
        val iw = this.size.width.toInt(); val ih = this.size.height.toInt()
        pxBox(0, 0, iw, ih, unit, felt.lamp.copy(alpha = 0.65f), felt.dark.copy(alpha = 0.65f))
    }
}

// ---------------------------------------------------------------- the human

@Composable
private fun HumanArea(state: TableUiState, m: TableMetrics, callbacks: TableCallbacks, modifier: Modifier = Modifier) {
    val p = PixelTheme.palette
    val me = state.human ?: return
    val turn = state.humanTurn
    val discarding = turn?.isDiscard == true
    Column(modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    PixelText("YOU", style = PixelType.Small, color = p.yellow)
                    if (me.isDealer) DealerPuck()
                    if (me.lastAction != null && !me.folded && state.phase == TablePhase.Playing) ActionTag(me)
                    if (me.folded) PixelTag("FOLDED", p.grayDark)
                }
                val made = state.madeHand
                if (made != null && !me.folded) {
                    PixelText(made.uppercase(), style = PixelType.LabelBold.copy(fontSize = 12.sp), color = if (me.isWinner) p.yellow else p.cardCream, maxLines = 2)
                }
            }
            LedCounter(me.chips, label = "CREDIT", color = LedColor.Red, minDigits = 5, segmentUnits = if (m.big) 2 else 1, contentDescription = "Your chips ${formatChips(me.chips)}")
        }
        Box(Modifier.fillMaxWidth().padding(top = if (state.variant.isDraw) 18.dp else 8.dp, bottom = 6.dp), contentAlignment = Alignment.Center) {
            Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                me.cards.forEachIndexed { i, c ->
                    val held = state.variant.isDraw && discarding && i in state.selected
                    val tossing = !state.variant.isDraw && discarding && i in state.selected
                    key(state.handNumber, c.card?.toString() ?: "x$i") {
                        Box(contentAlignment = Alignment.Center) {
                            AnimatedPixelCard(
                                card = c.card,
                                faceUp = c.card != null,
                                size = m.handCard,
                                held = held,
                                highlighted = c.highlighted,
                                dimmed = me.folded || tossing,
                                sway = LocalCardSway.current,
                                swayPhase = i * 1.3f,
                                dealFrom = DpOffset(0.dp, (-320).dp),
                                dealDelayMillis = 120 * i,
                                flipOnDeal = true,
                                onClick = if (discarding) ({ callbacks.onToggle(i) }) else null,
                            )
                            if (tossing) PixelTag("TOSS", p.signRed, textColor = p.yellow, style = PixelType.Small)
                        }
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------- actions

private enum class Bar { Discard, Betting, Waiting, Over }

@Composable
private fun ActionArea(
    state: TableUiState,
    bar: Bar,
    guarded: TableCallbacks,
    run: RunUiState?,
    raising: Boolean,
    onOpenRaise: () -> Unit,
) {
    Box(Modifier.fillMaxWidth().heightIn(min = 60.dp), contentAlignment = Alignment.BottomCenter) {
        when (bar) {
            Bar.Discard -> DiscardBar(state, guarded)
            Bar.Betting -> if (!raising) BettingBar(state, guarded, onOpenRaise)
            Bar.Waiting -> WaitingBar(state, guarded)
            Bar.Over -> HandOverBar(state, guarded, run)
        }
    }
}

/** False for [TAP_GUARD_MS] each time [keys] change, then true. */
@Composable
private fun rememberArmed(vararg keys: Any?): State<Boolean> {
    val armed = remember(*keys) { mutableStateOf(false) }
    LaunchedEffect(*keys) {
        delay(TAP_GUARD_MS)
        armed.value = true
    }
    return armed
}

/** A buzz when your turn comes after a long wait on the opponents (a slow model), so you can look away. */
@Composable
private fun YourTurnBuzz(myTurn: Boolean, playing: Boolean) {
    val haptic = LocalHapticFeedback.current
    val since = remember { mutableLongStateOf(0L) }
    LaunchedEffect(myTurn, playing) {
        val now = SystemClock.uptimeMillis()
        when {
            !playing -> since.longValue = 0L
            !myTurn -> since.longValue = now
            since.longValue > 0L && now - since.longValue >= TURN_BUZZ_AFTER_MS -> haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        }
    }
}

@Composable
private fun WaitingBar(state: TableUiState, callbacks: TableCallbacks) {
    val p = PixelTheme.palette
    val who = state.seats.firstOrNull { it.thinking || it.isToAct }
    val text = when {
        state.phase == TablePhase.Idle -> "SHUFFLING..."
        state.human?.folded == true -> "YOU FOLDED. WATCH 'EM SWEAT."
        who != null && who.seat != 0 -> "${who.name.uppercase()} IS THINKING..."
        else -> "DEALING..."
    }
    val pre = state.preAction
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(PixelSpacing.XS)) {
        val note = state.preActionNote
        if (note != null) {
            PixelText(note, style = PixelType.Small.copy(fontSize = 9.sp), color = p.yellow, textAlign = TextAlign.Center, maxLines = 1)
        } else {
            Blinking(1400) {
                PixelText(
                    text,
                    Modifier.padding(bottom = if (pre == null) 18.dp else 0.dp),
                    style = PixelType.Small.copy(fontSize = if (pre == null) 10.sp else 9.sp), color = p.cardCream, textAlign = TextAlign.Center, maxLines = 1,
                )
            }
        }
        if (pre != null) PreActionRow(pre, state.variant.structure, callbacks.onPreAction)
    }
}

/**
 * The advance-action toggles while an opponent thinks: CHECK/FOLD (or FOLD)
 * behind FOLD's moat, then CHECK or CALL n, CALL ANY and ALL IN. One at a
 * time; tap the lit one again to clear it. They look like checkboxes, not
 * cabinet buttons, so nobody mistakes them for acting now.
 */
@Composable
private fun PreActionRow(pre: PreActionUi, structure: BettingStructure, onPick: (PreAction) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        pre.options.forEachIndexed { i, option ->
            when (i) {
                0 -> Unit
                1 -> FoldMoat()
                else -> Spacer(Modifier.width(PixelSpacing.Tap))
            }
            PreActionToggle(
                option.label(pre.toCall, pre.stack, structure),
                selected = option == pre.selected,
                spoken = option.spoken(pre.toCall, structure),
                immediateFold = option == PreAction.CheckFold && pre.toCall > 0,
                onClick = { onPick(option) },
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun PreActionToggle(
    label: String,
    selected: Boolean,
    spoken: String,
    immediateFold: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val p = PixelTheme.palette
    val unit = LocalPixelUnit.current
    val haptic = LocalHapticFeedback.current
    val player = LocalSoundPlayer.current
    val face = if (selected) p.yellow else p.ink.copy(alpha = 0.6f)
    val edge = if (selected) p.ink else p.feltLight
    val ink = if (selected) p.ink else p.cardCream
    Box(
        modifier
            .heightIn(min = 48.dp)
            .toggleable(value = selected, interactionSource = null, indication = null, role = Role.Checkbox) {
                haptic.performHapticFeedback(if (it) HapticFeedbackType.ToggleOn else HapticFeedbackType.ToggleOff)
                player.play(Sfx.Blip)
                onClick()
            }
            .semantics { contentDescription = if (immediateFold) "Fold now" else "When it's your turn: $spoken" }
            .drawBehind {
                val w = size.width.toInt(); val h = size.height.toInt()
                pxBox(0, 0, w, h, unit, edge, face)
                // A pixel checkbox in the corner: hollow, or ticked when picked.
                val b = unit * 7
                val x = unit * 3; val y = unit * 3
                pxBox(x, y, b, b, unit, if (selected) p.ink else p.feltLight, if (selected) p.yellow else p.ink)
                if (selected) {
                    // A five-pixel tick inside the box's 5x5 interior.
                    listOf(0 to 2, 1 to 3, 2 to 2, 3 to 1, 4 to 0).forEach { (cx, cy) ->
                        pxRect(x + unit * (1 + cx), y + unit * (1 + cy), unit, unit, p.ink)
                    }
                }
            }
            .padding(horizontal = 4.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp)) {
            label.split('\n').forEach { line ->
                PixelText(line, style = PixelType.Small.copy(fontSize = 9.sp), color = ink, shadowUnits = if (selected) 0 else 1, maxLines = 1, textAlign = TextAlign.Center)
            }
        }
    }
}

/** The line over the betting buttons: why an advance action didn't play, or what a call costs against the pot. */
@Composable
private fun TurnLine(state: TableUiState, turn: HumanTurn) {
    val p = PixelTheme.palette
    val note = state.preActionNote
    val legal = turn.legal
    val (text, color) = when {
        note != null -> note to p.yellow
        legal.canCheck -> "YOUR MOVE. CHECKING IS FREE." to p.cardCream
        else -> {
            "CALL ${formatChips(legal.toCall)} TO WIN ${formatChips(turn.winnable)}: NEED ${turn.needPercent}%" to p.cardCream
        }
    }
    PixelText(text, Modifier.fillMaxWidth(), style = PixelType.Small.copy(fontSize = 9.sp), color = color, textAlign = TextAlign.Center, maxLines = 1)
}

/** How much a quick-size button raises to: a fraction of the pot after calling. */
internal fun raiseFor(fraction: Float, turn: HumanTurn): Int {
    val legal = turn.legal
    val min = legal.minRaiseTo ?: return 0
    val max = legal.maxRaiseTo ?: return min
    val target = turn.betThisRound + legal.toCall + (fraction * (turn.pot + legal.toCall)).toInt()
    return target.coerceIn(min, max)
}

/** A quick-size preset in [RaisePanel]: sets the slider amount without submitting. */
internal data class RaisePreset(val label: String, val amount: Int)

/** The three quick-size shortcuts in [RaisePanel]: 1/2 POT, POT, and ALL IN (or MAX in pot-limit). */
internal fun raisePresets(turn: HumanTurn): List<RaisePreset> {
    val max = turn.legal.maxRaiseTo ?: return emptyList()
    val isAllInCap = max >= turn.betThisRound + turn.stack
    return listOf(
        RaisePreset("1/2 POT", raiseFor(0.5f, turn)),
        RaisePreset("POT", raiseFor(1f, turn)),
        RaisePreset(if (isAllInCap) "ALL IN" else "MAX", max),
    )
}

/** How big [amount] is relative to the pot after calling (e.g. "<0.1x POT", "0.5x POT", "1.0x POT"). */
internal fun potMultipleLabel(amount: Int, turn: HumanTurn): String {
    val base = (turn.pot + turn.legal.toCall).coerceAtLeast(1)
    val raiseOverCall = (amount - turn.betThisRound - turn.legal.toCall).coerceAtLeast(0)
    val tenths = ((raiseOverCall * 10f) / base).roundToInt()
    return if (tenths < 1) "<0.1x POT" else "${tenths / 10}.${tenths % 10}x POT"
}

/** One-line live context under the raise LED: what the bet adds, its pot multiple, or full-stack all-in. */
internal fun raiseContextLine(amount: Int, turn: HumanTurn, isAllIn: Boolean): String {
    val min = turn.legal.minRaiseTo ?: amount
    val max = turn.legal.maxRaiseTo ?: amount
    val adds = (amount - turn.betThisRound).coerceAtLeast(0)
    return when {
        isAllIn && turn.betThisRound > 0 -> "ALL IN · ADDS +${formatChips(adds)}"
        isAllIn -> "ALL IN · FULL STACK"
        turn.betThisRound > 0 -> "ADDS +${formatChips(adds)} · MIN ${formatChips(min)} · MAX ${formatChips(max)}"
        turn.pot > 0 -> "${potMultipleLabel(amount, turn)} · MIN ${formatChips(min)} · MAX ${formatChips(max)}"
        else -> "MIN ${formatChips(min)} · MAX ${formatChips(max)}"
    }
}

/**
 * Turns a slider position [fraction] (0..1) into a clean raise amount in
 * [min]..[max], snapped to [step] increments while keeping the endpoints exact
 * (and letting the right 2% snap cleanly to [max]).
 */
internal fun sliderAmount(
    fraction: Float,
    min: Int,
    max: Int,
    step: Int,
    snapTargets: List<Int> = emptyList(),
): Int {
    if (max <= min) return min
    val f = fraction.coerceIn(0f, 1f)
    if (f <= 0f) return min
    if (f >= 0.98f) return max
    val span = max - min
    // Snap cleanly to preset notches (e.g. 1/2 POT, POT) when tapping/dragging onto a notch mark.
    val nearTarget = snapTargets
        .filter { it in (min + 1) until max }
        .minByOrNull { kotlin.math.abs(f - (it - min).toFloat() / span) }
    if (nearTarget != null && kotlin.math.abs(f - (nearTarget - min).toFloat() / span) <= 0.025f) {
        return nearTarget
    }
    val raw = min + (span * f).roundToInt()
    val s = step.coerceAtLeast(1)
    val snapped = if (span <= s) raw else ((raw + s / 2) / s) * s
    // Keep ordinary rounding from jumping to max (all-in) before the right-edge snap zone.
    val ceiling = (max - 1).coerceAtLeast(min)
    return snapped.coerceIn(min, ceiling)
}

@Composable
private fun BettingBar(state: TableUiState, callbacks: TableCallbacks, onOpenRaise: () -> Unit) {
    val turn = state.humanTurn ?: return
    val legal = turn.legal
    val min = legal.minRaiseTo
    val max = legal.maxRaiseTo
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(PixelSpacing.S)) {
        TurnLine(state, turn)
        // FOLD stands apart, past a moat, so a thumb reaching for CALL can't fold a hand.
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            if (legal.canFold && !legal.canCheck) {
                PixelButton("FOLD", { callbacks.onAct(Decision.Fold) }, Modifier.weight(1f), variant = PixelButtonVariant.Gray, textStyle = PixelType.Small)
                FoldMoat()
            }
            val callAllIn = !legal.canCheck && legal.toCall >= turn.stack
            val callLabel = when {
                legal.canCheck -> "CHECK"
                callAllIn -> "ALL IN\n${formatChips(legal.toCall)}"
                else -> "CALL\n${formatChips(legal.toCall)}"
            }
            PixelButton(callLabel, { callbacks.onAct(if (legal.canCheck) Decision.Check else Decision.Call) }, Modifier.weight(1.2f), variant = PixelButtonVariant.Call, textStyle = PixelType.Small, sound = Sfx.Chip)
            if (min != null && max != null) {
                Spacer(Modifier.width(PixelSpacing.Tap))
                val word = if (state.seats.all { it.bet == 0 }) "BET" else "RAISE"
                if (min == max) {
                    val onlyAllIn = max >= turn.betThisRound + turn.stack
                    PixelButton(
                        if (onlyAllIn) "ALL IN\n${formatChips(min)}" else "$word\n${formatChips(min)}",
                        { callbacks.onAct(if (onlyAllIn) Decision.AllIn else Decision.RaiseTo(min)) },
                        Modifier.weight(1.2f),
                        variant = if (onlyAllIn) PixelButtonVariant.Deal else PixelButtonVariant.Bet,
                        textStyle = PixelType.Small,
                        sound = Sfx.Chip,
                    )
                } else {
                    PixelButton(word, { if (callbacks.isArmed()) onOpenRaise() }, Modifier.weight(1.2f), variant = PixelButtonVariant.Bet, textStyle = PixelType.Small)
                }
            }
        }
    }
}

/**
 * The raise sheet, anchored to the bottom of the table over a dim scrim so it
 * can never be clipped off-screen (even with the Poker Tour HUD, five
 * opponents, Larger Text, or landscape). Tapping outside or pressing Back cancels.
 */
@Composable
private fun RaiseOverlay(
    state: TableUiState,
    turn: HumanTurn,
    wide: Boolean,
    maxPanelWidth: Dp,
    onCancel: () -> Unit,
    onConfirm: (Decision) -> Unit,
    trackPanel: Modifier,
) {
    val legal = turn.legal
    val min = legal.minRaiseTo ?: return
    val max = legal.maxRaiseTo ?: return
    val isOpeningBet = state.seats.all { it.bet == 0 }
    var amount by remember(state.handNumber, state.street, legal) { mutableStateOf(min) }
    val isAllInCap = max >= turn.betThisRound + turn.stack
    val isAllIn = isAllInCap && amount >= max
    Box(Modifier.fillMaxSize().zIndex(4.5f)) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Color(0x88000000))
                .clickable(remember { MutableInteractionSource() }, indication = null, onClickLabel = "Cancel raise", onClick = onCancel),
        )
        Box(
            Modifier
                .align(if (wide) Alignment.BottomEnd else Alignment.BottomCenter)
                .widthIn(max = maxPanelWidth)
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp)
                .pointerInput(Unit) {
                    awaitEachGesture {
                        awaitFirstDown().consume()
                    }
                }
                .verticalScroll(rememberScrollState())
                .then(trackPanel),
        ) {
            RaisePanel(
                state = state,
                turn = turn,
                amount = amount,
                isOpeningBet = isOpeningBet,
                isAllIn = isAllIn,
                onAmount = { amount = it.coerceIn(min, max) },
                onCancel = onCancel,
                onConfirm = { onConfirm(if (isAllIn) Decision.AllIn else Decision.RaiseTo(amount)) },
            )
        }
    }
}

/** The gap between FOLD and the chip buttons: [PixelSpacing.Guard] wide, with a dashed rail down the middle. */
@Composable
private fun FoldMoat() {
    val p = PixelTheme.palette
    val unit = LocalPixelUnit.current
    Box(
        Modifier.width(PixelSpacing.Guard).height(44.dp).drawBehind {
            val x = (size.width.toInt() - unit) / 2
            var y = 0
            while (y < size.height.toInt()) {
                pxRect(x, y, unit, unit * 2, p.feltLight)
                y += unit * 4
            }
        },
    )
}

@Composable
private fun RaisePanel(
    state: TableUiState,
    turn: HumanTurn,
    amount: Int,
    isOpeningBet: Boolean,
    isAllIn: Boolean,
    onAmount: (Int) -> Unit,
    onCancel: () -> Unit,
    onConfirm: () -> Unit,
) {
    val p = PixelTheme.palette
    val haptic = LocalHapticFeedback.current
    val player = LocalSoundPlayer.current
    val lastTickMs = remember { mutableLongStateOf(0L) }
    val lastSliderAmount = remember { mutableIntStateOf(amount) }
    lastSliderAmount.intValue = amount
    val legal = turn.legal
    val min = legal.minRaiseTo ?: return
    val max = legal.maxRaiseTo ?: return
    val step = turn.bigBlind.coerceAtLeast(1)
    val presets = raisePresets(turn)
    val snapTargets = presets.mapNotNull { preset ->
        preset.amount.takeIf { it in (min + 1) until max }
    }.distinct()
    val notches = if (max > min) {
        snapTargets.map { (it - min).toFloat() / (max - min) }
    } else emptyList()
    val ledLabel = when {
        isAllIn -> "ALL IN"
        isOpeningBet -> "BET"
        else -> "RAISE TO"
    }
    val rangeNote = raiseContextLine(amount, turn, isAllIn)
    val confirmLabel = when {
        isAllIn -> "ALL IN ${formatChips(amount)}"
        isOpeningBet -> "BET ${formatChips(amount)}"
        else -> "RAISE TO ${formatChips(amount)}"
    }
    PixelPanel(Modifier.fillMaxWidth(), style = PanelStyle.Dark, paddingUnits = 2) {
        RaiseHandSummary(state, turn)
        VGap(PixelSpacing.XS)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(PixelSpacing.Tap)) {
            PixelButton(
                "-",
                { onAmount(amount - step) },
                Modifier.size(52.dp, 50.dp).semantics { contentDescription = "Decrease amount" },
                variant = PixelButtonVariant.Hold,
                enabled = amount > min,
            )
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                LedCounter(amount, label = ledLabel, color = if (isAllIn) LedColor.Red else LedColor.Green, minDigits = 5, segmentUnits = 1)
                PixelText(rangeNote, style = PixelType.Label.copy(fontSize = 9.sp), color = if (isAllIn) p.yellow else p.cardCream, shadowUnits = 0, maxLines = 1)
            }
            PixelButton(
                "+",
                { onAmount(amount + step) },
                Modifier.size(52.dp, 50.dp).semantics { contentDescription = "Increase amount" },
                variant = PixelButtonVariant.Hold,
                enabled = amount < max,
            )
        }
        VGap(PixelSpacing.S)
        PixelSlider(
            fraction = if (max > min) (amount - min).toFloat() / (max - min) else 1f,
            onFraction = { f ->
                val next = sliderAmount(f, min, max, step, snapTargets)
                if (next != lastSliderAmount.intValue) {
                    lastSliderAmount.intValue = next
                    val now = SystemClock.uptimeMillis()
                    if (now - lastTickMs.longValue >= SLIDER_TICK_MS) {
                        lastTickMs.longValue = now
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        player.play(Sfx.Blip)
                    }
                }
                onAmount(next)
            },
            modifier = Modifier.fillMaxWidth(),
            notches = notches,
            fillColor = if (isAllIn) p.signRed else p.green,
        )
        VGap(PixelSpacing.S)
        Row(horizontalArrangement = Arrangement.spacedBy(PixelSpacing.Tap)) {
            presets.forEach { preset ->
                val selected = amount == preset.amount
                PixelButton(
                    text = preset.label,
                    subtitle = formatChips(preset.amount),
                    onClick = { onAmount(preset.amount) },
                    modifier = Modifier.weight(1f).heightIn(min = 52.dp),
                    variant = if (selected) PixelButtonVariant.Hold else PixelButtonVariant.Gray,
                    textStyle = PixelType.Small.copy(fontSize = 9.sp),
                )
            }
        }
        VGap(PixelSpacing.S)
        Row(horizontalArrangement = Arrangement.spacedBy(PixelSpacing.Tap)) {
            PixelButton("CANCEL", onCancel, Modifier.weight(1f).height(52.dp), variant = PixelButtonVariant.Gray, textStyle = PixelType.Small)
            PixelButton(
                confirmLabel,
                onConfirm,
                Modifier.weight(1.8f).height(52.dp),
                variant = if (isAllIn) PixelButtonVariant.Deal else PixelButtonVariant.Bet,
                textStyle = PixelType.Small,
                sound = Sfx.Chip,
            )
        }
    }
}

/** Compact strip at the top of [RaisePanel] so your hole cards, made hand, and stack stay visible while sizing. */
@Composable
private fun RaiseHandSummary(state: TableUiState, turn: HumanTurn) {
    val p = PixelTheme.palette
    val cards = state.human?.cards.orEmpty().mapNotNull { it.card }
    val made = state.madeHand
    val spoken = buildList {
        if (cards.isNotEmpty()) add("Your hand: " + cards.joinToString(", ") { cardDescription(it, faceUp = true) })
        if (made != null) add(made)
        if (state.board.isNotEmpty()) add("Board: " + state.board.joinToString(", ") { cardDescription(it, faceUp = true) })
        add("Pot ${formatChips(turn.pot)}")
        add("Stack ${formatChips(turn.stack)}")
    }.joinToString(". ")
    Row(
        Modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = spoken },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (cards.isNotEmpty()) {
            Row(horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically) {
                cards.forEach { card ->
                    PixelTag(
                        text = card.pretty,
                        color = p.cardCream,
                        textColor = if (card.suit.isRed) p.suitRedDark else p.ink,
                        style = PixelType.LabelBold.copy(fontSize = 10.sp),
                    )
                }
            }
        }
        if (made != null) {
            PixelText(
                made.uppercase(),
                Modifier.weight(1f),
                style = PixelType.Label.copy(fontSize = 9.sp),
                color = p.cardCream,
                shadowUnits = 0,
                maxLines = 1,
            )
        } else {
            Spacer(Modifier.weight(1f))
        }
        PixelText(
            "POT ${formatChips(turn.pot)} · STACK ${formatChips(turn.stack)}",
            style = PixelType.LabelBold.copy(fontSize = 9.sp),
            color = p.yellow,
            shadowUnits = 0,
            maxLines = 1,
        )
    }
}

private const val SLIDER_TICK_MS = 45L

/** A chunky pixel slider: drag or tap anywhere on the track, with optional preset [notches]. */
@Composable
fun PixelSlider(
    fraction: Float,
    onFraction: (Float) -> Unit,
    modifier: Modifier = Modifier,
    notches: List<Float> = emptyList(),
    fillColor: Color = PixelTheme.palette.green,
) {
    val p = PixelTheme.palette
    val unit = LocalPixelUnit.current
    val currentOnFraction by rememberUpdatedState(onFraction)
    Canvas(
        modifier
            // A 48dp touch target around the 30dp track and knob.
            .height(48.dp)
            .semantics {
                contentDescription = "Raise amount"
                progressBarRangeInfo = ProgressBarRangeInfo(fraction.coerceIn(0f, 1f), 0f..1f)
                setProgress { f ->
                    currentOnFraction(f.coerceIn(0f, 1f))
                    true
                }
            }
            .pointerInput(unit) {
                val knobW = (unit * 7).toFloat()
                fun report(x: Float) {
                    val travel = (size.width - knobW).coerceAtLeast(1f)
                    currentOnFraction(((x - knobW / 2f) / travel).coerceIn(0f, 1f))
                }
                awaitEachGesture {
                    val down = awaitFirstDown()
                    report(down.position.x)
                    horizontalDrag(down.id) { change ->
                        change.consume()
                        report(change.position.x)
                    }
                }
            },
    ) {
        val w = size.width.toInt()
        val h = 30.dp.roundToPx()
        val top = (size.height.toInt() - h) / 2
        val trackH = unit * 4
        val ty = top + (h - trackH) / 2
        pxBox(0, ty, w, trackH, unit, p.ink, p.inkSoft)
        val knobW = unit * 7
        val x = ((w - knobW) * fraction.coerceIn(0f, 1f)).toInt()
        pxRect(unit, ty + unit, x + knobW / 2, trackH - 2 * unit, fillColor)
        // Preset notch marks along the track (1/2 POT, POT) so sizing landmarks are visible at a glance.
        notches.forEach { n ->
            val nx = ((w - knobW) * n.coerceIn(0f, 1f)).toInt() + knobW / 2
            pxRect(nx, ty - unit, unit, trackH + 2 * unit, p.cardCream.copy(alpha = 0.75f))
        }
        pxBox(x, top, knobW, h, unit, p.ink, p.yellow)
        pxRect(x + unit, top + unit, knobW - 2 * unit, unit, Color.White)
        pxRect(x + unit * 3, top + unit * 3, unit, h - unit * 6, p.goldDark)
    }
}

@Composable
private fun DiscardBar(state: TableUiState, callbacks: TableCallbacks) {
    val p = PixelTheme.palette
    val turn = state.humanTurn ?: return
    val rule = turn.legal.discard ?: return
    val count = state.human?.cards?.size ?: 0
    if (state.variant.isDraw) {
        val discards = count - state.selected.size
        val ok = discards in rule.min..rule.max
        val needHold = count - rule.max
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            PixelText(if (ok) "TAP CARDS TO HOLD" else "HOLD AT LEAST $needHold", style = PixelType.Small.copy(fontSize = 9.sp), color = if (ok) p.cardCream else p.red)
            PixelButton(
                when (discards) { 0 -> "STAND PAT"; else -> "DRAW $discards" },
                callbacks.onConfirmDiscard,
                Modifier.fillMaxWidth(0.7f),
                variant = PixelButtonVariant.Deal,
                enabled = ok,
                sound = Sfx.Deal,
            )
        }
    } else {
        val ok = state.selected.size in rule.min..rule.max
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            PixelText("TAP ONE CARD TO TOSS", style = PixelType.Small.copy(fontSize = 9.sp), color = p.cardCream)
            PixelButton("TOSS IT", callbacks.onConfirmDiscard, Modifier.fillMaxWidth(0.7f), variant = PixelButtonVariant.Deal, enabled = ok, sound = Sfx.Flip)
        }
    }
}

@Composable
private fun HandOverBar(state: TableUiState, callbacks: TableCallbacks, run: RunUiState?) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        when (state.phase) {
            TablePhase.Busted -> {
                SmallButton("MENU", callbacks.onMenu, Modifier.weight(1f).height(56.dp))
                PixelButton("REBUY", callbacks.onNext, Modifier.weight(2f), variant = PixelButtonVariant.Deal, sound = Sfx.Chip)
            }
            TablePhase.TableWon -> {
                SmallButton("MENU", callbacks.onMenu, Modifier.weight(1f).height(56.dp))
                PixelButton("NEW TABLE", callbacks.onPlayAgain, Modifier.weight(2f), variant = PixelButtonVariant.Deal, sound = Sfx.Deal)
            }
            TablePhase.RunTableDone -> {
                val cleared = run?.state?.phase == RunPhase.CHOOSE
                PixelButton(if (cleared) "CASH OUT" else "GAME OVER", callbacks.onNext, Modifier.weight(1f), variant = if (cleared) PixelButtonVariant.Bet else PixelButtonVariant.Deal, sound = Sfx.Blip)
            }
            else -> PixelButton("NEXT HAND", callbacks.onNext, Modifier.weight(1f), variant = PixelButtonVariant.Deal, sound = Sfx.Deal)
        }
    }
}

// ---------------------------------------------------------------- banner, log

/** The showdown banner, centred in the gap between the board and your cards (over the board when tight). */
@Composable
private fun BannerLayer(state: TableUiState, maxWidth: Dp, spots: Map<Int, Rect>, wide: Boolean) {
    val p = PixelTheme.palette
    val text: String
    val sub: String?
    val won: Boolean
    when (state.phase) {
        TablePhase.Busted -> { text = "BUSTED!"; sub = "Out of chips"; won = false }
        TablePhase.TableWon -> { text = "TABLE CLEARED!"; sub = "Every opponent is broke"; won = true }
        else -> {
            val b = state.banner ?: return
            text = b.text; sub = b.subtitle; won = b.humanWon
        }
    }
    val fontSize = min(30.dp, (maxWidth * (if (wide) 0.55f else 1f) - 72.dp) / text.length.coerceAtLeast(1))
    val density = LocalDensity.current
    val board = spots[SPOT_BOARD]
    val human = spots[SPOT_HUMAN]
    Layout(
        content = {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                BigBanner(
                    text,
                    style = PixelType.Banner.copy(fontSize = with(density) { fontSize.toSp() }),
                    ribbon = if (won) p.hotPink else p.cabinet,
                    color = if (won) p.yellow else p.white,
                    sound = if (won) Sfx.Win else Sfx.Lose,
                )
                if (sub != null) PixelTag(sub.uppercase(), p.ink.copy(alpha = 0.85f), textColor = if (won) p.yellow else p.cardCream, style = PixelType.Small.copy(fontSize = 10.sp))
            }
        },
        modifier = Modifier.fillMaxSize().zIndex(4f),
    ) { measurables, constraints ->
        val banner = measurables[0].measure(Constraints(maxWidth = constraints.maxWidth))
        val cx = if (wide && board != null) board.center.x else constraints.maxWidth / 2f
        val cy = when {
            wide && board != null -> board.center.y
            board != null && human != null && human.top - board.bottom >= banner.height * 0.8f -> (board.bottom + human.top) / 2f
            board != null -> board.center.y
            else -> constraints.maxHeight / 2f
        }
        layout(constraints.maxWidth, constraints.maxHeight) {
            banner.place((cx - banner.width / 2f).toInt(), (cy - banner.height / 2f).toInt())
        }
    }
}

@Composable
private fun LogPanel(state: TableUiState, modifier: Modifier = Modifier) {
    val p = PixelTheme.palette
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.Bottom)) {
        state.log.forEach { line ->
            PixelText(line, style = PixelType.BodySmall, color = p.cardCream.copy(alpha = 0.85f), maxLines = 1)
        }
    }
}
