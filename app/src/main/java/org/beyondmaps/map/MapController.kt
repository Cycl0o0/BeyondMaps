package org.beyondmaps.map

import android.animation.ValueAnimator
import android.content.Context
import android.os.SystemClock
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.animation.LinearInterpolator
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.mapbox.android.gestures.MoveGestureDetector
import com.mapbox.android.gestures.StandardScaleGestureDetector
import com.mapbox.bindgen.Value
import com.mapbox.geojson.Feature
import com.mapbox.geojson.LineString
import com.mapbox.geojson.Point
import com.mapbox.maps.CameraOptions
import com.mapbox.maps.ClickInteraction
import com.mapbox.maps.EdgeInsets
import com.mapbox.maps.GeoJSONSourceData
import com.mapbox.maps.ImageHolder
import com.mapbox.maps.LayerPosition
import com.mapbox.maps.LongClickInteraction
import com.mapbox.maps.MapView
import com.mapbox.maps.QueriedRenderedFeature
import com.mapbox.maps.RenderedQueryGeometry
import com.mapbox.maps.RenderedQueryOptions
import com.mapbox.maps.ScreenBox
import com.mapbox.maps.ScreenCoordinate
import com.mapbox.maps.Style
import com.mapbox.maps.extension.style.sources.addSource
import com.mapbox.maps.extension.style.sources.generated.imageSource
import com.mapbox.maps.extension.style.sources.updateImage
import com.mapbox.maps.interactions.standard.generated.StandardPoi
import com.mapbox.maps.interactions.standard.generated.standardPlaceLabels
import com.mapbox.maps.interactions.standard.generated.standardPoi
import com.mapbox.maps.plugin.LocationPuck2D
import com.mapbox.maps.plugin.Plugin
import com.mapbox.maps.plugin.PuckBearing
import com.mapbox.maps.plugin.animation.MapAnimationOptions
import com.mapbox.maps.plugin.animation.easeTo
import com.mapbox.maps.plugin.animation.flyTo
import com.mapbox.maps.plugin.attribution.attribution
import com.mapbox.maps.plugin.compass.CompassPlugin
import com.mapbox.maps.plugin.gestures.OnMoveListener
import com.mapbox.maps.plugin.gestures.OnScaleListener
import com.mapbox.maps.plugin.gestures.gestures
import com.mapbox.maps.plugin.locationcomponent.LocationConsumer
import com.mapbox.maps.plugin.locationcomponent.LocationProvider
import com.mapbox.maps.plugin.locationcomponent.location
import com.mapbox.maps.plugin.logo.LogoPlugin
import com.mapbox.maps.plugin.scalebar.ScaleBarPlugin
import com.mapbox.maps.plugin.viewport.ViewportStatus
import com.mapbox.maps.plugin.viewport.data.DefaultViewportTransitionOptions
import com.mapbox.maps.plugin.viewport.data.FollowPuckViewportStateBearing
import com.mapbox.maps.plugin.viewport.data.FollowPuckViewportStateOptions
import com.mapbox.maps.plugin.viewport.state.FollowPuckViewportState
import com.mapbox.maps.plugin.viewport.viewport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.beyondmaps.core.Bounds
import org.beyondmaps.core.Congestion
import org.beyondmaps.core.Geodesy
import org.beyondmaps.core.Incident
import org.beyondmaps.core.Kind
import org.beyondmaps.core.LatLon
import org.beyondmaps.core.MapWords
import org.beyondmaps.core.Rentals
import org.beyondmaps.core.Route
import org.beyondmaps.core.Surroundings
import org.beyondmaps.core.TravelMode
import org.beyondmaps.core.clean
import org.beyondmaps.data.BaseMap
import org.beyondmaps.data.MapPlaces
import org.beyondmaps.data.Product
import org.beyondmaps.data.Quota
import org.beyondmaps.data.Reach
import org.beyondmaps.palette.INK
import org.beyondmaps.palette.Palettes
import org.beyondmaps.palette.Shades
import org.beyondmaps.palette.WHITE
import org.beyondmaps.palette.faded
import org.beyondmaps.palette.hex
import org.beyondmaps.ui.Icons
import org.json.JSONObject
import org.beyondmaps.data.MapView as View

/** A mark on the map that can be tapped. */
data class Pin(val id: String, val position: LatLon, val kind: Kind, val look: Markers.Look, val label: String?, val chosen: Boolean = false, /** A shared vehicle's icon instead of the kind's. */ val ride: org.beyondmaps.core.Ride? = null)

/** Something the map itself names, tapped. */
data class MapFeature(
    val name: String,
    val position: LatLon,
    val kind: Kind,
    /** It has no name of its own: it is called what it is. */
    val nameless: Boolean = false,
    /** A station of shared bikes, as the map draws it. */
    val station: Boolean = false,
)

/** How the map is drawn. */
data class Scene(val base: BaseMap, val view: View, val shades: Shades, val buildings: Boolean) {
    val dark: Boolean get() = shades.dark
}

/** A recorded day drawn on the map: its ways, its places, and the moment looked at. */
data class Trace(val ways: List<Way>, val spots: List<LatLon>, val moment: LatLon? = null) {
    /** [color]: of the line taken. [faded]: another part of the day is looked at. */
    data class Way(val line: List<LatLon>, val onFoot: Boolean, val known: Boolean, val color: Int?, val faded: Boolean)
}

enum class Following { None, Position, Heading, Guidance }

/** Room taken by what is drawn over the map, in pixels. */
data class Insets(val left: Int = 0, val top: Int = 0, val right: Int = 0, val bottom: Int = 0)

/**
 * The map: one renderer for the maps of the four services, and over it the app's own layers, which survive a change of
 * map. Everything here runs on the main thread.
 */
class MapController(
    private val context: Context,
    private val styles: BaseStyles,
    private val keys: Keys,
    private val quota: Quota,
    private val scope: CoroutineScope,
    /** Where the tiles of another service are asked: at the service, or at the site that asks in the app's place. */
    private val tiles: (String) -> String = { it },
) {
    private val density = context.resources.displayMetrics.density
    private var view: MapView? = null
    private val map get() = view?.mapboxMap
    private var scene: Scene? = null
    private var drawn: Scene? = null
    private var loading: Job? = null

    /** The scene whose style Mapbox refused, once it was said. */
    private var refused: Scene? = null

    // What is shown, kept to be drawn again after a change of style.
    private var pins: List<Pin> = emptyList()
    private var routes: List<Route> = emptyList()
    private var chosen = 0
    private var travelled = 0.0
    private var turnAt: Pair<List<LatLon>, Double>? = null
    private var ends: List<Pair<LatLon, Boolean>> = emptyList()
    private var trace: Trace? = null
    private var reach: Reach? = null
    private var incidents: List<Incident> = emptyList()
    private var rentals: List<org.beyondmaps.core.Rental> = emptyList()
    private var vehicles: List<org.beyondmaps.core.Vehicle> = emptyList()
    private var indoor: org.beyondmaps.core.IndoorPlan? = null
    private var floor: String? = null
    private var indoorWatch: com.mapbox.common.Cancelable? = null

    /** The floors of Mapbox's own plan inside the building looked at, and the one shown: none outside one. */
    var onFloors: (floors: List<Pair<String, String>>, chosen: String?) -> Unit = { _, _ -> }
    private var places: List<org.beyondmaps.core.Found> = emptyList()
    private var rented: String? = null
    private var insets = Insets()

    var onFeature: (MapFeature) -> Unit = {}
    var onPin: (String) -> Unit = {}
    var onRoute: (Int) -> Unit = {}
    var onIncident: (Incident) -> Unit = {}

    /** A station or a shared vehicle, by its id. */
    var onRental: (String) -> Unit = {}

    /** A vehicle of public transport touched: the id of its run. */
    var onVehicle: (String) -> Unit = {}
    /** One of the places of HERE, TomTom and Esri, by its index in [setPlaces]'s list. */
    var onPlace: (Int) -> Unit = {}
    var onTap: (LatLon) -> Unit = {}

    /** The person's own position was tapped. */
    var onSelf: () -> Unit = {}
    var onLongPress: (LatLon) -> Unit = {}

    /** The person moved the map by hand. */
    var onMoved: () -> Unit = {}

    /** The map came to rest: what it shows, and its zoom. */
    var onSettled: (Bounds, Double) -> Unit = { _, _ -> }
    var onSceneFailed: (BaseMap, org.beyondmaps.data.Failure) -> Unit = { _, _ -> }

    var following by mutableStateOf(Following.None)
        private set
    var bearing by mutableDoubleStateOf(0.0)
        private set
    var pitch by mutableDoubleStateOf(0.0)
        private set

    val center: LatLon? get() = map?.cameraState?.center?.let { LatLon(it.latitude(), it.longitude()) }
    val zoom: Double get() = map?.cameraState?.zoom ?: 14.0

    // ----- The phone's position -----

    private inner class Feed : LocationProvider {
        private val consumers = LinkedHashSet<LocationConsumer>()
        private var last: Triple<Point, Double?, Double?>? = null
        val position: Point? get() = last?.first

        override fun registerLocationConsumer(locationConsumer: LocationConsumer) {
            consumers += locationConsumer
            last?.let { (p, b, a) -> send(locationConsumer, p, b, a, 0) }
        }

        override fun unRegisterLocationConsumer(locationConsumer: LocationConsumer) {
            consumers -= locationConsumer
        }

        fun push(at: LatLon, bearing: Double?, accuracy: Double?, animateMs: Long) {
            val p = Point.fromLngLat(at.lon, at.lat)
            last = Triple(p, bearing ?: last?.second, accuracy)
            consumers.forEach { send(it, p, bearing, accuracy, animateMs) }
        }

        fun turn(bearing: Double) {
            last = last?.copy(second = bearing)
            consumers.forEach { it.onBearingUpdated(bearing, options = { duration = 180 }) }
        }

        private fun send(c: LocationConsumer, p: Point, bearing: Double?, accuracy: Double?, animateMs: Long) {
            val smooth: ValueAnimator.() -> Unit = {
                duration = animateMs
                interpolator = LinearInterpolator()
            }
            c.onLocationUpdated(p, options = smooth)
            if (bearing != null) c.onBearingUpdated(bearing, options = { duration = minOf(animateMs, 600) })
            c.onHorizontalAccuracyRadiusUpdated(accuracy ?: 0.0, options = smooth)
        }
    }

    private val feed = Feed()
    private var guiding = false

    fun position(at: LatLon, bearing: Double?, accuracyM: Double?, animateMs: Long = 900) = feed.push(at, bearing, accuracyM, animateMs)
    fun heading(degrees: Double) = feed.turn(degrees)

    private fun dressPuck() {
        val location = view?.location ?: return
        location.updateSettings {
            enabled = true
            locationPuck = if (guiding) LocationPuck2D(bearingImage = ImageHolder.from(Markers.arrow(density, shades.map.puck)), shadowImage = ImageHolder.from(Markers.nothing))
            else LocationPuck2D(topImage = ImageHolder.from(Markers.puck(density, shades.map.puck)), bearingImage = ImageHolder.from(Markers.cone(density, shades.map.puck)), shadowImage = ImageHolder.from(Markers.nothing))
            puckBearing = PuckBearing.HEADING
            puckBearingEnabled = true
            showAccuracyRing = !guiding
            accuracyRingColor = faded(shades.map.puck, 0.15)
            accuracyRingBorderColor = faded(shades.map.puck, 0.3)
            pulsingEnabled = false
            // The stops of buses and trams are drawn over "top": on the way, nothing may cover the arrow.
            slot = if (guiding) null else "top"
        }
    }

    /**
     * Without a network the streets come from the tiles kept on the phone, which stop at zoom 14: the map looks for those
     * of two zooms above its own while it waits. With one, four zooms above are enough to fill the screen at once.
     */
    var alone = false
        set(value) {
            field = value
            map?.setPrefetchZoomDelta(if (value) 2 else 4)
        }

    // ----- Life -----

    fun attach(mapView: MapView, start: CameraOptions) {
        view = mapView
        drawn = null
        val map = mapView.mapboxMap
        map.setCamera(start)
        alone = alone
        // The map of a car comes without any of these.
        mapView.getPlugin<CompassPlugin>(Plugin.MAPBOX_COMPASS_PLUGIN_ID)?.enabled = false
        mapView.getPlugin<ScaleBarPlugin>(Plugin.MAPBOX_SCALEBAR_PLUGIN_ID)?.enabled = false
        mapView.location.setLocationProvider(feed)
        dressPuck()
        placeCredits()
        watchIndoor(map)

        map.subscribeCameraChanged {
            if (kotlin.math.abs(it.cameraState.bearing - bearing) > 0.3) bearing = it.cameraState.bearing
            if (kotlin.math.abs(it.cameraState.pitch - pitch) > 0.3) pitch = it.cameraState.pitch
        }
        map.subscribeMapIdle { settled() }
        // A token Mapbox will not take leaves its map empty without a word: said once for what is shown.
        map.subscribeMapLoadingError { e ->
            val shown = scene
            if (e.type == com.mapbox.maps.MapLoadingErrorType.STYLE && shown != null && shown.base == BaseMap.Mapbox && refused != shown && refusal(e.message)) {
                refused = shown
                onSceneFailed(BaseMap.Mapbox, org.beyondmaps.data.Failure.KeyRefused)
            }
        }
        mapView.viewport.addStatusObserver { _, to, reason ->
            if (to == ViewportStatus.Idle && following != Following.None && reason == com.mapbox.maps.plugin.viewport.data.ViewportStatusChangeReason.USER_INTERACTION) {
                following = Following.None
                onMoved()
            }
        }
        mapView.gestures.addOnMoveListener(object : OnMoveListener {
            override fun onMoveBegin(detector: MoveGestureDetector) {
                // The person takes over.
                aim = null
                onMoved()
            }

            override fun onMove(detector: MoveGestureDetector) = false
            override fun onMoveEnd(detector: MoveGestureDetector) = Unit
        })

        mapView.gestures.addOnScaleListener(object : OnScaleListener {
            override fun onScaleBegin(detector: StandardScaleGestureDetector) {
                aim = null
            }
            override fun onScale(detector: StandardScaleGestureDetector) = Unit
            override fun onScaleEnd(detector: StandardScaleGestureDetector) = Unit
        })

        map.addInteraction(ClickInteraction.layer(PINS, radius = 8.0) { f, _ ->
            f.properties.optString("id").takeIf { it.isNotEmpty() }?.let(onPin)
            true
        })
        map.addInteraction(ClickInteraction.layer(INCIDENTS, radius = 8.0) { f, _ ->
            incidents.getOrNull(f.properties.optInt("i", -1))?.let(onIncident)
            true
        })
        map.addInteraction(ClickInteraction.layer(PLACES, radius = 6.0) { f, _ ->
            f.properties.optInt("i", -1).takeIf { it >= 0 }?.let(onPlace)
            true
        })
        map.addInteraction(ClickInteraction.layer(VEHICLES, radius = 8.0) { f, _ ->
            f.properties.optString("trip").takeIf { it.isNotEmpty() }?.let(onVehicle)
            true
        })
        map.addInteraction(ClickInteraction.layer(RENTALS, radius = 8.0) { f, _ ->
            f.properties.optString("id").takeIf { it.isNotEmpty() }?.let(onRental)
            true
        })
        map.addInteraction(ClickInteraction.layer("$ROUTE-other", radius = 14.0) { f, _ ->
            onRoute(f.properties.optInt("route", 0))
            true
        })
        // The names these features give themselves throw when there is none, as for a fountain: their properties are read.
        map.addInteraction(ClickInteraction.standardPoi { poi, context ->
            if (onDot(context.screenCoordinate)) return@standardPoi true.also { onSelf() }
            val p = poi.properties
            val sort = p.word("maki") ?: p.word("class")
            val name = p.word("name") ?: sort?.let { unnamed(it) } ?: return@standardPoi false
            // Mapbox draws a station of shared bikes as a stop of transit: `transit_mode` bicycle, `transit_network` bicycle-share.
            val station = p.word("transit_mode") == "bicycle" || Rentals.isStation(listOfNotNull(p.word("transit_network"), p.word("maki"), p.word("class")).joinToString(" "))
            onFeature(MapFeature(name, LatLon(poi.geometry.latitude(), poi.geometry.longitude()), kind(p.word("class"), p.word("maki"), p.word("transit_mode"), p.word("transit_stop_type")), p.word("name") == null, station))
            true
        })
        map.addInteraction(ClickInteraction.standardPlaceLabels { label, context ->
            if (onDot(context.screenCoordinate)) return@standardPlaceLabels true.also { onSelf() }
            val name = label.properties.word("name")
            val at = label.geometry as? Point
            if (name != null && at != null) onFeature(MapFeature(name, LatLon(at.latitude(), at.longitude()), Kind.Area))
            name != null && at != null
        })
        map.addInteraction(ClickInteraction { context ->
            val p = context.coordinateInfo.coordinate
            if (onDot(context.screenCoordinate)) onSelf() else tapped(LatLon(p.latitude(), p.longitude()), context.screenCoordinate)
            true
        })
        map.addInteraction(LongClickInteraction { context ->
            val p = context.coordinateInfo.coordinate
            onLongPress(LatLon(p.latitude(), p.longitude()))
            true
        })
        scene?.let { show(it) }
        wanted?.let { (mode, zoom) -> mapView.post { follow(mode, zoom) } }
        wanted = null
        // A link opens the app before there is a map: it starts where the link leads, then again once its size is known.
        arriving = true
        aim?.invoke()
        mapView.post {
            aim?.invoke()
            arriving = false
        }
    }

    fun detach(mapView: MapView) {
        if (view === mapView) view = null
    }

    /** A text property; null when it is missing, empty, or null in the JSON. */
    private fun JSONObject.word(key: String): String? = if (isNull(key)) null else optString(key).clean()

    /** What a place without a name is called: what it is. */
    private fun unnamed(sort: String): String = MapWords.of(Surroundings.word(sort).orEmpty(), context.resources.configuration.locales[0].language).replaceFirstChar { it.uppercase() }

    /** A touch on the dot of the person's position, with room for a finger around it. */
    private fun onDot(at: ScreenCoordinate): Boolean {
        val dot = feed.position?.let { map?.pixelForCoordinate(it) } ?: return false
        return !guiding && kotlin.math.hypot(dot.x - at.x, dot.y - at.y) < 24 * density
    }

    private fun settled() {
        val map = map ?: return
        val size = map.getSize()
        val box = runCatching {
            map.coordinateBoundsForCamera(CameraOptions.Builder().center(map.cameraState.center).zoom(map.cameraState.zoom).build())
        }.getOrNull() ?: return
        if (size.width <= 0) return
        onSettled(Bounds(box.south(), box.west(), box.north(), box.east()), map.cameraState.zoom)
    }

    /** The maps of the other services have no ready-made interactions: the name under the finger is looked for. */
    private fun tapped(at: LatLon, screen: ScreenCoordinate) {
        val map = map
        if (map == null || drawn?.base == BaseMap.Mapbox) return onTap(at)
        val r = 14.0 * density
        val box = ScreenBox(ScreenCoordinate(screen.x - r, screen.y - r), ScreenCoordinate(screen.x + r, screen.y + r))
        map.queryRenderedFeatures(RenderedQueryGeometry(box), RenderedQueryOptions(null, null)) { found ->
            val feature = found.value.orEmpty().firstNotNullOfOrNull(::named)
            if (feature != null) onFeature(feature) else onTap(at)
        }
    }

    private fun named(f: QueriedRenderedFeature): MapFeature? {
        val feature = f.queriedFeature.feature
        val at = feature.geometry() as? Point ?: return null
        val p = feature.properties() ?: return null
        val name = listOf("name:fr", "name", "_name", "_name_global").firstNotNullOfOrNull { p.get(it)?.takeIf { v -> v.isJsonPrimitive }?.asString.clean() } ?: return null
        val about = listOf("category", "kind", "kind_detail", "class", "poi_type", "icon").mapNotNull { p.get(it)?.takeIf { v -> v.isJsonPrimitive }?.asString }
        val layer = f.queriedFeature.sourceLayer.orEmpty().lowercase()
        val area = "place" in layer || "city" in layer || "admin" in layer || "boundar" in layer
        return MapFeature(name, LatLon(at.latitude(), at.longitude()), if (area) Kind.Area else kind(*about.toTypedArray()), station = !area && Rentals.isStation(about.joinToString(" ")))
    }

    private fun kind(vararg words: String?): Kind = Kind.of(*words)

    // ----- Styles -----

    fun show(next: Scene) {
        scene = next
        val map = map ?: return
        val before = drawn
        if (before == next) return
        loading?.cancel()
        if (before?.shades != next.shades) {
            made.clear()
            dressPuck()
        }
        if (next.base == BaseMap.Mapbox) {
            val satellite = next.view == View.Satellite
            if (before?.base == BaseMap.Mapbox && (before.view == View.Satellite) == satellite && before.shades == next.shades) {
                // The same style with other settings: no need to load it again.
                drawn = next
                map.getStyle { style ->
                    configure(style, next)
                    clearOverlays(style)
                    overlays(style, next)
                    placeCredits()
                }
                return
            }
            map.loadStyle(StandardMap.json(next)) { style ->
                if (scene != next) return@loadStyle
                drawn = next
                overlays(style, next)
                placeCredits()
            }
            return
        }
        loading = scope.launch {
            try {
                val json = withContext(Dispatchers.Default) { styles.json(next.base, next.view, next.dark) }
                this@MapController.map?.loadStyle(json) { style ->
                    if (scene != next) return@loadStyle
                    drawn = next
                    overlays(style, next)
                    placeCredits()
                }
            } catch (e: org.beyondmaps.data.ServiceException) {
                onSceneFailed(next.base, e.failure)
            }
        }
    }

    private fun configure(style: Style, s: Scene) {
        for ((name, value) in StandardMap.settings(s)) {
            style.setStyleImportConfigProperty("basemap", name, when (value) { is Boolean -> Value.valueOf(value); is Double -> Value.valueOf(value); else -> Value.valueOf(value.toString()) }).error?.let { Log.w(TAG, "basemap $name: $it") }
        }
    }

    private val standard get() = drawn?.base == BaseMap.Mapbox

    private fun clearOverlays(style: Style) {
        OVERLAYS.forEach { if (style.styleLayerExists(it)) style.removeStyleLayer(it) }
        SOURCES.forEach { if (style.styleSourceExists(it)) style.removeStyleSource(it) }
    }

    private fun overlays(style: Style, s: Scene) {
        val firstLabel = if (standard) null else style.styleLayers.firstOrNull { it.type == "symbol" }?.id
        // The slots of Standard, and "over" for what not even the name of a town may cover: without a slot, a layer is over all of it.
        fun layer(json: String, slot: String) {
            val body = if (standard && slot != "over") json.replaceFirst("{", "{\"slot\":\"$slot\",") else json
            val value = Value.fromJson(body).value ?: return Log.w(TAG, "layer JSON: ${Value.fromJson(body).error}").let { }
            val position = if (!standard && slot == "middle" && firstLabel != null) LayerPosition(null, firstLabel, null) else null
            style.addStyleLayer(value, position).error?.let { Log.w(TAG, "layer: $it in ${json.take(60)}") }
        }
        fun source(id: String, json: String) {
            Value.fromJson(json).value?.let { v -> style.addStyleSource(id, v).error?.let { Log.w(TAG, "source $id: $it") } }
        }
        fun geo(id: String) = source(id, """{"type":"geojson","data":{"type":"FeatureCollection","features":[]},"tolerance":0.2}""")

        val look = s.shades.map

        images(style)
        if (s.view == View.Transit && keys.here.isNotEmpty() && quota.allows(Product.HereTiles, 60)) {
            source(NETWORK, """{"type":"vector","tiles":["${tiles("$NETWORK_TILES&apiKey=${keys.here}")}"],"minzoom":6,"maxzoom":15,"attribution":"© HERE"}""")
            val color = hex(look.network)
            layer("""{"id":"$NETWORK-rail","type":"line","source":"$NETWORK","source-layer":"transit","filter":["all",["==",["get","kind"],"train"],["!",["has","colour"]]],
                "layout":{"line-cap":"round","line-join":"round"},"paint":{"line-color":"$color","line-width":["interpolate",["linear"],["zoom"],6,0.8,14,2.2],"line-emissive-strength":1}}""", "middle")
            for ((id, hue, wide) in listOf(Triple("edge", "\"${hex(look.halo)}\"", 2.4), Triple("line", """["coalesce",["get","colour"],"$color"]""", 0.0))) {
                layer("""{"id":"$NETWORK-$id","type":"line","source":"$NETWORK","source-layer":"transit","minzoom":9,"filter":["any",["has","colour"],["in",["get","kind"],["literal",["subway","light_rail","monorail","funicular"]]]],
                    "layout":{"line-cap":"round","line-join":"round","line-sort-key":["coalesce",["get","sort_rank"],0]},
                    "paint":{"line-color":$hue,"line-emissive-strength":1,
                    "line-width":["interpolate",["linear"],["zoom"],9,${1.6 + wide / 2},12,${3.0 + wide},15,${5.0 + wide},18,${8.0 + wide}],
                    "line-offset":["interpolate",["linear"],["zoom"],10,0,13,["*",3.2,["coalesce",["get","logical_offset"],0]],18,["*",8,["coalesce",["get","logical_offset"],0]]]}}""", "middle")
            }
        }
        if (s.view == View.Drive) traffic(s, ::source, ::layer)

        val (line, casing, other, otherCasing) = listOf(look.route, look.routeEdge, look.otherRoute, look.otherEdge).map(::hex)
        // What a building hides of the way shows through it.
        val hidden = 0.45
        val width = { extra: Double -> """["interpolate",["exponential",1.4],["zoom"],4,${2.5 + extra * 0.5},10,${4.5 + extra},14,${7.0 + extra},18,${15.0 + extra}]""" }
        // In a recorded day, the part looked at stands out.
        val opacity = """["case",["==",["get","faded"],true],0.35,1]"""
        // How far one gets: the outlines of the bands, over the picture of their areas.
        geo(REACH)
        layer("""{"id":"$REACH-edge","type":"line","source":"$REACH","paint":{"line-color":"${hex(look.reachEdge)}","line-width":["match",["get","band"],2,2.5,1.2],"line-opacity":0.9,"line-emissive-strength":1}}""", "middle")
        drawReach()
        geo(AREAS)
        layer("""{"id":"$AREAS-fill","type":"fill","source":"$AREAS","paint":{"fill-color":"$line","fill-opacity":0.14,"fill-emissive-strength":1}}""", "middle")
        layer("""{"id":"$AREAS-edge","type":"line","source":"$AREAS","layout":{"line-join":"round"},"paint":{"line-color":"$line","line-width":2.5,"line-emissive-strength":1}}""", "middle")
        drawAreas()
        geo(YEAR)
        layer("""{"id":"$YEAR-glow","type":"line","source":"$YEAR","layout":{"line-cap":"round","line-join":"round"},
            "paint":{"line-color":"$line","line-width":["interpolate",["exponential",1.4],["zoom"],4,5,10,9,14,16,18,30],"line-blur":["interpolate",["linear"],["zoom"],4,4,14,12],"line-opacity":0.18,"line-emissive-strength":1}}""", "middle")
        layer("""{"id":"$YEAR-line","type":"line","source":"$YEAR","layout":{"line-cap":"round","line-join":"round"},
            "paint":{"line-color":"$line","line-width":["interpolate",["exponential",1.4],["zoom"],4,1.6,10,2.6,14,5,18,11],"line-opacity":0.8,"line-emissive-strength":1}}""", "middle")
        drawYear()
        geo(ROUTE)
        val round = """"layout":{"line-cap":"round","line-join":"round"}"""
        layer("""{"id":"$ROUTE-other-edge","type":"line","source":"$ROUTE","filter":["==",["get","part"],"other"],$round,"paint":{"line-color":"$otherCasing","line-width":${width(3.0)},"line-emissive-strength":1}}""", "middle")
        layer("""{"id":"$ROUTE-other","type":"line","source":"$ROUTE","filter":["==",["get","part"],"other"],$round,"paint":{"line-color":"$other","line-width":${width(0.0)},"line-emissive-strength":1}}""", "middle")
        layer("""{"id":"$ROUTE-edge","type":"line","source":"$ROUTE","filter":["==",["get","part"],"whole"],$round,"paint":{"line-color":"$casing","line-width":${width(3.5)},"line-occlusion-opacity":$hidden,"line-emissive-strength":1}}""", "middle")
        layer("""{"id":"$ROUTE-line","type":"line","source":"$ROUTE","filter":["==",["get","part"],"way"],$round,
            "paint":{"line-color":["match",["get","flow"],"Moderate","#ffad1f","Heavy","#f0563d","Severe","#b3132b","$line"],"line-width":${width(0.0)},"line-occlusion-opacity":$hidden,"line-emissive-strength":1}}""", "middle")
        layer("""{"id":"$ROUTE-ride-edge","type":"line","source":"$ROUTE","filter":["==",["get","part"],"ride"],$round,"paint":{"line-color":"${hex(look.halo)}","line-width":${width(3.5)},"line-opacity":$opacity,"line-emissive-strength":1}}""", "middle")
        layer("""{"id":"$ROUTE-ride","type":"line","source":"$ROUTE","filter":["==",["get","part"],"ride"],$round,"paint":{"line-color":["get","color"],"line-width":${width(0.0)},"line-opacity":$opacity,"line-emissive-strength":1}}""", "middle")
        layer("""{"id":"$ROUTE-gap","type":"line","source":"$ROUTE","filter":["==",["get","part"],"gap"],"paint":{"line-color":"${hex(look.gap)}","line-width":2.5,"line-opacity":$opacity,"line-dasharray":[2,2.5],"line-emissive-strength":1}}""", "middle")
        layer("""{"id":"$ROUTE-walk","type":"line","source":"$ROUTE","filter":["==",["get","part"],"walk"],$round,"paint":{"line-color":["coalesce",["get","color"],"$line"],"line-width":["interpolate",["linear"],["zoom"],10,3.5,18,7],"line-dasharray":[0.01,1.7],"line-opacity":$opacity,"line-emissive-strength":1}}""", "middle")
        geo(TURN)
        layer("""{"id":"$TURN-edge","type":"line","source":"$TURN","filter":["==",["geometry-type"],"LineString"],$round,"paint":{"line-color":"$casing","line-width":["interpolate",["exponential",1.4],["zoom"],14,7,18,14],"line-occlusion-opacity":$hidden,"line-emissive-strength":1}}""", "middle")
        layer("""{"id":"$TURN-line","type":"line","source":"$TURN","filter":["==",["geometry-type"],"LineString"],$round,"paint":{"line-color":"#ffffff","line-width":["interpolate",["exponential",1.4],["zoom"],14,4,18,9],"line-occlusion-opacity":$hidden,"line-emissive-strength":1}}""", "middle")
        layer("""{"id":"$TURN-head","type":"symbol","source":"$TURN","filter":["==",["geometry-type"],"Point"],"layout":{"icon-image":"turn-head","icon-rotate":["get","bearing"],"icon-rotation-alignment":"map","icon-pitch-alignment":"map","icon-allow-overlap":true,"icon-ignore-placement":true,"icon-size":["interpolate",["exponential",1.4],["zoom"],14,0.5,18,1.1]},"paint":{"icon-emissive-strength":1}}""", "middle")
        geo(ENDS)
        layer("""{"id":"$ENDS","type":"symbol","source":"$ENDS","layout":{"icon-image":["get","icon"],"icon-allow-overlap":true,"icon-pitch-alignment":"map"},"paint":{"icon-emissive-strength":1}}""", "over")
        // The plan inside a building, one floor at a time, from OpenStreetMap: over the buildings, which would hide it.
        geo(INDOOR)
        val inside = look.inside.map(::hex)
        layer("""{"id":"$INDOOR-floor","type":"fill","source":"$INDOOR","minzoom":16.5,"filter":["in",["get","part"],["literal",["Floor","Area"]]],"paint":{"fill-color":"${inside[0]}","fill-opacity":0.94,"fill-emissive-strength":1}}""", "top")
        layer("""{"id":"$INDOOR-corridor","type":"fill","source":"$INDOOR","minzoom":16.5,"filter":["==",["get","part"],"Corridor"],"paint":{"fill-color":"${inside[1]}","fill-emissive-strength":1}}""", "top")
        layer("""{"id":"$INDOOR-room","type":"fill","source":"$INDOOR","minzoom":16.5,"filter":["==",["get","part"],"Room"],"paint":{"fill-color":"${inside[2]}","fill-emissive-strength":1}}""", "top")
        layer("""{"id":"$INDOOR-edge","type":"line","source":"$INDOOR","minzoom":16.5,"filter":["in",["get","part"],["literal",["Room","Corridor","Floor"]]],"paint":{"line-color":"${inside[3]}","line-width":1,"line-emissive-strength":1}}""", "top")
        layer("""{"id":"$INDOOR-wall","type":"line","source":"$INDOOR","minzoom":16.5,"filter":["==",["get","part"],"Wall"],"paint":{"line-color":"${inside[4]}","line-width":2,"line-emissive-strength":1}}""", "top")
        layer("""{"id":"$INDOOR-door","type":"circle","source":"$INDOOR","minzoom":17.5,"filter":["==",["get","part"],"Door"],"paint":{"circle-radius":2.5,"circle-color":"${inside[1]}","circle-stroke-color":"${inside[4]}","circle-stroke-width":1,"circle-emissive-strength":1}}""", "top")
        layer("""{"id":"$INDOOR-name","type":"symbol","source":"$INDOOR","minzoom":17,"filter":["has","name"],"layout":{"text-field":["get","name"],"text-size":11.5,"text-font":${font(s.base)},"text-max-width":7,"icon-image":["coalesce",["get","icon"],""],"text-anchor":["case",["has","icon"],"top","center"],"text-offset":["case",["has","icon"],["literal",[0,0.85]],["literal",[0,0]]],"text-optional":true,"icon-optional":false},
            "paint":{"icon-emissive-strength":1,"text-emissive-strength":1,"text-color":"${hex(look.insideText)}","text-halo-color":"${inside[1]}","text-halo-width":1.2}}""", "top")
        // The vehicles of public transport where they are now: their line's badge, and in front of it the point of where they
        // go; without live data, where their timetable has them, a little faded.
        geo(VEHICLES)
        layer("""{"id":"$VEHICLES-nose","type":"symbol","source":"$VEHICLES","minzoom":13,"filter":["get","moving"],"layout":{"icon-image":"vehicle-nose","icon-rotate":["get","bearing"],"icon-rotation-alignment":"map","icon-offset":[0,-17],"icon-allow-overlap":true,"icon-ignore-placement":true},
            "paint":{"icon-emissive-strength":1,"icon-opacity":["case",["get","live"],1,0.7]}}""", "top")
        layer("""{"id":"$VEHICLES","type":"symbol","source":"$VEHICLES","minzoom":13,"layout":{"icon-image":["get","icon"],"icon-allow-overlap":true,"icon-ignore-placement":true,"symbol-sort-key":["get","order"]},
            "paint":{"icon-emissive-strength":1,"icon-opacity":["case",["get","live"],1,0.7]}}""", "top")
        // Shared vehicles: a disc for each spot, and how many there are beside a station's. The one looked at comes first.
        geo(RENTALS)
        layer("""{"id":"$RENTALS","type":"symbol","source":"$RENTALS","minzoom":14.5,"layout":{"icon-image":["get","icon"],"icon-size":["case",["get","chosen"],1.3,1],"icon-padding":1,"symbol-sort-key":["get","order"],
            "text-field":["get","label"],"text-size":12.5,"text-font":${font(s.base)},"text-anchor":"left","text-offset":[1.05,0],"text-optional":true},
            "paint":{"icon-emissive-strength":1,"text-emissive-strength":1,"text-color":"${hex(look.label)}","text-halo-color":"${hex(look.halo)}","text-halo-width":1.6}}""", "top")
        geo(INCIDENTS)
        layer("""{"id":"$INCIDENTS","type":"symbol","source":"$INCIDENTS","minzoom":9,"layout":{"icon-image":["get","icon"],"icon-size":["interpolate",["linear"],["zoom"],9,0.6,14,1],"icon-allow-overlap":false,"icon-padding":4},"paint":{"icon-emissive-strength":1}}""", "top")
        geo(PINS)
        // The places of HERE, TomTom and Esri that Mapbox does not know, quieter than its own: over the buildings, which would hide them,
        // and kept away from what Mapbox shows (MapPlaces.without), so that its names keep their room.
        geo(PLACES)
        layer("""{"id":"$PLACES","type":"symbol","source":"$PLACES","minzoom":${MapPlaces.SHOWN_FROM},"layout":{"icon-image":["get","icon"],"icon-padding":2,"symbol-sort-key":["get","order"],
            "text-field":["get","name"],"text-size":11.5,"text-font":${font(s.base)},"text-anchor":"top","text-offset":[0,0.85],"text-max-width":8,"text-optional":true},
            "paint":{"icon-emissive-strength":1,"text-emissive-strength":1,"text-color":"${hex(look.quiet)}","text-halo-color":"${hex(look.halo)}","text-halo-width":1.4}}""", "top")
        layer("""{"id":"$PINS","type":"symbol","source":"$PINS","layout":{"icon-image":["get","icon"],"icon-anchor":"bottom","icon-allow-overlap":true,"icon-ignore-placement":false,"symbol-sort-key":["get","order"],
            "text-field":["get","label"],"text-size":13,"text-font":${font(s.base)},"text-anchor":"top","text-offset":[0,0.2],"text-max-width":9,"text-optional":true,"text-allow-overlap":false},
            "paint":{"icon-emissive-strength":1,"text-emissive-strength":1,"text-color":"${hex(look.label)}","text-halo-color":"${hex(look.halo)}","text-halo-width":1.6}}""", "over")
        drawPins()
        drawRoutes()
        drawTurn()
        drawEnds()
        drawIncidents()
        drawRentals()
        drawPlaces()
        drawVehicles()
        drawIndoor()
    }

    /** Only the fonts a service publishes can be used on its map. */
    private fun font(base: BaseMap): String = when (base) {
        BaseMap.Here -> """["FiraGO-Regular"]"""
        BaseMap.TomTom -> """["Noto-Medium"]"""
        BaseMap.Esri -> """["Arial Regular"]"""
        BaseMap.Mapbox -> """["DIN Pro Medium","Arial Unicode MS Regular"]"""
    }

    private fun traffic(s: Scene, source: (String, String) -> Unit, layer: (String, String) -> Unit) {
        val colors = listOf("#ffad1f", "#f0563d", "#b3132b")
        val closed = hex(s.shades.map.closed)
        if (s.base == BaseMap.Mapbox) {
            source(TRAFFIC, """{"type":"vector","url":"mapbox://mapbox.mapbox-traffic-v1"}""")
            layer("""{"id":"$TRAFFIC-flow","type":"line","source":"$TRAFFIC","source-layer":"traffic","minzoom":6,"filter":["in",["get","congestion"],["literal",["moderate","heavy","severe"]]],
                "layout":{"line-cap":"round","line-join":"round"},"paint":{"line-color":["match",["get","congestion"],"moderate","${colors[0]}","heavy","${colors[1]}","${colors[2]}"],
                "line-width":["interpolate",["exponential",1.3],["zoom"],7,1.2,12,2.6,16,5.5],"line-offset":["interpolate",["linear"],["zoom"],9,0.8,16,5],"line-emissive-strength":1}}""", "middle")
            layer("""{"id":"$TRAFFIC-closed","type":"line","source":"$TRAFFIC","source-layer":"traffic","minzoom":10,"filter":["==",["get","closed"],"yes"],
                "paint":{"line-color":"$closed","line-width":["interpolate",["linear"],["zoom"],10,1.5,16,4],"line-dasharray":[1.2,1.2],"line-emissive-strength":1}}""", "middle")
        } else if (keys.tomtom.isNotEmpty() && quota.allows(Product.TomTomTraffic, 100)) {
            source(TRAFFIC, """{"type":"vector","tiles":["${tiles("$TRAFFIC_TILES&key=${keys.tomtom}")}"],"minzoom":6,"maxzoom":18}""")
            layer("""{"id":"$TRAFFIC-flow","type":"line","source":"$TRAFFIC","source-layer":"Traffic flow","filter":["all",["<",["get","relative_speed"],0.72],["!=",["get","road_closure"],true]],
                "layout":{"line-cap":"round","line-join":"round"},"paint":{"line-color":["step",["get","relative_speed"],"${colors[2]}",0.3,"${colors[1]}",0.52,"${colors[0]}"],
                "line-width":["interpolate",["exponential",1.3],["zoom"],7,1.2,12,2.6,16,5.5],"line-offset":["interpolate",["linear"],["zoom"],9,0.8,16,5]}}""", "middle")
            layer("""{"id":"$TRAFFIC-closed","type":"line","source":"$TRAFFIC","source-layer":"Traffic flow","minzoom":10,"filter":["==",["get","road_closure"],true],
                "paint":{"line-color":"$closed","line-width":["interpolate",["linear"],["zoom"],10,1.5,16,4],"line-dasharray":[1.2,1.2]}}""", "middle")
        }
    }

    /** The marks already drawn, in the colors of the scene: another theme, and they are drawn again. */
    private val made = HashMap<String, android.graphics.Bitmap>()

    /** The colors the map is drawn in, or is about to be. */
    private val shades: Shades get() = (scene ?: drawn)?.shades ?: Palettes.default.day

    private fun images(style: Style) {
        style.addImage("turn-head", made.getOrPut("turn-head") { Markers.arrowHead(density) })
        style.addImage("vehicle-nose", Markers.nose(shades.text, density))
        style.addImage("end", made.getOrPut("end") { Markers.disc(null, INK, WHITE, density, 6f) })
        style.addImage("spot", made.getOrPut("spot") { Markers.disc(null, shades.action, WHITE, density, 6.5f) })
        style.addImage("moment", made.getOrPut("moment") { Markers.disc(null, shades.go, INK, density, 8f, edge = INK) })
        style.addImage("stop", made.getOrPut("stop") { Markers.disc(null, WHITE, WHITE, density, 4.5f, edge = INK) })
    }

    private fun Style.need(name: String, make: () -> android.graphics.Bitmap): String {
        if (!hasStyleImage(name)) addImage(name, made.getOrPut(name, make))
        return name
    }

    // ----- What is drawn -----

    private fun data(id: String, features: List<Feature>) {
        val style = map?.style ?: return
        if (style.styleSourceExists(id)) style.setStyleGeoJSONSourceData(id, "", GeoJSONSourceData.valueOf(features)).error?.let { Log.w(TAG, "data $id: $it") }
    }

    private fun LatLon.point(): Point = Point.fromLngLat(lon, lat)
    private fun List<LatLon>.line(): LineString = LineString.fromLngLats(map { it.point() })

    fun setPins(next: List<Pin>) {
        if (next == pins) return
        pins = next
        drawPins()
    }

    private fun drawPins() {
        val style = map?.style ?: return
        data(PINS, pins.mapIndexed { i, p ->
            val icon = style.need(p.ride?.let { "pin-ride-$it-${p.look}-${p.chosen}" } ?: Markers.name(p.kind, p.look, p.chosen)) { Markers.balloon(p.ride?.let { Icons.of(it) } ?: Markers.icon(p.kind, p.look), p.look, shades, density, p.chosen) }
            Feature.fromGeometry(p.position.point()).apply {
                addStringProperty("id", p.id)
                addStringProperty("icon", icon)
                addStringProperty("label", p.label.orEmpty())
                // Later in the order is above: the chosen one first of all, then the first results.
                addNumberProperty("order", if (p.chosen) 10_000 else pins.size - i)
            }
        })
    }

    /** Shows routes, the one at [index] in full. [traveledM]: how much of it is behind. */
    fun setRoutes(next: List<Route>, index: Int, traveledM: Double = 0.0) {
        if (next === routes && index == chosen && traveledM == travelled) return
        routes = next
        chosen = index
        travelled = traveledM
        drawRoutes()
    }

    /** As on the card: what has no color of its own takes the other one of the theme. */
    private val other get() = hex(shades.other)

    private fun drawRoutes() {
        val features = ArrayList<Feature>()
        fun add(line: List<LatLon>, part: String, more: Feature.() -> Unit = {}) {
            if (line.size >= 2) features += Feature.fromGeometry(line.line()).apply { addStringProperty("part", part); more() }
        }
        routes.forEachIndexed { i, r -> if (i != chosen && r.mode != TravelMode.Transit) add(r.geometry, "other") { addNumberProperty("route", i) } }
        val route = routes.getOrNull(chosen)
        if (route != null && route.legs.isNotEmpty()) {
            for (leg in route.legs) {
                if (leg.isWalk) add(leg.geometry, "walk") else add(leg.geometry, "ride") { addStringProperty("color", leg.color?.let(::hex) ?: other) }
            }
        } else if (route != null) {
            val (line, skipped) = remaining(route.geometry, travelled)
            if (route.mode == TravelMode.Walk) add(line, "walk")
            else {
                add(line, "whole")
                add(line, "way")
                // Slow stretches are drawn over the line.
                for (s in route.congestion) {
                    if (s.value <= Congestion.Low || s.to <= skipped) continue
                    val from = maxOf(s.from, skipped)
                    val stretch = route.geometry.subList(from, (s.to + 1).coerceAtMost(route.geometry.size)).toMutableList()
                    if (from == skipped && stretch.isNotEmpty()) stretch[0] = line.first()
                    add(stretch, "way") { addStringProperty("flow", s.value.name) }
                }
            }
        }
        trace?.let { t ->
            for (w in t.ways.sortedByDescending { it.faded }) {
                add(w.line, if (!w.known) "gap" else if (w.onFoot) "walk" else "ride") {
                    addStringProperty("color", w.color?.let(::hex) ?: other)
                    addBooleanProperty("faded", w.faded)
                }
            }
        }
        data(ROUTE, features)
    }

    /** Shows a recorded day, or takes it away. */
    fun setTrace(next: Trace?) {
        if (next == trace) return
        val lines = next?.ways != trace?.ways
        trace = next
        if (lines) drawRoutes()
        drawEnds()
    }

    /** The part of a line after [meters], and the index of the point it starts behind. */
    private fun remaining(line: List<LatLon>, meters: Double): Pair<List<LatLon>, Int> {
        if (meters <= 0) return line to 0
        var along = 0.0
        for (i in 0 until line.size - 1) {
            val length = Geodesy.quick(line[i], line[i + 1])
            if (along + length >= meters) {
                val start = Geodesy.between(line[i], line[i + 1], if (length == 0.0) 0.0 else (meters - along) / length)
                return (listOf(start) + line.subList(i + 1, line.size)) to i
            }
            along += length
        }
        return emptyList<LatLon>() to line.size
    }

    private var ways: List<List<LatLon>> = emptyList()

    /** Draws every way of a year at once: thin and clear, so that those taken often stand out. */
    fun setYear(next: List<List<LatLon>>) {
        if (next === ways || next.isEmpty() && ways.isEmpty()) return
        ways = next
        drawYear()
    }

    private fun drawYear() = data(YEAR, ways.map { Feature.fromGeometry(it.line()) })

    /** What is in sight: the part of the map nothing is drawn over. */
    fun visible(): Bounds? {
        val map = map ?: return null
        val size = map.getSize()
        val (right, bottom) = size.width * density - insets.right to size.height * density - insets.bottom
        if (right - insets.left < 1 || bottom - insets.top < 1) return null
        val corners = listOf(insets.left.toDouble() to insets.top.toDouble(), right.toDouble() to insets.top.toDouble(), right.toDouble() to bottom.toDouble(), insets.left.toDouble() to bottom.toDouble())
        return Bounds.of(corners.map { (x, y) -> map.coordinateForPixel(ScreenCoordinate(x, y)).let { LatLon(it.latitude(), it.longitude()) } })
    }

    private var areas: List<Bounds> = emptyList()

    /** Outlines the areas kept on the phone. */
    fun setAreas(next: List<Bounds>) {
        if (next == areas) return
        areas = next
        drawAreas()
    }

    private fun drawAreas() = data(AREAS, areas.map { b ->
        Feature.fromGeometry(com.mapbox.geojson.Polygon.fromLngLats(listOf(listOf(LatLon(b.north, b.west), LatLon(b.north, b.east), LatLon(b.south, b.east), LatLon(b.south, b.west), LatLon(b.north, b.west)).map { it.point() })))
    })

    /** Shows how far one gets, or takes it away. */
    fun setReach(next: Reach?) {
        if (next === reach) return
        reach = next
        drawReach()
    }

    private fun drawReach() {
        val style = map?.style ?: return
        val r = reach
        data(REACH, r?.areas.orEmpty().withIndex().reversed().flatMap { (band, rings) -> rings.map { ring -> Feature.fromGeometry(com.mapbox.geojson.Polygon.fromLngLats(listOf(ring.map { it.point() }))).apply { addNumberProperty("band", band) } } })
        val image = "$REACH-image"
        if (style.styleLayerExists(image)) style.removeStyleLayer(image)
        if (style.styleSourceExists(image)) style.removeStyleSource(image)
        if (r == null || r.stops.isEmpty() && r.areas.all { it.isEmpty() }) return
        val (bitmap, box) = ReachPainter.paint(r, shades)
        val source = imageSource(image) { coordinates(listOf(listOf(box.west, box.north), listOf(box.east, box.north), listOf(box.east, box.south), listOf(box.west, box.south))) }
        style.addSource(source)
        source.updateImage(bitmap)
        val body = """{"id":"$image","type":"raster","source":"$image",${if (standard) "\"slot\":\"middle\"," else ""}"paint":{"raster-opacity":${ReachPainter.OPACITY},"raster-fade-duration":0,"raster-emissive-strength":1}}"""
        Value.fromJson(body).value?.let { v -> style.addStyleLayer(v, LayerPosition(null, "$REACH-edge", null)).error?.let { Log.w(TAG, "reach: $it") } }
    }

    /** The white arrow over the next maneuver of a route, [atM] from its start. */
    fun setTurn(line: List<LatLon>?, atM: Double) {
        val next = line?.let { it to atM }
        if (next == turnAt) return
        turnAt = next
        drawTurn()
    }

    private fun drawTurn() {
        val (line, at) = turnAt ?: return data(TURN, emptyList())
        val before = remaining(line, (at - 28).coerceAtLeast(0.0)).first
        val arrow = ArrayList<LatLon>()
        var left = 28.0 + 24.0
        for (i in before.indices) {
            if (i == 0) {
                arrow += before[0]
                continue
            }
            val length = Geodesy.quick(before[i - 1], before[i])
            if (length >= left) {
                arrow += Geodesy.between(before[i - 1], before[i], left / length)
                break
            }
            arrow += before[i]
            left -= length
        }
        if (arrow.size < 2) return data(TURN, emptyList())
        data(TURN, listOf(
            Feature.fromGeometry(arrow.line()),
            Feature.fromGeometry(arrow.last().point()).apply { addNumberProperty("bearing", Geodesy.bearing(arrow[arrow.size - 2], arrow.last())) },
        ))
    }

    /** The ends of a route and the stops on it; true for the ends. */
    fun setEnds(next: List<Pair<LatLon, Boolean>>) {
        if (next == ends) return
        ends = next
        drawEnds()
    }

    private fun drawEnds() = data(ENDS, (trace?.let { t -> t.spots.map { it to "spot" } + listOfNotNull(t.moment?.let { it to "moment" }) } ?: ends.map { (p, end) -> p to if (end) "end" else "stop" })
        .map { (p, icon) -> Feature.fromGeometry(p.point()).apply { addStringProperty("icon", icon) } })

    fun setIncidents(next: List<Incident>) {
        if (next == incidents) return
        incidents = next
        drawIncidents()
    }

    private fun drawIncidents() {
        val style = map?.style ?: return
        data(INCIDENTS, incidents.mapIndexed { i, incident ->
            val icon = style.need("incident-${incident.kind}") { Markers.disc(Markers.incident(incident.kind), INK, shades.go, density, 12f) }
            Feature.fromGeometry(incident.at.point()).apply { addStringProperty("icon", icon); addNumberProperty("i", i) }
        })
    }

    /** Shows stations and shared vehicles; [chosen] is larger and above the others. */
    fun setRentals(next: List<org.beyondmaps.core.Rental>, chosen: String?) {
        if (next == rentals && chosen == rented) return
        rentals = next
        rented = chosen
        drawRentals()
    }

    /** Shows one floor of the plan inside a building; none when [plan] is null. */
    fun setIndoor(plan: org.beyondmaps.core.IndoorPlan?, level: String?) {
        if (plan === indoor && level == floor) return
        indoor = plan
        floor = level
        drawIndoor()
    }

    private fun drawIndoor() {
        val style = map?.style ?: return
        val shown = indoor?.shapes.orEmpty().filter { floor != null && floor in it.levels }
        data(INDOOR, shown.map { s ->
            val geometry = when (s.kind) {
                org.beyondmaps.core.IndoorShape.Part.Door, org.beyondmaps.core.IndoorShape.Part.Place -> s.at.point()
                org.beyondmaps.core.IndoorShape.Part.Wall -> com.mapbox.geojson.LineString.fromLngLats(s.rings.first().map { it.point() })
                else -> com.mapbox.geojson.Polygon.fromLngLats(s.rings.map { r -> r.map { it.point() } })
            }
            Feature.fromGeometry(geometry).apply {
                addStringProperty("part", s.kind.name)
                s.name?.let { addStringProperty("name", it) }
                s.what?.let { what -> addStringProperty("icon", style.need("indoor-$what-${drawn?.dark == true}") { Markers.disc(Icons.of(what), shades.action, shades.onAction, density, 7f) }) }
            }
        })
    }

    /** Mapbox's own floors, shown and chosen as those of OpenStreetMap: [onFloors] hears them. */
    private fun watchIndoor(map: com.mapbox.maps.MapboxMap) {
        indoorWatch?.cancel()
        indoorWatch = runCatching {
            map.indoor.subscribeOnIndoorUpdated(object : com.mapbox.maps.IndoorManager.OnIndoorUpdatedCallback {
                override fun onIndoorUpdated(state: com.mapbox.maps.IndoorState) = onFloors(state.floors.map { it.id to it.name }, state.selectedFloorId)
            })
        }.getOrNull()
    }

    /** Shows the floor [id] of Mapbox's own plan. */
    fun chooseFloor(id: String) {
        runCatching { map?.indoor?.selectFloor(id) }
    }

    /** Shows the vehicles of public transport where they are now. */
    fun setVehicles(next: List<org.beyondmaps.core.Vehicle>) {
        if (next.isEmpty() && vehicles.isEmpty()) return
        vehicles = next
        drawVehicles()
    }

    private fun drawVehicles() {
        val style = map?.style ?: return
        data(VEHICLES, vehicles.map { v ->
            val m = v.segment
            val name = m.line ?: "•"
            val ground = m.color ?: shades.action
            // Without a color of its own for the name, the one that reads on its ground: the theme knows its own.
            val ink = m.textColor ?: if (m.color == null) shades.onAction else if (androidx.core.graphics.ColorUtils.calculateLuminance(ground) > 0.55) INK else WHITE
            val icon = style.need("vehicle-$name-$ground-$ink") { Markers.badge(name, ground, ink, density, edge = WHITE) }
            Feature.fromGeometry(v.at.point()).apply {
                addStringProperty("trip", m.tripId)
                addStringProperty("icon", icon)
                addNumberProperty("bearing", v.bearing)
                addBooleanProperty("live", m.realtime)
                addBooleanProperty("moving", !v.stopped)
                // Trams above buses.
                addNumberProperty("order", if (m.kind == org.beyondmaps.core.Kind.Tram) 0 else 1)
            }
        })
    }

    private fun drawRentals() {
        val style = map?.style ?: return
        data(RENTALS, rentals.map { r ->
            val empty = r.count == 0 || !r.open
            val icon = style.need("rent-${r.ride}-$empty") { Markers.disc(Icons.of(r.ride), if (empty) shades.absent else INK, WHITE, density, 10f) }
            Feature.fromGeometry(r.at.point()).apply {
                addStringProperty("id", r.id)
                addStringProperty("icon", icon)
                addStringProperty("label", if (r.docked || r.count > 1) "${r.count}" else "")
                addBooleanProperty("chosen", r.id == rented)
                addNumberProperty("order", if (r.id == rented) 0 else if (r.docked) 1 else 2)
            }
        })
    }

    /** Shows the places of HERE, TomTom and Esri that fill in Mapbox's: a quiet disc each, its name when there is room. */
    fun setPlaces(next: List<org.beyondmaps.core.Found>) {
        if (next === places) return
        places = next
        drawPlaces()
    }

    private fun drawPlaces() {
        val style = map?.style ?: return
        val dark = drawn?.dark == true
        data(PLACES, places.mapIndexed { i, f ->
            val kind = f.best.kind
            val icon = style.need("place-$kind-$dark") {
                Markers.disc(Icons.of(kind), shades.fill, shades.tint, density, 7.5f, edge = shades.card)
            }
            Feature.fromGeometry(f.best.position.point()).apply {
                addNumberProperty("i", i)
                addStringProperty("icon", icon)
                addStringProperty("name", org.beyondmaps.core.Surroundings.short(f.best.name))
                addNumberProperty("order", -MapPlaces.rank(f))
            }
        })
    }

    /** The places Mapbox draws itself at the moment, by name: those of the others that are the same are left out. */
    suspend fun drawnPlaces(): List<Pair<String, LatLon>> {
        val map = map ?: return emptyList()
        if (!standard) return emptyList()
        return kotlinx.coroutines.suspendCancellableCoroutine { going ->
            map.queryRenderedFeatures(StandardPoi()) { found ->
                if (going.isActive) going.resumeWith(Result.success(found.mapNotNull { f ->
                    val at = f.geometry as? Point ?: return@mapNotNull null
                    f.properties.optString("name").takeIf { it.isNotEmpty() }?.let { it to LatLon(at.latitude(), at.longitude()) }
                }))
            }
        }
    }

    // ----- Camera -----

    /** The last place or line the app brought into view: shown again when the map is there, and when the room left for it changes. */
    private var aim: (() -> Unit)? = null

    /** The map has just been made: it is put in place at once, not moved there from where it was left. */
    private var arriving = false

    /** Room taken over the map: the camera centers in what is left. */
    fun setInsets(next: Insets) {
        if (next == insets) return
        insets = next
        placeCredits()
        aim?.invoke()
        follow?.let { it.options = it.options.toBuilder().padding(padding()).build() }
    }

    private fun padding(extraDp: Int = 0): EdgeInsets {
        val e = extraDp * density.toDouble()
        val height = view?.height?.takeIf { it > 0 } ?: context.resources.displayMetrics.heightPixels
        // A card at its full height leaves nothing: the camera then centers as if it were at half.
        val bottom = minOf(insets.bottom, (height * 0.55).toInt())
        return EdgeInsets(insets.top + e, insets.left + e, bottom + e, insets.right + e)
    }

    fun goTo(at: LatLon, zoom: Double? = null, keepNearby: Boolean = true) {
        val map = map ?: return run { aim = { goTo(at, zoom, keepNearby) }; wanted = null }
        stopFollowing()
        val target = zoom ?: maxOf(map.cameraState.zoom, 15.0)
        val camera = CameraOptions.Builder().center(at.point()).zoom(target).padding(padding()).build()
        aim = { goTo(at, target, keepNearby) }
        val far = center?.let { Geodesy.quick(it, at) > 30_000 } ?: true
        if (arriving) map.setCamera(camera)
        else if (far || !keepNearby) map.flyTo(camera, MapAnimationOptions.mapAnimationOptions { duration(1_400) })
        else map.easeTo(camera, MapAnimationOptions.mapAnimationOptions { duration(500) })
    }

    fun fit(points: List<LatLon>, maxZoom: Double = 16.5, extraDp: Int = 44, flat: Boolean = true) {
        if (points.isEmpty()) return
        val map = map ?: return run { aim = { fit(points, maxZoom, extraDp, flat) }; wanted = null }
        if (points.size == 1 || Bounds.of(points)!!.let { it.north - it.south < 1e-5 && it.east - it.west < 1e-5 }) return goTo(points.first())
        stopFollowing()
        // The corners of the box are enough, and faster than a line of thousands of points.
        val b = Bounds.of(points)!!
        aim = { fit(listOf(LatLon(b.south, b.west), LatLon(b.north, b.east)), maxZoom, extraDp, flat) }
        val corners = listOf(LatLon(b.south, b.west), LatLon(b.south, b.east), LatLon(b.north, b.west), LatLon(b.north, b.east)).map { it.point() }
        val start = CameraOptions.Builder().bearing(if (flat) 0.0 else map.cameraState.bearing).pitch(0.0).padding(padding()).build()
        map.cameraForCoordinates(corners, start, EdgeInsets(extraDp * density.toDouble(), extraDp * density.toDouble(), extraDp * density.toDouble(), extraDp * density.toDouble()), maxZoom, null) { camera ->
            if (arriving) map.setCamera(camera) else map.easeTo(camera, MapAnimationOptions.mapAnimationOptions { duration(700) })
        }
    }

    private var follow: FollowPuckViewportState? = null

    private fun stopFollowing() {
        follow = null
        if (following != Following.None) {
            following = Following.None
            view?.viewport?.idle()
        }
    }

    /** What to follow once the map is there: a position may come before it. */
    private var wanted: Pair<Following, Double?>? = null

    fun follow(mode: Following, zoom: Double? = null) {
        val viewport = view?.viewport ?: return run { wanted = mode to zoom; aim = null }
        if (mode == Following.None) return stopFollowing()
        nudge = 0.0
        val options = FollowPuckViewportStateOptions.Builder()
            .padding(padding())
            .zoom(zoom ?: if (mode == Following.Guidance) 16.6 else maxOf(this.zoom, 15.5).coerceAtMost(17.5))
            .pitch(when (mode) { Following.Guidance -> 52.0; Following.Heading -> 40.0; else -> 0.0 })
            .bearing(if (mode == Following.Position) FollowPuckViewportStateBearing.Constant(0.0) else FollowPuckViewportStateBearing.SyncWithLocationPuck)
            .build()
        val state = viewport.makeFollowPuckViewportState(options)
        aim = null
        follow = state
        following = mode
        viewport.transitionTo(state, viewport.makeDefaultViewportTransition(DefaultViewportTransitionOptions.Builder().maxDurationMs(900).build()))
    }

    /** Closer before a maneuver, wider on a long straight. */
    fun guidanceZoom(zoom: Double) {
        val state = follow ?: return
        val wanted = zoom + nudge
        if (following != Following.Guidance || kotlin.math.abs((state.options.zoom ?: 0.0) - wanted) < 0.15) return
        state.options = state.options.toBuilder().zoom(wanted).build()
    }

    /** How much closer than it would be by itself the map was asked to follow. */
    private var nudge = 0.0

    /** Closer or farther, following or not. */
    fun zoomBy(steps: Double) {
        val state = follow
        if (state == null) {
            map?.let { it.easeTo(CameraOptions.Builder().zoom(it.cameraState.zoom + steps).build(), MapAnimationOptions.mapAnimationOptions { duration(260) }) }
            return
        }
        nudge = (nudge + steps).coerceIn(-5.0, 3.0)
        state.options = state.options.toBuilder().zoom(((state.options.zoom ?: zoom) + steps).coerceIn(3.0, 20.0)).build()
    }

    // ----- Where there is no finger on the map itself: the screen of a car tells what its own did -----

    fun drag(dx: Float, dy: Float) {
        val map = map ?: return
        aim = null
        stopFollowing()
        val from = map.getSize().let { ScreenCoordinate(it.width / 2.0, it.height / 2.0) }
        map.setCamera(map.cameraForDrag(from, ScreenCoordinate(from.x - dx, from.y - dy)))
    }

    /** [factor]: 2 to see half as much around [x], [y]. */
    fun pinch(x: Float, y: Float, factor: Float) {
        val map = map ?: return
        if (factor <= 0 || factor.isNaN()) return
        aim = null
        stopFollowing()
        map.setCamera(CameraOptions.Builder().zoom(map.cameraState.zoom + kotlin.math.log2(factor)).anchor(ScreenCoordinate(x.toDouble(), y.toDouble())).build())
    }

    fun touch(x: Float, y: Float) {
        val view = view ?: return
        val now = SystemClock.uptimeMillis()
        for ((action, at) in listOf(MotionEvent.ACTION_DOWN to now, MotionEvent.ACTION_UP to now + 40)) MotionEvent.obtain(now, at, action, x, y, 0).let {
            view.dispatchTouchEvent(it)
            it.recycle()
        }
    }

    fun guide(on: Boolean) {
        if (guiding == on) return
        guiding = on
        dressPuck()
    }

    fun north() {
        stopFollowing()
        map?.easeTo(CameraOptions.Builder().bearing(0.0).pitch(0.0).build(), MapAnimationOptions.mapAnimationOptions { duration(400) })
    }

    fun tilt(up: Boolean) {
        map?.easeTo(CameraOptions.Builder().pitch(if (up) 55.0 else 0.0).build(), MapAnimationOptions.mapAnimationOptions { duration(500) })
    }

    private fun placeCredits() {
        val view = view ?: return
        val logo = view.getPlugin<LogoPlugin>(Plugin.MAPBOX_LOGO_PLUGIN_ID) ?: return
        val mapbox = (scene?.base ?: BaseMap.Mapbox) == BaseMap.Mapbox
        val left = insets.left + 14 * density
        val bottom = minOf(insets.bottom, ((view.height.takeIf { it > 0 } ?: 4_000) * 0.6).toInt()) + 6 * density
        logo.updateSettings {
            enabled = mapbox
            position = Gravity.BOTTOM or Gravity.START
            marginLeft = left
            marginBottom = bottom
        }
        view.attribution.updateSettings {
            enabled = mapbox
            position = Gravity.BOTTOM or Gravity.START
            marginLeft = left + 88 * density
            marginBottom = bottom - 2 * density
            iconColor = if (scene?.dark == true) 0xCCFFFFFF.toInt() else 0x992C2C2C.toInt()
        }
    }

    companion object {
        /** Whether what Mapbox's SDK says of a style it could not load is Mapbox turning the token down. */
        internal fun refusal(message: String): Boolean = Regex("HTTP status code 40[13]\\b").containsMatchIn(message)

        private const val TAG = "Map"
        private const val PINS = "beyond-pins"
        private const val ROUTE = "beyond-route"
        private const val TURN = "beyond-turn"
        private const val ENDS = "beyond-ends"
        private const val INCIDENTS = "beyond-incidents"
        private const val RENTALS = "beyond-rentals"
        private const val VEHICLES = "beyond-vehicles"
        private const val INDOOR = "beyond-indoor"
        private const val PLACES = "beyond-places"
        private const val REACH = "beyond-reach"
        private const val AREAS = "beyond-areas"
        private const val YEAR = "beyond-year"
        private const val NETWORK = "beyond-network"
        private const val TRAFFIC = "beyond-traffic"

        /** The tiles the map fetches by itself from other services, before their key: HERE's lines of public transport, TomTom's traffic. */
        internal const val NETWORK_TILES = "https://vector.hereapi.com/v2/vectortiles/base/mc/{z}/{x}/{y}/omv?content=transit"
        internal const val TRAFFIC_TILES = "https://api.tomtom.com/maps/orbis/traffic/flow/vector/tile/{z}/{x}/{y}?apiVersion=2"
        private val OVERLAYS = listOf(
            PINS, VEHICLES, "$VEHICLES-nose", "$INDOOR-name", "$INDOOR-door", "$INDOOR-wall", "$INDOOR-edge", "$INDOOR-room", "$INDOOR-corridor", "$INDOOR-floor", PLACES, INCIDENTS, RENTALS, ENDS, "$TURN-head", "$TURN-line", "$TURN-edge", "$ROUTE-walk", "$ROUTE-gap", "$ROUTE-ride", "$ROUTE-ride-edge", "$ROUTE-line", "$ROUTE-edge", "$ROUTE-other", "$ROUTE-other-edge",
            "$YEAR-line", "$YEAR-glow", "$AREAS-edge", "$AREAS-fill", "$REACH-edge", "$REACH-image", "$TRAFFIC-closed", "$TRAFFIC-flow", "$NETWORK-line", "$NETWORK-edge", "$NETWORK-rail",
        )
        private val SOURCES = listOf(PINS, VEHICLES, INDOOR, PLACES, INCIDENTS, RENTALS, ENDS, TURN, ROUTE, YEAR, AREAS, REACH, "$REACH-image", TRAFFIC, NETWORK)
    }
}
