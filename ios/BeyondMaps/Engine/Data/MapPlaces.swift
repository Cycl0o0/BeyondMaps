import Foundation

/// The places of the maps of HERE, TomTom and Esri around what the map shows, the same place once, beside those of
/// Mapbox's own map. A tile of zoom 16 holds all of a service's places; what was read of one is kept a day on the phone.
final class MapPlaces {
    private let http: Http
    private let quota: Quota
    private let mapbox: String
    private let here: String
    private let tomtom: String
    private let esri: String
    private let language: () -> String

    /// Where what was read of a tile waits for the next launches; nowhere when nil.
    private let dir: URL?

    /// A maker has places to add: without one there is nothing to ask, and nothing to switch on.
    var possible: Bool { !others().isEmpty }

    private func others() -> [Service] { [here.isEmpty ? nil : Service.Here, tomtom.isEmpty ? nil : .TomTom, esri.isEmpty ? nil : .Esri].compactMap { $0 } }

    /// The places the others know around, each once, and those Mapbox's map knows.
    final class Around {
        let places: [Found]
        let mapbox: [MapboxPlace]

        init(_ places: [Found], _ mapbox: [MapboxPlace]) {
            self.places = places
            self.mapbox = mapbox
        }
    }

    private let kept = LruCache<String, [Place]>(64)
    private let known = LruCache<String, [MapboxPlace]>(24)
    private let lock = NSLock()
    private var pruned = false

    init(_ http: Http, _ quota: Quota, _ mapbox: String, _ here: String, _ tomtom: String, _ esri: String, _ language: @escaping () -> String, _ dir: URL? = nil) {
        self.http = http
        self.quota = quota
        self.mapbox = mapbox
        self.here = here
        self.tomtom = tomtom
        self.esri = esri
        self.language = language
        self.dir = dir
    }

    /// The places within `area`. Nothing when it would take more than a few tiles.
    func within(_ area: Bounds) async throws -> Around {
        guard let ids = MapPlaces.tilesOf(area) else { return Around([], []) }
        return try await withThrowingTaskGroup(of: Void.self) { scope in
            if !lock.withLock({ defer { pruned = true }; return pruned }) { scope.addTask { self.prune() } }
            // What HERE gives free each month is shared with its maps and its transit lines: this takes only from what is left over.
            let services = others().filter { $0 != .Here || quota.allows(.HereTiles, MapPlaces.HERE_KEPT) }
            // Mapbox's own places are read to leave them to its map: with no one else's to add, there is nothing to ask.
            if services.isEmpty { return Around([], []) }
            async let theirs = MapPlaces.atOnce(mapbox.isEmpty ? [] : ids) { id in try await attempt(MapPlaces.LIMIT_MS) { try await self.mapboxTile(id) }.value ?? [] }
            let found = try await MapPlaces.atOnce(services) { s in try await MapPlaces.atOnce(ids) { id in try await attempt(MapPlaces.LIMIT_MS) { try await self.tile(s, id) }.value ?? [] }.joined().filter { area.contains($0.position) } }
            let lists = Dictionary(uniqueKeysWithValues: zip(services, found))
            return Around(MapPlaces.merge(lists), try await theirs.joined().filter { area.contains($0.position) })
        }
    }

    /// What `work` gives for each of `items`, all at once, in their order.
    private static func atOnce<T, R>(_ items: [T], _ work: @escaping (T) async throws -> R) async throws -> [R] {
        try await withThrowingTaskGroup(of: (Int, R).self) { group in
            for (i, item) in items.enumerated() { group.addTask { (i, try await work(item)) } }
            var out = [R?](repeating: nil, count: items.count)
            for try await (i, r) in group { out[i] = r }
            return out.compactMap { $0 }
        }
    }

    private func tile(_ service: Service, _ id: Tile) async throws -> [Place] {
        try await stored("\(service.rawValue)-\(language())-\(id.z)-\(id.x)-\(id.y)", kept, MapPlaces.DAY_MS, MapPlaces.line, MapPlaces.place) {
            let bytes = try await fetch(service, id)
            return try parsed(service) { try MapPlaces.read(service, bytes, id, language()) }
        }
    }

    private func mapboxTile(_ id: Tile) async throws -> [MapboxPlace] {
        try await stored("Mapbox-\(language())-\(id.z)-\(id.x)-\(id.y)", known, MapPlaces.DAY_MS / 2, MapPlaces.line, MapPlaces.mapboxPlace) {
            let bytes = try await fetch(.Mapbox, id)
            return try parsed(.Mapbox) { try MapPlaces.readMapbox(bytes, id, language()) }
        }
    }

    private func parsed<T>(_ service: Service, _ read: () throws -> T) throws -> T {
        do {
            return try read()
        } catch is VectorTile.IOException {
            throw ServiceException(.BadAnswer, service.label, "not a tile")
        }
    }

    /// What was read of a tile: from memory, from the phone while it is young, else from its service, and then kept.
    private func stored<T>(_ key: String, _ memory: LruCache<String, [T]>, _ keepMs: Int, _ write: (T) -> String, _ read: (String) -> T?, _ ask: () async throws -> [T]) async throws -> [T] {
        if let it = memory[key] { return it }
        let file = dir.map { $0.appendingPathComponent("\(MapPlaces.FORMAT)-\(key).txt") }
        let old = file.flatMap { f in currentTimeMillis() - MapPlaces.lastModified(f) < keepMs ? (try? Data(contentsOf: f)).map { String(decoding: $0, as: UTF8.self).lines.compactMap(read) } : nil }
        if let old {
            memory.put(key, old)
            return old
        }
        let fresh = try await ask()
        memory.put(key, fresh)
        if let file {
            do {
                try? FileManager.default.createDirectory(at: file.deletingLastPathComponent(), withIntermediateDirectories: true)
                let part = URL(fileURLWithPath: file.path + ".part")
                try Data(fresh.map(write).joined(separator: "\n").utf8).write(to: part)
                rename(part.path, file.path)
            } catch {}
        }
        return fresh
    }

    private func fetch(_ service: Service, _ id: Tile) async throws -> Data {
        let (request, key): (Request, String)
        switch service {
        case .Mapbox:
            try quota.spend(.MapboxTiles)
            (request, key) = (Http.get("https://api.mapbox.com/v4/mapbox.mapbox-streets-v8-lite/\(id).vector.pbf", ["access_token": mapbox]), mapbox)
        case .Here:
            try quota.spend(.HereTiles)
            (request, key) = (Http.get("https://vector.hereapi.com/v2/vectortiles/base/mc/\(id)/omv", ["apikey": here]), here)
        case .TomTom:
            try quota.spend(.TomTomTiles)
            (request, key) = (Http.get("\(TomTomPlaces.BASE)/maps/orbis/display/vector/tile/\(id)", headers: ["TomTom-Api-Key": tomtom, "TomTom-Api-Version": "2"]), tomtom)
        case .Esri:
            try quota.spend(.EsriTiles)
            (request, key) = (Http.get("https://basemaps-api.arcgis.com/arcgis/rest/services/World_Places_v2/VectorTileServer/tile/\(id.z)/\(id.y)/\(id.x).pbf", ["token": esri]), esri)
        }
        return try await http.bytes(service.label, request, secret: key)
    }

    /// Tiles of other days, and of another way of writing them, go.
    private func prune() {
        guard let dir, let files = try? FileManager.default.contentsOfDirectory(at: dir, includingPropertiesForKeys: nil) else { return }
        let now = currentTimeMillis()
        for f in files where !f.lastPathComponent.hasPrefix("\(MapPlaces.FORMAT)-") || now - MapPlaces.lastModified(f) > 3 * MapPlaces.DAY_MS { try? FileManager.default.removeItem(at: f) }
    }

    private static let LIMIT_MS = 9_000
    private static let DAY_MS = 24 * 60 * 60 * 1000

    /// The way what was read of a tile is written on the phone: another, and what was kept is read again.
    private static let FORMAT = "v1"
    static let ZOOM = 16

    /// From this zoom of the map, a street's: before, they would be too many.
    static let SHOWN_FROM = 16.5

    /// More tiles than this, and the map is too far out for its places.
    private static let MAX_TILES = 6

    /// What is left of HERE's month for its maps and its transit lines.
    private static let HERE_KEPT = 9_000

    /// A cell of the grid places are looked up in: about 130 m by 95 m here.
    private static let CELL = 0.0012

    /// Two services may set one place this far apart: one at its door, one in the middle of its building.
    private static let SAME_M = 80.0

    /// How many places Mapbox's map writes where the app shows streets (StandardMap: `densityPointOfInterestLabels`).
    static let DENSITY = 4.0

    /// The places of a tile of HERE, TomTom or Esri.
    static func read(_ service: Service, _ bytes: Data, _ id: Tile, _ language: String) throws -> [Place] {
        switch service {
        case .Here: Surroundings.places(service, try VectorTile.read(bytes, ["pois"]), id, language)
        case .TomTom: Surroundings.places(service, try VectorTile.read(bytes, ["poi"]), id, language)
        case .Esri: Surroundings.places(service, try VectorTile.read(bytes, Set(Surroundings.ESRI_PLACES.map(\.key))), id, language)
        case .Mapbox: []
        }
    }

    /// All the places a tile of Mapbox knows, to be told apart from the others'.
    static func readMapbox(_ bytes: Data, _ id: Tile, _ language: String) throws -> [MapboxPlace] { Surroundings.mapboxPlaces(try VectorTile.read(bytes, ["poi_label"]), id, language) }

    /// The tiles of zoom 16 that cover `area`; nil when they are too many.
    static func tilesOf(_ area: Bounds) -> [Tile]? {
        let a = Mercator.tile(LatLon(area.north, area.west), ZOOM)
        let b = Mercator.tile(LatLon(area.south, area.east), ZOOM)
        if (b.x - a.x + 1) * (b.y - a.y + 1) > MAX_TILES { return nil }
        // No tiles, rather than a fault, for an area that runs the wrong way, across the antimeridian.
        return stride(from: a.x, through: b.x, by: 1).flatMap { x in stride(from: a.y, through: b.y, by: 1).map { y in Tile(ZOOM, x, y) } }
    }

    /// The same place once, with every service that knows it: each is joined to the nearest group of the same place that
    /// its service is not in yet. Only the places a few cells around are compared, so that thousands stay quick.
    static func merge(_ lists: [Service: [Place]]) -> [Found] {
        final class Group {
            var members: [Service: Place]

            init(_ members: [Service: Place]) { self.members = members }
        }

        var grid = [Int: [Group]]()
        var all = [Group]()
        func key(_ row: Int, _ column: Int) -> Int { (row << 32) | (column & 0xffffffff) }
        for service in Service.allCases {
            for place in lists[service] ?? [] {
                let row = floor(place.position.lat / CELL).toLong()
                let column = floor(place.position.lon / CELL).toLong()
                let near = (-1...1).flatMap { dy in (-1...1).flatMap { dx in grid[key(row + dy, column + dx)] ?? [] } }
                let home = near.filter { g in g.members[service] == nil && g.members.values.contains { Agreement.same($0, place) } }
                    .minBy { g in g.members.values.map { Geodesy.quick($0.position, place.position) }.min()! }
                // A service may list one place twice, its name written two ways: the second is dropped.
                let twice = near.contains { g in g.members[service].map { Geodesy.quick($0.position, place.position) < 30 && Agreement.similarity($0.name, place.name) >= 0.99 } == true }
                if let home {
                    home.members[service] = place
                } else if !twice {
                    let g = Group([service: place])
                    all.append(g)
                    grid[key(row, column), default: []].append(g)
                }
            }
        }
        return all.map { Found(best: Agreement.best($0.members), by: $0.members) }
    }

    /// Whether what Mapbox names `names` at `at` is `f`: a name alike under any of the names it is given, a few steps away.
    static func same(_ f: Found, _ names: [String], _ at: LatLon) -> Bool {
        (f.by.isEmpty ? [f.best] : Array(f.by.values)).contains { p in
            Geodesy.quick(at, p.position) < SAME_M && names.contains { Agreement.similarity($0, p.name) >= 0.6 }
        }
    }

    /// Whether Mapbox's Standard map means to write `p` at `zoom`, as many as `density` asks for: its filter of `poi-label`.
    static func drawable(_ p: MapboxPlace, _ zoom: Double, _ density: Double = DENSITY) -> Bool {
        let step =
            if zoom < 16 {
                -2
            } else if zoom < 18 {
                -1
            } else {
                0
            }
        let more =
            switch p.group {
            case "park_like": 4
            case "store_like": 3
            case "visitor_amenities": 2
            case "lodging": 1
            default: 2
            }
        return Double(p.rank) <= Double(step + more) + density
    }

    /// What the map shows at `zoom`. Mapbox's places first, as its Standard map writes them: the most important first, each
    /// where its name has room. Then those of the others that keep out of that room. One Mapbox knows but has no room for
    /// here is shown under Mapbox's name and where Mapbox puts it, so that nothing changes when Mapbox writes it itself;
    /// one it writes is left to it. Those that go first come first.
    static func shown(_ places: [Found], _ mapbox: [MapboxPlace], _ zoom: Double, _ density: Double = DENSITY) -> [Found] {
        guard let origin = places.first?.best.position else { return places }
        let screen = Screen(origin, zoom)
        var taken = [Box]()
        var written = Set<MapboxPlace>()
        for k in mapbox.filter({ drawable($0, zoom, density) }).sortedBy({ $0.rank }) {
            let b = screen.mapbox(k)
            if !taken.contains(where: { $0.hits(b) }) {
                taken.append(b)
                written.insert(k)
            }
        }
        var grid = [Int: [MapboxPlace]]()
        for k in mapbox { grid[cell(k.position), default: []].append(k) }
        var out = [Found]()
        for f in places.sortedByDescending(rank) {
            // In the order of `Service`, the one `merge` puts them in.
            let k = (f.by.isEmpty ? [f.best] : Service.allCases.compactMap { f.by[$0] }).lazy.compactMap { p in around(grid, p.position).first { same(f, $0.names, $0.position) } }.first
            if let k, written.contains(k) { continue }
            let g = if let k { Found(best: f.best.copy { $0.name = k.name; $0.position = k.position }, by: f.by) } else { f }
            if !taken.contains(where: { $0.hits(screen.own(g.best.name, g.best.position)) }) { out.append(g) }
        }
        return out
    }

    /// The places away from what Mapbox writes at the moment, as the map tells it: one of the same name a few steps away is
    /// the same, and one in the room of its name would take it.
    static func without(_ places: [Found], _ drawn: some Collection<Pair<String, LatLon>>, _ zoom: Double) -> [Found] {
        guard let origin = drawn.first?.second else { return places }
        let screen = Screen(origin, zoom)
        let taken = drawn.map { screen.mapbox(MapboxPlace(names: [$0.first], position: $0.second, rank: 0, size: 16, group: "")) }
        return places.filter { f in
            !drawn.contains { same(f, [$0.first], $0.second) } && !taken.contains { $0.hits(screen.own(f.best.name, f.best.position)) }
        }
    }

    private static func cell(_ at: LatLon) -> Int { (floor(at.lat / CELL).toLong() << 32) | (floor(at.lon / CELL).toLong() & 0xffffffff) }

    private static func around(_ grid: [Int: [MapboxPlace]], _ at: LatLon) -> some Sequence<MapboxPlace> {
        let row = floor(at.lat / CELL).toLong()
        let column = floor(at.lon / CELL).toLong()
        return (-1...1).lazy.flatMap { dy in (-1...1).lazy.flatMap { dx in grid[((row + dy) << 32) | ((column + dx) & 0xffffffff)] ?? [] } }
    }

    /// The room a name takes around its point, in points, y downwards.
    private final class Box {
        let x: Double
        let y: Double
        let left: Double
        let top: Double
        let right: Double
        let bottom: Double

        init(_ x: Double, _ y: Double, _ left: Double, _ top: Double, _ right: Double, _ bottom: Double) {
            self.x = x
            self.y = y
            self.left = left
            self.top = top
            self.right = right
            self.bottom = bottom
        }

        func hits(_ o: Box) -> Bool { x + left < o.x + o.right && o.x + o.left < x + right && y + top < o.y + o.bottom && o.y + o.top < y + bottom }
    }

    /// The map at `zoom` around `origin`, in points: where names are written, and the room they take.
    private final class Screen {
        private let origin: LatLon
        private let zoom: Double
        private let perPoint: Double
        private let kx: Double
        private let ky: Double

        init(_ origin: LatLon, _ zoom: Double) {
            self.origin = origin
            self.zoom = zoom
            perPoint = 40_075_016.0 * cos(origin.lat * (.pi / 180)) / (512 * pow(2.0, zoom))
            kx = 111_320.0 * cos(origin.lat * (.pi / 180)) / perPoint
            ky = 110_574.0 / perPoint
        }

        private func x(_ p: LatLon) -> Double { (p.lon - origin.lon) * kx }
        private func y(_ p: LatLon) -> Double { (origin.lat - p.lat) * ky }

        /// A name of Mapbox's Standard map (`poi-label`): its icon, and the name, 13 or 18 points, under it or, for a building, above.
        func mapbox(_ p: MapboxPlace) -> Box {
            let size = p.size < (zoom < 17 ? 5 : 13) ? 18.0 : 13.0
            let (wide, lines) = text(p.name, size, 10 * size)
            let half = max(wide, 22.0) / 2 + 4
            let tall = Double(lines) * size * 1.2
            return ABOVE.contains(p.group) ? Box(x(p.position), y(p.position), -half, -(11 + 0.6 * size + tall) - 4, half, 15.0)
                : Box(x(p.position), y(p.position), -half, -15.0, half, 11 + 0.8 * size + tall + 4)
        }

        /// One of the app's own: a disc of 15 points, the short name under it in 11.5 points, 8 ems wide at most.
        func own(_ name: String, _ at: LatLon) -> Box {
            let (wide, lines) = text(Surroundings.short(name), 11.5, 92.0)
            let half = max(wide, 15.0) / 2 + 2
            return Box(x(at), y(at), -half, -9.5, half, 7.5 + 9.8 + Double(lines) * 13.8 + 2)
        }

        /// How wide `name` is written at `size`, at most `most`, and on how many lines.
        private func text(_ name: String, _ size: Double, _ most: Double) -> (Double, Int) {
            let wide = Double(name.count) * 0.55 * size
            return (min(wide, most), ceil(wide / most).toInt().clamped(1, 3))
        }
    }

    /// The classes whose name Mapbox writes above their point.
    private static let ABOVE: Set = ["building", "general", "place_like"]

    // ----- What is kept of a tile on the phone, a place a line -----

    private static let FIELD = "\u{1F}"
    private static let NAMES = "\u{1E}"

    private static func bare(_ text: String) -> String { text.replacingOccurrences(of: FIELD, with: " ").replacingOccurrences(of: NAMES, with: " ").replacingOccurrences(of: "\n", with: " ") }

    private static func line(_ p: Place) -> String { [bare(p.name), "\(p.position.lat)", "\(p.position.lon)", p.kind.rawValue, bare(p.category ?? ""), p.service?.rawValue ?? ""].joined(separator: FIELD) }

    private static func place(_ line: String) -> Place? {
        let f = line.components(separatedBy: FIELD)
        if f.count < 6 { return nil }
        guard let lat = Double(f[1]), let lon = Double(f[2]), let kind = Kind(rawValue: f[3]) else { return nil }
        return Place(name: f[0], position: LatLon(lat, lon), kind: kind, service: Service(rawValue: f[5]), category: f[4].orNil)
    }

    private static func line(_ p: MapboxPlace) -> String { [p.names.map(bare).joined(separator: NAMES), "\(p.position.lat)", "\(p.position.lon)", "\(p.rank)", "\(p.size)", bare(p.group)].joined(separator: FIELD) }

    private static func mapboxPlace(_ line: String) -> MapboxPlace? {
        let f = line.components(separatedBy: FIELD)
        if f.count < 6 { return nil }
        let names = f[0].components(separatedBy: NAMES).filter { !$0.isEmpty }
        if names.isEmpty { return nil }
        guard let lat = Double(f[1]), let lon = Double(f[2]), let rank = Int(f[3]), let size = Int(f[4]) else { return nil }
        return MapboxPlace(names: names, position: LatLon(lat, lon), rank: rank, size: size, group: f[5])
    }

    /// Which go first when there is no room for all: those more services know, then what one goes out to.
    static func rank(_ f: Found) -> Int {
        let kind =
            switch f.best.kind {
            case .Food, .Cafe, .Bar, .Bakery, .Culture, .Cinema, .Park: 3
            case .Grocery, .Pharmacy, .Hotel, .Health: 2
            default: 0
            }
        return f.services.count * 10 + kind
    }

    /// When a file was last written, in milliseconds; 0 when there is none.
    private static func lastModified(_ file: URL) -> Int {
        guard let date = (try? FileManager.default.attributesOfItem(atPath: file.path))?[.modificationDate] as? Date else { return 0 }
        return (date.timeIntervalSince1970 * 1000).toLong()
    }

    /// The values used last, as many as it holds: the one used longest ago goes first.
    private final class LruCache<K: Hashable, V> {
        private let most: Int
        private let lock = NSLock()
        private var values: [K: V] = [:]

        /// The keys, the one used longest ago first.
        private var order: [K] = []

        init(_ most: Int) { self.most = most }

        subscript(key: K) -> V? {
            lock.withLock {
                guard let value = values[key] else { return nil }
                order.removeAll { $0 == key }
                order.append(key)
                return value
            }
        }

        func put(_ key: K, _ value: V) {
            lock.withLock {
                if values.updateValue(value, forKey: key) != nil { order.removeAll { $0 == key } }
                order.append(key)
                while order.count > most { values[order.removeFirst()] = nil }
            }
        }
    }
}
