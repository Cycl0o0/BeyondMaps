import Foundation

struct Board: Hashable {
    let stop: String
    let position: LatLon
    let stopId: String?
    let lines: [LineBoard]
}

struct LineBoard: Hashable {
    let line: String?
    let kind: Kind?
    let color: Int?
    let textColor: Int?
    let headsign: String?
    let next: [Departure]

    /// What its network says of it.
    var told: [Told] = []
}

/// The departures of a stop as the home card and the widget show them: the nearest stop, its lines in order.
enum Boards {
    /// The nearest stop that has departures, its lines with their next times.
    static func near(_ list: [Departure], _ here: LatLon, _ lines: ([Departure]) -> [LineBoard] = Boards.lines) -> Board? {
        guard let stop = grouped(list, { $0.stop.name.folded() }).min(by: { a, b in a.map { Geodesy.quick($0.stop.position, here) }.min()! < b.map { Geodesy.quick($0.stop.position, here) }.min()! }),
              let first = stop.min(by: { Geodesy.quick($0.stop.position, here) < Geodesy.quick($1.stop.position, here) }) else { return nil }
        return Board(stop: first.stop.name, position: first.stop.position, stopId: first.stop.stopId, lines: lines(stop))
    }

    static func lines(_ list: [Departure]) -> [LineBoard] {
        grouped(list) { Pair($0.line ?? $0.mode, $0.headsign?.folded()) }
            .map { g in
                // What is said holds for the vehicles one may still take: those of the next hour.
                let from = min(Instant.now(), g[0].time)
                let ride = Alerts.Ride(g.map(\.stop.name).distinct(), g[0].headsign, from, max(g[0].time, from.plusSeconds(3600)))
                return LineBoard(line: g[0].line, kind: g[0].kind, color: g[0].color, textColor: g[0].textColor, headsign: g[0].headsign, next: g, told: Alerts.sort(g.flatMap(\.alerts), ride))
            }
            .sortedWith { a, b in
                let x = a.line?.count ?? 9
                let y = b.line?.count ?? 9
                if x != y { return x < y }
                if (a.line ?? "") != (b.line ?? "") { return (a.line ?? "") < (b.line ?? "") }
                return (a.headsign ?? "") < (b.headsign ?? "")
            }
    }

    /// The groups in the order they were met.
    private static func grouped<K: Hashable>(_ list: [Departure], _ key: (Departure) -> K) -> [[Departure]] {
        var order: [K] = []
        var groups: [K: [Departure]] = [:]
        for d in list {
            let k = key(d)
            if groups[k] == nil { order.append(k) }
            groups[k, default: []].append(d)
        }
        return order.map { groups[$0]! }
    }
}
