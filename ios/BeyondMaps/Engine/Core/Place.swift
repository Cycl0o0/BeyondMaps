/// A map service with a key of its own, in the order of the stripes a theme gives them.
enum Service: String, CaseIterable, Hashable, Codable {
    case Mapbox, Here, TomTom, Esri

    var label: String {
        switch self {
        case .Mapbox: "Mapbox"
        case .Here: "HERE"
        case .TomTom: "TomTom"
        case .Esri: "Esri"
        }
    }

    /// Its place among the services: the stripe a theme gives it.
    var ordinal: Int { Service.allCases.firstIndex(of: self)! }
}

/// What a result is, whichever service found it: decides its icon, and whether two results may be the same place.
enum Kind: String, CaseIterable, Hashable, Codable {
    case Food, Cafe, Bar, Bakery, Grocery, Shop, Pharmacy, Health, Fuel, Charging, Parking, Money, Hotel
    case Culture, Cinema, Park, Sport, School, Worship, Post, Services
    case Rail, Tram, Metro, Bus, Ferry, Airport
    case Place, Address, Street, Area

    var isTransit: Bool { [.Rail, .Tram, .Metro, .Bus, .Ferry, .Airport].contains(self) }

    /// Found by its address or name on the map rather than as a business.
    var isAddress: Bool { self == .Address || self == .Street || self == .Area }

    /// The kind a map or a service means by its words: Mapbox's `maki` and `class`, the categories of HERE's and TomTom's tiles.
    static func of(_ words: String?...) -> Kind { of(words) }

    static func of(_ words: [String?]) -> Kind {
        let text = words.compactMap { $0 }.joined(separator: " ").lowercased()
        func has(_ w: String...) -> Bool { w.contains { text.contains($0) } }
        // A barber is no bar, nor a beauty salon a place to show.
        if has("barber", "hairdress", "beauty", "estate", "insurance") { return .Place }
        if has("subway", "metro") { return .Metro }
        if has("tram", "light_rail", "light-rail", "rail-light") { return .Tram }
        if has("bus") { return .Bus }
        if has("ferry") { return .Ferry }
        if has("rail", "train") { return .Rail }
        if has("airport", "airfield") { return .Airport }
        if has("cafe", "coffee") { return .Cafe }
        if has("bakery", "pastry") { return .Bakery }
        if has("bar", "beer", "pub", "nightlife") { return .Bar }
        // A shop of food and drinks (TomTom, Foursquare) is a grocery, not a place to eat.
        if has("drinks shop", "drinks_shop", "food and beverage retail") { return .Grocery }
        if has("food", "restaurant", "pizza") { return .Food }
        if has("grocery", "supermarket", "convenience") { return .Grocery }
        if has("pharmacy", "drugstore") { return .Pharmacy }
        if has("medical", "hospital", "doctor", "dentist", "clinic") { return .Health }
        if has("charging") { return .Charging }
        if has("toilet", "drinking", "fountain", "information", "recycling", "police", "fire-station") { return .Services }
        if has("fuel", "gas") { return .Fuel }
        if has("parking") { return .Parking }
        if has("lodging", "hotel") { return .Hotel }
        if has("bank", "atm") { return .Money }
        if has("cinema", "movie") { return .Cinema }
        if has("museum", "arts", "theatre", "theater", "library", "historic", "monument", "attraction", "landmark", "music") { return .Culture }
        if has("park", "garden", "playground", "beach", "natural", "peak") { return .Park }
        // A hub of transport is no sport.
        if has("transport") { return .Place }
        if has("sport", "pitch", "stadium", "swimming", "fitness") { return .Sport }
        if has("school", "college", "university", "education") { return .School }
        if has("religious", "place_of_worship", "church", "mosque", "synagogue") { return .Worship }
        if has("post") { return .Post }
        if has("shop", "store", "clothing", "clothes", "commercial", "alcohol", "boutique") { return .Shop }
        return .Place
    }
}

struct Address: Hashable, Copying {
    /// The street line, in the order of the country: `9 Place de la République`.
    var line: String? = nil
    var number: String? = nil
    var street: String? = nil
    var neighborhood: String? = nil
    var postcode: String? = nil
    var city: String? = nil
    var district: String? = nil
    var region: String? = nil
    var country: String? = nil
    var countryCode: String? = nil

    /// `69003 Lyon`
    var town: String? { [postcode, city].compactMap { $0 }.joined(separator: " ").orNil }

    /// This address, its gaps filled from another description of the same spot.
    func or(_ other: Address) -> Address {
        Address(
            line: line ?? other.line, number: number ?? other.number, street: street ?? other.street, neighborhood: neighborhood ?? other.neighborhood, postcode: postcode ?? other.postcode,
            city: city ?? other.city, district: district ?? other.district, region: region ?? other.region, country: country ?? other.country, countryCode: countryCode ?? other.countryCode
        )
    }

    /// Where a place is, for someone who knows the region: the neighborhood and the city.
    var area: String? { [neighborhood.flatMap { $0 != city ? $0 : nil }, city ?? district ?? region].compactMap { $0 }.joined(separator: ", ").orNil }
}

/// A result of one service. Fields a service did not give are nil.
struct Place: Hashable, Copying {
    var name: String
    var position: LatLon
    var kind: Kind
    var service: Service?

    /// The service's own id, for asking it for more.
    var sourceId: String? = nil
    var address = Address()
    var fullAddress: String? = nil

    /// The category as the service names it, in the language asked for.
    var category: String? = nil
    var brand: String? = nil
    var phone: String? = nil
    var website: String? = nil
    var email: String? = nil
    var rating: Double? = nil
    var reviews: Int? = nil
    var price: String? = nil
    var hours: OpeningHours? = nil
    var photos: [String] = []
    var extras: [Pair<String, String>] = []

    /// Where to send someone going there, when it is not the place itself.
    var entrance: LatLon? = nil

    /// One line saying where it is.
    var `where`: String? { fullAddress ?? [address.line, address.town].compactMap { $0 }.joined(separator: ", ").orNil }
}

/// One place, as the services that know it describe it. `best` takes each detail from whoever gives it.
struct Found: Hashable {
    let best: Place
    let by: [Service: Place]

    var services: Set<Service> { Set(by.keys) }

    static func of(_ place: Place) -> Found { Found(best: place, by: place.service.map { [$0: place] } ?? [:]) }
}

/// A suggestion while typing.
enum Suggestion: Hashable {
    case OfPlace(Found)
    case OfCategory(Category)

    /// A text to search for (a brand, or what was typed).
    case OfText(String)

    var title: String {
        switch self {
        case .OfPlace(let found): found.best.name
        case .OfCategory(let category): category.rawValue
        case .OfText(let title): title
        }
    }
}

/// The categories offered in the app, with each service's id for them.
enum Category: String, CaseIterable, Hashable {
    case Restaurants, Cafes, Bars, Bakeries, Groceries, Pharmacies, Fuel, Charging, Parking, Atms, Hotels, Cinemas, Museums, Parks, Hospitals, PostOffices

    private var ids: (kind: Kind, mapbox: String, here: String, tomtom: String?, esri: String) {
        switch self {
        case .Restaurants: (.Food, "restaurant", "100-1000", "restaurant", "Restaurant")
        case .Cafes: (.Cafe, "cafe", "100-1100", "cafe", "Coffee Shop")
        case .Bars: (.Bar, "bar", "200-2000-0011", "bar", "Bar or Pub")
        case .Bakeries: (.Bakery, "bakery", "600-6300-0244", nil, "Bakery")
        case .Groceries: (.Grocery, "supermarket", "600-6300-0066", "supermarket", "Grocery")
        case .Pharmacies: (.Pharmacy, "pharmacy", "600-6400", "pharmacy", "Pharmacy")
        case .Fuel: (.Fuel, "gas_station", "700-7600-0116", "fuel_station", "Gas Station")
        case .Charging: (.Charging, "charging_station", "700-7600-0322", "charging_location", "EV Charging Station")
        case .Parking: (.Parking, "parking_lot", "800-8500", "parking_facility", "Parking")
        case .Atms: (.Money, "atm", "700-7010", "atm", "ATM")
        case .Hotels: (.Hotel, "hotel", "500-5000", "hotel", "Hotel")
        case .Cinemas: (.Cinema, "cinema", "200-2100", "cinema", "Cinema")
        case .Museums: (.Culture, "museum", "300-3100", "museum", "Museum")
        case .Parks: (.Park, "park", "550-5510", "park", "Park")
        case .Hospitals: (.Health, "hospital", "800-8000-0159", "hospital", "Hospital")
        case .PostOffices: (.Post, "post_office", "700-7450", "post_office", "Post Office")
        }
    }

    var kind: Kind { ids.kind }
    var mapbox: String { ids.mapbox }
    var here: String { ids.here }

    /// Nil where TomTom has no such type: searched for by name.
    var tomtom: String? { ids.tomtom }
    var esri: String { ids.esri }
}
