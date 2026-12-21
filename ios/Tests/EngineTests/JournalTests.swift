import XCTest
@testable import Engine

/// A recorded day read back as places and trips.
final class JournalTests: XCTestCase {
    private let zone = ZoneId.of("Europe/Paris")!
    private let home = LatLon(46.1180, -0.4298)

    /// Makes the marks a phone would record, with the trembling of real ones.
    private final class Walker {
        let random: Random
        var at: LatLon
        var now: Int
        var marks = [Mark]()

        init(_ start: ZonedDateTime, _ at: LatLon, seed: Int = 7) {
            random = Random(seed)
            self.at = at
            now = start.toInstant().toEpochMilli()
        }

        func mark(_ accuracy: Double = 8.0, speed: Double? = nil) {
            let bearing = random.nextDouble() * 360
            let p = Geodesy.destination(at, bearing, abs(random.nextGaussian()) * accuracy / 2)
            marks.append(Mark(now, p, accuracyM: accuracy, altitudeM: 12, speed: speed))
        }

        @discardableResult
        func stay(_ minutes: Int, every: Int = 10, accuracy: Double = 18.0) -> Walker {
            for _ in 0..<minutes / every {
                mark(accuracy)
                now += every * 60_000
            }
            return self
        }

        @discardableResult
        func go(_ bearing: Double, _ meters: Double, _ speed: Double, _ every: Int = 10) -> Walker {
            var left = meters
            while left > 0 {
                let step = min(left, speed * Double(every))
                at = Geodesy.destination(at, bearing, step)
                now += (step / speed * 1000).toLong()
                mark(speed: speed)
                left -= step
            }
            return self
        }

        @discardableResult
        func tram(_ bearing: Double, _ stops: Int) -> Walker {
            for _ in 0..<stops {
                go(bearing, 80.0, 6.0, 5); go(bearing, 320.0, 13.0, 5); go(bearing, 80.0, 6.0, 5)
                for _ in 0..<4 { now += 6_000; mark(speed: 0.0) }
            }
            return self
        }
    }

    private func day(_ h: Int, _ m: Int = 0) -> ZonedDateTime { LocalDate.of(2026, 12, 16).atTime(h, m, zone) }

    private func told(_ l: [Stretch]) -> String {
        l.map { s in
            let t = { (x: Int) -> String in
                let time = Instant.ofEpochMilli(x).atZone(self.zone).toLocalTime()
                return time.second == 0 ? String(format: "%02d:%02d", time.hour, time.minute) : String(format: "%02d:%02d:%02d", time.hour, time.minute, time.second)
            }
            if let s = s as? Stay { return "\(t(s.from))-\(t(s.to)) stay" }
            let m = s as! Move
            return "\(t(m.from))-\(t(m.to)) \(m.travel) \(m.meters.toInt()) m, \(String(format: "%.1f", m.speed)) m/s, top \(String(format: "%.1f", m.topSpeed))"
        }.joined(separator: "\n")
    }

    func testADayOut() {
        let w = Walker(day(0).plusHours(-3), home)
        w.stay(11 * 60 + 10).go(80.0, 450.0, 1.3)
        for _ in 0..<6 { w.now += 30_000; w.mark(speed: 0.0) } // at the stop
        w.tram(95.0, 9).go(10.0, 300.0, 1.35)
        let work = w.at
        w.stay(200)
        w.go(200.0, 260.0, 1.2).stay(50).go(20.0, 260.0, 1.2)
        w.at = work
        let back = Geodesy.quick(work, home)
        w.stay(240).go(Geodesy.bearing(work, home), back, 4.6, 8)
        w.stay(300)
        let all = Journal.read(w.marks)
        print(told(all))
        XCTAssertEqual(all.map { $0 is Stay ? "stay" : ($0 as! Move).travel.rawValue }, ["stay", "Walk", "Drive", "Walk", "stay", "Walk", "stay", "Walk", "stay", "Cycle", "stay"])
        XCTAssertTrue(Geodesy.quick((all.first as! Stay).at, home) < 15 && Geodesy.quick((all.last as! Stay).at, home) < 15, "home again")
        XCTAssertTrue(Geodesy.quick((all[4] as! Stay).at, (all[8] as! Stay).at) < 30, "work twice")
        let tram = all[2] as! Move
        XCTAssertEqual(tram.meters, 9 * 480.0, accuracy: 9 * 480 * 0.12)
        XCTAssertTrue((11.0...15.0).contains(tram.topSpeed), "top \(tram.topSpeed)")
        for (a, b) in all.zipWithNext() { XCTAssertTrue((0...11 * 60_000).contains(b.from - a.to), "no hole, no overlap: \(told([a, b]))") }

        // The day itself: the night before is cut at midnight.
        let date = LocalDate.of(2026, 12, 16)
        let today = Journal.on(date, zone, all)
        XCTAssertEqual(today.first!.from, day(0).toInstant().toEpochMilli())
        XCTAssertEqual(Journal.on(date.minusDays(1), zone, all).count, 1)
        let totals = Totals.of(today)
        XCTAssertEqual(totals.places, 3)
        XCTAssertEqual(totals.meters[.Cycle]!, back, accuracy: back * 0.06)
        XCTAssertEqual(Set(totals.meters.keys), [.Walk, .Drive, .Cycle])

        // Where was I at three?
        XCTAssertTrue(Geodesy.quick(Journal.at(day(15).toInstant().toEpochMilli(), today)!, work) < 40)
        let middle = (tram.from + tram.to) / 2
        XCTAssertTrue(Geodesy.quick(Journal.at(middle, today)!, work) > 1_000)
    }

    func testWrongPositionsAndHoles() {
        let w = Walker(day(8), home)
        w.stay(60)
        // Another app's guess, across town for one mark.
        w.marks.append(Mark(w.now - 5 * 60_000, Geodesy.destination(home, 40.0, 5_000.0), accuracyM: 30))
        w.stay(60)
        let one = Journal.read(w.marks)
        XCTAssertEqual(one.count, 1, told(one))

        // The phone was off, and came back elsewhere.
        w.at = Geodesy.destination(home, 90.0, 9_000.0)
        w.now += 2 * 3_600_000
        w.stay(60)
        let two = Journal.read(w.marks)
        XCTAssertEqual(two.map { $0 is Stay ? "stay" : ($0 as! Move).travel.rawValue }, ["stay", "Unknown", "stay"], told(two))
        XCTAssertEqual((two[1] as! Move).meters, 9_000.0, accuracy: 60.0)
    }

    func testVaguePositionsCountWhenThereIsNothingBetter() {
        // An hour in a station, without satellites.
        let w = Walker(day(8), home)
        w.stay(60, every: 2, accuracy: 200.0)
        XCTAssertEqual(Journal.read(w.marks).count, 1, told(Journal.read(w.marks)))
        // Next to good ones they are left out.
        let g = Walker(day(8), home)
        g.stay(60, every: 2, accuracy: 10.0)
        let far = Mark(day(8, 31).toInstant().toEpochMilli(), Geodesy.destination(home, 90.0, 900.0), accuracyM: 400)
        XCTAssertEqual(Journal.clean(g.marks + [far]).count, g.marks.count)
    }

    func testPacingAboutIsNotATrip() {
        let w = Walker(day(8), home)
        w.stay(60).go(0.0, 60.0, 1.2).go(180.0, 60.0, 1.2).stay(60).go(90.0, 130.0, 1.3).go(270.0, 130.0, 1.3).stay(60)
        let all = Journal.read(w.marks)
        XCTAssertEqual(all.count, 1, told(all))
    }

    func testATramHaltsWhereItStops() throws {
        let w = Walker(day(8), home)
        var stops = [LatLon]()
        for _ in 0..<6 { w.tram(95.0, 1); stops.append(w.at) }
        let rides = Journal.read(w.marks)
        XCTAssertEqual(rides.count, 1)
        let ride = try XCTUnwrap(rides.first as? Move)
        XCTAssertTrue(Journal.halts(ride.line, Array(stops.dropLast(1))) > 0.9)
        XCTAssertTrue(Journal.along(ride.shape, [home] + stops) > 0.9)
        // A car on the same street goes by most of them.
        let car = Walker(day(8), home).go(95.0, 1_300.0, 11.0, 5)
        for _ in 0..<4 { car.now += 6_000; car.mark(speed: 0.0) }
        car.go(95.0, 1_500.0, 11.0, 5)
        let drives = Journal.read(car.marks)
        XCTAssertEqual(drives.count, 1)
        let drive = try XCTUnwrap(drives.first as? Move)
        XCTAssertTrue(Journal.halts(drive.line, Array(stops.dropLast(1))) < 0.5, "\(Journal.halts(drive.line, Array(stops.dropLast(1))))")
        XCTAssertTrue(Journal.along([home, Geodesy.destination(home, 10.0, 2_000.0)], stops) < 0.2)
    }

    func testARideStillUnderWay() {
        let w = Walker(day(8), home)
        w.stay(30).tram(95.0, 3).go(95.0, 130.0, 8.0, 5)
        let all = Journal.read(w.marks)
        XCTAssertEqual(all.map { $0 is Stay ? "stay" : ($0 as! Move).travel.rawValue }, ["stay", "Drive"], told(all))
    }

    func testAFlightAndARun() {
        let w = Walker(day(6), home)
        w.stay(30).go(45.0, 500_000.0, 230.0, 60).stay(40)
        XCTAssertEqual(Journal.read(w.marks).compactMap { $0 as? Move }.map(\.travel), [.Plane])
        let r = Walker(day(6), home)
        r.stay(30).go(45.0, 4_000.0, 3.0).go(225.0, 4_000.0, 3.0).stay(40)
        XCTAssertEqual(Journal.read(r.marks).compactMap { $0 as? Move }.map(\.travel), [.Run])
    }

    func testAYearIsReadInNoTime() {
        let w = Walker(day(0), home)
        for _ in 0..<365 { w.stay(480).go(80.0, 600.0, 1.3).tram(95.0, 10).stay(480).tram(275.0, 10).go(260.0, 600.0, 1.3); w.at = home; w.stay(300) }
        let before = elapsedMillis()
        let all = Journal.read(w.marks)
        let ms = elapsedMillis() - before
        print("\(w.marks.count) marks, \(all.count) stretches in \(ms) ms")
        XCTAssertTrue(ms < 3_000, "\(ms) ms")
    }

    func testNothingComesFromNothing() {
        XCTAssertTrue(Journal.read([]).isEmpty)
        XCTAssertTrue(Journal.read([Mark(0, home)]).isEmpty)
        XCTAssertEqual(Totals.of([]).places, 0)
    }
}

/// Numbers that look drawn by chance and are the same for the same seed: 48 bits, and normal ones by the polar method.
private final class Random {
    private static let MULTIPLIER: UInt64 = 0x5DEECE66D
    private static let MASK: UInt64 = (1 << 48) - 1
    private var seed: UInt64
    private var nextNextGaussian = 0.0
    private var haveNextNextGaussian = false

    init(_ seed: Int) { self.seed = (UInt64(bitPattern: Int64(seed)) ^ Random.MULTIPLIER) & Random.MASK }

    private func next(_ bits: Int) -> Int {
        seed = (seed &* Random.MULTIPLIER &+ 0xB) & Random.MASK
        return Int(Int32(truncatingIfNeeded: seed >> UInt64(48 - bits)))
    }

    func nextDouble() -> Double { Double((next(26) << 27) + next(27)) * 0x1.0p-53 }

    func nextGaussian() -> Double {
        if haveNextNextGaussian {
            haveNextNextGaussian = false
            return nextNextGaussian
        }
        var v1: Double
        var v2: Double
        var s: Double
        repeat {
            v1 = 2 * nextDouble() - 1
            v2 = 2 * nextDouble() - 1
            s = v1 * v1 + v2 * v2
        } while s >= 1 || s == 0
        let multiplier = (-2 * log(s) / s).squareRoot()
        nextNextGaussian = v2 * multiplier
        haveNextNextGaussian = true
        return v1 * multiplier
    }
}
