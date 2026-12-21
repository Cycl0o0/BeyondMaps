import MapboxCommon
import MapboxMaps
import SwiftUI

@main
struct BeyondMapsApp: SwiftUI.App {
    @UIApplicationDelegateAdaptor(Restart.self) private var restart

    init() {
        // The person's own keys take the place of the build's. A build that asks the services through a site takes none.
        let typed = BuildConfig.RELAY.isEmpty ? OwnKeys().all() : [:]
        MapboxOptions.accessToken = typed[.Mapbox] ?? BuildConfig.MAPBOX_TOKEN
        // The map SDK would report its use and positions to Mapbox: nothing leaves but the questions asked.
        UserDefaults.standard.set(false, forKey: "MGLMapboxMetricsEnabled")
    }

    var body: some SwiftUI.Scene {
        WindowGroup {
            Root()
        }
    }
}

private struct Root: View {
    var body: some View {
        #if DEBUG
        let asked = ProcessInfo.processInfo.arguments
        if let i = asked.firstIndex(of: "-sheet"), i + 1 < asked.count {
            let dark = asked.contains("-night")
            ZStack(alignment: .top) {
                Color(Palettes.of(asked[i + 1]).shades(dark).card).ignoresSafeArea()
                Sheet(palette: Palettes.of(asked[i + 1]), dark: dark)
            }
        } else if asked.contains("-weather") {
            WeatherLab(dark: asked.contains("-night"))
        } else if asked.contains("-year") || asked.contains("-year-card") {
            YearLab(card: asked.contains("-year-card"), dark: asked.contains("-night"))
        } else if asked.contains("-glyphs") {
            BeyondTheme(Palettes.default, dark: true) { GlyphsLab() }
        } else if asked.contains("-reviews") {
            ReviewsLab(dark: asked.contains("-night"))
        } else if asked.contains("-card") {
            CardLab(dark: asked.contains("-night"))
        } else if let i = asked.firstIndex(of: "-map") {
            let theme = i + 1 < asked.count && !asked[i + 1].hasPrefix("-") ? Palettes.of(asked[i + 1]) : Palettes.default
            MapLab(palette: theme, dark: asked.contains("-night"), view: asked.contains("-transit") ? .Transit : asked.contains("-drive") ? .Drive : .Explore)
        } else {
            Started()
        }
        #else
        Started()
        #endif
    }
}

/// The app as it starts: with the keys kept on the phone, once more each time they change.
private struct Started: View {
    @State private var model: AppModel = Started.made()
    @Environment(\.colorScheme) private var scheme

    private static func made() -> AppModel {
        let graph = Restart.graph ?? Graph(typed: BuildConfig.RELAY.isEmpty ? OwnKeys().all() : [:])
        // Started again with other keys, the map takes the new one.
        MapboxOptions.accessToken = graph.keys.mapbox
        return AppModel(graph)
    }

    private func renew() {
        Restart.graph = nil
        model = Started.made()
    }

    var body: some View {
        let s = model.settings.value
        let dark = s.theme == .System ? scheme == .dark : s.theme == .Dark
        BeyondTheme(Palettes.of(s.palette), dark: dark) {
            // Started again, it is all made again: the map too, with the keys it now has.
            App(model: model).id(ObjectIdentifier(model))
        }
        .onChange(of: dark, initial: true) { model.night(dark) }
        .onAppear { model.restart = renew }
        .onChange(of: ObjectIdentifier(model)) {
            model.restart = renew
            PositionService.follow(model.graph)
        }
    }
}

#if DEBUG
/// The weather's chip and panel with figures made up here, and none of AccuWeather's: nothing is asked of it.
private struct WeatherLab: View {
    let dark: Bool
    @State private var model = AppModel(Graph())
    @State private var panel = WeatherLab.made()

    private static func made() -> WeatherPanel {
        let now = Instant.now()
        let hour = now.toEpochMilli() / 3_600_000 * 3_600
        let place = WeatherPlace(key: "0", name: "Testville", city: "Testville", area: nil, country: nil, zone: nil)
        let p = WeatherPanel(LatLon(48.86745, 2.36375))
        p.asked = currentTimeMillis()
        p.place = .Ready(place)
        p.now = .Ready(WeatherNow(at: now.minusSeconds(14 * 60), text: "Cloudy now and then", icon: 4, daylight: true, temperature: Reading(7.2, "C"), feels: Reading(4.1, "C"), humidity: 81, wind: WeatherWind(speed: Reading(17, "km/h"), from: "SW", degrees: 225), gust: Reading(33, "km/h"), uv: 1, uvText: "Low", visibility: Reading(16.1, "km"), cloud: 64, pressure: Reading(1014, "mb"), link: nil))
        p.hours = .Ready((0..<12).map { i in
            WeatherHour(at: Instant.ofEpochSecond(hour + 3_600 * (i + 1)), icon: [4, 6, 7, 12, 12, 18, 7, 35, 36, 38, 33, 34][i], text: "Made up", daylight: i < 6, temperature: Reading(7.0 - Double(i) * 0.6, "C"), chance: [nil, 10, 20, 55, 70, 85, 40, 20, nil, nil, 5, nil][i])
        })
        let today = LocalDate.now()
        p.days = .Ready(Outlook(headline: "A made-up week, rain on Thursday", days: (0..<5).map { i in
            let date = today.plusDays(i)
            return WeatherDay(date: date, from: date.atTime(7, 0, .systemDefault()).instant, low: Reading([2, 4, -3, 1, 6][i], "C"), high: Reading([9, 11, 3, 8, 14][i], "C"), day: HalfDay(icon: [4, 12, 22, 6, 1][i], text: ["Clouds and sun", "Showers", "Snow, then flurries in the afternoon", "Mostly cloudy", "Sunny"][i], chance: [10, 80, 90, nil, nil][i]), night: HalfDay(icon: [36, 38, 33, 35, 33][i], text: "Clear", chance: nil))
        }, link: nil))
        return p
    }

    var body: some View {
        let palette = Palettes.default
        BeyondTheme(palette, dark: dark) {
            ZStack(alignment: .topLeading) {
                Color(palette.shades(dark).card).ignoresSafeArea()
                VStack(alignment: .leading, spacing: 0) {
                    HStack(alignment: .top, spacing: 16) {
                        let place = panel.place.value!
                        SkyChip(sky: .Ready(Glance(place: place, now: panel.now.value!)), told: "") {}
                        SkyChip(sky: .Busy, told: "") {}
                        SkyChip(sky: .Failed(.Offline), told: "") {}
                    }
                    .padding(.leading, 18)
                    .padding(.vertical, 12)
                    WeatherHead(model: model, p: panel)
                    WeatherBody(model: model, p: panel, padding: EdgeInsets(top: 8, leading: 0, bottom: 30, trailing: 0))
                }
            }
        }
    }
}

/// The card alone over a bare ground, to try its heights and the finger on it.
private struct CardLab: View {
    let dark: Bool
    @State private var card = CardState(.Half)
    @State private var tapped = 0
    @State private var taps = 0

    var body: some View {
        BeyondTheme(Palettes.default, dark: dark) {
            GeometryReader { outer in
                let inner = outer.safeAreaInsets
                GeometryReader { box in
                    let wide = box.size.width >= 600
                    ZStack {
                        Color(Palettes.default.shades(dark).map.land)
                        FloatingCard(card, wide: wide, available: box.size.height, top: inner.top, bottom: inner.bottom, handleLabel: "Card") {
                            PanelFrame(true, top: {
                                HStack(alignment: .top) {
                                    Text("Tapped \(tapped) (\(taps)), \(card.target.rawValue), \(Int(box.size.height)) \(Int(inner.top))/\(Int(inner.bottom)) \(Int(box.safeAreaInsets.top))").style(Type.small).frame(maxWidth: .infinity, alignment: .leading)
                                    DiscButton(Icons.Close, "Close") { tapped = -1 }
                                }
                                .padding(.horizontal, 18).padding(.vertical, 8)
                            }) {
                                ScrollView {
                                    LazyVStack(spacing: 0) {
                                        ForEach(1..<41, id: \.self) { n in ListRow("Row \(n)", action: { tapped = n; taps += 1 }, under: { Under("What is under it") }) }
                                    }
                                }
                            }
                        }
                    }
                }
                .ignoresSafeArea()
            }
        }
    }
}

/// A place's card with ratings and reviews made up here: no review site is asked.
private struct ReviewsLab: View {
    let dark: Bool
    @State private var model = ReviewsLab.made()

    private static func made() -> AppModel {
        let model = AppModel(Graph())
        let place = Place(name: "Café Testville", position: LatLon(48.86745, 2.36375), kind: .Cafe, service: nil, fullAddress: "1 Rue Imaginaire, 75000 Paris")
        let p = PlacePanel(Found(best: place, by: [:]))
        p.checking = false
        p.opinions = [
            .Tripadvisor: .Ready(Opinion(critic: .Tripadvisor, id: "1", rating: 4.5, count: 1_284, url: nil, stars: [5: 801, 4: 302, 3: 117, 2: 40, 1: 24], parts: [Pair("Food", 4.5), Pair("Service", 4.0), Pair("Value", 4.0)])),
            .Yelp: .Ready(Opinion(critic: .Yelp, id: "2", rating: 4.0, count: 211, url: nil)),
        ]
        let today = LocalDate.now()
        p.reviews = [
            .Tripadvisor: [
                Review(critic: .Tripadvisor, author: "A. Visitor", rating: 5, date: today.minusDays(3), title: "Made up for a test", text: "A review written for this test, long enough to wrap over more than one line of the card."),
                Review(critic: .Tripadvisor, author: nil, rating: 3.5, date: today.minusDays(40), title: nil, text: "Another one, shorter."),
            ],
            .Yelp: [
                Review(critic: .Yelp, author: "B. Tester", rating: 4, date: today.minusDays(9), title: nil, text: "Words made up here as well."),
                Review(critic: .Yelp, author: "C. Sample", rating: 2, date: today.minusDays(120), title: nil, text: "The fourth, shown once the list is opened."),
            ],
        ]
        model.push(p)
        return model
    }

    var body: some View {
        BeyondTheme(Palettes.default, dark: dark) { App(model: model) }
    }
}

/// The map under the card, drawn in the colors of a theme around a position given by hand.
private struct MapLab: View {
    let palette: Palette
    let dark: Bool
    let view: MapView
    @State private var card = CardState(.Peek)
    @State private var map: MapController
    private let styles: BaseStyles

    init(palette: Palette, dark: Bool, view: MapView) {
        self.palette = palette
        self.dark = dark
        self.view = view
        let keys = Keys(BuildConfig.MAPBOX_TOKEN, BuildConfig.HERE_KEY, BuildConfig.TOMTOM_KEY, BuildConfig.ESRI_KEY)
        let styles = BaseStyles(Http(), keys, language: { Locale.current.language.languageCode?.identifier ?? "en" }, asset: { name in
            guard let url = Bundle.main.url(forResource: name, withExtension: nil) else { throw CocoaError(.fileNoSuchFile) }
            return try String(contentsOf: url, encoding: .utf8)
        }, offered: BuildConfig.MAPS.split(separator: ",").compactMap { BaseMap(rawValue: String($0)) }, kept: FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask).first)
        self.styles = styles
        _map = State(initialValue: MapController(styles, keys, Quota(nil)))
    }

    private static let HERE = LatLon(48.86745, 2.36375)

    var body: some View {
        BeyondTheme(palette, dark: dark) {
            GeometryReader { outer in
                let inner = outer.safeAreaInsets
                GeometryReader { box in
                    ZStack(alignment: .topLeading) {
                        MapSurface(map: map, starts: styles.starts, start: CameraOptions(center: CLLocationCoordinate2D(latitude: MapLab.HERE.lat, longitude: MapLab.HERE.lon), zoom: 15.5))
                        FloatingCard(card, wide: box.size.width > 700, available: box.size.height, top: inner.top, bottom: inner.bottom, handleLabel: "Card") {
                            PanelFrame(true) {
                                Heading("Map")
                            } body: {
                                EmptyView()
                            }
                        }
                    }
                    .onAppear {
                        map.position(MapLab.HERE, nil, 12)
                        map.show(Scene(base: styles.shown(.Mapbox), view: view, shades: palette.shades(dark), buildings: true))
                    }
                    .onChange(of: card.height, initial: true) {
                        map.setInsets(Insets(top: inner.top + 8, bottom: card.height + 8))
                    }
                }
                .ignoresSafeArea()
            }
        }
    }
}

/// Every arrow of guidance, as the banner draws them.
private struct GlyphsLab: View {
    @Environment(\.tints) private var t

    private let all: [Maneuver] = [
        Maneuver(type: "turn", modifier: "straight"), Maneuver(type: "turn", modifier: "slight right"), Maneuver(type: "turn", modifier: "right"), Maneuver(type: "turn", modifier: "sharp right"),
        Maneuver(type: "turn", modifier: "uturn"), Maneuver(type: "turn", modifier: "slight left"), Maneuver(type: "turn", modifier: "left"), Maneuver(type: "turn", modifier: "sharp left"),
        Maneuver(type: "roundabout", modifier: "right", exit: 2), Maneuver(type: "roundabout", modifier: "straight", exit: 1), Maneuver(type: "roundabout", modifier: "left", exit: 3), Maneuver(type: "roundabout", modifier: "uturn", exit: 4),
        Maneuver(type: "fork", modifier: "slight left"), Maneuver(type: "off ramp", modifier: "slight right"), Maneuver(type: "merge", modifier: "slight left"), Maneuver(type: "arrive"),
    ]

    var body: some View {
        VStack(spacing: 16) {
            LazyVGrid(columns: Array(repeating: GridItem(.fixed(84)), count: 4), spacing: 12) {
                ForEach(all.indices, id: \.self) { i in ManeuverGlyph(maneuver: all[i], color: t.text).frame(width: 72, height: 72).background(t.fill, in: RoundedRectangle(cornerRadius: 12)) }
            }
            HStack(spacing: 6) {
                LaneGlyph(lane: Lane(indications: ["left"], use: nil), on: t.text, off: t.soft)
                LaneGlyph(lane: Lane(indications: ["straight", "right"], use: "straight"), on: t.text, off: t.soft)
                LaneGlyph(lane: Lane(indications: ["right"], use: "right"), on: t.text, off: t.soft)
            }
            .frame(height: 40)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(t.card)
    }
}
#endif
