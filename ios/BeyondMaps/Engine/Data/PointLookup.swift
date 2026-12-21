import CoreGraphics
import Foundation
import ImageIO

/// What is known of a point of the ground: how high it is, and what is at and around it.
struct PointInfo: Hashable, Copying {
    /// Meters above the sea, by the terrain model of each service.
    var heights: [Service: Double] = [:]

    /// Mapbox tells between which two contours the point is.
    var band: ClosedRange<Int>? = nil
    var around: [Nearby] = []
    var failed: [Service: Failure] = [:]

    /// Those that have answered, while others are waited for.
    var heard: Set<Service> = []
    var waiting = true

    /// The height in the middle of what the services say. Within 5 m of it, they agree.
    var height: Verdict<Double>? {
        let sorted = heights.values.sorted()
        guard let middle = sorted[safe: sorted.count / 2] ?? band.map({ Double($0.lowerBound + $0.upperBound) / 2.0 }) else { return nil }
        var agree = Set(heights.filter { abs($0.value - middle) <= 5 }.keys)
        if let band, middle >= Double(band.lowerBound - 3) && middle <= Double(band.upperBound + 3) { agree.insert(.Mapbox) }
        var differ = heights.filter { !agree.contains($0.key) }
        if let band, !agree.contains(.Mapbox) { differ[.Mapbox] = Double(band.lowerBound + band.upperBound) / 2.0 }
        return Verdict(value: middle, agree: agree, differ: differ)
    }
}

/// Asks the four services what is at and around a point: Mapbox answers from its map data (Tilequery); the vector tile
/// under the point tells for HERE, TomTom and Esri, and their terrain models give the height.
final class PointLookup {
    private let http: Http
    private let quota: Quota
    private let mapbox: String
    private let here: String
    private let tomtom: String
    private let esri: String
    private let terrain: Terrain
    private let language: () -> String

    init(_ http: Http, _ quota: Quota, _ mapbox: String, _ here: String, _ tomtom: String, _ esri: String, _ terrain: Terrain, _ language: @escaping () -> String) {
        self.http = http
        self.quota = quota
        self.mapbox = mapbox
        self.here = here
        self.tomtom = tomtom
        self.esri = esri
        self.terrain = terrain
        self.language = language
    }

    /// Points looked at lately, to about 10 m.
    private let cache = LruCache<String, PointInfo>(40)

    private func key(_ p: LatLon) -> String { String(format: "%.4f,%.4f,%@", locale: .ROOT, p.lat, p.lon, language()) }

    /// What the services have told of a point so far, changed by one answer at a time.
    private final class Told: @unchecked Sendable {
        var lists: [Service: [Nearby]] = [:]
        var info = PointInfo()
    }

    func at(_ point: LatLon) -> AsyncStream<PointInfo> {
        AsyncStream { continuation in
            let task = Task {
                defer { continuation.finish() }
                if let kept = cache[key(point)] {
                    continuation.yield(kept)
                    return
                }
                let lock = Mutex()
                let told = Told()
                func ask<T>(_ service: Service, _ get: @escaping () async throws -> T, _ put: @escaping (T) -> Void) async throws {
                    let answer = try await attempt(PointLookup.LIMIT_MS, get)
                    await lock.withLock {
                        switch answer {
                        case .success(let value):
                            put(value)
                            told.info.heard.insert(service)
                        case .failure(let e):
                            told.info.failed[service] = e.failure
                        }
                        told.info.around = Surroundings.merge(Service.allCases.compactMap { told.lists[$0] })
                        continuation.yield(told.info)
                    }
                }
                try await withThrowingTaskGroup(of: Void.self) { group in
                    if !mapbox.isEmpty { group.addTask { try await ask(.Mapbox, { try await self.tilequery(point) }) { told.lists[.Mapbox] = $0.first; told.info.band = $0.second } } }
                    for service in [Service.Here, .TomTom, .Esri] where !keyOf(service).isEmpty {
                        group.addTask { try await ask(service, { try await self.tile(service, point) }) { told.lists[service] = $0 } }
                        group.addTask { try await ask(service, { try await self.height(service, point) }) { h in if let h { told.info.heights[service] = h } } }
                    }
                    try await group.waitForAll()
                }
                told.info.waiting = false
                if !told.info.around.isEmpty || !told.info.heights.isEmpty { cache.put(key(point), told.info) }
                continuation.yield(told.info)
            }
            continuation.onTermination = { _ in task.cancel() }
        }
    }

    private func keyOf(_ service: Service) -> String {
        switch service {
        case .Mapbox: mapbox
        case .Here: here
        case .TomTom: tomtom
        case .Esri: esri
        }
    }

    private func tilequery(_ p: LatLon) async throws -> Pair<[Nearby], ClosedRange<Int>?> {
        try quota.spend(.MapboxAround)
        let answer = try await http.json(MapboxPlaces.NAME, Http.get(
            "\(MapboxPlaces.BASE)/v4/mapbox.mapbox-streets-v8,mapbox.mapbox-terrain-v2/tilequery/\(p.lonLat()).json",
            ["radius": "\(Surroundings.RADIUS_M.toInt())", "limit": "50", "dedupe": "true", "access_token": mapbox]
        ), secret: mapbox)
        return PointLookup.read(answer, language())
    }

    private func tile(_ service: Service, _ p: LatLon) async throws -> [Nearby] {
        let id = Mercator.tile(p, service == .Esri ? 16 : 17)
        let request: Request
        switch service {
        case .Here:
            try quota.spend(.HereTiles)
            request = Http.get("https://vector.hereapi.com/v2/vectortiles/base/mc/\(id)/omv", ["apikey": here])
        case .TomTom:
            try quota.spend(.TomTomTiles)
            request = Http.get("\(TomTomPlaces.BASE)/maps/orbis/display/vector/tile/\(id)", headers: ["TomTom-Api-Key": tomtom, "TomTom-Api-Version": "2"])
        default:
            try quota.spend(.EsriTiles)
            request = Http.get("https://basemaps-api.arcgis.com/arcgis/rest/services/World_Basemap_v2/VectorTileServer/tile/\(id.z)/\(id.y)/\(id.x).pbf", ["token": esri])
        }
        let bytes = try await http.bytes(service.label, request, secret: keyOf(service))
        do {
            return Surroundings.read(service, try VectorTile.read(bytes, Surroundings.layers(service)), id, p, language())
        } catch is VectorTile.IOException {
            throw ServiceException(.BadAnswer, service.label, "not a tile")
        }
    }

    private func height(_ service: Service, _ p: LatLon) async throws -> Double? {
        if service == .Esri { return try await terrain.at(p) }
        let id = Mercator.tile(p, PointLookup.TERRAIN_ZOOM)
        let request: Request
        if service == .Here {
            try quota.spend(.HereTiles)
            // `png8` would round the colors, and with them the heights.
            request = Http.get("https://maps.hereapi.com/v3/base/mc/\(id)/png", ["style": "dem", "size": "256", "apiKey": here])
        } else {
            try quota.spend(.TomTomTiles)
            request = Http.get("\(TomTomPlaces.BASE)/maps/orbis/display/hillshade/tile/\(id)", headers: ["TomTom-Api-Key": tomtom, "TomTom-Api-Version": "2"])
        }
        let bytes = try await http.bytes(service.label, request, secret: keyOf(service))
        guard let image = Picture(bytes) else { throw ServiceException(.BadAnswer, service.label, "not an image") }
        let (x, y) = Mercator.world(p)
        let n = Double(1 << PointLookup.TERRAIN_ZOOM)
        // TomTom's images carry one pixel of their neighbours on each side.
        let edge = service == .TomTom ? 1 : 0
        func at(_ fraction: Double, _ size: Int) throws -> Int {
            // An image no wider than its two edges has no pixel of its own.
            try require(size > 2 * edge, "an image of \(size) pixels")
            return edge + (fraction * Double(size - 2 * edge)).toInt().clamped(0, size - 2 * edge - 1)
        }
        return PointLookup.meters(image.getPixel(try at(x * n - Double(id.x), image.width), try at(y * n - Double(id.y), image.height)))
    }

    private static let LIMIT_MS = 9_000

    /// The deepest zoom both models have: pixels of about 13 m here.
    private static let TERRAIN_ZOOM = 13

    /// The height written in the color of a terrain pixel; none where there is no data.
    static func meters(_ color: Int) -> Double? {
        let value = color & 0xFFFFFF
        return value != 0 ? Double(value) / 10.0 - 10_000 : nil
    }

    /// Reads a Tilequery answer: what is around, and the contours the point is between.
    static func read(_ answer: JSON, _ language: String) -> Pair<[Nearby], ClosedRange<Int>?> {
        var band: Int? = nil
        let things = answer["features"].list.compactMap { f -> Nearby? in
            let p = f["properties"]
            let meta = p["tilequery"]
            guard let distance = meta["distance"].num else { return nil }
            let layer = meta["layer"].str
            if layer == "contour" {
                if distance == 0.0, let e = p["ele"].int { band = max(band ?? e, e) }
                return nil
            }
            let name = (p["name_\(language)"].str ?? p["name"].str).flatMap(Surroundings.name)
            let kind = Surroundings.word(p["class"].str ?? p["type"].str)
            let sort = Surroundings.word(p["category_en"].str ?? p["type"].str ?? p["class"].str)
            // For a line or an area, its nearest point.
            let at = f["geometry"]["coordinates"].lonLat
            func thing(_ trait: Trait, _ name: String?, _ kind: String?, _ height: Double? = nil) -> Nearby { Nearby(trait: trait, name: name, kind: kind, distance: distance, by: [.Mapbox], heightM: height, at: at) }
            switch layer {
            case "road": return name.map { thing(.Road, $0, Surroundings.word((p["class"].str == "path" ? p["type"].str : nil) ?? p["class"].str)) }
            case "poi_label":
                if let sort, Surroundings.CLUTTER.contains(sort) { return nil }
                return name.map { thing(.Place, $0, sort) }
            case "transit_stop_label": return name.map { thing(.Stop, $0, Surroundings.word(p["mode"].str).map { m in m == "tram" || m == "bus" ? "\(m) stop" : m }) }
            case "airport_label": return name.map { thing(.Airport, $0, nil) }
            case "natural_label", "water_label": return name.map { thing(.Nature, $0, kind) }
            case "place_label": return name.map { thing(.Locality, $0, kind.map { $0.dropping(prefix: "settlement ") }.flatMap { $0 != "subdivision" ? $0 : nil } ?? "quarter") }
            case "building": return thing(.Building, nil, Surroundings.word(p["type"].str).flatMap { $0.hasPrefix("building") ? nil : $0 }, p["height"].num.flatMap { $0 > 0 ? $0 : nil })
            case "landuse", "landuse_overlay": return kind.map { thing(.LandUse, nil, $0) }
            case "water": return thing(.Water, nil, nil)
            case "waterway": return thing(.Waterway, name, kind)
            default: return nil
            }
        }
        return Pair(Surroundings.merge([things]), band.map { $0...($0 + 10) })
    }

    /// Keeps the last `maxSize` values asked for or put in; the one left alone longest goes first. Safe from several tasks at once.
    private final class LruCache<K: Hashable, V> {
        private let maxSize: Int
        private let lock = NSLock()
        private var values: [K: V] = [:]
        private var order: [K] = []

        init(_ maxSize: Int) { self.maxSize = maxSize }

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
                order.removeAll { $0 == key }
                order.append(key)
                values[key] = value
                while order.count > maxSize { values[order.removeFirst()] = nil }
            }
        }
    }

    /// An image as its colors: `0xAARRGGBB` for each pixel, the rows from the top.
    private struct Picture {
        let width: Int
        let height: Int

        /// Red, green, blue and opacity, a byte each, `row` bytes to a row.
        private let pixels: [UInt8]
        private let row: Int
        private let opaque: Bool

        init?(_ bytes: Data) {
            guard let source = CGImageSourceCreateWithData(bytes as CFData, nil), let image = CGImageSourceCreateImageAtIndex(source, 0, nil) else { return nil }
            let width = image.width
            let height = image.height
            self.width = width
            self.height = height
            // Eight bits a color, red first, as most are: read as written, the colors not multiplied by the opacity.
            let alpha = image.alphaInfo
            let order = image.bitmapInfo.intersection(.byteOrderMask)
            if image.colorSpace?.model == .rgb, image.bitsPerComponent == 8, image.bitsPerPixel == 32, alpha == .last || alpha == .noneSkipLast, order == [] || order == .byteOrder32Big,
               let data = image.dataProvider?.data as Data?, data.count >= image.bytesPerRow * height {
                pixels = [UInt8](data)
                row = image.bytesPerRow
                opaque = alpha == .noneSkipLast
                return
            }
            // Any other is drawn in its own colors, so that none is changed on the way; a palette, in the colors of its palette.
            let own = image.colorSpace.flatMap { $0.model == .indexed ? $0.baseColorSpace : $0 }
            guard let space = own?.model == .rgb ? own : CGColorSpace(name: CGColorSpace.sRGB) else { return nil }
            var drawn = [UInt8](repeating: 0, count: width * height * 4)
            let done = drawn.withUnsafeMutableBytes { buffer -> Bool in
                guard let context = CGContext(data: buffer.baseAddress, width: width, height: height, bitsPerComponent: 8, bytesPerRow: width * 4, space: space, bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue | CGBitmapInfo.byteOrder32Big.rawValue) else { return false }
                context.setBlendMode(.copy)
                context.draw(image, in: CGRect(x: 0, y: 0, width: width, height: height))
                return true
            }
            if !done { return nil }
            pixels = drawn
            row = width * 4
            opaque = false
        }

        func getPixel(_ x: Int, _ y: Int) -> Int {
            let i = y * row + x * 4
            return (opaque ? 0xFF : Int(pixels[i + 3])) << 24 | Int(pixels[i]) << 16 | Int(pixels[i + 1]) << 8 | Int(pixels[i + 2])
        }
    }
}
