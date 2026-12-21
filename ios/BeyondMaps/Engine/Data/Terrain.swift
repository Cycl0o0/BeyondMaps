import Foundation

/// Heights along a route: meters from its start, and meters above the sea.
struct Profile: Hashable {
    let points: [Pair<Double, Double>]

    /// Meters climbed and descended, small wobbles of the terrain model left out.
    let climb: Double
    let descent: Double
    let min: Double
    let max: Double

    init(_ points: [Pair<Double, Double>]) {
        self.points = points
        min = points.map(\.second).min()!
        max = points.map(\.second).max()!
        var up = 0.0
        var down = 0.0
        var anchor = points.first!.second
        for p in points {
            let h = p.second
            let d = h - anchor
            if d >= 2.5 { up += d } else if d <= -2.5 { down -= d } else { continue }
            anchor = h
        }
        climb = up
        descent = down
    }
}

/// Esri's elevation service.
final class Terrain {
    private let http: Http
    private let quota: Quota
    private let key: String

    init(_ http: Http, _ quota: Quota, _ key: String) {
        self.http = http
        self.quota = quota
        self.key = key
    }

    var available: Bool { !key.isEmpty }

    func at(_ point: LatLon) async throws -> Double? {
        try quota.spend(.EsriElevation)
        return try await http.esri(key, "\(Terrain.BASE)/at-point", ["lon": "\(point.lon)", "lat": "\(point.lat)"])["result"]["point"]["z"].num
    }

    /// A profile of up to 100 points. The service takes points within 50 km of one another: longer routes have none.
    func profile(_ line: [LatLon]) async throws -> Profile? {
        guard let box = Bounds.of(line) else { return nil }
        if Geodesy.quick(LatLon(box.south, box.west), LatLon(box.north, box.east)) > 48_000 { return nil }
        let total = Geodesy.length(line)
        if total < 200 { return nil }
        let count = (total / 60).toInt().clamped(12, 100)
        let samples = Terrain.sample(line, count)
        try quota.spend(.EsriElevation, count)
        let body: JSON = [
            "f": "json",
            "coordinates": JSON(samples.map { _, p -> JSON in [JSON(p.lon), JSON(p.lat)] }),
        ]
        if key.isEmpty { throw ServiceException(.NoKey, EsriPlaces.NAME) }
        let answer = try checked(await http.json(EsriPlaces.NAME, Http.post("\(Terrain.BASE)/at-many-points", body, headers: ["X-Esri-Authorization": "Bearer \(key)"]), secret: key))
        let heights = answer["result"]["points"].list.map { $0["z"].num }
        if heights.count != samples.count || heights.contains(where: { $0 == nil }) { return nil }
        return Profile(samples.enumerated().map { i, sample in Pair(sample.0, heights[i]!) })
    }

    private static let BASE = "https://elevation-api.arcgis.com/arcgis/rest/services/elevation-service/v1/elevation"

    /// `count` points evenly spaced along a line, with their distance from its start.
    static func sample(_ line: [LatLon], _ count: Int) -> [(Double, LatLon)] {
        let total = Geodesy.length(line)
        var out = [(Double, LatLon)]()
        out.reserveCapacity(count)
        var i = 0
        var before = 0.0
        for k in 0..<count {
            let target = total * Double(k) / Double(count - 1)
            while i < line.count - 2 && before + Geodesy.quick(line[i], line[i + 1]) < target {
                before += Geodesy.quick(line[i], line[i + 1])
                i += 1
            }
            let length = Geodesy.quick(line[i], line[i + 1])
            out.append((target, Geodesy.between(line[i], line[i + 1], length == 0.0 ? 0.0 : ((target - before) / length).clamped(0.0, 1.0))))
        }
        return out
    }
}

/// TomTom's traffic incidents in an area.
final class TrafficIncidents {
    private let http: Http
    private let quota: Quota
    private let key: String
    private let language: () -> String

    init(_ http: Http, _ quota: Quota, _ key: String, _ language: @escaping () -> String) {
        self.http = http
        self.quota = quota
        self.key = key
        self.language = language
    }

    var available: Bool { !key.isEmpty }

    func within(_ area: Bounds) async throws -> [Incident] {
        if !available { throw ServiceException(.NoKey, TomTomPlaces.NAME) }
        try quota.spend(.TomTomIncidents)
        return try await http.json(TomTomPlaces.NAME, Http.get(
            "\(TomTomPlaces.BASE)/maps/orbis/traffic/incidents/details", ["bbox": area.box(), "language": language() == "fr" ? "fr-FR" : "en-GB"],
            headers: ["TomTom-Api-Key": key, "TomTom-Api-Version": "2", "Attributes": "incidents"]
        ), secret: key)["incidents"].list.compactMap { i in
            let p = i["properties"]
            let g = i["geometry"]["coordinates"]
            let line = i["geometry"]["type"].str == "Point" ? [g.lonLat].compactMap { $0 } : g.list.compactMap { $0.lonLat }
            guard let at = line.first else { return nil }
            return Incident(
                at: at,
                kind: p["iconCategory"].str ?? "unknown",
                text: p["events"].list.compactMap { $0["description"].str }.distinct().joined(separator: ", "),
                delayS: p["delayInSeconds"].num,
                line: line,
                road: p["roadNumbers"][0].str ?? p["from"].str,
                until: instant(p["endTime"].str)
            )
        }
    }
}
