import Foundation

enum TravelMode: String, CaseIterable, Hashable {
    case Drive, Transit, Walk, Cycle
}

/// Who computed a route.
enum Router: String, CaseIterable, Hashable {
    case Mapbox, Here, TomTom, Esri, Valhalla, Transitous

    var label: String { self == .Here ? "HERE" : rawValue }

    var service: Service? {
        switch self {
        case .Mapbox: .Mapbox
        case .Here: .Here
        case .TomTom: .TomTom
        case .Esri: .Esri
        case .Valhalla, .Transitous: nil
        }
    }
}

/// A maneuver in Mapbox's words (`turn` + `slight left`), which the other routers are translated to.
struct Maneuver: Hashable {
    var type: String
    var modifier: String? = nil
    var exit: Int? = nil
}

/// A lane before a maneuver. `use` is the indication to follow in it, nil when the lane does not serve the route.
struct Lane: Hashable {
    let indications: [String]
    let use: String?
}

/// What to say, and how many meters before the end of the step.
struct Prompt: Hashable {
    let beforeM: Double
    let text: String
}

struct Step: Hashable, Copying {
    var instruction: String
    var maneuver: Maneuver
    var distanceM: Double
    var durationS: Double

    /// Where the maneuver is.
    var at: LatLon

    /// The road the maneuver leads onto, for the banner.
    var road: String? = nil

    /// What the signs say there, or the direction, when the service gives it.
    var sign: String? = nil
    var bearingAfter: Double? = nil

    /// `ferry`, `pushing bike`… when it is not the mode of the route.
    var travel: String? = nil
    var prompts: [Prompt] = []

    /// The lanes just before the maneuver that starts this step.
    var lanes: [Lane] = []
}

/// A value holding between two points of a route's line.
struct Span<T: Hashable>: Hashable {
    let from: Int
    let to: Int
    let value: T

    init(_ from: Int, _ to: Int, _ value: T) {
        self.from = from
        self.to = to
        self.value = value
    }
}

enum Congestion: String, CaseIterable, Hashable, Comparable {
    case Unknown, Low, Moderate, Heavy, Severe

    static func < (a: Congestion, b: Congestion) -> Bool { allCases.firstIndex(of: a)! < allCases.firstIndex(of: b)! }
}

struct Toll: Hashable {
    let amount: Double
    let currency: String
}

struct Incident: Hashable {
    var at: LatLon
    var kind: String
    var text: String
    var delayS: Double? = nil
    var line: [LatLon] = []
    var road: String? = nil
    var until: Instant? = nil
}

/// What a service says of a way: how long, and how far.
struct Eta: Hashable {
    let router: Router
    let durationS: Double
    let distanceM: Double
}

/// The answer a route came from, kept for the length of a trip.
final class RawDirections: Hashable {
    let json: String
    let url: String
    let index: Int

    init(_ json: String, _ url: String, _ index: Int) {
        self.json = json
        self.url = url
        self.index = index
    }

    static func == (a: RawDirections, b: RawDirections) -> Bool { a === b }

    func hash(into hasher: inout Hasher) { hasher.combine(ObjectIdentifier(self)) }
}

struct Route: Hashable, Copying {
    var mode: TravelMode
    var router: Router
    var distanceM: Double
    var durationS: Double
    var summary: String
    var geometry: [LatLon]
    var steps: [Step]

    /// How long it usually takes at this hour.
    var typicalS: Double? = nil

    /// Public transport: the walks and rides, in order.
    var legs: [Leg] = []
    var departure: Instant? = nil
    var arrival: Instant? = nil
    var congestion: [Span<Congestion>] = []

    /// Speed limits, in km/h.
    var limits: [Span<Double>] = []
    var hasToll = false
    var hasFerry = false
    var toll: Toll? = nil
    var incidents: [Incident] = []
    var notices: [String] = []
    var raw: RawDirections? = nil

    /// By bike, the way that keeps to cycle paths and small streets, rather than the quickest.
    var quiet = false

    /// Every service that gives this same way, its own first, with how long and how far each says it is.
    var said: [Eta] = []

    var transfers: Int { max(legs.filter { !$0.isWalk }.count - 1, 0) }

    /// When one would arrive, leaving now where the route has no timetable.
    func arrivalAt(_ now: Instant) -> Instant { arrival ?? now.plusSeconds(durationS.toLong()) }
}

/// Stretches of equal value along a line, from one value per segment.
func spans<T: Hashable>(_ values: [T]) -> [Span<T>] {
    var out = [Span<T>]()
    var start = 0
    if values.isEmpty { return out }
    for i in 1...values.count where i == values.count || values[i] != values[start] {
        out.append(Span(start, i, values[start]))
        start = i
    }
    return out
}

// ----- Public transport -----

struct StopVisit: Hashable {
    var name: String
    var position: LatLon
    var stopId: String?

    /// Expected time, real-time when there is any.
    var time: Instant?
    var scheduled: Instant?
    var platform: String? = nil
}

/// One part of a public transport trip: a walk or a ride.
struct Leg: Hashable, Copying {
    /// MOTIS's mode: WALK, BUS, TRAM, SUBWAY…
    var mode: String
    var line: String?
    var headsign: String?
    var agency: String?
    var from: StopVisit
    var to: StopVisit
    var departure: Instant
    var arrival: Instant
    var scheduledDeparture: Instant?
    var realtime: Bool
    var cancelled: Bool

    /// Stops between boarding and leaving.
    var stops: [StopVisit]
    var distanceM: Double?
    var color: Int?
    var textColor: Int?
    var geometry: [LatLon]
    var tripId: String?

    /// What its network says of it, what changes the ride first.
    var told: [Told] = []

    var isWalk: Bool { mode == "WALK" || mode == "FOOT" }
    var kind: Kind? { transitKind(mode) }
    var seconds: Double { Double(max(arrival.epochSecond - departure.epochSecond, 0)) }

    /// Minutes late, negative when early; nil without real-time data.
    var delay: Int? { late(realtime, departure, scheduledDeparture) }
}

struct Departure: Hashable, Copying {
    var stop: StopVisit
    var mode: String
    var line: String?
    var headsign: String?
    var time: Instant
    var scheduled: Instant?
    var realtime: Bool
    var cancelled: Bool
    var color: Int?
    var textColor: Int?
    var agency: String?
    var tripId: String?

    /// What its network says of the line and of the stop.
    var alerts: [Alert] = []

    var kind: Kind? { transitKind(mode) }
    var delay: Int? { late(realtime, time, scheduled) }
}

private func late(_ realtime: Bool, _ expected: Instant, _ scheduled: Instant?) -> Int? {
    guard realtime, let scheduled else { return nil }
    // Whole minutes, towards zero.
    return (expected.epochSecond - scheduled.epochSecond) / 60
}

/// The kind of vehicle behind a MOTIS mode; nil for walks and what has no icon of its own.
func transitKind(_ mode: String) -> Kind? {
    switch mode {
    case "BUS", "COACH", "ODM", "FLEX", "RIDE_SHARING": .Bus
    case "TRAM": .Tram
    case "SUBWAY", "METRO": .Metro
    case "RAIL", "REGIONAL_RAIL", "REGIONAL_FAST_RAIL", "LONG_DISTANCE", "NIGHT_RAIL", "HIGHSPEED_RAIL", "SUBURBAN": .Rail
    case "FERRY": .Ferry
    case "AIRPLANE": .Airport
    case "CABLE_CAR", "AERIAL_LIFT", "FUNICULAR", "AREAL_LIFT": .Tram
    default: nil
    }
}
