import Foundation

/// HERE Geocoding and Search v7.
final class HerePlaces: PlaceService {
    private let http: Http
    private let quota: Quota
    private let key: String
    private let language: () -> String

    init(_ http: Http, _ quota: Quota, _ key: String, _ language: @escaping () -> String) {
        self.http = http
        self.quota = quota
        self.key = key
        self.language = language
    }

    let service = Service.Here
    var available: Bool { !key.isEmpty }

    private func items(_ product: Product, _ host: String, _ path: String, _ query: Query) async throws -> [JSON] {
        if !available { throw ServiceException(.NoKey, HerePlaces.NAME) }
        try quota.spend(product)
        return try await http.json(HerePlaces.NAME, Http.get("https://\(host).search.hereapi.com/v1/\(path)", query + ["lang": language(), "apiKey": key]), secret: key)["items"].list
    }

    private func circle(_ center: LatLon, _ radiusM: Double) -> String { String(format: "circle:%@;r=%.0f", locale: .ROOT, center.latLon(), radiusM.clamped(1.0, 250_000.0)) }

    /// A position or an area, and only one of them, as HERE requires.
    private func `where`(_ near: LatLon?, _ within: Bounds?) -> Query {
        if let within { return ["in": "bbox:\(within.box())"] }
        if let near { return ["at": near.latLon()] }
        return ["in": "bbox:-180,-85,180,85"]
    }

    func search(_ text: String, _ near: LatLon?, _ within: Bounds?, _ limit: Int) async throws -> [Place] {
        try await items(.HereSearch, "discover", "discover", `where`(near, within) + ["q": text.take(200), "limit": "\(limit.clamped(1, 100))"]).compactMap(HerePlaces.place)
    }

    /// While typing. Brands and categories come as a text to search for.
    func suggest(_ text: String, _ near: LatLon?) async throws -> [Pair<String, Place?>] {
        try await items(.HereSuggest, "autosuggest", "autosuggest", `where`(near, nil) + ["q": text.take(200), "limit": "8", "show": "details"])
            .compactMap { item -> Pair<String, Place?>? in
                if let place = HerePlaces.place(item) { return Pair(place.name, place) }
                return item["title"].str.map { Pair($0, nil) }
            }
    }

    func category(_ category: Category, _ name: String, _ center: LatLon, _ radiusM: Double, _ limit: Int) async throws -> [Place] {
        try await items(.HereSearch, "browse", "browse", [
            "at": center.latLon(), "in": circle(center, radiusM), "categories": category.here, "limit": "\(limit.clamped(1, 100))",
        ]).compactMap(HerePlaces.place)
    }

    func lookup(_ name: String, _ at: LatLon) async throws -> [Place] {
        try await items(.HereSearch, "discover", "discover", ["q": name, "in": circle(at, 400.0), "limit": "5"]).compactMap(HerePlaces.place)
    }

    func reverse(_ at: LatLon) async throws -> Place? {
        try await items(.HereGeocoding, "revgeocode", "revgeocode", ["at": at.latLon(), "limit": "1"]).lazy.compactMap(HerePlaces.place).first
    }

    static let NAME = "HERE"

    static func place(_ item: JSON) -> Place? {
        guard let title = item["title"].str else { return nil }
        guard let position = LatLon.of(item["position"]["lat"].num, item["position"]["lng"].num) else { return nil }
        let address = item["address"]
        let label = address["label"].str
        let categories = item["categories"].list.sortedByDescending { $0["primary"].bool ? 1 : 0 }
        let kind: Kind
        switch item["resultType"].str {
        case "place": kind = categories.lazy.compactMap { $0["id"].str }.first.map(Kinds.here) ?? .Place
        case "houseNumber", "addressBlock": kind = .Address
        case "street", "intersection": kind = .Street
        case "locality", "administrativeArea", "postalCodePoint": kind = .Area
        default: return nil
        }
        let contacts = item["contacts"].list.first
        // The street address is the first part of the label, in the order of the country; a place's label starts with its name.
        let rest = !kind.isAddress ? label?.dropping(prefix: "\(title), ") : label
        let line: String? =
            switch kind {
            case .Address, .Street: label?.before(", ")
            case .Area: nil
            default: address["street"].str != nil ? rest?.before(", ") : nil
            }
        let www = contacts["www"].list.compactMap { $0["value"].str }
        return Place(
            // A town comes with everything it is in: `Cassis, Provence-Alpes-Côte d'Azur, France`.
            name: kind == .Address || kind == .Street ? (line ?? title) : kind == .Area ? title.before(", ") : title.calm(),
            position: position,
            kind: kind,
            service: .Here,
            sourceId: item["id"].str,
            address: Address(
                line: line,
                number: address["houseNumber"].str,
                street: address["street"].str,
                neighborhood: address["district"].str ?? address["subdistrict"].str,
                postcode: address["postalCode"].str,
                city: address["city"].str,
                district: address["county"].str,
                region: address["state"].str,
                country: address["countryName"].str,
                countryCode: countryCode(address["countryCode"].str)
            ),
            fullAddress: rest,
            category: (kind == .Food ? item["foodTypes"].list.first(where: { $0["primary"].bool })["name"].str : nil) ?? categories.first["name"].str,
            brand: item["chains"][0]["name"].str,
            phone: contacts["phone"][0]["value"].str ?? contacts["mobile"][0]["value"].str,
            website: www.first { !$0.contains("facebook.com") } ?? www.first,
            email: contacts["email"][0]["value"].str,
            hours: hours(item["openingHours"][0]["structured"].list),
            entrance: item["access"][0].flatMap { LatLon.of($0["lat"].num, $0["lng"].num) }
        )
    }

    private static let DAYS = ["SU", "MO", "TU", "WE", "TH", "FR", "SA"]

    /// `{start: T073000, duration: PT11H, recurrence: FREQ:DAILY;BYDAY:MO,TU}`
    static func hours(_ openings: [JSON]) -> OpeningHours? {
        var periods = [Period]()
        var always = 0
        for o in openings {
            guard let start = o["start"].str?.dropping(prefix: "T"), start.count >= 4, start.take(4).allSatisfy(\.isNumber),
                  let h = Int(start.take(2)), let m = Int(start.dropFirst(2).prefix(2)) else { continue }
            let minute = h * 60 + m
            guard let duration = Pattern("^PT(?:(\\d+)H)?(?:(\\d+)M)?(?:\\d+S)?$").find(o["duration"].str ?? "") else { continue }
            // Numbers of 32 bits at most: a longer one counts for none, and nothing overflows.
            let length = (Int32(duration.groupValues[1]).map { Int($0) } ?? 0) * 60 + (Int32(duration.groupValues[2]).map { Int($0) } ?? 0)
            if !(1...DayTime.WEEK).contains(length) { continue }
            let days = (o["recurrence"].str ?? "").components(separatedBy: ";").first { $0.trimmed.hasPrefix("BYDAY:") }
                .map { $0.trimmed.dropping(prefix: "BYDAY:").components(separatedBy: ",").compactMap { d in DAYS.firstIndex(of: d.trimmed) } } ?? Array(0...6)
            if minute == 0 && length >= DayTime.DAY && days.count == 7 { always += 1 }
            for day in days {
                let open = DayTime.fromSunday(day, 0, minute)
                let end = minute + length
                periods.append(Period(open, DayTime((open.day - 1 + end / DayTime.DAY) % 7 + 1, end % DayTime.DAY)))
            }
        }
        return always > 0 && always == openings.count ? OpeningHours.ALWAYS : OpeningHours.ofOrNull(periods)
    }
}
