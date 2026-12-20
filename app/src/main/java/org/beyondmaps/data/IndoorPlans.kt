package org.beyondmaps.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.beyondmaps.core.Bounds
import org.beyondmaps.core.Indoor
import org.beyondmaps.core.IndoorPlan
import org.beyondmaps.core.LatLon
import java.util.Locale

/**
 * The plans inside buildings, from OpenStreetMap through Overpass: a station, a mall, floor by floor. Asked only up close,
 * once for an area while the app runs: Overpass is run by volunteers too.
 */
class IndoorPlans(private val http: Http, private val quota: Quota) {
    private var known: Pair<Bounds, IndoorPlan>? = null
    private val pace = Pace(2_000)

    /** When the servers last failed: they are left alone for a while. */
    private var failedAt = 0L

    /** The server that answered last, asked first next time: one at capacity is not waited for at each building. */
    private var good = 0

    suspend fun within(area: Bounds): IndoorPlan {
        known?.let { (b, plan) -> if (LatLon(area.south, area.west) in b && LatLon(area.north, area.east) in b) return plan }
        val dy = (area.north - area.south) * 0.5
        val dx = (area.east - area.west) * 0.5
        val wide = Bounds(area.south - dy, area.west - dx, area.north + dy, area.east + dx)
        val box = String.format(Locale.ROOT, "%.5f,%.5f,%.5f,%.5f", wide.south, wide.west, wide.north, wide.east)
        val query = """[out:json][timeout:20];
            (way["indoor"~"^(room|corridor|area|level|wall)$"]($box);relation["indoor"~"^(room|corridor|area)$"]($box);
            node["indoor"="door"]($box);node["door"]["level"]($box);nwr["level"]["name"]["indoor"!~"."]($box););out geom tags;"""
        if (System.currentTimeMillis() - failedAt < REST_MS) throw ServiceException(Failure.ServerError, NAME, "resting")
        var last: ServiceException? = null
        for (i in SERVERS.indices) {
            val n = (good + i) % SERVERS.size
            val server = SERVERS[n]
            pace.wait()
            quota.spend(Product.Overpass)
            val answer = try {
                http.json(NAME, Http.get(server, mapOf("data" to query)))
            } catch (e: ServiceException) {
                // One server at capacity: the next one.
                last = e
                continue
            }
            good = n
            val plan = withContext(Dispatchers.Default) { Indoor.parse(answer) }
            known = wide to plan
            return plan
        }
        failedAt = System.currentTimeMillis()
        throw last ?: ServiceException(Failure.ServerError, NAME)
    }

    companion object {
        const val NAME = "OpenStreetMap"

        /** Overpass's public servers, the main one first; each says when it is full. */
        private val SERVERS = listOf(
            "https://overpass-api.de/api/interpreter", "https://maps.mail.ru/osm/tools/overpass/api/interpreter",
            "https://overpass.kumi.systems/api/interpreter", "https://overpass.private.coffee/api/interpreter",
        )
        private const val REST_MS = 60_000L
    }
}
