import XCTest
@testable import Engine

/// What is kept of the positions comes back as it went in, and goes when it is erased.
final class HistoryTests: XCTestCase {
    private var folder: URL!

    override func setUpWithError() throws {
        folder = FileManager.default.temporaryDirectory.appendingPathComponent("history-\(UUID().uuidString)")
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
    }

    override func tearDownWithError() throws {
        try? FileManager.default.removeItem(at: folder)
    }

    func testPositionsComeBack() async throws {
        let history = History(folder)
        try await history.add([Mark(1_000, LatLon(46.1180001, -0.4300004), accuracyM: 12.34, altitudeM: 41.0), Mark(2_000, LatLon(46.2, -0.5), speed: 1.25)])
        let marks = await history.marks(0, 10_000)
        XCTAssertEqual(marks.map(\.time), [1_000, 2_000])
        XCTAssertEqual(marks[0].at.lat, 46.1180001, accuracy: 1e-9)
        XCTAssertEqual(marks[0].at.lon, -0.4300004, accuracy: 1e-9)
        XCTAssertEqual(marks[0].accuracyM, 12.3)
        XCTAssertEqual(marks[0].altitudeM, 41.0)
        XCTAssertNil(marks[0].speed)
        XCTAssertEqual(marks[1].speed, 1.3)
        let extent = await history.extent()
        XCTAssertEqual(extent?.first, 1_000)
        XCTAssertEqual(extent?.last, 2_000)
        XCTAssertEqual(extent?.count, 2)
        XCTAssertEqual(history.changes.value, 1)

        try await history.erase(0, 1_500)
        let left = await history.marks(0, 10_000)
        XCTAssertEqual(left.map(\.time), [2_000])
        try await history.eraseAll()
        let none = await history.extent()
        XCTAssertNil(none)
    }

    func testWhatIsSaidReplacesWhatWasSaid() async throws {
        let history = History(folder)
        let at = LatLon(46.118, -0.43)
        try await history.remark([Remark(1_000, 5_000, at: at, name: "Gare", kind: .Place)], own: true)
        try await history.remark([Remark(1_000, 5_000, at: at, name: "Marché", kind: .Place)], own: true)
        try await history.remark([Remark(6_000, 9_000, travel: .Transit, line: LineSign("T1", Int(Int32(bitPattern: 0xFF5B3FA0))))], own: true)
        let said = await history.remarks(0, 10_000)
        XCTAssertEqual(said.map(\.name), ["Marché", nil])
        XCTAssertEqual(said[1].line, LineSign("T1", Int(Int32(bitPattern: 0xFF5B3FA0))))
        XCTAssertEqual(said[1].travel, .Transit)
        let called = await history.called(LatLon(46.1182, -0.4301))
        XCTAssertEqual(called?.name, "Marché")
        XCTAssertEqual(history.said, 3)

        await history.learn(Known(at, "Gare", "1 rue de la Gare", .Place))
        let known = await history.known(LatLon(46.1181, -0.43))
        XCTAssertEqual(known?.name, "Gare")
        XCTAssertEqual(known?.where, "1 rue de la Gare")
        let far = await history.known(LatLon(46.12, -0.43))
        XCTAssertNil(far)
    }
}
