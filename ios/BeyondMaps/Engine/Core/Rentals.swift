import Foundation

/// What a shared vehicle is: the form factors of GBFS, as one calls them.
enum Ride: String, CaseIterable, Hashable {
    case Bike, CargoBike, Scooter, Moped, Car, Other
}

/// Vehicles of one sort at one spot.
struct Fleet: Hashable {
    var ride: Ride
    var electric: Bool
    var count: Int
}

/// Who rents them: one name for all the cities of a brand.
struct Operator: Hashable {
    var id: String
    var name: String
    var url: String?
}

/// Where a shared vehicle can be taken: a station and what it holds, or vehicles left in the street. Vehicles of one
/// operator a few metres apart are one spot.
struct Rental: Hashable, Copying {
    var id: String
    var `operator`: Operator
    var at: LatLon

    /// A station's own name; nil for vehicles in the street and for spots named only by a code.
    var station: String?
    var address: String?

    /// What can be taken there now, the most numerous first.
    var fleet: [Fleet]

    /// What it is for when it is empty: the icon of a station without a vehicle.
    var ride: Ride

    /// Free docks, when the station tells.
    var docks: Int?

    /// A real station, where vehicles are taken and left: shown even when empty.
    var docked: Bool

    /// It rents at the moment.
    var open: Bool

    /// The operator's own link to it, else to its service.
    var link: String?

    var count: Int { fleet.sumOf(\.count) }
}

enum Rentals {
    /// The nearest spot of each operator for each sort of vehicle it has there, the nearest first: what one would walk to.
    /// A spot that is the nearest for two sorts comes once. Empty stations and closed ones do not count.
    static func nearest(_ all: [Rental], _ here: LatLon) -> [Rental] {
        var best = [Pair<String, Ride>: Pair<Rental, Double>]()
        for r in all {
            if !r.open { continue }
            let d = Geodesy.quick(here, r.at)
            for ride in r.fleet.map(\.ride).distinct() {
                let key = Pair(r.operator.id, ride)
                if best[key] == nil || d < best[key]!.second { best[key] = Pair(r, d) }
            }
        }
        return best.values.sortedBy { $0.second }.map(\.first).distinctBy(\.id)
    }

    /// Words a map or a service gives a station of shared bikes: `bicycle-share`, « Vélos en libre-service »…
    private static let STATION = [
        "bicycle-share", "bicycle_share", "bike-share", "bike share", "bikeshare", "bicycle shar", "bicycle rental", "bicycle_rental", "bicycle-rental",
        "bike rental", "bike_rental", "velo en libre", "velos en libre", "location de velo",
    ]

    static func isStation(_ words: String?) -> Bool {
        guard let t = words?.folded() else { return false }
        return STATION.contains { t.contains($0) }
    }

    /// How far a station may be from the place that stands for it: a few steps, or a little more under the same name.
    static let NEAR_M = 35.0
    static let NAMED_M = 90.0

    /// The station a place of the map or of a search stands for; nil when no operator's feed has one there.
    static func station(_ all: [Rental], _ at: LatLon, _ name: String?) -> Rental? {
        all.lazy
            .filter { $0.docked }
            .map { ($0, Geodesy.quick($0.at, at)) }
            .filter { r, d in
                if d <= NEAR_M { return true }
                guard d <= NAMED_M, let name, let station = r.station else { return false }
                return Agreement.similarity(station, name) >= 0.6
            }
            .minBy { $0.1 }?.0
    }

    /// A station's name, unless it is only a code: `saintelune_parking_Arceau_20417_zidSIL01K4Q`.
    static func name(_ text: String?) -> String? {
        guard let text, let t = Pattern("\\s*\\(\\d+\\)$").replace(text.trimmed, "").orNil else { return nil }
        if !t.contains(" ") && (t.contains("_") || t.count > 24 || t.contains(where: \.isNumber) && t.filter(\.isLetter).count < 3) { return nil }
        return t
    }
}
