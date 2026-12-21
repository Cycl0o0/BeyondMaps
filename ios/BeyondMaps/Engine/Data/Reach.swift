import Foundation

/// A stop of public transport one can be at, and how long it takes to be there.
struct Reached: Hashable, Copying {
    var name: String
    var at: LatLon
    var minutes: Int
    var modes: [String]
    var importance: Double
}

/// How far one gets. By road, areas; by public transport, stops, and what is within a walk of them.
struct Reach: Hashable {
    var from: LatLon
    var mode: TravelMode

    /// Minutes of each band, the nearest first.
    var bands: [Int]

    /// The outlines of each band, in the order of `bands`.
    var areas: [[[LatLon]]] = []
    var stops: [Reached] = []

    var bounds: Bounds? { !areas.isEmpty ? Bounds.of(areas.flatMap { $0 }.flatMap { $0 }) : Bounds.of(stops.map(\.at) + [from]) }
}

/// What is asked of Transitous here: the stops one can be at in so many minutes.
protocol TransitReach {
    func reachable(_ from: LatLon, _ minutes: Int) async throws -> [Reached]
}

/// Where one can go in a given time: Mapbox's isochrones by road, Transitous's timetables by public transport.
final class ReachFinder {
    private let http: Http
    private let quota: Quota
    private let mapbox: String
    private let transit: TransitReach

    init(_ http: Http, _ quota: Quota, _ mapbox: String, _ transit: TransitReach) {
        self.http = http
        self.quota = quota
        self.mapbox = mapbox
        self.transit = transit
    }

    func find(_ from: LatLon, _ mode: TravelMode, _ minutes: Int) async throws -> Reach {
        let bands = [minutes / 3, minutes * 2 / 3, minutes]
        if mode == .Transit { return Reach(from: from, mode: mode, bands: bands, stops: ReachFinder.tidy(try await transit.reachable(from, minutes))) }
        if mapbox.isEmpty { throw ServiceException(.NoKey, MapboxPlaces.NAME) }
        try quota.spend(.MapboxIsochrone)
        let profile =
            switch mode {
            case .Walk: "walking"
            case .Cycle: "cycling"
            default: "driving-traffic"
            }
        let answer = try await http.json(MapboxPlaces.NAME, Http.get(
            "\(MapboxPlaces.BASE)/isochrone/v1/mapbox/\(profile)/\(from.lonLat())", ["contours_minutes": bands.map(String.init).joined(separator: ","), "polygons": "true", "denoise": "0.3", "access_token": mapbox]
        ), secret: mapbox)
        return Reach(from: from, mode: mode, bands: bands, areas: ReachFinder.areas(answer, bands))
    }

    static func areas(_ answer: JSON, _ bands: [Int]) -> [[[LatLon]]] {
        bands.map { band in
            answer["features"].list.filter { $0["properties"]["contour"].int == band }.flatMap { f -> [[LatLon]] in
                let g = f["geometry"]
                let rings = g["type"].str == "MultiPolygon" ? g["coordinates"].list.flatMap { $0.list } : g["coordinates"].list
                return rings.map { ring in ring.list.compactMap { $0.lonLat } }.filter { $0.count > 3 }
            }
        }
    }

    /// The stops of one place once, as soon as one can be there.
    static func tidy(_ all: [Reached]) -> [Reached] {
        // The places in the order they are met.
        var names = [String]()
        var kept = [String: [Reached]]()
        for r in all.sortedBy({ $0.minutes }) {
            let name = r.name.folded()
            var same = kept[name] ?? []
            if same.isEmpty { names.append(name) }
            if let i = same.firstIndex(where: { Geodesy.quick($0.at, r.at) < 300 }) {
                same[i] = same[i].copy {
                    $0.modes = ($0.modes + r.modes).distinct()
                    $0.importance = max($0.importance, r.importance)
                }
            } else {
                same.append(r)
            }
            kept[name] = same
        }
        return names.flatMap { kept[$0]! }.sortedBy { $0.minutes }
    }
}
