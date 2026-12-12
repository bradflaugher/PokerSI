package com.bradflaugher.pokersi.ui.screens

import com.bradflaugher.pokersi.game.SeatUi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OpponentArcTest {
    private fun seat(n: Int) = SeatUi(
        seat = n,
        name = "Seat $n",
        profile = null,
        chips = 1000,
        bet = 0,
        folded = false,
        allIn = false,
        busted = false,
        isDealer = false,
        isToAct = false,
        cards = emptyList(),
    )

    @Test
    fun oneToThreeOpponentsSitInSingleCrown() {
        for (count in 1..3) {
            val seats = (1..count).map(::seat)
            val arc = opponentArc(seats)
            assertEquals(seats, arc.crown)
            assertNull(arc.flanks)
        }
    }

    @Test
    fun fourOpponentsFormClockwiseHorseshoe() {
        val seats = (1..4).map(::seat)
        val arc = opponentArc(seats)
        // Clockwise from bottom human: left flank (1) -> top-left (2) -> top-right (3) -> right flank (4).
        assertEquals(listOf(2, 3), arc.crown.map { it.seat })
        assertEquals(1 to 4, arc.flanks?.let { it.first.seat to it.second.seat })
    }

    @Test
    fun fiveOpponentsFormClockwiseHorseshoe() {
        val seats = (1..5).map(::seat)
        val arc = opponentArc(seats)
        // Clockwise from bottom human: left flank (1) -> top (2, 3, 4) -> right flank (5).
        assertEquals(listOf(2, 3, 4), arc.crown.map { it.seat })
        assertEquals(1 to 5, arc.flanks?.let { it.first.seat to it.second.seat })
    }
}
