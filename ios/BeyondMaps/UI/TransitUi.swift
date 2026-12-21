import SwiftUI

/// Whole minutes from `now` to `time`, rounded down.
private func minutesTo(_ time: Instant, _ now: Instant) -> Int {
    let seconds = time.epochSecond - now.epochSecond
    return seconds >= 0 ? seconds / 60 : (seconds - 59) / 60
}

/// The color of a line, as its network gives it.
func lineColor(_ argb: Int?) -> RGB? { argb.map { RGB(truncatingIfNeeded: $0) & 0xFFFFFF } }

/// A line and where it goes, with the minutes to its next vehicles.
struct LineRow: View {
    let model: AppModel
    let l: LineBoard
    let now: Instant
    let action: () -> Void
    @Environment(\.tints) private var t

    var body: some View {
        let coming = l.next.filter { minutesTo($0.time, now) >= 0 || $0.cancelled }
        if let first = coming.first {
            HStack(spacing: 12) {
                LineBadge(l.line, l.kind, lineColor(l.color), lineColor(l.textColor)).frame(minWidth: 40, alignment: .leading)
                Text(l.headsign ?? l.line ?? "").strikethrough(first.cancelled).style(Type.row)
                    .foregroundStyle(first.cancelled ? t.soft : t.text)
                    .lineLimit(1)
                    .truncationMode(.tail)
                    .frame(maxWidth: .infinity, alignment: .leading)
                if !l.told.here.isEmpty { SaidIcon(Icons.WarningFill, 17, t.late, said: string(.alerts_mark)) }
                VStack(alignment: .trailing, spacing: 0) {
                    Minutes(model: model, d: first, now: now)
                    if coming.count > 1 {
                        let second = coming[1]
                        let m = max(minutesTo(second.time, now), 0)
                        Text(string(.then_at, m >= 60 ? model.graph.format.time(second.time) : "\(m) min")).strikethrough(second.cancelled).style(Type.small).foregroundStyle(t.soft).lineLimit(1)
                    }
                }
            }
            .padding(.horizontal, 18)
            .padding(.vertical, 6)
            .frame(minHeight: 54)
            .contentShape(Rectangle())
            .tap(shape: Rectangle(), action)
        }
    }
}

/// When the next vehicle leaves: minutes when it is near, the time when it is not; green when it is a real-time forecast.
private struct Minutes: View {
    let model: AppModel
    let d: Departure
    let now: Instant
    @Environment(\.tints) private var t

    var body: some View {
        let m = minutesTo(d.time, now)
        if d.cancelled {
            Text(string(.cancelled)).style(Type.label).foregroundStyle(t.closed)
        } else {
            HStack(spacing: 0) {
                if d.realtime { SaidIcon(Icons.Live, 15, (d.delay ?? 0) >= 3 ? t.late : t.open, said: string(.live)).padding(.trailing, 5) }
                Text(m >= 60 ? model.graph.format.time(d.time) : m <= 0 ? string(.now) : "\(m)").style((1...59).contains(m) ? Type.minutes : Type.strong)
                if (1...59).contains(m) { Text(" min").style(Type.small).foregroundStyle(t.soft) }
            }
        }
    }
}

struct StopHead: View {
    let model: AppModel
    let p: StopPanel
    @Environment(\.tints) private var t

    var body: some View {
        TimelineView(.periodic(from: .now, by: 10)) { _ in
            let under = [model.graph.location.distanceTo(p.position).map { model.graph.format.distance($0).description }, p.asked.map { age($0, .now()) }].compactMap { $0 }.joined(separator: " · ")
            TitleHead(p.name, under.isEmpty ? nil : under, onClose: { model.back() }) {
                DiscButton(Icons.Directions, string(.directions), ground: t.action, ink: t.onAction) {
                    model.directionsTo(Place(name: p.name, position: p.position, kind: p.kind, service: nil))
                }
            }
        }
    }
}

struct StopBody: View {
    let model: AppModel
    let p: StopPanel
    let padding: EdgeInsets
    @Environment(\.tints) private var t

    var body: some View {
        TimelineView(.periodic(from: .now, by: 10)) { _ in
            let now = Instant.now()
            LazyColumn(padding) {
                switch p.departures {
                case .Busy:
                    WaitingRows(count: 6)
                case .Failed(let failure):
                    Notice(model.graph.words.failure(failure), icon: Icons.Offline, action: string(.retry)) { model.retry(p) }.padding(.top, 8)
                case .Ready(let list):
                    let lines = model.lines(list)
                    if lines.isEmpty { Notice(string(.no_departures), icon: Icons.Clock).padding(.top, 8) }
                    ForEach(Array(lines.enumerated()), id: \.offset) { i, l in
                        if i > 0 { Rule(start: 70) }
                        LineBlock(model: model, l: l, now: now)
                    }
                    if !lines.isEmpty { TopoAsk(model: model, questions: [string(.ask_q_disrupted, p.name), string(.ask_q_home_from, p.name)]).padding(.top, 6) }
                    if !lines.isEmpty {
                        Text(string(list.contains { $0.realtime } ? .live_explained : .timetable_only) + " · transitous.org/sources")
                            .style(Type.small)
                            .foregroundStyle(t.soft)
                            .padding(.horizontal, 18)
                            .padding(.vertical, 14)
                    }
                }
            }
        }
    }
}

/// A line at a stop: its next vehicle, and the times of those after it.
private struct LineBlock: View {
    let model: AppModel
    let l: LineBoard
    let now: Instant
    @Environment(\.tints) private var t

    var body: some View {
        let coming = l.next.filter { minutesTo($0.time, now) >= 0 || $0.cancelled }
        if let first = coming.first {
            let delay = first.delay ?? 0
            let about = [first.stop.platform.map { string(.platform, $0) }, !first.cancelled && delay >= 1 ? plural(.late, delay, delay) : nil].compactMap { $0 }
            let later = Array(coming.dropFirst().prefix(5))
            VStack(alignment: .leading, spacing: 0) {
                HStack(spacing: 12) {
                    LineBadge(l.line, l.kind, lineColor(l.color), lineColor(l.textColor)).frame(minWidth: 40, alignment: .leading)
                    VStack(alignment: .leading, spacing: 0) {
                        Text(l.headsign ?? l.line ?? "").strikethrough(first.cancelled).style(Type.row).lineLimit(2).truncationMode(.tail)
                        if !about.isEmpty { Text(about.joined(separator: " · ")).style(Type.small).foregroundStyle(delay >= 1 ? t.late : t.soft) }
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                    Minutes(model: model, d: first, now: now)
                }
                if !later.isEmpty {
                    Flow(spacing: 14, lines: 0) {
                        ForEach(Array(later.enumerated()), id: \.offset) { _, d in
                            Text(model.graph.format.time(d.time)).strikethrough(d.cancelled).style(Type.figures).foregroundStyle(d.cancelled ? t.closed : t.soft)
                        }
                    }
                    .padding(.leading, 52)
                    .padding(.top, 4)
                }
                AlertLine(told: l.told.here) { model.openAlerts(l) }.padding(.leading, 44)
            }
            .padding(.horizontal, 18)
            .padding(.vertical, 10)
            .contentShape(Rectangle())
            .tap(shape: Rectangle()) { model.openRun(first) }
        }
    }
}

// ----- Trips -----

/// A trip in the list: its times, its lines, and its parts drawn to the scale of their minutes.
struct TripRow: View {
    let model: AppModel
    let p: DirectionsPanel
    let route: Route
    let index: Int
    var grams: Double? = nil
    var least = false
    let now: Instant
    @Environment(\.tints) private var t

    var body: some View {
        if let departure = route.departure, let arrival = route.arrival {
            let f = model.graph.format
            let ride = route.legs.first { !$0.isWalk }
            let cancelled = route.legs.contains { $0.cancelled }
            let parts = route.legs.filter { !$0.isWalk || $0.seconds >= 90 }
            VStack(alignment: .leading, spacing: 0) {
                HStack(spacing: 0) {
                    VStack(alignment: .leading, spacing: 0) {
                        Text(Format.duration(route.durationS)).strikethrough(cancelled).style(Type.number)
                        Text("\(f.time(departure)) – \(f.time(arrival))").style(Type.figures)
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                    if let ride, p.timing == .Now {
                        let m = minutesTo(ride.departure, now)
                        VStack(alignment: .trailing, spacing: 0) {
                            if cancelled {
                                Text(string(.cancelled)).style(Type.label).foregroundStyle(t.closed)
                            } else {
                                HStack(spacing: 0) {
                                    if ride.realtime { SaidIcon(Icons.Live, 15, (ride.delay ?? 0) >= 3 ? t.late : t.open, said: string(.live)).padding(.trailing, 5) }
                                    Text(m <= 0 ? string(.now) : m < 60 ? string(.in_minutes, m) : f.time(ride.departure)).style(Type.strong)
                                }
                            }
                            Text(ride.from.name).style(Type.small).foregroundStyle(t.soft).lineLimit(1).truncationMode(.tail).frame(maxWidth: 170, alignment: .trailing)
                        }
                    }
                }
                Flow(spacing: 6, lines: 6) {
                    ForEach(Array(parts.enumerated()), id: \.offset) { i, leg in
                        HStack(spacing: 6) {
                            if i > 0 { IconView(Icons.Forward, 11, t.soft) }
                            if leg.isWalk {
                                HStack(spacing: 0) {
                                    SaidIcon(Icons.Walk, 17, t.soft, said: string(.mode_walk))
                                    Text("\(Format.minutes(leg.seconds))").style(Type.small).foregroundStyle(t.soft)
                                }
                            } else {
                                LineBadge(leg.line, leg.kind, lineColor(leg.color), lineColor(leg.textColor), small: true)
                            }
                        }
                    }
                }
                .padding(.top, 8)
                TripBar(parts: tripParts(route, t.shades.other)).padding(.top, 10)
                EmissionLine(model: model, grams: grams, least: least, top: 8)
                AlertLine(told: once(route.legs.flatMap { $0.told.here })).padding(.top, 6)
            }
            .padding(.horizontal, 18)
            .padding(.vertical, 12)
            .background(p.chosen == index ? t.fill.opacity(0.55) : .clear)
            .contentShape(Rectangle())
            .tap(shape: Rectangle()) {
                if p.chosen != index { model.choose(p, index) }
                model.openSteps(p)
            }
        }
    }
}

/// Each message once, where it was first said.
private func once(_ told: [Told]) -> [Told] {
    var seen = Set<Alert>()
    return told.filter { seen.insert($0.alert).inserted }
}

/// Walks, waits and rides, each with its length. `plain`: the color of a line that has none.
private func tripParts(_ route: Route, _ plain: RGB) -> [TripPart] {
    var out: [TripPart] = []
    var last: Instant?
    for leg in route.legs {
        if let l = last {
            let wait = Double(leg.departure.epochSecond - l.epochSecond)
            if wait > 20 { out.append(TripPart(seconds: wait, color: nil)) }
        }
        out.append(TripPart(seconds: leg.seconds, color: leg.isWalk ? nil : lineColor(leg.color) ?? plain))
        last = leg.arrival
    }
    return out
}

struct TripDetail: View {
    let model: AppModel
    let route: Route
    let padding: EdgeInsets
    @Environment(\.tints) private var t

    var body: some View {
        LazyColumn(padding) {
            ForEach(Array(route.legs.enumerated()), id: \.offset) { _, leg in
                if leg.isWalk { WalkPart(model: model, leg: leg) } else { RidePart(model: model, leg: leg) }
            }
            if let last = route.legs.last {
                HStack(spacing: 0) {
                    Text(model.graph.format.time(last.arrival)).style(Type.figures.weighing(Type.strong.weight)).frame(width: 56, alignment: .leading)
                    IconView(Icons.Trophy, 22, t.tint).frame(width: 24)
                    Text(last.to.name).style(Type.strong).padding(.leading, 10)
                }
                .padding(.horizontal, 18)
                .padding(.vertical, 10)
                .frame(maxWidth: .infinity, alignment: .leading)
            }
            Text("Transitous · transitous.org/sources").style(Type.small).foregroundStyle(t.soft).padding(.horizontal, 18).padding(.vertical, 12)
        }
    }
}

private struct WalkPart: View {
    let model: AppModel
    let leg: Leg
    @Environment(\.tints) private var t

    var body: some View {
        HStack(alignment: .top, spacing: 0) {
            Text(model.graph.format.time(leg.departure)).style(Type.figures).frame(width: 56, alignment: .leading).padding(.vertical, 14)
            Canvas { g, size in
                var line = Path()
                line.move(to: CGPoint(x: size.width / 2, y: 4))
                line.addLine(to: CGPoint(x: size.width / 2, y: size.height - 2))
                g.stroke(line, with: .color(t.soft), style: StrokeStyle(lineWidth: 4, lineCap: .round, dash: [0.1, 9]))
            }
            .frame(width: 24)
            .frame(maxHeight: .infinity)
            HStack(spacing: 8) {
                IconView(Icons.Walk, 20, t.soft)
                Text(string(.walk_part, Format.duration(leg.seconds), model.graph.format.distance(leg.distanceM ?? 0).description)).style(Type.body).foregroundStyle(t.soft)
            }
            .padding(.leading, 10)
            .padding(.vertical, 14)
            .frame(maxWidth: .infinity, alignment: .leading)
        }
        .fixedSize(horizontal: false, vertical: true)
        .padding(.horizontal, 18)
        .contentShape(Rectangle())
        .tap(shape: Rectangle()) { model.showLine(leg.geometry) }
    }
}

private struct RidePart: View {
    let model: AppModel
    let leg: Leg
    @State private var open = false
    @Environment(\.tints) private var t

    var body: some View {
        let f = model.graph.format
        let color = lineColor(leg.color).map { Color($0) } ?? t.other
        let delay = leg.delay ?? 0
        HStack(alignment: .top, spacing: 0) {
            VStack(alignment: .leading, spacing: 0) {
                Text(f.time(leg.departure)).strikethrough(leg.cancelled).style(Type.figures.weighing(Type.strong.weight))
                if let scheduled = leg.scheduledDeparture, delay != 0 { Text(f.time(scheduled)).strikethrough().style(Type.small).foregroundStyle(t.soft) }
                Spacer(minLength: 0)
                Text(f.time(leg.arrival)).style(Type.figures)
            }
            .padding(.vertical, 9)
            .frame(width: 56, alignment: .leading)
            .frame(maxHeight: .infinity, alignment: .top)
            Canvas { g, size in
                let x = size.width / 2
                var line = Path()
                line.move(to: CGPoint(x: x, y: 19))
                line.addLine(to: CGPoint(x: x, y: size.height - 19))
                g.stroke(line, with: .color(color), style: StrokeStyle(lineWidth: 8, lineCap: .round))
                for y in [19, size.height - 19] {
                    g.fill(Path(ellipseIn: CGRect(x: x - 8, y: y - 8, width: 16, height: 16)), with: .color(color))
                    g.fill(Path(ellipseIn: CGRect(x: x - 4, y: y - 4, width: 8, height: 8)), with: .color(Paper))
                }
            }
            .frame(width: 24)
            .frame(maxHeight: .infinity)
            VStack(alignment: .leading, spacing: 0) {
                Text(leg.from.name).style(Type.strong)
                if let platform = leg.from.platform { Text(string(.platform, platform)).style(Type.small).foregroundStyle(t.soft) }
                HStack(spacing: 8) {
                    LineBadge(leg.line, leg.kind, lineColor(leg.color), lineColor(leg.textColor), small: true)
                    Text(leg.headsign ?? "").style(Type.body).lineLimit(2).truncationMode(.tail)
                }
                .padding(.vertical, 7)
                if leg.cancelled {
                    Text(string(.cancelled)).style(Type.label).foregroundStyle(t.closed)
                } else if leg.realtime {
                    HStack(spacing: 0) {
                        IconView(Icons.Live, 14, delay >= 3 ? t.late : t.open).padding(.trailing, 5)
                        Text(delay >= 1 ? plural(.late, delay, delay) : string(.on_time)).style(Type.small).foregroundStyle(delay >= 3 ? t.late : t.open)
                    }
                }
                if !leg.told.here.isEmpty {
                    AlertLine(told: leg.told.here) { model.openAlerts(leg) }.offset(x: -8)
                } else if !leg.told.isEmpty {
                    Text(plural(.alerts_few, leg.told.count, leg.told.count)).style(Type.small).foregroundStyle(t.tint)
                        .padding(.horizontal, 8)
                        .padding(.vertical, 12)
                        .tap(shape: .badge) { model.openAlerts(leg) }
                        .offset(x: -8)
                }
                HStack(spacing: 0) {
                    Text("\(plural(.stops, leg.stops.count + 1, leg.stops.count + 1)) · \(Format.duration(leg.seconds))").style(Type.small).foregroundStyle(t.soft)
                    if !leg.stops.isEmpty { IconView(open ? Icons.Up : Icons.Down, 13, t.soft).padding(.leading, 6) }
                }
                .padding(.vertical, 4)
                if open {
                    ForEach(Array(leg.stops.enumerated()), id: \.offset) { _, s in
                        HStack(spacing: 10) {
                            Text(s.time.map { f.time($0) } ?? "").style(Type.figures).foregroundStyle(t.soft)
                            Text(s.name).style(Type.small)
                        }
                        .padding(.vertical, 3)
                    }
                }
                Text(leg.to.name).style(Type.strong).padding(.top, 6)
            }
            .padding(.leading, 10)
            .padding(.vertical, 7)
            .frame(maxWidth: .infinity, alignment: .leading)
            .contentShape(Rectangle())
            .tap(shape: .badge) { if leg.stops.isEmpty { model.showLine(leg.geometry) } else { open.toggle() } }
        }
        .fixedSize(horizontal: false, vertical: true)
        .padding(.horizontal, 18)
        .onChange(of: leg) { open = false }
    }
}

// ----- One vehicle's run -----

struct RunHead: View {
    let model: AppModel
    let p: RunPanel
    @Environment(\.tints) private var t

    var body: some View {
        let d = p.departure
        HStack(spacing: 12) {
            LineBadge(d.line, d.kind, lineColor(d.color), lineColor(d.textColor))
            Text(d.headsign ?? d.line ?? "").style(Type.title).lineLimit(2).truncationMode(.tail).frame(maxWidth: .infinity, alignment: .leading)
            DiscButton(Icons.Close, string(.close), ink: t.soft) { model.back() }
        }
        .padding(.leading, 18)
        .padding(.trailing, 8)
        .padding(.bottom, 8)
    }
}

struct RunBody: View {
    let model: AppModel
    let p: RunPanel
    let padding: EdgeInsets
    @Environment(\.tints) private var t

    var body: some View {
        TimelineView(.periodic(from: .now, by: 10)) { _ in
            let now = Instant.now()
            LazyColumn(padding) {
                switch p.run {
                case .Busy:
                    WaitingRows(count: 6)
                case .Failed(let failure):
                    Notice(model.graph.words.failure(failure), icon: Icons.Offline).padding(.top, 8)
                case .Ready(let leg):
                    let stops = [leg.from] + leg.stops + [leg.to]
                    // A run that goes back and forth all day passes the same stop many times: the passing nearest its own time.
                    let here = stops.indices.filter { Geodesy.quick(stops[$0].position, p.departure.stop.position) < 200 }
                        .min { a, b in gap(stops[a], p.departure) < gap(stops[b], p.departure) } ?? 0
                    let color = lineColor(leg.color).map { Color($0) } ?? t.other
                    if !leg.told.isEmpty {
                        if !leg.told.here.isEmpty {
                            AlertLine(told: leg.told.here) { model.openAlerts(leg) }.padding(.horizontal, 10)
                        } else {
                            Text(plural(.alerts_few, leg.told.count, leg.told.count)).style(Type.label).foregroundStyle(t.tint)
                                .padding(.horizontal, 8)
                                .padding(.vertical, 14)
                                .tap(shape: .badge) { model.openAlerts(leg) }
                                .padding(.horizontal, 10)
                        }
                    }
                    let left = Array(stops.dropFirst(here))
                    ForEach(Array(left.enumerated()), id: \.offset) { i, s in
                        let last = i == left.count - 1
                        let past = s.time.map { $0 < now } ?? false
                        HStack(spacing: 0) {
                            Text(s.time.map { model.graph.format.time($0) } ?? "").style(Type.figures).foregroundStyle(past ? t.soft : t.text).frame(width: 56, alignment: .leading).padding(.vertical, 12)
                            Canvas { g, size in
                                let x = size.width / 2
                                var line = Path()
                                line.move(to: CGPoint(x: x, y: i == 0 ? size.height / 2 : 0))
                                line.addLine(to: CGPoint(x: x, y: last ? size.height / 2 : size.height))
                                g.stroke(line, with: .color(color), lineWidth: 8)
                                let c = CGPoint(x: x, y: size.height / 2)
                                g.fill(Path(ellipseIn: CGRect(x: c.x - 7, y: c.y - 7, width: 14, height: 14)), with: .color(color))
                                g.fill(Path(ellipseIn: CGRect(x: c.x - 3.5, y: c.y - 3.5, width: 7, height: 7)), with: .color(Paper))
                            }
                            .frame(width: 24)
                            .frame(maxHeight: .infinity)
                            Text(s.name).style(i == 0 || last ? Type.strong : Type.body).foregroundStyle(past ? t.soft : t.text).padding(.leading, 10).frame(maxWidth: .infinity, alignment: .leading)
                        }
                        .fixedSize(horizontal: false, vertical: true)
                        .padding(.horizontal, 18)
                        .contentShape(Rectangle())
                        .tap(shape: Rectangle()) { model.showStep(s.position) }
                    }
                    Text((["Transitous"] + [p.asked.map { age($0, now) }].compactMap { $0 }).joined(separator: " · ")).style(Type.small).foregroundStyle(t.soft).padding(.horizontal, 18).padding(.vertical, 12)
                }
            }
        }
    }

    /// How far a passing is from the time of the departure looked at.
    private func gap(_ s: StopVisit, _ d: Departure) -> Int { s.time.map { abs($0.epochSecond - d.time.epochSecond) } ?? Int.max }
}
