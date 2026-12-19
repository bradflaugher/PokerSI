package com.bradflaugher.pokersi.ui.screens

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.bradflaugher.pokersi.engine.BotStyle
import com.bradflaugher.pokersi.engine.Decision
import com.bradflaugher.pokersi.engine.GameVariant
import com.bradflaugher.pokersi.engine.LegalActions
import com.bradflaugher.pokersi.game.HumanTurn
import com.bradflaugher.pokersi.game.OpponentProfile
import com.bradflaugher.pokersi.game.PreAction
import com.bradflaugher.pokersi.game.PreActionUi
import com.bradflaugher.pokersi.game.RunScreen
import com.bradflaugher.pokersi.game.RunUiState
import com.bradflaugher.pokersi.game.TableExtras
import com.bradflaugher.pokersi.game.TablePhase
import com.bradflaugher.pokersi.game.TableStates
import com.bradflaugher.pokersi.game.TableUiState
import com.bradflaugher.pokersi.run.Risk
import com.bradflaugher.pokersi.run.RunPhase
import com.bradflaugher.pokersi.run.RunState
import com.bradflaugher.pokersi.run.RunStats
import com.bradflaugher.pokersi.run.TableProgress
import com.bradflaugher.pokersi.run.TableSpec
import com.bradflaugher.pokersi.ui.pixel.LARGER_TEXT_SCALE
import com.bradflaugher.pokersi.ui.pixel.LocalPixelRenderMode
import com.bradflaugher.pokersi.ui.pixel.PixelRenderMode
import com.bradflaugher.pokersi.ui.pixel.PixelTheme
import com.bradflaugher.pokersi.ui.screenshot.registerComponentActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * Verifies the betting / raise UX and table layout across small phones,
 * Poker Tour HUD + 5 opponents, Larger Text, landscape, Pot-Limit, opening
 * bets, short stacks, and other table action bars.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36], qualifiers = "w360dp-h640dp-port-320dpi")
class TableBettingUxTest {

    // ---------------------------------------------------------------- pure math

    @Test
    fun raisePresetsUseAllInForNoLimitAndMaxForPotLimit() {
        val noLimit = HumanTurn(
            legal = LegalActions(canFold = true, canCheck = false, toCall = 80, minRaiseTo = 160, maxRaiseTo = 1000),
            pot = 200,
            bigBlind = 20,
            betThisRound = 0,
            stack = 1000,
        )
        val nlPresets = raisePresets(noLimit)
        assertEquals(listOf("1/2 POT", "POT", "ALL IN"), nlPresets.map { it.label })
        assertEquals(listOf(220, 360, 1000), nlPresets.map { it.amount })

        // Pot-Limit Omaha: maxRaiseTo (360) is strictly below full stack (1000).
        val potLimit = HumanTurn(
            legal = LegalActions(canFold = true, canCheck = false, toCall = 80, minRaiseTo = 160, maxRaiseTo = 360),
            pot = 200,
            bigBlind = 20,
            betThisRound = 0,
            stack = 1000,
        )
        val plPresets = raisePresets(potLimit)
        assertEquals(listOf("1/2 POT", "POT", "MAX"), plPresets.map { it.label })
        assertEquals(listOf(220, 360, 360), plPresets.map { it.amount })
    }

    @Test
    fun sliderAmountSnapsToStepAndEndpoints() {
        assertEquals(40, sliderAmount(0f, 40, 1000, 20))
        assertEquals(1000, sliderAmount(1f, 40, 1000, 20))
        assertEquals(1000, sliderAmount(0.985f, 40, 1000, 20))
        val mid = sliderAmount(0.5f, 40, 1000, 20)
        assertEquals(0, mid % 20)
        assertEquals(520, mid)
        // Narrow range (smaller than one big blind): never jumps to all-in early.
        assertEquals(126, sliderAmount(0.01f, 126, 130, 50))
        assertEquals(128, sliderAmount(0.5f, 126, 130, 50))
        assertEquals(129, sliderAmount(0.97f, 126, 130, 50))
        assertEquals(130, sliderAmount(0.98f, 126, 130, 50))
        // Tapping onto a preset notch selects the exact preset amount (e.g. 445, not 460).
        val halfFrac = (445 - 320).toFloat() / (1400 - 320)
        assertEquals(445, sliderAmount(halfFrac, 320, 1400, 20, snapTargets = listOf(445, 730)))
    }

    @Test
    fun raiseContextLineShowsPotMultipleAddsAndAllIn() {
        val facingBet = HumanTurn(
            legal = LegalActions(canFold = true, canCheck = false, toCall = 160, minRaiseTo = 320, maxRaiseTo = 1400),
            pot = 410,
            bigBlind = 20,
            betThisRound = 0,
            stack = 1400,
        )
        assertEquals("0.5x POT", potMultipleLabel(raiseFor(0.5f, facingBet), facingBet))
        assertEquals("1.0x POT", potMultipleLabel(raiseFor(1f, facingBet), facingBet))
        assertEquals("0.5x POT · MIN 320 · MAX 1,400", raiseContextLine(raiseFor(0.5f, facingBet), facingBet, isAllIn = false))
        assertEquals("ALL IN · FULL STACK", raiseContextLine(1400, facingBet, isAllIn = true))

        // Tiny opening bet into a huge pot shows "<0.1x POT" rather than rounding up to "0.1x POT".
        val tinyBet = HumanTurn(
            legal = LegalActions(canFold = false, canCheck = true, toCall = 0, minRaiseTo = 20, maxRaiseTo = 1000),
            pot = 1000,
            bigBlind = 20,
            betThisRound = 0,
            stack = 1000,
        )
        assertEquals("<0.1x POT", potMultipleLabel(20, tinyBet))

        // Player already posted 20 (big blind) this street: show how much more is added.
        val fromBlind = facingBet.copy(betThisRound = 20, stack = 1380)
        assertEquals("ADDS +300 · MIN 320 · MAX 1,400", raiseContextLine(320, fromBlind, isAllIn = false))
        assertEquals("ALL IN · ADDS +1,380", raiseContextLine(1400, fromBlind, isAllIn = true))
    }

    // ---------------------------------------------------------------- Tour mode small phone + 5 opponents

    @Test
    fun tourFiveOpponentsRaisePanelFitsAndSubmitsOnSmallPhone() {
        registerComponentActivity()
        val (table, run) = tourFiveOpponentsState()
        var acted: Decision? = null
        runComposeUiTest {
            setContent {
                CompositionLocalProvider(LocalPixelRenderMode provides PixelRenderMode.Static) {
                    PixelTheme {
                        TableScreen(table, TableCallbacks(onAct = { acted = it }), run = run)
                    }
                }
            }
            val rootBottom = onRoot().fetchSemanticsNode().boundsInRoot.bottom

            // Wait out the tap guard so taps are armed.
            mainClock.advanceTimeBy(TAP_GUARD_MS + 50L)
            waitForIdle()

            // Base BettingBar fits completely inside the small 360x640 screen.
            val raiseBtn = onNode(hasText("RAISE").and(hasClickAction()))
            raiseBtn.assertIsDisplayed().assertHeightIsAtLeast(48.dp)
            assertWithinRoot(raiseBtn, rootBottom)

            // Open the raise sheet.
            raiseBtn.performClick()
            waitForIdle()

            // Base FOLD button and background PAUSE button are hidden from semantics while raising.
            onNode(hasText("FOLD").and(hasClickAction())).assertDoesNotExist()
            onNodeWithContentDescription("Pause").assertDoesNotExist()
            // Compact hand summary keeps hole cards, pot, and stack readable to TalkBack while sizing.
            onNodeWithContentDescription("Ace of hearts", substring = true).assertIsDisplayed()
            onNodeWithContentDescription("Pot ", substring = true).assertIsDisplayed()

            // Tap guard re-arms on open: an immediate double-tap on confirm does not submit.
            onNode(hasText("RAISE TO", substring = true).and(hasClickAction())).performClick()
            waitForIdle()
            assertNull(acted)

            mainClock.advanceTimeBy(TAP_GUARD_MS + 50L)
            waitForIdle()

            // Presets, CANCEL, and confirm button are all visible and inside the viewport.
            val expectedHalf = raiseFor(0.5f, table.humanTurn!!)
            val halfPot = onNode(hasText("1/2 POT").and(hasClickAction()))
            val pot = onNode(hasText("POT").and(hasClickAction()))
            val allInPreset = onNode(hasText("ALL IN").and(hasClickAction()))
            val cancel = onNode(hasText("CANCEL").and(hasClickAction()))
            val confirm = onNode(hasText("RAISE TO", substring = true).and(hasClickAction()))

            for (node in listOf(halfPot, pot, allInPreset, cancel, confirm)) {
                node.assertIsDisplayed().assertHeightIsAtLeast(48.dp)
                assertWithinRoot(node, rootBottom)
            }

            // Tapping 1/2 POT updates the confirm amount without submitting yet.
            halfPot.performClick()
            waitForIdle()
            assertNull(acted)

            // Tapping ALL IN preset updates confirm to "ALL IN <chips>" without submitting yet.
            allInPreset.performClick()
            waitForIdle()
            assertNull(acted)
            val confirmAllIn = onNode(hasText("ALL IN ", substring = true).and(hasClickAction()))
            confirmAllIn.assertIsDisplayed()
            assertWithinRoot(confirmAllIn, rootBottom)

            // Tapping 1/2 POT again restores a normal raise, and tapping confirm submits RaiseTo.
            halfPot.performClick()
            waitForIdle()
            onNode(hasText("RAISE TO", substring = true).and(hasClickAction())).performClick()
            waitForIdle()
            assertEquals(Decision.RaiseTo(expectedHalf), acted)
        }
    }

    @Test
    fun tourAllInConfirmSubmitsAllIn() {
        registerComponentActivity()
        val (table, run) = tourFiveOpponentsState()
        var acted: Decision? = null
        runComposeUiTest {
            setContent {
                CompositionLocalProvider(LocalPixelRenderMode provides PixelRenderMode.Static) {
                    PixelTheme {
                        TableScreen(table, TableCallbacks(onAct = { acted = it }), run = run, initialRaising = true)
                    }
                }
            }
            mainClock.advanceTimeBy(TAP_GUARD_MS + 50L)
            waitForIdle()

            onNode(hasText("ALL IN").and(hasClickAction())).performClick()
            waitForIdle()
            assertNull(acted)

            onNode(hasText("ALL IN ", substring = true).and(hasClickAction())).performClick()
            waitForIdle()
            assertEquals(Decision.AllIn, acted)
        }
    }

    @Test
    fun tourRaisePanelFitsWithLargerTextOnSmallPhone() {
        registerComponentActivity()
        val (table, run) = tourFiveOpponentsState()
        runComposeUiTest {
            setContent {
                CompositionLocalProvider(LocalPixelRenderMode provides PixelRenderMode.Static) {
                    PixelTheme(textScale = LARGER_TEXT_SCALE) {
                        TableScreen(table, TableCallbacks(), run = run, initialRaising = true)
                    }
                }
            }
            val rootBottom = onRoot().fetchSemanticsNode().boundsInRoot.bottom
            val cancel = onNode(hasText("CANCEL").and(hasClickAction()))
            val confirm = onNode(hasText("RAISE TO", substring = true).and(hasClickAction()))
            cancel.assertIsDisplayed().assertHeightIsAtLeast(48.dp)
            confirm.assertIsDisplayed().assertHeightIsAtLeast(48.dp)
            assertWithinRoot(cancel, rootBottom)
            assertWithinRoot(confirm, rootBottom)
        }
    }

    @Test
    @Config(sdk = [36], qualifiers = "w891dp-h411dp-land-420dpi")
    fun tourRaisePanelFitsInLandscape() {
        registerComponentActivity()
        val (table, run) = tourFiveOpponentsState()
        runComposeUiTest {
            setContent {
                CompositionLocalProvider(LocalPixelRenderMode provides PixelRenderMode.Static) {
                    PixelTheme {
                        TableScreen(table, TableCallbacks(), run = run, initialRaising = true)
                    }
                }
            }
            val rootBottom = onRoot().fetchSemanticsNode().boundsInRoot.bottom
            val confirm = onNode(hasText("RAISE TO", substring = true).and(hasClickAction()))
            confirm.assertIsDisplayed().assertHeightIsAtLeast(48.dp)
            assertWithinRoot(confirm, rootBottom)
        }
    }

    // ---------------------------------------------------------------- BET vs RAISE, Pot-Limit, short stack

    @Test
    fun openingBetUsesBetLabelsInRaisePanel() {
        registerComponentActivity()
        val base = ScreenshotScenes.holdemMidHand()
        val zeroBetSeats = base.seats.map { it.copy(bet = 0) }
        val openingTurn = HumanTurn(
            legal = LegalActions(canFold = false, canCheck = true, toCall = 0, minRaiseTo = 20, maxRaiseTo = 1000),
            pot = 120,
            bigBlind = 20,
            betThisRound = 0,
            stack = 1000,
        )
        val table = base.copy(seats = zeroBetSeats, humanTurn = openingTurn)
        var acted: Decision? = null
        runComposeUiTest {
            setContent {
                CompositionLocalProvider(LocalPixelRenderMode provides PixelRenderMode.Static) {
                    PixelTheme {
                        TableScreen(table, TableCallbacks(onAct = { acted = it }))
                    }
                }
            }
            mainClock.advanceTimeBy(TAP_GUARD_MS + 50L)
            waitForIdle()

            onNode(hasText("BET").and(hasClickAction())).performClick()
            waitForIdle()
            mainClock.advanceTimeBy(TAP_GUARD_MS + 50L)
            waitForIdle()

            onNode(hasText("BET 20").and(hasClickAction())).assertIsDisplayed().performClick()
            waitForIdle()
            assertEquals(Decision.RaiseTo(20), acted)
        }
    }

    @Test
    fun cancelReArmsTapGuardSoFoldCannotFireImmediately() {
        registerComponentActivity()
        val (table, run) = tourFiveOpponentsState()
        var acted: Decision? = null
        runComposeUiTest {
            setContent {
                CompositionLocalProvider(LocalPixelRenderMode provides PixelRenderMode.Static) {
                    PixelTheme {
                        TableScreen(table, TableCallbacks(onAct = { acted = it }), run = run, initialRaising = true)
                    }
                }
            }
            mainClock.advanceTimeBy(TAP_GUARD_MS + 50L)
            waitForIdle()

            onNode(hasText("CANCEL").and(hasClickAction())).performClick()
            waitForIdle()

            // Immediate tap on FOLD within TAP_GUARD_MS must be ignored.
            onNode(hasText("FOLD").and(hasClickAction())).performClick()
            waitForIdle()
            assertNull(acted)

            // After TAP_GUARD_MS, FOLD works normally.
            mainClock.advanceTimeBy(TAP_GUARD_MS + 50L)
            waitForIdle()
            onNode(hasText("FOLD").and(hasClickAction())).performClick()
            waitForIdle()
            assertEquals(Decision.Fold, acted)
        }
    }

    @Test
    fun potLimitUsesMaxPresetInsteadOfAllIn() {
        registerComponentActivity()
        val base = ScreenshotScenes.holdemMidHand()
        val ploTurn = HumanTurn(
            legal = LegalActions(canFold = true, canCheck = false, toCall = 40, minRaiseTo = 80, maxRaiseTo = 260),
            pot = 180,
            bigBlind = 20,
            betThisRound = 0,
            stack = 1000,
        )
        val table = base.copy(variant = GameVariant.OMAHA, humanTurn = ploTurn)
        var acted: Decision? = null
        runComposeUiTest {
            setContent {
                CompositionLocalProvider(LocalPixelRenderMode provides PixelRenderMode.Static) {
                    PixelTheme {
                        TableScreen(table, TableCallbacks(onAct = { acted = it }), initialRaising = true)
                    }
                }
            }
            mainClock.advanceTimeBy(TAP_GUARD_MS + 50L)
            waitForIdle()

            onNode(hasText("ALL IN", substring = true)).assertDoesNotExist()
            onNode(hasText("MAX").and(hasClickAction())).assertIsDisplayed().performClick()
            waitForIdle()
            onNode(hasText("RAISE TO 260").and(hasClickAction())).assertIsDisplayed().performClick()
            waitForIdle()
            assertEquals(Decision.RaiseTo(260), acted)
        }
    }

    @Test
    fun shortStackMinEqualsMaxAllInShowsAllInButton() {
        registerComponentActivity()
        val base = ScreenshotScenes.holdemMidHand()
        val shortTurn = HumanTurn(
            legal = LegalActions(canFold = true, canCheck = false, toCall = 100, minRaiseTo = 150, maxRaiseTo = 150),
            pot = 300,
            bigBlind = 20,
            betThisRound = 0,
            stack = 150,
        )
        val table = base.copy(humanTurn = shortTurn)
        var acted: Decision? = null
        runComposeUiTest {
            setContent {
                CompositionLocalProvider(LocalPixelRenderMode provides PixelRenderMode.Static) {
                    PixelTheme {
                        TableScreen(table, TableCallbacks(onAct = { acted = it }))
                    }
                }
            }
            mainClock.advanceTimeBy(TAP_GUARD_MS + 50L)
            waitForIdle()

            onNode(hasText("ALL IN\n150").and(hasClickAction())).assertIsDisplayed().performClick()
            waitForIdle()
            assertEquals(Decision.AllIn, acted)
        }
    }

    // ---------------------------------------------------------------- Other table bars in Tour mode

    @Test
    fun tourOtherActionBarsFitOnSmallPhone() {
        registerComponentActivity()
        val run = RunUiState(ScreenshotScenes.tourRun(), RunScreen.Table)
        val waiting = ScreenshotScenes.holdemWaiting(PreAction.Check)
        val draw = ScreenshotScenes.drawWithHolds()
        val over = ScreenshotScenes.showdownWin().copy(phase = TablePhase.RunTableDone)

        runComposeUiTest {
            var state by mutableStateOf<TableUiState>(waiting)
            setContent {
                CompositionLocalProvider(LocalPixelRenderMode provides PixelRenderMode.Static) {
                    PixelTheme {
                        TableScreen(state, TableCallbacks(), run = run)
                    }
                }
            }
            val rootBottom = onRoot().fetchSemanticsNode().boundsInRoot.bottom
            val checkPre = onNode(hasText("CHECK").and(hasClickAction()))
            checkPre.assertIsDisplayed().assertHeightIsAtLeast(48.dp)
            assertWithinRoot(checkPre, rootBottom)

            runOnIdle { state = draw }
            waitForIdle()
            val drawBtn = onNode(hasText("DRAW", substring = true).and(hasClickAction()))
            drawBtn.assertIsDisplayed().assertHeightIsAtLeast(48.dp)
            assertWithinRoot(drawBtn, rootBottom)

            runOnIdle { state = over }
            waitForIdle()
            val overBtn = onNodeWithText("GAME OVER")
            overBtn.assertIsDisplayed().assertHeightIsAtLeast(48.dp)
            assertWithinRoot(overBtn, rootBottom)
        }
    }

    @Test
    fun preActionFoldAccessibilitySaysFoldNowWhileCheckFoldWaits() {
        registerComponentActivity()
        val base = ScreenshotScenes.holdemWaiting(selected = null)
        val freeCheck = base.copy(preAction = PreActionUi(toCall = 0, stack = 1000, selected = null))
        val facingBet = base.copy(preAction = PreActionUi(toCall = 60, stack = 1000, selected = null))

        runComposeUiTest {
            var state by mutableStateOf(freeCheck)
            setContent {
                CompositionLocalProvider(LocalPixelRenderMode provides PixelRenderMode.Static) {
                    PixelTheme { TableScreen(state, TableCallbacks()) }
                }
            }
            onNodeWithContentDescription("When it's your turn: check or fold").assertIsDisplayed()

            runOnIdle { state = facingBet }
            waitForIdle()
            onNodeWithContentDescription("Fold now").assertIsDisplayed()
        }
    }

    // ---------------------------------------------------------------- helpers

    private fun assertWithinRoot(node: SemanticsNodeInteraction, rootBottom: Float) {
        val bounds = node.fetchSemanticsNode().boundsInRoot
        assertTrue("Expected top >= 0, got $bounds", bounds.top >= 0f)
        assertTrue("Expected bottom (${bounds.bottom}) <= rootBottom ($rootBottom)", bounds.bottom <= rootBottom + 1f)
    }

    private fun tourFiveOpponentsState(): Pair<TableUiState, RunUiState> {
        val profiles = listOf(
            null,
            OpponentProfile("Byte-Sized Bob", 42L, BotStyle.LOOSE_CANNON, "Bio", "Beep."),
            OpponentProfile("Lady Dot", 1337L, BotStyle.ROCK, "Bio", "Trust."),
            OpponentProfile("Captain Chip", 2024L, BotStyle.MANIAC, "Bio", "Vibes."),
            OpponentProfile("Disco Fifi", 777L, BotStyle.CALLING_STATION, "Bio", "Dance."),
            OpponentProfile("Lucky Lou", 99L, BotStyle.SHARK, "Bio", "Easy."),
        )
        val names = listOf("You") + profiles.drop(1).map { it!!.name }
        val chips = listOf(1480, 920, 1210, 1650, 880, 1100)
        val hand = ScreenshotScenes.stackedHand(
            GameVariant.TEXAS_HOLDEM,
            names,
            chips,
            button = 0,
            holes = mapOf(0 to "Ah Kh"),
            board = "Ks 7h 2h Td 3c",
            handNumber = 12,
        )
        // Advance to human's turn facing a bet so FOLD, CALL, and RAISE are all legal.
        var guard = 0
        while (hand.toAct != null && hand.toAct != 0 && guard++ < 12) {
            val seat = hand.toAct!!
            val legal = hand.legalActions(seat)
            val minRaise = legal.minRaiseTo
            val d = if (seat == 3 && minRaise != null) Decision.RaiseTo(minRaise) else if (legal.canCheck) Decision.Check else Decision.Call
            hand.apply(seat, d)
        }
        val seat0 = hand.snapshot(0).seats[0]
        val turn = HumanTurn(hand.legalActions(0), hand.pot, hand.stakes.bigBlind, seat0.bet, seat0.chips)
        val table = TableStates.fromHand(hand, TableExtras(profiles = profiles, brainLabel = "HOUSE BOT"), humanTurn = turn)
        val spec = TableSpec.generate(7L, 8, Risk.HIGH, 1480).copy(variant = GameVariant.TEXAS_HOLDEM)
        val runState = RunState(
            seed = 7L,
            level = 8,
            phase = RunPhase.TABLE,
            table = spec,
            progress = TableProgress(chips, handsPlayed = 6),
            bankroll = 1480,
            stats = RunStats(),
            version = RunState.SAVE_VERSION,
        )
        return table to RunUiState(runState, RunScreen.Table, opponents = profiles)
    }
}
