import SwiftUI

#if DEBUG
/// A year made up here, around a position given by hand, told as the app tells it: no history is read.
struct YearLab: View {
    let card: Bool
    let dark: Bool
    @State private var model: AppModel
    @State private var story: YearStory
    @State private var round = 0

    init(card: Bool, dark: Bool) {
        self.card = card
        self.dark = dark
        let asked = ProcessInfo.processInfo.arguments
        if let i = asked.firstIndex(of: "-tale"), i + 1 < asked.count, let held = Double(asked[i + 1]) { taleHeld = held >= 0 ? CGFloat(held) : nil }
        let story = madeYear(yearToTell())
        let model = AppModel(Graph())
        if card {
            let p = YearPanel(story.year.year)
            p.story = story
            p.years = story.year.year...story.year.year
            model.push(p)
        }
        _model = State(initialValue: model)
        _story = State(initialValue: story)
    }

    var body: some View {
        BeyondTheme(Palettes.default, dark: dark) {
            if card {
                App(model: model)
            } else {
                YearTale(model: model, story: story) { round += 1 }
                    .id(round)
                    .ignoresSafeArea()
            }
        }
    }
}

private func madeYear(_ year: Int) -> YearStory {
    let zone = ZoneId.of("Europe/Paris")!
    let home = LatLon(48.86745, 2.36375)
    func toward(_ from: LatLon, _ north: Double, _ east: Double) -> LatLon {
        LatLon(from.lat + north / Geodesy.METERS_PER_DEGREE, from.lon + east / (Geodesy.METERS_PER_DEGREE * cos(from.lat * .pi / 180)))
    }
    let stop = toward(home, 260, -180)
    let work = toward(home, 2_300, -2_400)
    let near = toward(work, -180, 150)
    let lunch = toward(work, 350, 300)
    let cafe = toward(home, -380, 460)
    let market = toward(home, 520, 640)
    let park = toward(home, 1_200, 1_500)
    let pool = toward(home, -1_500, -800)
    let friends = toward(home, -3_100, 4_200)
    let station = toward(home, 900, -1_900)
    let airport = toward(home, 16_000, 9_000)
    let sea = toward(home, 160_000, -360_000)
    let hills = toward(home, -440_000, 420_000)
    let abroad = toward(home, -1_200_000, 1_150_000)
    let l4 = LineSign("L4", Int(Int32(bitPattern: 0xFF8E3C96)), Int(Int32(bitPattern: 0xFFFFFFFF)))
    let l1 = LineSign("L1", Int(Int32(bitPattern: 0xFFF2C40F)), Int(Int32(bitPattern: 0xFF1D1D1B)))
    let tram = LineSign("T0", Int(Int32(bitPattern: 0xFFE87722)), Int(Int32(bitPattern: 0xFFFFFFFF)))
    let bus = LineSign("B42", Int(Int32(bitPattern: 0xFF2D7FC1)), Int(Int32(bitPattern: 0xFFFFFFFF)))

    var seed = UInt64(year)
    func random() -> Double {
        seed = seed &* 6_364_136_223_846_793_005 &+ 1_442_695_040_888_963_407
        return Double(seed >> 11) / Double(UInt64(1) << 53)
    }
    func time(_ day: LocalDate, _ hour: Int, _ minute: Int) -> Int { day.atTime(hour, minute, zone).toInstant().toEpochMilli() }
    func dayOf(_ time: Int) -> LocalDate { Instant.ofEpochMilli(time).atZone(zone).toLocalDate() }
    func move(_ from: Int, _ to: Int, _ a: LatLon, _ b: LatLon, _ travel: Travel, _ heights: [Double]? = nil) -> Move {
        let n = heights?.count ?? 12
        let marks = (0..<n).map { i -> Mark in
            let f = Double(i) / Double(n - 1)
            let p = Geodesy.between(a, b, f)
            let side = sin(f * .pi) * 0.08
            return Mark(from + (to - from) * i / (n - 1), LatLon(p.lat - (b.lon - a.lon) * side, p.lon + (b.lat - a.lat) * side), accuracyM: 8, altitudeM: heights?[i])
        }
        return Move(from, to, marks, travel)
    }

    let book = YearBook(year, home, zone)
    let today = LocalDate.now(zone)
    let last = year == today.year ? today.minusDays(1) : LocalDate.of(year, 12, 31)
    var here = home
    var since = time(LocalDate.of(year, 1, 1), 0, 0)
    var trips = [(Move, LineSign?)]()
    func go(_ legs: [(Int, Int, LatLon, Travel, LineSign?)]) {
        guard let first = legs.first, let end = legs.last else { return }
        if first.0 - since > 10 * 60_000 { book.stay(Stay(since, first.0, here)) }
        var from = here
        for (a, b, to, travel, line) in legs {
            trips.append((move(a, b, from, to, travel), line))
            from = to
        }
        here = from
        since = end.1
    }
    func hike(_ from: Int, _ to: Int, _ top: LatLon, _ heights: [Double]) {
        if from - since > 10 * 60_000 { book.stay(Stay(since, from, here)) }
        trips.append((move(from, to, here, top, .Walk, heights), nil))
        here = top
        since = to
    }

    let seaFrom = LocalDate.of(year, 5, 7)
    let seaTo = LocalDate.of(year, 5, 10)
    let hillsFrom = LocalDate.of(year, 7, 18)
    let hillsTo = LocalDate.of(year, 8, 1)
    let summit = LocalDate.of(year, 7, 24)
    let abroadFrom = LocalDate.of(year, 10, 22)
    let abroadTo = LocalDate.of(year, 10, 26)
    let minute = 60_000
    var day = LocalDate.of(year, 1, 1)
    while !day.isAfter(last) {
        let weekday = day.dayOfWeek.value
        let warm = (4...9).contains(day.monthValue)
        if Geodesy.quick(here, friends) < 100 { go([(time(day, 1, 5), time(day, 1, 40), home, .Walk, nil)]) }
        if day == seaFrom {
            go([(time(day, 9, 0), time(day, 13, 40), sea, .Drive, nil)])
        } else if day > seaFrom && day < seaTo {
            go([(time(day, 10, 0), time(day, 11, 10), toward(sea, 2_500, 1_800), .Walk, nil)])
            go([(time(day, 16, 0), time(day, 17, 5), sea, .Walk, nil)])
        } else if day == seaTo {
            go([(time(day, 15, 0), time(day, 19, 50), home, .Drive, nil)])
        } else if day == hillsFrom {
            go([(time(day, 5, 40), time(day, 6, 2), station, .Transit, l1), (time(day, 6, 3), time(day, 10, 45), hills, .Transit, nil)])
        } else if day > hillsFrom && day < hillsTo {
            if day == summit || random() < 0.75 {
                let big = day == summit
                let top = big ? toward(hills, 9_800, 6_400) : toward(hills, 2_000 + random() * 5_000, -3_000 + random() * 6_000)
                let peak = big ? 2_480.0 : 1_300 + random() * 700
                let heights = (0..<10).map { i in 1_050 + (peak - 1_050) * sin(Double(i) / 9 * .pi / 2) }
                hike(time(day, 8, 30), time(day, big ? 15 : 12, big ? 40 : 30), top, heights)
                go([(time(day, big ? 16 : 13, 30), time(day, big ? 17 : 14, 10), hills, .Transit, nil)])
            } else {
                go([(time(day, 11, 0), time(day, 11, 20), toward(hills, 900, 400), .Walk, nil)])
                go([(time(day, 12, 30), time(day, 12, 50), hills, .Walk, nil)])
            }
        } else if day == hillsTo {
            go([(time(day, 14, 0), time(day, 18, 40), station, .Transit, nil), (time(day, 18, 41), time(day, 19, 5), home, .Transit, l1)])
        } else if day == abroadFrom {
            go([(time(day, 7, 30), time(day, 8, 20), airport, .Transit, nil)])
            go([(time(day, 10, 40), time(day, 14, 0), abroad, .Plane, nil)])
        } else if day > abroadFrom && day < abroadTo {
            let sight = toward(abroad, -2_000 + random() * 4_000, -2_000 + random() * 4_000)
            go([(time(day, 10, 0), time(day, 10, 50), sight, .Walk, nil)])
            go([(time(day, 13, 0), time(day, 13, 45), abroad, .Walk, nil)])
        } else if day == abroadTo {
            go([(time(day, 11, 0), time(day, 14, 20), airport, .Plane, nil)])
            go([(time(day, 14, 50), time(day, 15, 45), home, .Transit, nil)])
        } else if weekday <= 5 {
            if random() < 0.94 {
                let line = weekday == 2 || weekday == 4 ? l1 : l4
                let leave = time(day, 7, 50) + Int(random() * 45) * minute
                go([(leave, leave + 5 * minute, stop, .Walk, nil), (leave + 6 * minute, leave + 27 * minute, near, .Transit, line), (leave + 28 * minute, leave + 32 * minute, work, .Walk, nil)])
                if weekday == 3 {
                    go([(time(day, 12, 30), time(day, 12, 38), lunch, .Walk, nil)])
                    go([(time(day, 13, 25), time(day, 13, 33), work, .Walk, nil)])
                }
                let back = time(day, 17, 20) + Int(random() * 70) * minute
                go([(back, back + 4 * minute, near, .Walk, nil), (back + 5 * minute, back + 26 * minute, stop, .Transit, line), (back + 27 * minute, back + 32 * minute, home, .Walk, nil)])
                if weekday == 4 && warm {
                    go([(time(day, 19, 30), time(day, 19, 42), pool, .Cycle, nil)])
                    go([(time(day, 20, 40), time(day, 20, 52), home, .Cycle, nil)])
                } else if weekday == 4 {
                    go([(time(day, 19, 30), time(day, 19, 50), pool, .Transit, tram)])
                    go([(time(day, 20, 40), time(day, 21, 0), home, .Transit, tram)])
                }
                if weekday == 5 && random() < 0.35 { go([(time(day, 20, 0), time(day, 20, 35), friends, .Transit, bus)]) }
            } else if random() < 0.5 {
                go([(time(day, 10, 30), time(day, 10, 37), cafe, .Walk, nil)])
                go([(time(day, 11, 40), time(day, 11, 47), home, .Walk, nil)])
            }
        } else if weekday == 6 {
            go([(time(day, 10, 0), time(day, 10, 9), market, .Walk, nil)])
            go([(time(day, 10, 50), time(day, 10, 59), home, .Walk, nil)])
            if warm && random() < 0.7 {
                let ride = toward(park, 2_000 + random() * 2_500, 3_000 + random() * 2_000)
                go([(time(day, 15, 0), time(day, 15, 40), ride, .Cycle, nil)])
                go([(time(day, 16, 20), time(day, 17, 0), home, .Cycle, nil)])
            } else if random() < 0.5 {
                go([(time(day, 16, 0), time(day, 16, 7), cafe, .Walk, nil)])
                go([(time(day, 17, 30), time(day, 17, 37), home, .Walk, nil)])
            }
            if random() < 0.15 { go([(time(day, 20, 0), time(day, 20, 30), friends, .Transit, bus)]) }
        } else if day.monthValue == 9 && (8...14).contains(day.dayOfMonth) {
            go([(time(day, 8, 0), time(day, 9, 50), toward(home, -21_000, 14_000), .Cycle, nil)])
            go([(time(day, 12, 0), time(day, 13, 55), home, .Cycle, nil)])
        } else if random() < 0.6 {
            go([(time(day, 9, 30), time(day, 9, 58), toward(park, 1_800, 1_100), .Run, nil)])
            go([(time(day, 10, 0), time(day, 10, 27), home, .Run, nil)])
        }
        book.day(day, trips)
        trips = []
        day = day.plusDays(1)
    }
    book.stay(Stay(since, max(since + minute, time(last, 23, 59)), here))

    let y = book.close(dayOf)
    let named: [(LatLon, String?, Kind, Role?)] = [
        (home, nil, .Address, .Home), (work, "Atelier Testville", .Place, .Work), (lunch, "Cantine Test", .Food, nil), (cafe, "Café Testville", .Cafe, nil),
        (market, "Marché Imaginaire", .Grocery, nil), (park, "Parc Imaginaire", .Park, nil), (pool, "Piscine Imaginaire", .Sport, .Favorite), (friends, nil, .Address, nil),
        (sea, "Hôtel de la Plage Test", .Hotel, nil), (hills, "Gîte Imaginaire", .Hotel, nil), (abroad, "Hôtel Lointain", .Hotel, nil),
    ]
    func known(_ at: LatLon) -> (LatLon, String?, Kind, Role?) { named.minBy { Geodesy.quick($0.0, at) }! }
    func town(_ at: LatLon) -> String { [(home, "Testville"), (sea, "Plage-Test"), (hills, "Mont-Imaginaire"), (abroad, "Ville-Lointaine")].minBy { Geodesy.quick($0.0, at) }!.1 }
    var story = YearStory(y, nil)
    story.haunts = y.spots.take(8).map { s in
        let k = known(s.at)
        return Haunt(s.at, k.1, k.2, k.3, s.times, s.seconds, dayOf(s.last))
    }
    story.towns = ["Testville", "Mont-Imaginaire", "Plage-Test", "Ville-Lointaine"]
    story.far = y.farthest?.at.map { town($0) }
    var nights = [(String, Int)]()
    for e in y.elsewhere {
        let it = town(e.at)
        if let i = nights.firstIndex(where: { $0.0 == it }) { nights[i].1 += e.nights } else { nights.append((it, e.nights)) }
    }
    story.away = nights.sortedByDescending { $0.1 }.map { Pair($0.0, $0.1) }
    story.sojourn = y.sojourn.map { town($0.at) }
    story.usual = y.usual.map { u in Pair(known(u.a).1 ?? string(.home), known(u.b).1 ?? string(.home)) }
    return story
}
#endif
