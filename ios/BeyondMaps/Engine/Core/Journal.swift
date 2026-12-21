import Foundation

/// A recorded position.
struct Mark: Hashable, Copying {
    var time: Int
    var at: LatLon
    var accuracyM: Double?
    var altitudeM: Double?

    /// Meters per second, as the phone measured it.
    var speed: Double?

    init(_ time: Int, _ at: LatLon, accuracyM: Double? = nil, altitudeM: Double? = nil, speed: Double? = nil) {
        self.time = time
        self.at = at
        self.accuracyM = accuracyM
        self.altitudeM = altitudeM
        self.speed = speed
    }
}

/// How a trip was made.
enum Travel: String, CaseIterable, Hashable {
    case Walk, Run, Cycle, Drive, Transit, Plane

    /// Nothing was recorded between its two ends.
    case Unknown
}

/// A part of a day: at a place, or on the way. Times are milliseconds since 1970.
protocol Stretch {
    var from: Int { get }
    var to: Int { get }
}

extension Stretch {
    var durationS: Double { Double(to - from) / 1000.0 }
}

struct Stay: Stretch, Hashable, Copying {
    var from: Int
    var to: Int
    var at: LatLon

    init(_ from: Int, _ to: Int, _ at: LatLon) {
        self.from = from
        self.to = to
        self.at = at
    }
}

struct Move: Stretch, Hashable, Copying {
    var from: Int
    var to: Int
    var line: [Mark]
    var travel: Travel

    init(_ from: Int, _ to: Int, _ line: [Mark], _ travel: Travel) {
        self.from = from
        self.to = to
        self.line = line
        self.travel = travel
    }

    /// The line without the trembling of the positions.
    var shape: [LatLon] { Journal.simplify(line.map(\.at), travel == .Walk || travel == .Run ? 5.0 : 8.0) }
    var meters: Double { Geodesy.length(shape) }

    /// Meters per second, stops included.
    var speed: Double { to > from ? meters / durationS : 0.0 }

    /// The fastest it went for a few seconds at least: one wrong position does not count.
    var topSpeed: Double {
        let s = Journal.speeds(line).sorted()
        return s.isEmpty ? 0.0 : s[(Double(s.count - 1) * 0.97).toInt()]
    }
}

/// Reads recorded positions as a day is told: where one stayed, and how one went from one place to the next.
enum Journal {
    /// Staying is being within this distance of one point…
    private static let STAY_M = 70.0

    /// …for this long.
    private static let STAY_MS = 5 * 60_000

    /// Out and back within this time is not leaving.
    private static let EXCURSION_MS = 4 * 60_000

    /// Two marks farther apart in time, and in space, leave the way between them unknown.
    private static let GAP_MS = 12 * 60_000
    private static let GAP_M = 400.0

    /// Faster than this is not walking.
    private static let WALK = 2.3

    static func read(_ recorded: [Mark]) -> [Stretch] {
        let marks = clean(recorded)
        if marks.count < 2 { return [] }
        let stays = join(marks, Journal.stays(marks))
        var out = [Stretch]()
        var next = 0
        for span in stays {
            let (first, last, at) = (span.first, span.last, span.at)
            if first > next || (out.isEmpty && first > 0) { out += moves(marks, max(0, next - (out.isEmpty ? 0 : 1)), first) }
            else if out.last is Stay { out += moves(marks, next - 1, first) }
            out.append(Stay(marks[first].time, marks[last].time, at))
            next = last + 1
        }
        if next < marks.count { out += moves(marks, max(0, next - (stays.isEmpty ? 0 : 1)), marks.count - 1) }
        return out.filter { $0.to > $0.from }
    }

    /// In order, once each, without the positions that cannot be.
    static func clean(_ recorded: [Mark]) -> [Mark] {
        let sorted = recorded.sortedBy { $0.time }.distinctBy { $0.time }
        // A vague position is kept only when nothing better is near in time: in a station there may be no other.
        let good = sorted.filter { ($0.accuracyM ?? 0) <= 100 }
        let sharp = good.count == sorted.count ? sorted : sorted.filter { m in
            if (m.accuracyM ?? 0) <= 100 { return true }
            let at = good.binarySearchBy(m.time) { $0.time }
            let next = -at - 1
            return ![good[safe: next - 1], good[safe: next]].compactMap { $0 }.contains { abs($0.time - m.time) < 8 * 60_000 }
        }
        var out = [Mark]()
        out.reserveCapacity(sharp.count)
        for (i, m) in sharp.enumerated() {
            let before = out.last
            let after = sharp[safe: i + 1]
            if let before, let after {
                let there = Geodesy.quick(before.at, m.at)
                let back = Geodesy.quick(m.at, after.at)
                let direct = Geodesy.quick(before.at, after.at)
                // Far away and back at once: a reflection, or another app's wrong guess.
                if there > 150 && back > 150 && direct < min(there, back) * 0.35 && there / max(1.0, Double(m.time - before.time) / 1000.0) > 12 { continue }
            }
            out.append(m)
        }
        return out
    }

    private struct Span {
        let first: Int
        let last: Int
        let at: LatLon

        init(_ first: Int, _ last: Int, _ at: LatLon) {
            self.first = first
            self.last = last
            self.at = at
        }
    }

    /// How far from the place a position of one who stays may be: the vaguer, the farther.
    private static func reach(_ m: Mark) -> Double { max(STAY_M, min(320.0, (m.accuracyM ?? 0) * 1.2 + 30)) }

    private static func stays(_ marks: [Mark]) -> [Span] {
        var found = [Span]()
        var i = 0
        while i < marks.count {
            var lat = marks[i].at.lat
            var lon = marks[i].at.lon
            var weight = Journal.weight(marks[i])
            var last = i
            var j = i + 1
            while j < marks.count {
                let center = LatLon(lat, lon)
                if Geodesy.quick(center, marks[j].at) > reach(marks[j]) {
                    let back = (j..<marks.count).prefix { marks[$0].time - marks[last].time <= EXCURSION_MS }
                    if back.contains(where: { Geodesy.quick(center, marks[$0].at) > max(250.0, reach(marks[$0]) + 120) }) { break }
                    guard let near = back.first(where: { Geodesy.quick(center, marks[$0].at) <= reach(marks[$0]) }) else { break }
                    j = near
                }
                let w = Journal.weight(marks[j])
                lat += (marks[j].at.lat - lat) * w / (weight + w)
                lon += (marks[j].at.lon - lon) * w / (weight + w)
                weight += w
                last = j
                j += 1
            }
            if marks[last].time - marks[i].time >= STAY_MS {
                // The way in and the way out are not part of it.
                let center = LatLon(lat, lon)
                func out(_ k: Int) -> Bool { Geodesy.quick(center, marks[k].at) > STAY_M * 0.4 }
                var first = i
                while first < last && out(first) && marks[last].time - marks[first + 1].time >= STAY_MS && marks[first + 1].time - marks[first].time < 60_000 { first += 1 }
                while last > first && out(last) && marks[last - 1].time - marks[first].time >= STAY_MS && marks[last].time - marks[last - 1].time < 60_000 { last -= 1 }
                found.append(Span(first, last, center))
                i = last + 1
            } else { i += 1 }
        }
        return found
    }

    /// An accurate position says more than a vague one.
    private static func weight(_ m: Mark) -> Double { 1.0 / max(8.0, m.accuracyM ?? 20) }

    /// Two stays at one place with a few steps between them are one.
    private static func join(_ marks: [Mark], _ spans: [Span]) -> [Span] {
        var out = [Span]()
        for s in spans {
            let before = out.last
            let between = before.map { marks[$0.last...s.first] } ?? []
            // What is told apart depends on how well the place is known.
            let vague = before == nil ? 0.0 : min(between.map { $0.accuracyM ?? 0 }.max()!, 250.0)
            if let before, Geodesy.quick(before.at, s.at) < max(110.0, vague) && between.allSatisfy({ Geodesy.quick($0.at, before.at) < max(220.0, vague * 2) }) && (marks[s.first].time - marks[before.last].time < 15 * 60_000 || between.count <= 2) {
                let a = Double(marks[before.last].time - marks[before.first].time)
                let b = Double(marks[s.last].time - marks[s.first].time)
                out[out.count - 1] = Span(before.first, s.last, Geodesy.between(before.at, s.at, b / (a + b)))
            } else { out.append(s) }
        }
        return out
    }

    /// Meters per second between marks, smoothed.
    static func speeds(_ line: [Mark]) -> [Double] {
        if line.count < 2 { return [] }
        let raw = (0..<line.count - 1).map { k in
            let i = k + 1
            let s = Double(line[i].time - line[i - 1].time) / 1000.0
            let way = s <= 0 ? 0.0 : Geodesy.quick(line[i - 1].at, line[i].at) / s
            // Over a few seconds the phone's own measure is the better one.
            if let told = line[i].speed, s <= 20 { return (way + 2 * told) / 3 }
            return way
        }
        // The middle one of three; at an end, the greater of two. A year is read through here: nothing is set aside for it.
        let last = raw.count - 1
        return raw.indices.map { i in
            let b = raw[i]
            if last == 0 { return b }
            if i == 0 { return max(b, raw[1]) }
            if i == last { return max(raw[i - 1], b) }
            return max(min(raw[i - 1], b), min(max(raw[i - 1], b), raw[i + 1]))
        }
    }

    private final class Run {
        var first: Int
        var last: Int
        var fast: Bool

        init(_ first: Int, _ last: Int, _ fast: Bool) {
            self.first = first
            self.last = last
            self.fast = fast
        }
    }

    /// The trips between two marks: one for each way of travelling.
    private static func moves(_ marks: [Mark], _ first: Int, _ last: Int) -> [Move] {
        if last <= first { return [] }
        let line = Array(marks[first...last])
        if (1..<line.count).sumOf({ Geodesy.quick(line[$0 - 1].at, line[$0].at) }) < 60 { return [] }
        var out = [Move]()
        // What was not recorded is a part of its own.
        var start = 0
        for i in 1..<line.count {
            if line[i].time - line[i - 1].time > GAP_MS && Geodesy.quick(line[i].at, line[i - 1].at) > GAP_M {
                if i - 1 > start { out += parts(Array(line[start..<i])) }
                out.append(Move(line[i - 1].time, line[i].time, [line[i - 1], line[i]], .Unknown))
                start = i
            }
        }
        if start < line.count - 1 { out += parts(Array(line[start...])) }
        return out
    }

    private static func parts(_ line: [Mark]) -> [Move] {
        let v = speeds(line)
        var runs = [Run]()
        for i in v.indices {
            let fast = v[i] > WALK
            if runs.last?.fast == fast { runs.last!.last = i + 1 } else { runs.append(Run(i, i + 1, fast)) }
        }
        func time(_ r: Run) -> Double { Double(line[r.last].time - line[r.first].time) / 1000.0 }
        func way(_ r: Run) -> Double { (r.first..<r.last).sumOf { Geodesy.quick(line[$0].at, line[$0 + 1].at) } }
        func merge() {
            var i = 1
            while i < runs.count {
                if runs[i].fast == runs[i - 1].fast {
                    runs[i - 1].last = runs[i].last
                    runs.remove(at: i)
                } else { i += 1 }
            }
        }
        func real(_ r: Run) -> Bool { r.fast && time(r) >= 45 && way(r) >= 180 }
        // A halt next to a real ride is a stop or a red light; a burst that goes nowhere is a wrong position.
        for (i, r) in runs.enumerated() {
            if !r.fast && i > 0 && i < runs.count - 1 && time(r) < 210 && way(r) < 140 && (real(runs[i - 1]) || real(runs[i + 1])) { r.fast = true }
        }
        merge()
        for r in runs where r.fast && !real(r) { r.fast = false }
        merge()
        // A few steps to the door are not a walk.
        if runs.count > 1 && !runs.first!.fast && way(runs.first!) < 90 { runs.first!.fast = true }
        if runs.count > 1 && !runs.last!.fast && way(runs.last!) < 90 { runs.last!.fast = true }
        merge()
        return runs.map { r in
            let part = Array(line[r.first...r.last])
            return Move(part.first!.time, part.last!.time, part, r.fast ? vehicle(part) : .Walk)
        }
    }

    /// What went that fast. A tram and a car look alike: the person says which, once.
    private static func vehicle(_ line: [Mark]) -> Travel {
        let moving = speeds(line).filter { $0 > 0.8 }.sorted()
        if moving.isEmpty { return .Walk }
        let usual = moving[moving.count / 2]
        let top = moving[(Double(moving.count - 1) * 0.95).toInt()]
        // The fastest trains run at 320 km/h, and no car at 210.
        if top > 105 { return .Plane }
        if top > 58 { return .Transit }
        if top > 9.8 { return .Drive }
        if usual < 3.6 && top < 5.2 { return .Run }
        return .Cycle
    }

    /// The points of a line that matter: the others are within `by` meters of it (Douglas and Peucker).
    static func simplify(_ line: [LatLon], _ by: Double) -> [LatLon] {
        if line.count < 3 { return line }
        var keep = [Bool](repeating: false, count: line.count)
        keep[0] = true
        keep[line.count - 1] = true
        var work = [(Int, Int)]()
        work.append((0, line.count - 1))
        while !work.isEmpty {
            let (a, b) = work.removeLast()
            var far = -1
            var most = by
            for i in stride(from: a + 1, to: b, by: 1) {
                let d = Geodesy.project(line[i], line[a], line[b]).1
                if d > most {
                    most = d
                    far = i
                }
            }
            if far > 0 {
                keep[far] = true
                work.append((a, far))
                work.append((far, b))
            }
        }
        return line.indices.filter { keep[$0] }.map { line[$0] }
    }

    /// How much of a way runs along a line, from 0 to 1.
    static func along(_ way: [LatLon], _ line: [LatLon], within: Double = 70.0) -> Double {
        if way.count < 2 || line.count < 2 { return 0.0 }
        let total = Geodesy.length(way)
        let samples = (0...60).map { k in pointAt(way, total * Double(k) / 60) }
        return Double(samples.filter { p in (1..<line.count).contains { Geodesy.project(p, line[$0 - 1], line[$0]).1 <= within } }.count) / Double(samples.count)
    }

    /// The share of `stops` where a trip slowed down to a halt: a car does not halt at each stop of a bus.
    static func halts(_ line: [Mark], _ stops: [LatLon]) -> Double {
        if stops.isEmpty { return 0.0 }
        let v = speeds(line)
        let slow = v.indices.filter { v[$0] < 2.0 }.map { line[$0 + 1].at }
        return Double(stops.filter { s in slow.contains { Geodesy.quick($0, s) < 60 } }.count) / Double(stops.count)
    }

    private static func pointAt(_ line: [LatLon], _ meters: Double) -> LatLon {
        var left = meters
        for i in line.indices.dropFirst() {
            let d = Geodesy.quick(line[i - 1], line[i])
            if left <= d { return Geodesy.between(line[i - 1], line[i], d == 0.0 ? 0.0 : left / d) }
            left -= d
        }
        return line.last!
    }

    /// The part of `stretches` that falls on `day`, cut at midnight.
    static func on(_ day: LocalDate, _ zone: ZoneId, _ stretches: [Stretch]) -> [Stretch] {
        let start = day.atStartOfDay(zone).toInstant().toEpochMilli()
        let end = day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        return stretches.filter { $0.to > start && $0.from < end }.compactMap { s -> Stretch? in
            if let s = s as? Stay { return s.copy { $0.from = max(s.from, start); $0.to = min(s.to, end) } }
            let m = s as! Move
            if m.from >= start && m.to <= end { return m }
            let part = m.line.filter { start <= $0.time && $0.time <= end }
            return part.count >= 2 ? Move(part.first!.time, part.last!.time, part, m.travel) : nil
        }
    }

    /// Where one was at `time`: the position between the two marks around it.
    static func at(_ time: Int, _ stretches: [Stretch]) -> LatLon? {
        guard let s = stretches.first(where: { $0.from <= time && time <= $0.to }) else { return nil }
        if let s = s as? Stay { return s.at }
        let line = (s as! Move).line
        let i = line.binarySearchBy(time) { $0.time }
        if i >= 0 { return line[i].at }
        let next = -i - 1
        if next <= 0 || next >= line.count { return line[next.clamped(0, line.count - 1)].at }
        let (a, b) = (line[next - 1], line[next])
        return Geodesy.between(a.at, b.at, Double(time - a.time) / Double(b.time - a.time))
    }
}

private extension Array {
    /// The place of `key` in a list in its order: where it is, or `-(where it would go) - 1`.
    func binarySearchBy<K: Comparable>(_ key: K, _ selector: (Element) -> K) -> Int {
        var low = 0
        var high = count - 1
        while low <= high {
            let mid = (low + high) >> 1
            let value = selector(self[mid])
            if value < key { low = mid + 1 } else if value > key { high = mid - 1 } else { return mid }
        }
        return -(low + 1)
    }
}

/// What the days add up to.
struct Totals: Hashable {
    var meters: [Travel: Double]
    var seconds: [Travel: Double]
    var places: Int

    // In the order of `Travel`, so that the sum comes out the same each time.
    var allMeters: Double { Travel.allCases.sumOf { meters[$0] ?? 0.0 } }
    var allSeconds: Double { Travel.allCases.sumOf { seconds[$0] ?? 0.0 } }

    static func of(_ stretches: [Stretch]) -> Totals {
        let moves = stretches.compactMap { $0 as? Move }
        var centers = [LatLon]()
        for case let s as Stay in stretches where !centers.contains(where: { Geodesy.quick($0, s.at) < 100 }) { centers.append(s.at) }
        return Totals(
            meters: moves.groupBy { $0.travel }.mapValues { l in l.sumOf { $0.meters } },
            seconds: moves.groupBy { $0.travel }.mapValues { l in l.sumOf { $0.durationS } },
            places: centers.count
        )
    }
}
