import XCTest
@testable import Engine

final class StoreTests: XCTestCase {
    private let start = LatLon(46.1180, -0.4298)
    private var dir: URL!

    override func setUp() {
        dir = FileManager.default.temporaryDirectory.appendingPathComponent("beyondmaps-tests-\(UUID().uuidString)")
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
    }

    override func tearDown() { try? FileManager.default.removeItem(at: dir) }

    func testPlacesChangedApartAreMerged() {
        let day = 24 * 3_600_000
        let now = 1_797_500_000_000
        func p(_ id: String, _ name: String, _ at: Int, _ role: Role = .Favorite, deleted: Bool = false) -> SavedPlace {
            SavedPlace(id: id, name: name, position: start, kind: .Place, role: role, where: nil, created: 1_797_000_000, updatedAt: at, deleted: deleted)
        }
        let phone = [p("a", "Café", now - 5), p("b", "Old name", now - 9), p("h1", "Home", now - 50, .Home), p("gone", "Gone", now - 100 * day, deleted: true)]
        let web = [p("a", "Café", now - 8), p("b", "New name", now - 2), p("c", "Museum", now - 1), p("h2", "Home 2", now - 10, .Home), p("a2", "Removed there", now - 3, deleted: true)]
        let merged = SavedPlaces.merge(phone, web, now: now).associateBy(\.id)
        XCTAssertEqual(merged["b"]?.name, "New name")
        XCTAssertEqual(Set(merged.values.filter { !$0.deleted }.map(\.id)), ["a", "b", "c", "h2"])
        XCTAssertEqual(merged["h1"]?.deleted, true, "one home only")
        XCTAssertNil(merged["gone"], "forgotten after a season")
        XCTAssertEqual(Set(merged.values), Set(SavedPlaces.merge(web, phone, now: now)), "the same either way round")
    }

    func testPlacesAreKeptInAFile() throws {
        let saved = SavedPlaces(dir)
        XCTAssertEqual(saved.items.value, [])
        saved.save(SavedPlace(id: "h", name: "Home", position: start, role: .Home, where: "1 Place des Éclipses"))
        saved.save(SavedPlace(id: "c", name: "Café \"du\" Quai", position: LatLon(46.1170, -0.4301), kind: .Cafe))
        // One home: a new one takes the place of the old, which is remembered as removed.
        saved.save(SavedPlace(id: "h2", name: "New home", position: LatLon(46.12, -0.43), role: .Home))
        XCTAssertEqual(saved.items.value.map(\.id), ["c", "h2"])
        XCTAssertEqual(saved.all.value.map(\.id), ["h", "c", "h2"])
        XCTAssertEqual(saved.at(LatLon(46.11701, -0.43011))?.id, "c")
        XCTAssertNil(saved.at(LatLon(46.2, -0.5)))
        saved.remove("c")
        XCTAssertEqual(saved.items.value.map(\.id), ["h2"])
        XCTAssertEqual(saved.import([Waypoint("New home", LatLon(46.12, -0.43)), Waypoint("Gare", LatLon(46.129, -0.424), 5)]), 1)
        XCTAssertEqual(saved.export().map(\.name), ["New home", "Gare"])
        saved.written()

        let again = SavedPlaces(dir)
        XCTAssertEqual(again.all.value, saved.all.value)
        XCTAssertEqual(again.items.value.map(\.name), ["New home", "Gare"])
        let text = try String(contentsOf: dir.appendingPathComponent("saved.json"), encoding: .utf8)
        // What is as it is by default is not written, as in the file of the Android app.
        XCTAssertTrue(text.hasPrefix("[{\"id\":\"h\",\"name\":\"Home\",\"position\":{\"lat\":46.118,\"lon\":-0.4298},\"role\":\"Home\",\"where\":\"1 Place des Éclipses\",\"created\":"), text)
        XCTAssertTrue(text.contains("\"kind\":\"Cafe\""))
    }

    func testTheFileOfTheAndroidAppIsRead() throws {
        let text = "[{\"id\":\"x\",\"name\":\"Halle\",\"position\":{\"lat\":46.119,\"lon\":-0.43},\"kind\":\"Grocery\",\"created\":1797000000,\"updatedAt\":1797000000123,\"more\":{\"unknown\":true}},{\"name\":\"Bare\",\"position\":{\"lat\":1.5,\"lon\":2.5},\"kind\":\"NotAKind\"}]"
        try Data(text.utf8).write(to: dir.appendingPathComponent("saved.json"))
        let saved = SavedPlaces(dir).items.value
        XCTAssertEqual(saved.count, 2)
        XCTAssertEqual(saved[0], SavedPlace(id: "x", name: "Halle", position: LatLon(46.119, -0.43), kind: .Grocery, created: 1_797_000_000, updatedAt: 1_797_000_000_123))
        XCTAssertEqual(saved[1].kind, .Place)
        XCTAssertEqual(saved[1].role, .Favorite)
        XCTAssertFalse(saved[1].id.isEmpty)
        XCTAssertEqual(saved[1].updatedAt, saved[1].created * 1000)
    }

    func testAFileThatCannotBeReadIsSetAside() throws {
        let file = dir.appendingPathComponent("saved.json")
        try Data("[{\"name\":\"No position\"}]".utf8).write(to: file)
        XCTAssertEqual(SavedPlaces(dir).items.value, [])
        XCTAssertFalse(FileManager.default.fileExists(atPath: file.path))
        XCTAssertTrue(FileManager.default.fileExists(atPath: file.path + ".unreadable"))
    }

    func testWhatWasLookedForLately() {
        let recents = Recents(dir)
        recents.add(Recent(text: "café", at: 1))
        recents.add(Recent(text: "Halle aux Comètes", position: start, kind: .Grocery, where: "Sainte-Lune", at: 2))
        recents.add(Recent(text: "Café", at: 3))
        recents.add(Recent(text: "Halle aux Comètes", position: LatLon(46.11801, -0.42981), at: 4))
        XCTAssertEqual(recents.items.value.map(\.at), [4, 3])
        for i in 0..<50 { recents.add(Recent(text: "search \(i)", at: 10 + i)) }
        XCTAssertEqual(recents.items.value.count, 40)
        recents.remove(recents.items.value[0])
        XCTAssertEqual(recents.items.value.first?.text, "search 48")
        recents.written()
        XCTAssertEqual(Recents(dir).items.value, recents.items.value)
        recents.clear()
        XCTAssertEqual(recents.items.value, [])
    }

    func testSettingsAreRemembered() {
        let prefs = Memory()
        let store = SettingsStore(prefs)
        XCTAssertEqual(store.state.value, Settings())
        XCTAssertEqual(store.state.value.palette, "blue")
        var seen = [String]()
        let watch = store.state.watch { seen.append($0.palette) }
        store.change { $0.copy { $0.palette = "nonbinary"; $0.theme = .Dark; $0.avoid = [.Tolls, .Ferries]; $0.units = .Imperial; $0.historyKeep = 6; $0.weather = false } }
        store.change { $0 }
        watch.cancel()
        store.change { $0.copy { $0.palette = "teal" } }
        XCTAssertEqual(seen, ["blue", "nonbinary"])
        XCTAssertEqual(prefs.getString("theme", nil), "Dark")
        let again = SettingsStore(prefs).state.value
        XCTAssertEqual(again, store.state.value)
        XCTAssertEqual(again.avoid, [.Tolls, .Ferries])
        XCTAssertEqual(again.palette, "teal")
        // A value from a later version is not known here: the default stands for it.
        prefs.putString("base", "Elsewhere")
        XCTAssertEqual(SettingsStore(prefs).state.value.base, .Mapbox)
    }

    func testTheAllowanceOfTheMonth() throws {
        var month = YearMonth.of(2026, 12)
        let prefs = Memory()
        let quota = Quota(prefs) { month }
        XCTAssertTrue(quota.allows(.HereSuggest))
        try quota.spend(.HereSuggest, 4_700)
        XCTAssertEqual(quota.left(.HereSuggest), 50)
        XCTAssertThrowsError(try quota.spend(.HereSuggest, 51)) { XCTAssertEqual(($0 as? ServiceException)?.failure, .OverAllowance) }
        try quota.spend(.HereSuggest, 50)
        XCTAssertFalse(quota.allows(.HereSuggest))
        quota.refund(.HereSuggest, 10)
        XCTAssertEqual(quota.used.value[.HereSuggest], 4_740)
        XCTAssertEqual(prefs.getInt("2026-12.HereSuggest", 0), 4_740)
        // Not metered: counted all the same.
        try quota.spend(.Transitous, 1_000_000)
        XCTAssertEqual(quota.left(.Transitous), Int.max)
        // What is given once is not given again the month after.
        try quota.spend(.TripadvisorContent, 3)
        month = YearMonth.of(2027, 1)
        try quota.spend(.HereSuggest)
        XCTAssertEqual(quota.used.value[.HereSuggest], 1)
        XCTAssertEqual(quota.used.value[.TripadvisorContent], 3)
        XCTAssertEqual(Quota(prefs) { month }.used.value[.TripadvisorContent], 3)
        quota.stayFree = false
        try quota.spend(.HereSuggest, 1_000_000)
    }
}
