import Foundation

/// What a building has inside, floor by floor, as OpenStreetMap maps it (Simple Indoor Tagging).
struct IndoorPlan: Hashable {
    var shapes: [IndoorShape]

    /// Its floors, the lowest first: `-1`, `0`, `1`…
    var levels: [String]

    var isEmpty: Bool { shapes.isEmpty }
}

/// One thing of a floor: a room, a corridor, a wall, a door, or a named place in it.
struct IndoorShape: Hashable {
    var kind: Part
    var name: String?

    /// The floors it is on.
    var levels: [String]

    /// Rings for a room, a corridor or a floor; one line for a wall; one point for a door or a place.
    var rings: [[LatLon]]

    /// What a named place is, for its icon.
    var what: Kind? = nil

    enum Part: String, CaseIterable, Hashable {
        case Floor, Room, Corridor, Area, Wall, Door, Place
    }

    var at: LatLon {
        let r = rings[0]
        return r.count == 1 ? r[0] : LatLon(r.sumOf(\.lat) / Double(r.count), r.sumOf(\.lon) / Double(r.count))
    }
}

enum Indoor {
    /// The floors a `level` tag names: `0;1`, `-1;0;2`, `0-2`; `0.0` is `0`.
    static func levels(_ tag: String?) -> [String] {
        (tag ?? "").components(separatedBy: ";").flatMap { part -> [String] in
            let p = part.trimmed
            if let range = Pattern("^(-?\\d+)-(-?\\d+)$").find(p), let a = Int(range.groupValues[1]), let b = Int(range.groupValues[2]) {
                return a <= b ? (a...b).map { String($0) } : []
            }
            if p.isEmpty { return [] }
            return [Double(p).map(level) ?? p]
        }.distinct()
    }

    private static func level(_ v: Double) -> String { v == floor(v) ? String(v.toLong()) : "\(v)" }

    /// The order of floors: by height, those that are not numbers last.
    static func sorted(_ levels: some Collection<String>) -> [String] {
        levels.distinct().sortedWith { x, y in
            let a = Double(x)
            let b = Double(y)
            if (a == nil) != (b == nil) { return a != nil }
            // A total order, which NaN would otherwise break; -0 comes before 0.
            let u = a ?? 0.0
            let v = b ?? 0.0
            let up = u.isTotallyOrdered(belowOrEqualTo: v)
            if up != v.isTotallyOrdered(belowOrEqualTo: u) { return up }
            return x < y
        }
    }

    /// The plan in an answer of Overpass (`out geom tags`).
    static func parse(_ answer: JSON) -> IndoorPlan {
        let shapes = answer["elements"].list.compactMap { e in e.fields.flatMap(shape) }
        return IndoorPlan(shapes: shapes, levels: sorted(shapes.flatMap(\.levels)))
    }

    private static func points(_ geometry: JSON?) -> [LatLon] { geometry.list.compactMap { p in LatLon.of(p["lat"].num, p["lon"].num) } }

    private static func shape(_ e: JSON.Fields) -> IndoorShape? {
        let levels = Indoor.levels(e.text("level"))
        if levels.isEmpty { return nil }
        let indoor = e.text("indoor")
        let name = e.text("name") ?? (indoor == "room" ? e.text("ref") : nil)
        let type = e["type"].content
        let kind = Kind.of(e.text("shop"), e.text("amenity"), e.text("railway"), e.text("public_transport"))
        let what = kind != .Place ? kind : nil
        switch type {
        case "node":
            guard let at = LatLon.of(e["lat"].num, e["lon"].num) else { return nil }
            if indoor == "door" || e.text("door") != nil { return IndoorShape(kind: .Door, name: nil, levels: levels, rings: [[at]]) }
            if let name { return IndoorShape(kind: .Place, name: name, levels: levels, rings: [[at]], what: what) }
            return nil
        case "way":
            let line = points(e["geometry"])
            if line.count < 2 { return nil }
            let part: IndoorShape.Part
            switch indoor {
            case "room": part = .Room
            case "corridor": part = .Corridor
            case "area": part = .Area
            case "level": part = .Floor
            case "wall": part = .Wall
            // A named place drawn as an outline, without saying what kind of indoor space it is.
            default:
                if name == nil { return nil }
                part = .Place
            }
            if part == .Place { return IndoorShape(kind: part, name: name, levels: levels, rings: [[LatLon(line.sumOf(\.lat) / Double(line.count), line.sumOf(\.lon) / Double(line.count))]], what: what) }
            if part != .Wall && line.first != line.last { return nil }
            return IndoorShape(kind: part, name: part != .Wall ? name : nil, levels: levels, rings: [line], what: what)
        case "relation":
            // The outer rings of a room drawn as a multipolygon.
            let rings = e["members"].list.compactMap { m -> [LatLon]? in
                if m["role"].content != "outer" { return nil }
                let ring = points(m["geometry"])
                return ring.count >= 4 && ring.first == ring.last ? ring : nil
            }
            if rings.isEmpty { return nil }
            let part: IndoorShape.Part
            switch indoor {
            case "room": part = .Room
            case "corridor": part = .Corridor
            default: part = .Area
            }
            return IndoorShape(kind: part, name: name, levels: levels, rings: rings, what: what)
        default:
            return nil
        }
    }
}

private extension JSON.Fields {
    func text(_ key: String) -> String? { self["tags"][key].content?.trimmed.orNil }
}
