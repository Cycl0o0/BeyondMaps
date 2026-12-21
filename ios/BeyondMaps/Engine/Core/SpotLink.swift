import Compression
import Foundation

/// A place or a way handed over as a page anyone can open (web/shared/spot.ts, web/CONTRACT.md "Places and ways"): what a
/// link to `/place/<id>` or `/route/<id>` carries after its `#`, which no server ever sees. JSON, compressed with raw
/// deflate, in base64url; the site's page reads it back, and checks every field of it.
enum SpotLink {
    private static func point(_ p: LatLon) -> JSON { JSON([JSON(round(p.lat)), JSON(round(p.lon))]) }
    private static func round(_ v: Double) -> Double { Double((v * 1e6).roundToInt()) / 1e6 }

    static func place(_ name: String, _ at: LatLon, _ category: String? = nil, _ address: String? = nil, _ phone: String? = nil, _ website: String? = nil) -> JSON {
        var spot: JSON = ["v": 1, "k": "place", "n": JSON(name.take(120))]
        if let category { spot = spot.with("c", JSON(category.take(60))) }
        if let address, address != name { spot = spot.with("a", JSON(address.take(200))) }
        spot = spot.with("p", point(at))
        if let phone { spot = spot.with("t", JSON(phone.take(40))) }
        if let website { spot = spot.with("w", JSON(website.take(300))) }
        return spot
    }

    private static func hex(_ color: Int?) -> String? { color.map { String(format: "#%06x", locale: .ROOT, $0 & 0xFFFFFF) } }

    static func route(
        _ mode: TravelMode, _ from: Pair<String, LatLon>, _ to: Pair<String, LatLon>, _ durationS: Double, _ distanceM: Double, _ geometry: [LatLon],
        _ summary: String?, _ departure: Instant?, _ arrival: Instant?, _ legs: [Leg], quiet: Bool
    ) -> JSON {
        let m: String =
            switch mode {
            case .Drive: "drive"
            case .Transit: "transit"
            case .Walk: "walk"
            case .Cycle: "cycle"
            }
        var spot: JSON = [
            "v": 1,
            "k": "route",
            "m": JSON(m),
            "f": ["n": JSON(from.first.take(120)), "p": point(from.second)],
            "to": ["n": JSON(to.first.take(120)), "p": point(to.second)],
            "d": JSON(durationS.roundToInt()),
            "l": JSON(distanceM.roundToInt()),
            "g": JSON(line(simplify(geometry))),
        ]
        if let summary, !summary.isBlank { spot = spot.with("s", JSON(summary.take(120))) }
        if let departure, let arrival {
            spot = spot.with("dep", JSON(departure.toEpochMilli()))
            spot = spot.with("arr", JSON(arrival.toEpochMilli()))
        }
        if !legs.isEmpty {
            let written = legs.take(30).map { l -> JSON in
                var leg: JSON = ["m": JSON(l.mode)]
                if let line = l.line { leg = leg.with("l", JSON(line.take(16))) }
                if let c = hex(l.color) { leg = leg.with("c", JSON(c)) }
                if let tc = hex(l.textColor) { leg = leg.with("tc", JSON(tc)) }
                if let h = l.headsign { leg = leg.with("h", JSON(h.take(80))) }
                leg = leg.with("f", JSON(l.from.name.take(80)))
                leg = leg.with("t", JSON(l.to.name.take(80)))
                leg = leg.with("dep", JSON(l.departure.toEpochMilli()))
                return leg.with("arr", JSON(l.arrival.toEpochMilli()))
            }
            spot = spot.with("legs", JSON(written))
        }
        if quiet { spot = spot.with("q", true) }
        return spot
    }

    /// Who sends it, as the site says it.
    static func by(_ spot: JSON, _ name: String?) -> JSON {
        guard let name, !name.isBlank else { return spot }
        return spot.with("b", JSON(name.take(40)))
    }

    /// The text after the `#`.
    static func encode(_ spot: JSON) -> String {
        let input = Array(spot.toString().utf8)
        let size = input.count * 2 + 64
        var out = [UInt8](repeating: 0, count: size)
        // COMPRESSION_ZLIB is raw deflate: no zlib header, no check at the end.
        let n = compression_encode_buffer(&out, size, input, input.count, nil, COMPRESSION_ZLIB)
        return Data(out.prefix(n)).base64EncodedString()
            .replacingOccurrences(of: "+", with: "-").replacingOccurrences(of: "/", with: "_").replacingOccurrences(of: "=", with: "")
    }

    /// What the text after the `#` holds: as the page reads it, for the tests.
    static func decode(_ text: String) -> JSON? {
        guard let data = base64url(text) else { return nil }
        let input = Array(data)
        let most = 64 * 1024
        var out = [UInt8](repeating: 0, count: most + 1)
        let n = compression_decode_buffer(&out, most + 1, input, input.count, nil, COMPRESSION_ZLIB)
        // 0 when nothing could be read; more than 64 KiB is refused.
        guard n > 0, n <= most, let spot = try? JSON.parse(Data(out.prefix(n))), spot.fields != nil else { return nil }
        return spot
    }

    /// Base64url, with its padding or without; `+` and `/` belong to the other alphabet.
    private static func base64url(_ text: String) -> Data? {
        if text.contains("+") || text.contains("/") { return nil }
        var plain = text.replacingOccurrences(of: "-", with: "+").replacingOccurrences(of: "_", with: "/")
        if !plain.hasSuffix("=") { plain += String(repeating: "=", count: (4 - plain.utf8.count % 4) % 4) }
        return Data(base64Encoded: plain)
    }

    /// Google's encoded polyline, precision 5.
    static func line(_ points: [LatLon]) -> String {
        var out = ""
        var lat = 0
        var lon = 0
        func write(_ delta: Int) {
            var v = delta < 0 ? ~(delta << 1) : delta << 1
            while v >= 0x20 {
                out.append(Character(Unicode.Scalar(UInt8((0x20 | (v & 0x1f)) + 63))))
                v >>= 5
            }
            out.append(Character(Unicode.Scalar(UInt8(v + 63))))
        }
        for p in points {
            let la = (p.lat * 1e5).roundToInt()
            let lo = (p.lon * 1e5).roundToInt()
            write(la - lat)
            write(lo - lon)
            lat = la
            lon = lo
        }
        return out
    }

    /// The way with fewer points, as it is drawn (Ramer-Douglas-Peucker): within a few meters, and no more than a link may carry.
    static func simplify(_ line: [LatLon], most: Int = 400) -> [LatLon] {
        if line.count <= 2 { return line }
        var tolerance = 3.0
        while true {
            let kept = rdp(line, tolerance)
            if kept.count <= most || tolerance > 5_000 { return kept }
            tolerance *= 2
        }
    }

    private static func rdp(_ line: [LatLon], _ toleranceM: Double) -> [LatLon] {
        let c = cos(line[0].lat * (.pi / 180))
        func x(_ p: LatLon) -> Double { p.lon * 111_320 * c }
        func y(_ p: LatLon) -> Double { p.lat * 110_540 }
        var keep = [Bool](repeating: false, count: line.count)
        keep[0] = true
        keep[line.count - 1] = true
        var stack = [(0, line.count - 1)]
        while let last = stack.popLast() {
            let (a, b) = last
            let ax = x(line[a])
            let ay = y(line[a])
            let dx = x(line[b]) - ax
            let dy = y(line[b]) - ay
            let length = hypot(dx, dy)
            var far = -1
            var farthest = toleranceM
            for i in a + 1..<b {
                let px = x(line[i]) - ax
                let py = y(line[i]) - ay
                let d = length == 0.0 ? hypot(px, py) : abs(px * dy - py * dx) / length
                if d > farthest {
                    far = i
                    farthest = d
                }
            }
            if far >= 0 {
                keep[far] = true
                stack.append((a, far))
                stack.append((far, b))
            }
        }
        return line.enumerated().filter { keep[$0.offset] }.map(\.element)
    }
}
