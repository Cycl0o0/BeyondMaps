package org.beyondmaps.ui

import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mapbox.geojson.Point
import com.mapbox.maps.CameraOptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.beyondmaps.Graph
import org.beyondmaps.R
import org.beyondmaps.core.Alerts
import org.beyondmaps.core.Bounds
import org.beyondmaps.core.Category
import org.beyondmaps.core.Departure
import org.beyondmaps.core.Exchange
import org.beyondmaps.core.Facts
import org.beyondmaps.core.Found
import org.beyondmaps.core.Geodesy
import org.beyondmaps.core.Incident
import org.beyondmaps.core.Indoor
import org.beyondmaps.core.IndoorPlan
import org.beyondmaps.core.Kind
import org.beyondmaps.core.LatLon
import org.beyondmaps.core.Leg
import org.beyondmaps.core.LinkTarget
import org.beyondmaps.core.Links
import org.beyondmaps.core.Moving
import org.beyondmaps.core.Place
import org.beyondmaps.core.Route
import org.beyondmaps.core.Suggestion
import org.beyondmaps.core.TravelMode
import org.beyondmaps.core.Vehicles
import org.beyondmaps.core.folded
import org.beyondmaps.data.Avoid
import org.beyondmaps.data.BaseMap
import org.beyondmaps.data.Critic
import org.beyondmaps.data.DefaultApp
import org.beyondmaps.data.Failure
import org.beyondmaps.data.MapPlaces
import org.beyondmaps.data.MapView
import org.beyondmaps.data.Recent
import org.beyondmaps.data.Role
import org.beyondmaps.data.RouteRepository
import org.beyondmaps.data.SavedPlace
import org.beyondmaps.data.ServiceException
import org.beyondmaps.data.Settings
import org.beyondmaps.data.ThemeChoice
import org.beyondmaps.data.Timing
import org.beyondmaps.data.attempt
import org.beyondmaps.data.failure
import org.beyondmaps.guidance.Guidance
import org.beyondmaps.guidance.Phase
import org.beyondmaps.live.LiveNotification
import org.beyondmaps.live.PositionService
import org.beyondmaps.location.Permission
import org.beyondmaps.map.Following
import org.beyondmaps.map.MapController
import org.beyondmaps.map.MapFeature
import org.beyondmaps.map.Markers
import org.beyondmaps.map.Pin
import org.beyondmaps.map.Scene
import org.beyondmaps.map.TripMap
import org.beyondmaps.map.draw
import org.beyondmaps.map.ends
import org.beyondmaps.palette.Palettes
import org.beyondmaps.palette.Shades
import java.time.Instant

/** The state of the app and everything the person can do with it. */
class AppModel(val graph: Graph) : ViewModel() {
    val map = MapController(graph.context, graph.styles, graph.keys, graph.quota, viewModelScope, graph::tiles)
    val card = CardState(Detent.Half)
    val stack = mutableStateListOf<Panel>(HomePanel())
    val panel: Panel get() = stack.last()

    /** Whether the last move went further in, or back. */
    var deeper by mutableStateOf(true)
        private set

    /** A short message at the bottom of the screen. */
    var message by mutableStateOf<String?>(null)
    val settings get() = graph.settings.state
    val fix get() = graph.location.fix
    val guidance get() = graph.conductor.state

    /** Known from the start: the map would otherwise begin in the colors of the day, and flash white at night. */
    var dark by mutableStateOf(when (graph.settings.state.value.theme) {
        ThemeChoice.System -> graph.context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        ThemeChoice.Light -> false
        ThemeChoice.Dark -> true
    })
        private set

    private var asking: Job? = null

    /** Asks the linked browsers what they sent, for as long as the app is looked at (PairModel.kt). */
    internal var browsers: Job? = null
    private var boardAt: Pair<LatLon, Long>? = null
    private var timesAt: Pair<LatLon, Long>? = null
    /** The shared vehicles of the transit view, the area they were asked for, and where the home card asked last. */
    internal var mapRentals by mutableStateOf<List<org.beyondmaps.core.Rental>>(emptyList())
    internal var rentalsIn: Pair<Bounds, Long>? = null
    internal var rentalsAt: Pair<LatLon, Long>? = null
    /** The places of HERE, TomTom and Esri the map shows besides Mapbox's, from a street's scale. */
    internal var mapPlaces by mutableStateOf<List<Found>>(emptyList())
    private var placesJob: kotlinx.coroutines.Job? = null
    private var incidents by mutableStateOf<List<Incident>>(emptyList())
    private var incidentsIn: Pair<Bounds, Long>? = null
    /** The weather of what the map looks at, for its chip; null when the map shows none. With the square it is of, and when it was asked. */
    var sky by mutableStateOf<Load<Glance>?>(null)
        internal set
    internal var skyCell: LatLon? = null
    internal var skyAt = 0L
    internal var skyJob: Job? = null
    private val prefs = graph.context.getSharedPreferences("camera", android.content.Context.MODE_PRIVATE)

    /** The camera was placed on the person once, or where they left it. */
    private var placed = prefs.contains("lat")

    init {
        map.onFeature = ::openFeature
        map.onPin = ::openPin
        map.onRoute = { i -> (panel as? DirectionsPanel)?.let { choose(it, i) } }
        map.onIncident = { if (guidance.value == null) push(IncidentPanel(it)) }
        map.onRental = { openRentalMark(it) }
        map.onPlace = { i -> mapPlaces.getOrNull(i)?.let(::openMapPlace) }
        map.onVehicle = ::openVehicle
        map.onFloors = { floors, chosen ->
            mapboxFloors = floors
            if (floors.isNotEmpty()) floor = chosen ?: floors.first().first
            showFloors()
        }
        // Into the transit view without moving the map: its vehicles come at once.
        viewModelScope.launch {
            graph.settings.state.map { it.view }.distinctUntilChanged().collect {
                delay(400)
                if (view == MapView.Transit) lastArea?.let { (b, z) -> loadVehicles(b, z) }
            }
        }
        // The weather follows its setting and the units; a trip takes it off the map, and its end brings it back.
        viewModelScope.launch {
            combine(graph.settings.state.map { it.weather to it.units }.distinctUntilChanged(), guidance.map { it != null }.distinctUntilChanged()) { _, _ -> }.collect {
                skyCell = null
                lookAtSky()
                // Where a way ends too: none without the setting, and in the units chosen.
                stack.filterIsInstance<DirectionsPanel>().forEach {
                    it.skies = null
                    lookAhead(it)
                }
            }
        }
        map.onSelf = { openHere() }
        map.onTap = { at -> (panel as? MeasurePanel)?.let { measureTo(it, at) } ?: tapped() }
        map.onLongPress = { at -> if (guidance.value == null) (panel as? MeasurePanel)?.let { measureTo(it, at) } ?: dropPin(at, null) }
        map.onMoved = { (panel as? ResultsPanel)?.moved = true }
        map.onSettled = ::settled
        map.onSceneFailed = { base, failure ->
            message = graph.context.getString(R.string.map_failed, base.name, graph.words.failure(failure))
            // Another that can be shown, when there is one: none that already failed, or two without a network would take turns.
            failed += base
            // Mapbox's software draws them all: with a token it turns down, no other map takes the place of its own.
            if (base != BaseMap.Mapbox || failure != org.beyondmaps.data.Failure.KeyRefused) {
                graph.styles.offered.firstOrNull { it !in failed && graph.styles.available(it) }?.let { other -> graph.settings.change { it.copy(base = other) } }
            }
        }

        viewModelScope.launch {
            graph.location.fix.filterNotNull().collect { fix ->
                if (guidance.value == null) map.position(fix.position, null, fix.accuracyM)
                if (!placed) {
                    placed = true
                    if (panel is HomePanel) map.follow(Following.Position, 15.5)
                }
                (panel as? HomePanel)?.let { refreshHome(it) }
                (panel as? HerePanel)?.let { lookAround(it) }
            }
        }
        viewModelScope.launch { snapshotFlow { (panel as? MeasurePanel)?.let { measured(it, shades.action) } ?: trace(panel) }.collect(map::setTrace) }
        viewModelScope.launch { snapshotFlow { (panel as? ReachPanel)?.reach.value ?: (panel as? AskPanel)?.reach }.collect(map::setReach) }
        viewModelScope.launch { snapshotFlow { (panel as? YearPanel)?.story?.year?.ways.orEmpty() }.collect(map::setYear) }
        viewModelScope.launch { combine(snapshotFlow { panel is OfflinePanel }, graph.offline.areas) { on, all -> if (on) all.map { it.bounds } else emptyList() }.distinctUntilChanged().collect(map::setAreas) }
        // Today's page grows while one looks at it.
        viewModelScope.launch { graph.history.changes.collect { (panel as? TimelinePanel)?.takeIf { p -> p.date == java.time.LocalDate.now() && p.moment == null }?.let { loadDay(it) } } }
        viewModelScope.launch { graph.location.heading.filterNotNull().collect { if (guidance.value == null) map.heading(it) } }
        viewModelScope.launch { guidance.collect(::guided) }
        viewModelScope.launch { graph.network.online.collect { map.alone = !it } }
        viewModelScope.launch {
            val kept = combine(graph.network.gone, graph.offline.trip, graph.offline.areas) { gone, trip, areas -> gone && (trip == TripMap.Here || map.center?.let { c -> areas.any { it.bytes > 0 && c in it.bounds } } == true) }
            combine(snapshotFlow { Triple(dark, panel, (panel as? DirectionsPanel)?.mode) }, graph.settings.state, guidance, kept) { (dark, panel, mode), s, g, k -> scene(dark, panel, mode, s, g, k) }
                .distinctUntilChanged().collect(map::show)
        }
        // Whether the saved places show is observed too: two panels may both have no pin of their own.
        viewModelScope.launch { combine(snapshotFlow { pins(panel) to quiet(panel) }, graph.saved.items) { (own, _), saved -> own to saved }.collect { (own, saved) -> showPins(own, saved) } }
        viewModelScope.launch {
            snapshotFlow { (panel as? AskPanel)?.routes?.takeIf { it.isNotEmpty() }?.let { it to 0 } ?: (stack.lastOrNull { it is DirectionsPanel } as? DirectionsPanel)?.takeIf { d -> panel === d || panel is StepsPanel || panel is EmissionsPanel }?.let { it.shown to it.chosen } }.collect { shown ->
                if (guidance.value == null) showRoutes(shown?.first.orEmpty(), shown?.second ?: 0)
            }
        }
        viewModelScope.launch { combine(snapshotFlow { Triple(incidents, way(), dark) }, guidance, graph.settings.state) { (all, way, _), g, s -> near(all, g?.route ?: way, s.view) }.distinctUntilChanged().collect(map::setIncidents) }
        viewModelScope.launch {
            launch { snapshotFlow { mapPlaces }.collect(map::setPlaces) }
            // Turned off, or another map: they go at once.
            launch { graph.settings.state.collect { if (!it.places || it.drawn != BaseMap.Mapbox) mapPlaces = emptyList() } }
            val looked = snapshotFlow { val p = panel; listOf(p, mapRentals, (p as? RentalsPanel)?.rentals, (stack.lastOrNull { it is RentalsPanel } as? RentalsPanel)?.rentals, (p as? AskPanel)?.rentals) }
            combine(looked, guidance, graph.settings.state) { _, _, _ -> rentalsShown() }.distinctUntilChanged().collect { (list, chosen) -> map.setRentals(list, chosen) }
        }
    }

    // ----- The map -----

    /** The drive being looked at, if one is. */
    private fun way(): Route? = ((panel as? DirectionsPanel) ?: (panel as? StepsPanel)?.directions)?.takeIf { it.mode == TravelMode.Drive }?.route

    /** The incidents worth showing: all of them on the map of the traffic, those on the way of a drive. */
    private fun near(all: List<Incident>, way: Route?, view: MapView): List<Incident> = when {
        // The colors of the roads tell the small jams.
        way == null -> if (view == MapView.Drive) all.filter { it.kind != "jam" || (it.delayS ?: 0.0) >= 360 } else emptyList()
        way.mode != TravelMode.Drive -> emptyList()
        else -> {
            val line = way.geometry
            val box = Bounds.of(line)!!.let { b -> Bounds(b.south - 0.001, b.west - 0.0015, b.north + 0.001, b.east + 0.0015) }
            all.filter { i -> i.at in box && (1 until line.size).any { Geodesy.project(i.at, line[it - 1], line[it]).second < 35 } }
        }
    }

    private var view = MapView.Explore

    /** The base maps that failed since the app started: not fallen back on. */
    private val failed = HashSet<BaseMap>()

    /** The base map drawn for the one chosen, which this build may not offer or have a key for. */
    private val Settings.drawn: BaseMap get() = graph.styles.shown(base)

    private fun scene(dark: Boolean, panel: Panel, mode: TravelMode?, s: Settings, g: Guidance?, kept: Boolean): Scene {
        val driving = (g != null && g.route.mode == TravelMode.Drive) || (panel is DirectionsPanel && mode == TravelMode.Drive)
        val view = if (s.view != MapView.Satellite && driving) MapView.Drive else s.view
        this.view = view
        // Only the streets of Mapbox are kept on the phone: without a network, where there are any, they take over.
        if (kept) return Scene(BaseMap.Mapbox, if (view == MapView.Satellite) (if (driving) MapView.Drive else MapView.Explore) else view, Palettes.of(s.palette).shades(dark), s.buildings)
        return Scene(s.drawn, view, Palettes.of(s.palette).shades(dark), s.buildings)
    }

    /** The app is drawn for the night, or for the day. */
    fun night(on: Boolean) {
        dark = on
    }

    /** The colors the app is drawn in now. */
    val shades: Shades get() = graph.palette.shades(dark)

    fun start(): CameraOptions {
        val lat = prefs.getFloat("lat", 46.6f).toDouble()
        val lon = prefs.getFloat("lon", 2.4f).toDouble()
        return CameraOptions.Builder().center(Point.fromLngLat(lon, lat)).zoom(prefs.getFloat("zoom", 4.6f).toDouble()).build()
    }

    private fun settled(bounds: Bounds, zoom: Double) {
        if (guidance.value != null) return
        map.center?.let { prefs.edit().putFloat("lat", it.lat.toFloat()).putFloat("lon", it.lon.toFloat()).putFloat("zoom", zoom.toFloat()).apply() }
        if (view == MapView.Drive && zoom >= 10) loadIncidents(bounds)
        if (view == MapView.Transit && zoom >= 15) loadMapRentals(bounds)
        lastArea = bounds to zoom
        if (view == MapView.Transit) loadVehicles(bounds, zoom)
        loadIndoor(bounds, zoom)
        loadMapPlaces(bounds, zoom)
        lookAtSky()
        (panel as? OfflinePanel)?.let(::look)
    }

    // ----- Inside buildings, floor by floor -----

    /** OpenStreetMap's plan of the building looked at, and Mapbox's own floors where it has a plan of its own. */
    private var indoorPlan: IndoorPlan? = null
    private var mapboxFloors: List<Pair<String, String>> = emptyList()
    private var indoorJob: Job? = null

    /** The floors one can choose between, by id and as they are written, the highest first; none outside a building. */
    var floors by mutableStateOf<List<Pair<String, String>>>(emptyList())
        private set
    var floor by mutableStateOf<String?>(null)
        private set

    /** Up close, the plan inside the buildings around, when OpenStreetMap has one. */
    private fun loadIndoor(area: Bounds, zoom: Double) {
        if (zoom < INDOOR_FROM || view == MapView.Drive || settings.value.drawn != BaseMap.Mapbox) {
            if (indoorPlan != null) {
                indoorPlan = null
                showFloors()
            }
            return
        }
        // One asked goes on: it covers more than the screen, and Overpass's servers are slow when they are busy.
        if (indoorJob?.isActive == true) return
        indoorJob = viewModelScope.launch {
            val plan = attempt(45_000) { graph.indoor.within(area) }.getOrNull() ?: return@launch
            // Only what is in sight counts: a building beside the screen has no floors to choose.
            val seen = plan.shapes.filter { s -> s.rings.any { r -> r.any { it in area } } }
            indoorPlan = if (seen.isEmpty()) null else IndoorPlan(plan.shapes, Indoor.sorted(seen.flatMap { it.levels }))
            showFloors()
        }
    }

    /** Mapbox's floors where it has its own plan, else OpenStreetMap's; the ground floor first shown. */
    private fun showFloors() {
        val plan = indoorPlan
        floors = when {
            mapboxFloors.isNotEmpty() -> mapboxFloors.reversed()
            plan != null -> plan.levels.reversed().map { it to it }
            else -> emptyList()
        }
        if (floors.none { it.first == floor }) floor = floors.firstOrNull { it.first == "0" }?.first ?: floors.lastOrNull()?.first
        map.setIndoor(if (mapboxFloors.isEmpty()) plan else null, floor)
    }

    fun chooseFloor(id: String) {
        floor = id
        if (mapboxFloors.isNotEmpty()) map.chooseFloor(id) else map.setIndoor(indoorPlan, id)
    }

    // ----- The vehicles of public transport, where they are now -----

    /** The bits of the runs around, and where and when they were last asked. */
    private var moving = emptyList<Moving>()
    private var movingIn: Bounds? = null
    private var movingAt = 0L
    private var movingJob: Job? = null
    private var vehiclesJob: Job? = null

    /** Where the map last stopped, and at what zoom. */
    private var lastArea: Pair<Bounds, Double>? = null

    /** The app is on the screen: the vehicles move only then. */
    var onScreen = false

    /**
     * The vehicles in the transit view, from a street's scale. Transitous is asked for a few minutes of their runs at once,
     * again only when those run out or the map goes elsewhere; in between, they move on by themselves each second.
     */
    private fun loadVehicles(area: Bounds, zoom: Double) {
        if (view != MapView.Transit || zoom < VEHICLES_FROM) return stopVehicles()
        fetchVehicles(area, zoom)
        if (vehiclesJob?.isActive == true) return
        // Started once it is known, or its first turn would start another.
        vehiclesJob = viewModelScope.launch(start = CoroutineStart.LAZY) {
            while (view == MapView.Transit) {
                if (onScreen) {
                    map.setVehicles(Vehicles.at(moving, Instant.now()))
                    lastArea?.let { (b, z) -> if (z >= VEHICLES_FROM) fetchVehicles(b, z) }
                }
                delay(1_000)
            }
            map.setVehicles(emptyList())
        }.also { it.start() }
    }

    /** Asks for the runs around [area] when those asked are old, or elsewhere. */
    private fun fetchVehicles(area: Bounds, zoom: Double) {
        val fresh = System.currentTimeMillis() - movingAt < VEHICLES_EVERY_MS
        val inside = movingIn?.let { LatLon(area.south, area.west) in it && LatLon(area.north, area.east) in it } == true
        if (fresh && inside || movingJob?.isActive == true) return
        val dy = (area.north - area.south) * 0.25
        val dx = (area.east - area.west) * 0.25
        val wide = Bounds(area.south - dy, area.west - dx, area.north + dy, area.east + dx)
        // What was asked counts even when it failed: Transitous is not to be pressed.
        movingIn = wide
        movingJob = viewModelScope.launch(start = CoroutineStart.LAZY) {
            val now = Instant.now()
            attempt(12_000) { graph.transit.vehicles(wide, zoom, now, now.plusSeconds(300)) }.onSuccess { moving = it }
            movingAt = System.currentTimeMillis()
        }.also { it.start() }
    }

    private fun stopVehicles() {
        vehiclesJob?.cancel()
        movingJob?.cancel()
        moving = emptyList()
        movingIn = null
        movingAt = 0
        map.setVehicles(emptyList())
    }

    /** A vehicle touched: its run, stop by stop, from the stop it left. */
    private fun openVehicle(trip: String) {
        if (guidance.value != null) return
        val m = Vehicles.at(moving, Instant.now()).firstOrNull { it.segment.tripId == trip }?.segment ?: moving.firstOrNull { it.tripId == trip } ?: return
        if (panel is RunPanel) stack.removeAt(stack.lastIndex)
        openRun(Departure(m.from, m.mode, m.line, null, m.departure, m.from.scheduled, m.realtime, false, m.color, m.textColor, null, m.tripId))
    }

    private fun loadIncidents(area: Bounds) {
        val (known, at) = incidentsIn ?: (null to 0L)
        val fresh = System.currentTimeMillis() - at < 5 * 60_000
        if (fresh && known != null && LatLon(area.south, area.west) in known && LatLon(area.north, area.east) in known) return
        val dy = (area.north - area.south) * 0.5
        val dx = (area.east - area.west) * 0.5
        val wide = Bounds(area.south - dy, area.west - dx, area.north + dy, area.east + dx)
        // TomTom answers for at most 10,000 km².
        if ((wide.north - wide.south) * 111 * (wide.east - wide.west) * 78 > 9_000) return
        incidentsIn = wide to System.currentTimeMillis()
        viewModelScope.launch { attempt(8_000) { graph.incidents.within(wide) }.onSuccess { list -> incidents = list.filter { it.kind != "jam" || (it.delayS ?: 0.0) >= 120 } } }
    }

    private fun tapped() {
        when (panel) {
            is PlacePanel, is IncidentPanel, is StopPanel, is HerePanel, is RentalPanel -> back()
            else -> card.settle(Detent.Peek)
        }
    }

    private fun pins(panel: Panel): List<Pin> {
        val place = (panel as? PlacePanel) ?: (panel as? SourcesPanel)?.place
        val results = stack.lastOrNull { it is ResultsPanel || it is DirectionsPanel || it is HomePanel } as? ResultsPanel
        val list = results?.takeIf { panel is ResultsPanel || place != null }?.let { r -> visible(r).take(60) }.orEmpty()
            .filter { place == null || Geodesy.quick(it.best.position, place.found.best.position) > 8 }
            .map { Pin(id(it), it.best.position, it.best.kind, Markers.Look.Found, it.best.name) }
        val chosen = when {
            place != null -> {
                val saved = graph.saved.at(place.found.best.position)
                Pin("chosen", place.found.best.position, place.found.best.kind, saved?.let(::look) ?: Markers.Look.Found, place.found.best.name, chosen = true)
            }
            panel is StopPanel -> Pin("chosen", panel.position, panel.kind, Markers.Look.Found, panel.name, chosen = true)
            panel is RentalPanel -> panel.rental.let { r -> Pin("chosen", r.at, Kind.Place, Markers.Look.Found, r.station ?: r.operator.name, chosen = true, ride = r.ride) }
            // What Topo found, numbered as it can name them.
            panel is AskPanel -> return panel.places.take(8).mapIndexed { i, f -> Pin("a:$i", f.best.position, f.best.kind, Markers.Look.Found, "${i + 1}. ${f.best.name}") }
            panel is ReachPanel -> Pin("chosen", panel.from, Kind.Place, Markers.Look.Found, panel.name, chosen = true)
            panel is YearPanel -> return panel.story?.haunts.orEmpty().take(6).mapIndexed { i, h -> Pin("y:$i", h.at, if (h.kind.isAddress) Kind.Place else h.kind, h.role?.let(::look) ?: Markers.Look.Found, h.name) }
            panel is VisitPanel -> Pin("chosen", panel.visit.stretch.at, panel.visit.kind, panel.visit.role?.let(::look) ?: Markers.Look.Found, panel.visit.name, chosen = true)
            else -> null
        }
        return list + listOfNotNull(chosen)
    }

    private fun id(found: Found) = "r:${found.best.position.latLon()}:${found.best.name}"

    private fun look(saved: SavedPlace) = look(saved.role)

    private fun look(role: Role) = when (role) {
        Role.Home -> Markers.Look.Home
        Role.Work -> Markers.Look.Work
        Role.Favorite -> Markers.Look.Kept
        Role.Parked -> Markers.Look.Parked
    }

    /** A way, a day or an area is being looked at: the saved places would be in its way. */
    private fun quiet(panel: Panel) = panel is DirectionsPanel || panel is StepsPanel || panel is EmissionsPanel || panel is TimelinePanel || panel is YearPanel || panel is VisitPanel || panel is TripPanel || panel is MeasurePanel || panel is ReachPanel

    private fun showPins(own: List<Pin>, saved: List<SavedPlace>) {
        val kept = if (quiet(panel) || guidance.value != null) emptyList() else saved.filter { s -> own.none { Geodesy.quick(it.position, s.position) < 12 } }
            .map { Pin("s:${it.id}", it.position, it.kind, look(it), it.name) }
        map.setPins(kept + own)
    }

    private fun openPin(id: String) {
        if (guidance.value != null) return
        when {
            id.startsWith("s:") -> graph.saved.items.value.firstOrNull { "s:${it.id}" == id }?.let(::openSaved)
            id.startsWith("a:") -> (panel as? AskPanel)?.places?.getOrNull(id.drop(2).toInt())?.let { openFound(it) }
            id.startsWith("y:") -> (panel as? YearPanel)?.story?.haunts?.getOrNull(id.drop(2).toInt())?.let { openHaunt(it) }
            id.startsWith("r:") -> (stack.lastOrNull { it is ResultsPanel } as? ResultsPanel)?.let { r -> r.result?.places?.firstOrNull { id(it) == id }?.let { openFound(it, r.purpose) } }
        }
    }

    private fun showRoutes(routes: List<Route>, chosen: Int) {
        map.setRoutes(routes, chosen)
        map.setTurn(null, 0.0)
        val route = routes.getOrNull(chosen)
        map.setEnds(route?.ends().orEmpty())
    }

    fun locate() {
        when (graph.location.permission.value) {
            Permission.None -> Unit
            else -> {
                if (fix.value == null) message = graph.context.getString(if (graph.location.enabled) R.string.waiting_position else R.string.location_off)
                map.follow(if (map.following == Following.Position) Following.Heading else Following.Position)
            }
        }
    }

    // ----- Moving between panels -----

    internal fun push(next: Panel) {
        deeper = true
        stack += next
        card.settle(next.detent)
    }

    internal fun replace(next: Panel) {
        deeper = true
        stack[stack.lastIndex] = next
        card.settle(next.detent)
    }

    fun back(): Boolean {
        if (stack.size <= 1) return false
        deeper = false
        asking?.cancel()
        stack.removeAt(stack.lastIndex)
        card.settle(panel.detent)
        return true
    }

    fun home() {
        deeper = false
        asking?.cancel()
        while (stack.size > 1) stack.removeAt(stack.lastIndex)
        card.settle(Detent.Half)
    }

    fun openSettings() = push(SettingsPanel())
    fun openUsage() = push(UsagePanel().also { p ->
        // Through a site, the counts are the site's own.
        val site = graph.site ?: return@also
        p.taken = Load.Busy
        viewModelScope.launch {
            p.taken = try {
                Load.Ready(site.taken())
            } catch (e: ServiceException) {
                Load.Failed(e.failure)
            }
        }
    })

    fun openKeys() {
        graph.ownKeys?.let { push(KeysPanel(it.all())) }
    }

    /** Keeps the keys as they were typed, and starts the app again: its services are made with them. */
    fun keepKeys(p: KeysPanel) {
        val own = graph.ownKeys ?: return
        if (!own.keep(p.typed.toMap())) {
            message = graph.context.getString(R.string.keys_not_kept)
            return
        }
        val context = graph.context
        val start = context.packageManager.getLaunchIntentForPackage(context.packageName)?.component ?: return
        context.startActivity(Intent.makeRestartActivityTask(start))
        Runtime.getRuntime().exit(0)
    }
    fun openSavedList() = push(SavedPanel())
    fun openMaps() = if (panel is MapPanel) Unit.also { back() } else push(MapPanel())
    fun openSources(p: PlacePanel) = push(SourcesPanel(p))

    // ----- Home -----

    /** Near what the person sees, or near them when the map still shows where they are. */
    private fun reference(): LatLon? {
        val here = fix.value?.position
        val shown = map.center ?: return here
        if (here == null) return shown.takeIf { map.zoom > 7 }
        return if (Geodesy.quick(here, shown) > 3_000 && map.zoom > 9) shown else here
    }

    private fun refreshHome(home: HomePanel) {
        val here = fix.value?.position ?: return
        val now = System.currentTimeMillis()
        val board = boardAt
        // Once a minute at most, and only while the board can be seen.
        if (card.target != Detent.Peek && (board == null || now - board.second > 60_000 || Geodesy.quick(board.first, here) > 200)) {
            boardAt = here to now
            viewModelScope.launch {
                if (home.board == null) home.board = Load.Busy
                attempt(12_000) { graph.transit.departures(here, 450, 40).let { list -> withContext(Dispatchers.Default) { nearest(list, here) } } }
                    .onSuccess { found ->
                        home.board = Load.Ready(found)
                        home.asked = System.currentTimeMillis()
                        // The widget of departures shows the same board, as fresh.
                        if (found != null) org.beyondmaps.widget.DeparturesWidget.show(graph.context, graph, found, here)
                    }
                    .onFailure { if (home.board.value == null) home.board = Load.Failed(it.failure) }
            }
        }
        if (card.target != Detent.Peek) refreshRentals(home, here)
        val times = timesAt
        if (card.target != Detent.Peek && (times == null || now - times.second > 5 * 60_000 || Geodesy.quick(times.first, here) > 400)) {
            timesAt = here to now
            for (place in graph.saved.items.value.sortedBy { it.role }.take(6)) timeTo(home, place, here)
        }
    }

    private fun timeTo(home: HomePanel, place: SavedPlace, here: LatLon) {
        if (Geodesy.quick(place.position, here) < 60) {
            home.times[place.id] = 0.0
            return
        }
        val mode = settings.value.mode.let { if (it == TravelMode.Transit) TravelMode.Drive else it }
        viewModelScope.launch {
            attempt(10_000) { graph.routes.routes(request(listOf(here, place.position), mode).copy(alternatives = false)) }.getOrNull()?.firstOrNull()?.let { home.times[place.id] = it.durationS }
        }
    }

    /** The nearest stop that has departures, its lines with their next times. */
    private fun nearest(list: List<Departure>, here: LatLon): Board? = Boards.near(list, here, ::lines)

    fun lines(list: List<Departure>): List<LineBoard> = linesOf?.takeIf { it.first === list }?.second ?: Boards.lines(list).also { linesOf = list to it }

    /** The last board put in order: the screen asks for it each time it is drawn. */
    private var linesOf: Pair<List<Departure>, List<LineBoard>>? = null

    /** The year being told, page after page, over everything else. */
    var telling by mutableStateOf<org.beyondmaps.history.YearStory?>(null)

    /** Called every few seconds while the app is in front. */
    fun tick() {
        when (val p = panel) {
            is HomePanel -> refreshHome(p)
            is StopPanel -> if (System.currentTimeMillis() - stopAt > 45_000) loadStop(p)
            is RentalsPanel -> if (p.rentals !is Load.Busy && System.currentTimeMillis() - (p.asked ?: 0) > 120_000) loadRentals(p)
            // What is still good is given again without a request.
            is WeatherPanel -> if (System.currentTimeMillis() - p.asked > 10 * 60_000) loadWeather(p)
            else -> Unit
        }
        lookAtSky()
    }

    // ----- Search -----

    fun openSearch(purpose: Purpose = Purpose.Find) = push(SearchPanel(purpose))

    fun type(p: SearchPanel, text: String) {
        p.text = text
        p.failure = null
        asking?.cancel()
        val query = text.trim()
        if (query.length < 2 || LatLon.parse(query) != null) {
            p.suggestions = emptyList()
            p.busy = false
            return
        }
        p.busy = true
        asking = viewModelScope.launch {
            delay(190)
            attempt(6_000) { graph.places.suggest(query, reference()) }
                .onSuccess { p.suggestions = it }
                .onFailure { p.failure = it.failure; p.suggestions = emptyList() }
            p.busy = false
        }
    }

    /** Categories whose name starts like the text. */
    fun categoriesLike(text: String): List<Category> {
        val t = text.folded()
        if (t.length < 2) return emptyList()
        return Category.entries.filter { c -> graph.context.getString(c.label).folded().split(' ').any { it.startsWith(t) } }.take(2)
    }

    fun submit(text: String, purpose: Purpose) {
        val query = text.trim()
        if (query.isEmpty()) return
        LatLon.parse(query)?.let { return dropPin(it, null, purpose) }
        Links.find(query)?.let { return openLink(it) }
        if (purpose == Purpose.Find) graph.recents.add(Recent(query))
        find(Query.Text(query), purpose)
    }

    fun openCategory(category: Category, purpose: Purpose = Purpose.Find) = find(Query.Of(category), purpose)

    private fun find(query: Query, purpose: Purpose) {
        val results = ResultsPanel(query, purpose)
        if (panel is SearchPanel) replace(results) else push(results)
        ask(results, fit = true)
    }

    fun searchHere(p: ResultsPanel) = ask(p, fit = false)

    private fun ask(p: ResultsPanel, fit: Boolean) {
        asking?.cancel()
        p.moved = false
        p.result = null
        val here = if (fit) reference() else map.center
        asking = viewModelScope.launch {
            val flow = when (val q = p.query) {
                is Query.Text -> graph.places.search(q.text, here)
                is Query.Of -> {
                    val center = here ?: return@launch run { p.result = org.beyondmaps.data.SearchResult(emptyList(), emptyMap(), false) }
                    // What fits on the screen, between a short walk and a short drive.
                    val radius = if (fit) 2_500.0 else (40_000_000 / Math.pow(2.0, map.zoom) * Math.cos(Math.toRadians(center.lat)) / 1.6).coerceIn(400.0, 20_000.0)
                    graph.places.category(q.category, graph.context.getString(q.category.label), center, radius)
                }
            }
            var framed = !fit
            flow.collect { result ->
                p.result = result
                if (!framed && result.places.isNotEmpty()) {
                    framed = true
                    frame(result.places, here)
                }
                // One answer, and everyone has spoken: straight to it.
                if (!result.waiting && result.places.size == 1 && panel === p && p.query is Query.Text) {
                    stack.removeAt(stack.lastIndex)
                    openFound(result.places.first(), p.purpose)
                }
            }
        }
    }

    /** The first results and the person, when they are not worlds apart. */
    private fun frame(places: List<Found>, here: LatLon?) {
        val first = places.take(8).map { it.best.position }
        val near = first.filter { p -> Geodesy.quick(p, first.first()) < 25_000 }
        val me = here?.takeIf { h -> near.minOf { Geodesy.quick(it, h) } < 4_000 }
        map.fit(near + listOfNotNull(me), maxZoom = 16.0)
    }

    fun visible(p: ResultsPanel): List<Found> {
        val all = p.result?.places.orEmpty()
        if (!p.openNow) return all
        val now = java.time.ZonedDateTime.now()
        return all.filter { it.best.hours?.status(now)?.isOpen == true }
    }

    fun choose(s: Suggestion, purpose: Purpose) = when (s) {
        is Suggestion.OfPlace -> openFound(s.found, purpose)
        is Suggestion.OfCategory -> openCategory(s.category, purpose)
        is Suggestion.OfText -> submit(s.title, purpose)
    }

    // ----- Places -----

    fun openRecent(r: Recent, purpose: Purpose) {
        val at = r.position ?: return submit(r.text, purpose)
        openFound(Found(Place(r.text, at, r.kind ?: Kind.Place, null, fullAddress = r.where), emptyMap()), purpose)
    }

    fun openSaved(s: SavedPlace) = openFound(Found(Place(s.name, s.position, s.kind, null, fullAddress = s.where), emptyMap()), Purpose.Find)

    /**
     * The places of HERE, TomTom and Esri around what the map shows, when it shows streets on Mapbox's map, as many as Mapbox
     * leaves room for at this zoom: one it knows under its name (MapPlaces.shown), when the map stops.
     */
    private fun loadMapPlaces(bounds: Bounds, zoom: Double) {
        val s = settings.value
        placesJob?.cancel()
        if (!s.places || s.drawn != BaseMap.Mapbox || view != MapView.Explore && view != MapView.Satellite || zoom < MapPlaces.SHOWN_FROM) {
            // Away from the streets they go; from a little further, they stay until the map comes closer again.
            if (zoom < MapPlaces.SHOWN_FROM - 1 || !s.places || view != MapView.Explore && view != MapView.Satellite) mapPlaces = emptyList()
            return
        }
        val dy = (bounds.north - bounds.south) * 0.2
        val dx = (bounds.east - bounds.west) * 0.2
        val wide = Bounds(bounds.south - dy, bounds.west - dx, bounds.north + dy, bounds.east + dx)
        placesJob = viewModelScope.launch {
            val around = graph.mapPlaces.within(wide)
            val drawn = map.drawnPlaces().filter { it.second in wide }
            mapPlaces = withContext(Dispatchers.Default) { MapPlaces.without(MapPlaces.shown(around.places, around.mapbox, zoom), drawn, zoom).take(400) }
        }
    }

    /** A place of HERE, TomTom or Esri touched on the map: its card, which the other services then complete. */
    private fun openMapPlace(found: Found) {
        if (guidance.value != null) return
        (panel as? MeasurePanel)?.let { return measureTo(it, found.best.position) }
        val d = panel as? DirectionsPanel
        if (d != null && d.stops.any { it == null }) return setStop(d, d.stops.indexOf(null), RouteStop(found.best.name, found.best.position, found.best.kind))
        if (panel is PlacePanel || panel is IncidentPanel || panel is StopPanel) stack.removeAt(stack.lastIndex)
        openFound(found, Purpose.Find, move = false)
    }

    private fun openFeature(f: MapFeature) {
        if (guidance.value != null) return
        (panel as? MeasurePanel)?.let { return measureTo(it, f.position) }
        val d = panel as? DirectionsPanel
        val found = Found(Place(f.name, f.position, f.kind, null), emptyMap())
        if (d != null && d.stops.any { it == null }) return setStop(d, d.stops.indexOf(null), RouteStop(f.name, f.position, f.kind))
        val replacing = panel is PlacePanel || panel is IncidentPanel || panel is StopPanel
        // A station of shared bikes shows what it holds.
        if (f.station) return openStation(found, move = false, nameless = f.nameless, replacing = replacing)
        if (replacing) stack.removeAt(stack.lastIndex)
        openFound(found, Purpose.Find, move = false, nameless = f.nameless)
    }

    fun openFound(found: Found, purpose: Purpose = Purpose.Find, move: Boolean = true, nameless: Boolean = false) {
        val place = found.best
        when (purpose) {
            is Purpose.Stop -> {
                while (panel !== purpose.directions && stack.size > 1) stack.removeAt(stack.lastIndex)
                return setStop(purpose.directions, purpose.index, RouteStop(place.name, place.entrance ?: place.position, place.kind))
            }
            is Purpose.Keep -> {
                graph.saved.save(SavedPlace(name = graph.context.getString(if (purpose.role == Role.Home) R.string.home else R.string.work), position = place.position, kind = place.kind, role = purpose.role, where = place.where ?: place.name))
                timesAt = null
                return home()
            }
            Purpose.Find -> Unit
        }
        graph.recents.add(Recent(place.name, place.position, place.kind, place.where))
        if (place.kind.isTransit) return openStop(place.name, place.position, null, place.kind, move)
        if (org.beyondmaps.core.Rentals.isStation(place.category)) return openStation(found, move, nameless)
        showPlace(found, move, nameless)
    }

    internal fun showPlace(found: Found, move: Boolean, nameless: Boolean) {
        val place = found.best
        val p = PlacePanel(found, nameless = nameless)
        if (panel is SearchPanel) replace(p) else push(p)
        if (move) map.goTo(place.position, if (place.kind == Kind.Area) 12.5 else null)
        learn(p)
    }

    fun dropPin(at: LatLon, name: String?, purpose: Purpose = Purpose.Find) {
        val title = name ?: graph.context.getString(R.string.dropped_pin)
        val found = Found(Place(title, at, if (name == null) Kind.Address else Kind.Place, null), emptyMap())
        if (purpose != Purpose.Find) return openFound(found, purpose)
        if (panel is PlacePanel && (panel as PlacePanel).pinned) stack.removeAt(stack.lastIndex)
        val p = PlacePanel(found, pinned = name == null)
        if (panel is SearchPanel) replace(p) else push(p)
        map.goTo(at)
        learn(p)
    }

    /** Asks everything there is to know about a place. */
    private fun learn(p: PlacePanel) {
        val place = p.found.best
        viewModelScope.launch {
            if (p.pinned || place.kind.isAddress) graph.points.at(place.position).collect { p.info = it }
            else attempt(8_000) { graph.terrain.at(place.position) }.onSuccess { p.elevation = it }
        }
        viewModelScope.launch {
            fix.value?.position?.let { here ->
                val mode = if (Geodesy.quick(here, place.position) < 900) TravelMode.Walk else settings.value.mode.let { if (it == TravelMode.Transit) TravelMode.Drive else it }
                attempt(10_000) { graph.routes.routes(request(listOf(here, place.entrance ?: place.position), mode).copy(alternatives = false)) }.getOrNull()?.firstOrNull()?.let { p.eta = mode to it.durationS }
            }
        }
        viewModelScope.launch {
            if (place.kind.isAddress && place.kind != Kind.Area) {
                attempt(10_000) { graph.places.address(place.position) { p.heard += it } }.onSuccess { found ->
                    if (found != null) {
                        // A point is called by the address most services give it.
                        val named = if (p.pinned) found.best.copy(name = Facts(found.by).address?.value ?: found.best.name, position = place.position, kind = Kind.Address) else found.best.copy(name = place.name, position = place.position, kind = place.kind)
                        p.found = Found(named, found.by)
                    }
                }.onFailure { p.failure = it.failure }
                p.checking = false
            } else {
                val known = attempt(12_000) { graph.places.describe(p.found, if (p.nameless) 25.0 else Double.MAX_VALUE) { p.heard += it } }
                known.onSuccess { p.found = it }.onFailure { p.failure = it.failure }
                // A place read off the map, which nobody knows by name: its address at least.
                if (p.found.by.isEmpty()) attempt(8_000) { graph.places.address(place.position) }.getOrNull()?.let { a ->
                    p.found = p.found.copy(best = p.found.best.copy(address = a.best.address, fullAddress = a.best.fullAddress))
                }
                p.checking = false
                // Asked by the name the services know: a place read off the map may carry another.
                if (!p.nameless) for (critic in Critic.entries) if (graph.reviews.covers(critic, p.found.best.kind)) askCritic(p, critic)
                p.extras = attempt(10_000) { graph.places.extras(p.found) }.getOrNull()
            }
        }
    }

    /** Brings what a review site thinks of a place, then what its visitors wrote. */
    private fun askCritic(p: PlacePanel, critic: Critic) {
        // The card was closed before anyone could read it.
        if (p !in stack) return
        p.opinions[critic] = Load.Busy
        p.unread.remove(critic)
        viewModelScope.launch {
            val answer = attempt(12_000) { graph.reviews.about(critic, p.found.best) }
            p.opinions[critic] = answer.fold({ Load.Ready(it) }, { Load.Failed(it.failure) })
            answer.onFailure { p.unread[critic] = it.failure }
            val opinion = answer.getOrNull() ?: return@launch
            attempt(12_000) { graph.reviews.read(opinion) }.onSuccess { p.reviews[critic] = it }.onFailure { p.unread[critic] = it.failure }
        }
    }

    /** Asks again the review sites that gave no answer. */
    fun askAgain(p: PlacePanel) = p.unread.keys.toList().forEach { askCritic(p, it) }

    fun toggleSaved(p: PlacePanel) {
        val place = p.found.best
        val saved = graph.saved.at(place.position)
        if (saved != null) graph.saved.remove(saved.id)
        else graph.saved.save(SavedPlace(name = place.name, position = place.position, kind = place.kind, where = place.where))
    }

    // ----- Public transport -----

    private var stopAt = 0L

    fun openStop(name: String, position: LatLon, stopId: String?, kind: Kind, move: Boolean = true) {
        val p = StopPanel(name, position, stopId, kind)
        if (panel is SearchPanel) replace(p) else push(p)
        if (move) map.goTo(position, 16.5)
        loadStop(p)
    }

    private fun loadStop(p: StopPanel) {
        stopAt = System.currentTimeMillis()
        viewModelScope.launch {
            attempt(12_000) { (if (p.stopId != null) graph.transit.departures(p.stopId, 60) else graph.transit.departures(p.position, 160, 60)).also { withContext(Dispatchers.Default) { lines(it) } } }
                .onSuccess {
                    p.departures = Load.Ready(it)
                    p.asked = System.currentTimeMillis()
                }
                .onFailure { if (p.departures !is Load.Ready) p.departures = Load.Failed(it.failure) }
        }
    }

    fun retry(p: StopPanel) {
        p.departures = Load.Busy
        loadStop(p)
    }

    fun openAlerts(l: LineBoard) = push(AlertsPanel(l.line, l.kind, l.color, l.textColor, l.headsign, l.told))
    fun openAlerts(l: Leg) = push(AlertsPanel(l.line, l.kind, l.color, l.textColor, l.headsign, l.told))

    fun openRun(d: Departure) {
        val p = RunPanel(d)
        push(p)
        viewModelScope.launch {
            val run = d.tripId?.let { id -> attempt(12_000) { graph.transit.trip(id) } }
            val leg = run?.getOrNull()
            p.run = if (leg != null) Load.Ready(leg) else Load.Failed(run?.exceptionOrNull()?.failure ?: Failure.NotFound)
            p.asked = System.currentTimeMillis()
        }
    }

    // ----- Directions -----

    private fun request(stops: List<LatLon>, mode: TravelMode, timing: Timing = Timing.Now) = graph.request(stops, mode, timing)

    fun directionsTo(place: Place, mode: TravelMode = settings.value.mode) {
        val p = DirectionsPanel(listOf(RouteStop(null, null), RouteStop(place.name, place.entrance ?: place.position, place.kind)), mode)
        push(p)
        compute(p)
    }

    /** Between two points of the map; the first one without a name is where the person is, when they are there. */
    fun directionsFrom(from: LatLon, name: String?, to: Place, mode: TravelMode) {
        val here = fix.value?.position?.let { Geodesy.quick(it, from) < 60 } == true
        val p = DirectionsPanel(listOf(if (here) RouteStop(null, null) else RouteStop(name, from), RouteStop(to.name, to.position, to.kind)), mode)
        push(p)
        compute(p)
        viewModelScope.launch { name(p) }
    }

    fun directions() {
        val p = DirectionsPanel(listOf(RouteStop(null, null)), settings.value.mode).apply { stops.add(null) }
        push(p)
        openSearch(Purpose.Stop(p, 1))
    }

    fun setStop(p: DirectionsPanel, index: Int, stop: RouteStop) {
        if (index in p.stops.indices) p.stops[index] = stop else p.stops.add(stop)
        card.settle(Detent.Half)
        compute(p)
    }

    fun addStop(p: DirectionsPanel) {
        p.stops.add(p.stops.size - 1, null)
        openSearch(Purpose.Stop(p, p.stops.size - 2))
    }

    fun removeStop(p: DirectionsPanel, index: Int) {
        if (p.stops.size <= 2) return
        p.stops.removeAt(index)
        compute(p)
    }

    fun swap(p: DirectionsPanel) {
        p.stops.reverse()
        compute(p)
    }

    fun setTiming(p: DirectionsPanel, timing: Timing) {
        p.timing = timing
        compute(p)
    }

    fun setAvoid(p: DirectionsPanel?, avoid: Set<Avoid>) {
        graph.settings.change { it.copy(avoid = avoid) }
        p?.let(::compute)
    }

    fun setMode(p: DirectionsPanel, mode: TravelMode) {
        p.mode = mode
        p.chosen = 0
        graph.settings.change { it.copy(mode = mode) }
        if (p.routes[mode] == null) compute(p) else shown(p)
    }

    fun choose(p: DirectionsPanel, index: Int) {
        p.chosen = index
        p.route?.let { map.fit(it.geometry); enrich(p, it) }
        lookAhead(p)
    }

    /** The stops as positions; null while the phone's own is unknown. */
    private suspend fun positions(p: DirectionsPanel): List<LatLon>? {
        val here = if (p.stops.any { it != null && it.position == null }) fix.value ?: withTimeoutOrNull(8_000) { fix.filterNotNull().first() } else null
        return p.stops.map { s -> (s ?: return null).position ?: here?.position ?: return null }
    }

    fun compute(p: DirectionsPanel) {
        asking?.cancel()
        p.routes.clear()
        p.completed.clear()
        p.profile = null
        p.chosen = 0
        if (!p.ready) return
        val first = p.mode
        p.routes[first] = Load.Busy
        asking = viewModelScope.launch {
            val stops = positions(p)
            if (stops == null) {
                p.routes[first] = Load.Failed(if (graph.location.permission.value == Permission.None) Failure.Forbidden else Failure.NotFound)
                return@launch
            }
            // Every way of travelling at once, to compare them; the one looked at first.
            val apart = Geodesy.quick(stops.first(), stops.last())
            val modes = listOf(first) + TravelMode.entries.filter { it != first && (it == TravelMode.Drive || it == TravelMode.Transit && stops.size == 2 || it == TravelMode.Cycle && apart < 120_000 || it == TravelMode.Walk && apart < 40_000) }
            // Every service at once; the list grows as they answer, the way looked at staying the one looked at.
            for (mode in modes) launch {
                if (mode != first) p.routes[mode] = Load.Busy
                try {
                    graph.routes.all(request(stops, mode, p.timing)).collect { found ->
                        val before = (p.routes[mode] as? Load.Ready)?.value
                        val looked = if (mode == p.mode) before?.getOrNull(p.chosen) else null
                        val list = found.map { r -> p.completed[r.geometry]?.copy(said = r.said, quiet = r.quiet) ?: r }
                        p.routes[mode] = Load.Ready(list)
                        p.asked[mode] = System.currentTimeMillis()
                        if (mode == p.mode) {
                            if (looked != null) p.chosen = list.indexOfFirst { RouteRepository.same(it, looked) }.coerceAtLeast(0)
                            if (before == null) shown(p)
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (p.routes[mode] !is Load.Ready) p.routes[mode] = Load.Failed(e.failure)
                }
            }
        }
    }

    private fun shown(p: DirectionsPanel) {
        val route = p.route ?: return
        if (panel === p) map.fit(route.geometry)
        enrich(p, route)
        lookAhead(p)
    }

    /** Tolls and limits of a drive, hills of a ride or a walk. */
    private fun enrich(p: DirectionsPanel, route: Route) {
        viewModelScope.launch {
            if (route.mode == TravelMode.Drive) {
                val full = graph.routes.complete(route)
                if (full !== route) {
                    p.completed[route.geometry] = full
                    (p.routes[TravelMode.Drive] as? Load.Ready)?.let { r -> p.routes[TravelMode.Drive] = Load.Ready(r.value.map { if (it.geometry === route.geometry) full.copy(said = it.said, quiet = it.quiet) else it }) }
                }
            } else if (route.mode != TravelMode.Transit && p.profile?.first !== route) {
                val profile = attempt(8_000) { graph.terrain.profile(route.geometry) }.getOrNull()
                if (p.route === route) p.profile = route to profile
            }
        }
    }

    fun openSteps(p: DirectionsPanel) {
        push(StepsPanel(p))
    }

    fun openEmissions(p: DirectionsPanel) = push(EmissionsPanel(p))

    fun showStep(at: LatLon) = map.goTo(at, 17.0)
    fun showLine(line: List<LatLon>) = map.fit(line)

    /** Whether the trip would start where the person is: otherwise it can only be shown. */
    fun startsHere(p: DirectionsPanel): Boolean {
        val origin = p.stops.firstOrNull() ?: return false
        if (p.timing != Timing.Now && p.mode != TravelMode.Transit) return false
        val here = fix.value ?: return origin.position == null && graph.location.permission.value != Permission.None
        return origin.position == null || Geodesy.quick(origin.position, here.position) < 150
    }

    fun go(p: DirectionsPanel) {
        val route = p.route ?: return
        val preview = !startsHere(p)
        viewModelScope.launch {
            val stops = positions(p) ?: return@launch
            graph.conductor.start(route, request(stops, p.mode, p.timing), p.stops.last()?.name ?: graph.context.getString(R.string.destination), preview)
        }
    }

    // ----- Guidance -----

    private var guiding = false

    /** The map was moved during a trip: it stays there until asked to come back. */
    val away: Boolean get() = guiding && map.following != Following.Guidance

    private fun guided(g: Guidance?) {
        if (g == null) {
            if (guiding) {
                guiding = false
                map.guide(false)
                map.follow(Following.None)
                showPins(pins(panel), graph.saved.items.value)
                val d = stack.lastOrNull { it is DirectionsPanel } as? DirectionsPanel
                showRoutes(d?.shown.orEmpty(), d?.chosen ?: 0)
                d?.route?.let { map.fit(it.geometry) }
                fix.value?.let { map.position(it.position, null, it.accuracyM, 0) }
            }
            return
        }
        val begins = !guiding
        guiding = true
        map.draw(g, fix.value, begins)
    }

    fun recenter() = map.follow(Following.Guidance)

    fun overview() {
        guidance.value?.let { map.fit(it.route.geometry) }
    }

    /** The person went back during a trip: going back again ends it. */
    var leaving by mutableStateOf(false)
        private set

    fun leaveTrip() {
        if (leaving || guidance.value?.phase == Phase.Arrived) return endTrip()
        leaving = true
        viewModelScope.launch {
            delay(4_000)
            leaving = false
        }
    }

    /** When one arrives, for whoever waits. */
    fun shareArrival(g: Guidance): Intent = Intent.createChooser(
        Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, graph.context.getString(R.string.share_arrival_text, graph.format.time(g.arrival), g.to) + "\n" + Links.write(Links.Style.Google, g.route.geometry.last(), g.to)),
        graph.context.getString(R.string.share_arrival),
    )

    fun endTrip() {
        leaving = false
        val arrived = guidance.value?.phase == Phase.Arrived
        graph.conductor.end()
        if (arrived) home()
    }

    // ----- Links and files -----

    fun open(intent: Intent) {
        // Asked from outside, it does not pile up on what was being looked at.
        if (intent.action != null && intent.action != Intent.ACTION_MAIN && guidance.value == null) while (stack.size > 1) stack.removeAt(stack.lastIndex)
        when (intent.action) {
            Intent.ACTION_VIEW -> intent.dataString?.let { if (DefaultApp.isCheck(it)) settled(it) else openLink(it) }
            Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT)?.let { text -> Links.find(text)?.let(::openLink) ?: submit(text, Purpose.Find) }
            ACTION_SEARCH -> openSearch()
            ACTION_HOME -> goToRole(Role.Home)
            ACTION_WORK -> goToRole(Role.Work)
            PositionService.ACTION_HISTORY -> openTimeline()
            LiveNotification.ACTION_HERE -> openHere()
            LiveNotification.ACTION_SHARE -> openShares()
            org.beyondmaps.widget.DeparturesWidget.ACTION_STOP -> {
                val lat = intent.getDoubleExtra("lat", Double.NaN)
                val lon = intent.getDoubleExtra("lon", Double.NaN)
                val name = intent.getStringExtra("name")
                if (name != null && !lat.isNaN() && !lon.isNaN()) openStop(name, LatLon(lat, lon), intent.getStringExtra("stop"), Kind.entries.firstOrNull { it.name == intent.getStringExtra("kind") } ?: Kind.Bus)
            }
        }
    }

    /** Android opened the app for a kind of link, but for that time only. */
    var onceOnly by mutableStateOf(false)
        private set

    /** The question "who opens this?" came here: this app was chosen, for this time or for good. */
    private fun settled(link: String) {
        val now = DefaultApp(graph.context).read()
        val own = if (link.startsWith("google.navigation")) now.trips.own else now.places.own
        onceOnly = !own
        message = graph.context.getString(if (own) R.string.default_chosen else R.string.default_once)
    }

    private fun goToRole(role: Role) {
        val place = graph.saved.items.value.firstOrNull { it.role == role } ?: return openSearch(Purpose.Keep(role))
        directionsTo(Place(place.name, place.position, place.kind, null))
    }

    private fun openLink(link: String) {
        // An invitation to share through someone's relay.
        if (link.startsWith("beyondmaps://") || "/join#" in link) {
            val p = SharePanel()
            push(p)
            return accept(p, link)
        }
        viewModelScope.launch {
            var text = link
            if (Links.isShort(link)) {
                // One request to whoever made the short link, and no further.
                val target = attempt(8_000) { graph.http.redirect(link) }
                target.exceptionOrNull()?.let { return@launch run { message = graph.words.failure(it.failure) } }
                text = target.getOrNull() ?: link
            }
            val target = Links.parse(text) ?: return@launch run { message = graph.context.getString(R.string.link_unknown) }
            follow(target)
        }
    }

    private suspend fun follow(t: LinkTarget) {
        val at = t.position
        if (t.directions) {
            t.mode?.let { m -> graph.settings.change { it.copy(mode = m) } }
            val to = if (at != null) RouteStop(t.query, at) else t.query?.let { find(it) }
            if (to != null) {
                val p = DirectionsPanel(listOf(t.from?.let { find(it) } ?: RouteStop(null, null), to), settings.value.mode)
                push(p)
                compute(p)
                return name(p)
            }
        }
        if (at != null) {
            dropPin(at, t.query)
            // As close as the link asks.
            t.zoom?.takeIf { it > 12 }?.let { map.goTo(at, it.coerceAtMost(19.0)) }
        } else t.query?.let { submit(it, Purpose.Find) }
    }

    /** Where a text of a link is: a position, or the first place the services find for it. */
    private suspend fun find(text: String): RouteStop? {
        LatLon.parse(text)?.let { return RouteStop(null, it) }
        val best = attempt(12_000) { graph.places.search(text, reference()).first { it.places.isNotEmpty() || !it.waiting } }.getOrNull()?.places?.firstOrNull()?.best ?: return null
        return RouteStop(best.name, best.entrance ?: best.position, best.kind)
    }

    /** Gives their address to the ends that are only a position. */
    private suspend fun name(p: DirectionsPanel) {
        p.stops.toList().forEachIndexed { i, s ->
            if (s?.position == null || s.name != null) return@forEachIndexed
            val place = attempt(8_000) { graph.places.addressBy(s.position) }.getOrNull() ?: return@forEachIndexed
            if (p.stops.getOrNull(i) === s) p.stops[i] = s.copy(name = place.address.line ?: place.name)
        }
    }

    fun import(uri: Uri) {
        viewModelScope.launch {
            val points = runCatching {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    val text = graph.context.contentResolver.openInputStream(uri)!!.use { it.readBytes().decodeToString() }
                    Exchange.read(text)
                }
            }.getOrElse { return@launch run { message = graph.context.getString(R.string.import_failed) } }
            val added = graph.saved.import(points)
            message = graph.context.resources.getQuantityString(R.plurals.imported, added, added)
        }
    }

    fun export(uri: Uri) {
        viewModelScope.launch {
            val points = graph.saved.export()
            val name = uri.toString().lowercase()
            val text = when {
                name.endsWith("gpx") -> Exchange.writeGpx(points)
                name.endsWith("geojson") -> Exchange.writeGeoJson(points)
                else -> Exchange.writeJson(points)
            }
            val done = runCatching { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { graph.context.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(text.encodeToByteArray()) } } }
            message = graph.context.getString(if (done.isSuccess) R.string.exported else R.string.export_failed)
        }
    }

    fun share(name: String, at: LatLon): Intent = Intent.createChooser(
        Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "$name\n${Links.write(Links.Style.Google, at, name)}"), name,
    )

    private fun sent(title: String, text: String): Intent = Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), title)

    /**
     * A link to a page anyone can open, for a place or a way (core/SpotLink.kt): the site this phone is linked to gives it an
     * id, for its map; what it shows goes after its `#`. Without the person's own site, the one that asks the services in
     * the app's place gives the id, when the build names one. Null without either, or when it does not answer.
     */
    private suspend fun spotLink(kind: String, spot: kotlinx.serialization.json.JsonObject): String? {
        val a = graph.accounts.state.value?.takeIf { it.own }
        val server = a?.server ?: graph.doors?.site ?: return null
        val (id, by) = org.beyondmaps.data.attempt(8_000) { graph.relay.spot(server, a?.key) }.getOrNull() ?: return null
        return "$server/$kind/$id#${org.beyondmaps.core.SpotLink.encode(org.beyondmaps.core.SpotLink.by(spot, by))}"
    }

    /** A place, as a page anyone can open; as a link to another map when that page cannot be made. */
    fun sharePlace(found: Found, open: (Intent) -> Unit) {
        val p = found.best
        viewModelScope.launch {
            val spot = org.beyondmaps.core.SpotLink.place(p.name, p.position, p.category?.replaceFirstChar { it.uppercase(graph.locale) }, p.where, p.phone, p.website)
            open(spotLink("place", spot)?.let { sent(p.name, "${p.name}\n$it") } ?: share(p.name, p.position))
        }
    }

    /** The way shown, as a page anyone can open. */
    fun shareRoute(p: DirectionsPanel, open: (Intent) -> Unit) {
        val route = p.route ?: return
        val first = p.stops.firstOrNull()
        val last = p.stops.lastOrNull()
        val start = first?.position ?: route.geometry.firstOrNull() ?: return
        val end = last?.position ?: route.geometry.lastOrNull() ?: return
        val to = last?.name ?: graph.context.getString(R.string.destination)
        viewModelScope.launch {
            // Where one sets out from, when it is where one is: its address, as the services read it.
            val from = first?.name ?: withTimeoutOrNull(4_000) { graph.places.address(start) }?.best?.let { it.where?.substringBefore(", ") ?: it.name } ?: graph.context.getString(R.string.start_point)
            val spot = org.beyondmaps.core.SpotLink.route(route.mode, from to start, to to end, route.durationS, route.distanceM, route.geometry, route.summary, route.departure, route.arrival, route.legs, route.quiet)
            open(spotLink("route", spot)?.let { sent(to, "$to\n$it") } ?: share(to, end))
        }
    }

    override fun onCleared() {
        if (guidance.value == null) graph.location.stop("screen")
    }

    companion object {
        /** Plans inside buildings, from this zoom: a building fills a good part of the screen. */
        private const val INDOOR_FROM = 17.0
        /** The vehicles show from this zoom of the transit view: a few streets. */
        private const val VEHICLES_FROM = 13.5
        /** How long what was asked of their runs is enough. */
        private const val VEHICLES_EVERY_MS = 120_000L
        const val ACTION_SEARCH = "org.beyondmaps.SEARCH"
        const val ACTION_HOME = "org.beyondmaps.HOME"
        const val ACTION_WORK = "org.beyondmaps.WORK"
    }
}

/** The name of a category, in the language of the app. */
val Category.label: Int
    get() = when (this) {
        Category.Restaurants -> R.string.cat_restaurants
        Category.Cafes -> R.string.cat_cafes
        Category.Bars -> R.string.cat_bars
        Category.Bakeries -> R.string.cat_bakeries
        Category.Groceries -> R.string.cat_groceries
        Category.Pharmacies -> R.string.cat_pharmacies
        Category.Fuel -> R.string.cat_fuel
        Category.Charging -> R.string.cat_charging
        Category.Parking -> R.string.cat_parking
        Category.Atms -> R.string.cat_atms
        Category.Hotels -> R.string.cat_hotels
        Category.Cinemas -> R.string.cat_cinemas
        Category.Museums -> R.string.cat_museums
        Category.Parks -> R.string.cat_parks
        Category.Hospitals -> R.string.cat_hospitals
        Category.PostOffices -> R.string.cat_post
    }
