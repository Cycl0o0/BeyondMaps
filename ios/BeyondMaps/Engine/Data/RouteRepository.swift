import Foundation

/// Routes from every service that has some, the same way once with what each says of it; and, where one answer is enough
/// (a time on the home screen, a new way during a trip), from the first service that has one.
final class RouteRepository {
    private let mapbox: MapboxDirections
    private let here: HereRouting
    private let tomtom: TomTomRouting
    private let esri: EsriRouting
    private let valhalla: ValhallaRouting
    private let transit: Transitous
    private let words: () -> TransitWords

    init(_ mapbox: MapboxDirections, _ here: HereRouting, _ tomtom: TomTomRouting, _ esri: EsriRouting, _ valhalla: ValhallaRouting, _ transit: Transitous, _ words: @escaping () -> TransitWords) {
        self.mapbox = mapbox
        self.here = here
        self.tomtom = tomtom
        self.esri = esri
        self.valhalla = valhalla
        self.transit = transit
        self.words = words
    }

    /// Who is asked for a way: a router, or Valhalla asked for the quiet way by bike.
    struct Source: Hashable {
        var router: Router
        var quiet = false

        init(_ router: Router, quiet: Bool = false) {
            self.router = router
            self.quiet = quiet
        }
    }

    /// The routes of the first service that has some: quick, and cheap.
    func routes(_ request: RouteRequest) async throws -> [Route] {
        try RouteRepository.apart(request)
        let chain: [() async throws -> [Route]] = request.mode == .Transit ? [{ try await self.transit.plan(request) }]
            : [{ try await self.mapbox.routes(request) }, { try await self.here.routes(request) }, { try await self.valhalla.routes(request) }]
        var first: Error?
        for ask in chain {
            let answer = try await attempt(RouteRepository.LIMIT_MS, ask)
            if case .success(let found) = answer, !found.isEmpty { return RouteRepository.arranged(found, request) }
            if first == nil || first?.failure == .NoKey { first = if case .failure(let e) = answer { e } else { ServiceException(.NotFound, "route") } }
        }
        throw first ?? ServiceException(.NotFound, "route")
    }

    /// What each service is asked for `request`: all those that go its way.
    private func sources(_ request: RouteRequest) -> [(Source, () async throws -> [Route])] {
        if request.mode == .Transit {
            return [
                (Source(.Transitous), { try await self.transit.plan(request) }),
                (Source(.Here), { try await self.here.transit(request, self.words()) }),
            ]
        }
        let all: [(Source, () async throws -> [Route])?] = [
            (Source(.Mapbox), { try await self.mapbox.routes(request) }),
            (Source(.Here), { try await self.here.routes(request) }),
            (Source(.TomTom), { try await self.tomtom.routes(request) }),
            // Esri has no way by bike, and takes its roads to avoid only with those of its way of travelling.
            request.mode != .Cycle && request.avoid.isEmpty ? (Source(.Esri), { try await self.esri.routes(request) }) : nil,
            (Source(.Valhalla), { try await self.valhalla.routes(request) }),
            // By bike, the way that keeps to cycle paths and small streets; asked once, as Valhalla is a community server.
            request.mode == .Cycle && request.stops.count == 2
                ? (Source(.Valhalla, quiet: true), { try await self.valhalla.routes(request.copy { $0.quiet = true; $0.alternatives = false }).take(1) }) : nil,
        ]
        return all.compactMap { $0 }
    }

    /// Every service's routes for `request`, as they come: each time the whole list, the same way once, with the route of the
    /// service that goes first for it and what each says of it. The first answer waits a moment for the others, so that the
    /// list does not change at once under the finger.
    func all(_ request: RouteRequest) -> AsyncThrowingStream<[Route], Error> {
        AsyncThrowingStream { continuation in
            let work = Task {
                do {
                    try RouteRepository.apart(request)
                    let asks = self.sources(request)
                    // Each answer comes as it is done; nil, once the first has waited its moment for the others.
                    try await withThrowingTaskGroup(of: (Source, Result<[Route], Error>)?.self) { done in
                        for (source, ask) in asks { done.addTask { (source, try await attempt(RouteRepository.LIMIT_MS, ask)) } }
                        var answers = [Source: [Route]]()
                        var failure: Error?
                        var firstAt = 0
                        var told = false
                        var left = asks.count
                        while left > 0 {
                            guard let next = try await done.next() ?? nil else {
                                continuation.yield(RouteRepository.merge(answers, request))
                                told = true
                                continue
                            }
                            left -= 1
                            let (source, answer) = next
                            if case .success(let routes) = answer, !routes.isEmpty {
                                answers[source] = routes
                                if firstAt == 0 {
                                    firstAt = currentTimeMillis()
                                    done.addTask { [firstAt] in
                                        try await delay(max(firstAt + RouteRepository.GRACE_MS - currentTimeMillis(), 1))
                                        return nil
                                    }
                                }
                                if told { continuation.yield(RouteRepository.merge(answers, request)) }
                            } else if failure == nil || failure?.failure == .NoKey {
                                failure = if case .failure(let e) = answer { e } else { ServiceException(.NotFound, "route") }
                            }
                        }
                        done.cancelAll()
                        if !told {
                            if answers.isEmpty { throw failure ?? ServiceException(.NotFound, "route") }
                            continuation.yield(RouteRepository.merge(answers, request))
                        }
                    }
                    continuation.finish()
                } catch {
                    continuation.finish(throwing: error)
                }
            }
            continuation.onTermination = { _ in work.cancel() }
        }
    }

    /// A drive with the price of its tolls, and the speed limits its own service did not know.
    func complete(_ route: Route) async throws -> Route {
        if route.mode != .Drive || (route.toll != nil && !route.limits.isEmpty) { return route }
        let known = route.limits.sumOf { $0.to - $0.from }
        let needsLimits = Double(known) < Double(route.geometry.count - 1) * 0.97
        if !route.hasToll && !needsLimits { return route }
        guard case .success(let (toll, limits)) = try await attempt(RouteRepository.LIMIT_MS, { try await self.here.along(route.geometry) }) else { return route }
        let filled = !needsLimits ? route.limits : fill(route, limits)
        return route.copy {
            $0.toll = toll ?? route.toll
            $0.limits = filled
        }
    }

    /// The route's own limits, and HERE's where it has none.
    private func fill(_ route: Route, _ others: [Span<Double>]) -> [Span<Double>] {
        var values = [Double?](repeating: nil, count: route.geometry.count - 1)
        for s in others { for i in stride(from: s.from, to: min(s.to, values.count), by: 1) { values[i] = s.value } }
        for s in route.limits { for i in stride(from: s.from, to: min(s.to, values.count), by: 1) { values[i] = s.value } }
        return spans(values).compactMap { s in s.value.map { Span(s.from, s.to, $0) } }
    }

    static let LIMIT_MS = 14_000

    /// How long the first answer waits for the others before it is shown.
    private static let GRACE_MS = 700

    /// At most so many ways: the services' alternatives mostly go the same way.
    private static let MOST = 6

    /// The order the services' routes go first in: Mapbox's carries the traffic, and the guidance of its SDK.
    private static let ORDER: [Router] = [.Transitous, .Mapbox, .Here, .TomTom, .Esri, .Valhalla]

    private static func apart(_ request: RouteRequest) throws {
        if Geodesy.quick(request.origin, request.destination) < 5 && request.stops.count == 2 { throw ServiceException(.NotFound, "route", "same point") }
    }

    /// The quickest first; for public transport, the one there first, or that leaves the latest to be there by a time.
    private static func arranged(_ found: [Route], _ request: RouteRequest) -> [Route] {
        if request.mode != .Transit { return found.sortedBy { $0.durationS } }
        if case .ArriveBy = request.timing { return found.sortedByDescending { moment($0.departure) } }
        return found.sortedWith { a, b in moment(a.arrival) < moment(b.arrival) || moment(a.arrival) == moment(b.arrival) && moment(a.departure) > moment(b.departure) }
    }

    /// A time to sort by: none comes before any.
    private static func moment(_ at: Instant?) -> Int { at?.epochMilli ?? Int.min }

    /// The routes of all `answers` as one list: the same way once, as the service that goes first gives it, with how long
    /// and how far each service that gives it says it is. By bike, the quiet way comes after, at the pace of the
    /// quickest, when it is not one of the others and not much longer; when it is one of them, that one is the quiet way.
    static func merge(_ answers: [Source: [Route]], _ request: RouteRequest) -> [Route] {
        var ways = [Route]()
        var quiet = [Route]()
        for (source, routes) in answers.sortedBy({ ORDER.firstIndex(of: $0.key.router) ?? -1 }) {
            if source.quiet {
                quiet += routes
                continue
            }
            for r in routes {
                guard let i = ways.firstIndex(where: { same($0, r) }) else {
                    ways.append(r.copy { $0.said = [Eta(router: r.router, durationS: r.durationS, distanceM: r.distanceM)] })
                    continue
                }
                if !ways[i].said.contains(where: { $0.router == r.router }) { ways[i] = ways[i].copy { $0.said = $0.said + [Eta(router: r.router, durationS: r.durationS, distanceM: r.distanceM)] } }
            }
        }
        var sorted = arranged(ways, request).take(MOST)
        let quickest = sorted.minBy { $0.durationS }
        for q in quiet {
            if let i = sorted.firstIndex(where: { same($0, q) }) {
                sorted[i] = sorted[i].copy { $0.quiet = true }
                continue
            }
            // Valhalla rides faster than the others: at the pace of the quickest, the two can be compared.
            let way = quickest.map { quickest in q.copy { $0.durationS = q.distanceM * quickest.durationS / max(quickest.distanceM, 1.0) } } ?? q
            if quickest.map({ way.durationS <= $0.durationS * 1.4 + 300 }) ?? true {
                sorted.append(way.copy {
                    $0.quiet = true
                    $0.said = [Eta(router: way.router, durationS: way.durationS, distanceM: way.distanceM)]
                })
            }
        }
        return sorted
    }

    /// Whether two routes go the same way: by public transport, the same rides at about the same times; else, of about the
    /// same length, each along the other nearly all the way.
    static func same(_ a: Route, _ b: Route) -> Bool {
        if a.mode != b.mode { return false }
        if a.mode == .Transit {
            let rides = { (r: Route) in r.legs.filter { !$0.isWalk }.map { $0.line?.folded().replacingOccurrences(of: " ", with: "") } }
            let departs = (a.departure?.epochSecond ?? 0) - (b.departure?.epochSecond ?? 0)
            let arrives = (a.arrival?.epochSecond ?? 0) - (b.arrival?.epochSecond ?? 0)
            return rides(a) == rides(b) && abs(departs) <= 180 && abs(arrives) <= 300
        }
        if abs(a.distanceM - b.distanceM) > max(300.0, 0.15 * max(a.distanceM, b.distanceM)) { return false }
        return along(a.geometry, b.geometry) > 0.8 && along(b.geometry, a.geometry) > 0.8
    }

    /// How much of `way` runs along `line`, within 30 m: 1 when they are the same way. Both run the same way, so each point
    /// is looked for first a little after the last one found; it gives up once too much of `way` is elsewhere.
    static func along(_ way: [LatLon], _ line: [LatLon]) -> Double {
        if line.count < 2 || way.isEmpty { return 0.0 }
        let points = stride(from: 0, to: way.count, by: max(1, way.count / 120)).map { way[$0] }
        let allowed = points.count / 4
        var missed = 0
        var cursor = 1
        for p in points {
            let close = { (i: Int) -> Bool in Geodesy.project(p, line[i - 1], line[i]).1 < 30 }
            let near = (max(1, cursor - 20)...min(line.count - 1, cursor + 80)).first(where: close) ?? (1...line.count - 1).first(where: close)
            if let near {
                cursor = near
            } else {
                missed += 1
                if missed > allowed { return 0.0 }
            }
        }
        return 1 - Double(missed) / Double(points.count)
    }
}
