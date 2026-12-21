import Foundation

/// What a map link points at: a position, a text to search for, or both; and whether it asks for the way there.
struct LinkTarget: Hashable, Copying {
    var position: LatLon? = nil
    var zoom: Double? = nil

    /// A name for the position, or what to search for when there is none.
    var query: String? = nil
    var directions = false
    var mode: TravelMode? = nil

    /// Where the way starts, when the link says so.
    var from: String? = nil
}

/// The links other map apps share: `geo:`, Google Maps, Apple Maps and OpenStreetMap read and written; Waze, HERE WeGo and Plus Codes read.
enum Links {
    enum Style: String, CaseIterable, Hashable {
        case Google, Apple, OpenStreetMap, Geo

        var label: String {
            switch self {
            case .Google: "Google Maps"
            case .Apple: "Apple Maps"
            case .OpenStreetMap: "OpenStreetMap"
            case .Geo: "geo:"
            }
        }
    }

    static func write(_ style: Style, _ at: LatLon, _ name: String?, zoom: Double = 17.0) -> String {
        let lat = trim(at.lat)
        let lon = trim(at.lon)
        let z = zoom.roundToInt().clamped(1, 19)
        switch style {
        case .Google: return "https://www.google.com/maps/search/?api=1&query=\(lat)%2C\(lon)"
        case .Apple: return "https://maps.apple.com/?ll=\(lat),\(lon)" + (name.map { "&q=\(encode($0))" } ?? "") + "&z=\(z)"
        case .OpenStreetMap: return "https://www.openstreetmap.org/?mlat=\(lat)&mlon=\(lon)#map=\(z)/\(lat)/\(lon)"
        case .Geo: return "geo:\(lat),\(lon)?q=\(lat),\(lon)" + (name.map { "(\(encode($0)))" } ?? "")
        }
    }

    /// Short links, which have to be opened once to know where they lead.
    static func isShort(_ text: String) -> Bool {
        guard let url = Url.parse(text) else { return false }
        return url.host == "maps.app.goo.gl" || url.host == "maps.apple" || (url.host == "goo.gl" && url.path.hasPrefix("/maps"))
    }

    /// The first link in a shared text, which often comes with the name of the place above it.
    static func find(_ text: String) -> String? { Pattern("(?:https?://|geo:|google\\.navigation:)\\S+").find(text)?.value }

    static func parse(_ text: String) -> LinkTarget? {
        let t = text.trimmed
        let lower = t.lowercased(with: .ROOT)
        if lower.hasPrefix("geo:") { return geo(String(t.dropFirst(4))) }
        if lower.hasPrefix("google.navigation:") { return navigation(String(t.dropFirst("google.navigation:".count))) }
        guard let url = Url.parse(t) else { return nil }
        let host = url.host.dropping(prefix: "www.")
        let found: LinkTarget?
        if host == "maps.apple.com" || host == "maps.apple" {
            found = apple(url)
        } else if host == "openstreetmap.org" || host == "osm.org" {
            found = osm(url)
        } else if host == "waze.com" || host == "ul.waze.com" {
            found = waze(url)
        } else if host == "wego.here.com" || host == "share.here.com" {
            found = here(url)
        } else if host == "plus.codes" {
            found = Grids.fromPlusCode(url.path.trimmingCharacters(in: CharacterSet(charactersIn: "/"))).map { LinkTarget(position: $0) }
        } else if host.hasPrefix("maps.google.") || (host.hasPrefix("google.") && url.path.hasPrefix("/maps")) {
            found = google(url)
        } else {
            found = nil
        }
        guard let target = found else { return nil }
        return target.position != nil || target.query != nil ? target : nil
    }

    private final class Url {
        let host: String
        let path: String
        let query: [(String, String)]
        let fragment: String
        let full: String

        init(_ host: String, _ path: String, _ query: [(String, String)], _ fragment: String, _ full: String) {
            self.host = host
            self.path = path
            self.query = query
            self.fragment = fragment
            self.full = full
        }

        subscript(name: String) -> String? { query.first { $0.0 == name }?.1.trimmed.orNil }

        static func parse(_ text: String) -> Url? {
            guard let match = Pattern("^https?://([^/?#]+)([^?#]*)(?:\\?([^#]*))?(?:#(.*))?$", ignoreCase: true).find(text.trimmed) else { return nil }
            let (host, path, query, fragment) = (match.groupValues[1], match.groupValues[2], match.groupValues[3], match.groupValues[4])
            return Url(host.lowercased(with: .ROOT).before(":"), path, Links.pairs(query), fragment, text.trimmed)
        }
    }

    private static func pairs(_ query: String) -> [(String, String)] {
        query.components(separatedBy: "&").filter { !$0.isEmpty }
            .map { (decode($0.before("=")), decode($0.after("=", or: ""))) }
    }

    private static func decode(_ text: String) -> String {
        // `+` for a space, `%C3%A9` for `é`, as forms write them; a broken `%` leaves the text as it was.
        let chars = Array(text.unicodeScalars)
        var out = String.UnicodeScalarView()
        var i = 0
        while i < chars.count {
            if chars[i] == "+" {
                out.append(" ")
                i += 1
            } else if chars[i] == "%" {
                var bytes = [UInt8]()
                while i + 2 < chars.count, chars[i] == "%" {
                    guard let v = Int("\(chars[i + 1])\(chars[i + 2])", radix: 16), v >= 0 else { return text }
                    bytes.append(UInt8(v))
                    i += 3
                }
                if i < chars.count, chars[i] == "%" { return text }
                out.append(contentsOf: String(decoding: bytes, as: UTF8.self).unicodeScalars)
            } else {
                out.append(chars[i])
                i += 1
            }
        }
        return String(out)
    }

    private static func encode(_ text: String) -> String {
        // Letters, digits and `.-*_` stay, a space is `+`: as forms write them.
        (text.addingPercentEncoding(withAllowedCharacters: CharacterSet(charactersIn: "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789.-*_ ")) ?? text)
            .replacingOccurrences(of: " ", with: "+")
    }

    private static func trim(_ v: Double) -> String {
        var text = String(format: "%.6f", locale: .ROOT, v)
        while text.hasSuffix("0") { text.removeLast() }
        while text.hasSuffix(".") { text.removeLast() }
        return text
    }

    private static func geo(_ rest: String) -> LinkTarget? {
        let coordinates = rest.before("?").before(";").components(separatedBy: ",")
        var target = LinkTarget(position: LatLon.of(coordinates[safe: 0].flatMap { Double($0.trimmed) }, coordinates[safe: 1].flatMap { Double($0.trimmed) }))
        for (key, value) in pairs(rest.after("?", or: "")) {
            switch key {
            case "z":
                target = target.copy { $0.zoom = Double(value) }
            case "q":
                if !value.isBlank {
                    // `0,0` with a query means that there is no position.
                    if target.position == LatLon(0.0, 0.0) { target = target.copy { $0.position = nil } }
                    target = target.with(value)
                }
            default:
                break
            }
        }
        return target.position != nil || target.query != nil ? target : nil
    }

    /// `google.navigation:q=…&mode=d`: what apps send to start the way somewhere.
    private static func navigation(_ rest: String) -> LinkTarget? {
        let query = pairs(rest.dropping(prefix: "//").dropping(prefix: "?"))
        guard let to = query.first(where: { $0.0 == "q" })?.1 ?? query.first(where: { $0.0 == "ll" })?.1 else { return nil }
        return LinkTarget(directions: true, mode: mode(query.first { $0.0 == "mode" }?.1)).with(to)
    }

    private static func mode(_ text: String?) -> TravelMode? {
        switch text?.lowercased(with: .ROOT) {
        case "d", "driving", "car": .Drive
        case "w", "walking", "walk": .Walk
        case "b", "bicycling", "cycling", "c": .Cycle
        case "r", "transit": .Transit
        default: nil
        }
    }

    private static func google(_ url: Url) -> LinkTarget {
        var target = LinkTarget()
        let segments = url.path.components(separatedBy: "/")
        // The view (`@lat,lon,15z`), then the place itself (`!3dLAT!4dLON`), which wins.
        if let view = segments.first(where: { $0.hasPrefix("@") }) {
            let at = view.dropFirst().components(separatedBy: ",")
            target = target.copy {
                $0.position = LatLon.of(at[safe: 0].flatMap { Double($0) }, at[safe: 1].flatMap { Double($0) })
                $0.zoom = at[safe: 2].flatMap { $0.hasSuffix("z") ? Double($0.dropLast()) : nil }
            }
        }
        let lat = Pattern("!3d(-?[0-9.]+)").findAll(url.full).last.flatMap { Double($0.groupValues[1]) }
        let lon = Pattern("!4d(-?[0-9.]+)").findAll(url.full).last.flatMap { Double($0.groupValues[1]) }
        if let at = LatLon.of(lat, lon) { target = target.copy { $0.position = at } }
        var place: String? = nil
        if let i = segments.firstIndex(of: "place"), let next = segments[safe: i + 1], !next.isEmpty, !next.hasPrefix("@") { place = decode(next) }
        if let place {
            if target.position == nil {
                target = target.with(place)
            } else if LatLon.parse(place) == nil {
                target = target.copy { $0.query = place.clean() }
            }
        }
        if let dir = segments.firstIndex(of: "dir") {
            let stops = segments.drop(dir + 1).prefix { !$0.hasPrefix("@") && !$0.hasPrefix("data=") }.map(decode).filter { !$0.isBlank }
            let to = url["destination"] ?? stops.last
            target = LinkTarget(directions: true, mode: mode(url["travelmode"]), from: url["origin"] ?? stops.dropLast().first)
            if let to { target = target.with(to) }
            return target
        }
        for name in ["query", "q", "daddr", "destination", "ll"] {
            if target.position != nil { break }
            if let value = url[name] { target = target.with(value).copy { $0.directions = name == "daddr" } }
        }
        return target
    }

    private static func apple(_ url: Url) -> LinkTarget {
        var target = LinkTarget(zoom: url["z"].flatMap { Double($0) })
        if let to = url["daddr"] ?? url["destination"] {
            let way = target.copy {
                $0.directions = true
                $0.mode = mode(url["dirflg"] ?? url["mode"])
                $0.from = url["saddr"] ?? url["source"]
            }
            return way.with(to)
        }
        for name in ["coordinate", "ll", "sll", "center"] {
            if let at = url[name].flatMap(LatLon.parse) { target = target.copy { $0.position = at } }
            if target.position != nil { break }
        }
        for name in ["q", "name", "address"] {
            guard let value = url[name] else { continue }
            target = target.position != nil ? target.copy { $0.query = value.clean() } : target.with(value)
            break
        }
        return target
    }

    /// `waze.com/ul?ll=…&navigate=yes`
    private static func waze(_ url: Url) -> LinkTarget {
        guard let to = url["ll"] ?? url["latlng"] ?? url["to"]?.dropping(prefix: "ll.") ?? url["q"] else { return LinkTarget() }
        return LinkTarget(query: url["ll"] != nil ? url["q"] : nil, directions: url["navigate"] == "yes" || url["to"] != nil, mode: url["navigate"] == "yes" ? .Drive : nil).with(to)
    }

    /// `share.here.com/l/lat,lon,Name`, `wego.here.com/directions/mix/From:lat,lon/To:lat,lon`, `?map=lat,lon,zoom`.
    private static func here(_ url: Url) -> LinkTarget {
        func point(_ text: String) -> LinkTarget? {
            let parts = text.afterLast(":").components(separatedBy: ",")
            guard let at = LatLon.of(parts[safe: 0].flatMap { Double($0.trimmed) }, parts[safe: 1].flatMap { Double($0.trimmed) }) else { return nil }
            return LinkTarget(position: at, query: parts[safe: 2].map(decode).clean() ?? decode(text.contains(":") ? text.beforeLast(":") : "").clean())
        }
        let segments = url.path.components(separatedBy: "/").filter { !$0.isEmpty }
        let way = segments.first == "directions" || segments.first == "r"
        if let found = segments.last.flatMap(point) { return found.copy { $0.directions = way } }
        guard let view = url["map"]?.components(separatedBy: ",") else { return LinkTarget() }
        return LinkTarget(position: LatLon.of(view[safe: 0].flatMap { Double($0) }, view[safe: 1].flatMap { Double($0) }), zoom: view[safe: 2].flatMap { Double($0) })
    }

    private static func osm(_ url: Url) -> LinkTarget {
        var target = LinkTarget()
        if let at = url["route"]?.components(separatedBy: ";").last.flatMap(LatLon.parse) { return LinkTarget(position: at, directions: true) }
        if let map = url.fragment.components(separatedBy: "&").first(where: { $0.hasPrefix("map=") }) {
            let view = map.dropFirst(4).components(separatedBy: "/").map { Double($0) }
            target = LinkTarget(position: LatLon.of(view[safe: 1] ?? nil, view[safe: 2] ?? nil), zoom: view[safe: 0] ?? nil)
        }
        // A marker is the point itself.
        if let at = LatLon.of(url["mlat"].flatMap { Double($0) }, url["mlon"].flatMap { Double($0) }) { target = target.copy { $0.position = at } }
        if target.position == nil, let query = url["query"] { target = target.with(query) }
        return target
    }
}

private extension LinkTarget {
    /// Coordinates, with or without a label (`lat,lon(Label)`), else a text to search for.
    func with(_ value: String) -> LinkTarget {
        let at = LatLon.parse(value.before("("))
        var label = value.after("(", or: "")
        while label.hasSuffix(")") { label.removeLast() }
        if let at { return copy { $0.position = at; $0.query = label.clean() ?? query } }
        return copy { $0.query = value.clean() ?? query }
    }
}
