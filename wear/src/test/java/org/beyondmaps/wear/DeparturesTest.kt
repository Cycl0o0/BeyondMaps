package org.beyondmaps.wear

import org.beyondmaps.link.WatchBoard
import org.beyondmaps.link.WatchLine
import org.beyondmaps.palette.Palettes
import org.junit.Assert.assertEquals
import org.junit.Test

class DeparturesTest {
    private val night = Palettes.default.night
    private val now = 1_800_000_000_000L - 1_800_000_000_000L % 60_000 + 20_000
    private fun min(n: Double) = now + (n * 60_000).toLong()

    private val board = WatchBoard(
        stop = "Éclipses", distance = "120 m", made = now,
        lines = listOf(
            WatchLine("C", 0xFFD6007E.toInt(), null, "Noctiluques", listOf(min(4.5), min(12.0))),
            WatchLine("B", null, null, "Trois-Comètes", listOf(min(-0.2), min(9.0))),
            WatchLine("15", 0xFF00A0E1.toInt(), 0xFF000000.toInt(), "Gare de Sainte-Lune", listOf(min(-2.0), min(75.0))),
        ),
    )

    @Test
    fun `the line leaving first is on top, a tram still there is about to leave`() {
        val rows = Departures.rows(board, now, 3, night)
        assertEquals(listOf("B", "C", "15"), rows.map { it.line })
        assertEquals(Departures.Wait.Now, rows[0].wait)
        assertEquals(Departures.Wait.Minutes(4), rows[1].wait)
        assertEquals(Departures.Wait.At(min(75.0)), rows[2].wait)
        // A line without colors takes the accent of the theme, and what is read on it.
        assertEquals(night.action, rows[0].ground)
        assertEquals(night.onAction, rows[0].ink)
    }

    @Test
    fun `minutes later, the counts have gone down and the gone ones give way`() {
        // Half a minute after its time, a tram is still there.
        assertEquals(Departures.Wait.Now, Departures.rows(board, min(5.0), 1, night).single().wait)
        val rows = Departures.rows(board, min(5.5), 2, night)
        assertEquals(listOf("B", "C"), rows.map { it.line })
        assertEquals(Departures.Wait.Minutes(3), rows[0].wait)
        assertEquals(Departures.Wait.Minutes(6), rows[1].wait)
    }

    @Test
    fun `minutes are whole, rounded down`() {
        assertEquals(Departures.Wait.Minutes(2), Departures.wait(min(2.99), now))
        assertEquals(Departures.Wait.Now, Departures.wait(min(0.99), now))
        assertEquals(Departures.Wait.Minutes(59), Departures.wait(min(59.5), now))
    }

    @Test
    fun `the tile is drawn each minute until the last departure, and no further`() {
        val moments = Departures.moments(board, now)
        assertEquals(now, moments.first())
        assertEquals(40, moments.size)
        assertEquals(60_000L, moments[2] - moments[1])
        assertEquals(0L, moments[1] % 60_000)
        val short = board.copy(lines = listOf(board.lines[0]))
        assertEquals(13, Departures.moments(short, now).size)
        assertEquals(listOf(now), Departures.moments(null, now))
    }
}
