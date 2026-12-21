import CoreGraphics
import Foundation

/*
 * Maps’Wrapped: the year told on the four grounds of the theme, in their order, as many times as it takes. It opens on
 * the four of them, band after band. Then a page for each thing the year has to tell, each only when there is enough of
 * it: what it adds up to, where it went, what comes back in it, and what stands out. It ends on the four bands again, a
 * figure in each, to be sent.
 */

final class Slide {
    /// What a page says under what it shows: a figure, the sentence that says what it is, and what is said lower.
    final class Told {
        let figure: String?
        let unit: String?
        let sentence: String
        let quiet: [Quiet]

        init(_ figure: String?, _ unit: String?, _ sentence: String, _ quiet: [Quiet] = []) {
            self.figure = figure
            self.unit = unit
            self.sentence = sentence
            self.quiet = quiet
        }
    }

    /// A line said lower. `place`: it names one, and is left out of a picture. `key`: it is about the mark that stands out.
    final class Quiet {
        let text: String
        let place: Bool
        let key: Bool

        init(_ text: String, place: Bool = false, key: Bool = false) {
            self.text = text
            self.place = place
            self.key = key
        }
    }

    final class Way {
        let icon: Icon
        let name: String
        let told: String
        let share: CGFloat

        init(_ icon: Icon, _ name: String, _ told: String, _ share: CGFloat) {
            self.icon = icon
            self.name = name
            self.told = told
            self.share = share
        }
    }

    final class Top {
        let name: String
        let under: String

        init(_ name: String, _ under: String) {
            self.name = name
            self.under = under
        }
    }

    final class Feat {
        let icon: Icon
        let name: String
        let told: String

        init(_ icon: Icon, _ name: String, _ told: String) {
            self.icon = icon
            self.name = name
            self.told = told
        }
    }

    /// In the name of its picture; empty when it is about places, and is not sent.
    let name: String

    /// How long it stays before the next one comes.
    let seconds: CGFloat

    /// What it says, for who does not see it.
    let spoken: String
    let told: Told?

    /// Its sentence comes before what it shows: a list is read under its title.
    let above: Bool

    /// The page draws all of itself: the four bands.
    let whole: ((DrawScope, Pen, CGFloat, CGFloat) -> Void)?
    let shown: (DrawScope, Pen, Rect) -> Void

    init(
        _ name: String, _ seconds: CGFloat, _ spoken: String, told: Told? = nil, above: Bool = false,
        whole: ((DrawScope, Pen, CGFloat, CGFloat) -> Void)? = nil, shown: @escaping (DrawScope, Pen, Rect) -> Void = { _, _, _ in }
    ) {
        self.name = name
        self.seconds = seconds
        self.spoken = spoken
        self.told = told
        self.above = above
        self.whole = whole
        self.shown = shown
    }
}

/// The places of the year besides home, named, the one with the most time first.
func placesOf(_ story: YearStory) -> [Haunt] { story.haunts.filter { $0.role != .Home && $0.name != nil }.take(5) }

/// The lines taken often enough to be told.
func linesOf(_ y: Year) -> [Ridden] { y.lines.filter { $0.times >= 3 }.take(5) }

/// Walks and runs together, and the plane apart: an hour of it goes as far as a month on foot.
func moves(_ y: Year) -> [(Travel, Double, Double)] {
    [[Travel.Walk, .Run], [.Cycle], [.Transit], [.Drive], [.Plane]]
        .map { some in (some[0], some.sumOf { y.totals.seconds[$0] ?? 0.0 }, some.sumOf { y.totals.meters[$0] ?? 0.0 }) }
        .filter { $0.1 >= 600 }
        .sortedByDescending { $0.1 }
}

/// Hours, even past a day: a year is compared in them.
func hours(_ seconds: Double, _ locale: Locale) -> String { seconds < 10 * 3600 ? Format.duration(seconds) : "\(whole(seconds / 3600, locale))\u{00A0}h" }

private func whole(_ value: Double, _ locale: Locale) -> String { grouped(Int(value.rounded()), locale) }

private var groupers = [String: NumberFormatter]()

func grouped(_ value: Int, _ locale: Locale) -> String {
    let formatter = groupers[locale.identifier] ?? {
        let made = NumberFormatter()
        made.locale = locale
        made.numberStyle = .decimal
        made.maximumFractionDigits = 0
        groupers[locale.identifier] = made
        return made
    }()
    return formatter.string(from: NSNumber(value: value)) ?? "\(value)"
}

/// Kilometres or miles, without their unit.
@MainActor
private func far(_ model: AppModel, _ meters: Double) -> (String, String) {
    model.graph.format.units == .Imperial ? (whole(meters / 1_609.344, model.graph.locale), "mi") : (whole(meters / 1000, model.graph.locale), "km")
}

private func lengthOfYear(_ year: Int) -> Int { LocalDate.of(year + 1, 1, 1).toEpochDay() - LocalDate.of(year, 1, 1).toEpochDay() }

func monthWord(_ month: Int, _ locale: Locale, narrow: Bool = false) -> String {
    var calendar = Calendar(identifier: .gregorian)
    calendar.locale = locale
    return (narrow ? calendar.veryShortStandaloneMonthSymbols : calendar.standaloneMonthSymbols)[month - 1]
}

func narrowDay(_ day: DayOfWeek, _ locale: Locale) -> String {
    var calendar = Calendar(identifier: .gregorian)
    calendar.locale = locale
    return calendar.veryShortStandaloneWeekdaySymbols[day.value % 7]
}

/// The pages of a year, in the order they are told. `hint`: the first one says how they are passed.
@MainActor
func tale(_ model: AppModel, _ story: YearStory, _ locale: Locale, hint: Bool) -> [Slide] {
    var out = [Slide]()
    let y = story.year
    let f = model.graph.format
    let num = model.graph.locale
    func n(_ v: Int) -> String { grouped(v, num) }
    // A day is not cut between its number and its month.
    func day(_ d: LocalDate) -> String { dayOf(d, locale).replacingOccurrences(of: " ", with: "\u{00A0}") }
    // `said`: what the page shows and does not say, for who does not see it.
    func page(_ name: String, _ seconds: CGFloat, _ told: Slide.Told, said: String = "", _ shown: @escaping (DrawScope, Pen, Rect) -> Void) {
        let spoken = [told.figure, told.unit, told.sentence].compactMap { $0 }.joined(separator: " ") + told.quiet.map { " \($0.text)" }.joined() + said
        out.append(Slide(name, seconds, spoken, told: told, shown: shown))
    }
    let title = string(.year_title, y.year)

    // ----- The four bands, and what is about to be told -----
    if let first = y.first, let last = y.days.keys.max() {
        let told = string(.tale_cover, y.days.count, day(first), day(last))
        let tip = hint ? string(.tale_hint) : nil
        let named = title.dropping(suffix: "\(y.year)").trimmed
        out.append(Slide("", 6, "\(title). \(told)", whole: { d, p, _, _ in d.cover(p, named, "\(y.year)", told, tip) }))
    }

    // ----- What it adds up to: how far, how, on which days -----
    let meters = y.totals.allMeters
    let round = meters / WORLD_M
    let (km, unit) = far(model, meters)
    page(
        "distance", 7.5,
        Slide.Told(
            km, unit,
            round >= 1 ? string(.tale_round, String(format: "%.1f", locale: num, round))
                : round >= 0.01 ? string(.tale_part, String(format: "%d", locale: num, (round * 100).roundToInt()))
                : string(.tale_far)
        )
    ) { d, p, at in d.globe(p, at, round) }

    let all = moves(y)
    let moving = Int((y.totals.allSeconds / 3600).rounded())
    if !all.isEmpty && moving > 0 {
        let most = all[0].1
        let rows = all.map { way, seconds, meters in
            let (distance, unit) = far(model, meters)
            return Slide.Way(way.icon, string(way.label), "\(distance)\u{00A0}\(unit) · \(hours(seconds, num))", CGFloat(seconds / most))
        }
        page(
            "ways", 9,
            Slide.Told(n(moving), "h", string(.tale_hours, n(lengthOfYear(y.year) * 24)), [Slide.Quiet(plural(.tale_trips_all, y.trips, n(y.trips)))]),
            said: rows.map { ". \($0.name), \($0.told)" }.joined()
        ) { d, p, at in d.ways(p, at, rows) }
    }

    if y.out > 0 {
        page(
            "days", 8.5,
            Slide.Told(
                n(y.out), nil, plural(.tale_out, y.out, n(y.days.count)),
                [y.streak.map { Slide.Quiet(string(.tale_streak, $0.days, day($0.first)), key: true) }].compactMap { $0 }
            )
        ) { d, p, at in d.days(p, at, y, locale) }
    }

    // ----- Where: the places, home, the nights away, and the places one goes back to -----
    let spots = y.spots.count
    let farthest = y.farthest
    if y.home != nil && spots > 1 {
        let towns = story.towns.count
        let away: Slide.Quiet? = if let farthest, let town = story.far {
            Slide.Quiet(string(.tale_away, town, f.distance(farthest.meters).description), place: true, key: true)
        } else if let farthest, y.ownHome {
            Slide.Quiet(string(.tale_away_far, f.distance(farthest.meters).description), key: true)
        } else {
            nil
        }
        let ringed = away != nil ? farthest?.at : nil
        page(
            "", 8,
            Slide.Told(
                n(spots), nil, towns > 1 ? plural(.tale_places_towns, towns, towns) : string(.tale_places),
                [towns > 2 ? Slide.Quiet(story.towns.drop(1).take(3).joined(separator: ", "), place: true) : nil, away].compactMap { $0 }
            )
        ) { d, p, at in d.rings(p, at, y, ringed) { whole($0 / 1000, num) } }
    }

    if let share = y.atHome {
        let part = (share * 100).roundToInt()
        let nights = y.nights.values.filter { $0 }.count
        page(
            "home", 7.5,
            Slide.Told(n(part), "%", string(.tale_home_share), nights > 0 ? [Slide.Quiet(plural(.tale_nights_home, nights, nights))] : [])
        ) { d, p, at in d.hundred(p, at, part) }
    }

    if y.nightsAway >= 2 {
        page(
            "nights", 8.5,
            Slide.Told(
                n(y.nightsAway), nil, string(.tale_nights_away),
                [
                    story.away.isEmpty ? nil : Slide.Quiet(story.away.take(4).map { "\($0.first)\u{00A0}\($0.second)" }.joined(separator: " · "), place: true),
                    // The evening it began, not the morning after.
                    y.sojourn.map { Slide.Quiet(string(.tale_sojourn, $0.nights, day($0.first.minusDays(1))), key: true) },
                ].compactMap { $0 }
            )
        ) { d, p, at in d.stays(p, at, y, locale) }
    }

    let places = placesOf(story)
    if places.count >= 3 {
        let rows = places.map { Slide.Top($0.name ?? "", "\(plural(.times, $0.times, $0.times)) · \(hours($0.seconds, num))") }
        let head = string(.tale_places_title)
        let spoken = head + rows.enumerated().map { ". \($0.offset + 1), \($0.element.name), \($0.element.under)" }.joined()
        out.append(Slide("", 10, spoken, told: Slide.Told(nil, nil, head), above: true, shown: { d, p, at in d.top(p, at, rows) }))
    }

    // ----- What comes back: the trip made the most, the lines, the days of the week, the hours -----
    if let u = y.usual {
        let ends = story.usual
        page(
            "", 9,
            Slide.Told(
                n(u.times), nil, ends.map { string(.tale_usual_between, $0.first, $0.second) } ?? string(.tale_usual),
                [Slide.Quiet(string(.tale_usual_all, hours(u.seconds, num), string(byWord(u.travel))))]
            )
        ) { d, p, at in d.trace(p, at, u, ends) }
    }

    let lines = linesOf(y)
    if !lines.isEmpty {
        let rows = lines.map { ($0.line, plural(.times, $0.times, $0.times)) }
        let shares = lines.map { CGFloat($0.times) / CGFloat(lines[0].times) }
        page("lines", 9, Slide.Told(n(y.lines.sumOf { $0.times }), nil, string(.tale_lines)), said: rows.map { ". \($0.0.name), \($0.1)" }.joined()) { d, p, at in
            d.lines(p, at, rows, shares)
        }
    }

    if y.trips >= HABITS, let weekday = bestWeekday(y) {
        let names = DayOfWeek.allCases.map { narrowDay($0, locale).uppercased(with: locale) }
        let average = f.distance(y.weekdays[weekday]).description
        let named = DayOfWeek.of(weekday + 1).name(locale)
        page(
            "weekdays", 7.5,
            Slide.Told(named.prefix(1).uppercased(with: locale) + named.dropFirst(), nil, string(.tale_weekday, average))
        ) { d, p, at in d.week(p, at, y.weekdays, weekday, names, average) }
    }

    if y.trips >= HABITS, let hour = peakHour(y) {
        let french = locale.languageTag == "fr"
        let names = stride(from: 0, to: 24, by: 6).map { hourWord($0, locale) }
        page(
            "hours", 8.5,
            Slide.Told(
                french ? "\(hour)" : "\(hour):00", french ? "h" : nil, string(.tale_peak),
                [
                    y.earliest.map { Slide.Quiet(string(.tale_earliest, clock($0.value), day($0.day))) },
                    y.latest.map { Slide.Quiet(string(.tale_latest, clock($0.value), day($0.day))) },
                ].compactMap { $0 }
            )
        ) { d, p, at in d.dial(p, at, y.departures, hour, y.earliest?.value, y.latest?.value, names) }
    }

    // ----- What stands out: the longest day, the records -----
    if let best = y.longest {
        page(
            "day", 8,
            Slide.Told(
                day(best.day), nil, string(.tale_day, f.distance(best.meters).description),
                [y.bestMonth.map { Slide.Quiet(string(.tale_month, monthWord($0 + 1, locale), f.distance(y.months[$0]).description)) }].compactMap { $0 }
            )
        ) { d, p, at in d.skyline(p, at, y, locale) }
    }

    if let fast = y.fastest {
        func told(_ best: Best, _ figure: String, _ way: Bool) -> String {
            [figure, way ? best.travel.map { string(byWord($0)) } : nil, day(best.day)].compactMap { $0 }.joined(separator: " · ")
        }
        let rows = [
            y.farthestTrip.map { Slide.Feat(Icons.Path, string(.year_farthest_trip), told($0, f.distance($0.value).description, true)) },
            y.highest.map { Slide.Feat(Icons.Mountain, string(.year_highest), told($0, height(model, $0.value), false)) },
            y.longestWalk.map { Slide.Feat(Icons.Walk, string(.year_longest_walk), told($0, f.distance($0.value).description, false)) },
            y.longestRide.map { Slide.Feat(Icons.Bike, string(.year_longest_ride), told($0, f.distance($0.value).description, false)) },
        ].compactMap { $0 }
        let speed = f.speed(fast.value)
        if !rows.isEmpty {
            page(
                "records", 9.5,
                Slide.Told(speed.value, speed.unit, string(.tale_fastest, string(byWord(fast.travel ?? .Drive, fast.value)), day(fast.day))),
                said: rows.map { ". \($0.name), \($0.told)" }.joined()
            ) { d, p, at in d.feats(p, at, rows) }
        }
    }

    // ----- The four bands, a figure of the year in each -----
    let w = bands(model, story, locale)
    out.append(Slide("bands", 8, w.spoken, whole: { d, p, top, bottom in d.closing(p, y, w, top, bottom) }))
    return out
}

// ----- What a page says -----

extension DrawScope {
    /// A page on its ground: what it shows, and under it what it says. `top` and `bottom`: what is kept clear of it.
    func page(_ p: Pen, _ s: Slide, _ top: CGFloat, _ bottom: CGFloat) {
        guard let told = s.told else { return }
        let wide = min(size.width - 2 * EDGE, COLUMN)
        let left = (size.width - wide) / 2
        if s.above {
            let head = p.sheet.lay(told.sentence, .Tale, 63 * p.large, wide, 3)
            p.rise(head, left, top + 24, p.ground.ink, 0.15)
            return s.shown(self, p, Rect(left, top + 24 + head.size.height + 36, left + wide, size.height - bottom - 16))
        }
        let from = words(p, told, left, size.height - bottom, wide, false)
        s.shown(self, p, Rect(left, top + 16, left + wide, from - 64))
        words(p, told, left, size.height - bottom, wide, true)
    }

    /// The words of a page, laid out from its foot up. Returns where they begin, and draws them when `draw`.
    @discardableResult
    private func words(_ p: Pen, _ w: Slide.Told, _ x: CGFloat, _ foot: CGFloat, _ width: CGFloat, _ draw: Bool) -> CGFloat {
        let g = p.ground
        let quiet = w.quiet.filter { !(p.picture && $0.place) }
        let lines = quiet.map { p.sheet.lay($0.text, .Quiet, 46 * p.large, width - ($0.key ? KEY : 0), 3) }
        let sentence = p.sheet.lay(w.sentence, .Tale, 63 * p.large, width, 5)
        let under = lines.sumOf { $0.size.height } + 14 * CGFloat(max(lines.count - 1, 0))
        let said = foot - under - (lines.isEmpty ? 0 : 34) - sentence.size.height
        guard let figure = w.figure else {
            if draw { p.rise(sentence, x, said, g.ink, 0.2) }
            return said
        }
        let face: Face = figure.contains { $0.isLetter } ? .Word : .Giant
        let unit = w.unit.map { p.wide($0, .Number, 78) + 22 } ?? 0
        let size = p.fit(figure, face, 380, width - unit)
        // A word has feet under its line.
        let base = said - 22 - size * (face == .Word ? 0.2 : 0.03)
        if !draw { return base - size * 0.74 }
        let begin: CGFloat = 0.45
        let then = begin + Pen.landed(figure) - 0.5
        let edge = x - size * 0.03
        p.figure(figure, face, size, g.ink, edge, base, begin)
        if let u = w.unit { p.text(u, .Number, 78, g.ink, edge + p.wide(figure, face, size) + 22, base, alpha: p.line(then, 0.3)) }
        p.rise(sentence, x, said, g.ink, then)
        var y = foot - under
        for (i, l) in lines.enumerated() {
            let from = then + 0.25 + CGFloat(sentence.lineCount) * 0.09 + CGFloat(i) * 0.12
            // The mark that stands out, beside the line that is about it.
            if quiet[i].key { drawCircle(g.best, 13 * p.ease(from, 0.5), CGPoint(x: x + 15, y: y + l.lineBottom(0) / 2 + 1)) }
            p.rise(l, x + (quiet[i].key ? KEY : 0), y, g.soft, from)
            y += l.size.height + 14
        }
        return base - size * 0.74
    }
}

/// The room a key takes before its line.
private let KEY: CGFloat = 46

// ----- The bands that open -----

private extension DrawScope {
    /// The four grounds, band after band from the foot of the page, and on them what is about to be told.
    func cover(_ p: Pen, _ title: String, _ year: String, _ told: String, _ hint: String?) {
        let high = size.height / 4
        let wide = min(size.width - 2 * EDGE, COLUMN)
        let left = (size.width - wide) / 2
        drawRect(p.grounds[3].color)
        let at: [CGFloat] = (0..<5).map { (i: Int) -> CGFloat in
            if i == 4 { return size.height }
            let e = p.ease(0.05 + CGFloat(i) * 0.09, 0.9)
            return size.height + (CGFloat(i) * high - size.height) * e
        }
        for i in 0...2 { drawRect(p.grounds[i].color, CGPoint(x: 0, y: at[i]), CGSize(width: size.width, height: at[i + 1] - at[i] + 1)) }
        // What is written on a band comes with it.
        translate(top: at[0]) {
            let size = p.fit(title, .Word, 210, wide)
            p.figure(title, .Word, size, p.grounds[0].ink, left - size * 0.03, high - 58 - size * 0.2, 0.55)
        }
        translate(top: at[1] - high) {
            let size = min(p.fit(year, .Giant, 380, wide), high * 0.82)
            p.figure(year, .Giant, size, p.grounds[1].ink, left - size * 0.03, 2 * high - 52, 0.8)
        }
        translate(top: at[2] - 2 * high) { p.rise(p.sheet.lay(told, .Tale, 63 * p.large, min(wide, 900), 4), left, 2 * high + 52, p.grounds[2].ink, 1.5) }
        if let hint { translate(top: at[3] - 3 * high) { p.rise(p.sheet.lay(hint, .Quiet, 44 * p.large, min(wide, 900), 3), left, 3 * high + 52, p.grounds[3].soft, 2.1) } }
    }

    // ----- How far -----

    /// The world, turning, and what of its round was travelled: once around and it goes on inside.
    func globe(_ p: Pen, _ at: Rect, _ round: Double) {
        let g = p.ground
        let r = min(at.width, at.height) * 0.47
        let c = at.center
        drawCircle(g.ink, r, c, style: Stroke(5))
        // Its meridians go by: a globe, and not a gauge.
        let turn = p.still ? 0.5 : 0.5 + p.now * 0.2
        for i in 0..<4 {
            let k = abs(sin(turn + CGFloat(i) * .pi / 4))
            drawOval(g.ink, CGPoint(x: c.x - r * k, y: c.y - r), CGSize(width: 2 * r * k, height: 2 * r), style: Stroke(2.5), alpha: 0.32)
        }
        for k: CGFloat in [-0.5, 0, 0.5] {
            let half = r * sqrt(1 - k * k)
            drawLine(g.ink, CGPoint(x: c.x - half, y: c.y + r * k), CGPoint(x: c.x + half, y: c.y + r * k), 2.5, alpha: 0.32)
        }
        let all = CGFloat(360 * round).clamped(1.5, 360 * CGFloat(LAPS)) * p.ease(0.4, 1.5)
        var end = CGPoint(x: c.x, y: c.y - r)
        for lap in 0..<LAPS {
            let sweep = (all - 360 * CGFloat(lap)).clamped(0, 360)
            if sweep <= 0 { break }
            let far = r - CGFloat(lap) * 46
            drawArc(g.mark, -90, sweep, false, CGPoint(x: c.x - far, y: c.y - far), CGSize(width: 2 * far, height: 2 * far), style: Stroke(34, cap: .round))
            let a = (-90 + sweep) * .pi / 180
            end = CGPoint(x: c.x + far * cos(a), y: c.y + far * sin(a))
        }
        let come = p.ease(0.35, 0.4)
        drawCircle(g.color, 31 * come, end)
        drawCircle(g.best, 21 * come, end)
    }

    // ----- How -----

    /// A bar for each way of going, as long as the time spent on it.
    func ways(_ p: Pen, _ at: Rect, _ rows: [Slide.Way]) {
        let g = p.ground
        let slot = min(at.height / CGFloat(rows.count), 236)
        let first = at.top + (at.height - slot * CGFloat(rows.count)) / 2
        for (i, w) in rows.enumerated() {
            let mid = first + slot * (CGFloat(i) + 0.5)
            let come = p.line(0.2 + CGFloat(i) * 0.1, 0.35)
            p.icon(w.icon, at.left, mid - 80, 62, g.ink, alpha: come)
            let told = p.text(w.told, .Strong, 44, g.ink, at.right, mid - 30, at: Pen.END, alpha: come)
            p.text(w.name, .Heading, 49, g.ink, at.left + 84, mid - 30, width: at.width - 84 - told - 28, alpha: come)
            drawRoundRect(g.mark, CGPoint(x: at.left, y: mid), CGSize(width: max(48, at.width * w.share * p.ease(0.3 + CGFloat(i) * 0.1, 0.9)), height: 48), 24, alpha: come)
        }
    }
}

// ----- When -----

extension DrawScope {
    /**
     * A dot for each day, a row for each month, as large as one went far; `come`, from 0 to 1: the year goes by from its
     * first day to its last. `best`: a day that stands out. `streak`: days in a row that do, with a thread through them,
     * as far as `lit` says.
     */
    func calendar(_ y: Year, _ at: Rect, _ come: CGFloat, _ ink: Hue, _ quiet: Hue, _ standing: Hue, best: LocalDate? = nil, streak: Streak? = nil, lit: CGFloat = 0) {
        let sorted = y.days.values.sorted()
        let most = sqrt(max(sorted.isEmpty ? 1.0 : sorted[Int(Double(sorted.count - 1) * 0.97)], 1_000.0))
        let dx = at.width / 31
        let dy = at.height / 12
        let full = min(dx, dy) / 2
        func center(_ day: LocalDate) -> CGPoint { CGPoint(x: at.left + dx * (CGFloat(day.dayOfMonth) - 0.5), y: at.top + dy * (CGFloat(day.monthValue) - 0.5)) }
        let until = streak.map { Int(CGFloat($0.days) * lit) } ?? 0
        if let streak, until > 1 {
            for i in 0..<(until - 1) {
                let day = streak.first.plusDays(i)
                if day.plusDays(1).monthValue == day.monthValue { drawLine(standing, center(day), center(day.plusDays(1)), full * 0.5, cap: .round) }
            }
        }
        var day = LocalDate.of(y.year, 1, 1)
        let n = CGFloat(lengthOfYear(y.year))
        while day.year == y.year {
            let here = ((come * 1.25 - CGFloat(day.dayOfYear) / n) * 4).clamped(0, 1)
            if let meters = y.days[day] {
                let told = day == best || streak.map { (0..<until).contains(day.toEpochDay() - $0.first.toEpochDay()) } == true
                drawCircle(told ? standing : ink, (full * (0.2 + 0.78 * min(CGFloat(sqrt(meters) / most), 1))) * here, center(day))
            } else {
                drawCircle(quiet, full * 0.16, center(day))
            }
            day = day.plusDays(1)
        }
    }
}

private extension DrawScope {
    func days(_ p: Pen, _ at: Rect, _ y: Year, _ locale: Locale) {
        let g = p.ground
        let grid = Rect(at.left + 52, at.top, at.right, at.bottom)
        let come = p.line(0, 0.4)
        for m in 1...12 { p.text(monthWord(m, locale, narrow: true).uppercased(with: locale), .Small, 32, g.soft, at.left, grid.top + grid.height / 12 * (CGFloat(m) - 0.5) + 11, alpha: come) }
        calendar(y, grid, p.line(0.2, 1.5), g.mark, g.faint, g.best, streak: y.streak, lit: p.line(2, 1.1))
    }

    // ----- Where -----

    /**
     * Every place around home, in its true direction. The distance is drawn by its powers of ten: the bakery and another
     * country hold on one page. `far`: the farthest of them, when it is told.
     */
    func rings(_ p: Pen, _ at: Rect, _ y: Year, _ far: LatLon?, _ km: (Double) -> String) {
        let g = p.ground
        guard let home = y.home else { return }
        let away = y.spots.map { ($0, Geodesy.quick(home, $0.at)) }.filter { $0.1 > 110 }.sortedByDescending { $0.0.seconds }
        let most = log10(max(away.map { $0.1 }.max() ?? 1_000.0, 10_000.0) * 1.15)
        let c = at.center
        let r = min(at.width, at.height) / 2
        // Below a hundred meters it is the same place.
        func reach(_ meters: Double) -> CGFloat { CGFloat((log10(max(meters, 100.0)) - 2) / (most - 2)) * (r - CORE) + CORE }
        func toward(_ turn: Double, _ far: CGFloat) -> CGPoint { CGPoint(x: c.x + far * CGFloat(cos(turn)), y: c.y + far * CGFloat(sin(turn))) }
        let rings = Array(sequence(first: 1_000.0) { $0 * 10 }.prefix(while: { log10($0) < most }))
        for (i, ring) in rings.enumerated() { drawCircle(g.ink, reach(ring) * p.ease(0.1 + CGFloat(i) * 0.08, 0.8), c, style: Stroke(2.5), alpha: 0.22) }
        let longest = away.map { $0.0.seconds }.max() ?? 1.0
        let marks = away.map { spot, meters in ((Geodesy.bearing(home, spot.at) - 90) * .pi / 180, reach(meters), 10 + 32 * CGFloat(sqrt(spot.seconds / longest))) }
        for (i, mark) in marks.enumerated() {
            let (turn, reach, dot) = mark
            let e = p.ease(0.35 + CGFloat(i) * 0.04, 0.9)
            if e <= 0 { continue }
            let here = toward(turn, reach * e)
            let told = away[i].0.at == far
            drawCircle(g.color, dot + 4, here)
            drawCircle(told ? g.best : g.mark, dot, here)
            if !told { continue }
            // The farthest is ringed, and its ring goes out once as it is named.
            drawCircle(g.best, dot + 14, here, style: Stroke(4), alpha: p.line(1.2, 0.3))
            let out = p.ease(2.3, 1.1)
            if out > 0 && out < 1 { drawCircle(g.best, dot + 14 + 70 * out, here, style: Stroke(4), alpha: 1 - out) }
        }
        // The rings are named where there is the most room between the places.
        let turns: [Double] = (0..<24).map { Double($0) * .pi / 12 }
        let clear: Double = turns.maxBy { (a: Double) -> CGFloat in
            let each: [CGFloat] = rings.map { (ring: Double) -> CGFloat in
                let gaps: [CGFloat] = marks.map { (m: (Double, CGFloat, CGFloat)) -> CGFloat in
                    let one = toward(m.0, m.1)
                    let other = toward(a, reach(ring))
                    return hypot(one.x - other.x, one.y - other.y) - m.2
                }
                return gaps.min() ?? 0
            }
            return each.min() ?? 0
        } ?? 0
        let named = p.line(0.8, 0.4)
        if named > 0 {
            for ring in rings {
                let label = p.sheet.lay("\(km(ring))\u{00A0}km", .Small, 32)
                let middle = toward(clear, reach(ring))
                drawRect(g.color, CGPoint(x: middle.x - label.size.width / 2 - 10, y: middle.y - label.size.height / 2), CGSize(width: label.size.width + 20, height: label.size.height), alpha: named)
                p.text("\(km(ring))\u{00A0}km", .Small, 32, g.soft, middle.x, middle.y - label.size.height / 2 + label.firstBaseline, at: Pen.MIDDLE, alpha: named)
            }
        }
        drawCircle(g.color, 41, c)
        drawCircle(g.ink, 36, c)
        drawCircle(g.color, 13, c)
    }

    // ----- At home -----

    /// A hundred marks, as many of them full as hundredths of the time were spent at home.
    func hundred(_ p: Pen, _ at: Rect, _ part: Int) {
        let g = p.ground
        let side = min(at.width, at.height)
        let cell = side / 10
        let corner = CGPoint(x: at.center.x - side / 2, y: at.center.y - side / 2)
        let come = p.line(0.4, 1.4)
        for i in 0..<100 {
            let c = CGPoint(x: corner.x + (CGFloat(i % 10) + 0.5) * cell, y: corner.y + (CGFloat(i / 10) + 0.5) * cell)
            let full = i < part ? Out.transform(((come * 1.2 - CGFloat(i) / 100) * 6).clamped(0, 1)) : 0
            if full > 0 { drawCircle(g.mark, cell * (0.13 + 0.29 * full), c) } else { drawCircle(g.faint, cell * 0.13, c) }
        }
    }

    // ----- Away -----

    /// A row for each month, a night after the other: a thin line at home, a bar for the nights away, and nothing where it is not known.
    func stays(_ p: Pen, _ at: Rect, _ y: Year, _ locale: Locale) {
        let g = p.ground
        let left = at.left + 52
        let dx = (at.width - 52) / 31
        let dy = at.height / 12
        func xOf(_ day: LocalDate) -> CGFloat { left + dx * (CGFloat(day.dayOfMonth) - 0.5) }
        func yOf(_ day: LocalDate) -> CGFloat { at.top + dy * (CGFloat(day.monthValue) - 0.5) }
        let come = p.line(0, 0.4)
        for m in 1...12 {
            let month = YearMonth.of(y.year, m)
            p.text(monthWord(m, locale, narrow: true).uppercased(with: locale), .Small, 32, g.soft, at.left, at.top + dy * (CGFloat(m) - 0.5) + 11, alpha: come)
            let drawn = left + dx * 31 * p.ease(0.15 + CGFloat(m - 1) * 0.05, 0.8)
            for d in 1...month.lengthOfMonth() {
                let from = left + dx * CGFloat(d - 1)
                if y.nights[month.atDay(d)] != nil && from < drawn {
                    drawLine(g.faint, CGPoint(x: from, y: at.top + dy * (CGFloat(m) - 0.5)), CGPoint(x: min(from + dx, drawn), y: at.top + dy * (CGFloat(m) - 0.5)), 4)
                }
            }
        }
        // The nights away in a row, each a bar; the longest stay is the one that stands out, and each of three nights or more says how many.
        let away = y.nights.filter { !$0.value }.keys.sorted()
        var runs = [[LocalDate]]()
        for night in away {
            if let last = runs.last?.last, last.plusDays(1) == night { runs[runs.count - 1].append(night) } else { runs.append([night]) }
        }
        let high = min(30, dy * 0.42)
        for (k, run) in runs.enumerated() {
            let e = p.ease(1.1 + CGFloat(k) * 0.1, 0.5)
            if e <= 0 { continue }
            let color = run.first == y.sojourn?.first ? g.best : g.mark
            var parts = [[LocalDate]]()
            for night in run {
                if let last = parts.last?.last, last.monthValue == night.monthValue { parts[parts.count - 1].append(night) } else { parts.append([night]) }
            }
            for part in parts {
                drawRoundRect(color, CGPoint(x: xOf(part[0]) - high / 2, y: yOf(part[0]) - high / 2), CGSize(width: max(high, (xOf(part[part.count - 1]) - xOf(part[0]) + high) * e), height: high), high / 2)
            }
            if run.count < 3 { continue }
            let lastPart = parts[parts.count - 1]
            let end = lastPart[lastPart.count - 1]
            let count = "\(run.count)"
            let room = xOf(end) + high / 2 + 14 + p.wide(count, .Strong, 36) <= at.right
            p.text(count, .Strong, 36, g.ink, room ? xOf(end) + high / 2 + 14 : xOf(lastPart[0]) - high / 2 - 14, yOf(end) + 13, at: room ? Pen.START : Pen.END, alpha: p.line(1.4 + CGFloat(k) * 0.1, 0.3))
        }
    }

    // ----- The places one goes back to -----

    /// The places by rank, the last of them first: the first comes last, and is set the largest.
    func top(_ p: Pen, _ at: Rect, _ rows: [Slide.Top]) {
        let g = p.ground
        // The first takes half as much room again.
        let slot = min(at.height / (CGFloat(rows.count) + 0.5), 290)
        var y = at.top + (at.height - slot * (CGFloat(rows.count) + 0.5)) / 2
        for (i, row) in rows.enumerated() {
            let first = i == 0
            let high = first ? slot * 1.5 : slot
            let mid = y + high / 2
            y += high
            let from = 0.35 + CGFloat(rows.count - 1 - i) * 0.42
            let e = p.ease(from, first ? 0.9 : 0.7)
            if e <= 0 { continue }
            let alpha = p.line(from, 0.25)
            let rank: CGFloat = first ? 250 : 150
            translate(top: (1 - e) * 80) {
                let numeral = p.text("\(i + 1)", .Giant, rank, g.ink, at.left - rank * 0.03, mid + rank * 0.36, alpha: alpha)
                let x = at.left + max(numeral + 34, 150)
                let name = first ? max(p.fit(row.name, .Title, 92, at.right - x), 64) : 62
                p.text(row.name, .Title, name, g.ink, x, mid - 2, width: at.right - x, alpha: alpha)
                p.text(row.under, .Quiet, 44, g.soft, x, mid + 58, width: at.right - x, alpha: alpha)
            }
        }
    }

    // ----- The trip of the year -----

    /// The trip as it is made, drawn from one end to the other, and then gone along both ways.
    func trace(_ p: Pen, _ at: Rect, _ u: Usual, _ names: Pair<String, String>?) {
        let g = p.ground
        let points = u.shape.count > 1 ? u.shape : [u.a, u.b]
        // North at the top, and as wide as it is at that latitude.
        let k = cos(points.sumOf { $0.lat } / Double(points.count) * .pi / 180)
        let xs = points.map { $0.lon * k }
        let ys = points.map { -$0.lat }
        let box = Rect(at.left + 70, at.top + 120, at.right - 70, at.bottom - 120)
        let (xLow, xHigh, yLow, yHigh) = (xs.min()!, xs.max()!, ys.min()!, ys.max()!)
        let scale = min(Double(box.width) / max(xHigh - xLow, 1e-9), Double(box.height) / max(yHigh - yLow, 1e-9))
        let placed = points.indices.map { i in
            CGPoint(x: box.center.x + CGFloat((xs[i] - (xHigh + xLow) / 2) * scale), y: box.center.y + CGFloat((ys[i] - (yHigh + yLow) / 2) * scale))
        }
        let measure = PathMeasure(placed)
        let e = p.ease(0.4, 1.6)
        if e > 0 { drawPath(measure.segment(measure.length * e), g.mark, style: Stroke(18, cap: .round, join: .round)) }
        // The trip was kept from its first place to its second, unless it is only ever made the other way.
        let turned = Geodesy.quick(points[0], u.a) > Geodesy.quick(points[0], u.b)
        let along = (0...48).map { measure.position(measure.length * CGFloat($0) / 48) }
        let ends: [(CGPoint, CGFloat)] = [(placed[0], 0.3), (placed[placed.count - 1], 1.7)]
        for (here, from) in ends { drawCircle(g.color, 36 * p.ease(from, 0.5), here) }
        // There and back, slower at each end, where it comes to rest inside the ring.
        if !p.still {
            let now = p.now
            if now >= 2.4 {
                let turn = ((now - 2.4) / 5.6).truncatingRemainder(dividingBy: 1)
                let x = 1 - abs(2 * turn - 1)
                let here = measure.position(measure.length * (x * x * (3 - 2 * x)))
                drawCircle(g.color, 30, here)
                drawCircle(g.best, 20, here)
            }
        }
        for (i, end) in ends.enumerated() {
            let (here, from) = end
            let come = p.ease(from, 0.5)
            if come > 0 { drawCircle(g.mark, 20 * come, here, style: Stroke(18 * come)) }
            guard let names else { continue }
            let name = (i == 0) != turned ? names.first : names.second
            // Named above, under or beside it: where the least of the trip goes by.
            let wide = min(p.wide(name, .Heading, 46), at.width * 0.7)
            let middle = (here.x - wide / 2).clamped(at.left, at.right - wide)
            let spots = [CGPoint(x: middle, y: here.y - 58), CGPoint(x: middle, y: here.y + 90), CGPoint(x: here.x + 52, y: here.y + 16), CGPoint(x: here.x - 52 - wide, y: here.y + 16)]
                .filter { $0.x >= at.left && $0.x + wide <= at.right && $0.y - 46 >= at.top && $0.y + 14 <= at.bottom }
            guard let spot = spots.minBy({ s in
                let box = Rect(s.x, s.y - 46, s.x + wide, s.y + 14).inflate(16)
                return along.filter { box.contains($0) }.count
            }) else { continue }
            p.text(name, .Heading, 46, g.ink, spot.x, spot.y, width: wide, alpha: p.line(from + 0.1, 0.3))
        }
    }

    // ----- The lines -----

    /// The lines taken the most, each with its badge and a bar as long as it was taken often.
    func lines(_ p: Pen, _ at: Rect, _ rows: [(LineSign, String)], _ shares: [CGFloat]) {
        let g = p.ground
        let slot = min(at.height / CGFloat(rows.count), 200)
        let first = at.top + (at.height - slot * CGFloat(rows.count)) / 2
        let badge = rows.map { p.badge($0.0, 104) }.max() ?? 0
        let count = rows.map { p.wide($0.1, .Heading, 46) }.max() ?? 0
        for (i, row) in rows.enumerated() {
            let (line, times) = row
            let mid = first + slot * (CGFloat(i) + 0.5)
            let come = p.line(0.2 + CGFloat(i) * 0.1, 0.3)
            p.badge(line, at.left, mid, 104, badge, alpha: come)
            let from = at.left + badge + 30
            let long = max(30, (at.right - from - count - 22) * shares[i] * p.ease(0.3 + CGFloat(i) * 0.1, 0.9))
            drawRoundRect(g.mark, CGPoint(x: from, y: mid - 15), CGSize(width: long, height: 30), 15, alpha: come)
            p.text(times, .Heading, 46, g.ink, from + long + 22, mid + 16, alpha: come)
        }
    }

    // ----- The days of the week -----

    /// A bar for each day of the week, as tall as one goes far on it; the one that stands out says how far.
    func week(_ p: Pen, _ at: Rect, _ values: [Double], _ best: Int, _ names: [String], _ told: String) {
        let g = p.ground
        let base = at.bottom - 74
        let top = at.top + 80
        let slot = at.width / CGFloat(values.count)
        let bar = min(slot - 32, 124)
        let most = max(values.max() ?? 0, 1.0)
        drawLine(g.faint, CGPoint(x: at.left, y: base), CGPoint(x: at.right, y: base), 3)
        for (i, v) in values.enumerated() {
            let x = at.left + slot * CGFloat(i) + (slot - bar) / 2
            p.text(names[i], .Quiet, 40, g.soft, x + bar / 2, base + 56, at: Pen.MIDDLE, alpha: p.line(0.1 + CGFloat(i) * 0.05, 0.3))
            if v <= 0 { continue }
            let tall = max(12, (base - top) * CGFloat(v / most)) * p.ease(0.25 + CGFloat(i) * 0.07, 0.9)
            if tall <= 0 { continue }
            drawPath(roundTop(Rect(x, base - tall, x + bar, base), min(18, tall)), i == best ? g.best : g.mark)
            if i == best {
                let half = p.wide(told, .Strong, 40) / 2
                p.text(told, .Strong, 40, g.ink, (x + bar / 2).clamped(at.left + half, at.right - half), base - tall - 22, at: Pen.MIDDLE, alpha: p.line(1.2, 0.3))
            }
        }
    }

    // ----- The hours of the day -----

    /**
     * The day as a dial, midnight at the top: a spoke for each hour, as long as one sets off in it often. The sun where one
     * set off the earliest, the moon where one came back the latest.
     */
    func dial(_ p: Pen, _ at: Rect, _ counts: [Int], _ best: Int, _ early: Double?, _ late: Double?, _ names: [String]) {
        let g = p.ground
        let c = at.center
        let far = min(at.width, at.height) / 2 - 96
        let near = far * 0.36
        let most = max(counts.max() ?? 0, 1)
        func toward(_ turn: Double, _ reach: CGFloat) -> CGPoint { CGPoint(x: c.x + reach * CGFloat(cos(turn)), y: c.y + reach * CGFloat(sin(turn))) }
        let face = p.ease(0, 0.8)
        drawCircle(g.faint, (near - 20) * face, c, style: Stroke(3))
        // The ring the hour one sets off in the most reaches.
        drawCircle(g.faint, (far + 18) * face, c, style: Stroke(3))
        for (i, name) in names.enumerated() {
            let turn = Double(i * 90 - 90) * .pi / 180
            drawLine(g.ink, toward(turn, far + 8), toward(turn, far + 28), 3, alpha: p.line(0.3, 0.4) * 0.5)
            let here = toward(turn, far + 66)
            p.text(name, .Small, 32, g.soft, here.x, here.y + 11, at: Pen.MIDDLE, alpha: p.line(0.3, 0.4))
        }
        let wide = CGFloat(2 * Double.pi * Double(near) / 24 * 0.6)
        for (hour, n) in counts.enumerated() {
            let turn = ((Double(hour) + 0.5) * 15 - 90) * .pi / 180
            if n == 0 {
                drawCircle(g.faint, 5, toward(turn, near))
                continue
            }
            let e = p.ease(0.25 + CGFloat(hour) * 0.035, 0.8)
            if e <= 0 { continue }
            // The longest is the one that stands out: by its length, and by its color.
            drawLine(hour == best ? g.best : g.mark, toward(turn, near), toward(turn, near + max(1, (far - near - wide / 2) * CGFloat(n) / CGFloat(most)) * e), wide, cap: .round)
        }
        let come = p.line(2.2, 0.4)
        for (minutes, icon) in [(early, Icons.SunHorizon), (late, Icons.Moon)] {
            guard let minutes else { continue }
            let here = toward((minutes / 4 - 90) * .pi / 180, near - 20 - 62)
            p.icon(icon, here.x - 28, here.y - 28, 56, g.ink, alpha: come)
        }
    }

    // ----- The longest day -----

    /// The year from left to right, each day as tall as one went far on it; the longest stands out, a dot over it.
    func skyline(_ p: Pen, _ at: Rect, _ y: Year, _ locale: Locale) {
        let g = p.ground
        let base = at.bottom - 62
        let top = at.top + 60
        let n = lengthOfYear(y.year)
        let slot = at.width / CGFloat(n)
        let most = sqrt(max(y.days.values.max() ?? 1.0, 1.0))
        let come = p.line(0.25, 1.4)
        drawLine(g.faint, CGPoint(x: at.left, y: base), CGPoint(x: at.right, y: base), 3)
        for m in 1...12 {
            let month = YearMonth.of(y.year, m)
            let x = at.left + slot * (CGFloat(month.atDay(1).dayOfYear - 1) + CGFloat(month.lengthOfMonth()) / 2)
            p.text(monthWord(m, locale, narrow: true).uppercased(with: locale), .Small, 32, g.soft, x, base + 48, at: Pen.MIDDLE, alpha: p.line(0.1, 0.4))
        }
        for (day, meters) in y.days.sorted(by: { $0.key < $1.key }) {
            if meters <= 0 { continue }
            let i = day.dayOfYear - 1
            let here = Out.transform(((come * 1.2 - CGFloat(i) / CGFloat(n)) * 5).clamped(0, 1))
            if here <= 0 { continue }
            // Square roots, as in the calendar: one journey does not flatten the other days.
            let tall = max((base - top) * CGFloat(sqrt(meters) / most), 3) * here
            if day != y.longest?.day {
                drawRect(g.mark, CGPoint(x: at.left + slot * CGFloat(i), y: base - tall), CGSize(width: slot + 0.6, height: tall))
                continue
            }
            let wide = max(slot * 3, 9)
            let x = at.left + slot * (CGFloat(i) + 0.5)
            drawRect(g.best, CGPoint(x: x - wide / 2, y: base - tall), CGSize(width: wide, height: tall))
            drawCircle(g.best, 11 * p.ease(1.7, 0.5), CGPoint(x: x, y: base - tall - 26))
        }
    }

    // ----- The records -----

    func feats(_ p: Pen, _ at: Rect, _ rows: [Slide.Feat]) {
        let g = p.ground
        let slot = min(at.height / CGFloat(rows.count), 220)
        let first = at.top + (at.height - slot * CGFloat(rows.count)) / 2
        for (i, row) in rows.enumerated() {
            let mid = first + slot * (CGFloat(i) + 0.5)
            let from = 0.3 + CGFloat(i) * 0.12
            let e = p.ease(from, 0.7)
            if e <= 0 { continue }
            let alpha = p.line(from, 0.3)
            translate(top: (1 - e) * 56) {
                p.icon(row.icon, at.left, mid - 38, 76, g.ink, alpha: alpha)
                p.text(row.name, .Heading, 49, g.ink, at.left + 108, mid - 8, width: at.width - 108, alpha: alpha)
                p.text(row.told, .Quiet, 46, g.soft, at.left + 108, mid + 52, width: at.width - 108, alpha: alpha)
            }
        }
    }
}

private func roundTop(_ r: Rect, _ corner: CGFloat) -> CGPath {
    let c = max(0, min(corner, r.width / 2, r.height))
    let path = CGMutablePath()
    path.move(to: CGPoint(x: r.left, y: r.bottom))
    path.addLine(to: CGPoint(x: r.left, y: r.top + c))
    path.addArc(tangent1End: CGPoint(x: r.left, y: r.top), tangent2End: CGPoint(x: r.left + c, y: r.top), radius: c)
    path.addLine(to: CGPoint(x: r.right - c, y: r.top))
    path.addArc(tangent1End: CGPoint(x: r.right, y: r.top), tangent2End: CGPoint(x: r.right, y: r.top + c), radius: c)
    path.addLine(to: CGPoint(x: r.right, y: r.bottom))
    path.closeSubpath()
    return path
}

private struct PathMeasure {
    let points: [CGPoint]
    let lengths: [CGFloat]

    init(_ points: [CGPoint]) {
        self.points = points
        var sum: CGFloat = 0
        var all: [CGFloat] = [0]
        for (a, b) in points.zipWithNext() {
            sum += hypot(b.x - a.x, b.y - a.y)
            all.append(sum)
        }
        lengths = all
    }

    var length: CGFloat { lengths[lengths.count - 1] }

    func position(_ distance: CGFloat) -> CGPoint {
        if points.count < 2 { return points.first ?? .zero }
        let d = distance.clamped(0, length)
        var i = 1
        while i < points.count - 1 && lengths[i] < d { i += 1 }
        let span = lengths[i] - lengths[i - 1]
        let k = span > 0 ? (d - lengths[i - 1]) / span : 0
        return CGPoint(x: points[i - 1].x + (points[i].x - points[i - 1].x) * k, y: points[i - 1].y + (points[i].y - points[i - 1].y) * k)
    }

    func segment(_ to: CGFloat) -> CGPath {
        let path = CGMutablePath()
        guard let first = points.first else { return path }
        path.move(to: first)
        for i in 1..<max(points.count, 1) where lengths[i] < to { path.addLine(to: points[i]) }
        path.addLine(to: position(to))
        return path
    }
}

// ----- The bands that close -----

/// What is written in the bands.
final class Bands {
    let title: String
    let far: String
    let unit: String
    let places: String
    let towns: String?
    let moving: String
    let line: String?
    let day: String
    let best: String

    init(_ title: String, _ far: String, _ unit: String, _ places: String, _ towns: String?, _ moving: String, _ line: String?, _ day: String, _ best: String) {
        self.title = title
        self.far = far
        self.unit = unit
        self.places = places
        self.towns = towns
        self.moving = moving
        self.line = line
        self.day = day
        self.best = best
    }

    var spoken: String { [title, "\(far) \(unit)", places, towns, moving, line, day, best].compactMap { $0 }.filter { !$0.isEmpty }.joined(separator: ", ") }
}

@MainActor
private func bands(_ model: AppModel, _ story: YearStory, _ locale: Locale) -> Bands {
    let y = story.year
    let num = model.graph.locale
    let (distance, unit) = far(model, y.totals.allMeters)
    let spots = y.spots.count
    return Bands(
        string(.year_title, y.year), distance, unit, plural(.tale_spots, spots, whole(Double(spots), num)),
        story.towns.count > 1 ? plural(.year_towns, story.towns.count, story.towns.count) : nil,
        "\(whole(y.totals.allSeconds / 3600, num)) h \(string(.tale_moving))",
        y.lines.first.flatMap { $0.times >= 5 ? "\($0.line.name) × \($0.times)" : nil },
        y.longest.map { dayOf($0.day, locale) } ?? "", y.longest.map { string(.tale_best, model.graph.format.distance($0.meters).description) } ?? ""
    )
}

private extension DrawScope {
    /**
     * The four bands, each with a figure of the year, which comes up from behind the band under it. `top` and `bottom`:
     * what the system draws over it. In a picture, it is signed.
     */
    func closing(_ p: Pen, _ y: Year, _ w: Bands, _ top: CGFloat, _ bottom: CGFloat) {
        let wide = min(size.width - 2 * EDGE, COLUMN)
        let left = (size.width - wide) / 2
        let right = left + wide
        let heights = [0.30, 0.21, 0.21, 0.28].map { CGFloat($0) * (size.height - top - bottom) }
        var at: CGFloat = 0
        @discardableResult
        func text(_ t: String, _ face: Face, _ size: CGFloat, _ color: Hue, _ x: CGFloat, _ base: CGFloat, _ width: CGFloat? = nil, end: Bool = false) -> CGFloat {
            p.text(t, face, p.fit(t, face, size, width ?? wide), color, x, base, at: end ? Pen.END : Pen.START)
        }
        for (i, h) in heights.enumerated() {
            let from = at
            let tall = h + (i == 0 ? top : 0) + (i == 3 ? bottom : 0)
            let ground = p.grounds[i]
            drawRect(ground.color, CGPoint(x: 0, y: from), CGSize(width: size.width, height: tall + 1))
            let foot = from + (i == 0 ? top : 0) + h
            clipRect(0, from, size.width, from + tall) {
                translate(top: (1 - p.ease(0.1 + CGFloat(i) * 0.1, 0.9)) * tall) {
                    switch i {
                    case 0:
                        text(w.title, .Title, 60, ground.ink, left, foot - h + 96)
                        if p.picture { text(string(.app_name), .Title, 44, ground.ink, right, foot - h + 96, end: true) }
                        let end = text(w.far, .Giant, 300, ground.ink, left - 12, foot - 56, min(wide, 1080 - 2 * EDGE) - 150)
                        text(w.unit, .Number, 84, ground.ink, left + end + 4, foot - 56)
                    case 1:
                        text(w.places, .Giant, 132, ground.ink, left - 5, from + h / 2 + (w.towns != nil ? 4 : 46))
                        if let towns = w.towns { text(towns, .Title, 66, ground.soft, left, from + h / 2 + 96) }
                    case 2:
                        text(w.moving, .Giant, 132, ground.ink, left - 5, from + h / 2 + (w.line != nil ? 4 : 46))
                        if let line = w.line { text(line, .Title, 66, ground.ink, left, from + h / 2 + 96) }
                    default:
                        calendar(y, Rect(left - 8, from + 44, right + 8, foot - 150), p.line(0.5, 1.5), ground.mark, ground.faint, ground.ink, best: y.longest?.day)
                        text(w.day, .Title, 58, ground.ink, left, foot - 62)
                        text(w.best, .Title, 40, ground.soft, right, foot - 62, end: true)
                    }
                }
            }
            at += tall
        }
    }
}

private let WORLD_M = 40_075_000.0

/// How many times around the world are drawn.
private let LAPS = 3

/// Home, in the middle of its rings.
private let CORE: CGFloat = 54
