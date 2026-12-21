package org.beyondmaps.car

import android.graphics.Rect
import android.util.Log
import androidx.car.app.CarContext
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.coroutineScope
import com.mapbox.geojson.Point
import com.mapbox.maps.CameraOptions
import com.mapbox.maps.EdgeInsets
import com.mapbox.maps.MapInitOptions
import com.mapbox.maps.MapboxExperimental
import com.mapbox.maps.ScreenCoordinate
import com.mapbox.maps.SymbolScaleBehavior
import com.mapbox.maps.extension.androidauto.MapboxCarMap
import com.mapbox.maps.extension.androidauto.MapboxCarMapGestureHandler
import com.mapbox.maps.extension.androidauto.MapboxCarMapObserver
import com.mapbox.maps.extension.androidauto.MapboxCarMapSurface
import com.mapbox.maps.extension.androidauto.MapboxCarMapType
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import org.beyondmaps.BeyondMapsApp
import org.beyondmaps.core.Kind
import org.beyondmaps.core.Place
import org.beyondmaps.core.Route
import org.beyondmaps.data.BaseMap
import org.beyondmaps.data.MapView
import org.beyondmaps.data.Role
import org.beyondmaps.guidance.Guidance
import org.beyondmaps.location.Fix
import org.beyondmaps.map.Following
import org.beyondmaps.map.Insets
import org.beyondmaps.map.MapController
import org.beyondmaps.map.Markers
import org.beyondmaps.map.Pin
import org.beyondmaps.map.Scene
import org.beyondmaps.map.draw
import org.beyondmaps.map.ends

/**
 * The map of the app on the screen of the car: the same view, layers and colors. The car may take its surface away and
 * give another at any time, so what is looked at is kept here, and shown again.
 */
@OptIn(MapboxExperimental::class)
class CarMap(private val car: CarContext, private val owner: LifecycleOwner) : MapboxCarMapObserver, MapboxCarMapGestureHandler {
    sealed interface Look {
        /** Where the person is, with the places they keep. */
        data object Around : Look
        data class Places(val found: List<Place>) : Look
        data class Ways(val routes: List<Route>, val chosen: Int, val to: Place) : Look
        data class Trip(val guidance: Guidance) : Look
    }

    private val graph = (car.applicationContext as BeyondMapsApp).graph
    private val host = MapboxCarMap(MapboxCarMapType.MAP_VIEW)
    private var map: MapController? = null
    private var marks: CarMarks? = null
    private var insets = Insets()
    private var high = 0

    /** A mark of the map was touched: a place, or one of the ways. */
    var onPlace: (Place) -> Unit = {}
    var onWay: (Int) -> Unit = {}

    /** The map was moved by hand, or came back to what it follows. */
    var onAway: () -> Unit = {}
    var away = false
        private set(value) {
            if (field == value) return
            field = value
            onAway()
        }

    var look: Look = Look.Around
        set(value) {
            val before = field
            field = value
            map?.let { show(it, before) }
        }

    /** There is a map on the screen. */
    val shown: Boolean get() = map != null

    /** Offers the map to the car, which answers with a surface to draw it on. */
    fun again() {
        // Mapbox's SDK makes none without its token, and says so by stopping the app.
        if (!graph.styles.starts) return
        // Without a style of its own: that of the app imports Mapbox's, which refuses to be there twice.
        host.setup(car, MapInitOptions(car, styleUri = null))
    }

    fun begin() {
        again()
        host.setGestureHandler(this)
        host.registerObserver(this)
        owner.lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) = graph.location.start(USER)
            override fun onStop(owner: LifecycleOwner) = graph.location.stop(USER)
            override fun onDestroy(owner: LifecycleOwner) {
                host.clearObservers()
            }
        })
        val scope = owner.lifecycle.coroutineScope
        scope.launch { graph.location.fix.filterNotNull().collect { fix -> map?.let { moved(it, fix) } } }
        scope.launch { graph.network.online.collect { map?.alone = !it } }
        scope.launch { combine(graph.saved.items, graph.recents.items) { _, _ -> }.collect { if (look == Look.Around) map?.setPins(kept()) } }
    }

    private fun moved(map: MapController, fix: Fix) {
        if (look is Look.Trip) return
        map.position(fix.position, fix.course, fix.accuracyM)
        // On the way, what is ahead is up.
        if (!away && look == Look.Around && map.following == Following.Position && fix.course != null && (fix.speed ?: 0.0) > 3) map.follow(Following.Heading)
    }

    /** By day or by night, as the car says. */
    fun dress() {
        carShades = graph.palette.night
        map?.show(Scene(graph.styles.shown(BaseMap.Mapbox), MapView.Drive, graph.palette.shades(car.isDarkMode), buildings = true))
        marks?.dark = car.isDarkMode
    }

    private fun kept(): List<Pin> = graph.saved.items.value.map { Pin("s:${it.id}", it.position, it.kind, look(it.role), it.name) }

    private fun look(role: Role) = when (role) {
        Role.Home -> Markers.Look.Home
        Role.Work -> Markers.Look.Work
        Role.Favorite -> Markers.Look.Kept
        Role.Parked -> Markers.Look.Parked
    }

    /** Draws what is looked at. [before] is what was, null on a new surface. */
    private fun show(map: MapController, before: Look?) {
        val now = look
        val fix = graph.location.fix.value
        if (now is Look.Trip) {
            val begins = before !is Look.Trip
            if (begins) makeRoom()
            map.draw(now.guidance, fix, begins)
            marks?.trip(now.guidance, graph.format)
            if (begins) away = false
            return
        }
        marks?.trip(null, graph.format)
        if (before is Look.Trip) makeRoom()
        map.guide(false)
        map.setTurn(null, 0.0)
        away = false
        when (now) {
            is Look.Around -> {
                map.setRoutes(emptyList(), 0)
                map.setEnds(emptyList())
                map.setPins(kept())
                map.follow(Following.Position, 15.5)
            }
            is Look.Places -> {
                map.setRoutes(emptyList(), 0)
                map.setEnds(emptyList())
                map.setPins(now.found.mapIndexed { i, p -> Pin("p:$i", p.position, p.kind, Markers.Look.Found, p.name) })
                // It stops following while they are looked for: it would not let go of the person in time for them.
                if (now.found.isEmpty()) map.follow(Following.None) else map.fit(now.found.map { it.position } + listOfNotNull(fix?.position), maxZoom = 16.0, extraDp = 40)
            }
            is Look.Ways -> {
                map.setPins(emptyList())
                map.setRoutes(now.routes, now.chosen)
                val route = now.routes.getOrNull(now.chosen)
                map.setEnds(route?.ends().orEmpty())
                if (route != null) map.fit(route.geometry, extraDp = 36) else map.goTo(now.to.position, 14.0)
            }
            is Look.Trip -> Unit
        }
    }

    // ----- What the person does with the map -----

    fun closer() = map?.zoomBy(1.0) ?: Unit
    fun farther() = map?.zoomBy(-1.0) ?: Unit

    /** Back to the person, or to the trip. */
    fun recenter() {
        val map = map ?: return
        away = false
        makeRoom()
        map.follow(if (look is Look.Trip) Following.Guidance else Following.Position)
    }

    /** The whole way at once. */
    fun overview() {
        val trip = look as? Look.Trip ?: return
        away = true
        makeRoom()
        map?.fit(trip.guidance.route.geometry, extraDp = 36)
    }

    override fun onScroll(mapboxCarMapSurface: MapboxCarMapSurface, visibleCenter: ScreenCoordinate, distanceX: Float, distanceY: Float) {
        map?.drag(distanceX, distanceY)
        away = true
    }

    override fun onScale(mapboxCarMapSurface: MapboxCarMapSurface, focusX: Float, focusY: Float, scaleFactor: Float) {
        map?.pinch(focusX, focusY, scaleFactor)
        away = true
    }

    override fun onFling(mapboxCarMapSurface: MapboxCarMapSurface, velocityX: Float, velocityY: Float) = Unit

    override fun onClick(mapboxCarMapSurface: MapboxCarMapSurface, x: Float, y: Float) {
        map?.touch(x, y)
    }

    private fun touched(id: String) {
        if (look is Look.Trip) return
        when {
            id.startsWith("s:") -> graph.saved.items.value.firstOrNull { "s:${it.id}" == id }?.let { onPlace(Place(it.name, it.position, it.kind, null, fullAddress = it.where)) }
            id.startsWith("p:") -> (look as? Look.Places)?.found?.getOrNull(id.drop(2).toInt())?.let(onPlace)
        }
    }

    // ----- The surface the car gives -----

    override fun onAttached(mapboxCarMapSurface: MapboxCarMapSurface) {
        val view = mapboxCarMapSurface.mapView ?: return run { Log.w(TAG, "no view of a map") }
        val next = MapController(view.context, graph.styles, graph.keys, graph.quota, owner.lifecycle.coroutineScope, graph::tiles)
        map = next
        high = mapboxCarMapSurface.surfaceContainer.height
        marks = CarMarks(view.context).also(view::addView)
        makeRoom()
        marks?.room = insets
        // Read from farther than a phone.
        view.mapboxMap.symbolScaleBehavior = SymbolScaleBehavior.fixed(1.25f)
        next.onPin = ::touched
        next.onFeature = { f -> if (look !is Look.Trip && f.kind != Kind.Area) onPlace(Place(f.name, f.position, f.kind, null)) }
        next.onRoute = { onWay(it) }
        val fix = graph.location.fix.value
        val at = fix?.position
        next.attach(view, CameraOptions.Builder().center(Point.fromLngLat(at?.lon ?: 2.4, at?.lat ?: 46.6)).zoom(if (at == null) 4.6 else 15.5).build())
        next.alone = !graph.network.online.value
        dress()
        if (fix != null) next.position(fix.position, fix.course, fix.accuracyM, 0)
        show(next, null)
    }

    override fun onDetached(mapboxCarMapSurface: MapboxCarMapSurface) {
        mapboxCarMapSurface.mapView?.let { map?.detach(it) }
        map = null
        marks = null
    }

    override fun onVisibleAreaChanged(visibleArea: Rect, edgeInsets: EdgeInsets) {
        insets = Insets(edgeInsets.left.toInt(), edgeInsets.top.toInt(), edgeInsets.right.toInt(), edgeInsets.bottom.toInt())
        makeRoom()
        marks?.room = insets
    }

    /** What the car leaves free. On the way somewhere the person is near its bottom: the road ahead is what matters. */
    private fun makeRoom() {
        val ahead = if (look is Look.Trip && !away) ((high - insets.top - insets.bottom) * 0.42).toInt() else 0
        map?.setInsets(insets.copy(top = insets.top + ahead))
    }

    private companion object {
        const val TAG = "Car"
        const val USER = "car"
    }
}
