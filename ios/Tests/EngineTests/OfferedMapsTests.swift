import XCTest
@testable import Engine

/// The base maps a build offers (`maps` in local.properties), and what follows from them.
final class OfferedMapsTests: XCTestCase {
    private let every = Keys("pk.x", "k-here", "k-tomtom", "k-esri")
    private let tiles = "https://vector.hereapi.com/v2/vectortiles/base/mc/{z}/{x}/{y}/omv"
    private let middle = LatLon(46.11799, -0.42984)

    /// A style in the shape of HERE's, cut down to what the app changes in it.
    private func style(_ tiles: String) -> String {
        #"""
        {"version":8,"name":"HERE Berlin","glyphs":"https://assets.vector.hereapi.com/fonts/{fontstack}/{range}.pbf",
         "sources":{"omv":{"type":"vector","tiles":["\#(tiles)"]}},
         "layers":[{"id":"road-label","type":"symbol","source":"omv","layout":{"text-field":["get","name:en"]}}]}
        """#
    }

    private func styles(_ keys: Keys, _ offered: [BaseMap] = BaseMap.allCases) -> BaseStyles {
        BaseStyles(Unsent().http(), keys, language: { "fr" }, asset: { _ in self.style(self.tiles) }, offered: offered)
    }

    /// A folder of its own for one test, gone after it.
    private func folder() throws -> URL {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent("styles-\(UUID().uuidString)")
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        addTeardownBlock { try? FileManager.default.removeItem(at: dir) }
        return dir
    }

    private func missing(_ name: String) throws -> String { throw CocoaError(.fileNoSuchFile, userInfo: [NSFilePathErrorKey: name]) }

    func testABuildDrawsOnlyTheMapsItOffers() {
        let styles = styles(every, [.Here, .TomTom])
        XCTAssertFalse(styles.available(.Mapbox))
        XCTAssertFalse(styles.available(.Esri))
        XCTAssertTrue(styles.available(.Here))
        // One chosen before, which this build no longer offers, gives way to the first it does.
        XCTAssertEqual(.Here, styles.shown(.Mapbox))
        XCTAssertEqual(.Here, styles.shown(.Esri))
        XCTAssertEqual(.TomTom, styles.shown(.TomTom))
        XCTAssertFalse(styles.none)
    }

    func testAMapWithoutAKeyGivesWayToTheFirstThatHasOne() {
        let styles = styles(Keys("pk.x", "", "k-tomtom", "k-esri"), [.Here, .TomTom, .Esri, .Mapbox])
        XCTAssertEqual(.Key, styles.lack(.Here))
        XCTAssertEqual(.TomTom, styles.shown(.Here))
        XCTAssertEqual(.Esri, styles.shown(.Esri))
        // In the order the build names them.
        XCTAssertEqual(.Esri, self.styles(Keys("pk.x", "", "k-tomtom", "k-esri"), [.Esri, .Mapbox, .TomTom]).shown(.Here))
    }

    /// Mapbox's SDK draws them all, and makes no map without Mapbox's token: the app asks it for none.
    func testWithoutMapboxsTokenNoMapIsDrawnWhateverTheOtherKeys() {
        let styles = styles(Keys("", "k-here", "k-tomtom", "k-esri"))
        XCTAssertFalse(styles.starts)
        XCTAssertEqual(.Key, styles.lack(.Mapbox))
        for base in [BaseMap.Here, .TomTom, .Esri] {
            XCTAssertEqual(.Token, styles.lack(base))
            XCTAssertFalse(styles.available(base))
        }
        XCTAssertTrue(styles.none)
        XCTAssertEqual(.Mapbox, styles.shown(.TomTom))
        // In a build that does not offer Mapbox's own map either: the token is for the software, not for that map.
        XCTAssertTrue(self.styles(Keys("", "k-here", "", ""), [.Here]).none)
        XCTAssertFalse(self.styles(Keys("pk.x", "k-here", "", ""), [.Here]).none)
        // With it, each has what it takes again.
        XCTAssertTrue(self.styles(every).starts)
        for base in BaseMap.allCases { XCTAssertNil(self.styles(every).lack(base)) }
    }

    func testWithNoKeyForAnyMapTheAppKnowsItHasNoneToDraw() {
        let styles = styles(Keys("", "", "", ""))
        XCTAssertTrue(styles.none)
        XCTAssertFalse(styles.starts)
        XCTAssertEqual(.Mapbox, styles.shown(.Here))
        // A key for a map the build does not offer draws nothing either.
        XCTAssertTrue(self.styles(Keys("", "k-here", "", ""), [.Mapbox]).none)
    }

    func testWithoutTheStyleInTheBuildHereIsAskedForItOnceAndItIsKeptWithoutTheKey() async throws {
        let dir = try folder()
        let wire = Unsent { _ in (200, self.style("\(self.tiles)?apikey=k-here")) }
        func styles() -> BaseStyles { BaseStyles(wire.http(), every, language: { "fr" }, asset: missing, kept: dir) }
        XCTAssertNil(styles().lack(.Here))
        let day = try JSON.parse(try await styles().json(.Here, .Explore, false))
        XCTAssertEqual("\(tiles)?apikey=k-here", day["sources"]["omv"]["tiles"][0].content)
        XCTAssertEqual("asset://here/fonts/{fontstack}/{range}.pbf", day["glyphs"].content)
        XCTAssertEqual(1, wire.asked.count)
        let asked = wire.asked[0].url
        XCTAssertEqual("assets.vector.hereapi.com/styles/berlin/day/mapbox/tilezen", (asked.host ?? "") + asked.encodedPath)
        XCTAssertEqual("k-here", asked.queryParameter("apikey"))
        let kept = try String(contentsOf: dir.appendingPathComponent("here/berlin-day.json"), encoding: .utf8)
        XCTAssertTrue(kept.contains("apikey={key}"), kept)
        XCTAssertFalse(kept.contains("k-here"), kept)
        // The next time the app starts, the style is on the phone.
        _ = try await styles().json(.Here, .Explore, false)
        XCTAssertEqual(1, wire.asked.count)
        // By night it is another one.
        _ = try await styles().json(.Here, .Explore, true)
        XCTAssertEqual("/styles/berlin/night/mapbox/tilezen", wire.asked.last?.url.encodedPath)
        XCTAssertEqual(2, wire.asked.count)
    }

    func testAKeyHereRefusesForItsStyleLeavesNothingOnThePhone() async throws {
        let dir = try folder()
        let styles = BaseStyles(Unsent { _ in (401, #"{"error":"Unauthorized"}"#) }.http(), every, language: { "fr" }, asset: missing, kept: dir)
        do {
            _ = try await styles.json(.Here, .Explore, false)
            XCTFail("a style HERE did not give was drawn")
        } catch let e as ServiceException {
            XCTAssertEqual(.KeyRefused, e.failure)
        }
        XCTAssertFalse(FileManager.default.fileExists(atPath: dir.appendingPathComponent("here/berlin-day.json").path))
    }

    // The maps a build offers are those it draws. What the other makers know of the places is another matter: it is read
    // in the tiles of their maps wherever there is a key of theirs, and neither class below is told what is offered.

    func testThePlacesOfTheOtherMakersAreReadWhereverTheyHaveAKey() async throws {
        let area = Geodesy.boundsAround(middle, 150)
        let wire = Unsent()
        let every = MapPlaces(wire.http(), Quota(nil), "pk.x", "k-here", "k-tomtom", "k-esri", { "fr" }, nil)
        XCTAssertTrue(every.possible)
        _ = try? await every.within(area)
        XCTAssertEqual(["api.mapbox.com", "vector.hereapi.com", "api.tomtom.com", "basemaps-api.arcgis.com"], Set(wire.asked.compactMap(\.url.host)))
        let wire2 = Unsent()
        let one = MapPlaces(wire2.http(), Quota(nil), "pk.x", "", "", "k-esri", { "fr" }, nil)
        XCTAssertTrue(one.possible)
        _ = try? await one.within(area)
        XCTAssertEqual(["api.mapbox.com", "basemaps-api.arcgis.com"], Set(wire2.asked.compactMap(\.url.host)))
        // With no one else's to add, not even Mapbox's own are read: they are only to leave them to its map.
        let wire3 = Unsent()
        let alone = MapPlaces(wire3.http(), Quota(nil), "pk.x", "", "", "", { "fr" }, nil)
        XCTAssertFalse(alone.possible)
        _ = try? await alone.within(area)
        XCTAssertEqual([], wire3.asked.compactMap(\.url.host))
    }

    func testAPointIsLookedAtInTheTilesOfEveryMakerWithAKey() async {
        let quota = Quota(nil)
        let wire = Unsent()
        let http = wire.http()
        for await _ in PointLookup(http, quota, "pk.x", "k-here", "", "k-esri", Terrain(http, quota, "k-esri"), { "fr" }).at(middle) {}
        // What is around in the tiles of each map, and how high: in HERE's tiles of heights, and by Esri's own service.
        XCTAssertEqual(["api.mapbox.com", "vector.hereapi.com", "maps.hereapi.com", "basemaps-api.arcgis.com", "elevation-api.arcgis.com"], Set(wire.asked.compactMap(\.url.host)))
        let wire2 = Unsent()
        let http2 = wire2.http()
        for await _ in PointLookup(http2, quota, "pk.x", "", "k-tomtom", "", Terrain(http2, quota, ""), { "fr" }).at(LatLon(46.1245, -0.4215)) {}
        XCTAssertEqual(["api.mapbox.com", "api.tomtom.com"], Set(wire2.asked.compactMap(\.url.host)))
        XCTAssertEqual(["tilequery", "vector", "hillshade"], Set(wire2.asked.map { r in ["tilequery", "vector", "hillshade"].first { r.url.encodedPath.contains($0) } ?? r.url.encodedPath }))
    }

    func testAStyleMapboxRefusesIsToldFromOneThatDidNotCome() {
        XCTAssertTrue(BaseStyles.refusal(#"Failed to load style 'mapbox://styles/mapbox/standard': HTTP status code 403. {"message":"Forbidden"}"#))
        XCTAssertTrue(BaseStyles.refusal(#"Failed to load style 'mapbox://styles/mapbox/standard': HTTP status code 401. {"message":"Not Authorized - Invalid Token"}"#))
        XCTAssertFalse(BaseStyles.refusal("Failed to load style 'mapbox://styles/mapbox/standard': HTTP status code 404."))
        XCTAssertFalse(BaseStyles.refusal("Failed to load style 'mapbox://styles/mapbox/standard': HTTP status code 4031."))
        XCTAssertFalse(BaseStyles.refusal("Failed to load style: Unable to resolve host"))
    }
}
