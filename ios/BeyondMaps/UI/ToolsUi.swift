import SwiftUI

// ----- What can be done from a point -----

/// The tools that start from a point of the map.
struct PointTools: View {
    let model: AppModel
    let point: LatLon
    let name: String?

    var body: some View {
        WeightedRow(spacing: 8) {
            WordButton(string(.reach), icon: Icons.Timer, wide: true) { model.openReach(point, name) }
            WordButton(string(.measure), icon: Icons.Ruler, wide: true) { model.openMeasure(point) }
        }
        .padding(.horizontal, 14)
        .padding(.top, 14)
    }
}

extension AppModel {
    func openReach(_ at: LatLon, _ name: String?) {
        let p = ReachPanel(at, name, .Transit)
        push(p)
        reach(p)
    }

    /// Asks again for another way of travelling, or another time.
    func reach(_ p: ReachPanel) {
        p.job?.cancel()
        p.reach = .Busy
        let finder = graph.reach
        let from = p.from, mode = p.mode, minutes = p.minutes
        p.job = Task {
            guard let answer = try? await attempt(20_000, { try await finder.find(from, mode, minutes) }) else { return }
            switch answer {
            case .success(let r):
                p.reach = .Ready(r)
                if panel === p, let b = r.bounds { map.fit(p.mode == .Transit ? near(r.from, r.stops.map(\.at)) : [LatLon(b.south, b.west), LatLon(b.north, b.east)], extra: 20) }
            case .failure(let e):
                p.reach = .Failed(e.failure)
            }
        }
    }

    func openMeasure(_ at: LatLon) { push(MeasurePanel(at)) }

    func measureTo(_ p: MeasurePanel, _ at: LatLon) {
        p.points.append(at)
        profile(p)
    }

    func measureBack(_ p: MeasurePanel) {
        if p.points.count > 1 { p.points.removeLast() }
        profile(p)
    }

    /// The hills along the line, once it has stopped growing.
    private func profile(_ p: MeasurePanel) {
        p.job?.cancel()
        p.profile = nil
        let terrain = graph.terrain
        p.job = Task {
            try? await Task.sleep(nanoseconds: 1_200_000_000)
            if Task.isCancelled { return }
            let points = p.points
            if points.count > 1 { p.profile = (try? await attempt(8_000, { try await terrain.profile(points) }))?.value ?? nil }
        }
    }
}

/// A train may go very far: the map shows what is around.
private func near(_ from: LatLon, _ stops: [LatLon]) -> [LatLon] {
    let s = stops.sortedBy { Geodesy.quick($0, from) }
    return s.take(max(Int(Double(s.count) * 0.93), 1)) + [from]
}

func measured(_ p: MeasurePanel, _ color: Int) -> Trace {
    Trace(ways: p.points.count > 1 ? [Trace.Way(line: p.points, onFoot: false, known: true, color: color, faded: false)] : [], spots: p.points)
}

/// Square meters inside a closed line (shoelace formula on a plane around its first point).
private func area(_ points: [LatLon]) -> Double {
    if points.count < 3 { return 0 }
    let o = points[0]
    let k = cos(o.lat * .pi / 180)
    let xy = points.map { Pair(($0.lon - o.lon) * k * Geodesy.METERS_PER_DEGREE, ($0.lat - o.lat) * Geodesy.METERS_PER_DEGREE) }
    return abs(xy.indices.sumOf { i in xy[i].first * xy[(i + 1) % xy.count].second - xy[(i + 1) % xy.count].first * xy[i].second }) / 2
}

// ----- How far -----

struct ReachHead: View {
    let model: AppModel
    let p: ReachPanel

    var body: some View { TitleHead(string(.reach), string(.reach_from, p.name ?? string(.my_position)), onClose: { model.back() }) }
}

struct ReachBody: View {
    let model: AppModel
    let p: ReachPanel
    let padding: EdgeInsets
    @Environment(\.tints) private var t

    var body: some View {
        let settings = model.settings.value
        LazyColumn(padding) {
            HStack(spacing: 4) {
                ForEach([Pair(TravelMode.Transit, Texts.mode_transit), Pair(.Walk, .mode_walk), Pair(.Cycle, .mode_cycle), Pair(.Drive, .mode_drive)], id: \.first) { m in
                    let on = p.mode == m.first
                    IconView(Icons.of(m.first), 24, on ? t.onAction : t.text)
                        .frame(maxWidth: .infinity, minHeight: 48)
                        .background(on ? t.action : t.fill, in: .button)
                        .tap(shape: .button) {
                            p.mode = m.first
                            model.reach(p)
                        }
                        .accessibilityLabel(string(m.second))
                        .accessibilityAddTraits(on ? .isSelected : [])
                }
            }
            .padding(4)
            .background(t.fill, in: .group)
            .padding(.horizontal, 14)
            Pick(string(.reach_time), [15, 30, 45, 60].map { ($0, "\($0) min") }, p.minutes) {
                p.minutes = $0
                model.reach(p)
            }
            switch p.reach {
            case .Busy: WaitingRows(count: 3)
            case .Failed(let failure): Notice(string(Words.failureText(failure)), icon: Icons.Offline, action: string(.retry)) { model.reach(p) }.padding(.top, 8)
            case .Ready(let r):
                let shades = ReachPainter.shown(t.shades, model.graph.styles.shown(settings.base) == .Mapbox)
                HStack(spacing: 18) {
                    ForEach(Array(r.bands.enumerated()), id: \.offset) { i, m in
                        HStack(spacing: 0) {
                            RoundedRectangle(cornerRadius: Corners.badge)
                                .fill(Color(shades[i]))
                                .overlay { RoundedRectangle(cornerRadius: Corners.badge).strokeBorder(t.soft, lineWidth: 1) }
                                .frame(width: 18, height: 18)
                                .padding(.trailing, 7)
                            Text(verbatim: "\(m) min").style(Type.figures)
                        }
                    }
                }
                .padding(.horizontal, 18)
                .padding(.vertical, 10)
                if p.mode == .Transit {
                    let far = notable(r.stops)
                    Heading(plural(.stops_reached, r.stops.count, r.stops.count)).padding(.top, 4)
                    ForEach(far, id: \.self) { s in
                        ListRow(s.name, action: { model.directionsFrom(p.from, p.name, Place(name: s.name, position: s.at, kind: kind(s.modes), service: nil), .Transit) }, lead: {
                            IconDisc(Icons.of(kind(s.modes)), ground: t.fill, ink: t.tint)
                        }, trailing: {
                            Text(verbatim: "\(s.minutes) min").style(Type.figures)
                        })
                    }
                    Text(string(.reach_transit_note) + " · transitous.org/sources").style(Type.small).foregroundStyle(t.soft).padding(.horizontal, 18).padding(.vertical, 12)
                } else {
                    Text(string(p.mode == .Drive ? .reach_drive_note : .reach_note)).style(Type.small).foregroundStyle(t.soft).padding(.horizontal, 18).padding(.vertical, 12)
                }
            }
        }
    }
}

/// The stops worth naming: the busiest, each station once whatever its operators call it.
private func notable(_ stops: [Reached]) -> [Reached] {
    var kept: [Reached] = []
    for s in stops.filter({ $0.minutes > 4 }).sortedByDescending(\.importance) {
        if kept.count == 14 { break }
        if !kept.contains(where: { k in Geodesy.quick(k.at, s.at) < 400 && Agreement.similarity(k.name, s.name) >= 0.5 }) { kept.append(s) }
    }
    return kept.sortedBy(\.minutes)
}

/// The busiest way to travel a stop offers.
private func kind(_ modes: [String]) -> Kind {
    let order: [Kind] = [.Rail, .Metro, .Tram, .Ferry, .Bus]
    return modes.compactMap(transitKind).minBy { k in order.firstIndex(of: k) ?? 9 } ?? .Bus
}

// ----- Measuring -----

struct MeasureHead: View {
    let model: AppModel
    let p: MeasurePanel

    var body: some View {
        TitleHead(
            p.points.count > 1 ? model.graph.format.distance(Geodesy.length(p.points)).description : string(.measure),
            p.points.count > 1 ? plural(.points, p.points.count, p.points.count) : string(.measure_how), onClose: { model.back() }
        )
    }
}

struct MeasureBody: View {
    let model: AppModel
    let p: MeasurePanel
    let padding: EdgeInsets
    @Environment(\.tints) private var t

    var body: some View {
        let f = model.graph.format
        LazyColumn(padding) {
            if p.points.count > 1, let first = p.points.first, let last = p.points.last {
                WeightedRow(spacing: 8) {
                    WordButton(string(.undo), icon: Icons.Back, wide: true) { model.measureBack(p) }
                    WordButton(string(.directions), icon: Icons.Directions, wide: true) { model.directionsFrom(first, nil, Place(name: last.decimal(), position: last, kind: .Place, service: nil), .Walk) }
                }
                .padding(.horizontal, 14)
                .padding(.vertical, 4)
                Cells(cells: {
                    let direct = Geodesy.distance(first, last)
                    let bearing = Geodesy.bearing(first, last)
                    var cells: [(String, AnyView)] = []
                    if p.points.count > 2 { cells.append((string(.straight), AnyView(Text(f.distance(direct).description).style(Type.strong).lineLimit(1)))) }
                    cells.append((string(.heading), AnyView(Text(verbatim: "\(bearing.roundToInt())° \(compass(bearing))").style(Type.strong).lineLimit(1))))
                    if p.points.count > 2 { cells.append((string(.area), AnyView(Text(surface(area(p.points), model.graph.locale)).style(Type.strong).lineLimit(1)))) }
                    return cells
                }())
                if let profile = p.profile {
                    let climb = string(.climb, f.elevation(profile.climb).description, f.elevation(profile.descent).description)
                    HillChart(profile: profile, format: f, described: "\(string(.hills)): \(climb)").padding(.horizontal, 18).padding(.top, 18)
                    Text(climb).style(Type.small).foregroundStyle(t.soft).padding(.horizontal, 18).padding(.vertical, 4)
                }
            }
        }
    }
}

private func surface(_ m2: Double, _ locale: Locale) -> String {
    if m2 < 10_000 { return "\(m2.formatted(.number.precision(.fractionLength(0)).locale(locale)))\u{00A0}m²" }
    if m2 < 1_000_000 { return String(format: "%.1f\u{00A0}ha", locale: locale, m2 / 10_000) }
    return String(format: "%.2f\u{00A0}km²", locale: locale, m2 / 1_000_000)
}
