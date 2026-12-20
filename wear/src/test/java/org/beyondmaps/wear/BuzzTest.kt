package org.beyondmaps.wear

import org.beyondmaps.link.Turn
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class BuzzTest {
    /** The taps of a pattern: its odd entries. */
    private fun taps(turn: Turn) = Buzz.pattern(turn).filterIndexed { i, _ -> i % 2 == 1 }

    @Test
    fun `each way is felt differently`() {
        assertEquals(3, taps(Turn.Right).size)
        assertEquals(2, taps(Turn.Left).size)
        assertEquals(1, taps(Turn.Ahead).size)
        assertEquals(Turn.entries.size, Turn.entries.map { Buzz.pattern(it).toList() }.toSet().size)
        // Right is quick, left is long.
        assertNotEquals(taps(Turn.Right).max(), taps(Turn.Left).min())
        assert(taps(Turn.Right).max() < taps(Turn.Left).min())
    }
}
