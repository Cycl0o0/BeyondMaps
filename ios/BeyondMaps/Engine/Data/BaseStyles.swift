import Foundation

final class Keys {
    let mapbox: String
    let here: String
    let tomtom: String
    let esri: String

    init(_ mapbox: String, _ here: String, _ tomtom: String, _ esri: String) {
        self.mapbox = mapbox
        self.here = here
        self.tomtom = tomtom
        self.esri = esri
    }
}

/// Why a base map cannot be shown: its service has no key, Mapbox's token is not there for the software that draws it, or
/// its style is not in this build, which cannot fetch it.
enum Lack { case Key, Token, Style }

/// The official vector styles of HERE, TomTom and Esri, which the Mapbox renderer draws like its own: HERE "Berlin",
/// TomTom "street light / dark", "ArcGIS Navigation", each by day and by night.
final class BaseStyles {
    private let http: Http
    private let keys: Keys
    private let language: () -> String
    private let asset: (String) throws -> String

    /// The base maps this build offers (`maps` in local.properties), the first being the one to fall back on.
    let offered: [BaseMap]

    /// Where a style the app fetched by itself is kept; nil for an app that fetches none.
    private let kept: URL?
    private var cache: [String: String] = [:]

    init(_ http: Http, _ keys: Keys, language: @escaping () -> String, asset: @escaping (String) throws -> String, offered: [BaseMap] = BaseMap.allCases, kept: URL? = nil) {
        self.http = http
        self.keys = keys
        self.language = language
        self.asset = asset
        self.offered = offered
        self.kept = kept
    }

    /// HERE's style is not this project's to hand on: a build has it only when it was fetched (`:app:hereStyle`).
    private lazy var hereStyle: Bool = (try? asset(String(format: BaseStyles.HERE_STYLE, "day"))) != nil

    /// Mapbox's SDK draws every base map, and makes no map at all without Mapbox's token: with the key of another service
    /// alone, its map waits for that token too.
    var starts: Bool { !keys.mapbox.isEmpty }

    /// No base map of this build has what it takes: there is nothing to draw.
    var none: Bool { !offered.contains(where: available) }

    /// The base map drawn for the one that was chosen: itself when the build offers it and it lacks nothing, else the first
    /// that does. With none, Mapbox's, which stays empty.
    func shown(_ chosen: BaseMap) -> BaseMap { available(chosen) ? chosen : offered.first(where: available) ?? .Mapbox }

    /// What a base map lacks to be shown; nil when it lacks nothing.
    func lack(_ base: BaseMap) -> Lack? {
        let key = switch base {
        case .Mapbox: keys.mapbox
        case .Here: keys.here
        case .TomTom: keys.tomtom
        case .Esri: keys.esri
        }
        if key.isEmpty { return .Key }
        if !starts { return .Token }
        // Without it in the build, the app asks HERE for it with the key it has, where it has a place to keep it.
        if base == .Here && !hereStyle && kept == nil { return .Style }
        return nil
    }

    func available(_ base: BaseMap) -> Bool { offered.contains(base) && lack(base) == nil }

    /// What must be written on the map for each service. Mapbox's own logo and notice are drawn by its SDK.
    func credit(_ base: BaseMap, _ view: MapView) -> String? {
        switch base {
        case .Mapbox: nil
        case .Here: "© \(Calendar.current.component(.year, from: Date())) HERE"
        case .TomTom: "© TomTom © OpenStreetMap"
        case .Esri: view == .Satellite ? "Powered by Esri · Vantor, Earthstar Geographics" : "Powered by Esri · TomTom, Garmin, © OpenStreetMap"
        }
    }

    func json(_ base: BaseMap, _ view: MapView, _ dark: Bool) async throws -> String {
        let key = "\(base)-\(view == .Satellite)-\(dark)-\(language())"
        if let style = cache[key] { return style }
        let style: JSON = switch base {
        case .Mapbox: throw ServiceException(.BadRequest, "Mapbox")
        case .Here: view == .Satellite ? try hereSatellite() : try await here(dark)
        case .TomTom: try await tomtom(view, dark)
        case .Esri: try await esri(view, dark)
        }
        let text = style.toString()
        cache[key] = text
        return text
    }

    private func fetch(_ source: String, _ url: String, _ query: Query, _ key: String) async throws -> JSON.Fields {
        if key.isEmpty { throw ServiceException(.NoKey, source) }
        guard let style = try await http.json(source, Http.get(url, query), secret: key).fields else { throw ServiceException(.BadAnswer, source) }
        return style
    }

    /// The style and its font come with the app: HERE serves them from an address of its own (assets.vector.hereapi.com)
    /// that lists of trackers block. Only the tiles are asked for. The style is HERE's own: the build fetches it
    /// (`:app:hereStyle`). An app built without it asks that address once, with the key it has, and keeps the answer.
    private func here(_ dark: Bool) async throws -> JSON {
        if keys.here.isEmpty { throw ServiceException(.NoKey, "HERE") }
        let text = try await hereStyle(dark ? "night" : "day")
        let read = try? JSON.parse(text.replacingOccurrences(of: "{key}", with: keys.here).replacingOccurrences(of: "name:en", with: "name:\(language())"))
        guard let style = read, style.fields != nil else { throw ServiceException(.BadAnswer, "HERE") }
        // Its tiles with the key, wherever the style left it out; its letters from the app.
        let keyed = rewrite(style) { url in url.contains("hereapi.com/") && url.range(of: "apikey=", options: .caseInsensitive) == nil ? url + (url.contains("?") ? "&" : "?") + "apikey=\(keys.here)" : url }
        return keyed.with("glyphs", JSON("asset://here/fonts/{fontstack}/{range}.pbf"))
    }

    /// HERE's style by day or by night: the build's, else the one kept, else HERE's answer, kept without the key.
    private func hereStyle(_ light: String) async throws -> String {
        let name = String(format: BaseStyles.HERE_STYLE, light)
        if let style = try? asset(name) { return style }
        guard let file = kept?.appendingPathComponent(name) else { throw ServiceException(.NotFound, "HERE") }
        if let text = try? String(contentsOf: file, encoding: .utf8), text.drop(while: \.isWhitespace).hasPrefix("{") { return text }
        let style = try await http.text("HERE", Http.get("https://assets.vector.hereapi.com/styles/berlin/\(light)/mapbox/tilezen", ["apikey": keys.here]), secret: keys.here)
        if !style.drop(while: \.isWhitespace).hasPrefix("{") { throw ServiceException(.BadAnswer, "HERE") }
        let text = style.replacingOccurrences(of: keys.here, with: "{key}")
        // Drawn this once, and asked for again the next time, when it cannot be kept.
        try? FileManager.default.createDirectory(at: file.deletingLastPathComponent(), withIntermediateDirectories: true)
        try? text.write(to: file, atomically: true, encoding: .utf8)
        return text
    }

    private func hereSatellite() throws -> JSON {
        if keys.here.isEmpty { throw ServiceException(.NoKey, "HERE") }
        let tiles = "https://maps.hereapi.com/v3/base/mc/{z}/{x}/{y}/jpeg?style=explore.satellite.day&size=512&scale=2&lang=\(language())&apiKey=\(keys.here)"
        return try JSON.parse(#"{"version":8,"sources":{"here":{"type":"raster","tiles":["\#(tiles)"],"tileSize":256,"maxzoom":19}},"layers":[{"id":"here","type":"raster","source":"here"}]}"#)
    }

    private func tomtom(_ view: MapView, _ dark: Bool) async throws -> JSON {
        let map = view == .Satellite ? "basic_street-satellite" : dark ? "basic_street-dark" : "basic_street-light"
        let style = try await fetch("TomTom", "https://api.tomtom.com/maps/orbis/assets/styles/0.*/style.json", ["apiVersion": "1", "map": map, "key": keys.tomtom], keys.tomtom)
        // Its addresses come without the key.
        return rewrite(.object(style)) { url in url.contains("api.tomtom.com/") && !url.contains("key=") ? url + (url.contains("?") ? "&" : "?") + "key=\(keys.tomtom)" : url }
    }

    private func esri(_ view: MapView, _ dark: Bool) async throws -> JSON {
        let name = view == .Satellite ? "imagery" : dark ? "navigation-night" : "navigation"
        let style = try await fetch("Esri", "https://basemapstyles-api.arcgis.com/arcgis/rest/services/styles/v2/styles/arcgis/\(name)", ["language": language(), "token": keys.esri], keys.esri)
        // Its sources are ArcGIS services, which only answer ArcGIS software: they are named by their tiles instead.
        var sources = JSON.Fields()
        for (id, source) in style["sources"]?.fields ?? JSON.Fields() {
            guard let o = source.fields else { continue }
            let url = o["url"].content ?? o["tiles"][0].content ?? ""
            let root = url.before("/tile/").before("?").trimmingSuffix("/")
            let vector = o["type"].content == "vector"
            var made = JSON.Fields()
            for (k, v) in o where k != "url" && k != "tiles" { made[k] = v }
            made["tiles"] = JSON([JSON("\(root)/tile/{z}/{y}/{x}\(vector ? ".pbf" : "")?token=\(keys.esri)")])
            if !o.contains("maxzoom") { made["maxzoom"] = JSON(vector ? 16 : 19) }
            sources[id] = .object(made)
        }
        var whole = style
        whole["sources"] = .object(sources)
        return .object(whole)
    }

    private func rewrite(_ e: JSON, _ change: (String) -> String) -> JSON {
        switch e {
        case .object(let fields): .object(JSON.Fields(fields.map { ($0.key, rewrite($0.value, change)) }))
        case .array(let list): .array(list.map { rewrite($0, change) })
        case .string(let text): text.hasPrefix("https://") ? .string(change(text)) : e
        default: e
        }
    }

    /// Where the build keeps HERE's style, by day and by night.
    private static let HERE_STYLE = "here/berlin-%@.json"

    /// Whether what Mapbox's SDK says of a style it could not load is Mapbox turning the token down.
    static func refusal(_ message: String) -> Bool { Pattern("HTTP status code 40[13]\\b").containsMatchIn(message) }
}

private extension String {
    /// Without the characters `c` at its end.
    func trimmingSuffix(_ c: Character) -> String {
        var s = self
        while s.last == c { s.removeLast() }
        return s
    }
}
