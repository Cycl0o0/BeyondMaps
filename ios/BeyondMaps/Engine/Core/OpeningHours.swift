import Foundation

/// A day of the week (1 = Monday … 7 = Sunday) and a minute of that day.
struct DayTime: Hashable {
    let day: Int
    let minute: Int

    init(_ day: Int, _ minute: Int) {
        self.day = day
        self.minute = minute
    }

    /// Minutes since Monday 00:00.
    var week: Int { (day - 1) * DayTime.DAY + minute }

    var text: String { String(format: "%02d:%02d", minute / 60 % 24, minute % 60) }

    static let DAY = 24 * 60
    static let WEEK = 7 * DAY

    /// The services count from Sunday = 0.
    static func fromSunday(_ day: Int, _ hour: Int, _ minute: Int) -> DayTime { DayTime(day == 0 ? 7 : day, hour * 60 + minute) }
}

/// `close` is nil for a place that never closes.
struct Period: Hashable {
    let open: DayTime
    let close: DayTime?

    init(_ open: DayTime, _ close: DayTime?) {
        self.open = open
        self.close = close
    }
}

enum OpenStatus: Hashable {
    case Always

    /// Open until `at`.
    case Open(at: DayTime, minutesLeft: Int)

    /// Closed; opens at `at`, `inDays` days from now (0 = today). Nil when the week has no opening at all.
    case Closed(at: DayTime?, inDays: Int)

    var isOpen: Bool {
        if case .Closed = self { false } else { true }
    }
}

/// Weekly opening hours.
struct OpeningHours: Hashable {
    let periods: [Period]

    init(_ periods: [Period]) { self.periods = periods }

    var always: Bool { periods.count == 1 && periods[0].close == nil }

    func status(_ now: ZonedDateTime) -> OpenStatus {
        if always { return .Always }
        let minute = DayTime(now.dayOfWeek.value, now.hour * 60 + now.minute).week
        // Periods that touch (…–24:00, 00:00–…) are one opening.
        var cursor = minute
        while cursor - minute < DayTime.WEEK {
            let at = cursor % DayTime.WEEK
            var stops = [Int]()
            for p in periods {
                guard let close = p.close else { return .Always }
                let from = p.open.week
                let to = close.week > from ? close.week : close.week + DayTime.WEEK
                if let it = [at, at + DayTime.WEEK].first(where: { (from..<to).contains($0) }) { stops.append(cursor + to - it) }
            }
            guard let stop = stops.max() else { break }
            cursor = stop
        }
        if cursor > minute {
            if cursor - minute >= DayTime.WEEK { return .Always }
            return .Open(at: dayTime(cursor), minutesLeft: cursor - minute)
        }
        guard let next = periods.map({ p in p.open.week > minute ? p.open.week : p.open.week + DayTime.WEEK }).min() else { return .Closed(at: nil, inDays: 0) }
        return .Closed(at: dayTime(next), inDays: next / DayTime.DAY - minute / DayTime.DAY)
    }

    /// The openings of a day, `12:00–14:30` each; empty when closed.
    func ranges(_ day: DayOfWeek) -> [String] {
        periods.filter { $0.open.day == day.value }.sortedBy { $0.open.minute }.map { p in "\(p.open.text)–\(p.close?.text ?? "")" }
    }

    /// The hours of a day as minutes, for comparing sources.
    func signature(_ day: DayOfWeek) -> [Pair<Int, Int?>] {
        periods.filter { $0.open.day == day.value }.map { Pair($0.open.minute, $0.close?.minute) }.sortedBy { $0.first }
    }

    private func dayTime(_ week: Int) -> DayTime {
        let it = week % DayTime.WEEK
        return DayTime(it / DayTime.DAY + 1, it % DayTime.DAY)
    }

    static let ALWAYS = OpeningHours([Period(DayTime(1, 0), nil)])

    static func ofOrNull(_ periods: [Period]) -> OpeningHours? { periods.isEmpty ? nil : OpeningHours(periods) }

    static func time(_ text: String) -> LocalTime? { LocalTime.parse(text) }
}
