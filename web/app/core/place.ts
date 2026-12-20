import type { OpeningHours } from "./hours.ts";
import type { LatLon } from "./latlon.ts";

/** A map service with a key of its own, in the order of the stripes a theme gives them. */
export const SERVICES = ["Mapbox", "Here", "TomTom", "Esri"] as const;
export type Service = (typeof SERVICES)[number];
export const serviceLabel: Record<Service, string> = { Mapbox: "Mapbox", Here: "HERE", TomTom: "TomTom", Esri: "Esri" };

/** What the services that know something say of it, in their order. */
export type By<T> = Partial<Record<Service, T>>;

export const entries = <T>(by: By<T>): [Service, T][] => SERVICES.flatMap((s) => (by[s] === undefined ? [] : [[s, by[s]] as [Service, T]]));
export const keysOf = (by: By<unknown>): Service[] => SERVICES.filter((s) => by[s] !== undefined);

/** What a result is, whichever service found it: decides its icon, and whether two results may be the same place. */
export type Kind =
	| "Food" | "Cafe" | "Bar" | "Bakery" | "Grocery" | "Shop" | "Pharmacy" | "Health" | "Fuel" | "Charging" | "Parking" | "Money" | "Hotel"
	| "Culture" | "Cinema" | "Park" | "Sport" | "School" | "Worship" | "Post" | "Services"
	| "Rail" | "Tram" | "Metro" | "Bus" | "Ferry" | "Airport"
	| "Place" | "Address" | "Street" | "Area";

export const isTransit = (kind: Kind): boolean => ["Rail", "Tram", "Metro", "Bus", "Ferry", "Airport"].includes(kind);

/** Found by its address or name on the map rather than as a business. */
export const isAddress = (kind: Kind): boolean => kind === "Address" || kind === "Street" || kind === "Area";

export interface Address {
	/** The street line, in the order of the country: `9 Place de la République`. */
	line?: string | null;
	number?: string | null;
	street?: string | null;
	neighborhood?: string | null;
	postcode?: string | null;
	city?: string | null;
	district?: string | null;
	region?: string | null;
	country?: string | null;
	countryCode?: string | null;
}

/** `69003 Lyon` */
export const townOf = (a: Address): string | null => [a.postcode, a.city].filter(Boolean).join(" ") || null;

/** This address, its gaps filled from another description of the same spot. */
export function orElse(a: Address, b: Address): Address {
	const out: Address = { ...b };
	for (const [k, v] of Object.entries(a)) if (v !== null && v !== undefined) out[k as keyof Address] = v;
	return out;
}

/** Where a place is, for someone who knows the region: the neighborhood and the city. */
export const areaOf = (a: Address): string | null => [a.neighborhood !== a.city ? a.neighborhood : null, a.city ?? a.district ?? a.region].filter(Boolean).join(", ") || null;

/** A result of one service. What a service did not give is absent. */
export interface Place {
	name: string;
	position: LatLon;
	kind: Kind;
	service: Service | null;
	/** The service's own id, for asking it for more. */
	sourceId?: string | null;
	address: Address;
	fullAddress?: string | null;
	/** The category as the service names it, in the language asked for. */
	category?: string | null;
	brand?: string | null;
	phone?: string | null;
	website?: string | null;
	email?: string | null;
	rating?: number | null;
	reviews?: number | null;
	price?: string | null;
	hours?: OpeningHours | null;
	photos?: string[];
	extras?: [string, string][];
	/** Where to send someone going there, when it is not the place itself. */
	entrance?: LatLon | null;
}

/** One line saying where it is. */
export const whereOf = (p: Place): string | null => p.fullAddress ?? ([p.address.line, townOf(p.address)].filter(Boolean).join(", ") || null);

/** One place, as the services that know it describe it. [best] takes each detail from whoever gives it. */
export interface Found {
	readonly best: Place;
	readonly by: By<Place>;
}

export const foundOf = (place: Place): Found => ({ best: place, by: place.service ? { [place.service]: place } : {} });

/** A suggestion while typing: a place, or a text to search for (a brand, or what was typed). */
export type Suggestion = { type: "place"; found: Found } | { type: "text"; title: string };

export interface Category {
	id: string;
	kind: Kind;
	mapbox: string;
	here: string;
	/** Null where TomTom has no such type: searched for by name. */
	tomtom: string | null;
	esri: string;
}

const category = (id: string, kind: Kind, mapbox: string, here: string, tomtom: string | null, esri: string): Category => ({ id, kind, mapbox, here, tomtom, esri });

/** The categories offered in the app, with each service's id for them. */
export const CATEGORIES: readonly Category[] = [
	category("Restaurants", "Food", "restaurant", "100-1000", "restaurant", "Restaurant"),
	category("Cafes", "Cafe", "cafe", "100-1100", "cafe", "Coffee Shop"),
	category("Bars", "Bar", "bar", "200-2000-0011", "bar", "Bar or Pub"),
	category("Bakeries", "Bakery", "bakery", "600-6300-0244", null, "Bakery"),
	category("Groceries", "Grocery", "supermarket", "600-6300-0066", "supermarket", "Grocery"),
	category("Pharmacies", "Pharmacy", "pharmacy", "600-6400", "pharmacy", "Pharmacy"),
	category("Fuel", "Fuel", "gas_station", "700-7600-0116", "fuel_station", "Gas Station"),
	category("Charging", "Charging", "charging_station", "700-7600-0322", "charging_location", "EV Charging Station"),
	category("Parking", "Parking", "parking_lot", "800-8500", "parking_facility", "Parking"),
	category("Atms", "Money", "atm", "700-7010", "atm", "ATM"),
	category("Hotels", "Hotel", "hotel", "500-5000", "hotel", "Hotel"),
	category("Cinemas", "Cinema", "cinema", "200-2100", "cinema", "Cinema"),
	category("Museums", "Culture", "museum", "300-3100", "museum", "Museum"),
	category("Parks", "Park", "park", "550-5510", "park", "Park"),
	category("Hospitals", "Health", "hospital", "800-8000-0159", "hospital", "Hospital"),
	category("PostOffices", "Post", "post_office", "700-7450", "post_office", "Post Office"),
];

/** What a place is, from whatever its makers call it: Mapbox's `maki` and `class`, the categories of HERE's and TomTom's tiles (Kind.of). */
export function kindOf(words: readonly (string | null | undefined)[]): Kind {
	const text = words.filter(Boolean).join(" ").toLowerCase();
	const KINDS: [Kind, string[]][] = [
		// A barber is no bar, nor a beauty salon a place to show.
		["Place", ["barber", "hairdress", "beauty", "estate", "insurance"]],
		["Metro", ["subway", "metro"]], ["Tram", ["tram", "light_rail", "light-rail", "rail-light"]], ["Bus", ["bus"]], ["Ferry", ["ferry"]], ["Rail", ["rail", "train"]], ["Airport", ["airport", "airfield"]],
		["Cafe", ["cafe", "coffee"]], ["Bakery", ["bakery", "pastry"]], ["Bar", ["bar", "beer", "pub", "nightlife"]], // A shop of food and drinks (TomTom, Foursquare) is a grocery, not a place to eat.
		["Grocery", ["drinks shop", "drinks_shop", "food and beverage retail"]], ["Food", ["food", "restaurant", "pizza"]], ["Grocery", ["grocery", "supermarket", "convenience"]],
		["Pharmacy", ["pharmacy", "drugstore"]], ["Health", ["medical", "hospital", "doctor", "dentist", "clinic"]], ["Charging", ["charging"]],
		["Services", ["toilet", "drinking", "fountain", "information", "recycling", "police", "fire-station"]], ["Fuel", ["fuel", "gas"]], ["Parking", ["parking"]], ["Hotel", ["lodging", "hotel"]],
		["Money", ["bank", "atm"]], ["Cinema", ["cinema", "movie"]], ["Culture", ["museum", "arts", "theatre", "theater", "library", "historic", "monument", "attraction", "landmark", "music"]],
		["Park", ["park", "garden", "playground", "beach", "natural", "peak"]], // A hub of transport is no sport.
		["Place", ["transport"]], ["Sport", ["sport", "pitch", "stadium", "swimming", "fitness"]], ["School", ["school", "college", "university", "education"]],
		["Worship", ["religious", "place_of_worship", "church", "mosque", "synagogue"]], ["Post", ["post"]], ["Shop", ["shop", "store", "clothing", "clothes", "commercial", "alcohol", "boutique"]],
	];
	return KINDS.find(([, all]) => all.some((w) => text.includes(w)))?.[0] ?? "Place";
}
