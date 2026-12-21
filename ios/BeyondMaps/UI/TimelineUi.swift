import SwiftUI
import UIKit

// ----- Words of the history -----

extension Travel {
    var label: Texts {
        switch self {
        case .Walk: .mode_walk
        case .Run: .travel_run
        case .Cycle: .mode_cycle
        case .Drive: .mode_drive
        case .Transit: .mode_transit
        case .Plane: .travel_plane
        case .Unknown: .travel_unknown
        }
    }

    var icon: Icon {
        switch self {
        case .Walk: Icons.Walk
        case .Run: Icons.Run
        case .Cycle: Icons.Bike
        case .Drive: Icons.Car
        case .Transit: Icons.Tram
        case .Plane: Icons.Airport
        case .Unknown: Icons.Question
        }
    }
}

/// `Aujourd’hui`, `Hier`, `Mardi 15 décembre`; the year when it is another one.
func dayName(_ date: LocalDate) -> String {
    let locale = Locale.current
    let today = LocalDate.now()
    switch today.toEpochDay() - date.toEpochDay() {
    case 0: return string(.today)
    case 1: return string(.yesterday)
    default:
        let year = date.year == today.year ? "" : " yyyy"
        let order = locale.languageTag == "fr" ? "d MMMM" : "MMMM d"
        let long = DateTimeFormatter.ofPattern("EEEE \(order)\(year)", locale).format(date)
        // A short weekday rather than two lines.
        return (long.count <= 18 ? long : DateTimeFormatter.ofPattern("EEE \(order)\(year)", locale).format(date)).capitalizedFirst
    }
}

/// `3 janvier`, `January 3`; in French the first of a month is written `1er`.
func dayOf(_ date: LocalDate, _ locale: Locale) -> String {
    DateTimeFormatter.ofPattern(locale.languageTag != "fr" ? "MMMM d" : date.dayOfMonth == 1 ? "d'er' MMMM" : "d MMMM", locale).format(date)
}

@MainActor
private func summary(_ model: AppModel, _ t: Totals) -> String {
    [
        t.allMeters > 0 ? model.graph.format.distance(t.allMeters).description : nil,
        t.places > 0 ? plural(.places, t.places, t.places) : nil,
        t.allSeconds > 0 ? string(.on_the_way, Format.duration(t.allSeconds)) : nil,
    ].compactMap { $0 }.joined(separator: " · ")
}

private extension Visit {
    func title() -> String { name ?? `where` ?? string(.unnamed_place) }

    func icon() -> Icon { kind.isAddress || kind == .Place ? Icons.Pin : Icons.of(kind) }
}

// ----- A day -----

struct TimelineHead: View {
    let model: AppModel
    let p: TimelinePanel
    @Environment(\.tints) private var t

    var body: some View {
        let story = p.story
        let moment = p.moment
        let under: String = if let story {
            if let moment {
                [model.graph.format.time(Instant.ofEpochMilli(moment)), what(story, moment)].compactMap { $0 }.joined(separator: " · ")
            } else if story.empty {
                string(.nothing_recorded)
            } else {
                summary(model, story.totals)
            }
        } else {
            " "
        }
        VStack(alignment: .leading, spacing: 0) {
            HStack(spacing: 0) {
                Text(dayName(p.date)).style(Type.title).lineLimit(1).truncationMode(.tail).frame(maxWidth: .infinity, alignment: .leading)
                DiscButton(Icons.Calendar, string(.calendar), ink: t.soft) { model.openCalendar(p) }
                DayMenu(model: model, p: p)
                DiscButton(Icons.Close, string(.close), ink: t.soft) { model.back() }
            }
            .padding(.leading, 18)
            .padding(.trailing, 8)
            // While a finger reads the bar, the line tells the time and the place.
            Text(under).style(moment != nil ? Type.body.weighing(Type.label.weight) : Type.body).foregroundStyle(moment != nil ? t.text : t.soft).lineLimit(1).truncationMode(.tail)
                .padding(.horizontal, 18)
                .padding(.bottom, 4)
            HStack(spacing: 0) {
                DiscButton(Icons.Back, string(.day_before), ground: .clear, ink: t.tint) { model.showDay(p, p.date.minusDays(1)) }
                DayBar(date: p.date, story: story, moment: moment) { p.moment = $0 }.frame(maxWidth: .infinity)
                let last = !p.date.isBefore(LocalDate.now())
                if last { Spacer().frame(width: 48, height: 48) } else { DiscButton(Icons.Forward, string(.day_after), ground: .clear, ink: t.tint) { model.showDay(p, p.date.plusDays(1)) } }
            }
            .padding(.horizontal, 6)
            .padding(.bottom, 6)
        }
    }

    private func what(_ story: DayStory, _ moment: Int) -> String? {
        switch story.episodes.first(where: { moment >= $0.stretch.from && moment <= $0.stretch.to }) {
        case let v as Visit: v.title()
        case let trip as Trip: string(trip.stretch.travel.label)
        default: nil
        }
    }
}

private struct DayMenu: View {
    let model: AppModel
    let p: TimelinePanel
    @State private var sure = false
    @State private var moving = false
    @State private var file: URL?
    @Environment(\.tints) private var t

    var body: some View {
        let empty = p.story?.empty != false
        Menu {
            if p.date != LocalDate.now() {
                Button { model.showDay(p, LocalDate.now()) } label: { Label { Text(string(.today)) } icon: { menuIcon(Icons.Clock) } }
            }
            Button { model.exportDays(p.date, p.date) { file = $0; moving = true } } label: { Label { Text(string(.export_day)) } icon: { menuIcon(Icons.Export) } }
                .disabled(empty)
            Button { model.openHistorySettings() } label: { Label { Text(string(.history_settings)) } icon: { menuIcon(Icons.Gear) } }
            Button(role: .destructive) { sure = true } label: { Label { Text(string(.erase_day)) } icon: { menuIcon(Icons.Trash) } }
                .disabled(empty)
        } label: {
            IconView(Icons.More, 18, t.soft).frame(width: 36, height: 36).background(t.fill, in: Circle()).frame(width: 48, height: 48).contentShape(Circle())
        }
        .accessibilityLabel(string(.more))
        .fileMover(isPresented: $moving, file: file, onCompletion: { result in if let file { model.placed(file, result) } }, onCancellation: { if let file { model.placed(file, nil) } })
        .sure(string(.erase_day_sure, dayName(p.date)), $sure) { model.eraseDay(p) }
    }
}

func menuIcon(_ icon: Icon) -> Image {
    let side: CGFloat = 19
    let picture = UIGraphicsImageRenderer(size: CGSize(width: side, height: side)).image { context in
        context.cgContext.addPath(icon.path.applying(CGAffineTransform(scaleX: side / 256, y: side / 256)).cgPath)
        context.cgContext.fillPath()
    }
    return Image(uiImage: picture.withRenderingMode(.alwaysTemplate))
}

extension View {
    /// Asks before something that cannot be undone. `yes`: the word for doing it.
    func sure(_ question: String, _ shown: Binding<Bool>, yes: String = string(.erase), onYes: @escaping () -> Void) -> some View {
        alert(Text(verbatim: ""), isPresented: shown) {
            Button(yes, role: .destructive, action: onYes)
            Button(string(.cancel), role: .cancel) {}
        } message: {
            Text(question)
        }
    }
}

/// A day drawn to the scale of its hours: places as blocks, rides as blocks of the other color, walks as dots. A finger on
/// it reads the time, and shows on the map where one was.
struct DayBar: View {
    let date: LocalDate
    let story: DayStory?
    let moment: Int?
    let onMoment: (Int?) -> Void
    @Environment(\.tints) private var t

    var body: some View {
        let zone = TimeZone.systemDefault()
        let start = date.atStartOfDay(zone).toInstant().toEpochMilli()
        let length = date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli() - start
        let episodes = story?.episodes ?? []
        let described = "\(episodes.filter { $0 is Visit }.count) / \(episodes.filter { $0 is Trip }.count)"
        VStack(spacing: 0) {
            Canvas { g, size in
                let tall: CGFloat = 16
                let top = (size.height - tall) / 2
                func x(_ time: Int) -> CGFloat { CGFloat((Double(time - start) / Double(length)).clamped(0, 1)) * size.width }
                func line(_ a: CGPoint, _ b: CGPoint) -> Path {
                    var path = Path()
                    path.move(to: a)
                    path.addLine(to: b)
                    return path
                }
                g.fill(Path(roundedRect: CGRect(x: 0, y: top, width: size.width, height: tall), cornerRadius: 4), with: .color(t.fill))
                for h in [6, 12, 18] {
                    g.stroke(line(CGPoint(x: size.width * CGFloat(h) / 24, y: top), CGPoint(x: size.width * CGFloat(h) / 24, y: top + tall)), with: .color(t.line), lineWidth: 1)
                }
                for e in episodes {
                    let a = x(e.stretch.from)
                    let b = x(e.stretch.to)
                    let travel = (e as? Trip)?.stretch.travel
                    if travel == .Walk || travel == .Run {
                        var dot = a + 1.5
                        repeat {
                            g.fill(Path(ellipseIn: CGRect(x: dot - 1.5, y: size.height / 2 - 1.5, width: 3, height: 3)), with: .color(t.other))
                            dot += 5
                        } while dot < b - 1
                    } else if travel == .Unknown {
                        g.stroke(line(CGPoint(x: a + 2, y: size.height / 2), CGPoint(x: b - 1, y: size.height / 2)), with: .color(t.soft), style: StrokeStyle(lineWidth: 1.5, dash: [3, 3]))
                    } else {
                        g.fill(Path(roundedRect: CGRect(x: a + 0.5, y: top, width: max(b - a - 1, 2), height: tall), cornerRadius: 4), with: .color(travel == nil ? t.mark : t.other))
                    }
                }
                if let moment {
                    g.stroke(line(CGPoint(x: x(moment), y: 0), CGPoint(x: x(moment), y: size.height)), with: .color(t.card), style: StrokeStyle(lineWidth: 6, lineCap: .round))
                    g.stroke(line(CGPoint(x: x(moment), y: 1), CGPoint(x: x(moment), y: size.height - 1)), with: .color(t.text), style: StrokeStyle(lineWidth: 2.5, lineCap: .round))
                }
            }
            .frame(height: 34)
            .overlay {
                GeometryReader { box in
                    Color.clear.contentShape(Rectangle()).gesture(DragGesture(minimumDistance: 0).onChanged { drag in
                        onMoment(start + Int(Double(length) * Double(drag.location.x / box.size.width).clamped(0, 1)))
                    }.onEnded { _ in
                        onMoment(nil)
                    })
                }
            }
            // Each hour under its tick; the first and the last stay within the bar.
            HourMarks {
                ForEach(Array(stride(from: 0, through: 24, by: 6)), id: \.self) { h in
                    Text(verbatim: "\(h)").style(Type.small.sized(Type.small.size * 0.85).lined(Type.small.size)).foregroundStyle(t.soft)
                }
            }
            .accessibilityHidden(true)
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(described)
    }
}

private struct HourMarks: Layout {
    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        CGSize(width: proposal.width ?? 0, height: subviews.map { $0.sizeThatFits(.unspecified).height }.max() ?? 0)
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        for (i, hour) in subviews.enumerated() {
            let width = hour.sizeThatFits(.unspecified).width
            let x = (bounds.width * CGFloat(i) / 4 - width / 2).clamped(0, max(bounds.width - width, 0))
            hour.place(at: CGPoint(x: bounds.minX + x, y: bounds.minY), proposal: .unspecified)
        }
    }
}

struct TimelineBody: View {
    let model: AppModel
    let p: TimelinePanel
    let settings: Settings
    let always: Bool
    let padding: EdgeInsets
    let onEnable: () -> Void

    var body: some View {
        let story = p.story
        LazyColumn(padding) {
            if !settings.history {
                HistoryOffer(onEnable: onEnable, full: story?.empty != false)
            } else if !always {
                Notice(string(.history_always), icon: Icons.Warning, action: string(.allow), onAction: onEnable).padding(.top, 4).padding(.bottom, 6)
            }
            if let story {
                let last = story.episodes.count - 1
                let rows = story.episodes.enumerated().map { (key: "\($0.element.stretch.from)\($0.element is Visit)", at: $0.offset, e: $0.element) }
                ForEach(rows, id: \.key) { row in
                    if let v = row.e as? Visit {
                        VisitRow(model: model, v: v, first: row.at == 0, last: row.at == last) { model.openVisit(p, v) }
                    } else if let trip = row.e as? Trip {
                        TripLine(model: model, trip: trip) { model.openTrip(p, trip) }
                    }
                }
                if !story.empty { TopoAsk(model: model, questions: [string(.ask_q_day, dayOf(p.date, model.graph.locale))]).padding(.top, 6) }
                if story.empty && settings.history { Notice(string(p.date == LocalDate.now() ? .history_starts : .nothing_recorded_day), icon: Icons.Past).padding(.top, 4) }
            } else {
                WaitingRows(count: 4)
            }
        }
    }
}

/// What the history is, before it is turned on.
private struct HistoryOffer: View {
    let onEnable: () -> Void
    let full: Bool
    @Environment(\.tints) private var t

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            if full {
                Text(string(.history_offer)).style(Type.body)
                Text(string(.history_offer_private)).style(Type.small.lined(Type.body.line)).foregroundStyle(t.soft).padding(.top, 8)
            } else {
                Text(string(.history_paused)).style(Type.body)
            }
            WordButton(string(.history_enable), icon: Icons.Past, ground: t.action, ink: t.onAction, wide: true, action: onEnable).padding(.top, 14)
        }
        .padding(.horizontal, 18)
        .padding(.top, 6)
        .padding(.bottom, 12)
    }
}

private struct VisitRow: View {
    let model: AppModel
    let v: Visit
    let first: Bool
    let last: Bool
    let action: () -> Void
    @Environment(\.tints) private var t

    var body: some View {
        let f = model.graph.format
        HStack(spacing: 0) {
            Text(f.time(Instant.ofEpochMilli(v.stretch.from))).style(Type.figures).foregroundStyle(t.soft).frame(width: 52, alignment: .leading)
            ZStack {
                if let role = v.role {
                    RoleDisc(role: role, kind: v.kind, size: 34)
                } else {
                    IconDisc(v.icon(), size: 34, ground: v.told ? t.go : t.black, ink: v.told ? t.onGo : Paper)
                }
            }
            .frame(width: 34)
            .frame(minHeight: 58, maxHeight: .infinity)
            .background {
                // The thread of the day, from the first place to the last.
                Canvas { g, size in
                    let x = size.width / 2
                    if !first {
                        var up = Path()
                        up.move(to: CGPoint(x: x, y: 0))
                        up.addLine(to: CGPoint(x: x, y: size.height / 2))
                        g.stroke(up, with: .color(t.line), lineWidth: 2)
                    }
                    if !last {
                        var down = Path()
                        down.move(to: CGPoint(x: x, y: size.height / 2))
                        down.addLine(to: CGPoint(x: x, y: size.height))
                        g.stroke(down, with: .color(t.line), lineWidth: 2)
                    }
                }
            }
            VStack(alignment: .leading, spacing: 0) {
                Text(v.title()).style(Type.row).lineLimit(2).truncationMode(.tail)
                Under([Format.duration(v.stretch.durationS), v.where.flatMap { $0 != v.title() ? $0 : nil }].compactMap { $0 }.joined(separator: " · "))
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(.leading, 12)
            .padding(.vertical, 8)
        }
        .fixedSize(horizontal: false, vertical: true)
        .padding(.horizontal, 18)
        .contentShape(Rectangle())
        .tap(shape: Rectangle(), action)
    }
}

private struct TripLine: View {
    let model: AppModel
    let trip: Trip
    let action: () -> Void
    @Environment(\.tints) private var t

    var body: some View {
        let m = trip.stretch
        let ride = lineColor(trip.line?.color).map { Color($0) } ?? t.other
        HStack(spacing: 0) {
            Spacer().frame(width: 52)
            Canvas { g, size in
                var path = Path()
                path.move(to: CGPoint(x: size.width / 2, y: 4))
                path.addLine(to: CGPoint(x: size.width / 2, y: size.height - 4))
                switch m.travel {
                case .Walk, .Run: g.stroke(path, with: .color(ride), style: StrokeStyle(lineWidth: 4, lineCap: .round, dash: [0.1, 9]))
                case .Unknown: g.stroke(path, with: .color(t.soft), style: StrokeStyle(lineWidth: 2, lineCap: .butt, dash: [4, 5]))
                default: g.stroke(path, with: .color(ride), style: StrokeStyle(lineWidth: 6, lineCap: .round))
                }
            }
            .frame(width: 34)
            .frame(minHeight: 52, maxHeight: .infinity)
            IconView(m.travel.icon, 19, t.soft).padding(.leading, 12)
            if let line = trip.line { LineBadge(line.name, nil, lineColor(line.color), lineColor(line.ink), small: true).padding(.leading, 8) }
            Text([trip.line == nil ? string(m.travel.label) : nil, model.graph.format.distance(m.meters).description, Format.duration(m.durationS)].compactMap { $0 }.joined(separator: " · "))
                .style(Type.figures).foregroundStyle(t.soft)
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(.leading, 8)
                .padding(.vertical, 6)
            if m.travel != .Unknown { Text(model.graph.format.speed(m.speed).description).style(Type.small).foregroundStyle(t.soft) }
        }
        .fixedSize(horizontal: false, vertical: true)
        .padding(.horizontal, 18)
        .contentShape(Rectangle())
        .tap(shape: Rectangle(), action)
    }
}

// ----- A place one was at -----

@MainActor
private func span(_ model: AppModel, _ e: any Episode) -> String {
    let f = model.graph.format
    return "\(f.time(Instant.ofEpochMilli(e.stretch.from))) – \(f.time(Instant.ofEpochMilli(e.stretch.to))) · \(Format.duration(e.stretch.durationS))"
}

struct VisitHead: View {
    let model: AppModel
    let p: VisitPanel

    var body: some View { TitleHead(p.visit.title(), span(model, p.visit)) { model.back() } }
}

struct VisitBody: View {
    let model: AppModel
    let p: VisitPanel
    let padding: EdgeInsets
    @State private var naming = false
    @State private var name = ""
    @State private var sure = false
    @Environment(\.tints) private var t

    var body: some View {
        let v = p.visit
        LazyColumn(padding) {
            WeightedRow(spacing: 8) {
                ActionButton(Icons.Directions, string(.directions), primary: true, weight: 1.35) { model.directionsTo(Place(name: v.name ?? v.where ?? "", position: v.stretch.at, kind: v.kind, service: nil)) }
                ActionButton(Icons.Pin, string(.open_place)) { model.openVisited(v) }
                ActionButton(Icons.Edit, string(.rename)) {
                    name = v.name ?? ""
                    naming = true
                }
                ActionButton(Icons.Trash, string(.erase)) { sure = true }
            }
            .padding(.horizontal, 14)
            .padding(.vertical, 4)
            if v.role == nil {
                Heading(string(.where_was_it)) { if p.info?.waiting != false { Waiting(width: 27, height: 18) } }.padding(.top, 16)
                let places = (p.info?.around ?? []).filter { $0.trait == .Place || $0.trait == .Stop || $0.trait == .Building && $0.name != nil }.take(8)
                ForEach(places, id: \.self) { n in
                    let here = n.name == v.name
                    ListRow(
                        n.name ?? "", action: { model.wasAt(p, n.name ?? "", n.trait == .Stop ? .Bus : .Place) },
                        under: { Under([model.graph.format.distance(n.distance).description, n.kind.map { MapWords.of($0, language()) }].compactMap { $0 }.joined(separator: " · ")) },
                        lead: { IconDisc(n.trait == .Stop ? Icons.Bus : Icons.Pin, ground: here ? t.action : t.fill, ink: here ? t.onAction : t.tint) },
                        trailing: { if here { IconView(Icons.Check, 20, t.tint) } }
                    )
                }
                if places.isEmpty && p.info?.waiting == false { Notice(string(.no_place_near), icon: Icons.Pin).padding(.top, 2) }
            }
            if let a = p.address { AddressFacts(model: model, found: a, point: v.stretch.at) }
            CoordinateFacts(model: model, point: v.stretch.at, mine: false)
        }
        .nameDialog($naming, $name) { model.wasAt(p, $0, v.kind) }
        .sure(string(.erase_visit_sure), $sure) { model.erase(p.timeline, v) }
    }
}

private extension View {
    func nameDialog(_ shown: Binding<Bool>, _ name: Binding<String>, onName: @escaping (String) -> Void) -> some View {
        alert(string(.rename), isPresented: shown) {
            TextField("", text: name)
            Button(string(.done)) { onName(name.wrappedValue.trimmed) }.disabled(name.wrappedValue.isBlank)
            Button(string(.cancel), role: .cancel) {}
        }
    }
}

// ----- The way between two places -----

struct TripHead: View {
    let model: AppModel
    let p: TripPanel

    var body: some View { TitleHead(p.trip.line.map { string(.line_named, $0.name) } ?? string(p.trip.stretch.travel.label), span(model, p.trip)) { model.back() } }
}

struct TripBody: View {
    let model: AppModel
    let p: TripPanel
    let padding: EdgeInsets
    @State private var sure = false
    @Environment(\.tints) private var t

    var body: some View {
        let m = p.trip.stretch
        let f = model.graph.format
        LazyColumn(padding) {
            Cells(cells: figures(m, f))
            if m.line.count > 5 {
                Curve(
                    points: speeds(m), described: "\(string(.speed)) · \(f.speed(m.topSpeed))",
                    title: { f.speed($0).description }, across: { f.time(Instant.ofEpochMilli(m.from + Int($0 * 1000))) }, floor: 0, least: 2,
                    onPoint: { s in p.timeline.moment = s.map { m.from + Int($0 * 1000) } }
                )
                .padding(.horizontal, 18)
                .padding(.top, 18)
            }
            Heading(string(.how_was_it)).padding(.top, 16)
            Flow(spacing: 8, lines: 8) {
                ForEach([Travel.Walk, .Run, .Cycle, .Drive, .Transit, .Plane], id: \.self) { way in
                    Choice(string(way.label), on: m.travel == way, icon: way.icon) { model.wentBy(p, way, nil) }
                }
            }
            .padding(.horizontal, 18)
            if m.travel == .Transit || m.travel == .Drive {
                Heading(string(.which_line)).padding(.top, 16)
                switch p.lines {
                case nil:
                    WordButton(string(.find_line), icon: Icons.Tram) { model.findLine(p) }.padding(.horizontal, 18).padding(.vertical, 4)
                case .Busy?:
                    WaitingRows(count: 2)
                case .Failed(let failure)?:
                    Notice(string(Words.failureText(failure)), icon: Icons.Offline, action: string(.retry)) { model.findLine(p) }.padding(.top, 2)
                case .Ready(let legs)?:
                    if legs.isEmpty {
                        Notice(string(.no_line_found), icon: Icons.Tram).padding(.top, 2)
                    } else {
                        ForEach(legs, id: \.self) { leg in
                            ListRow(
                                "\(leg.from.name) → \(leg.to.name)", action: { model.wentBy(p, .Transit, LineSign(leg.line ?? "", leg.color, leg.textColor)) },
                                under: { Under("\(f.time(leg.departure)) – \(f.time(leg.arrival)) · \(leg.headsign ?? "")") },
                                lead: { LineBadge(leg.line, leg.kind, lineColor(leg.color), lineColor(leg.textColor)) },
                                trailing: { if leg.line == p.trip.line?.name { IconView(Icons.Check, 20, t.tint) } }
                            )
                        }
                    }
                }
            }
            WordButton(string(.erase_trip), icon: Icons.Trash, ink: t.closed) { sure = true }.padding(.horizontal, 18).padding(.vertical, 18)
        }
        .sure(string(.erase_trip_sure), $sure) { model.erase(p.timeline, p.trip) }
    }

    private func figures(_ m: Move, _ f: Format) -> [(String, AnyView)] {
        var cells: [(String, AnyView)] = [
            (string(.distance), AnyView(Text(f.distance(m.meters).description).style(Type.strong).lineLimit(1))),
            (string(.average), AnyView(Text(f.speed(m.speed).description).style(Type.strong).lineLimit(1))),
        ]
        if m.travel != .Unknown { cells.append((string(.top_speed), AnyView(Text(f.speed(m.topSpeed).description).style(Type.strong).lineLimit(1)))) }
        let heights = m.line.compactMap(\.altitudeM)
        if heights.count > 4, let low = heights.min(), let high = heights.max() {
            cells.append((string(.elevation), AnyView(Text(verbatim: "\(f.elevation(low).value)–\(f.elevation(high))").style(Type.strong).lineLimit(1))))
        }
        return cells
    }
}

/// Seconds from the start, and meters per second, thinned to what a screen can show.
private func speeds(_ m: Move) -> [Pair<Double, Double>] {
    let v = Journal.speeds(m.line)
    let all = v.indices.map { i in Pair(Double(m.line[i + 1].time - m.from) / 1000.0, v[i]) }
    let step = max(all.count / 160, 1)
    return all.chunked(step).map { c in Pair(c.sumOf(\.first) / Double(c.count), c.sumOf(\.second) / Double(c.count)) }
}

// ----- Months -----

struct CalendarHead: View {
    let model: AppModel
    let p: CalendarPanel
    @Environment(\.tints) private var t

    var body: some View {
        let locale = Locale.current
        let under = p.story.map { summary(model, $0.totals) }.flatMap { $0.isEmpty ? nil : $0 } ?? " "
        TitleHead(DateTimeFormatter.ofPattern("LLLL yyyy", locale).format(p.month).capitalizedFirst, under, onClose: { model.back() }) {
            DiscButton(Icons.Back, string(.month_before), ink: t.tint) { model.showMonth(p, p.month.minusMonths(1)) }
            if p.month < YearMonth.now() { DiscButton(Icons.Forward, string(.month_after), ink: t.tint) { model.showMonth(p, p.month.plusMonths(1)) } }
        }
    }
}

struct CalendarBody: View {
    let model: AppModel
    let p: CalendarPanel
    let padding: EdgeInsets
    @Environment(\.tints) private var t

    var body: some View {
        let story = p.story
        let f = model.graph.format
        LazyColumn(padding) {
            MonthGrid(model: model, p: p)
            if let story, !story.totals.meters.isEmpty {
                Heading(string(.ways)).padding(.top, 16)
                let most = story.totals.meters.values.max() ?? 1
                ForEach(story.totals.meters.sorted { $0.value > $1.value }.filter { $0.key != .Unknown }, id: \.key) { e in
                    Amount(e.key.icon, string(e.key.label), f.distance(e.value).description, Format.duration(story.totals.seconds[e.key] ?? 0), e.value / most)
                }
            }
            if let story, !story.haunts.isEmpty {
                Heading(string(.places_seen)).padding(.top, 16)
                ForEach(story.haunts.take(12), id: \.at) { h in HauntRow(model: model, h: h) { model.openHaunt(h) } }
            }
            if yearInSeason() {
                ListRow(string(.year_title, p.month.year), action: { model.openYear(p.month.year) }, lead: { IconDisc(Icons.Calendar, ground: t.fill, ink: t.tint) }, trailing: { IconView(Icons.Forward, 16, t.soft) })
                    .padding(.top, 10)
            }
        }
    }
}

private struct MonthGrid: View {
    let model: AppModel
    let p: CalendarPanel
    @Environment(\.tints) private var t

    var body: some View {
        let locale = Locale.current
        let first = firstDay(locale)
        let start = p.month.atDay(1)
        let lead = (start.dayOfWeek.value - first.value + 7) % 7
        let length = p.month.lengthOfMonth()
        let days = p.story?.days ?? [:]
        let most = max(days.values.max() ?? 1.0, 1.0)
        let today = LocalDate.now()
        VStack(spacing: 0) {
            HStack(spacing: 0) {
                ForEach(0..<7, id: \.self) { i in
                    Text(narrow(first.plus(i), locale).uppercased(with: locale)).style(Type.small).foregroundStyle(t.soft).multilineTextAlignment(.center).frame(maxWidth: .infinity)
                }
            }
            .padding(.bottom, 4)
            ForEach(0..<(lead + length + 6) / 7, id: \.self) { week in
                HStack(spacing: 0) {
                    ForEach(0..<7, id: \.self) { d in
                        let n = week * 7 + d - lead + 1
                        Color.clear
                            .aspectRatio(1, contentMode: .fit)
                            .frame(maxWidth: .infinity)
                            .overlay {
                                if n >= 1 && n <= length { cell(p.month.atDay(n), n, days, most, today) }
                            }
                    }
                }
            }
        }
        .padding(.horizontal, 12)
    }

    private func cell(_ date: LocalDate, _ n: Int, _ days: [LocalDate: Double], _ most: Double, _ today: LocalDate) -> some View {
        let meters = days[date]
        let chosen = date == p.timeline.date
        let name = dayName(date)
        let said = meters.map { model.graph.format.distance($0).description }
        return VStack(spacing: 0) {
            Text(verbatim: "\(n)").style(date == today ? Type.strong : Type.figures)
                .foregroundStyle(chosen ? t.onAction : date.isAfter(today) ? t.soft.opacity(0.5) : meters != nil ? t.text : t.soft)
            // How far one went that day. Square roots: one day trip does not flatten the other days.
            ZStack {
                if let meters { Capsule().fill(chosen ? t.onAction : t.mark).frame(width: 26 * CGFloat(sqrt(meters / most).clamped(0.16, 1)), height: 4) }
            }
            .frame(width: 26, height: 4)
            .padding(.top, 4)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(chosen ? t.action : Color.clear, in: .button)
        .modifier(Tappable(shape: .button, action: date.isAfter(today) ? nil : { model.pickDay(p, date) }))
        .accessibilityElement(children: .ignore)
        .accessibilityLabel([name, said].compactMap { $0 }.joined(separator: ", "))
        .padding(2)
    }

    private func firstDay(_ locale: Locale) -> DayOfWeek {
        let region = homeCountry()
        var calendar = Calendar(identifier: .gregorian)
        calendar.locale = Locale(identifier: region.isEmpty ? locale.languageTag : "\(locale.languageTag)_\(region)")
        return DayOfWeek.of(calendar.firstWeekday - 1)
    }

    private func narrow(_ day: DayOfWeek, _ locale: Locale) -> String {
        var calendar = Calendar(identifier: .gregorian)
        calendar.locale = locale
        return calendar.veryShortStandaloneWeekdaySymbols[day.value % 7]
    }
}

/// An amount as a bar, named and measured beside it.
struct Amount: View {
    let icon: Icon
    let name: String
    let amount: String
    let more: String
    let share: Double
    @Environment(\.tints) private var t

    init(_ icon: Icon, _ name: String, _ amount: String, _ more: String, _ share: Double) {
        self.icon = icon
        self.name = name
        self.amount = amount
        self.more = more
        self.share = share
    }

    var body: some View {
        HStack(spacing: 12) {
            IconView(icon, 22, t.tint)
            VStack(alignment: .leading, spacing: 0) {
                HStack(spacing: 0) {
                    Text(name).style(Type.body)
                    Spacer(minLength: 8)
                    Text("\(amount) · \(more)").style(Type.figures).foregroundStyle(t.soft)
                }
                GeometryReader { box in
                    Capsule().fill(t.mark).frame(width: box.size.width * CGFloat(share.clamped(0.015, 1)), height: 6)
                }
                .frame(height: 6)
                .padding(.top, 5)
            }
        }
        .padding(.horizontal, 18)
        .padding(.vertical, 7)
    }
}

struct HauntRow: View {
    let model: AppModel
    let h: Haunt
    let action: () -> Void
    @Environment(\.tints) private var t

    var body: some View {
        let v = Visit(Stay(0, 0, h.at), h.name, nil, h.kind, h.role)
        ListRow(
            h.name ?? h.at.decimal(), action: action, under: { Under("\(plural(.times, h.times, h.times)) · \(Format.duration(h.seconds))") },
            lead: { if let role = h.role { RoleDisc(role: role, kind: h.kind) } else { IconDisc(v.icon(), ground: t.fill, ink: t.tint) } }
        )
    }
}
