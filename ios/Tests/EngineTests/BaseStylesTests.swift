import XCTest
@testable import Engine

final class BaseStylesTests: XCTestCase {
    private let keys = Keys("pk.x", "k-here", "", "")
    private let tiles = "https://vector.hereapi.com/v2/vectortiles/base/mc/{z}/{x}/{y}/omv"

    /// A style in the shape of HERE's, cut down to what the app changes in it.
    private func style(_ tiles: String) -> String {
        #"""
        {"version":8,"name":"HERE Berlin","glyphs":"https://assets.vector.hereapi.com/fonts/{fontstack}/{range}.pbf",
         "sources":{"omv":{"type":"vector","tiles":["\#(tiles)"]}},
         "layers":[{"id":"road-label","type":"symbol","source":"omv","layout":{"text-field":["get","name:en"]}}]}
        """#
    }

    private func styles(_ asset: @escaping (String) throws -> String) -> BaseStyles { BaseStyles(Unsent().http(), keys, language: { "fr" }, asset: asset) }

    func testTheStyleOfHereIsReadFromTheBuildWithItsKeyAndTheAppsLetters() async throws {
        var asked: [String] = []
        let styles = styles { name in
            asked.append(name)
            return self.style("\(self.tiles)?apikey={key}")
        }
        let day = try JSON.parse(try await styles.json(.Here, .Explore, false))
        XCTAssertEqual("\(tiles)?apikey=k-here", day["sources"]["omv"]["tiles"][0].content)
        XCTAssertEqual("asset://here/fonts/{fontstack}/{range}.pbf", day["glyphs"].content)
        XCTAssertEqual("name:fr", day["layers"][0]["layout"]["text-field"][1].content)
        _ = try await styles.json(.Here, .Explore, true)
        XCTAssertEqual(["here/berlin-day.json", "here/berlin-night.json"], asked)
    }

    func testTilesThatComeWithoutAKeyAreGivenOne() async throws {
        let style = try JSON.parse(try await styles { _ in self.style(self.tiles) }.json(.Here, .Explore, false))
        XCTAssertEqual("\(tiles)?apikey=k-here", style["sources"]["omv"]["tiles"][0].content)
    }

    func testABuildWithoutTheStyleOfHereHasNoHereMapAndSaysWhy() async throws {
        let without = styles { name in throw CocoaError(.fileNoSuchFile, userInfo: [NSFilePathErrorKey: name]) }
        XCTAssertEqual(.Style, without.lack(.Here))
        XCTAssertFalse(without.available(.Here))
        do {
            _ = try await without.json(.Here, .Explore, false)
            XCTFail("a style that is not there was read")
        } catch let e as ServiceException {
            XCTAssertEqual(.NotFound, e.failure)
        }

        let with = styles { _ in self.style(self.tiles) }
        XCTAssertNil(with.lack(.Here))
        XCTAssertTrue(with.available(.Here))
        XCTAssertNil(with.lack(.Mapbox))
        XCTAssertEqual(.Key, with.lack(.TomTom))
    }
}
