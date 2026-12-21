import SwiftUI

// The weather is AccuWeather's. Its terms decide three things here: its logo, with a way to its site, is on every
// screen that shows one of its figures; its words and figures are written as they come; and nothing else is mixed in.

/// The two drawings of AccuWeather's logo: in a line and, where a line has no room, stacked. Its guidelines keep the
/// first for widths of 110 and more and the second for 40 and more, and whoever places one leaves around it half the
/// height of its sun, or a quarter of the width of its sun when stacked (licenses/accuweather.txt).
enum WeatherMark {
    case Line, Stacked

    var width: CGFloat {
        switch self {
        case .Line: 114
        case .Stacked: 40
        }
    }

    var day: String {
        switch self {
        case .Line: "aw_rgb_r"
        case .Stacked: "aw_stacked_rgb_r"
        }
    }

    var night: String {
        switch self {
        case .Line: "aw_white_r"
        case .Stacked: "aw_stacked_white_r"
        }
    }
}

/// AccuWeather's logo, which leads to its site: its own drawing, in color on a light ground and in white on a dark one.
/// `width` and `height`, or the least of them, are those of what is touched around it.
struct AccuWeatherMark: View {
    let shape: WeatherMark
    var width: CGFloat?
    var height: CGFloat?
    var minWidth: CGFloat?
    var minHeight: CGFloat?
    @Environment(\.tints) private var t

    var body: some View {
        Image(t.dark ? shape.night : shape.day)
            .resizable()
            .scaledToFit()
            .frame(width: shape.width)
            .frame(width: width, height: height)
            .frame(minWidth: minWidth, minHeight: minHeight)
            .contentShape(Rectangle())
            .tap(shape: .badge) { browse(Weather.SITE) }
            .accessibilityLabel(string(.weather_site))
    }
}

/// The logo at the end of a panel's title, before the button that closes it: in a line, unless the title would have no room left.
struct HeadMark: View {
    @Environment(\.dynamicTypeSize) private var chosen

    var body: some View {
        let scale = UIFontMetrics.default.scaledValue(for: 100, compatibleWith: UITraitCollection(preferredContentSizeCategory: UIContentSizeCategory(chosen))) / 100
        let window = UIApplication.shared.connectedScenes.compactMap { ($0 as? UIWindowScene)?.keyWindow }.first?.bounds.width ?? 400
        let narrow = window / scale < 360
        AccuWeatherMark(shape: narrow ? .Stacked : .Line, minHeight: 48)
            .padding(.horizontal, 9)
            .padding(.trailing, 2)
    }
}

/// The logo at the end of a row of its figures, which need the width: it is touched apart from the row.
struct RowMark: View {
    var body: some View { AccuWeatherMark(shape: .Stacked, minWidth: 48, minHeight: 48) }
}

private func zoneOf(_ place: WeatherPlace?) -> ZoneId { place?.zone.flatMap { TimeZone(identifier: $0) } ?? .systemDefault() }

/// A figure before its unit, with the decimals that mean something: `4,8 km`, `996 mb`, `29.41 inHg`.
private func figure(_ r: Reading, _ locale: Locale) -> String {
    let digits = r.unit == "inHg" ? 2 : r.value >= 100 || r.value == r.value.rounded(.toNearestOrEven) ? 0 : 1
    return "\(String(format: "%.\(digits)f", locale: locale, r.value))\u{00A0}\(r.unit)"
}

private func percent(_ value: Int) -> String { string(.weather_percent, value) }

/// How old an answer is: `à l’instant`, `il y a 2 min`.
func age(_ since: Int, _ now: Instant) -> String {
    let seconds = (now.toEpochMilli() - since) / 1000
    if seconds < 25 { return string(.just_now) }
    if seconds < 60 { return string(.seconds_ago, seconds) }
    return string(.ago, Format.duration(Double(seconds), french: language() == "fr"))
}

/// The chance of rain or snow, with the drop that says what the figure is.
private struct Chance: View {
    let value: Int?
    @Environment(\.tints) private var t

    var body: some View {
        HStack(spacing: 0) {
            if let value {
                IconView(Icons.Drop, 11, t.soft).padding(.trailing, 2)
                Text(percent(value)).style(Type.small).foregroundStyle(t.soft).lineLimit(1).fixedSize()
            }
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(value.map { string(.weather_chance, $0) } ?? "")
    }
}

// ----- On the map -----

/// The weather of what the map looks at, under its controls: the sky, the temperature, and whose they are. The upper
/// half opens the forecast, the lower one AccuWeather's site.
struct WeatherChip: View {
    let model: AppModel
    let sky: Load<Glance>

    var body: some View {
        let f = model.graph.format
        let told: String = switch sky {
        case .Busy: string(.weather_waiting)
        case .Failed(let failure): string(.weather_failed, model.graph.words.failure(failure))
        case .Ready(let g): string(.weather_told, g.place.label, g.now.temperature.degrees, g.now.text, string(.weather_observed, f.time(g.now.at, zoneOf(g.place))))
        }
        SkyChip(sky: sky, told: told) { model.openWeather() }
    }
}

/// The chip itself: what it shows, what is read out of it, and what its upper half does.
struct SkyChip: View {
    let sky: Load<Glance>
    let told: String
    let onOpen: () -> Void
    @Environment(\.tints) private var t

    /// A control of the map keeps its size: its figure does not grow with the text of the phone, and is read out in full.
    private static let figure = Font(Type.label.sized(15).lined(18).font(scale: 1))

    var body: some View {
        // As wide as the logo and the room around it ask: a little more than the controls above it.
        VStack(spacing: 0) {
            VStack(spacing: 0) {
                switch sky {
                case .Busy:
                    Waiting(width: 24, height: 24, round: true)
                    Spacer().frame(height: 5)
                    Waiting(width: 26, height: 11)
                case .Failed:
                    IconView(Icons.NoSky, 24, t.soft)
                    Text("—").font(Self.figure).foregroundStyle(t.soft)
                case .Ready(let g):
                    IconView(Icons.of(Sky.of(g.now.icon)), 24, t.tint)
                    Text(g.now.temperature.degrees).font(Self.figure).foregroundStyle(t.text).lineLimit(1).fixedSize()
                }
            }
            .padding(.top, 6)
            .frame(width: 56, height: 58)
            .contentShape(Rectangle())
            .tap(shape: Rectangle(), label: string(.weather_open), onOpen)
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(told)
            .accessibilityAddTraits(.isButton)
            Rectangle().fill(t.line).frame(width: 30, height: 1)
            // Higher than the middle: the round end of the chip would come too near the ends of its name.
            AccuWeatherMark(shape: .Stacked, width: 56, height: 50)
                .padding(.bottom, 12)
        }
        .frame(width: 56)
        .background(t.card)
        .clipShape(Capsule())
        .raised(10)
    }
}

// ----- The panel -----

struct WeatherHead: View {
    let model: AppModel
    let p: WeatherPanel

    var body: some View {
        TitleHead(string(.weather), p.place.value?.label, onClose: { model.back() }) { HeadMark() }
    }
}

struct WeatherBody: View {
    let model: AppModel
    let p: WeatherPanel
    let padding: EdgeInsets
    @Environment(\.tints) private var t

    var body: some View {
        if case .Failed(let failure) = p.place {
            Notice(string(.weather_failed, model.graph.words.failure(failure)), icon: Icons.NoSky, action: string(.retry)) { model.loadWeather(p) }
                .padding(.top, 6)
                .padding(.top, padding.top)
        } else {
            TimelineView(.periodic(from: .now, by: 10)) { _ in
                let zone = zoneOf(p.place.value)
                let now = Instant.now()
                let date = Date(timeIntervalSince1970: Double(now.toEpochMilli()) / 1000)
                // Elsewhere in the world, hours are those of the place: it is said once.
                let there = zone.secondsFromGMT(for: date) != TimeZone.systemDefault().secondsFromGMT(for: date)
                LazyColumn(padding) {
                    NowPart(model: model, load: p.now, zone: zone, there: there, now: now) { model.loadWeather(p) }
                    HoursPart(model: model, load: p.hours, zone: zone, now: now)
                    DaysPart(model: model, load: p.days, now: now)
                    if let link = p.now.value?.link ?? p.days.value?.link {
                        ListRow(string(.weather_more), action: { browse(link) }, lead: { IconDisc(Icons.Open, ground: t.fill, ink: t.tint) })
                            .padding(.top, 6)
                    }
                }
            }
        }
    }
}

private struct NowPart: View {
    let model: AppModel
    let load: Load<WeatherNow>
    let zone: ZoneId
    let there: Bool
    let now: Instant
    let onRetry: () -> Void
    @Environment(\.tints) private var t

    var body: some View {
        let f = model.graph.format
        switch load {
        case .Busy:
            VStack(alignment: .leading, spacing: 9) {
                Waiting(width: 92, height: 46)
                Waiting(width: 150, height: 18)
                Waiting(width: 190, height: 13)
            }
            .padding(.leading, 18)
            .padding(.top, 6)
            .accessibilityHidden(true)
        case .Failed(let failure):
            Notice(string(.weather_failed, model.graph.words.failure(failure)), icon: Icons.NoSky, action: string(.retry), onAction: onRetry)
                .padding(.top, 6)
        case .Ready(let observed):
            VStack(alignment: .leading, spacing: 0) {
                HStack(spacing: 0) {
                    VStack(alignment: .leading, spacing: 0) {
                        Text(observed.temperature.degrees).style(Type.huge)
                        Text(observed.text).style(Type.heading).lineLimit(2).truncationMode(.tail)
                        if let feels = observed.feels { Text(string(.weather_feels, feels.degrees)).style(Type.body).foregroundStyle(t.soft) }
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                    IconView(Icons.of(Sky.of(observed.icon)), 76, t.mark)
                }
                .padding(.leading, 18)
                .padding(.trailing, 22)
                // An observation, not this minute: its hour, and how long ago that was.
                Text(string(there ? .weather_observed_there : .weather_observed, f.time(observed.at, zone)) + " · " + age(observed.at.toEpochMilli(), now))
                    .style(Type.small)
                    .foregroundStyle(t.soft)
                    .padding(.horizontal, 18)
                    .padding(.top, 6)
                Cells(cells: cells(observed, model.graph.locale))
            }
        }
    }

    private func cells(_ now: WeatherNow, _ locale: Locale) -> [(String, AnyView)] {
        var cells: [(String, AnyView)] = []
        func cell(_ label: String, _ value: String) { cells.append((label, AnyView(Text(value).style(Type.strong).lineLimit(1)))) }
        if let w = now.wind { cell(string(.weather_wind), [w.speed.whole, w.from].compactMap { $0 }.joined(separator: " ")) }
        if let gust = now.gust { cell(string(.weather_gusts), gust.whole) }
        if let humidity = now.humidity { cell(string(.weather_humidity), percent(humidity)) }
        if let uv = now.uv { cell(string(.weather_uv), ["\(uv)", now.uvText].compactMap { $0 }.joined(separator: " · ")) }
        if let visibility = now.visibility { cell(string(.weather_visibility), figure(visibility, locale)) }
        if let cloud = now.cloud { cell(string(.weather_cloud), percent(cloud)) }
        if let pressure = now.pressure { cell(string(.weather_pressure), figure(pressure, locale)) }
        return cells
    }
}

private struct HoursPart: View {
    let model: AppModel
    let load: Load<[WeatherHour]>
    let zone: ZoneId
    let now: Instant
    @Environment(\.tints) private var t

    var body: some View {
        let f = model.graph.format
        Heading(string(.weather_hours)).padding(.top, 16)
        switch load {
        case .Busy:
            HStack(spacing: 20) {
                ForEach(0..<6, id: \.self) { _ in
                    VStack(spacing: 8) {
                        Waiting(width: 34, height: 12)
                        Waiting(width: 26, height: 26, round: true)
                        Waiting(width: 28, height: 14)
                    }
                }
            }
            .padding(.horizontal, 18)
            .accessibilityHidden(true)
        case .Failed(let failure):
            Notice(string(.weather_hours_failed, model.graph.words.failure(failure)), icon: Icons.NoSky)
        case .Ready(let hours):
            ScrollView(.horizontal) {
                LazyHStack(alignment: .top, spacing: 0) {
                    ForEach(Forecasts.ahead(hours, now), id: \.at) { h in
                        let hour = f.time(h.at, zone)
                        let told = [hour, h.text, h.temperature.degrees, h.chance.map { string(.weather_chance, $0) }].compactMap { $0 }.joined(separator: ", ")
                        VStack(spacing: 0) {
                            Text(hour).style(Type.small).foregroundStyle(t.soft).lineLimit(1).fixedSize()
                            IconView(Icons.of(Sky.of(h.icon)), 26, t.tint).padding(.top, 7).padding(.bottom, 5)
                            Text(h.temperature.degrees).style(Type.strong).lineLimit(1).fixedSize()
                            Chance(value: h.chance).padding(.top, 2)
                        }
                        .frame(width: 60)
                        .padding(.vertical, 4)
                        .accessibilityElement(children: .ignore)
                        .accessibilityLabel(told)
                    }
                }
                .padding(.horizontal, 9)
            }
            .scrollIndicators(.hidden)
        }
    }
}

private struct DaysPart: View {
    let model: AppModel
    let load: Load<Outlook>
    let now: Instant
    @Environment(\.tints) private var t

    var body: some View {
        Heading(string(.weather_days)).padding(.top, 14)
        switch load {
        case .Busy:
            WaitingRows(count: 3)
        case .Failed(let failure):
            Notice(string(.weather_days_failed, model.graph.words.failure(failure)), icon: Icons.NoSky)
        case .Ready(let outlook):
            let days = Forecasts.ahead(outlook.days, now)
            let current = Forecasts.day(days, now)
            // AccuWeather's own sentence about them, before the days themselves.
            if let headline = outlook.headline {
                Text(headline).style(Type.body).foregroundStyle(t.soft).padding(.horizontal, 18).padding(.bottom, 4)
            }
            let least = days.map(\.low.value).min() ?? 0
            let most = days.map(\.high.value).max() ?? 0
            ForEach(Array(days.enumerated()), id: \.element.date) { i, day in
                if i > 0 { Rule() }
                DayRow(day: day, half: day == current ? day.half(now) : day.day, name: dayName(day, current, now, model.graph.locale), least: least, most: most, strong: day == current)
            }
        }
    }
}

private func dayName(_ day: WeatherDay, _ current: WeatherDay?, _ now: Instant, _ locale: Locale) -> String {
    if day == current { return string(now >= day.from.plusSeconds(WeatherDay.HALF) ? .weather_tonight : .today) }
    if let current, day.date == current.date.plusDays(1) { return string(.tomorrow) }
    return day.date.dayOfWeek.name(locale).capitalizedFirst
}

private struct DayRow: View {
    let day: WeatherDay
    let half: HalfDay
    let name: String
    let least: Double
    let most: Double
    let strong: Bool
    @Environment(\.tints) private var t

    var body: some View {
        let told = [name, half.text, string(.weather_low_high, day.low.degrees, day.high.degrees), half.chance.map { string(.weather_chance, $0) }].compactMap { $0 }.joined(separator: ", ")
        VStack(alignment: .leading, spacing: 0) {
            HStack(spacing: 0) {
                Text(name).style(Type.row).lineLimit(1).truncationMode(.tail).frame(maxWidth: .infinity, alignment: .leading)
                IconView(Icons.of(Sky.of(half.icon)), 24, t.tint)
                Chance(value: half.chance).frame(width: 60)
                Text(day.low.degrees).style(Type.figures).foregroundStyle(t.soft).lineLimit(1).fixedSize().frame(width: 38, alignment: .trailing)
                DaySpan(low: day.low.value, high: day.high.value, least: least, most: most, strong: strong).padding(.horizontal, 8)
                Text(day.high.degrees).style(Type.figures).lineLimit(1).fixedSize().frame(width: 38, alignment: .leading)
            }
            Text(half.text).style(Type.small).foregroundStyle(t.soft).lineLimit(2).truncationMode(.tail).padding(.top, 1)
        }
        .padding(.horizontal, 18)
        .padding(.vertical, 9)
        .frame(maxWidth: .infinity, minHeight: 60, alignment: .leading)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(told)
    }
}

/// From the coldest to the warmest of a day, on the scale of all the days shown: today's in the accent.
private struct DaySpan: View {
    let low: Double
    let high: Double
    let least: Double
    let most: Double
    let strong: Bool
    @Environment(\.tints) private var t

    var body: some View {
        Canvas { g, size in
            let round = size.height / 2
            g.fill(Path(roundedRect: CGRect(origin: .zero, size: size), cornerRadius: round), with: .color(t.line))
            let scale = most - least > 0 ? most - least : 1
            let from = CGFloat(((low - least) / scale).clamped(0, 1)) * size.width
            let to = CGFloat(((high - least) / scale).clamped(0, 1)) * size.width
            // Never less than a dot.
            let width = max(to - from, size.height)
            g.fill(Path(roundedRect: CGRect(x: min(from, size.width - width), y: 0, width: width, height: size.height), cornerRadius: round), with: .color(strong ? t.mark : t.absent))
        }
        .frame(width: 54, height: 6)
    }
}

// ----- Beside other things -----

/// A place's weather in one row, with whose it is: in a conversation with Topo.
struct SkyRow: View {
    let model: AppModel
    let glance: Glance
    let onClick: () -> Void
    @Environment(\.tints) private var t

    var body: some View {
        let f = model.graph.format
        let observed = string(.weather_observed, f.time(glance.now.at, zoneOf(glance.place)))
        ListRow("\(glance.now.temperature.degrees) · \(glance.now.text)", action: onClick, under: {
            Under("\(glance.place.label) · \(observed.prefix(1).lowercased(with: model.graph.locale) + observed.dropFirst())", lines: 2)
        }, lead: { IconDisc(Icons.of(Sky.of(glance.now.icon)), ground: t.fill, ink: t.tint) }, trailing: { RowMark() })
    }
}

/// What is forecast where the way ends, for when it gets there.
struct ArrivalSky: View {
    let model: AppModel
    let p: DirectionsPanel
    let now: Instant
    @Environment(\.tints) private var t

    var body: some View {
        if let skies = p.skies, let route = p.route {
            let f = model.graph.format
            let at = p.arrival(route, now)
            if let expected = Forecasts.expected(skies.hours, skies.days, at) {
                let title: String = switch expected {
                case .AtHour(let hour): "\(hour.temperature.degrees) · \(expected.text)"
                case .OnDay(let day, _): "\(day.low.degrees) / \(day.high.degrees) · \(expected.text)"
                }
                let moment: String = switch expected {
                case .AtHour: string(.weather_arrival, f.time(at))
                case .OnDay(let day, _): string(.weather_arrival_day, day.date.dayOfWeek.name(model.graph.locale))
                }
                ListRow(title, action: { model.openWeather(skies.at) }, under: {
                    HStack(spacing: 0) {
                        Text(moment).style(Type.small).foregroundStyle(t.soft).lineLimit(1).truncationMode(.tail)
                        if expected.chance != nil { Text(" · ").style(Type.small).foregroundStyle(t.soft) }
                        Chance(value: expected.chance)
                    }
                }, lead: { IconDisc(Icons.of(Sky.of(expected.icon)), ground: t.fill, ink: t.tint) }, trailing: { RowMark() })
                .padding(.top, 4)
            }
        }
    }
}
