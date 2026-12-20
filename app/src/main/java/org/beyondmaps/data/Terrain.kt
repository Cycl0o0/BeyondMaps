package org.beyondmaps.data

import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.beyondmaps.core.Bounds
import org.beyondmaps.core.Geodesy
import org.beyondmaps.core.Incident
import org.beyondmaps.core.LatLon

/** Heights along a route: meters from its start, and meters above the sea. */
data class Profile(val points: List<Pair<Double, Double>>) {
    /** Meters climbed and descended, small wobbles of the terrain model left out. */
    val climb: Double
    val descent: Double
    val min = points.minOf { it.second }
    val max = points.maxOf { it.second }

    init {
        var up = 0.0
        var down = 0.0
        var anchor = points.first().second
        for ((_, h) in points) {
            val d = h - anchor
            if (d >= 2.5) up += d else if (d <= -2.5) down -= d else continue
            anchor = h
        }
        climb = up
        descent = down
    }
}

/** Esri's elevation service. */
class Terrain(private val http: Http, private val quota: Quota, private val key: String) {
    val available get() = key.isNotEmpty()

    suspend fun at(point: LatLon): Double? {
        quota.spend(Product.EsriElevation)
        return http.esri(key, "$BASE/at-point", mapOf("lon" to "${point.lon}", "lat" to "${point.lat}"))["result"]["point"]["z"].num
    }

    /** A profile of up to 100 points. The service takes points within 50 km of one another: longer routes have none. */
    suspend fun profile(line: List<LatLon>): Profile? {
        val box = Bounds.of(line) ?: return null
        if (Geodesy.quick(LatLon(box.south, box.west), LatLon(box.north, box.east)) > 48_000) return null
        val total = Geodesy.length(line)
        if (total < 200) return null
        val count = (total / 60).toInt().coerceIn(12, 100)
        val samples = sample(line, count)
        quota.spend(Product.EsriElevation, count)
        val body = buildJsonObject {
            put("f", "json")
            putJsonArray("coordinates") { samples.forEach { (_, p) -> addJsonArray { add(p.lon); add(p.lat) } } }
        }
        if (key.isEmpty()) throw ServiceException(Failure.NoKey, EsriPlaces.NAME)
        val answer = checked(http.json(EsriPlaces.NAME, Http.post("$BASE/at-many-points", body, headers = mapOf("X-Esri-Authorization" to "Bearer $key")), key))
        val heights = answer["result"]["points"].list.map { it["z"].num }
        if (heights.size != samples.size || heights.any { it == null }) return null
        return Profile(samples.mapIndexed { i, (at, _) -> at to heights[i]!! })
    }

    companion object {
        private const val BASE = "https://elevation-api.arcgis.com/arcgis/rest/services/elevation-service/v1/elevation"

        /** [count] points evenly spaced along a line, with their distance from its start. */
        internal fun sample(line: List<LatLon>, count: Int): List<Pair<Double, LatLon>> {
            val total = Geodesy.length(line)
            val out = ArrayList<Pair<Double, LatLon>>(count)
            var i = 0
            var before = 0.0
            for (k in 0 until count) {
                val target = total * k / (count - 1)
                while (i < line.size - 2 && before + Geodesy.quick(line[i], line[i + 1]) < target) {
                    before += Geodesy.quick(line[i], line[i + 1])
                    i++
                }
                val length = Geodesy.quick(line[i], line[i + 1])
                out += target to Geodesy.between(line[i], line[i + 1], if (length == 0.0) 0.0 else ((target - before) / length).coerceIn(0.0, 1.0))
            }
            return out
        }
    }
}

/** TomTom's traffic incidents in an area. */
class TrafficIncidents(private val http: Http, private val quota: Quota, private val key: String, private val language: () -> String) {
    val available get() = key.isNotEmpty()

    suspend fun within(area: Bounds): List<Incident> {
        if (!available) throw ServiceException(Failure.NoKey, TomTomPlaces.NAME)
        quota.spend(Product.TomTomIncidents)
        return http.json(TomTomPlaces.NAME, Http.get(
            "${TomTomPlaces.BASE}/maps/orbis/traffic/incidents/details", mapOf("bbox" to area.box(), "language" to if (language() == "fr") "fr-FR" else "en-GB"),
            mapOf("TomTom-Api-Key" to key, "TomTom-Api-Version" to "2", "Attributes" to "incidents"),
        ), key)["incidents"].list.mapNotNull { i ->
            val p = i["properties"]
            val g = i["geometry"]["coordinates"]
            val line = if (i["geometry"]["type"].str == "Point") listOfNotNull(g.lonLat) else g.list.mapNotNull { it.lonLat }
            Incident(
                at = line.firstOrNull() ?: return@mapNotNull null,
                kind = p["iconCategory"].str ?: "unknown",
                text = p["events"].list.mapNotNull { it["description"].str }.distinct().joinToString(", "),
                delayS = p["delayInSeconds"].num,
                line = line,
                road = p["roadNumbers"][0].str ?: p["from"].str,
                until = instant(p["endTime"].str),
            )
        }
    }
}
