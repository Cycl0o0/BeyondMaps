import SwiftUI

// ----- What the person asks of a year -----

extension AppModel {
    func openYear(_ year: Int = yearToTell()) {
        if guidance.value != nil || !yearInSeason() { return }
        let p = YearPanel(year)
        push(p)
        let days = graph.days!
        Task { p.years = await days.years() }
        showYear(p, year)
    }

    func showYear(_ p: YearPanel, _ year: Int) {
        p.year = year
        p.story = nil
        p.job?.cancel()
        let stories = graph.days.year(year)
        p.job = Task {
            for await story in stories {
                p.story = story
                if story.read == nil && p.framed != year && panel === p {
                    p.framed = year
                    frame(story)
                }
            }
        }
    }

    /// The country one lives in fills the map; what is beyond it is a gesture away.
    private func frame(_ story: YearStory) {
        guard let home = story.year.home else { return }
        let near = story.year.spots.filter { Geodesy.quick($0.at, home) < 25_000 }.map(\.at)
        if near.count > 1 { map.fit(near, maxZoom: 13.5) } else { map.goTo(home, 11.0) }
    }

    /// A month of the year in the calendar, with the last day something was recorded on.
    func openMonth(_ p: YearPanel, _ month: Int) {
        guard let day = p.story?.year.days.keys.filter({ $0.monthValue == month }).max() else { return }
        openCalendar(TimelinePanel(day))
    }
}

// ----- The year in the card -----

struct YearHead: View {
    let model: AppModel
    let p: YearPanel
    @Environment(\.tints) private var t

    var body: some View {
        let locale = Locale.current
        let under: String = if let story = p.story, story.read == nil {
            if story.year.days.isEmpty {
                string(.nothing_recorded)
            } else {
                [
                    model.graph.format.distance(story.year.totals.allMeters).description,
                    plural(.places, story.year.spots.count, story.year.spots.count),
                    story.year.first.flatMap { $0.dayOfYear > 15 ? string(.year_since, dayOf($0, locale)) : nil },
                ].compactMap { $0 }.joined(separator: " · ")
            }
        } else {
            string(.year_reading)
        }
        TitleHead(string(.year_title, p.year), under, onClose: { model.back() }) {
            if let years = p.years, p.year > years.lowerBound { DiscButton(Icons.Back, string(.year_before), ink: t.tint) { model.showYear(p, p.year - 1) } }
            if let years = p.years, p.year < years.upperBound { DiscButton(Icons.Forward, string(.year_after), ink: t.tint) { model.showYear(p, p.year + 1) } }
        }
    }
}

struct YearBody: View {
    let model: AppModel
    let p: YearPanel
    let padding: EdgeInsets
    @Environment(\.tints) private var t

    var body: some View {
        let f = model.graph.format
        let locale = Locale.current
        LazyColumn(padding) {
            if let story = p.story {
                let y = story.year
                if story.read == nil && !y.full {
                    Notice(y.first.map { string(.year_short, dayOf($0, locale)) } ?? string(.year_empty, p.year), icon: Icons.Past, action: string(.year_import)) { model.openHistorySettings() }
                        .padding(.top, 4)
                        .padding(.bottom, 8)
                }
                if story.read != nil || y.full {
                    let ready = story.read == nil
                    WordButton(string(.year_play), icon: Icons.Play, ground: ready ? t.action : t.fill, ink: ready ? t.onAction : t.soft, wide: true, enabled: ready) { model.telling = story }
                        .padding(.horizontal, 18)
                        .padding(.top, 2)
                        .padding(.bottom, 8)
                }
                if story.read == nil && y.full { Glance(model: model, y: y) }
                if story.read != nil || !y.days.isEmpty {
                    MonthChart(months: y.months, read: story.read, say: { f.distance($0).description }) { model.openMonth(p, $0) }
                        .padding(.horizontal, 18)
                        .padding(.top, 6)
                }
                let ways = y.totals.meters.filter { $0.key != .Unknown && $0.value >= 100 }.sorted { $0.value > $1.value }
                if !ways.isEmpty {
                    Heading(string(.ways)).padding(.top, 16)
                    let most = ways[0].value
                    ForEach(ways, id: \.key) { e in
                        Amount(e.key.icon, string(e.key.label), f.distance(e.value).description, hours(y.totals.seconds[e.key] ?? 0, model.graph.locale), e.value / most)
                    }
                }
                if story.read == nil {
                    let feats = [
                        y.longest.map { (Icons.Calendar, Texts.year_longest, $0) }, y.walked.map { (Icons.Walk, Texts.year_walked, $0) }, y.farthest.map { (Icons.Globe, Texts.year_far, $0) },
                    ].compactMap { $0 }
                    let kept = records(y)
                    if !feats.isEmpty || !kept.isEmpty {
                        Heading(string(.year_feats)).padding(.top, 16)
                        ForEach(feats.indices, id: \.self) { i in
                            FeatRow(model: model, icon: feats[i].0, name: string(feats[i].1), feat: feats[i].2, where: feats[i].1 == .year_far ? story.far : nil)
                        }
                        if let s = y.streak { DayRow(model: model, icon: Icons.Trophy, name: string(.year_streak), figure: plural(.year_days, s.days, s.days), where: nil, from: s.first) }
                        // Told from the evening it began, not the morning after.
                        if let s = y.sojourn { DayRow(model: model, icon: Icons.Hotel, name: string(.year_sojourn), figure: plural(.year_nights, s.nights, s.nights), where: story.sojourn, from: s.first.minusDays(1)) }
                        ForEach(kept.indices, id: \.self) { i in RecordRow(model: model, r: kept[i]) }
                    }
                    if y.trips >= HABITS || y.usual != nil { Habits(model: model, story: story) }
                    if !y.lines.isEmpty {
                        Heading(string(.year_lines)).padding(.top, 16)
                        Flow(spacing: 16, lines: 10) {
                            ForEach(y.lines.take(12), id: \.line) { r in
                                HStack(spacing: 7) {
                                    LineBadge(r.line.name, nil, lineColor(r.line.color), lineColor(r.line.ink))
                                    Text(plural(.times, r.times, r.times)).style(Type.figures).foregroundStyle(t.soft)
                                }
                            }
                        }
                        .padding(.horizontal, 18)
                        .padding(.vertical, 4)
                    }
                }
                if !story.haunts.isEmpty {
                    Heading(string(.places_seen)).padding(.top, 16)
                    ForEach(story.haunts, id: \.at) { h in HauntRow(model: model, h: h) { model.openHaunt(h) } }
                }
                if story.towns.count > 1 {
                    Heading(plural(.year_towns, story.towns.count, story.towns.count)).padding(.top, 16)
                    Text(story.towns.joined(separator: " · ")).style(Type.body)
                        .padding(.horizontal, 18)
                        .padding(.vertical, 4)
                }
            } else {
                WaitingRows(count: 4)
            }
        }
    }
}

/// Trips enough for habits to show.
let HABITS = 20

/// A record of the year: what it is, its figure in words, and its day.
final class Record {
    let icon: Icon
    let name: Texts
    let best: Best

    init(_ icon: Icon, _ name: Texts, _ best: Best) {
        self.icon = icon
        self.name = name
        self.best = best
    }
}

func records(_ y: Year) -> [Record] {
    [
        y.farthestTrip.map { Record(Icons.Path, .year_farthest_trip, $0) },
        y.longestWalk.map { Record(Icons.Walk, .year_longest_walk, $0) },
        y.longestRide.map { Record(Icons.Bike, .year_longest_ride, $0) },
        y.fastest.map { Record(Icons.Gauge, .year_fastest, $0) },
        y.highest.map { Record(Icons.Mountain, .year_highest, $0) },
        y.earliest.map { Record(Icons.SunHorizon, .year_earliest, $0) },
        y.latest.map { Record(Icons.Moon, .year_latest, $0) },
    ].compactMap { $0 }
}

/// The figure of a record: `612 km`, `298 km/h`, `1 853 m`, `05:12`.
@MainActor
func recordFigure(_ model: AppModel, _ r: Record) -> String {
    let f = model.graph.format
    let v = r.best.value
    return switch r.name {
    case .year_farthest_trip, .year_longest_walk, .year_longest_ride: f.distance(v).description
    case .year_fastest: f.speed(v).description
    case .year_highest: height(model, v)
    default: clock(v)
    }
}

/// How a record was made, when it says something: `en train`, `à vélo`.
func recordWay(_ r: Record) -> String? {
    switch r.name {
    case .year_farthest_trip, .year_fastest: r.best.travel.map { by($0, r.name == .year_fastest ? r.best.value : nil) }
    default: nil
    }
}

/// `en train`, `à pied`: a trip by public transport faster than 150 km/h is one by train.
func by(_ travel: Travel, _ speed: Double? = nil) -> String { string(byWord(travel, speed)) }

func byWord(_ travel: Travel, _ speed: Double? = nil) -> Texts {
    switch travel {
    case .Walk: .by_walk
    case .Run: .by_run
    case .Cycle: .by_cycle
    case .Drive: .by_drive
    case .Transit: (speed ?? 0.0) > 42 ? .by_train : .by_transit
    case .Plane, .Unknown: .by_plane
    }
}

/// `05:12`, from minutes of the day.
func clock(_ minutes: Double) -> String { String(format: "%02d:%02d", locale: .ROOT, Int(minutes / 60) % 24, Int(minutes) % 60) }

/// `1 853 m`, or feet: as high as it is, with the thousands apart.
@MainActor
func height(_ model: AppModel, _ meters: Double) -> String {
    model.graph.format.units == .Imperial ? "\(grouped(Int(meters / 0.3048), model.graph.locale))\u{00A0}ft" : "\(grouped(Int(meters), model.graph.locale))\u{00A0}m"
}

/// `8 h`, `8:00`: the hour one sets off at most.
func hourWord(_ hour: Int, _ locale: Locale) -> String { locale.languageTag == "fr" ? "\(hour)\u{00A0}h" : "\(hour):00" }

/// The weekday one goes farthest on, from Monday at 0; null when every day is the same.
func bestWeekday(_ y: Year) -> Int? {
    let w = y.weekdays
    return w.indices.maxBy { w[$0] }.flatMap { w[$0] > 0 ? $0 : nil }
}

/// The hour most trips begin at.
func peakHour(_ y: Year) -> Int? {
    let d = y.departures
    return d.indices.maxBy { d[$0] }.flatMap { d[$0] > 0 ? $0 : nil }
}

extension YearBody {
    private struct RecordRow: View {
        let model: AppModel
        let r: Record
        @Environment(\.tints) private var t

        var body: some View {
            ListRow(
                string(r.name), action: { model.openTimeline(r.best.day) },
                under: { Under([recordFigure(model, r), recordWay(r), dayOf(r.best.day, Locale.current)].compactMap { $0 }.joined(separator: " · ")) },
                lead: { IconDisc(r.icon, ground: t.fill, ink: t.tint) }, trailing: { IconView(Icons.Forward, 16, t.soft) }
            )
        }
    }

    /// A record that lasted: how long, where when it is known, and the day it began, which a touch opens.
    private struct DayRow: View {
        let model: AppModel
        let icon: Icon
        let name: String
        let figure: String
        let `where`: String?
        let from: LocalDate
        @Environment(\.tints) private var t

        var body: some View {
            ListRow(
                name, action: { model.openTimeline(from) },
                under: { Under([figure, `where`, string(.year_from, dayOf(from, Locale.current))].compactMap { $0 }.joined(separator: " · ")) },
                lead: { IconDisc(icon, ground: t.fill, ink: t.tint) }, trailing: { IconView(Icons.Forward, 16, t.soft) }
            )
        }
    }

    /// The figures of the year side by side: trips, days out, the time at home, and the nights away.
    private struct Glance: View {
        let model: AppModel
        let y: Year

        var body: some View {
            let locale = model.graph.locale
            let n = { (v: Int) in grouped(v, locale) }
            let home = y.atHome.map { share in
                let percent = NumberFormatter()
                percent.locale = locale
                percent.numberStyle = .percent
                return percent.string(from: NSNumber(value: share)) ?? "\((share * 100).roundToInt())%"
            }
            let tiles: [(String, String)] = [
                (n(y.trips), plural(.year_trips, y.trips, n(y.trips))),
                (n(y.out), plural(.year_out, y.out, n(y.out))),
                home.map { ($0, string(.year_home_share, $0)) },
                y.nightsAway > 0 ? (n(y.nightsAway), plural(.year_nights_away, y.nightsAway, n(y.nightsAway))) : nil,
            ].compactMap { $0 }
            // Four of them go two by two where they would not hold side by side.
            ViewThatFits(in: .horizontal) {
                grid(tiles, tiles.count).frame(minWidth: tiles.count == 4 ? 520 : 0)
                grid(tiles, 2)
            }
            .padding(.horizontal, 14)
            .padding(.vertical, 6)
        }

        private func grid(_ tiles: [(String, String)], _ across: Int) -> some View {
            VStack(spacing: 8) {
                ForEach(Array(tiles.chunked(max(across, 1)).enumerated()), id: \.offset) { _, row in
                    HStack(spacing: 8) {
                        ForEach(row.indices, id: \.self) { i in Stat(figure: row[i].0, words: row[i].1) }
                    }
                    .fixedSize(horizontal: false, vertical: true)
                }
            }
        }
    }

    /// A figure set large, and the words that go with it, which begin with it.
    private struct Stat: View {
        let figure: String
        let words: String
        @Environment(\.tints) private var t

        var body: some View {
            VStack(alignment: .leading, spacing: 0) {
                Text(figure).style(Type.number).lineLimit(1)
                Text(words.dropping(prefix: figure).trimmed).style(Type.small).foregroundStyle(t.soft).lineLimit(2)
            }
            .padding(.horizontal, 12)
            .padding(.vertical, 10)
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
            .background(t.fill, in: .button)
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(words)
        }
    }

    /// The days of the week and the hours of the day, as far as one goes and as often as one sets off.
    private struct Habits: View {
        let model: AppModel
        let story: YearStory
        @Environment(\.tints) private var t

        var body: some View {
            let y = story.year
            let locale = Locale.current
            VStack(alignment: .leading, spacing: 0) {
                Heading(string(.year_habits)).padding(.top, 16)
                // The trip made the most: how often, between which places, and how.
                if let u = y.usual {
                    let told = [plural(.times, u.times, u.times), story.usual.map { "\($0.first) ↔ \($0.second)" }, by(u.travel)].compactMap { $0 }.joined(separator: " · ")
                    ListRow(string(.year_usual), under: { Under(told, lines: 2) }, lead: { IconDisc(Icons.Swap, ground: t.fill, ink: t.tint) })
                }
                if y.trips >= HABITS {
                    let day = bestWeekday(y)
                    let names = DayOfWeek.allCases.map { narrowDay($0, locale).uppercased(with: locale) }
                    Bars(values: y.weekdays, best: day, names: names, every: 1)
                        .padding(.horizontal, 18)
                        .padding(.vertical, 6)
                    if let day {
                        let named = DayOfWeek.of(day + 1).name(locale)
                        Text(string(.year_weekday, locale.languageTag == "fr" ? named : named.capitalizedFirst, model.graph.format.distance(y.weekdays[day]).description))
                            .style(Type.body)
                            .padding(.horizontal, 18)
                    }
                    let hour = peakHour(y)
                    Bars(values: y.departures.map { Double($0) }, best: hour, names: stride(from: 0, to: 24, by: 6).map { hourWord($0, locale) }, every: 6)
                        .padding(.horizontal, 18)
                        .padding(.top, 16)
                        .padding(.bottom, 6)
                    if let hour { Text(string(.year_hour, hourWord(hour, locale))).style(Type.body).foregroundStyle(t.text).padding(.horizontal, 18) }
                }
            }
        }
    }

    /**
     * Bars side by side, the one that stands out in the accent. A name under each bar, or, `every` bars, one that starts under
     * the first of them: the hours of a day are told every six.
     */
    private struct Bars: View {
        let values: [Double]
        let best: Int?
        let names: [String]
        let every: Int
        @Environment(\.tints) private var t

        var body: some View {
            let top = values.max().flatMap { $0 > 0 ? $0 : nil } ?? 1.0
            VStack(spacing: 0) {
                Canvas { context, size in
                    let slot = size.width / CGFloat(values.count)
                    let bar = min(slot - (values.count > 12 ? 2 : 5), 26)
                    context.fill(Path(CGRect(x: 0, y: size.height - 0.5, width: size.width, height: 1)), with: .color(t.line))
                    for (i, v) in values.enumerated() where v > 0 {
                        let tall = max(size.height * CGFloat(v / top), 3)
                        let r = min(4, bar / 2)
                        let x = CGFloat(i) * slot + (slot - bar) / 2
                        context.fill(UnevenRoundedRectangle(topLeadingRadius: r, topTrailingRadius: r).path(in: CGRect(x: x, y: size.height - tall, width: bar, height: tall)), with: .color(i == best ? t.mark : t.absent))
                    }
                }
                .frame(height: 64)
                HStack(spacing: 0) {
                    ForEach(names.indices, id: \.self) { i in
                        Text(names[i]).style(Type.small).foregroundStyle(t.soft).lineLimit(1)
                            .frame(maxWidth: .infinity, alignment: every == 1 ? .center : .leading)
                    }
                }
                .padding(.top, 4)
            }
            .frame(maxWidth: .infinity)
            .accessibilityHidden(true)
        }
    }

    private struct FeatRow: View {
        let model: AppModel
        let icon: Icon
        let name: String
        let feat: Feat
        let `where`: String?
        @Environment(\.tints) private var t

        var body: some View {
            let far = model.graph.format.distance(feat.meters).description
            ListRow(
                name, action: { model.openTimeline(feat.day) },
                under: { Under([`where`, far, dayOf(feat.day, Locale.current)].compactMap { $0 }.joined(separator: " · ")) },
                lead: { IconDisc(icon, ground: t.fill, ink: t.tint) }, trailing: { IconView(Icons.Forward, 16, t.soft) }
            )
        }
    }
}

/**
 * The twelve months side by side, as tall as one went far. Those still being read grow as they come. A touch names a
 * month; another one on the same month opens it.
 */
struct MonthChart: View {
    let months: [Double]
    let read: Double?
    let say: (Double) -> String
    let onOpen: (Int) -> Void
    @State private var picked: Int?
    @Environment(\.tints) private var t

    var body: some View {
        let locale = Locale.current
        let top = max(months.max() ?? 0, 1.0)
        let best = top > 1 && read == nil ? months.firstIndex(of: top) : nil
        let told = picked ?? best
        let name = { (m: Int) in monthWord(m + 1, locale).capitalizedFirst }
        VStack(spacing: 0) {
            HStack(spacing: 0) {
                Text(told.map { "\(name($0)) · \(say(months[$0]))" } ?? "").style(Type.figures)
                Spacer(minLength: 0)
                if let picked, months[picked] > 0 { IconView(Icons.Forward, 14, t.tint) }
            }
            .frame(height: 24)
            GeometryReader { box in
                Canvas { context, size in
                    let slot = size.width / 12
                    let bar = min(slot - 5, 26)
                    context.fill(Path(CGRect(x: 0, y: size.height - 0.5, width: size.width, height: 1)), with: .color(t.line))
                    for (m, meters) in months.enumerated() {
                        // Square roots, as in the calendar: one journey does not flatten the other months.
                        let tall = size.height * CGFloat(sqrt(meters / top))
                        if meters <= 0 { continue }
                        let x = CGFloat(m) * slot + (slot - bar) / 2
                        let high = max(tall, 4)
                        context.fill(UnevenRoundedRectangle(topLeadingRadius: 5, topTrailingRadius: 5).path(in: CGRect(x: x, y: size.height - high, width: bar, height: high)), with: .color(m == told ? t.mark : t.absent))
                    }
                }
                .contentShape(Rectangle())
                .onTapGesture { at in
                    let m = Int(at.x / box.size.width * 12).clamped(0, 11)
                    if m == picked && months[m] > 0 { onOpen(m + 1) } else { picked = m }
                }
            }
            .frame(height: 78)
            .padding(.top, 6)
            HStack(spacing: 0) {
                ForEach(1...12, id: \.self) { m in
                    Text(monthWord(m, locale, narrow: true).uppercased(with: locale)).style(Type.small).foregroundStyle(t.soft).frame(maxWidth: .infinity)
                }
            }
            .padding(.top, 4)
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(months.indices.filter { months[$0] > 0 }.map { "\(name($0)) \(say(months[$0]))" }.joined(separator: ", "))
    }
}

/// At the turn of the year, on the home card: the year is ready to be told.
struct YearRow: View {
    let model: AppModel
    let onHide: () -> Void
    @Environment(\.tints) private var t

    var body: some View {
        let year = yearToTell()
        ListRow(
            string(.year_title, year), action: { model.openYear(year) }, under: { Under(string(.year_about)) }, lead: { IconDisc(Icons.Play) },
            trailing: { DiscButton(Icons.Close, string(.year_hide), ground: .clear, ink: t.soft, size: 28, action: onHide) }
        )
    }
}
