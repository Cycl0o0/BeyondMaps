import Foundation

/// Distances and bearings on the WGS 84 ellipsoid.
enum Geodesy {
    private static let A = 6_378_137.0
    private static let F = 1 / 298.257223563
    private static let B = A * (1 - F)

    /// Meters per degree of latitude (mean Earth radius).
    static let METERS_PER_DEGREE = 111_195.08

    /// Meters between two positions (Vincenty's inverse formula; a sphere where it does not converge).
    static func distance(_ a: LatLon, _ b: LatLon) -> Double {
        if a == b { return 0.0 }
        let l = rad(b.lon - a.lon)
        let u1 = atan((1 - F) * tan(rad(a.lat)))
        let u2 = atan((1 - F) * tan(rad(b.lat)))
        let (su1, cu1) = (sin(u1), cos(u1))
        let (su2, cu2) = (sin(u2), cos(u2))
        var lambda = l
        for _ in 0..<60 {
            let (sl, cl) = (sin(lambda), cos(lambda))
            let ss = hypot(cu2 * sl, cu1 * su2 - su1 * cu2 * cl)
            if ss == 0.0 { return 0.0 }
            let cs = su1 * su2 + cu1 * cu2 * cl
            let sigma = atan2(ss, cs)
            let sa = cu1 * cu2 * sl / ss
            let c2a = 1 - sa * sa
            let c2sm = c2a == 0.0 ? 0.0 : cs - 2 * su1 * su2 / c2a
            let c = F / 16 * c2a * (4 + F * (4 - 3 * c2a))
            let previous = lambda
            lambda = l + (1 - c) * F * sa * (sigma + c * ss * (c2sm + c * cs * (-1 + 2 * c2sm * c2sm)))
            if abs(lambda - previous) < 1e-12 {
                let uu = c2a * (A * A - B * B) / (B * B)
                let aa = 1 + uu / 16384 * (4096 + uu * (-768 + uu * (320 - 175 * uu)))
                let bb = uu / 1024 * (256 + uu * (-128 + uu * (74 - 47 * uu)))
                let ds = bb * ss * (c2sm + bb / 4 * (cs * (-1 + 2 * c2sm * c2sm) - bb / 6 * c2sm * (-3 + 4 * ss * ss) * (-3 + 4 * c2sm * c2sm)))
                return B * aa * (sigma - ds)
            }
        }
        let sp = sin(rad(b.lat - a.lat) / 2), sl = sin(l / 2)
        let h = sp * sp + cos(rad(a.lat)) * cos(rad(b.lat)) * sl * sl
        return 2 * 6_371_008.8 * asin(sqrt(h))
    }

    /// Initial bearing from `a` to `b`, in degrees clockwise from north, in 0..<360.
    static func bearing(_ a: LatLon, _ b: LatLon) -> Double {
        let (p1, p2, dl) = (rad(a.lat), rad(b.lat), rad(b.lon - a.lon))
        let y = sin(dl) * cos(p2)
        let x = cos(p1) * sin(p2) - sin(p1) * cos(p2) * cos(dl)
        return (atan2(y, x) * 180 / .pi + 360).truncatingRemainder(dividingBy: 360)
    }

    /// The position reached from `from` after `meters` on `bearing`.
    static func destination(_ from: LatLon, _ bearing: Double, _ meters: Double) -> LatLon {
        let d = meters / 6_371_008.8
        let (p, l, t) = (rad(from.lat), rad(from.lon), rad(bearing))
        let p2 = asin(sin(p) * cos(d) + cos(p) * sin(d) * cos(t))
        let l2 = l + atan2(sin(t) * sin(d) * cos(p), cos(d) - sin(p) * sin(p2))
        return LatLon(p2 * 180 / .pi, ((l2 * 180 / .pi) + 540).truncatingRemainder(dividingBy: 360) - 180)
    }

    /// The box holding the circle of `radiusM` around `center`.
    static func boundsAround(_ center: LatLon, _ radiusM: Double) -> Bounds {
        let dLat = radiusM / METERS_PER_DEGREE
        let dLon = radiusM / (METERS_PER_DEGREE * max(cos(rad(center.lat)), 0.01))
        return Bounds(max(center.lat - dLat, -90.0), max(center.lon - dLon, -180.0), min(center.lat + dLat, 90.0), min(center.lon + dLon, 180.0))
    }

    /// Length of a line.
    static func length(_ points: [LatLon]) -> Double {
        var sum = 0.0
        for i in points.indices.dropFirst() { sum += quick(points[i - 1], points[i]) }
        return sum
    }

    /// Meters between two near positions, on a plane: for lines of thousands of points.
    static func quick(_ a: LatLon, _ b: LatLon) -> Double {
        hypot((b.lon - a.lon) * cos(rad((a.lat + b.lat) / 2)), b.lat - a.lat) * METERS_PER_DEGREE
    }

    /// The nearest point of segment `a`–`b` to `p`: how far along it (0..1), and how far from it in meters.
    static func project(_ p: LatLon, _ a: LatLon, _ b: LatLon) -> (Double, Double) {
        let k = cos(rad(a.lat))
        let bx = (b.lon - a.lon) * k * METERS_PER_DEGREE
        let by = (b.lat - a.lat) * METERS_PER_DEGREE
        let px = (p.lon - a.lon) * k * METERS_PER_DEGREE
        let py = (p.lat - a.lat) * METERS_PER_DEGREE
        let len2 = bx * bx + by * by
        let t = len2 < 1e-12 ? 0.0 : ((px * bx + py * by) / len2).clamped(0.0, 1.0)
        return (t, hypot(px - t * bx, py - t * by))
    }

    static func between(_ a: LatLon, _ b: LatLon, _ t: Double) -> LatLon { LatLon(a.lat + (b.lat - a.lat) * t, a.lon + (b.lon - a.lon) * t) }

    private static func rad(_ degrees: Double) -> Double { degrees * .pi / 180 }
}
