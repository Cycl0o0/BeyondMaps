import Foundation

extension Http {
    /// Esri's services answer some errors with HTTP 200 and the error in the body.
    func esri(_ key: String, _ url: String, _ query: Query) async throws -> JSON {
        if key.isEmpty { throw ServiceException(.NoKey, EsriPlaces.NAME) }
        return try checked(await json(EsriPlaces.NAME, Http.get(url, query, headers: ["X-Esri-Authorization": "Bearer \(key)"]), secret: key))
    }
}

func checked(_ answer: JSON) throws -> JSON {
    guard let code = answer["error"]["code"].int else { return answer }
    let detail = [answer["error"]["message"].str, answer["error"]["details"][0].str].compactMap { $0 }.joined(separator: ": ")
    throw Http.failure(EsriPlaces.NAME, (400...599).contains(code) ? code : 500, detail, "")
}

/// The ArcGIS Geocoding service, which finds businesses too.
final class EsriPlaces: PlaceService {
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

    let service = Service.Esri
    var available: Bool { !key.isEmpty }

    /// Esri counts results, not requests.
    private func find(_ limit: Int, _ query: Query) async throws -> [Place] {
        if !available { throw ServiceException(.NoKey, EsriPlaces.NAME) }
        try quota.spend(.EsriGeocoding, limit)
        return try await http.esri(key, "\(EsriPlaces.BASE)/findAddressCandidates", ["f": "json", "outFields": EsriPlaces.FIELDS, "maxLocations": "\(limit)", "langCode": language()] + query)["candidates"]
            .list.compactMap { EsriPlaces.place($0["attributes"], $0["location"], $0["address"].str) }
    }

    func search(_ text: String, _ near: LatLon?, _ within: Bounds?, _ limit: Int) async throws -> [Place] {
        try await find(limit.clamped(1, 20), ["SingleLine": text.take(200), "location": near?.lonLat(), "searchExtent": within?.box()])
    }

    func category(_ category: Category, _ name: String, _ center: LatLon, _ radiusM: Double, _ limit: Int) async throws -> [Place] {
        try await find(limit.clamped(1, 20), ["category": category.esri, "location": center.lonLat(), "searchExtent": Geodesy.boundsAround(center, radiusM).box()])
            .filter { !$0.kind.isAddress }
    }

    func lookup(_ name: String, _ at: LatLon) async throws -> [Place] {
        try await find(3, ["SingleLine": name.take(200), "category": "POI", "location": at.lonLat(), "searchExtent": Geodesy.boundsAround(at, 400.0).box()])
    }

    func reverse(_ at: LatLon) async throws -> Place? {
        if !available { throw ServiceException(.NoKey, EsriPlaces.NAME) }
        try quota.spend(.EsriGeocoding)
        let answer: JSON
        do {
            answer = try await http.esri(key, "\(EsriPlaces.BASE)/reverseGeocode", ["f": "json", "location": at.lonLat(), "langCode": language(), "featureTypes": "PointAddress,StreetAddress,StreetName,Locality"])
        } catch let e as ServiceException {
            // Nothing within reach of the point is an answer, not a failure.
            if e.failure == .BadRequest && e.message.contains("Unable to find address") { return nil }
            throw e
        }
        return EsriPlaces.place(answer["address"], answer["location"], answer["address"]["Match_addr"].str)
    }

    static let NAME = "Esri"
    private static let BASE = "https://geocode-api.arcgis.com/arcgis/rest/services/World/GeocodeServer"
    private static let FIELDS = "PlaceName,Place_addr,Addr_type,Type,Phone,URL,StAddr,AddNum,Nbrhd,District,City,Subregion,Region,RegionAbbr,Postal,Country,CntryName,ShortLabel,LongLabel"

    /// A candidate's attributes, or the `address` object of a reverse geocoding, which names some of them otherwise.
    static func place(_ a: JSON?, _ location: JSON?, _ label: String?) -> Place? {
        guard let position = LatLon.of(location["y"].num, location["x"].num) else { return nil }
        let type = a["Type"].str
        let kind: Kind =
            switch a["Addr_type"].str {
            case "POI": type.map(Kinds.esri) ?? .Place
            case "PointAddress", "StreetAddress", "StreetAddressExt", "BuildingName", "Subaddress": .Address
            case "StreetName", "StreetMidBlock", "StreetBetween", "DistanceMarker", "StreetInt": .Street
            default: .Area
            }
        let line = a["StAddr"].str ?? a["Address"].str
        let number = a["AddNum"].str
        guard let name = a["PlaceName"].str ?? (kind.isAddress && kind != .Area ? line : nil) ?? a["ShortLabel"].str ?? a["Match_addr"].str ?? label else { return nil }
        let country = a["CntryName"].str
        let code = a["Country"].str ?? a["CountryCode"].str
        // The geocoder's own lines end with a country code, or with nothing.
        let full = (a["Place_addr"].str ?? a["LongLabel"].str ?? label)?.dropping(suffix: code.map { ", \($0)" } ?? "").dropping(prefix: kind == .Place || !kind.isAddress ? "\(name), " : "")
        let fullAddress: String? = if let full, let country, !full.hasSuffix(country) { "\(full), \(country)" } else { full }
        return Place(
            name: name.calm(),
            position: position,
            kind: kind,
            service: .Esri,
            address: Address(
                line: line,
                number: number,
                street: line.map { line in if let number { line.dropping(prefix: number).dropping(suffix: number).trimmingCharacters(in: CharacterSet(charactersIn: " ,")) } else { line } }.clean(),
                neighborhood: a["Nbrhd"].str ?? a["Neighborhood"].str ?? a["District"].str,
                postcode: a["Postal"].str,
                city: a["City"].str,
                district: a["Subregion"].str,
                region: a["Region"].str,
                country: country,
                countryCode: countryCode(code)
            ),
            fullAddress: fullAddress,
            category: !kind.isAddress ? type : nil,
            // `+(33)-(1)-99001234` → `+33 1 99001234`
            phone: a["Phone"].str?.replacingOccurrences(of: "(", with: "").replacingOccurrences(of: ")", with: "").replacingOccurrences(of: "-", with: " "),
            website: a["URL"].str
        )
    }
}
