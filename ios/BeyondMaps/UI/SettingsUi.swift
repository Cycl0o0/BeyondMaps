import SwiftUI

/// A list of the card: its rows one under the other, made as they come into sight.
struct LazyColumn<Content: View>: View {
    let padding: EdgeInsets
    @ViewBuilder let content: () -> Content

    init(_ padding: EdgeInsets, @ViewBuilder content: @escaping () -> Content) {
        self.padding = padding
        self.content = content
    }

    var body: some View {
        ScrollView(.vertical) {
            LazyVStack(alignment: .leading, spacing: 0) { content() }.padding(padding)
        }
        .scrollIndicators(.hidden)
    }
}

// ----- What the map shows -----

struct MapBody: View {
    let model: AppModel
    let padding: EdgeInsets
    @Environment(\.tints) private var t

    var body: some View {
        let s = model.settings.value
        LazyColumn(padding) {
            HStack(spacing: 8) {
                ForEach([(MapView.Explore, Icons.Compass2, Texts.view_explore), (.Drive, Icons.Car, .view_traffic), (.Transit, Icons.Tram, .view_transit), (.Satellite, Icons.Satellite, .view_satellite)], id: \.0) { view, icon, label in
                    let on = s.view == view
                    VStack(spacing: 7) {
                        IconView(icon, 28, on ? t.onAction : t.tint)
                        Text(string(label)).style(Type.label).foregroundStyle(on ? t.onAction : t.text).lineLimit(1).multilineTextAlignment(.center)
                    }
                    .padding(.vertical, 12)
                    .padding(.horizontal, 4)
                    .frame(maxWidth: .infinity, minHeight: 84)
                    .background(on ? t.action : t.fill)
                    .clipShape(RoundedRectangle(cornerRadius: Corners.group))
                    .tap(shape: RoundedRectangle(cornerRadius: Corners.group)) { model.graph.settings.change { $0.copy { $0.view = view } } }
                    .accessibilityAddTraits(on ? .isSelected : [])
                }
            }
            .padding(.horizontal, 14)
            .padding(.vertical, 4)
            // With one map there is nothing to choose.
            if model.graph.styles.offered.count > 1 {
                let drawn = model.graph.styles.shown(s.base)
                Heading(string(.base_map)).padding(.top, 14)
                VStack(spacing: 0) {
                    ForEach(Array(model.graph.styles.offered.enumerated()), id: \.element) { n, base in
                        let i = BaseMap.allCases.firstIndex(of: base)!
                        let lack = model.graph.styles.lack(base)
                        if n > 0 { Rule(start: 56, end: 0) }
                        HStack(spacing: 14) {
                            RoundedRectangle(cornerRadius: 5).fill(t.stripes[i]).frame(width: 26, height: 17).overlay(RoundedRectangle(cornerRadius: 5).stroke(t.line, lineWidth: 1))
                            VStack(alignment: .leading, spacing: 0) {
                                Text(["Mapbox", "HERE", "TomTom", "Esri"][i]).style(Type.row)
                                Text(lack == nil ? ["Standard · 3D", "Berlin", "Street", "ArcGIS Navigation"][i] : string(lack == .Key ? .failure_no_key : lack == .Token ? .base_no_token : .base_no_style))
                                    .style(Type.small).foregroundStyle(t.soft)
                            }
                            .frame(maxWidth: .infinity, alignment: .leading)
                            if drawn == base { IconView(Icons.Check, 20, t.tint) }
                        }
                        .padding(.horizontal, 16)
                        .padding(.vertical, 8)
                        .frame(maxWidth: .infinity, minHeight: 54)
                        .tap(shape: Rectangle(), enabled: lack == nil) { model.graph.settings.change { $0.copy { $0.base = base } } }
                        .accessibilityAddTraits(drawn == base ? .isSelected : [])
                    }
                }
                .background(t.fill)
                .clipShape(RoundedRectangle(cornerRadius: Corners.group))
                .padding(.horizontal, 14)
            }
            Toggle(string(.buildings), string(.buildings_about), s.buildings) { on in model.graph.settings.change { $0.copy { $0.buildings = on } } }.padding(.top, 8)
            if model.graph.mapPlaces.possible {
                Toggle(string(.places_other), string(.places_other_about), s.places) { on in model.graph.settings.change { $0.copy { $0.places = on } } }
            }
            if model.graph.weather.available {
                Toggle(string(.weather), string(.weather_shown_about), s.weather) { on in model.graph.settings.change { $0.copy { $0.weather = on } } }
            }
        }
    }
}

/// A setting that is on or off.
struct Toggle: View {
    let title: String
    let about: String?
    let on: Bool
    let onChange: (Bool) -> Void
    @Environment(\.tints) private var t

    init(_ title: String, _ about: String?, _ on: Bool, onChange: @escaping (Bool) -> Void) {
        self.title = title
        self.about = about
        self.on = on
        self.onChange = onChange
    }

    var body: some View {
        HStack(spacing: 14) {
            VStack(alignment: .leading, spacing: 0) {
                Text(title).style(Type.row)
                if let about { Text(about).style(Type.small).foregroundStyle(t.soft) }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            Switch(on: on)
        }
        .padding(.horizontal, 18)
        .padding(.vertical, 8)
        .frame(maxWidth: .infinity, minHeight: 60)
        .tap(shape: Rectangle()) { onChange(!on) }
        .accessibilityElement(children: .combine)
        .accessibilityAddTraits(.isToggle)
        .accessibilityValue(on ? "1" : "0")
    }
}

/// The switch of a setting: its thumb grows to the other end when it is on.
private struct Switch: View {
    let on: Bool
    @Environment(\.tints) private var t

    var body: some View {
        ZStack(alignment: on ? .trailing : .leading) {
            Capsule().fill(on ? t.action : t.fill)
            Capsule().stroke(on ? .clear : t.soft, lineWidth: 2)
            Circle().fill(on ? t.onAction : t.soft).frame(width: on ? 24 : 16, height: on ? 24 : 16).padding(.horizontal, on ? 4 : 8)
        }
        .frame(width: 52, height: 32)
        .animation(.easeOut(duration: 0.18), value: on)
    }
}

/// One question with a few answers, side by side.
struct Pick<T: Equatable>: View {
    let title: String
    let options: [(T, String)]
    let chosen: T
    var about: String?
    let onPick: (T) -> Void
    @Environment(\.tints) private var t

    init(_ title: String, _ options: [(T, String)], _ chosen: T, about: String? = nil, onPick: @escaping (T) -> Void) {
        self.title = title
        self.options = options
        self.chosen = chosen
        self.about = about
        self.onPick = onPick
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            Text(title).style(Type.row)
            if let about { Text(about).style(Type.small).foregroundStyle(t.soft) }
            HStack(spacing: 4) {
                ForEach(Array(options.enumerated()), id: \.offset) { _, option in
                    let on = option.0 == chosen
                    Text(option.1).style(Type.label).foregroundStyle(on ? t.onAction : t.text).lineLimit(1)
                        .padding(.horizontal, 6)
                        .padding(.vertical, 9)
                        .frame(maxWidth: .infinity, minHeight: 48)
                        .background(on ? t.action : .clear, in: Capsule())
                        .tap(shape: Capsule()) { onPick(option.0) }
                        .accessibilityAddTraits(on ? .isSelected : [])
                }
            }
            .padding(4)
            .background(t.fill, in: Capsule())
            .padding(.top, 8)
        }
        .padding(.horizontal, 18)
        .padding(.vertical, 8)
    }
}

// ----- Settings -----

struct SettingsBody: View {
    let model: AppModel
    let padding: EdgeInsets
    @Environment(\.tints) private var t

    var body: some View {
        let s = model.settings.value
        let saved = model.saved.value
        let linked = model.pairings.value.compactMap(\.browser)
        LazyColumn(padding) {
            ListRow(string(.saved_places), action: { model.openSavedList() }, under: { Under("\(saved.count)") }, lead: { RoleDisc(role: .Favorite, kind: .Place) }, trailing: { IconView(Icons.Forward, 16, t.soft) })
            let recording = model.recording.value
            ListRow(string(.history), action: { model.openTimeline() }, under: { Under(string(!s.history ? .off : recording.moving ? .recording_way : recording.on ? .recording_rest : .history_not_running)) }, lead: { IconDisc(Icons.Past) }, trailing: { IconView(Icons.Forward, 16, t.soft) })
            if s.history && yearInSeason() {
                ListRow(string(.year_title, yearToTell()), action: { model.openYear() }, under: { Under(string(.year_about)) }, lead: { IconDisc(Icons.Play) }, trailing: { IconView(Icons.Forward, 16, t.soft) })
            }
            if model.graph.offline.possible {
                let areas = model.areas.value
                let about = areas.isEmpty ? string(s.keepTrips ? .offline_about : .offline_about_off) : areas.map(\.name).joined(separator: ", ")
                ListRow(string(.offline), action: { model.openOffline() }, under: { Under(about) }, lead: { IconDisc(Icons.Offline) }, trailing: { IconView(Icons.Forward, 16, t.soft) })
            }
            let unnamed = string(.pair_browser_unnamed)
            ListRow(
                string(.pair_browser), action: { model.openPairings() }, under: { Under(linked.isEmpty ? string(.pair_browser_about) : linked.map { $0.isEmpty ? unnamed : $0 }.joined(separator: ", ")) },
                lead: { IconDisc(Icons.Globe) }, trailing: { IconView(Icons.Forward, 16, t.soft) }
            )
            ListRow(string(.services), action: { model.openUsage() }, under: { Under(string(.services_about)) }, lead: { StripesDisc().frame(width: 42, height: 42) }, trailing: { IconView(Icons.Forward, 16, t.soft) })
            LiveSettings(model: model)
            Heading(string(.guidance)).padding(.top, 14)
            Pick(string(.voice), [(VoiceChoice.Full, string(.voice_full)), (.Alerts, string(.voice_only_alerts)), (.Off, string(.voice_none))], s.voice) { v in model.graph.settings.change { $0.copy { $0.voice = v } } }
            ForEach(Avoid.allCases, id: \.self) { a in
                Toggle(string(avoidSetting(a)), nil, s.avoid.contains(a)) { on in model.setAvoid(on ? s.avoid.union([a]) : s.avoid.subtracting([a])) }
            }
            Heading(string(.display)).padding(.top, 14)
            Pick(string(.theme), [(ThemeChoice.System, string(.theme_system)), (.Light, string(.theme_light)), (.Dark, string(.theme_dark))], s.theme) { v in model.graph.settings.change { $0.copy { $0.theme = v } } }
            Colors(chosen: Palettes.of(s.palette)) { p in model.graph.settings.change { $0.copy { $0.palette = p.id } } }
            Pick(string(.units), [(Units.Metric, "km"), (.Imperial, "mi")], s.units) { v in model.graph.settings.change { $0.copy { $0.units = v } } }
            // The system keeps the language of each app, on its page of the app.
            ListRow(string(.language), action: { if let url = URL(string: UIApplication.openSettingsURLString) { UIApplication.shared.open(url) } }, under: { Under(string(.language_about), lines: 2) }, trailing: { IconView(Icons.Open, 16, t.soft) })
            Toggle(string(.technical), string(.technical_about), s.technical) { on in model.graph.settings.change { $0.copy { $0.technical = on } } }
            Heading(string(.privacy)).padding(.top, 14)
            Text(model.graph.site.map { string(.privacy_about_through, $0.host) } ?? string(.privacy_about)).style(Type.small).foregroundStyle(t.soft).padding(.horizontal, 18).padding(.vertical, 4)
            WordButton(string(.clear_recents)) {
                model.graph.recents.clear()
                model.message = string(.recents_cleared)
            }
            .padding(.horizontal, 18)
            .padding(.vertical, 8)
            About()
        }
    }
}

/// What this build is, and the two addresses it may be given (gradle.properties): where its code can be read, and where
/// those who use it can help pay for the keys it runs on.
struct About: View {
    @Environment(\.tints) private var t
    @Environment(\.openURL) private var open

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            Text("BeyondMaps \(BuildConfig.VERSION_NAME)\n\(string(.license))").style(Type.small).foregroundStyle(t.soft)
            if let url = URL(string: BuildConfig.SOURCE_URL), !BuildConfig.SOURCE_URL.isEmpty { WordButton(string(.source_code), icon: Icons.Open) { open(url) } }
            if let url = URL(string: BuildConfig.FUNDING_URL), !BuildConfig.FUNDING_URL.isEmpty { WordButton(string(.support_app), icon: Icons.Open) { open(url) } }
            Text(string(.credits)).style(Type.small).foregroundStyle(t.soft)
        }
        .padding(.horizontal, 18)
        .padding(.vertical, 20)
    }
}

/// The themes to choose from: the plain ones, then the flags.
private struct Colors: View {
    let chosen: Palette
    let onPick: (Palette) -> Void
    @Environment(\.tints) private var t

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            Text(string(.colors)).style(Type.row)
            Swatches(palettes: Palettes.all.filter(\.plain), chosen: chosen, onPick: onPick)
            Text(string(.flags)).style(Type.small).foregroundStyle(t.soft).padding(.top, 12)
            Swatches(palettes: Palettes.all.filter { !$0.plain }, chosen: chosen, onPick: onPick)
        }
        .padding(.horizontal, 18)
        .padding(.vertical, 8)
    }
}

private struct Swatches: View {
    let palettes: [Palette]
    let chosen: Palette
    let onPick: (Palette) -> Void
    @State private var width: CGFloat = 360

    var body: some View {
        let columns = Int(width / 100).clamped(3, 6)
        VStack(spacing: 6) {
            ForEach(Array(palettes.chunked(columns).enumerated()), id: \.offset) { _, row in
                HStack(spacing: 6) {
                    ForEach(row, id: \.id) { p in Swatch(palette: p, on: p.id == chosen.id) { onPick(p) }.frame(maxWidth: .infinity) }
                    ForEach(0..<(columns - row.count), id: \.self) { _ in Color.clear.frame(maxWidth: .infinity, maxHeight: 1) }
                }
            }
        }
        .padding(.top, 8)
        .frame(maxWidth: .infinity)
        .onGeometryChange(for: CGFloat.self, of: \.size.width) { width = $0 }
    }
}

/// A theme as it is picked: a flag as it is flown, or the two colors of a plain one. The one in use is framed.
private struct Swatch: View {
    let palette: Palette
    let on: Bool
    let onClick: () -> Void
    @Environment(\.tints) private var t

    var body: some View {
        VStack(spacing: 7) {
            if palette.plain {
                Canvas { g, size in
                    g.fill(Path(ellipseIn: CGRect(x: 22 - 16, y: size.height / 2 - 16, width: 32, height: 32)), with: .color(Color(palette.accent)))
                    g.fill(Path(ellipseIn: CGRect(x: 39 - 10, y: 25 - 10, width: 20, height: 20)), with: .color(t.card))
                    g.fill(Path(ellipseIn: CGRect(x: 39 - 8, y: 25 - 8, width: 16, height: 16)), with: .color(Color(palette.signal)))
                }
                .frame(width: 52, height: 36)
            } else {
                Canvas { g, size in
                    let high = size.height / CGFloat(palette.flag.count)
                    for (i, stripe) in palette.flag.enumerated() { g.fill(Path(CGRect(x: 0, y: CGFloat(i) * high, width: size.width, height: high + 1)), with: .color(Color(stripe))) }
                    if let ring = palette.ring {
                        let r = size.height * 0.27
                        g.stroke(Path(ellipseIn: CGRect(x: size.width / 2 - r, y: size.height / 2 - r, width: 2 * r, height: 2 * r)), with: .color(Color(ring)), lineWidth: size.height * 0.1)
                    }
                }
                .frame(width: 52, height: 36)
                .clipShape(RoundedRectangle(cornerRadius: 6))
                .overlay(RoundedRectangle(cornerRadius: 6).stroke(t.line, lineWidth: 1))
            }
            Text(string(paletteName(palette))).style(on ? Type.label : Type.small).foregroundStyle(on ? t.text : t.soft).lineLimit(1).truncationMode(.tail)
        }
        .padding(.horizontal, 4)
        .padding(.vertical, 11)
        .frame(maxWidth: .infinity)
        .background(on ? t.fill : .clear)
        .clipShape(RoundedRectangle(cornerRadius: Corners.button))
        .overlay(on ? RoundedRectangle(cornerRadius: Corners.button).stroke(t.tint, lineWidth: 2) : nil)
        .tap(shape: RoundedRectangle(cornerRadius: Corners.button), onClick)
        .accessibilityElement(children: .combine)
        .accessibilityAddTraits(on ? .isSelected : [])
    }
}

private func paletteName(_ p: Palette) -> Texts { Texts(rawValue: "palette_\(p.id)") ?? .palette_blue }

private func avoidSetting(_ a: Avoid) -> Texts {
    switch a {
    case .Tolls: .avoid_tolls_setting
    case .Motorways: .avoid_motorways_setting
    case .Ferries: .avoid_ferries_setting
    }
}

// ----- Services and their allowances -----

/// What was taken of a product, and of how much: by the phone's count, or by the site's.
private struct Count {
    let product: Product
    let n: Int
    let free: Int?
}

struct UsageBody: View {
    let model: AppModel
    let panel: UsagePanel
    let padding: EdgeInsets
    @Environment(\.tints) private var t

    var body: some View {
        let s = model.settings.value
        let used = model.used.value
        let site = model.graph.site
        let taken = panel.taken
        let counts = site == nil ? Product.allCases.map { Count(product: $0, n: used[$0] ?? 0, free: $0.free) } : (taken?.value ?? []).map { Count(product: $0.product, n: $0.used, free: $0.cap) }
        let sources = counts.map(\.product.source).distinct()
        LazyColumn(padding) {
            if let site {
                // The site counts, and stops by itself: there is nothing to set here.
                Text(string(.services_through, site.host)).style(Type.small).foregroundStyle(t.soft).padding(.horizontal, 18).padding(.vertical, 10)
                switch taken {
                case .Failed(let failure)?: Notice(string(Words.failureText(failure)), icon: Icons.Offline).padding(.top, 8)
                case .Ready?: EmptyView()
                default: WaitingRows(count: 6)
                }
            } else {
                Toggle(string(.stay_free), string(.stay_free_about), s.stayFree) { on in model.graph.settings.change { $0.copy { $0.stayFree = on } } }
                if model.graph.ownKeys != nil {
                    ListRow(string(.keys), action: { model.openKeys() }, under: { Under(string(.keys_about)) }, lead: { IconDisc(Icons.Key) }, trailing: { IconView(Icons.Forward, 16, t.soft) })
                }
            }
            ForEach(sources, id: \.self) { source in
                // A service and one of its products may bear the same name: Transitous, Valhalla.
                let door = Door.allCases.first { $0.label == source }
                Heading(source) {
                    if let door, !model.graph.has(door) { Text(string(.failure_no_key)).style(Type.small).foregroundStyle(t.closed) }
                }
                .padding(.top, 14)
                ForEach(counts.filter { $0.product.source == source }, id: \.product) { count in
                    let p = count.product
                    let n = count.n
                    let share = count.free.flatMap { $0 > 0 ? Double(n) / Double($0) : nil }
                    VStack(spacing: 0) {
                        HStack {
                            Text(string(productName(p)) + (p.once ? " · \(string(.in_all))" : "")).style(Type.body)
                            Spacer()
                            Text(count.free.map { "\(grouped(n)) / \(grouped($0))" } ?? grouped(n)).style(Type.figures).foregroundStyle((share ?? 0) > 0.8 ? t.late : t.soft)
                        }
                        if let share {
                            Capsule().fill(t.fill).frame(height: 4).overlay(alignment: .leading) {
                                if n > 0 { GeometryReader { box in Capsule().fill(share > 0.8 ? t.late : t.mark).frame(width: box.size.width * share.clamped(0.012, 1), height: 4) } }
                            }
                            .padding(.top, 5)
                        }
                    }
                    .padding(.horizontal, 18)
                    .padding(.vertical, 6)
                }
            }
        }
    }

    private func grouped(_ n: Int) -> String { n.formatted(.number.locale(model.graph.locale)) }
}

private func productName(_ p: Product) -> Texts {
    switch p {
    case .MapboxSearch, .HereSearch, .TomTomSearch: .use_search
    case .MapboxGeocoding, .HereGeocoding, .TomTomGeocoding: .use_addresses
    case .EsriGeocoding: .use_search_addresses
    case .MapboxDetails: .use_details
    case .MapboxRatings: .use_ratings
    case .MapboxDirections, .TomTomRoutes, .EsriRoutes, .Valhalla, .HereRoutes, .HereRoutesNoTraffic: .use_routes
    case .MapboxIsochrone: .use_reach
    case .MapboxAround: .use_around
    case .HereSuggest: .use_suggestions
    case .HereImport: .use_tolls
    case .MapboxTiles, .HereTiles, .TomTomTiles, .EsriTiles: .use_tiles
    case .TomTomIncidents: .use_incidents
    case .TomTomTraffic: .use_traffic
    case .EsriElevation: .use_elevation
    case .Transitous, .HereTransit: .use_transit
    case .TripadvisorContent, .YelpReviews: .reviews
    case .Grok: .use_assistant
    case .Overpass: .use_indoor
    case .AccuWeather: .weather
    }
}

// ----- The person's own keys -----

struct KeysBody: View {
    let model: AppModel
    @Bindable var panel: KeysPanel
    let padding: EdgeInsets
    @Environment(\.tints) private var t

    var body: some View {
        let wrong = Dictionary(uniqueKeysWithValues: Door.allCases.map { ($0, OwnKeys.wrong($0, panel.typed[$0] ?? "")) })
        let can = wrong.values.allSatisfy { $0 == nil } && panel.typed.filter { !$0.value.isEmpty } != panel.kept
        LazyColumn(padding) {
            Text(string(.keys_kept)).style(Type.small).foregroundStyle(t.soft).padding(.horizontal, 18).padding(.vertical, 8)
            ForEach(Door.allCases, id: \.self) { door in
                let typed = panel.typed[door] ?? ""
                Heading(door.label) {
                    if !typed.isEmpty {
                        Text(string(.remove)).style(Type.label).foregroundStyle(t.tint).padding(.horizontal, 12).padding(.vertical, 14).tap(shape: Capsule()) { panel.typed[door] = "" }
                    }
                }
                .padding(.top, 8)
                Field(typed, string(door == .Mapbox ? .key_hint_mapbox : .key_hint, door.label), hidden: true) { panel.typed[door] = $0.trimmed }.padding(.horizontal, 14)
                let said: Texts = switch wrong[door] ?? nil {
                case .Secret: .key_secret
                case .Shape: .key_shape
                case nil: keyUse(door)
                }
                Text(string(said)).style(Type.small).foregroundStyle((wrong[door] ?? nil) != nil ? t.closed : t.soft).padding(.horizontal, 18).padding(.vertical, 6)
            }
            WordButton(string(.keys_save), ground: can ? t.action : t.fill, ink: can ? t.onAction : t.soft, wide: true, enabled: can) { model.keepKeys(panel) }
                .padding(.horizontal, 14)
                .padding(.vertical, 16)
        }
    }
}

/// What a service gives the app, in a few words.
private func keyUse(_ door: Door) -> Texts {
    switch door {
    case .Mapbox: .key_use_mapbox
    case .Here: .key_use_here
    case .TomTom: .key_use_tomtom
    case .Esri: .key_use_esri
    case .Yelp: .key_use_yelp
    case .Tripadvisor: .key_use_tripadvisor
    case .AccuWeather: .key_use_accuweather
    case .Grok: .key_use_grok
    }
}

// ----- Saved places -----

struct SavedHead: View {
    let model: AppModel
    @State private var opening = false
    @State private var moving = false
    @State private var file: URL?
    @Environment(\.tints) private var t

    var body: some View {
        TitleHead(string(.saved_places), nil, onClose: { model.back() }) {
            Menu {
                Button { opening = true } label: { Label { Text(string(.import_file)) } icon: { menuIcon(Icons.Import) } }
                ForEach([(Texts.export_json, "favorites.json"), (.export_gpx, "favorites.gpx"), (.export_geojson, "favorites.geojson")], id: \.1) { key, name in
                    Button {
                        if let written = model.exportPlaces(name) {
                            file = written
                            moving = true
                        }
                    } label: { Label { Text(string(key)) } icon: { menuIcon(Icons.Export) } }
                }
            } label: {
                IconView(Icons.More, 18, t.soft).frame(width: 36, height: 36).background(t.fill, in: Circle()).frame(width: 48, height: 48).contentShape(Circle())
            }
            .accessibilityLabel(string(.more))
        }
        .fileImporter(isPresented: $opening, allowedContentTypes: [.item]) { result in if case .success(let url) = result { model.importPlaces(url) } }
        .fileMover(isPresented: $moving, file: file, onCompletion: { result in if let file { model.placed(file, result) } }, onCancellation: { if let file { model.placed(file, nil) } })
    }
}

struct SavedBody: View {
    let model: AppModel
    let padding: EdgeInsets
    @State private var editing: SavedPlace?
    @State private var name = ""
    @Environment(\.tints) private var t

    var body: some View {
        let saved = model.saved.value
        if saved.isEmpty {
            Notice(string(.no_saved), icon: Icons.Star).padding(.top, 6)
        } else {
            LazyColumn(padding) {
                ForEach(saved.sortedWith { a, b in a.role != b.role ? Role.allCases.firstIndex(of: a.role)! < Role.allCases.firstIndex(of: b.role)! : a.created > b.created }, id: \.id) { p in
                    ListRow(p.name, under: { Under(p.where ?? "") }, lead: { RoleDisc(role: p.role, kind: p.kind) }, trailing: {
                        DiscButton(Icons.Edit, string(.edit), ground: .clear, ink: t.soft) {
                            name = p.name
                            editing = p
                        }
                    })
                }
            }
            .alert(string(.edit), isPresented: Binding(get: { editing != nil }, set: { if !$0 { editing = nil } })) {
                TextField("", text: $name)
                Button(string(.done)) {
                    if let p = editing, !name.isBlank { model.graph.saved.save(p.copy { $0.name = name.trimmed }) }
                    editing = nil
                }
                Button(string(.delete), role: .destructive) {
                    if let p = editing { model.graph.saved.remove(p.id) }
                    editing = nil
                }
            }
        }
    }
}

// ----- An incident -----

struct IncidentHead: View {
    let model: AppModel
    let i: Incident

    var body: some View { TitleHead(string(incidentName(i.kind)), i.road) { model.back() } }
}

struct IncidentBody: View {
    let model: AppModel
    let i: Incident
    let padding: EdgeInsets
    @Environment(\.tints) private var t

    var body: some View {
        LazyColumn(padding) {
            VStack(alignment: .leading, spacing: 6) {
                if !i.text.isEmpty { Text(i.text).style(Type.body) }
                if let delay = i.delayS, delay >= 60 { Text(string(.delay_of, Format.duration(delay))).style(Type.strong).foregroundStyle(t.late) }
                if let until = i.until {
                    Text(string(.until_date, Date(timeIntervalSince1970: Double(until.epochMilli) / 1000).formatted(date: .abbreviated, time: .shortened))).style(Type.body).foregroundStyle(t.soft)
                }
                Text("TomTom").style(Type.small).foregroundStyle(t.soft)
            }
            .padding(.horizontal, 18)
        }
    }
}

private func incidentName(_ kind: String) -> Texts {
    switch kind {
    case "accident": .incident_accident
    case "roadWorks", "construction": .incident_works
    case "roadClosed", "road_closure": .incident_closed
    case "laneClosed", "lane_restriction": .incident_lane
    case "jam", "congestion": .incident_jam
    case "brokenDownVehicle", "disabled_vehicle": .incident_breakdown
    case "fog", "rain", "ice", "wind", "flooding", "weather": .incident_weather
    default: .incident_other
    }
}
