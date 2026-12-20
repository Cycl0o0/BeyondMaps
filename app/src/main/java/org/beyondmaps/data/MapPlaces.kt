package org.beyondmaps.data

import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.beyondmaps.core.Agreement
import org.beyondmaps.core.Bounds
import org.beyondmaps.core.Found
import org.beyondmaps.core.Geodesy
import org.beyondmaps.core.Kind
import org.beyondmaps.core.LatLon
import org.beyondmaps.core.MapboxPlace
import org.beyondmaps.core.Mercator
import org.beyondmaps.core.Place
import org.beyondmaps.core.Service
import org.beyondmaps.core.Surroundings
import org.beyondmaps.core.Tile
import org.beyondmaps.core.VectorTile
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.pow

/**
 * The places of the maps of HERE, TomTom and Esri around what the map shows, the same place once, beside those of
 * Mapbox's own map. A tile of zoom 16 holds all of a service's places; what was read of one is kept a day on the phone.
 */
class MapPlaces(
    private val http: Http,
    private val quota: Quota,
    private val mapbox: String,
    private val here: String,
    private val tomtom: String,
    private val esri: String,
    private val language: () -> String,
    /** Where what was read of a tile waits for the next launches; nowhere when null. */
    private val dir: File? = null,
) {
    /** A maker has places to add: without one there is nothing to ask, and nothing to switch on. */
    val possible: Boolean get() = others().isNotEmpty()

    private fun others(): List<Service> = listOfNotNull(Service.Here.takeIf { here.isNotEmpty() }, Service.TomTom.takeIf { tomtom.isNotEmpty() }, Service.Esri.takeIf { esri.isNotEmpty() })

    /** The places the others know around, each once, and those Mapbox's map knows. */
    class Around(val places: List<Found>, val mapbox: List<MapboxPlace>)

    private val kept = LruCache<String, List<Place>>(64)
    private val known = LruCache<String, List<MapboxPlace>>(24)
    private val pruned = AtomicBoolean(false)

    /** The places within [area]. Nothing when it would take more than a few tiles. */
    suspend fun within(area: Bounds): Around = coroutineScope {
        val ids = tilesOf(area) ?: return@coroutineScope Around(emptyList(), emptyList())
        if (!pruned.getAndSet(true)) launch(Dispatchers.IO) { prune() }
        // What HERE gives free each month is shared with its maps and its transit lines: this takes only from what is left over.
        val services = others().filter { it != Service.Here || quota.allows(Product.HereTiles, HERE_KEPT) }
        // Mapbox's own places are read to leave them to its map: with no one else's to add, there is nothing to ask.
        if (services.isEmpty()) return@coroutineScope Around(emptyList(), emptyList())
        val theirs = if (mapbox.isEmpty()) emptyList() else ids.map { id -> async { attempt(LIMIT_MS) { mapboxTile(id) }.getOrNull().orEmpty() } }
        val lists = services.associateWith { s -> ids.map { id -> async { attempt(LIMIT_MS) { tile(s, id) }.getOrNull().orEmpty() } } }
            .mapValues { (_, jobs) -> jobs.awaitAll().flatten().filter { it.position in area } }
        Around(withContext(Dispatchers.Default) { merge(lists) }, theirs.awaitAll().flatten().filter { it.position in area })
    }

    private suspend fun tile(service: Service, id: Tile): List<Place> = stored("$service-${language()}-${id.z}-${id.x}-${id.y}", kept, DAY_MS, ::line, ::place) {
        val bytes = fetch(service, id)
        parsed(service) { read(service, bytes, id, language()) }
    }

    private suspend fun mapboxTile(id: Tile): List<MapboxPlace> = stored("Mapbox-${language()}-${id.z}-${id.x}-${id.y}", known, DAY_MS / 2, ::line, ::mapboxPlace) {
        val bytes = fetch(Service.Mapbox, id)
        parsed(Service.Mapbox) { readMapbox(bytes, id, language()) }
    }

    private suspend fun <T> parsed(service: Service, read: () -> T): T = withContext(Dispatchers.Default) {
        try {
            read()
        } catch (e: IOException) {
            throw ServiceException(Failure.BadAnswer, service.label, "not a tile")
        }
    }

    /** What was read of a tile: from memory, from the phone while it is young, else from its service, and then kept. */
    private suspend fun <T : Any> stored(key: String, memory: LruCache<String, List<T>>, keepMs: Long, write: (T) -> String, read: (String) -> T?, ask: suspend () -> List<T>): List<T> {
        memory[key]?.let { return it }
        val file = dir?.let { File(it, "$FORMAT-$key.txt") }
        val old = file?.let { f ->
            withContext(Dispatchers.IO) { runCatching { if (System.currentTimeMillis() - f.lastModified() < keepMs) f.readLines().mapNotNull(read) else null }.getOrNull() }
        }
        if (old != null) return old.also { memory.put(key, it) }
        val fresh = ask()
        memory.put(key, fresh)
        if (file != null) withContext(Dispatchers.IO) {
            runCatching {
                file.parentFile?.mkdirs()
                val part = File(file.path + ".part")
                part.writeText(fresh.joinToString("\n", transform = write))
                part.renameTo(file)
            }
        }
        return fresh
    }

    private suspend fun fetch(service: Service, id: Tile): ByteArray {
        val (request, key) = when (service) {
            Service.Mapbox -> {
                quota.spend(Product.MapboxTiles)
                Http.get("https://api.mapbox.com/v4/mapbox.mapbox-streets-v8-lite/$id.vector.pbf", mapOf("access_token" to mapbox)) to mapbox
            }
            Service.Here -> {
                quota.spend(Product.HereTiles)
                Http.get("https://vector.hereapi.com/v2/vectortiles/base/mc/$id/omv", mapOf("apikey" to here)) to here
            }
            Service.TomTom -> {
                quota.spend(Product.TomTomTiles)
                Http.get("${TomTomPlaces.BASE}/maps/orbis/display/vector/tile/$id", headers = mapOf("TomTom-Api-Key" to tomtom, "TomTom-Api-Version" to "2")) to tomtom
            }
            Service.Esri -> {
                quota.spend(Product.EsriTiles)
                Http.get("https://basemaps-api.arcgis.com/arcgis/rest/services/World_Places_v2/VectorTileServer/tile/${id.z}/${id.y}/${id.x}.pbf", mapOf("token" to esri)) to esri
            }
        }
        return http.bytes(service.label, request, key)
    }

    /** Tiles of other days, and of another way of writing them, go. */
    private fun prune() {
        val files = dir?.listFiles() ?: return
        val now = System.currentTimeMillis()
        for (f in files) if (!f.name.startsWith("$FORMAT-") || now - f.lastModified() > 3 * DAY_MS) f.delete()
    }

    companion object {
        private const val LIMIT_MS = 9_000L
        private const val DAY_MS = 24 * 60 * 60 * 1000L
        /** The way what was read of a tile is written on the phone: another, and what was kept is read again. */
        private const val FORMAT = "v1"
        const val ZOOM = 16
        /** From this zoom of the map, a street's: before, they would be too many. */
        const val SHOWN_FROM = 16.5
        /** More tiles than this, and the map is too far out for its places. */
        private const val MAX_TILES = 6
        /** What is left of HERE's month for its maps and its transit lines. */
        private const val HERE_KEPT = 9_000
        /** A cell of the grid places are looked up in: about 130 m by 95 m here. */
        private const val CELL = 0.0012
        /** Two services may set one place this far apart: one at its door, one in the middle of its building. */
        private const val SAME_M = 80.0
        /** How many places Mapbox's map writes where the app shows streets (StandardMap: `densityPointOfInterestLabels`). */
        const val DENSITY = 4.0

        /** The places of a tile of HERE, TomTom or Esri. */
        fun read(service: Service, bytes: ByteArray, id: Tile, language: String): List<Place> = when (service) {
            Service.Here -> Surroundings.places(service, VectorTile.read(bytes, setOf("pois")), id, language)
            Service.TomTom -> Surroundings.places(service, VectorTile.read(bytes, setOf("poi")), id, language)
            Service.Esri -> Surroundings.places(service, VectorTile.read(bytes, Surroundings.ESRI_PLACES.keys), id, language)
            Service.Mapbox -> emptyList()
        }

        /** All the places a tile of Mapbox knows, to be told apart from the others'. */
        fun readMapbox(bytes: ByteArray, id: Tile, language: String): List<MapboxPlace> = Surroundings.mapboxPlaces(VectorTile.read(bytes, setOf("poi_label")), id, language)

        /** The tiles of zoom 16 that cover [area]; null when they are too many. */
        fun tilesOf(area: Bounds): List<Tile>? {
            val a = Mercator.tile(LatLon(area.north, area.west), ZOOM)
            val b = Mercator.tile(LatLon(area.south, area.east), ZOOM)
            if ((b.x - a.x + 1) * (b.y - a.y + 1) > MAX_TILES) return null
            return (a.x..b.x).flatMap { x -> (a.y..b.y).map { y -> Tile(ZOOM, x, y) } }
        }

        /**
         * The same place once, with every service that knows it: each is joined to the nearest group of the same place that
         * its service is not in yet. Only the places a few cells around are compared, so that thousands stay quick.
         */
        fun merge(lists: Map<Service, List<Place>>): List<Found> {
            class Group(val members: LinkedHashMap<Service, Place>)

            val grid = HashMap<Long, MutableList<Group>>()
            val all = ArrayList<Group>()
            fun key(row: Long, column: Long) = (row shl 32) or (column and 0xffffffffL)
            for (service in Service.entries) for (place in lists[service].orEmpty()) {
                val row = floor(place.position.lat / CELL).toLong()
                val column = floor(place.position.lon / CELL).toLong()
                val near = (-1L..1L).flatMap { dy -> (-1L..1L).flatMap { dx -> grid[key(row + dy, column + dx)].orEmpty() } }
                val home = near.filter { g -> service !in g.members && g.members.values.any { Agreement.same(it, place) } }
                    .minByOrNull { g -> g.members.values.minOf { Geodesy.quick(it.position, place.position) } }
                // A service may list one place twice, its name written two ways: the second is dropped.
                val twice = near.any { g -> g.members[service]?.let { Geodesy.quick(it.position, place.position) < 30 && Agreement.similarity(it.name, place.name) >= 0.99 } == true }
                when {
                    home != null -> home.members[service] = place
                    !twice -> Group(linkedMapOf(service to place)).also { all += it; grid.getOrPut(key(row, column)) { ArrayList() } += it }
                }
            }
            return all.map { Found(Agreement.best(it.members), it.members) }
        }

        /** Whether what Mapbox names [names] at [at] is [f]: a name alike under any of the names it is given, a few steps away. */
        fun same(f: Found, names: List<String>, at: LatLon): Boolean = f.by.values.ifEmpty { listOf(f.best) }.any { p ->
            Geodesy.quick(at, p.position) < SAME_M && names.any { Agreement.similarity(it, p.name) >= 0.6 }
        }

        /** Whether Mapbox's Standard map means to write [p] at [zoom], as many as [density] asks for: its filter of `poi-label`. */
        fun drawable(p: MapboxPlace, zoom: Double, density: Double = DENSITY): Boolean {
            val step = when {
                zoom < 16 -> -2
                zoom < 18 -> -1
                else -> 0
            }
            val more = when (p.group) {
                "park_like" -> 4
                "store_like" -> 3
                "visitor_amenities" -> 2
                "lodging" -> 1
                else -> 2
            }
            return p.rank <= step + more + density
        }

        /**
         * What the map shows at [zoom]. Mapbox's places first, as its Standard map writes them: the most important first, each
         * where its name has room. Then those of the others that keep out of that room. One Mapbox knows but has no room for
         * here is shown under Mapbox's name and where Mapbox puts it, so that nothing changes when Mapbox writes it itself;
         * one it writes is left to it. Those that go first come first.
         */
        fun shown(places: List<Found>, mapbox: List<MapboxPlace>, zoom: Double, density: Double = DENSITY): List<Found> {
            val origin = places.firstOrNull()?.best?.position ?: return places
            val screen = Screen(origin, zoom)
            val taken = ArrayList<Box>()
            val written = HashSet<MapboxPlace>()
            for (k in mapbox.filter { drawable(it, zoom, density) }.sortedBy { it.rank }) {
                val b = screen.mapbox(k)
                if (taken.none { it.hits(b) }) {
                    taken += b
                    written += k
                }
            }
            val grid = HashMap<Long, MutableList<MapboxPlace>>()
            for (k in mapbox) grid.getOrPut(cell(k.position)) { ArrayList() } += k
            val out = ArrayList<Found>()
            for (f in places.sortedByDescending(::rank)) {
                val k = f.by.values.ifEmpty { listOf(f.best) }.firstNotNullOfOrNull { p -> around(grid, p.position).firstOrNull { same(f, it.names, it.position) } }
                if (k != null && k in written) continue
                val g = if (k == null) f else f.copy(best = f.best.copy(name = k.name, position = k.position))
                if (taken.none { it.hits(screen.own(g.best.name, g.best.position)) }) out += g
            }
            return out
        }

        /**
         * The places away from what Mapbox writes at the moment, as the map tells it: one of the same name a few steps away is
         * the same, and one in the room of its name would take it.
         */
        fun without(places: List<Found>, drawn: Collection<Pair<String, LatLon>>, zoom: Double): List<Found> {
            val origin = drawn.firstOrNull()?.second ?: return places
            val screen = Screen(origin, zoom)
            val taken = drawn.map { (name, at) -> screen.mapbox(MapboxPlace(listOf(name), at, 0, 16, "")) }
            return places.filter { f ->
                drawn.none { (name, at) -> same(f, listOf(name), at) } && taken.none { it.hits(screen.own(f.best.name, f.best.position)) }
            }
        }

        private fun cell(at: LatLon): Long = (floor(at.lat / CELL).toLong() shl 32) or (floor(at.lon / CELL).toLong() and 0xffffffffL)

        private fun around(grid: Map<Long, List<MapboxPlace>>, at: LatLon): Sequence<MapboxPlace> {
            val row = floor(at.lat / CELL).toLong()
            val column = floor(at.lon / CELL).toLong()
            return (-1L..1L).asSequence().flatMap { dy -> (-1L..1L).asSequence().flatMap { dx -> grid[((row + dy) shl 32) or ((column + dx) and 0xffffffffL)].orEmpty() } }
        }

        /** The room a name takes around its point, in dp, y downwards. */
        private class Box(val x: Double, val y: Double, val left: Double, val top: Double, val right: Double, val bottom: Double) {
            fun hits(o: Box) = x + left < o.x + o.right && o.x + o.left < x + right && y + top < o.y + o.bottom && o.y + o.top < y + bottom
        }

        /** The map at [zoom] around [origin], in dp: where names are written, and the room they take. */
        private class Screen(private val origin: LatLon, private val zoom: Double) {
            private val dp = 40_075_016.0 * cos(Math.toRadians(origin.lat)) / (512 * 2.0.pow(zoom))
            private val kx = 111_320.0 * cos(Math.toRadians(origin.lat)) / dp
            private val ky = 110_574.0 / dp

            private fun x(p: LatLon) = (p.lon - origin.lon) * kx
            private fun y(p: LatLon) = (origin.lat - p.lat) * ky

            /** A name of Mapbox's Standard map (`poi-label`): its icon, and the name, 13 or 18 dp, under it or, for a building, above. */
            fun mapbox(p: MapboxPlace): Box {
                val size = if (p.size < (if (zoom < 17) 5 else 13)) 18.0 else 13.0
                val (wide, lines) = text(p.name, size, 10 * size)
                val half = maxOf(wide, 22.0) / 2 + 4
                val tall = lines * size * 1.2
                return if (p.group in ABOVE) Box(x(p.position), y(p.position), -half, -(11 + 0.6 * size + tall) - 4, half, 15.0)
                else Box(x(p.position), y(p.position), -half, -15.0, half, 11 + 0.8 * size + tall + 4)
            }

            /** One of the app's (MapController.drawPlaces): a disc of 15 dp, the short name under it in 11.5 sp, 8 ems wide at most. */
            fun own(name: String, at: LatLon): Box {
                val (wide, lines) = text(Surroundings.short(name), 11.5, 92.0)
                val half = maxOf(wide, 15.0) / 2 + 2
                return Box(x(at), y(at), -half, -9.5, half, 7.5 + 9.8 + lines * 13.8 + 2)
            }

            /** How wide [name] is written at [size], at most [most], and on how many lines. */
            private fun text(name: String, size: Double, most: Double): Pair<Double, Int> {
                val wide = name.length * 0.55 * size
                return minOf(wide, most) to ceil(wide / most).toInt().coerceIn(1, 3)
            }
        }

        /** The classes whose name Mapbox writes above their point. */
        private val ABOVE = setOf("building", "general", "place_like")

        // ----- What is kept of a tile on the phone, a place a line -----

        private const val FIELD = '\u001f'
        private const val NAMES = '\u001e'

        private fun bare(text: String) = text.replace(FIELD, ' ').replace(NAMES, ' ').replace('\n', ' ')

        private fun line(p: Place) = listOf(bare(p.name), p.position.lat, p.position.lon, p.kind.name, bare(p.category.orEmpty()), p.service?.name.orEmpty()).joinToString(FIELD.toString())

        private fun place(line: String): Place? {
            val f = line.split(FIELD)
            if (f.size < 6) return null
            val at = LatLon(f[1].toDoubleOrNull() ?: return null, f[2].toDoubleOrNull() ?: return null)
            return Place(f[0], at, Kind.entries.firstOrNull { it.name == f[3] } ?: return null, Service.entries.firstOrNull { it.name == f[5] }, category = f[4].ifEmpty { null })
        }

        private fun line(p: MapboxPlace) = listOf(p.names.joinToString(NAMES.toString(), transform = ::bare), p.position.lat, p.position.lon, p.rank, p.size, bare(p.group)).joinToString(FIELD.toString())

        private fun mapboxPlace(line: String): MapboxPlace? {
            val f = line.split(FIELD)
            if (f.size < 6) return null
            val names = f[0].split(NAMES).filter { it.isNotEmpty() }.ifEmpty { return null }
            val at = LatLon(f[1].toDoubleOrNull() ?: return null, f[2].toDoubleOrNull() ?: return null)
            return MapboxPlace(names, at, f[3].toIntOrNull() ?: return null, f[4].toIntOrNull() ?: return null, f[5])
        }

        /** Which go first when there is no room for all: those more services know, then what one goes out to. */
        fun rank(f: Found): Int = f.services.size * 10 + when (f.best.kind) {
            Kind.Food, Kind.Cafe, Kind.Bar, Kind.Bakery, Kind.Culture, Kind.Cinema, Kind.Park -> 3
            Kind.Grocery, Kind.Pharmacy, Kind.Hotel, Kind.Health -> 2
            else -> 0
        }
    }
}
