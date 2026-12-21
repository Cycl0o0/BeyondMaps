import XCTest
@testable import Engine

/// What is told of a point: the church square of Sainte-Lune, a town that does not exist (testdata/README.md).
final class PointTests: XCTestCase {
    private let point = LatLon(46.11799, -0.42984)

    func testGrids() throws {
        let (e, n) = Mercator.meters(point)
        XCTAssertEqual(e, -47_849.6, accuracy: 0.1)
        XCTAssertEqual(n, 5_799_277.4, accuracy: 0.1)
        XCTAssertEqual(Mercator.tile(point, 16).description, "16/32689/23284")
        XCTAssertEqual(Mercator.metersPerPixel(point.lat, 16.0), 1.66, accuracy: 0.01)
        let (x, y) = Mercator.world(point)
        XCTAssertTrue(Geodesy.quick(point, Mercator.point(x, y)) < 0.001)

        let eiffel = try XCTUnwrap(Grids.utm(LatLon(48.8582, 2.2945)))
        XCTAssertEqual(eiffel.zone, "31U")
        XCTAssertEqual(eiffel.east, 448_251.9, accuracy: 1.0)
        XCTAssertEqual(eiffel.north, 5_411_932.7, accuracy: 1.0)
        XCTAssertEqual(try XCTUnwrap(Grids.utm(point)).zone, "30T")
        let sydney = try XCTUnwrap(Grids.utm(LatLon(-33.8568, 151.2153)))
        XCTAssertTrue(sydney.zone == "56H" && abs(sydney.north - 6_252_000) < 1_500, "south of the equator")
        XCTAssertNil(Grids.utm(LatLon(-85.0, 0.0)))

        // The origin of the projection, then its constants say where it is on the grid.
        let origin = try XCTUnwrap(Grids.lambert93(LatLon(46.5, 3.0)))
        XCTAssertEqual(origin.east, 700_000.0, accuracy: 0.01)
        XCTAssertEqual(origin.north, 6_600_000.0, accuracy: 0.05)
        XCTAssertNil(Grids.lambert93(LatLon(52.5, 13.4)))
        XCTAssertEqual(origin.written(), "700\u{202F}000\u{00A0}E  6\u{202F}600\u{202F}000\u{00A0}N")

        XCTAssertEqual(Grids.plusCode(LatLon(47.365590, 8.524997)), "8FVC9G8F+6X")
        XCTAssertEqual(Grids.plusCode(LatLon(20.3700625, 2.7821875)), "7FG49QCJ+2V")
        XCTAssertEqual(Grids.plusCode(LatLon(-41.2730625, 174.7859375)), "4VCPPQGP+Q9")
    }

    func testTheSun() throws {
        let paris = try XCTUnwrap(ZoneId.of("Europe/Paris"))
        let day = Sun.on(LocalDate.of(2026, 12, 17), point)
        func minutes(_ i: Instant?) throws -> Int {
            let t = try XCTUnwrap(i).atZone(paris)
            return t.hour * 60 + t.minute
        }
        assertEquals(8 * 60 + 39, try minutes(day.rise), 3)
        assertEquals(17 * 60 + 17, try minutes(day.set), 3)
        XCTAssertTrue(Sun.on(LocalDate.of(2026, 6, 21), LatLon(70.0, 25.0)).alwaysUp)
        XCTAssertFalse(Sun.on(LocalDate.of(2026, 12, 21), LatLon(70.0, 25.0)).alwaysUp)
        XCTAssertNil(Sun.on(LocalDate.of(2026, 12, 21), LatLon(70.0, 25.0)).rise)
    }

    private func assertEquals(_ expected: Int, _ actual: Int, _ within: Int) { XCTAssertTrue(abs(expected - actual) <= within, "expected about \(expected), got \(actual)") }

    private func around(_ service: Service, _ name: String) throws -> [Nearby] {
        let bytes = Testdata.bytes("tiles/\(name).mvt")
        return Surroundings.read(service, try VectorTile.read(bytes, Surroundings.layers(service)), Mercator.tile(point, service == .Esri ? 16 : 17), point, "fr")
    }

    func testWhatIsAroundByEachService() throws {
        let tilequery = PointLookup.read(Testdata.answer("tilequery"), "fr")
        let lists: [(Service, [Nearby])] = [(.Mapbox, tilequery.first), (.Here, try around(.Here, "here")), (.TomTom, try around(.TomTom, "tomtom")), (.Esri, try around(.Esri, "esri"))]
        for (service, list) in lists {
            print("--- \(service)")
            list.forEach { print("  \(String(format: "%5.1f", $0.distance))  \($0.trait) \($0.name ?? "null") (\($0.kind ?? "null")) \($0.heightM.map { "\($0)" } ?? "")") }
            XCTAssertTrue(list.count >= 4, "\(service)")
            XCTAssertEqual(list, list.sortedBy { $0.distance }, "nearest first")
            XCTAssertTrue(list.allSatisfy { $0.distance <= ($0.trait == .Locality ? 1_000.0 : 60.5) }, "\(service): within reach")
            XCTAssertTrue(list.contains { $0.trait == .Road && Surroundings.spelled($0.name!) == "place des eclipses" }, "\(service) knows the square")
        }
        // The highest contour the point is inside of, and ten meters above it.
        XCTAssertEqual(tilequery.second, 40...50)

        let all = Surroundings.merge(lists.map { $0.1 })
        print("--- merged")
        all.forEach { print("  \(String(format: "%5.1f", $0.distance))  \($0.trait) \($0.name ?? "null") (\(MapWords.of($0.kind ?? "", "fr"))) \($0.heightM.map { "\($0)" } ?? "") \($0.by.map(\.rawValue).sorted())") }
        let squares = all.filter { $0.trait == .Road && $0.name!.folded() == "place des eclipses" }
        XCTAssertEqual(squares.count, 1)
        let square = try XCTUnwrap(squares.first)
        XCTAssertEqual(square.by, Set(Service.allCases))
        XCTAssertEqual(all.filter { $0.trait == .Building && $0.here }.map(\.name), ["Collégiale Sainte-Lune"], "one building at the point")
        XCTAssertTrue(all.allSatisfy { abs(Geodesy.quick(point, $0.at!) - $0.distance) < 2 }, "each is where its distance says")
        XCTAssertEqual(all.filter { $0.trait == .Locality }.count, 1, "one locality")
        XCTAssertFalse(all.contains { $0.name?.contains("SIL01") == true }, "no operator's identifier")
        XCTAssertEqual(Surroundings.name("Sillage Sainte-Lune-Parking-Arceau-20417-zidSIL01K4Q"), "Sillage Sainte-Lune-Parking-Arceau")
        XCTAssertEqual(Surroundings.name("Hôtel 1900"), "Hôtel 1900")
        XCTAssertEqual(all.distinctBy { Pair(Pair($0.trait, $0.name?.folded()), $0.kind) }.count, all.count, "nothing twice")
    }

    func testHeightsAreCompared() throws {
        XCTAssertEqual(try XCTUnwrap(PointLookup.meters(0xFF0186AA)), 1.0, accuracy: 1e-9)
        XCTAssertNil(PointLookup.meters(0xFF000000))
        let h = try XCTUnwrap(PointInfo(heights: [.Here: 9.0, .TomTom: 8.2, .Esri: 31.0], band: 0...10).height)
        XCTAssertEqual(h.value, 9.0, accuracy: 0.0)
        XCTAssertEqual(h.agree, [.Mapbox, .Here, .TomTom])
        XCTAssertEqual(Set(h.differ.keys), [.Esri])
        XCTAssertNotNil(PointInfo(band: 10...20).height)
        XCTAssertNil(PointInfo().height)
    }

    func testOneAddressFillsAnother() {
        let a = Address(line: "3 Place des Éclipses", city: "Sainte-Lune").or(Address(line: "autre", postcode: "96100", district: "Haute-Rive"))
        XCTAssertEqual(a, Address(line: "3 Place des Éclipses", postcode: "96100", city: "Sainte-Lune", district: "Haute-Rive"))
    }
}

/// What the review sites answer, in the shape of their real answers; the people and their words are made up.
final class ReviewsTests: XCTestCase {
    private func json(_ text: String) throws -> JSON { try JSON.parse(text) }

    func testYelp() throws {
        let b = try json(#"{"id": "abc", "name": "Le Comptoir des Marées", "image_url": "https://s3-media0.fl.yelpcdn.com/x/o.jpg", "url": "https://www.yelp.fr/biz/x", "review_count": 144, "rating": 3.6, "price": "€€€", "coordinates": {"latitude": 46.11622, "longitude": -0.43185}, "phone": "+33 5 36 49 01 42"}"#)
        let o = try XCTUnwrap(Reviews.yelpOpinion(b))
        XCTAssertEqual(try XCTUnwrap(o.rating), 3.6, accuracy: 0.0)
        XCTAssertEqual(o.count, 144)
        XCTAssertEqual(o.price, "€€€")
        XCTAssertTrue(Agreement.same(Place(name: "Le Comptoir des Marées", position: LatLon(46.1161, -0.4319), kind: .Place, service: nil), try XCTUnwrap(Reviews.yelpPlace(b))))
        XCTAssertNil(Reviews.yelpOpinion(try json(#"{"id": "x", "review_count": 0}"#)), "no review, no opinion")
        let r = Reviews.yelpReviews(try json(#"{"reviews": [{"id": "1", "url": "https://www.yelp.fr/biz/x?hrid=1", "text": "Très bien !\n\nService  rapide...", "rating": 5, "time_created": "2024-02-16 07:44:18", "user": {"name": "Camille T."}}, {"text": ""}], "total": 144}"#))
        XCTAssertEqual(r.count, 1)
        let one = try XCTUnwrap(r.first)
        XCTAssertEqual(one.text, "Très bien !\nService  rapide...")
        XCTAssertEqual(one.date, LocalDate.of(2024, 2, 16))
    }

    func testTripadvisor() throws {
        let d = try json(#"""
            {"id": 9000417, "names": [{"language": "en", "value": "Le Comptoir des Marées", "primary": true}], "status": {"value": "OPEN"}, "coordinates": {"latitude": 46.1161850, "longitude": -0.4318730}, "phone_numbers": [{"value": "+33 5 36 49 01 42", "type": "phone"}],
                "urls": {"tripadvisor": {"main": "https://www.tripadvisor.com/Restaurant_Review-x.html"}}, "price_level": "Mid Range",
                "traveler_ratings": {"overall": {"rating": 3.6, "count": 2471}, "breakdowns": [{"count": 216, "rating": 1}, {"count": 243, "rating": 2}, {"count": 433, "rating": 3}, {"count": 883, "rating": 4}, {"count": 696, "rating": 5}], "subratings": [{"type": "RATE_SERVICE", "rating": 3.6, "type_name": "Service"}]}}
            """#)
        XCTAssertTrue(Agreement.same(Place(name: "Le Comptoir des Marées", position: LatLon(46.1161, -0.4319), kind: .Place, service: nil), try XCTUnwrap(Reviews.tripPlace(d))))
        let o = try XCTUnwrap(Reviews.tripOpinion(d))
        XCTAssertEqual(try XCTUnwrap(o.rating), 3.6, accuracy: 0.0)
        XCTAssertEqual(o.stars.values.sumOf { $0 }, o.count)
        XCTAssertEqual(o.parts, [Pair("Service", 3.6)])
        XCTAssertFalse(o.closed)
        let r = Reviews.tripReviews(try json(#"{"data": [{"id": 1, "publish_ts": "2026-12-06T18:20:04.414Z", "rating": 4, "url": "https://www.tripadvisor.com/r1", "user": {"username": "camille96"}, "title": [{"language": "fr", "value": "Bon moment", "primary": true}], "text": [{"language": "fr", "value": "Cadre agréable.", "primary": true}]}]}"#))
        XCTAssertEqual(r.count, 1)
        let one = try XCTUnwrap(r.first)
        XCTAssertEqual(one.title, "Bon moment")
        XCTAssertEqual(one.date, LocalDate.of(2026, 12, 6))
    }

    func testTheRightPlaceOnTripadvisor() throws {
        func there(_ name: String, _ lat: Double, _ lon: Double) throws -> JSON { try json(#"{"id": 1, "names": [{"value": "\#(name)"}], "coordinates": {"latitude": \#(lat), "longitude": \#(lon)}}"#) }
        func fits(_ name: String, _ kind: Kind, _ other: String, _ metersEast: Double) throws -> Bool {
            let at = Geodesy.destination(LatLon(46.118, -0.43), 90.0, metersEast)
            return Reviews.fit(Place(name: name, position: LatLon(46.118, -0.43), kind: kind, service: nil, address: Address(city: "Sainte-Lune")), try there(other, at.lat, at.lon)) > 0
        }
        // Its names as it writes them: with the town after them, without accents, or shorter than ours.
        XCTAssertTrue(try fits("Le Sextant", .Bar, "Restaurant Le Sextant Sainte-Lune", 5.0))
        XCTAssertTrue(try fits("Astrolabe-Sainte-Lune le Grand Hôtel", .Hotel, "Astrolabe Sainte Lune Le Grand Hotel", 1.0))
        XCTAssertTrue(try fits("Chapelle Saint-Elme", .Worship, "Chapelle Saint-Elme Sainte-Lune", 14.0))
        XCTAssertTrue(try fits("Zodiaque St Hélier", .Cinema, "Zodiaque", 11.0))
        XCTAssertTrue(try fits("Jardin du Cloître", .Park, "Jardin du Cloître Sainte-Lune", 227.0))
        XCTAssertFalse(try fits("Musée du Cadran", .Culture, "Chasse Au Trésor Musée Du Cadran", 8.0), "a game in the museum")
        XCTAssertFalse(try fits("Jardin du Cloître", .Park, "Les Lucioles Jardin du Cloître", 572.0), "a restaurant by the park")
        XCTAssertFalse(try fits("Au Croissant de Lune", .Bakery, "Au Croissant De Lune", 490.0), "another shop of the chain")
        XCTAssertFalse(try fits("Au Croissant de Lune", .Bakery, "L'Heure Bleue Café", 29.0), "a neighbour")
    }

    func testAnAllowanceGivenOnceDoesNotComeBack() throws {
        var month = YearMonth.of(2026, 12)
        let quota = Quota(Memory()) { month }
        for _ in 0..<quota.left(.TripadvisorContent) { try quota.spend(.TripadvisorContent) }
        try quota.spend(.MapboxSearch, 10)
        XCTAssertEqual(quota.left(.TripadvisorContent), 0)
        XCTAssertThrowsError(try quota.spend(.TripadvisorContent))
        // A new month gives the monthly ones back, not this one.
        month = month.plusMonths(1)
        try quota.spend(.MapboxSearch)
        XCTAssertEqual(quota.used.value[.MapboxSearch], 1)
        XCTAssertEqual(quota.left(.TripadvisorContent), 0)
    }
}
