import Foundation

/// Finding places with one of the four services. Every answer comes in the app's own terms.
protocol PlaceService {
    var service: Service { get }
    var available: Bool { get }

    /// Free text: names, addresses, towns; near a point, or inside an area.
    func search(_ text: String, _ near: LatLon?, _ within: Bounds?, _ limit: Int) async throws -> [Place]

    /// Places of a category in a circle. `name` is the category in the person's language, for services without it.
    func category(_ category: Category, _ name: String, _ center: LatLon, _ radiusM: Double, _ limit: Int) async throws -> [Place]

    /// What the service knows by this name right here.
    func lookup(_ name: String, _ at: LatLon) async throws -> [Place]

    /// The address at a point.
    func reverse(_ at: LatLon) async throws -> Place?
}

/// Details only Mapbox's place records hold.
struct PlaceExtras: Hashable {
    var photos: [String] = []
    var rating: Double? = nil

    /// Attributes that are true of the place: `feature_outdoor_seating`, `lgbtq_friendly`…
    var attributes: Set<String> = []

    /// How busy it usually is, 0–100 for each hour, by day (1 = Monday).
    var busy: [Int: [Int]] = [:]
    var closedForGood = false
}

/// Mapbox: Search Box, Geocoding v6 and the Places records.
final class MapboxPlaces: PlaceService {
    private let http: Http
    private let quota: Quota
    private let token: String
    private let language: () -> String

    init(_ http: Http, _ quota: Quota, _ token: String, _ language: @escaping () -> String) {
        self.http = http
        self.quota = quota
        self.token = token
        self.language = language
    }

    let service = Service.Mapbox
    var available: Bool { !token.isEmpty }

    private func get(_ product: Product, _ path: String, _ query: Query) async throws -> JSON {
        if !available { throw ServiceException(.NoKey, MapboxPlaces.NAME) }
        try quota.spend(product)
        return try await http.json(MapboxPlaces.NAME, Http.get(MapboxPlaces.BASE + path, query + ["access_token": token]), secret: token)
    }

    func search(_ text: String, _ near: LatLon?, _ within: Bounds?, _ limit: Int) async throws -> [Place] { try await forward(text, near, within, limit, nil) }

    private func forward(_ text: String, _ near: LatLon?, _ within: Bounds?, _ limit: Int, _ types: String?, typing: Bool = false) async throws -> [Place] {
        try await get(.MapboxSearch, "/search/searchbox/v1/forward", [
            "q": text.take(MapboxPlaces.MAX_QUERY), "language": language(), "limit": "\(limit.clamped(1, 10))",
            "proximity": near?.lonLat(), "bbox": within?.box(), "types": types,
            "auto_complete": typing ? "true" : nil,
        ])["features"].list.compactMap(MapboxPlaces.place)
    }

    /// While typing: businesses and stations from Search Box, addresses and towns from Geocoding.
    func suggestPlaces(_ text: String, _ near: LatLon?) async throws -> [Place] { try await forward(text, near, nil, 6, "poi", typing: true) }

    func suggestAddresses(_ text: String, _ near: LatLon?) async throws -> [Place] {
        try await get(.MapboxGeocoding, "/search/geocode/v6/forward", [
            "q": text.take(MapboxPlaces.MAX_QUERY), "language": language(), "limit": "5", "autocomplete": "true", "proximity": near?.lonLat(),
        ])["features"].list.compactMap(MapboxPlaces.place)
    }

    func category(_ category: Category, _ name: String, _ center: LatLon, _ radiusM: Double, _ limit: Int) async throws -> [Place] {
        try await get(.MapboxSearch, "/search/searchbox/v1/category/\(category.mapbox)", [
            "language": language(), "limit": "\(limit.clamped(1, 25))", "proximity": center.lonLat(),
            "bbox": Geodesy.boundsAround(center, radiusM).box(),
        ])["features"].list.compactMap(MapboxPlaces.place).map { p in p.kind == .Place ? p.copy { $0.kind = category.kind } : p }
    }

    func lookup(_ name: String, _ at: LatLon) async throws -> [Place] { try await forward(name, at, Geodesy.boundsAround(at, 400.0), 5, "poi") }

    func reverse(_ at: LatLon) async throws -> Place? {
        try await get(.MapboxGeocoding, "/search/geocode/v6/reverse", ["longitude": "\(at.lon)", "latitude": "\(at.lat)", "language": language()])["features"]
            .list.lazy.compactMap(MapboxPlaces.place).first
    }

    /// The photos, attributes and usual crowds of a place found by `lookup` or `search`.
    func extras(_ id: String) async throws -> PlaceExtras {
        let record = try await get(.MapboxDetails, "/places/v1/details/retrieve/\(Http.segment(id))", ["language": language()])
        let scores = record["telemetry"]["activity_score"]
        return PlaceExtras(
            photos: record["photos"].list.compactMap { $0["url"].str }.filter { $0.hasPrefix("https://") }.distinct(),
            attributes: Set(record["attributes"].fields?.filter { $0.value.bool }.map { $0.key } ?? []),
            busy: Dictionary(uniqueKeysWithValues: MapboxPlaces.DAYS.enumerated().compactMap { i, day in
                let hours = scores[day].list.compactMap { $0.int }
                return hours.count == 24 && hours.contains(where: { $0 > 0 }) ? (i + 1, hours) : nil
            }),
            closedForGood: record["permanently_closed"].bool
        )
    }

    /// The rating, and photos when the record had none. Each call is a search session, of which 500 a month are free.
    func rating(_ id: String) async throws -> PlaceExtras {
        let metadata = try await get(.MapboxRatings, "/search/searchbox/v1/retrieve/\(Http.segment(id))", [
            "language": language(), "session_token": UUID().uuidString.lowercased(), "attribute_sets": "photos,visit,venue",
        ])["features"][0]["properties"]["metadata"]
        return PlaceExtras(
            photos: metadata["photos"].list.compactMap { $0["url"].str }.filter { $0.hasPrefix("https://") }.distinct(),
            rating: metadata["rating"].num.flatMap { (0.5...5.0).contains($0) ? $0 : nil }
        )
    }

    static let NAME = "Mapbox"
    static let BASE = "https://api.mapbox.com"
    private static let MAX_QUERY = 200
    private static let DAYS = ["mon", "tue", "wed", "thu", "fri", "sat", "sun"]

    static func place(_ feature: JSON) -> Place? {
        let p = feature["properties"]
        guard let name = p["name"].str else { return nil }
        guard let position = LatLon.of(p["coordinates"]["latitude"].num, p["coordinates"]["longitude"].num) ?? feature["geometry"]["coordinates"].lonLat else { return nil }
        let context = p["context"]
        let ids = p["poi_category_ids"].list.compactMap { $0.str }
        let names = p["poi_category"].list.compactMap { $0.str }
        let metadata = p["metadata"]
        let kind: Kind
        switch p["feature_type"].str {
        case "poi":
            let narrow = ids.filter { !Kinds.MAPBOX_WIDE.contains($0) }
            kind = Kinds.mapbox((narrow.isEmpty ? ids : narrow) + [p["maki"].str].compactMap { $0 })
        case "address", "secondary_address": kind = .Address
        case "street", "block": kind = .Street
        default: kind = .Area
        }
        return Place(
            name: name.calm(),
            position: position,
            kind: kind,
            service: .Mapbox,
            sourceId: p["mapbox_id"].str,
            address: Address(
                line: context["address"]["name"].str ?? (kind == .Address ? name : nil) ?? p["address"].str,
                number: context["address"]["address_number"].str,
                street: context["street"]["name"].str ?? context["address"]["street_name"].str,
                neighborhood: context["neighborhood"]["name"].str,
                postcode: context["postcode"]["name"].str,
                city: context["place"]["name"].str ?? context["locality"]["name"].str,
                district: context["district"]["name"].str,
                region: context["region"]["name"].str,
                country: context["country"]["name"].str,
                countryCode: countryCode(context["country"]["country_code"].str)
            ),
            fullAddress: p["full_address"].str ?? p["place_formatted"].str,
            // The most specific category: the others ("food", "shopping") say little.
            category: ids.count == names.count ? (names.enumerated().first(where: { !Kinds.MAPBOX_WIDE.contains(ids[$0.offset]) })?.element ?? names.last) : names.first,
            brand: p["brand"][0].str,
            phone: metadata["phone"].str,
            website: metadata["website"].str,
            email: metadata["email"].str,
            rating: metadata["rating"].num,
            reviews: metadata["review_count"].int,
            price: metadata["price_level"].str,
            hours: hours(metadata["open_hours"]),
            entrance: p["coordinates"]["routable_points"][0].flatMap { LatLon.of($0["latitude"].num, $0["longitude"].num) }
        )
    }

    static func hours(_ value: JSON?) -> OpeningHours? {
        func time(_ e: JSON?) -> DayTime? {
            guard let day = e["day"].int, (0...6).contains(day) else { return nil }
            guard let text = e["time"].str, text.count == 4, text.allSatisfy(\.isNumber), let hour = Int(text.take(2)), let minute = Int(text.dropFirst(2)) else { return nil }
            let t = DayTime.fromSunday(day, hour, minute)
            return t.minute <= DayTime.DAY ? t : nil
        }
        return OpeningHours.ofOrNull(value["periods"].list.compactMap { p in
            guard let open = time(p["open"]) else { return nil }
            return p["close"] == nil ? Period(open, nil) : time(p["close"]).map { Period(open, $0) }
        })
    }
}
