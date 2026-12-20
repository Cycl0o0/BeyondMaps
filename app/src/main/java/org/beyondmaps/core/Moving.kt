package org.beyondmaps.core

import java.time.Instant

/**
 * A vehicle of public transport between two stops: at the times its network gives, or without its live data at those of
 * its timetable (Transitous's `map/trips`).
 */
data class Moving(
    val tripId: String,
    val line: String?,
    /** MOTIS's mode: TRAM, BUS… */
    val mode: String,
    val color: Int?,
    val textColor: Int?,
    val from: StopVisit,
    val to: StopVisit,
    val departure: Instant,
    val arrival: Instant,
    val realtime: Boolean,
    /** The way between the two stops. */
    val path: List<LatLon>,
) {
    val kind: Kind? get() = transitKind(mode)
}

/** A vehicle where it is at a moment, and which way it faces; [stopped] at a stop. */
data class Vehicle(val segment: Moving, val at: LatLon, val bearing: Double, val stopped: Boolean)

object Vehicles {
    /** How long before it leaves a run not yet started shows at its first stop. */
    private const val EARLY_S = 90L

    /**
     * Where each run of [segments] is at [t]. Between two stops it is along the way, as far as the time gone since it
     * left; between two segments it waits at the stop; one not yet started shows at its first stop shortly before it
     * leaves, and one over is gone.
     */
    fun at(segments: List<Moving>, t: Instant): List<Vehicle> = segments.groupBy { it.tripId }.values.mapNotNull { run ->
        val sorted = run.sortedBy { it.departure }
        val now = sorted.firstOrNull { !t.isBefore(it.departure) && !t.isAfter(it.arrival) }
        if (now != null) return@mapNotNull along(now, t)
        val before = sorted.lastOrNull { !t.isBefore(it.arrival) }
        val after = sorted.firstOrNull { t.isBefore(it.departure) }
        when {
            before != null && after != null -> Vehicle(before, before.path.lastOrNull() ?: return@mapNotNull null, heading(before.path, before.path.size - 2), true)
            before == null && after != null && after.departure.epochSecond - t.epochSecond <= EARLY_S ->
                Vehicle(after, after.path.firstOrNull() ?: return@mapNotNull null, heading(after.path, 0), true)
            else -> null
        }
    }

    /** Along the way of [m], as far as the share of its time gone at [t]. */
    private fun along(m: Moving, t: Instant): Vehicle? {
        val path = m.path
        if (path.isEmpty()) return null
        if (path.size == 1) return Vehicle(m, path[0], 0.0, true)
        val total = (m.arrival.toEpochMilli() - m.departure.toEpochMilli()).coerceAtLeast(1)
        val share = ((t.toEpochMilli() - m.departure.toEpochMilli()).toDouble() / total).coerceIn(0.0, 1.0)
        val lengths = DoubleArray(path.size - 1) { Geodesy.quick(path[it], path[it + 1]) }
        var left = lengths.sum() * share
        for (i in lengths.indices) {
            if (left <= lengths[i] || i == lengths.lastIndex) {
                val f = if (lengths[i] > 0) (left / lengths[i]).coerceIn(0.0, 1.0) else 0.0
                return Vehicle(m, Geodesy.between(path[i], path[i + 1], f), heading(path, i), share <= 0.0 || share >= 1.0)
            }
            left -= lengths[i]
        }
        return null
    }

    /** Which way the way goes from its point [i]. */
    private fun heading(path: List<LatLon>, i: Int): Double {
        if (path.size < 2) return 0.0
        val k = i.coerceIn(0, path.size - 2)
        return Geodesy.bearing(path[k], path[k + 1])
    }
}
