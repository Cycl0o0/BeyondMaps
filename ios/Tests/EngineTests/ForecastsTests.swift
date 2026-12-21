import XCTest
@testable import Engine

/// The weather. The answers read here have AccuWeather's shape, with a place and figures made up for these tests: its
/// terms let its own data be kept two weeks, and a test stays longer than that.
final class ForecastsTests: XCTestCase {
    // ----- What the app decides -----

    func testEveryPictureOfAccuWeatherHasOneOfTheApps() {
        let unused: Set = [9, 10, 27, 28]
        for icon in 1...44 { if unused.contains(icon) { XCTAssertNil(Sky.of(icon), "\(icon)") } else { XCTAssertNotNil(Sky.of(icon), "\(icon)") } }
        XCTAssertNil(Sky.of(0))
        XCTAssertNil(Sky.of(45))
        XCTAssertNil(Sky.of(nil))
        XCTAssertEqual(Sky.of(1), .Sun)
        XCTAssertEqual(Sky.of(6), .SunCloud)
        XCTAssertEqual(Sky.of(12), .Rain)
        XCTAssertEqual(Sky.of(15), .Storm)
        XCTAssertEqual(Sky.of(22), .Snow)
        XCTAssertEqual(Sky.of(26), .Ice)
        XCTAssertEqual(Sky.of(33), .Moon)
        XCTAssertEqual(Sky.of(38), .MoonCloud)
        // By night, the rain and the storms are drawn as by day.
        XCTAssertEqual(Sky.of(40), .Rain)
        XCTAssertEqual(Sky.of(42), .Storm)
    }

    func testTheWeatherIsAskedByTheSquare() {
        let point = LatLon(46.1180, -0.4298)
        let cell = Forecasts.cell(point)
        XCTAssertEqual(cell, LatLon(46.125, -0.425))
        // Anywhere in the square, the same middle; next to it, another.
        XCTAssertEqual(Forecasts.cell(LatLon(46.1001, -0.4499)), cell)
        XCTAssertEqual(Forecasts.cell(LatLon(46.1499, -0.4001)), cell)
        XCTAssertEqual(Forecasts.cell(LatLon(46.1501, -0.4298)), LatLon(46.175, -0.425))
        XCTAssertEqual(Forecasts.cell(LatLon(46.1180, -0.4501)), LatLon(46.125, -0.475))
        // The middle is never far: under four kilometers here.
        XCTAssertTrue(Geodesy.distance(point, cell) < 4_000)
        // South of the equator and west of Greenwich, squares go the same way.
        XCTAssertEqual(Forecasts.cell(LatLon(-33.8688, 151.2093)), LatLon(-33.875, 151.225))
        XCTAssertEqual(Forecasts.cell(LatLon(0.0001, -0.0001)), LatLon(0.025, -0.025))
        // No square past the ends of the Earth.
        for p in [LatLon(90.0, 180.0), LatLon(-90.0, -180.0), LatLon(89.99, 179.99)] {
            let c = Forecasts.cell(p)
            XCTAssertTrue((-90.0...90.0).contains(c.lat) && (-180.0...180.0).contains(c.lon), "\(c)")
        }
    }

    func testDegreesAreReadWhole() {
        XCTAssertEqual(Reading(7.4, "C").degrees, "7°")
        XCTAssertEqual(Reading(7.5, "C").degrees, "8°")
        XCTAssertEqual(Reading(-0.4, "C").degrees, "0°")
        XCTAssertEqual(Reading(-2.6, "C").degrees, "\u{2212}3°")
        XCTAssertEqual(Reading(18.5, "km/h").whole, "19\u{00A0}km/h")
    }
}
