import Foundation

// The weather, as AccuWeather gives it. Its figures and its words are shown as they come: only what the app draws
// (which of its own pictures stands for theirs) and what it picks (the hour of an arrival) is decided here.

/// What the sky does, as the app draws it: AccuWeather's forty-four pictures come down to these.
enum Sky: String, CaseIterable, Hashable {
    case Sun, Moon, SunCloud, MoonCloud, Cloud, Fog, Rain, Storm, Snow, Ice, Wind, Hot, Cold

    /// By AccuWeather's picture number, 1 to 44 (9, 10, 27 and 28 are not used); nil for one it never gave.
    static func of(_ icon: Int?) -> Sky? {
        switch icon {
        case 1, 2, 5: .Sun
        case 3, 4, 6: .SunCloud
        case 7, 8: .Cloud
        case 11: .Fog
        case 12, 13, 14, 18, 39, 40: .Rain
        case 15, 16, 17, 41, 42: .Storm
        case 19, 20, 21, 22, 23, 43, 44: .Snow
        case 24, 25, 26, 29: .Ice
        case 30: .Hot
        case 31: .Cold
        case 32: .Wind
        case 33, 34, 37: .Moon
        case 35, 36, 38: .MoonCloud
        default: nil
        }
    }
}

/// A figure with the unit AccuWeather gave it in: the app asks for the person's units, and converts nothing.
struct Reading: Hashable {
    let value: Double
    let unit: String

    init(_ value: Double, _ unit: String) {
        self.value = value
        self.unit = unit
    }

    /// Whole degrees, as weather is read: `12°`, `−3°`. Never `−0°`.
    var degrees: String {
        let it = value.roundToInt()
        return it < 0 ? "\u{2212}\(-it)°" : "\(it)°"
    }

    /// A whole number before its unit: `20 km/h`.
    var whole: String { "\(value.roundToInt())\u{00A0}\(unit)" }
}

/// A place as AccuWeather knows it: every other answer is asked with its key.
struct WeatherPlace: Hashable, Copying {
    var key: String

    /// Its name there: a town, or a part of one.
    var name: String

    /// The town it is a part of.
    var city: String?
    var area: String?
    var country: String?

    /// Its time zone, as `Europe/Paris`: its hours are told as its people read them.
    var zone: String?

    /// `Lyon`; `Cassis, Bouches-du-Rhône`. The town rather than the part of it: the weather is asked for the middle of a
    /// square, and the district that middle falls in is not always the one looked at.
    var label: String { city ?? [name, area.flatMap { $0 != name ? $0 : nil }].compactMap { $0 }.joined(separator: ", ") }
}

struct WeatherWind: Hashable {
    var speed: Reading

    /// Where it comes from, in the language asked for: `SO`.
    var from: String?
    var degrees: Int?
}

/// What it is like now: an observation, with its hour.
struct WeatherNow: Hashable {
    var at: Instant
    var text: String
    var icon: Int
    var daylight: Bool
    var temperature: Reading
    var feels: Reading?
    var humidity: Int?
    var wind: WeatherWind?
    var gust: Reading?
    var uv: Int?
    var uvText: String?
    var visibility: Reading?
    var cloud: Int?
    var pressure: Reading?

    /// Its page at AccuWeather.
    var link: String?
}

/// One of the hours to come.
struct WeatherHour: Hashable {
    var at: Instant
    var icon: Int
    var text: String
    var daylight: Bool
    var temperature: Reading

    /// Of rain or snow, in percent.
    var chance: Int?
}

/// A day or a night of a forecast.
struct HalfDay: Hashable {
    var icon: Int
    var text: String
    var chance: Int?
}

/// A day as AccuWeather counts it: from seven in the morning, its day then its night, twelve hours each.
struct WeatherDay: Hashable {
    var date: LocalDate
    var from: Instant
    var low: Reading
    var high: Reading
    var day: HalfDay
    var night: HalfDay

    func half(_ at: Instant) -> HalfDay { at < from.plusSeconds(WeatherDay.HALF) ? day : night }

    static let HALF = 12 * 60 * 60
}

/// The days to come, and what AccuWeather has to say of them in a sentence.
struct Outlook: Hashable {
    var headline: String?
    var days: [WeatherDay]
    var link: String?
}

/// What is forecast for a moment: its hour while the hours reach that far, then its half of a day.
enum Expected: Hashable {
    case AtHour(hour: WeatherHour)
    case OnDay(day: WeatherDay, half: HalfDay)

    var icon: Int {
        switch self {
        case .AtHour(let hour): hour.icon
        case .OnDay(_, let half): half.icon
        }
    }

    var text: String {
        switch self {
        case .AtHour(let hour): hour.text
        case .OnDay(_, let half): half.text
        }
    }

    var chance: Int? {
        switch self {
        case .AtHour(let hour): hour.chance
        case .OnDay(_, let half): half.chance
        }
    }
}

enum Forecasts {
    /// The side of the squares the weather is asked by, in degrees: some five kilometers.
    static let CELL = 0.05

    /// The middle of the square a point falls in. The weather is asked for that middle: it is the same a few kilometers
    /// on, the answer serves the whole square, and AccuWeather learns the neighbourhood, not the address.
    static func cell(_ at: LatLon) -> LatLon { LatLon(middle(at.lat, 90.0), middle(at.lon, 180.0)) }

    /// The last square stops at the pole, and at the line where the day changes.
    private static func middle(_ degrees: Double, _ end: Double) -> Double { Double(((floor(degrees.clamped(-end, end - CELL / 2) / CELL) + 0.5) * CELL * 1000).roundToInt()) / 1000.0 }

    /// The hour a moment falls in. The first one also stands for what is left of the hour before it.
    static func hour(_ hours: [WeatherHour], _ at: Instant) -> WeatherHour? {
        guard let first = hours.first else { return nil }
        if at < first.at { return at >= first.at.minusSeconds(HOUR) ? first : nil }
        return hours.last { $0.at <= at }.flatMap { at < $0.at.plusSeconds(HOUR) ? $0 : nil }
    }

    static func day(_ days: [WeatherDay], _ at: Instant) -> WeatherDay? { days.first { at >= $0.from && at < $0.from.plusSeconds(DAY) } }

    /// The hours first: they say more. Nil past what both reach.
    static func expected(_ hours: [WeatherHour], _ days: [WeatherDay], _ at: Instant) -> Expected? {
        hour(hours, at).map { .AtHour(hour: $0) } ?? day(days, at).map { .OnDay(day: $0, half: $0.half(at)) }
    }

    /// The hours that are not over, at most `count`.
    static func ahead(_ hours: [WeatherHour], _ now: Instant, _ count: Int = 12) -> [WeatherHour] { hours.filter { $0.at.plusSeconds(HOUR) > now }.take(count) }

    /// The days that are not over.
    static func ahead(_ days: [WeatherDay], _ now: Instant) -> [WeatherDay] { days.filter { $0.from.plusSeconds(DAY) > now } }

    private static let HOUR = 60 * 60
    private static let DAY = 24 * 60 * 60
}
