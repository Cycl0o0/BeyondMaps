import Foundation

/// The greenhouse gases of a way, in grams of CO₂ equivalent, as ADEME's Impact CO2 counts them (Base Empreinte): what
/// the vehicle burns and what its energy cost upstream, without making the vehicle; per traveller, and for a car with
/// only its driver. The figures are the comparator's of December 2026, per kilometre.
enum Emissions {
    /// What the car of whoever uses the app runs on.
    enum Car: String, CaseIterable, Hashable {
        case Combustion, Electric
    }

    /// ADEME's "voiture thermique" (a mid-sized diesel) and "voiture électrique".
    static func car(_ car: Car) -> Double { car == .Electric ? 19.343 : 176.894 }

    /// Per traveller and kilometre, for a mode of MOTIS; nil where ADEME has no figure, as for ferries.
    static func of(_ mode: String) -> Double? {
        switch mode {
        case "WALK", "FOOT", "BIKE", "BICYCLE": 0.0
        case "TRAM", "CABLE_CAR", "AERIAL_LIFT", "AREAL_LIFT", "FUNICULAR": 3.8
        case "SUBWAY", "METRO": 4.2
        // City buses: ADEME's bus, which burns fuel; an electric one is ten times less.
        case "BUS", "ODM", "FLEX": 113.5
        case "COACH": 33.14
        case "SUBURBAN": 6.6
        case "RAIL", "REGIONAL_RAIL", "REGIONAL_FAST_RAIL": 22.9
        case "LONG_DISTANCE", "NIGHT_RAIL": 5.8
        case "HIGHSPEED_RAIL": 2.3
        case "AIRPLANE": 123.2
        case "RIDE_SHARING": 88.447
        case "CAR": 176.894
        default: nil
        }
    }

    /// The grams of a route; nil when a part of it has no figure.
    static func of(_ route: Route, _ car: Car) -> Double? {
        switch route.mode {
        case .Drive: return route.distanceM / 1000 * self.car(car)
        case .Walk, .Cycle: return 0.0
        case .Transit:
            var grams = 0.0
            for leg in route.legs {
                guard let each = of(leg.mode) else { return nil }
                grams += each * (leg.distanceM ?? Geodesy.length(leg.geometry)) / 1000
            }
            return grams
        }
    }

    /// Driving 20 km/h slower where 130 is allowed: how far that is, the time it costs and the grams it saves.
    struct Slower: Hashable {
        let meters: Double
        let seconds: Double
        let grams: Double
    }

    /// What going at 110 rather than 130 would change on a drive, as the awareness message says: a fifth of the fuel
    /// there. Nil when less than 5 km of it may be driven at 130.
    static func slower(_ route: Route, _ car: Car) -> Slower? {
        if route.mode != .Drive { return nil }
        var meters = 0.0
        for s in route.limits where s.value >= 125 && s.to < route.geometry.count { meters += Geodesy.length(Array(route.geometry[s.from...s.to])) }
        if meters < 5_000 { return nil }
        return Slower(meters: meters, seconds: meters / (110 / 3.6) - meters / (130 / 3.6), grams: meters / 1000 * self.car(car) * 0.2)
    }

    /// How long a route takes from `now`, waiting included; its own duration when it is for another time.
    static func total(_ route: Route, _ now: Instant?) -> Double {
        if let now, let arrival = route.arrival, arrival.epochSecond - now.epochSecond > 0 { return Double(arrival.epochSecond - now.epochSecond) }
        return route.durationS
    }

    /// Not much longer than `than`: half as long again, and ten minutes.
    static func reasonable(_ route: Route, _ than: Route, _ now: Instant?) -> Bool { total(route, now) <= total(than, now) * 1.5 + 600 }

    /// Of the other ways of going, the one that emits least, among those not much longer than the drive, when it saves a
    /// fifth of its grams and at least a hundred. The faster of two that emit the same.
    static func greener(_ drive: Route, _ others: [Route], _ car: Car, _ now: Instant?) -> (Route, Double)? {
        guard let grams = of(drive, car) else { return nil }
        return others.filter { $0.mode != .Drive && reasonable($0, drive, now) }
            .compactMap { r in of(r, car).map { (r, $0) } }
            .filter { $0.1 <= grams * 0.8 && grams - $0.1 >= 100 }
            .min { a, b in a.1 != b.1 ? a.1 < b.1 : total(a.0, now) < total(b.0, now) }
    }

    /// The message for a drive, as the decree of 2022 had them, followed by `#SeDéplacerMoinsPolluer`.
    enum Hint: String, Hashable {
        case Slower, Short, Transit, Share
    }

    static func hint(_ drive: Route, _ transit: Route?, _ car: Car, _ now: Instant?) -> Hint {
        if slower(drive, car) != nil { return .Slower }
        if drive.distanceM < 5_000 { return .Short }
        if let transit, reasonable(transit, drive, now) { return .Transit }
        return .Share
    }
}
