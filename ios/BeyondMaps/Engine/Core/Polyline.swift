import Foundation

/// The two line encodings the routing services use.
enum Polyline {
    private static let FLEXIBLE = Array("ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_".utf8)
    private static let MAX_POINTS = 2_000_000

    /// Google's algorithm, used by Mapbox (6 decimals), Valhalla (6) and MOTIS. Reads as far as the text makes sense.
    static func decode(_ text: String, _ precision: Int) -> [LatLon] {
        let factor = pow(10.0, Double(precision.clamped(0, 9)))
        let t = Array(text.utf8)
        var out = [LatLon]()
        out.reserveCapacity(t.count / 4)
        var i = 0
        var lat = 0
        var lon = 0
        func next() -> Int? {
            var result = 0
            var shift = 0
            while true {
                if i >= t.count || shift > 60 { return nil }
                let b = Int(t[i]) - 63
                i += 1
                if !(0...63).contains(b) { return nil }
                result |= (b & 0x1f) << shift
                shift += 5
                if b < 0x20 { return result & 1 == 1 ? ~(result >> 1) : result >> 1 }
            }
        }
        while i < t.count {
            guard let dLat = next() else { break }
            lat &+= dLat
            guard let dLon = next() else { break }
            lon &+= dLon
            if let p = LatLon.of(Double(lat) / factor, Double(lon) / factor) { out.append(p) }
        }
        return out
    }

    /// HERE's flexible polyline. A third dimension (altitude…) is read and dropped.
    static func decodeFlexible(_ text: String) throws -> [LatLon] {
        let t = Array(text.utf8)
        var i = 0
        func next() throws -> Int {
            var value = 0
            var shift = 0
            while true {
                try require(i < t.count, "line ends inside a number")
                let bits = FLEXIBLE.firstIndex(of: t[i])
                i += 1
                guard let bits else { throw IllegalArgument("not a flexible polyline") }
                try require(shift <= 60, "number too large")
                value |= (bits & 0x1f) << shift
                if bits & 0x20 == 0 { return value }
                shift += 5
            }
        }
        func signed() throws -> Int {
            let it = try next()
            return it & 1 == 1 ? ~(it >> 1) : it >> 1
        }
        guard !t.isEmpty, try next() == 1 else { throw IllegalArgument("unsupported polyline version") }
        let header = try next()
        let scale = pow(10.0, Double(header & 15))
        let third = (header >> 4) & 7 != 0
        var out = [LatLon]()
        out.reserveCapacity(t.count / 4)
        var lat = 0
        var lon = 0
        while i < t.count {
            lat &+= try signed()
            lon &+= try signed()
            if third { _ = try signed() }
            guard let p = LatLon.of(Double(lat) / scale, Double(lon) / scale) else { throw IllegalArgument("coordinates outside the world") }
            out.append(p)
            try require(out.count <= MAX_POINTS, "line too long")
        }
        return out
    }
}
