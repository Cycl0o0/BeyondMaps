package org.beyondmaps.wear

import org.beyondmaps.link.Stage
import org.beyondmaps.link.Turn
import org.beyondmaps.link.WatchGuidance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HeardTest {
    private val now = 1_800_000_000_000L

    private fun g(trip: Long, said: Int, turn: Turn = Turn.Right, made: Long = now) = WatchGuidance(
        trip = trip, stage = Stage.OnRoute, step = said, text = "Rue Sainte-Catherine", instruction = "", arrival = "13:42",
        left = "12 min", distance = "4.3 km", toNextM = 120.0, said = said, turn = turn, made = made,
    )

    @Test
    fun `each new prompt taps once, in its direction`() {
        var heard = Heard(0, 0)
        val taps = listOf(g(1, 0), g(1, 1, Turn.Right), g(1, 1, Turn.Right), g(1, 2, Turn.Left), g(1, 3, Turn.Arrive)).map { x ->
            heard.next(x, quiet = false, now = now).also { heard = it.second }.first
        }
        assertEquals(listOf(null, Turn.Right, null, Turn.Left, Turn.Arrive), taps)
    }

    @Test
    fun `what was said before the app looked is not felt again`() {
        val (turn, heard) = Heard(0, 0).next(g(1, 5), quiet = true, now = now)
        assertNull(turn)
        assertEquals(Heard(1, 5), heard)
        // The next one is.
        assertEquals(Turn.Left, heard.next(g(1, 6, Turn.Left), quiet = false, now = now).first)
    }

    @Test
    fun `a prompt that arrives long after is not tapped`() {
        val (turn, heard) = Heard(1, 2).next(g(1, 3, made = now - 60_000), quiet = false, now = now)
        assertNull(turn)
        assertEquals(Heard(1, 3), heard)
    }

    @Test
    fun `a new trip starts counting again`() {
        val (turn, heard) = Heard(1, 9).next(g(2, 1, Turn.Ahead), quiet = false, now = now)
        assertEquals(Turn.Ahead, turn)
        assertEquals(Heard(2, 1), heard)
    }
}
