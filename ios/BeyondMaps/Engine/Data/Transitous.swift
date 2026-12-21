import Foundation

/// A stop and the lines' vehicles that serve it.
struct Stop: Hashable, Copying {
    var name: String
    var position: LatLon
    var id: String
    var modes: [String]
    var importance: Double
}

/// The sentences of a public transport trip, in the person's language.
protocol TransitWords {
    func walkTo(_ place: String) -> String
    func take(_ line: String, _ towards: String?, _ from: String) -> String
    func arriveAt(_ place: String) -> String
    var start: String { get }
    var destination: String { get }
}

/// Transitous (MOTIS 2): timetables and real-time data of public transport around the world, run by volunteers. Asked
/// only for what the person wants to see, a second apart.
final class Transitous {
    private let http: Http
    private let quota: Quota
    private let words: () -> TransitWords
    private let language: () -> String
    private let pace = Pace(1_000)

    init(_ http: Http, _ quota: Quota, _ words: @escaping () -> TransitWords, _ language: @escaping () -> String) {
        self.http = http
        self.quota = quota
        self.words = words
        self.language = language
    }

    private func get(_ path: String, _ query: Query) async throws -> JSON {
        try await pace.wait()
        try quota.spend(.Transitous)
        return try await http.json(Transitous.NAME, Http.get("https://api.transitous.org/api/\(path)", query + ["language": language()]))
    }

    func plan(_ request: RouteRequest) async throws -> [Route] {
        let time: String? =
            switch request.timing {
            case .DepartAt(let at): at.motis()
            case .ArriveBy(let at): at.motis()
            case .Now: nil
            }
        let arriveBy: String? = if case .ArriveBy = request.timing { "true" } else { nil }
        let answer = try await get("v6/plan", [
            "fromPlace": request.origin.latLon(), "toPlace": request.destination.latLon(), "numItineraries": "6",
            "time": time,
            "arriveBy": arriveBy,
            // Up to 20 minutes on foot at each end: stations are often farther than the default.
            "maxPreTransitTime": "1200", "maxPostTransitTime": "1200",
        ])
        return Transitous.itineraries(answer, words())
    }

    /// The next departures around a point, or of a stop and those beside it.
    func departures(_ around: LatLon, _ radiusM: Int, _ count: Int) async throws -> [Departure] {
        try await read(get("v6/stoptimes", ["center": around.latLon(), "radius": "\(radiusM)", "n": "\(count)"]))
    }

    func departures(_ stopId: String, _ count: Int, _ from: Instant? = nil) async throws -> [Departure] {
        try await read(get("v6/stoptimes", ["stopId": stopId, "radius": "150", "n": "\(count)", "time": from?.motis()]))
    }

    private func read(_ answer: JSON) -> [Departure] { Transitous.departures(answer) }

    /// The stops in an area, the busiest first; a stop known to several operators once.
    func stops(_ area: Bounds) async throws -> [Stop] {
        try await Transitous.stops(get("v1/map/stops", [
            "min": String(format: "%.5f,%.5f", locale: .ROOT, area.south, area.west), "max": String(format: "%.5f,%.5f", locale: .ROOT, area.north, area.east),
        ]))
    }

    /// The shared bikes, scooters and cars in an area, from the operators' own feeds.
    func rentals(_ area: Bounds) async throws -> [Rental] {
        try await rentals(get("v1/rentals", [
            "min": String(format: "%.5f,%.5f", locale: .ROOT, area.south, area.west), "max": String(format: "%.5f,%.5f", locale: .ROOT, area.north, area.east), "withZones": "false",
        ]))
    }

    func rentals(_ around: LatLon, _ radiusM: Int) async throws -> [Rental] {
        try await rentals(get("v1/rentals", ["point": around.latLon(), "radius": "\(radiusM)", "withZones": "false"]))
    }

    private func rentals(_ answer: JSON) -> [Rental] { Transitous.rentals(answer) }

    /// Every stop one can be at within `minutes`, leaving now.
    func reachable(_ from: LatLon, _ minutes: Int) async throws -> [Reached] {
        try await Transitous.reached(get("v1/one-to-all", ["one": from.latLon(), "maxTravelTime": "\(minutes)", "time": Instant.now().motis()]))
    }

    /// Every stop of one vehicle's run.
    func trip(_ id: String) async throws -> Leg? {
        let answer = try await get("v6/trip", ["tripId": id])
        return answer["legs"].list.lazy.compactMap { Transitous.leg($0, self.words(), Messages()) }.first
    }

    /// The vehicles in `area` between `from` and `until`, as the bits of their runs between two stops: the map moves them on
    /// from these, and asks again only from time to time.
    func vehicles(_ area: Bounds, _ zoom: Double, _ from: Instant, _ until: Instant) async throws -> [Moving] {
        let answer = try await get("v6/map/trips", [
            "zoom": String(format: "%.1f", locale: .ROOT, zoom), "min": "\(area.south),\(area.west)", "max": "\(area.north),\(area.east)",
            "startTime": from.motis(), "endTime": until.motis(), "precision": "5",
        ])
        return Transitous.moving(answer, area)
    }

    static let NAME = "Transitous"

    static let SOURCES = "https://transitous.org/sources/"

    /// Reads each message once: the vehicles of a line all carry the same ones.
    final class Messages {
        private var read = [Pair<String?, String?>: Alert?]()

        func of(_ from: JSON?...) -> [Alert] {
            from.flatMap { $0["alerts"].list }.compactMap { a -> Alert? in
                let title = a["headerText"].content
                let text = a["descriptionText"].content
                if let known = read[Pair(title, text)] ?? nil { return known }
                let head = Alerts.title(title ?? "")
                // Some pages begin with their own title.
                let lines = Array(Alerts.plain(text ?? "").lines.drop(while: { $0.isBlank || !head.isEmpty && Alerts.title($0) == head }))
                let impact = a["impactPeriod"].list
                let alert: Alert? =
                    if head.isEmpty && lines.isEmpty {
                        nil
                    } else {
                        Alert(
                            title: head.isEmpty ? lines[0] : head,
                            text: (head.isEmpty ? lines.drop(1) : lines).joined(separator: "\n"),
                            effect: a["effect"].str, cause: a["cause"].str,
                            periods: (impact.isEmpty ? a["communicationPeriod"].list : impact).map { Alert.Period(from: instant($0["start"].str), to: instant($0["end"].str)) },
                            url: a["url"].str.flatMap { $0.hasPrefix("https://") || $0.hasPrefix("http://") ? $0 : nil }
                        )
                    }
                read[Pair(title, text)] = alert
                return alert
            }.distinct()
        }
    }

    static func itineraries(_ answer: JSON, _ words: TransitWords) -> [Route] {
        let messages = Messages()
        return answer["itineraries"].list.compactMap { route($0, words, messages) }.distinctBy { r in Pair(r.legs.filter { !$0.isWalk }.map { Pair($0.line, $0.departure) }, r.arrival) }
    }

    private static func route(_ i: JSON, _ words: TransitWords, _ messages: Messages) -> Route? {
        var legs = [Leg]()
        for l in i["legs"].list {
            guard let leg = Transitous.leg(l, words, messages) else { return nil }
            legs.append(leg)
        }
        if legs.isEmpty { return nil }
        var line = [LatLon]()
        var steps = [Step]()
        var distance = 0.0
        for leg in legs {
            let length = leg.distanceM ?? Geodesy.length(leg.geometry)
            distance += length
            steps.append(Step(
                instruction: leg.isWalk ? words.walkTo(leg.to.name) : words.take(leg.line ?? "", leg.headsign, leg.from.name),
                maneuver: Maneuver(type: leg.isWalk ? "walk" : "transit", modifier: leg.mode.lowercased()),
                distanceM: length,
                durationS: leg.seconds,
                at: leg.from.position,
                travel: leg.mode.lowercased()
            ))
            line += !line.isEmpty && line.last == leg.geometry.first ? leg.geometry.drop(1) : leg.geometry
        }
        steps.append(Step(instruction: words.arriveAt(legs.last!.to.name), maneuver: Maneuver(type: "arrive"), distanceM: 0.0, durationS: 0.0, at: legs.last!.to.position))
        guard let durationS = i["duration"].num else { return nil }
        return Route(
            mode: .Transit,
            router: .Transitous,
            distanceM: distance,
            durationS: durationS,
            summary: legs.filter { !$0.isWalk }.compactMap { $0.line }.joined(separator: " → "),
            geometry: line,
            steps: steps,
            legs: legs,
            departure: legs.first!.departure,
            arrival: legs.last!.arrival
        )
    }

    static func leg(_ l: JSON, _ words: TransitWords, _ messages: Messages = Messages()) -> Leg? {
        guard let mode = l["mode"].str,
              let from = visit(l["from"], false, words),
              let to = visit(l["to"], true, words),
              let departure = instant(l["startTime"].str),
              let arrival = instant(l["endTime"].str)
        else { return nil }
        let stops = l["intermediateStops"].list.compactMap { visit($0, false, words) }
        let g = l["legGeometry"]
        return Leg(
            mode: mode,
            line: line(l),
            headsign: l["headsign"].str?.calm(),
            agency: l["agencyName"].str,
            from: from,
            to: to,
            departure: departure,
            arrival: arrival,
            scheduledDeparture: instant(l["scheduledStartTime"].str),
            realtime: l["realTime"].bool,
            cancelled: l["cancelled"].bool,
            stops: stops,
            distanceM: l["distance"].num,
            color: color(l["routeColor"].str),
            textColor: color(l["routeTextColor"].str),
            geometry: g["points"].str.map { Polyline.decode($0, g["precision"].int ?? 6) }.flatMap { $0.count > 1 ? $0 : nil } ?? [from.position, to.position],
            tripId: l["tripId"].str,
            told: Alerts.sort(messages.of(l, l["from"], l["to"]), Alerts.Ride([from.name, to.name] + stops.map { $0.name }, l["headsign"].str, departure, arrival))
        )
    }

    private static func visit(_ p: JSON?, _ arriving: Bool, _ words: TransitWords) -> StopVisit? {
        let (time, scheduled) = arriving ? ("arrival", "scheduledArrival") : ("departure", "scheduledDeparture")
        let name =
            switch p["name"].str {
            case nil, "START"?: words.start
            case "END"?: words.destination
            case let name?: name
            }
        guard let position = LatLon.of(p["lat"].num, p["lon"].num) else { return nil }
        return StopVisit(
            name: name,
            position: position,
            stopId: p["parentId"].str ?? p["stopId"].str,
            time: instant(p[time].str ?? p["arrival"].str),
            scheduled: instant(p[scheduled].str ?? p["scheduledArrival"].str),
            platform: p["track"].str ?? p["scheduledTrack"].str
        )
    }

    /// The bits of runs of `answer` whose way passes in `area`: those of coaches from far away go by it without stopping.
    static func moving(_ answer: JSON, _ area: Bounds) -> [Moving] {
        let dy = (area.north - area.south) * 0.1
        let dx = (area.east - area.west) * 0.1
        let wide = Bounds(area.south - dy, area.west - dx, area.north + dy, area.east + dx)
        return answer.list.compactMap { s -> Moving? in
            let trip = s["trips"][0]
            guard let id = trip["tripId"].str else { return nil }
            let path = s["polyline"].str.map { Polyline.decode($0, 5) } ?? []
            if path.isEmpty || !path.contains(where: { wide.contains($0) }) { return nil }
            guard let departure = instant(s["departure"].str), let arrival = instant(s["arrival"].str) else { return nil }
            func stop(_ p: JSON?, _ time: Instant, _ scheduled: Instant?) -> StopVisit {
                StopVisit(
                    name: p["name"].str ?? "", position: LatLon.of(p["lat"].num, p["lon"].num) ?? path.first!, stopId: p["parentId"].str ?? p["stopId"].str,
                    time: time, scheduled: scheduled
                )
            }
            return Moving(
                tripId: id,
                line: trip["displayName"].str ?? trip["routeShortName"].str,
                mode: s["mode"].str ?? "BUS",
                color: color(s["routeColor"].str),
                textColor: color(s["routeTextColor"].str),
                from: stop(s["from"], departure, instant(s["scheduledDeparture"].str)),
                to: stop(s["to"], arrival, instant(s["scheduledArrival"].str)),
                departure: departure,
                arrival: arrival,
                realtime: s["realTime"].bool,
                path: path
            )
        }
    }

    private static func line(_ e: JSON) -> String? { e["routeShortName"].str ?? e["displayName"].str ?? e["routeLongName"].str }

    /// `d5007f` as an opaque color; black and white, which feeds use for "none", are kept as given.
    static func color(_ hex: String?) -> Int? {
        guard let hex = hex?.dropping(prefix: "#"), hex.count == 6, let value = Int(hex, radix: 16) else { return nil }
        return Int(Int32(truncatingIfNeeded: 0xFF00_0000 | value))
    }

    static func departures(_ answer: JSON) -> [Departure] {
        let messages = Messages()
        let all = answer["stopTimes"].list.compactMap { s -> Departure? in
            let place = s["place"]
            guard let name = place["name"].str,
                  let position = LatLon.of(place["lat"].num, place["lon"].num),
                  let mode = s["mode"].str,
                  // The last stop of a run has no departure.
                  let time = instant(place["departure"].str)
            else { return nil }
            return Departure(
                stop: StopVisit(
                    name: name,
                    position: position,
                    stopId: place["parentId"].str ?? place["stopId"].str,
                    time: nil, scheduled: nil,
                    platform: place["track"].str ?? place["scheduledTrack"].str
                ),
                mode: mode,
                line: line(s),
                headsign: s["headsign"].str?.calm(),
                time: time,
                scheduled: instant(place["scheduledDeparture"].str),
                realtime: s["realTime"].bool,
                cancelled: s["cancelled"].bool || s["tripCancelled"].bool || place["cancelled"].bool,
                color: color(s["routeColor"].str),
                textColor: color(s["routeTextColor"].str),
                agency: s["agencyName"].str,
                tripId: s["tripId"].str,
                alerts: messages.of(s, place)
            )
        }
        // A network published by its operator and by its region comes twice: the one with real times is kept.
        var kept = [Departure]()
        for d in all.sortedByDescending({ $0.realtime ? 1 : 0 }) {
            let twin = kept.contains { k in
                k.line == d.line && k.mode == d.mode && k.stop.name.folded() == d.stop.name.folded() && k.tripId != d.tripId &&
                    abs((k.scheduled ?? k.time).epochSecond - (d.scheduled ?? d.time).epochSecond) < 60 && sameWay(k.headsign, d.headsign)
            }
            if !twin { kept.append(d) }
        }
        return kept.sortedBy { $0.time }
    }

    private static func sameWay(_ a: String?, _ b: String?) -> Bool {
        guard let a, let b else { return true }
        let x = Set(a.folded().components(separatedBy: " "))
        let y = Set(b.folded().components(separatedBy: " "))
        return x.contains { $0.count > 2 && y.contains($0) }
    }

    /// Stations and vehicles. An operator that tells its vehicles one by one is read from them: its stations are where
    /// some of them stand, and the counts of its other spots are not to be trusted (Dott gives each of its parking spots
    /// a few). One that only counts, as the bikes of a city do, is read from its stations, empty ones included.
    static func rentals(_ answer: JSON) -> [Rental] {
        let groups = Dictionary(answer["providerGroups"].list.compactMap { g in g["id"].str.map { ($0, g["name"].str) } }) { _, last in last }
        var operators = [String: Operator]()
        var types = [Pair<String, String>: Pair<Ride, Bool>]()
        for p in answer["providers"].list {
            guard let id = p["id"].str else { continue }
            let group = p["groupId"].str
            operators[id] = Operator(id: group ?? id, name: group.flatMap { groups[$0] ?? nil } ?? p["name"].str ?? id, url: [p["url"].str, p["purchaseUrl"].str].compactMap { $0 }.first { $0.hasPrefix("https://") })
            for t in p["vehicleTypes"].list {
                guard let type = t["id"].str else { continue }
                types[Pair(id, type)] = Pair(ride(t["formFactor"].str), electric(t["propulsionType"].str))
            }
        }
        let vehicles = answer["vehicles"].list.filter { v in !v["isReserved"].bool && !v["isDisabled"].bool && v["providerId"].str.map { operators[$0] != nil } == true }
        let counted = Set(vehicles.compactMap { $0["providerId"].str })
        // The stations in the order they first come.
        var keys = [Pair<String, String>]()
        var stations = [Pair<String, String>: JSON]()
        for s in answer["stations"].list {
            guard let p = s["providerId"].str, let id = s["id"].str else { continue }
            if stations[Pair(p, id)] == nil { keys.append(Pair(p, id)) }
            stations[Pair(p, id)] = s
        }
        var at = [Pair<String, String>: [JSON]]()
        var free = [JSON]()
        for v in vehicles {
            let key = Pair(v["providerId"].str!, v["stationId"].str ?? "")
            if stations[key] != nil { at[key, default: []].append(v) } else { free.append(v) }
        }
        var out = [Rental]()
        for key in keys {
            let s = stations[key]!
            guard let `operator` = operators[key.first], let position = LatLon.of(s["lat"].num, s["lon"].num) else { continue }
            let shape = ride(s["formFactors"].list.first.str)
            let fleet: [Fleet]
            if counted.contains(key.first) {
                fleet = Transitous.fleet((at[key] ?? []).map { Pair(ride($0["formFactor"].str), electric($0["propulsionType"].str)) })
            } else {
                let given = (s["vehicleTypesAvailable"].fields?.compactMap { type, n -> Fleet? in
                    let sort = types[Pair(key.first, type)] ?? Pair(shape, false)
                    guard let count = n.int, count > 0 else { return nil }
                    return Fleet(ride: sort.first, electric: sort.second, count: count)
                } ?? [])
                    .groupedInOrder { Pair($0.ride, $0.electric) }.map { k, l in Fleet(ride: k.first, electric: k.second, count: l.sumOf { $0.count }) }
                fleet = !given.isEmpty ? given : s["numVehiclesAvailable"].int.flatMap { $0 > 0 ? [Fleet(ride: shape, electric: false, count: $0)] : nil } ?? []
            }
            let docked = !counted.contains(key.first)
            if fleet.isEmpty && !docked { continue }
            out.append(Rental(
                id: "\(key.first)/\(key.second)", operator: `operator`, at: position, station: Rentals.name(s["name"].str), address: s["address"].str,
                fleet: fleet.sortedByDescending { $0.count }, ride: fleet.maxBy { $0.count }?.ride ?? shape,
                docks: s["numDocksAvailable"].int ?? s["vehicleDocksAvailable"].fields.map { $0.compactMap { $0.value.int } }.flatMap { $0.isEmpty ? nil : $0.reduce(0, +) },
                docked: docked, open: s["isRenting"].bool, link: link(s) ?? `operator`.url
            ))
        }
        // Vehicles in the street: those of one operator a few metres apart are one spot, as they are one walk.
        var spots = [(Rental, [Pair<Ride, Bool>])]()
        for v in free {
            guard let `operator` = v["providerId"].str.flatMap({ operators[$0] }), let position = LatLon.of(v["lat"].num, v["lon"].num) else { continue }
            let sort = Pair(ride(v["formFactor"].str), electric(v["propulsionType"].str))
            if let near = spots.firstIndex(where: { r, _ in r.operator.id == `operator`.id && Geodesy.quick(r.at, position) < 25 }) {
                spots[near].1.append(sort)
            } else {
                spots.append((Rental(
                    id: "\(v["providerId"].str ?? "null")/v/\(v["id"].str ?? "null")", operator: `operator`, at: position, station: nil, address: nil, fleet: [], ride: sort.first,
                    docks: nil, docked: false, open: true, link: link(v) ?? `operator`.url
                ), [sort]))
            }
        }
        return out + spots.map { r, sorts in
            let f = Transitous.fleet(sorts)
            return r.copy {
                $0.fleet = f
                $0.ride = f.first!.ride
            }
        }
    }

    private static func fleet(_ sorts: [Pair<Ride, Bool>]) -> [Fleet] {
        sorts.groupedInOrder { $0 }.map { k, l in Fleet(ride: k.first, electric: k.second, count: l.count) }.sortedByDescending { $0.count }
    }

    private static func ride(_ formFactor: String?) -> Ride {
        switch formFactor {
        case "BICYCLE": .Bike
        case "CARGO_BICYCLE": .CargoBike
        case "SCOOTER_STANDING": .Scooter
        case "SCOOTER_SEATED", "MOPED": .Moped
        case "CAR": .Car
        default: .Other
        }
    }

    private static func electric(_ propulsion: String?) -> Bool { propulsion == "ELECTRIC" || propulsion == "ELECTRIC_ASSIST" }

    /// The operator's link to a station or a vehicle: its app opens on it.
    private static func link(_ e: JSON) -> String? {
        [e["rentalUriIOS"].str, e["rentalUriWeb"].str].compactMap { $0 }.first { u in
            Pattern("^[a-z][a-z0-9+.-]*:").containsMatchIn(u) && !u.hasPrefix("file:") && !u.hasPrefix("content:") && !u.hasPrefix("intent:")
        }
    }

    static func reached(_ answer: JSON) -> [Reached] {
        answer["all"].list.compactMap { r -> Reached? in
            let place = r["place"]
            guard let name = place["name"].str?.calm(), let at = LatLon.of(place["lat"].num, place["lon"].num), let minutes = r["duration"].int else { return nil }
            return Reached(name: name, at: at, minutes: minutes, modes: place["modes"].list.compactMap { $0.str }, importance: place["importance"].num ?? 0.0)
        }
    }

    static func stops(_ answer: JSON) -> [Stop] {
        let all = answer.list.compactMap { s -> Stop? in
            guard let name = s["name"].str, let position = LatLon.of(s["lat"].num, s["lon"].num), let id = s["parentId"].str ?? s["stopId"].str else { return nil }
            return Stop(name: name, position: position, id: id, modes: s["modes"].list.compactMap { $0.str }, importance: s["importance"].num ?? 0.0)
        }
        var kept = [Stop]()
        for s in all.sortedByDescending({ $0.importance }) {
            if let i = kept.firstIndex(where: { $0.name.folded() == s.name.folded() && Geodesy.quick($0.position, s.position) < 250 }) {
                kept[i] = kept[i].copy { $0.modes = ($0.modes + s.modes).distinct() }
            } else {
                kept.append(s)
            }
        }
        return kept
    }
}

extension Transitous: TransitReach {}

extension Instant {
    /// A moment as MOTIS reads it: to the second. Given millionths of a second, it reads another day altogether.
    func motis() -> String { Instant.ofEpochSecond(epochSecond).toString() }
}

private extension Sequence {
    /// Grouped by a key, in the order each key first comes.
    func groupedInOrder<K: Hashable>(_ key: (Element) -> K) -> [(K, [Element])] {
        var keys = [K]()
        var groups = [K: [Element]]()
        for element in self {
            let k = key(element)
            if groups[k] == nil { keys.append(k) }
            groups[k, default: []].append(element)
        }
        return keys.map { ($0, groups[$0]!) }
    }
}
