import SwiftUI

/// The title of a panel with its close button, and what else goes there.
struct TitleHead<More: View>: View {
    let title: String
    let under: String?
    let onClose: () -> Void
    @ViewBuilder let more: () -> More
    @Environment(\.tints) private var t

    init(_ title: String, _ under: String?, onClose: @escaping () -> Void, @ViewBuilder more: @escaping () -> More = { EmptyView() }) {
        self.title = title
        self.under = under
        self.onClose = onClose
        self.more = more
    }

    var body: some View {
        HStack(alignment: .top, spacing: 0) {
            VStack(alignment: .leading, spacing: 0) {
                Text(title).style(Type.title).lineLimit(2).truncationMode(.tail)
                if let under { Text(under).style(Type.body).foregroundStyle(t.soft).lineLimit(2).truncationMode(.tail) }
            }
            .padding(.top, 6)
            .frame(maxWidth: .infinity, alignment: .leading)
            more()
            DiscButton(Icons.Close, string(.close), ink: t.soft, action: onClose)
        }
        .padding(.leading, 18)
        .padding(.trailing, 8)
        .padding(.bottom, 8)
    }
}

// ----- Results -----

struct ResultsHead: View {
    let model: AppModel
    let p: ResultsPanel

    var body: some View {
        let title = switch p.query {
        case .Text(let text): text
        case .Of(let category): string(category.label)
        }
        VStack(spacing: 0) {
            TitleHead(title, nil) { model.back() }
            ScrollView(.horizontal) {
                HStack(spacing: 8) {
                    Choice(string(.open_now), on: p.openNow, icon: Icons.Clock) { p.openNow.toggle() }
                }
                .padding(.horizontal, 18)
            }
            .scrollIndicators(.hidden)
            .padding(.bottom, 8)
        }
    }
}

struct ResultsBody: View {
    let model: AppModel
    let p: ResultsPanel
    let padding: EdgeInsets

    var body: some View {
        if let result = p.result {
            let shown = model.visible(p)
            LazyColumn(padding) {
                if shown.isEmpty {
                    if result.waiting {
                        WaitingRows(count: 4)
                    } else if let failure = result.failure {
                        Notice(string(Words.failureText(failure)), icon: Icons.Offline, action: string(.retry)) { model.searchHere(p) }.padding(.top, 8)
                    } else {
                        let none = p.openNow && !result.places.isEmpty
                        Notice(string(none ? .none_open : .nothing_found), icon: Icons.Search, action: none ? string(.show_all) : nil) { p.openNow = false }.padding(.top, 8)
                    }
                }
                ForEach(shown, id: \.self) { f in FoundRow(model: model, found: f) { model.openFound(f, p.purpose) } }
                if !shown.isEmpty && !result.waiting { Asked(result: result) }
            }
            .animation(.easeInOut(duration: 0.25), value: shown)
        } else {
            WaitingRows(count: 6)
        }
    }
}

/// Which services answered a search, and which did not.
private struct Asked: View {
    let result: SearchResult
    @Environment(\.tints) private var t

    var body: some View {
        let answers = result.answers
        let gave = answers.filter { if case .Gave = $0.reply { true } else { false } }.map(\.service)
        let failed = answers.compactMap { a -> String? in
            guard case .Failed(let failure) = a.reply else { return nil }
            return "\(a.service.label) : \(string(Words.failureText(failure)))"
        }
        HStack(spacing: 10) {
            Stripes(Set(gave), described: false)
            Text(([string(.answered_by, gave.map(\.label).joined(separator: ", "))] + failed).joined(separator: "\n")).style(Type.small).foregroundStyle(t.soft)
        }
        .padding(.horizontal, 18)
        .padding(.vertical, 14)
        .frame(maxWidth: .infinity, alignment: .leading)
    }
}

/// A found place in a list: what it is, how far, whether it is open, and who knows it.
struct FoundRow: View {
    let model: AppModel
    let found: Found
    var marked = true
    let onClick: () -> Void
    @Environment(\.tints) private var t

    init(model: AppModel, found: Found, marked: Bool = true, onClick: @escaping () -> Void) {
        self.model = model
        self.found = found
        self.marked = marked
        self.onClick = onClick
    }

    var body: some View {
        let place = found.best
        let away = model.graph.location.distanceTo(place.position).map { model.graph.format.distance($0).description }
        let what = place.kind.isAddress ? (place.kind == .Area ? place.fullAddress?.dropping(prefix: "\(place.name), ") : place.address.town) : place.category ?? place.where
        ListRow(place.name, action: onClick, under: {
            Under([away, what?.capitalizedFirst].compactMap { $0 }.joined(separator: " · "))
            if let hours = place.hours { HoursLine(hours: hours) }
        }, lead: {
            IconDisc(Icons.of(place.kind), ground: place.kind.isAddress ? t.fill : t.action, ink: place.kind.isAddress ? t.tint : t.onAction)
        }, trailing: {
            if marked && !found.by.isEmpty { Stripes(found.services) }
        })
    }
}

/// `Open · closes at 19:30`, in the color of the state.
struct HoursLine: View {
    let hours: OpeningHours
    var style = Type.small
    @Environment(\.tints) private var t

    var body: some View {
        let (state, rest, color) = statusWords(hours, t)
        HStack(spacing: 0) {
            Text(state).style(style.weighing(Type.label.weight)).foregroundStyle(color).lineLimit(1).fixedSize()
            if let rest { Text(" · \(rest)").style(style).foregroundStyle(t.soft).lineLimit(1).truncationMode(.tail) }
        }
    }
}

@MainActor
private func statusWords(_ hours: OpeningHours, _ t: Tints) -> (String, String?, Color) {
    switch hours.status(.now()) {
    case .Always:
        (string(.open), string(.always_open), t.open)
    case .Open(let at, let minutesLeft):
        minutesLeft <= 45 ? (string(.closes_soon), string(.until, at.text), t.late) : (string(.open), string(.until, at.text), t.open)
    case .Closed(let at, let inDays):
        (string(.closed), at.map { inDays == 0 ? string(.opens_at, $0.text) : string(.opens_on, dayName($0), $0.text) }, t.closed)
    }
}

private func dayName(_ at: DayTime) -> String { DayOfWeek.of(at.day).name(Locale.current) }

// ----- A place -----

struct PlaceHead: View {
    let model: AppModel
    let p: PlacePanel
    @Environment(\.tints) private var t

    var body: some View {
        let place = p.found.best
        let under = p.pinned || place.kind.isAddress ? place.address.town ?? place.fullAddress : [place.category?.capitalizedFirst, place.address.area].compactMap { $0 }.joined(separator: " · ").orNil
        TitleHead(place.name, under, onClose: { model.back() }) {
            DiscButton(Icons.Share, string(.share), ink: t.soft) { model.sharePlace(p.found) }
        }
    }
}

struct PlaceBody: View {
    let model: AppModel
    let p: PlacePanel
    let saved: SavedPlace?
    let technical: Bool
    let mode: TravelMode
    let padding: EdgeInsets

    var body: some View {
        let place = p.found.best
        let facts = p.found.by.isEmpty ? nil : Facts(p.found.by)
        let gone = p.extras?.closedForGood == true || p.opinions.values.contains { $0.value??.closed == true }
        let photos = (p.extras?.photos).flatMap { $0.isEmpty ? nil : $0 } ?? p.opinions.values.flatMap { $0.value??.photos ?? [] }
        ScrollViewReader { list in
        LazyColumn(padding) {
            WeightedRow(spacing: 8) {
                let eta = p.eta
                ActionButton(Icons.of(eta?.first ?? mode), eta.map { Format.duration($0.second) } ?? string(.directions), primary: true, weight: 1.35, described: eta.map { "\(string(.directions)), \(Format.duration($0.second))" }) {
                    model.directionsTo(place, eta?.first == .Walk ? .Walk : mode)
                }
                if let phone = place.phone { ActionButton(Icons.Phone, string(.call)) { dial(phone) } }
                if let site = place.website { ActionButton(Icons.Globe, string(.website)) { browse(site) } }
                ActionButton(saved != nil ? Icons.Star : Icons.Plus, string(saved != nil ? .saved : .save)) { model.toggleSaved(p) }
            }
            .padding(.horizontal, 14)
            .padding(.vertical, 4)
            if gone { Notice(string(.closed_for_good), icon: Icons.Warning).padding(.top, 10) }
            AtAGlance(model: model, p: p, facts: facts) { withAnimation(.easeOut(duration: 0.3)) { list.scrollTo("reviews", anchor: .top) } }
            if !photos.isEmpty { Photos(model: model, urls: photos) }
            if let hours = facts?.hours { Hours(verdict: hours) }
            let name = place.name
            TopoAsk(model: model, questions: p.pinned ? [string(.ask_q_point, name), string(.ask_q_way, name)]
                // The hours shown just above need no question.
                : [string(facts?.hours != nil ? .ask_q_similar : .ask_q_hours, name), string(.ask_q_way, name), string(.ask_q_around, name)])
                .padding(.top, 4)
            if p.pinned || place.kind.isAddress {
                PointTools(model: model, point: place.position, name: place.name)
                if p.found.by.isEmpty && p.checking {
                    WaitingRows(count: 2).padding(.top, 14)
                } else {
                    AddressFacts(model: model, found: p.found, point: place.position)
                }
                if !p.found.by.isEmpty { Compare(model: model, p: p) }
                AroundFacts(model: model, info: p.info)
                CoordinateFacts(model: model, point: place.position, mine: false)
            } else {
                Details(model: model, p: p, facts: facts, technical: technical)
            }
            if !p.opinions.isEmpty { ReviewsBlock(model: model, p: p).id("reviews") }
            if let busy = p.extras?.busy[ZonedDateTime.now().dayOfWeek.value] { Crowds(hours: busy) }
            if let x = p.extras, !x.attributes.isEmpty { Attributes(x: x) }
            if !p.checking && p.found.by.isEmpty, let failure = p.failure { Notice(string(Words.failureText(failure)), icon: Icons.Offline).padding(.top, 12) }
        }
        }
    }
}

/// The country the phone is set to, whatever language the app speaks; empty when it is set to none.
func homeCountry() -> String { Locale.current.region?.identifier ?? "" }

extension String {
    /// An address without its country, when that is the one the phone is set to.
    func homely(_ country: String?, _ code: String?) -> String {
        if let country, code == homeCountry() { return dropping(suffix: ", \(country)") }
        return self
    }

    /// A number as it is dialled where the phone is: `01 99 00 12 34` rather than `+33 1 99 00 12 34` in France.
    func dialled() -> String {
        let digits = filter { $0.isASCII && ($0.isNumber || $0 == "+") }
        if homeCountry() == "FR" && digits.hasPrefix("+33") && digits.count == 12 { return Array("0" + digits.dropFirst(3)).chunked(2).map { String($0) }.joined(separator: " ") }
        return self
    }

    /// A site's address, with its scheme.
    func web() -> URL? { URL(string: hasPrefix("http://") || hasPrefix("https://") ? self : "https://\(self)") }
}

/// Calls a number.
@MainActor
func dial(_ phone: String) {
    if let url = URL(string: "tel:\(phone.filter { $0.isASCII && ($0.isNumber || $0 == "+") })") { UIApplication.shared.open(url) }
}

/// Opens a site.
@MainActor
func browse(_ site: String) {
    if let url = site.web() { UIApplication.shared.open(url) }
}

/// The facts read at a glance, side by side: hours, rating, price, distance, and who stands behind the place.
private struct AtAGlance: View {
    let model: AppModel
    let p: PlacePanel
    let facts: Facts?
    let onReviews: () -> Void
    @Environment(\.tints) private var t

    var body: some View {
        let place = p.found.best
        let rated = p.rating
        let rating = rated?.first ?? p.extras?.rating ?? place.rating
        var cells: [(String, AnyView)] = []
        if let hours = place.hours {
            let (state, _, color) = statusWords(hours, t)
            cells.append((string(.hours), AnyView(Text(state).style(Type.strong).foregroundStyle(color).lineLimit(1))))
        }
        if let rating {
            cells.append((string(.rating), AnyView(HStack(spacing: 0) {
                IconView(Icons.Star, 16, t.text).padding(.trailing, 4)
                Text(String(format: "%.1f", locale: model.graph.locale, rating)).style(Type.strong)
                if let rated { Text(" (\(rated.second.formatted(.number.locale(model.graph.locale))))").style(Type.small).foregroundStyle(t.soft) }
            })))
        }
        if let price = place.price { cells.append((string(.price), AnyView(Text(price.replacingOccurrences(of: "$", with: "€")).style(Type.strong)))) }
        if let d = model.graph.location.distanceTo(place.position) {
            cells.append((string(.distance), AnyView(Text(model.graph.format.distance(d).description).style(Type.strong).lineLimit(1))))
        }
        if p.checking || !p.found.by.isEmpty {
            let agree = facts?.position?.agree ?? p.found.services
            let differ = p.checking ? [] : Set(facts?.position?.differ.keys ?? [:].keys)
            cells.append((string(.sources), AnyView(LiveStripes(heard: p.heard, agree: agree, differ: differ, checking: p.checking))))
        }
        var links: [String: () -> Void] = [:]
        if !p.checking { links[string(.sources)] = { model.openSources(p) } }
        if rated != nil { links[string(.rating)] = onReviews }
        return Cells(cells: cells, links: links)
    }
}

/// A few figures side by side, each under its name. `links`: those that lead somewhere.
struct Cells: View {
    let cells: [(String, AnyView)]
    var links: [String: () -> Void] = [:]
    @Environment(\.tints) private var t

    var body: some View {
        if !cells.isEmpty {
            ScrollView(.horizontal) {
                HStack(spacing: 0) {
                    ForEach(cells.indices, id: \.self) { i in
                        if i > 0 { Rectangle().fill(t.line).frame(width: 1).frame(maxHeight: .infinity).scaleEffect(y: 0.7).padding(.horizontal, 14) }
                        VStack(alignment: .leading, spacing: 0) {
                            Text(cells[i].0).style(Type.small).foregroundStyle(t.soft).lineLimit(1)
                            cells[i].1.frame(minHeight: 24, alignment: .leading)
                        }
                        .modifier(Tappable(shape: .badge, action: links[cells[i].0]))
                    }
                }
                .fixedSize(horizontal: false, vertical: true)
                .padding(.horizontal, 18)
            }
            .scrollIndicators(.hidden)
            .padding(.top, 12)
        }
    }
}

private struct Photos: View {
    let model: AppModel
    let urls: [String]
    @State private var missing = Set<String>()

    var body: some View {
        let shown = urls.filter { !missing.contains($0) }.take(12)
        if !shown.isEmpty {
            ScrollView(.horizontal) {
                LazyHStack(spacing: 8) {
                    ForEach(shown, id: \.self) { url in Photo(model: model, url: url) { missing.insert(url) } }
                }
                .padding(.horizontal, 18)
            }
            .scrollIndicators(.hidden)
            .padding(.top, 14)
        }
    }
}

private struct Photo: View {
    let model: AppModel
    let url: String
    let onMissing: () -> Void
    @State private var image: UIImage?
    @Environment(\.tints) private var t
    @Environment(\.displayScale) private var scale

    var body: some View {
        ZStack {
            if let image { Image(uiImage: image).resizable().scaledToFill() }
        }
        .frame(width: 150, height: 176)
        .background(t.fill)
        .clipShape(.group)
        .accessibilityElement()
        .accessibilityLabel(string(.photo))
        .task(id: url) {
            if let cached = model.graph.images.cached(url) {
                image = cached
                return
            }
            if let loaded = await model.graph.images.load(url, Int(176 * scale)) { image = loaded } else { onMissing() }
        }
    }
}

/// A group of lines on a quiet ground.
private struct Grouped<Content: View>: View {
    @ViewBuilder let content: () -> Content
    @Environment(\.tints) private var t

    var body: some View {
        VStack(spacing: 0) { content() }
            .frame(maxWidth: .infinity)
            .background(t.fill)
            .clipShape(.group)
            .padding(.horizontal, 14)
            .padding(.top, 14)
    }
}

private struct Hours: View {
    let verdict: Verdict<OpeningHours>
    @State private var open = false
    @Environment(\.tints) private var t

    var body: some View {
        let hours = verdict.value
        Grouped {
            VStack(alignment: .leading, spacing: 0) {
                HStack(spacing: 0) {
                    VStack(alignment: .leading, spacing: 0) {
                        Text(string(.hours)).style(Type.small).foregroundStyle(t.soft)
                        HoursLine(hours: hours, style: Type.row)
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                    Stripes(verdict.agree, differ: Set(verdict.differ.keys))
                    IconView(open ? Icons.Up : Icons.Down, 18, t.soft).padding(.leading, 10).accessibilityLabel(string(open ? .less : .more))
                }
                if open {
                    let today = ZonedDateTime.now().dayOfWeek
                    VStack(spacing: 0) {
                        ForEach(DayOfWeek.allCases, id: \.self) { day in Week(day: day, hours: hours, today: today == day) }
                        ForEach(Service.allCases.filter { verdict.differ[$0] != nil }, id: \.self) { service in
                            let other = verdict.differ[service]!
                            HStack(alignment: .top) {
                                Text(string(.says_otherwise, service.label)).style(Type.small).foregroundStyle(t.late)
                                Spacer(minLength: 8)
                                Text(other.ranges(today).joined(separator: "\n").orNil ?? (other.always ? string(.always_open) : string(.closed))).style(Type.figures).foregroundStyle(t.late).multilineTextAlignment(.trailing)
                            }
                            .padding(.top, 10)
                        }
                    }
                    .padding(.top, 10)
                    .transition(.opacity)
                }
            }
            .padding(.horizontal, 16)
            .padding(.vertical, 13)
            .clipped()
            .tap(shape: .group) { withAnimation(.easeInOut(duration: 0.25)) { open.toggle() } }
        }
    }
}

private struct Week: View {
    let day: DayOfWeek
    let hours: OpeningHours
    let today: Bool

    var body: some View {
        let style = Type.figures.weighing(today ? Type.strong.weight : Type.figures.weight)
        HStack(alignment: .top) {
            Text(day.name(Locale.current).capitalizedFirst).style(style)
            Spacer(minLength: 8)
            Text(hours.always ? string(.always_open) : hours.ranges(day).joined(separator: "\n").orNil ?? string(.closed)).style(style).multilineTextAlignment(.trailing)
        }
        .padding(.vertical, 3)
    }
}

private struct Details: View {
    let model: AppModel
    let p: PlacePanel
    let facts: Facts?
    let technical: Bool
    @Environment(\.tints) private var t

    var body: some View {
        let place = p.found.best
        var rows: [AnyView] = []
        if let at = place.where?.homely(place.address.country, place.address.countryCode) {
            rows.append(AnyView(DetailRow(string(.address), at, mark: { if let v = facts?.address { Stripes(v.agree, differ: Set(v.differ.keys)) } }) { copy(model, at) }))
        }
        if let phone = place.phone {
            rows.append(AnyView(DetailRow(string(.phone), phone.dialled(), mark: { if let v = facts?.phone { Stripes(v.agree, differ: Set(v.differ.keys)) } }) { dial(phone) }))
        }
        if let site = place.website {
            rows.append(AnyView(DetailRow(string(.website), Agreement.host(site) ?? site, mark: { if let v = facts?.website { Stripes(v.agree, differ: Set(v.differ.keys)) } }) { browse(site) }))
        }
        if technical {
            rows.append(AnyView(DetailRow(string(.coordinates), place.position.decimal(), mark: { EmptyView() }) { copy(model, place.position.decimal()) }))
            if let e = p.elevation { rows.append(AnyView(DetailRow(string(.elevation), model.graph.format.elevation(e).description, mark: { EmptyView() }, onClick: nil))) }
            rows.append(AnyView(DetailRow(string(.about_point), string(.about_point_more), mark: { IconView(Icons.Forward, 14, t.soft) }) { model.dropPin(place.position, nil) }))
        }
        return VStack(spacing: 0) {
            Grouped {
                ForEach(rows.indices, id: \.self) { i in
                    if i > 0 { Rule(start: 16, end: 0) }
                    rows[i]
                }
            }
            if !p.found.by.isEmpty || p.checking { Compare(model: model, p: p) }
        }
    }
}

/// Puts a text on the clipboard, and says so: the system does not.
@MainActor
func copy(_ model: AppModel, _ text: String) {
    UIPasteboard.general.string = text
    model.message = string(.copied)
}

/// The way to what each service says.
private struct Compare: View {
    let model: AppModel
    let p: PlacePanel
    @Environment(\.tints) private var t

    var body: some View {
        HStack(spacing: 8) {
            Text(string(p.checking ? .checking : .compare_sources)).style(Type.small).foregroundStyle(p.checking ? t.soft : t.tint).frame(maxWidth: .infinity, alignment: .leading)
            if !p.checking { IconView(Icons.Forward, 14, t.soft) }
        }
        .frame(minHeight: 48)
        .tap(shape: .badge, enabled: !p.checking) { model.openSources(p) }
        .padding(.leading, 18)
        .padding(.trailing, 10)
        .padding(.top, 4)
    }
}

private struct DetailRow<Mark: View>: View {
    let label: String
    let value: String
    @ViewBuilder let mark: () -> Mark
    let onClick: (() -> Void)?
    @Environment(\.tints) private var t

    init(_ label: String, _ value: String, @ViewBuilder mark: @escaping () -> Mark, onClick: (() -> Void)?) {
        self.label = label
        self.value = value
        self.mark = mark
        self.onClick = onClick
    }

    var body: some View {
        HStack(spacing: 0) {
            VStack(alignment: .leading, spacing: 0) {
                Text(label).style(Type.small).foregroundStyle(t.soft)
                Text(value).style(Type.row)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            mark()
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 10)
        .modifier(Tappable(shape: Rectangle(), action: onClick))
    }
}

private struct Crowds: View {
    let hours: [Int]

    var body: some View {
        let words = [string(.crowd_quiet), string(.crowd_some), string(.crowd_busy), string(.crowd_very)]
        VStack(alignment: .leading, spacing: 0) {
            Text(string(.crowds)).style(Type.heading)
            CrowdChart(hours: hours, now: ZonedDateTime.now().hour) { words[($0 / 26).clamped(0, 3)] }.padding(.top, 4)
        }
        .padding(.horizontal, 18)
        .padding(.top, 18)
        .frame(maxWidth: .infinity, alignment: .leading)
    }
}

/// What Mapbox's records say is true of a place, those worth knowing before going.
private struct Attributes: View {
    let x: PlaceExtras
    @Environment(\.tints) private var t

    private static let known: [(String, Icon, Texts)] = [
        ("lgbtq_friendly", Icons.Rainbow, .attr_lgbtq),
        ("accommodation_wheelchair_accessible_entrance", Icons.Wheelchair, .attr_wheelchair),
        ("feature_outdoor_seating", Icons.Outdoor, .attr_outdoor),
        ("offering_vegan_options", Icons.Vegetable, .attr_vegan),
        ("offering_vegetarian_options", Icons.Vegetable, .attr_vegetarian),
        ("feature_wi_fi", Icons.Wifi, .attr_wifi),
        ("service_takeout", Icons.Takeaway, .attr_takeaway),
        ("dog_friendly", Icons.Dog, .attr_dogs),
        ("environment_quiet", Icons.Calm, .attr_quiet),
        ("feature_unisex_restroom", Icons.Family, .attr_unisex),
        ("payment_type_mobile_nfc", Icons.Money, .attr_contactless),
    ]

    var body: some View {
        let shown = Attributes.known.filter { x.attributes.contains($0.0) }
        if !shown.isEmpty {
            Flow(spacing: 14, lines: 10) {
                ForEach(shown, id: \.0) { _, icon, label in
                    HStack(spacing: 0) {
                        IconView(icon, 18, t.tint).padding(.trailing, 6)
                        Text(string(label)).style(Type.small)
                    }
                }
            }
            .padding(.horizontal, 18)
            .padding(.top, 18)
            .frame(maxWidth: .infinity, alignment: .leading)
        }
    }
}

// ----- Who says what -----

struct SourcesBody: View {
    let model: AppModel
    let p: SourcesPanel
    let padding: EdgeInsets
    @Environment(\.tints) private var t

    var body: some View {
        let found = p.place.found
        let facts = Facts(found.by)
        let asked = model.graph.places.asked
        let today = ZonedDateTime.now().dayOfWeek
        LazyColumn(padding) {
            HStack(spacing: 12) {
                Stripes(Set(Service.allCases), width: 34, height: 27, described: false)
                Text(string(.stripes_explained)).style(Type.small).foregroundStyle(t.soft)
            }
            .padding(.horizontal, 18)
            .padding(.vertical, 4)
            .frame(maxWidth: .infinity, alignment: .leading)
            if let v = facts.address { Said(string(.address), v, asked) { $0 } }
            if let v = facts.position {
                Said(string(.position), v, asked) { $0.decimal() }
                if found.by.count > 1 {
                    Text(string(.spread, Agreement.spread(found.by.values.map(\.position)))).style(Type.small).foregroundStyle(t.soft).padding(.horizontal, 18).frame(maxWidth: .infinity, alignment: .leading)
                }
            }
            if let v = facts.hours { Said(string(.hours_today), v, asked) { h in h.always ? string(.always_open) : h.ranges(today).joined(separator: ", ").orNil ?? string(.closed) } }
            if let v = facts.phone { Said(string(.phone), v, asked) { $0.dialled() } }
            if let v = facts.website { Said(string(.website), v, asked) { Agreement.host($0) ?? $0 } }
            Heading(string(.name)).padding(.top, 14)
            ForEach(Service.allCases.filter(asked.contains), id: \.self) { s in Saying(service: s, text: found.by[s]?.name, agrees: nil) }
        }
    }
}

private struct Said<T: Hashable>: View {
    let title: String
    let verdict: Verdict<T>
    let asked: Set<Service>
    let words: (T) -> String

    init(_ title: String, _ verdict: Verdict<T>, _ asked: Set<Service>, _ words: @escaping (T) -> String) {
        self.title = title
        self.verdict = verdict
        self.asked = asked
        self.words = words
    }

    var body: some View {
        let kept = words(verdict.value)
        VStack(spacing: 0) {
            Heading(title) { Stripes(verdict.agree, differ: Set(verdict.differ.keys)) }.padding(.top, 14)
            ForEach(Service.allCases.filter(asked.contains), id: \.self) { s in
                Saying(service: s, text: verdict.agree.contains(s) ? kept : verdict.differ[s].map(words), agrees: verdict.agree.contains(s))
            }
        }
    }
}

private struct Saying: View {
    let service: Service
    let text: String?
    let agrees: Bool?
    @Environment(\.tints) private var t

    var body: some View {
        HStack(spacing: 10) {
            Stripes(text != nil ? [service] : [], described: false)
            Text(service.label).style(Type.label).frame(width: 70, alignment: .leading)
            Text(text ?? string(.no_answer)).style(Type.small).foregroundStyle(text == nil ? t.soft : agrees == false ? t.late : t.text).frame(maxWidth: .infinity, alignment: .leading)
        }
        .padding(.horizontal, 18)
        .padding(.vertical, 5)
    }
}
