import Foundation
import MapboxMaps
import SwiftUI

/// The state of the app and everything the person can do with it.
@MainActor
@Observable
final class AppModel {
    let graph: Graph
    let map: MapController
    let card = CardState(.Half)
    var stack: [Panel] = [HomePanel()]
    var panel: Panel { stack[stack.count - 1] }

    /// Whether the last move went further in, or back.
    private(set) var deeper = true

    /// A short message at the bottom of the screen.
    var message: String?
    let settings: Watched<Settings>
    let saved: Watched<[SavedPlace]>
    let recents: Watched<[Recent]>
    let used: Watched<[Product: Int]>
    let fix: Watched<Fix?>
    let permission: Watched<Permission>
    let gone: Watched<Bool>
    let online: Watched<Bool>
    let areas: Watched<[KeptArea]>
    let coming: Watched<[String: Double]>
    let trip: Watched<TripMap>
    let guidance: Watched<Guidance?>
    let account: Watched<Account?>
    let shares: Watched<[Share]>
    let pulses: Watched<[String: Pulse]>
    let outdated: Watched<Bool>
    let pairings: Watched<[Paired]>
    let recording: Watched<Recording>

    /// Known from the start: the map would otherwise begin in the colors of the day, and flash white at night.
    private(set) var dark: Bool

    /// The weather of what the map looks at, from a town's scale: nil where there is none to show.
    var sky: Load<Glance>?
    @ObservationIgnored var skyCell: LatLon?
    @ObservationIgnored var skyAt = 0
    @ObservationIgnored var skyJob: Task<Void, Never>?

    @ObservationIgnored private var asking: Task<Void, Never>?

    /// Asks the linked browsers what they sent, for as long as the app is looked at (PairModel.swift).
    @ObservationIgnored var browsers: Task<Void, Never>?
    @ObservationIgnored private let prefs = DevicePrefs("camera")

    /// The camera was placed on the person once, or where they left it.
    @ObservationIgnored private var placed: Bool
    @ObservationIgnored private var follows: [AnyObject] = []
    @ObservationIgnored private var watches: [Watch] = []

    /// Starts the app again: its services are made with the keys kept.
    @ObservationIgnored var restart: () -> Void = {}

    init(_ graph: Graph) {
        self.graph = graph
        map = MapController(graph.styles, graph.keys, graph.quota, tiles: graph.tiles)
        settings = Watched(graph.settings.state)
        saved = Watched(graph.saved.items)
        recents = Watched(graph.recents.items)
        used = Watched(graph.quota.used)
        fix = Watched(graph.location.fix)
        permission = Watched(graph.location.permission)
        gone = Watched(graph.network.gone)
        online = Watched(graph.network.online)
        areas = Watched(graph.offline.areas)
        coming = Watched(graph.offline.coming)
        trip = Watched(graph.offline.trip)
        guidance = Watched(graph.conductor.state)
        account = Watched(graph.accounts.state)
        shares = Watched(graph.shares.items)
        pulses = Watched(graph.shares.pulses)
        outdated = Watched(graph.vault.outdated)
        pairings = Watched(graph.pairings.items)
        recording = Watched(graph.recorder.state)
        dark = switch graph.settings.state.value.theme {
        case .System: UITraitCollection.current.userInterfaceStyle == .dark
        case .Light: false
        case .Dark: true
        }
        placed = prefs.contains("lat")

        map.onSelf = { [weak self] in self?.openHere() }
        map.onFeature = { [weak self] in self?.openFeature($0) }
        map.onRoute = { [weak self] i in
            guard let self, let p = panel as? DirectionsPanel else { return }
            choose(p, i)
        }
        map.onPin = { [weak self] in self?.openPin($0) }
        map.onIncident = { [weak self] i in if self?.guidance.value == nil { self?.push(IncidentPanel(i)) } }
        map.onRental = { [weak self] in self?.openRentalMark($0) }
        map.onPlace = { [weak self] i in
            guard let self, let found = mapPlaces[safe: i] else { return }
            openMapPlace(found)
        }
        map.onVehicle = { [weak self] in self?.openVehicle($0) }
        map.onTap = { [weak self] at in
            guard let self else { return }
            if let m = panel as? MeasurePanel { measureTo(m, at) } else { tapped() }
        }
        map.onLongPress = { [weak self] at in
            guard let self, guidance.value == nil else { return }
            if let m = panel as? MeasurePanel { measureTo(m, at) } else { dropPin(at, nil) }
        }
        map.onMoved = { [weak self] in (self?.panel as? ResultsPanel)?.moved = true }
        map.onSettled = { [weak self] in self?.settled($0, $1) }
        map.onSceneFailed = { [weak self] base, failure in
            guard let self else { return }
            message = string(.map_failed, base.rawValue, graph.words.failure(failure))
            // Another that can be shown, when there is one: none that already failed, or two without a network would take turns.
            failed.insert(base)
            // Mapbox's software draws them all: with a token it turns down, no other map takes the place of its own.
            if base != .Mapbox || failure != .KeyRefused, let other = graph.styles.offered.first(where: { !self.failed.contains($0) && self.graph.styles.available($0) }) {
                graph.settings.change { $0.copy { $0.base = other } }
            }
        }
        watches.append(graph.location.fix.watch { [weak self] fix in
            guard let fix else { return }
            DispatchQueue.main.async { self?.fixed(fix) }
        })
        watches.append(graph.location.heading.watch { [weak self] heading in
            guard let heading else { return }
            DispatchQueue.main.async { if self?.guidance.value == nil { self?.map.heading(heading) } }
        })
        watches.append(graph.network.online.watch { [weak self] online in DispatchQueue.main.async { self?.map.alone = !online } })
        watches.append(graph.conductor.state.watch { [weak self] g in DispatchQueue.main.async { self?.guided(g) } })
        follows.append(Follow({ [unowned self] in (panel as? MeasurePanel).map { measured($0, Int(shades.action)) } ?? trace(panel) }) { [weak self] in self?.map.setTrace($0) })
        follows.append(Follow({ [unowned self] in (panel as? ReachPanel)?.reach.value ?? (panel as? AskPanel)?.reach }) { [weak self] in self?.map.setReach($0) })
        follows.append(Follow({ [unowned self] in (panel as? YearPanel)?.story?.year.ways ?? [] }) { [weak self] in self?.map.setYear($0) })
        follows.append(Follow({ [unowned self] in panel is OfflinePanel ? areas.value.map(\.bounds) : [] }) { [weak self] in self?.map.setAreas($0) })
        // Today's page grows while one looks at it.
        watches.append(graph.history.changes.watch { [weak self] _ in
            DispatchQueue.main.async { [weak self] in
                guard let self, let p = panel as? TimelinePanel, p.date == LocalDate.now(), p.moment == nil else { return }
                loadDay(p)
            }
        })
        // The weather follows its setting and the units; a trip takes it off the map, and its end brings it back.
        follows.append(Follow({ [unowned self] in Pair(Pair(settings.value.weather, settings.value.units), guidance.value != nil) }) { [weak self] _ in
            guard let self else { return }
            skyCell = nil
            lookAtSky()
            // Where a way ends too: none without the setting, and in the units chosen.
            for case let d as DirectionsPanel in stack {
                d.skies = nil
                lookAhead(d)
            }
        })
        follows.append(Follow({ [unowned self] in scene(dark, panel, (panel as? DirectionsPanel)?.mode, settings.value, guidance.value?.route.mode, kept()) }) { [weak self] in self?.map.show($0) })
        // The ways of the directions looked at, and the one chosen among them.
        follows.append(Follow({ [unowned self] in routesShown() }) { [weak self] in
            if self?.guidance.value == nil { self?.showRoutes($0.first, $0.second) }
        })
        // Whether the saved places show is observed too: two panels may both have no pin of their own.
        follows.append(Follow({ [unowned self] in PinsShown(own: pins(panel), quiet: quiet(panel), saved: saved.value) }) { [weak self] in self?.showPins($0.own, $0.saved) })
        follows.append(Follow({ [unowned self] in near(incidents, guidance.value?.route ?? way(), settings.value.view) }) { [weak self] in self?.map.setIncidents($0) })
        follows.append(Follow({ [unowned self] in mapPlaces }) { [weak self] in self?.map.setPlaces($0) })
        // Turned off, or another map: they go at once.
        follows.append(Follow({ [unowned self] in Pair(settings.value.places, drawn(settings.value)) }) { [weak self] in
            if !$0.first || $0.second != .Mapbox { self?.mapPlaces = [] }
        })
        follows.append(Follow({ [unowned self] in rentalsShown() }) { [weak self] in self?.map.setRentals($0.first, $0.second) })
        // Into the transit view without moving the map: its vehicles come at once.
        follows.append(Follow({ [unowned self] in settings.value.view }) { [weak self] _ in
            Task { [weak self] in
                try? await Task.sleep(nanoseconds: 400_000_000)
                guard let self, view == .Transit, let area = lastArea else { return }
                loadVehicles(area.first, area.second)
            }
        })
    }

    private func fixed(_ fix: Fix) {
        if guidance.value == nil { map.position(fix.position, nil, fix.accuracyM) }
        if !placed {
            placed = true
            if panel is HomePanel { map.follow(.Position, 15.5) }
        }
        if let home = panel as? HomePanel { refreshHome(home) }
        if let here = panel as? HerePanel { lookAround(here) }
    }

    // ----- The map -----

    @ObservationIgnored private var view = MapView.Explore

    /// The base maps that failed since the app started: not fallen back on.
    @ObservationIgnored private var failed = Set<BaseMap>()

    /// The base map drawn for the one chosen, which this build may not offer or have a key for.
    private func drawn(_ s: Settings) -> BaseMap { graph.styles.shown(s.base) }

    /// Without a network, where the streets of Mapbox are kept on the phone.
    private func kept() -> Bool {
        guard gone.value else { return false }
        if trip.value == .Here { return true }
        guard let c = map.center else { return false }
        return areas.value.contains { $0.bytes > 0 && $0.bounds.contains(c) }
    }

    private func scene(_ dark: Bool, _ panel: Panel, _ mode: TravelMode?, _ s: Settings, _ guided: TravelMode?, _ kept: Bool) -> Scene {
        let driving = guided == .Drive || (panel is DirectionsPanel && mode == .Drive)
        let view = s.view != .Satellite && driving ? .Drive : s.view
        self.view = view
        // Only the streets of Mapbox are kept on the phone: without a network, where there are any, they take over.
        if kept { return Scene(base: .Mapbox, view: view == .Satellite ? (driving ? .Drive : .Explore) : view, shades: Palettes.of(s.palette).shades(dark), buildings: s.buildings) }
        return Scene(base: drawn(s), view: view, shades: Palettes.of(s.palette).shades(dark), buildings: s.buildings)
    }

    /// The app is drawn for the night, or for the day.
    func night(_ on: Bool) { dark = on }

    /// The colors the app is drawn in now.
    var shades: Shades { graph.palette.shades(dark) }

    func start() -> CameraOptions {
        let lat = prefs.getDouble("lat", 46.6)
        let lon = prefs.getDouble("lon", 2.4)
        return CameraOptions(center: CLLocationCoordinate2D(latitude: lat, longitude: lon), zoom: prefs.getDouble("zoom", 4.6))
    }

    private func settled(_ bounds: Bounds, _ zoom: Double) {
        if guidance.value != nil { return }
        if let c = map.center {
            prefs.putDouble("lat", c.lat)
            prefs.putDouble("lon", c.lon)
            prefs.putDouble("zoom", zoom)
        }
        if view == .Drive && zoom >= 10 { loadIncidents(bounds) }
        if view == .Transit && zoom >= 15 { loadMapRentals(bounds) }
        lastArea = Pair(bounds, zoom)
        if view == .Transit { loadVehicles(bounds, zoom) }
        loadIndoor(bounds, zoom)
        loadMapPlaces(bounds, zoom)
        lookAtSky()
        if let p = panel as? OfflinePanel { look(p) }
    }

    /// Plans inside buildings, from this zoom: a building fills a good part of the screen.
    private static let INDOOR_FROM = 17.0
    /// The vehicles show from this zoom of the transit view: a few streets.
    private static let VEHICLES_FROM = 13.5
    /// How long what was asked of their runs is enough.
    private static let VEHICLES_EVERY_MS = 120_000

    // ----- Inside buildings, floor by floor -----

    /// OpenStreetMap's plan of the building looked at. Mapbox's own floors are not open to apps on this system.
    @ObservationIgnored private var indoorPlan: IndoorPlan?
    @ObservationIgnored private var indoorJob: Task<Void, Never>?

    /// The floors one can choose between, by id and as they are written, the highest first; none outside a building.
    private(set) var floors: [Pair<String, String>] = []
    private(set) var floor: String?

    /// Up close, the plan inside the buildings around, when OpenStreetMap has one.
    private func loadIndoor(_ area: Bounds, _ zoom: Double) {
        if zoom < AppModel.INDOOR_FROM || view == .Drive || drawn(settings.value) != .Mapbox {
            if indoorPlan != nil {
                indoorPlan = nil
                showFloors()
            }
            return
        }
        // One asked goes on: it covers more than the screen, and Overpass's servers are slow when they are busy.
        if indoorJob != nil { return }
        indoorJob = Task { [weak self] in
            guard let self else { return }
            defer { indoorJob = nil }
            guard let answer = try? await attempt(45_000, { try await self.graph.indoor.within(area) }), case .success(let plan) = answer else { return }
            // Only what is in sight counts: a building beside the screen has no floors to choose.
            let seen = plan.shapes.filter { s in s.rings.contains { r in r.contains { area.contains($0) } } }
            indoorPlan = seen.isEmpty ? nil : IndoorPlan(shapes: plan.shapes, levels: Indoor.sorted(seen.flatMap(\.levels)))
            showFloors()
        }
    }

    /// The floors of the plan; the ground floor first shown.
    private func showFloors() {
        floors = indoorPlan.map { $0.levels.reversed().map { Pair($0, $0) } } ?? []
        if !floors.contains(where: { $0.first == floor }) { floor = floors.first { $0.first == "0" }?.first ?? floors.last?.first }
        map.setIndoor(indoorPlan, floor)
    }

    func chooseFloor(_ id: String) {
        floor = id
        map.setIndoor(indoorPlan, id)
    }

    // ----- The vehicles of public transport, where they are now -----

    /// The bits of the runs around, and where and when they were last asked.
    @ObservationIgnored private var moving: [Moving] = []
    @ObservationIgnored private var movingIn: Bounds?
    @ObservationIgnored private var movingAt = 0
    @ObservationIgnored private var movingJob: Task<Void, Never>?
    @ObservationIgnored private var vehiclesJob: Task<Void, Never>?

    /// Where the map last stopped, and at what zoom.
    @ObservationIgnored private var lastArea: Pair<Bounds, Double>?

    /// The app is on the screen: the vehicles move only then.
    @ObservationIgnored var onScreen = false

    /// The vehicles in the transit view, from a street's scale. Transitous is asked for a few minutes of their runs at once,
    /// again only when those run out or the map goes elsewhere; in between, they move on by themselves each second.
    private func loadVehicles(_ area: Bounds, _ zoom: Double) {
        if view != .Transit || zoom < AppModel.VEHICLES_FROM { return stopVehicles() }
        fetchVehicles(area, zoom)
        if vehiclesJob != nil { return }
        vehiclesJob = Task { [weak self] in
            while !Task.isCancelled, self?.vehiclesTurn() == true {
                try? await Task.sleep(nanoseconds: 1_000_000_000)
            }
        }
    }

    /// One second of the vehicles; false once the map has left the transit view, which takes them away.
    private func vehiclesTurn() -> Bool {
        if view != .Transit {
            map.setVehicles([])
            vehiclesJob = nil
            return false
        }
        if onScreen {
            map.setVehicles(Vehicles.at(moving, Instant.now()))
            if let a = lastArea, a.second >= AppModel.VEHICLES_FROM { fetchVehicles(a.first, a.second) }
        }
        return true
    }

    /// Asks for the runs around `area` when those asked are old, or elsewhere.
    private func fetchVehicles(_ area: Bounds, _ zoom: Double) {
        let fresh = currentTimeMillis() - movingAt < AppModel.VEHICLES_EVERY_MS
        let inside = movingIn.map { $0.contains(LatLon(area.south, area.west)) && $0.contains(LatLon(area.north, area.east)) } == true
        if fresh && inside || movingJob != nil { return }
        let dy = (area.north - area.south) * 0.25
        let dx = (area.east - area.west) * 0.25
        let wide = Bounds(area.south - dy, area.west - dx, area.north + dy, area.east + dx)
        // What was asked counts even when it failed: Transitous is not to be pressed.
        movingIn = wide
        movingJob = Task { [weak self] in
            guard let self else { return }
            let now = Instant.now()
            let answer = try? await attempt(12_000, { try await self.graph.transit.vehicles(wide, zoom, now, now.plusSeconds(300)) })
            if Task.isCancelled { return }
            if case .success(let m)? = answer { moving = m }
            movingAt = currentTimeMillis()
            movingJob = nil
        }
    }

    private func stopVehicles() {
        vehiclesJob?.cancel()
        vehiclesJob = nil
        movingJob?.cancel()
        movingJob = nil
        moving = []
        movingIn = nil
        movingAt = 0
        map.setVehicles([])
    }

    /// A vehicle touched: its run, stop by stop, from the stop it left.
    private func openVehicle(_ trip: String) {
        if guidance.value != nil { return }
        guard let m = Vehicles.at(moving, Instant.now()).first(where: { $0.segment.tripId == trip })?.segment ?? moving.first(where: { $0.tripId == trip }) else { return }
        if panel is RunPanel { stack.removeLast() }
        openRun(Departure(stop: m.from, mode: m.mode, line: m.line, headsign: nil, time: m.departure, scheduled: m.from.scheduled, realtime: m.realtime, cancelled: false, color: m.color, textColor: m.textColor, agency: nil, tripId: m.tripId))
    }

    // ----- Traffic -----

    @ObservationIgnored private var incidentsIn: Pair<Bounds, Int>?
    private var incidents: [Incident] = []

    private func loadIncidents(_ area: Bounds) {
        if let (known, at) = incidentsIn.map({ ($0.first, $0.second) }), currentTimeMillis() - at < 5 * 60_000,
           known.contains(LatLon(area.south, area.west)) && known.contains(LatLon(area.north, area.east)) { return }
        let dy = (area.north - area.south) * 0.5
        let dx = (area.east - area.west) * 0.5
        let wide = Bounds(area.south - dy, area.west - dx, area.north + dy, area.east + dx)
        // TomTom answers for at most 10,000 km².
        if (wide.north - wide.south) * 111 * (wide.east - wide.west) * 78 > 9_000 { return }
        incidentsIn = Pair(wide, currentTimeMillis())
        Task { [weak self] in
            guard let self, let answer = try? await attempt(8_000, { try await self.graph.incidents.within(wide) }), case .success(let list) = answer else { return }
            incidents = list.filter { $0.kind != "jam" || ($0.delayS ?? 0) >= 120 }
        }
    }

    /// The drive being looked at, if one is.
    private func way() -> Route? {
        guard let d = (panel as? DirectionsPanel) ?? (panel as? StepsPanel)?.directions, d.mode == .Drive else { return nil }
        return d.route
    }

    /// The incidents worth showing: all of them on the map of the traffic, those on the way of a drive.
    private func near(_ all: [Incident], _ way: Route?, _ view: MapView) -> [Incident] {
        guard let way else {
            // The colors of the roads tell the small jams.
            return view == .Drive ? all.filter { $0.kind != "jam" || ($0.delayS ?? 0) >= 360 } : []
        }
        if way.mode != .Drive { return [] }
        let line = way.geometry
        guard let b = Bounds.of(line) else { return [] }
        let box = Bounds(b.south - 0.001, b.west - 0.0015, b.north + 0.001, b.east + 0.0015)
        return all.filter { i in box.contains(i.at) && (1..<max(line.count, 1)).contains { Geodesy.project(i.at, line[$0 - 1], line[$0]).1 < 35 } }
    }

    // ----- The places of the other services on the map -----

    /// The places of HERE, TomTom and Esri the map shows besides Mapbox's, from a street's scale.
    private(set) var mapPlaces: [Found] = []
    @ObservationIgnored private var placesJob: Task<Void, Never>?

    /// The places of HERE, TomTom and Esri around what the map shows, when it shows streets on Mapbox's map, as many as Mapbox
    /// leaves room for at this zoom: one it knows under its name (MapPlaces.shown), when the map stops.
    private func loadMapPlaces(_ bounds: Bounds, _ zoom: Double) {
        let s = settings.value
        placesJob?.cancel()
        if !s.places || drawn(s) != .Mapbox || view != .Explore && view != .Satellite || zoom < MapPlaces.SHOWN_FROM {
            // Away from the streets they go; from a little further, they stay until the map comes closer again.
            if zoom < MapPlaces.SHOWN_FROM - 1 || !s.places || view != .Explore && view != .Satellite { mapPlaces = [] }
            return
        }
        let dy = (bounds.north - bounds.south) * 0.2
        let dx = (bounds.east - bounds.west) * 0.2
        let wide = Bounds(bounds.south - dy, bounds.west - dx, bounds.north + dy, bounds.east + dx)
        placesJob = Task { [weak self] in
            guard let self, let around = try? await graph.mapPlaces.within(wide), !Task.isCancelled else { return }
            let drawn = await map.drawnPlaces().filter { wide.contains($0.second) }
            if Task.isCancelled { return }
            let shown = await Task.detached { Array(MapPlaces.without(MapPlaces.shown(around.places, around.mapbox, zoom), drawn, zoom).prefix(400)) }.value
            if !Task.isCancelled { mapPlaces = shown }
        }
    }

    /// A place of HERE, TomTom or Esri touched on the map: its card, which the other services then complete.
    private func openMapPlace(_ found: Found) {
        if guidance.value != nil { return }
        if let m = panel as? MeasurePanel { return measureTo(m, found.best.position) }
        if let d = panel as? DirectionsPanel, let i = d.stops.firstIndex(where: { $0 == nil }) { return setStop(d, i, RouteStop(name: found.best.name, position: found.best.position, kind: found.best.kind)) }
        if panel is PlacePanel || panel is IncidentPanel || panel is StopPanel { stack.removeLast() }
        openFound(found, .Find, move: false)
    }

    private func tapped() {
        switch panel {
        case is PlacePanel, is IncidentPanel, is StopPanel, is HerePanel, is RentalPanel: back()
        default: card.settle(.Peek)
        }
    }

    private func pins(_ panel: Panel) -> [Pin] {
        let place = (panel as? PlacePanel) ?? (panel as? SourcesPanel)?.place
        let results = stack.last { $0 is ResultsPanel || $0 is DirectionsPanel || $0 is HomePanel } as? ResultsPanel
        let list = (results.flatMap { r in panel is ResultsPanel || place != nil ? Array(visible(r).prefix(60)) : nil } ?? [])
            .filter { place == nil || Geodesy.quick($0.best.position, place!.found.best.position) > 8 }
            .map { Pin(id: id($0), position: $0.best.position, kind: $0.best.kind, look: .Found, label: $0.best.name) }
        var chosen: Pin?
        if let place {
            let saved = graph.saved.at(place.found.best.position)
            chosen = Pin(id: "chosen", position: place.found.best.position, kind: place.found.best.kind, look: saved.map(look) ?? .Found, label: place.found.best.name, chosen: true)
        } else if let p = panel as? StopPanel {
            chosen = Pin(id: "chosen", position: p.position, kind: p.kind, look: .Found, label: p.name, chosen: true)
        } else if let p = panel as? RentalPanel {
            let r = p.rental
            chosen = Pin(id: "chosen", position: r.at, kind: .Place, look: .Found, label: r.station ?? r.operator.name, chosen: true, ride: r.ride)
        } else if let p = panel as? AskPanel {
            // What Topo found, numbered as it can name them.
            return p.places.take(8).enumerated().map { i, f in Pin(id: "a:\(i)", position: f.best.position, kind: f.best.kind, look: .Found, label: "\(i + 1). \(f.best.name)") }
        } else if let p = panel as? ReachPanel {
            chosen = Pin(id: "chosen", position: p.from, kind: .Place, look: .Found, label: p.name, chosen: true)
        } else if let p = panel as? YearPanel {
            return (p.story?.haunts ?? []).take(6).enumerated().map { i, h in Pin(id: "y:\(i)", position: h.at, kind: h.kind.isAddress ? .Place : h.kind, look: h.role.map { look($0) } ?? .Found, label: h.name) }
        } else if let v = panel as? VisitPanel {
            chosen = Pin(id: "chosen", position: v.visit.stretch.at, kind: v.visit.kind, look: v.visit.role.map { look($0) } ?? .Found, label: v.visit.name, chosen: true)
        }
        return list + [chosen].compactMap { $0 }
    }

    private func id(_ found: Found) -> String { "r:\(found.best.position.latLon()):\(found.best.name)" }

    private func look(_ saved: SavedPlace) -> Markers.Look { look(saved.role) }

    private func look(_ role: Role) -> Markers.Look {
        switch role {
        case .Home: .Home
        case .Work: .Work
        case .Favorite: .Kept
        case .Parked: .Parked
        }
    }

    /// A way, a day or an area is being looked at: the saved places would be in its way.
    private func quiet(_ panel: Panel) -> Bool {
        panel is DirectionsPanel || panel is StepsPanel || panel is EmissionsPanel || panel is TimelinePanel || panel is YearPanel || panel is VisitPanel || panel is TripPanel || panel is MeasurePanel || panel is ReachPanel
    }

    /// The ways of the directions being looked at, and the one chosen.
    private func routesShown() -> Pair<[Route], Int> {
        if let p = panel as? AskPanel, !p.routes.isEmpty { return Pair(p.routes, 0) }
        guard let d = stack.last(where: { $0 is DirectionsPanel }) as? DirectionsPanel, panel === d || panel is StepsPanel || panel is EmissionsPanel else { return Pair([], 0) }
        return Pair(d.shown, d.chosen)
    }

    private func showRoutes(_ routes: [Route], _ chosen: Int) {
        map.setRoutes(routes, chosen)
        map.setTurn(nil, 0)
        let route = routes.indices.contains(chosen) ? routes[chosen] : nil
        map.setEnds(route?.ends() ?? [])
    }

    private struct PinsShown: Equatable {
        let own: [Pin]
        let quiet: Bool
        let saved: [SavedPlace]
    }

    private func showPins(_ own: [Pin], _ saved: [SavedPlace]) {
        if guidance.value != nil { return }
        let kept = quiet(panel) ? [] : saved.filter { s in !own.contains { Geodesy.quick($0.position, s.position) < 12 } }.map { Pin(id: "s:\($0.id)", position: $0.position, kind: $0.kind, look: look($0), label: $0.name) }
        map.setPins(kept + own)
    }

    private func openPin(_ id: String) {
        if guidance.value != nil { return }
        if id.hasPrefix("s:") {
            if let s = graph.saved.items.value.first(where: { "s:\($0.id)" == id }) { openSaved(s) }
        } else if id.hasPrefix("a:") {
            if let p = panel as? AskPanel, let i = Int(id.dropFirst(2)), let found = p.places[safe: i] { openFound(found) }
        } else if id.hasPrefix("y:") {
            if let p = panel as? YearPanel, let i = Int(id.dropFirst(2)), let h = p.story?.haunts[safe: i] { openHaunt(h) }
        } else if id.hasPrefix("r:") {
            if let r = stack.last(where: { $0 is ResultsPanel }) as? ResultsPanel, let found = r.result?.places.first(where: { self.id($0) == id }) { openFound(found, r.purpose) }
        }
    }

    func locate() {
        switch graph.location.permission.value {
        case .None: break
        default:
            if fix.value == nil { message = string(graph.location.enabled ? .waiting_position : .location_off) }
            map.follow(map.following == .Position ? .Heading : .Position)
        }
    }

    // ----- Moving between panels -----

    func push(_ next: Panel) {
        deeper = true
        stack.append(next)
        card.settle(next.detent)
    }

    func replace(_ next: Panel) {
        deeper = true
        stack[stack.count - 1] = next
        card.settle(next.detent)
    }

    @discardableResult
    func back() -> Bool {
        if stack.count <= 1 { return false }
        deeper = false
        asking?.cancel()
        stack.removeLast()
        card.settle(panel.detent)
        return true
    }

    func home() {
        deeper = false
        asking?.cancel()
        stack.removeSubrange(1...)
        card.settle(.Half)
    }

    func openSettings() { push(SettingsPanel()) }

    func openUsage() {
        let p = UsagePanel()
        push(p)
        // Through a site, the counts are the site's own.
        guard let site = graph.site else { return }
        p.taken = .Busy
        Task {
            do {
                p.taken = .Ready(try await site.taken())
            } catch let e as ServiceException {
                p.taken = .Failed(e.failure)
            } catch {
            }
        }
    }

    func openKeys() {
        if let own = graph.ownKeys { push(KeysPanel(own.all())) }
    }

    /// Keeps the keys as they were typed, and starts the app again: its services are made with them.
    func keepKeys(_ p: KeysPanel) {
        guard let own = graph.ownKeys else { return }
        if !own.keep(p.typed) {
            message = string(.keys_not_kept)
            return
        }
        restart()
    }

    func openSavedList() { push(SavedPanel()) }

    func openMaps() {
        if panel is MapPanel { back() } else { push(MapPanel()) }
    }

    func setAvoid(_ avoid: Set<Avoid>) { graph.settings.change { $0.copy { $0.avoid = avoid } } }

    func openSources(_ p: PlacePanel) { push(SourcesPanel(p)) }

    // ----- Home -----

    /// Near what the person sees, or near them when the map still shows where they are.
    private func reference() -> LatLon? {
        let here = fix.value?.position
        guard let shown = map.center else { return here }
        guard let here else { return map.zoom > 7 ? shown : nil }
        return Geodesy.quick(here, shown) > 3_000 && map.zoom > 9 ? shown : here
    }

    @ObservationIgnored private var boardAt: Pair<LatLon, Int>?
    @ObservationIgnored private var timesAt: Pair<LatLon, Int>?

    /// The shared vehicles of the transit view, the area they were asked for, and where the home card asked last.
    var mapRentals: [Rental] = []
    @ObservationIgnored var rentalsIn: Pair<Bounds, Int>?
    @ObservationIgnored var rentalsAt: Pair<LatLon, Int>?

    private func refreshHome(_ home: HomePanel) {
        guard let here = fix.value?.position else { return }
        let now = currentTimeMillis()
        // Once a minute at most, and only while the board can be seen.
        if card.target != .Peek, boardAt.map({ now - $0.second > 60_000 || Geodesy.quick($0.first, here) > 200 }) ?? true {
            boardAt = Pair(here, now)
            let transit = graph.transit
            Task {
                if home.board == nil { home.board = .Busy }
                guard let answer = try? await attempt(12_000, { try await transit.departures(here, 450, 40) }) else { return }
                switch answer {
                case .success(let list):
                    home.board = .Ready(nearest(list, here))
                    home.asked = currentTimeMillis()
                case .failure(let e):
                    if (home.board?.value ?? nil) == nil { home.board = .Failed(e.failure) }
                }
            }
        }
        if card.target != .Peek { refreshRentals(home, here) }
        if card.target != .Peek, timesAt.map({ now - $0.second > 5 * 60_000 || Geodesy.quick($0.first, here) > 400 }) ?? true {
            timesAt = Pair(here, now)
            let order = Role.allCases
            for place in saved.value.sorted(by: { order.firstIndex(of: $0.role)! < order.firstIndex(of: $1.role)! }).prefix(6) { timeTo(home, place, here) }
        }
    }

    private func timeTo(_ home: HomePanel, _ place: SavedPlace, _ here: LatLon) {
        if Geodesy.quick(place.position, here) < 60 {
            home.times[place.id] = 0.0
            return
        }
        let mode = settings.value.mode == .Transit ? TravelMode.Drive : settings.value.mode
        let asked = request([here, place.position], mode).copy { $0.alternatives = false }
        let routes = graph.routes
        Task {
            if let route = (try? await attempt(10_000, { try await routes.routes(asked) }))?.value?.first { home.times[place.id] = route.durationS }
        }
    }

    /// The nearest stop that has departures, its lines with their next times.
    private func nearest(_ list: [Departure], _ here: LatLon) -> Board? { Boards.near(list, here) { self.lines($0) } }

    func lines(_ list: [Departure]) -> [LineBoard] {
        if let kept = linesOf, kept.first == list { return kept.second }
        let lines = Boards.lines(list)
        linesOf = Pair(list, lines)
        return lines
    }

    /// The last board put in order: the screen asks for it each time it is drawn.
    @ObservationIgnored private var linesOf: Pair<[Departure], [LineBoard]>?

    /// The year being told, page after page, over everything else.
    var telling: YearStory?

    // ----- Search -----

    func openSearch(_ purpose: Purpose = .Find) { push(SearchPanel(purpose)) }

    func type(_ p: SearchPanel, _ text: String) {
        p.text = text
        p.failure = nil
        asking?.cancel()
        let query = text.trimmed
        if query.count < 2 || LatLon.parse(query) != nil {
            p.suggestions = []
            p.busy = false
            return
        }
        p.busy = true
        asking = Task {
            guard (try? await delay(190)) != nil else { return }
            let near = reference()
            guard let answer = try? await attempt(6_000, { try await self.graph.places.suggest(query, near) }) else { return }
            switch answer {
            case .success(let list):
                p.suggestions = list
            case .failure(let e):
                p.failure = e.failure
                p.suggestions = []
            }
            p.busy = false
        }
    }

    /// Categories whose name starts like the text.
    func categoriesLike(_ text: String) -> [Category] {
        let t = text.folded()
        if t.count < 2 { return [] }
        return Array(Category.allCases.filter { c in string(c.label).folded().split(separator: " ").contains { $0.hasPrefix(t) } }.prefix(2))
    }

    func submit(_ text: String, _ purpose: Purpose) {
        let query = text.trimmed
        if query.isEmpty { return }
        if let at = LatLon.parse(query) { return dropPin(at, nil, purpose) }
        if let link = Links.find(query) { return openLink(link) }
        if purpose == .Find { graph.recents.add(Recent(text: query)) }
        find(.Text(query), purpose)
    }

    func openCategory(_ category: Category, _ purpose: Purpose = .Find) { find(.Of(category), purpose) }

    private func find(_ query: ResultsPanel.Query, _ purpose: Purpose) {
        let results = ResultsPanel(query, purpose)
        if panel is SearchPanel { replace(results) } else { push(results) }
        ask(results, fit: true)
    }

    func searchHere(_ p: ResultsPanel) { ask(p, fit: false) }

    private func ask(_ p: ResultsPanel, fit: Bool) {
        asking?.cancel()
        p.moved = false
        p.result = nil
        let here = fit ? reference() : map.center
        asking = Task {
            let answers: AsyncStream<SearchResult>
            switch p.query {
            case .Text(let text):
                answers = graph.places.search(text, here)
            case .Of(let category):
                guard let center = here else {
                    p.result = SearchResult(places: [], replies: [:], waiting: false)
                    return
                }
                // What fits on the screen, between a short walk and a short drive.
                let radius = fit ? 2_500.0 : (40_000_000 / pow(2.0, map.zoom) * cos(center.lat * .pi / 180) / 1.6).clamped(400.0, 20_000.0)
                answers = graph.places.category(category, string(category.label), center, radius)
            }
            var framed = !fit
            for await result in answers {
                p.result = result
                if !framed && !result.places.isEmpty {
                    framed = true
                    frame(result.places, here)
                }
                // One answer, and everyone has spoken: straight to it.
                if !result.waiting && result.places.count == 1 && panel === p, case .Text = p.query {
                    stack.removeLast()
                    openFound(result.places[0], p.purpose)
                }
            }
        }
    }

    /// The first results and the person, when they are not worlds apart.
    private func frame(_ places: [Found], _ here: LatLon?) {
        let first = places.prefix(8).map(\.best.position)
        let near = first.filter { Geodesy.quick($0, first[0]) < 25_000 }
        let me = here.flatMap { h in near.map { Geodesy.quick($0, h) }.min()! < 4_000 ? h : nil }
        map.fit(near + [me].compactMap { $0 }, maxZoom: 16.0)
    }

    func visible(_ p: ResultsPanel) -> [Found] {
        let all = p.result?.places ?? []
        if !p.openNow { return all }
        let now = ZonedDateTime.now()
        return all.filter { $0.best.hours?.status(now).isOpen == true }
    }

    func choose(_ s: Suggestion, _ purpose: Purpose) {
        switch s {
        case .OfPlace(let found): openFound(found, purpose)
        case .OfCategory(let category): openCategory(category, purpose)
        case .OfText: submit(s.title, purpose)
        }
    }

    // ----- Places -----

    func openRecent(_ r: Recent, _ purpose: Purpose) {
        guard let at = r.position else { return submit(r.text, purpose) }
        openFound(Found(best: Place(name: r.text, position: at, kind: r.kind ?? .Place, service: nil, fullAddress: r.where), by: [:]), purpose)
    }

    func openSaved(_ s: SavedPlace) { openFound(Found(best: Place(name: s.name, position: s.position, kind: s.kind, service: nil, fullAddress: s.where), by: [:]), .Find) }

    private func openFeature(_ f: MapFeature) {
        if guidance.value != nil { return }
        if let m = panel as? MeasurePanel { return measureTo(m, f.position) }
        let found = Found(best: Place(name: f.name, position: f.position, kind: f.kind, service: nil), by: [:])
        if let d = panel as? DirectionsPanel, let i = d.stops.firstIndex(where: { $0 == nil }) { return setStop(d, i, RouteStop(name: f.name, position: f.position, kind: f.kind)) }
        let replacing = panel is PlacePanel || panel is IncidentPanel || panel is StopPanel
        // A station of shared bikes shows what it holds.
        if f.station { return openStation(found, move: false, nameless: f.nameless, replacing: replacing) }
        if replacing { stack.removeLast() }
        openFound(found, .Find, move: false, nameless: f.nameless)
    }

    func openFound(_ found: Found, _ purpose: Purpose = .Find, move: Bool = true, nameless: Bool = false) {
        let place = found.best
        switch purpose {
        case .Keep(let role):
            graph.saved.save(SavedPlace(name: string(role == .Home ? .home : .work), position: place.position, kind: place.kind, role: role, where: place.where ?? place.name))
            timesAt = nil
            return home()
        case .Stop(let d, let index):
            while panel !== d && stack.count > 1 { stack.removeLast() }
            return setStop(d, index, RouteStop(name: place.name, position: place.entrance ?? place.position, kind: place.kind))
        case .Find:
            break
        }
        graph.recents.add(Recent(text: place.name, position: place.position, kind: place.kind, where: place.where))
        if place.kind.isTransit { return openStop(place.name, place.position, nil, place.kind, move: move) }
        if Rentals.isStation(place.category) { return openStation(found, move: move, nameless: nameless) }
        showPlace(found, move: move, nameless: nameless)
    }

    func showPlace(_ found: Found, move: Bool, nameless: Bool) {
        let place = found.best
        let p = PlacePanel(found, nameless: nameless)
        if panel is SearchPanel { replace(p) } else { push(p) }
        if move { map.goTo(place.position, place.kind == .Area ? 12.5 : nil) }
        learn(p)
    }

    func dropPin(_ at: LatLon, _ name: String?, _ purpose: Purpose = .Find) {
        let title = name ?? string(.dropped_pin)
        let found = Found(best: Place(name: title, position: at, kind: name == nil ? .Address : .Place, service: nil), by: [:])
        if purpose != .Find { return openFound(found, purpose) }
        if let p = panel as? PlacePanel, p.pinned { stack.removeLast() }
        let p = PlacePanel(found, pinned: name == nil)
        if panel is SearchPanel { replace(p) } else { push(p) }
        map.goTo(at)
        learn(p)
    }

    /// Asks everything there is to know about a place.
    private func learn(_ p: PlacePanel) {
        let place = p.found.best
        let places = graph.places
        Task {
            if p.pinned || place.kind.isAddress {
                for await info in graph.points.at(place.position) { p.info = info }
            } else if let e = (try? await attempt(8_000, { try await self.graph.terrain.at(place.position) }))?.value {
                p.elevation = e
            }
        }
        Task {
            guard let here = fix.value?.position else { return }
            let chosen = settings.value.mode
            let mode: TravelMode = Geodesy.quick(here, place.position) < 900 ? .Walk : chosen == .Transit ? .Drive : chosen
            let asked = graph.request([here, place.entrance ?? place.position], mode).copy { $0.alternatives = false }
            if let route = (try? await attempt(10_000, { try await self.graph.routes.routes(asked) }))?.value?.first { p.eta = Pair(mode, route.durationS) }
        }
        Task {
            if place.kind.isAddress && place.kind != .Area {
                guard let answer = try? await attempt(10_000, { try await places.address(place.position) { p.heard.insert($0) } }) else { return }
                switch answer {
                case .success(let found):
                    if let found {
                        // A point is called by the address most services give it.
                        let named = p.pinned
                            ? found.best.copy { $0.name = Facts(found.by).address?.value ?? found.best.name; $0.position = place.position; $0.kind = .Address }
                            : found.best.copy { $0.name = place.name; $0.position = place.position; $0.kind = place.kind }
                        p.found = Found(best: named, by: found.by)
                    }
                case .failure(let e):
                    p.failure = e.failure
                }
                p.checking = false
            } else {
                guard let known = try? await attempt(12_000, { try await places.describe(p.found, p.nameless ? 25.0 : .greatestFiniteMagnitude) { p.heard.insert($0) } }) else { return }
                switch known {
                case .success(let found): p.found = found
                case .failure(let e): p.failure = e.failure
                }
                // A place read off the map, which nobody knows by name: its address at least.
                if p.found.by.isEmpty, let a = (try? await attempt(8_000, { try await places.address(place.position) }))?.value ?? nil {
                    p.found = Found(best: p.found.best.copy { $0.address = a.best.address; $0.fullAddress = a.best.fullAddress }, by: p.found.by)
                }
                p.checking = false
                // Asked by the name the services know: a place read off the map may carry another.
                if !p.nameless { for critic in Critic.allCases where graph.reviews.covers(critic, p.found.best.kind) { askCritic(p, critic) } }
                let found = p.found
                p.extras = (try? await attempt(10_000, { try await places.extras(found) }))?.value ?? nil
            }
        }
    }

    /// Brings what a review site thinks of a place, then what its visitors wrote.
    private func askCritic(_ p: PlacePanel, _ critic: Critic) {
        // The card was closed before anyone could read it.
        if !stack.contains(where: { $0 === p }) { return }
        p.opinions[critic] = .Busy
        p.unread[critic] = nil
        let reviews = graph.reviews
        let place = p.found.best
        Task {
            guard let answer = try? await attempt(12_000, { try await reviews.about(critic, place) }) else { return }
            switch answer {
            case .success(let opinion):
                p.opinions[critic] = .Ready(opinion)
                guard let opinion else { return }
                guard let read = try? await attempt(12_000, { try await reviews.read(opinion) }) else { return }
                switch read {
                case .success(let list): p.reviews[critic] = list
                case .failure(let e): p.unread[critic] = e.failure
                }
            case .failure(let e):
                p.opinions[critic] = .Failed(e.failure)
                p.unread[critic] = e.failure
            }
        }
    }

    /// Asks again the review sites that gave no answer.
    func askAgain(_ p: PlacePanel) { for critic in Array(p.unread.keys) { askCritic(p, critic) } }

    // ----- Where the person is -----

    func openHere() {
        if guidance.value != nil || panel is HerePanel { return }
        let p = HerePanel()
        push(p)
        map.follow(.Position)
        lookAround(p)
    }

    /// Asks what is at the person's position, again when they have moved on.
    private func lookAround(_ p: HerePanel) {
        guard let fix = fix.value else { return }
        let now = currentTimeMillis()
        let fast = (fix.speed ?? 0) > 4
        let moved = p.at.map { Geodesy.quick($0, fix.position) } ?? .greatestFiniteMagnitude
        if moved < max(20.0, (fix.accuracyM ?? 0) * 0.7) || (p.at != nil && now - p.asked < (fast ? 15_000 : 8_000)) { return }
        p.at = fix.position
        p.asked = now
        p.looking = !fast
        let at = fix.position
        let places = graph.places
        Task {
            // On the road one service tells the street; at rest all of them do.
            guard let answer = try? await attempt(10_000, { () async throws -> Found? in
                if fast { return try await places.addressBy(at, .Mapbox).map { Found.of($0) } }
                return try await places.address(at)
            }) else { return }
            switch answer {
            case .success(let found):
                if let found, p.at == at {
                    p.found = found
                    p.failure = nil
                }
            case .failure(let e):
                if p.found == nil { p.failure = e.failure }
            }
        }
        if !fast {
            Task {
                if moved > 60 { p.info = nil }
                for await info in graph.points.at(at) where p.at == at && (!info.waiting || p.info?.waiting != false) { p.info = info }
            }
        }
    }

    /// Goes to something listed around a point.
    func openAround(_ n: Nearby) {
        guard let at = n.at else { return }
        switch n.trait {
        case .Stop: openStop(n.name ?? "", at, nil, n.kind?.contains("tram") == true ? .Tram : n.kind?.contains("rail") == true ? .Rail : .Bus)
        case .Place, .Airport: openFound(Found(best: Place(name: n.name ?? "", position: at, kind: n.trait == .Airport ? .Airport : .Place, service: nil), by: [:]))
        default: map.goTo(at, 18.0)
        }
    }

    /// Remembers where the car or the bike is, or forgets it when asked again at the same place.
    func park(_ at: LatLon, _ where: String?) {
        if let before = graph.saved.items.value.first(where: { $0.role == .Parked }), Geodesy.quick(before.position, at) < 30 {
            graph.saved.remove(before.id)
            message = string(.parked_forgotten)
        } else {
            graph.saved.save(SavedPlace(name: string(.parked), position: at, kind: .Parking, role: .Parked, where: `where`))
            message = string(.parked_kept)
        }
    }

    func keepHere(_ at: LatLon, _ found: Found?) {
        if graph.saved.at(at) == nil { graph.saved.save(SavedPlace(name: found?.best.address.line ?? string(.dropped_pin), position: at, kind: .Address, where: found?.best.where)) }
        message = string(.saved)
    }

    func toggleSaved(_ p: PlacePanel) {
        let place = p.found.best
        if let saved = graph.saved.at(place.position) {
            graph.saved.remove(saved.id)
        } else {
            graph.saved.save(SavedPlace(name: place.name, position: place.position, kind: place.kind, where: place.where))
        }
    }

    // ----- Sharing -----

    func share(_ name: String, _ at: LatLon) { send("\(name)\n\(Links.write(.Google, at, name))") }

    /// A link to a page anyone can open, for a place or a way (Engine/Core/SpotLink.swift): the site this phone is linked to
    /// gives it an id, for its map; what it shows goes after its `#`. Without the person's own site, the one that asks the
    /// services in the app's place gives the id, when the build names one. Nil without either, or when it does not answer.
    private func spotLink(_ kind: String, _ spot: JSON) async -> String? {
        let a = graph.accounts.state.value.flatMap { $0.own ? $0 : nil }
        guard let server = a?.server ?? graph.doors?.site else { return nil }
        let relay = graph.relay
        guard let given = (try? await attempt(8_000, { try await relay.spot(server, a?.key) }))?.value else { return nil }
        return "\(server)/\(kind)/\(given.first)#\(SpotLink.encode(SpotLink.by(spot, given.second)))"
    }

    /// A place, as a page anyone can open; as a link to another map when that page cannot be made.
    func sharePlace(_ found: Found) {
        let p = found.best
        Task {
            let spot = SpotLink.place(p.name, p.position, p.category?.capitalizedFirst, p.where, p.phone, p.website)
            if let link = await spotLink("place", spot) { send("\(p.name)\n\(link)") } else { share(p.name, p.position) }
        }
    }

    // ----- Links -----

    func open(_ url: URL) {
        // Asked from outside, it does not pile up on what was being looked at.
        if guidance.value == nil { while stack.count > 1 { stack.removeLast() } }
        openLink(url.absoluteString)
    }

    private func openLink(_ link: String) {
        // An invitation to share through someone's relay.
        if link.hasPrefix("beyondmaps://") || link.contains("/join#") {
            let p = SharePanel()
            push(p)
            return accept(p, link)
        }
        Task {
            var text = link
            if Links.isShort(link) {
                // One request to whoever made the short link, and no further.
                guard let target = try? await attempt(8_000, { try await self.graph.http.redirect(link) }) else { return }
                if case .failure(let e) = target { return message = graph.words.failure(e.failure) }
                text = target.value.flatMap { $0 } ?? link
            }
            guard let target = Links.parse(text) else { return message = string(.link_unknown) }
            await follow(target)
        }
    }

    private func follow(_ t: LinkTarget) async {
        let at = t.position
        if t.directions {
            if let m = t.mode { graph.settings.change { $0.copy { $0.mode = m } } }
            var to: RouteStop?
            if let at { to = RouteStop(name: t.query, position: at) } else if let q = t.query { to = await find(q) }
            if let to {
                var from: RouteStop?
                if let f = t.from { from = await find(f) }
                let p = DirectionsPanel([from ?? RouteStop(name: nil, position: nil), to], settings.value.mode)
                push(p)
                compute(p)
                return await name(p)
            }
        }
        if let at {
            dropPin(at, t.query)
            // As close as the link asks.
            if let zoom = t.zoom, zoom > 12 { map.goTo(at, min(zoom, 19.0)) }
        } else if let query = t.query {
            submit(query, .Find)
        }
    }

    /// Where a text of a link is: a position, or the first place the services find for it.
    private func find(_ text: String) async -> RouteStop? {
        if let at = LatLon.parse(text) { return RouteStop(name: nil, position: at) }
        let places = graph.places
        let near = reference()
        guard let answer = try? await attempt(12_000, { () async throws -> SearchResult? in
            for await r in places.search(text, near) where !r.places.isEmpty || !r.waiting { return r }
            return nil
        }), let best = answer.value??.places.first?.best else { return nil }
        return RouteStop(name: best.name, position: best.entrance ?? best.position, kind: best.kind)
    }

    /// Gives their address to the ends that are only a position.
    private func name(_ p: DirectionsPanel) async {
        let places = graph.places
        for (i, s) in p.stops.enumerated() {
            guard let s, let at = s.position, s.name == nil else { continue }
            guard let place = (try? await attempt(8_000, { try await places.addressBy(at) }))?.value ?? nil else { continue }
            if p.stops.indices.contains(i), p.stops[i] == s { p.stops[i] = s.copy { $0.name = place.address.line ?? place.name } }
        }
    }

    // ----- Directions -----

    private func request(_ stops: [LatLon], _ mode: TravelMode, _ timing: Timing = .Now) -> RouteRequest { graph.request(stops, mode, timing) }

    func directionsTo(_ place: Place, _ mode: TravelMode? = nil) {
        let p = DirectionsPanel([RouteStop(name: nil, position: nil), RouteStop(name: place.name, position: place.entrance ?? place.position, kind: place.kind)], mode ?? settings.value.mode)
        push(p)
        compute(p)
    }

    /// Between two points of the map; the first one without a name is where the person is, when they are there.
    func directionsFrom(_ from: LatLon, _ name: String?, _ to: Place, _ mode: TravelMode) {
        let here = fix.value.map { Geodesy.quick($0.position, from) < 60 } == true
        let p = DirectionsPanel([here ? RouteStop(name: nil, position: nil) : RouteStop(name: name, position: from), RouteStop(name: to.name, position: to.position, kind: to.kind)], mode)
        push(p)
        compute(p)
        Task { await self.name(p) }
    }

    func directions() {
        let p = DirectionsPanel([RouteStop(name: nil, position: nil), nil], settings.value.mode)
        push(p)
        openSearch(.Stop(p, 1))
    }

    func setStop(_ p: DirectionsPanel, _ index: Int, _ stop: RouteStop) {
        if p.stops.indices.contains(index) { p.stops[index] = stop } else { p.stops.append(stop) }
        card.settle(.Half)
        compute(p)
    }

    func addStop(_ p: DirectionsPanel) {
        p.stops.insert(nil, at: p.stops.count - 1)
        openSearch(.Stop(p, p.stops.count - 2))
    }

    func removeStop(_ p: DirectionsPanel, _ index: Int) {
        if p.stops.count <= 2 { return }
        p.stops.remove(at: index)
        compute(p)
    }

    func swap(_ p: DirectionsPanel) {
        p.stops.reverse()
        compute(p)
    }

    func setTiming(_ p: DirectionsPanel, _ timing: Timing) {
        p.timing = timing
        compute(p)
    }

    func setAvoid(_ p: DirectionsPanel?, _ avoid: Set<Avoid>) {
        graph.settings.change { $0.copy { $0.avoid = avoid } }
        if let p { compute(p) }
    }

    func setMode(_ p: DirectionsPanel, _ mode: TravelMode) {
        p.mode = mode
        p.chosen = 0
        graph.settings.change { $0.copy { $0.mode = mode } }
        if p.routes[mode] == nil { compute(p) } else { shown(p) }
    }

    func choose(_ p: DirectionsPanel, _ index: Int) {
        p.chosen = index
        if let route = p.route {
            map.fit(route.geometry)
            enrich(p, route)
        }
        lookAhead(p)
    }

    /// The stops as positions; nil while the phone's own is unknown.
    private func positions(_ p: DirectionsPanel) async -> [LatLon]? {
        var here = p.stops.contains { $0 != nil && $0!.position == nil } ? fix.value : nil
        if here == nil && p.stops.contains(where: { $0 != nil && $0!.position == nil }) {
            // Some seconds for the first one, when there is none yet.
            for _ in 0..<40 where here == nil {
                try? await Task.sleep(nanoseconds: 200_000_000)
                if Task.isCancelled { return nil }
                here = fix.value
            }
        }
        var out: [LatLon] = []
        for s in p.stops {
            guard let s, let at = s.position ?? here?.position else { return nil }
            out.append(at)
        }
        return out
    }

    func compute(_ p: DirectionsPanel) {
        asking?.cancel()
        p.routes = [:]
        p.completed = [:]
        p.profile = nil
        p.chosen = 0
        if !p.ready { return }
        let first = p.mode
        p.routes[first] = .Busy
        let routes = graph.routes
        asking = Task { [weak self] in
            guard let self else { return }
            guard let stops = await positions(p) else {
                if !Task.isCancelled { p.routes[first] = .Failed(permission.value == .None ? .Forbidden : .NotFound) }
                return
            }
            // Every way of travelling at once, to compare them; the one looked at first.
            let apart = Geodesy.quick(stops.first!, stops.last!)
            let modes = [first] + TravelMode.allCases.filter { $0 != first && ($0 == .Drive || $0 == .Transit && stops.count == 2 || $0 == .Cycle && apart < 120_000 || $0 == .Walk && apart < 40_000) }
            // Every service at once; the list grows as they answer, the way looked at staying the one looked at.
            await withTaskGroup(of: Void.self) { group in
                for mode in modes {
                    let request = self.request(stops, mode, p.timing)
                    group.addTask { @MainActor in
                        if mode != first { p.routes[mode] = .Busy }
                        do {
                            for try await found in routes.all(request) {
                                let before = p.routes[mode]?.value
                                let looked = mode == p.mode ? before.flatMap { $0.indices.contains(p.chosen) ? $0[p.chosen] : nil } : nil
                                let list = found.map { r in p.completed[r.geometry].map { full in full.copy { $0.said = r.said; $0.quiet = r.quiet } } ?? r }
                                p.routes[mode] = .Ready(list)
                                p.asked[mode] = currentTimeMillis()
                                if mode == p.mode {
                                    if let looked { p.chosen = list.firstIndex { RouteRepository.same($0, looked) } ?? 0 }
                                    if before == nil { self.shown(p) }
                                }
                            }
                        } catch is CancellationError {
                        } catch {
                            if p.routes[mode]?.value == nil { p.routes[mode] = .Failed(error.failure) }
                        }
                    }
                }
            }
        }
    }

    private func shown(_ p: DirectionsPanel) {
        guard let route = p.route else { return }
        if panel === p { map.fit(route.geometry) }
        enrich(p, route)
        lookAhead(p)
    }

    /// Tolls and limits of a drive, hills of a ride or a walk.
    private func enrich(_ p: DirectionsPanel, _ route: Route) {
        let routes = graph.routes
        let terrain = graph.terrain
        Task {
            if route.mode == .Drive {
                guard let full = try? await routes.complete(route), full != route else { return }
                p.completed[route.geometry] = full
                if let ready = p.routes[.Drive]?.value {
                    p.routes[.Drive] = .Ready(ready.map { it in it.geometry == route.geometry ? full.copy { $0.said = it.said; $0.quiet = it.quiet } : it })
                }
            } else if route.mode != .Transit && p.profile?.first != route {
                let profile = (try? await attempt(8_000, { try await terrain.profile(route.geometry) }))?.value ?? nil
                if p.route == route { p.profile = Pair(route, profile) }
            }
        }
    }

    func openSteps(_ p: DirectionsPanel) { push(StepsPanel(p)) }

    func openEmissions(_ p: DirectionsPanel) { push(EmissionsPanel(p)) }

    func showStep(_ at: LatLon) { map.goTo(at, 17.0) }

    func showLine(_ line: [LatLon]) { map.fit(line) }

    /// Whether the trip would start where the person is: otherwise it can only be shown.
    func startsHere(_ p: DirectionsPanel) -> Bool {
        guard let first = p.stops.first, let origin = first else { return false }
        if p.timing != .Now && p.mode != .Transit { return false }
        guard let here = fix.value else { return origin.position == nil && permission.value != .None }
        guard let at = origin.position else { return true }
        return Geodesy.quick(at, here.position) < 150
    }

    func go(_ p: DirectionsPanel) {
        guard let route = p.route else { return }
        let preview = !startsHere(p)
        Task {
            guard let stops = await positions(p) else { return }
            graph.conductor.start(route, request(stops, p.mode, p.timing), p.stops.last??.name ?? string(.destination), preview)
        }
    }

    // ----- Guidance -----

    @ObservationIgnored private var guiding = false

    /// The map was moved during a trip: it stays there until asked to come back.
    var away: Bool { guiding && map.following != .Guidance }

    private func guided(_ g: Guidance?) {
        // While guiding, the screen stays on.
        UIApplication.shared.isIdleTimerDisabled = g != nil && g?.phase != .Arrived
        guard let g else {
            if guiding {
                guiding = false
                map.guide(false)
                map.follow(.None)
                showPins(pins(panel), graph.saved.items.value)
                let d = stack.last { $0 is DirectionsPanel } as? DirectionsPanel
                showRoutes(d?.shown ?? [], d?.chosen ?? 0)
                if let route = d?.route { map.fit(route.geometry) }
                if let fix = fix.value { map.position(fix.position, nil, fix.accuracyM, 0) }
            }
            return
        }
        let begins = !guiding
        guiding = true
        map.draw(g, fix.value, begins)
    }

    func recenter() { map.follow(.Guidance) }

    func overview() {
        if let g = guidance.value { map.fit(g.route.geometry) }
    }

    /// When one arrives, for whoever waits.
    func shareArrival(_ g: Guidance) {
        guard let end = g.route.geometry.last else { return }
        send(string(.share_arrival_text, graph.format.time(g.arrival), g.to) + "\n" + Links.write(.Google, end, g.to))
    }

    func endTrip() {
        let arrived = guidance.value?.phase == .Arrived
        graph.conductor.end()
        if arrived { home() }
    }

    /// The way shown, as a page anyone can open.
    func shareRoute(_ p: DirectionsPanel) {
        guard let route = p.route else { return }
        let first = p.stops.first ?? nil
        let last = p.stops.last ?? nil
        guard let start = first?.position ?? route.geometry.first, let end = last?.position ?? route.geometry.last else { return }
        let to = last?.name ?? string(.destination)
        let places = graph.places
        Task {
            // Where one sets out from, when it is where one is: its address, as the services read it.
            let from: String
            if let name = first?.name {
                from = name
            } else {
                let near = (try? await withTimeoutOrNil(4_000) { try await places.address(start) }) ?? nil
                from = near.map { $0.best.where?.before(", ") ?? $0.best.name } ?? string(.start_point)
            }
            let spot = SpotLink.route(route.mode, Pair(from, start), Pair(to, end), route.durationS, route.distanceM, route.geometry, route.summary, route.departure, route.arrival, route.legs, quiet: route.quiet)
            if let link = await spotLink("route", spot) { send("\(to)\n\(link)") } else { share(to, end) }
        }
    }

    /// Called every few seconds while the app is in front.
    func tick() {
        switch panel {
        case let p as HomePanel: refreshHome(p)
        case let p as StopPanel: if currentTimeMillis() - stopAt > 45_000 { loadStop(p) }
        case let p as RentalsPanel:
            let busy = if case .Busy = p.rentals { true } else { false }
            if !busy && currentTimeMillis() - (p.asked ?? 0) > 120_000 { loadRentals(p) }
        // What is still good is given again without a request.
        case let p as WeatherPanel: if currentTimeMillis() - p.asked > 10 * 60_000 { loadWeather(p) }
        default: break
        }
        lookAtSky()
    }

    // ----- Public transport -----

    @ObservationIgnored private var stopAt = 0

    func openStop(_ name: String, _ position: LatLon, _ stopId: String?, _ kind: Kind, move: Bool = true) {
        let p = StopPanel(name, position, stopId, kind)
        if panel is SearchPanel { replace(p) } else { push(p) }
        if move { map.goTo(position, 16.5) }
        loadStop(p)
    }

    private func loadStop(_ p: StopPanel) {
        stopAt = currentTimeMillis()
        let transit = graph.transit
        Task {
            let stopId = p.stopId, position = p.position
            guard let answer = try? await attempt(12_000, { () async throws -> [Departure] in
                if let stopId { return try await transit.departures(stopId, 60) }
                return try await transit.departures(position, 160, 60)
            }) else { return }
            switch answer {
            case .success(let list):
                _ = lines(list)
                p.departures = .Ready(list)
                p.asked = currentTimeMillis()
            case .failure(let e):
                if p.departures.value == nil { p.departures = .Failed(e.failure) }
            }
        }
    }

    func retry(_ p: StopPanel) {
        p.departures = .Busy
        loadStop(p)
    }

    func openAlerts(_ l: LineBoard) { push(AlertsPanel(l.line, l.kind, l.color, l.textColor, l.headsign, l.told)) }
    func openAlerts(_ l: Leg) { push(AlertsPanel(l.line, l.kind, l.color, l.textColor, l.headsign, l.told)) }

    func openRun(_ d: Departure) {
        let p = RunPanel(d)
        push(p)
        let transit = graph.transit
        Task {
            if let id = d.tripId {
                guard let answer = try? await attempt(12_000, { try await transit.trip(id) }) else { return }
                switch answer {
                case .success(let leg?): p.run = .Ready(leg)
                case .success(nil): p.run = .Failed(.NotFound)
                case .failure(let e): p.run = .Failed(e.failure)
                }
            } else {
                p.run = .Failed(.NotFound)
            }
            p.asked = currentTimeMillis()
        }
    }
}

extension Category {
    /// The name of a category, in the language of the app.
    var label: Texts {
        switch self {
        case .Restaurants: .cat_restaurants
        case .Cafes: .cat_cafes
        case .Bars: .cat_bars
        case .Bakeries: .cat_bakeries
        case .Groceries: .cat_groceries
        case .Pharmacies: .cat_pharmacies
        case .Fuel: .cat_fuel
        case .Charging: .cat_charging
        case .Parking: .cat_parking
        case .Atms: .cat_atms
        case .Hotels: .cat_hotels
        case .Cinemas: .cat_cinemas
        case .Museums: .cat_museums
        case .Parks: .cat_parks
        case .Hospitals: .cat_hospitals
        case .PostOffices: .cat_post
        }
    }
}
