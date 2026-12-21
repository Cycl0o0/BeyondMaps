import XCTest
@testable import Engine

/// The position put into words for the people it is shared with, and how often it is sent.
final class FollowTests: XCTestCase {
    private let start = LatLon(46.1212, -0.4200)
    private let home = SavedPlace(id: "h", name: "Maison", position: LatLon(46.1172, -0.4209), kind: .Address, role: .Home)

    /// A phone whose clock is told, one position after the other.
    @MainActor
    private final class Phone {
        final class Told: @unchecked Sendable {
            var now = 1_797_500_000_000
            var asked: [LatLon] = []
        }

        let told: Told
        let presence: Presence
        private let up: Int

        init(_ places: [SavedPlace] = [], read: Bool = true) {
            let told = Told()
            let up = told.now
            self.told = told
            self.up = up
            presence = Presence(Memory(), MutableStateFlow(places), { read }, { at in
                told.asked.append(at)
                return Place(name: "Rue", position: at, kind: .Address, service: nil, address: Address(line: "\(told.asked.count) Rue Neuve", postcode: "96100", city: "Sainte-Lune"))
            }, clock: { told.now }, uptime: { told.now - up })
        }

        /// Comes to `p`, `after` milliseconds later; the address it asks for has the time to come.
        @discardableResult
        func at(_ p: LatLon, _ after: Int, accuracy: Double = 5.0, speed: Double? = nil) async -> Phone {
            told.now += after
            presence.take(Fix(position: p, accuracyM: accuracy, speed: speed, course: nil, altitudeM: 8.0, altitudeAccuracyM: nil, provider: "fused", elapsedMs: told.now - up))
            try? await Task.sleep(nanoseconds: 15_000_000)
            return self
        }

        /// Waits, two seconds at most, for what is asked aside.
        func until(_ done: (Phone) -> Bool) async {
            var waited = 0
            while !done(self) && waited < 100 {
                try? await Task.sleep(nanoseconds: 20_000_000)
                waited += 1
            }
        }

        var here: Here { presence.here.value! }
    }

    private func north(_ p: LatLon, _ meters: Double) -> LatLon { LatLon(p.lat + meters / 111_195, p.lon) }

    @MainActor
    func testStayingAndLeaving() async {
        let phone = await Phone().at(start, 0)
        XCTAssertNil(phone.here.still, "just arrived")
        for i in 0..<4 { await phone.at(north(start, 10.0 * Double(i % 2)), 60_000) }
        XCTAssertEqual(phone.here.still, 1_797_500_000_000, "since they came")
        // A rough position at rest confirms the good one, and does not replace it.
        await phone.at(north(start, 40.0), 60_000, accuracy: 80.0)
        XCTAssertEqual(phone.here.fix.accuracyM, 5.0)
        XCTAssertNotNil(phone.here.still)
        await phone.at(north(start, 150.0), 20_000, speed: 1.4)
        XCTAssertNil(phone.here.still, "on the way")
        XCTAssertEqual(phone.here.speed, 1.4)
    }

    @MainActor
    func testOwnPlacesHaveTheirName() async {
        let phone = await Phone([home]).at(north(home.position, 30.0), 0)
        await phone.until { $0.here.address != nil }
        XCTAssertEqual(phone.here.title, "Maison")
        XCTAssertEqual(phone.here.under, "1 Rue Neuve")
        await phone.at(north(home.position, 200.0), 30_000, speed: 1.3)
        await phone.until { $0.here.title == "2 Rue Neuve" }
        XCTAssertEqual(phone.here.title, "2 Rue Neuve")
        XCTAssertEqual(phone.here.under, "96100 Sainte-Lune")
    }

    @MainActor
    func testAddressesAreAskedSparingly() async {
        let silent = await Phone(read: false).at(start, 0)
        XCTAssertTrue(silent.told.asked.isEmpty)
        let phone = await Phone().at(start, 0)
        for i in 0..<20 { await phone.at(north(start, Double(i % 3)), 10_000) }
        XCTAssertEqual(phone.told.asked.count, 1, "at rest, once")
        // A kilometer at 50 km/h.
        for i in 0..<24 { await phone.at(north(start, 42.0 * Double(i + 1)), 3_000, speed: 14.0) }
        XCTAssertTrue((3...7).contains(phone.told.asked.count), "\(phone.told.asked.count) asked on the road")
        let lost = await Phone().at(start, 0, accuracy: 900.0)
        XCTAssertTrue(lost.told.asked.isEmpty, "too vague for a street")
    }

    func testSendsSeldomWhenNobodyLooks() {
        XCTAssertLessThan(pause(watched: true, moving: true), pause(watched: false, moving: true))
        XCTAssertLessThan(pause(watched: false, moving: false), 120_000, "the page shows two minutes as live")
        XCTAssertGreaterThan(pause(watched: false, moving: false, own: true), 200_000, "one's own page runs all day")
        XCTAssertEqual(pause(watched: true, moving: true), pause(watched: true, moving: true, own: true))
    }
}
