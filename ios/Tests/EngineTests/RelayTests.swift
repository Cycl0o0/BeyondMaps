import XCTest
@testable import Engine

/// A build that names a site (`relay` in local.properties) asks the services that want a key through it. Every client is
/// driven here, with nothing sent.
final class RelayTests: XCTestCase {
    private let site = "https://maps.example.org"
    private let from = LatLon(46.11799, -0.42984)

    private func refused(_ status: Int, _ said: String, _ log: @escaping (String) -> Void = { _ in }) async -> Failure? {
        let http = Unsent { _ in (status, said) }.http(Doors(site, log: log))
        do {
            _ = try await http.json("Yelp", Http.get("https://api.yelp.com/v3/businesses/search", ["term": "café"], headers: ["Authorization": "Bearer \(Doors.KEY)"]))
            return nil
        } catch {
            return (error as? ServiceException)?.failure
        }
    }

    func testWhatTheSiteRefusesIsSaidInTheAppsOwnTerms() async {
        var answer = await refused(200, "{}")
        XCTAssertNil(answer)
        let expected: [(Int, String, Failure)] = [
            (503, #"{"error":"no_key"}"#, .NoKey),
            (429, #"{"error":"over_allowance"}"#, .OverAllowance),
            (429, #"{"error":"over_day"}"#, .OverDay),
            (429, #"{"error":"too_many_requests"}"#, .RateLimited),
            (504, #"{"error":"timeout"}"#, .Timeout),
            (504, #"{"error":"unreachable"}"#, .Offline),
            (403, #"{"error":"wrong_origin"}"#, .Forbidden),
            (413, #"{"error":"body_too_large"}"#, .BadRequest),
            // What the service itself refused comes inside the site's answer: as if it had answered the app.
            (502, #"{"error":"refused","status":401,"detail":"Invalid key"}"#, .KeyRefused),
            (502, #"{"error":"refused","status":404,"detail":""}"#, .NotFound),
            (502, #"{"error":"refused","status":429,"detail":"slow down"}"#, .RateLimited),
            (502, #"{"error":"refused"}"#, .ServerError),
            // A site open to all says no more of a refusal than its number.
            (502, #"{"error":"refused","status":429}"#, .RateLimited),
            (502, #"{"error":"refused","status":401}"#, .KeyRefused),
        ]
        for (status, said, failure) in expected {
            answer = await refused(status, said)
            XCTAssertEqual(answer, failure, said)
        }
        // What no rule of the site knows is a fault of the app's, and written down.
        var logged = [String]()
        for (status, said) in [(404, #"{"error":"not_found"}"#), (405, #"{"error":"method_not_allowed"}"#), (400, #"{"error":"unknown_parameter"}"#)] {
            answer = await refused(status, said) { logged.append($0) }
            XCTAssertEqual(answer, .BadRequest, said)
        }
        XCTAssertEqual(logged.count, 3)
        // Another fault it finds in a request is the service's to name, as it would have.
        answer = await refused(400, #"{"error":"bad_json"}"#) { logged.append($0) }
        XCTAssertEqual(answer, .BadRequest)
        XCTAssertEqual(logged.count, 3)
    }

    func testThePicturesOfAPlaceAreAskedOfTheSite() async throws {
        let picture = "/api/photo/0123456789abcdefghijkl/aHR0cHM6Ly9leGFtcGxlLm9yZy9jYWZlLmpwZw"
        let http = Unsent { _ in (200, #"{"photos":[{"url":"\#(picture)"}],"businesses":[{"image_url":"\#(picture)"}]}"#) }.http(Doors(site) { _ in })
        let yelp = try await http.json("Yelp", Http.get("https://api.yelp.com/v3/businesses/search", ["term": "café"], headers: ["Authorization": "Bearer \(Doors.KEY)"]))
        XCTAssertEqual(yelp["businesses"][0]["image_url"].content, "\(site)\(picture)")
    }

    func testWhatWantsNoKeyAndMapboxsOwnMapAreAskedAsTheyAre() async throws {
        let wire = Unsent()
        let http = wire.http(Doors(site) { _ in })
        _ = try await http.text("Transitous", Http.get("https://api.transitous.org/api/v6/plan", ["fromPlace": from.latLon()]))
        _ = try await http.text("Valhalla", Http.post("https://valhalla1.openstreetmap.de/route", ["costing": "auto"]))
        // The map the phone keeps for the days without a network is read with the build's own token.
        _ = try await http.text("Mapbox", Http.get("https://api.mapbox.com/styles/v1/mapbox/standard", ["access_token": "pk.of-the-build"]))
        _ = try await http.text("site", Http.get("\(site)/api/v1/usage"))
        XCTAssertEqual(wire.asked.map { $0.url.host }, ["api.transitous.org", "valhalla1.openstreetmap.de", "api.mapbox.com", "maps.example.org"])
        XCTAssertEqual(wire.asked[2].url.queryParameter("access_token"), "pk.of-the-build")
        XCTAssertEqual(wire.asked[1].method, "POST")
        XCTAssertEqual(wire.asked[1].body.map { String(decoding: $0, as: UTF8.self) }, #"{"costing":"auto"}"#)
        // The word that stands for a key means nothing to a service: it is not sent to one.
        do {
            _ = try await http.text("Mapbox", Http.get("https://api.mapbox.com/styles/v1/mapbox/standard", ["access_token": Doors.KEY]))
            XCTFail("what stands for a key left for Mapbox")
        } catch {
            XCTAssertEqual((error as? ServiceException)?.failure, .NoKey)
        }
        XCTAssertEqual(wire.asked.count, 4)
    }

    func testWhatGoesThroughTheSiteLeavesWithoutItsKey() async throws {
        let wire = Unsent()
        let http = wire.http(Doors(site) { _ in })
        _ = try await http.text("TomTom", Http.get("https://api.tomtom.com/search/2/search/caf%C3%A9.json", ["key": Doors.KEY, "limit": "5", "lat": "46.117990"]))
        _ = try await http.text("HERE", Http.get("https://autosuggest.search.hereapi.com/v1/autosuggest", ["q": "caf", "apiKey": Doors.KEY]))
        _ = try await http.text("Esri", Http.get("https://geocode-api.arcgis.com/arcgis/rest/services/World/GeocodeServer/suggest", ["text": "3 rue des", "f": "json", "token": Doors.KEY]))
        _ = try await http.text("xAI", Http.post("https://api.x.ai/v1/responses", ["model": "grok"], headers: ["Authorization": "Bearer \(Doors.KEY)"]))
        XCTAssertEqual(wire.asked.map { $0.url.absoluteString }, [
            "\(site)/api/maps/tomtom/search/2/search/caf%C3%A9.json?limit=5&lat=46.117990",
            "\(site)/api/maps/here/autosuggest?q=caf",
            "\(site)/api/maps/esri/suggest?text=3%20rue%20des&f=json",
            "\(site)/api/maps/grok/v1/responses",
        ])
        for request in wire.asked {
            XCTAssertFalse(request.url.absoluteString.contains(Doors.KEY) || request.headers.values.contains { $0.contains(Doors.KEY) })
            for name in ["Authorization", "X-API-Key", "X-Esri-Authorization", "TomTom-Api-Key", "Origin"] { XCTAssertNil(request.header(name), name) }
        }
        XCTAssertEqual(wire.asked[3].header("Content-Type"), "application/json; charset=utf-8")
    }

    func testAServiceTheSiteDoesNotListIsNoLongerAsked() async throws {
        let doors = Doors(site) { _ in }
        let wire = Unsent { request in (200, request.url.encodedPath == "/api/v1/services" ? #"{"services":["mapbox","yelp","elsewhere"]}"# : "{}") }
        let http = wire.http(doors)
        let kept = Memory()
        var now = 1_800_000_000_000
        let said = Site(http, doors, kept) { now }
        // Before the site has said anything, all of them are tried.
        XCTAssertEqual(said.has, Set(Door.allCases))
        XCTAssertNil(doors.open)
        try await said.ask()
        XCTAssertEqual(doors.open, [.Mapbox, .Yelp])
        do {
            _ = try await http.json("AccuWeather", Http.get("https://dataservice.accuweather.com/locations/v1/cities/geoposition/search", ["apikey": Doors.KEY, "q": from.latLon()]))
            XCTFail("the weather was asked of a site that has no key for it")
        } catch {
            XCTAssertEqual((error as? ServiceException)?.failure, .NoKey)
        }
        XCTAssertEqual(wire.asked.map { $0.url.encodedPath }, ["/api/v1/services"])
        // Kept for the next time the app starts: its services are made with it.
        let next = Doors(site) { _ in }
        XCTAssertEqual(Site(http, next, kept) { now }.has, [.Mapbox, .Yelp])
        XCTAssertEqual(next.open, [.Mapbox, .Yelp])
        // Once a day: that seldom changes.
        try await said.ask()
        now += 25 * 60 * 60 * 1000
        try await said.ask()
        XCTAssertEqual(wire.asked.count, 2)
    }

    func testWhatTheSiteHasTakenIsReadByTheNamesOfTheProducts() async throws {
        let usage = """
            {"products":[
            {"product":"MapboxSearch","source":"Mapbox","used":12,"cap":15000,"once":false},
            {"product":"MapboxMaps","source":"Mapbox","used":3,"cap":15000,"once":false},
            {"product":"TripadvisorContent","source":"Tripadvisor","used":40,"cap":300,"once":true},
            {"product":"Grok","source":"xAI","used":2,"cap":null,"once":false}]}
            """
        let doors = Doors(site) { _ in }
        let wire = Unsent { _ in (200, usage) }
        let taken = try await Site(wire.http(doors), doors, nil).taken()
        XCTAssertEqual(wire.asked.map { $0.url.encodedPath }, ["/api/v1/usage"])
        // The map of the web version is not something the phone counts.
        XCTAssertEqual(taken, [Taken(product: .MapboxSearch, used: 12, cap: 15_000), Taken(product: .TripadvisorContent, used: 40, cap: 300), Taken(product: .Grok, used: 2, cap: nil)])
    }

    func testTheTilesTheMapFetchesByItselfComeFromTheSiteWithoutAKey() {
        let doors = Doors("\(site)/") { _ in }
        XCTAssertEqual(doors.tiles("https://api.tomtom.com/maps/orbis/traffic/flow/vector/tile/{z}/{x}/{y}?apiVersion=2&key=\(Doors.KEY)"), "\(site)/api/maps/tomtom/maps/orbis/traffic/flow/vector/tile/{z}/{x}/{y}?apiVersion=2")
        XCTAssertEqual(doors.tiles("https://vector.hereapi.com/v2/vectortiles/base/mc/{z}/{x}/{y}/omv?content=transit&apiKey=\(Doors.KEY)"), "\(site)/api/maps/here/omv/{z}/{x}/{y}?content=transit")
        // Mapbox's own map is its SDK's business.
        XCTAssertEqual(doors.tiles("https://api.mapbox.com/styles/v1/mapbox/standard"), "https://api.mapbox.com/styles/v1/mapbox/standard")
        XCTAssertTrue(doors.at("https://maps.example.org/api/photo/x"))
        XCTAssertTrue(doors.at("https://maps.example.org:443/"))
        XCTAssertFalse(doors.at("https://maps.example.org:8443/"))
        XCTAssertFalse(doors.at("https://maps.example.org.elsewhere.test/"))
        XCTAssertFalse(doors.at("not an address"))
        XCTAssertEqual(doors.host, "maps.example.org")
    }

    func testTheAppSaysItsNameAndItsVersion() async throws {
        let wire = Unsent()
        _ = try await wire.http().text("Transitous", Http.get("https://api.transitous.org/api/v6/plan"))
        XCTAssertEqual(wire.asked.first?.header("User-Agent"), Http.USER_AGENT)
        XCTAssertTrue(Http.USER_AGENT.hasPrefix("BeyondMaps/\(BuildConfig.VERSION_NAME) (iOS)"), Http.USER_AGENT)
    }

    func testAnswersAreSaidInCommonTerms() async throws {
        func failure(_ status: Int, _ body: String = "{}", secret: String = "") async -> ServiceException? {
            do {
                _ = try await Unsent { _ in (status, body) }.http().json("Somewhere", Http.get("https://example.org/x", ["key": secret]), secret: secret)
                return nil
            } catch {
                return error as? ServiceException
            }
        }
        var e = await failure(200)
        XCTAssertNil(e)
        for (status, expected) in [(401, Failure.KeyRefused), (498, .KeyRefused), (403, .Forbidden), (404, .NotFound), (429, .RateLimited), (400, .BadRequest), (418, .BadRequest), (500, .ServerError), (302, .ServerError)] {
            e = await failure(status)
            XCTAssertEqual(e?.failure, expected, "\(status)")
        }
        e = await failure(200, "<html>")
        XCTAssertEqual(e?.failure, .BadAnswer)
        // A key is never in a message.
        e = await failure(401, "the key  s3cr3t-key\n is not\tknown", secret: "s3cr3t-key")
        XCTAssertEqual(e?.message, "Somewhere: KeyRefused (HTTP 401 the key … is not known)")
    }

    func testAddressesAreWrittenAsTheServicesReadThem() {
        let asked = Http.get("https://example.org/a/b", ["q": "café des sélénites & co", "at": "46.117990,-0.429840", "none": nil, "plus": "a+b=c/d", "ok": "A-z_0.9*~"])
        XCTAssertEqual(asked.url.absoluteString, "https://example.org/a/b?q=caf%C3%A9%20des%20s%C3%A9l%C3%A9nites%20%26%20co&at=46.117990%2C-0.429840&plus=a%2Bb%3Dc%2Fd&ok=A-z_0.9*%7E")
        XCTAssertEqual(asked.url.queryParameter("q"), "café des sélénites & co")
        XCTAssertEqual(Http.get("https://example.org/a?x=1", ["y": "2"]).url.absoluteString, "https://example.org/a?x=1&y=2")
        var query: Query = ["a": "1", "b": "2"]
        query["a"] = "3"
        query["c"] = "4"
        XCTAssertEqual((query + ["b": nil, "d": "5"]).encoded, "a=3&c=4&d=5")
        XCTAssertEqual(Http.segment("Café/Bar ?"), "Caf%C3%A9%2FBar%20%3F")
    }
}
