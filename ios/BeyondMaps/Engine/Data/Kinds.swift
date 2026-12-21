import Foundation

/// Each service's own categories, read as the app's kinds.
enum Kinds {
    private static let MAPBOX: KeyValuePairs<Kind, Set<String>> = [
        .Cafe: ["cafe", "coffee", "coffee_shop", "tea", "tea_house"],
        .Bakery: ["bakery", "pastry_shop"],
        .Bar: ["bar", "pub", "nightlife", "nightclub", "wine_bar", "brewery", "beer", "alcohol-shop"],
        .Grocery: ["grocery", "supermarket", "convenience_store", "convenience", "market"],
        .Pharmacy: ["pharmacy"],
        .Fuel: ["gas_station", "fuel"],
        .Charging: ["charging_station"],
        .Parking: ["parking_lot", "parking", "parking-garage"],
        .Money: ["atm", "bank"],
        .Hotel: ["hotel", "lodging", "motel", "hostel", "bed_and_breakfast", "vacation_rental"],
        .Cinema: ["cinema"],
        .Rail: ["railway_station", "rail", "train"],
        .Tram: ["light_rail_station", "rail-light", "tram"],
        .Metro: ["subway_station", "rail-metro", "metro"],
        .Bus: ["bus_station", "bus_stop", "bus"],
        .Ferry: ["ferry_terminal", "ferry"],
        .Airport: ["airport", "airfield"],
        .Park: ["park", "garden", "playground", "forest", "beach", "nature_reserve", "national_park", "state_park", "dog_park", "campground", "natural"],
        .Sport: ["fitness_center", "gym", "sports", "stadium", "pitch", "swimming_pool", "swimming", "golf", "soccer", "basketball", "tennis"],
        .School: ["school", "college", "university", "education", "kindergarten"],
        .Worship: ["church", "mosque", "synagogue", "temple", "place_of_worship", "religious-christian", "religious-muslim", "religious-jewish"],
        .Post: ["post_office", "post"],
        .Health: ["hospital", "doctors_office", "clinic", "dentist", "medical_practice", "health_services", "medical_clinic", "medical_laboratory"],
        .Culture: ["museum", "art_gallery", "theater", "theatre", "library", "tourist_attraction", "monument", "historic_site", "landmark", "castle", "music", "music_venue", "attraction", "zoo", "aquarium", "entertainment"],
        .Food: ["restaurant", "fast_food", "food", "food_and_drink", "fast-food", "pizza", "ice_cream", "ice-cream"],
        .Shop: ["shopping", "shop", "clothing_store", "shopping_mall", "clothing-store", "furniture_store", "electronics_shop", "department_store", "hairdresser", "bookstore", "florist", "jewelry_store"],
        .Services: ["services", "office", "government_offices", "police_station", "fire_station", "town-hall"],
    ]

    static func mapbox(_ ids: [String]) -> Kind { MAPBOX.first { _, names in ids.contains { names.contains($0) } }?.key ?? .Place }

    /// Ids too wide to name a place by.
    static let MAPBOX_WIDE: Set<String> = ["food", "food_and_drink", "shopping", "services", "shop", "transportation", "health_services", "nightlife", "outdoors", "entertainment", "education", "lodging"]

    static func here(_ id: String) -> Kind {
        let sub = id.count == 13 ? String(id.suffix(4)) : nil
        return switch id.take(8) {
        case "100-1000": .Food
        case "100-1100": .Cafe
        case "200-2000": .Bar
        case "200-2100": .Cinema
        case "200-2200", "300-3000", "300-3100", "550-5520", "800-8300", "800-8400": .Culture
        case "300-3200": .Worship
        case "400-4000": .Airport
        case "400-4100":
            switch sub {
            case "0035", "0038", "0039": .Rail
            case "0036", "0042", "0341": .Bus
            case "0037": .Metro
            case "0043", "0337", "0339", "0340", "0342": .Tram
            case "0044", "0045", "0046", "0338": .Ferry
            case "0348": .Parking
            case nil, "0040": .Bus
            default: .Services
            }
        case "500-5000", "500-5100": .Hotel
        case "550-5510": .Park
        case "600-6000": .Grocery
        case "600-6300": sub == "0244" ? .Bakery : .Grocery
        case "600-6400": .Pharmacy
        case "700-7000", "700-7010", "700-7050": .Money
        case "700-7450": .Post
        case "700-7600": ["0322", "0323", "0324"].contains(sub) ? .Charging : .Fuel
        case "800-8000": .Health
        case "800-8200": .School
        case "800-8500": .Parking
        case "800-8600": .Sport
        default:
            switch id.take(3) {
            case "100": .Food
            case "200": .Culture
            case "300": .Culture
            case "350": .Park
            case "600": .Shop
            case "700", "800": .Services
            default: .Place
            }
        }
    }

    static func tomtom(_ id: String, _ group: String?) -> Kind {
        if id == "cafe" || id == "coffee_shop" || id == "tea_house" { return .Cafe }
        if id == "bar" || id.hasSuffix("_bar") && id != "salad_bar" || id == "pub" || id == "nightclub" { return .Bar }
        if ["supermarket", "grocery_store", "greengrocer", "convenience_store", "hypermarket", "market", "food_drinks_grocers"].contains(id) { return .Grocery }
        if id == "fuel_station" { return .Fuel }
        if id == "charging_location" { return .Charging }
        if id == "cinema" || id == "movie_theater" { return .Cinema }
        if id == "pharmacy" { return .Pharmacy }
        if id.hasSuffix("post_office") { return .Post }
        if ["railway_station", "international_railroad_station", "national_railroad_station", "urban_station"].contains(id) { return .Rail }
        if ["subway_station", "subway_entrance"].contains(id) { return .Metro }
        if id == "streetcar_stop" { return .Tram }
        if ["bus_station", "bus_stop", "coach_stop", "public_transport_stop", "public_transport_station", "public_transport_platform"].contains(id) { return .Bus }
        if id == "ferry_terminal" { return .Ferry }
        if id == "airport" || id.hasSuffix("_airport") || id == "airfield" { return .Airport }
        return switch group {
        case "eat_and_drink": .Food
        case "shopping": .Shop
        case "parking": .Parking
        case "lodging": .Hotel
        case "cultural", "leisure": .Culture
        case "healthcare": .Health
        case "finance": .Money
        case "outdoor", "natural", "protected": .Park
        case "sport": .Sport
        case "education": .School
        case "religion": .Worship
        case "business", "public", "facilities", "emergency", "driving", "transport": .Services
        default: .Place
        }
    }

    static func esri(_ type: String) -> Kind {
        switch type {
        case "Coffee Shop", "Cafe": .Cafe
        case "Bakery": .Bakery
        case "Bar or Pub", "Dancing", "Karaoke", "Night Club", "Nightlife", "Winery": .Bar
        case "Cinema": .Cinema
        case "Grocery", "Convenience Store", "Market": .Grocery
        case "Pharmacy": .Pharmacy
        case "Gas Station": .Fuel
        case "EV Charging Station": .Charging
        case "Parking": .Parking
        case "ATM", "Bank": .Money
        case "Hotel", "Motel", "Hostel", "Bed and Breakfast", "Resort": .Hotel
        case "Hospital", "Medical Clinic", "Doctor", "Dentist": .Health
        case "Post Office": .Post
        case "Train Station": .Rail
        case "Metro Station": .Metro
        case "Bus Station", "Bus Stop": .Bus
        case "Ferry": .Ferry
        case "Airport", "Heliport": .Airport
        case "Museum", "Art Museum", "History Museum", "Science Museum", "Art Gallery", "Library", "Landmark", "Historical Monument", "Live Music", "Performing Arts", "Zoo", "Aquarium", "Tourist Attraction", "Ruin": .Culture
        case "Park", "Garden", "Beach", "Nature Reserve", "Playground", "Campground": .Park
        case "Fitness Center", "Sports Center", "Stadium", "Swimming Pool", "Sports Field": .Sport
        case "School", "College", "Other Education": .School
        case "Church", "Mosque", "Synagogue", "Place of Worship", "Other Religious Place", "Shrine", "Temple": .Worship
        case "Restaurant", "Fast Food", "Food", "Pizza", "Ice Cream Shop": .Food
        case "City Hall", "Government Office", "Police Station", "Fire Station", "Court House", "Embassy": .Services
        default: type.hasSuffix("Food") || type.hasSuffix("Restaurant") || type == "Seafood" ? .Food : type.hasSuffix("Store") || type.hasPrefix("Shop") ? .Shop : .Place
        }
    }
}
