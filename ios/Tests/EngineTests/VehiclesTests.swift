import XCTest
@testable import Engine

/// The vehicles of public transport, from bits of runs made up in the format of Transitous, around the centre of Sainte-Lune (testdata/README.md).
final class VehiclesTests: XCTestCase {
    private let area = Bounds(46.112, -0.438, 46.132, -0.422)
    private lazy var segments = Transitous.moving(Testdata.answer("transit_vehicles"), area)

    func testTheRunsThatPassHereAreRead() {
        // Two coaches from far away go by it without stopping: left out.
        XCTAssertEqual(segments.count, 49)
        XCTAssertTrue(segments.allSatisfy { $0.path.count >= 2 && $0.arrival >= $0.departure && !$0.tripId.isEmpty })
        XCTAssertTrue(segments.contains { $0.mode == "TRAM" && $0.color != nil })
        XCTAssertTrue(!segments.contains { $0.mode == "COACH" })
    }

    func testEachVehicleIsOnceAndOnItsWay() throws {
        let runs = segments.groupBy { $0.tripId }
        let t = segments.map { $0.departure }.sorted()[segments.count / 2]
        let now = Vehicles.at(segments, t)
        XCTAssertEqual(now.map { $0.segment.tripId }.distinct().count, now.count)
        XCTAssertTrue(now.count >= 1 && now.count <= runs.count)
        for v in now {
            let path = v.segment.path
            let off = try XCTUnwrap((1..<path.count).map { Geodesy.project(v.at, path[$0 - 1], path[$0]).1 }.min())
            XCTAssertTrue(off < 5, "\(off)")
            XCTAssertTrue((0.0...360.0).contains(v.bearing))
        }
    }

    private func stop(_ name: String, _ at: LatLon, _ time: Instant) -> StopVisit { StopVisit(name: name, position: at, stopId: nil, time: time, scheduled: time) }

    private func single(_ vehicles: [Vehicle]) -> Vehicle? { vehicles.count == 1 ? vehicles[0] : nil }

    func testBetweenTwoStopsAsFarAsItsTimeAndWaitingAtThem() throws {
        let a = LatLon(46.118, -0.43)
        let b = Geodesy.destination(a, 0.0, 1_000.0)
        let c = Geodesy.destination(b, 90.0, 500.0)
        let t0 = Instant.parse("2026-12-18T10:00:00Z")!
        let first = Moving(tripId: "run", line: "T1", mode: "TRAM", color: nil, textColor: nil, from: stop("A", a, t0), to: stop("B", b, t0.plusSeconds(100)), departure: t0, arrival: t0.plusSeconds(100), realtime: true, path: [a, b])
        let second = first.copy {
            $0.from = stop("B", b, t0.plusSeconds(130))
            $0.to = stop("C", c, t0.plusSeconds(180))
            $0.departure = t0.plusSeconds(130)
            $0.arrival = t0.plusSeconds(180)
            $0.path = [b, c]
        }
        let run = [second, first]
        // Halfway in time, halfway along, facing north.
        let half = try XCTUnwrap(single(Vehicles.at(run, t0.plusSeconds(50))))
        XCTAssertEqual(Geodesy.distance(a, half.at), 500.0, accuracy: 5.0)
        XCTAssertEqual(min(half.bearing, 360 - half.bearing), 0.0, accuracy: 1.0)
        // Waiting at B for the next bit.
        let waiting = try XCTUnwrap(single(Vehicles.at(run, t0.plusSeconds(115))))
        XCTAssertTrue(waiting.stopped && Geodesy.distance(b, waiting.at) < 1)
        XCTAssertEqual(try XCTUnwrap(single(Vehicles.at(run, t0.plusSeconds(150)))).bearing, 90.0, accuracy: 1.0)
        // Shortly before it leaves it is at its first stop; long before, and after, nowhere.
        let early = try XCTUnwrap(single(Vehicles.at(run, t0.minusSeconds(60))))
        XCTAssertTrue(Geodesy.distance(a, early.at) < 1)
        XCTAssertNil(single(Vehicles.at(run, t0.minusSeconds(600))))
        XCTAssertNil(single(Vehicles.at(run, t0.plusSeconds(400))))
    }
}
