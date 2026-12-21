import XCTest
@testable import Engine

final class CoreTests: XCTestCase {
    private let town = LatLon(46.1180, -0.4298)

    func testCoordinates() {
        XCTAssertEqual(LatLon.parse("46.1180,-0.4298"), town)
        XCTAssertEqual(LatLon.parse(" 46.1180N 0.4298W "), town)
        XCTAssertEqual(LatLon.parse("46.1180, -0.4298"), town)
        for bad in ["95,0", "46.1", "a,b", "-46S,1", "12 rue de la Paix", ""] { XCTAssertNil(LatLon.parse(bad), bad) }
        XCTAssertEqual(town.dms(), "46°07'04.8\"N 0°25'47.3\"W")
        XCTAssertEqual(town.latLon(), "46.118000,-0.429800")
        XCTAssertEqual(town.lonLat(), "-0.429800,46.118000")
    }

    func testDistancesMatchGeographicLib() {
        let paris = LatLon(48.853, 2.3499)
        XCTAssertEqual(Geodesy.distance(paris, town), 369_200.0, accuracy: 1_500.0)
        XCTAssertEqual(Geodesy.distance(paris, paris), 0.0)
        let far = Geodesy.destination(town, 60.0, 5_000.0)
        XCTAssertEqual(Geodesy.distance(town, far), 5_000.0, accuracy: 15.0)
        XCTAssertEqual(Geodesy.bearing(town, far), 60.0, accuracy: 0.2)
        XCTAssertEqual(Geodesy.quick(town, far), 5_000.0, accuracy: 15.0)
        let box = Geodesy.boundsAround(town, 1_000.0)
        for b in stride(from: 0, to: 360, by: 15) { XCTAssertTrue(box.contains(Geodesy.destination(town, Double(b), 999.0))) }
    }

    func testFlexiblePolyline() throws {
        let expected = [LatLon(50.10228, 8.69821), LatLon(50.10201, 8.69567), LatLon(50.10063, 8.69150), LatLon(50.09878, 8.68752)]
        for text in ["BFoz5xJ67i1B1B7PzIhaxL7Y", "BlBoz5xJ67i1BU1B7PUzIhaUxL7YU"] {
            let points = try Polyline.decodeFlexible(text)
            XCTAssertEqual(points.count, 4)
            for (a, b) in zip(points, expected) { XCTAssertTrue(abs(a.lat - b.lat) < 1e-5 && abs(a.lon - b.lon) < 1e-5) }
        }
        for bad in ["", "CFoz5xJ67i1B", "BFoz5xJ*", "BFoz5xJ", "BF_____________"] {
            XCTAssertThrowsError(try Polyline.decodeFlexible(bad), bad) { XCTAssertTrue($0 is IllegalArgument) }
        }
        XCTAssertEqual(try Polyline.decodeFlexible("BF"), [])
    }

    func testGooglePolyline() {
        let points = Polyline.decode("_p~iF~ps|U_ulLnnqC_mqNvxq`@", 5)
        XCTAssertEqual(points, [LatLon(38.5, -120.2), LatLon(40.7, -120.95), LatLon(43.252, -126.453)])
        XCTAssertEqual(Polyline.decode("_p~iF~ps|U_ulL", 5).count, 1)
    }

    func testSignsInCapitals() {
        XCTAssertEqual("SAINTE-LUNE ECLIPSES".calm(), "Sainte-Lune Eclipses")
        XCTAssertEqual("ECLIPSES St Elme - QUAI".calm(), "Eclipses St Elme - QUAI")
        XCTAssertEqual("GARE SNCF".calm(), "Gare SNCF")
        XCTAssertEqual("CHU SOLSTICE".calm(), "CHU Solstice")
        XCTAssertEqual("ST ELME CAPITAINERIE".calm(), "St Elme Capitainerie")
        XCTAssertEqual("GARE DE LA VILLE".calm(), "Gare de la Ville")
        for same in ["Gare de Sainte-Lune", "ZI", "Les Pyrénées", "TGV", "McGuffin's"] { XCTAssertEqual(same.calm(), same) }
    }

    func testNamesWrittenByDifferentHands() {
        XCTAssertEqual("Café de l'Hôtel".folded(), "cafe de l hotel")
        XCTAssertEqual("  Œuvre — Straße  ".folded(), "oeuvre strasse")
        XCTAssertEqual("a\u{0007}b \n".clean(), "ab")
        XCTAssertNil(" \t".clean())
        XCTAssertEqual(countryCode("fra"), "FR")
        XCTAssertEqual(countryCode("DE"), "DE")
        XCTAssertEqual(countryCode("XYZ"), "XYZ")
        XCTAssertNil(countryCode(" "))
    }

    func testValues() {
        let fr = Format(.Metric, Locale(identifier: "fr_FR"))
        XCTAssertEqual(fr.distance(852.0).description, "850\u{00A0}m")
        XCTAssertEqual(fr.distance(1_230.0).description, "1,2\u{00A0}km")
        XCTAssertEqual(fr.distance(996.0).description, "1,0\u{00A0}km")
        XCTAssertEqual(fr.distance(12_300.0).description, "12\u{00A0}km")
        XCTAssertEqual(fr.approach(338.0).description, "350\u{00A0}m")
        XCTAssertEqual(fr.approach(83.0).description, "80\u{00A0}m")
        XCTAssertEqual(Format(.Imperial, Locale(identifier: "en_US")).distance(5_500.0).description, "3.4\u{00A0}mi")
        XCTAssertEqual(fr.limit(50.0), "50")
        XCTAssertEqual(Format.duration(12.0), "1\u{00A0}min")
        XCTAssertEqual(Format.duration(3_900.0), "1\u{00A0}h\u{00A0}05")
        XCTAssertEqual(Format.duration(3_560.0), "59\u{00A0}min")
        XCTAssertEqual(Format.duration(200_000.0, french: true), "2\u{00A0}j\u{00A0}7\u{00A0}h")
        XCTAssertEqual(fr.time(Instant.parse("2026-12-17T12:05:00Z")!, .of("Europe/Paris")!), "13:05")
    }

    func testGramsInWords() {
        let f = Format(.Metric, Locale(identifier: "fr_FR"))
        XCTAssertEqual([0.2, 7.6, 345.0, 1_449.0, 12_345.0, 1.2e6].map { f.carbon($0).description.replacingOccurrences(of: "\u{00A0}", with: " ") }, ["0 g", "8 g", "350 g", "1,4 kg", "12 kg", "1,2 t"])
    }

    private func at(_ day: Int, _ hour: Int, _ minute: Int = 0) -> ZonedDateTime { LocalDate.of(2026, 12, 13 + day).atTime(hour, minute, .of("Europe/Paris")!) }

    func testOpeningHours() {
        func t(_ day: Int, _ h: Int, _ m: Int = 0) -> DayTime { DayTime(day, h * 60 + m) }
        // 14 December 2026 is a Monday (day 1).
        let hours = OpeningHours([
            Period(t(1, 12), t(1, 14, 30)), Period(t(1, 19), t(1, 22, 30)),
            Period(t(5, 12), t(6, 2)),
            Period(t(6, 22), DayTime(6, DayTime.DAY)), Period(t(7, 0), t(7, 3)),
        ])
        XCTAssertEqual(at(1, 0).dayOfWeek.value, 1)
        XCTAssertEqual(hours.status(at(1, 13)), .Open(at: t(1, 14, 30), minutesLeft: 90))
        XCTAssertEqual(hours.status(at(1, 15)), .Closed(at: t(1, 19), inDays: 0))
        XCTAssertEqual(hours.status(at(1, 23)), .Closed(at: t(5, 12), inDays: 4))
        // Past midnight, the evening before still holds.
        XCTAssertEqual(hours.status(at(6, 1)), .Open(at: t(6, 2), minutesLeft: 60))
        // Two periods that touch at midnight are one opening.
        XCTAssertEqual(hours.status(at(6, 23)), .Open(at: t(7, 3), minutesLeft: 240))
        XCTAssertEqual(hours.status(at(7, 12)), .Closed(at: t(1, 12), inDays: 1))
        XCTAssertEqual(OpeningHours.ALWAYS.status(at(3, 4)), .Always)
        let everyDay = OpeningHours((1...7).map { Period(DayTime($0, 0), DayTime($0 % 7 + 1, 0)) })
        XCTAssertEqual(everyDay.status(at(3, 4)), .Always)
        XCTAssertEqual(hours.ranges(.MONDAY), ["12:00–14:30", "19:00–22:30"])
    }

    func testFiles() throws {
        let points = [Waypoint("Café & <Cie>", town, 1_700_000_000), Waypoint("Gare", LatLon(46.1290, -0.4240), 5)]
        let bare = points.map { Waypoint($0.name, $0.position) }
        XCTAssertEqual(try Exchange.read(Exchange.writeJson(points)), points)
        XCTAssertEqual(try Exchange.read(Exchange.writeGpx(points)), bare)
        XCTAssertEqual(try Exchange.read(Exchange.writeGeoJson(points)), bare)
        XCTAssertThrowsError(try Exchange.read("<!DOCTYPE x [<!ENTITY a \"b\">]><gpx/>")) { XCTAssertTrue($0 is IllegalArgument) }
        XCTAssertThrowsError(try Exchange.read("hello")) { XCTAssertTrue($0 is IllegalArgument) }
        XCTAssertTrue(Exchange.writeJson(points).hasPrefix("{\n  \"version\": 1,\n  \"favorites\": [\n    {\n      \"name\": \"Café & <Cie>\",\n      \"position\": {\n        \"lat\": 46.118,"))
    }

    func testTheGridsOfPaperMaps() {
        let point = LatLon(46.11799, -0.42984)
        XCTAssertEqual(Mercator.tile(point, 16).description, "16/32689/23284")
        XCTAssertEqual(Mercator.metersPerPixel(point.lat, 16.0), 1.66, accuracy: 0.01)
        let (x, y) = Mercator.world(point)
        XCTAssertLessThan(Geodesy.quick(point, Mercator.point(x, y)), 0.001)
        XCTAssertEqual(Grids.utm(point)?.zone, "30T")
        let sydney = Grids.utm(LatLon(-33.8568, 151.2153))
        XCTAssertEqual(sydney?.zone, "56H")
        XCTAssertEqual(sydney?.north ?? 0, 6_252_000, accuracy: 1_500)
        XCTAssertNil(Grids.utm(LatLon(-85.0, 0.0)))
        XCTAssertNil(Grids.lambert93(LatLon(52.5, 13.4)))
        let origin = Grids.lambert93(LatLon(46.5, 3.0))
        XCTAssertEqual(origin?.east ?? 0, 700_000, accuracy: 1)
        XCTAssertEqual(origin?.north ?? 0, 6_600_000, accuracy: 1)
        XCTAssertEqual(Grids.plusCode(LatLon(47.365590, 8.524997)), "8FVC9G8F+6X")
        XCTAssertEqual(Grids.plusCode(LatLon(20.3700625, 2.7821875)), "7FG49QCJ+2V")
        XCTAssertEqual(Grids.plusCode(LatLon(-41.2730625, 174.7859375)), "4VCPPQGP+Q9")
        XCTAssertLessThan(Geodesy.quick(LatLon.parse("8FVC9G8F+6X")!, LatLon(47.365590, 8.524997)), 15)
        XCTAssertNil(Grids.fromPlusCode("9G8F+6X"))
        XCTAssertTrue(Sun.on(.of(2026, 6, 21), LatLon(70.0, 25.0)).alwaysUp)
        XCTAssertFalse(Sun.on(.of(2026, 12, 21), LatLon(70.0, 25.0)).alwaysUp)
        XCTAssertNil(Sun.on(.of(2026, 12, 21), LatLon(70.0, 25.0)).rise)
        let day = Sun.on(.of(2026, 12, 17), point)
        // In the west of France a week before Christmas: up towards a quarter to nine, down a little after five.
        XCTAssertEqual(day.rise?.atZone(.of("Europe/Paris")!).hour, 8)
        XCTAssertEqual(day.set?.atZone(.of("Europe/Paris")!).hour, 17)
    }

    func testTilesAlongAWay() {
        let line = [LatLon(46.118, -0.43), LatLon(46.30, -0.10)]
        let tiles = Mercator.along(line, 11, 1_500.0)
        XCTAssertEqual(tiles.first, Mercator.tile(line[0], 11))
        XCTAssertEqual(Set(tiles).count, tiles.count)
        let tile = Mercator.tile(line[0], 11)
        XCTAssertEqual(Mercator.tile(tile.bounds.center, 11), tile)
        XCTAssertTrue(Mercator.over(tile.bounds, 12).count >= 4)
    }
}
