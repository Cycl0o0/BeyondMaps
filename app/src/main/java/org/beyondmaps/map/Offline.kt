package org.beyondmaps.map

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import com.mapbox.bindgen.Value
import com.mapbox.common.NetworkRestriction
import com.mapbox.common.TileRegion
import com.mapbox.common.TileRegionErrorType
import com.mapbox.common.TileRegionLoadOptions
import com.mapbox.common.TileStore
import com.mapbox.common.TileStoreOptions
import com.mapbox.geojson.MultiPolygon
import com.mapbox.geojson.Point
import com.mapbox.maps.GlyphsRasterizationMode
import com.mapbox.maps.OfflineManager
import com.mapbox.maps.Style
import com.mapbox.maps.StylePackLoadOptions
import com.mapbox.maps.TilesetDescriptorOptions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import org.beyondmaps.core.Bounds
import org.beyondmaps.core.Geodesy
import org.beyondmaps.core.LatLon
import org.beyondmaps.core.Mercator
import org.beyondmaps.core.Route
import org.beyondmaps.core.Tile
import org.beyondmaps.data.Http
import org.beyondmaps.data.ListFile
import org.beyondmaps.data.Network
import org.beyondmaps.data.ServiceException
import org.beyondmaps.data.Settings
import org.beyondmaps.data.get
import org.beyondmaps.data.str
import java.io.File
import java.util.UUID
import kotlin.coroutines.resume

/** An area of the map the person keeps on the phone. */
@Serializable
data class KeptArea(
    val name: String,
    val bounds: Bounds,
    val id: String = UUID.randomUUID().toString(),
    /** What it weighs; 0 until all of it is there. */
    val bytes: Long = 0,
    /** When it was last fetched, in milliseconds. */
    val at: Long = 0,
)

/** Whether the map of the trip under way is on the phone. */
sealed interface TripMap {
    /** There is no trip, or its map is not kept. */
    data object None : TripMap
    data class Coming(/** From 0 to 1. */ val share: Float) : TripMap
    data object Here : TripMap
}

/**
 * The map without a network: along the trip under way, and where the person asks for it.
 *
 * Only Mapbox lets its tiles be kept. Of its map the streets alone are, up to the zoom that has them all: the hills and
 * the buildings in 3D weigh fifty times more. They are drawn by the style of the app, as ever, which finds them by itself.
 */
class Offline(
    context: Context, private val prefs: SharedPreferences, private val scope: CoroutineScope, private val http: Http, private val token: String,
    private val network: Network, private val settings: () -> Settings,
) {
    private val store by lazy { TileStore.create().also { it.setOption(TileStoreOptions.AMBIENT_CACHE_EVICTION_QUOTA, Value.valueOf(LOOSE_BYTES)) } }
    private val manager by lazy { OfflineManager() }
    private val file = ListFile(File(context.filesDir, "areas.json"), KeptArea.serializer(), scope)

    /** The areas kept, the latest first. */
    val areas: StateFlow<List<KeptArea>> get() = file.items
    private val _coming = MutableStateFlow<Map<String, Float>>(emptyMap())

    /** How far the areas being fetched are, from 0 to 1, by their id. */
    val coming: StateFlow<Map<String, Float>> = _coming.asStateFlow()
    private val _trip = MutableStateFlow<TripMap>(TripMap.None)
    val trip: StateFlow<TripMap> = _trip.asStateFlow()

    /** Nothing can be kept without a key of Mapbox. */
    val possible: Boolean get() = token.isNotEmpty()

    // ----- The trip -----

    private var following: Job? = null

    /** Fetches the map along a way, until all of it is there. It takes the place of the one before. */
    fun follow(route: Route) {
        following?.cancel()
        if (!possible || !settings().keepTrips || route.geometry.isEmpty()) return end()
        _trip.value = TripMap.Coming(0f)
        following = scope.launch {
            // The first 1,200 km or so: past them, a new way is fetched from where one is.
            val tiles = Mercator.along(route.geometry, SQUARES, SEEN_M).take(MOST_OF_TRIP)
            var failed = 0
            while (true) {
                val got = ground() && fetch(TRIP, tiles, NEAR, route.geometry.first()) { _trip.value = TripMap.Coming(it) } is Fetched.All
                if (got) break
                // What did come is kept: the rest is asked for once there is a network again, a few times at most.
                if (network.online.value && ++failed >= 3) return@launch run { _trip.value = TripMap.None }
                delay(AGAIN_MS)
                network.online.first { it }
            }
            _trip.value = TripMap.Here
        }
    }

    /** The trip is over. Its map stays, for the way back, until another trip begins. */
    fun end() {
        following?.cancel()
        following = null
        _trip.value = TripMap.None
    }

    // ----- Areas -----

    private val jobs = HashMap<String, Job>()

    /** Whether an area can be kept: Mapbox lets a phone keep 750 packs of tiles, and those of trips need some. */
    enum class Fits { Yes, TooLarge, NoRoom }

    fun fits(bounds: Bounds): Fits = room(areas.value.map { tiles(it.bounds)?.size ?: 0 }, tiles(bounds)?.size)

    /** How many tiles an area is made of: null when that is more than may be kept at once. */
    private fun tiles(bounds: Bounds): List<Tile>? {
        // A little inside: an area that is whole squares already must not take those beside them.
        val inner = Bounds(bounds.south + EDGE, bounds.west + EDGE, bounds.north - EDGE, bounds.east - EDGE)
        val a = Mercator.tile(LatLon(inner.north, inner.west), SQUARES)
        val b = Mercator.tile(LatLon(inner.south, inner.east), SQUARES)
        return if ((b.x - a.x + 1L) * (b.y - a.y + 1L) > MOST_OF_AREA) null else Mercator.over(inner, SQUARES)
    }

    /**
     * The area that would really be kept for this one: with some of what is around it, and whole squares at its edges, as
     * the map comes. Null when it is too large.
     */
    fun whole(bounds: Bounds): Bounds? {
        val corner = Geodesy.boundsAround(LatLon(bounds.south, bounds.west), AROUND_M)
        val other = Geodesy.boundsAround(LatLon(bounds.north, bounds.east), AROUND_M)
        return tiles(Bounds(corner.south, corner.west, other.north, other.east))?.let { all -> Bounds.of(all.flatMap { t -> t.bounds.let { listOf(LatLon(it.south, it.west), LatLon(it.north, it.east)) } }) }
    }

    /** The area kept already that has all of this one. */
    fun holding(bounds: Bounds): KeptArea? {
        val center = bounds.center
        return areas.value.firstOrNull { a -> bounds.north <= a.bounds.north + EDGE && bounds.south >= a.bounds.south - EDGE && bounds.west >= a.bounds.west - EDGE && bounds.east <= a.bounds.east + EDGE && center in a.bounds }
    }

    /** What an area would weigh, in bytes; null when it cannot be told. */
    suspend fun weigh(bounds: Bounds): Long? {
        val wanted = tiles(bounds) ?: return null
        val options = options(wanted, NEAR, null, stale = true) ?: return null
        return suspendCancellableCoroutine { c ->
            val asked = store.estimateTileRegion("weigh", options, { }) { r -> if (c.isActive) c.resume(r.value?.storageSize) }
            c.invokeOnCancellation { asked.cancel() }
        }
    }

    fun keep(name: String, bounds: Bounds) {
        if (fits(bounds) != Fits.Yes) return
        val area = KeptArea(name, bounds)
        file.change { listOf(area) + it }
        load(area)
    }

    /** Fetches an area, again when it was already there. */
    fun load(area: KeptArea) {
        val wanted = tiles(area.bounds) ?: return
        if (jobs[area.id]?.isActive == true) return
        _coming.update { it + (area.id to 0f) }
        jobs[area.id] = scope.launch {
            try {
                val got = if (ground()) fetch(AREA + area.id, wanted, NEAR, area.bounds.center) { share -> _coming.update { if (area.id in it) it + (area.id to share) else it } } else null
                if (got is Fetched.All) file.change { list -> list.map { if (it.id == area.id) it.copy(bytes = got.bytes, at = System.currentTimeMillis()) else it } }
            } finally {
                _coming.update { it - area.id }
            }
        }
    }

    fun drop(area: KeptArea) {
        jobs.remove(area.id)?.cancel()
        file.change { list -> list.filterNot { it.id == area.id } }
        store.removeTileRegion(AREA + area.id)
    }

    private var readied = false

    /**
     * When it costs nothing: what every map needs is fetched before a trip asks for it, with the world from afar and the
     * country around [here], which weigh more than the streets of a trip; and the areas again every month, since streets
     * change.
     */
    fun ready(here: LatLon?) {
        if (!possible || readied || !network.online.value || network.metered) return
        if (!settings().keepTrips && areas.value.isEmpty()) return
        readied = true
        scope.launch {
            if (!ground()) return@launch
            val now = System.currentTimeMillis()
            if (now - prefs.getLong("world", 0) > MONTH_MS && fetch(WORLD, listOf(Tile(0, 0, 0)), FAR, null) { } is Fetched.All) prefs.edit().putLong("world", now).apply()
            if (here != null) {
                val country = Mercator.tile(here, COUNTRY).toString()
                if (prefs.getString("around", null) != country || now - prefs.getLong("aroundAt", 0) > MONTH_MS) {
                    if (fetch(AROUND, listOf(Mercator.tile(here, SQUARES)), MIDDLE, null) { } is Fetched.All) prefs.edit().putString("around", country).putLong("aroundAt", now).apply()
                }
            }
            for (a in areas.value) if (a.bytes > 0 && now - a.at > MONTH_MS) load(a)
        }
    }

    // ----- Fetching -----

    private sealed interface Fetched {
        data class All(val bytes: Long) : Fetched
        data object Part : Fetched
    }

    private val one = Mutex()

    /** What every map needs: its style, with its letters and its icons. */
    private suspend fun ground(): Boolean = one.withLock {
        val now = System.currentTimeMillis()
        val before = prefs.getLong("ground", 0)
        if (now - before < MONTH_MS) return true
        val got = learn() && style()
        if (got) prefs.edit().putLong("ground", now).apply()
        // An older one still does.
        got || before > 0
    }

    /**
     * Which tiles the style draws its streets from. Their names change with its versions, and all of them are needed: the
     * map puts them together itself when there is no network, and draws nothing when one is missing.
     */
    private suspend fun learn(): Boolean = try {
        val style = http.json("Mapbox", Http.get("https://api.mapbox.com/styles/v1/mapbox/standard", mapOf("access_token" to token)), token)
        val sets = style["sources"]["composite"]["url"].str.orEmpty().removePrefix("mapbox://")
        if ("streets" in sets) prefs.edit().putString("sets", sets).apply()
        true
    } catch (e: ServiceException) {
        false
    }

    private suspend fun style(): Boolean = suspendCancellableCoroutine { c ->
        val options = StylePackLoadOptions.Builder().glyphsRasterizationMode(GlyphsRasterizationMode.IDEOGRAPHS_RASTERIZED_LOCALLY).acceptExpired(false).build()
        val asked = manager.loadStylePack(Style.STANDARD, options) { r ->
            r.error?.let { Log.w(TAG, "style: ${it.type} ${it.message}") }
            if (c.isActive) c.resume(r.isValue)
        }
        c.invokeOnCancellation { asked.cancel() }
    }

    private fun options(tiles: Collection<Tile>, zooms: IntRange, from: LatLon?, stale: Boolean): TileRegionLoadOptions? {
        val sets = (prefs.getString("sets", null) ?: SETS).split(',').map { "mapbox://$it" }
        val wanted = manager.createTilesetDescriptor(TilesetDescriptorOptions.Builder().styleURI(NOTHING).tilesets(sets).minZoom(zooms.first.toByte()).maxZoom(zooms.last.toByte()).build())
        return TileRegionLoadOptions.Builder()
            // Well inside each square: touching the next one would fetch it too.
            .geometry(MultiPolygon.fromLngLats(tiles.map { t -> listOf(t.bounds.let { b ->
                val (dLat, dLon) = (b.north - b.south) * 0.2 to (b.east - b.west) * 0.2
                listOf(b.north - dLat to b.west + dLon, b.north - dLat to b.east - dLon, b.south + dLat to b.east - dLon, b.south + dLat to b.west + dLon, b.north - dLat to b.west + dLon)
            }.map { (lat, lon) -> Point.fromLngLat(lon, lat) }) }))
            .descriptors(listOf(wanted)).acceptExpired(stale).networkRestriction(NetworkRestriction.NONE)
            .apply { if (from != null) startLocation(Point.fromLngLat(from.lon, from.lat)) }
            .build()
    }

    private suspend fun fetch(id: String, tiles: Collection<Tile>, zooms: IntRange, from: LatLon?, onShare: (Float) -> Unit): Fetched {
        // Those already there are asked for again when they are out of date; failing that, they still do.
        for (stale in listOf(false, true)) {
            val got = load(id, options(tiles, zooms, from, stale) ?: return Fetched.Part, onShare)
            if (got != null) return Fetched.All(got.completedResourceSize)
            if (!network.online.value) break
        }
        return Fetched.Part
    }

    private suspend fun load(id: String, options: TileRegionLoadOptions, onShare: (Float) -> Unit): TileRegion? = suspendCancellableCoroutine { c ->
        val asked = store.loadTileRegion(id, options, { p -> if (p.requiredResourceCount > 0) onShare(p.completedResourceCount.toFloat() / p.requiredResourceCount) }) { r ->
            r.error?.takeIf { it.type != TileRegionErrorType.CANCELED }?.let { Log.w(TAG, "$id: ${it.type} ${it.message}") }
            if (c.isActive) c.resume(r.value)
        }
        c.invokeOnCancellation { asked.cancel() }
    }

    companion object {
        /** Whether an area of [wanted] squares can be kept beside those of [kept]; null: more than one may be. */
        fun room(kept: List<Int>, wanted: Int?): Fits = when {
            wanted == null || wanted > MOST_OF_AREA -> Fits.TooLarge
            kept.sum() + wanted > MOST_OF_AREAS -> Fits.NoRoom
            else -> Fits.Yes
        }

        private const val TAG = "Offline"
        private const val TRIP = "trip"
        private const val WORLD = "world"
        private const val AROUND = "around"
        private const val AREA = "area."

        /** A style without anything in it: the tiles are named instead. */
        private const val NOTHING = "mapbox://styles/mapbox/empty-v9"
        private const val SETS = "mapbox.mapbox-bathymetry-v2,mapbox.mapbox-streets-v8-lite,mapbox.mapbox-terrain-v3,mapbox.mapbox-models-v1"

        /** Tiles come in packs, of these zooms; the streets are all there at the last of them, and drawn larger beyond. */
        private val FAR = 0..5
        private val MIDDLE = 6..10
        private val NEAR = 6..14

        /** The zoom of the squares the packs of [MIDDLE] are cut in: about 440 km wide in France. */
        private const val COUNTRY = 6

        /** The zoom of the squares the packs of [NEAR] are cut in, about 14 km wide in France. */
        const val SQUARES = 11

        /** How far from the way one sees. */
        private const val SEEN_M = 1_500.0

        /**
         * Mapbox lets a phone keep 750 packs in all, and each square of [SQUARES] takes three of them (the streets, the
         * ground and the models); each region of [MIDDLE] four, as the world. So many squares for a trip, so many for
         * an area and for all of them: about 700 packs at most.
         */
        const val MOST_OF_TRIP = 120
        const val MOST_OF_AREA = 60
        const val MOST_OF_AREAS = 100

        /** What an area is kept with: a town does not end where the screen does. */
        private const val AROUND_M = 5_000.0

        /** About 10 m, in degrees. */
        private const val EDGE = 1e-4

        /** What is left of earlier trips, at most. */
        private const val LOOSE_BYTES = 200L * 1024 * 1024
        private const val MONTH_MS = 30L * 24 * 3_600_000
        private const val AGAIN_MS = 5_000L
    }
}
