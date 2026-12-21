import SwiftUI

// ----- A sheet of facts -----

/// A label and what it says, side by side. The text can be selected.
struct Fact<Mark: View>: View {
    let label: String
    let value: String
    @ViewBuilder let mark: () -> Mark
    @Environment(\.tints) private var t

    init(_ label: String, _ value: String, @ViewBuilder mark: @escaping () -> Mark = { EmptyView() }) {
        self.label = label
        self.value = value
        self.mark = mark
    }

    var body: some View {
        HStack(alignment: .top, spacing: 12) {
            Text(label).style(Type.small).foregroundStyle(t.soft).frame(width: 112, alignment: .leading).padding(.top, 1)
            Text(value).style(Type.figures).frame(maxWidth: .infinity, alignment: .leading).textSelection(.enabled)
            mark()
        }
        .padding(.leading, 16)
        .padding(.trailing, 14)
        .padding(.vertical, 8)
        .frame(minHeight: 38)
    }
}

/// Facts on a quiet ground, under their title.
struct FactSheet<Trailing: View>: View {
    let title: String
    let rows: [AnyView]
    @ViewBuilder let trailing: () -> Trailing
    @Environment(\.tints) private var t

    init(_ title: String, rows: [AnyView], @ViewBuilder trailing: @escaping () -> Trailing = { EmptyView() }) {
        self.title = title
        self.rows = rows
        self.trailing = trailing
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            Heading(title) { trailing() }.padding(.top, 18)
            VStack(spacing: 0) {
                ForEach(rows.indices, id: \.self) { i in
                    if i > 0 { Rule(start: 16, end: 0) }
                    rows[i]
                }
            }
            .padding(.vertical, 4)
            .frame(maxWidth: .infinity)
            .background(t.fill, in: .group)
            .padding(.horizontal, 14)
            .padding(.top, 2)
        }
    }
}

// ----- The address, part by part -----

/// Every part of the address of a point, voted on by the services; a part they do not agree on shows who says so.
struct AddressFacts: View {
    let model: AppModel
    let found: Found
    let point: LatLon
    @Environment(\.tints) private var t

    var body: some View {
        let by = found.by
        if !by.isEmpty {
            let format = model.graph.format
            let facts = Facts(by)
            let match: Kind = by.values.contains { $0.kind == .Address } ? .Address : found.best.kind
            func part(_ get: (Address) -> String?) -> Verdict<String>? {
                Verdict.vote(Dictionary(uniqueKeysWithValues: by.compactMap { s, p in get(p.address).map { (s, $0) } })) { $0.folded() }
            }
            let parts: [(Texts, Verdict<String>?)] = [
                // Without a number, the street says it all.
                (.address, match == .Address ? facts.address : nil), (.street, part { $0.street }), (.neighborhood, part { $0.neighborhood }), (.postcode, part { $0.postcode }), (.city, part { $0.city }),
                (.district, part { $0.district }), (.region, part { $0.region }),
                (.country, part { a in a.country.map { c in a.countryCode.map { "\(c) (\($0))" } ?? c } }),
            ]
            var rows: [AnyView] = parts.compactMap { label, verdict in
                verdict.map { v in AnyView(Fact(string(label), v.value) { if !v.differ.isEmpty { Stripes(v.agree, differ: Set(v.differ.keys)) } }) }
            }
            if let full = found.best.fullAddress { rows.append(AnyView(Fact(string(.full_address), full))) }
            rows.append(AnyView(Fact(string(.matched), string(match == .Address ? .matched_number : match == .Street ? .matched_street : .matched_area))))
            // An area holds the point: where its own point lies says nothing.
            let away = by.filter { $0.value.kind == .Address }.map { Pair($0.key, Geodesy.quick($0.value.position, point)) }.sortedBy { $0.second }
            return AnyView(VStack(alignment: .leading, spacing: 0) {
                FactSheet(string(.address), rows: rows) { Stripes(facts.position?.agree ?? [], differ: Set(facts.position?.differ.keys ?? [:].keys)) }
                if !away.isEmpty {
                    Text(string(.address_placed, away.map { "\(format.distance($0.second)) (\($0.first.label))" }.joined(separator: ", ")))
                        .style(Type.small)
                        .foregroundStyle(t.soft)
                        .padding(.horizontal, 30)
                        .padding(.top, 8)
                }
            })
        }
        return AnyView(EmptyView())
    }
}

// ----- What is around -----

private extension Trait {
    var label: Texts {
        switch self {
        case .LandUse, .LandCover: .trait_land
        case .Building: .trait_building
        case .Road: .trait_road
        case .Water: .trait_water
        case .Waterway: .trait_waterway
        case .Nature: .trait_nature
        case .Stop: .trait_stop
        case .Place: .trait_place
        case .Airport: .trait_airport
        case .Locality: .trait_locality
        }
    }
}

private func icon(_ n: Nearby) -> Icon {
    switch n.trait {
    case .LandUse, .LandCover: return Icons.Ground
    case .Building: return Icons.Services
    case .Road:
        if let kind = n.kind, ["footway", "path", "pedestrian", "steps", "sidewalk", "living street", "walkway"].contains(kind) { return Icons.Walk }
        if n.kind == "cycleway" { return Icons.Bike }
        if n.kind?.contains("rail") == true || n.kind == "tram" { return Icons.Rail }
        return Icons.Street
    case .Water, .Waterway: return Icons.Water
    case .Nature: return Icons.Park
    case .Stop: return n.kind?.contains("tram") == true ? Icons.Tram : n.kind?.contains("rail") == true || n.kind?.contains("train") == true ? Icons.Rail : Icons.Bus
    case .Place: return Icons.Pin
    case .Airport: return Icons.Airport
    case .Locality: return Icons.Area
    }
}

/// How high the point is, and what is at and around it, with who says so.
struct AroundFacts: View {
    let model: AppModel
    let info: PointInfo?
    @State private var all = false
    @State private var heights = false
    @Environment(\.tints) private var t

    var body: some View {
        let format = model.graph.format
        let lang = language()
        VStack(alignment: .leading, spacing: 0) {
            Heading(string(.surroundings)) {
                if info?.waiting != false { LiveStripes(heard: info?.heard ?? [], agree: [], differ: [], checking: true) }
            }
            .padding(.top, 18)
            if let info, !(info.waiting && info.around.isEmpty && info.height == nil) {
                // What the ground is used for has as many names as there are services: one line for them all.
                let land = info.around.filter { $0.here && ($0.trait == .LandUse || $0.trait == .LandCover) }
                let ground = land.first.map { first in first.copy { $0.kind = nil; $0.by = Set(land.flatMap { $0.by }) } }
                let list = (ground.map { [$0] } ?? []) + info.around.filter { n in !land.contains(n) }
                VStack(spacing: 0) {
                    if let h = info.height {
                        VStack(spacing: 0) {
                            AroundRow(icon: Icons.Mountain, title: string(.elevation), more: nil, distance: "≈\u{00A0}\(format.elevation(h.value))") { Stripes(h.agree, differ: Set(h.differ.keys)) }
                            if heights {
                                VStack(spacing: 4) {
                                    ForEach(Service.allCases, id: \.self) { s in
                                        let said: String? = s == .Mapbox
                                            ? info.band.map { "\(format.elevation(Double($0.lowerBound)).value)–\(format.elevation(Double($0.upperBound)))" }
                                            : info.heights[s].map { format.elevation($0).description }
                                        if let said {
                                            HStack {
                                                Text(s.label).style(Type.small).foregroundStyle(t.soft)
                                                Spacer()
                                                Text(said).style(Type.figures)
                                            }
                                        }
                                    }
                                }
                                .padding(.leading, 96)
                                .padding(.trailing, 16)
                                .padding(.bottom, 12)
                            }
                        }
                        .tap(shape: Rectangle()) { heights.toggle() }
                    }
                    if list.isEmpty && !info.waiting {
                        Text(string(info.failed.count >= 4 ? Words.failureText(info.failed.values.first!) : .nothing_around))
                            .style(Type.small)
                            .foregroundStyle(t.soft)
                            .padding(16)
                            .frame(maxWidth: .infinity, alignment: .leading)
                    }
                    let shown = all ? list : Array(list.prefix(7))
                    ForEach(shown.indices, id: \.self) { i in
                        let n = shown[i]
                        if i > 0 || info.height != nil { Rule(start: 96, end: 0) }
                        let kind = i == 0 && ground != nil
                            ? land.compactMap(\.kind).distinct().map { MapWords.of($0, lang) }.joined(separator: ", ")
                            : n.kind.map { MapWords.of($0, lang) }
                        let more = [kind.flatMap { $0.isEmpty || $0 == n.name?.lowercased() ? nil : $0 }, n.heightM.map { string(.tall, format.elevation($0).description) }].compactMap { $0 }.joined(separator: " · ")
                        let row = AroundRow(icon: icon(n), title: n.name ?? string(n.trait.label), more: more.isEmpty ? nil : more, distance: n.here ? string(.at_the_point) : format.distance(n.distance).description) { Stripes(n.by) }
                        if n.at != nil && !n.here {
                            row.tap(shape: Rectangle()) { model.openAround(n) }
                        } else {
                            row
                        }
                    }
                    if list.count > 7 {
                        Text(all ? string(.less) : string(.see_all, list.count))
                            .style(Type.label)
                            .foregroundStyle(t.tint)
                            .frame(maxWidth: .infinity, minHeight: 48)
                            .tap(shape: Rectangle()) { all.toggle() }
                    }
                }
                .frame(maxWidth: .infinity)
                .background(t.fill, in: .group)
                .padding(.horizontal, 14)
                .padding(.top, 2)
            } else {
                WaitingRows(count: 3)
            }
        }
    }
}

private struct AroundRow<Mark: View>: View {
    let icon: Icon
    let title: String
    let more: String?
    let distance: String
    @ViewBuilder let mark: () -> Mark
    @Environment(\.tints) private var t
    @Environment(\.dynamicTypeSize) private var chosen

    var body: some View {
        HStack(spacing: 0) {
            Text(distance).style(Type.figures).foregroundStyle(t.soft).lineLimit(1).frame(width: 52, alignment: .trailing).padding(.leading, 8)
            IconView(icon, 18, t.tint).padding(.leading, 10).padding(.trailing, 8)
            (Text(title) + Text(more.map { "  \($0)" } ?? "").font(Type.figures.weighing(400).font(chosen)).foregroundStyle(t.soft))
                .style(Type.figures)
                .foregroundStyle(t.text)
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(.trailing, 10)
            mark()
        }
        .padding(.trailing, 14)
        .padding(.vertical, 8)
        .frame(minHeight: 48)
    }
}

// ----- Numbers of the point -----

/// Eight directions, in the language of the app.
func compass(_ degrees: Double) -> String {
    string(.compass_points).components(separatedBy: " ")[Int((degrees + 22.5).truncatingRemainder(dividingBy: 360) / 45).clamped(0, 7)]
}

/// The point on every grid, and what depends on where it is.
struct CoordinateFacts: View {
    let model: AppModel
    let point: LatLon
    let mine: Bool
    @Environment(\.tints) private var t

    var body: some View {
        let format = model.graph.format
        let zoom = Int(model.map.zoom).clamped(0, 22)
        let here = mine ? nil : model.fix.value?.position
        let locale = model.graph.locale
        func decimal(_ v: Double, _ digits: Int) -> String { String(format: "%.\(digits)f", locale: locale, v) }
        let (e, n) = Mercator.meters(point)
        // The system tells the declination where the phone is only: a point far from it goes without.
        let declination = model.graph.location.declination.flatMap { Geodesy.quick($0.first, point) < 20_000 ? $0.second : nil }
        let sun = Sun.on(LocalDate.now(), point)
        var rows: [AnyView] = [
            AnyView(Fact(string(.latitude), String(format: "%.6f", locale: .ROOT, point.lat))),
            AnyView(Fact(string(.longitude), String(format: "%.6f", locale: .ROOT, point.lon))),
            AnyView(Fact("DMS", point.dms())),
        ]
        if let from = here {
            let bearing = Geodesy.bearing(from, point)
            rows.append(AnyView(Fact(string(.from_you), "\(format.distance(Geodesy.distance(from, point))) · \(bearing.roundToInt())° \(compass(bearing))")))
        }
        rows.append(AnyView(Fact("Plus Code", Grids.plusCode(point))))
        if let g = Grids.lambert93(point) { rows.append(AnyView(Fact("Lambert-93", g.written()))) }
        if let g = Grids.utm(point) { rows.append(AnyView(Fact("UTM \(g.zone)", g.written()))) }
        rows.append(AnyView(Fact("EPSG:3857", Grid("", e, n).written())))
        rows.append(AnyView(Fact(string(.tile), "\(Mercator.tile(point, zoom))")))
        rows.append(AnyView(Fact(string(.ground_resolution), string(.per_pixel, decimal(Mercator.metersPerPixel(point.lat, Double(zoom)), zoom > 12 ? 2 : 0), zoom))))
        if let declination { rows.append(AnyView(Fact(string(.declination), "\(decimal(abs(declination), 1))° \(compass(declination >= 0 ? 90.0 : 270.0))"))) }
        rows.append(AnyView(Fact(string(.sun), {
            if let rise = sun.rise, let set = sun.set { return "\(format.time(rise)) – \(format.time(set))" }
            return string(sun.alwaysUp ? .sun_up : .sun_down)
        }())))
        return FactSheet(string(.coordinates), rows: rows) {
            DiscButton(Icons.Copy, string(.copy), ground: .clear, ink: t.soft) { copy(model, point.decimal()) }
        }
    }
}

// ----- Where the person is -----

struct HereHead: View {
    let model: AppModel
    let p: HerePanel
    @Environment(\.tints) private var t

    var body: some View {
        let best = p.found?.best
        let title = string(.my_position)
        TitleHead(title, best?.where?.homely(best?.address.country, best?.address.countryCode)) { model.back() } more: {
            if let f = model.fix.value { DiscButton(Icons.Share, string(.share), ink: t.soft) { model.share(best?.name ?? title, f.position) } }
        }
    }
}

struct HereBody: View {
    let model: AppModel
    let p: HerePanel
    let fix: Fix?
    let parked: Bool
    let padding: EdgeInsets

    var body: some View {
        let format = model.graph.format
        if let fix {
            LazyColumn(padding) {
                WeightedRow(spacing: 8) {
                    ActionButton(Icons.Search, string(.nearby), primary: true) { model.openSearch() }
                    ActionButton(Icons.Parking, string(parked ? .forget : .park_here)) { model.park(fix.position, p.found?.best.where) }
                    ActionButton(Icons.Plus, string(.save)) { model.keepHere(fix.position, p.found) }
                    ActionButton(Icons.Past, string(.history_short)) { model.openTimeline() }
                }
                .padding(.horizontal, 14)
                .padding(.vertical, 4)
                Cells(cells: {
                    var cells: [(String, AnyView)] = []
                    if let a = fix.accuracyM { cells.append((string(.accuracy), AnyView(Text(verbatim: "±\u{00A0}\(format.distance(a))").style(Type.strong).lineLimit(1)))) }
                    if let a = fix.altitudeM { cells.append((string(.elevation), AnyView(Text(format.elevation(a).description).style(Type.strong).lineLimit(1)))) }
                    if let v = fix.speed { cells.append((string(.speed), AnyView(Text(format.speed(v).description).style(Type.strong).lineLimit(1)))) }
                    if let h = fix.course ?? model.graph.location.heading.value { cells.append((string(.heading), AnyView(Text("\(h.roundToInt() % 360)° \(compass(h))").style(Type.strong).lineLimit(1)))) }
                    return cells
                }())
                LiveRows(model: model, s: model.settings.value)
                PointTools(model: model, point: fix.position, name: nil)
                TopoAsk(model: model, questions: [string(.ask_try_here), string(.ask_q_bike_near)])
                if let f = p.found {
                    AddressFacts(model: model, found: f, point: p.at ?? fix.position)
                } else if let failure = p.failure {
                    Notice(string(Words.failureText(failure)), icon: Icons.Offline).padding(.top, 14)
                }
                if p.looking { AroundFacts(model: model, info: p.info) }
                CoordinateFacts(model: model, point: fix.position, mine: true)
                Signal(model: model, fix: fix)
            }
        } else {
            Notice(string(.waiting_position), icon: Icons.Target).padding(.top, 6)
        }
    }
}

/// Where the position comes from, and how fresh it is. The system does not tell which satellites it used.
private struct Signal: View {
    let model: AppModel
    let fix: Fix

    var body: some View {
        let format = model.graph.format
        TimelineView(.periodic(from: .now, by: 1)) { _ in
            let age = max(0, (elapsedRealtime() - fix.elapsedMs) / 1000)
            var rows: [AnyView] = [
                AnyView(Fact(string(.source), string(fix.provider == "gps" ? .source_gps : fix.provider == "network" ? .source_network : .source_fused))),
                AnyView(Fact(string(.age), age < 3 ? string(.just_now) : string(.seconds_ago, age))),
            ]
            if let a = fix.altitudeAccuracyM { rows.append(AnyView(Fact(string(.accuracy_height), "±\u{00A0}\(format.elevation(a))"))) }
            return FactSheet(string(.signal), rows: rows)
        }
    }
}
