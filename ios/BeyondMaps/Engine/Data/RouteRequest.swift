import Foundation

enum Avoid: String, CaseIterable, Hashable {
    case Tolls, Motorways, Ferries
}

enum Timing: Hashable {
    case Now
    case DepartAt(Instant)
    case ArriveBy(Instant)
}

struct RouteRequest: Hashable, Copying {
    /// Origin, stops, destination.
    var stops: [LatLon]
    var mode: TravelMode
    var avoid: Set<Avoid> = []
    var timing: Timing = .Now
    var alternatives = true

    /// Where the person is heading, when they are already moving: a new route should not start with a U-turn.
    var bearing: Double? = nil
    var language: String
    var imperial = false

    /// By bike: away from the cars, on cycle paths and small streets, even a little longer.
    var quiet = false

    var origin: LatLon { stops.first! }
    var destination: LatLon { stops.last! }
}
