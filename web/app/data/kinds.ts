import type { Kind } from "../core/place.ts";

/** Each service's own categories, read as the app's kinds. */

const MAPBOX: readonly [Kind, ReadonlySet<string>][] = [
	["Cafe", new Set(["cafe", "coffee", "coffee_shop", "tea", "tea_house"])],
	["Bakery", new Set(["bakery", "pastry_shop"])],
	["Bar", new Set(["bar", "pub", "nightlife", "nightclub", "wine_bar", "brewery", "beer", "alcohol-shop"])],
	["Grocery", new Set(["grocery", "supermarket", "convenience_store", "convenience", "market"])],
	["Pharmacy", new Set(["pharmacy"])],
	["Fuel", new Set(["gas_station", "fuel"])],
	["Charging", new Set(["charging_station"])],
	["Parking", new Set(["parking_lot", "parking", "parking-garage"])],
	["Money", new Set(["atm", "bank"])],
	["Hotel", new Set(["hotel", "lodging", "motel", "hostel", "bed_and_breakfast", "vacation_rental"])],
	["Cinema", new Set(["cinema"])],
	["Rail", new Set(["railway_station", "rail", "train"])],
	["Tram", new Set(["light_rail_station", "rail-light", "tram"])],
	["Metro", new Set(["subway_station", "rail-metro", "metro"])],
	["Bus", new Set(["bus_station", "bus_stop", "bus"])],
	["Ferry", new Set(["ferry_terminal", "ferry"])],
	["Airport", new Set(["airport", "airfield"])],
	["Park", new Set(["park", "garden", "playground", "forest", "beach", "nature_reserve", "national_park", "state_park", "dog_park", "campground", "natural"])],
	["Sport", new Set(["fitness_center", "gym", "sports", "stadium", "pitch", "swimming_pool", "swimming", "golf", "soccer", "basketball", "tennis"])],
	["School", new Set(["school", "college", "university", "education", "kindergarten"])],
	["Worship", new Set(["church", "mosque", "synagogue", "temple", "place_of_worship", "religious-christian", "religious-muslim", "religious-jewish"])],
	["Post", new Set(["post_office", "post"])],
	["Health", new Set(["hospital", "doctors_office", "clinic", "dentist", "medical_practice", "health_services", "medical_clinic", "medical_laboratory"])],
	["Culture", new Set(["museum", "art_gallery", "theater", "theatre", "library", "tourist_attraction", "monument", "historic_site", "landmark", "castle", "music", "music_venue", "attraction", "zoo", "aquarium", "entertainment"])],
	["Food", new Set(["restaurant", "fast_food", "food", "food_and_drink", "fast-food", "pizza", "ice_cream", "ice-cream"])],
	["Shop", new Set(["shopping", "shop", "clothing_store", "shopping_mall", "clothing-store", "furniture_store", "electronics_shop", "department_store", "hairdresser", "bookstore", "florist", "jewelry_store"])],
	["Services", new Set(["services", "office", "government_offices", "police_station", "fire_station", "town-hall"])],
];

export const mapboxKind = (ids: string[]): Kind => MAPBOX.find(([, names]) => ids.some((id) => names.has(id)))?.[0] ?? "Place";

/** Ids too wide to name a place by. */
export const MAPBOX_WIDE: ReadonlySet<string> = new Set(["food", "food_and_drink", "shopping", "services", "shop", "transportation", "health_services", "nightlife", "outdoors", "entertainment", "education", "lodging"]);

const HERE: Record<string, Kind> = {
	"100-1000": "Food", "100-1100": "Cafe", "200-2000": "Bar", "200-2100": "Cinema",
	"200-2200": "Culture", "300-3000": "Culture", "300-3100": "Culture", "550-5520": "Culture", "800-8300": "Culture", "800-8400": "Culture",
	"300-3200": "Worship", "400-4000": "Airport", "500-5000": "Hotel", "500-5100": "Hotel", "550-5510": "Park", "600-6000": "Grocery", "600-6400": "Pharmacy",
	"700-7000": "Money", "700-7010": "Money", "700-7050": "Money", "700-7450": "Post", "800-8000": "Health", "800-8200": "School", "800-8500": "Parking", "800-8600": "Sport",
};

const HERE_STATIONS: Record<string, Kind> = {
	"0035": "Rail", "0038": "Rail", "0039": "Rail", "0036": "Bus", "0042": "Bus", "0341": "Bus", "0040": "Bus", "0037": "Metro",
	"0043": "Tram", "0337": "Tram", "0339": "Tram", "0340": "Tram", "0342": "Tram", "0044": "Ferry", "0045": "Ferry", "0046": "Ferry", "0338": "Ferry", "0348": "Parking",
};

const HERE_FAMILIES: Record<string, Kind> = { "100": "Food", "200": "Culture", "300": "Culture", "350": "Park", "600": "Shop", "700": "Services", "800": "Services" };

export function hereKind(id: string): Kind {
	const sub = id.length === 13 ? id.slice(-4) : null;
	const group = id.slice(0, 8);
	if (group === "400-4100") return sub === null ? "Bus" : (HERE_STATIONS[sub] ?? "Services");
	if (group === "600-6300") return sub === "0244" ? "Bakery" : "Grocery";
	if (group === "700-7600") return sub === "0322" || sub === "0323" || sub === "0324" ? "Charging" : "Fuel";
	return HERE[group] ?? HERE_FAMILIES[id.slice(0, 3)] ?? "Place";
}

const TOMTOM_GROUPS: Record<string, Kind> = {
	eat_and_drink: "Food", shopping: "Shop", parking: "Parking", lodging: "Hotel", cultural: "Culture", leisure: "Culture", healthcare: "Health", finance: "Money",
	outdoor: "Park", natural: "Park", protected: "Park", sport: "Sport", education: "School", religion: "Worship",
	business: "Services", public: "Services", facilities: "Services", emergency: "Services", driving: "Services", transport: "Services",
};

export function tomtomKind(id: string, group: string | null): Kind {
	const any = (...ids: string[]) => ids.includes(id);
	if (any("cafe", "coffee_shop", "tea_house")) return "Cafe";
	if (any("bar", "pub", "nightclub") || (id.endsWith("_bar") && id !== "salad_bar")) return "Bar";
	if (any("supermarket", "grocery_store", "greengrocer", "convenience_store", "hypermarket", "market", "food_drinks_grocers")) return "Grocery";
	if (id === "fuel_station") return "Fuel";
	if (id === "charging_location") return "Charging";
	if (any("cinema", "movie_theater")) return "Cinema";
	if (id === "pharmacy") return "Pharmacy";
	if (id.endsWith("post_office")) return "Post";
	if (any("railway_station", "international_railroad_station", "national_railroad_station", "urban_station")) return "Rail";
	if (any("subway_station", "subway_entrance")) return "Metro";
	if (id === "streetcar_stop") return "Tram";
	if (any("bus_station", "bus_stop", "coach_stop", "public_transport_stop", "public_transport_station", "public_transport_platform")) return "Bus";
	if (id === "ferry_terminal") return "Ferry";
	if (any("airport", "airfield") || id.endsWith("_airport")) return "Airport";
	return (group && TOMTOM_GROUPS[group]) || "Place";
}

const ESRI: readonly [Kind, string[]][] = [
	["Cafe", ["Coffee Shop", "Cafe"]], ["Bakery", ["Bakery"]], ["Bar", ["Bar or Pub", "Dancing", "Karaoke", "Night Club", "Nightlife", "Winery"]], ["Cinema", ["Cinema"]],
	["Grocery", ["Grocery", "Convenience Store", "Market"]], ["Pharmacy", ["Pharmacy"]], ["Fuel", ["Gas Station"]], ["Charging", ["EV Charging Station"]], ["Parking", ["Parking"]],
	["Money", ["ATM", "Bank"]], ["Hotel", ["Hotel", "Motel", "Hostel", "Bed and Breakfast", "Resort"]], ["Health", ["Hospital", "Medical Clinic", "Doctor", "Dentist"]], ["Post", ["Post Office"]],
	["Rail", ["Train Station"]], ["Metro", ["Metro Station"]], ["Bus", ["Bus Station", "Bus Stop"]], ["Ferry", ["Ferry"]], ["Airport", ["Airport", "Heliport"]],
	["Culture", ["Museum", "Art Museum", "History Museum", "Science Museum", "Art Gallery", "Library", "Landmark", "Historical Monument", "Live Music", "Performing Arts", "Zoo", "Aquarium", "Tourist Attraction", "Ruin"]],
	["Park", ["Park", "Garden", "Beach", "Nature Reserve", "Playground", "Campground"]], ["Sport", ["Fitness Center", "Sports Center", "Stadium", "Swimming Pool", "Sports Field"]],
	["School", ["School", "College", "Other Education"]], ["Worship", ["Church", "Mosque", "Synagogue", "Place of Worship", "Other Religious Place", "Shrine", "Temple"]],
	["Food", ["Restaurant", "Fast Food", "Food", "Pizza", "Ice Cream Shop"]], ["Services", ["City Hall", "Government Office", "Police Station", "Fire Station", "Court House", "Embassy"]],
];

export function esriKind(type: string): Kind {
	const known = ESRI.find(([, types]) => types.includes(type))?.[0];
	if (known) return known;
	if (type.endsWith("Food") || type.endsWith("Restaurant") || type === "Seafood") return "Food";
	return type.endsWith("Store") || type.startsWith("Shop") ? "Shop" : "Place";
}
