import Foundation

// Moments, days and hours, by the names the Android app knows them under (java.time): what is counted on one side is
// counted the same way on the other.

typealias ZoneId = TimeZone

extension TimeZone {
    static let UTC = TimeZone(identifier: "UTC")!

    static func systemDefault() -> TimeZone { .current }

    static func of(_ id: String) -> TimeZone? { TimeZone(identifier: id) }
}

extension Locale {
    /// No country's way of writing: digits and a point.
    static let ROOT = Locale(identifier: "en_US_POSIX")

    /// `fr`, `en`.
    var languageTag: String { language.languageCode?.identifier ?? "en" }
}

private func calendar(_ zone: TimeZone) -> Calendar {
    var calendar = Calendar(identifier: .iso8601)
    calendar.timeZone = zone
    return calendar
}

/// The milliseconds since 1970, now.
func currentTimeMillis() -> Int { Int((Date().timeIntervalSince1970 * 1000).rounded(.down)) }

/// Milliseconds that only go forward, for measuring how long something took.
func elapsedMillis() -> Int { Int(DispatchTime.now().uptimeNanoseconds / 1_000_000) }

/// A moment, to the millisecond.
struct Instant: Comparable, Hashable {
    let epochMilli: Int

    var epochSecond: Int { epochMilli >= 0 ? epochMilli / 1000 : (epochMilli - 999) / 1000 }
    var date: Date { Date(timeIntervalSince1970: Double(epochMilli) / 1000) }

    static func now() -> Instant { Instant(epochMilli: currentTimeMillis()) }
    static func ofEpochMilli(_ milli: Int) -> Instant { Instant(epochMilli: milli) }
    static func ofEpochSecond(_ second: Int) -> Instant {
        let (milli, over) = second.multipliedReportingOverflow(by: 1000)
        return Instant(epochMilli: over ? (second < 0 ? Int.min : Int.max) : milli)
    }
    static func of(_ date: Date) -> Instant { Instant(epochMilli: Int((date.timeIntervalSince1970 * 1000).rounded())) }

    /// Reads `2026-05-04T08:15:30Z`: with or without seconds and parts of one, with `Z` or the hours ahead of it.
    static func parse(_ text: String) -> Instant? {
        let t = Array(text.utf8)
        var i = 0
        func digits(_ count: Int) -> Int? {
            guard i + count <= t.count else { return nil }
            var value = 0
            for b in t[i..<i + count] {
                guard (48...57).contains(b) else { return nil }
                value = value * 10 + Int(b) - 48
            }
            i += count
            return value
        }
        func skip(_ c: Character) -> Bool {
            guard i < t.count, t[i] == c.asciiValue else { return false }
            i += 1
            return true
        }
        guard let year = digits(4), skip("-"), let month = digits(2), skip("-"), let day = digits(2), i < t.count, t[i] == 84 || t[i] == 116 else { return nil }
        i += 1
        guard let hour = digits(2), skip(":"), let minute = digits(2) else { return nil }
        var second = 0
        var milli = 0
        if skip(":") {
            guard let s = digits(2) else { return nil }
            second = s
            if skip(".") || skip(",") {
                var scale = 100
                var any = false
                while i < t.count, (48...57).contains(t[i]) {
                    milli += (Int(t[i]) - 48) * scale
                    scale /= 10
                    any = true
                    i += 1
                }
                if !any { return nil }
            }
        }
        var offset = 0
        if skip("Z") || skip("z") {
        } else {
            let sign = skip("+") ? 1 : skip("-") ? -1 : 0
            guard sign != 0, let h = digits(2) else { return nil }
            var m = 0
            if i < t.count {
                _ = skip(":")
                guard let minutes = digits(2) else { return nil }
                m = minutes
            }
            offset = sign * (h * 3600 + m * 60)
        }
        guard i == t.count, (1...12).contains(month), day >= 1, day <= YearMonth.of(year, month).lengthOfMonth(), hour <= 23, minute <= 59, second <= 59 else { return nil }
        return Instant(epochMilli: (LocalDate.of(year, month, day).toEpochDay() * 86_400 + hour * 3600 + minute * 60 + second - offset) * 1000 + milli)
    }

    func toEpochMilli() -> Int { epochMilli }
    func plusMillis(_ millis: Int) -> Instant { Instant(epochMilli: epochMilli + millis) }
    func plusSeconds(_ seconds: Int) -> Instant { Instant(epochMilli: epochMilli + seconds * 1000) }
    func minusSeconds(_ seconds: Int) -> Instant { Instant(epochMilli: epochMilli - seconds * 1000) }
    func isAfter(_ other: Instant) -> Bool { epochMilli > other.epochMilli }
    func isBefore(_ other: Instant) -> Bool { epochMilli < other.epochMilli }
    func atZone(_ zone: ZoneId) -> ZonedDateTime { ZonedDateTime(instant: self, zone: zone) }

    /// `2026-05-04T08:15:30Z`
    func toString() -> String {
        let second = epochSecond
        let days = second >= 0 ? second / 86_400 : (second - 86_399) / 86_400
        let day = LocalDate.ofEpochDay(days)
        let left = second - days * 86_400
        let milli = epochMilli - second * 1000
        return String(format: "%04d-%02d-%02dT%02d:%02d:%02d", day.year, day.monthValue, day.dayOfMonth, left / 3600, left % 3600 / 60, left % 60) + (milli == 0 ? "" : String(format: ".%03d", milli)) + "Z"
    }

    static func < (a: Instant, b: Instant) -> Bool { a.epochMilli < b.epochMilli }
}

enum DayOfWeek: Int, CaseIterable, Hashable {
    case MONDAY = 1, TUESDAY, WEDNESDAY, THURSDAY, FRIDAY, SATURDAY, SUNDAY

    /// 1 for Monday to 7 for Sunday.
    var value: Int { rawValue }

    static func of(_ value: Int) -> DayOfWeek { DayOfWeek(rawValue: ((value - 1) % 7 + 7) % 7 + 1)! }

    func plus(_ days: Int) -> DayOfWeek { .of(rawValue + days) }

    /// Its name in a language: `Monday`, or `Mon` when short.
    func name(_ locale: Locale, short: Bool = false) -> String {
        var calendar = Calendar(identifier: .gregorian)
        calendar.locale = locale
        // Foundation counts from Sunday.
        return (short ? calendar.shortStandaloneWeekdaySymbols : calendar.standaloneWeekdaySymbols)[rawValue % 7]
    }
}

/// A day of the calendar, wherever one is.
struct LocalDate: Comparable, Hashable {
    let year: Int
    let monthValue: Int
    let dayOfMonth: Int

    static func of(_ year: Int, _ month: Int, _ day: Int) -> LocalDate { LocalDate(year: year, monthValue: month, dayOfMonth: day) }

    /// A day of the calendar, or nil for one it does not have: the 30th of February.
    static func ofOrNil(_ year: Int, _ month: Int, _ day: Int) -> LocalDate? {
        (1...12).contains(month) && day >= 1 && day <= YearMonth.of(year, month).lengthOfMonth() ? of(year, month, day) : nil
    }

    static func now(_ zone: ZoneId = .current) -> LocalDate { Instant.now().atZone(zone).toLocalDate() }

    /// The day so many days after the first of January 1970.
    static func ofEpochDay(_ day: Int) -> LocalDate {
        // The proleptic Gregorian calendar, by eras of 400 years that begin on a first of March.
        let z = day + 719_468
        let era = (z >= 0 ? z : z - 146_096) / 146_097
        let doe = z - era * 146_097
        let yoe = (doe - doe / 1_460 + doe / 36_524 - doe / 146_096) / 365
        let doy = doe - (365 * yoe + yoe / 4 - yoe / 100)
        let mp = (5 * doy + 2) / 153
        let month = mp < 10 ? mp + 3 : mp - 9
        return LocalDate(year: yoe + era * 400 + (month <= 2 ? 1 : 0), monthValue: month, dayOfMonth: doy - (153 * mp + 2) / 5 + 1)
    }

    /// Reads `2026-05-04`.
    static func parse(_ text: String) -> LocalDate? {
        let parts = text.split(separator: "-", omittingEmptySubsequences: false).map { Int($0) }
        guard parts.count == 3, let y = parts[0], let m = parts[1], let d = parts[2], (1...12).contains(m), d >= 1, d <= YearMonth.of(y, m).lengthOfMonth() else { return nil }
        return LocalDate(year: y, monthValue: m, dayOfMonth: d)
    }

    func toEpochDay() -> Int {
        let y = monthValue <= 2 ? year - 1 : year
        let era = (y >= 0 ? y : y - 399) / 400
        let yoe = y - era * 400
        let doy = (153 * (monthValue > 2 ? monthValue - 3 : monthValue + 9) + 2) / 5 + dayOfMonth - 1
        return era * 146_097 + yoe * 365 + yoe / 4 - yoe / 100 + doy - 719_468
    }

    var dayOfWeek: DayOfWeek { .of(((toEpochDay() + 3) % 7 + 7) % 7 + 1) }
    var dayOfYear: Int { toEpochDay() - LocalDate.of(year, 1, 1).toEpochDay() + 1 }
    var month: YearMonth { .of(year, monthValue) }

    func plusDays(_ days: Int) -> LocalDate { .ofEpochDay(toEpochDay() + days) }
    func minusDays(_ days: Int) -> LocalDate { plusDays(-days) }

    /// The same day of another month, or its last day when that month is shorter.
    func plusMonths(_ months: Int) -> LocalDate {
        let to = month.plusMonths(months)
        return LocalDate(year: to.year, monthValue: to.monthValue, dayOfMonth: min(dayOfMonth, to.lengthOfMonth()))
    }

    func minusMonths(_ months: Int) -> LocalDate { plusMonths(-months) }
    func plusYears(_ years: Int) -> LocalDate { plusMonths(12 * years) }
    func withDayOfMonth(_ day: Int) -> LocalDate { LocalDate(year: year, monthValue: monthValue, dayOfMonth: day) }
    func lengthOfMonth() -> Int { month.lengthOfMonth() }
    func isAfter(_ other: LocalDate) -> Bool { self > other }
    func isBefore(_ other: LocalDate) -> Bool { self < other }

    /// The first moment of the day, where the clocks say so.
    func atStartOfDay(_ zone: ZoneId) -> ZonedDateTime { atTime(0, 0, zone) }

    func atTime(_ hour: Int, _ minute: Int, _ zone: ZoneId) -> ZonedDateTime {
        let parts = DateComponents(year: year, month: monthValue, day: dayOfMonth, hour: hour, minute: minute)
        return ZonedDateTime(instant: .of(calendar(zone).date(from: parts)!), zone: zone)
    }

    /// `2026-05-04`
    func toString() -> String { String(format: "%04d-%02d-%02d", year, monthValue, dayOfMonth) }

    static func < (a: LocalDate, b: LocalDate) -> Bool { (a.year, a.monthValue, a.dayOfMonth) < (b.year, b.monthValue, b.dayOfMonth) }
}

struct YearMonth: Comparable, Hashable {
    let year: Int
    let monthValue: Int

    static func of(_ year: Int, _ month: Int) -> YearMonth { YearMonth(year: year, monthValue: month) }
    static func from(_ date: LocalDate) -> YearMonth { date.month }
    static func now(_ zone: ZoneId = .current) -> YearMonth { LocalDate.now(zone).month }

    func plusMonths(_ months: Int) -> YearMonth {
        let count = year * 12 + monthValue - 1 + months
        return YearMonth(year: Int((Double(count) / 12).rounded(.down)), monthValue: (count % 12 + 12) % 12 + 1)
    }

    func minusMonths(_ months: Int) -> YearMonth { plusMonths(-months) }

    func lengthOfMonth() -> Int {
        switch monthValue {
        case 2: year % 4 == 0 && (year % 100 != 0 || year % 400 == 0) ? 29 : 28
        case 4, 6, 9, 11: 30
        default: 31
        }
    }

    func atDay(_ day: Int) -> LocalDate { LocalDate(year: year, monthValue: monthValue, dayOfMonth: day) }
    func atEndOfMonth() -> LocalDate { atDay(lengthOfMonth()) }

    /// `2026-05`
    func toString() -> String { String(format: "%04d-%02d", year, monthValue) }

    /// Reads `2026-05`.
    static func parse(_ text: String) -> YearMonth? {
        let parts = text.split(separator: "-", omittingEmptySubsequences: false).map { Int($0) }
        guard parts.count == 2, let y = parts[0], let m = parts[1], (1...12).contains(m) else { return nil }
        return YearMonth(year: y, monthValue: m)
    }

    static func < (a: YearMonth, b: YearMonth) -> Bool { (a.year, a.monthValue) < (b.year, b.monthValue) }
}

/// An hour of the day, wherever one is.
struct LocalTime: Comparable, Hashable {
    let hour: Int
    let minute: Int
    var second = 0

    static func of(_ hour: Int, _ minute: Int, _ second: Int = 0) -> LocalTime { LocalTime(hour: hour, minute: minute, second: second) }

    /// Reads `08:15` and `08:15:30`.
    static func parse(_ text: String) -> LocalTime? {
        let parts = text.split(separator: ":", omittingEmptySubsequences: false).map { $0.count == 2 ? Int($0) : nil }
        guard parts.count == 2 || parts.count == 3, let h = parts[0], let m = parts[1], (0...23).contains(h), (0...59).contains(m) else { return nil }
        guard parts.count == 3 else { return LocalTime(hour: h, minute: m) }
        guard let s = parts[2], (0...59).contains(s) else { return nil }
        return LocalTime(hour: h, minute: m, second: s)
    }

    func toSecondOfDay() -> Int { hour * 3600 + minute * 60 + second }

    static func < (a: LocalTime, b: LocalTime) -> Bool { a.toSecondOfDay() < b.toSecondOfDay() }
}

/// A moment as the clocks of a place show it.
struct ZonedDateTime: Comparable, Hashable {
    let instant: Instant
    let zone: ZoneId

    static func now(_ zone: ZoneId = .current) -> ZonedDateTime { ZonedDateTime(instant: .now(), zone: zone) }

    private var parts: DateComponents { calendar(zone).dateComponents([.year, .month, .day, .hour, .minute, .second], from: instant.date) }

    var year: Int { parts.year! }
    var monthValue: Int { parts.month! }
    var dayOfMonth: Int { parts.day! }
    var hour: Int { parts.hour! }
    var minute: Int { parts.minute! }
    var second: Int { parts.second! }
    var dayOfWeek: DayOfWeek { toLocalDate().dayOfWeek }

    /// How far the clocks of the place are from UTC then, in seconds.
    var offsetSeconds: Int { zone.secondsFromGMT(for: instant.date) }

    func toInstant() -> Instant { instant }
    func toEpochSecond() -> Int { instant.epochSecond }
    func toLocalDate() -> LocalDate { parts.let { LocalDate(year: $0.year!, monthValue: $0.month!, dayOfMonth: $0.day!) } }
    func toLocalTime() -> LocalTime { parts.let { LocalTime(hour: $0.hour!, minute: $0.minute!, second: $0.second!) } }
    func withZoneSameInstant(_ zone: ZoneId) -> ZonedDateTime { ZonedDateTime(instant: instant, zone: zone) }
    func plusSeconds(_ seconds: Int) -> ZonedDateTime { ZonedDateTime(instant: instant.plusSeconds(seconds), zone: zone) }
    func plusMinutes(_ minutes: Int) -> ZonedDateTime { plusSeconds(minutes * 60) }
    func plusHours(_ hours: Int) -> ZonedDateTime { plusSeconds(hours * 3600) }
    func plusDays(_ days: Int) -> ZonedDateTime { toLocalDate().plusDays(days).atTime(hour, minute, zone).plusSeconds(Int(second)) }
    func isAfter(_ other: ZonedDateTime) -> Bool { instant > other.instant }
    func isBefore(_ other: ZonedDateTime) -> Bool { instant < other.instant }

    /// `2026-05-04T08:15:30+02:00`, as the services read a moment.
    func toOffsetString() -> String {
        let p = parts, off = offsetSeconds
        let zoneText = off == 0 ? "Z" : String(format: "%@%02d:%02d", off < 0 ? "-" : "+", abs(off) / 3600, abs(off) % 3600 / 60)
        return String(format: "%04d-%02d-%02dT%02d:%02d:%02d", p.year!, p.month!, p.day!, p.hour!, p.minute!, p.second!) + zoneText
    }

    static func < (a: ZonedDateTime, b: ZonedDateTime) -> Bool { a.instant < b.instant }
    static func == (a: ZonedDateTime, b: ZonedDateTime) -> Bool { a.instant == b.instant && a.zone.identifier == b.zone.identifier }

    func hash(into hasher: inout Hasher) {
        hasher.combine(instant)
        hasher.combine(zone.identifier)
    }
}

private extension DateComponents {
    func `let`<T>(_ make: (DateComponents) -> T) -> T { make(self) }
}

/// How a moment or a day is written: by a pattern (`HH:mm`, `EEEE d MMMM`), or as the language writes it.
struct DateTimeFormatter {
    enum FormatStyle { case SHORT, MEDIUM, LONG, FULL }

    private let pattern: String?
    private let date: FormatStyle?
    private let time: FormatStyle?
    private let locale: Locale
    private var zone: ZoneId = .current

    static func ofPattern(_ pattern: String, _ locale: Locale = .current) -> DateTimeFormatter { DateTimeFormatter(pattern: pattern, date: nil, time: nil, locale: locale) }
    static func ofLocalizedDate(_ style: FormatStyle, _ locale: Locale = .current) -> DateTimeFormatter { DateTimeFormatter(pattern: nil, date: style, time: nil, locale: locale) }
    static func ofLocalizedTime(_ style: FormatStyle, _ locale: Locale = .current) -> DateTimeFormatter { DateTimeFormatter(pattern: nil, date: nil, time: style, locale: locale) }

    /// The pattern a language has for parts of a date: `yMMMd` gives `d MMM y` in French.
    static func ofSkeleton(_ skeleton: String, _ locale: Locale = .current) -> DateTimeFormatter {
        ofPattern(DateFormatter.dateFormat(fromTemplate: skeleton, options: 0, locale: locale) ?? skeleton, locale)
    }

    func withZone(_ zone: ZoneId) -> DateTimeFormatter {
        var copy = self
        copy.zone = zone
        return copy
    }

    func withLocale(_ locale: Locale) -> DateTimeFormatter { DateTimeFormatter(pattern: pattern, date: date, time: time, locale: locale, zone: zone) }

    private func formatter(_ zone: ZoneId) -> DateFormatter {
        let formatter = DateFormatter()
        formatter.locale = locale
        formatter.timeZone = zone
        func style(_ s: FormatStyle?) -> DateFormatter.Style {
            switch s {
            case .SHORT: .short
            case .MEDIUM: .medium
            case .LONG: .long
            case .FULL: .full
            case nil: .none
            }
        }
        if let pattern { formatter.dateFormat = pattern } else {
            formatter.dateStyle = style(date)
            formatter.timeStyle = style(time)
        }
        return formatter
    }

    func format(_ instant: Instant) -> String { formatter(zone).string(from: instant.date) }
    func format(_ moment: ZonedDateTime) -> String { formatter(moment.zone).string(from: moment.instant.date) }
    func format(_ day: LocalDate) -> String { formatter(.UTC).string(from: day.atTime(12, 0, .UTC).instant.date) }
    func format(_ month: YearMonth) -> String { format(month.atDay(1)) }
    func format(_ time: LocalTime) -> String { formatter(.UTC).string(from: Date(timeIntervalSince1970: Double(time.toSecondOfDay()))) }
}
