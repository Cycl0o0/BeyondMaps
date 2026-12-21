import SwiftUI

/// The one screen: the map, and over it the card, or the trip under way.
struct App: View {
    let model: AppModel
    var small = false
    @Environment(\.tints) private var tints
    @Environment(\.scenePhase) private var phase

    /// The heights of the trip's banner and card, for the map to keep the arrow between them.
    @State private var banner: CGFloat = 0
    @State private var tripCard: CGFloat = 0
    @State private var keyboard: CGFloat = 0
    @State private var listener = Listener()

    /// Asks for the position; once refused, only the system's settings can give it.
    private func allow() {
        if model.graph.location.asked {
            if let url = URL(string: UIApplication.openSettingsURLString) { UIApplication.shared.open(url) }
        } else {
            model.graph.location.ask()
        }
    }

    /// Listens, and what is said goes to the search; spoken to Topo, it is a question for Topo.
    private func speak() {
        if listener.on { return listener.finish() }
        Task { @MainActor in
            let hearing = await listener.listen { text in
                guard let text else { return }
                if let p = model.panel as? AskPanel { model.ask(p, text) } else { model.submit(text, (model.panel as? SearchPanel)?.purpose ?? .Find) }
            }
            switch hearing {
            case .On, .Refused: break
            case .Unavailable: model.message = string(.no_speech)
            // Refused before: only the system's settings can give it now.
            case .RefusedBefore: if let url = URL(string: UIApplication.openSettingsURLString) { _ = await UIApplication.shared.open(url) }
            }
        }
    }

    private func record() {
        if model.graph.location.granted() == .None { return allow() }
        if !model.graph.location.always { model.graph.location.askAlways() }
        model.setHistory(true)
    }

    var body: some View {
        let settings = model.settings.value
        GeometryReader { outer in
            let top = outer.safeAreaInsets.top
            let bottom = outer.safeAreaInsets.bottom
            GeometryReader { box in
                let wide = box.size.width >= 600
                let card = model.card
                // The map keeps its center in what the card leaves free, at rest.
                let cardHeight = wide ? 0 : min(card.at(card.target), card.at(.Half))
                let g = model.guidance.value
                ZStack(alignment: .topLeading) {
                    MapSurface(map: model.map, starts: model.graph.styles.starts, start: model.start())
                    if let g {
                        GuidanceLayer(model: model, g: g, voice: settings.voice, units: settings.units, wide: wide, top: top, bottom: bottom, small: small) {
                            banner = $0
                            tripCard = $1
                        }
                    } else {
                        // What moves the map and what looks around it have nothing to act on without one.
                        if model.graph.styles.starts { Controls(model: model, top: top, onAllow: allow) }
                        Credits(model: model, base: model.graph.styles.shown(settings.base), view: settings.view, wide: wide, card: cardHeight, bottom: bottom)
                        FloatingCard(card, wide: wide, available: box.size.height, top: top, bottom: bottom, handleLabel: string(.card_handle)) {
                            // The last line stops above the system's bar and the keyboard.
                            let padding = EdgeInsets(top: 0, leading: 0, bottom: max(bottom + 16, keyboard + 8), trailing: 0)
                            ZStack(alignment: .top) {
                                Panels(model: model, panel: model.panel, padding: padding, allow: allow, record: record, speak: speak)
                                    .id(ObjectIdentifier(model.panel))
                                    .transition(.asymmetric(
                                        insertion: .opacity.animation(.easeOut(duration: 0.2).delay(0.06)).combined(with: .offset(x: model.deeper ? 24 : -24)),
                                        removal: .opacity.animation(.easeOut(duration: 0.09))
                                    ))
                            }
                            .animation(.timingCurve(0.4, 0, 0.2, 1, duration: 0.26), value: ObjectIdentifier(model.panel))
                        }
                    }
                    Listening(listener: listener, wide: wide)
                    Message(model: model, wide: wide)
                }
                .onReceive(NotificationCenter.default.publisher(for: UIResponder.keyboardWillChangeFrameNotification)) { n in
                    guard let frame = n.userInfo?[UIResponder.keyboardFrameEndUserInfoKey] as? CGRect else { return }
                    keyboard = max(0, box.frame(in: .global).maxY - frame.minY)
                }
                .onReceive(NotificationCenter.default.publisher(for: UIResponder.keyboardWillHideNotification)) { _ in keyboard = 0 }
                .onChange(of: [wide ? 1 : 0, cardHeight, box.size.height, top, bottom, g == nil ? 0 : 1, banner, tripCard], initial: true) {
                    model.map.setInsets(
                        small ? Insets(top: box.size.height * 0.35)
                            // The arrow sits low on the screen: what matters is ahead.
                            : g != nil ? (wide ? Insets(left: 408, top: box.size.height * 0.45, bottom: bottom + 40) : Insets(top: banner + box.size.height * 0.22, bottom: tripCard + 24))
                            : wide ? Insets(left: 408, top: top, bottom: bottom)
                            : Insets(top: top + 8, bottom: cardHeight + 8)
                    )
                }
            }
            .ignoresSafeArea()
        }
        .background(tints.card)
        .onChange(of: phase, initial: true) {
            if phase == .active {
                model.graph.location.start("screen")
                let back = !model.onScreen
                model.onScreen = true
                if back { model.comeForward() }
                model.graph.location.refresh()
                // Started from here it always may: after an update, or a restart without the permission for all the time.
                if model.graph.followed && !model.graph.recorder.state.value.on { PositionService.follow(model.graph) }
            } else if phase == .background {
                model.graph.location.stop("screen")
                model.onScreen = false
                listener.stop()
            }
        }
        .task {
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: 5_000_000_000)
                model.tick()
            }
        }
        .onOpenURL { model.open($0) }
        .onChange(of: model.guidance.value == nil ? model.telling?.year.year : nil) { tell(model, model.guidance.value == nil ? model.telling : nil) }
    }
}

private struct Panels: View {
    let model: AppModel
    let panel: Panel
    let padding: EdgeInsets
    let allow: () -> Void
    let record: () -> Void
    let speak: () -> Void

    var body: some View {
        switch panel {
        case let p as HomePanel: PanelFrame(true) { HomeHead(model: model, onVoice: speak) } body: { HomeBody(model: model, home: p, padding: padding, onAllow: allow) }
        case let p as SearchPanel: PanelFrame(true) { SearchHead(model: model, p: p, onVoice: speak) } body: { SearchBody(model: model, p: p, saved: model.saved.value, recents: model.recents.value, padding: padding) }
        case let p as ResultsPanel: PanelFrame(true) { ResultsHead(model: model, p: p) } body: { ResultsBody(model: model, p: p, padding: padding) }
        case let p as PlacePanel:
            let s = model.settings.value
            PanelFrame(true) { PlaceHead(model: model, p: p) } body: {
                PlaceBody(model: model, p: p, saved: model.saved.value.first { Geodesy.quick($0.position, p.found.best.position) < 25 }, technical: s.technical, mode: s.mode, padding: padding)
            }
        case let p as HerePanel:
            PanelFrame(true) { HereHead(model: model, p: p) } body: {
                HereBody(model: model, p: p, fix: model.fix.value, parked: model.saved.value.contains { $0.role == .Parked && (model.graph.location.distanceTo($0.position) ?? 1e6) < 30 }, padding: padding)
            }
        case let p as SharePanel: PanelFrame(true) { ShareHead(model: model) } body: { ShareBody(model: model, p: p, s: model.settings.value, padding: padding) }
        case let p as PairPanel: PanelFrame(true) { PairHead(model: model, p: p) } body: { PairBody(model: model, p: p, padding: padding) }
        case let p as DirectionsPanel:
            let s = model.settings.value
            PanelFrame(true) { DirectionsHead(model: model, p: p) } body: { DirectionsBody(model: model, p: p, avoid: s.avoid, car: s.car, padding: padding) }
        case let p as StepsPanel: PanelFrame(true) { StepsHead(model: model, p: p) } body: { StepsBody(model: model, p: p, padding: padding) }
        case let p as EmissionsPanel: PanelFrame(true) { TitleHead(string(.co2_title), string(.co2_by)) { model.back() } } body: { EmissionsBody(model: model, e: p, settings: model.settings.value, padding: padding) }
        case let p as StopPanel: PanelFrame(true) { StopHead(model: model, p: p) } body: { StopBody(model: model, p: p, padding: padding) }
        case let p as RunPanel: PanelFrame(true) { RunHead(model: model, p: p) } body: { RunBody(model: model, p: p, padding: padding) }
        case let p as AlertsPanel: PanelFrame(true) { AlertsHead(model: model, p: p) } body: { AlertsBody(model: model, p: p, padding: padding) }
        case let p as RentalsPanel: PanelFrame(true) { RentalsHead(model: model, p: p) } body: { RentalsBody(model: model, p: p, padding: padding) }
        case let p as RentalPanel: PanelFrame(true) { RentalHead(model: model, p: p) } body: { RentalBody(model: model, p: p, padding: padding) }
        case let p as ReachPanel: PanelFrame(true) { ReachHead(model: model, p: p) } body: { ReachBody(model: model, p: p, padding: padding) }
        case let p as MeasurePanel: PanelFrame(true) { MeasureHead(model: model, p: p) } body: { MeasureBody(model: model, p: p, padding: padding) }
        case let p as AskPanel: PanelFrame(true) { AskHead(model: model, p: p) } body: { AskBody(model: model, p: p, padding: padding, onVoice: speak) }
        case let p as WeatherPanel: PanelFrame(true) { WeatherHead(model: model, p: p) } body: { WeatherBody(model: model, p: p, padding: padding) }
        case let p as SourcesPanel: PanelFrame(true) { TitleHead(string(.who_says_what), p.place.found.best.name) { model.back() } } body: { SourcesBody(model: model, p: p, padding: padding) }
        case let p as IncidentPanel: PanelFrame(true) { IncidentHead(model: model, i: p.incident) } body: { IncidentBody(model: model, i: p.incident, padding: padding) }
        case is SavedPanel: PanelFrame(true) { SavedHead(model: model) } body: { SavedBody(model: model, padding: padding) }
        case is MapPanel: PanelFrame(true) { TitleHead(string(.map), nil) { model.back() } } body: { MapBody(model: model, padding: padding) }
        case is SettingsPanel: PanelFrame(true) { TitleHead(string(.yours), nil) { model.back() } } body: { SettingsBody(model: model, padding: padding) }
        case let p as UsagePanel: PanelFrame(true) { TitleHead(string(.services), string(.this_month)) { model.back() } } body: { UsageBody(model: model, panel: p, padding: padding) }
        case let p as KeysPanel: PanelFrame(true) { TitleHead(string(.keys), nil) { model.back() } } body: { KeysBody(model: model, panel: p, padding: padding) }
        case let p as TimelinePanel: PanelFrame(true) { TimelineHead(model: model, p: p) } body: { TimelineBody(model: model, p: p, settings: model.settings.value, always: model.graph.location.always, padding: padding, onEnable: record) }
        case let p as CalendarPanel: PanelFrame(true) { CalendarHead(model: model, p: p) } body: { CalendarBody(model: model, p: p, padding: padding) }
        case let p as YearPanel: PanelFrame(true) { YearHead(model: model, p: p) } body: { YearBody(model: model, p: p, padding: padding) }
        case let p as VisitPanel: PanelFrame(true) { VisitHead(model: model, p: p) } body: { VisitBody(model: model, p: p, padding: padding) }
        case let p as TripPanel: PanelFrame(true) { TripHead(model: model, p: p) } body: { TripBody(model: model, p: p, padding: padding) }
        case let p as HistoryPanel: PanelFrame(true) { TitleHead(string(.history), nil) { model.back() } } body: { HistoryBody(model: model, p: p, s: model.settings.value, always: model.graph.location.always, padding: padding, onEnable: record) }
        case let p as OfflinePanel: PanelFrame(true) { TitleHead(string(.offline), nil) { model.back() } } body: { OfflineBody(model: model, p: p, s: model.settings.value, padding: padding) }
        default: EmptyView()
        }
    }
}

/// Two buttons in one capsule: what the map shows, and where one is. Under it, the weather of what the map looks at, the
/// floors of a building, and the compass when north is not up.
private struct Controls: View {
    let model: AppModel
    let top: CGFloat
    let onAllow: () -> Void
    @Environment(\.tints) private var t

    var body: some View {
        // As wide as the widest of them, the weather: the others do not move when it comes or goes.
        VStack(spacing: 10) {
            VStack(spacing: 0) {
                IconView(Icons.Layers, 25, t.tint)
                    .frame(width: 50, height: 52)
                    .tap(shape: Rectangle()) { model.openMaps() }
                    .accessibilityLabel(string(.map))
                Rectangle().fill(t.line).frame(width: 30, height: 1)
                let on = model.map.following
                IconView(on == .Heading ? Icons.Compass2 : Icons.Locate, 24, on == .None ? t.soft : t.tint)
                    .frame(width: 50, height: 52)
                    .tap(shape: Rectangle()) { if model.permission.value == .None { onAllow() } else { model.locate() } }
                    .accessibilityLabel(string(.locate))
            }
            .frame(width: 50)
            .background(t.card)
            .clipShape(Capsule())
            .raised(10)
            // The weather of what the map looks at; inside a building, its floors take that place. It stays while it goes away.
            if let sky = model.sky, model.floors.isEmpty {
                WeatherChip(model: model, sky: sky).transition(.opacity.combined(with: .scale))
            }
            // The floors of the building looked at, the highest at the top, the one shown on the accent.
            if !model.floors.isEmpty {
                ScrollView(showsIndicators: false) {
                    VStack(spacing: 0) {
                        ForEach(model.floors, id: \.first) { f in
                            let on = f.first == model.floor
                            Text(String(f.second.prefix(4)))
                                .style(Type.label)
                                .foregroundStyle(on ? Color.white : t.text)
                                .lineLimit(1)
                                .frame(width: 34, height: 34)
                                .background(on ? t.action : Color.clear, in: Circle())
                                .frame(width: 50, height: 42)
                                .tap(shape: Rectangle()) { model.chooseFloor(f.first) }
                                .accessibilityLabel(f.first == "0" && f.second == "0" ? string(.floor_ground) : string(.floor, f.second))
                        }
                    }
                    .padding(.vertical, 4)
                }
                .frame(width: 50, height: min(CGFloat(model.floors.count) * 42 + 8, 264))
                .background(t.card)
                .clipShape(Capsule())
                .raised(10)
                .transition(.opacity.combined(with: .scale))
            }
            let turned = abs((model.map.bearing + 180).truncatingRemainder(dividingBy: 360) - 180) > 1 || model.map.pitch > 1
            if turned {
                Needle(bearing: model.map.bearing)
                    .frame(width: 50, height: 50)
                    .background(t.card, in: Circle())
                    .raised(10)
                    .tap(shape: Circle()) { model.map.north() }
                    .accessibilityLabel(string(.north_up))
                    .transition(.opacity.combined(with: .scale))
            }
        }
        .animation(.easeOut(duration: 0.2), value: model.map.bearing != 0 || model.map.pitch > 1)
        .animation(.easeOut(duration: 0.2), value: model.sky == nil)
        .animation(.easeOut(duration: 0.2), value: model.floors.isEmpty)
        .frame(width: 56)
        .padding(.top, top + 10)
        .padding(.trailing, 9)
        .frame(maxWidth: .infinity, alignment: .trailing)
    }
}

/// The needle of the compass, turned with the map.
private struct Needle: View {
    let bearing: Double
    @Environment(\.tints) private var t

    var body: some View {
        Canvas { g, size in
            let c = CGPoint(x: size.width / 2, y: size.height / 2)
            let w = size.width * 0.17
            func needle(_ tip: CGFloat) -> Path {
                Path { p in
                    p.move(to: CGPoint(x: c.x, y: tip))
                    p.addLine(to: CGPoint(x: c.x + w, y: c.y))
                    p.addLine(to: CGPoint(x: c.x - w, y: c.y))
                    p.closeSubpath()
                }
            }
            g.fill(needle(0), with: .color(t.mark))
            g.fill(needle(size.height), with: .color(t.soft.opacity(0.55)))
            g.fill(Path(ellipseIn: CGRect(x: c.x - 2, y: c.y - 2, width: 4, height: 4)), with: .color(t.card))
        }
        .frame(width: 28, height: 28)
        .rotationEffect(.degrees(-bearing))
    }
}

/// The notice of the service whose map is drawn; Mapbox's is drawn by its own SDK.
private struct Credits: View {
    let model: AppModel
    let base: BaseMap
    let view: MapView
    let wide: Bool
    let card: CGFloat
    let bottom: CGFloat
    @Environment(\.tints) private var t

    var body: some View {
        if let credit = model.graph.styles.credit(base, view) {
            Text(credit)
                .style(Type.small.sized(Type.small.size * 0.8))
                .foregroundStyle(t.text)
                .lineLimit(1)
                .padding(.horizontal, 6)
                .padding(.vertical, 1)
                .background(t.card)
                .clipShape(RoundedRectangle(cornerRadius: Corners.badge))
                .padding(.leading, wide ? 416 : 16)
                .padding(.bottom, wide ? bottom + 8 : card + 14)
                .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .bottomLeading)
        }
    }
}

/// What is heard while the phone listens; a touch ends it.
private struct Listening: View {
    let listener: Listener
    let wide: Bool

    var body: some View {
        ZStack {
            if listener.on {
                HStack(spacing: 10) {
                    IconView(Icons.Mic, 18, Paper)
                    Text(listener.heard.isEmpty ? string(.speak) : listener.heard)
                        .style(Type.label)
                        .foregroundStyle(listener.heard.isEmpty ? Paper.opacity(0.7) : Paper)
                        .lineLimit(3)
                        .frame(maxWidth: .infinity, alignment: .leading)
                }
                .padding(.horizontal, 18)
                .padding(.vertical, 13)
                .background(Ink)
                .clipShape(RoundedRectangle(cornerRadius: Corners.group))
                .raised(12)
                .onTapGesture { listener.finish() }
                .accessibilityAddTraits(.updatesFrequently)
                .transition(.opacity.combined(with: .scale(scale: 0.95)))
            }
        }
        .animation(.easeOut(duration: 0.2), value: listener.on)
        .padding(.top, 120)
        .padding(.leading, wide ? 416 : 24)
        .padding(.trailing, 70)
        .frame(maxWidth: .infinity, alignment: .top)
    }
}

private struct Message: View {
    let model: AppModel
    let wide: Bool

    var body: some View {
        ZStack {
            if let text = model.message {
                Text(text)
                    .style(Type.label)
                    .foregroundStyle(Paper)
                    .padding(.horizontal, 18)
                    .padding(.vertical, 13)
                    .background(Ink)
                    .clipShape(RoundedRectangle(cornerRadius: Corners.group))
                    .raised(12)
                    .onTapGesture { model.message = nil }
                    .accessibilityAddTraits(.updatesFrequently)
                    .transition(.opacity.combined(with: .scale(scale: 0.95)))
                    .task(id: text) {
                        try? await Task.sleep(nanoseconds: 4_000_000_000)
                        if model.message == text { model.message = nil }
                    }
            }
        }
        .animation(.easeOut(duration: 0.2), value: model.message)
        .padding(.top, 120)
        .padding(.leading, wide ? 416 : 24)
        .padding(.trailing, 70)
        .frame(maxWidth: .infinity, alignment: .top)
    }
}
