package org.beyondmaps.core

/** A map service with a key of its own, in the order of the stripes a theme gives them. */
enum class Service(val label: String) {
    Mapbox("Mapbox"),
    Here("HERE"),
    TomTom("TomTom"),
    Esri("Esri"),
}

/** What a result is, whichever service found it: decides its icon, and whether two results may be the same place. */
enum class Kind {
    Food, Cafe, Bar, Bakery, Grocery, Shop, Pharmacy, Health, Fuel, Charging, Parking, Money, Hotel,
    Culture, Cinema, Park, Sport, School, Worship, Post, Services,
    Rail, Tram, Metro, Bus, Ferry, Airport,
    Place, Address, Street, Area;

    val isTransit: Boolean get() = this in Rail..Airport

    /** Found by its address or name on the map rather than as a business. */
    val isAddress: Boolean get() = this in setOf(Address, Street, Area)

    companion object {
        /** The kind a map or a service means by its words: Mapbox's `maki` and `class`, the categories of HERE's and TomTom's tiles. */
        fun of(vararg words: String?): Kind {
            val text = words.filterNotNull().joinToString(" ").lowercase()
            fun has(vararg w: String) = w.any { it in text }
            return when {
                // A barber is no bar, nor a beauty salon a place to show.
                has("barber", "hairdress", "beauty", "estate", "insurance") -> Place
                has("subway", "metro") -> Metro
                has("tram", "light_rail", "light-rail", "rail-light") -> Tram
                has("bus") -> Bus
                has("ferry") -> Ferry
                has("rail", "train") -> Rail
                has("airport", "airfield") -> Airport
                has("cafe", "coffee") -> Cafe
                has("bakery", "pastry") -> Bakery
                has("bar", "beer", "pub", "nightlife") -> Bar
                // A shop of food and drinks (TomTom, Foursquare) is a grocery, not a place to eat.
                has("drinks shop", "drinks_shop", "food and beverage retail") -> Grocery
                has("food", "restaurant", "pizza") -> Food
                has("grocery", "supermarket", "convenience") -> Grocery
                has("pharmacy", "drugstore") -> Pharmacy
                has("medical", "hospital", "doctor", "dentist", "clinic") -> Health
                has("charging") -> Charging
                has("toilet", "drinking", "fountain", "information", "recycling", "police", "fire-station") -> Services
                has("fuel", "gas") -> Fuel
                has("parking") -> Parking
                has("lodging", "hotel") -> Hotel
                has("bank", "atm") -> Money
                has("cinema", "movie") -> Cinema
                has("museum", "arts", "theatre", "theater", "library", "historic", "monument", "attraction", "landmark", "music") -> Culture
                has("park", "garden", "playground", "beach", "natural", "peak") -> Park
                // A hub of transport is no sport.
                has("transport") -> Place
                has("sport", "pitch", "stadium", "swimming", "fitness") -> Sport
                has("school", "college", "university", "education") -> School
                has("religious", "place_of_worship", "church", "mosque", "synagogue") -> Worship
                has("post") -> Post
                has("shop", "store", "clothing", "clothes", "commercial", "alcohol", "boutique") -> Shop
                else -> Place
            }
        }
    }
}

data class Address(
    /** The street line, in the order of the country: `9 Place de la République`. */
    val line: String? = null,
    val number: String? = null,
    val street: String? = null,
    val neighborhood: String? = null,
    val postcode: String? = null,
    val city: String? = null,
    val district: String? = null,
    val region: String? = null,
    val country: String? = null,
    val countryCode: String? = null,
) {
    /** `69003 Lyon` */
    val town: String? get() = listOfNotNull(postcode, city).joinToString(" ").ifEmpty { null }

    /** This address, its gaps filled from another description of the same spot. */
    fun or(other: Address) = Address(
        line ?: other.line, number ?: other.number, street ?: other.street, neighborhood ?: other.neighborhood, postcode ?: other.postcode, city ?: other.city,
        district ?: other.district, region ?: other.region, country ?: other.country, countryCode ?: other.countryCode,
    )

    /** Where a place is, for someone who knows the region: the neighborhood and the city. */
    val area: String? get() = listOfNotNull(neighborhood?.takeIf { it != city }, city ?: district ?: region).joinToString(", ").ifEmpty { null }
}

/** A result of one service. Fields a service did not give are null. */
data class Place(
    val name: String,
    val position: LatLon,
    val kind: Kind,
    val service: Service?,
    /** The service's own id, for asking it for more. */
    val sourceId: String? = null,
    val address: Address = Address(),
    val fullAddress: String? = null,
    /** The category as the service names it, in the language asked for. */
    val category: String? = null,
    val brand: String? = null,
    val phone: String? = null,
    val website: String? = null,
    val email: String? = null,
    val rating: Double? = null,
    val reviews: Int? = null,
    val price: String? = null,
    val hours: OpeningHours? = null,
    val photos: List<String> = emptyList(),
    val extras: List<Pair<String, String>> = emptyList(),
    /** Where to send someone going there, when it is not the place itself. */
    val entrance: LatLon? = null,
) {
    /** One line saying where it is. */
    val where: String?
        get() = fullAddress ?: listOfNotNull(address.line, address.town).joinToString(", ").ifEmpty { null }
}

/** One place, as the services that know it describe it. [best] takes each detail from whoever gives it. */
data class Found(val best: Place, val by: Map<Service, Place>) {
    val services: Set<Service> get() = by.keys

    companion object {
        fun of(place: Place) = Found(place, place.service?.let { mapOf(it to place) } ?: emptyMap())
    }
}

/** A suggestion while typing. */
sealed interface Suggestion {
    val title: String

    data class OfPlace(val found: Found) : Suggestion {
        override val title get() = found.best.name
    }

    data class OfCategory(val category: Category) : Suggestion {
        override val title get() = category.name
    }

    /** A text to search for (a brand, or what was typed). */
    data class OfText(override val title: String) : Suggestion
}

/** The categories offered in the app, with each service's id for them. */
enum class Category(val kind: Kind, val mapbox: String, val here: String, /** Null where TomTom has no such type: searched for by name. */ val tomtom: String?, val esri: String) {
    Restaurants(Kind.Food, "restaurant", "100-1000", "restaurant", "Restaurant"),
    Cafes(Kind.Cafe, "cafe", "100-1100", "cafe", "Coffee Shop"),
    Bars(Kind.Bar, "bar", "200-2000-0011", "bar", "Bar or Pub"),
    Bakeries(Kind.Bakery, "bakery", "600-6300-0244", null, "Bakery"),
    Groceries(Kind.Grocery, "supermarket", "600-6300-0066", "supermarket", "Grocery"),
    Pharmacies(Kind.Pharmacy, "pharmacy", "600-6400", "pharmacy", "Pharmacy"),
    Fuel(Kind.Fuel, "gas_station", "700-7600-0116", "fuel_station", "Gas Station"),
    Charging(Kind.Charging, "charging_station", "700-7600-0322", "charging_location", "EV Charging Station"),
    Parking(Kind.Parking, "parking_lot", "800-8500", "parking_facility", "Parking"),
    Atms(Kind.Money, "atm", "700-7010", "atm", "ATM"),
    Hotels(Kind.Hotel, "hotel", "500-5000", "hotel", "Hotel"),
    Cinemas(Kind.Cinema, "cinema", "200-2100", "cinema", "Cinema"),
    Museums(Kind.Culture, "museum", "300-3100", "museum", "Museum"),
    Parks(Kind.Park, "park", "550-5510", "park", "Park"),
    Hospitals(Kind.Health, "hospital", "800-8000-0159", "hospital", "Hospital"),
    PostOffices(Kind.Post, "post_office", "700-7450", "post_office", "Post Office"),
}
