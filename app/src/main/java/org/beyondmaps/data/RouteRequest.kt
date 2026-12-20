package org.beyondmaps.data

import org.beyondmaps.core.LatLon
import org.beyondmaps.core.TravelMode
import java.time.Instant

enum class Avoid { Tolls, Motorways, Ferries }

sealed interface Timing {
    data object Now : Timing
    data class DepartAt(val at: Instant) : Timing
    data class ArriveBy(val at: Instant) : Timing
}

data class RouteRequest(
    /** Origin, stops, destination. */
    val stops: List<LatLon>,
    val mode: TravelMode,
    val avoid: Set<Avoid> = emptySet(),
    val timing: Timing = Timing.Now,
    val alternatives: Boolean = true,
    /** Where the person is heading, when they are already moving: a new route should not start with a U-turn. */
    val bearing: Double? = null,
    val language: String,
    val imperial: Boolean = false,
    /** By bike: away from the cars, on cycle paths and small streets, even a little longer. */
    val quiet: Boolean = false,
) {
    val origin: LatLon get() = stops.first()
    val destination: LatLon get() = stops.last()
}
