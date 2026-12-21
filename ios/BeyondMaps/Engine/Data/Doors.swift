import Foundation

/// A service that wants a key, by the name of its door at a site that asks in the app's place.
enum Door: String, CaseIterable, Hashable {
    case Mapbox, Here, TomTom, Esri, Yelp, Tripadvisor, AccuWeather, Grok

    var id: String { self == .Grok ? "grok" : rawValue.lowercased() }

    var label: String {
        switch self {
        case .Here: "HERE"
        case .Grok: "xAI"
        default: rawValue
        }
    }

    static func of(_ id: String) -> Door? { allCases.first { $0.id == id } }
}

/// The site that asks the services in the app's place, for a build that names one (`relay` in local.properties): the web
/// version of this project. It keeps their keys and counts what is taken, and the app is given none. Each service has a
/// door there, `/api/maps/<door>/<path>`, behind which the site writes the service's own address again and adds its key.
///
/// Every request of the app's client comes by here. One for a service with a door goes to the site instead, without what
/// stood for the key; the others go on as they are. Mapbox's map is not asked through the site: its SDK draws it with the
/// build's token, which is public, and keeps it for the days without a network.
final class Doors {
    /// The site's address, with nothing after its name.
    let site: String
    private let origin: URL
    private let log: (String) -> Void
    private let lock = NSLock()
    private var said: Set<Door>?

    init(_ site: String, log: @escaping (String) -> Void = { Log.w("Doors", $0) }) {
        var site = site
        while site.hasSuffix("/") { site.removeLast() }
        self.site = site
        guard let origin = URL(string: site), origin.host != nil else { preconditionFailure("the relay is not an address") }
        self.origin = origin
        self.log = log
    }

    /// Its name, as the person reads it.
    var host: String { origin.host ?? "" }

    /// Whether an address is this site's.
    func at(_ address: String) -> Bool {
        guard let url = URL(string: address), url.scheme == "http" || url.scheme == "https", let host = url.host else { return false }
        return host == origin.host && url.effectivePort == origin.effectivePort
    }

    /// The services the site has a key for, as it last said: no other is asked. Nil before it has said anything.
    var open: Set<Door>? {
        get { lock.withLock { said } }
        set { lock.withLock { said = newValue } }
    }

    func intercept(_ request: Request, _ proceed: (Request) async throws -> Response) async throws -> Response {
        guard let route = try through(request) else { return try await proceed(request) }
        return try heard(try await proceed(route.request), route.door, route.path, request)
    }

    /// The request as the site is asked it, with the door it goes through; nil for one that goes on as it is.
    func through(_ request: Request) throws -> (request: Request, door: Door, path: String)? {
        let url = request.url
        guard let (door, path) = Doors.behind(url.host ?? "", url.encodedPath.dropping(prefix: "/")) else {
            // The word that stands for a key means nothing to a service: it never goes to one.
            if stands(request) { throw ServiceException(.NoKey, url.host ?? "") }
            return nil
        }
        if let open, !open.contains(door) { throw ServiceException(.NoKey, door.label) }
        let query = url.encodedQuery?.components(separatedBy: "&").filter { !Doors.KEYS.contains($0.before("=").lowercased()) }.joined(separator: "&")
        guard let address = URL(string: "\(site)/api/maps/\(door.id)/\(path)" + (query?.orNil.map { "?" + $0 } ?? "")) else { throw ServiceException(.BadRequest, door.label) }
        var through = request
        through.url = address
        for header in Doors.HEADERS { through.removeHeader(header) }
        return (through, door, path)
    }

    /// What the site answered, as the app is to take it.
    func heard(_ answer: Response, _ door: Door, _ path: String, _ request: Request) throws -> Response {
        if answer.isSuccessful { return Doors.pictures(door, path) ? led(answer) : answer }
        // Anything else is the site's own word: what a service refused comes inside one.
        let told = try? JSON.parse(answer.body.prefix(Doors.MAX_SAID))
        let failure: Failure
        switch told["error"].str {
        case "no_key": failure = .NoKey
        case "over_allowance": failure = .OverAllowance
        case "over_day": failure = .OverDay
        case "too_many_requests": failure = .RateLimited
        case "timeout": failure = .Timeout
        case "unreachable": failure = .Offline
        case "refused":
            // As if the service had answered the app itself.
            return Response(code: told["status"].int ?? 502, headers: answer.headers, body: Data((told["detail"].str ?? "").utf8))
        default:
            // A path, a method or a parameter the site does not know: the app and the site are not of the same day.
            if answer.code != 404 && answer.code != 405 && told["error"].str != "unknown_parameter" { return answer }
            // What was asked stays out of the log, unless the app is being worked on.
            log("the site has no rule for \(request.method) \(door.id)/\(BuildConfig.DEBUG ? path : path.before("/"))")
            failure = .BadRequest
        }
        throw ServiceException(failure, door.label)
    }

    private func stands(_ request: Request) -> Bool {
        request.url.queryItems.contains { $0.1 == Doors.KEY } || request.headers.values.contains { $0 == Doors.KEY || $0 == "Bearer \(Doors.KEY)" }
    }

    /// The pictures an answer names are fetched by the site as well (`/api/photo/…`): here they are given its whole address.
    private func led(_ answer: Response) -> Response {
        var answer = answer
        answer.body = Data(String(decoding: answer.body, as: UTF8.self).replacingOccurrences(of: "\"\(Doors.PHOTO)", with: "\"\(site)\(Doors.PHOTO)").utf8)
        return answer
    }

    /// The address of tiles the map fetches by itself, `{z}/{x}/{y}` and all, as the site answers it.
    func tiles(_ address: String) -> String {
        let rest = address.after("://")
        guard let (door, path) = Doors.behind(rest.before("/"), rest.after("/").before("?")) else { return address }
        let query = rest.after("?", or: "").components(separatedBy: "&").filter { !$0.isEmpty && !Doors.KEYS.contains($0.before("=").lowercased()) }
        return "\(site)/api/maps/\(door.id)/\(path)" + (query.isEmpty ? "" : "?" + query.joined(separator: "&"))
    }

    /// What a service is given in place of its key, which is at the site: it never leaves the phone.
    static let KEY = "kept-at-the-site"
    private static let PHOTO = "/api/photo/"
    private static let MAX_SAID = 16 * 1024

    /// The parameters and the headers a key travels in.
    private static let KEYS: Set<String> = ["access_token", "apikey", "key", "token"]
    private static let HEADERS = ["Authorization", "X-API-Key", "X-Esri-Authorization", "TomTom-Api-Key"]

    /// What is asked of Mapbox through the site; its map and what the phone keeps of it are asked of Mapbox itself.
    private static let MAPBOX = ["search/", "places/", "directions/", "isochrone/", "v4/"]
    private static let HERE_TILE = Pattern("v2/vectortiles/base/mc/(.+)/omv")
    private static let ESRI = "arcgis/rest/services/"

    /// The door an address of a service is behind, and the path the site knows it by; nil when it is asked as it is.
    static func behind(_ host: String, _ path: String) -> (Door, String)? {
        switch host {
        case "api.mapbox.com": return MAPBOX.contains(where: path.hasPrefix) ? (.Mapbox, path) : nil
        case "router.hereapi.com":
            switch path {
            case "v8/routes": return (.Here, "routes")
            case "v8/import": return (.Here, "import")
            default: return nil
            }
        case "transit.router.hereapi.com": return path == "v8/routes" ? (.Here, "transit") : nil
        case "vector.hereapi.com": return HERE_TILE.matchEntire(path).map { (.Here, "omv/\($0.groupValues[1])") }
        case "maps.hereapi.com": return after(path, "v3/base/mc/").map { (.Here, "base/\($0)") }
        case "api.tomtom.com": return (.TomTom, path)
        case "geocode-api.arcgis.com": return after(path, "\(ESRI)World/GeocodeServer/").map { (.Esri, $0) }
        case "route-api.arcgis.com": return path == "\(ESRI)World/Route/NAServer/Route_World/solve" ? (.Esri, "solve") : nil
        case "elevation-api.arcgis.com": return after(path, "\(ESRI)elevation-service/v1/elevation/").map { (.Esri, $0) }
        case "basemapstyles-api.arcgis.com": return after(path, "\(ESRI)styles/v2/styles/arcgis/").map { (.Esri, "style/\($0)") }
        case "basemaps-api.arcgis.com", "ibasemaps-api.arcgis.com": return (.Esri, "\(host.before("."))/\(path)")
        case "dataservice.accuweather.com": return (.AccuWeather, path)
        case "api.x.ai": return (.Grok, path)
        case "api.yelp.com": return after(path, "v3/").map { (.Yelp, $0) }
        case "terra.tripadvisor.com": return after(path, "api/locations/").map { (.Tripadvisor, $0) }
        default:
            // autosuggest.search.hereapi.com/v1/autosuggest and its like: HERE says the name twice, the site once.
            let name = host.dropping(suffix: ".search.hereapi.com")
            return name != host && path == "v1/\(name)" ? (.Here, name) : nil
        }
    }

    private static func after(_ path: String, _ start: String) -> String? { path.hasPrefix(start) ? path.dropping(prefix: start) : nil }

    /// The answers that name pictures: the places of Mapbox and of Yelp.
    private static func pictures(_ door: Door, _ path: String) -> Bool {
        door == .Yelp || door == .Mapbox && (path.hasPrefix("search/searchbox/v1/retrieve/") || path.hasPrefix("places/v1/details/retrieve/"))
    }
}

/// What the site has taken of a service this month, and what it lets itself take.
struct Taken: Hashable {
    let product: Product
    let used: Int
    let cap: Int?
}

/// What the site says of itself: the services it has a key for, and what it has taken of each. The app's services are
/// made when it starts, so what the site said is kept until the next time: what depends on a service it does not list
/// is then not shown. Before it has said anything, all are tried; once it has, one it does not list is no longer asked.
final class Site {
    private let http: Http
    private let doors: Doors
    private let prefs: Prefs?
    private let clock: () -> Int

    var host: String { doors.host }

    /// The services the site had a key for when it last said.
    let has: Set<Door>

    init(_ http: Http, _ doors: Doors, _ prefs: Prefs?, clock: @escaping () -> Int = currentTimeMillis) {
        self.http = http
        self.doors = doors
        self.prefs = prefs
        self.clock = clock
        let kept = prefs?.getString(Site.HAS, nil).map { Set($0.components(separatedBy: ",").compactMap(Door.of)) }
        doors.open = kept
        has = kept ?? Set(Door.allCases)
    }

    /// Asks which services it has a key for. Once a day: that seldom changes, and the site is everyone's.
    func ask() async throws {
        if (0..<Site.DAY_MS).contains(clock() - (prefs?.getLong(Site.ASKED, 0) ?? 0)) { return }
        guard case .array(let services)? = try await http.json(host, Http.get("\(doors.site)/api/v1/services"))["services"] else { throw ServiceException(.BadAnswer, host) }
        let said = services.compactMap { $0.str.flatMap(Door.of) }
        doors.open = Set(said)
        prefs?.putString(Site.HAS, said.map(\.id).joined(separator: ","))
        prefs?.putLong(Site.ASKED, clock())
    }

    /// What it has taken of each service, as it counts it: by the names of `Product`.
    func taken() async throws -> [Taken] {
        try await http.json(host, Http.get("\(doors.site)/api/v1/usage"))["products"].list.compactMap { p in
            guard let product = p["product"].str.flatMap(Product.init(rawValue:)) else { return nil }
            return Taken(product: product, used: p["used"].int ?? 0, cap: p["cap"].int)
        }
    }

    private static let HAS = "has"
    private static let ASKED = "asked"
    private static let DAY_MS = 24 * 60 * 60 * 1000
}
