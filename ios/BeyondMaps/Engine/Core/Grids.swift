import Foundation

private func rad(_ degrees: Double) -> Double { degrees * .pi / 180 }
private func deg(_ radians: Double) -> Double { radians * 180 / .pi }

/// A square of the map at a zoom level, as the services number them.
struct Tile: Hashable, CustomStringConvertible {
    let z: Int
    let x: Int
    let y: Int

    init(_ z: Int, _ x: Int, _ y: Int) {
        self.z = z
        self.x = x
        self.y = y
    }

    var description: String { "\(z)/\(x)/\(y)" }

    /// The ground it covers.
    var bounds: Bounds {
        let n = Double(1 << z)
        let corner = Mercator.point(Double(x) / n, Double(y) / n)
        let other = Mercator.point(Double(x + 1) / n, Double(y + 1) / n)
        return Bounds(other.lat, corner.lon, corner.lat, other.lon)
    }
}

/// Web Mercator (EPSG:3857), the projection of map tiles.
enum Mercator {
    private static let MAX_LATITUDE = 85.051_128_779_806_59
    private static let RADIUS = 6_378_137.0
    static let TILE_PX = 256.0

    /// Where a point is on the square world: 0..1 to the east, 0..1 to the south.
    static func world(_ p: LatLon) -> (Double, Double) {
        let lat = rad(p.lat.clamped(-MAX_LATITUDE, MAX_LATITUDE))
        return ((p.lon + 180) / 360, 0.5 - log(tan(.pi / 4 + lat / 2)) / (2 * .pi))
    }

    static func point(_ x: Double, _ y: Double) -> LatLon { LatLon(deg(atan(sinh(.pi * (1 - 2 * y)))), x * 360 - 180) }

    /// Easting and northing, in meters.
    static func meters(_ p: LatLon) -> (Double, Double) {
        let (x, y) = world(p)
        return ((x - 0.5) * 2 * .pi * RADIUS, (0.5 - y) * 2 * .pi * RADIUS)
    }

    /// Meters on the ground for one pixel of a 256-pixel tile.
    static func metersPerPixel(_ lat: Double, _ zoom: Double) -> Double { 2 * .pi * RADIUS * cos(rad(lat)) / (TILE_PX * pow(2.0, zoom)) }

    static func tile(_ p: LatLon, _ z: Int) -> Tile {
        let (x, y) = world(p)
        let n = 1 << z
        return Tile(z, Int(x * Double(n)).clamped(0, n - 1), Int(y * Double(n)).clamped(0, n - 1))
    }

    /// The tiles a way runs through, in its order, and those it comes within `aroundM` of: what is seen from it is there too.
    static func along(_ line: [LatLon], _ z: Int, _ aroundM: Double) -> [Tile] {
        var out = [Tile]()
        var seen = Set<Tile>()
        func add(_ tile: Tile) {
            if seen.insert(tile).inserted { out.append(tile) }
        }
        func see(_ p: LatLon) {
            let b = Geodesy.boundsAround(p, aroundM)
            add(tile(p, z))
            for corner in [LatLon(b.north, b.west), LatLon(b.north, b.east), LatLon(b.south, b.east), LatLon(b.south, b.west)] { add(tile(corner, z)) }
        }
        if let first = line.first { see(first) }
        for i in line.indices.dropFirst() {
            let steps = Int(Geodesy.quick(line[i - 1], line[i]) / aroundM) + 1
            for k in 1...steps { see(Geodesy.between(line[i - 1], line[i], Double(k) / Double(steps))) }
        }
        return out
    }

    /// The tiles of an area, from its north-west corner.
    static func over(_ area: Bounds, _ z: Int) -> [Tile] {
        let a = tile(LatLon(area.north, area.west), z)
        let b = tile(LatLon(area.south, area.east), z)
        guard a.y <= b.y, a.x <= b.x else { return [] }
        return (a.y...b.y).flatMap { y in (a.x...b.x).map { x in Tile(z, x, y) } }
    }
}

/// A position on a grid in meters.
struct Grid: Hashable {
    let zone: String
    let east: Double
    let north: Double

    init(_ zone: String, _ east: Double, _ north: Double) {
        self.zone = zone
        self.east = east
        self.north = north
    }

    /// `380 412 E  4 965 733 N`, in groups of three figures.
    func written() -> String { "\(grouped(east))\u{00A0}E  \(grouped(north))\u{00A0}N" }
}

/// The grids of paper maps and surveyors.
enum Grids {
    private static let A = 6_378_137.0
    private static let F = 1 / 298.257223563

    /// UTM on WGS 84, or nil near the poles, which it leaves out.
    static func utm(_ p: LatLon) -> Grid? {
        if p.lat < -80 || p.lat > 84 { return nil }
        var zone = Int(floor((p.lon + 180) / 6)).clamped(0, 59) + 1
        // Norway and Svalbard widen some zones.
        if (56.0..<64.0).contains(p.lat) && (3.0..<12.0).contains(p.lon) { zone = 32 }
        if p.lat >= 72 && (0.0..<42.0).contains(p.lon) { zone = p.lon < 9 ? 31 : p.lon < 21 ? 33 : p.lon < 33 ? 35 : 37 }
        let n = F / (2 - F)
        let radius = A / (1 + n) * (1 + n * n / 4 + pow(n, 4) / 64)
        let (a1, a2, a3) = (n / 2 - 2 * n * n / 3 + 5 * pow(n, 3) / 16, 13 * n * n / 48 - 3 * pow(n, 3) / 5, 61 * pow(n, 3) / 240)
        let k = 2 * sqrt(n) / (1 + n)
        let s = sin(rad(p.lat))
        let t = sinh(atanh(s) - k * atanh(k * s))
        let dl = rad(p.lon - Double(zone * 6 - 183))
        let xi = atan(t / cos(dl))
        let eta = atanh(sin(dl) / sqrt(1 + t * t))
        var e = eta
        var m = xi
        for (i, a) in [a1, a2, a3].enumerated() {
            let j = 2.0 * Double(i + 1)
            e += a * cos(j * xi) * sinh(j * eta)
            m += a * sin(j * xi) * cosh(j * eta)
        }
        let band = Array("CDEFGHJKLMNPQRSTUVWXX")[Int(floor((p.lat + 80) / 8)).clamped(0, 20)]
        return Grid("\(zone)\(band)", 500_000 + 0.9996 * radius * e, (p.lat < 0 ? 10_000_000.0 : 0.0) + 0.9996 * radius * m)
    }

    /// Lambert-93 (EPSG:2154), the grid of French maps; nil outside metropolitan France.
    static func lambert93(_ p: LatLon) -> Grid? {
        if !(41.0...51.6).contains(p.lat) || !(-5.8...10.2).contains(p.lon) { return nil }
        let n = 0.725_607_765_0
        let c = 11_754_255.426
        let e = 0.081_819_191_042_816
        let s = sin(rad(p.lat))
        let r = c * exp(-n * (atanh(s) - e * atanh(e * s)))
        let g = n * rad(p.lon - 3)
        return Grid("L93", 700_000 + r * sin(g), 12_655_612.050 - r * cos(g))
    }

    private static let CODE = Array("23456789CFGHJMPQRVWX")

    /// The Plus Code of a point: a square of about 14 m.
    static func plusCode(_ p: LatLon) -> String {
        // In steps of 1/8000 of a degree, so that rounding never moves a digit.
        var lat = min(Int(floor((p.lat.clamped(-90.0, 90.0) + 90) * 8_000 + 1e-6)), 180 * 8_000 - 1)
        var lon = Int(floor((p.lon + 180) * 8_000 + 1e-6))
        lon = (lon % (360 * 8_000) + 360 * 8_000) % (360 * 8_000)
        var digits = [Character](repeating: " ", count: 10)
        for i in stride(from: 4, through: 0, by: -1) {
            digits[2 * i] = CODE[lat % 20]
            digits[2 * i + 1] = CODE[lon % 20]
            lat /= 20
            lon /= 20
        }
        return String(digits[0..<8]) + "+" + String(digits[8..<10])
    }

    /// The middle of the square a full Plus Code names; nil for a short one, which needs a town.
    static func fromPlusCode(_ code: String) -> LatLon? {
        let trimmed = code.trimmingCharacters(in: .whitespacesAndNewlines)
        let digits = Array(trimmed.uppercased().filter { $0 != "+" })
        guard let plus = trimmed.firstIndex(of: "+"), trimmed.distance(from: trimmed.startIndex, to: plus) == 8, digits.count >= 10, digits.allSatisfy(CODE.contains) else { return nil }
        var lat = -90.0
        var lon = -180.0
        var size = 20.0
        for i in stride(from: 0, to: 10, by: 2) {
            lat += Double(CODE.firstIndex(of: digits[i])!) * size
            lon += Double(CODE.firstIndex(of: digits[i + 1])!) * size
            size /= 20
        }
        // The last step left `size` at one twentieth of the square.
        return LatLon.of(lat + size * 10, lon + size * 10)
    }
}

private func grouped(_ meters: Double) -> String {
    let whole = meters.roundToInt()
    let digits = Array(String(abs(whole)).reversed())
    return (whole < 0 ? "−" : "") + String(digits.chunked(3).map { String($0) }.joined(separator: "\u{202F}").reversed())
}

/// When the sun rises and sets.
enum Sun {
    struct Day: Hashable {
        let rise: Instant?
        let set: Instant?

        /// It stays up all day: neither time exists.
        let alwaysUp: Bool
    }

    static func on(_ date: LocalDate, _ at: LatLon) -> Day {
        // NOAA's solar equations, good to about a minute outside the polar circles.
        let noon = Double(date.atTime(12, 0, .UTC).toEpochSecond()) / 86_400.0 - at.lon / 360
        let century = (noon + 2_440_587.5 - 2_451_545) / 36_525
        let mean = rad((280.46646 + century * (36_000.76983 + century * 0.0003032)).truncatingRemainder(dividingBy: 360))
        let anomaly = rad(357.52911 + century * (35_999.05029 - 0.0001537 * century))
        let eccentricity = 0.016708634 - century * (0.000042037 + 0.0000001267 * century)
        let center = sin(anomaly) * (1.914602 - century * (0.004817 + 0.000014 * century)) + sin(2 * anomaly) * (0.019993 - 0.000101 * century) + sin(3 * anomaly) * 0.000289
        let apparent = rad(deg(mean) + center - 0.00569 - 0.00478 * sin(rad(125.04 - 1934.136 * century)))
        let tilt = rad(23.439291 - 0.0130042 * century + 0.00256 * cos(rad(125.04 - 1934.136 * century)))
        let declination = asin(sin(tilt) * sin(apparent))
        let y = pow(tan(tilt / 2), 2)
        let equation = 4 * deg(y * sin(2 * mean) - 2 * eccentricity * sin(anomaly) + 4 * eccentricity * y * sin(anomaly) * cos(2 * mean) - 0.5 * y * y * sin(4 * mean) - 1.25 * eccentricity * eccentricity * sin(2 * anomaly))
        let cosine = cos(rad(90.833)) / (cos(rad(at.lat)) * cos(declination)) - tan(rad(at.lat)) * tan(declination)
        if cosine < -1 { return Day(rise: nil, set: nil, alwaysUp: true) }
        if cosine > 1 { return Day(rise: nil, set: nil, alwaysUp: false) }
        let half = 4 * deg(acos(cosine))
        let midday = Double(date.atStartOfDay(.UTC).toEpochSecond()) + (720 - 4 * at.lon - equation) * 60
        return Day(rise: .ofEpochSecond((midday - half * 60).roundToInt()), set: .ofEpochSecond((midday + half * 60).roundToInt()), alwaysUp: false)
    }
}

/// Distance in a plane, for the units of a tile.
func apart(_ ax: Double, _ ay: Double, _ bx: Double, _ by: Double) -> Double { hypot(ax - bx, ay - by) }
