import XCTest
@testable import Engine

/// The plan inside the station of Sainte-Lune, a made-up one, as Overpass would answer with it (testdata/README.md).
final class IndoorTests: XCTestCase {
    private let plan = Indoor.parse(Testdata.answer("overpass_indoor"))

    func testTheFloorsAreReadAsTheyAreWritten() {
        XCTAssertEqual(Indoor.levels("0;1"), ["0", "1"])
        XCTAssertEqual(Indoor.levels("-1;0;2"), ["-1", "0", "2"])
        XCTAssertEqual(Indoor.levels("0-2"), ["0", "1", "2"])
        XCTAssertEqual(Indoor.levels("0.0"), ["0"])
        XCTAssertEqual(Indoor.levels("1.5"), ["1.5"])
        XCTAssertEqual(Indoor.sorted(["2", "Mezzanine", "-1", "0", "1", "0"]), ["-1", "0", "1", "2", "Mezzanine"])
    }

    func testTheStationHasItsRoomsCorridorsAndDoorsOnEachFloor() {
        XCTAssertEqual(plan.levels, ["-1", "0", "1", "2"])
        let rooms = plan.shapes.filter { $0.kind == .Room }
        XCTAssertTrue(rooms.count >= 70, "\(rooms.count)")
        XCTAssertTrue(plan.shapes.filter { $0.kind == .Corridor }.count >= 20)
        XCTAssertTrue(plan.shapes.filter { $0.kind == .Door }.count >= 30)
        XCTAssertTrue(plan.shapes.contains { $0.name == "Hall Nord" })
        // A room is a closed outline; a door, a point.
        XCTAssertTrue(rooms.allSatisfy { r in r.rings.allSatisfy { $0.count >= 4 && $0.first == $0.last } })
        XCTAssertTrue(plan.shapes.filter { $0.kind == .Door }.allSatisfy { $0.rings.count == 1 && $0.rings[0].count == 1 })
        // Each floor has something of its own.
        for level in ["-1", "0"] { XCTAssertTrue(plan.shapes.filter { $0.levels.contains(level) }.count > 20, level) }
    }
}
