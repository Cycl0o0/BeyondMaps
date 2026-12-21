import Foundation

/// A vehicle of public transport between two stops: at the times its network gives, or without its live data at those of
/// its timetable (Transitous's `map/trips`).
struct Moving: Hashable, Copying {
    var tripId: String
    var line: String?

    /// MOTIS's mode: TRAM, BUS…
    var mode: String
    var color: Int?
    var textColor: Int?
    var from: StopVisit
    var to: StopVisit
    var departure: Instant
    var arrival: Instant
    var realtime: Bool

    /// The way between the two stops.
    var path: [LatLon]

    var kind: Kind? { transitKind(mode) }
}

/// A vehicle where it is at a moment, and which way it faces; `stopped` at a stop.
struct Vehicle: Hashable {
    var segment: Moving
    var at: LatLon
    var bearing: Double
    var stopped: Bool
}

enum Vehicles {
    /// How long before it leaves a run not yet started shows at its first stop.
    private static let EARLY_S = 90

    /// Where each run of `segments` is at `t`. Between two stops it is along the way, as far as the time gone since it
    /// left; between two segments it waits at the stop; one not yet started shows at its first stop shortly before it
    /// leaves, and one over is gone.
    static func at(_ segments: [Moving], _ t: Instant) -> [Vehicle] {
        // The runs in the order they first come.
        var trips = [String]()
        var runs = [String: [Moving]]()
        for s in segments {
            if runs[s.tripId] == nil { trips.append(s.tripId) }
            runs[s.tripId, default: []].append(s)
        }
        return trips.compactMap { trip in
            let sorted = runs[trip]!.sortedBy { $0.departure }
            if let now = sorted.first(where: { !t.isBefore($0.departure) && !t.isAfter($0.arrival) }) { return along(now, t) }
            let before = sorted.last { !t.isBefore($0.arrival) }
            let after = sorted.first { t.isBefore($0.departure) }
            if let before, after != nil {
                guard let at = before.path.last else { return nil }
                return Vehicle(segment: before, at: at, bearing: heading(before.path, before.path.count - 2), stopped: true)
            }
            if before == nil, let after, after.departure.epochSecond - t.epochSecond <= EARLY_S {
                guard let at = after.path.first else { return nil }
                return Vehicle(segment: after, at: at, bearing: heading(after.path, 0), stopped: true)
            }
            return nil
        }
    }

    /// Along the way of `m`, as far as the share of its time gone at `t`.
    private static func along(_ m: Moving, _ t: Instant) -> Vehicle? {
        let path = m.path
        if path.isEmpty { return nil }
        if path.count == 1 { return Vehicle(segment: m, at: path[0], bearing: 0.0, stopped: true) }
        let total = max(m.arrival.toEpochMilli() - m.departure.toEpochMilli(), 1)
        let share = (Double(t.toEpochMilli() - m.departure.toEpochMilli()) / Double(total)).clamped(0.0, 1.0)
        let lengths = (0..<path.count - 1).map { Geodesy.quick(path[$0], path[$0 + 1]) }
        var left = lengths.reduce(0, +) * share
        for i in lengths.indices {
            if left <= lengths[i] || i == lengths.count - 1 {
                let f = lengths[i] > 0 ? (left / lengths[i]).clamped(0.0, 1.0) : 0.0
                return Vehicle(segment: m, at: Geodesy.between(path[i], path[i + 1], f), bearing: heading(path, i), stopped: share <= 0.0 || share >= 1.0)
            }
            left -= lengths[i]
        }
        return nil
    }

    /// Which way the way goes from its point `i`.
    private static func heading(_ path: [LatLon], _ i: Int) -> Double {
        if path.count < 2 { return 0.0 }
        let k = i.clamped(0, path.count - 2)
        return Geodesy.bearing(path[k], path[k + 1])
    }
}
