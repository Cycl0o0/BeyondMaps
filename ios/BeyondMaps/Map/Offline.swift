import Foundation
import MapboxCommon
import MapboxCoreMaps
import MapboxMaps
import Turf

/// An area of the map the person keeps on the phone.
struct KeptArea: Filed, Hashable, Copying {
    var name: String
    var bounds: Bounds
    var id: String = UUID().uuidString.lowercased()

    /// What it weighs; 0 until all of it is there.
    var bytes: Int = 0

    /// When it was last fetched, in milliseconds.
    var at: Int = 0

    init(name: String, bounds: Bounds, id: String = UUID().uuidString.lowercased(), bytes: Int = 0, at: Int = 0) {
        self.name = name
        self.bounds = bounds
        self.id = id
        self.bytes = bytes
        self.at = at
    }

    init(json: JSON) throws {
        let b = json["bounds"]
        guard let name = json["name"].content, let id = json["id"].content, let south = b["south"].num, let west = b["west"].num, let north = b["north"].num, let east = b["east"].num else { throw IllegalArgument("not an area") }
        self.init(name: name, bounds: Bounds(south, west, north, east), id: id, bytes: json["bytes"].long ?? 0, at: json["at"].long ?? 0)
    }

    var json: JSON {
        ["name": JSON(name), "bounds": ["south": JSON(bounds.south), "west": JSON(bounds.west), "north": JSON(bounds.north), "east": JSON(bounds.east)], "id": JSON(id), "bytes": JSON(bytes), "at": JSON(at)]
    }
}

/// Whether the map of the trip under way is on the phone.
enum TripMap: Hashable {
    /// There is no trip, or its map is not kept.
    case None

    /// `share`: from 0 to 1.
    case Coming(Double)
    case Here
}

/// The map without a network: along the trip under way, and where the person asks for it.
///
/// Only Mapbox lets its tiles be kept. Of its map the streets alone are, up to the zoom that has them all: the hills and
/// the buildings in 3D weigh fifty times more. They are drawn by the style of the app, as ever, which finds them by itself.
@MainActor
final class Offline {
    private let prefs: Prefs
    private let http: Http
    private let token: String
    private let network: Network
    private let settings: () -> Settings
    private lazy var store: TileStore = {
        let s = TileStore.default
        s.setOptionForKey(TileStoreOptions.ambientCacheEvictionQuota, value: Offline.LOOSE_BYTES)
        return s
    }()
    private lazy var manager = OfflineManager()
    private let file: ListFile<KeptArea>

    init(_ dir: URL, _ prefs: Prefs, _ http: Http, _ token: String, _ network: Network, _ settings: @escaping () -> Settings) {
        self.prefs = prefs
        self.http = http
        self.token = token
        self.network = network
        self.settings = settings
        file = ListFile(dir.appendingPathComponent("areas.json"))
    }

    /// The areas kept, the latest first.
    var areas: StateFlow<[KeptArea]> { file.items }
    private let _coming = MutableStateFlow<[String: Double]>([:])

    /// How far the areas being fetched are, from 0 to 1, by their id.
    var coming: StateFlow<[String: Double]> { _coming }
    private let _trip = MutableStateFlow(TripMap.None)
    var trip: StateFlow<TripMap> { _trip }

    /// Nothing can be kept without a key of Mapbox.
    var possible: Bool { !token.isEmpty }

    // ----- The trip -----

    private var following: Task<Void, Never>?

    /// Fetches the map along a way, until all of it is there. It takes the place of the one before.
    func follow(_ route: Route) {
        following?.cancel()
        if !possible || !settings().keepTrips || route.geometry.isEmpty { return end() }
        _trip.value = .Coming(0)
        following = Task { [weak self] in
            guard let self else { return }
            // The first 1,200 km or so: past them, a new way is fetched from where one is.
            let tiles = Array(Mercator.along(route.geometry, Offline.SQUARES, Offline.SEEN_M).prefix(Offline.MOST_OF_TRIP))
            var failed = 0
            while true {
                let got: Bool
                if await ground(), case .All = await fetch(Offline.TRIP, tiles, Offline.NEAR, route.geometry.first, { self._trip.value = .Coming($0) }) { got = true } else { got = false }
                if Task.isCancelled { return }
                if got { break }
                // What did come is kept: the rest is asked for once there is a network again, a few times at most.
                failed += 1
                if network.online.value && failed >= 3 {
                    _trip.value = .None
                    return
                }
                try? await Task.sleep(for: .milliseconds(Offline.AGAIN_MS))
                while !network.online.value && !Task.isCancelled { try? await Task.sleep(for: .seconds(1)) }
                if Task.isCancelled { return }
            }
            _trip.value = .Here
        }
    }

    /// The trip is over. Its map stays, for the way back, until another trip begins.
    func end() {
        following?.cancel()
        following = nil
        _trip.value = .None
    }

    // ----- Areas -----

    private var jobs: [String: Task<Void, Never>] = [:]

    /// Whether an area can be kept: Mapbox lets a phone keep 750 packs of tiles, and those of trips need some.
    enum Fits { case Yes, TooLarge, NoRoom }

    func fits(_ bounds: Bounds) -> Fits { Offline.room(areas.value.map { tiles($0.bounds)?.count ?? 0 }, tiles(bounds)?.count) }

    /// How many tiles an area is made of: nil when that is more than may be kept at once.
    private func tiles(_ bounds: Bounds) -> [Tile]? {
        // A little inside: an area that is whole squares already must not take those beside them.
        let inner = Bounds(bounds.south + Offline.EDGE, bounds.west + Offline.EDGE, bounds.north - Offline.EDGE, bounds.east - Offline.EDGE)
        let a = Mercator.tile(LatLon(inner.north, inner.west), Offline.SQUARES)
        let b = Mercator.tile(LatLon(inner.south, inner.east), Offline.SQUARES)
        return (b.x - a.x + 1) * (b.y - a.y + 1) > Offline.MOST_OF_AREA ? nil : Mercator.over(inner, Offline.SQUARES)
    }

    /// The area that would really be kept for this one: with some of what is around it, and whole squares at its edges, as
    /// the map comes. Nil when it is too large.
    func whole(_ bounds: Bounds) -> Bounds? {
        let corner = Geodesy.boundsAround(LatLon(bounds.south, bounds.west), Offline.AROUND_M)
        let other = Geodesy.boundsAround(LatLon(bounds.north, bounds.east), Offline.AROUND_M)
        return tiles(Bounds(corner.south, corner.west, other.north, other.east)).flatMap { all in Bounds.of(all.flatMap { t in [LatLon(t.bounds.south, t.bounds.west), LatLon(t.bounds.north, t.bounds.east)] }) }
    }

    /// The area kept already that has all of this one.
    func holding(_ bounds: Bounds) -> KeptArea? {
        let center = bounds.center
        return areas.value.first { a in bounds.north <= a.bounds.north + Offline.EDGE && bounds.south >= a.bounds.south - Offline.EDGE && bounds.west >= a.bounds.west - Offline.EDGE && bounds.east <= a.bounds.east + Offline.EDGE && a.bounds.contains(center) }
    }

    /// What an area would weigh, in bytes; nil when it cannot be told.
    func weigh(_ bounds: Bounds) async -> Int? {
        guard let wanted = tiles(bounds), let options = options(wanted, Offline.NEAR, nil, stale: true) else { return nil }
        let store = store
        let asking = Asking()
        return await withTaskCancellationHandler {
            await withCheckedContinuation { (c: CheckedContinuation<Int?, Never>) in
                asking.keep(store.estimateTileRegion(forId: "weigh", loadOptions: options, progress: { _ in }) { r in
                    c.resume(returning: (try? r.get()).map { Int($0.storageSize) })
                })
            }
        } onCancel: { asking.cancel() }
    }

    func keep(_ name: String, _ bounds: Bounds) {
        if fits(bounds) != .Yes { return }
        let area = KeptArea(name: name, bounds: bounds)
        file.change { [area] + $0 }
        load(area)
    }

    /// Fetches an area, again when it was already there.
    func load(_ area: KeptArea) {
        guard let wanted = tiles(area.bounds) else { return }
        if jobs[area.id] != nil { return }
        _coming.update { $0.merging([area.id: 0]) { $1 } }
        jobs[area.id] = Task { [weak self] in
            guard let self else { return }
            defer {
                _coming.update { $0.filter { $0.key != area.id } }
                jobs[area.id] = nil
            }
            let got: Fetched? = await ground() ? await fetch(Offline.AREA + area.id, wanted, Offline.NEAR, area.bounds.center, { share in self._coming.update { $0[area.id] != nil ? $0.merging([area.id: share]) { $1 } : $0 } }) : nil
            if case .All(let bytes) = got { file.change { list in list.map { $0.id == area.id ? $0.copy { $0.bytes = bytes; $0.at = currentTimeMillis() } : $0 } } }
        }
    }

    func drop(_ area: KeptArea) {
        jobs.removeValue(forKey: area.id)?.cancel()
        file.change { list in list.filter { $0.id != area.id } }
        store.removeRegion(forId: Offline.AREA + area.id) { _ in }
    }

    private var readied = false

    /// When it costs nothing: what every map needs is fetched before a trip asks for it, with the world from afar and the
    /// country around `here`, which weigh more than the streets of a trip; and the areas again every month, since streets
    /// change.
    func ready(_ here: LatLon?) {
        if !possible || readied || !network.online.value || network.metered { return }
        if !settings().keepTrips && areas.value.isEmpty { return }
        readied = true
        Task { [weak self] in
            guard let self, await ground() else { return }
            let now = currentTimeMillis()
            if now - prefs.getLong("world", 0) > Offline.MONTH_MS, case .All = await fetch(Offline.WORLD, [Tile(0, 0, 0)], Offline.FAR, nil, { _ in }) { prefs.putLong("world", now) }
            if let here {
                let country = Mercator.tile(here, Offline.COUNTRY).description
                if prefs.getString("around", nil) != country || now - prefs.getLong("aroundAt", 0) > Offline.MONTH_MS {
                    if case .All = await fetch(Offline.AROUND, [Mercator.tile(here, Offline.SQUARES)], Offline.MIDDLE, nil, { _ in }) {
                        prefs.putString("around", country)
                        prefs.putLong("aroundAt", now)
                    }
                }
            }
            for a in areas.value where a.bytes > 0 && now - a.at > Offline.MONTH_MS { load(a) }
        }
    }

    // ----- Fetching -----

    private enum Fetched {
        case All(Int)
        case Part
    }

    private let one = Mutex()

    /// What every map needs: its style, with its letters and its icons.
    private func ground() async -> Bool {
        await one.withLock {
            let now = currentTimeMillis()
            let before = prefs.getLong("ground", 0)
            if now - before < Offline.MONTH_MS { return true }
            let learned = await learn()
            let got = learned ? await style() : false
            if got { prefs.putLong("ground", now) }
            // An older one still does.
            return got || before > 0
        }
    }

    /// Which tiles the style draws its streets from. Their names change with its versions, and all of them are needed: the
    /// map puts them together itself when there is no network, and draws nothing when one is missing.
    private func learn() async -> Bool {
        do {
            let style = try await http.json("Mapbox", Http.get("https://api.mapbox.com/styles/v1/mapbox/standard", ["access_token": token]), secret: token)
            let sets = (style["sources"]["composite"]["url"].str ?? "").dropping(prefix: "mapbox://")
            if sets.contains("streets") { prefs.putString("sets", sets) }
            return true
        } catch {
            return false
        }
    }

    private func style() async -> Bool {
        guard let options = StylePackLoadOptions(glyphsRasterizationMode: .ideographsRasterizedLocally, acceptExpired: false) else { return false }
        let manager = manager
        let asking = Asking()
        return await withTaskCancellationHandler {
            await withCheckedContinuation { (c: CheckedContinuation<Bool, Never>) in
                asking.keep(manager.loadStylePack(for: .standard, loadOptions: options) { r in
                    if case .failure(let e) = r { Log.w(Offline.TAG, "style: \(e)") }
                    c.resume(returning: (try? r.get()) != nil)
                })
            }
        } onCancel: { asking.cancel() }
    }

    private func options(_ tiles: [Tile], _ zooms: ClosedRange<Int>, _ from: LatLon?, stale: Bool) -> TileRegionLoadOptions? {
        let sets = (prefs.getString("sets", nil) ?? Offline.SETS).components(separatedBy: ",").map { "mapbox://\($0)" }
        let wanted = manager.createTilesetDescriptor(for: TilesetDescriptorOptions(styleURI: StyleURI(rawValue: Offline.NOTHING)!, zoomRange: UInt8(zooms.lowerBound)...UInt8(zooms.upperBound), tilesets: sets))
        // Well inside each square: touching the next one would fetch it too.
        let squares = tiles.map { t -> [[LocationCoordinate2D]] in
            let b = t.bounds
            let dLat = (b.north - b.south) * 0.2
            let dLon = (b.east - b.west) * 0.2
            return [[(b.north - dLat, b.west + dLon), (b.north - dLat, b.east - dLon), (b.south + dLat, b.east - dLon), (b.south + dLat, b.west + dLon), (b.north - dLat, b.west + dLon)].map { LocationCoordinate2D(latitude: $0.0, longitude: $0.1) }]
        }
        // Where to begin is not said: the regions of this map are fetched as Mapbox orders them.
        return TileRegionLoadOptions(geometry: .multiPolygon(MultiPolygon(squares)), descriptors: [wanted], acceptExpired: stale, networkRestriction: .none)
    }

    private func fetch(_ id: String, _ tiles: [Tile], _ zooms: ClosedRange<Int>, _ from: LatLon?, _ onShare: @escaping @MainActor (Double) -> Void) async -> Fetched {
        // Those already there are asked for again when they are out of date; failing that, they still do.
        for stale in [false, true] {
            guard let options = options(tiles, zooms, from, stale: stale) else { return .Part }
            if let got = await load(id, options, onShare) { return .All(Int(got.completedResourceSize)) }
            if !network.online.value { break }
        }
        return .Part
    }

    private func load(_ id: String, _ options: TileRegionLoadOptions, _ onShare: @escaping @MainActor (Double) -> Void) async -> TileRegion? {
        let store = store
        let asking = Asking()
        return await withTaskCancellationHandler {
            await withCheckedContinuation { (c: CheckedContinuation<TileRegion?, Never>) in
                asking.keep(store.loadTileRegion(forId: id, loadOptions: options, progress: { p in
                    if p.requiredResourceCount > 0 {
                        let share = Double(p.completedResourceCount) / Double(p.requiredResourceCount)
                        Task { @MainActor in onShare(share) }
                    }
                }) { r in
                    if case .failure(let e) = r, !"\(e)".contains("anceled") { Log.w(Offline.TAG, "\(id): \(e)") }
                    c.resume(returning: try? r.get())
                })
            }
        } onCancel: { asking.cancel() }
    }

    /// Whether an area of `wanted` squares can be kept beside those of `kept`; nil: more than one may be.
    nonisolated static func room(_ kept: [Int], _ wanted: Int?) -> Fits {
        guard let wanted, wanted <= MOST_OF_AREA else { return .TooLarge }
        return kept.reduce(0, +) + wanted > MOST_OF_AREAS ? .NoRoom : .Yes
    }

    private static let TAG = "Offline"
    private static let TRIP = "trip"
    private static let WORLD = "world"
    private static let AROUND = "around"
    private static let AREA = "area."

    /// A style without anything in it: the tiles are named instead.
    private static let NOTHING = "mapbox://styles/mapbox/empty-v9"
    private static let SETS = "mapbox.mapbox-bathymetry-v2,mapbox.mapbox-streets-v8-lite,mapbox.mapbox-terrain-v3,mapbox.mapbox-models-v1"

    /// Tiles come in packs, of these zooms; the streets are all there at the last of them, and drawn larger beyond.
    private static let FAR = 0...5
    private static let MIDDLE = 6...10
    private static let NEAR = 6...14

    /// The zoom of the squares the packs of `MIDDLE` are cut in: about 440 km wide in France.
    private static let COUNTRY = 6

    /// The zoom of the squares the packs of `NEAR` are cut in, about 14 km wide in France.
    nonisolated static let SQUARES = 11

    /// How far from the way one sees.
    private static let SEEN_M = 1_500.0

    /// Mapbox lets a phone keep 750 packs in all, and each square of `SQUARES` takes three of them (the streets, the
    /// ground and the models); each region of `MIDDLE` four, as the world. So many squares for a trip, so many for
    /// an area and for all of them: about 700 packs at most.
    nonisolated static let MOST_OF_TRIP = 120
    nonisolated static let MOST_OF_AREA = 60
    nonisolated static let MOST_OF_AREAS = 100

    /// What an area is kept with: a town does not end where the screen does.
    private static let AROUND_M = 5_000.0

    /// About 10 m, in degrees.
    private static let EDGE = 1e-4

    /// What is left of earlier trips, at most.
    private static let LOOSE_BYTES = 200 * 1024 * 1024
    private static let MONTH_MS = 30 * 24 * 3_600_000
    private static let AGAIN_MS = 5_000
}

/// What was asked of Mapbox's software, to be called off when the one who asked no longer waits.
private final class Asking: @unchecked Sendable {
    private let lock = NSLock()
    private var asked: (any Cancelable)?
    private var cancelled = false

    func keep(_ c: any Cancelable) {
        lock.lock()
        let now = cancelled
        if !now { asked = c }
        lock.unlock()
        if now { c.cancel() }
    }

    func cancel() {
        lock.lock()
        cancelled = true
        let c = asked
        lock.unlock()
        c?.cancel()
    }
}
