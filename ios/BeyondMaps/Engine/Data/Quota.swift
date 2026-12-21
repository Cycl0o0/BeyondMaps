import Foundation

/// What the services count and bill, with what they give free each month (their price lists of December 2026). Nil: not
/// metered.
enum Product: String, CaseIterable, Hashable {
    case MapboxSearch, MapboxGeocoding, MapboxDetails, MapboxRatings, MapboxDirections, MapboxIsochrone, MapboxAround

    /// The tiles of its places, read apart from the map's own (MapPlaces).
    case MapboxTiles
    case HereSuggest, HereSearch, HereGeocoding, HereRoutes, HereRoutesNoTraffic, HereTransit, HereImport, HereTiles
    case TomTomSearch, TomTomGeocoding, TomTomRoutes, TomTomIncidents, TomTomTiles, TomTomTraffic
    case EsriGeocoding, EsriRoutes, EsriElevation, EsriTiles

    /// Places and reviews returned: a thousand are free for the life of the account. What a key has already given elsewhere
    /// is told to the build (`tripadvisor.spent` in local.properties). The web version counts its own by itself: the two
    /// together may go past the thousand.
    case TripadvisorContent

    /// 500 a day, after which Yelp stops answering until the next one.
    case YelpReviews

    /// What its smallest plan holds each month (2 $), and what its trial of two weeks gives: 500 a day. Past it, the plan bills each thousand.
    case AccuWeather
    case Transitous

    /// Each answer of the assistant, paid by the token: counted, without an allowance.
    case Grok
    case Valhalla

    /// The plans inside buildings, run by volunteers: counted, without an allowance.
    case Overpass

    private var said: (source: String, label: String, free: Int?) {
        switch self {
        case .MapboxSearch: ("Mapbox", "Search", 50_000)
        case .MapboxGeocoding: ("Mapbox", "Addresses", 100_000)
        case .MapboxDetails: ("Mapbox", "Place details", 1_000)
        case .MapboxRatings: ("Mapbox", "Ratings", 500)
        case .MapboxDirections: ("Mapbox", "Routes", 100_000)
        case .MapboxIsochrone: ("Mapbox", "Reach", 100_000)
        case .MapboxAround: ("Mapbox", "Around a point", 100_000)
        case .MapboxTiles: ("Mapbox", "Map tiles", 200_000)
        case .HereSuggest: ("HERE", "Suggestions", 5_000)
        case .HereSearch: ("HERE", "Search", 5_000)
        case .HereGeocoding: ("HERE", "Addresses", 30_000)
        case .HereRoutes: ("HERE", "Routes with traffic", 5_000)
        case .HereRoutesNoTraffic: ("HERE", "Routes on foot and by bike", 30_000)
        case .HereTransit: ("HERE", "Public transport", 5_000)
        case .HereImport: ("HERE", "Tolls and limits", 2_500)
        case .HereTiles: ("HERE", "Map tiles", 30_000)
        case .TomTomSearch: ("TomTom", "Search", 5_000)
        case .TomTomGeocoding: ("TomTom", "Addresses", 20_000)
        case .TomTomRoutes: ("TomTom", "Routes", 20_000)
        case .TomTomIncidents: ("TomTom", "Incidents", 2_500)
        case .TomTomTiles: ("TomTom", "Map tiles", 200_000)
        case .TomTomTraffic: ("TomTom", "Traffic tiles", 200_000)
        case .EsriGeocoding: ("Esri", "Search and addresses", 20_000)
        case .EsriRoutes: ("Esri", "Routes", 20_000)
        case .EsriElevation: ("Esri", "Elevation points", 50_000)
        case .EsriTiles: ("Esri", "Map tiles", 2_000_000)
        case .TripadvisorContent: ("Tripadvisor", "Reviews", 1_000)
        case .YelpReviews: ("Yelp", "Reviews", 15_000)
        case .AccuWeather: ("AccuWeather", "Weather", 15_000)
        case .Transitous: ("Transitous", "Public transport", nil)
        case .Grok: ("xAI", "Assistant", nil)
        case .Valhalla: ("Valhalla", "Routes", nil)
        case .Overpass: ("OpenStreetMap", "Indoor plans", nil)
        }
    }

    var source: String { said.source }
    var label: String { said.label }
    var free: Int? { said.free }

    /// The allowance is given once, not each month.
    var once: Bool { self == .TripadvisorContent }

    /// What was used of it outside of this counter.
    var before: Int { self == .TripadvisorContent ? BuildConfig.TRIPADVISOR_SPENT : 0 }
}

/// Counts the requests of the month on the phone, and stops a service shortly before its free allowance ends, so that
/// the app never causes a bill. The other services then answer alone.
final class Quota {
    private let prefs: Prefs?
    private let month: () -> YearMonth
    private let lock = NSRecursiveLock()
    private let _used: MutableStateFlow<[Product: Int]>
    private var current: YearMonth
    private var free = true

    /// Requests of this month, by product.
    var used: StateFlow<[Product: Int]> { _used }

    /// Off: requests go on past the free allowance, and are billed.
    var stayFree: Bool {
        get { lock.withLock { free } }
        set { lock.withLock { free = newValue } }
    }

    init(_ prefs: Prefs?, month: @escaping () -> YearMonth = { .now() }) {
        self.prefs = prefs
        self.month = month
        current = month()
        _used = MutableStateFlow(Quota.load(prefs, month()))
    }

    private static func load(_ prefs: Prefs?, _ month: YearMonth) -> [Product: Int] {
        Dictionary(uniqueKeysWithValues: Product.allCases.map { ($0, $0.before + (prefs?.getInt(key($0, month), 0) ?? 0)) })
    }

    /// Gives back answers that were counted before they were asked for, and did not come.
    func refund(_ product: Product, _ n: Int) {
        lock.withLock {
            if n <= 0 { return }
            count(product, max((_used.value[product] ?? 0) - n, product.before), current)
        }
    }

    private static func key(_ product: Product, _ month: YearMonth) -> String { product.once ? "once.\(product.rawValue)" : "\(month.toString()).\(product.rawValue)" }

    func allows(_ product: Product, _ n: Int = 1) -> Bool {
        guard let free = product.free else { return true }
        return !stayFree || (_used.value[product] ?? 0) + n <= free * 95 / 100
    }

    /// What is left of a free allowance before the app stops asking.
    func left(_ product: Product) -> Int { product.free.map { max($0 * 95 / 100 - (_used.value[product] ?? 0), 0) } ?? Int.max }

    /// Counts `n` requests about to be sent; throws when they would leave the free allowance.
    func spend(_ product: Product, _ n: Int = 1) throws {
        try lock.withLock {
            let now = month()
            if now != current {
                current = now
                _used.value = Quota.load(prefs, now)
            }
            if !allows(product, n) { throw ServiceException(.OverAllowance, product.source, product.label) }
            count(product, (_used.value[product] ?? 0) + n, now)
        }
    }

    private func count(_ product: Product, _ total: Int, _ month: YearMonth) {
        _used.update { used in
            var used = used
            used[product] = total
            return used
        }
        prefs?.putInt(Quota.key(product, month), total - product.before)
    }
}
