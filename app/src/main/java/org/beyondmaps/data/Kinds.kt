package org.beyondmaps.data

import org.beyondmaps.core.Kind

/** Each service's own categories, read as the app's kinds. */
internal object Kinds {
    private val MAPBOX = mapOf(
        Kind.Cafe to setOf("cafe", "coffee", "coffee_shop", "tea", "tea_house"),
        Kind.Bakery to setOf("bakery", "pastry_shop"),
        Kind.Bar to setOf("bar", "pub", "nightlife", "nightclub", "wine_bar", "brewery", "beer", "alcohol-shop"),
        Kind.Grocery to setOf("grocery", "supermarket", "convenience_store", "convenience", "market"),
        Kind.Pharmacy to setOf("pharmacy"),
        Kind.Fuel to setOf("gas_station", "fuel"),
        Kind.Charging to setOf("charging_station"),
        Kind.Parking to setOf("parking_lot", "parking", "parking-garage"),
        Kind.Money to setOf("atm", "bank"),
        Kind.Hotel to setOf("hotel", "lodging", "motel", "hostel", "bed_and_breakfast", "vacation_rental"),
        Kind.Cinema to setOf("cinema"),
        Kind.Rail to setOf("railway_station", "rail", "train"),
        Kind.Tram to setOf("light_rail_station", "rail-light", "tram"),
        Kind.Metro to setOf("subway_station", "rail-metro", "metro"),
        Kind.Bus to setOf("bus_station", "bus_stop", "bus"),
        Kind.Ferry to setOf("ferry_terminal", "ferry"),
        Kind.Airport to setOf("airport", "airfield"),
        Kind.Park to setOf("park", "garden", "playground", "forest", "beach", "nature_reserve", "national_park", "state_park", "dog_park", "campground", "natural"),
        Kind.Sport to setOf("fitness_center", "gym", "sports", "stadium", "pitch", "swimming_pool", "swimming", "golf", "soccer", "basketball", "tennis"),
        Kind.School to setOf("school", "college", "university", "education", "kindergarten"),
        Kind.Worship to setOf("church", "mosque", "synagogue", "temple", "place_of_worship", "religious-christian", "religious-muslim", "religious-jewish"),
        Kind.Post to setOf("post_office", "post"),
        Kind.Health to setOf("hospital", "doctors_office", "clinic", "dentist", "medical_practice", "health_services", "medical_clinic", "medical_laboratory"),
        Kind.Culture to setOf("museum", "art_gallery", "theater", "theatre", "library", "tourist_attraction", "monument", "historic_site", "landmark", "castle", "music", "music_venue", "attraction", "zoo", "aquarium", "entertainment"),
        Kind.Food to setOf("restaurant", "fast_food", "food", "food_and_drink", "fast-food", "pizza", "ice_cream", "ice-cream"),
        Kind.Shop to setOf("shopping", "shop", "clothing_store", "shopping_mall", "clothing-store", "furniture_store", "electronics_shop", "department_store", "hairdresser", "bookstore", "florist", "jewelry_store"),
        Kind.Services to setOf("services", "office", "government_offices", "police_station", "fire_station", "town-hall"),
    )

    fun mapbox(ids: Collection<String>): Kind =
        MAPBOX.entries.firstOrNull { (_, names) -> ids.any { it in names } }?.key ?: Kind.Place

    /** Ids too wide to name a place by. */
    val MAPBOX_WIDE = setOf("food", "food_and_drink", "shopping", "services", "shop", "transportation", "health_services", "nightlife", "outdoors", "entertainment", "education", "lodging")

    fun here(id: String): Kind {
        val sub = id.takeLast(4).takeIf { id.length == 13 }
        return when (id.take(8)) {
            "100-1000" -> Kind.Food
            "100-1100" -> Kind.Cafe
            "200-2000" -> Kind.Bar
            "200-2100" -> Kind.Cinema
            "200-2200", "300-3000", "300-3100", "550-5520", "800-8300", "800-8400" -> Kind.Culture
            "300-3200" -> Kind.Worship
            "400-4000" -> Kind.Airport
            "400-4100" -> when (sub) {
                "0035", "0038", "0039" -> Kind.Rail
                "0036", "0042", "0341" -> Kind.Bus
                "0037" -> Kind.Metro
                "0043", "0337", "0339", "0340", "0342" -> Kind.Tram
                "0044", "0045", "0046", "0338" -> Kind.Ferry
                "0348" -> Kind.Parking
                null, "0040" -> Kind.Bus
                else -> Kind.Services
            }
            "500-5000", "500-5100" -> Kind.Hotel
            "550-5510" -> Kind.Park
            "600-6000" -> Kind.Grocery
            "600-6300" -> if (sub == "0244") Kind.Bakery else Kind.Grocery
            "600-6400" -> Kind.Pharmacy
            "700-7000", "700-7010", "700-7050" -> Kind.Money
            "700-7450" -> Kind.Post
            "700-7600" -> if (sub in setOf("0322", "0323", "0324")) Kind.Charging else Kind.Fuel
            "800-8000" -> Kind.Health
            "800-8200" -> Kind.School
            "800-8500" -> Kind.Parking
            "800-8600" -> Kind.Sport
            else -> when (id.take(3)) {
                "100" -> Kind.Food
                "200" -> Kind.Culture
                "300" -> Kind.Culture
                "350" -> Kind.Park
                "600" -> Kind.Shop
                "700", "800" -> Kind.Services
                else -> Kind.Place
            }
        }
    }

    fun tomtom(id: String, group: String?): Kind = when {
        id == "cafe" || id == "coffee_shop" || id == "tea_house" -> Kind.Cafe
        id == "bar" || id.endsWith("_bar") && id != "salad_bar" || id == "pub" || id == "nightclub" -> Kind.Bar
        id in setOf("supermarket", "grocery_store", "greengrocer", "convenience_store", "hypermarket", "market", "food_drinks_grocers") -> Kind.Grocery
        id == "fuel_station" -> Kind.Fuel
        id == "charging_location" -> Kind.Charging
        id == "cinema" || id == "movie_theater" -> Kind.Cinema
        id == "pharmacy" -> Kind.Pharmacy
        id.endsWith("post_office") -> Kind.Post
        id in setOf("railway_station", "international_railroad_station", "national_railroad_station", "urban_station") -> Kind.Rail
        id in setOf("subway_station", "subway_entrance") -> Kind.Metro
        id == "streetcar_stop" -> Kind.Tram
        id in setOf("bus_station", "bus_stop", "coach_stop", "public_transport_stop", "public_transport_station", "public_transport_platform") -> Kind.Bus
        id == "ferry_terminal" -> Kind.Ferry
        id == "airport" || id.endsWith("_airport") || id == "airfield" -> Kind.Airport
        else -> when (group) {
            "eat_and_drink" -> Kind.Food
            "shopping" -> Kind.Shop
            "parking" -> Kind.Parking
            "lodging" -> Kind.Hotel
            "cultural", "leisure" -> Kind.Culture
            "healthcare" -> Kind.Health
            "finance" -> Kind.Money
            "outdoor", "natural", "protected" -> Kind.Park
            "sport" -> Kind.Sport
            "education" -> Kind.School
            "religion" -> Kind.Worship
            "business", "public", "facilities", "emergency", "driving", "transport" -> Kind.Services
            else -> Kind.Place
        }
    }

    fun esri(type: String): Kind = when (type) {
        "Coffee Shop", "Cafe" -> Kind.Cafe
        "Bakery" -> Kind.Bakery
        "Bar or Pub", "Dancing", "Karaoke", "Night Club", "Nightlife", "Winery" -> Kind.Bar
        "Cinema" -> Kind.Cinema
        "Grocery", "Convenience Store", "Market" -> Kind.Grocery
        "Pharmacy" -> Kind.Pharmacy
        "Gas Station" -> Kind.Fuel
        "EV Charging Station" -> Kind.Charging
        "Parking" -> Kind.Parking
        "ATM", "Bank" -> Kind.Money
        "Hotel", "Motel", "Hostel", "Bed and Breakfast", "Resort" -> Kind.Hotel
        "Hospital", "Medical Clinic", "Doctor", "Dentist" -> Kind.Health
        "Post Office" -> Kind.Post
        "Train Station" -> Kind.Rail
        "Metro Station" -> Kind.Metro
        "Bus Station", "Bus Stop" -> Kind.Bus
        "Ferry" -> Kind.Ferry
        "Airport", "Heliport" -> Kind.Airport
        "Museum", "Art Museum", "History Museum", "Science Museum", "Art Gallery", "Library", "Landmark", "Historical Monument", "Live Music", "Performing Arts", "Zoo", "Aquarium", "Tourist Attraction", "Ruin" -> Kind.Culture
        "Park", "Garden", "Beach", "Nature Reserve", "Playground", "Campground" -> Kind.Park
        "Fitness Center", "Sports Center", "Stadium", "Swimming Pool", "Sports Field" -> Kind.Sport
        "School", "College", "Other Education" -> Kind.School
        "Church", "Mosque", "Synagogue", "Place of Worship", "Other Religious Place", "Shrine", "Temple" -> Kind.Worship
        "Restaurant", "Fast Food", "Food", "Pizza", "Ice Cream Shop" -> Kind.Food
        "City Hall", "Government Office", "Police Station", "Fire Station", "Court House", "Embassy" -> Kind.Services
        else -> if (type.endsWith("Food") || type.endsWith("Restaurant") || type == "Seafood") Kind.Food else if (type.endsWith("Store") || type.startsWith("Shop")) Kind.Shop else Kind.Place
    }
}
