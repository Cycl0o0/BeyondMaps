import Foundation

/// Mapbox Directions v5: the routes the app drives with, with traffic, lanes, limits and spoken instructions.
final class MapboxDirections {
    private let http: Http
    private let quota: Quota
    private let token: String

    init(_ http: Http, _ quota: Quota, _ token: String) {
        self.http = http
        self.quota = quota
        self.token = token
    }

    var available: Bool { !token.isEmpty }

    func routes(_ request: RouteRequest) async throws -> [Route] {
        if !available { throw ServiceException(.NoKey, MapboxPlaces.NAME) }
        // Only the profile without live traffic can work back from a time of arrival.
        let driving = request.mode == .Drive
        let arriveBy = if case .ArriveBy = request.timing { true } else { false }
        let profile =
            switch request.mode {
            case .Drive: arriveBy ? "driving" : "driving-traffic"
            case .Walk: "walking"
            case .Cycle: "cycling"
            case .Transit: throw ServiceException(.BadRequest, MapboxPlaces.NAME)
            }
        try quota.spend(.MapboxDirections)
        // In the order of `Avoid`: a set keeps none.
        let exclude = Avoid.allCases.filter(request.avoid.contains).compactMap { it -> String? in
            if it == .Ferries { "ferry" } else if !driving { nil } else if it == .Tolls { "toll" } else { "motorway" }
        }
        let departAt: String? = if case .DepartAt(let at) = request.timing, driving { MapboxDirections.MINUTE.format(at.atZone(.UTC)) } else { nil }
        let arriveAt: String? = if case .ArriveBy(let at) = request.timing, driving { MapboxDirections.MINUTE.format(at.atZone(.UTC)) } else { nil }
        let http1 = Http.get(
            "\(MapboxPlaces.BASE)/directions/v5/mapbox/\(profile)/" + request.stops.map { $0.lonLat() }.joined(separator: ";"),
            [
                "alternatives": "\(request.alternatives && request.stops.count == 2)",
                "geometries": "polyline6",
                "overview": "full",
                "steps": "true",
                "banner_instructions": "true",
                "voice_instructions": "true",
                "roundabout_exits": "true",
                "voice_units": request.imperial ? "imperial" : "metric",
                "language": request.language,
                "annotations": profile == "driving-traffic" ? "congestion_numeric,maxspeed,closure,duration,distance" : driving ? "maxspeed,duration,distance" : "duration,distance",
                "enable_refresh": profile == "driving-traffic" ? "true" : nil,
                "exclude": exclude.joined(separator: ",").orNil,
                "depart_at": departAt,
                "arrive_by": arriveAt,
                "bearings": request.bearing.map { "\(($0.truncatingRemainder(dividingBy: 360) + 360).truncatingRemainder(dividingBy: 360).toInt()),60" + String(repeating: ";", count: request.stops.count - 1) },
                "access_token": token,
            ]
        )
        let text = try await http.text(MapboxPlaces.NAME, http1, secret: token)
        return try MapboxDirections.parse(text, http1.url.absoluteString, request.mode)
    }

    private static let MINUTE = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm'Z'", .ROOT)

    static func parse(_ text: String, _ url: String, _ mode: TravelMode) throws -> [Route] {
        guard let answer = try? JSON.parse(text) else { throw ServiceException(.BadAnswer, MapboxPlaces.NAME) }
        let code = answer["code"].str
        switch code {
        case "Ok": break
        case "NoRoute", "NoSegment": throw ServiceException(.NotFound, MapboxPlaces.NAME, code)
        default: throw ServiceException(.BadRequest, MapboxPlaces.NAME, answer["message"].str ?? code)
        }
        let routes = answer["routes"].list.enumerated().compactMap { i, r in route(r, mode, RawDirections(text, url, i)) }
        if routes.isEmpty { throw ServiceException(.NotFound, MapboxPlaces.NAME) }
        return routes
    }

    private static func route(_ r: JSON, _ mode: TravelMode, _ raw: RawDirections) -> Route? {
        let g = r["geometry"]
        let line = g.str.map { Polyline.decode($0, 6) } ?? g["coordinates"].list.compactMap { $0.lonLat }
        if line.count < 2 { return nil }
        let legs = r["legs"].list
        var steps = [Step]()
        for (legIndex, leg) in legs.enumerated() {
            let raws = leg["steps"].list
            for (i, s) in raws.enumerated() {
                let maneuver = s["maneuver"]
                guard let at = maneuver["location"].lonLat else { continue }
                // The banner about this maneuver is shown while travelling the step before it.
                let banners = raws[safe: i - 1]["bannerInstructions"].list
                let banner = banners.last
                steps.append(Step(
                    instruction: maneuver["instruction"].str ?? "",
                    maneuver: Maneuver(
                        type: maneuver["type"].str ?? "continue",
                        modifier: maneuver["modifier"].str,
                        exit: maneuver["exit"].int
                    ),
                    distanceM: s["distance"].num ?? 0.0,
                    durationS: s["duration"].num ?? 0.0,
                    at: at,
                    road: banner["primary"]["text"].str ?? [s["ref"].str, s["name"].str].compactMap { $0 }.joined(separator: " ").orNil,
                    sign: banner["secondary"]["text"].str ?? s["destinations"].str.map { $0.after(": ").components(separatedBy: ", ").take(2).joined(separator: ", ") },
                    bearingAfter: maneuver["bearing_after"].num,
                    travel: s["mode"].str,
                    prompts: s["voiceInstructions"].list.compactMap { v in
                        guard let beforeM = v["distanceAlongGeometry"].num, let text = v["announcement"].str else { return nil }
                        return Prompt(beforeM: beforeM, text: text)
                    },
                    lanes: lanes(banners, s)
                ))
            }
            // The arrival at a stop on the way is followed by a departure from it.
            if legIndex < legs.count - 1 && steps.last?.maneuver.type == "arrive" { steps[steps.count - 1] = steps.last!.copy { $0.maneuver = Maneuver(type: "arrive", modifier: "stop") } }
        }
        let annotations = legs.map { $0["annotation"] }
        let congestion = annotations.flatMap { $0["congestion_numeric"].list }.map { level($0.num) }
        let limits = annotations.flatMap { $0["maxspeed"].list }.map { m in m["speed"].num.map { m["unit"].str == "mph" ? $0 * 1.609344 : $0 } }
        let intersections = legs.flatMap { $0["steps"].list }.flatMap { $0["intersections"].list }
        // Positions of incidents are counted from the start of their leg.
        var offset = 0
        let incidents = legs.flatMap { leg -> [Incident] in
            let start = offset
            offset += leg["annotation"]["distance"].list.count
            return leg["incidents"].list.compactMap { incident($0, line, start) }
        }
        guard let distanceM = r["distance"].num, let durationS = r["duration"].num else { return nil }
        return Route(
            mode: mode,
            router: .Mapbox,
            distanceM: distanceM,
            durationS: durationS,
            summary: legs.compactMap { $0["summary"].str }.joined(separator: " / "),
            geometry: line,
            steps: steps,
            typicalS: r["duration_typical"].num,
            congestion: congestion.count == line.count - 1 ? spans(congestion) : [],
            limits: limits.count == line.count - 1 ? spans(limits).compactMap { s in s.value.map { Span(s.from, s.to, $0) } } : [],
            hasToll: intersections.contains { i in i["toll_collection"] != nil || i["classes"].list.contains { $0.str == "toll" } },
            hasFerry: steps.contains { $0.travel == "ferry" },
            incidents: incidents,
            raw: raw
        )
    }

    private static func lanes(_ banners: [JSON], _ step: JSON) -> [Lane] {
        if let drawn = banners.last(where: { b in b["sub"]["components"].list.contains { $0["type"].str == "lane" } }) {
            return drawn["sub"]["components"].list.filter { $0["type"].str == "lane" }.map { c in
                let directions = c["directions"].list.compactMap { $0.str }
                return Lane(indications: directions, use: c["active"].bool ? c["active_direction"].str ?? directions.first : nil)
            }
        }
        let lanes = step["intersections"][0]["lanes"].list
        // Lanes that all lead the same way say nothing.
        if lanes.count < 2 || lanes.allSatisfy({ $0["valid"].bool }) { return [] }
        return lanes.map { l in Lane(indications: l["indications"].list.compactMap { $0.str }, use: l["valid"].bool ? l["valid_indication"].str : nil) }
    }

    private static func level(_ numeric: Double?) -> Congestion {
        guard let numeric else { return .Unknown }
        return if numeric < 40 { .Low } else if numeric < 60 { .Moderate } else if numeric < 80 { .Heavy } else { .Severe }
    }

    private static func incident(_ i: JSON, _ line: [LatLon], _ offset: Int) -> Incident? {
        guard let start = i["geometry_index_start"].int, let end = i["geometry_index_end"].int else { return nil }
        let from = offset + start
        let to = offset + end
        guard let at = line[safe: from] else { return nil }
        return Incident(
            at: at,
            kind: i["type"].str ?? "miscellaneous",
            text: i["description"].str ?? i["long_description"].str ?? "",
            line: Array(line[from..<(to + 1).clamped(from + 1, line.count)]),
            road: i["affected_road_names"][0].str,
            until: instant(i["end_time"].str)
        )
    }
}
