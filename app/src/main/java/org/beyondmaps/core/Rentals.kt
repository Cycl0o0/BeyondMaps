package org.beyondmaps.core

/** What a shared vehicle is: the form factors of GBFS, as one calls them. */
enum class Ride { Bike, CargoBike, Scooter, Moped, Car, Other }

/** Vehicles of one sort at one spot. */
data class Fleet(val ride: Ride, val electric: Boolean, val count: Int)

/** Who rents them: one name for all the cities of a brand. */
data class Operator(val id: String, val name: String, val url: String?)

/**
 * Where a shared vehicle can be taken: a station and what it holds, or vehicles left in the street. Vehicles of one
 * operator a few metres apart are one spot.
 */
data class Rental(
    val id: String,
    val operator: Operator,
    val at: LatLon,
    /** A station's own name; null for vehicles in the street and for spots named only by a code. */
    val station: String?,
    val address: String?,
    /** What can be taken there now, the most numerous first. */
    val fleet: List<Fleet>,
    /** What it is for when it is empty: the icon of a station without a vehicle. */
    val ride: Ride,
    /** Free docks, when the station tells. */
    val docks: Int?,
    /** A real station, where vehicles are taken and left: shown even when empty. */
    val docked: Boolean,
    /** It rents at the moment. */
    val open: Boolean,
    /** The operator's own link to it, else to its service. */
    val link: String?,
) {
    val count: Int get() = fleet.sumOf { it.count }
}

object Rentals {
    /**
     * The nearest spot of each operator for each sort of vehicle it has there, the nearest first: what one would walk to.
     * A spot that is the nearest for two sorts comes once. Empty stations and closed ones do not count.
     */
    fun nearest(all: List<Rental>, here: LatLon): List<Rental> {
        val best = HashMap<Pair<String, Ride>, Pair<Rental, Double>>()
        for (r in all) {
            if (!r.open) continue
            val d = Geodesy.quick(here, r.at)
            for (ride in r.fleet.map { it.ride }.distinct()) {
                val key = r.operator.id to ride
                if (best[key].let { it == null || d < it.second }) best[key] = r to d
            }
        }
        return best.values.sortedBy { it.second }.map { it.first }.distinctBy { it.id }
    }

    /** Words a map or a service gives a station of shared bikes: `bicycle-share`, « Vélos en libre-service »… */
    private val STATION = listOf(
        "bicycle-share", "bicycle_share", "bike-share", "bike share", "bikeshare", "bicycle shar", "bicycle rental", "bicycle_rental", "bicycle-rental",
        "bike rental", "bike_rental", "velo en libre", "velos en libre", "location de velo",
    )

    fun isStation(words: String?): Boolean = words?.folded()?.let { t -> STATION.any { it in t } } == true

    /** How far a station may be from the place that stands for it: a few steps, or a little more under the same name. */
    const val NEAR_M = 35.0
    const val NAMED_M = 90.0

    /** The station a place of the map or of a search stands for; null when no operator's feed has one there. */
    fun station(all: List<Rental>, at: LatLon, name: String?): Rental? =
        all.asSequence()
            .filter { it.docked }
            .map { it to Geodesy.quick(it.at, at) }
            .filter { (r, d) -> d <= NEAR_M || d <= NAMED_M && name != null && r.station != null && Agreement.similarity(r.station, name) >= 0.6 }
            .minByOrNull { it.second }?.first

    /** A station's name, unless it is only a code: `saintelune_parking_Arceau_20417_zidSIL01K4Q`. */
    fun name(text: String?): String? {
        val t = text?.trim()?.replace(Regex("""\s*\(\d+\)$"""), "")?.takeIf { it.isNotEmpty() } ?: return null
        if (' ' !in t && ('_' in t || t.length > 24 || t.any { it.isDigit() } && t.count { it.isLetter() } < 3)) return null
        return t
    }
}
