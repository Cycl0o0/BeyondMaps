import Foundation
import UIKit

/// Everything that lives as long as the app.
@MainActor
final class Graph {
    /// The site that asks the services in the app's place, when the build names one (`relay` in local.properties).
    let doors: Doors? = BuildConfig.RELAY.isEmpty ? nil : Doors(BuildConfig.RELAY)
    let settings = SettingsStore(DevicePrefs("settings"))
    let quota = Quota(DevicePrefs("quota"))
    let http: Http

    /// What that site says of itself: the services it has a key for, and what it has taken of each.
    let site: Site?

    /// Where the person types keys of their own: in a build that asks the services itself.
    let ownKeys: OwnKeys?

    /// What each service is asked with: the person's own key, else the build's. Through a site, a word in its place for
    /// the services the site has a key for: it never leaves the phone.
    private let held: [Door: String]

    /// The keys of the maps. Mapbox's map is drawn by the phone itself, through a site too: with the token of the build.
    let keys: Keys

    /// The base maps this build offers (`maps` in local.properties).
    private let offered: [BaseMap]
    let network = Network()
    let images = ImageLoader()
    let location = LocationSource()
    let saved: SavedPlaces
    let portrait: Portrait
    let recents: Recents
    let words = Words()
    let places: PlaceRepository
    let weather: Weather
    let transit: Transitous
    let routes: RouteRepository
    let terrain: Terrain

    /// The assistant's words: a client of its own, for answers written over several seconds.
    let grok: Grok
    let reviews: Reviews
    let reach: ReachFinder
    let points: PointLookup
    let mapPlaces: MapPlaces
    let indoor: IndoorPlans
    let incidents: TrafficIncidents
    let styles: BaseStyles

    // The position with the app closed, and those it is shared with.
    let relay: Relay
    let accounts: Accounts
    let shares: Shares
    let vault: Vault
    let pairings: Pairings
    let presence: Presence
    private(set) var offline: Offline!
    private(set) var conductor: Conductor!
    let history = History(Files.own)
    private(set) var recorder: Recorder!

    /// `typed`: the person's own keys, as they were kept when the app started.
    init(typed: [Door: String] = [:]) {
        let http = Http(doors: doors)
        let site = doors.map { Site(http, $0, DevicePrefs("site")) }
        self.http = http
        self.site = site
        ownKeys = doors == nil ? OwnKeys() : nil
        var held: [Door: String] = [:]
        for door in Door.allCases {
            if let site {
                held[door] = site.has.contains(door) ? Doors.KEY : ""
                continue
            }
            held[door] = typed[door] ?? {
                switch door {
                case .Mapbox: BuildConfig.MAPBOX_TOKEN
                case .Here: BuildConfig.HERE_KEY
                case .TomTom: BuildConfig.TOMTOM_KEY
                case .Esri: BuildConfig.ESRI_KEY
                case .Yelp: BuildConfig.YELP_KEY
                case .Tripadvisor: BuildConfig.TRIPADVISOR_KEY
                case .AccuWeather: BuildConfig.ACCUWEATHER_KEY
                case .Grok: BuildConfig.GROK_KEY
                }
            }()
        }
        self.held = held
        keys = Keys(typed[.Mapbox] ?? BuildConfig.MAPBOX_TOKEN, held[.Here]!, held[.TomTom]!, held[.Esri]!)
        let offered = BuildConfig.MAPS.components(separatedBy: ",").compactMap(BaseMap.init(rawValue:))
        self.offered = offered.isEmpty ? BaseMap.allCases : offered
        let files = Files.own
        saved = SavedPlaces(files)
        portrait = Portrait(files)
        recents = Recents(files)
        let mapbox = MapboxPlaces(http, quota, held[.Mapbox]!, language)
        places = PlaceRepository(mapbox, HerePlaces(http, quota, keys.here, language), TomTomPlaces(http, quota, keys.tomtom, language), EsriPlaces(http, quota, keys.esri, language))
        let settings = settings
        weather = Weather(http, quota, held[.AccuWeather]!, language, { settings.state.value.units == .Imperial }, DevicePrefs("weather"))
        let words = words
        transit = Transitous(http, quota, { words }, language)
        routes = RouteRepository(MapboxDirections(http, quota, held[.Mapbox]!), HereRouting(http, quota, keys.here), TomTomRouting(http, quota, keys.tomtom), EsriRouting(http, quota, keys.esri), ValhallaRouting(http, quota), transit, { words })
        terrain = Terrain(http, quota, keys.esri)
        grok = Grok(Http(Wire(waiting: 40, lasting: 120), doors: doors), held[.Grok]!, quota)
        reviews = Reviews(http, quota, held[.Tripadvisor]!, held[.Yelp]!, DevicePrefs("tripadvisor"), language)
        reach = ReachFinder(http, quota, held[.Mapbox]!, transit)
        points = PointLookup(http, quota, held[.Mapbox]!, keys.here, keys.tomtom, keys.esri, terrain, language)
        mapPlaces = MapPlaces(http, quota, held[.Mapbox]!, keys.here, keys.tomtom, keys.esri, language, FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask).first?.appendingPathComponent("places"))
        indoor = IndoorPlans(http, quota)
        incidents = TrafficIncidents(http, quota, keys.tomtom, language)
        styles = BaseStyles(http, keys, language: language, asset: { name in
            guard let url = Bundle.main.url(forResource: name, withExtension: nil) else { throw CocoaError(.fileNoSuchFile) }
            return try String(contentsOf: url, encoding: .utf8)
        }, offered: self.offered, kept: files)
        let relay = Relay(http)
        let accounts = Accounts(relay, DevicePrefs("account"), UIDevice.current.model)
        let shares = Shares(files, relay, accounts) { settings.state.value }
        self.relay = relay
        self.accounts = accounts
        self.shares = shares
        vault = Vault(relay, accounts, saved, shares) { settings.state.value }
        pairings = Pairings(relay, DevicePrefs("pairings"), saved.all, saved.take, UIDevice.current.model)
        let places = places
        presence = Presence(DevicePrefs("presence"), saved.items, { settings.state.value.live || !shares.running.isEmpty }) { try await places.addressBy($0, .Mapbox) }
        offline = Offline(files, DevicePrefs("offline"), http, self.offered.contains(.Mapbox) ? keys.mapbox : "", network) { [settings] in settings.state.value }
        conductor = Conductor(self)
        let location = location
        recorder = Recorder(history, { [settings] in settings.state.value.history ? settings.state.value.historyDetail : nil }, { [weak self] in self?.need() ?? .History }, { location.accept($0) })
        days = Days(self)
        start()
    }

    /// Whether a service can be asked: it has a key, here or at the site.
    func has(_ door: Door) -> Bool { !key(door).isEmpty }

    private func key(_ door: Door) -> String { held[door]! }

    var locale: Locale { Locale.current }
    var format: Format { Format(settings.state.value.units, locale) }

    /// The address of tiles the map fetches by itself: the site's, for a build that asks through one.
    func tiles(_ address: String) -> String { doors?.tiles(address) ?? address }

    /// A way between places, as the person travels: what they avoid, their language and their units.
    func request(_ stops: [LatLon], _ mode: TravelMode, _ timing: Timing = .Now) -> RouteRequest {
        let s = settings.state.value
        return RouteRequest(stops: stops, mode: mode, avoid: s.avoid, timing: timing, language: language(), imperial: s.units == .Imperial)
    }

    /// The system is in its night colors.
    var night: Bool { UITraitCollection.current.userInterfaceStyle == .dark }

    /// The theme that was chosen, and its colors as the system is now: by day or by night.
    var palette: Palette { Palettes.of(settings.state.value.palette) }
    var shades: Shades { palette.shades(night) }

    /// Something needs the position with the app closed.
    var followed: Bool { settings.state.value.history || settings.state.value.live || shares.items.value.contains { $0.ended == nil } }

    func need() -> Need { shares.watched ? .Watched : (settings.state.value.live || shares.running.contains { !$0.own }) ? .Sight : .History }
    private(set) var days: Days!

    private var watching: [Watch] = []
    private var asking: Task<Void, Never>?

    private func start() {
        // Through a site, the site counts and refuses: the phone stops nothing.
        watching.append(settings.state.watch { [weak self] s in
            guard let self else { return }
            quota.stayFree = s.stayFree && site == nil
        })
        if let site {
            asking = Task {
                while !Task.isCancelled {
                    do {
                        try await site.ask()
                    } catch {
                        // Without an answer, the app goes by what the site said before.
                    }
                    try? await delay(6 * 60 * 60 * 1000)
                }
            }
        }
        let presence = presence
        watching.append(location.fix.watch { fix in
            if let fix { DispatchQueue.main.async { presence.take(fix) } }
        })
        let shares = shares
        var before: Guidance?
        watching.append(conductor.state.watch { g in
            if g == nil, let b = before, !b.preview { Task { await shares.endTrips(b.phase == .Arrived) } }
            before = g
        })
        TileCounter.begin(quota)
    }
}
