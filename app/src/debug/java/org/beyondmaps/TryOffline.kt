package org.beyondmaps

import android.util.Log
import com.mapbox.bindgen.Value
import com.mapbox.common.TileRegionLoadOptions
import com.mapbox.common.TileStore
import com.mapbox.geojson.MultiPolygon
import com.mapbox.geojson.Point
import com.mapbox.maps.GlyphsRasterizationMode
import com.mapbox.maps.OfflineManager
import com.mapbox.maps.Style
import com.mapbox.maps.StylePackLoadOptions
import com.mapbox.maps.TilesetDescriptorOptions
import kotlinx.coroutines.launch
import org.beyondmaps.core.Geodesy
import org.beyondmaps.core.LatLon
import org.beyondmaps.core.TravelMode
import kotlin.math.PI
import kotlin.math.asinh
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sinh
import kotlin.math.tan

/** Measures what the map of a trip weighs. */
object TryOffline {
    private fun square(p: LatLon, z: Int): Pair<Int, Int> {
        val n = 1 shl z
        val r = Math.toRadians(p.lat)
        return floor((p.lon + 180) / 360 * n).toInt() to floor((1 - asinh(tan(r)) / PI) / 2 * n).toInt()
    }

    private fun corner(x: Double, y: Double, z: Int): Point {
        val n = (1 shl z).toDouble()
        return Point.fromLngLat(x / n * 360 - 180, Math.toDegrees(atan(sinh(PI * (1 - 2 * y / n)))))
    }

    fun run(graph: Graph, ends: String, min: Int, max: Int, id: String, only: String? = null) {
        graph.scope.launch {
            val stops = ends.split(';').map { p -> p.split(',').map { it.toDouble() }.let { LatLon(it[0], it[1]) } }
            val route = graph.routes.routes(graph.request(stops, TravelMode.Drive)).first()
            val squares = LinkedHashSet<Pair<Int, Int>>()
            for (i in 1 until route.geometry.size) {
                val (a, b) = route.geometry[i - 1] to route.geometry[i]
                val n = (Geodesy.quick(a, b) / 300).toInt() + 1
                for (k in 0..n) {
                    val p = Geodesy.between(a, b, k.toDouble() / n)
                    val dLat = 700 / 111_320.0
                    val dLon = dLat / cos(Math.toRadians(p.lat))
                    for ((s, t) in listOf(0 to 0, 1 to 0, -1 to 0, 0 to 1, 0 to -1)) squares += square(LatLon(p.lat + s * dLat, p.lon + t * dLon), 12)
                }
            }
            Log.i("Offline", "$id: ${(route.distanceM / 1000).toInt()} km, ${squares.size} squares of zoom 12, zooms $min-$max")
            val shape = MultiPolygon.fromLngLats(squares.map { (x, y) ->
                listOf(listOf(corner(x + .1, y + .1, 12), corner(x + .9, y + .1, 12), corner(x + .9, y + .9, 12), corner(x + .1, y + .9, 12), corner(x + .1, y + .1, 12)))
            })
            val manager = OfflineManager()
            val store = TileStore.create()
            val t0 = System.currentTimeMillis()
            if (only == null) manager.loadStylePack(Style.STANDARD, StylePackLoadOptions.Builder().glyphsRasterizationMode(GlyphsRasterizationMode.IDEOGRAPHS_RASTERIZED_LOCALLY).metadata(Value.valueOf("x")).build(), { }) { r ->
                r.fold({ Log.w("Offline", "style: $it") }, { Log.i("Offline", "style: ${it.completedResourceCount}/${it.requiredResourceCount} files, ${it.completedResourceSize / 1000} kB, ${System.currentTimeMillis() - t0} ms") })
            }
            if (only != null) {
                // Each set of tiles apart, one after the other.
                for (set in only.split(',')) {
                    val (name, a, b) = (set.split(':') + listOf("$min", "$max")).let { if (set.count { c -> c == ':' } == 2) set.split(':') else it }
                    val one = manager.createTilesetDescriptor(TilesetDescriptorOptions.Builder().styleURI("mapbox://styles/mapbox/empty-v9").tilesets(listOf("mapbox://mapbox.$name")).minZoom(a.toInt().toByte()).maxZoom(b.toInt().toByte()).build())
                    kotlinx.coroutines.suspendCancellableCoroutine<Unit> { c ->
                        val from = System.currentTimeMillis()
                        store.loadTileRegion("$id-$name-$a", TileRegionLoadOptions.Builder().geometry(shape).descriptors(listOf(one)).acceptExpired(true).build()) { r ->
                            r.fold({ Log.w("Offline", "$name $a-$b: ${it.type} ${it.message}") }, { Log.i("Offline", "$name $a-$b: ${it.requiredResourceCount} packs, ${it.completedResourceSize / 1000} kB, ${System.currentTimeMillis() - from} ms") })
                            c.resumeWith(Result.success(Unit))
                        }
                    }
                }
                return@launch
            }
            val d = manager.createTilesetDescriptor(TilesetDescriptorOptions.Builder().styleURI(Style.STANDARD).minZoom(min.toByte()).maxZoom(max.toByte()).pixelRatio(graph.context.resources.displayMetrics.density).build())
            var told = 0L
            store.loadTileRegion(id, TileRegionLoadOptions.Builder().geometry(shape).descriptors(listOf(d)).acceptExpired(true).build(), { p ->
                if (System.currentTimeMillis() - told > 2_000) { told = System.currentTimeMillis(); Log.i("Offline", "$id: ${p.completedResourceCount}/${p.requiredResourceCount}, ${p.completedResourceSize / 1000} kB, errors ${p.erroredResourceCount}") }
            }) { r ->
                r.fold({ Log.w("Offline", "$id: ${it.type} ${it.message}") }, { Log.i("Offline", "$id: DONE ${it.completedResourceCount}/${it.requiredResourceCount} packs, ${it.completedResourceSize / 1000} kB, ${System.currentTimeMillis() - t0} ms, until ${it.expires}") })
            }
        }
    }
}
