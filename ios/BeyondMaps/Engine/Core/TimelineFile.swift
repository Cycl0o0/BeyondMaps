import Foundation

/// A line of public transport as it is signed: its name, and its colors.
struct LineSign: Hashable {
    var name: String
    var color: Int?
    var ink: Int?

    init(_ name: String, _ color: Int? = nil, _ ink: Int? = nil) {
        self.name = name
        self.color = color
        self.ink = ink
    }
}

/// What the person, or a file they brought, says about a stretch of time: the name of the place, or how the trip was made.
struct Remark: Hashable {
    var from: Int
    var to: Int
    var at: LatLon?
    var name: String?
    var `where`: String?
    var kind: Kind?
    var travel: Travel?
    var line: LineSign?

    init(_ from: Int, _ to: Int, at: LatLon? = nil, name: String? = nil, where: String? = nil, kind: Kind? = nil, travel: Travel? = nil, line: LineSign? = nil) {
        self.from = from
        self.to = to
        self.at = at
        self.name = name
        self.where = `where`
        self.kind = kind
        self.travel = travel
        self.line = line
    }
}

/// Histories of positions as files: Google Maps' Timeline (the phone's export of Android and of iOS, and the older
/// Takeout archives) and GPX. Read piece by piece: these files can hold ten years.
enum TimelineFile {
    final class Batch {
        let marks: [Mark]
        let remarks: [Remark]

        init(_ marks: [Mark], _ remarks: [Remark]) {
            self.marks = marks
            self.remarks = remarks
        }
    }

    /// Reads any of them, told apart by their content, and hands over what it holds bit by bit.
    static func read(_ source: InputStream, _ each: (Batch) throws -> Void) throws {
        if source.streamStatus == .notOpen { source.open() }
        // A stream does not go back: what is read to tell the files apart is handed on, to be read first.
        var start = [UInt8]()
        var ended = false
        func byte(_ i: Int) throws -> UInt8? {
            while i >= start.count && !ended {
                if let more = try piece(source) { start += more } else { ended = true }
            }
            return start[safe: i]
        }
        var i = 0
        while let c = try byte(i) {
            if c <= 32 { i += 1 } else if c == 0xEF, try byte(i + 1) == 0xBB, try byte(i + 2) == 0xBF { i += 3 } else { break }
        }
        switch try byte(i) {
        case UInt8(ascii: "<"): try gpx(source, start, each)
        case UInt8(ascii: "{"), UInt8(ascii: "["): try google(source, start, each)
        default: throw IllegalArgument("neither JSON nor GPX")
        }
    }

    /// The next bytes of a stream; nil at its end.
    private static func piece(_ stream: InputStream) throws -> [UInt8]? {
        var buffer = [UInt8](repeating: 0, count: 1 << 16)
        let n = stream.read(&buffer, maxLength: buffer.count)
        if n < 0 { throw stream.streamError ?? CocoaError(.fileReadUnknown) }
        if n == 0 { return nil }
        buffer.removeSubrange(n...)
        return buffer
    }

    // ----- Google -----

    private static let LISTS: Set<String> = ["semanticSegments", "rawSignals", "locations", "timelineObjects", ""]

    private static func google(_ reader: InputStream, _ start: [UInt8], _ each: (Batch) throws -> Void) throws {
        var marks = [Mark]()
        var remarks = [Remark]()
        func flush() throws {
            if !marks.isEmpty || !remarks.isEmpty { try each(Batch(marks, remarks)) }
            marks.removeAll()
            remarks.removeAll()
        }
        try elements(reader, LISTS, start) { list, text in
            guard let o = try? JSON.parse(text), o.fields != nil else { return }
            switch list {
            case "locations": if let m = record(o) { marks.append(m) }
            case "rawSignals": if let p = o["position"], p.fields != nil, let m = signal(p) { marks.append(m) }
            case "timelineObjects": takeout(o, &marks, &remarks)
            default: segment(o, &marks, &remarks)
            }
            if marks.count > 4_000 { try flush() }
        }
        try flush()
    }

    /// Finds the arrays named `names` at the top of a JSON document (an array at the very top is named "") and gives the
    /// text of each object in them.
    static func elements(_ reader: InputStream, _ names: Set<String>, _ start: [UInt8] = [], _ each: (String, String) throws -> Void) throws {
        var depth = 0
        var quoted = false
        var escaped = false
        var word = [UInt8]()
        var key = ""
        var list: String? = nil
        var item = [UInt8]()
        // The depth of the objects being collected: 1 in an array at the top, 2 in an array of the top object.
        var inner = 0
        var buffer = start
        while true {
            if buffer.isEmpty {
                guard let piece = try piece(reader) else { break }
                buffer = piece
            }
            for c in buffer {
                let collecting = list != nil && depth > inner
                if collecting { item.append(c) }
                if quoted {
                    if escaped { escaped = false } else if c == UInt8(ascii: "\\") { escaped = true } else if c == UInt8(ascii: "\"") { quoted = false }
                    if !collecting && quoted && depth <= 1 { word.append(c) }
                    continue
                }
                switch c {
                case UInt8(ascii: "\""):
                    quoted = true
                    if !collecting && depth <= 1 { word.removeAll(keepingCapacity: true) }
                case UInt8(ascii: ":"):
                    if depth == 1 && !collecting { key = String(decoding: word, as: UTF8.self) }
                case UInt8(ascii: "{"), UInt8(ascii: "["):
                    if c == UInt8(ascii: "[") && list == nil && (depth == 0 || depth == 1) {
                        let name = depth == 0 ? "" : key
                        if names.contains(name) {
                            list = name
                            inner = depth + 1
                        }
                    } else if c == UInt8(ascii: "{") && list != nil && depth == inner {
                        item.removeAll(keepingCapacity: true)
                        item.append(c)
                    }
                    depth += 1
                case UInt8(ascii: "}"), UInt8(ascii: "]"):
                    depth -= 1
                    if let name = list {
                        if c == UInt8(ascii: "}") && depth == inner { try each(name, String(decoding: item, as: UTF8.self)) } else if c == UInt8(ascii: "]") && depth == inner - 1 { list = nil }
                    }
                default:
                    break
                }
            }
            buffer = []
        }
        if depth != 0 { throw IllegalArgument("the file is cut short") }
    }

    private static func time(_ e: JSON?) -> Int? { e.content.flatMap { t in Instant.parse(t)?.toEpochMilli() ?? Int(t) } }

    /// `51.5074°, -0.1278°`, `geo:51.5074,-0.1278`.
    private static func point(_ e: JSON?) -> LatLon? {
        guard let text = e.content ?? e["latLng"].content ?? e["LatLng"].content else { return nil }
        let parts = text.dropping(prefix: "geo:").replacingOccurrences(of: "°", with: "").components(separatedBy: ",")
        return LatLon.of(parts[safe: 0].flatMap { Double($0.trimmed) }, parts[safe: 1].flatMap { Double($0.trimmed) })
    }

    private static func e7(_ e: JSON?, _ lat: String = "latitudeE7", _ lon: String = "longitudeE7") -> LatLon? { LatLon.of(e[lat].num.map { $0 / 1e7 }, e[lon].num.map { $0 / 1e7 }) }

    /// One line of an old archive's `Records.json`.
    private static func record(_ o: JSON) -> Mark? {
        guard let at = e7(o), let time = time(o["timestamp"]) ?? time(o["timestampMs"]) else { return nil }
        return Mark(time, at, accuracyM: o["accuracy"].num, altitudeM: o["altitude"].num, speed: o["velocity"].num)
    }

    private static func signal(_ p: JSON) -> Mark? {
        guard let time = time(p["timestamp"]), let at = point(p["LatLng"] ?? p["latLng"]) else { return nil }
        return Mark(time, at, accuracyM: p["accuracyMeters"].num, altitudeM: p["altitudeMeters"].num, speed: p["speedMetersPerSecond"].num)
    }

    private static func visit(_ from: Int, _ to: Int, _ at: LatLon, _ name: String?, _ where: String?, _ marks: inout [Mark], _ remarks: inout [Remark]) {
        if to <= from { return }
        marks.append(Mark(from, at, accuracyM: 15))
        // A position now and then: the visit stays whole next to what else was recorded.
        var t = from + 10 * 60_000
        while t < to - 5 * 60_000 {
            marks.append(Mark(t, at, accuracyM: 15))
            t += 30 * 60_000
        }
        marks.append(Mark(to, at, accuracyM: 15))
        if name.clean() != nil { remarks.append(Remark(from, to, at: at, name: name.clean(), where: `where`.clean())) }
    }

    /// A segment of the phone's export, as Android (`latLng` objects) or iOS (`geo:` texts) writes it.
    private static func segment(_ o: JSON, _ marks: inout [Mark], _ remarks: inout [Remark]) {
        guard let from = time(o["startTime"]), let to = time(o["endTime"]) else { return }
        if let v = o["visit"], let at = point(v["topCandidate"]["placeLocation"]) { visit(from, to, at, nil, nil, &marks, &remarks) }
        if let a = o["activity"] {
            if let at = point(a["start"]) { marks.append(Mark(from, at, accuracyM: 20)) }
            if let at = point(a["end"]) { marks.append(Mark(to, at, accuracyM: 20)) }
            if let travel = travel(a["topCandidate"]["type"].content) { remarks.append(Remark(from, to, travel: travel)) }
        }
        for p in o["timelinePath"].list {
            guard let at = point(p["point"]) else { continue }
            guard let t = time(p["time"]) ?? p["durationMinutesOffsetFromStartTime"].num.map({ from + ($0 * 60_000).toLong() }) else { continue }
            marks.append(Mark(t, at, accuracyM: 20))
        }
    }

    /// An entry of an old archive's monthly files, which hold the names of places.
    private static func takeout(_ o: JSON, _ marks: inout [Mark], _ remarks: inout [Remark]) {
        func span(_ e: JSON?) -> (Int, Int)? {
            let d = e["duration"]
            guard let start = time(d["startTimestamp"]) ?? time(d["startTimestampMs"]), let end = time(d["endTimestamp"]) ?? time(d["endTimestampMs"]) else { return nil }
            return (start, end)
        }
        if let v = o["placeVisit"] {
            guard let (from, to) = span(v) else { return }
            let place = v["location"]
            if let at = e7(place) { visit(from, to, at, place["name"].content, place["address"].content?.replacingOccurrences(of: "\n", with: " "), &marks, &remarks) }
        }
        if let a = o["activitySegment"] {
            guard let (from, to) = span(a) else { return }
            if let at = e7(a["startLocation"]) { marks.append(Mark(from, at, accuracyM: 20)) }
            let raw = a["simplifiedRawPath"]["points"].list
            for p in raw {
                guard let time = time(p["timestamp"]) ?? time(p["timestampMs"]), let at = e7(p, "latE7", "lngE7") else { continue }
                marks.append(Mark(time, at, accuracyM: p["accuracyMeters"].num))
            }
            if raw.isEmpty {
                // The way without its times: spread evenly.
                let way = a["waypointPath"]["waypoints"].list.compactMap { e7($0, "latE7", "lngE7") }
                for (i, p) in way.enumerated() { marks.append(Mark(from + (to - from) * (i + 1) / (way.count + 1), p, accuracyM: 30)) }
            }
            if let at = e7(a["endLocation"]) { marks.append(Mark(to, at, accuracyM: 20)) }
            if let travel = travel(a["activityType"].content) { remarks.append(Remark(from, to, travel: travel)) }
        }
    }

    private static func travel(_ type: String?) -> Travel? {
        switch type?.uppercased().replacingOccurrences(of: " ", with: "_") {
        case "WALKING", "ON_FOOT", "HIKING": .Walk
        case "RUNNING": .Run
        case "CYCLING", "ON_BICYCLE": .Cycle
        case "IN_PASSENGER_VEHICLE", "IN_VEHICLE", "IN_ROAD_VEHICLE", "MOTORCYCLING", "IN_TAXI": .Drive
        case "IN_BUS", "IN_TRAM", "IN_SUBWAY", "IN_TRAIN", "IN_RAIL_VEHICLE", "IN_FERRY", "IN_CABLECAR", "IN_FUNICULAR", "IN_GONDOLA_LIFT": .Transit
        case "FLYING": .Plane
        default: nil
        }
    }

    // ----- GPX -----

    private static let POINT = Pattern("(?s)<(?:\\w+:)?(trkpt|rtept|wpt)\\s([^>]*?)(/>|>(.*?)</(?:\\w+:)?\\1>)")
    private static let ATTRIBUTE = Pattern("(lat|lon)\\s*=\\s*[\"']([^\"']+)[\"']")
    private static let TIME = Pattern("<(?:\\w+:)?time>\\s*([^<]+?)\\s*<")
    private static let HEIGHT = Pattern("<(?:\\w+:)?ele>\\s*([^<]+?)\\s*<")
    private static let NAME = Pattern("<(?:\\w+:)?name>\\s*(?:<!\\[CDATA\\[)?([^<\\]]+)")
    private static let UNTIL = Pattern("<(?:\\w+:)?until>\\s*([^<]+?)\\s*<")
    private static let TRAVEL = Pattern("<(?:\\w+:)?travel>\\s*([^<]+?)\\s*<")

    /// Recorded points with their times; waypoints with a beginning and an end are visits with a name.
    private static func gpx(_ reader: InputStream, _ start: [UInt8], _ each: (Batch) throws -> Void) throws {
        var bytes = start
        while let more = try piece(reader) { bytes += more }
        let text = String(decoding: bytes, as: UTF8.self)
        try require(text.range(of: "<!DOCTYPE", options: .caseInsensitive) == nil, "GPX files with a document type are refused")
        try require(text.contains("<gpx") || text.contains(":gpx"), "not a GPX file")
        var marks = [Mark]()
        var remarks = [Remark]()
        for m in POINT.findAll(text) {
            let (kind, attributes, body) = (m.groupValues[1], m.groupValues[2], m.groupValues[4])
            let `where` = Dictionary(ATTRIBUTE.findAll(attributes).map { ($0.groupValues[1], Double($0.groupValues[2])) }, uniquingKeysWith: { _, last in last })
            guard let at = LatLon.of(`where`["lat"] ?? nil, `where`["lon"] ?? nil) else { continue }
            guard let time = TIME.find(body).flatMap({ Instant.parse($0.groupValues[1]) })?.toEpochMilli() else { continue }
            if kind == "wpt" {
                guard let until = UNTIL.find(body).flatMap({ Instant.parse($0.groupValues[1]) })?.toEpochMilli() else { continue }
                let travel = TRAVEL.find(body).flatMap { Travel(rawValue: $0.groupValues[1]) }
                remarks.append(Remark(time, until, at: at, name: travel == nil ? NAME.find(body).map { $0.groupValues[1].unescaped() }.clean() : nil, travel: travel))
            } else { marks.append(Mark(time, at, altitudeM: HEIGHT.find(body).flatMap { Double($0.groupValues[1]) })) }
        }
        for part in marks.chunked(4_000) { try each(Batch(part, [])) }
        if !remarks.isEmpty { try each(Batch([], remarks)) }
    }

    /// Writes a history as GPX: one track a day, and the named places with when one was there.
    final class GpxWriter {
        private let out: OutputStream
        private var open = false

        // What is written goes out in large pieces, not line by line.
        private var pending = [UInt8]()

        init(_ out: OutputStream) throws {
            self.out = out
            if out.streamStatus == .notOpen { out.open() }
            try write("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<gpx version=\"1.1\" creator=\"BeyondMaps\" xmlns=\"http://www.topografix.com/GPX/1/1\" xmlns:beyond=\"urn:beyondmaps\">\n")
        }

        /// Waypoints come before the tracks in a GPX file.
        func remark(_ r: Remark, _ at: LatLon) throws {
            try require(!open, "Check failed.")
            try write(String(format: "  <wpt lat=\"%.6f\" lon=\"%.6f\">", locale: .ROOT, at.lat, at.lon) + "<time>\(Instant.ofEpochMilli(r.from).toString())</time>")
            if let name = r.name { try write("<name>\(Exchange.escape(name))</name>") }
            try write("<extensions><beyond:until>\(Instant.ofEpochMilli(r.to).toString())</beyond:until>\(r.travel.map { "<beyond:travel>\($0.rawValue)</beyond:travel>" } ?? "")</extensions></wpt>\n")
        }

        func track(_ name: String, _ marks: [Mark]) throws {
            open = true
            try write("  <trk><name>\(Exchange.escape(name))</name><trkseg>\n")
            for m in marks {
                try write(String(format: "    <trkpt lat=\"%.6f\" lon=\"%.6f\">", locale: .ROOT, m.at.lat, m.at.lon))
                if let altitude = m.altitudeM { try write(String(format: "<ele>%.1f</ele>", locale: .ROOT, altitude)) }
                try write("<time>\(Instant.ofEpochMilli(m.time).toString())</time></trkpt>\n")
            }
            try write("  </trkseg></trk>\n")
        }

        func close() throws {
            try write("</gpx>\n")
            try flush()
        }

        private func write(_ text: String) throws {
            pending += text.utf8
            if pending.count >= 1 << 16 { try flush() }
        }

        private func flush() throws {
            var at = 0
            while at < pending.count {
                let n = pending[at...].withUnsafeBufferPointer { out.write($0.baseAddress!, maxLength: $0.count) }
                if n <= 0 { throw out.streamError ?? CocoaError(.fileWriteUnknown) }
                at += n
            }
            pending.removeAll(keepingCapacity: true)
        }
    }
}

private extension String {
    func unescaped() -> String {
        replacingOccurrences(of: "&lt;", with: "<").replacingOccurrences(of: "&gt;", with: ">").replacingOccurrences(of: "&quot;", with: "\"")
            .replacingOccurrences(of: "&apos;", with: "'").replacingOccurrences(of: "&amp;", with: "&")
    }
}
