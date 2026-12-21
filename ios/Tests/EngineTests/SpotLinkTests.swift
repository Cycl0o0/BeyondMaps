import XCTest
@testable import Engine

/// A place or a way in a link (web/shared/spot.ts): the phone writes what the site's page reads, and reads what the site writes.
final class SpotLinkTests: XCTestCase {
    func testAPlaceComesBackAsItWasWritten() {
        let spot = SpotLink.by(SpotLink.place("Café du Quai", LatLon(46.118204, -0.430127), "Café", "12 Quai des Syzygies, 96100 Sainte-Lune", "05 36 49 01 02", "https://cafe.example.org/"), "Robin")
        let text = SpotLink.encode(spot)
        XCTAssertTrue(Pattern("[A-Za-z0-9_-]+").matches(text))
        XCTAssertTrue(text.count < 300)
        XCTAssertEqual(SpotLink.decode(text), spot)
    }

    func testAWayKeepsItsShapeInFewerPoints() {
        let line = (0..<300).map { LatLon(46.1172 + Double($0) * 0.0001, -0.4301 + sin(Double($0) / 20.0) * 0.001) }
        let spot = SpotLink.route(.Cycle, Pair("Place des Éclipses", line.first!), Pair("Quai des Syzygies", line.last!), 780.4, 3100.2, line, "Cours des Équinoxes", nil, nil, [], quiet: true)
        let back = SpotLink.decode(SpotLink.encode(spot))!
        XCTAssertEqual(back["m"].content, "cycle")
        XCTAssertEqual(Int(back["d"].content!), 780)
        XCTAssertEqual(back["q"], JSON(true))
        XCTAssertTrue(SpotLink.simplify(line).count < line.count)
        XCTAssertEqual(SpotLink.line([LatLon(46.1172, -0.4301), LatLon(46.121, -0.4251), LatLon(46.1255, -0.4204)]), "ognxGb_sAwVg^c[k\\")
    }

    /// Written by the site's own code (web/shared/spot.ts), on 20 December 2026.
    func testWhatTheSiteWritesIsRead() {
        let place = SpotLink.decode("NcwxDoJAEEbhq0z-eoBdQJRpbW2U0lgssOhGBCKgovFAnsOLGU1s35e8By4QzThC0NWmsGA0ECxN9X5ROdJ6NA6M4t_AMBDo8CdU2p6y6T7tne2Z0kQrRZlxzWC91dh8bx1kGye-1otQxewpP46UDuc7xgCBmlGUUJyS0qRCMK4QHIah6yUIClNZ397Mqaut3573ARg5BJs2dw2eHw")!
        XCTAssertEqual(place["n"].content, "Café du Quai")
        XCTAssertEqual(place["b"].content, "Robin")
        XCTAssertEqual(Double(place["p"][0].content!)!, 46.118204, accuracy: 1e-9)
        let route = SpotLink.decode("Vc69DoIwGIXhWyFnrqRF_Mm3GQdXjYmLqNFaSUOlQqmKhAvwurwxI9HB7SzPydvgChIMGQil9ZUCwxkEWUvz2SdQgxyEudlLFRyVC15PafTFKQeGC2gdD0MhRhHr8TDuc7FpGSr7Ywu_151a1o861X8oGgw6FPH4g46g0ZgzGFBfcM6QgmDT_D477Nzktkq3cp0lCRgcCFPrS_ftKbzO7b37LkBV6VX7Bg")!
        XCTAssertEqual(route["to"]["n"].content, "Quai des Syzygies")
        XCTAssertEqual(route["g"].content, "ognxGb_sAwVg^c[k\\")
        XCTAssertNil(SpotLink.decode("not a link!"))
    }
}
