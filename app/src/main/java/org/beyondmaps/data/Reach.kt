package org.beyondmaps.data

import kotlinx.serialization.json.JsonElement
import org.beyondmaps.core.Bounds
import org.beyondmaps.core.Geodesy
import org.beyondmaps.core.LatLon
import org.beyondmaps.core.TravelMode
import org.beyondmaps.core.folded

/** A stop of public transport one can be at, and how long it takes to be there. */
data class Reached(val name: String, val at: LatLon, val minutes: Int, val modes: List<String>, val importance: Double)

/** How far one gets. By road, areas; by public transport, stops, and what is within a walk of them. */
data class Reach(
    val from: LatLon,
    val mode: TravelMode,
    /** Minutes of each band, the nearest first. */
    val bands: List<Int>,
    /** The outlines of each band, in the order of [bands]. */
    val areas: List<List<List<LatLon>>> = emptyList(),
    val stops: List<Reached> = emptyList(),
) {
    val bounds: Bounds? get() = if (areas.isNotEmpty()) Bounds.of(areas.flatten().flatten()) else Bounds.of(stops.map { it.at } + from)
}

/** Where one can go in a given time: Mapbox's isochrones by road, Transitous's timetables by public transport. */
class ReachFinder(private val http: Http, private val quota: Quota, private val mapbox: String, private val transit: Transitous) {

    suspend fun find(from: LatLon, mode: TravelMode, minutes: Int): Reach {
        val bands = listOf(minutes / 3, minutes * 2 / 3, minutes)
        if (mode == TravelMode.Transit) return Reach(from, mode, bands, stops = tidy(transit.reachable(from, minutes)))
        if (mapbox.isEmpty()) throw ServiceException(Failure.NoKey, MapboxPlaces.NAME)
        quota.spend(Product.MapboxIsochrone)
        val profile = when (mode) { TravelMode.Walk -> "walking"; TravelMode.Cycle -> "cycling"; else -> "driving-traffic" }
        val answer = http.json(MapboxPlaces.NAME, Http.get(
            "${MapboxPlaces.BASE}/isochrone/v1/mapbox/$profile/${from.lonLat()}", mapOf("contours_minutes" to bands.joinToString(","), "polygons" to "true", "denoise" to "0.3", "access_token" to mapbox),
        ), mapbox)
        return Reach(from, mode, bands, areas = areas(answer, bands))
    }

    companion object {
        internal fun areas(answer: JsonElement, bands: List<Int>): List<List<List<LatLon>>> = bands.map { band ->
            answer["features"].list.filter { it["properties"]["contour"].int == band }.flatMap { f ->
                val g = f["geometry"]
                val rings = if (g["type"].str == "MultiPolygon") g["coordinates"].list.flatMap { it.list } else g["coordinates"].list
                rings.map { ring -> ring.list.mapNotNull { it.lonLat } }.filter { it.size > 3 }
            }
        }

        /** The stops of one place once, as soon as one can be there. */
        internal fun tidy(all: List<Reached>): List<Reached> {
            val kept = HashMap<String, MutableList<Reached>>()
            for (r in all.sortedBy { it.minutes }) {
                val same = kept.getOrPut(r.name.folded()) { ArrayList() }
                val i = same.indexOfFirst { Geodesy.quick(it.at, r.at) < 300 }
                if (i < 0) same += r else same[i] = same[i].copy(modes = (same[i].modes + r.modes).distinct(), importance = maxOf(same[i].importance, r.importance))
            }
            return kept.values.flatten().sortedBy { it.minutes }
        }
    }
}
