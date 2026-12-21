/**
 * What the services count and bill, with what they give free each month, as the app knows them (`data/Quota.kt`).
 * `once`: given a single time, for the life of the key. `open`: what a public site asks of it in a month at most, where
 * nothing free can be counted against: the servers of volunteers, which are not to be worn out, and what is paid by the
 * answer, of which a public site takes none unless it says how much (`caps` in site.json). `daily`: where the service
 * stops a key for the day, whoever asked.
 */
export const PRODUCTS = {
	/** Each map drawn in a browser, the owner's or that of someone who follows a live position. */
	MapboxMaps: { source: "Mapbox", free: 50_000 },
	MapboxSearch: { source: "Mapbox", free: 50_000 },
	MapboxGeocoding: { source: "Mapbox", free: 100_000 },
	MapboxDetails: { source: "Mapbox", free: 1_000 },
	MapboxRatings: { source: "Mapbox", free: 500 },
	MapboxDirections: { source: "Mapbox", free: 100_000 },
	MapboxIsochrone: { source: "Mapbox", free: 100_000 },
	MapboxAround: { source: "Mapbox", free: 100_000 },
	/** The tiles of its places, read apart from the map's own. */
	MapboxTiles: { source: "Mapbox", free: 200_000 },
	HereSuggest: { source: "HERE", free: 5_000 },
	HereSearch: { source: "HERE", free: 5_000 },
	HereGeocoding: { source: "HERE", free: 30_000 },
	HereRoutes: { source: "HERE", free: 5_000 },
	HereRoutesNoTraffic: { source: "HERE", free: 30_000 },
	HereTransit: { source: "HERE", free: 5_000 },
	HereImport: { source: "HERE", free: 2_500 },
	HereTiles: { source: "HERE", free: 30_000 },
	TomTomSearch: { source: "TomTom", free: 5_000 },
	TomTomGeocoding: { source: "TomTom", free: 20_000 },
	TomTomRoutes: { source: "TomTom", free: 20_000 },
	TomTomIncidents: { source: "TomTom", free: 2_500 },
	TomTomTiles: { source: "TomTom", free: 200_000 },
	TomTomTraffic: { source: "TomTom", free: 200_000 },
	EsriGeocoding: { source: "Esri", free: 20_000 },
	EsriRoutes: { source: "Esri", free: 20_000 },
	EsriElevation: { source: "Esri", free: 50_000 },
	EsriTiles: { source: "Esri", free: 2_000_000 },
	/**
	 * A thousand answers for the life of the account. What the key has already given elsewhere is told to the site
	 * (`tripadvisorSpent` in site.json). The web counts its own as the phone does, by itself and up to the same end:
	 * the two together may go past the thousand, and each answer beyond is billed.
	 */
	TripadvisorContent: { source: "Tripadvisor", free: 1_000, once: true },
	YelpReviews: { source: "Yelp", free: 15_000, daily: 500 },
	/**
	 * The weather: what AccuWeather's smallest plan holds each month (2 $), and its trial of two weeks, 500 a day, after
	 * which the key stops for everyone who shares it. Nothing of it is free past the trial.
	 */
	AccuWeather: { source: "AccuWeather", free: 15_000, daily: 500 },
	Transitous: { source: "Transitous", free: null, open: 300_000 },
	Valhalla: { source: "Valhalla", free: null, open: 60_000 },
	/** The plans inside buildings, from Overpass's volunteers: counted, without an allowance. */
	Overpass: { source: "OpenStreetMap", free: null, open: 30_000 },
	/** Each answer of Topo, paid by the word: counted, without an allowance. */
	Grok: { source: "xAI", free: null, open: 0 },
} as const satisfies Record<string, { source: string; free: number | null; once?: true; open?: number; daily?: number }>;

export type Product = keyof typeof PRODUCTS;

/** What a site says of how much it takes (site.json). */
export interface Taking {
	public: boolean;
	share: number;
	caps: Partial<Record<Product, number>>;
	tripadvisorSpent: number;
}

const entry = (product: Product): { free: number | null; once?: true; open?: number; daily?: number } => PRODUCTS[product];

/** What was taken of a product elsewhere, before the site counted any of it. */
export const takenBefore = (site: Taking, product: Product): number => (product === "TripadvisorContent" ? site.tripadvisorSpent : 0);

/**
 * What a site's use of a product is read against: its share of what is given each month, the whole of what is given
 * once, or the number it gave itself (`caps`); null when nothing holds it back.
 */
export function capFor(site: Taking, product: Product): number | null {
	const p = entry(product);
	const set = site.caps[product];
	if (p.once && p.free !== null) {
		return set === undefined ? p.free : Math.min(p.free, takenBefore(site, product) + set);
	}
	if (set !== undefined) {
		return set;
	}
	if (p.free === null) {
		return site.public ? (p.open ?? null) : null;
	}
	return Math.floor(p.free * site.share);
}

/** What a site may take of a product in a day, where the service itself counts by the day: its share of that day; null elsewhere. */
export function dayFor(site: Taking, product: Product): number | null {
	const daily = entry(product).daily;
	return daily === undefined ? null : Math.floor(daily * site.share);
}

/** The doors that have one product each: a site that takes nothing of it has, in effect, shut the door. */
export const DOORS = { yelp: "YelpReviews", tripadvisor: "TripadvisorContent", accuweather: "AccuWeather", grok: "Grok" } as const satisfies Record<string, Product>;

/** Whose map a site may draw. */
export const MAPS = ["Mapbox", "Here", "TomTom", "Esri"] as const;
export type MapMaker = (typeof MAPS)[number];
