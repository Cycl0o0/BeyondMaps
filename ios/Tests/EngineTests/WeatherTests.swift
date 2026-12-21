import XCTest
@testable import Engine

/// The weather. The answers read here have AccuWeather's shape, with a place and figures made up for these tests: its
/// terms let its own data be kept two weeks, and a test stays longer than that.
final class WeatherTests: XCTestCase {
    private static func text(_ name: String) -> String { Testdata.text("answers/accuweather_\(name).json") }
    private func json(_ name: String) -> JSON { try! JSON.parse(WeatherTests.text(name)) }

    /// 2026-12-19 at 08:00 in Paris.
    private let eight = Instant.ofEpochSecond(1_797_663_600)
    private func at(_ hours: Double) -> Instant { eight.plusSeconds((hours * 3600).toLong()) }

    private lazy var hours = json("hours").list.compactMap(Weather.hour)
    private lazy var days = Weather.outlook(json("days"))!.days

    // ----- What the app decides -----

    func testAPlaceIsNamedWithItsTown() throws {
        let place = Weather.place(json("place"))!
        XCTAssertEqual(place, WeatherPlace(key: "9000001", name: "Vieux-Port", city: "Sainte-Lune", area: "Haute-Rive", country: "France", zone: "Europe/Paris"))
        // The town, not the part of it the middle of the square falls in.
        XCTAssertEqual(place.label, "Sainte-Lune")
        XCTAssertEqual(place.copy { $0.city = nil }.label, "Vieux-Port, Haute-Rive")
        XCTAssertEqual(place.copy { $0.city = nil; $0.area = nil }.label, "Vieux-Port")
        // A town that bears the name of what is around it is said once.
        XCTAssertEqual(place.copy { $0.name = "Paris"; $0.city = nil; $0.area = "Paris" }.label, "Paris")
        XCTAssertNil(Weather.place(try JSON.parse("null")))
        XCTAssertNil(Weather.place(try JSON.parse(#"{"LocalizedName":"Nowhere"}"#)))
    }

    func testNowIsReadInThePersonsUnits() {
        let metric = Weather.now(json("now")[0], imperial: false)!
        XCTAssertEqual(metric.at, eight.plusSeconds(21 * 60))
        XCTAssertEqual(metric.text, "Averses")
        XCTAssertEqual(metric.icon, 12)
        XCTAssertFalse(metric.daylight)
        XCTAssertEqual(metric.temperature, Reading(7.4, "C"))
        XCTAssertEqual(metric.feels!.degrees, "0°")
        XCTAssertEqual(metric.humidity, 88)
        XCTAssertEqual(metric.wind!.speed, Reading(18.5, "km/h"))
        XCTAssertEqual(metric.wind!.from, "OSO")
        XCTAssertEqual(metric.wind!.degrees, 248)
        XCTAssertEqual(metric.gust, Reading(33.3, "km/h"))
        XCTAssertEqual(metric.uv, 0)
        XCTAssertEqual(metric.uvText, "Minimum")
        XCTAssertEqual(metric.visibility, Reading(8.0, "km"))
        XCTAssertEqual(metric.cloud, 95)
        XCTAssertEqual(metric.pressure, Reading(1004.0, "mb"))
        XCTAssertTrue(metric.link!.hasSuffix("/current-weather/9000001"))

        let imperial = Weather.now(json("now")[0], imperial: true)!
        XCTAssertEqual(imperial.temperature, Reading(45.0, "F"))
        XCTAssertEqual(imperial.wind!.speed, Reading(11.5, "mi/h"))
        XCTAssertEqual(imperial.pressure, Reading(29.65, "inHg"))
        // Its words do not depend on the units.
        XCTAssertEqual(imperial.text, metric.text)
    }

    func testWhatIsMissingIsMissingNotAFailure() throws {
        let bare = try JSON.parse(#"{"EpochTime":1797664860,"WeatherText":"Nuageux","WeatherIcon":7,"Temperature":{"Metric":{"Value":9.0,"Unit":"C"}}}"#)
        let now = Weather.now(bare, imperial: false)!
        XCTAssertEqual(now.temperature.degrees, "9°")
        XCTAssertNil(now.feels)
        XCTAssertNil(now.wind)
        XCTAssertNil(now.humidity)
        XCTAssertNil(now.link)
        // Without a temperature, a sky or an hour, there is nothing to show.
        XCTAssertNil(Weather.now(try JSON.parse(#"{"EpochTime":1797664860,"WeatherText":"Nuageux","WeatherIcon":7}"#), imperial: false))
        XCTAssertNil(Weather.now(try JSON.parse(#"{"WeatherText":"Nuageux","WeatherIcon":7,"Temperature":{"Metric":{"Value":9.0,"Unit":"C"}}}"#), imperial: false))
        // Asked in the other units, the same answer has no figure.
        XCTAssertNil(Weather.now(bare, imperial: true))
    }

    func testTheHoursToCome() {
        // Thirteen in the answer; one lost its temperature.
        XCTAssertEqual(json("hours").list.count, 13)
        XCTAssertEqual(hours.count, 12)
        XCTAssertEqual(hours.first!.at, at(1.0))
        XCTAssertEqual(hours.last!.at, at(12.0))
        XCTAssertEqual(hours.first!.text, "Averses")
        XCTAssertEqual(hours.first!.temperature, Reading(7.6, "C"))
        XCTAssertEqual(hours.first!.chance, 80)
        XCTAssertTrue(hours.first!.daylight)
        XCTAssertFalse(hours.last!.daylight)
        XCTAssertEqual(json("hours_imperial").list.compactMap(Weather.hour).first!.temperature.unit, "F")
    }

    func testTheDaysToCome() throws {
        let outlook = Weather.outlook(json("days"))!
        XCTAssertEqual(outlook.headline, "Averses jusqu'en début d'après-midi")
        XCTAssertEqual(days.count, 5)
        let today = days.first!
        XCTAssertEqual(today.date, LocalDate.of(2026, 12, 19))
        // A day of AccuWeather begins at seven.
        XCTAssertEqual(today.from, at(-1.0))
        XCTAssertEqual(today.low.degrees, "6°")
        XCTAssertEqual(today.high.degrees, "11°")
        XCTAssertEqual(today.day.text, "Averses le matin")
        XCTAssertEqual(today.day.chance, 81)
        XCTAssertEqual(today.night.icon, 35)
        XCTAssertEqual(days[3].low.degrees, "\u{2212}3°")
        XCTAssertEqual(days[3].day.text, "Neige, 2 à 4 cm")
        // Its day until seven in the evening, then its night until the next morning.
        XCTAssertEqual(today.half(at(10.9)), today.day)
        XCTAssertEqual(today.half(at(11.0)), today.night)
        XCTAssertEqual(today.half(at(22.9)), today.night)
        XCTAssertNil(Weather.outlook(try JSON.parse(#"{"Headline":{"Text":"Rien"},"DailyForecasts":[]}"#)))
    }

    func testWhatIsExpectedAtAMoment() {
        // Within an hour: that hour.
        XCTAssertEqual(Forecasts.hour(hours, at(1.0)), hours[0])
        XCTAssertEqual(Forecasts.hour(hours, at(1.99)), hours[0])
        XCTAssertEqual(Forecasts.hour(hours, at(2.0)), hours[1])
        XCTAssertEqual(Forecasts.hour(hours, at(12.99)), hours[11])
        // What is left of the hour before the first is told by the first.
        XCTAssertEqual(Forecasts.hour(hours, at(0.4)), hours[0])
        XCTAssertNil(Forecasts.hour(hours, at(-0.1)))
        XCTAssertNil(Forecasts.hour(hours, at(13.0)))
        XCTAssertNil(Forecasts.hour([], at(1.0)))

        XCTAssertEqual(Forecasts.day(days, at(-1.0)), days[0])
        // After midnight, the night still belongs to the day before.
        XCTAssertEqual(Forecasts.day(days, at(22.5)), days[0])
        XCTAssertEqual(Forecasts.day(days, at(23.0)), days[1])
        XCTAssertNil(Forecasts.day(days, at(-1.1)))
        XCTAssertNil(Forecasts.day(days, at(-1.0 + 5 * 24)))

        // The hours while they reach, then the half of a day, then nothing.
        XCTAssertEqual(Forecasts.expected(hours, days, at(4.5)), .AtHour(hour: hours[3]))
        let tonight = Forecasts.expected(hours, days, at(14.0))!
        guard case .OnDay(let day, let half) = tonight else { return XCTFail("\(tonight)") }
        XCTAssertEqual(day, days[0])
        XCTAssertEqual(half, days[0].night)
        XCTAssertEqual(tonight.chance, 12)
        let snow = Forecasts.expected(hours, days, at(-1.0 + 3 * 24 + 5))!
        guard case .OnDay = snow else { return XCTFail("\(snow)") }
        XCTAssertEqual(snow.icon, 22)
        XCTAssertEqual(snow.text, "Neige, 2 à 4 cm")
        XCTAssertNil(Forecasts.expected(hours, days, at(6.0 * 24)))
        // Without hours, the day answers alone.
        XCTAssertEqual(Forecasts.expected([], days, at(4.5)), .OnDay(day: days[0], half: days[0].day))
    }

    func testWhatIsOverIsNotShown() {
        XCTAssertEqual(Forecasts.ahead(hours, at(1.5)).count, 12)
        XCTAssertEqual(Forecasts.ahead(hours, at(2.0)), hours.drop(1))
        XCTAssertEqual(Forecasts.ahead(hours, at(4.2), 4), hours.drop(3).take(4))
        XCTAssertTrue(Forecasts.ahead(hours, at(13.0)).isEmpty)
        XCTAssertEqual(Forecasts.ahead(days, at(0.0)), days)
        XCTAssertEqual(Forecasts.ahead(days, at(23.0)), days.drop(1))
    }

    // ----- What is asked of AccuWeather, and how often -----

    /// The network, played: every request is noted, and answered from the files or as `refuse` says.
    private final class Wire: Transport {
        var refuse: Int?
        var sea: Bool
        private let lock = NSLock()
        private var kept: [Request] = []

        init(refuse: Int? = nil, sea: Bool = false) {
            self.refuse = refuse
            self.sea = sea
        }

        var asked: [Request] { lock.withLock { kept } }
        var http: Http { Http(self) }

        func send(_ request: Request) async throws -> Response {
            lock.withLock { kept.append(request) }
            let path = request.url.encodedPath
            let metric = request.url.queryParameter("metric") != "false"
            let body =
                if refuse != nil {
                    #"{"detail":"no"}"#
                } else if path.contains("/geoposition/") {
                    sea ? "null" : WeatherTests.text("place")
                } else if path.contains("/currentconditions/") {
                    WeatherTests.text("now")
                } else if path.contains("/hourly/") {
                    WeatherTests.text(metric ? "hours" : "hours_imperial")
                } else {
                    WeatherTests.text(metric ? "days" : "days_imperial")
                }
            return Response(code: refuse ?? 200, headers: ["Content-Type": "application/json"], body: Data(body.utf8))
        }

        var paths: [String] { asked.map { $0.url.encodedPath } }
    }

    private final class World {
        let wire: Wire
        private let key: String
        var time = 1_797_663_600_000
        var language = "fr"
        var imperial = false
        let prefs = Memory()
        let quota = Quota(Memory())

        init(_ wire: Wire, key: String = "kkkk-test-key") {
            self.wire = wire
            self.key = key
        }

        func makeWeather() -> Weather { Weather(wire.http, quota, key, { [unowned self] in language }, { [unowned self] in imperial }, prefs) { [unowned self] in time } }
        lazy var weather = makeWeather()
        var used: Int? { quota.used.value[.AccuWeather] }
    }

    private let centre = LatLon(46.1180, -0.4298)

    private func failure(_ block: () async throws -> Void) async -> Failure? {
        do {
            try await block()
            XCTFail("answered")
        } catch let e as ServiceException {
            return e.failure
        } catch {
            XCTFail("\(error)")
        }
        return nil
    }

    func testAccuWeatherLearnsTheSquareNotThePoint() async throws {
        let w = World(Wire())
        let place = try await w.weather.place(centre)
        XCTAssertEqual(place.name, "Vieux-Port")
        XCTAssertEqual(w.wire.asked.count, 1)
        let request = try XCTUnwrap(w.wire.asked.first)
        XCTAssertEqual(request.url.host, "dataservice.accuweather.com")
        XCTAssertEqual(request.url.scheme, "https")
        XCTAssertEqual(request.url.encodedPath, "/locations/v1/cities/geoposition/search")
        XCTAssertEqual(request.url.queryParameter("q"), "46.125,-0.425")
        XCTAssertFalse(request.url.absoluteString.contains("46.11") || request.url.absoluteString.contains("0.429"), request.url.absoluteString)
        XCTAssertEqual(request.url.queryParameter("language"), "fr-fr")
        // The key goes in a header, never in the address.
        XCTAssertEqual(request.header("Authorization"), "Bearer kkkk-test-key")
        XCTAssertFalse(request.url.absoluteString.contains("kkkk"))
    }

    func testASquareIsAskedOnce() async throws {
        let w = World(Wire())
        let first = try await w.weather.place(centre)
        let again = try await w.weather.place(LatLon(46.1011, -0.4033))
        XCTAssertEqual(again, first)
        XCTAssertEqual(w.wire.asked.count, 1)
        XCTAssertEqual(w.used, 1)
        _ = try await w.weather.place(LatLon(46.2, -0.4298))
        XCTAssertEqual(w.wire.asked.count, 2)
        XCTAssertEqual(w.used, 2)
    }

    func testAPlaceIsKeptThirteenDaysEvenClosed() async throws {
        let w = World(Wire())
        let place = try await w.weather.place(centre)
        // The app starts again: nobody is asked.
        var again = try await w.makeWeather().place(centre)
        XCTAssertEqual(again, place)
        XCTAssertEqual(w.wire.asked.count, 1)
        w.time += 12 * 24 * 3600 * 1000
        again = try await w.makeWeather().place(centre)
        XCTAssertEqual(again, place)
        XCTAssertEqual(w.wire.asked.count, 1)
        // Its terms allow two weeks: after thirteen days it is asked again, and the old answer leaves the phone.
        w.time += 2 * 24 * 3600 * 1000
        let later = w.makeWeather()
        XCTAssertTrue(w.prefs.keys.isEmpty)
        _ = try await later.place(centre)
        XCTAssertEqual(w.wire.asked.count, 2)
        XCTAssertEqual(w.prefs.keys.count, 1)
        // In the other language its name may differ: it is asked for apart.
        w.language = "en"
        _ = try await later.place(centre)
        XCTAssertEqual(w.wire.asked.last?.url.queryParameter("language"), "en-us")
        XCTAssertEqual(w.wire.asked.count, 3)
    }

    func testLookingTwiceCostsOneRequest() async throws {
        let w = World(Wire())
        let place = try await w.weather.place(centre)
        XCTAssertNil(w.weather.known(centre))
        let now = try await w.weather.now(place)
        let again = try await w.weather.now(place)
        XCTAssertEqual(again, now)
        XCTAssertEqual(w.weather.known(LatLon(46.11, -0.41)), Pair(place, now))
        XCTAssertNil(w.weather.known(LatLon(46.2, -0.41)))
        _ = try await w.weather.hours(place)
        _ = try await w.weather.hours(place)
        _ = try await w.weather.days(place)
        _ = try await w.weather.days(place)
        XCTAssertEqual(w.wire.paths, ["/locations/v1/cities/geoposition/search", "/currentconditions/v1/9000001", "/forecasts/v1/hourly/12hour/9000001", "/forecasts/v1/daily/5day/9000001"])
        XCTAssertEqual(w.used, 4)
        XCTAssertEqual(w.wire.asked[1].url.queryParameter("details"), "true")
        XCTAssertEqual(w.wire.asked[2].url.queryParameter("metric"), "true")
        XCTAssertEqual(w.wire.asked[3].url.queryParameter("details"), "true")

        // Twenty minutes later the conditions are asked again; the hours after thirty, the days after sixty.
        w.time += 21 * 60_000
        XCTAssertNil(w.weather.known(centre))
        _ = try await w.weather.now(place)
        _ = try await w.weather.hours(place)
        _ = try await w.weather.days(place)
        XCTAssertEqual(w.wire.asked.count, 5)
        w.time += 10 * 60_000
        _ = try await w.weather.hours(place)
        _ = try await w.weather.days(place)
        XCTAssertEqual(w.wire.asked.count, 6)
        w.time += 30 * 60_000
        _ = try await w.weather.days(place)
        XCTAssertEqual(w.wire.asked.count, 7)
        XCTAssertEqual(w.used, 7)
    }

    func testOtherUnitsAreAnotherAnswer() async throws {
        let w = World(Wire())
        let place = try await w.weather.place(centre)
        var hourly = try await w.weather.hours(place)
        XCTAssertEqual(hourly.first?.temperature.unit, "C")
        var now = try await w.weather.now(place)
        XCTAssertEqual(now.temperature.unit, "C")
        w.imperial = true
        hourly = try await w.weather.hours(place)
        XCTAssertEqual(hourly.first?.temperature.unit, "F")
        XCTAssertEqual(w.wire.asked.last?.url.queryParameter("metric"), "false")
        now = try await w.weather.now(place)
        XCTAssertEqual(now.temperature.unit, "F")
        let outlook = try await w.weather.days(place)
        XCTAssertEqual(outlook.days.first?.high.unit, "F")
        // Back to the first units within the half hour: what was kept still serves.
        w.imperial = false
        let before = w.wire.asked.count
        hourly = try await w.weather.hours(place)
        XCTAssertEqual(hourly.first?.temperature.unit, "C")
        XCTAssertEqual(w.wire.asked.count, before)
    }

    func testARefusalIsNamedAndNotKept() async throws {
        let w = World(Wire())
        let place = try await w.weather.place(centre)
        for (status, named) in [(401, Failure.KeyRefused), (403, .Forbidden), (429, .RateLimited), (503, .ServerError)] {
            w.wire.refuse = status
            let failed = await failure { _ = try await w.weather.now(place) }
            XCTAssertEqual(failed, named)
        }
        // Once it answers again, it is asked again.
        w.wire.refuse = nil
        let now = try await w.weather.now(place)
        XCTAssertEqual(now.text, "Averses")
        XCTAssertEqual(w.wire.asked.count, 6)
        // Each request counted, answered or not.
        XCTAssertEqual(w.used, 6)
    }

    func testWhereAccuWeatherHasNoPlace() async {
        let w = World(Wire(sea: true))
        let failed = await failure { _ = try await w.weather.place(LatLon(40.0, -30.0)) }
        XCTAssertEqual(failed, .NotFound)
        XCTAssertTrue(w.prefs.keys.isEmpty)
    }

    func testWithoutAKeyNobodyIsAsked() async {
        let w = World(Wire(), key: "")
        XCTAssertFalse(w.weather.available)
        let failed = await failure { _ = try await w.weather.place(centre) }
        XCTAssertEqual(failed, .NoKey)
        XCTAssertTrue(w.wire.asked.isEmpty)
        XCTAssertEqual(w.used, 0)
    }

    func testTheMonthsAllowanceIsNotLeft() async throws {
        let w = World(Wire())
        XCTAssertEqual(Product.AccuWeather.free, 15_000)
        try w.quota.spend(.AccuWeather, 14_250)
        let failed = await failure { _ = try await w.weather.place(centre) }
        XCTAssertEqual(failed, .OverAllowance)
        XCTAssertTrue(w.wire.asked.isEmpty)
        // Its owner may choose to go on, and pay.
        w.quota.stayFree = false
        let place = try await w.weather.place(centre)
        XCTAssertEqual(place.name, "Vieux-Port")
    }
}
