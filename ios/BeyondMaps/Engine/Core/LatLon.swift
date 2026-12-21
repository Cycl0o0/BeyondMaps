import Foundation

/// A WGS 84 position in decimal degrees. Make one from outside data with `of`.
struct LatLon: Hashable, Codable {
    let lat: Double
    let lon: Double

    init(_ lat: Double, _ lon: Double) {
        self.lat = lat
        self.lon = lon
    }

    /// `51.507400, -0.127800`: the form `parse` reads, for copying.
    func decimal() -> String { String(format: "%.6f, %.6f", locale: .ROOT, lat, lon) }

    /// `51.507400,-0.127800`, as HERE, TomTom and Valhalla write positions.
    func latLon() -> String { String(format: "%.6f,%.6f", locale: .ROOT, lat, lon) }

    /// `-0.127800,51.507400`, as Mapbox and Esri write positions.
    func lonLat() -> String { String(format: "%.6f,%.6f", locale: .ROOT, lon, lat) }

    /// `51°30'26.6"N 0°07'40.1"W`
    func dms() -> String {
        func part(_ value: Double) -> String {
            // In tenths of arc-seconds, so that rounding never gives 60".
            let tenths = (value * 36_000).roundToInt()
            return String(format: "%d°%02d'%02d.%d\"", tenths / 36_000, tenths % 36_000 / 600, tenths % 600 / 10, tenths % 10)
        }
        return part(abs(lat)) + (lat >= 0 ? "N " : "S ") + part(abs(lon)) + (lon >= 0 ? "E" : "W")
    }

    /// A position, or nil when the numbers are not one.
    static func of(_ lat: Double?, _ lon: Double?) -> LatLon? {
        guard let lat, let lon, lat.isFinite, lon.isFinite else { return nil }
        return (-90.0...90.0).contains(lat) && (-180.0...180.0).contains(lon) ? LatLon(lat, lon) : nil
    }

    /// Reads `lat,lon`, `lat lon` or `lat, lon`, with optional hemisphere letters (`51.5074N 0.1278W`), and full Plus Codes.
    static func parse(_ text: String) -> LatLon? {
        if let coded = Grids.fromPlusCode(text) { return coded }
        let parts = text.trimmingCharacters(in: .whitespacesAndNewlines).split { ",; \t\n".contains($0) }.map(String.init)
        if parts.count != 2 { return nil }
        return of(component(parts[0], "N", "S"), component(parts[1], "E", "W"))
    }

    private static func component(_ raw: String, _ positive: Character, _ negative: Character) -> Double? {
        func bare(_ text: Substring) -> Substring {
            var text = text
            while text.last == "°" { text.removeLast() }
            return text
        }
        let upper = bare(Substring(raw.trimmingCharacters(in: .whitespacesAndNewlines))).uppercased()
        let (number, sign): (Substring, Double) =
            upper.last == positive ? (bare(upper.dropLast()), 1.0) : upper.last == negative ? (bare(upper.dropLast()), -1.0) : (Substring(upper), 1.0)
        if number.isEmpty || number.contains(where: { !$0.isNumber && !".+-".contains($0) }) { return nil }
        guard let value = Double(number) else { return nil }
        // "-44S" says two things at once.
        return sign < 0 && value < 0 ? nil : value * sign
    }
}

/// A rectangle on the map, in degrees.
struct Bounds: Hashable, Codable {
    let south: Double
    let west: Double
    let north: Double
    let east: Double

    init(_ south: Double, _ west: Double, _ north: Double, _ east: Double) {
        self.south = south
        self.west = west
        self.north = north
        self.east = east
    }

    var center: LatLon { LatLon((south + north) / 2, (west + east) / 2) }

    /// A box the wrong way round holds nothing.
    func contains(_ p: LatLon) -> Bool { p.lat >= south && p.lat <= north && p.lon >= west && p.lon <= east }

    /// `west,south,east,north`
    func box() -> String { String(format: "%.6f,%.6f,%.6f,%.6f", locale: .ROOT, west, south, east, north) }

    static func of(_ points: some Sequence<LatLon>) -> Bounds? {
        var b: Bounds?
        for p in points {
            b = b.map { Bounds(min($0.south, p.lat), min($0.west, p.lon), max($0.north, p.lat), max($0.east, p.lon)) } ?? Bounds(p.lat, p.lon, p.lat, p.lon)
        }
        return b
    }
}
