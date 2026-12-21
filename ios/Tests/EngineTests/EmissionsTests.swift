import XCTest
@testable import Engine

final class EmissionsTests: XCTestCase {
    private let now = Instant.parse("2026-12-18T08:00:00Z")!

    /// A straight way north of `km`, so that its length is known.
    private func line(_ km: Double, _ points: Int = 11) -> [LatLon] { (0..<points).map { LatLon(46.0 + km / 111.195 * Double($0) / Double(points - 1), -0.5) } }

    private func route(_ mode: TravelMode, _ km: Double, _ minutes: Double, limits: [Span<Double>] = [], legs: [Leg] = []) -> Route {
        Route(mode: mode, router: .Valhalla, distanceM: km * 1000, durationS: minutes * 60, summary: "", geometry: line(km), steps: [], legs: legs, arrival: legs.last?.arrival, limits: limits)
    }

    private func leg(_ mode: String, _ km: Double, _ from: Instant, _ minutes: Int) -> Leg {
        let stop = StopVisit(name: "A", position: LatLon(46.0, -0.5), stopId: nil, time: nil, scheduled: nil)
        return Leg(
            mode: mode, line: "1", headsign: nil, agency: nil, from: stop, to: stop, departure: from, arrival: from.plusSeconds(minutes * 60), scheduledDeparture: nil, realtime: false, cancelled: false,
            stops: [], distanceM: km * 1000, color: nil, textColor: nil, geometry: line(km), tripId: nil
        )
    }

    func testACarAndItsDriver() {
        XCTAssertEqual(Emissions.of(route(.Drive, 100.0, 60.0), .Combustion)!, 17_689.4, accuracy: 0.5)
        XCTAssertEqual(Emissions.of(route(.Drive, 100.0, 60.0), .Electric)!, 1_934.3, accuracy: 0.5)
        XCTAssertEqual(Emissions.of(route(.Cycle, 12.0, 40.0), .Combustion), 0.0)
    }

    /// Per traveller, leg by leg: walking is free, a tram is not a bus, and a ferry has no figure.
    func testPublicTransportLegByLeg() {
        let trip = route(.Transit, 7.0, 30.0, legs: [leg("WALK", 0.5, now, 6), leg("TRAM", 5.0, now.plusSeconds(400), 15), leg("BUS", 1.5, now.plusSeconds(1400), 6)])
        XCTAssertEqual(Emissions.of(trip, .Combustion)!, 5 * 3.8 + 1.5 * 113.5, accuracy: 0.01)
        XCTAssertNil(Emissions.of(route(.Transit, 3.0, 20.0, legs: [leg("FERRY", 3.0, now, 20)]), .Combustion))
        XCTAssertEqual(Emissions.of(route(.Transit, 500.0, 130.0, legs: [leg("HIGHSPEED_RAIL", 500.0, now, 130)]), .Combustion)!, 2.3 * 500, accuracy: 0.01)
    }

    /// 110 rather than 130 where it is allowed: the time it costs there, and a fifth of the grams.
    func testSlowerOnMotorways() {
        let drive = route(.Drive, 40.0, 30.0, limits: [Span(0, 5, 130.0), Span(5, 10, 90.0)])
        let s = Emissions.slower(drive, .Combustion)!
        XCTAssertEqual(s.meters, 20_000.0, accuracy: 30.0)
        XCTAssertEqual(s.seconds, 20_000 / (110 / 3.6) - 20_000 / (130 / 3.6), accuracy: 0.5)
        XCTAssertEqual(s.grams, 20 * 176.894 * 0.2, accuracy: 1.0)
        XCTAssertNil(Emissions.slower(route(.Drive, 40.0, 30.0, limits: [Span(0, 1, 130.0)]), .Combustion))
    }

    func testTheGreenerWayMustBeReasonable() {
        let short = route(.Drive, 3.0, 8.0)
        let bike = route(.Cycle, 3.0, 11.0)
        let walk = route(.Walk, 2.8, 36.0)
        XCTAssertEqual(Emissions.greener(short, [walk, bike], .Combustion, nil)?.0.mode, .Cycle)
        // Ten kilometres: 35 minutes by bike is too long next to 15 by car, a tram that arrives 25 minutes from now is not.
        let far = route(.Drive, 10.0, 15.0)
        let tram = route(.Transit, 10.0, 18.0, legs: [leg("TRAM", 10.0, now.plusSeconds(420), 18)])
        XCTAssertEqual(Emissions.greener(far, [route(.Cycle, 10.0, 35.0), tram], .Combustion, now)?.0.mode, .Transit)
        // With an electric car, a bus saves too little.
        let bus = route(.Transit, 10.0, 18.0, legs: [leg("BUS", 10.0, now.plusSeconds(420), 18)])
        XCTAssertNil(Emissions.greener(far, [bus], .Electric, now))
    }

    func testTheMessageOfADrive() {
        XCTAssertEqual(Emissions.hint(route(.Drive, 3.0, 8.0), nil, .Combustion, nil), .Short)
        XCTAssertEqual(Emissions.hint(route(.Drive, 60.0, 35.0, limits: [Span(0, 10, 130.0)]), nil, .Combustion, nil), .Slower)
        let drive = route(.Drive, 12.0, 20.0)
        XCTAssertEqual(Emissions.hint(drive, route(.Transit, 12.0, 28.0, legs: [leg("TRAM", 12.0, now, 28)]), .Combustion, nil), .Transit)
        XCTAssertEqual(Emissions.hint(drive, route(.Transit, 12.0, 75.0, legs: [leg("BUS", 12.0, now, 75)]), .Combustion, nil), .Share)
    }

    func testStretchesOfEqualValue() {
        XCTAssertEqual(spans([1, 1, 2, 2, 2, 1]), [Span(0, 2, 1), Span(2, 5, 2), Span(5, 6, 1)])
        XCTAssertEqual(spans([Int]()), [])
        XCTAssertEqual(spans(["a"]), [Span(0, 1, "a")])
    }
}
