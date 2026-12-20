package org.beyondmaps.core

import java.time.Instant

enum class TravelMode { Drive, Transit, Walk, Cycle }

/** Who computed a route. */
enum class Router(val label: String, val service: Service?) {
    Mapbox("Mapbox", Service.Mapbox),
    Here("HERE", Service.Here),
    TomTom("TomTom", Service.TomTom),
    Esri("Esri", Service.Esri),
    Valhalla("Valhalla", null),
    Transitous("Transitous", null),
}

/** A maneuver in Mapbox's words (`turn` + `slight left`), which the other routers are translated to. */
data class Maneuver(val type: String, val modifier: String? = null, val exit: Int? = null)

/** A lane before a maneuver. [use] is the indication to follow in it, null when the lane does not serve the route. */
data class Lane(val indications: List<String>, val use: String?)

/** What to say, and how many meters before the end of the step. */
data class Prompt(val beforeM: Double, val text: String)

data class Step(
    val instruction: String,
    val maneuver: Maneuver,
    val distanceM: Double,
    val durationS: Double,
    /** Where the maneuver is. */
    val at: LatLon,
    /** The road the maneuver leads onto, for the banner. */
    val road: String? = null,
    /** What the signs say there, or the direction, when the service gives it. */
    val sign: String? = null,
    val bearingAfter: Double? = null,
    /** `ferry`, `pushing bike`… when it is not the mode of the route. */
    val travel: String? = null,
    val prompts: List<Prompt> = emptyList(),
    /** The lanes just before the maneuver that starts this step. */
    val lanes: List<Lane> = emptyList(),
)

/** A value holding between two points of a route's line. */
data class Span<T>(val from: Int, val to: Int, val value: T)

enum class Congestion { Unknown, Low, Moderate, Heavy, Severe }

data class Toll(val amount: Double, val currency: String)

data class Incident(
    val at: LatLon,
    val kind: String,
    val text: String,
    val delayS: Double? = null,
    val line: List<LatLon> = emptyList(),
    val road: String? = null,
    val until: Instant? = null,
)

/** What a service says of a way: how long, and how far. */
data class Eta(val router: Router, val durationS: Double, val distanceM: Double)

/** The answer a route came from, kept for the length of a trip: the Navigation SDK is started with it. */
class RawDirections(val json: String, val url: String, val index: Int)

data class Route(
    val mode: TravelMode,
    val router: Router,
    val distanceM: Double,
    val durationS: Double,
    val summary: String,
    val geometry: List<LatLon>,
    val steps: List<Step>,
    /** How long it usually takes at this hour. */
    val typicalS: Double? = null,
    /** Public transport: the walks and rides, in order. */
    val legs: List<Leg> = emptyList(),
    val departure: Instant? = null,
    val arrival: Instant? = null,
    val congestion: List<Span<Congestion>> = emptyList(),
    /** Speed limits, in km/h. */
    val limits: List<Span<Double>> = emptyList(),
    val hasToll: Boolean = false,
    val hasFerry: Boolean = false,
    val toll: Toll? = null,
    val incidents: List<Incident> = emptyList(),
    val notices: List<String> = emptyList(),
    val raw: RawDirections? = null,
    /** By bike, the way that keeps to cycle paths and small streets, rather than the quickest. */
    val quiet: Boolean = false,
    /** Every service that gives this same way, its own first, with how long and how far each says it is. */
    val said: List<Eta> = emptyList(),
) {
    val transfers: Int get() = (legs.count { !it.isWalk } - 1).coerceAtLeast(0)

    /** When one would arrive, leaving now where the route has no timetable. */
    fun arrivalAt(now: Instant): Instant = arrival ?: now.plusSeconds(durationS.toLong())
}

/** Stretches of equal value along a line, from one value per segment. */
fun <T> spans(values: List<T>): List<Span<T>> {
    val out = ArrayList<Span<T>>()
    var start = 0
    for (i in 1..values.size) {
        if (i == values.size || values[i] != values[start]) {
            out += Span(start, i, values[start])
            start = i
        }
    }
    return out
}

// ----- Public transport -----

data class StopVisit(
    val name: String,
    val position: LatLon,
    val stopId: String?,
    /** Expected time, real-time when there is any. */
    val time: Instant?,
    val scheduled: Instant?,
    val platform: String? = null,
)

/** One part of a public transport trip: a walk or a ride. */
data class Leg(
    /** MOTIS's mode: WALK, BUS, TRAM, SUBWAY… */
    val mode: String,
    val line: String?,
    val headsign: String?,
    val agency: String?,
    val from: StopVisit,
    val to: StopVisit,
    val departure: Instant,
    val arrival: Instant,
    val scheduledDeparture: Instant?,
    val realtime: Boolean,
    val cancelled: Boolean,
    /** Stops between boarding and leaving. */
    val stops: List<StopVisit>,
    val distanceM: Double?,
    val color: Int?,
    val textColor: Int?,
    val geometry: List<LatLon>,
    val tripId: String?,
    /** What its network says of it, what changes the ride first. */
    val told: List<Told> = emptyList(),
) {
    val isWalk: Boolean get() = mode == "WALK" || mode == "FOOT"
    val kind: Kind? get() = transitKind(mode)
    val seconds: Double get() = (arrival.epochSecond - departure.epochSecond).coerceAtLeast(0).toDouble()

    /** Minutes late, negative when early; null without real-time data. */
    val delay: Int? get() = delay(realtime, departure, scheduledDeparture)
}

data class Departure(
    val stop: StopVisit,
    val mode: String,
    val line: String?,
    val headsign: String?,
    val time: Instant,
    val scheduled: Instant?,
    val realtime: Boolean,
    val cancelled: Boolean,
    val color: Int?,
    val textColor: Int?,
    val agency: String?,
    val tripId: String?,
    /** What its network says of the line and of the stop. */
    val alerts: List<Alert> = emptyList(),
) {
    val kind: Kind? get() = transitKind(mode)
    val delay: Int? get() = delay(realtime, time, scheduled)
}

private fun delay(realtime: Boolean, expected: Instant, scheduled: Instant?): Int? =
    if (realtime && scheduled != null) ((expected.epochSecond - scheduled.epochSecond) / 60).toInt() else null

/** The kind of vehicle behind a MOTIS mode; null for walks and what has no icon of its own. */
fun transitKind(mode: String): Kind? = when (mode) {
    "BUS", "COACH", "ODM", "FLEX", "RIDE_SHARING" -> Kind.Bus
    "TRAM" -> Kind.Tram
    "SUBWAY", "METRO" -> Kind.Metro
    "RAIL", "REGIONAL_RAIL", "REGIONAL_FAST_RAIL", "LONG_DISTANCE", "NIGHT_RAIL", "HIGHSPEED_RAIL", "SUBURBAN" -> Kind.Rail
    "FERRY" -> Kind.Ferry
    "AIRPLANE" -> Kind.Airport
    "CABLE_CAR", "AERIAL_LIFT", "FUNICULAR", "AREAL_LIFT" -> Kind.Tram
    else -> null
}
