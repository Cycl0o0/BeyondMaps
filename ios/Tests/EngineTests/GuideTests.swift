import XCTest
@testable import Engine

final class GuideTests: XCTestCase {
    private struct Words: GuideWords {
        func inDistance(_ meters: Double, _ instruction: String) -> String { "In \(meters.toInt()): \(instruction)" }
        func getOffSoon(_ stop: String) -> String { "Get off at \(stop)" }
        let arrived = "Arrived"
    }

    /// North 1 km, then east 1 km.
    private func corner(_ mode: TravelMode = .Drive) -> Route {
        let start = LatLon(46.10, -0.45)
        let turn = Geodesy.destination(start, 0.0, 1_000.0)
        let end = Geodesy.destination(turn, 90.0, 1_000.0)
        return Route(
            mode: mode, router: .Valhalla, distanceM: 2_000.0, durationS: 200.0, summary: "", geometry: [start, turn, end],
            steps: [
                Step(instruction: "Go north", maneuver: Maneuver(type: "depart"), distanceM: 1_000.0, durationS: 100.0, at: start),
                Step(instruction: "Turn right", maneuver: Maneuver(type: "turn", modifier: "right"), distanceM: 1_000.0, durationS: 100.0, at: turn),
                Step(instruction: "Arrive", maneuver: Maneuver(type: "arrive"), distanceM: 0.0, durationS: 0.0, at: end),
            ]
        )
    }

    func testGuidance() {
        let route = corner()
        let guide = Guide(route, Words())
        XCTAssertEqual(guide.totalM, 2_000.0, accuracy: 5.0)
        let (start, turn) = (route.geometry[0], route.geometry[1])
        var said = [String]()
        // A closure, as Foundation's own Progress makes the name ambiguous here.
        let go = { (p: LatLon) in
            let (progress, events) = guide.update(p, 5.0)
            for event in events {
                if case let .Say(text) = event { said.append(text) } else { said.append("\(event)") }
            }
            return progress
        }
        let first = go(Geodesy.destination(start, 0.0, 10.0))
        XCTAssertEqual(first.step, 0)
        XCTAssertEqual(first.toNextM, 990.0, accuracy: 5.0)
        XCTAssertEqual((first.bearing + 180).truncatingRemainder(dividingBy: 360) - 180, 0.0, accuracy: 0.5)
        _ = go(Geodesy.destination(start, 0.0, 720.0))
        let near = go(Geodesy.destination(start, 0.0, 970.0))
        XCTAssertEqual(near.remainingM, 1_030.0, accuracy: 6.0)
        XCTAssertEqual(near.remainingS, 103.0, accuracy: 1.0)
        let after = go(Geodesy.destination(turn, 90.0, 100.0))
        XCTAssertEqual(after.step, 1)
        XCTAssertEqual(after.bearing, 90.0, accuracy: 0.5)
        // Away from the road: three positions in a row, then back.
        for _ in 0..<2 { XCTAssertFalse(go(Geodesy.destination(turn, 45.0, 400.0)).offRoute) }
        XCTAssertTrue(go(Geodesy.destination(turn, 45.0, 400.0)).offRoute)
        XCTAssertFalse(go(Geodesy.destination(turn, 90.0, 500.0)).offRoute)
        _ = go(Geodesy.destination(turn, 90.0, 985.0))
        XCTAssertEqual(said, ["Go north", "In 300: Turn right", "Turn right", "OffRoute", "Arrive", "Arrived", "Arrived"])
    }
}
