package org.beyondmaps.data

import android.graphics.BitmapFactory
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import org.beyondmaps.core.LatLon
import org.beyondmaps.core.Mercator
import org.beyondmaps.core.Nearby
import org.beyondmaps.core.Service
import org.beyondmaps.core.Surroundings
import org.beyondmaps.core.Trait
import org.beyondmaps.core.VectorTile
import org.beyondmaps.core.Verdict
import java.io.IOException
import java.util.Locale
import kotlin.math.abs

/** What is known of a point of the ground: how high it is, and what is at and around it. */
data class PointInfo(
    /** Meters above the sea, by the terrain model of each service. */
    val heights: Map<Service, Double> = emptyMap(),
    /** Mapbox tells between which two contours the point is. */
    val band: IntRange? = null,
    val around: List<Nearby> = emptyList(),
    val failed: Map<Service, Failure> = emptyMap(),
    /** Those that have answered, while others are waited for. */
    val heard: Set<Service> = emptySet(),
    val waiting: Boolean = true,
) {
    /** The height in the middle of what the services say. Within 5 m of it, they agree. */
    val height: Verdict<Double>? = heights.values.sorted().let { sorted ->
        val middle = sorted.getOrNull(sorted.size / 2) ?: band?.let { (it.first + it.last) / 2.0 } ?: return@let null
        val agree = heights.filterValues { abs(it - middle) <= 5 }.keys + if (band != null && middle >= band.first - 3 && middle <= band.last + 3) setOf(Service.Mapbox) else emptySet()
        Verdict(middle, agree, heights - agree + if (band != null && Service.Mapbox !in agree) mapOf(Service.Mapbox to (band.first + band.last) / 2.0) else emptyMap())
    }
}

/**
 * Asks the four services what is at and around a point: Mapbox answers from its map data (Tilequery); the vector tile
 * under the point tells for HERE, TomTom and Esri, and their terrain models give the height.
 */
class PointLookup(
    private val http: Http, private val quota: Quota, private val mapbox: String, private val here: String, private val tomtom: String, private val esri: String,
    private val terrain: Terrain, private val language: () -> String,
) {
    /** Points looked at lately, to about 10 m. */
    private val cache = LruCache<String, PointInfo>(40)

    private fun key(p: LatLon) = String.format(Locale.ROOT, "%.4f,%.4f,%s", p.lat, p.lon, language())

    fun at(point: LatLon): Flow<PointInfo> = channelFlow {
        cache[key(point)]?.let { return@channelFlow send(it) }
        val lock = Mutex()
        val lists = HashMap<Service, List<Nearby>>()
        var info = PointInfo()
        suspend fun <T> ask(service: Service, get: suspend () -> T, put: (T) -> Unit) {
            val answer = attempt(LIMIT_MS) { get() }
            lock.withLock {
                answer.onSuccess(put).onFailure { info = info.copy(failed = info.failed + (service to it.failure)) }
                if (answer.isSuccess) info = info.copy(heard = info.heard + service)
                info = info.copy(around = Surroundings.merge(Service.entries.mapNotNull { lists[it] }))
                send(info)
            }
        }
        coroutineScope {
            if (mapbox.isNotEmpty()) launch { ask(Service.Mapbox, { tilequery(point) }) { (things, band) -> lists[Service.Mapbox] = things; info = info.copy(band = band) } }
            for (service in listOf(Service.Here, Service.TomTom, Service.Esri)) if (keyOf(service).isNotEmpty()) {
                launch { ask(service, { tile(service, point) }) { lists[service] = it } }
                launch { ask(service, { height(service, point) }) { h -> if (h != null) info = info.copy(heights = info.heights + (service to h)) } }
            }
        }
        info = info.copy(waiting = false)
        if (info.around.isNotEmpty() || info.heights.isNotEmpty()) cache.put(key(point), info)
        send(info)
    }

    private fun keyOf(service: Service) = when (service) {
        Service.Mapbox -> mapbox
        Service.Here -> here
        Service.TomTom -> tomtom
        Service.Esri -> esri
    }

    private suspend fun tilequery(p: LatLon): Pair<List<Nearby>, IntRange?> {
        quota.spend(Product.MapboxAround)
        val answer = http.json(MapboxPlaces.NAME, Http.get(
            "${MapboxPlaces.BASE}/v4/mapbox.mapbox-streets-v8,mapbox.mapbox-terrain-v2/tilequery/${p.lonLat()}.json",
            mapOf("radius" to "${Surroundings.RADIUS_M.toInt()}", "limit" to "50", "dedupe" to "true", "access_token" to mapbox),
        ), mapbox)
        return read(answer, language())
    }

    private suspend fun tile(service: Service, p: LatLon): List<Nearby> {
        val id = Mercator.tile(p, if (service == Service.Esri) 16 else 17)
        val request = when (service) {
            Service.Here -> {
                quota.spend(Product.HereTiles)
                Http.get("https://vector.hereapi.com/v2/vectortiles/base/mc/$id/omv", mapOf("apikey" to here))
            }
            Service.TomTom -> {
                quota.spend(Product.TomTomTiles)
                Http.get("${TomTomPlaces.BASE}/maps/orbis/display/vector/tile/$id", headers = mapOf("TomTom-Api-Key" to tomtom, "TomTom-Api-Version" to "2"))
            }
            else -> {
                quota.spend(Product.EsriTiles)
                Http.get("https://basemaps-api.arcgis.com/arcgis/rest/services/World_Basemap_v2/VectorTileServer/tile/${id.z}/${id.y}/${id.x}.pbf", mapOf("token" to esri))
            }
        }
        val bytes = http.bytes(service.label, request, keyOf(service))
        return withContext(Dispatchers.Default) {
            try {
                Surroundings.read(service, VectorTile.read(bytes, Surroundings.layers(service)), id, p, language())
            } catch (e: IOException) {
                throw ServiceException(Failure.BadAnswer, service.label, "not a tile")
            }
        }
    }

    private suspend fun height(service: Service, p: LatLon): Double? {
        if (service == Service.Esri) return terrain.at(p)
        val id = Mercator.tile(p, TERRAIN_ZOOM)
        val request = if (service == Service.Here) {
            quota.spend(Product.HereTiles)
            // `png8` would round the colors, and with them the heights.
            Http.get("https://maps.hereapi.com/v3/base/mc/$id/png", mapOf("style" to "dem", "size" to "256", "apiKey" to here))
        } else {
            quota.spend(Product.TomTomTiles)
            Http.get("${TomTomPlaces.BASE}/maps/orbis/display/hillshade/tile/$id", headers = mapOf("TomTom-Api-Key" to tomtom, "TomTom-Api-Version" to "2"))
        }
        val bytes = http.bytes(service.label, request, keyOf(service))
        return withContext(Dispatchers.Default) {
            val image = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inScaled = false; inPremultiplied = false }) ?: throw ServiceException(Failure.BadAnswer, service.label, "not an image")
            val (x, y) = Mercator.world(p)
            val n = (1 shl TERRAIN_ZOOM).toDouble()
            // TomTom's images carry one pixel of their neighbours on each side.
            val edge = if (service == Service.TomTom) 1 else 0
            fun at(fraction: Double, size: Int) = edge + (fraction * (size - 2 * edge)).toInt().coerceIn(0, size - 2 * edge - 1)
            meters(image.getPixel(at(x * n - id.x, image.width), at(y * n - id.y, image.height)))
        }
    }

    companion object {
        private const val LIMIT_MS = 9_000L

        /** The deepest zoom both models have: pixels of about 13 m here. */
        private const val TERRAIN_ZOOM = 13

        /** The height written in the color of a terrain pixel; none where there is no data. */
        internal fun meters(color: Int): Double? = (color and 0xFFFFFF).takeIf { it != 0 }?.let { it / 10.0 - 10_000 }

        /** Reads a Tilequery answer: what is around, and the contours the point is between. */
        internal fun read(answer: JsonElement, language: String): Pair<List<Nearby>, IntRange?> {
            var band: Int? = null
            val things = answer["features"].list.mapNotNull { f ->
                val p = f["properties"]
                val meta = p["tilequery"]
                val distance = meta["distance"].num ?: return@mapNotNull null
                val layer = meta["layer"].str
                if (layer == "contour") {
                    if (distance == 0.0) p["ele"].int?.let { e -> band = maxOf(band ?: e, e) }
                    return@mapNotNull null
                }
                val name = (p["name_$language"].str ?: p["name"].str)?.let(Surroundings::name)
                val kind = Surroundings.word(p["class"].str ?: p["type"].str)
                val sort = Surroundings.word(p["category_en"].str ?: p["type"].str ?: p["class"].str)
                // For a line or an area, its nearest point.
                val at = f["geometry"]["coordinates"].lonLat
                fun thing(trait: Trait, name: String?, kind: String?, height: Double? = null) = Nearby(trait, name, kind, distance, setOf(Service.Mapbox), height, at)
                when (layer) {
                    "road" -> name?.let { thing(Trait.Road, it, Surroundings.word(p["type"].str.takeIf { t -> p["class"].str == "path" && t != null } ?: p["class"].str)) }
                    "poi_label" -> name?.takeIf { sort !in Surroundings.CLUTTER }?.let { thing(Trait.Place, it, sort) }
                    "transit_stop_label" -> name?.let { thing(Trait.Stop, it, Surroundings.word(p["mode"].str)?.let { m -> if (m == "tram" || m == "bus") "$m stop" else m }) }
                    "airport_label" -> name?.let { thing(Trait.Airport, it, null) }
                    "natural_label", "water_label" -> name?.let { thing(Trait.Nature, it, kind) }
                    "place_label" -> name?.let { thing(Trait.Locality, it, kind?.removePrefix("settlement ")?.takeIf { k -> k != "subdivision" } ?: "quarter") }
                    "building" -> thing(Trait.Building, null, Surroundings.word(p["type"].str)?.takeIf { !it.startsWith("building") }, p["height"].num?.takeIf { it > 0 })
                    "landuse", "landuse_overlay" -> kind?.let { thing(Trait.LandUse, null, it) }
                    "water" -> thing(Trait.Water, null, null)
                    "waterway" -> thing(Trait.Waterway, name, kind)
                    else -> null
                }
            }
            return Surroundings.merge(listOf(things)) to band?.let { it..it + 10 }
        }
    }
}
