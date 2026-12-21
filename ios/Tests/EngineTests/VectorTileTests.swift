import XCTest
@testable import Engine

final class VectorTileTests: XCTestCase {
    func testBrokenTilesAreRefused() throws {
        let bytes = Testdata.bytes("tiles/here.mvt")
        let failures = (1...60).filter { i in
            do {
                _ = try VectorTile.read(bytes.prefix(bytes.count * i / 61), Surroundings.layers(.Here))
                return false
            } catch {
                return error is VectorTile.IOException
            }
        }.count
        XCTAssertTrue(failures >= 55, "\(failures)")
        XCTAssertThrowsError(try VectorTile.read(Data("<html>not a tile</html>".utf8), ["roads"]))
        XCTAssertTrue(try VectorTile.read(Data(), ["roads"]).layers.isEmpty)
    }
}
