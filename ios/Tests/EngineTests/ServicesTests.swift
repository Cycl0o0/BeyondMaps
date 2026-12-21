import XCTest
@testable import Engine

/// Reading what the services answer: answers made up in the format of each, in a town that does not exist (testdata/README.md).
final class ServicesTests: XCTestCase {
    private let mapbox = Testdata.answer("mapbox_forward")["features"].list.compactMap(MapboxPlaces.place)
    private let here = Testdata.answer("here_discover")["items"].list.compactMap(HerePlaces.place)
    private let tomtom = Testdata.answer("tomtom_discover")["results"].list.compactMap(TomTomPlaces.place)
    private let esri = Testdata.answer("esri_find")["candidates"].list.compactMap { EsriPlaces.place($0["attributes"], $0["location"], $0["address"].str) }

    func testOneRestaurantFourServices() throws {
        for list in [mapbox, here, tomtom, esri] {
            let p = try XCTUnwrap(list.first)
            XCTAssertEqual(p.name, "Le Comptoir des Marées")
            XCTAssertEqual(p.address.number, "14")
            XCTAssertEqual(p.address.postcode, "96100")
            XCTAssertEqual(p.address.city, "Sainte-Lune")
            XCTAssertEqual(p.kind, .Food, "\(String(describing: p.service))")
            let at = try XCTUnwrap(p.where)
            XCTAssertFalse(at.hasPrefix("Le Comptoir"), "\(String(describing: p.service)): \(at)")
            XCTAssertTrue(at.contains("Rue des Marées"), "\(String(describing: p.service)): \(at)")
        }
        let merged = Agreement.merge([.Mapbox: mapbox, .Here: here, .TomTom: tomtom, .Esri: esri])
        let found = try XCTUnwrap(merged.first)
        XCTAssertEqual(found.services, Set(Service.allCases))
        // One number, written three ways by the four.
        XCTAssertEqual(Set(found.by.values.map(\.phone)).count, 3)
        XCTAssertTrue(try XCTUnwrap(found.best.phone).filter(\.isNumber).hasSuffix("536490142"))
        XCTAssertEqual(found.best.address.countryCode, "FR")

        let thursday = LocalDate.of(2026, 12, 17).atTime(13, 0, try XCTUnwrap(ZoneId.of("Europe/Paris")))
        let facts = Facts(found.by, now: thursday)
        XCTAssertEqual(facts.position?.agree, Set(Service.allCases))
        XCTAssertTrue((facts.address?.agree.count ?? 0) >= 3, "\(String(describing: facts.address))")
        // The services do not agree on when it opens: the disagreement is kept, not hidden.
        let hours = try XCTUnwrap(facts.hours)
        XCTAssertFalse(hours.differ.isEmpty, "\(hours)")
        XCTAssertEqual(tomtom.first?.hours?.ranges(.THURSDAY), ["12:00–14:00", "19:15–22:00"])
        XCTAssertEqual(mapbox.first?.hours?.ranges(.THURSDAY), ["12:00–22:00"])
    }

    func testAddressesAtAPoint() throws {
        let all: [Service: Place] = [
            .Mapbox: try XCTUnwrap(Testdata.answer("mapbox_reverse")["features"].list.lazy.compactMap(MapboxPlaces.place).first),
            .Here: try XCTUnwrap(Testdata.answer("here_reverse")["items"].list.lazy.compactMap(HerePlaces.place).first),
            .TomTom: try XCTUnwrap(Testdata.answer("tomtom_reverse")["results"].list.lazy.compactMap(TomTomPlaces.place).first),
            .Esri: try XCTUnwrap(EsriPlaces.place(Testdata.answer("esri_reverse")["address"], Testdata.answer("esri_reverse")["location"], nil)),
        ]
        for (s, p) in all {
            XCTAssertTrue(p.kind.isAddress, "\(s): \(p)")
            XCTAssertEqual(p.address.city, "Sainte-Lune", "\(s)")
            XCTAssertNotNil(p.address.line, "\(s): \(p)")
            XCTAssertTrue(!p.name.trimmingCharacters(in: .whitespaces).isEmpty && !p.name.contains("96100"), "\(s): \(p.name)")
        }
        XCTAssertNotNil(Facts(all).address)
    }

    func testSuggestionsWhileTyping() {
        let items = Testdata.answer("here_autosuggest")["items"].list.compactMap(HerePlaces.place)
        XCTAssertTrue(items.count >= 5)
        XCTAssertTrue(items.allSatisfy { $0.name.hasPrefix("Croq'Lune") })
        // One of the eight is the car park of one of the snack bars.
        XCTAssertEqual(items.map(\.kind).distinct(), [.Food, .Parking])
        XCTAssertTrue(items.filter { $0.hours != nil }.count >= 4)
    }

    func testADriveWithMapbox() throws {
        let route = try XCTUnwrap(try MapboxDirections.parse(Testdata.text("answers/mapbox_drive.json"), "https://example", .Drive).first)
        XCTAssertTrue(route.distanceM > 20_000 && route.durationS > 900)
        XCTAssertEqual(route.steps.first?.maneuver.type, "depart")
        XCTAssertEqual(route.steps.last?.maneuver.type, "arrive")
        XCTAssertTrue(route.steps.dropFirst().allSatisfy { $0.road != nil })
        XCTAssertTrue(route.steps.contains { $0.prompts.count >= 2 })
        XCTAssertTrue(route.steps.contains { s in s.lanes.count >= 2 && s.lanes.contains { $0.use != nil } && s.lanes.contains { $0.use == nil } }, "lanes")
        XCTAssertTrue(!route.congestion.isEmpty && route.congestion.last?.to == route.geometry.count - 1, "congestion")
        XCTAssertTrue(route.limits.contains { $0.value == 90 } && route.limits.contains { (30.0...50.0).contains($0.value) }, "limits")
        XCTAssertEqual(Geodesy.length(route.geometry), route.distanceM, accuracy: route.distanceM * 0.01)
    }

    func testADriveWithHere() throws {
        let route = try XCTUnwrap(try HereRouting.parse(Testdata.answer("here_drive"), .Drive).first)
        let toll = try XCTUnwrap(route.toll)
        XCTAssertTrue(toll.amount > 20 && toll.currency == "EUR")
        XCTAssertTrue(route.hasToll)
        XCTAssertTrue(route.limits.contains { $0.value == 130 })
        XCTAssertFalse(route.steps.contains { $0.instruction.hasSuffix("km.") })
        XCTAssertTrue(route.summary.contains("A97"))
    }

    func testARideWithValhalla() throws {
        let route = try XCTUnwrap(try ValhallaRouting.parse(Testdata.answer("valhalla_bike"), .Cycle).first)
        XCTAssertTrue((1_500.0...4_000.0).contains(route.distanceM))
        XCTAssertEqual(Geodesy.length(route.geometry), route.distanceM, accuracy: route.distanceM * 0.02)
        XCTAssertEqual(route.steps.last?.maneuver.type, "arrive")
    }

    private struct Words: TransitWords {
        func walkTo(_ place: String) -> String { "Walk to \(place)" }
        func take(_ line: String, _ towards: String?, _ from: String) -> String { "Take \(line) towards \(towards ?? "null") at \(from)" }
        func arriveAt(_ place: String) -> String { "Arrive at \(place)" }
        let start = "start"
        let destination = "destination"
    }

    func testPublicTransport() throws {
        let routes = Transitous.itineraries(Testdata.answer("transit_plan"), Words())
        XCTAssertTrue(routes.count >= 3)
        for r in routes {
            XCTAssertEqual(r.legs.first!.mode, "WALK")
            XCTAssertEqual(r.legs.last!.to.name, "destination")
            XCTAssertTrue(r.arrival! > r.departure!)
            XCTAssertEqual(r.steps.count, r.legs.count + 1)
        }
        let tram = try XCTUnwrap(routes.first?.legs.first { !$0.isWalk })
        XCTAssertEqual(tram.kind, .Tram)
        XCTAssertNotNil(tram.color)
        XCTAssertTrue(!tram.stops.isEmpty)

        let departures = Transitous.departures(Testdata.answer("transit_departures"))
        XCTAssertTrue((10...30).contains(departures.count))
        XCTAssertTrue(departures.zipWithNext().allSatisfy { a, b in a.time <= b.time })
        // The same tram, published by two feeds, is listed once.
        let keys = departures.map { [$0.line, $0.headsign, $0.scheduled, $0.stop.name] as [AnyHashable?] }
        XCTAssertEqual(Set(keys).count, keys.count)
    }

    func testNamesOfTheSamePlace() {
        func p(_ name: String, _ kind: Kind, lat: Double = 46.118, phone: String? = nil, service: Service = .Here) -> Place {
            Place(name: name, position: LatLon(lat, -0.43), kind: kind, service: service, phone: phone)
        }
        XCTAssertTrue(Agreement.same(p("E.SOLSTICE Relais Sainte-Lune", .Fuel), p("Solstice", .Fuel)))
        XCTAssertTrue(Agreement.same(p("Café de l'Hôtel", .Cafe), p("cafe hotel", .Food)))
        XCTAssertTrue(Agreement.same(p("Chez Zoé", .Food, phone: "+33 5 36 49 01 42"), p("Le Bistrot", .Food, phone: "0536490142")))
        XCTAssertFalse(Agreement.same(p("Gare de Sainte-Lune", .Rail), p("Parking Gare de Sainte Lune", .Parking)))
        XCTAssertFalse(Agreement.same(p("Croq'Lune", .Food), p("Croq'Lune", .Food, lat: 46.128)))
        XCTAssertFalse(Agreement.same(p("Pharmacie des Trois-Comètes", .Pharmacy), p("Pharmacie de la Collégiale", .Pharmacy)))
    }

    /// One language it does not know, and Tripadvisor refuses the whole request: this is the list its refusal gives.
    func testTripadvisorIsAskedInALanguageItKnows() {
        let known = ("ar, ar-EG, da-DK, de-AT, de-CH, de-DE, el-GR, en-AU, en-CA, en-HK, en-IE, en-IN, en-MY, en-NZ, en-PH, en-SG, en-UK, en-US, en-ZA, es-AR, es-CL, es-CO, es-ES, es-MX, es-PE, es-VE, " +
            "fi, fr-BE, fr-CA, fr-CH, fr-FR, he-IL, hu, id-ID, it-CH, it-IT, ja-JP, ko-KR, nl-BE, nl-NL, no-NO, pl, pt-BR, pt-PT, ru-RU, sv-SE, th-TH, tr-TR, vi-VN, zh, zh-CN, zh-HK, zh-TW").components(separatedBy: ", ")
        for language in ["fr", "en", "de", ""] { XCTAssertTrue(known.contains(Reviews.tripLocale(language)), language) }
    }

    func testErrorsAreNamedAndKeysLeftOut() {
        let e = Http.failure("Esri", 498, "token abcdefgh is invalid", "abcdefgh")
        XCTAssertEqual(e.failure, .KeyRefused)
        XCTAssertFalse(e.message.contains("abcdefgh"))
        XCTAssertEqual(Http.failure("HERE", 429, "", "").failure, .RateLimited)
        XCTAssertThrowsError(try checked(JSON.parse(#"{"error":{"code":498,"message":"Invalid Token","details":[]}}"#))) { XCTAssertEqual(($0 as? ServiceException)?.failure, .KeyRefused) }
    }

    func testStaysWithinTheFreeAllowance() throws {
        let quota = Quota(nil) { YearMonth.of(2026, 12) }
        let free = Product.HereImport.free!
        try quota.spend(.HereImport, free * 95 / 100)
        XCTAssertThrowsError(try quota.spend(.HereImport)) { XCTAssertEqual(($0 as? ServiceException)?.failure, .OverAllowance) }
        quota.stayFree = false
        try quota.spend(.HereImport)
        XCTAssertEqual(quota.used.value[.HereImport], free * 95 / 100 + 1)
        XCTAssertNoThrow(try Quota(nil).spend(.Transitous, 1_000_000))
    }

    /// An allowance given once for life: what was spent of it before the app counted is counted too.
    func testCountsWhatWasSpentBefore() throws {
        let quota = Quota(nil)
        let product = Product.TripadvisorContent
        XCTAssertEqual(quota.left(product), 950 - product.before)
        try quota.spend(product, 3)
        quota.refund(product, 2)
        XCTAssertEqual(quota.left(product), 949 - product.before)
        quota.refund(product, 10)
        XCTAssertEqual(quota.used.value[product], product.before)
    }
}
