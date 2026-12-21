import SwiftUI

/// A trip under way, on the dark by day too: the arrow in the signal of the theme, white words, the road in its accent.
/// The banner says what to do next; the card below, when one arrives.
struct GuidanceLayer: View {
    let model: AppModel
    let g: Guidance
    let voice: VoiceChoice
    let units: Units
    let wide: Bool
    let top: CGFloat
    let bottom: CGFloat
    let small: Bool
    let onMeasured: (_ banner: CGFloat, _ card: CGFloat) -> Void
    @Environment(\.tints) private var day

    var body: some View {
        BeyondTheme(day.night) {
            Guided(model: model, g: g, voice: voice, units: units, wide: wide, top: top, bottom: bottom, small: small, onMeasured: onMeasured)
        }
    }
}

private struct Guided: View {
    let model: AppModel
    let g: Guidance
    let voice: VoiceChoice
    let units: Units
    let wide: Bool
    let top: CGFloat
    let bottom: CGFloat
    let small: Bool
    let onMeasured: (_ banner: CGFloat, _ card: CGFloat) -> Void
    @Environment(\.tints) private var t
    @State private var banner: CGFloat = 0
    @State private var card: CGFloat = 0

    var body: some View {
        ZStack {
            VStack(alignment: .leading, spacing: 0) {
                Banner(model: model, g: g, small: small)
                if g.preview && !small && g.phase != .Arrived {
                    HStack(spacing: 8) {
                        Text(string(.preview_next)).style(Type.label).foregroundStyle(t.onGo)
                        IconView(Icons.Forward, 16, t.onGo)
                    }
                    .padding(.leading, 16)
                    .padding(.trailing, 12)
                    .frame(minHeight: 48)
                    .background(t.go, in: Capsule())
                    .tap(shape: Capsule()) { model.graph.conductor.skip() }
                    .padding(.top, 6)
                }
                if model.gone.value && !small && g.phase != .Arrived {
                    HStack(spacing: 9) {
                        IconView(Icons.Offline, 17, t.go)
                        Text(string(model.trip.value == .Here ? .no_network_kept : .no_network)).style(Type.label)
                    }
                    .padding(.leading, 14)
                    .padding(.trailing, 16)
                    .padding(.vertical, 9)
                    .background(t.card, in: Capsule())
                    .accessibilityElement(children: .combine)
                    .padding(.top, 6)
                    .transition(.opacity.combined(with: .move(edge: .top)))
                    .onAppear { announce(string(model.trip.value == .Here ? .no_network_kept : .no_network)) }
                }
            }
            .animation(.easeOut(duration: 0.22), value: model.gone.value)
            .frame(width: wide ? 400 : nil)
            .onGeometryChange(for: CGFloat.self, of: \.size.height) {
                banner = $0
                onMeasured(banner, card)
            }
            .padding(.horizontal, 8)
            .padding(.top, top + 6)
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)

            if !small {
                VStack(spacing: 10) {
                    let (icon, label): (Icon, Texts) = switch voice {
                    case .Full: (Icons.VoiceOn, .voice_on)
                    case .Alerts: (Icons.VoiceAlerts, .voice_alerts)
                    case .Off: (Icons.VoiceOff, .voice_off)
                    }
                    Float(icon: icon, label: string(label)) {
                        let next = VoiceChoice.allCases[(VoiceChoice.allCases.firstIndex(of: voice)! + 1) % 3]
                        model.graph.conductor.setVoice(next)
                        model.message = string(next == .Full ? .voice_on : next == .Alerts ? .voice_alerts : .voice_off)
                    }
                    if model.away {
                        Float(icon: Icons.Locate, label: string(.recenter), ground: t.go, ink: t.onGo) { model.recenter() }
                    } else {
                        Float(icon: Icons.Overview, label: string(.overview)) { model.overview() }
                    }
                }
                .padding(.trailing, 12)
                .padding(.top, wide ? top + 10 : top + 14 + banner)
                .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topTrailing)

                VStack(alignment: .leading, spacing: 0) {
                    Speed(g: g, units: units, f: model.graph.format)
                    Spacer().frame(height: 8)
                    TripCard(model: model, g: g, bottom: bottom)
                }
                .frame(width: wide ? 400 : nil)
                .onGeometryChange(for: CGFloat.self, of: \.size.height) {
                    card = $0
                    onMeasured(banner, card)
                }
                .padding(.horizontal, 8)
                .padding(.bottom, 8)
                .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .bottomLeading)
            }
        }
    }
}

/// Read out by VoiceOver, as the words change on the screen.
@MainActor
private func announce(_ text: String) {
    if UIAccessibility.isVoiceOverRunning { UIAccessibility.post(notification: .announcement, argument: text) }
}

private struct Float: View {
    let icon: Icon
    let label: String
    var ground: Color = Ink
    var ink: Color = Paper
    let action: () -> Void

    var body: some View {
        IconView(icon, 25, ink)
            .frame(width: 52, height: 52)
            .background(ground, in: Circle())
            .tap(shape: Circle(), label: label, action)
            .raised(8)
            .accessibilityLabel(label)
    }
}

private struct Banner: View {
    let model: AppModel
    let g: Guidance
    let small: Bool
    @Environment(\.tints) private var t

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            switch g.phase {
            case .Arrived: Say(icon: Icons.Trophy, title: string(.arrived), text: g.to)
            case .Rerouting: Say(icon: Icons.Refresh, title: string(.rerouting), text: g.to)
            case .Lost: Say(icon: Icons.WarningFill, title: string(.off_route), text: string(model.online.value ? .off_route_about : .off_route_alone))
            case .Waiting: Say(icon: Icons.Locate, title: string(.waiting_position), text: g.route.steps.first?.instruction ?? g.to)
            case .OnRoute:
                if g.leg != nil { RideBanner(model: model, g: g) } else { TurnBanner(model: model, g: g, small: small) }
            }
        }
        .padding(.horizontal, 20)
        .padding(.vertical, small ? 12 : 18)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(t.card, in: .card)
        .raised(12)
        .animation(.easeOut(duration: 0.22), value: g.phase)
        .accessibilityElement(children: .combine)
        .accessibilityAddTraits(.updatesFrequently)
        .onChange(of: said) { announce(said) }
    }

    /// What VoiceOver says of the banner when it changes: its first line.
    private var said: String {
        switch g.phase {
        case .Arrived: string(.arrived)
        case .Rerouting: string(.rerouting)
        case .Lost: string(.off_route)
        case .Waiting: string(.waiting_position)
        case .OnRoute: (g.leg != nil ? g.step?.instruction : (g.next ?? g.step).map { $0.road ?? $0.instruction }) ?? ""
        }
    }
}

private struct Say: View {
    let icon: Icon
    let title: String
    let text: String
    @Environment(\.tints) private var t

    var body: some View {
        HStack(spacing: 16) {
            IconView(icon, 46, t.go)
            VStack(alignment: .leading, spacing: 0) {
                Text(title).style(Type.title)
                Text(text).style(Type.body).foregroundStyle(t.soft).lineLimit(2)
            }
        }
    }
}

private struct TurnBanner: View {
    let model: AppModel
    let g: Guidance
    let small: Bool
    @Environment(\.tints) private var t

    var body: some View {
        if let next = g.next ?? g.step {
            let d = model.graph.format.approach(g.progress.toNextM)
            HStack(spacing: small ? 10 : 18) {
                ManeuverGlyph(maneuver: next.maneuver, color: t.go)
                    .frame(width: small ? 40 : 78, height: small ? 40 : 78)
                    .id(next.maneuver)
                    .transition(.asymmetric(insertion: .opacity.combined(with: .offset(y: small ? 13 : 26)).animation(.easeOut(duration: 0.18)), removal: .opacity.animation(.easeOut(duration: 0.12))))
                VStack(alignment: .leading, spacing: 0) {
                    HStack(alignment: .lastTextBaseline, spacing: 0) {
                        Text(d.value).style(small ? Type.number : Type.huge)
                        Text(" \(d.unit)").style(small ? Type.strong : Type.title)
                    }
                    Text(next.road ?? next.instruction)
                        .style(small ? Type.strong : Type.heading.sized(Type.title.size * 0.86).lined(Type.title.line))
                        .lineLimit(2)
                    if let sign = next.sign, !small {
                        Text(sign).style(Type.body).foregroundStyle(t.soft).lineLimit(1)
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            }
            .animation(.easeOut(duration: 0.18), value: next.maneuver)
            if !small {
                // Lanes matter once the maneuver is near enough to choose one.
                let near = g.progress.toNextM < (g.route.mode == .Drive && (g.speed ?? 0) > 20 ? 1_500 : 500)
                if next.lanes.count >= 2 && near {
                    VStack(alignment: .leading, spacing: 0) {
                        Rectangle().fill(t.line).frame(height: 1).padding(.top, 14).padding(.bottom, 10)
                        let used = next.lanes.indices.filter { next.lanes[$0].use != nil }.map { "\($0 + 1)" }.joined(separator: ", ")
                        HStack(spacing: 8) {
                            ForEach(Array(next.lanes.prefix(8).enumerated()), id: \.offset) { _, lane in
                                LaneGlyph(lane: lane, on: t.go, off: t.absent).frame(width: 36, height: 36)
                            }
                        }
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .accessibilityElement(children: .ignore)
                        .accessibilityLabel(string(.lanes, used, next.lanes.count))
                    }
                    .transition(.opacity)
                }
                // The maneuver after, when it follows closely.
                let between = g.next?.distanceM ?? 0
                if let after = g.after, between < 250 && g.progress.toNextM < 400 && after.maneuver.type != "arrive" {
                    HStack(spacing: 8) {
                        Text(string(.then)).style(Type.strong).foregroundStyle(t.soft)
                        ManeuverGlyph(maneuver: after.maneuver, color: Paper).frame(width: 28, height: 28)
                        Text(after.road ?? "").style(Type.row).foregroundStyle(t.soft).lineLimit(1)
                    }
                    .padding(.top, 12)
                    .transition(.opacity)
                }
            }
        }
    }
}

/// On a public transport trip: the walk or the ride under way, and what comes after.
private struct RideBanner: View {
    let model: AppModel
    let g: Guidance
    @Environment(\.tints) private var t

    var body: some View {
        if let leg = g.leg {
            let f = model.graph.format
            TimelineView(.periodic(from: .now, by: 10)) { _ in
                let now = Instant.now()
                VStack(alignment: .leading, spacing: 0) {
                    HStack(spacing: 16) {
                        if leg.isWalk {
                            IconView(Icons.Walk, 52, t.go)
                        } else {
                            LineBadge(leg.line, leg.kind, lineColor(leg.color), lineColor(leg.textColor))
                        }
                        VStack(alignment: .leading, spacing: 0) {
                            if leg.isWalk {
                                let d = f.approach(g.progress.toNextM)
                                Text("\(d.value) \(d.unit)").style(Type.number)
                                Text(g.step?.instruction ?? "").style(Type.heading).lineLimit(2)
                            } else {
                                let boarding = now < leg.departure
                                Text(string(boarding ? .board_at : .get_off_at, f.time(boarding ? leg.departure : leg.arrival))).style(Type.number)
                                Text(boarding ? "\(leg.from.name) → \(leg.headsign ?? "")" : leg.to.name).style(Type.heading).lineLimit(2)
                            }
                        }
                        .frame(maxWidth: .infinity, alignment: .leading)
                    }
                    if let after = g.route.legs[safe: g.progress.step + 1] {
                        HStack(spacing: 8) {
                            Text(string(.then)).style(Type.strong).foregroundStyle(t.soft)
                            if after.isWalk {
                                IconView(Icons.Walk, 20, t.soft)
                            } else {
                                LineBadge(after.line, after.kind, lineColor(after.color), lineColor(after.textColor), small: true)
                            }
                            Text(after.isWalk ? after.to.name : "\(f.time(after.departure)) · \(after.from.name)").style(Type.row).foregroundStyle(t.soft).lineLimit(1)
                        }
                        .padding(.top, 12)
                    }
                }
            }
        }
    }
}

/// The speed, and the limit as on its road sign.
private struct Speed: View {
    let g: Guidance
    let units: Units
    let f: Format
    @Environment(\.tints) private var t

    var body: some View {
        if g.route.mode != .Walk && g.route.mode != .Transit && g.phase != .Arrived, let speed = g.speed {
            HStack(spacing: 10) {
                if let limit = g.limit {
                    Text(f.limit(limit))
                        .style(Type.heading.spaced(Type.number.spacing))
                        .foregroundStyle(Ink)
                        .frame(width: 52, height: 52)
                        .background(Paper, in: Circle())
                        .overlay(Circle().strokeBorder(SignRed, lineWidth: 5.5))
                        .accessibilityElement(children: .ignore)
                        .accessibilityLabel(string(.limit, f.limit(limit)))
                }
                let s = f.speed(speed)
                VStack(alignment: .leading, spacing: 0) {
                    Text(s.value).style(Type.title.tabulated())
                    Text(units == .Imperial ? "mph" : "km/h").style(Type.small).foregroundStyle(g.speeding ? Color.white : t.soft)
                }
                .padding(.leading, g.limit == nil ? 14 : 0)
                .padding(.trailing, 16)
                .padding(.vertical, 2)
                .accessibilityElement(children: .combine)
            }
            .padding(5)
            .background(g.speeding ? OverRed : t.card, in: Capsule())
            .raised(8)
        }
    }
}

/// When one arrives, and the way out. Pulled open, the steps ahead.
private struct TripCard: View {
    let model: AppModel
    let g: Guidance
    let bottom: CGFloat
    @State private var open = false
    @Environment(\.tints) private var t

    var body: some View {
        let f = model.graph.format
        VStack(alignment: .leading, spacing: 0) {
            HStack(spacing: 0) {
                if g.phase == .Arrived {
                    Text(g.to).style(Type.title).lineLimit(2).frame(maxWidth: .infinity, alignment: .leading)
                } else {
                    WeightedRow(spacing: 0) {
                        Figure(value: f.time(g.arrival), label: string(.arrival)).layoutValue(key: Weight.self, value: 1.15)
                        let left = g.progress.remainingS
                        if left < 3600 {
                            Figure(value: "\(Format.minutes(left))", label: "min").layoutValue(key: Weight.self, value: 0.8)
                        } else {
                            Figure(value: Format.duration(left).replacingOccurrences(of: "\u{00A0}h\u{00A0}", with: ":"), label: "h").layoutValue(key: Weight.self, value: 0.95)
                        }
                        let d = f.distance(g.progress.remainingM)
                        Figure(value: d.value, label: d.unit).layoutValue(key: Weight.self, value: 0.85)
                    }
                }
                let asks = g.phase == .Arrived
                Text(string(asks ? .done : .end))
                    .style(Type.strong)
                    .foregroundStyle(asks ? t.onGo : t.text)
                    .padding(.horizontal, 20)
                    .frame(minHeight: 54)
                    .background(asks ? t.go : t.fill, in: Capsule())
                    .tap(shape: Capsule()) { model.endTrip() }
            }
            if open && g.phase != .Arrived {
                ScrollView {
                    LazyVStack(alignment: .leading, spacing: 0) {
                        if !g.preview {
                            WordButton(string(.share_arrival), icon: Icons.Share, ink: t.text) { model.sendTrip(g) }
                                .padding(.bottom, 6)
                        }
                        ForEach(Array(g.route.steps.dropFirst(g.progress.step + 1).enumerated()), id: \.offset) { _, s in
                            HStack(spacing: 14) {
                                ManeuverGlyph(maneuver: s.maneuver, color: Paper).frame(width: 28, height: 28)
                                Text(s.instruction).style(Type.body).frame(maxWidth: .infinity, alignment: .leading)
                                if s.distanceM > 0 {
                                    Text(f.distance(s.distanceM).description).style(Type.figures).foregroundStyle(t.soft)
                                }
                            }
                            .padding(.vertical, 9)
                            .accessibilityElement(children: .combine)
                        }
                    }
                }
                .frame(maxHeight: 300)
                .fixedSize(horizontal: false, vertical: true)
                .padding(.top, 10)
            }
        }
        .padding(.leading, 20)
        .padding(.trailing, 12)
        .padding(.top, 14)
        .padding(.bottom, max(bottom, 12) + 2)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(t.card, in: .card)
        .contentShape(.card)
        .onTapGesture { withAnimation(.easeOut(duration: 0.24)) { open.toggle() } }
        .raised(12)
    }
}

private struct Figure: View {
    let value: String
    let label: String
    @Environment(\.tints) private var t

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            Text(value).style(Type.number).lineLimit(1)
            Text(label).style(Type.small).foregroundStyle(t.soft)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .accessibilityElement(children: .combine)
    }
}
