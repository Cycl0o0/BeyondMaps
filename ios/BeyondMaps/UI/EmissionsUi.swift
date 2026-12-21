import SwiftUI

// What a way emits, as the decree of 2022 on route planners had it shown: under each route, the way that emits least
// when it is reasonable, and for a drive the awareness message with its hashtag. The figures are ADEME's.

/// The hashtag the awareness messages end with; the same in every language.
let HASHTAG = "#SeDéplacerMoinsPolluer"

/// Timing from now when the routes leave now: a ride's wait counts.
private func startOf(_ p: DirectionsPanel, _ now: Instant) -> Instant? { p.timing == .Now ? now : nil }

/// The grams of each route of a list, and which one emits clearly less than the others.
func gramsOf(_ routes: [Route], _ car: Emissions.Car) -> ([Double?], Int) {
    let grams = routes.map { Emissions.of($0, car) }
    let known = grams.compactMap { $0 }
    guard known.count >= 2, let least = known.min(), let most = known.max() else { return (grams, -1) }
    return (grams, most - least >= max(50.0, most * 0.1) ? grams.firstIndex(of: least) ?? -1 : -1)
}

/// Under a route: what it emits, and whether it is the one of the list that emits least.
struct EmissionLine: View {
    let model: AppModel
    let grams: Double?
    let least: Bool
    var top: CGFloat = 0
    @Environment(\.tints) private var t

    var body: some View {
        if let grams {
            let color = least ? t.open : t.soft
            let words = string(.co2_of, model.graph.format.carbon(grams).description) + (least ? " · \(string(.co2_least))" : "")
            HStack(spacing: 0) {
                IconView(Icons.Leaf, 14, color)
                Text(words).style(Type.small).foregroundStyle(color).lineLimit(1).padding(.leading, 5)
            }
            .padding(.top, top)
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(words)
        }
    }
}

/// Over the drives: the way of going that emits least, when it is not much longer. A touch shows it.
struct Greener: View {
    let model: AppModel
    let p: DirectionsPanel
    let car: Emissions.Car
    let now: Instant
    @Environment(\.tints) private var t

    var body: some View {
        let start = startOf(p, now)
        if let drive = p.routes[.Drive]?.value?.first,
           let greener = Emissions.greener(drive, [TravelMode.Transit, .Cycle, .Walk].compactMap { p.routes[$0]?.value?.first }, car, start),
           let driving = Emissions.of(drive, car) {
            let (route, grams) = greener
            let f = model.graph.format
            let longer = Emissions.total(route, start) - Emissions.total(drive, start)
            let title: Texts = switch route.mode {
            case .Transit: .greener_transit
            case .Cycle: .greener_cycle
            default: .greener_walk
            }
            HStack(spacing: 12) {
                IconView(Icons.of(route.mode), 24, t.open)
                VStack(alignment: .leading, spacing: 0) {
                    Text(string(title, f.carbon(grams).description, f.carbon(driving).description)).style(Type.label)
                    Text(longer >= 60 ? string(.greener_longer, Format.duration(longer)) : longer <= -60 ? string(.greener_shorter, Format.duration(-longer)) : string(.greener_same))
                        .style(Type.small)
                        .foregroundStyle(t.soft)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                IconView(Icons.Forward, 16, t.soft)
            }
            .padding(.horizontal, 16)
            .padding(.vertical, 12)
            .frame(minHeight: 60)
            .background(t.fill, in: .group)
            .tap(shape: .group) { model.setMode(p, route.mode) }
            .padding(.horizontal, 14)
            .padding(.vertical, 6)
        }
    }
}

/// Under the drives: the awareness message the decree chose for them, and what 110 instead of 130 would change here.
struct Awareness: View {
    let model: AppModel
    let p: DirectionsPanel
    let car: Emissions.Car
    let now: Instant
    @Environment(\.tints) private var t

    var body: some View {
        if let route = p.route, route.mode == .Drive {
            let hint = Emissions.hint(route, p.routes[.Transit]?.value?.first, car, startOf(p, now))
            let slower = hint == .Slower ? Emissions.slower(route, car) : nil
            let words: Texts = switch hint {
            case .Slower: .hint_slower
            case .Short: .hint_short
            case .Transit: .hint_transit
            case .Share: .hint_share
            }
            HStack(alignment: .top, spacing: 12) {
                IconView(Icons.Leaf, 20, t.open).padding(.top, 2)
                VStack(alignment: .leading, spacing: 0) {
                    Text(string(words)).style(Type.body)
                    Text(HASHTAG).style(Type.strong.sized(Type.body.size))
                    if let s = slower {
                        Text(string(.hint_slower_here, Format.duration(s.seconds), model.graph.format.carbon(s.grams).description)).style(Type.small).foregroundStyle(t.soft).padding(.top, 6)
                    }
                    HStack(spacing: 0) {
                        Text(string(.co2_compare)).style(Type.label).foregroundStyle(t.tint)
                        IconView(Icons.Forward, 14, t.tint).padding(.leading, 4)
                    }
                    .frame(minHeight: 40)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            }
            .padding(.horizontal, 16)
            .padding(.top, 14)
            .padding(.bottom, 6)
            .background(t.fill, in: .group)
            .tap(shape: .group) { model.openEmissions(p) }
            .padding(.horizontal, 14)
            .padding(.vertical, 10)
        }
    }
}

/// After every list of routes: where the figures come from, and the comparison of the ways.
struct EmissionsCredit: View {
    let model: AppModel
    let p: DirectionsPanel
    @Environment(\.tints) private var t

    var body: some View {
        HStack(spacing: 0) {
            IconView(Icons.Leaf, 14, t.soft)
            Text(string(.co2_credit)).style(Type.small).foregroundStyle(t.soft).padding(.leading, 6).frame(maxWidth: .infinity, alignment: .leading)
            IconView(Icons.Forward, 14, t.soft)
        }
        .padding(.horizontal, 18)
        .frame(minHeight: 48)
        .contentShape(Rectangle())
        .tap(shape: Rectangle()) { model.openEmissions(p) }
    }
}

/// Each way of going for this trip, its grams to scale; the one shown in the accent. Then how it is counted.
struct EmissionsBody: View {
    let model: AppModel
    let e: EmissionsPanel
    let settings: Settings
    let padding: EdgeInsets
    @Environment(\.tints) private var t

    var body: some View {
        let p = e.directions
        let f = model.graph.format
        let car = settings.car
        let ways: [(TravelMode, Double)] = TravelMode.allCases.compactMap { mode in
            let route = mode == p.mode ? p.route : p.routes[mode]?.value?.first
            return route.flatMap { r in Emissions.of(r, car).map { (mode, $0) } }
        }
        let most = ways.map(\.1).max().flatMap { $0 > 0 ? $0 : nil } ?? 1.0
        LazyColumn(padding) {
            VStack(spacing: 0) {
                ForEach(ways, id: \.0) { mode, grams in
                    let words = "\(modeName(mode)) : \(string(.co2_of, f.carbon(grams).description))"
                    HStack(spacing: 12) {
                        IconView(Icons.of(mode), 22, mode == p.mode ? t.text : t.soft)
                        GeometryReader { g in
                            // A way that emits nothing is a dot at the start.
                            RoundedRectangle(cornerRadius: 4)
                                .fill(mode == p.mode ? t.mark : t.absent)
                                .frame(width: max(10, g.size.width * CGFloat(grams / most)), height: 10)
                        }
                        .frame(height: 10)
                        Text(f.carbon(grams).description).style(Type.figures).foregroundStyle(mode == p.mode ? t.text : t.soft).frame(width: 72, alignment: .trailing)
                    }
                    .frame(minHeight: 44)
                    .accessibilityElement(children: .ignore)
                    .accessibilityLabel(words)
                }
            }
            .padding(.horizontal, 18)
            .padding(.vertical, 6)
            Pick(string(.co2_car), [(Emissions.Car.Combustion, string(.co2_car_combustion)), (Emissions.Car.Electric, string(.co2_car_electric))], car) { v in
                model.graph.settings.change { $0.copy { $0.car = v } }
            }
            Text(string(.co2_how)).style(Type.body).foregroundStyle(t.soft).padding(.horizontal, 18).padding(.vertical, 10)
            Text(string(.co2_source)).style(Type.small).foregroundStyle(t.soft).padding(.horizontal, 18).padding(.vertical, 8)
        }
    }
}
