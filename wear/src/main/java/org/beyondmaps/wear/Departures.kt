package org.beyondmaps.wear

import org.beyondmaps.link.WatchBoard
import org.beyondmaps.palette.Shades
import org.beyondmaps.palette.WHITE

/** What the tile shows of a board, at one moment: it is drawn ahead, minute by minute, and counts down by itself. */
object Departures {
    /** How long until a departure: about to leave, some minutes, or a time of the clock beyond the hour. */
    sealed interface Wait {
        data object Now : Wait
        data class Minutes(val n: Int) : Wait
        data class At(val millis: Long) : Wait
    }

    data class Row(val line: String, val ground: Int, val ink: Int, val towards: String, val wait: Wait)

    /** A departure stays on the board for half a minute after its time: the tram is often still there. */
    const val GRACE_MS = 30_000L

    /**
     * The lines that can still be taken at [at], the one leaving first at the top: [most] of them. A line without a color of
     * its own takes the accent of the theme.
     */
    fun rows(board: WatchBoard, at: Long, most: Int, shades: Shades): List<Row> =
        board.lines.mapNotNull { line -> line.times.firstOrNull { it >= at - GRACE_MS }?.let { line to it } }
            .sortedBy { it.second }
            .take(most)
            .map { (line, time) -> Row(line.line, line.color ?: shades.action, line.textColor ?: if (line.color == null) shades.onAction else WHITE, line.towards, wait(time, at)) }

    /** Whole minutes, rounded down as at the stops: « 3 min » is three minutes at least. */
    fun wait(time: Long, at: Long): Wait {
        val minutes = (time - at).floorDiv(60_000L)
        return when {
            minutes <= 0 -> Wait.Now
            minutes < 60 -> Wait.Minutes(minutes.toInt())
            else -> Wait.At(time)
        }
    }

    /**
     * The moments the tile changes: [now], then each minute until the last departure has left, [most] at most. The last
     * one lasts.
     */
    fun moments(board: WatchBoard?, now: Long, most: Int = 40): List<Long> {
        val last = board?.lines?.flatMap { it.times }?.maxOrNull() ?: return listOf(now)
        val start = now - now.mod(60_000L)
        val count = ((last + GRACE_MS - start) / 60_000L + 1).toInt().coerceIn(1, most)
        return List(count) { if (it == 0) now else start + it * 60_000L }
    }

    /** A board older than this is asked again when the tile is looked at. */
    const val STALE_MS = 90_000L
}
