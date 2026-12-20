package org.beyondmaps.ui

import org.beyondmaps.core.Alerts
import org.beyondmaps.core.Departure
import org.beyondmaps.core.Geodesy
import org.beyondmaps.core.LatLon
import org.beyondmaps.core.folded
import java.time.Instant

/** The departures of a stop as the home card and the widget show them: the nearest stop, its lines in order. */
object Boards {
    /** The nearest stop that has departures, its lines with their next times. */
    fun near(list: List<Departure>, here: LatLon, lines: (List<Departure>) -> List<LineBoard> = ::lines): Board? {
        val stop = list.groupBy { it.stop.name.folded() }.values.minByOrNull { g -> g.minOf { Geodesy.quick(it.stop.position, here) } } ?: return null
        val first = stop.minBy { Geodesy.quick(it.stop.position, here) }
        return Board(first.stop.name, first.stop.position, first.stop.stopId, lines(stop))
    }

    fun lines(list: List<Departure>): List<LineBoard> = list.groupBy { (it.line ?: it.mode) to it.headsign?.folded() }.values
        .map { g ->
            // What is said holds for the vehicles one may still take: those of the next hour.
            val from = minOf(Instant.now(), g[0].time)
            val ride = Alerts.Ride(g.map { it.stop.name }.distinct(), g[0].headsign, from, maxOf(g[0].time, from.plusSeconds(3600)))
            LineBoard(g[0].line, g[0].kind, g[0].color, g[0].textColor, g[0].headsign, g, Alerts.sort(g.flatMap { it.alerts }, ride))
        }
        .sortedWith(compareBy({ it.line?.length ?: 9 }, { it.line.orEmpty() }, { it.headsign.orEmpty() }))
}
