import XCTest
@testable import Engine

/// The places of HERE's and TomTom's maps, from the tiles made up around the church of Sainte-Lune (PointTest), each once.
final class SurroundingsTests: XCTestCase {
    private let point = LatLon(46.11799, -0.42984)

    private func places(_ service: Service, _ name: String) throws -> [Place] {
        let bytes = Testdata.bytes("tiles/\(name).mvt")
        return Surroundings.places(service, try VectorTile.read(bytes, ["pois", "poi"]), Mercator.tile(point, 17), "fr")
    }

    func testTheTilesHoldNamedPlacesWhereTheyAre() throws {
        let here = try places(.Here, "here")
        let tomtom = try places(.TomTom, "tomtom")
        XCTAssertTrue(here.count >= 10, "\(here.count)")
        XCTAssertTrue(tomtom.count >= 10, "\(tomtom.count)")
        let all = here + tomtom
        // A tile of zoom 17 is some 220 m wide here.
        XCTAssertTrue(all.allSatisfy { Geodesy.quick($0.position, point) < 400 })
        XCTAssertTrue(all.allSatisfy { Surroundings.SHOWN.contains($0.kind) && !$0.name.isBlank })
        XCTAssertTrue(here.allSatisfy { $0.service == .Here } && tomtom.allSatisfy { $0.service == .TomTom })
    }
}
