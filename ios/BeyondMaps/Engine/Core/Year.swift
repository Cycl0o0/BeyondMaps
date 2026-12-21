import Foundation

/// A place where one stayed: how often, for how long in all, and when last (milliseconds since 1970).
struct Spot: Hashable {
    var at: LatLon
    var times: Int
    var seconds: Double
    var last: Int
}

/// A line of public transport, and how much of it one saw.
struct Ridden: Hashable, Copying {
    var line: LineSign
    var times: Int
    var meters: Double
}

/// A day that stands out, by how many meters, and where that was.
struct Feat: Hashable {
    var day: LocalDate
    var meters: Double
    var at: LatLon? = nil
}

/// The most of something in a year, and on which day: meters, meters per second, meters high, or minutes of the day.
struct Best: Hashable {
    var day: LocalDate
    var value: Double
    var travel: Travel? = nil
    var at: LatLon? = nil
}

/// Days in a row, from `first` on.
struct Streak: Hashable, Copying {
    var first: LocalDate
    var days: Int
}

/// The way made the most often between two places: how often, for how long in all, how, and what it looks like.
struct Usual: Hashable {
    var a: LatLon
    var b: LatLon
    var times: Int
    var seconds: Double
    var travel: Travel
    var shape: [LatLon]
}

/// A place away from home, and the nights spent there.
struct Elsewhere: Hashable {
    var at: LatLon
    var nights: Int
}

/// The most nights in a row away from home: the morning after the first, how many, and where most of them were spent.
struct Sojourn: Hashable {
    var first: LocalDate
    var nights: Int
    var at: LatLon
}

/// What a year adds up to.
struct Year: Hashable, Copying {
    var year: Int

    /// Meters travelled, for each day something was recorded on.
    var days: [LocalDate: Double]
    var totals: Totals

    /// The places, the one with the most time first.
    var spots: [Spot]

    /// The lines, the one taken most often first.
    var lines: [Ridden]

    /// Every way made, with no more points than a map of them all can show.
    var ways: [[LatLon]]

    /// The day with the longest way, the one most walked on, and the place farthest from home.
    var longest: Feat?
    var walked: Feat?
    var farthest: Feat?

    /// Where the others are measured from: home, or else where one was the most.
    var home: LatLon?

    /// Home is the one the person keeps, and not only where they were the most.
    var ownHome = false

    /// How many trips were made.
    var trips = 0

    /// The longest trip, the fastest moment, the highest point reached on the way.
    var farthestTrip: Best? = nil
    var fastest: Best? = nil
    var highest: Best? = nil

    /// The earliest one set off and the latest one arrived, in minutes of the day; the night lasts until five.
    var earliest: Best? = nil
    var latest: Best? = nil

    /// Trips begun in each hour of the day, from midnight.
    var departures = [Int](repeating: 0, count: 24)

    /// The most days in a row one went somewhere.
    var streak: Streak? = nil

    /// The longest walk and the longest ride by bike, in meters.
    var longestWalk: Best? = nil
    var longestRide: Best? = nil

    /// The trip of the year: the one made the most often.
    var usual: Usual? = nil

    /// Where one was at four in the morning, for each night that is known: at home, or not. Empty unless home is the
    /// person's own, and where they sleep.
    var nights: [LocalDate: Bool] = [:]

    /// The places of the nights away, the one with the most nights first.
    var elsewhere: [Elsewhere] = []
    var sojourn: Sojourn? = nil

    var first: LocalDate? { days.keys.min() }

    /// Meters of each month, from January.
    var months: [Double] {
        // Day after day, so that the sums come out the same each time.
        let inOrder = days.sorted { $0.key < $1.key }
        return (1...12).map { m in inOrder.sumOf { d, meters in d.monthValue == m ? meters : 0.0 } }
    }

    /// There is something to tell.
    var full: Bool { days.count >= 5 && totals.allMeters >= 5_000 }

    /// The days one went somewhere: half a kilometre at least.
    var out: Int { days.values.filter { $0 >= Year.OUT_M }.count }

    /// The nights spent elsewhere than at home.
    var nightsAway: Int { nights.values.filter { !$0 }.count }

    /// The month one went the farthest in, from January at 0.
    var bestMonth: Int? {
        let months = months
        guard let best = months.indices.maxBy({ months[$0] }), months[best] > 0 else { return nil }
        return best
    }

    /// Meters of an average day of each weekday, from Monday, among the days something was recorded on.
    var weekdays: [Double] {
        let inOrder = days.sorted { $0.key < $1.key }
        return (1...7).map { w in
            let values = inOrder.filter { $0.key.dayOfWeek.value == w }.map(\.value)
            return values.isEmpty ? 0.0 : values.sumOf { $0 } / Double(values.count)
        }
    }

    /// The share of the recorded time spent at home, when home is the person's own. Under a twentieth, the home kept is
    /// not where they sleep: it is not told.
    var atHome: Double? {
        guard let h = home, ownHome else { return nil }
        let all = spots.sumOf { $0.seconds } + totals.allSeconds
        if all <= 0 { return nil }
        let share = spots.filter { Geodesy.quick($0.at, h) < Year.AT_HOME_M }.sumOf { $0.seconds } / all
        return share >= 0.05 ? share : nil
    }

    /// Going somewhere is half a kilometre at least.
    static let OUT_M = 500.0

    /// Within this of home, one is at home.
    static let AT_HOME_M = 150.0
}

/// Adds up a year, day after day. `home`: the person's own, when they keep it.
final class YearBook {
    private let year: Int
    private let home: LatLon?
    private let zone: ZoneId

    private final class Group {
        var at: LatLon
        var longest: Double
        var times: Int
        var seconds: Double
        var last: Int

        init(_ at: LatLon, _ longest: Double, _ times: Int, _ seconds: Double, _ last: Int) {
            self.at = at
            self.longest = longest
            self.times = times
            self.seconds = seconds
            self.last = last
        }
    }

    /// A trip from one place to the next, whatever one changed to on the way.
    private final class Journey {
        let from: Int
        let start: LatLon
        var to: Int
        var end: LatLon
        var meters = 0.0
        var by = [Travel: Double]()
        var legs = [[LatLon]]()
        var seconds: Double { Double(to - from) / 1000.0 }

        /// What went the farthest in it: a tram, not the steps to its stop.
        var travel: Travel { by.maxBy { $0.value }?.key ?? .Unknown }

        init(_ from: Int, _ start: LatLon) {
            self.from = from
            self.start = start
            to = from
            end = start
        }
    }

    private var days = [LocalDate: Double]()

    /// The days in the order they came.
    private var dayOrder = [LocalDate]()
    private var walks = [LocalDate: Double]()
    private var meters = [Travel: Double]()
    private var seconds = [Travel: Double]()
    private var groups = [Group]()
    private var lines = [String: Ridden]()

    /// The lines in the order they came.
    private var lineOrder = [String]()
    private var ways = [[LatLon]]()
    private var journeys = [Journey]()

    /// Where one was at four in the morning.
    private var nights = [LocalDate: LatLon]()
    private var fastest: Best? = nil
    private var highest: Best? = nil
    private var longestWalk: Best? = nil
    private var longestRide: Best? = nil

    init(_ year: Int, _ home: LatLon?, _ zone: ZoneId = .systemDefault()) {
        self.year = year
        self.home = home
        self.zone = zone
    }

    /// A day as it was told: its trips with the lines taken. Its stays are added apart, for nights belong to two days.
    /// Days come in their order.
    func day(_ date: LocalDate, _ trips: [(Move, LineSign?)]) {
        if date.year != year { return }
        if days[date] == nil { dayOrder.append(date) }
        days[date] = trips.sumOf { $0.0.meters }
        walks[date] = trips.sumOf { m, _ in m.travel == .Walk || m.travel == .Run ? m.meters : 0.0 }
        for (m, line) in trips {
            meters[m.travel, default: 0.0] += m.meters
            seconds[m.travel, default: 0.0] += m.durationS
            if let line {
                let b = Ridden(line: line, times: 1, meters: m.meters)
                if let a = lines[line.name] {
                    lines[line.name] = a.copy { $0.line = a.line.color == nil ? b.line : a.line; $0.times = a.times + 1; $0.meters = a.meters + b.meters }
                } else {
                    lineOrder.append(line.name)
                    lines[line.name] = b
                }
            }
            if m.travel == .Unknown { continue }
            let shape = Journal.simplify(m.shape, m.meters > 30_000 ? 80.0 : 20.0)
            if shape.count > 1 { ways.append(shape) }
            leg(m, shape)
            best(date, m)
        }
    }

    /// A trip goes on when its next part begins within two minutes of the one before: one changed, or midnight cut it.
    private func leg(_ m: Move, _ shape: [LatLon]) {
        let j: Journey
        if let last = journeys.last, (0...YearBook.GOES_ON_MS).contains(m.from - last.to) {
            j = last
        } else {
            j = Journey(m.from, m.line.first!.at)
            journeys.append(j)
        }
        j.to = m.to
        j.end = m.line.last!.at
        j.meters += m.meters
        j.by[m.travel, default: 0.0] += m.meters
        if shape.count > 1 { j.legs.append(shape) }
    }

    /// What a part of a trip may beat: the year's fastest, highest, and the longest on foot and by bike.
    private func best(_ date: LocalDate, _ m: Move) {
        // A speed no such vehicle reaches is a wrong position.
        let most = YearBook.FASTEST[m.travel]!
        let top = m.topSpeed
        if top <= most && top > (fastest?.value ?? 0.0) { fastest = Best(day: date, value: top, travel: m.travel) }
        // In a plane the phone hardly knows its height, and it would be no summit.
        if m.travel != .Plane, let (high, at) = height(m), high > (highest?.value ?? -Double.infinity) { highest = Best(day: date, value: high, travel: m.travel, at: at) }
        if m.speed > most { return }
        if (m.travel == .Walk || m.travel == .Run) && m.meters > (longestWalk?.value ?? 0.0) { longestWalk = Best(day: date, value: m.meters, travel: m.travel) }
        if m.travel == .Cycle && m.meters > (longestRide?.value ?? 0.0) { longestRide = Best(day: date, value: m.meters, travel: m.travel) }
    }

    /// The height a trip went up to: a high one of its measures, so that one wrong does not count, and where.
    private func height(_ m: Move) -> (Double, LatLon)? {
        let known = m.line.filter { $0.altitudeM != nil && ($0.accuracyM ?? 0) <= 40 }
        if known.count < 5 { return nil }
        let high = known.sortedBy { $0.altitudeM! }[(Double(known.count - 1) * 0.9).toInt()]
        return (high.altitudeM!, high.at)
    }

    func stay(_ s: Stay) {
        if let g = groups.first(where: { Geodesy.quick($0.at, s.at) < YearBook.SAME_PLACE_M }) {
            // It is where the longest stay was: a position is the better for lasting.
            if s.durationS > g.longest {
                g.at = s.at
                g.longest = s.durationS
            }
            g.times += 1
            g.seconds += s.durationS
            g.last = max(g.last, s.to)
        } else {
            groups.append(Group(s.at, s.durationS, 1, s.durationS, s.to))
        }
        // Where one is at four in the morning is where one sleeps.
        var night = Instant.ofEpochMilli(s.from).atZone(zone).toLocalDate()
        let until = Instant.ofEpochMilli(s.to).atZone(zone).toLocalDate()
        while !night.isAfter(until) {
            let four = night.atTime(4, 0, zone).toInstant().toEpochMilli()
            if night.year == year && s.from <= four && four <= s.to { nights[night] = s.at }
            night = night.plusDays(1)
        }
    }

    /// `whole`: all of the year was told; before that, what takes long to work out is left for later.
    func close(_ dayOf: (Int) -> LocalDate, whole: Bool = true) -> Year {
        let spots = groups.map { Spot(at: $0.at, times: $0.times, seconds: $0.seconds, last: $0.last) }.sortedByDescending { $0.seconds }
        let center = home ?? spots.first?.at
        let far = center.flatMap { c in spots.maxBy({ Geodesy.quick(c, $0.at) }).map { Feat(day: dayOf($0.last), meters: Geodesy.distance(c, $0.at), at: $0.at) } }
        func most(_ of: [LocalDate: Double], _ least: Double) -> Feat? {
            guard let (day, value) = dayOrder.compactMap({ d in of[d].map { (d, $0) } }).maxBy({ $0.1 }), value >= least else { return nil }
            return Feat(day: day, meters: value)
        }

        // A few steps between two doors are not a trip.
        let trips = journeys.filter { $0.meters >= YearBook.TRIP_M }
        var farthestTrip: Best? = nil
        var earliest: Best? = nil
        var latest: Best? = nil
        var latestKey = -1
        var departures = [Int](repeating: 0, count: 24)
        for j in trips {
            let start = Instant.ofEpochMilli(j.from).atZone(zone)
            if j.meters > (farthestTrip?.value ?? 0.0) { farthestTrip = Best(day: start.toLocalDate(), value: j.meters, travel: j.travel) }
            if j.meters < Year.OUT_M { continue }
            departures[start.hour] += 1
            let early = start.hour * 60 + start.minute
            if (4...10).contains(start.hour) && Double(early) < (earliest?.value ?? Double.greatestFiniteMagnitude) { earliest = Best(day: start.toLocalDate(), value: Double(early), travel: j.travel) }
            let end = Instant.ofEpochMilli(j.to).atZone(zone)
            let late = end.hour * 60 + end.minute
            // The evening goes on until five in the morning.
            let key = (late - 300 + 1440) % 1440
            if key > latestKey {
                latestKey = key
                latest = Best(day: end.toLocalDate(), value: Double(late), travel: j.travel)
            }
        }

        let sorted = days.keys.sorted()
        var streak: Streak? = nil
        var run: Streak? = nil
        for day in sorted {
            let far = days[day]!
            if far < Year.OUT_M { run = nil } else if let r = run, r.first.plusDays(r.days) == day { run = r.copy { $0.days = r.days + 1 } } else { run = Streak(first: day, days: 1) }
            if let run, run.days > (streak?.days ?? 0) { streak = run }
        }

        let told = Year(
            year: year, days: days, totals: Totals(meters: meters, seconds: seconds, places: spots.count), spots: spots,
            lines: lineOrder.map { lines[$0]! }.sortedByDescending { $0.times }, ways: ways,
            longest: most(days, 1_000.0), walked: most(walks, 1_000.0), farthest: far.flatMap { $0.meters >= 5_000 ? $0 : nil }, home: center, ownHome: home != nil,
            trips: trips.count, farthestTrip: farthestTrip.flatMap { $0.value >= 1_000 ? $0 : nil }, fastest: fastest.flatMap { $0.value >= 3 ? $0 : nil },
            // Under 200 m, the highest point is no summit.
            highest: highest.flatMap { $0.value >= 200 ? $0 : nil }, earliest: earliest, latest: latest,
            departures: departures, streak: streak.flatMap { $0.days >= 3 ? $0 : nil },
            longestWalk: longestWalk.flatMap { $0.value >= 2_000 ? $0 : nil }, longestRide: longestRide.flatMap { $0.value >= 5_000 ? $0 : nil }
        )
        if !whole { return told }
        return slept(told, spots).copy { $0.usual = usual(spots) }
    }

    /// The nights at home and away, when home is where the person sleeps.
    private func slept(_ told: Year, _ spots: [Spot]) -> Year {
        guard let h = home, told.atHome != nil else { return told }
        let sorted = nights.keys.sorted()
        var known = [LocalDate: Bool]()
        for night in sorted {
            let far = Geodesy.quick(nights[night]!, h)
            // Between the two, it could be either: such a night is left out.
            if far < Year.AT_HOME_M { known[night] = true } else if far >= YearBook.AWAY_M { known[night] = false }
        }
        func place(_ at: LatLon) -> LatLon {
            if let near = spots.minBy({ Geodesy.quick($0.at, at) })?.at, Geodesy.quick(near, at) < YearBook.NEAR_M { return near }
            return at
        }
        let awayNights = sorted.filter { known[$0] == false }
        var away = [LocalDate: LatLon]()
        for night in awayNights { away[night] = place(nights[night]!) }
        // Nights in a row: an unknown one between two of them ends the run.
        var runs = [[LocalDate]]()
        for night in awayNights {
            if runs.last?.last?.plusDays(1) == night { runs[runs.count - 1].append(night) } else { runs.append([night]) }
        }
        let sojourn = runs.maxBy({ $0.count }).flatMap { r in r.count >= 2 ? Sojourn(first: r.first!, nights: r.count, at: eachCount(r.map { away[$0]! }).maxBy { $0.1 }!.0) : nil }
        return told.copy {
            $0.nights = known
            $0.elsewhere = eachCount(awayNights.map { away[$0]! }).map { Elsewhere(at: $0.0, nights: $0.1) }.sortedByDescending { $0.nights }
            $0.sojourn = sojourn
        }
    }

    /// The two places most trips were made between, and the trip as it is made most of the time.
    private func usual(_ spots: [Spot]) -> Usual? {
        func spot(_ p: LatLon) -> Int? {
            var found: Int? = nil
            var near = YearBook.NEAR_M
            for i in spots.indices {
                let d = Geodesy.quick(spots[i].at, p)
                if d < near {
                    near = d
                    found = i
                }
            }
            return found
        }
        var between = [Pair<Int, Int>: [Journey]]()
        // The pairs in the order they came.
        var pairs = [Pair<Int, Int>]()
        for j in journeys {
            if j.meters < Year.OUT_M { continue }
            guard let a = spot(j.start), let b = spot(j.end) else { continue }
            if a != b {
                let ends = Pair(min(a, b), max(a, b))
                if between[ends] == nil { pairs.append(ends) }
                between[ends, default: []].append(j)
            }
        }
        var most: Pair<Int, Int>? = nil
        var rank = (0, 0.0)
        for ends in pairs {
            let all = between[ends]!
            let r = (all.count, all.sumOf { $0.seconds })
            if most == nil || rank < r {
                most = ends
                rank = r
            }
        }
        guard let ends = most, let all = between[ends] else { return nil }
        if all.count < YearBook.USUAL { return nil }
        let a = spots[ends.first].at
        let b = spots[ends.second].at
        // Drawn as it is made most of the time: the one that lasts as the middle one does, from the first place to the second.
        let forth = all.filter { Geodesy.quick($0.start, a) < Geodesy.quick($0.start, b) }
        let there = forth.isEmpty ? all : forth
        let line = there.sortedBy { $0.seconds }[there.count / 2].legs.flatMap { $0 }
        let shape = line.count > 300 ? Journal.simplify(line, 30.0) : line
        return Usual(a: a, b: b, times: all.count, seconds: all.sumOf { $0.seconds }, travel: eachCount(all.map(\.travel)).maxBy { $0.1 }!.0, shape: shape)
    }

    private static let SAME_PLACE_M = 100.0

    /// A trip is this long at least, and goes on over a halt this short.
    private static let TRIP_M = 200.0
    private static let GOES_ON_MS = 120_000

    /// A night this far from home is a night away; a trip ends at a place when it ends this near to it.
    private static let AWAY_M = 1_000.0
    private static let NEAR_M = 150.0

    /// A trip made this often is a habit.
    private static let USUAL = 10

    /// Meters per second each way of going does not pass: 1,100 km/h by plane, 360 by train, 250 by car, 90 by bike.
    private static let FASTEST: [Travel: Double] = [.Plane: 310.0, .Transit: 100.0, .Drive: 70.0, .Cycle: 25.0, .Run: 10.0, .Walk: 4.0, .Unknown: 0.0]
}

/// How many times each one comes, in the order they first come.
private func eachCount<T: Hashable>(_ items: [T]) -> [(T, Int)] {
    var counts = [T: Int]()
    var order = [T]()
    for item in items {
        if counts[item] == nil { order.append(item) }
        counts[item, default: 0] += 1
    }
    return order.map { ($0, counts[$0]!) }
}
