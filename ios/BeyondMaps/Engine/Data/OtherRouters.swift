import Foundation

/// HERE Routing v8 and Public Transit v8: its routes beside the others', and the tolls and limits along a line of another.
final class HereRouting {
    private let http: Http
    private let quota: Quota
    private let key: String

    init(_ http: Http, _ quota: Quota, _ key: String) {
        self.http = http
        self.quota = quota
        self.key = key
    }

    var available: Bool { !key.isEmpty }

    private func ask(_ product: Product, _ request: Request) async throws -> JSON {
        if !available { throw ServiceException(.NoKey, HerePlaces.NAME) }
        try quota.spend(product)
        return try await http.json(HerePlaces.NAME, request, secret: key)
    }

    private func query(_ request: RouteRequest) throws -> Query {
        let transportMode =
            switch request.mode {
            case .Drive: "car"
            case .Walk: "pedestrian"
            case .Cycle: "bicycle"
            case .Transit: throw ServiceException(.BadRequest, HerePlaces.NAME)
            }
        let departureTime: String? = if case .DepartAt(let at) = request.timing { at.toString() } else { nil }
        let arrivalTime: String? = if case .ArriveBy(let at) = request.timing { at.toString() } else { nil }
        // In the order of `Avoid`: a set keeps none.
        let avoid = Avoid.allCases.filter(request.avoid.contains).map { it in
            switch it {
            case .Tolls: "tollRoad"
            case .Motorways: "controlledAccessHighway"
            case .Ferries: "ferry"
            }
        }
        return [
            "transportMode": transportMode,
            "origin": request.origin.latLon(),
            "destination": request.destination.latLon(),
            "departureTime": departureTime,
            "arrivalTime": arrivalTime,
            "avoid[features]": avoid.joined(separator: ",").orNil,
            "lang": request.language,
            "units": request.imperial ? "imperial" : "metric",
            "apiKey": key,
        ]
    }

    private func url(_ request: RouteRequest, _ extra: Query) throws -> Request {
        let base = Http.get("https://router.hereapi.com/v8/routes", try query(request) + extra)
        if request.stops.count == 2 { return base }
        var via = base.url
        for it in request.stops.drop(1).dropLast(1) { via.addQueryParameter("via", it.latLon()) }
        var asked = base
        asked.url = via
        return asked
    }

    func routes(_ request: RouteRequest) async throws -> [Route] {
        try await HereRouting.parse(
            // Only drives come with traffic, which HERE counts apart.
            ask(request.mode == .Drive ? .HereRoutes : .HereRoutesNoTraffic, url(request, [
                "return": "polyline,summary,actions,instructions,turnByTurnActions,typicalDuration" + (request.mode == .Drive ? ",tolls" : ""),
                "spans": request.mode == .Drive ? "maxSpeed" : nil,
                "tolls[summaries]": request.mode == .Drive ? "total" : nil,
                "currency": request.mode == .Drive ? "EUR" : nil,
                "alternatives": request.alternatives && request.stops.count == 2 ? "2" : nil,
            ])),
            request.mode
        )
    }

    /// Its trips by public transport (Public Transit API v8), beside Transitous's.
    func transit(_ request: RouteRequest, _ words: TransitWords) async throws -> [Route] {
        let time: Pair<String, String>? =
            switch request.timing {
            case .DepartAt(let at): Pair("departureTime", at.toString())
            case .ArriveBy(let at): Pair("arrivalTime", at.toString())
            case .Now: nil
            }
        var query: Query = [
            "origin": request.origin.latLon(), "destination": request.destination.latLon(),
            "return": "polyline,travelSummary,intermediate", "lang": request.language, "alternatives": "3", "apiKey": key,
        ]
        if let time { query[time.first] = time.second }
        let answer = try await ask(.HereTransit, Http.get("https://transit.router.hereapi.com/v8/routes", query))
        return try HereRouting.transitRoutes(answer, words)
    }

    /// The price of the tolls and the speed limits along a line another service computed.
    func along(_ line: [LatLon]) async throws -> (Toll?, [Span<Double>]) {
        let trace = HereRouting.thin(line)
        let body: JSON = [
            "trace": JSON(trace.map { p -> JSON in
                [
                    "lat": JSON(p.lat),
                    "lng": JSON(p.lon),
                ]
            }),
        ]
        let answer = try await ask(.HereImport, Http.post("https://router.hereapi.com/v8/import", body, [
            "transportMode": "car", "return": "polyline,summary,tolls", "tolls[summaries]": "total", "spans": "maxSpeed", "currency": "EUR", "apiKey": key,
        ]))
        let sections = answer["routes"][0]["sections"].list
        return (HereRouting.toll(sections), HereRouting.limits(sections, line))
    }

    /// HERE takes long lines, but not endless ones: straight stretches need few points.
    static func thin(_ line: [LatLon], _ max: Int = 3_000) -> [LatLon] {
        if line.count <= max { return line }
        let step = Double(line.count) / Double(max - 1)
        return stride(from: 0, to: max - 1, by: 1).map { line[(Double($0) * step).toInt()] } + [line.last!]
    }

    private static func toll(_ sections: [JSON]) -> Toll? {
        let totals = sections.compactMap { $0["summary"]["tolls"]["total"] }
        let amount = totals.sumOf { $0["value"].num ?? 0.0 }
        return amount > 0 ? Toll(amount: amount, currency: totals.first!["currency"].str ?? "EUR") : nil
    }

    /// HERE's limits, put on `line`: each stretch of it takes the limit of the nearest point of HERE's own line.
    private static func limits(_ sections: [JSON], _ line: [LatLon]) -> [Span<Double>] {
        var points = [LatLon]()
        var values = [Double?]()
        for section in sections {
            guard let own = section["polyline"].str.flatMap({ try? Polyline.decodeFlexible($0) }) else { continue }
            let spans = section["spans"].list
            for (i, span) in spans.enumerated() {
                let from = span["offset"].int ?? 0
                let to = spans[safe: i + 1]["offset"].int ?? own.count
                let limit = span["maxSpeed"].num.map { $0 * 3.6 }
                for k in stride(from: from, to: min(to, own.count), by: 1) {
                    points.append(own[k])
                    values.append(limit)
                }
            }
        }
        if points.count < 2 { return [] }
        var cursor = 0
        let onLine = stride(from: 0, to: line.count - 1, by: 1).map { i -> Double? in
            let middle = Geodesy.between(line[i], line[i + 1], 0.5)
            // Both lines run the same way: the search goes on from the last match.
            var best = cursor
            var bestOff = Double.greatestFiniteMagnitude
            var k = cursor
            var ahead = 0.0
            while k < points.count - 1 && ahead < 2_000 {
                let off = Geodesy.project(middle, points[k], points[k + 1]).1
                if off < bestOff {
                    bestOff = off
                    best = k
                }
                ahead += Geodesy.quick(points[k], points[k + 1])
                k += 1
            }
            if bestOff < 30 {
                cursor = best
                return values[best]
            }
            return nil
        }
        return spans(onLine).compactMap { s in s.value.map { Span(s.from, s.to, Double($0.roundToInt())) } }
    }

    static func transitRoutes(_ answer: JSON, _ words: TransitWords) throws -> [Route] {
        let routes = answer["routes"].list.compactMap { transitRoute($0, words) }
        if routes.isEmpty { throw ServiceException(.NotFound, HerePlaces.NAME, answer["notices"][0]["title"].str) }
        return routes
    }

    private static func transitRoute(_ r: JSON, _ words: TransitWords) -> Route? {
        let sections = r["sections"].list
        var legs = [Leg]()
        for (i, s) in sections.enumerated() {
            guard let leg = HereRouting.leg(s, i == 0, i == sections.count - 1, words) else { return nil }
            legs.append(leg)
        }
        // A walk alone is no trip by public transport.
        if !legs.contains(where: { !$0.isWalk }) { return nil }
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
        let departure = legs.first!.departure
        let arrival = legs.last!.arrival
        return Route(
            mode: .Transit,
            router: .Here,
            distanceM: distance,
            durationS: Double(arrival.epochSecond - departure.epochSecond),
            summary: legs.filter { !$0.isWalk }.compactMap { $0.line }.joined(separator: " → "),
            geometry: line,
            steps: steps,
            legs: legs,
            departure: departure,
            arrival: arrival
        )
    }

    /// HERE's modes in MOTIS's words, which the app knows.
    private static let MODES: [String: String] = [
        "pedestrian": "WALK", "highSpeedTrain": "HIGHSPEED_RAIL", "intercityTrain": "LONG_DISTANCE", "interRegionalTrain": "REGIONAL_FAST_RAIL",
        "regionalTrain": "REGIONAL_RAIL", "cityTrain": "SUBURBAN", "subway": "SUBWAY", "monorail": "SUBWAY", "lightRail": "TRAM",
        "bus": "BUS", "privateBus": "BUS", "busRapid": "BUS", "ferry": "FERRY", "aerial": "AERIAL_LIFT", "inclined": "FUNICULAR", "flight": "AIRPLANE",
    ]

    private static func leg(_ s: JSON, _ first: Bool, _ last: Bool, _ words: TransitWords) -> Leg? {
        let transport = s["transport"]
        let mode = s["type"].str == "pedestrian" ? "WALK" : transport["mode"].str.flatMap { MODES[$0] } ?? "BUS"
        guard let from = visit(s["departure"], first ? words.start : nil),
              let to = visit(s["arrival"], last ? words.destination : nil),
              let departure = from.time,
              let arrival = to.time
        else { return nil }
        return Leg(
            mode: mode,
            line: transport["shortName"].str ?? transport["name"].str,
            headsign: transport["headsign"].str?.calm(),
            agency: s["agency"]["name"].str,
            from: from,
            to: to,
            departure: departure,
            arrival: arrival,
            scheduledDeparture: from.scheduled,
            realtime: s["departure"]["delay"].num != nil,
            cancelled: false,
            stops: s["intermediateStops"].list.compactMap { visit($0["departure"], nil) },
            distanceM: s["travelSummary"]["length"].num,
            color: Transitous.color(transport["color"].str),
            textColor: Transitous.color(transport["textColor"].str),
            geometry: s["polyline"].str.flatMap { try? Polyline.decodeFlexible($0) }.flatMap { $0.count > 1 ? $0 : nil } ?? [from.position, to.position],
            tripId: nil
        )
    }

    /// Where a ride or a walk starts or ends: a stop, or the start and the end of the trip, which HERE leaves unnamed.
    private static func visit(_ e: JSON?, _ end: String?) -> StopVisit? {
        let place = e["place"]
        let time = instant(e["time"].str)
        guard let name = place["name"].str ?? end, let position = LatLon.of(place["location"]["lat"].num, place["location"]["lng"].num) else { return nil }
        return StopVisit(
            name: name,
            position: position,
            stopId: place["id"].str,
            time: time,
            // A delay is given only with real-time data: the timetable's time is what is left without it.
            scheduled: e["delay"].num.flatMap { d in time?.minusSeconds(d.toLong()) } ?? time,
            platform: place["platform"].str
        )
    }

    static func parse(_ answer: JSON, _ mode: TravelMode) throws -> [Route] {
        let routes = answer["routes"].list.compactMap { route($0, mode) }
        if routes.isEmpty { throw ServiceException(.NotFound, HerePlaces.NAME, answer["notices"][0]["title"].str) }
        return routes
    }

    private static func route(_ r: JSON, _ mode: TravelMode) -> Route? {
        let sections = r["sections"].list
        var line = [LatLon]()
        var steps = [Step]()
        var limits = [Span<Double>]()
        var roads = Roads()
        for (index, section) in sections.enumerated() {
            let own = section["polyline"].str.flatMap { try? Polyline.decodeFlexible($0) } ?? []
            if own.isEmpty { return nil }
            let turns = section["turnByTurnActions"].list
            for a in section["actions"].list {
                guard let action = a["action"].str else { continue }
                // The arrival of a section that is not the last is told by the next departure.
                if action == "arrive" && index < sections.count - 1 { continue }
                let at = (a["offset"].int ?? 0).clamped(0, own.count - 1)
                let length = a["length"].num ?? 0.0
                let turn = turns.first { $0["offset"].int == a["offset"].int && $0["action"].str == action }
                let next = turn["nextRoad"]
                steps.append(Step(
                    instruction: instruction(a["instruction"].str ?? "", length),
                    maneuver: maneuver(action, a["direction"].str, a["severity"].str, a["exit"].int),
                    distanceM: length,
                    durationS: a["duration"].num ?? 0.0,
                    at: own[at],
                    road: [next["number"][0]["value"].str, next["name"][0]["value"].str].compactMap { $0 }.joined(separator: " ").orNil,
                    sign: next["toward"].list.compactMap { $0["value"].str }.take(2).joined(separator: ", ").orNil,
                    bearingAfter: own[safe: at + 1].map { Geodesy.bearing(own[at], $0) }
                ))
            }
            for t in turns {
                guard let road = t["nextRoad"]["number"][0]["value"].str ?? t["nextRoad"]["name"][0]["value"].str else { continue }
                roads[road] = (roads[road] ?? 0.0) + (t["length"].num ?? 0.0)
            }
            let base = !line.isEmpty && line.last == own.first ? line.count - 1 : line.count
            let spans = section["spans"].list
            for (i, s) in spans.enumerated() {
                guard let value = s["maxSpeed"].num.map({ Double(($0 * 3.6).roundToInt()) }) else { continue }
                limits.append(Span(base + (s["offset"].int ?? 0), base + (spans[safe: i + 1]["offset"].int ?? (own.count - 1)), value))
            }
            line += base == line.count ? own : own.drop(1)
        }
        if line.count < 2 || steps.isEmpty { return nil }
        let toll = HereRouting.toll(sections)
        let typical = sections.compactMap { $0["summary"]["typicalDuration"].num }
        return Route(
            mode: mode,
            router: .Here,
            distanceM: sections.sumOf { $0["summary"]["length"].num ?? 0.0 },
            durationS: sections.sumOf { $0["summary"]["duration"].num ?? 0.0 },
            summary: longest(roads),
            geometry: line,
            steps: steps,
            typicalS: typical.count == sections.count ? typical.sumOf { $0 } : nil,
            limits: limits,
            hasToll: toll != nil,
            hasFerry: sections.contains { $0["transport"]["mode"].str == "ferry" },
            toll: toll,
            notices: sections.flatMap { $0["notices"].list }.compactMap { $0["title"].str }.distinct()
        )
    }

    /// Meters by road, the roads in the order they come: a dictionary keeps none.
    struct Roads {
        private(set) var keys: [String] = []
        private var meters: [String: Double] = [:]

        subscript(road: String) -> Double? {
            get { meters[road] }
            set {
                if let newValue {
                    if meters.updateValue(newValue, forKey: road) == nil { keys.append(road) }
                } else if meters.removeValue(forKey: road) != nil {
                    keys.removeAll { $0 == road }
                }
            }
        }
    }

    /// The two roads the most distance is covered on, in the order travelled.
    static func longest(_ roads: Roads) -> String {
        let kept = Set(roads.keys.sortedByDescending { roads[$0]! }.take(2))
        return roads.keys.filter { kept.contains($0) }.joined(separator: ", ")
    }

    /// HERE ends its instructions with how far to go ("… Go for 208 m."), which the app shows apart.
    private static func instruction(_ text: String, _ length: Double) -> String {
        if length > 0, let cut = text.range(of: ". ", options: .backwards), cut.lowerBound > text.startIndex, text[cut.lowerBound...].contains(where: \.isNumber) {
            return String(text[...cut.lowerBound])
        }
        return text
    }

    private static func maneuver(_ action: String, _ direction: String?, _ severity: String?, _ exit: Int?) -> Maneuver {
        let side = direction == "left" || direction == "right" ? direction : nil
        let turn =
            switch (side, severity) {
            case (nil, _): "straight"
            case (let side?, "light"): "slight \(side)"
            case (let side?, "heavy"): "sharp \(side)"
            case (let side?, _): side
            }
        let slight = side.map { "slight \($0)" } ?? "straight"
        return switch action {
        case "depart": Maneuver(type: "depart")
        case "arrive": Maneuver(type: "arrive")
        case "turn": Maneuver(type: "turn", modifier: turn)
        case "uTurn": Maneuver(type: "turn", modifier: "uturn")
        case "keep": Maneuver(type: "fork", modifier: slight)
        case "ramp", "enterHighway": Maneuver(type: "on ramp", modifier: slight)
        case "exit": Maneuver(type: "off ramp", modifier: slight)
        case "roundaboutEnter", "roundaboutPass": Maneuver(type: "roundabout", modifier: turn, exit: exit)
        case "roundaboutExit": Maneuver(type: "exit roundabout", modifier: turn, exit: exit)
        default: Maneuver(type: "continue", modifier: "straight")
        }
    }
}

/// TomTom's routes: its Routing API of before Orbis, which also goes on foot and by bike; by car, with the traffic of the moment.
final class TomTomRouting {
    private let http: Http
    private let quota: Quota
    private let key: String

    init(_ http: Http, _ quota: Quota, _ key: String) {
        self.http = http
        self.quota = quota
        self.key = key
    }

    func routes(_ request: RouteRequest) async throws -> [Route] {
        if key.isEmpty { throw ServiceException(.NoKey, TomTomPlaces.NAME) }
        let mode =
            switch request.mode {
            case .Drive: "car"
            case .Walk: "pedestrian"
            case .Cycle: "bicycle"
            case .Transit: throw ServiceException(.BadRequest, TomTomPlaces.NAME)
            }
        try quota.spend(.TomTomRoutes)
        let drive = request.mode == .Drive
        let departAt: String? = if case .DepartAt(let at) = request.timing { at.toString() } else { nil }
        let arriveAt: String? = if case .ArriveBy(let at) = request.timing { at.toString() } else { nil }
        let base = Http.get(
            "\(TomTomPlaces.BASE)/routing/1/calculateRoute/\(request.stops.map { $0.latLon() }.joined(separator: ":"))/json",
            [
                "travelMode": mode, "instructionsType": "text", "language": request.language.hasPrefix("fr") ? "fr-FR" : "en-GB",
                "routeRepresentation": "polyline", "maxAlternatives": request.alternatives && request.stops.count == 2 ? "2" : nil,
                "traffic": "\(drive)", "computeTravelTimeFor": drive ? "all" : nil,
                "departAt": departAt,
                "arriveAt": arriveAt,
                // This API takes its key in the address, not in a header.
                "key": key,
            ]
        )
        var url = base.url
        // In the order of `Avoid`: a set keeps none.
        for it in Avoid.allCases.filter(request.avoid.contains) {
            let avoid =
                switch it {
                case .Tolls: "tollRoads"
                case .Motorways: "motorways"
                case .Ferries: "ferries"
                }
            url.addQueryParameter("avoid", avoid)
        }
        if drive { for it in ["tollRoad", "ferry"] { url.addQueryParameter("sectionType", it) } }
        var asked = base
        asked.url = url
        return try await TomTomRouting.parse(http.json(TomTomPlaces.NAME, asked, secret: key), request.mode)
    }

    static func parse(_ answer: JSON, _ mode: TravelMode) throws -> [Route] {
        let routes = answer["routes"].list.compactMap { route($0, mode) }
        if routes.isEmpty { throw ServiceException(.NotFound, TomTomPlaces.NAME) }
        return routes
    }

    private static func route(_ r: JSON, _ mode: TravelMode) -> Route? {
        var line = [LatLon]()
        for leg in r["legs"].list {
            let points = leg["points"].list.compactMap { LatLon.of($0["latitude"].num, $0["longitude"].num) }
            line += !line.isEmpty && points.first == line.last ? points.drop(1) : points
        }
        if line.count < 2 { return nil }
        let summary = r["summary"]
        let length = summary["lengthInMeters"].num ?? Geodesy.length(line)
        let instructions = r["guidance"]["instructions"].list
        var roads = HereRouting.Roads()
        let steps = instructions.enumerated().compactMap { i, ins -> Step? in
            let next = instructions[safe: i + 1]
            let index = ins["pointIndex"].int?.clamped(0, line.count - 1)
            guard let at = index.map({ line[$0] }) ?? LatLon.of(ins["point"]["latitude"].num, ins["point"]["longitude"].num) else { return nil }
            let from = ins["routeOffsetInMeters"].num ?? 0.0
            let distance = max((next["routeOffsetInMeters"].num ?? length) - from, 0.0)
            let seconds = max((next["travelTimeInSeconds"].num ?? summary["travelTimeInSeconds"].num ?? 0.0) - (ins["travelTimeInSeconds"].num ?? 0.0), 0.0)
            if let street = ins["street"].str { roads[street] = (roads[street] ?? 0.0) + distance }
            return Step(
                instruction: ins["message"].str ?? "",
                maneuver: maneuver(ins["maneuver"].str, ins["roundaboutExitNumber"].int),
                distanceM: distance,
                durationS: seconds,
                at: at,
                road: ins["street"].str,
                sign: ins["signpostText"].str,
                bearingAfter: index.flatMap { line[safe: $0 + 1] }.map { Geodesy.bearing(at, $0) }
            )
        }
        if steps.isEmpty { return nil }
        let sections = r["sections"].list.compactMap { $0["sectionType"].str }
        guard let durationS = summary["travelTimeInSeconds"].num else { return nil }
        return Route(
            mode: mode,
            router: .TomTom,
            distanceM: length,
            durationS: durationS,
            summary: HereRouting.longest(roads),
            geometry: line,
            steps: steps,
            typicalS: summary["historicTrafficTravelTimeInSeconds"].num,
            hasToll: sections.contains("TOLL_ROAD"),
            hasFerry: sections.contains("FERRY")
        )
    }

    /// TomTom's maneuvers in Mapbox's words.
    private static func maneuver(_ code: String?, _ exit: Int?) -> Maneuver {
        switch code {
        case "DEPART": Maneuver(type: "depart")
        case "ARRIVE", "ARRIVE_LEFT", "ARRIVE_RIGHT", "WAYPOINT_LEFT", "WAYPOINT_RIGHT", "WAYPOINT_REACHED": Maneuver(type: "arrive")
        case "TURN_LEFT": Maneuver(type: "turn", modifier: "left")
        case "TURN_RIGHT": Maneuver(type: "turn", modifier: "right")
        case "BEAR_LEFT": Maneuver(type: "turn", modifier: "slight left")
        case "BEAR_RIGHT": Maneuver(type: "turn", modifier: "slight right")
        case "SHARP_LEFT": Maneuver(type: "turn", modifier: "sharp left")
        case "SHARP_RIGHT": Maneuver(type: "turn", modifier: "sharp right")
        case "KEEP_LEFT": Maneuver(type: "fork", modifier: "slight left")
        case "KEEP_RIGHT": Maneuver(type: "fork", modifier: "slight right")
        case "MAKE_UTURN", "TRY_MAKE_UTURN": Maneuver(type: "turn", modifier: "uturn")
        case "ENTER_MOTORWAY", "ENTER_FREEWAY", "ENTER_HIGHWAY", "ENTRANCE_RAMP": Maneuver(type: "on ramp", modifier: "straight")
        case "TAKE_EXIT", "MOTORWAY_EXIT_RIGHT": Maneuver(type: "off ramp", modifier: "slight right")
        case "MOTORWAY_EXIT_LEFT": Maneuver(type: "off ramp", modifier: "slight left")
        case "ROUNDABOUT_CROSS": Maneuver(type: "roundabout", modifier: "straight", exit: exit)
        case "ROUNDABOUT_RIGHT": Maneuver(type: "roundabout", modifier: "right", exit: exit)
        case "ROUNDABOUT_LEFT": Maneuver(type: "roundabout", modifier: "left", exit: exit)
        case "ROUNDABOUT_BACK": Maneuver(type: "roundabout", modifier: "uturn", exit: exit)
        default: Maneuver(type: "continue", modifier: "straight")
        }
    }
}

/// Esri's routes (World Route): by car with the traffic of the moment, and on foot. It has none by bike.
final class EsriRouting {
    private let http: Http
    private let quota: Quota
    private let key: String

    init(_ http: Http, _ quota: Quota, _ key: String) {
        self.http = http
        self.quota = quota
        self.key = key
    }

    func routes(_ request: RouteRequest) async throws -> [Route] {
        if key.isEmpty { throw ServiceException(.NoKey, EsriPlaces.NAME) }
        // Its roads to avoid come with those of its way of travelling, which would have to be given whole: it is left out.
        if request.mode == .Cycle || request.mode == .Transit || !request.avoid.isEmpty { throw ServiceException(.BadRequest, EsriPlaces.NAME) }
        try quota.spend(.EsriRoutes)
        let french = request.language.hasPrefix("fr")
        // A site is given the points alone: it writes them out as Esri takes them, with its way of walking
        // (web/src/rules.ts). Written whole in an address, what guards a site may take them for an attack and stop them.
        let through = key == Doors.KEY
        let stops = through ? request.stops.map { $0.lonLat() }.joined(separator: ";") : JSON([
            ("features", JSON(request.stops.enumerated().map { i, p -> JSON in
                let name =
                    switch i {
                    case 0: french ? "votre départ" : "your start"
                    case request.stops.count - 1: french ? "votre destination" : "your destination"
                    default: french ? "l'étape \(i)" : "stop \(i)"
                    }
                return [
                    "geometry": ["x": JSON(p.lon), "y": JSON(p.lat)],
                    // Named, or its directions say "Location 2".
                    "attributes": ["Name": JSON(name)],
                ]
            })),
        ]).toString()
        let start = if case .DepartAt(let at) = request.timing { "\(at.toEpochMilli())" } else { "now" }
        let answer = try await http.esri(key, "https://route-api.arcgis.com/arcgis/rest/services/World/Route/NAServer/Route_World/solve", [
            "f": "json", "stops": stops, "returnDirections": "true", "returnRoutes": "true", "returnStops": "false",
            "outputLines": "esriNAOutputLineTrueShape", "outSR": "4326", "directionsLanguage": french ? "fr" : "en",
            "directionsLengthUnits": "esriNAUKilometers", "directionsOutputType": "esriDOTComplete", "startTime": start,
            "travelMode": request.mode != .Walk ? nil : through ? "walk" : EsriRouting.WALKING,
        ])
        return try EsriRouting.parse(answer, request.mode)
    }

    /// Its way of walking, as `retrieveTravelModes` gives it: it is only taken whole.
    private static let WALKING = #"{"attributeParameterValues":[{"attributeName":"WalkTime","parameterName":"Walking Speed (km/h)","value":5},{"attributeName":"Avoid Private Roads","parameterName":"Restriction Usage","value":"AVOID_MEDIUM"},{"attributeName":"Avoid Roads Unsuitable for Pedestrians","parameterName":"Restriction Usage","value":"AVOID_HIGH"},{"attributeName":"Preferred for Pedestrians","parameterName":"Restriction Usage","value":"PREFER_LOW"},{"attributeName":"Walking","parameterName":"Restriction Usage","value":"PROHIBITED"}],"description":"Follows paths and roads that allow pedestrian traffic and finds solutions that optimize travel time. The walking speed is set to 5 kilometers per hour.","distanceAttributeName":"Kilometers","id":"caFAgoThrvUpkFBW","impedanceAttributeName":"WalkTime","name":"Walking Time","restrictionAttributeNames":["Avoid Private Roads","Avoid Roads Unsuitable for Pedestrians","Preferred for Pedestrians","Walking"],"simplificationTolerance":2,"simplificationToleranceUnits":"esriMeters","timeAttributeName":"WalkTime","type":"WALK","useHierarchy":true,"uturnAtJunctions":"esriNFSBAllowBacktrack"}"#

    static func parse(_ answer: JSON, _ mode: TravelMode) throws -> [Route] {
        let feature = answer["routes"]["features"][0]
        let line = feature["geometry"]["paths"].list.flatMap { path in path.list.compactMap { LatLon.of($0[1].num, $0[0].num) } }
            .reduce(into: [LatLon]()) { all, p in if all.last != p { all.append(p) } }
        if line.count < 2 { throw ServiceException(.NotFound, EsriPlaces.NAME, answer["error"]["message"].str) }
        let attributes = feature["attributes"]
        guard let minutes = attributes["Total_TravelTime"].num.flatMap({ $0 > 0 ? $0 : nil }) ?? attributes["Total_WalkTime"].num else { throw ServiceException(.NotFound, EsriPlaces.NAME) }
        // Each direction starts where the length of those before it ends, along the line.
        var along = [Double](repeating: 0.0, count: line.count)
        for i in 1..<line.count { along[i] = along[i - 1] + Geodesy.quick(line[i - 1], line[i]) }
        var done = 0.0
        var cursor = 0
        var roads = HereRouting.Roads()
        let features = answer["directions"][0]["features"].list
        let steps = features.enumerated().compactMap { i, f -> Step? in
            let a = f["attributes"]
            let type = a["maneuverType"].str
            let meters = (a["length"].num ?? 0.0) * 1000
            while cursor < line.count - 1 && along[cursor + 1] <= done { cursor += 1 }
            let at = line[cursor]
            done += meters
            // Its first direction only says where it starts; the next one says which way to go.
            if type == "esriDMTDepart" && meters == 0.0 && i < features.count - 1 { return nil }
            let text = a["text"].str ?? ""
            if let road = ROAD.find(text)?.groupValues[1].trimmed { roads[road] = (roads[road] ?? 0.0) + meters }
            return Step(
                instruction: text,
                maneuver: i == 1 && features.first!["attributes"]["maneuverType"].str == "esriDMTDepart" ? Maneuver(type: "depart") : maneuver(type),
                distanceM: meters,
                durationS: (a["time"].num ?? 0.0) * 60,
                at: at,
                bearingAfter: line[safe: cursor + 1].map { Geodesy.bearing(at, $0) }
            )
        }
        return [
            Route(
                mode: mode,
                router: .Esri,
                distanceM: (attributes["Total_Kilometers"].num ?? 0.0) * 1000,
                durationS: minutes * 60,
                summary: HereRouting.longest(roads),
                geometry: line,
                steps: steps,
                hasFerry: features.contains { $0["attributes"]["maneuverType"].str == "esriDMTFerry" }
            ),
        ]
    }

    /// The road a direction leads onto: « … sur Rue de la Gare », « … onto Main Street ».
    private static let ROAD = Pattern(#"(?:\bsur|\bonto|\bon) ((?:[^ ,]+ ?){1,6}?)(?:$|,| pour | to | toward| vers )"#)

    /// Esri's maneuvers in Mapbox's words.
    private static func maneuver(_ type: String?) -> Maneuver {
        switch type {
        case "esriDMTDepart": Maneuver(type: "depart")
        case "esriDMTStop": Maneuver(type: "arrive")
        case "esriDMTTurnLeft", "esriDMTTurnLeftLeft", "esriDMTTurnLeftRight": Maneuver(type: "turn", modifier: "left")
        case "esriDMTTurnRight", "esriDMTTurnRightRight", "esriDMTTurnRightLeft": Maneuver(type: "turn", modifier: "right")
        case "esriDMTBearLeft": Maneuver(type: "turn", modifier: "slight left")
        case "esriDMTBearRight": Maneuver(type: "turn", modifier: "slight right")
        case "esriDMTSharpLeft": Maneuver(type: "turn", modifier: "sharp left")
        case "esriDMTSharpRight": Maneuver(type: "turn", modifier: "sharp right")
        case "esriDMTUTurn": Maneuver(type: "turn", modifier: "uturn")
        case "esriDMTForkLeft": Maneuver(type: "fork", modifier: "slight left")
        case "esriDMTForkRight": Maneuver(type: "fork", modifier: "slight right")
        case "esriDMTForkCenter": Maneuver(type: "fork", modifier: "straight")
        case "esriDMTRoundabout": Maneuver(type: "roundabout", modifier: "straight")
        case "esriDMTHighwayMerge": Maneuver(type: "merge", modifier: "slight left")
        case "esriDMTHighwayExit", "esriDMTRampRight": Maneuver(type: "off ramp", modifier: "slight right")
        case "esriDMTRampLeft": Maneuver(type: "off ramp", modifier: "slight left")
        default: Maneuver(type: "continue", modifier: "straight")
        }
    }
}

/// Valhalla, on OpenStreetMap data and without a key: the last resort, on a community server asked sparingly.
final class ValhallaRouting {
    private let http: Http
    private let quota: Quota
    private let pace = Pace(2_000)

    init(_ http: Http, _ quota: Quota) {
        self.http = http
        self.quota = quota
    }

    func routes(_ request: RouteRequest) async throws -> [Route] {
        let costing =
            switch request.mode {
            case .Drive: "auto"
            case .Walk: "pedestrian"
            case .Cycle: "bicycle"
            case .Transit: throw ServiceException(.BadRequest, ValhallaRouting.NAME)
            }
        var body = JSON.Fields()
        body["locations"] = JSON(request.stops.map { p -> JSON in ["lat": JSON(p.lat), "lon": JSON(p.lon)] })
        body["costing"] = JSON(costing)
        // Quiet: as far from the roads as Valhalla goes, a little away from the hills and from bad surfaces.
        if request.mode == .Cycle && request.quiet {
            body["costing_options"] = [
                "bicycle": [
                    "bicycle_type": "Hybrid",
                    "use_roads": 0.05,
                    "use_living_streets": 0.9,
                    "use_hills": 0.4,
                    "avoid_bad_surfaces": 0.4,
                ],
            ]
        }
        if request.mode == .Drive && !request.avoid.isEmpty {
            var auto = JSON.Fields()
            if request.avoid.contains(.Tolls) { auto["use_tolls"] = 0 }
            if request.avoid.contains(.Motorways) { auto["use_highways"] = 0 }
            if request.avoid.contains(.Ferries) { auto["use_ferry"] = 0 }
            body["costing_options"] = ["auto": .object(auto)]
        }
        body["units"] = JSON(request.imperial ? "miles" : "kilometers")
        body["language"] = JSON(request.language)
        if request.alternatives && !request.quiet && request.stops.count == 2 { body["alternates"] = 2 }
        try await pace.wait()
        try quota.spend(.Valhalla)
        let answer: JSON
        do {
            answer = try await http.json(ValhallaRouting.NAME, Http.post("https://valhalla1.openstreetmap.de/route", .object(body), headers: ["X-Client-Id": "beyondmaps"]))
        } catch let e as ServiceException {
            // No road near a point, or no way between them, comes as a refused request.
            throw e.failure == .BadRequest ? ServiceException(.NotFound, ValhallaRouting.NAME, e.message) : e
        }
        return try ValhallaRouting.parse(answer, request.mode).map { $0.copy { $0.quiet = request.quiet } }
    }

    static let NAME = "Valhalla"

    static func parse(_ answer: JSON, _ mode: TravelMode) throws -> [Route] {
        let routes = ([answer["trip"]] + answer["alternates"].list.map { $0["trip"] }).compactMap { route($0, mode) }
        if routes.isEmpty { throw ServiceException(.BadAnswer, NAME) }
        return routes
    }

    private static func route(_ trip: JSON?, _ mode: TravelMode) -> Route? {
        let unit = trip["units"].str == "miles" ? 1_609.344 : 1_000.0
        var line = [LatLon]()
        var steps = [Step]()
        var roads = HereRouting.Roads()
        for leg in trip["legs"].list {
            guard let shape = leg["shape"].str else { return nil }
            let own = Polyline.decode(shape, 6)
            if own.isEmpty { return nil }
            for m in leg["maneuvers"].list {
                let length = (m["length"].num ?? 0.0) * unit
                let road = m["street_names"][0].str
                if let road { roads[road] = (roads[road] ?? 0.0) + length }
                steps.append(Step(
                    instruction: m["instruction"].str ?? "",
                    maneuver: maneuver(m["type"].int ?? 0, m["roundabout_exit_count"].int),
                    distanceM: length,
                    durationS: m["time"].num ?? 0.0,
                    at: own[(m["begin_shape_index"].int ?? 0).clamped(0, own.count - 1)],
                    road: road,
                    sign: m["sign"]["exit_toward_elements"].list.compactMap { $0["text"].str }.take(2).joined(separator: ", ").orNil,
                    bearingAfter: m["bearing_after"].num,
                    travel: [28, 29].contains(m["type"].int) ? "ferry" : nil
                ))
            }
            line += !line.isEmpty && line.last == own.first ? own.drop(1) : own
        }
        if line.count < 2 || steps.isEmpty { return nil }
        guard let length = trip["summary"]["length"].num, let time = trip["summary"]["time"].num else { return nil }
        return Route(
            mode: mode,
            router: .Valhalla,
            distanceM: length * unit,
            durationS: time,
            summary: HereRouting.longest(roads),
            geometry: line,
            steps: steps,
            hasToll: trip["summary"]["has_toll"].bool,
            hasFerry: trip["summary"]["has_ferry"].bool
        )
    }

    private static func maneuver(_ type: Int, _ exit: Int?) -> Maneuver {
        switch type {
        case 1, 2, 3: Maneuver(type: "depart")
        case 4, 5, 6: Maneuver(type: "arrive")
        case 9: Maneuver(type: "turn", modifier: "slight right")
        case 10: Maneuver(type: "turn", modifier: "right")
        case 11: Maneuver(type: "turn", modifier: "sharp right")
        case 12, 13: Maneuver(type: "turn", modifier: "uturn")
        case 14: Maneuver(type: "turn", modifier: "sharp left")
        case 15: Maneuver(type: "turn", modifier: "left")
        case 16: Maneuver(type: "turn", modifier: "slight left")
        case 17: Maneuver(type: "on ramp", modifier: "straight")
        case 18: Maneuver(type: "on ramp", modifier: "slight right")
        case 19: Maneuver(type: "on ramp", modifier: "slight left")
        case 20: Maneuver(type: "off ramp", modifier: "slight right")
        case 21: Maneuver(type: "off ramp", modifier: "slight left")
        case 23: Maneuver(type: "fork", modifier: "slight right")
        case 24: Maneuver(type: "fork", modifier: "slight left")
        case 25: Maneuver(type: "merge", modifier: "straight")
        case 37: Maneuver(type: "merge", modifier: "slight right")
        case 38: Maneuver(type: "merge", modifier: "slight left")
        case 26: Maneuver(type: "roundabout", modifier: "straight", exit: exit)
        case 27: Maneuver(type: "exit roundabout", modifier: "straight", exit: exit)
        default: Maneuver(type: "continue", modifier: "straight")
        }
    }
}

extension RouteRequest {
    /// When a route leaves, for showing a time of arrival.
    func departure(_ now: Instant) -> Instant {
        if case .DepartAt(let at) = timing { at } else { now }
    }
}

private extension URL {
    /// A parameter more after the others, even one of a name already there.
    mutating func addQueryParameter(_ name: String, _ value: String) {
        var parts = URLComponents(url: self, resolvingAgainstBaseURL: false)!
        let more = Query.encode(name) + "=" + Query.encode(value)
        parts.percentEncodedQuery = parts.percentEncodedQuery.map { $0 + "&" + more } ?? more
        self = parts.url!
    }
}
