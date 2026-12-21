import XCTest
@testable import Engine

/// A year adds up, and the map kept for where there is no network covers what it should.
final class YearTests: XCTestCase {
    private let paris = ZoneId.of("Europe/Paris")!
    private let home = LatLon(46.118, -0.43)
    private func at(_ day: LocalDate, _ hour: Int) -> Int { day.atTime(hour, 0, paris).toInstant().toEpochMilli() }
    private func dayOf(_ time: Int) -> LocalDate { Instant.ofEpochMilli(time).atZone(paris).toLocalDate() }
    private func north(_ from: LatLon, _ meters: Double) -> LatLon { LatLon(from.lat + meters / Geodesy.METERS_PER_DEGREE, from.lon) }

    private func way(_ day: LocalDate, _ hour: Int, _ from: LatLon, _ meters: Double, _ travel: Travel, _ minutes: Int) -> Move {
        Move(at(day, hour), at(day, hour) + minutes * 60_000, [Mark(at(day, hour), from), Mark(at(day, hour) + minutes * 60_000, north(from, meters))], travel)
    }

    func testAYearAddsUp() {
        let book = YearBook(2026, home, paris)
        let monday = LocalDate.of(2026, 3, 2)
        let c = LineSign("T1", Int(Int32(bitPattern: 0xFF5B3FA0)))
        for i in 0..<5 {
            let day = monday.plusDays(i)
            book.day(day, [(way(day, 8, home, 3_000.0, .Transit, 15), c), (way(day, 12, home, 800.0, .Walk, 10), nil), (way(day, 18, home, 3_000.0, .Transit, 15), LineSign("T1"))])
            book.stay(Stay(at(day, 9), at(day, 12), north(home, 3_000.0)))
            // Positions tremble: it is the same place, and where it was for the longest.
            book.stay(Stay(at(day, 13), at(day, 18), north(home, 3_030.0)))
            book.stay(Stay(at(day, 19), at(day.plusDays(1), 7), home))
        }
        let saturday = LocalDate.of(2026, 3, 7)
        book.day(saturday, [(way(saturday, 9, home, 400_000.0, .Drive, 240), nil)])
        book.stay(Stay(at(saturday, 14), at(saturday, 20), north(home, 400_000.0)))
        // Of another year: left out.
        book.day(LocalDate.of(2025, 12, 31), [(way(LocalDate.of(2025, 12, 31), 9, home, 9_000.0, .Walk, 100), nil)])

        let y = book.close(dayOf)
        XCTAssertEqual(y.days.count, 6)
        XCTAssertEqual(y.totals.allMeters, 434_000.0, accuracy: 200.0)
        XCTAssertEqual(y.months[2], 434_000.0, accuracy: 200.0)
        XCTAssertEqual(y.months[11], 0.0, accuracy: 0.0)
        XCTAssertEqual(y.totals.meters[.Transit]!, 30_000.0, accuracy: 50.0)
        XCTAssertEqual(y.spots.count, 3)
        XCTAssertTrue(Geodesy.quick(y.spots[0].at, home) < 1)
        XCTAssertEqual(y.spots[1].times, 10)
        XCTAssertEqual(Geodesy.distance(home, y.spots[1].at), 3_030.0, accuracy: 5.0)
        // One line, its color kept from the trip that had one.
        XCTAssertEqual(y.lines.count, 1)
        XCTAssertEqual(y.lines[0].times, 10)
        XCTAssertEqual(y.lines[0].line, c)
        XCTAssertEqual(y.longest!.day, saturday)
        XCTAssertEqual(y.farthest!.meters, 400_000.0, accuracy: 1_500.0)
        XCTAssertEqual(y.first, LocalDate.of(2026, 3, 2))
        XCTAssertTrue(y.full)
        // Too little walked on any day to be told.
        XCTAssertNil(y.walked)
        // The records: the drive of the Saturday, set off at eight, home at a quarter past six.
        XCTAssertEqual(y.trips, 16)
        XCTAssertEqual(y.farthestTrip!.day, saturday)
        XCTAssertEqual(y.fastest!.travel, .Drive)
        XCTAssertEqual(y.fastest!.value, 400_000.0 / 14_400, accuracy: 0.5)
        XCTAssertNil(y.highest)
        XCTAssertEqual(y.earliest!.day, monday)
        XCTAssertEqual(y.earliest!.value, 8 * 60.0, accuracy: 0.0)
        XCTAssertEqual(y.latest!.value, 18 * 60.0 + 15, accuracy: 0.0)
        XCTAssertEqual([8, 9, 12, 18].map { y.departures[$0] }, [5, 1, 5, 5])
        XCTAssertEqual(y.out, 6)
        XCTAssertEqual(y.weekdays[0], 6_800.0, accuracy: 50.0)
        XCTAssertEqual(y.weekdays[5], 400_000.0, accuracy: 1_500.0)
        XCTAssertEqual(y.weekdays[6], 0.0, accuracy: 0.0)
        // Twelve hours a night at home, of 113 recorded.
        XCTAssertEqual(y.atHome!, 60.0 / 113.33, accuracy: 0.01)
    }

    /// A night out ends at five; a wrong position is not a speed; one wrong height is not a summit.
    func testRecordsOfTheYear() {
        let book = YearBook(2026, home, paris)
        let day = LocalDate.of(2026, 7, 14)
        func at(_ hour: Int, _ minute: Int) -> Int { day.atTime(hour, minute, paris).toInstant().toEpochMilli() }
        func trip(_ from: Int, _ to: Int, _ meters: Double, _ travel: Travel, _ heights: [Double]? = nil) -> Move {
            let n = heights?.count ?? 2
            let marks = (0..<n).map { i in Mark(from + (to - from) * i / (n - 1), north(home, meters * Double(i) / Double(n - 1)), accuracyM: 8, altitudeM: heights?[i]) }
            return Move(from, to, marks, travel)
        }
        let hike = [200.0, 400.0, 600.0, 800.0, 1000.0, 1200.0, 1400.0, 1600.0, 1800.0, 1810.0, 1805.0, 9_000.0]
        book.day(day, [
            (trip(at(3, 30), at(3, 50), 2_000.0, .Walk), nil),
            (trip(at(5, 10), at(9, 0), 14_000.0, .Walk, hike), nil),
            // Five kilometers in ten seconds, on foot: a jump of the positions.
            (trip(at(12, 0), at(12, 0) + 10_000, 5_000.0, .Walk), nil),
            (trip(at(23, 0), at(23, 59) + 101 * 60_000, 60_000.0, .Drive), nil),
        ])
        // The same drive goes on, told with the day it ends on: no new trip, no new departure.
        let on = at(23, 59) + 101 * 60_000 + 20_000
        book.day(day.plusDays(1), [(trip(on, on + 30 * 60_000, 30_000.0, .Drive), nil)])
        let y = book.close(dayOf)
        XCTAssertEqual(y.earliest!.value, 5 * 60.0 + 10, accuracy: 0.0)
        // Ten to four is later in the night than twenty to two: the walk home, not the drive.
        XCTAssertEqual(y.latest!.value, 3 * 60.0 + 50, accuracy: 0.0)
        XCTAssertEqual(y.fastest!.travel, .Drive)
        XCTAssertEqual(y.highest!.value, 1_805.0, accuracy: 0.0)
        XCTAssertEqual(y.trips, 4)
        XCTAssertEqual(y.departures[2], 0)
        // The drive that goes on over midnight is one trip, all of it.
        XCTAssertEqual(y.farthestTrip!.value, 90_000.0, accuracy: 300.0)
        XCTAssertEqual(y.farthestTrip!.day, day)
        // The jump of the positions is no walk: the longest is the hike.
        XCTAssertEqual(y.longestWalk!.value, 14_000.0, accuracy: 100.0)
        XCTAssertNil(y.longestRide)
        XCTAssertTrue(y.ownHome)
        XCTAssertNil(YearBook(2026, nil).close(dayOf).atHome)
        // A home kept far from where one sleeps tells nothing.
        let elsewhere = YearBook(2026, north(home, 5_000.0), paris)
        elsewhere.stay(Stay(at(22, 0), at(23, 59), home))
        XCTAssertNil(elsewhere.close(dayOf).atHome)
    }

    /// A trip is told whole, from one place to the next: its hour, how often it is made, and the nights between.
    func testTripsAreToldWhole() {
        let book = YearBook(2026, home, paris)
        let work = north(home, 3_000.0)
        let stop = north(home, 300.0)
        func at(_ day: LocalDate, _ hour: Int, _ minute: Int, _ second: Int = 0) -> Int { day.atTime(hour, minute, paris).plusSeconds(second).toInstant().toEpochMilli() }
        func move(_ from: Int, _ to: Int, _ a: LatLon, _ b: LatLon, _ travel: Travel) -> Move { Move(from, to, [Mark(from, a), Mark(to, b)], travel) }
        let c = LineSign("T1", Int(Int32(bitPattern: 0xFF5B3FA0)))
        let first = LocalDate.of(2026, 3, 2)
        for i in 0..<14 {
            let day = first.plusDays(i)
            book.day(day, [
                // A few steps to the stop, then the tram a minute later: one trip, which sets off at eight.
                (move(at(day, 8, 0), at(day, 8, 5), home, stop, .Walk), nil),
                (move(at(day, 8, 6), at(day, 8, 16), stop, work, .Transit), c),
                (move(at(day, 17, 0), at(day, 17, 10), work, stop, .Transit), c),
                (move(at(day, 17, 11), at(day, 17, 16), stop, home, .Walk), nil),
            ])
            book.stay(Stay(at(day, 8, 16), at(day, 17, 0), work))
            if i < 13 { book.stay(Stay(at(day, 17, 16), at(day.plusDays(1), 8, 0), home)) }
        }
        // Three nights away, four hundred kilometers from home.
        let leaving = first.plusDays(14)
        let away = north(home, 400_000.0)
        book.stay(Stay(at(leaving.minusDays(1), 17, 16), at(leaving, 9, 0), home))
        book.day(leaving, [(move(at(leaving, 9, 0), at(leaving, 13, 0), home, away, .Drive), nil)])
        book.stay(Stay(at(leaving, 13, 0), at(leaving.plusDays(3), 10, 0), away))
        let back = leaving.plusDays(3)
        book.day(back, [(move(at(back, 10, 0), at(back, 14, 0), away, home, .Drive), nil)])
        // A night five hundred meters from home could be either: it is not told. Then the walk back, over midnight.
        let near = north(home, 800.0)
        book.stay(Stay(at(back, 14, 0), at(back, 22, 0), home))
        book.stay(Stay(at(back.plusDays(1), 1, 0), at(back.plusDays(1), 6, 0), north(home, 500.0)))
        let late = back.plusDays(2)
        book.day(late, [(move(at(late, 23, 50), at(late, 23, 59, 50), near, north(home, 200.0), .Walk), nil)])
        book.day(late.plusDays(1), [(move(at(late.plusDays(1), 0, 0, 5), at(late.plusDays(1), 0, 5), north(home, 200.0), home, .Walk), nil)])

        let y = book.close(dayOf)
        XCTAssertEqual(y.trips, 14 * 2 + 2 + 1)
        XCTAssertEqual([8, 9, 10, 17, 23].map { y.departures[$0] }, [14, 1, 1, 14, 1])
        XCTAssertEqual(y.earliest!.value, 8 * 60.0, accuracy: 0.0)
        // Home at five past midnight, on the day it then is.
        XCTAssertEqual(y.latest!.value, 5.0, accuracy: 0.0)
        XCTAssertEqual(y.latest!.day, late.plusDays(1))
        // Fifteen days in a row, the one of the trip away included.
        XCTAssertEqual(y.streak!.first, first)
        XCTAssertEqual(y.streak!.days, 15)
        // The trip of the year, by what went the farthest in it, drawn from the first place to the second.
        let usual = y.usual!
        XCTAssertEqual(usual.times, 28)
        XCTAssertEqual(usual.travel, .Transit)
        XCTAssertTrue(Geodesy.quick(usual.a, home) < 1 && Geodesy.quick(usual.b, work) < 1)
        XCTAssertEqual(usual.seconds, 28 * 16 * 60.0, accuracy: 1.0)
        XCTAssertTrue(Geodesy.quick(usual.shape.first!, home) < 1 && Geodesy.quick(usual.shape.last!, work) < 1)
        // Fourteen nights at home, three away in a row, and one that is not told.
        XCTAssertEqual(y.nights.values.filter { $0 }.count, 14)
        XCTAssertEqual(y.nightsAway, 3)
        XCTAssertFalse(y.nights.keys.contains(back.plusDays(1)))
        XCTAssertEqual(y.sojourn!.first, leaving.plusDays(1))
        XCTAssertEqual(y.sojourn!.nights, 3)
        XCTAssertEqual(y.elsewhere.count, 1)
        XCTAssertEqual(y.elsewhere.first?.nights, 3)
        XCTAssertTrue(Geodesy.quick(y.elsewhere[0].at, away) < 1)
        // Before the year is all told, what takes long is left out.
        XCTAssertNil(book.close(dayOf, whole: false).usual)
        XCTAssertTrue(book.close(dayOf, whole: false).nights.isEmpty)
        // Without a home of one's own, no night is told.
        let other = YearBook(2026, nil, paris)
        other.stay(Stay(at(first, 1, 0), at(first, 9, 0), home))
        XCTAssertTrue(other.close(dayOf).nights.isEmpty)
    }

    func testAFewDaysAreNotAYear() {
        let book = YearBook(2026, nil)
        XCTAssertFalse(book.close(dayOf).full)
        XCTAssertNil(book.close(dayOf).home)
        let day = LocalDate.of(2026, 12, 17)
        book.day(day, [(way(day, 8, home, 12_000.0, .Walk, 160), nil)])
        book.stay(Stay(at(day, 12), at(day, 20), home))
        let y = book.close(dayOf)
        XCTAssertFalse(y.full)
        // Without a home of one's own, it is where one was the most.
        XCTAssertEqual(y.home, home)
        XCTAssertEqual(y.walked!.day, day)
        XCTAssertNil(y.farthest)
    }

    func testTheMapOfAWayIsAllOfIt() {
        let line = [LatLon(46.1180, -0.4298), LatLon(46.5800, 0.3400), LatLon(47.3900, 0.6900), LatLon(48.8566, 2.3522), LatLon(50.6292, 3.0573)]
        let tiles = Mercator.along(line, 11, 1_500.0)
        // Wherever one is on it, and for a kilometer around.
        for i in 1..<line.count {
            for k in 0...400 {
                let p = Geodesy.between(line[i - 1], line[i], Double(k) / 400.0)
                for _ in stride(from: 0, to: 360, by: 45) {
                    let b = Geodesy.boundsAround(p, 1_000.0)
                    let seen = [p, LatLon(b.north, p.lon), LatLon(b.south, p.lon), LatLon(p.lat, b.east), LatLon(p.lat, b.west)]
                    XCTAssertTrue(seen.allSatisfy { tiles.contains(Mercator.tile($0, 11)) })
                }
            }
        }
        XCTAssertEqual(tiles.first, Mercator.tile(line[0], 11))
        XCTAssertTrue((45...90).contains(tiles.count), "\(tiles.count)")
    }

    /// Mapbox keeps 750 packs at most: the trip, the areas and the world share them.
    func testKeptAreasStayWithinWhatMapboxAllows() {
        // The zoom of the squares kept for where there is no network, and how many of them a trip and the areas keep.
        let SQUARES = 11
        let MOST_OF_TRIP = 120
        let MOST_OF_AREAS = 100
        // Three packs a square for a trip and for the areas, four a region and the world: under 750 with room left.
        let regions = 12
        XCTAssertTrue((MOST_OF_TRIP + MOST_OF_AREAS) * 3 + (regions + 2) * 4 < 750)
        // From the west of France to Lille, all of it.
        XCTAssertTrue(Mercator.along([LatLon(46.118, -0.43), LatLon(50.63, 3.06)], SQUARES, 1_500.0).count < MOST_OF_TRIP)
    }

    func testSquaresCoverAnArea() {
        let tile = Mercator.tile(home, 11)
        XCTAssertTrue(tile.bounds.contains(home))
        XCTAssertEqual(Mercator.tile(tile.bounds.center, 11), tile)
        let wide = Geodesy.distance(LatLon(home.lat, tile.bounds.west), LatLon(home.lat, tile.bounds.east))
        XCTAssertTrue(abs(wide - 13_590) < 200, "\(wide)")
        let area = Bounds(46.02, -0.56, 46.22, -0.31)
        let over = Mercator.over(area, 11)
        XCTAssertEqual(Set(over).count, over.count)
        let whole = Bounds.of(over.flatMap { t in [LatLon(t.bounds.south, t.bounds.west), LatLon(t.bounds.north, t.bounds.east)] })!
        XCTAssertTrue(whole.south <= area.south && whole.north >= area.north && whole.west <= area.west && whole.east >= area.east)
        XCTAssertEqual(Mercator.over(area, 0), [Tile(0, 0, 0)])
    }
}
