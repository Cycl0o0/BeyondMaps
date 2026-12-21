import Foundation

/// A stretch of a day with what is known of it.
protocol Episode {
    associatedtype Part: Stretch
    var stretch: Part { get }
}

struct Visit: Episode, Hashable, Copying {
    var stretch: Stay
    var name: String?
    var `where`: String?
    var kind: Kind

    /// It is one of the person's own places.
    var role: Role?

    /// The person said so, in the app.
    var told: Bool

    init(_ stretch: Stay, _ name: String?, _ where: String? = nil, _ kind: Kind = .Address, _ role: Role? = nil, told: Bool = false) {
        self.stretch = stretch
        self.name = name
        self.where = `where`
        self.kind = kind
        self.role = role
        self.told = told
    }
}

struct Trip: Episode, Hashable, Copying {
    var stretch: Move

    /// The line taken, once known.
    var line: LineSign?
    var told: Bool

    init(_ stretch: Move, _ line: LineSign? = nil, told: Bool = false) {
        self.stretch = stretch
        self.line = line
        self.told = told
    }
}

struct DayStory {
    let date: LocalDate
    let episodes: [any Episode]
    let totals: Totals

    /// Nothing at all was recorded.
    let empty: Bool

    init(_ date: LocalDate, _ episodes: [any Episode], _ totals: Totals, _ empty: Bool) {
        self.date = date
        self.episodes = episodes
        self.totals = totals
        self.empty = empty
    }
}

/// A place and how often one went there.
struct Haunt: Hashable, Copying {
    var at: LatLon
    var name: String?
    var kind: Kind
    var role: Role?
    var times: Int
    var seconds: Double
    var last: LocalDate

    init(_ at: LatLon, _ name: String?, _ kind: Kind, _ role: Role?, _ times: Int, _ seconds: Double, _ last: LocalDate) {
        self.at = at
        self.name = name
        self.kind = kind
        self.role = role
        self.times = times
        self.seconds = seconds
        self.last = last
    }
}

struct MonthStory: Hashable, Copying {
    var month: YearMonth

    /// Meters travelled, by day.
    var days: [LocalDate: Double]
    var totals: Totals
    var haunts: [Haunt]

    init(_ month: YearMonth, _ days: [LocalDate: Double], _ totals: Totals, _ haunts: [Haunt]) {
        self.month = month
        self.days = days
        self.totals = totals
        self.haunts = haunts
    }
}

/// A year told: what it adds up to, and the names of its places as they are found.
struct YearStory: Hashable, Copying {
    var year: Year

    /// How much of it has been read, from 0 to 1; nil once all of it is told.
    var read: Double?
    var haunts: [Haunt] = []

    /// The towns one stayed in, those with the most time first.
    var towns: [String] = []

    /// The town farthest from home.
    var far: String? = nil

    /// The towns of the nights away, and how many nights in each, the one with the most first.
    var away: [Pair<String, Int>] = []

    /// The town of the longest stay away.
    var sojourn: String? = nil

    /// What the two ends of the trip of the year are called.
    var usual: Pair<String, String>? = nil

    init(_ year: Year, _ read: Double?) {
        self.year = year
        self.read = read
    }
}

/// Tells days, months and years from the recorded positions.
@MainActor
final class Days {
    private let graph: Graph
    private var history: History { graph.history }
    nonisolated private var zone: ZoneId { .systemDefault() }

    init(_ graph: Graph) { self.graph = graph }

    nonisolated private func bounds(_ day: LocalDate) -> (Int, Int) {
        (day.atStartOfDay(zone).toInstant().toEpochMilli(), day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli())
    }

    /// A day at once, then again as its places get their names.
    func of(_ date: LocalDate) -> AsyncStream<DayStory> {
        AsyncStream { continuation in
            let task = Task { @MainActor in
                defer { continuation.finish() }
                let (start, end) = bounds(date)
                // Nights run over midnight: a little more than the day is read.
                let marks = await history.marks(start - 14 * Days.HOUR, end + 14 * Days.HOUR)
                let remarks = await history.remarks(start, end)
                let recorded = withLast(marks, end)
                let zone = zone
                let stretches = await Task.detached { Journal.on(date, zone, Journal.read(recorded)) }.value
                var episodes = [any Episode]()
                for s in stretches {
                    if let s = s as? Stay { episodes.append(await visit(s, remarks)) } else { episodes.append(await trip(s as! Move, remarks)) }
                }
                func story() -> DayStory { DayStory(date, episodes, Totals.of(episodes.map { $0.stretch }), episodes.isEmpty) }
                continuation.yield(story())
                guard graph.settings.state.value.historyNames else { return }
                for (i, e) in episodes.enumerated() {
                    guard let e = e as? Visit, e.name == nil else { continue }
                    guard let found = try await name(e.stretch.at) else { continue }
                    episodes[i] = e.copy { $0.name = found.name; $0.where = found.where; $0.kind = found.kind }
                    continuation.yield(story())
                }
                for (i, e) in episodes.enumerated() {
                    guard let e = e as? Trip, !e.told, e.stretch.to <= currentTimeMillis() - 10 * 60_000 else { continue }
                    guard let ride = try await ridden(e.stretch) else { continue }
                    episodes[i] = ride
                    continuation.yield(story())
                }
            }
            continuation.onTermination = { _ in task.cancel() }
        }
    }

    /// Trips already looked up since the app started.
    private var asked = Set<Int>()

    /// The tram, the bus or the train a trip was made with, when one runs along it at that time and the trip halted at its
    /// stops. Asked once for each trip.
    private func ridden(_ m: Move) async throws -> Trip? {
        guard m.travel == .Drive || m.travel == .Cycle, m.meters >= 700, asked.insert(m.from).inserted else { return nil }
        guard let best = try await attempt(20_000, { try await self.lines(m) }).value?.first else { return nil }
        let (leg, along) = (best.first, best.second)
        let late = abs(leg.departure.toEpochMilli() - m.from) / 60_000
        if along < 0.75 || late > 8 || leg.stops.count < 2 || Journal.halts(m.line, leg.stops.map(\.position)) < 0.5 { return nil }
        let sign = LineSign(leg.line!, leg.color, leg.textColor)
        try? await history.remark([Remark(m.from, m.to, travel: .Transit, line: sign)], own: false)
        return Trip(m.copy { $0.travel = .Transit }, sign, told: true)
    }

    /// The lines that run along a trip at its time, the best match first, with how much of it they follow.
    func lines(_ m: Move) async throws -> [Pair<Leg, Double>] {
        let start = Instant.ofEpochMilli(m.from - 4 * 60_000)
        let routes = try await graph.transit.plan(RouteRequest(stops: [m.line.first!.at, m.line.last!.at], mode: .Transit, timing: .DepartAt(start), language: language()))
        return await Task.detached {
            let shape = m.shape
            return routes.flatMap(\.legs).filter { !$0.isWalk && $0.line != nil }.map { Pair($0, Journal.along(shape, $0.geometry)) }
                // On the same tracks, the vehicle whose time is nearest.
                .sortedByDescending { $0.second - Double(abs($0.first.departure.toEpochMilli() - m.from)) / 60_000.0 * 0.01 }
                .distinctBy { Pair($0.first.line, $0.first.from.name) }
        }.value
    }

    /// Today goes on: what was last recorded still holds.
    private func withLast(_ marks: [Mark], _ end: Int) -> [Mark] {
        guard let last = marks.last else { return marks }
        let now = currentTimeMillis()
        return graph.settings.state.value.history && graph.recorder.state.value.on && now < end && (1...25 * 60_000).contains(now - last.time) ? marks + [last.copy { $0.time = now }] : marks
    }

    private func overlap(_ r: Remark, _ s: Stretch) -> Double { Double(max(min(r.to, s.to) - max(r.from, s.from), 0)) / Double(max(min(r.to - r.from, s.to - s.from), 1)) }

    private func visit(_ s: Stay, _ remarks: [Remark]) async -> Visit {
        let said = remarks.filter { $0.name != nil && overlap($0, s) > 0.5 && ($0.at == nil || Geodesy.quick($0.at!, s.at) < 200) }.maxBy { overlap($0, s) }
        if let said { return Visit(s, said.name, said.where, said.kind ?? .Place, told: true) }
        if let it = mine(s.at) { return it.copy { $0.stretch = s } }
        if let it = await history.called(s.at) { return Visit(s, it.name, it.where, it.kind ?? .Place, told: true) }
        return await history.known(s.at).map { Visit(s, $0.name, $0.where, $0.kind) } ?? Visit(s, nil)
    }

    /// One of the places the person keeps, when this is it.
    private func mine(_ at: LatLon) -> Visit? {
        graph.saved.items.value.filter { $0.role != .Parked && Geodesy.quick($0.position, at) < ($0.role == .Favorite ? 70 : 110) }.minBy { Geodesy.quick($0.position, at) }
            .map { Visit(Stay(0, 0, at), $0.name, $0.where, $0.kind, $0.role) }
    }

    private func trip(_ m: Move, _ remarks: [Remark]) async -> Trip {
        var said = remarks.filter { $0.travel != nil && overlap($0, m) > 0.5 }.maxBy { overlap($0, m) }
        if said == nil && (m.travel == .Drive || m.travel == .Cycle) { said = await history.habit(m.line.first!.at, m.line.last!.at) }
        guard let said else { return Trip(m) }
        return Trip(m.copy { $0.travel = said.travel! }, said.line, told: true)
    }

    /// What is at a spot: kept from before, or asked to one service.
    private func name(_ at: LatLon) async throws -> Known? {
        if let it = await history.known(at) { return it }
        guard let place = try await attempt(8_000, { try await self.graph.places.addressBy(at) }).value ?? nil else { return nil }
        let found = Known(at, place.kind == .Area ? place.name : place.address.line ?? place.name, place.address.town, .Address)
        await history.learn(found)
        return found
    }

    /// A month, then again as its places get their names.
    func month(_ month: YearMonth) -> AsyncStream<MonthStory> {
        AsyncStream { continuation in
            let task = Task { @MainActor in
                defer { continuation.finish() }
                var story = await read(month)
                continuation.yield(story)
                guard graph.settings.state.value.historyNames else { return }
                for (i, h) in story.haunts.take(Days.NAMED).enumerated() {
                    if h.name != nil { continue }
                    guard let found = try await name(h.at) else { continue }
                    story = story.copy { $0.haunts[i] = h.copy { $0.name = found.name; $0.kind = found.kind } }
                    continuation.yield(story)
                }
            }
            continuation.onTermination = { _ in task.cancel() }
        }
    }

    /// A month as it was recorded: its days, with their trips as the person told them, and its stays, nights whole.
    private struct Pages {
        let days: [(LocalDate, [any Episode])]
        let stays: [Stay]
        let remarks: [Remark]
    }

    private func pages(_ month: YearMonth) async -> Pages {
        let start = bounds(month.atDay(1)).0
        let end = bounds(month.atEndOfMonth()).1
        let marks = await history.marks(start - 14 * Days.HOUR, end + 14 * Days.HOUR)
        if marks.isEmpty { return Pages(days: [], stays: [], remarks: []) }
        let remarks = await history.remarks(start, end)
        // Away from the screen's own work: a month is thousands of positions.
        let recorded = withLast(marks, end)
        let zone = zone
        let (stretches, own) = await Task.detached {
            let stretches = Journal.read(recorded)
            return (stretches, (1...month.lengthOfMonth()).map { d in (month.atDay(d), Journal.on(month.atDay(d), zone, stretches)) })
        }.value
        var days = [(LocalDate, [any Episode])]()
        for (date, part) in own where !part.isEmpty {
            var episodes = [any Episode]()
            for s in part {
                if let s = s as? Move { episodes.append(await trip(s, remarks)) } else { episodes.append(Visit(s as! Stay, nil)) }
            }
            days.append((date, episodes))
        }
        return Pages(days: days, stays: stretches.compactMap { $0 as? Stay }.filter { $0.to > start && $0.from < end }, remarks: remarks)
    }

    private func read(_ month: YearMonth) async -> MonthStory {
        let pages = await pages(month)
        let all = pages.days.flatMap { $0.1 }.map { $0.stretch }
        var groups = [[Stay]]()
        for s in pages.stays {
            if let i = groups.firstIndex(where: { Geodesy.quick($0[0].at, s.at) < 100 }) { groups[i].append(s) } else { groups.append([s]) }
        }
        var haunts = [Haunt]()
        for g in groups {
            let longest = g.maxBy { $0.durationS }!
            let v = await visit(longest, pages.remarks)
            haunts.append(Haunt(longest.at, v.name, v.kind, v.role, g.count, g.sumOf { $0.durationS }, dayOf(g.map(\.to).max()!)))
        }
        var days = [LocalDate: Double]()
        for (date, l) in pages.days { days[date] = l.sumOf { e in (e.stretch as? Move)?.meters ?? 0.0 } }
        return MonthStory(month, days, Totals.of(all), haunts.sortedByDescending { $0.seconds })
    }

    // ----- A year -----

    private var told: (said: Int, at: Int, story: YearStory)?

    /// The years something was recorded in.
    func years() async -> ClosedRange<Int>? {
        guard let extent = await history.extent() else { return nil }
        return dayOf(extent.first).year...dayOf(extent.last).year
    }

    /// A year, month after month as they are read; then again as its places get their names.
    func year(_ year: Int) -> AsyncStream<YearStory> {
        AsyncStream { continuation in
            let task = Task { @MainActor in
                defer { continuation.finish() }
                // Told a moment ago: the same still holds, unless the person said something since.
                if let told, told.story.year.year == year, told.said == history.said, currentTimeMillis() - told.at < 10 * 60_000 {
                    continuation.yield(told.story)
                    return
                }
                let said = history.said
                let home = graph.saved.items.value.first { $0.role == .Home }?.position
                let book = YearBook(year, home, zone)
                let today = LocalDate.now()
                let months = year == today.year ? today.monthValue : 12
                var story = YearStory(book.close(dayOf), 0)
                continuation.yield(story)
                // A few months at once, each read on its own; then told in their order.
                for some in Array(1...months).chunked(Days.AT_ONCE) {
                    let read = await withTaskGroup(of: (Int, Pages).self) { group in
                        for (k, m) in some.enumerated() { group.addTask { (k, await self.pages(YearMonth.of(year, m))) } }
                        var read = [Int: Pages]()
                        for await (k, p) in group { read[k] = p }
                        return read
                    }
                    for (k, m) in some.enumerated() {
                        let pages = read[k]!
                        story = await Task.detached {
                            for (date, episodes) in pages.days { book.day(date, episodes.compactMap { $0 as? Trip }.map { ($0.stretch, $0.line) }) }
                            // A night over the end of a month was read with both: it is counted with the one it ends in.
                            for s in pages.stays { let d = self.dayOf(s.to); if d.year == year && d.monthValue == m { book.stay(s) } }
                            return YearStory(book.close(self.dayOf, whole: m == months), Double(m) / Double(months))
                        }.value
                        continuation.yield(story)
                    }
                }
                let y = story.year
                let spots = y.spots
                var haunts = [Haunt]()
                for s in spots.take(Days.NAMED) {
                    let v = await visit(Stay(0, 0, s.at), [])
                    haunts.append(Haunt(s.at, v.name, v.kind, v.role, s.times, s.seconds, dayOf(s.last)))
                }
                story = story.copy { $0.haunts = haunts }
                continuation.yield(story)
                let ask = graph.settings.state.value.historyNames
                if ask {
                    let unnamed = story.haunts.enumerated().filter { $0.element.name == nil }
                    let found = try await names(unnamed.map { $0.element.at })
                    var all = story.haunts
                    for (k, (i, h)) in unnamed.enumerated() { if let it = found[k] { all[i] = h.copy { $0.name = it.name; $0.kind = it.kind } } }
                    story = story.copy { $0.haunts = all }
                    continuation.yield(story)
                    // One question for each stretch of country, those where one spent the most time first.
                    var grouped = [[Spot]]()
                    var cell = [Pair<Int, Int>: Int]()
                    for s in spots {
                        let key = Pair((s.at.lat * 25).toInt(), (s.at.lon * 18).toInt())
                        if let i = cell[key] { grouped[i].append(s) } else { cell[key] = grouped.count; grouped.append([s]) }
                    }
                    let cells = grouped.sortedByDescending { some in some.sumOf { $0.seconds } }.take(Days.TOWNS)
                    var towns = [(String, Double)]()
                    for (k, known) in try await names(cells.map { $0[0].at }).enumerated() {
                        guard let town = known?.where.flatMap(Days.townOf) else { continue }
                        let seconds = cells[k].sumOf { $0.seconds }
                        if let i = towns.firstIndex(where: { $0.0 == town }) { towns[i].1 += seconds } else { towns.append((town, seconds)) }
                    }
                    story = story.copy { $0.towns = towns.sortedByDescending { $0.1 }.map { $0.0 } }
                    continuation.yield(story)
                }
                if let at = y.farthest?.at, let it = try await town(at, ask) { story = story.copy { $0.far = it } }
                // The nights away, by town: two places of one town are one line.
                var nights = [(String, Int)]()
                for e in y.elsewhere.take(Days.AWAY) {
                    guard let it = try await town(e.at, ask) else { continue }
                    if let i = nights.firstIndex(where: { $0.0 == it }) { nights[i].1 += e.nights } else { nights.append((it, e.nights)) }
                }
                var sojourn: String? = nil
                if let s = y.sojourn { sojourn = try await town(s.at, ask) }
                story = story.copy { $0.away = nights.sortedByDescending { $0.1 }.map { Pair($0.0, $0.1) }; $0.sojourn = sojourn }
                if let u = y.usual {
                    let a = try await called(u.a, ask)
                    let b = try await called(u.b, ask)
                    if let a, let b { story = story.copy { $0.usual = Pair(a, b) } }
                }
                story = story.copy { $0.read = nil }
                told = (said, currentTimeMillis(), story)
                continuation.yield(story)
            }
            continuation.onTermination = { _ in task.cancel() }
        }
    }

    nonisolated private func dayOf(_ time: Int) -> LocalDate { Instant.ofEpochMilli(time).atZone(zone).toLocalDate() }

    /// What is at many spots, a few questions at a time.
    private func names(_ spots: [LatLon]) async throws -> [Known?] {
        try await withThrowingTaskGroup(of: (Int, Known?).self) { group in
            var found = [Known?](repeating: nil, count: spots.count)
            var next = 0
            while next < min(4, spots.count) {
                let i = next
                group.addTask { (i, try await self.name(spots[i])) }
                next += 1
            }
            while let (i, known) = try await group.next() {
                found[i] = known
                if next < spots.count {
                    let j = next
                    group.addTask { (j, try await self.name(spots[j])) }
                    next += 1
                }
            }
            return found
        }
    }

    /// The town of a spot: kept from before, or asked for when it may be.
    private func town(_ at: LatLon, _ ask: Bool) async throws -> String? {
        var known = await history.known(at)
        if known == nil && ask { known = try await name(at) }
        return known?.where.flatMap(Days.townOf)
    }

    /// What a spot is called: by the person, or else its address.
    private func called(_ at: LatLon, _ ask: Bool) async throws -> String? {
        if let name = await visit(Stay(0, 0, at), []).name { return name }
        return ask ? try await name(at)?.name : nil
    }

    // ----- What the person says -----

    func rename(_ v: Visit, _ name: String, _ where: String?, _ kind: Kind) async throws {
        try await history.remark([Remark(v.stretch.from, v.stretch.to, at: v.stretch.at, name: name, where: `where`, kind: kind)], own: true)
    }

    func correct(_ t: Trip, _ travel: Travel, _ line: LineSign? = nil) async throws {
        try await history.remark([Remark(t.stretch.from, t.stretch.to, travel: travel, line: line)], own: true)
    }

    /// Erases an episode: the positions of a visit, or of the way between two.
    func erase(_ e: any Episode) async throws {
        if let v = e as? Visit { try await history.erase(v.stretch.from, v.stretch.to) } else { try await history.erase(e.stretch.from + 1, e.stretch.to - 1) }
    }

    func erase(_ date: LocalDate) async throws {
        let (a, b) = bounds(date)
        try await history.erase(a, b - 1)
    }

    // ----- Files -----

    /// Adds what a file holds; returns how many positions.
    func `import`(_ input: InputStream) async throws -> Int {
        let history = history
        return try await withCheckedThrowingContinuation { (going: CheckedContinuation<Int, Error>) in
            DispatchQueue.global(qos: .userInitiated).async {
                var count = 0
                going.resume(with: Result {
                    try TimelineFile.read(input) { batch in
                        // Read piece by piece, written piece by piece: the file may be larger than the memory.
                        try Days.blocking {
                            if !batch.marks.isEmpty { try await history.add(batch.marks) }
                            if !batch.remarks.isEmpty { try await history.remark(batch.remarks, own: false) }
                        }
                        count += batch.marks.count
                    }
                    return count
                })
            }
        }
    }

    private final class Outcome {
        var failure: Error?
    }

    nonisolated private static func blocking(_ work: @escaping () async throws -> Void) throws {
        let done = DispatchSemaphore(value: 0)
        let outcome = Outcome()
        Task.detached {
            do { try await work() } catch { outcome.failure = error }
            done.signal()
        }
        done.wait()
        if let failure = outcome.failure { throw failure }
    }

    /// Writes [from]..[to] as GPX, day by day.
    func export(_ output: OutputStream, _ from: LocalDate, _ to: LocalDate) async throws {
        let history = history
        try await Task.detached {
            let gpx = try TimelineFile.GpxWriter(output)
            for r in await history.remarks(self.bounds(from).0, self.bounds(to).1) {
                var at = r.at
                if at == nil { at = await history.marks(r.from, r.to).first?.at }
                if let at { try gpx.remark(r, at) }
            }
            var day = from
            while !day.isAfter(to) {
                let (a, b) = self.bounds(day)
                let marks = await history.marks(a, b - 1)
                if !marks.isEmpty { try gpx.track(day.toString(), marks) }
                day = day.plusDays(1)
            }
            try gpx.close()
        }.value
    }

    func exportAll(_ output: OutputStream) async throws {
        let now = currentTimeMillis()
        let (first, last, _) = await history.extent() ?? (first: now, last: now, count: 0)
        try await export(output, dayOf(first), dayOf(last))
    }

    private static let HOUR = 3_600_000

    /// The places of a month or of a year shown, and named.
    private static let NAMED = 12

    /// The towns of a year asked for.
    private static let TOWNS = 40

    /// The places of the nights away whose town is asked for.
    private static let AWAY = 8

    /// The months of a year read at the same time: more would hold too many positions at once.
    private static let AT_ONCE = 3

    /// `69003 Lyon`, `1100-148 Lisboa`: the town without its code.
    nonisolated private static func townOf(_ where: String) -> String? {
        `where`.replacingOccurrences(of: #"^(?:\S*\d\S*\s+)+"#, with: "", options: .regularExpression).trimmingCharacters(in: .whitespacesAndNewlines).orNil
    }
}
