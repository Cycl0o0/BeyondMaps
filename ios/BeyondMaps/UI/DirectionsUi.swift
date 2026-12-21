import SwiftUI

func modeName(_ mode: TravelMode) -> String {
    switch mode {
    case .Drive: string(.mode_drive)
    case .Transit: string(.mode_transit)
    case .Walk: string(.mode_walk)
    case .Cycle: string(.mode_cycle)
    }
}

struct DirectionsHead: View {
    let model: AppModel
    let p: DirectionsPanel
    @Environment(\.tints) private var t

    var body: some View {
        VStack(spacing: 0) {
            TitleHead(string(.directions), nil, onClose: { model.back() }) {
                if p.route != nil { DiscButton(Icons.Share, string(.share), ink: t.soft) { model.shareRoute(p) } }
            }
            Modes(model: model, p: p)
        }
    }
}

/// The four ways to go, each with how long it takes.
private struct Modes: View {
    let model: AppModel
    let p: DirectionsPanel
    @Environment(\.tints) private var t

    private static let figure = TextStyle(size: Type.small.size, line: Type.small.line, weight: Type.label.weight, optical: Type.small.optical, tabular: true)

    var body: some View {
        HStack(spacing: 4) {
            ForEach(TravelMode.allCases, id: \.self) { mode in
                let on = mode == p.mode
                let name = modeName(mode)
                let time: String = switch p.routes[mode] {
                case .Ready(let list)?: list.first.map { Format.duration($0.durationS) } ?? "–"
                case .Failed?: "–"
                case .Busy?: "…"
                case nil: ""
                }
                VStack(spacing: 2) {
                    IconView(Icons.of(mode), 23, on ? t.onAction : t.text)
                    Text(time.isEmpty ? " " : time).style(Self.figure).foregroundStyle(on ? t.onAction : t.soft).lineLimit(1)
                }
                .padding(.vertical, 8)
                .frame(maxWidth: .infinity)
                .background(on ? t.action : .clear, in: .button)
                .tap(shape: .button) { model.setMode(p, mode) }
                .accessibilityElement(children: .ignore)
                .accessibilityLabel("\(name) \(time)")
                .accessibilityAddTraits(on ? .isSelected : [])
            }
        }
        .padding(4)
        .background(t.fill, in: .group)
        .padding(.horizontal, 14)
        .padding(.bottom, 10)
    }
}

struct DirectionsBody: View {
    let model: AppModel
    let p: DirectionsPanel
    let avoid: Set<Avoid>
    let car: Emissions.Car
    let padding: EdgeInsets
    @Environment(\.tints) private var t

    var body: some View {
        // One present for the whole panel: every arrival is told from the same minute.
        TimelineView(.periodic(from: .now, by: 10)) { _ in
            let now = Instant.now()
            LazyColumn(padding) {
                Stops(model: model, p: p)
                Options(model: model, p: p, avoid: avoid)
                switch p.routes[p.mode] {
                case nil:
                    EmptyView()
                case .Busy?:
                    WaitingRows(count: 3).padding(.top, 10)
                case .Failed(let failure)?:
                    let none = failure == .NotFound
                    let text = failure == .Forbidden && p.stops.contains { $0?.position == nil } ? string(.allow_location_route)
                        : none ? string(p.mode == .Transit ? .no_transit : .no_route) : model.graph.words.failure(failure)
                    Notice(text, icon: none ? Icons.Info : Icons.Offline, action: string(.retry)) { model.compute(p) }
                        .padding(.top, 12)
                case .Ready(let routes)?:
                    let (grams, least) = gramsOf(routes, car)
                    if p.mode == .Drive { Greener(model: model, p: p, car: car, now: now) }
                    ForEach(Array(routes.enumerated()), id: \.offset) { i, route in
                        if i > 0 { Rule() }
                        if route.mode == .Transit { TripRow(model: model, p: p, route: route, index: i, grams: grams[i], least: least == i, now: now) } else {
                            RouteRow(model: model, p: p, route: route, index: i, grams: grams[i], least: least == i, now: now)
                        }
                    }
                    ArrivalSky(model: model, p: p, now: now)
                    if p.mode == .Drive { Awareness(model: model, p: p, car: car, now: now) }
                    if let to = p.stops.last??.name { TopoAsk(model: model, questions: [string(.ask_q_compare, to), string(.ask_q_leave, to)]).padding(.top, 8) }
                    if routers(routes).count > 1 { Opinions(model: model, route: p.route ?? routes[0], ways: routes) }
                    if let hills = p.profile, let profile = hills.second, hills.first == p.route {
                        let f = model.graph.format
                        let told = string(.climb, f.elevation(profile.climb).description, f.elevation(profile.descent).description)
                        VStack(alignment: .leading, spacing: 0) {
                            HStack(spacing: 0) {
                                Text(string(.hills)).style(Type.heading)
                                Spacer(minLength: 8)
                                Text(told).style(Type.figures).foregroundStyle(t.soft)
                            }
                            HillChart(profile: profile, format: f, described: told).padding(.top, 6)
                        }
                        .padding(.horizontal, 18)
                        .padding(.top, 16)
                    }
                    Credit(routers: routers(routes), asked: p.asked[p.mode], now: now)
                    EmissionsCredit(model: model, p: p)
                }
            }
        }
    }
}

/// Who computed what is shown, as the services ask to be named.
private struct Credit: View {
    let routers: [Router]
    let asked: Int?
    let now: Instant
    @Environment(\.tints) private var t

    var body: some View {
        var also: [String] = []
        if routers.contains(.Mapbox) { also.append("© Mapbox © OpenStreetMap") } else if routers.contains(.Valhalla) { also.append("© OpenStreetMap") }
        if routers.contains(.Transitous) { also.append("transitous.org/sources") }
        let text = string(.routes_by, routers.map(\.label).joined(separator: ", ")) + also.map { " · \($0)" }.joined() + (asked.map { " · \(age($0, now))" } ?? "")
        return Text(text).style(Type.small).foregroundStyle(t.soft).padding(.horizontal, 18).padding(.vertical, 14)
    }
}

/// The services that answered, in the order of their stripes, then the others.
private func routers(_ ways: [Route]) -> [Router] { Router.allCases.filter { r in ways.contains { $0.said.contains { $0.router == r } } } }

private struct Stops: View {
    let model: AppModel
    let p: DirectionsPanel
    @Environment(\.tints) private var t

    var body: some View {
        HStack(spacing: 0) {
            VStack(spacing: 0) {
                ForEach(Array(p.stops.enumerated()), id: \.offset) { i, stop in
                    if i > 0 { Rule(start: 46, end: 0) }
                    let last = i == p.stops.count - 1
                    let end = i == 0 || last
                    HStack(spacing: 14) {
                        ZStack {
                            if last { IconView(Icons.Pin, 18, t.tint) } else { Circle().fill(end ? t.mark : t.soft).frame(width: end ? 12 : 9, height: end ? 12 : 9) }
                        }
                        .frame(width: 16, height: 16)
                        Text(stop.map { $0.name ?? $0.position?.decimal() ?? string(.my_position) } ?? string(.choose_place))
                            .style(Type.row)
                            .foregroundStyle(stop == nil ? t.soft : t.text)
                            .lineLimit(1)
                            .truncationMode(.tail)
                            .frame(maxWidth: .infinity, alignment: .leading)
                        if p.stops.count > 2 { DiscButton(Icons.Close, string(.remove), ground: .clear, ink: t.soft, size: 28) { model.removeStop(p, i) } }
                    }
                    .padding(.leading, 16)
                    .padding(.trailing, 4)
                    .frame(minHeight: 48)
                    .contentShape(Rectangle())
                    .tap(shape: Rectangle()) { model.openSearch(.Stop(p, i)) }
                }
                if p.mode != .Transit && p.stops.count < 8 {
                    Rule(start: 46, end: 0)
                    HStack(spacing: 14) {
                        IconView(Icons.Plus, 16, t.tint)
                        Text(string(.add_stop)).style(Type.row).foregroundStyle(t.tint)
                    }
                    .padding(.leading, 16)
                    .frame(maxWidth: .infinity, minHeight: 46, alignment: .leading)
                    .contentShape(Rectangle())
                    .tap(shape: Rectangle()) { model.addStop(p) }
                }
            }
            if p.stops.count == 2 { DiscButton(Icons.Swap, string(.swap), ground: t.card, ink: t.tint) { model.swap(p) }.padding(.trailing, 4) }
        }
        .background(t.fill)
        .clipShape(.group)
        .padding(.horizontal, 14)
    }
}

private struct Options: View {
    let model: AppModel
    let p: DirectionsPanel
    let avoid: Set<Avoid>
    @State private var picking: Bool?

    var body: some View {
        let f = model.graph.format
        let locale = model.graph.locale
        let words: String = switch p.timing {
        case .Now: string(.leave_now)
        case .DepartAt(let at): string(.leave_at, moment(at, f, locale))
        case .ArriveBy(let at): string(.arrive_by, moment(at, f, locale))
        }
        ScrollView(.horizontal) {
            HStack(spacing: 8) {
                Menu {
                    Button(string(.leave_now)) { model.setTiming(p, .Now) }
                    Button(string(.leave_later)) { picking = false }
                    Button(string(.arrive_before)) { picking = true }
                } label: {
                    Choice(words, on: p.timing != .Now, icon: Icons.Clock)
                }
                if p.mode != .Transit {
                    Menu {
                        ForEach(Avoid.allCases.filter { p.mode == .Drive || $0 == .Ferries }, id: \.self) { a in
                            SwiftUI.Toggle(string(avoidName(a)), isOn: Binding(get: { avoid.contains(a) }, set: { on in model.setAvoid(p, on ? avoid.union([a]) : avoid.subtracting([a])) }))
                        }
                    } label: {
                        Choice(avoid.isEmpty ? string(.avoid) : string(.avoiding, avoid.count), on: !avoid.isEmpty, icon: Icons.Filter)
                    }
                    .menuActionDismissBehavior(.disabled)
                }
            }
            .padding(.horizontal, 14)
            .padding(.vertical, 10)
        }
        .scrollIndicators(.hidden)
        .sheet(isPresented: Binding(get: { picking != nil }, set: { if !$0 { picking = nil } })) {
            MomentPicker(arrive: picking ?? false, onDismiss: { picking = nil }) { at in
                let arrive = picking ?? false
                picking = nil
                model.setTiming(p, arrive ? .ArriveBy(at) : .DepartAt(at))
            }
        }
    }
}

func avoidName(_ a: Avoid) -> Texts {
    switch a {
    case .Tolls: .avoid_tolls
    case .Motorways: .avoid_motorways
    case .Ferries: .avoid_ferries
    }
}

/// `18:30`, with the day when it is not today.
private func moment(_ at: Instant, _ f: Format, _ locale: Locale) -> String {
    let zoned = at.atZone(.systemDefault())
    return zoned.toLocalDate() == LocalDate.now() ? f.time(at) : "\(zoned.dayOfWeek.name(locale, short: true)) \(f.time(at))"
}

/// A day of the coming week and an hour of it, in five minutes.
private struct MomentPicker: View {
    let arrive: Bool
    let onDismiss: () -> Void
    let onPick: (Instant) -> Void
    @State private var time = MomentPicker.start()
    @State private var day = 0
    @Environment(\.tints) private var t

    private static func start() -> Date {
        let soon = Date().addingTimeInterval(15 * 60)
        let parts = Calendar.current.dateComponents([.hour, .minute], from: soon)
        return Calendar.current.date(bySettingHour: parts.hour ?? 0, minute: (parts.minute ?? 0) / 5 * 5, second: 0, of: soon) ?? soon
    }

    var body: some View {
        let today = ZonedDateTime.now()
        let locale = Locale(identifier: language() == "fr" ? "fr_FR" : "en_GB")
        VStack(alignment: .leading, spacing: 0) {
            Text(string(arrive ? .arrive_before : .leave_later)).style(Type.heading).padding(.horizontal, 24).padding(.top, 24)
            ScrollView(.horizontal) {
                HStack(spacing: 6) {
                    ForEach(0..<7, id: \.self) { d in
                        let date = today.plusDays(d)
                        Choice(d == 0 ? string(.today) : d == 1 ? string(.tomorrow) : "\(date.dayOfWeek.name(locale, short: true)) \(date.dayOfMonth)", on: day == d) { day = d }
                    }
                }
                .padding(.horizontal, 24)
            }
            .scrollIndicators(.hidden)
            .padding(.top, 16)
            DatePicker("", selection: $time, displayedComponents: .hourAndMinute)
                .datePickerStyle(.wheel)
                .labelsHidden()
                .environment(\.locale, locale)
                .frame(maxWidth: .infinity)
            HStack(spacing: 8) {
                Spacer()
                WordButton(string(.cancel), ground: .clear, action: onDismiss)
                WordButton(string(.done), ground: .clear) {
                    let parts = Calendar.current.dateComponents([.hour, .minute], from: time)
                    onPick(today.toLocalDate().plusDays(day).atTime(parts.hour ?? 0, parts.minute ?? 0, .systemDefault()).instant)
                }
            }
            .padding(.horizontal, 16)
            .padding(.bottom, 12)
        }
        .presentationDetents([.height(440)])
        .presentationBackground(t.card)
        .presentationCornerRadius(Corners.card)
    }
}

/// Go, on the signal of the theme: what starts a trip.
struct GoButton: View {
    let text: String
    let action: () -> Void
    @Environment(\.tints) private var t

    init(_ text: String, action: @escaping () -> Void) {
        self.text = text
        self.action = action
    }

    var body: some View {
        Text(text).style(Type.heading).foregroundStyle(t.onGo).lineLimit(1).fixedSize()
            .padding(.horizontal, 20)
            .frame(minHeight: 52)
            .background(t.go, in: Capsule())
            .tap(shape: Capsule(), action)
    }
}

private struct RouteRow: View {
    let model: AppModel
    let p: DirectionsPanel
    let route: Route
    let index: Int
    let grams: Double?
    let least: Bool
    let now: Instant
    @Environment(\.tints) private var t

    var body: some View {
        let f = model.graph.format
        let on = p.chosen == index
        // Who gives this way, and who gives others: the stripes, once more than one service answered.
        let answered = Set(p.shown.flatMap { r in r.said.compactMap { $0.router.service } })
        let near = Set(route.said.compactMap { $0.router.service })
        let arrival: String = switch p.timing {
        case .ArriveBy(let at): string(.leave_before, f.time(at.minusSeconds(Int(route.durationS))))
        case .DepartAt(let at): string(.arrival_at, f.time(at.plusSeconds(Int(route.durationS))))
        case .Now: string(.arrival_at, f.time(now.plusSeconds(Int(route.durationS))))
        }
        HStack(spacing: 10) {
            VStack(alignment: .leading, spacing: 0) {
                HStack(spacing: 0) {
                    Text(Format.duration(route.durationS)).style(Type.number)
                    if answered.count > 1 { Stripes(near, differ: answered.subtracting(near)).padding(.leading, 10) }
                }
                Text(verbatim: "\(f.distance(route.distanceM)) · \(arrival)").style(Type.body).foregroundStyle(t.text).lineLimit(1)
                if route.quiet {
                    HStack(spacing: 5) {
                        IconView(Icons.Leaf, 14, t.open)
                        Text(string(.bike_quiet)).style(Type.small).foregroundStyle(t.open).lineLimit(1).truncationMode(.tail)
                    }
                    .padding(.top, 2)
                }
                if !route.summary.isEmpty { Text(string(.via, route.summary)).style(Type.small).foregroundStyle(t.soft).lineLimit(1).truncationMode(.tail) }
                Conditions(model: model, route: route)
                EmissionLine(model: model, grams: grams, least: least, top: 3)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            if on { GoButton(string(model.startsHere(p) ? .go : .preview)) { model.go(p) } }
        }
        .padding(.leading, 18)
        .padding(.trailing, 14)
        .padding(.vertical, 12)
        .background(on && p.shown.count > 1 ? t.fill.opacity(0.55) : .clear)
        .contentShape(Rectangle())
        .tap(shape: Rectangle()) { if on { model.openSteps(p) } else { model.choose(p, index) } }
    }
}

/// Traffic, tolls, ferries and incidents of a route, in words.
private struct Conditions: View {
    let model: AppModel
    let route: Route
    @Environment(\.tints) private var t

    var body: some View {
        let late = route.typicalS.map { route.durationS - $0 } ?? 0
        let jammed = route.congestion.filter { $0.value >= .Heavy }.reduce(0) { $0 + ($1.to - $1.from) }
        let traffic: (String, Color)? = if route.mode != .Drive || route.congestion.isEmpty { nil }
            else if late > 240 { (string(.traffic_slower, Format.minutes(late)), t.closed) }
            else if late < -240 { (string(.traffic_faster, Format.minutes(-late)), t.open) }
            else if jammed > route.geometry.count / 20 { (string(.traffic_some), t.late) }
            else { (string(.traffic_usual), t.open) }
        let toll = route.toll.map { String(format: "%.2f %@", locale: model.graph.locale, $0.amount, $0.currency == "EUR" ? "€" : $0.currency) }
        let more = [
            toll.map { string(.toll_of, $0) } ?? (route.hasToll ? string(.toll) : nil),
            route.hasFerry ? string(.ferry) : nil,
            route.incidents.isEmpty ? nil : plural(.incidents, route.incidents.count, route.incidents.count),
        ].compactMap { $0 }
        if traffic != nil || !more.isEmpty {
            let rest = Text((traffic != nil && !more.isEmpty ? " · " : "") + more.joined(separator: " · ")).foregroundColor(t.text)
            (traffic.map { Text($0.0).foregroundColor($0.1) + rest } ?? rest).style(Type.small.weighing(Type.label.weight))
        }
    }
}

private func sameTime(_ route: Route, _ seconds: Double) -> Bool { abs(seconds - route.durationS) <= max(180.0, route.durationS * 0.15) }

/// The way looked at, as each service times it: those that give it, with their time; those that give another, with the
/// time of their quickest, in the color of what differs.
private struct Opinions: View {
    let model: AppModel
    let route: Route
    let ways: [Route]
    @Environment(\.tints) private var t

    var body: some View {
        let f = model.graph.format
        VStack(alignment: .leading, spacing: 0) {
            Text(string(.others_say)).style(Type.heading)
            ForEach(routers(ways), id: \.self) { router in
                let own = route.said.first { $0.router == router }
                if let e = own ?? ways.compactMap({ w in w.said.first { $0.router == router } }).min(by: { $0.durationS < $1.durationS }) {
                    HStack(spacing: 10) {
                        // Valhalla and Transitous have no stripe of their own: an empty frame of the same size.
                        if let service = router.service { Stripes([service], described: false) } else { RoundedRectangle(cornerRadius: 3).strokeBorder(t.line, lineWidth: 1).frame(width: 22, height: 18) }
                        Text(router.label).style(Type.label).frame(width: 74, alignment: .leading)
                        Text(Format.duration(e.durationS)).style(Type.figures.weighing(Type.label.weight))
                            .foregroundStyle(own != nil && sameTime(route, e.durationS) ? t.text : t.late)
                            .frame(width: 84, alignment: .leading)
                        Text(f.distance(e.distanceM).description).style(Type.figures).foregroundStyle(own != nil ? t.soft : t.late).frame(maxWidth: .infinity, alignment: .leading)
                        if own == nil { Text(string(.other_way)).style(Type.small).foregroundStyle(t.late) }
                    }
                    .padding(.vertical, 5)
                }
            }
        }
        .padding(.horizontal, 18)
        .padding(.top, 14)
    }
}

// ----- Steps -----

struct StepsHead: View {
    let model: AppModel
    let p: StepsPanel

    var body: some View {
        let route = p.directions.route
        let last = p.directions.stops.last ?? nil
        TitleHead(route.map { Format.duration($0.durationS) } ?? string(.steps), route.map { "\(model.graph.format.distance($0.distanceM)) · \(last?.name ?? last?.position?.decimal() ?? string(.my_position))" }, onClose: { model.back() }) {
            if route != nil { GoButton(string(model.startsHere(p.directions) ? .go : .preview)) { model.go(p.directions) }.padding(.trailing, 2).padding(.top, 2) }
        }
    }
}

struct StepsBody: View {
    let model: AppModel
    let p: StepsPanel
    let padding: EdgeInsets
    @Environment(\.tints) private var t

    var body: some View {
        if let route = p.directions.route, route.mode == .Transit {
            TripDetail(model: model, route: route, padding: padding)
        } else if let route = p.directions.route {
            let f = model.graph.format
            LazyColumn(padding) {
                ForEach(Array(route.steps.enumerated()), id: \.offset) { i, step in
                    if i > 0 { Rule(start: 72) }
                    HStack(spacing: 16) {
                        ManeuverGlyph(maneuver: step.maneuver, color: t.tint).frame(width: 38, height: 38)
                        VStack(alignment: .leading, spacing: 0) {
                            Text(step.instruction).style(Type.row)
                            if step.distanceM > 0 { Text(f.distance(step.distanceM).description).style(Type.figures).foregroundStyle(t.soft) }
                        }
                        .frame(maxWidth: .infinity, alignment: .leading)
                    }
                    .padding(.horizontal, 18)
                    .padding(.vertical, 9)
                    .frame(minHeight: 60)
                    .contentShape(Rectangle())
                    .tap(shape: Rectangle()) { model.showStep(step.at) }
                }
                if !route.notices.isEmpty { Notice(route.notices.joined(separator: "\n")).padding(.top, 10) }
                Spacer().frame(height: 8)
            }
        }
    }
}
