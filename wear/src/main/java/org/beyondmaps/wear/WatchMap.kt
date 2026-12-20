package org.beyondmaps.wear

import android.animation.ValueAnimator
import android.content.Context
import android.util.Log
import android.view.Gravity
import android.view.animation.LinearInterpolator
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import com.mapbox.bindgen.Value
import com.mapbox.geojson.Feature
import com.mapbox.geojson.LineString
import com.mapbox.geojson.Point
import com.mapbox.maps.CameraOptions
import com.mapbox.maps.EdgeInsets
import com.mapbox.maps.GeoJSONSourceData
import com.mapbox.maps.ImageHolder
import com.mapbox.maps.MapView
import com.mapbox.maps.Style
import com.mapbox.maps.plugin.LocationPuck2D
import com.mapbox.maps.plugin.PuckBearing
import com.mapbox.maps.plugin.attribution.AttributionDialogManager
import com.mapbox.maps.plugin.attribution.AttributionParserConfig
import com.mapbox.maps.plugin.attribution.attribution
import com.mapbox.maps.plugin.compass.compass
import com.mapbox.maps.plugin.delegates.MapAttributionDelegate
import com.mapbox.maps.plugin.gestures.gestures
import com.mapbox.maps.plugin.locationcomponent.LocationConsumer
import com.mapbox.maps.plugin.locationcomponent.LocationProvider
import com.mapbox.maps.plugin.locationcomponent.location
import com.mapbox.maps.plugin.logo.logo
import com.mapbox.maps.plugin.scalebar.scalebar
import com.mapbox.maps.plugin.viewport.ViewportStatus
import com.mapbox.maps.plugin.viewport.data.DefaultViewportTransitionOptions
import com.mapbox.maps.plugin.viewport.data.FollowPuckViewportStateBearing
import com.mapbox.maps.plugin.viewport.data.FollowPuckViewportStateOptions
import com.mapbox.maps.plugin.viewport.data.ViewportStatusChangeReason
import com.mapbox.maps.plugin.viewport.state.FollowPuckViewportState
import com.mapbox.maps.plugin.viewport.viewport
import org.beyondmaps.link.Lines
import org.beyondmaps.link.Mode
import org.beyondmaps.link.Spot
import org.beyondmaps.link.WatchRoute
import org.beyondmaps.palette.INK
import org.beyondmaps.palette.Shades
import org.beyondmaps.palette.WHITE
import org.beyondmaps.palette.hex
import kotlin.math.max
import kotlin.math.sqrt

/**
 * The map on the wrist: Mapbox Standard at night in the colors of the theme, the way the phone guides drawn as on the
 * phone, and where one is. It follows the position until a finger moves it; the crown brings it closer or farther.
 */
class WatchMap(private val view: MapView) {
    private val map = view.mapboxMap
    private val density = view.resources.displayMetrics.density
    private val prefs = view.context.getSharedPreferences("map", Context.MODE_PRIVATE)
    private val feed = Feed()
    private var style: Style? = null
    private var route: WatchRoute? = null
    private var follow: FollowPuckViewportState? = null
    private var shades: Shades = Look.shades

    /** The map follows the position. */
    var following by mutableStateOf(true)
        private set

    /** A trip is guided: the arrow turns with the way, and the map with it, which follows it from its start. */
    var guiding = false
        set(value) {
            if (field == value) return
            field = value
            dress()
            if (value) follow(GUIDED) else if (following) follow()
        }

    /** Mapbox's credits, asked by its "i": shown by the screen, round, rather than in Mapbox's sheet made for phones. */
    var onCredits: ((List<Credit>) -> Unit)? = null

    /** A source of the map, its page opened on the phone; [improve] is where a mistake of the map is told. */
    data class Credit(val title: String, val url: String, val improve: Boolean)

    /** What the banner and the foot cover, in pixels: the position is placed between them. */
    private var cover = EdgeInsets(0.0, 0.0, 0.0, 0.0)

    init {
        view.compass.enabled = false
        view.scalebar.enabled = false
        view.gestures.updateSettings {
            rotateEnabled = false
            pitchEnabled = false
            // One finger moves the map; the system's swipe back is off, the button leaves.
            simultaneousRotateAndPinchToZoomEnabled = false
        }
        view.location.setLocationProvider(feed)
        view.attribution.setCustomAttributionDialogManager(object : AttributionDialogManager {
            override fun showAttribution(mapAttributionDelegate: MapAttributionDelegate) {
                onCredits?.invoke(creditsOf(mapAttributionDelegate))
            }

            override fun onStop() = Unit
        })
        dress()
        credits(0)
        load()
        view.viewport.addStatusObserver { _, to, reason ->
            if (to == ViewportStatus.Idle && reason == ViewportStatusChangeReason.USER_INTERACTION) {
                following = false
                follow = null
            }
        }
        map.setCamera(start())
    }

    /** Where the map was left, or France, before any position. */
    private fun start(): CameraOptions = CameraOptions.Builder()
        .center(Point.fromLngLat(prefs.getFloat("lon", 2.4f).toDouble(), prefs.getFloat("lat", 46.6f).toDouble()))
        .zoom(prefs.getFloat("zoom", 4.6f).toDouble())
        .build()

    fun keep() {
        val c = map.cameraState
        if (guiding) return
        prefs.edit { putFloat("lat", c.center.latitude().toFloat()).putFloat("lon", c.center.longitude().toFloat()).putFloat("zoom", c.zoom.toFloat()) }
    }

    // ----- Where one is -----

    fun position(at: Spot, bearing: Double?, animateMs: Long) {
        val first = feed.position == null
        feed.push(Point.fromLngLat(at.lon, at.lat), bearing, animateMs)
        if (first && following) follow()
    }

    /** The theme changed on the phone: the map, the way and the position take its colors. */
    fun wear(next: Shades) {
        if (next === shades) return
        shades = next
        dress()
        load()
    }

    private fun load() {
        style = null
        map.loadStyle(Look.style(shades)) { s ->
            style = s
            layers(s)
            draw()
        }
    }

    private fun dress() {
        val tone = shades.map.puck
        view.location.updateSettings {
            enabled = true
            locationPuck = if (guiding) LocationPuck2D(bearingImage = ImageHolder.from(Marks.arrow(density, tone)), shadowImage = ImageHolder.from(Marks.nothing))
            else LocationPuck2D(topImage = ImageHolder.from(Marks.puck(density, tone)), bearingImage = ImageHolder.from(Marks.nothing), shadowImage = ImageHolder.from(Marks.nothing))
            puckBearing = PuckBearing.COURSE
            puckBearingEnabled = guiding
            showAccuracyRing = false
            pulsingEnabled = false
        }
    }

    private inner class Feed : LocationProvider {
        private val consumers = LinkedHashSet<LocationConsumer>()
        private var last: Pair<Point, Double?>? = null
        val position: Point? get() = last?.first

        override fun registerLocationConsumer(locationConsumer: LocationConsumer) {
            consumers += locationConsumer
            last?.let { (p, b) -> send(locationConsumer, p, b, 0) }
        }

        override fun unRegisterLocationConsumer(locationConsumer: LocationConsumer) {
            consumers -= locationConsumer
        }

        fun push(p: Point, bearing: Double?, animateMs: Long) {
            last = p to (bearing ?: last?.second)
            consumers.forEach { send(it, p, bearing, animateMs) }
        }

        private fun send(c: LocationConsumer, p: Point, bearing: Double?, animateMs: Long) {
            val smooth: ValueAnimator.() -> Unit = {
                duration = animateMs
                interpolator = LinearInterpolator()
            }
            c.onLocationUpdated(p, options = smooth)
            if (bearing != null) c.onBearingUpdated(bearing, options = { duration = minOf(animateMs, 600) })
        }
    }

    // ----- Following -----

    /** Back to the position: north up, or the way ahead up on a trip. */
    fun follow(zoom: Double? = null) {
        if (feed.position == null) {
            following = true
            if (zoom != null) map.setCamera(CameraOptions.Builder().zoom(zoom).build())
            return
        }
        val options = FollowPuckViewportStateOptions.Builder()
            .padding(cover)
            .zoom(zoom ?: follow?.options?.zoom ?: if (guiding) GUIDED else maxOf(map.cameraState.zoom, 15.0).coerceAtMost(17.5))
            .pitch(0.0)
            .bearing(if (guiding) FollowPuckViewportStateBearing.SyncWithLocationPuck else FollowPuckViewportStateBearing.Constant(0.0))
            .build()
        val state = view.viewport.makeFollowPuckViewportState(options)
        follow = state
        following = true
        view.viewport.transitionTo(state, view.viewport.makeDefaultViewportTransition(DefaultViewportTransitionOptions.Builder().maxDurationMs(700).build()))
    }

    /** The crown: [steps] of zoom, closer when positive. */
    fun zoomBy(steps: Double) {
        val state = follow
        if (following && state != null) {
            state.options = state.options.toBuilder().zoom(((state.options.zoom ?: map.cameraState.zoom) + steps).coerceIn(3.0, 19.5)).build()
        } else {
            map.setCamera(CameraOptions.Builder().zoom((map.cameraState.zoom + steps).coerceIn(2.0, 19.5)).build())
        }
    }

    /** What the banner and the foot cover: the position goes between them, and Mapbox's name above the foot. */
    fun cover(top: Int, bottom: Int) {
        val next = EdgeInsets(top.toDouble(), 0.0, bottom.toDouble(), 0.0)
        if (next == cover) return
        cover = next
        follow?.let { it.options = it.options.toBuilder().padding(next).build() }
        credits(bottom)
    }

    /**
     * Mapbox's name and its "i" side by side at the foot, as low as the circle shows them whole, above the trip's foot.
     * Centered, a view moves by its left margin less its right one: the name a little to the left, the "i" just after it.
     */
    private fun credits(bottom: Int) {
        val r = view.resources.displayMetrics.widthPixels / 2f
        val half = 56 * density
        val inside = r - 4 * density
        val low = if (view.resources.configuration.isScreenRound) r - sqrt(max(0f, inside * inside - half * half)) else 4 * density
        val margin = max(bottom + 4 * density, low)
        view.logo.updateSettings {
            position = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            marginLeft = 0f
            marginRight = 12.5f * density
            marginBottom = margin
        }
        view.attribution.updateSettings {
            position = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            marginLeft = 42.5f * density
            marginRight = 0f
            marginBottom = margin - 2 * density
            iconColor = 0xCCFFFFFF.toInt()
        }
    }

    /** The map's sources as Mapbox's own sheet lists them, without its telemetry, which this app turns off. */
    private fun creditsOf(delegate: MapAttributionDelegate): List<Credit> {
        val config = AttributionParserConfig().apply {
            withImproveMap = true
            withCopyrightSign = true
            withTelemetryAttribution = false
            withMapboxAttribution = true
            withMapboxPrivacyPolicy = false
            withMapboxGeofencingConsent = false
        }
        return delegate.parseAttributions(view.context, config).map { a ->
            // Mapbox's page for a mistake gets where the map is, as its sheet does.
            val improve = a.url.contains("contribute")
            Credit(a.title, if (improve) delegate.buildMapBoxFeedbackUrl(view.context) else a.url, improve)
        }
    }

    // ----- The way -----

    fun show(next: WatchRoute?) {
        if (next == route) return
        route = next
        draw()
    }

    private fun layers(s: Style) {
        fun layer(json: String, slot: String) {
            val value = Value.fromJson(json.replaceFirst("{", "{\"slot\":\"$slot\",")).value ?: return
            s.addStyleLayer(value, null).error?.let { Log.w(TAG, "layer: $it") }
        }
        Value.fromJson("""{"type":"geojson","data":{"type":"FeatureCollection","features":[]},"tolerance":0.3}""").value?.let { s.addStyleSource(WAY, it) }
        val round = """"layout":{"line-cap":"round","line-join":"round"}"""
        val look = shades.map
        val width = { extra: Double -> """["interpolate",["exponential",1.4],["zoom"],4,${2.5 + extra * 0.5},10,${4.5 + extra},14,${7.0 + extra},18,${15.0 + extra}]""" }
        layer("""{"id":"$WAY-edge","type":"line","source":"$WAY","filter":["==",["get","part"],"way"],$round,"paint":{"line-color":"${hex(look.routeEdge)}","line-width":${width(3.5)},"line-emissive-strength":1}}""", "middle")
        layer("""{"id":"$WAY-line","type":"line","source":"$WAY","filter":["==",["get","part"],"way"],$round,"paint":{"line-color":"${hex(look.route)}","line-width":${width(0.0)},"line-emissive-strength":1}}""", "middle")
        layer("""{"id":"$WAY-ride-edge","type":"line","source":"$WAY","filter":["==",["get","part"],"ride"],$round,"paint":{"line-color":"${hex(shades.deep)}","line-width":${width(3.5)},"line-emissive-strength":1}}""", "middle")
        layer("""{"id":"$WAY-ride","type":"line","source":"$WAY","filter":["==",["get","part"],"ride"],$round,"paint":{"line-color":["get","color"],"line-width":${width(0.0)},"line-emissive-strength":1}}""", "middle")
        layer("""{"id":"$WAY-walk","type":"line","source":"$WAY","filter":["==",["get","part"],"walk"],$round,"paint":{"line-color":["get","color"],"line-width":["interpolate",["linear"],["zoom"],10,3.5,18,7],"line-dasharray":[0.01,1.7],"line-emissive-strength":1}}""", "middle")
        layer("""{"id":"$WAY-end","type":"circle","source":"$WAY","filter":["==",["get","part"],"end"],"paint":{"circle-radius":6.5,"circle-color":"${hex(INK)}","circle-stroke-color":"${hex(WHITE)}","circle-stroke-width":2.5,"circle-emissive-strength":1}}""", "top")
    }

    private fun draw() {
        val s = style ?: return
        if (!s.styleSourceExists(WAY)) return
        val features = route?.let { features(it) }.orEmpty()
        s.setStyleGeoJSONSourceData(WAY, "", GeoJSONSourceData.valueOf(features)).error?.let { Log.w(TAG, "way: $it") }
    }

    private fun features(r: WatchRoute): List<Feature> {
        val lines = r.stretches.mapNotNull { stretch ->
            val points = Lines.decode(stretch.line).map { Point.fromLngLat(it.lon, it.lat) }
            if (points.size < 2) return@mapNotNull null
            Feature.fromGeometry(LineString.fromLngLats(points)).apply {
                when {
                    // A walk takes the other color of the theme in a trip by public transport; alone, the route's.
                    stretch.walk || r.mode == Mode.Walk -> {
                        addStringProperty("part", "walk")
                        addStringProperty("color", hex(if (r.mode == Mode.Transit) shades.other else shades.map.route))
                    }
                    r.mode == Mode.Transit -> {
                        addStringProperty("part", "ride")
                        addStringProperty("color", hex(stretch.color ?: shades.other))
                    }
                    else -> addStringProperty("part", "way")
                }
            }
        }
        val end = Feature.fromGeometry(Point.fromLngLat(r.end.lon, r.end.lat)).apply { addStringProperty("part", "end") }
        return lines + end
    }

    companion object {
        private const val TAG = "WatchMap"
        private const val WAY = "beyond-way"

        /** On a trip: a few streets around, on a wrist. */
        private const val GUIDED = 16.5
    }
}
