import Combine
import MapboxCommon
import MapboxMaps
import Turf
import UIKit

/// A mark on the map that can be tapped.
struct Pin: Hashable {
    let id: String
    let position: LatLon
    let kind: Kind
    let look: Markers.Look
    let label: String?
    var chosen = false

    /// A shared vehicle's icon instead of the kind's.
    var ride: Ride? = nil
}

/// Something the map itself names, tapped.
struct MapFeature: Hashable {
    let name: String
    let position: LatLon
    let kind: Kind

    /// It has no name of its own: it is called what it is.
    var nameless = false

    /// A station of shared bikes, as the map draws it.
    var station = false
}

/// How the map is drawn.
struct Scene: Hashable {
    let base: BaseMap
    let view: MapView
    let shades: Shades
    let buildings: Bool

    var dark: Bool { shades.dark }
}

/// A recorded day drawn on the map: its ways, its places, and the moment looked at.
struct Trace: Hashable {
    let ways: [Way]
    let spots: [LatLon]
    var moment: LatLon? = nil

    /// `color`: of the line taken. `faded`: another part of the day is looked at.
    struct Way: Hashable {
        let line: [LatLon]
        let onFoot: Bool
        let known: Bool
        let color: Int?
        let faded: Bool
    }
}

enum Following { case None, Position, Heading, Guidance }

/// Room taken by what is drawn over the map, in points.
struct Insets: Hashable {
    var left: CGFloat = 0
    var top: CGFloat = 0
    var right: CGFloat = 0
    var bottom: CGFloat = 0
}

/// The map: one renderer for the maps of the four services, and over it the app's own layers, which survive a change of
/// map. Everything here runs on the main thread.
@MainActor
@Observable
final class MapController: NSObject {
    @ObservationIgnored private let styles: BaseStyles
    @ObservationIgnored private let keys: Keys
    @ObservationIgnored private let quota: Quota

    /// Where the tiles of another service are asked: at the service, or at the site that asks in the app's place.
    @ObservationIgnored private let tiles: (String) -> String
    @ObservationIgnored private weak var view: MapboxMaps.MapView?
    private var map: MapboxMap? { view?.mapboxMap }
    @ObservationIgnored private var scene: Scene?
    @ObservationIgnored private var drawn: Scene?
    @ObservationIgnored private var loading: Task<Void, Never>?

    /// The scene whose style Mapbox refused, once it was said.
    @ObservationIgnored private var refused: Scene?

    // What is shown, kept to be drawn again after a change of style.
    @ObservationIgnored private var pins: [Pin] = []
    @ObservationIgnored private var routes: [Route] = []
    @ObservationIgnored private var chosen = 0
    @ObservationIgnored private var travelled = 0.0
    @ObservationIgnored private var turnAt: ([LatLon], Double)?
    @ObservationIgnored private var ends: [Pair<LatLon, Bool>] = []
    @ObservationIgnored private var trace: Trace?
    @ObservationIgnored private var incidents: [Incident] = []
    @ObservationIgnored private var reach: Reach?
    @ObservationIgnored private var rentals: [Rental] = []
    @ObservationIgnored private var rented: String?
    @ObservationIgnored private var vehicles: [Vehicle] = []
    @ObservationIgnored private var indoor: IndoorPlan?
    @ObservationIgnored private var floor: String?
    @ObservationIgnored private var places: [Found] = []
    @ObservationIgnored private var insets = Insets()
    @ObservationIgnored private var watching: [AnyCancelable] = []

    @ObservationIgnored var onFeature: (MapFeature) -> Void = { _ in }
    @ObservationIgnored var onPin: (String) -> Void = { _ in }
    @ObservationIgnored var onRoute: (Int) -> Void = { _ in }
    @ObservationIgnored var onIncident: (Incident) -> Void = { _ in }
    @ObservationIgnored var onRental: (String) -> Void = { _ in }
    @ObservationIgnored var onVehicle: (String) -> Void = { _ in }
    @ObservationIgnored var onPlace: (Int) -> Void = { _ in }
    @ObservationIgnored var onTap: (LatLon) -> Void = { _ in }

    /// The person's own position was tapped.
    @ObservationIgnored var onSelf: () -> Void = {}
    @ObservationIgnored var onLongPress: (LatLon) -> Void = { _ in }

    /// The person moved the map by hand.
    @ObservationIgnored var onMoved: () -> Void = {}

    /// The map came to rest: what it shows, and its zoom.
    @ObservationIgnored var onSettled: (Bounds, Double) -> Void = { _, _ in }
    @ObservationIgnored var onSceneFailed: (BaseMap, Failure) -> Void = { _, _ in }

    private(set) var following = Following.None
    private(set) var bearing = 0.0
    private(set) var pitch = 0.0

    init(_ styles: BaseStyles, _ keys: Keys, _ quota: Quota, tiles: @escaping (String) -> String = { $0 }) {
        self.styles = styles
        self.keys = keys
        self.quota = quota
        self.tiles = tiles
    }

    var center: LatLon? { map.map { LatLon($0.cameraState.center.latitude, $0.cameraState.center.longitude) } }
    var zoom: Double { Double(map?.cameraState.zoom ?? 14) }

    // ----- The phone's position -----

    @ObservationIgnored private let positions = CurrentValueSubject<[Location], Never>([])
    @ObservationIgnored private let headings = CurrentValueSubject<MapboxCommon.Heading?, Never>(nil)
    @ObservationIgnored private var dot: CLLocationCoordinate2D?
    @ObservationIgnored private var guiding = false

    func position(_ at: LatLon, _ bearing: Double?, _ accuracyM: Double?, _ animateMs: Int = 900) {
        let coordinate = CLLocationCoordinate2D(latitude: at.lat, longitude: at.lon)
        dot = coordinate
        positions.send([Location(coordinate: coordinate, horizontalAccuracy: accuracyM ?? 0, bearing: bearing)])
        if let bearing { headings.send(MapboxCommon.Heading(direction: bearing, accuracy: 0)) }
    }

    func heading(_ degrees: Double) { headings.send(MapboxCommon.Heading(direction: degrees, accuracy: 0)) }

    private func dressPuck() {
        guard let location = view?.location else { return }
        let tone = shades.map.puck
        var puck = guiding
            ? Puck2DConfiguration(topImage: nil, bearingImage: Markers.arrow(tone), shadowImage: Markers.nothing, showsAccuracyRing: false)
            : Puck2DConfiguration(topImage: Markers.puck(tone), bearingImage: Markers.cone(tone), shadowImage: Markers.nothing, showsAccuracyRing: true)
        puck.accuracyRingColor = UIColor(tone, alpha: 0.15)
        puck.accuracyRingBorderColor = UIColor(tone, alpha: 0.3)
        puck.pulsing = nil
        // The stops of buses and trams are drawn over "top": on the way, nothing may cover the arrow.
        puck.slot = guiding ? nil : .top
        location.options = LocationOptions(puckType: .puck2D(puck), puckBearing: .heading, puckBearingEnabled: true)
    }

    /// Without a network the streets come from the tiles kept on the phone, which stop at zoom 14: the map looks for those
    /// of two zooms above its own while it waits. With one, four zooms above are enough to fill the screen at once.
    var alone = false {
        didSet { map?.prefetchZoomDelta = alone ? 2 : 4 }
    }

    // ----- Life -----

    func attach(_ mapView: MapboxMaps.MapView, _ start: CameraOptions) {
        view = mapView
        drawn = nil
        watching = []
        let map = mapView.mapboxMap!
        map.setCamera(to: start)
        alone = alone
        // The map of a car comes without any of these.
        mapView.ornaments.options.compass.visibility = .hidden
        mapView.ornaments.options.scaleBar.visibility = .hidden
        mapView.location.override(locationProvider: positions.eraseToSignal(), headingProvider: headings.compactMap { $0 }.eraseToSignal())
        dressPuck()
        placeCredits()

        map.onCameraChanged.observe { [weak self] changed in
            guard let self else { return }
            if abs(changed.cameraState.bearing - bearing) > 0.3 { bearing = changed.cameraState.bearing }
            if abs(changed.cameraState.pitch - pitch) > 0.3 { pitch = changed.cameraState.pitch }
        }.store(in: &watching)
        map.onMapIdle.observe { [weak self] _ in self?.settled() }.store(in: &watching)
        // A token Mapbox will not take leaves its map empty without a word: said once for what is shown.
        map.onMapLoadingError.observe { [weak self] e in
            guard let self, let shown = scene else { return }
            if e.type == .style && shown.base == .Mapbox && refused != shown && BaseStyles.refusal(e.message) {
                refused = shown
                onSceneFailed(.Mapbox, .KeyRefused)
            }
        }.store(in: &watching)
        mapView.viewport.addStatusObserver(self)
        mapView.gestures.delegate = self

        keep(map.addInteraction(TapInteraction(.layer(MapController.PINS), radius: 8) { [weak self] f, _ in
            if let id = MapController.word(f.properties, "id") { self?.onPin(id) }
            return true
        }))
        keep(map.addInteraction(TapInteraction(.layer(MapController.INCIDENTS), radius: 8) { [weak self] f, _ in
            if let self, let i = MapController.number(f.properties, "i"), let incident = incidents[safe: Int(i)] { onIncident(incident) }
            return true
        }))
        keep(map.addInteraction(TapInteraction(.layer(MapController.PLACES), radius: 6) { [weak self] f, _ in
            if let i = MapController.number(f.properties, "i"), i >= 0 { self?.onPlace(Int(i)) }
            return true
        }))
        keep(map.addInteraction(TapInteraction(.layer(MapController.VEHICLES), radius: 8) { [weak self] f, _ in
            if let trip = MapController.word(f.properties, "trip") { self?.onVehicle(trip) }
            return true
        }))
        keep(map.addInteraction(TapInteraction(.layer(MapController.RENTALS), radius: 8) { [weak self] f, _ in
            if let id = MapController.word(f.properties, "id") { self?.onRental(id) }
            return true
        }))
        keep(map.addInteraction(TapInteraction(.layer("\(MapController.ROUTE)-other"), radius: 14) { [weak self] f, _ in
            self?.onRoute(Int(MapController.number(f.properties, "route") ?? 0))
            return true
        }))
        // The names these features give themselves are missing when there is none, as for a fountain: their properties are read.
        keep(map.addInteraction(TapInteraction(.standardPoi) { [weak self] poi, context in
            guard let self else { return false }
            if onDot(context.point) {
                onSelf()
                return true
            }
            let p = poi.properties
            let sort = MapController.word(p, "maki") ?? MapController.word(p, "class")
            guard let name = MapController.word(p, "name") ?? sort.map(unnamed) else { return false }
            // Mapbox draws a station of shared bikes as a stop of transit: `transit_mode` bicycle, `transit_network` bicycle-share.
            let station = MapController.word(p, "transit_mode") == "bicycle" || MapController.isStation([MapController.word(p, "transit_network"), MapController.word(p, "maki"), MapController.word(p, "class")].compactMap { $0 }.joined(separator: " "))
            let kind = Kind.of(MapController.word(p, "class"), MapController.word(p, "maki"), MapController.word(p, "transit_mode"), MapController.word(p, "transit_stop_type"))
            onFeature(MapFeature(name: name, position: LatLon(poi.coordinate.latitude, poi.coordinate.longitude), kind: kind, nameless: MapController.word(p, "name") == nil, station: station))
            return true
        }))
        keep(map.addInteraction(TapInteraction(.standardPlaceLabels) { [weak self] label, context in
            guard let self else { return false }
            if onDot(context.point) {
                onSelf()
                return true
            }
            guard let name = MapController.word(label.properties, "name"), case .point(let at) = label.geometry else { return false }
            onFeature(MapFeature(name: name, position: LatLon(at.coordinates.latitude, at.coordinates.longitude), kind: .Area))
            return true
        }))
        keep(map.addInteraction(TapInteraction { [weak self] context in
            guard let self else { return false }
            if onDot(context.point) { onSelf() } else { tapped(LatLon(context.coordinate.latitude, context.coordinate.longitude), context.point) }
            return true
        }))
        keep(map.addInteraction(LongPressInteraction { [weak self] context in
            self?.onLongPress(LatLon(context.coordinate.latitude, context.coordinate.longitude))
            return true
        }))
        if let scene { show(scene) }
        if let (mode, zoom) = wanted { DispatchQueue.main.async { self.follow(mode, zoom) } }
        wanted = nil
        // A link opens the app before there is a map: it starts where the link leads, then again once its size is known.
        arriving = true
        aim?()
        DispatchQueue.main.async {
            self.aim?()
            self.arriving = false
        }
    }

    private func keep(_ c: Cancelable) { watching.append(AnyCancelable(c)) }

    func detach(_ mapView: MapboxMaps.MapView) {
        if view === mapView {
            view = nil
            watching = []
        }
    }

    /// A text property; nil when it is missing, empty, or null in the JSON.
    private static func word(_ p: JSONObject, _ key: String) -> String? {
        guard case .string(let text)?? = p[key] else { return nil }
        return text.clean()
    }

    private static func number(_ p: JSONObject, _ key: String) -> Double? {
        guard case .number(let n)?? = p[key] else { return nil }
        return n
    }

    /// Whether what a map says of a place is a station of shared bikes.
    private static func isStation(_ words: String) -> Bool {
        let w = words.lowercased()
        return w.contains("bicycle_rental") || w.contains("bicycle-share") || w.contains("bike_share") || w.contains("bicycle-rental") || w.contains("bike-share")
    }

    /// What a place without a name is called: what it is.
    private func unnamed(_ sort: String) -> String { sort.replacingOccurrences(of: "_", with: " ").capitalizedFirst }

    /// A touch on the dot of the person's position, with room for a finger around it.
    private func onDot(_ at: CGPoint) -> Bool {
        guard let map, let dot, !guiding else { return false }
        let p = map.point(for: dot)
        return hypot(p.x - at.x, p.y - at.y) < 24
    }

    private func settled() {
        guard let map, let view, view.bounds.width > 0 else { return }
        let box = map.coordinateBounds(for: CameraOptions(center: map.cameraState.center, zoom: map.cameraState.zoom))
        onSettled(Bounds(box.south, box.west, box.north, box.east), map.cameraState.zoom)
    }

    /// The maps of the other services have no ready-made interactions: the name under the finger is looked for.
    private func tapped(_ at: LatLon, _ screen: CGPoint) {
        guard let map, drawn?.base != .Mapbox else { return onTap(at) }
        let r: CGFloat = 14
        let box = CGRect(x: screen.x - r, y: screen.y - r, width: 2 * r, height: 2 * r)
        _ = map.queryRenderedFeatures(with: box, options: RenderedQueryOptions(layerIds: nil, filter: nil)) { [weak self] found in
            guard let self else { return }
            if let feature = (try? found.get())?.lazy.compactMap(self.named).first { onFeature(feature) } else { onTap(at) }
        }
    }

    private func named(_ f: QueriedRenderedFeature) -> MapFeature? {
        let feature = f.queriedFeature.feature
        guard case .point(let at)? = feature.geometry, let p = feature.properties else { return nil }
        guard let name = ["name:fr", "name", "_name", "_name_global"].lazy.compactMap({ MapController.word(p, $0) }).first else { return nil }
        let about = ["category", "kind", "kind_detail", "class", "poi_type", "icon"].compactMap { key -> String? in
            if case .string(let text)?? = p[key] { return text }
            return nil
        }
        let layer = (f.queriedFeature.sourceLayer ?? "").lowercased()
        let area = layer.contains("place") || layer.contains("city") || layer.contains("admin") || layer.contains("boundar")
        return MapFeature(name: name, position: LatLon(at.coordinates.latitude, at.coordinates.longitude), kind: area ? .Area : Kind.of(about), station: !area && MapController.isStation(about.joined(separator: " ")))
    }

    // ----- Styles -----

    func show(_ next: Scene) {
        scene = next
        guard let map else { return }
        let before = drawn
        if before == next && before?.shades.palette == next.shades.palette { return }
        loading?.cancel()
        if before?.shades != next.shades || before?.shades.palette != next.shades.palette {
            made.removeAll()
            dressPuck()
        }
        if next.base == .Mapbox {
            let satellite = next.view == .Satellite
            if let before, before.base == .Mapbox, (before.view == .Satellite) == satellite, before.shades == next.shades, before.shades.palette == next.shades.palette {
                // The same style with other settings: no need to load it again.
                drawn = next
                configure(next)
                clearOverlays()
                overlays(next)
                placeCredits()
                return
            }
            map.loadStyle(StandardMap.json(next)) { [weak self] error in
                guard let self, error == nil, scene == next else { return }
                drawn = next
                overlays(next)
                placeCredits()
            }
            return
        }
        loading = Task { [weak self] in
            guard let self else { return }
            do {
                let json = try await styles.json(next.base, next.view, next.dark)
                if Task.isCancelled { return }
                self.map?.loadStyle(json) { [weak self] error in
                    guard let self, error == nil, scene == next else { return }
                    drawn = next
                    overlays(next)
                    placeCredits()
                }
            } catch let e as ServiceException {
                onSceneFailed(next.base, e.failure)
            } catch {
            }
        }
    }

    private func configure(_ s: Scene) {
        guard let map else { return }
        for (name, value) in StandardMap.settings(s) {
            do {
                try map.setStyleImportConfigProperty(for: "basemap", config: name, value: value)
            } catch {
                Log.w(MapController.TAG, "basemap \(name): \(error)")
            }
        }
    }

    private var standard: Bool { drawn?.base == .Mapbox }

    private func clearOverlays() {
        guard let map else { return }
        for id in MapController.OVERLAYS where map.layerExists(withId: id) { try? map.removeLayer(withId: id) }
        for id in MapController.SOURCES where map.sourceExists(withId: id) { try? map.removeSource(withId: id) }
    }

    private func overlays(_ s: Scene) {
        guard let map else { return }
        let firstLabel = standard ? nil : map.allLayerIdentifiers.first { $0.type == .symbol }?.id
        // The slots of Standard, and "over" for what not even the name of a town may cover: without a slot, a layer is over all of it.
        func layer(_ json: String, _ slot: String) {
            let body = standard && slot != "over" ? json.replacingCharacters(in: json.range(of: "{")!, with: "{\"slot\":\"\(slot)\",") : json
            guard let value = (try? JSONSerialization.jsonObject(with: Data(body.utf8))) as? [String: Any] else { return Log.w(MapController.TAG, "layer JSON: \(body.prefix(60))") }
            let position: LayerPosition? = !standard && slot == "middle" && firstLabel != nil ? .below(firstLabel!) : nil
            do {
                try map.addLayer(with: value, layerPosition: position)
            } catch {
                Log.w(MapController.TAG, "layer: \(error) in \(json.prefix(60))")
            }
        }
        func source(_ id: String, _ json: String) {
            guard let value = (try? JSONSerialization.jsonObject(with: Data(json.utf8))) as? [String: Any] else { return }
            do {
                try map.addSource(withId: id, properties: value)
            } catch {
                Log.w(MapController.TAG, "source \(id): \(error)")
            }
        }
        func geo(_ id: String) { source(id, #"{"type":"geojson","data":{"type":"FeatureCollection","features":[]},"tolerance":0.2}"#) }

        let look = s.shades.map

        images()
        if s.view == .Transit && !keys.here.isEmpty && quota.allows(.HereTiles, 60) {
            source(MapController.NETWORK, #"{"type":"vector","tiles":["\#(tiles("\(MapController.NETWORK_TILES)&apiKey=\(keys.here)"))"],"minzoom":6,"maxzoom":15,"attribution":"© HERE"}"#)
            let color = hex(look.network)
            let NETWORK = MapController.NETWORK
            layer(#"{"id":"\#(NETWORK)-rail","type":"line","source":"\#(NETWORK)","source-layer":"transit","filter":["all",["==",["get","kind"],"train"],["!",["has","colour"]]],"layout":{"line-cap":"round","line-join":"round"},"paint":{"line-color":"\#(color)","line-width":["interpolate",["linear"],["zoom"],6,0.8,14,2.2],"line-emissive-strength":1}}"#, "middle")
            for (id, hue, wide) in [("edge", "\"\(hex(look.halo))\"", 2.4), ("line", #"["coalesce",["get","colour"],"\#(color)"]"#, 0.0)] {
                layer(#"{"id":"\#(NETWORK)-\#(id)","type":"line","source":"\#(NETWORK)","source-layer":"transit","minzoom":9,"filter":["any",["has","colour"],["in",["get","kind"],["literal",["subway","light_rail","monorail","funicular"]]]],"layout":{"line-cap":"round","line-join":"round","line-sort-key":["coalesce",["get","sort_rank"],0]},"paint":{"line-color":\#(hue),"line-emissive-strength":1,"line-width":["interpolate",["linear"],["zoom"],9,\#(1.6 + wide / 2),12,\#(3.0 + wide),15,\#(5.0 + wide),18,\#(8.0 + wide)],"line-offset":["interpolate",["linear"],["zoom"],10,0,13,["*",3.2,["coalesce",["get","logical_offset"],0]],18,["*",8,["coalesce",["get","logical_offset"],0]]]}}"#, "middle")
            }
        }
        if s.view == .Drive { traffic(s, source, layer) }

        let line = hex(look.route), casing = hex(look.routeEdge), other = hex(look.otherRoute), otherCasing = hex(look.otherEdge)
        // What a building hides of the way shows through it.
        let hidden = 0.45
        let width = { (extra: Double) in #"["interpolate",["exponential",1.4],["zoom"],4,\#(2.5 + extra * 0.5),10,\#(4.5 + extra),14,\#(7.0 + extra),18,\#(15.0 + extra)]"# }
        // In a recorded day, the part looked at stands out.
        let opacity = #"["case",["==",["get","faded"],true],0.35,1]"#
        let REACH = MapController.REACH, AREAS = MapController.AREAS, YEAR = MapController.YEAR, ROUTE = MapController.ROUTE, TURN = MapController.TURN, ENDS = MapController.ENDS
        // How far one gets: the outlines of the bands, over the picture of their areas.
        geo(REACH)
        layer(#"{"id":"\#(REACH)-edge","type":"line","source":"\#(REACH)","paint":{"line-color":"\#(hex(look.reachEdge))","line-width":["match",["get","band"],2,2.5,1.2],"line-opacity":0.9,"line-emissive-strength":1}}"#, "middle")
        drawReach()
        geo(AREAS)
        layer(#"{"id":"\#(AREAS)-fill","type":"fill","source":"\#(AREAS)","paint":{"fill-color":"\#(line)","fill-opacity":0.14,"fill-emissive-strength":1}}"#, "middle")
        layer(#"{"id":"\#(AREAS)-edge","type":"line","source":"\#(AREAS)","layout":{"line-join":"round"},"paint":{"line-color":"\#(line)","line-width":2.5,"line-emissive-strength":1}}"#, "middle")
        drawAreas()
        geo(YEAR)
        layer(#"{"id":"\#(YEAR)-glow","type":"line","source":"\#(YEAR)","layout":{"line-cap":"round","line-join":"round"},"paint":{"line-color":"\#(line)","line-width":["interpolate",["exponential",1.4],["zoom"],4,5,10,9,14,16,18,30],"line-blur":["interpolate",["linear"],["zoom"],4,4,14,12],"line-opacity":0.18,"line-emissive-strength":1}}"#, "middle")
        layer(#"{"id":"\#(YEAR)-line","type":"line","source":"\#(YEAR)","layout":{"line-cap":"round","line-join":"round"},"paint":{"line-color":"\#(line)","line-width":["interpolate",["exponential",1.4],["zoom"],4,1.6,10,2.6,14,5,18,11],"line-opacity":0.8,"line-emissive-strength":1}}"#, "middle")
        drawYear()
        geo(ROUTE)
        let round = #""layout":{"line-cap":"round","line-join":"round"}"#
        layer(#"{"id":"\#(ROUTE)-other-edge","type":"line","source":"\#(ROUTE)","filter":["==",["get","part"],"other"],\#(round),"paint":{"line-color":"\#(otherCasing)","line-width":\#(width(3.0)),"line-emissive-strength":1}}"#, "middle")
        layer(#"{"id":"\#(ROUTE)-other","type":"line","source":"\#(ROUTE)","filter":["==",["get","part"],"other"],\#(round),"paint":{"line-color":"\#(other)","line-width":\#(width(0.0)),"line-emissive-strength":1}}"#, "middle")
        layer(#"{"id":"\#(ROUTE)-edge","type":"line","source":"\#(ROUTE)","filter":["==",["get","part"],"whole"],\#(round),"paint":{"line-color":"\#(casing)","line-width":\#(width(3.5)),"line-occlusion-opacity":\#(hidden),"line-emissive-strength":1}}"#, "middle")
        layer(##"{"id":"\##(ROUTE)-line","type":"line","source":"\##(ROUTE)","filter":["==",["get","part"],"way"],\##(round),"paint":{"line-color":["match",["get","flow"],"Moderate","#ffad1f","Heavy","#f0563d","Severe","#b3132b","\##(line)"],"line-width":\##(width(0.0)),"line-occlusion-opacity":\##(hidden),"line-emissive-strength":1}}"##, "middle")
        layer(#"{"id":"\#(ROUTE)-ride-edge","type":"line","source":"\#(ROUTE)","filter":["==",["get","part"],"ride"],\#(round),"paint":{"line-color":"\#(hex(look.halo))","line-width":\#(width(3.5)),"line-opacity":\#(opacity),"line-emissive-strength":1}}"#, "middle")
        layer(#"{"id":"\#(ROUTE)-ride","type":"line","source":"\#(ROUTE)","filter":["==",["get","part"],"ride"],\#(round),"paint":{"line-color":["get","color"],"line-width":\#(width(0.0)),"line-opacity":\#(opacity),"line-emissive-strength":1}}"#, "middle")
        layer(#"{"id":"\#(ROUTE)-gap","type":"line","source":"\#(ROUTE)","filter":["==",["get","part"],"gap"],"paint":{"line-color":"\#(hex(look.gap))","line-width":2.5,"line-opacity":\#(opacity),"line-dasharray":[2,2.5],"line-emissive-strength":1}}"#, "middle")
        layer(#"{"id":"\#(ROUTE)-walk","type":"line","source":"\#(ROUTE)","filter":["==",["get","part"],"walk"],\#(round),"paint":{"line-color":["coalesce",["get","color"],"\#(line)"],"line-width":["interpolate",["linear"],["zoom"],10,3.5,18,7],"line-dasharray":[0.01,1.7],"line-opacity":\#(opacity),"line-emissive-strength":1}}"#, "middle")
        geo(TURN)
        layer(#"{"id":"\#(TURN)-edge","type":"line","source":"\#(TURN)","filter":["==",["geometry-type"],"LineString"],\#(round),"paint":{"line-color":"\#(casing)","line-width":["interpolate",["exponential",1.4],["zoom"],14,7,18,14],"line-occlusion-opacity":\#(hidden),"line-emissive-strength":1}}"#, "middle")
        layer(##"{"id":"\##(TURN)-line","type":"line","source":"\##(TURN)","filter":["==",["geometry-type"],"LineString"],\##(round),"paint":{"line-color":"#ffffff","line-width":["interpolate",["exponential",1.4],["zoom"],14,4,18,9],"line-occlusion-opacity":\##(hidden),"line-emissive-strength":1}}"##, "middle")
        layer(#"{"id":"\#(TURN)-head","type":"symbol","source":"\#(TURN)","filter":["==",["geometry-type"],"Point"],"layout":{"icon-image":"turn-head","icon-rotate":["get","bearing"],"icon-rotation-alignment":"map","icon-pitch-alignment":"map","icon-allow-overlap":true,"icon-ignore-placement":true,"icon-size":["interpolate",["exponential",1.4],["zoom"],14,0.5,18,1]},"paint":{"icon-emissive-strength":1}}"#, "middle")
        geo(ENDS)
        layer(#"{"id":"\#(ENDS)","type":"symbol","source":"\#(ENDS)","layout":{"icon-image":["get","icon"],"icon-allow-overlap":true,"icon-pitch-alignment":"map"},"paint":{"icon-emissive-strength":1}}"#, "over")
        let INCIDENTS = MapController.INCIDENTS, PINS = MapController.PINS, INDOOR = MapController.INDOOR, VEHICLES = MapController.VEHICLES, RENTALS = MapController.RENTALS, PLACES = MapController.PLACES
        // The plan inside a building, one floor at a time, from OpenStreetMap: over the buildings, which would hide it.
        geo(INDOOR)
        let inside = look.inside.map(hex)
        layer(#"{"id":"\#(INDOOR)-floor","type":"fill","source":"\#(INDOOR)","minzoom":16.5,"filter":["in",["get","part"],["literal",["Floor","Area"]]],"paint":{"fill-color":"\#(inside[0])","fill-opacity":0.94,"fill-emissive-strength":1}}"#, "top")
        layer(#"{"id":"\#(INDOOR)-corridor","type":"fill","source":"\#(INDOOR)","minzoom":16.5,"filter":["==",["get","part"],"Corridor"],"paint":{"fill-color":"\#(inside[1])","fill-emissive-strength":1}}"#, "top")
        layer(#"{"id":"\#(INDOOR)-room","type":"fill","source":"\#(INDOOR)","minzoom":16.5,"filter":["==",["get","part"],"Room"],"paint":{"fill-color":"\#(inside[2])","fill-emissive-strength":1}}"#, "top")
        layer(#"{"id":"\#(INDOOR)-edge","type":"line","source":"\#(INDOOR)","minzoom":16.5,"filter":["in",["get","part"],["literal",["Room","Corridor","Floor"]]],"paint":{"line-color":"\#(inside[3])","line-width":1,"line-emissive-strength":1}}"#, "top")
        layer(#"{"id":"\#(INDOOR)-wall","type":"line","source":"\#(INDOOR)","minzoom":16.5,"filter":["==",["get","part"],"Wall"],"paint":{"line-color":"\#(inside[4])","line-width":2,"line-emissive-strength":1}}"#, "top")
        layer(#"{"id":"\#(INDOOR)-door","type":"circle","source":"\#(INDOOR)","minzoom":17.5,"filter":["==",["get","part"],"Door"],"paint":{"circle-radius":2.5,"circle-color":"\#(inside[1])","circle-stroke-color":"\#(inside[4])","circle-stroke-width":1,"circle-emissive-strength":1}}"#, "top")
        layer(#"{"id":"\#(INDOOR)-name","type":"symbol","source":"\#(INDOOR)","minzoom":17,"filter":["has","name"],"layout":{"text-field":["get","name"],"text-size":11.5,"text-font":\#(font(s.base)),"text-max-width":7,"icon-image":["coalesce",["get","icon"],""],"text-anchor":["case",["has","icon"],"top","center"],"text-offset":["case",["has","icon"],["literal",[0,0.85]],["literal",[0,0]]],"text-optional":true,"icon-optional":false},"paint":{"icon-emissive-strength":1,"text-emissive-strength":1,"text-color":"\#(hex(look.insideText))","text-halo-color":"\#(inside[1])","text-halo-width":1.2}}"#, "top")
        // The vehicles of public transport where they are now: their line's badge, and in front of it the point of where they
        // go; without live data, where their timetable has them, a little faded.
        geo(VEHICLES)
        layer(#"{"id":"\#(VEHICLES)-nose","type":"symbol","source":"\#(VEHICLES)","minzoom":13,"filter":["get","moving"],"layout":{"icon-image":"vehicle-nose","icon-rotate":["get","bearing"],"icon-rotation-alignment":"map","icon-offset":[0,-17],"icon-allow-overlap":true,"icon-ignore-placement":true},"paint":{"icon-emissive-strength":1,"icon-opacity":["case",["get","live"],1,0.7]}}"#, "top")
        layer(#"{"id":"\#(VEHICLES)","type":"symbol","source":"\#(VEHICLES)","minzoom":13,"layout":{"icon-image":["get","icon"],"icon-allow-overlap":true,"icon-ignore-placement":true,"symbol-sort-key":["get","order"]},"paint":{"icon-emissive-strength":1,"icon-opacity":["case",["get","live"],1,0.7]}}"#, "top")
        // Shared vehicles: a disc for each spot, and how many there are beside a station's. The one looked at comes first.
        geo(RENTALS)
        layer(#"{"id":"\#(RENTALS)","type":"symbol","source":"\#(RENTALS)","minzoom":14.5,"layout":{"icon-image":["get","icon"],"icon-size":["case",["get","chosen"],1.3,1],"icon-padding":1,"symbol-sort-key":["get","order"],"text-field":["get","label"],"text-size":12.5,"text-font":\#(font(s.base)),"text-anchor":"left","text-offset":[1.05,0],"text-optional":true},"paint":{"icon-emissive-strength":1,"text-emissive-strength":1,"text-color":"\#(hex(look.label))","text-halo-color":"\#(hex(look.halo))","text-halo-width":1.6}}"#, "top")
        geo(INCIDENTS)
        layer(#"{"id":"\#(INCIDENTS)","type":"symbol","source":"\#(INCIDENTS)","minzoom":9,"layout":{"icon-image":["get","icon"],"icon-size":["interpolate",["linear"],["zoom"],9,0.6,14,1],"icon-allow-overlap":false,"icon-padding":4},"paint":{"icon-emissive-strength":1}}"#, "top")
        geo(PINS)
        // The places of HERE, TomTom and Esri that Mapbox does not know, quieter than its own: over the buildings, which would hide them,
        // and kept away from what Mapbox shows (MapPlaces.without), so that its names keep their room.
        geo(PLACES)
        layer(#"{"id":"\#(PLACES)","type":"symbol","source":"\#(PLACES)","minzoom":\#(MapPlaces.SHOWN_FROM),"layout":{"icon-image":["get","icon"],"icon-padding":2,"symbol-sort-key":["get","order"],"text-field":["get","name"],"text-size":11.5,"text-font":\#(font(s.base)),"text-anchor":"top","text-offset":[0,0.85],"text-max-width":8,"text-optional":true},"paint":{"icon-emissive-strength":1,"text-emissive-strength":1,"text-color":"\#(hex(look.quiet))","text-halo-color":"\#(hex(look.halo))","text-halo-width":1.4}}"#, "top")
        layer(#"{"id":"\#(PINS)","type":"symbol","source":"\#(PINS)","layout":{"icon-image":["get","icon"],"icon-anchor":"bottom","icon-allow-overlap":true,"icon-ignore-placement":false,"symbol-sort-key":["get","order"],"text-field":["get","label"],"text-size":13,"text-font":\#(font(s.base)),"text-anchor":"top","text-offset":[0,0.2],"text-max-width":9,"text-optional":true,"text-allow-overlap":false},"paint":{"icon-emissive-strength":1,"text-emissive-strength":1,"text-color":"\#(hex(look.label))","text-halo-color":"\#(hex(look.halo))","text-halo-width":1.6}}"#, "over")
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

    /// Only the fonts a service publishes can be used on its map.
    private func font(_ base: BaseMap) -> String {
        switch base {
        case .Here: #"["FiraGO-Regular"]"#
        case .TomTom: #"["Noto-Medium"]"#
        case .Esri: #"["Arial Regular"]"#
        case .Mapbox: #"["DIN Pro Medium","Arial Unicode MS Regular"]"#
        }
    }

    private func traffic(_ s: Scene, _ source: (String, String) -> Void, _ layer: (String, String) -> Void) {
        let colors = ["#ffad1f", "#f0563d", "#b3132b"]
        let closed = hex(s.shades.map.closed)
        let TRAFFIC = MapController.TRAFFIC
        if s.base == .Mapbox {
            source(TRAFFIC, #"{"type":"vector","url":"mapbox://mapbox.mapbox-traffic-v1"}"#)
            layer(#"{"id":"\#(TRAFFIC)-flow","type":"line","source":"\#(TRAFFIC)","source-layer":"traffic","minzoom":6,"filter":["in",["get","congestion"],["literal",["moderate","heavy","severe"]]],"layout":{"line-cap":"round","line-join":"round"},"paint":{"line-color":["match",["get","congestion"],"moderate","\#(colors[0])","heavy","\#(colors[1])","\#(colors[2])"],"line-width":["interpolate",["exponential",1.3],["zoom"],7,1.2,12,2.6,16,5.5],"line-offset":["interpolate",["linear"],["zoom"],9,0.8,16,5],"line-emissive-strength":1}}"#, "middle")
            layer(#"{"id":"\#(TRAFFIC)-closed","type":"line","source":"\#(TRAFFIC)","source-layer":"traffic","minzoom":10,"filter":["==",["get","closed"],"yes"],"paint":{"line-color":"\#(closed)","line-width":["interpolate",["linear"],["zoom"],10,1.5,16,4],"line-dasharray":[1.2,1.2],"line-emissive-strength":1}}"#, "middle")
        } else if !keys.tomtom.isEmpty && quota.allows(.TomTomTraffic, 100) {
            source(TRAFFIC, #"{"type":"vector","tiles":["\#(tiles("\(MapController.TRAFFIC_TILES)&key=\(keys.tomtom)"))"],"minzoom":6,"maxzoom":18}"#)
            layer(#"{"id":"\#(TRAFFIC)-flow","type":"line","source":"\#(TRAFFIC)","source-layer":"Traffic flow","filter":["all",["<",["get","relative_speed"],0.72],["!=",["get","road_closure"],true]],"layout":{"line-cap":"round","line-join":"round"},"paint":{"line-color":["step",["get","relative_speed"],"\#(colors[2])",0.3,"\#(colors[1])",0.52,"\#(colors[0])"],"line-width":["interpolate",["exponential",1.3],["zoom"],7,1.2,12,2.6,16,5.5],"line-offset":["interpolate",["linear"],["zoom"],9,0.8,16,5]}}"#, "middle")
            layer(#"{"id":"\#(TRAFFIC)-closed","type":"line","source":"\#(TRAFFIC)","source-layer":"Traffic flow","minzoom":10,"filter":["==",["get","road_closure"],true],"paint":{"line-color":"\#(closed)","line-width":["interpolate",["linear"],["zoom"],10,1.5,16,4],"line-dasharray":[1.2,1.2]}}"#, "middle")
        }
    }

    /// The marks already drawn, in the colors of the scene: another theme, and they are drawn again.
    @ObservationIgnored private var made: [String: UIImage] = [:]

    /// The colors the map is drawn in, or is about to be.
    private var shades: Shades { (scene ?? drawn)?.shades ?? Palettes.default.day }

    private func images() {
        guard let map else { return }
        func add(_ name: String, _ image: @autoclosure () -> UIImage) {
            let picture = made[name] ?? image()
            made[name] = picture
            try? map.addImage(picture, id: name)
        }
        add("turn-head", Markers.arrowHead())
        try? map.addImage(Markers.nose(shades.text), id: "vehicle-nose")
        add("end", Markers.disc(nil, INK, WHITE, 6))
        add("spot", Markers.disc(nil, shades.action, WHITE, 6.5))
        add("moment", Markers.disc(nil, shades.go, INK, 8, edge: INK))
        add("stop", Markers.disc(nil, WHITE, WHITE, 4.5, edge: INK))
    }

    private func need(_ name: String, _ make: () -> UIImage) -> String {
        guard let map else { return name }
        if !map.imageExists(withId: name) {
            let picture = made[name] ?? make()
            made[name] = picture
            try? map.addImage(picture, id: name)
        }
        return name
    }

    // ----- What is drawn -----

    private func data(_ id: String, _ features: [Turf.Feature]) {
        guard let map, map.sourceExists(withId: id) else { return }
        map.updateGeoJSONSource(withId: id, geoJSON: .featureCollection(FeatureCollection(features: features)))
    }

    private static func point(_ p: LatLon) -> CLLocationCoordinate2D { CLLocationCoordinate2D(latitude: p.lat, longitude: p.lon) }

    private static func feature(_ geometry: Turf.Geometry, _ properties: JSONObject = [:]) -> Turf.Feature {
        var f = Turf.Feature(geometry: geometry)
        f.properties = properties
        return f
    }

    private static func line(_ points: [LatLon]) -> Turf.Geometry { .lineString(LineString(points.map(point))) }

    func setPins(_ next: [Pin]) {
        if next == pins { return }
        pins = next
        drawPins()
    }

    private func drawPins() {
        guard map != nil else { return }
        data(MapController.PINS, pins.enumerated().map { i, p in
            let icon = need(p.ride.map { "pin-ride-\($0)-\(p.look)-\(p.chosen)" } ?? Markers.name(p.kind, p.look, p.chosen)) { Markers.balloon(p.ride.map { Icons.of($0) } ?? Markers.icon(p.kind, p.look), p.look, shades, p.chosen) }
            return MapController.feature(.point(Point(MapController.point(p.position))), [
                "id": .string(p.id),
                "icon": .string(icon),
                "label": .string(p.label ?? ""),
                // Later in the order is above: the chosen one first of all, then the first results.
                "order": .number(Double(p.chosen ? 10_000 : pins.count - i)),
            ])
        })
    }

    /// Shows routes, the one at `index` in full. `traveledM`: how much of it is behind.
    func setRoutes(_ next: [Route], _ index: Int, traveledM: Double = 0) {
        if next == routes && index == chosen && traveledM == travelled { return }
        routes = next
        chosen = index
        travelled = traveledM
        drawRoutes()
    }

    /// As on the card: what has no color of its own takes the other one of the theme.
    private var other: String { hex(shades.other) }

    private func drawRoutes() {
        var features: [Turf.Feature] = []
        func add(_ line: [LatLon], _ part: String, _ more: JSONObject = [:]) {
            if line.count >= 2 { features.append(MapController.feature(MapController.line(line), more.merging(["part": .string(part)]) { a, _ in a })) }
        }
        for (i, r) in routes.enumerated() where i != chosen && r.mode != .Transit { add(r.geometry, "other", ["route": .number(Double(i))]) }
        let route = routes[safe: chosen]
        if let route, !route.legs.isEmpty {
            for leg in route.legs {
                if leg.isWalk { add(leg.geometry, "walk") } else { add(leg.geometry, "ride", ["color": .string(leg.color.map { hex(RGB(truncatingIfNeeded: $0)) } ?? other)]) }
            }
        } else if let route {
            let (line, skipped) = remaining(route.geometry, travelled)
            if route.mode == .Walk {
                add(line, "walk")
            } else {
                add(line, "whole")
                add(line, "way")
                // Slow stretches are drawn over the line.
                for s in route.congestion {
                    if s.value <= .Low || s.to <= skipped { continue }
                    let from = max(s.from, skipped)
                    var stretch = Array(route.geometry[from..<min(s.to + 1, route.geometry.count)])
                    if from == skipped && !stretch.isEmpty { stretch[0] = line[0] }
                    add(stretch, "way", ["flow": .string(s.value.rawValue)])
                }
            }
        }
        if let t = trace {
            for w in t.ways.sortedByDescending({ $0.faded ? 1 : 0 }) {
                add(w.line, !w.known ? "gap" : w.onFoot ? "walk" : "ride", ["color": .string(w.color.map { hex(RGB(truncatingIfNeeded: $0)) } ?? other), "faded": .boolean(w.faded)])
            }
        }
        data(MapController.ROUTE, features)
    }

    /// Shows a recorded day, or takes it away.
    func setTrace(_ next: Trace?) {
        if next == trace { return }
        let lines = next?.ways != trace?.ways
        trace = next
        if lines { drawRoutes() }
        drawEnds()
    }

    /// The part of a line after `meters`, and the index of the point it starts behind.
    private func remaining(_ line: [LatLon], _ meters: Double) -> ([LatLon], Int) {
        if meters <= 0 { return (line, 0) }
        var along = 0.0
        for i in 0..<max(line.count - 1, 0) {
            let length = Geodesy.quick(line[i], line[i + 1])
            if along + length >= meters {
                let start = Geodesy.between(line[i], line[i + 1], length == 0 ? 0 : (meters - along) / length)
                return ([start] + line[(i + 1)...], i)
            }
            along += length
        }
        return ([], line.count)
    }

    @ObservationIgnored private var ways: [[LatLon]] = []

    /// Draws every way of a year at once: thin and clear, so that those taken often stand out.
    func setYear(_ next: [[LatLon]]) {
        if next.isEmpty && ways.isEmpty { return }
        ways = next
        drawYear()
    }

    private func drawYear() { data(MapController.YEAR, ways.map { MapController.feature(MapController.line($0)) }) }

    /// What is in sight: the part of the map nothing is drawn over.
    func visible() -> Bounds? {
        guard let map, let view else { return nil }
        let right = view.bounds.width - insets.right, bottom = view.bounds.height - insets.bottom
        if right - insets.left < 1 || bottom - insets.top < 1 { return nil }
        let corners = [CGPoint(x: insets.left, y: insets.top), CGPoint(x: right, y: insets.top), CGPoint(x: right, y: bottom), CGPoint(x: insets.left, y: bottom)]
        return Bounds.of(corners.map { map.coordinate(for: $0) }.map { LatLon($0.latitude, $0.longitude) })
    }

    @ObservationIgnored private var areas: [Bounds] = []

    /// Outlines the areas kept on the phone.
    func setAreas(_ next: [Bounds]) {
        if next == areas { return }
        areas = next
        drawAreas()
    }

    private func drawAreas() {
        data(MapController.AREAS, areas.map { b in
            let ring = [LatLon(b.north, b.west), LatLon(b.north, b.east), LatLon(b.south, b.east), LatLon(b.south, b.west), LatLon(b.north, b.west)].map(MapController.point)
            return MapController.feature(.polygon(Polygon([ring])))
        })
    }

    /// The white arrow over the next maneuver of a route, `atM` from its start.
    func setTurn(_ line: [LatLon]?, _ atM: Double) {
        if line == turnAt?.0 && atM == turnAt?.1 { return }
        turnAt = line.map { ($0, atM) }
        drawTurn()
    }

    private func drawTurn() {
        guard let (line, at) = turnAt else { return data(MapController.TURN, []) }
        let before = remaining(line, max(at - 28, 0)).0
        var arrow: [LatLon] = []
        var left = 28.0 + 24.0
        for i in before.indices {
            if i == 0 {
                arrow.append(before[0])
                continue
            }
            let length = Geodesy.quick(before[i - 1], before[i])
            if length >= left {
                arrow.append(Geodesy.between(before[i - 1], before[i], left / length))
                break
            }
            arrow.append(before[i])
            left -= length
        }
        if arrow.count < 2 { return data(MapController.TURN, []) }
        data(MapController.TURN, [
            MapController.feature(MapController.line(arrow)),
            MapController.feature(.point(Point(MapController.point(arrow[arrow.count - 1]))), ["bearing": .number(Geodesy.bearing(arrow[arrow.count - 2], arrow[arrow.count - 1]))]),
        ])
    }

    /// The ends of a route and the stops on it; true for the ends.
    func setEnds(_ next: [Pair<LatLon, Bool>]) {
        if next == ends { return }
        ends = next
        drawEnds()
    }

    private func drawEnds() {
        let marks: [(LatLon, String)] = trace.map { t in t.spots.map { ($0, "spot") } + (t.moment.map { [($0, "moment")] } ?? []) } ?? ends.map { ($0.first, $0.second ? "end" : "stop") }
        data(MapController.ENDS, marks.map { p, icon in MapController.feature(.point(Point(MapController.point(p))), ["icon": .string(icon)]) })
    }

    func setIncidents(_ next: [Incident]) {
        if next == incidents { return }
        incidents = next
        drawIncidents()
    }

    private func drawIncidents() {
        guard map != nil else { return }
        data(MapController.INCIDENTS, incidents.enumerated().map { i, incident in
            let icon = need("incident-\(incident.kind)") { Markers.disc(Markers.incident(incident.kind), INK, shades.go, 12) }
            return MapController.feature(.point(Point(MapController.point(incident.at))), ["icon": .string(icon), "i": .number(Double(i))])
        })
    }

    /// Shows how far one gets, or takes it away.
    func setReach(_ next: Reach?) {
        if next == reach { return }
        reach = next
        drawReach()
    }

    private func drawReach() {
        guard let map else { return }
        let REACH = MapController.REACH
        let r = reach
        data(REACH, (r?.areas ?? []).enumerated().reversed().flatMap { band, rings in
            rings.map { ring in MapController.feature(.polygon(Polygon([ring.map(MapController.point)])), ["band": .number(Double(band))]) }
        })
        let image = "\(REACH)-image"
        if map.layerExists(withId: image) { try? map.removeLayer(withId: image) }
        if map.sourceExists(withId: image) { try? map.removeSource(withId: image) }
        guard let r, !(r.stops.isEmpty && r.areas.allSatisfy(\.isEmpty)) else { return }
        let (picture, box) = ReachPainter.paint(r, shades)
        var source = ImageSource(id: image)
        source.coordinates = [[box.west, box.north], [box.east, box.north], [box.east, box.south], [box.west, box.south]]
        do {
            try map.addSource(source)
            try map.updateImageSource(withId: image, image: picture)
            let body = #"{"id":"\#(image)","type":"raster","source":"\#(image)",\#(standard ? #""slot":"middle","# : "")"paint":{"raster-opacity":\#(ReachPainter.OPACITY),"raster-fade-duration":0,"raster-emissive-strength":1}}"#
            if let value = (try? JSONSerialization.jsonObject(with: Data(body.utf8))) as? [String: Any] {
                try map.addLayer(with: value, layerPosition: .below("\(REACH)-edge"))
            }
        } catch {
            Log.w(MapController.TAG, "reach: \(error)")
        }
    }

    /// Shows stations and shared vehicles; `chosen` is larger and above the others.
    func setRentals(_ next: [Rental], _ chosen: String?) {
        if next == rentals && chosen == rented { return }
        rentals = next
        rented = chosen
        drawRentals()
    }

    private func drawRentals() {
        guard map != nil else { return }
        data(MapController.RENTALS, rentals.map { r in
            let empty = r.count == 0 || !r.open
            let icon = need("rent-\(r.ride)-\(empty)") { Markers.disc(Icons.of(r.ride), empty ? shades.absent : INK, WHITE, 10) }
            return MapController.feature(.point(Point(MapController.point(r.at))), [
                "id": .string(r.id),
                "icon": .string(icon),
                "label": .string(r.docked || r.count > 1 ? "\(r.count)" : ""),
                "chosen": .boolean(r.id == rented),
                "order": .number(r.id == rented ? 0 : r.docked ? 1 : 2),
            ])
        })
    }

    /// Shows one floor of the plan inside a building; none when `plan` is nil.
    func setIndoor(_ plan: IndoorPlan?, _ level: String?) {
        if plan == indoor && level == floor { return }
        indoor = plan
        floor = level
        drawIndoor()
    }

    private func drawIndoor() {
        guard map != nil else { return }
        let dark = drawn?.dark == true
        let shown = (indoor?.shapes ?? []).filter { s in floor.map { s.levels.contains($0) } ?? false }
        data(MapController.INDOOR, shown.map { s in
            let geometry: Turf.Geometry = switch s.kind {
            case .Door, .Place: .point(Point(MapController.point(s.at)))
            case .Wall: MapController.line(s.rings[0])
            default: .polygon(Polygon(s.rings.map { $0.map(MapController.point) }))
            }
            var properties: JSONObject = ["part": .string(s.kind.rawValue)]
            if let name = s.name { properties["name"] = .string(name) }
            if let what = s.what { properties["icon"] = .string(need("indoor-\(what)-\(dark)") { Markers.disc(Icons.of(what), shades.action, shades.onAction, 7) }) }
            return MapController.feature(geometry, properties)
        })
    }

    /// Shows the vehicles of public transport where they are now.
    func setVehicles(_ next: [Vehicle]) {
        if next.isEmpty && vehicles.isEmpty { return }
        vehicles = next
        drawVehicles()
    }

    private func drawVehicles() {
        guard map != nil else { return }
        data(MapController.VEHICLES, vehicles.map { v in
            let m = v.segment
            let name = m.line ?? "•"
            let own = m.color.map { RGB(truncatingIfNeeded: $0) & 0xFFFFFF }
            let ground = own ?? shades.action
            // Without a color of its own for the name, the one that reads on its ground: the theme knows its own.
            let ink = m.textColor.map { RGB(truncatingIfNeeded: $0) & 0xFFFFFF } ?? (own == nil ? shades.onAction : luminance(ground) > 0.55 ? INK : WHITE)
            let icon = need("vehicle-\(name)-\(ground)-\(ink)") { Markers.badge(name, ground, ink, edge: WHITE) }
            return MapController.feature(.point(Point(MapController.point(v.at))), [
                "trip": .string(m.tripId),
                "icon": .string(icon),
                "bearing": .number(v.bearing),
                "live": .boolean(m.realtime),
                "moving": .boolean(!v.stopped),
                // Trams above buses.
                "order": .number(m.kind == .Tram ? 0 : 1),
            ])
        })
    }

    /// Shows the places of HERE, TomTom and Esri that fill in Mapbox's: a quiet disc each, its name when there is room.
    func setPlaces(_ next: [Found]) {
        if next == places { return }
        places = next
        drawPlaces()
    }

    private func drawPlaces() {
        guard map != nil else { return }
        let dark = drawn?.dark == true
        data(MapController.PLACES, places.enumerated().map { i, f in
            let kind = f.best.kind
            let icon = need("place-\(kind)-\(dark)") { Markers.disc(Icons.of(kind), shades.fill, shades.tint, 7.5, edge: shades.card) }
            return MapController.feature(.point(Point(MapController.point(f.best.position))), [
                "i": .number(Double(i)),
                "icon": .string(icon),
                "name": .string(Surroundings.short(f.best.name)),
                "order": .number(Double(-MapPlaces.rank(f))),
            ])
        })
    }

    /// The places Mapbox draws itself at the moment, by name: those of the others that are the same are left out.
    func drawnPlaces() async -> [Pair<String, LatLon>] {
        guard let map, standard else { return [] }
        return await withCheckedContinuation { going in
            _ = map.queryRenderedFeatures(featureset: .standardPoi) { result in
                let found = (try? result.get()) ?? []
                going.resume(returning: found.compactMap { f in
                    MapController.word(f.properties, "name").map { Pair($0, LatLon(f.coordinate.latitude, f.coordinate.longitude)) }
                })
            }
        }
    }

    // ----- Camera -----

    /// The last place or line the app brought into view: shown again when the map is there, and when the room left for it changes.
    @ObservationIgnored private var aim: (() -> Void)?

    /// The map has just been made: it is put in place at once, not moved there from where it was left.
    @ObservationIgnored private var arriving = false

    /// Room taken over the map: the camera centers in what is left.
    func setInsets(_ next: Insets) {
        if next == insets { return }
        insets = next
        placeCredits()
        aim?()
        if let follow {
            var options = follow.options
            options.padding = padding()
            follow.options = options
        }
    }

    private func padding(_ extra: CGFloat = 0) -> UIEdgeInsets {
        let height = (view?.bounds.height).flatMap { $0 > 0 ? $0 : nil } ?? UIScreen.main.bounds.height
        // A card at its full height leaves nothing: the camera then centers as if it were at half.
        let bottom = min(insets.bottom, height * 0.55)
        return UIEdgeInsets(top: insets.top + extra, left: insets.left + extra, bottom: bottom + extra, right: insets.right + extra)
    }

    func goTo(_ at: LatLon, _ zoom: Double? = nil, keepNearby: Bool = true) {
        guard let map, let view else {
            aim = { [weak self] in self?.goTo(at, zoom, keepNearby: keepNearby) }
            wanted = nil
            return
        }
        stopFollowing()
        let target = zoom ?? max(map.cameraState.zoom, 15)
        let camera = CameraOptions(center: MapController.point(at), padding: padding(), zoom: target)
        aim = { [weak self] in self?.goTo(at, target, keepNearby: keepNearby) }
        let far = center.map { Geodesy.quick($0, at) > 30_000 } ?? true
        if arriving {
            map.setCamera(to: camera)
        } else if far || !keepNearby {
            view.camera.fly(to: camera, duration: 1.4)
        } else {
            view.camera.ease(to: camera, duration: 0.5)
        }
    }

    func fit(_ points: [LatLon], maxZoom: Double = 16.5, extra: CGFloat = 44, flat: Bool = true) {
        guard !points.isEmpty else { return }
        guard let map, let view else {
            aim = { [weak self] in self?.fit(points, maxZoom: maxZoom, extra: extra, flat: flat) }
            wanted = nil
            return
        }
        let b = Bounds.of(points)!
        if points.count == 1 || (b.north - b.south < 1e-5 && b.east - b.west < 1e-5) { return goTo(points[0]) }
        stopFollowing()
        // The corners of the box are enough, and faster than a line of thousands of points.
        aim = { [weak self] in self?.fit([LatLon(b.south, b.west), LatLon(b.north, b.east)], maxZoom: maxZoom, extra: extra, flat: flat) }
        let corners = [LatLon(b.south, b.west), LatLon(b.south, b.east), LatLon(b.north, b.west), LatLon(b.north, b.east)].map(MapController.point)
        let start = CameraOptions(padding: padding(), bearing: flat ? 0 : map.cameraState.bearing, pitch: 0)
        guard let camera = try? map.camera(for: corners, camera: start, coordinatesPadding: UIEdgeInsets(top: extra, left: extra, bottom: extra, right: extra), maxZoom: maxZoom, offset: nil) else { return }
        if arriving { map.setCamera(to: camera) } else { view.camera.ease(to: camera, duration: 0.7) }
    }

    @ObservationIgnored private var follow: FollowPuckViewportState?

    private func stopFollowing() {
        follow = nil
        if following != .None {
            following = .None
            view?.viewport.idle()
        }
    }

    /// What to follow once the map is there: a position may come before it.
    @ObservationIgnored private var wanted: (Following, Double?)?

    func follow(_ mode: Following, _ zoom: Double? = nil) {
        guard let viewport = view?.viewport else {
            wanted = (mode, zoom)
            aim = nil
            return
        }
        if mode == .None { return stopFollowing() }
        nudge = 0
        let options = FollowPuckViewportStateOptions(
            padding: padding(),
            zoom: zoom ?? (mode == .Guidance ? 16.6 : min(max(self.zoom, 15.5), 17.5)),
            bearing: mode == .Position ? .constant(0) : .heading,
            pitch: mode == .Guidance ? 52 : mode == .Heading ? 40 : 0
        )
        let state = viewport.makeFollowPuckViewportState(options: options)
        aim = nil
        follow = state
        following = mode
        viewport.transition(to: state, transition: viewport.makeDefaultViewportTransition(options: DefaultViewportTransitionOptions(maxDuration: 0.9)))
    }

    /// Closer before a maneuver, wider on a long straight.
    func guidanceZoom(_ zoom: Double) {
        guard let state = follow else { return }
        let wanted = zoom + nudge
        if following != .Guidance || abs((state.options.zoom ?? 0) - wanted) < 0.15 { return }
        var options = state.options
        options.zoom = wanted
        state.options = options
    }

    /// How much closer than it would be by itself the map was asked to follow.
    @ObservationIgnored private var nudge = 0.0

    /// Closer or farther, following or not.
    func zoomBy(_ steps: Double) {
        guard let state = follow else {
            if let map { view?.camera.ease(to: CameraOptions(zoom: map.cameraState.zoom + steps), duration: 0.26) }
            return
        }
        nudge = min(max(nudge + steps, -5), 3)
        var options = state.options
        options.zoom = min(max((options.zoom ?? zoom) + steps, 3), 20)
        state.options = options
    }

    func guide(_ on: Bool) {
        if guiding == on { return }
        guiding = on
        dressPuck()
    }

    func north() {
        stopFollowing()
        view?.camera.ease(to: CameraOptions(bearing: 0, pitch: 0), duration: 0.4)
    }

    func tilt(_ up: Bool) { view?.camera.ease(to: CameraOptions(pitch: up ? 55 : 0), duration: 0.5) }

    private func placeCredits() {
        guard let view else { return }
        let mapbox = (scene?.base ?? .Mapbox) == .Mapbox
        let left = insets.left + 14
        let bottom = min(insets.bottom, (view.bounds.height > 0 ? view.bounds.height : 4_000) * 0.6) + 6 - view.safeAreaInsets.bottom
        view.ornaments.logoView.isHidden = !mapbox
        view.ornaments.attributionButton.isHidden = !mapbox
        view.ornaments.options.logo.position = .bottomLeading
        view.ornaments.options.logo.margins = CGPoint(x: left, y: bottom)
        view.ornaments.options.attributionButton.position = .bottomLeading
        view.ornaments.options.attributionButton.margins = CGPoint(x: left + 88, y: bottom - 2)
        view.ornaments.options.attributionButton.tintColor = scene?.dark == true ? UIColor(white: 1, alpha: 0.8) : UIColor(INK, alpha: 0.6)
    }

    private static let TAG = "Map"
    private static let PINS = "beyond-pins"
    private static let ROUTE = "beyond-route"
    private static let TURN = "beyond-turn"
    private static let ENDS = "beyond-ends"
    private static let INCIDENTS = "beyond-incidents"
    private static let RENTALS = "beyond-rentals"
    private static let VEHICLES = "beyond-vehicles"
    private static let INDOOR = "beyond-indoor"
    private static let PLACES = "beyond-places"
    private static let REACH = "beyond-reach"
    private static let AREAS = "beyond-areas"
    private static let YEAR = "beyond-year"
    private static let NETWORK = "beyond-network"
    private static let TRAFFIC = "beyond-traffic"

    /// The tiles the map fetches by itself from other services, before their key: HERE's lines of public transport, TomTom's traffic.
    static let NETWORK_TILES = "https://vector.hereapi.com/v2/vectortiles/base/mc/{z}/{x}/{y}/omv?content=transit"
    static let TRAFFIC_TILES = "https://api.tomtom.com/maps/orbis/traffic/flow/vector/tile/{z}/{x}/{y}?apiVersion=2"
    private static let OVERLAYS = [
        PINS, VEHICLES, "\(VEHICLES)-nose", "\(INDOOR)-name", "\(INDOOR)-door", "\(INDOOR)-wall", "\(INDOOR)-edge", "\(INDOOR)-room", "\(INDOOR)-corridor", "\(INDOOR)-floor", PLACES, INCIDENTS, RENTALS, ENDS, "\(TURN)-head", "\(TURN)-line", "\(TURN)-edge", "\(ROUTE)-walk", "\(ROUTE)-gap", "\(ROUTE)-ride", "\(ROUTE)-ride-edge", "\(ROUTE)-line", "\(ROUTE)-edge", "\(ROUTE)-other", "\(ROUTE)-other-edge",
        "\(YEAR)-line", "\(YEAR)-glow", "\(AREAS)-edge", "\(AREAS)-fill", "\(REACH)-edge", "\(REACH)-image", "\(TRAFFIC)-closed", "\(TRAFFIC)-flow", "\(NETWORK)-line", "\(NETWORK)-edge", "\(NETWORK)-rail",
    ]
    private static let SOURCES = [PINS, VEHICLES, INDOOR, PLACES, INCIDENTS, RENTALS, ENDS, TURN, ROUTE, YEAR, AREAS, REACH, "\(REACH)-image", TRAFFIC, NETWORK]
}

extension MapController: ViewportStatusObserver {
    nonisolated func viewportStatusDidChange(from fromStatus: ViewportStatus, to toStatus: ViewportStatus, reason: ViewportStatusChangeReason) {
        MainActor.assumeIsolated {
            if toStatus == .idle && following != .None && reason == .userInteraction {
                following = .None
                onMoved()
            }
        }
    }
}

extension MapController: GestureManagerDelegate {
    nonisolated func gestureManager(_ gestureManager: GestureManager, didBegin gestureType: GestureType) {
        MainActor.assumeIsolated {
            switch gestureType {
            // The person takes over.
            case .pan:
                aim = nil
                onMoved()
            case .pinch:
                aim = nil
            default:
                break
            }
        }
    }

    nonisolated func gestureManager(_ gestureManager: GestureManager, didEnd gestureType: GestureType, willAnimate: Bool) {}
    nonisolated func gestureManager(_ gestureManager: GestureManager, didEndAnimatingFor gestureType: GestureType) {}
}
