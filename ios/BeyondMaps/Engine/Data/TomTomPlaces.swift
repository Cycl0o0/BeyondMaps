import Foundation

/// TomTom Orbis: Places Search v3 and Reverse Geocoding v2.
final class TomTomPlaces: PlaceService {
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

    let service = Service.TomTom
    var available: Bool { !key.isEmpty }

    private func headers(_ version: Int) -> [String: String] { ["TomTom-Api-Key": key, "TomTom-Api-Version": "\(version)", "Accept-Language": language(), "Attributes": "results"] }

    private func discover(_ limit: Int, _ body: (inout JSON.Fields) -> Void) async throws -> [Place] {
        if !available { throw ServiceException(.NoKey, TomTomPlaces.NAME) }
        try quota.spend(.TomTomSearch)
        var json = JSON.Fields()
        json["maxResults"] = JSON(limit.clamped(1, 100))
        body(&json)
        return try await http.json(TomTomPlaces.NAME, Http.post("\(TomTomPlaces.BASE)/maps/orbis/places/discover", .object(json), headers: headers(3)), secret: key)["results"].list.compactMap(TomTomPlaces.place)
    }

    private func point(_ at: LatLon) -> JSON { ["type": "point", "coordinates": [JSON(at.lon), JSON(at.lat)]] }

    private func circle(_ center: LatLon, _ radiusM: Double) -> JSON {
        ["type": "circle", "center": [JSON(center.lon), JSON(center.lat)], "radiusInMeters": JSON(radiusM.clamped(1.0, 1_000_000.0).toInt())]
    }

    func search(_ text: String, _ near: LatLon?, _ within: Bounds?, _ limit: Int) async throws -> [Place] {
        try await discover(limit) { o in
            o["query"] = JSON(text.take(200))
            if let at = near {
                o["origin"] = point(at)
                o["preferences"] = ["geometry": point(at)]
            }
            if let b = within {
                o["filters"] = ["geometry": ["type": "rectangle", "bbox": [JSON(b.west), JSON(b.south), JSON(b.east), JSON(b.north)]]]
            }
        }
    }

    func category(_ category: Category, _ name: String, _ center: LatLon, _ radiusM: Double, _ limit: Int) async throws -> [Place] {
        try await discover(limit) { o in
            if category.tomtom == nil { o["query"] = JSON(name) }
            o["origin"] = point(center)
            var filters = JSON.Fields()
            filters["types"] = ["poi"]
            if let id = category.tomtom { filters["poiTypes"] = [JSON(id)] }
            filters["geometry"] = circle(center, radiusM)
            o["filters"] = .object(filters)
        }.map { p in category.tomtom == nil && p.kind != category.kind ? p.copy { $0.kind = category.kind } : p }
    }

    func lookup(_ name: String, _ at: LatLon) async throws -> [Place] {
        try await discover(5) { o in
            o["query"] = JSON(name.take(200))
            o["origin"] = point(at)
            o["filters"] = ["types": ["poi"], "geometry": circle(at, 400.0)]
        }
    }

    func reverse(_ at: LatLon) async throws -> Place? {
        if !available { throw ServiceException(.NoKey, TomTomPlaces.NAME) }
        try quota.spend(.TomTomGeocoding)
        return try await http.json(TomTomPlaces.NAME, Http.get("\(TomTomPlaces.BASE)/maps/orbis/places/reverseGeocode", ["position": at.lonLat()], headers: headers(2)), secret: key)["results"]
            .list.lazy.compactMap(TomTomPlaces.place).first
    }

    static let NAME = "TomTom"
    static let BASE = "https://api.tomtom.com"

    static func place(_ result: JSON) -> Place? {
        guard let title = result["title"].str else { return nil }
        guard let position = result["position"]["coordinates"].lonLat else { return nil }
        let a = result["address"]
        let street = a["street"].str
        let types = result["poiTypes"].list.sortedByDescending { $0["role"].str == "preferred" ? 1 : 0 }
        let kind: Kind
        switch result["type"].str {
        case "poi": kind = types.first.map { Kinds.tomtom($0["id"].str ?? "", $0["groupId"].str) } ?? .Place
        // A result found on an unnamed road is called a street or an address without having either.
        case "address": kind = street != nil ? .Address : .Area
        case "street": kind = street != nil ? .Street : .Area
        case "area": kind = .Area
        default: return nil
        }
        let subtitles = result["subtitles"].list.compactMap { $0.str }
        // Reverse geocoding writes the whole address in the title.
        let line = kind.isAddress ? (kind != .Area ? title.before(", ") : nil) : (street != nil ? subtitles.first : nil)
        let country = a["country"].str
        let full = (kind.isAddress ? [title] + subtitles : subtitles).joined(separator: ", ").orNil
        let contact = result["contacts"][0]
        let fullAddress: String? = if let full, let country, !full.hasSuffix(country) { "\(full), \(country)" } else { full }
        return Place(
            name: kind == .Address || kind == .Street ? (line ?? title) : title.calm(),
            position: position,
            kind: kind,
            service: .TomTom,
            sourceId: result["id"].str,
            address: Address(
                line: line,
                number: a["houseNumber"].str,
                street: street,
                neighborhood: a["neighborhood"].str ?? a["municipalitySubdivision"].str,
                postcode: a["postalCode"].str,
                city: a["municipality"].str,
                district: a["countrySecondarySubdivision"].str,
                region: a["countrySubdivision"].str,
                country: country,
                countryCode: a["countryCodeIso2"].str?.uppercased()
            ),
            fullAddress: fullAddress,
            category: types.first["name"].str,
            brand: result["poiBrands"][0]["name"].str,
            phone: contact["phones"][0].str,
            website: contact["websites"][0].str,
            hours: hours(result["openingHours"].list)
        )
    }

    /// The openings of the coming days, date by date, as a week.
    static func hours(_ days: [JSON]) -> OpeningHours? {
        var seen = Set<Int>()
        var periods = [Period]()
        for day in days {
            guard let weekday = day["date"].str.flatMap(LocalDate.parse)?.dayOfWeek.value else { continue }
            if !seen.insert(weekday).inserted { continue }
            for range in day["timeRanges"].list {
                guard let open = OpeningHours.time(range["start"].str ?? "") else { continue }
                guard let close = range["end"].str.flatMap({ end -> Int? in end == "24:00" ? DayTime.DAY : OpeningHours.time(end).map { t in t.hour * 60 + t.minute } }) else { continue }
                let from = open.hour * 60 + open.minute
                let ends = close <= from ? weekday % 7 + 1 : weekday
                periods.append(Period(DayTime(weekday, from), DayTime(ends, close)))
            }
        }
        return OpeningHours.ofOrNull(periods)
    }
}
