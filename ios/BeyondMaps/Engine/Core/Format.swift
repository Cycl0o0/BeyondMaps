import Foundation

enum Units: String, CaseIterable, Hashable {
    case Metric, Imperial
}

/// A value and its unit, apart: the value is often set much larger.
struct Measure: Hashable, CustomStringConvertible {
    let value: String
    let unit: String

    init(_ value: String, _ unit: String) {
        self.value = value
        self.unit = unit
    }

    var description: String { "\(value)\u{00A0}\(unit)" }
}

/// How values are written. Symbols (m, km, min, h) are the same in English and French; decimals follow the language.
struct Format {
    let units: Units
    let locale: Locale

    init(_ units: Units, _ locale: Locale) {
        self.units = units
        self.locale = locale
    }

    private func decimal(_ value: Double, _ digits: Int) -> String { String(format: "%.\(digits)f", locale: locale, value) }

    /// A whole number with the language's mark between its thousands.
    private func grouped(_ value: Int) -> String {
        let formatter = NumberFormatter()
        formatter.locale = locale
        formatter.numberStyle = .decimal
        formatter.maximumFractionDigits = 0
        return formatter.string(from: NSNumber(value: value)) ?? "\(value)"
    }

    func distance(_ meters: Double) -> Measure {
        let m = max(meters, 0.0)
        if units == .Imperial {
            let miles = m / Format.METERS_PER_MILE
            if miles < 0.1 { return Measure("\(Format.round(m / 0.3048, m < 60 ? 10 : 50))", "ft") }
            if miles < 10 { return Measure(decimal(miles, 1), "mi") }
            return Measure(grouped(miles.roundToInt()), "mi")
        }
        if m < 20 { return Measure("\(m.roundToInt())", "m") }
        if m < 200 { return Measure("\(Format.round(m, 5))", "m") }
        if m < 995 { return Measure("\(Format.round(m, 10))", "m") }
        if m < 9_950 { return Measure(decimal(m / 1000, 1), "km") }
        return Measure(grouped((m / 1000).roundToInt()), "km")
    }

    /// The distance to a maneuver: in steps a driver can tell apart.
    func approach(_ meters: Double) -> Measure {
        if units == .Imperial || meters >= 1000 { return distance(meters) }
        let step = meters >= 300 ? 50 : 10
        return Measure("\(Format.round(meters, step))", "m")
    }

    func elevation(_ meters: Double) -> Measure {
        units == .Imperial ? Measure("\((meters / 0.3048).roundToInt())", "ft") : Measure("\(meters.roundToInt())", "m")
    }

    func speed(_ metersPerSecond: Double) -> Measure {
        units == .Imperial ? Measure("\((metersPerSecond * 3600 / Format.METERS_PER_MILE).roundToInt())", "mph") : Measure("\((metersPerSecond * 3.6).roundToInt())", "km/h")
    }

    /// A speed limit, which the services give in km/h.
    func limit(_ kmh: Double) -> String { speed(kmh / 3.6).value }

    func time(_ instant: Instant, _ zone: ZoneId = .systemDefault()) -> String { Format.HM.withZone(zone).format(instant) }

    /// Grams of CO₂e: `0 g`, `8 g`, `340 g`, `1,4 kg`, `37 kg`, `1,2 t`.
    func carbon(_ grams: Double) -> Measure {
        let g = max(grams, 0.0)
        if g < 0.5 { return Measure("0", "g") }
        if g < 100 { return Measure("\(g.roundToInt())", "g") }
        if g < 995 { return Measure("\(Format.round(g, 10))", "g") }
        if g < 9_950 { return Measure(decimal(g / 1000, 1), "kg") }
        if g < 999_500 { return Measure("\((g / 1000).roundToInt())", "kg") }
        return Measure(decimal(g / 1e6, 1), "t")
    }

    private static let METERS_PER_MILE = 1_609.344
    private static let HM = DateTimeFormatter.ofPattern("HH:mm", .ROOT)

    private static func round(_ value: Double, _ step: Int) -> Int { (value / Double(step)).roundToInt() * step }

    /// `12 min`, `1 h 05`, `2 d 3 h` (never zero minutes).
    static func duration(_ seconds: Double, french: Bool = Locale.current.languageTag == "fr") -> String {
        let minutes = minutes(seconds)
        if minutes < 60 { return "\(minutes)\u{00A0}min" }
        if minutes < 24 * 60 { return "\(minutes / 60)\u{00A0}h\u{00A0}" + String(format: "%02d", minutes % 60) }
        return "\(minutes / 1440)\u{00A0}\(french ? "j" : "d")\u{00A0}\(minutes % 1440 / 60)\u{00A0}h"
    }

    static func minutes(_ seconds: Double) -> Int { max((seconds / 60).roundToInt(), 1) }
}
