import Foundation

struct Waypoint: Hashable {
    let name: String
    let position: LatLon
    var created: Int? = nil

    init(_ name: String, _ position: LatLon, _ created: Int? = nil) {
        self.name = name
        self.position = position
        self.created = created
    }
}

/// Favorites as files: a JSON of their own (`favorites.json`), GPX and GeoJSON.
enum Exchange {
    /// Reads any of the three, told apart by their content.
    static func read(_ text: String) throws -> [Waypoint] {
        let t = String(text.drop { "\u{FEFF} \n\r\t".contains($0) })
        if t.hasPrefix("<") { return try gpx(t) }
        guard let root = (try? JSON.parse(t))?.fields else { throw IllegalArgument("not a GPX, GeoJSON or favorites file") }
        if root.contains("favorites") { return json(root) }
        var out = [Waypoint]()
        geoJson(&out, root, nil)
        return out
    }

    /// `favorites.json`: a name, a position and when it was kept.
    private static func json(_ root: JSON.Fields) -> [Waypoint] {
        root["favorites"].list.compactMap { item in
            guard let o = item.fields, let at = o["position"].fields, let position = LatLon.of(at["lat"].num, at["lon"].num) else { return nil }
            return Waypoint(o["name"].str ?? position.decimal(), position, o["created"].content.flatMap { Int($0) })
        }
    }

    static func writeJson(_ points: [Waypoint]) -> String {
        let root: JSON = [
            "version": 1,
            "favorites": .array(points.map { p in ["name": JSON(p.name), "position": ["lat": JSON(p.position.lat), "lon": JSON(p.position.lon)], "created": JSON(p.created ?? 0)] }),
        ]
        return root.pretty() + "\n"
    }

    private static func geoJson(_ out: inout [Waypoint], _ node: JSON.Fields, _ name: String?) {
        func point(_ e: JSON?) -> LatLon? {
            guard case .array? = e else { return nil }
            return LatLon.of(e[1].num, e[0].num)
        }
        switch node["type"].str {
        case "FeatureCollection":
            for feature in node["features"].list { if let f = feature.fields { geoJson(&out, f, nil) } }
        case "Feature":
            let properties = node["properties"].fields
            let title = ["name", "title", "Name"].lazy.compactMap { properties?[$0].str }.first
            if let geometry = node["geometry"].fields { geoJson(&out, geometry, title) }
        case "Point":
            if let p = point(node["coordinates"]) { out.append(Waypoint(name ?? p.decimal(), p)) }
        case "MultiPoint":
            for p in node["coordinates"].list.compactMap(point) { out.append(Waypoint(name ?? p.decimal(), p)) }
        case "GeometryCollection":
            for geometry in node["geometries"].list { if let g = geometry.fields { geoJson(&out, g, name) } }
        default: break
        }
    }

    static func writeGeoJson(_ points: [Waypoint]) -> String {
        let root: JSON = [
            "type": "FeatureCollection",
            "features": .array(points.map { p in
                ["type": "Feature", "properties": ["name": JSON(p.name)], "geometry": ["type": "Point", "coordinates": [JSON(p.position.lon), JSON(p.position.lat)]]]
            }),
        ]
        return root.pretty() + "\n"
    }

    private static func gpx(_ text: String) throws -> [Waypoint] {
        // No document type: nothing is fetched or expanded while reading.
        try require(text.range(of: "<!DOCTYPE", options: .caseInsensitive) == nil, "GPX files with a document type are refused")
        let reader = GpxReader()
        let parser = XMLParser(data: Data(text.utf8))
        parser.shouldProcessNamespaces = true
        parser.shouldResolveExternalEntities = false
        parser.delegate = reader
        guard parser.parse(), reader.isGpx else { throw IllegalArgument("not a GPX file") }
        return reader.out
    }

    /// Takes the points of a GPX file: the `wpt` right under its root, each with its `name`.
    private final class GpxReader: NSObject, XMLParserDelegate {
        var out = [Waypoint]()
        var isGpx = false
        private var depth = 0
        private var at: LatLon?
        private var name: String?
        private var text: String?

        func parser(_ parser: XMLParser, didStartElement element: String, namespaceURI: String?, qualifiedName: String?, attributes: [String: String] = [:]) {
            depth += 1
            if depth == 1 {
                isGpx = element == "gpx"
                if !isGpx { parser.abortParsing() }
            } else if depth == 2, element == "wpt" {
                at = LatLon.of(attributes["lat"].flatMap { Double($0.trimmed) }, attributes["lon"].flatMap { Double($0.trimmed) })
                name = nil
            } else if depth == 3, at != nil, element == "name" {
                text = ""
            }
        }

        func parser(_ parser: XMLParser, foundCharacters string: String) { text? += string }

        func parser(_ parser: XMLParser, foundCDATA block: Data) { text? += String(decoding: block, as: UTF8.self) }

        func parser(_ parser: XMLParser, didEndElement element: String, namespaceURI: String?, qualifiedName: String?) {
            if depth == 3, let text {
                name = text.clean()
                self.text = nil
            } else if depth == 2, let at {
                out.append(Waypoint(name ?? at.decimal(), at))
                self.at = nil
            }
            depth -= 1
        }
    }

    static func writeGpx(_ points: [Waypoint]) -> String {
        var out = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
        out += "<gpx version=\"1.1\" creator=\"BeyondMaps\" xmlns=\"http://www.topografix.com/GPX/1/1\">\n"
        for p in points { out += "  <wpt lat=\"\(p.position.lat)\" lon=\"\(p.position.lon)\">\n    <name>\(escape(p.name))</name>\n  </wpt>\n" }
        return out + "</gpx>\n"
    }

    static func escape(_ text: String) -> String {
        String(String.UnicodeScalarView(text.unicodeScalars.filter { !($0.value < 0x20 || (0x7F...0x9F).contains($0.value)) }))
            .replacingOccurrences(of: "&", with: "&amp;").replacingOccurrences(of: "<", with: "&lt;").replacingOccurrences(of: ">", with: "&gt;")
            .replacingOccurrences(of: "\"", with: "&quot;").replacingOccurrences(of: "'", with: "&apos;")
    }
}
