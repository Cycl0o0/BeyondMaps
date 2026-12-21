import Foundation

/// AccuWeather: the weather of a place now, hour by hour and day by day. Only what its smallest plan gives is asked for
/// (a place by its position, current conditions, twelve hours, five days), so that the weather stays when the trial ends.
///
/// Its terms shape this class. An answer is kept a while, so that looking twice costs one request: two weeks at most,
/// and only the place's key outlives the app's memory. Nothing is converted or reworded. And nothing of it is handed
/// to anyone else: not to the assistant, which is why no tool of Topo's reads from here.
final class Weather {
    private let http: Http
    private let quota: Quota
    private let key: String
    private let language: () -> String
    private let imperial: () -> Bool
    private let prefs: Prefs?
    private let clock: () -> Int

    var available: Bool { !key.isEmpty }

    private final class Kept<T> {
        let value: T
        let at: Int

        init(_ value: T, _ at: Int) {
            self.value = value
            self.at = at
        }
    }

    /// One request at a time: the map and the card often ask for the same thing at once, and the second finds it kept.
    private let gate = Mutex()

    /// What is kept is also read by `known`, which does not wait at the gate: it is read and changed under this lock.
    private let lock = NSLock()
    private var places: [String: Kept<WeatherPlace>] = [:]
    private var observed: [String: Kept<WeatherNow>] = [:]
    private var hourly: [String: Kept<[WeatherHour]>] = [:]
    private var daily: [String: Kept<Outlook>] = [:]

    init(_ http: Http, _ quota: Quota, _ key: String, _ language: @escaping () -> String, _ imperial: @escaping () -> Bool, _ prefs: Prefs?, _ clock: @escaping () -> Int = currentTimeMillis) {
        self.http = http
        self.quota = quota
        self.key = key
        self.language = language
        self.imperial = imperial
        self.prefs = prefs
        self.clock = clock
        // What is too old to be used is not left on the phone either.
        if let prefs {
            for name in prefs.keys.filter({ $0.hasPrefix(Weather.STORED) && read(prefs.value($0) as? String) == nil }) { prefs.remove(name) }
        }
    }

    /// AccuWeather's names for the two languages of the app.
    private func tongue() -> String { language() == "fr" ? "fr-fr" : "en-us" }

    private func fresh<T>(_ kept: KeyPath<Weather, [String: Kept<T>]>, _ id: String, _ maxAgeMs: Int) -> T? {
        guard let it = lock.withLock({ self[keyPath: kept][id] }), (0..<maxAgeMs).contains(clock() - it.at) else { return nil }
        return it.value
    }

    @discardableResult
    private func keep<T>(_ kept: ReferenceWritableKeyPath<Weather, [String: Kept<T>]>, _ id: String, _ value: T, _ maxAgeMs: Int) -> T {
        let now = clock()
        lock.withLock {
            self[keyPath: kept] = self[keyPath: kept].filter { (0..<maxAgeMs).contains(now - $0.value.at) }
            self[keyPath: kept][id] = Kept(value, now)
        }
        return value
    }

    private func ask(_ path: String, _ query: Query) async throws -> JSON {
        if !available { throw ServiceException(.NoKey, Weather.NAME) }
        try quota.spend(.AccuWeather)
        return try await http.json(Weather.NAME, Http.get("\(Weather.BASE)\(path)", query + ["language": tongue()], headers: ["Authorization": "Bearer \(key)"]), secret: key)
    }

    /// The place AccuWeather has for a point. It is asked for the middle of the point's square, once: its key is kept
    /// for the days its terms allow.
    func place(_ at: LatLon) async throws -> WeatherPlace {
        try await gate.withLock {
            let cell = Forecasts.cell(at)
            let id = "\(cell.lat),\(cell.lon)|\(tongue())"
            if let kept = fresh(\.places, id, Weather.PLACE_MS) { return kept }
            if let stored = read(prefs?.getString(Weather.STORED + id, nil)) {
                lock.withLock { places[id] = stored }
                return stored.value
            }
            guard let it = Weather.place(try await ask("/locations/v1/cities/geoposition/search", ["q": "\(cell.lat),\(cell.lon)"])) else { throw ServiceException(.NotFound, Weather.NAME, "no place") }
            keep(\.places, id, it, Weather.PLACE_MS)
            prefs?.putString(Weather.STORED + id, write(it, clock()))
            return it
        }
    }

    /// What is observed there. Asked again after twenty minutes: AccuWeather itself renews it a few times an hour.
    func now(_ place: WeatherPlace) async throws -> WeatherNow {
        try await gate.withLock {
            let id = id(place)
            if let kept = fresh(\.observed, id, Weather.NOW_MS) { return kept }
            guard let it = Weather.now(try await ask("/currentconditions/v1/\(Http.segment(place.key))", ["details": "true"])[0], imperial: imperial()) else { throw ServiceException(.BadAnswer, Weather.NAME, "no conditions") }
            return keep(\.observed, id, it, Weather.NOW_MS)
        }
    }

    /// The twelve hours to come.
    func hours(_ place: WeatherPlace) async throws -> [WeatherHour] {
        try await gate.withLock {
            let id = id(place)
            if let kept = fresh(\.hourly, id, Weather.HOURS_MS) { return kept }
            let hours = try await ask("/forecasts/v1/hourly/12hour/\(Http.segment(place.key))", ["metric": "\(!imperial())"]).list.compactMap(Weather.hour)
            if hours.isEmpty { throw ServiceException(.BadAnswer, Weather.NAME, "no hours") }
            return keep(\.hourly, id, hours, Weather.HOURS_MS)
        }
    }

    /// Today and the four days after it.
    func days(_ place: WeatherPlace) async throws -> Outlook {
        try await gate.withLock {
            let id = id(place)
            if let kept = fresh(\.daily, id, Weather.DAYS_MS) { return kept }
            guard let it = Weather.outlook(try await ask("/forecasts/v1/daily/5day/\(Http.segment(place.key))", ["metric": "\(!imperial())", "details": "true"])) else { throw ServiceException(.BadAnswer, Weather.NAME, "no days") }
            return keep(\.daily, id, it, Weather.DAYS_MS)
        }
    }

    /// What is already known of a point without asking anyone: what the map may show at once when it comes back there.
    func known(_ at: LatLon) -> Pair<WeatherPlace, WeatherNow>? {
        let cell = Forecasts.cell(at)
        guard let place = fresh(\.places, "\(cell.lat),\(cell.lon)|\(tongue())", Weather.PLACE_MS) else { return nil }
        return fresh(\.observed, id(place), Weather.NOW_MS).map { Pair(place, $0) }
    }

    /// Answers depend on the language and the units they were asked in.
    private func id(_ place: WeatherPlace) -> String { "\(place.key)|\(tongue())|\(imperial() ? "i" : "m")" }

    private func read(_ text: String?) -> Kept<WeatherPlace>? {
        guard let text, let o = try? JSON.parse(text) else { return nil }
        guard let at = o["t"].num?.toLong() else { return nil }
        if !(0..<Weather.PLACE_MS).contains(clock() &- at) { return nil }
        guard let key = o["k"].str, let name = o["n"].str else { return nil }
        return Kept(WeatherPlace(key: key, name: name, city: o["c"].str, area: o["a"].str, country: o["o"].str, zone: o["z"].str), at)
    }

    private func write(_ p: WeatherPlace, _ at: Int) -> String {
        let o: JSON = ["k": JSON(p.key), "n": JSON(p.name), "c": .of(p.city), "a": .of(p.area), "o": .of(p.country), "z": .of(p.zone), "t": JSON(at)]
        return o.toString()
    }

    static let NAME = "AccuWeather"

    /// Where its logo must lead, by its terms.
    static let SITE = "https://www.accuweather.com"
    private static let BASE = "https://dataservice.accuweather.com"
    private static let STORED = "place."

    /// Thirteen days: its terms allow fourteen.
    private static let PLACE_MS = 13 * 24 * 3600 * 1000
    static let NOW_MS = 20 * 60 * 1000
    private static let HOURS_MS = 30 * 60 * 1000
    private static let DAYS_MS = 60 * 60 * 1000

    private static func reading(_ o: JSON?) -> Reading? {
        guard let value = o["Value"].num, let unit = o["Unit"].str else { return nil }
        return Reading(value, unit)
    }

    private static func moment(_ seconds: JSON?, _ text: JSON?) -> Instant? { seconds.num.map { Instant.ofEpochSecond($0.toLong()) } ?? instant(text.str) }

    static func place(_ o: JSON?) -> WeatherPlace? {
        guard let name = o["LocalizedName"].str ?? o["EnglishName"].str else { return nil }
        guard let key = o["Key"].str else { return nil }
        return WeatherPlace(key: key, name: name, city: o["ParentCity"]["LocalizedName"].str, area: o["AdministrativeArea"]["LocalizedName"].str, country: o["Country"]["LocalizedName"].str, zone: o["TimeZone"]["Name"].str)
    }

    /// Current conditions come in both systems of units: the person's is read.
    static func now(_ o: JSON?, imperial: Bool) -> WeatherNow? {
        let system = imperial ? "Imperial" : "Metric"
        let wind = o["Wind"]
        guard let at = moment(o["EpochTime"], o["LocalObservationDateTime"]), let text = o["WeatherText"].str, let icon = o["WeatherIcon"].int, let temperature = reading(o["Temperature"][system]) else { return nil }
        return WeatherNow(
            at: at,
            text: text,
            icon: icon,
            daylight: o["IsDayTime"].bool,
            temperature: temperature,
            feels: reading(o["RealFeelTemperature"][system]),
            humidity: o["RelativeHumidity"].int,
            wind: reading(wind["Speed"][system]).map { WeatherWind(speed: $0, from: wind["Direction"]["Localized"].str, degrees: wind["Direction"]["Degrees"].int) },
            gust: reading(o["WindGust"]["Speed"][system]),
            uv: o["UVIndex"].int,
            uvText: o["UVIndexText"].str,
            visibility: reading(o["Visibility"][system]),
            cloud: o["CloudCover"].int,
            pressure: reading(o["Pressure"][system]),
            link: o["MobileLink"].str ?? o["Link"].str
        )
    }

    static func hour(_ o: JSON?) -> WeatherHour? {
        guard let at = moment(o["EpochDateTime"], o["DateTime"]), let icon = o["WeatherIcon"].int, let text = o["IconPhrase"].str, let temperature = reading(o["Temperature"]) else { return nil }
        return WeatherHour(
            at: at,
            icon: icon,
            text: text,
            daylight: o["IsDaylight"].bool,
            temperature: temperature,
            chance: o["PrecipitationProbability"].int
        )
    }

    private static func half(_ o: JSON?) -> HalfDay? {
        guard let icon = o["Icon"].int, let text = o["ShortPhrase"].str ?? o["IconPhrase"].str else { return nil }
        return HalfDay(icon: icon, text: text, chance: o["PrecipitationProbability"].int)
    }

    static func day(_ o: JSON?) -> WeatherDay? {
        // The day is the one written there, wherever the phone is.
        guard let date = o["Date"].str.flatMap({ LocalDate.parse($0.take(10)) }) else { return nil }
        guard let from = moment(o["EpochDate"], o["Date"]), let low = reading(o["Temperature"]["Minimum"]), let high = reading(o["Temperature"]["Maximum"]), let day = half(o["Day"]), let night = half(o["Night"]) else { return nil }
        return WeatherDay(date: date, from: from, low: low, high: high, day: day, night: night)
    }

    static func outlook(_ o: JSON?) -> Outlook? {
        let days = o["DailyForecasts"].list.compactMap(day)
        if days.isEmpty { return nil }
        return Outlook(headline: o["Headline"]["Text"].str, days: days, link: o["Headline"]["MobileLink"].str ?? o["Headline"]["Link"].str)
    }
}
