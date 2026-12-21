import SwiftUI

/// The first row of the card at rest: where to ask, and the way to one's own things.
struct HomeHead: View {
    let model: AppModel
    let onVoice: () -> Void
    @Environment(\.tints) private var t

    var body: some View {
        HStack(spacing: 8) {
            HStack(spacing: 10) {
                IconView(Icons.Search, 21, t.soft)
                Text(string(.search_hint)).style(Type.row.weighing(Type.body.weight)).foregroundStyle(t.soft).frame(maxWidth: .infinity, alignment: .leading)
                DiscButton(Icons.Mic, string(.speak), ground: .clear, ink: t.soft, size: 42, action: onVoice)
            }
            .padding(.leading, 16)
            .frame(height: 50)
            .background(t.fill, in: Capsule())
            .tap(shape: Capsule()) { model.openSearch() }
            MeDisc(picture: nil).frame(width: 48, height: 48).tap(shape: Circle()) { model.openSettings() }.accessibilityLabel(string(.yours))
        }
        .padding(.leading, 14)
        .padding(.trailing, 10)
        .padding(.bottom, 4)
    }
}

struct HomeBody: View {
    let model: AppModel
    let home: HomePanel
    let padding: EdgeInsets
    let onAllow: () -> Void

    var body: some View {
        let saved = model.saved.value
        let recents = model.recents.value
        let settings = model.settings.value
        LazyColumn(padding) {
            // An empty map says nothing of why it is empty.
            if model.graph.styles.none {
                Notice(string(model.graph.styles.starts ? .map_no_key : .map_no_token), icon: Icons.Key, action: model.graph.ownKeys != nil ? string(.keys) : nil) { model.openKeys() }.padding(.top, 6)
            }
            SharingRow(model: model).padding(.top, 6)
            if settings.history && settings.yearHidden < yearToTell() && yearInSeason() { YearRow(model: model) { model.graph.settings.change { $0.copy { $0.yearHidden = yearToTell() } } } }
            Heading(string(.favorites), action: { model.openSavedList() }).padding(.top, 6)
            Favorites(model: model, home: home, saved: saved)
            if model.permission.value == .None {
                Notice(string(.allow_location), icon: Icons.Target, action: string(.allow), onAction: onAllow).padding(.top, 18)
            } else {
                NearbyBoard(model: model, home: home)
                RentalsNearby(model: model, home: home)
            }
            if !recents.isEmpty {
                Heading(string(.recents)).padding(.top, 16)
                ForEach(recents.take(6), id: \.at) { r in RecentRow(model: model, r: r, purpose: .Find) }
            }
        }
    }
}

/// The next departures of the nearest stop.
private struct NearbyBoard: View {
    let model: AppModel
    let home: HomePanel
    @Environment(\.tints) private var t

    var body: some View {
        switch home.board {
        case .Busy?:
            VStack(alignment: .leading, spacing: 0) {
                Waiting(width: 180, height: 20).padding(.horizontal, 18)
                Spacer().frame(height: 8)
                WaitingRows(count: 3)
            }
            .padding(.top, 18)
        case .Failed(let failure)?:
            Notice(string(.departures_failed, model.graph.words.failure(failure)), icon: Icons.Tram).padding(.top, 18)
        case .Ready(let board?)?:
            TimelineView(.periodic(from: .now, by: 10)) { _ in
                let now = Instant.now()
                // The lines that leave first.
                let soon = Array(board.lines.compactMap { l in l.next.first { $0.time >= now }.map { Pair(l, $0.time) } }.sorted { $0.second < $1.second }.prefix(4).map(\.first))
                VStack(spacing: 0) {
                    Heading(board.stop, action: { model.openStop(board.stop, board.position, board.stopId, board.lines.first?.kind ?? .Bus) }) {
                        Text([model.graph.location.distanceTo(board.position).map { model.graph.format.distance($0).description }, home.asked.map { age($0, now) }].compactMap { $0 }.joined(separator: " · "))
                            .style(Type.small)
                            .foregroundStyle(t.soft)
                    }
                    ForEach(Array(soon.enumerated()), id: \.offset) { i, l in
                        LineRow(model: model, l: l, now: now) { model.openStop(board.stop, board.position, board.stopId, l.kind ?? .Bus) }
                        if i < soon.count - 1 { Rule(start: 70) }
                    }
                }
                .padding(.top, 16)
            }
        default:
            EmptyView()
        }
    }
}

private struct Favorites: View {
    let model: AppModel
    let home: HomePanel
    let saved: [SavedPlace]
    @Environment(\.tints) private var t

    private func under(_ p: SavedPlace) -> String? { home.times[p.id].map { $0 == 0 ? string(.you_are_here) : Format.duration($0) } }

    var body: some View {
        let house = saved.first { $0.role == .Home }
        let work = saved.first { $0.role == .Work }
        ScrollView(.horizontal) {
            LazyHStack(spacing: 0) {
                Favorite(icon: Icons.Home, name: string(.home), under: house.flatMap(under) ?? (house == nil ? string(.add) : nil), ground: house == nil ? t.fill : t.look(.Home).ground, ink: house == nil ? t.tint : t.look(.Home).ink) {
                    if let house { model.openSaved(house) } else { model.openSearch(.Keep(.Home)) }
                }
                Favorite(icon: Icons.Work, name: string(.work), under: work.flatMap(under) ?? (work == nil ? string(.add) : nil), ground: work == nil ? t.fill : t.look(.Work).ground, ink: work == nil ? t.tint : t.look(.Work).ink) {
                    if let work { model.openSaved(work) } else { model.openSearch(.Keep(.Work)) }
                }
                if let p = saved.first(where: { $0.role == .Parked }) {
                    Favorite(icon: Icons.Parking, name: string(.parked), under: under(p) ?? p.where?.before(","), ground: t.go, ink: t.onGo) { model.openSaved(p) }
                }
                ForEach(saved.filter { $0.role == .Favorite }.sortedByDescending(\.created).take(12), id: \.id) { p in
                    Favorite(icon: p.kind == .Place || p.kind.isAddress ? Icons.Star : Icons.of(p.kind), name: p.name, under: under(p), ground: t.go, ink: t.onGo) { model.openSaved(p) }
                }
                Favorite(icon: Icons.Plus, name: string(.new_favorite), under: nil, ground: t.fill, ink: t.tint) { model.openSearch() }
            }
            .padding(.horizontal, 10)
        }
        .scrollIndicators(.hidden)
    }
}

private struct Favorite: View {
    let icon: Icon
    let name: String
    let under: String?
    let ground: Color
    let ink: Color
    let onClick: () -> Void
    @Environment(\.tints) private var t

    var body: some View {
        VStack(spacing: 0) {
            IconView(icon, 29, ink).frame(width: 62, height: 62).background(ground, in: Circle())
            Text(name).style(Type.label).lineLimit(1).truncationMode(.tail).multilineTextAlignment(.center).padding(.top, 7)
            Text(under ?? "").style(Type.small).foregroundStyle(t.soft).lineLimit(1)
        }
        .padding(.vertical, 8)
        .padding(.horizontal, 3)
        .frame(width: 88)
        .tap(onClick)
    }
}

struct RecentRow: View {
    let model: AppModel
    let r: Recent
    let purpose: Purpose
    @Environment(\.tints) private var t

    var body: some View {
        ListRow(r.text, onLong: { model.graph.recents.remove(r) }, action: { model.openRecent(r, purpose) }, under: { if let w = r.where { Under(w) } }, lead: { IconDisc(r.kind.map(Icons.of) ?? Icons.Search, ground: t.fill, ink: t.tint) })
    }
}

// ----- Search -----

struct SearchHead: View {
    let model: AppModel
    let p: SearchPanel
    let onVoice: () -> Void
    @FocusState private var focused: Bool
    @Environment(\.tints) private var t

    private var hint: String {
        switch p.purpose {
        case .Find: string(.search_hint)
        case .Keep(let role): string(role == .Home ? .where_home : .where_work)
        case .Stop(let d, let index): string(index == 0 ? .where_from : index == d.stops.count - 1 ? .where_to : .where_stop)
        }
    }

    var body: some View {
        HStack(spacing: 0) {
            HStack(spacing: 10) {
                IconView(Icons.Search, 21, t.soft)
                ZStack(alignment: .leading) {
                    if p.text.isEmpty { Text(hint).style(Type.row.weighing(Type.body.weight)).foregroundStyle(t.soft).lineLimit(1) }
                    TextField("", text: Binding(get: { p.text }, set: { model.type(p, $0) }))
                        .style(Type.row)
                        .foregroundStyle(t.text)
                        .tint(t.tint)
                        .focused($focused)
                        .submitLabel(.search)
                        .textInputAutocapitalization(.sentences)
                        .onSubmit { model.submit(p.text, p.purpose) }
                        .accessibilityLabel(hint)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                if p.text.isEmpty {
                    DiscButton(Icons.Mic, string(.speak), ground: .clear, ink: t.soft, size: 42, action: onVoice)
                } else {
                    DiscButton(Icons.Close, string(.clear), ground: t.line, ink: t.soft, size: 24) { model.type(p, "") }
                }
            }
            .padding(.leading, 16)
            .frame(height: 50)
            .background(t.fill, in: Capsule())
            Text(string(.cancel))
                .style(Type.label.sized(Type.body.size))
                .foregroundStyle(t.tint)
                .padding(.horizontal, 12)
                .padding(.vertical, 15)
                .tap(shape: Capsule()) {
                    hideKeyboard()
                    model.back()
                }
        }
        .padding(.leading, 14)
        .padding(.trailing, 6)
        .padding(.bottom, 8)
        .onAppear { focused = true }
    }
}

struct SearchBody: View {
    let model: AppModel
    let p: SearchPanel
    let saved: [SavedPlace]
    let recents: [Recent]
    let padding: EdgeInsets
    @State private var all = false
    @Environment(\.tints) private var t

    var body: some View {
        let typed = p.text.trimmed
        let q = typed.folded()
        let mine = q.count < 2 ? [] : saved.filter { s in s.name.folded().split(separator: " ").contains { $0.hasPrefix(q) } || s.name.folded().hasPrefix(q) }.take(3)
        LazyColumn(padding) {
            if case .Stop(let d, let index) = p.purpose {
                ListRow(string(.my_position), action: {
                    hideKeyboard()
                    model.back()
                    model.setStop(d, index, RouteStop(name: nil, position: nil))
                }, lead: { IconDisc(Icons.Locate, ground: t.action) })
            }
            let topo = p.purpose == .Find && model.graph.grok.available
            if typed.count < 2 {
                if topo {
                    ListRow(string(.ask_entry), action: {
                        hideKeyboard()
                        model.openAsk()
                    }, under: { Under(string(.ask_entry_about)) }, lead: { IconDisc(Icons.Chat) })
                }
                if p.purpose == .Find {
                    Heading(string(.nearby)) {
                        Text(string(all ? .less : .more)).style(Type.label).foregroundStyle(t.tint).padding(10).tap(shape: Capsule()) { all.toggle() }
                    }
                    .padding(.top, 4)
                    VStack(spacing: 0) {
                        ForEach(Array(Category.allCases.prefix(all ? 16 : 8)).chunked(4), id: \.self) { row in
                            HStack(spacing: 0) {
                                ForEach(row, id: \.self) { c in
                                    VStack(spacing: 0) {
                                        IconDisc(Icons.of(c.kind), size: 54, ground: t.fill, ink: t.tint)
                                        Text(string(c.label)).style(Type.small).lineLimit(1).padding(.top, 6)
                                    }
                                    .padding(.vertical, 9)
                                    .frame(maxWidth: .infinity)
                                    .tap {
                                        hideKeyboard()
                                        model.openCategory(c)
                                    }
                                }
                            }
                        }
                    }
                    .padding(.horizontal, 8)
                }
                if !recents.isEmpty {
                    Heading(string(.recents)) {
                        Text(string(.clear)).style(Type.label).foregroundStyle(t.tint).padding(10).tap(shape: Capsule()) { model.graph.recents.clear() }
                    }
                    .padding(.top, 10)
                    ForEach(recents, id: \.at) { r in RecentRow(model: model, r: r, purpose: p.purpose) }
                }
            } else {
                // A question goes to Topo first; any other text may still be asked of it, at the end.
                let question = topo && Questions.like(typed)
                if question {
                    ListRow(string(.ask_entry), action: {
                        hideKeyboard()
                        model.openAsk(typed)
                    }, under: { Under("« \(typed) »") }, lead: { IconDisc(Icons.Chat) })
                }
                ForEach(mine, id: \.id) { s in
                    ListRow(s.name, action: {
                        hideKeyboard()
                        model.openFound(Found(best: Place(name: s.name, position: s.position, kind: s.kind, service: nil, fullAddress: s.where), by: [:]), p.purpose)
                    }, under: { if let w = s.where { Under(w) } }, lead: { RoleDisc(role: s.role, kind: s.kind) })
                }
                if p.purpose == .Find {
                    ForEach(model.categoriesLike(typed), id: \.self) { c in
                        ListRow(string(c.label), action: {
                            hideKeyboard()
                            model.openCategory(c, p.purpose)
                        }, under: { Under(string(.nearby)) }, lead: { IconDisc(Icons.of(c.kind), ground: t.fill, ink: t.tint) })
                    }
                }
                if p.suggestions.isEmpty && p.busy { WaitingRows(count: 4) }
                ForEach(Array(p.suggestions.enumerated()), id: \.offset) { _, s in
                    switch s {
                    case .OfPlace(let found):
                        FoundRow(model: model, found: found, marked: false) {
                            hideKeyboard()
                            model.choose(s, p.purpose)
                        }
                    case .OfCategory:
                        EmptyView()
                    case .OfText(let title):
                        ListRow(title, action: {
                            hideKeyboard()
                            model.choose(s, p.purpose)
                        }, under: { Under(string(.search_for)) }, lead: { IconDisc(Icons.Search, ground: t.fill, ink: t.tint) })
                    }
                }
                if let f = p.failure { Notice(string(Words.failureText(f)), icon: Icons.Offline).padding(.top, 8) }
                if !p.busy {
                    ListRow(string(.search_all, typed), action: {
                        hideKeyboard()
                        model.submit(typed, p.purpose)
                    }, lead: { IconDisc(Icons.Search, ground: t.action) })
                }
                if topo && !question {
                    ListRow(string(.ask_entry), action: {
                        hideKeyboard()
                        model.openAsk(typed)
                    }, under: { Under("« \(typed) »") }, lead: { IconDisc(Icons.Chat, ground: t.fill, ink: t.tint) })
                }
            }
        }
    }
}
