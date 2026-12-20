package org.beyondmaps.core

import java.time.Instant

/**
 * The greenhouse gases of a way, in grams of CO₂ equivalent, as ADEME's Impact CO2 counts them (Base Empreinte): what
 * the vehicle burns and what its energy cost upstream, without making the vehicle; per traveller, and for a car with
 * only its driver. The figures are the comparator's of December 2026, per kilometre.
 */
object Emissions {
    /** What the car of whoever uses the app runs on. */
    enum class Car { Combustion, Electric }

    /** ADEME's "voiture thermique" (a mid-sized diesel) and "voiture électrique". */
    fun car(car: Car): Double = if (car == Car.Electric) 19.343 else 176.894

    /** Per traveller and kilometre, for a mode of MOTIS; null where ADEME has no figure, as for ferries. */
    fun of(mode: String): Double? = when (mode) {
        "WALK", "FOOT", "BIKE", "BICYCLE" -> 0.0
        "TRAM", "CABLE_CAR", "AERIAL_LIFT", "AREAL_LIFT", "FUNICULAR" -> 3.8
        "SUBWAY", "METRO" -> 4.2
        // City buses: ADEME's bus, which burns fuel; an electric one is ten times less.
        "BUS", "ODM", "FLEX" -> 113.5
        "COACH" -> 33.14
        "SUBURBAN" -> 6.6
        "RAIL", "REGIONAL_RAIL", "REGIONAL_FAST_RAIL" -> 22.9
        "LONG_DISTANCE", "NIGHT_RAIL" -> 5.8
        "HIGHSPEED_RAIL" -> 2.3
        "AIRPLANE" -> 123.2
        "RIDE_SHARING" -> 88.447
        "CAR" -> 176.894
        else -> null
    }

    /** The grams of a route; null when a part of it has no figure. */
    fun of(route: Route, car: Car): Double? = when (route.mode) {
        TravelMode.Drive -> route.distanceM / 1000 * car(car)
        TravelMode.Walk, TravelMode.Cycle -> 0.0
        TravelMode.Transit -> route.legs.sumOf { leg -> (of(leg.mode) ?: return null) * (leg.distanceM ?: Geodesy.length(leg.geometry)) / 1000 }
    }

    /** Driving 20 km/h slower where 130 is allowed: how far that is, the time it costs and the grams it saves. */
    data class Slower(val meters: Double, val seconds: Double, val grams: Double)

    /**
     * What going at 110 rather than 130 would change on a drive, as the awareness message says: a fifth of the fuel
     * there. Null when less than 5 km of it may be driven at 130.
     */
    fun slower(route: Route, car: Car): Slower? {
        if (route.mode != TravelMode.Drive) return null
        var meters = 0.0
        for (s in route.limits) if (s.value >= 125 && s.to < route.geometry.size) meters += Geodesy.length(route.geometry.subList(s.from, s.to + 1))
        if (meters < 5_000) return null
        return Slower(meters, meters / (110 / 3.6) - meters / (130 / 3.6), meters / 1000 * car(car) * 0.2)
    }

    /** How long a route takes from [now], waiting included; its own duration when it is for another time. */
    fun total(route: Route, now: Instant?): Double =
        now?.let { n -> route.arrival?.let { (it.epochSecond - n.epochSecond).toDouble() } }?.takeIf { it > 0 } ?: route.durationS

    /** Not much longer than [than]: half as long again, and ten minutes. */
    fun reasonable(route: Route, than: Route, now: Instant?): Boolean = total(route, now) <= total(than, now) * 1.5 + 600

    /**
     * Of the other ways of going, the one that emits least, among those not much longer than the drive, when it saves a
     * fifth of its grams and at least a hundred. The faster of two that emit the same.
     */
    fun greener(drive: Route, others: List<Route>, car: Car, now: Instant?): Pair<Route, Double>? {
        val grams = of(drive, car) ?: return null
        return others.filter { it.mode != TravelMode.Drive && reasonable(it, drive, now) }
            .mapNotNull { r -> of(r, car)?.let { r to it } }
            .filter { (_, g) -> g <= grams * 0.8 && grams - g >= 100 }
            .minWithOrNull(compareBy<Pair<Route, Double>>({ it.second }, { total(it.first, now) }))
    }

    /** The message for a drive, as the decree of 2022 had them, followed by `#SeDéplacerMoinsPolluer`. */
    enum class Hint { Slower, Short, Transit, Share }

    fun hint(drive: Route, transit: Route?, car: Car, now: Instant?): Hint = when {
        slower(drive, car) != null -> Hint.Slower
        drive.distanceM < 5_000 -> Hint.Short
        transit != null && reasonable(transit, drive, now) -> Hint.Transit
        else -> Hint.Share
    }
}
