import Foundation

/// The plans inside buildings, from OpenStreetMap through Overpass: a station, a mall, floor by floor. Asked only up close,
/// once for an area while the app runs: Overpass is run by volunteers too.
final class IndoorPlans {
    private let http: Http
    private let quota: Quota

    init(_ http: Http, _ quota: Quota) {
        self.http = http
        self.quota = quota
    }

    /// Asked from several tasks at once, it reads and changes what it keeps under this lock.
    private let lock = NSLock()
    private var known: Pair<Bounds, IndoorPlan>? = nil
    private let pace = Pace(2_000)

    /// When the servers last failed: they are left alone for a while.
    private var failedAt = 0

    /// The server that answered last, asked first next time: one at capacity is not waited for at each building.
    private var good = 0

    func within(_ area: Bounds) async throws -> IndoorPlan {
        if let known = lock.withLock({ self.known }), known.first.contains(LatLon(area.south, area.west)) && known.first.contains(LatLon(area.north, area.east)) { return known.second }
        let dy = (area.north - area.south) * 0.5
        let dx = (area.east - area.west) * 0.5
        let wide = Bounds(area.south - dy, area.west - dx, area.north + dy, area.east + dx)
        let box = String(format: "%.5f,%.5f,%.5f,%.5f", locale: .ROOT, wide.south, wide.west, wide.north, wide.east)
        let query = #"""
        [out:json][timeout:20];
                    (way["indoor"~"^(room|corridor|area|level|wall)$"](\#(box));relation["indoor"~"^(room|corridor|area)$"](\#(box));
                    node["indoor"="door"](\#(box));node["door"]["level"](\#(box));nwr["level"]["name"]["indoor"!~"."](\#(box)););out geom tags;
        """#
        if currentTimeMillis() - lock.withLock({ failedAt }) < IndoorPlans.REST_MS { throw ServiceException(.ServerError, IndoorPlans.NAME, "resting") }
        var last: ServiceException? = nil
        for i in IndoorPlans.SERVERS.indices {
            let n = (lock.withLock { good } + i) % IndoorPlans.SERVERS.count
            let server = IndoorPlans.SERVERS[n]
            try await pace.wait()
            try quota.spend(.Overpass)
            let answer: JSON
            do {
                answer = try await http.json(IndoorPlans.NAME, Http.get(server, ["data": query]))
            } catch let e as ServiceException {
                // One server at capacity: the next one.
                last = e
                continue
            }
            lock.withLock { good = n }
            let plan = Indoor.parse(answer)
            lock.withLock { known = Pair(wide, plan) }
            return plan
        }
        lock.withLock { failedAt = currentTimeMillis() }
        throw last ?? ServiceException(.ServerError, IndoorPlans.NAME)
    }

    static let NAME = "OpenStreetMap"

    /// Overpass's public servers, the main one first; each says when it is full.
    private static let SERVERS = [
        "https://overpass-api.de/api/interpreter", "https://maps.mail.ru/osm/tools/overpass/api/interpreter",
        "https://overpass.kumi.systems/api/interpreter", "https://overpass.private.coffee/api/interpreter",
    ]
    private static let REST_MS = 60_000
}
