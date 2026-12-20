import { digits, same } from "../core/agreement.ts";
import { quick } from "../core/geodesy.ts";
import { at } from "../core/latlon.ts";
import { isAddress, isTransit, type Kind, type Place } from "../core/place.ts";
import { clean, folded } from "../core/text.ts";
import { json, type Query, ServiceError } from "./http.ts";
import { bool, int, type Json, list, num, some, str } from "./json.ts";
import { isPhoto } from "./places.ts";

/** A site where visitors write what they think of places. */
export const CRITICS = ["Tripadvisor", "Yelp"] as const;
export type Critic = (typeof CRITICS)[number];

/** One visitor's review. Yelp gives its beginning only; [url] leads to the rest. */
export interface Review {
	critic: Critic;
	author: string | null;
	rating: number;
	/** Epoch milliseconds of its day. */
	date: number | null;
	title: string | null;
	text: string;
	url: string | null;
}

/** What the visitors of a site think of a place. */
export interface Opinion {
	critic: Critic;
	id: string;
	rating: number | null;
	count: number;
	url: string | null;
	price: string | null;
	/** How many gave each number of stars, 1 to 5. */
	stars: Record<number, number>;
	/** The ratings of its parts: `Service` to 3.6. */
	parts: [string, number][];
	photos: string[];
	/** The site says that it has closed for good. */
	closed: boolean;
}

const NONE = "-";
const DAY_MS = 86_400_000;

/**
 * Ratings and reviews of Yelp and Tripadvisor, for the places that have some. Tripadvisor (its Terra platform) gives a
 * thousand answers once, then bills each: never asked twice about the same place while the page is open.
 */
export class Reviews {
	private readonly told = new Map<string, Opinion | null>();
	private readonly written = new Map<string, Review[]>();

	constructor(private readonly language: string) {}

	/** Whether the visitors of a site review this kind of place. */
	covers(kind: Kind): boolean {
		return !isAddress(kind) && !isTransit(kind) && !["Parking", "Charging", "Money"].includes(kind);
	}

	private key(p: Place): string {
		return `${folded(p.name)}|${p.position.lat.toFixed(3)},${p.position.lon.toFixed(3)}`;
	}

	/** What a site thinks of a place; null when it does not know it. */
	async about(critic: Critic, place: Place, signal?: AbortSignal): Promise<Opinion | null> {
		const key = `${critic}|${this.key(place)}`;
		const known = this.told.get(key);
		if (known !== undefined) return known;
		const opinion = critic === "Yelp" ? await this.onYelp(place, signal) : await this.onTripadvisor(place, signal);
		this.told.set(key, opinion);
		return opinion;
	}

	/** The latest reviews. */
	async read(o: Opinion, signal?: AbortSignal): Promise<Review[]> {
		const key = `${o.critic}|${o.id}`;
		const known = this.written.get(key);
		if (known) return known;
		const all =
			o.critic === "Yelp"
				? yelpReviews(await this.yelp(`businesses/${o.id}/reviews`, { limit: 7, sort_by: "newest" }, signal))
				: // In the language they were written in: there are few, and all cost the same.
					tripReviews(await this.trip(`${o.id}/reviews`, { language: "primary", size: 20 }, signal));
		const seen = new Set<string>();
		const reviews = all.filter((r) => !seen.has(r.text) && seen.add(r.text));
		this.written.set(key, reviews);
		return reviews;
	}

	private yelp(path: string, query: Query, signal?: AbortSignal): Promise<Json> {
		return json("Yelp", "yelp", path, { query: { ...query, locale: this.language === "fr" ? "fr_FR" : "en_GB" }, ...(signal ? { signal } : {}) });
	}

	private async onYelp(place: Place, signal?: AbortSignal): Promise<Opinion | null> {
		const answer = await this.yelp("businesses/search", { term: place.name, latitude: place.position.lat, longitude: place.position.lon, radius: 250, limit: 5 }, signal);
		const found = list(answer?.businesses).find((b) => {
			const other = yelpPlace(b);
			return other !== null && same({ ...place, kind: "Place" }, other);
		});
		return found ? yelpOpinion(found) : null;
	}

	private async trip(path: string, query: Query, signal?: AbortSignal): Promise<Json> {
		const ask = () => json("Tripadvisor", "tripadvisor", path, { query: { version: 1, ...query }, ...(signal ? { signal } : {}) });
		try {
			return await ask();
		} catch (error) {
			// Its searches are held to one a second, five in a row at most.
			if (!(error instanceof ServiceError) || error.failure !== "RateLimited") throw error;
			await new Promise((resolve) => setTimeout(resolve, 1_500));
			return ask();
		}
	}

	private async onTripadvisor(place: Place, signal?: AbortSignal): Promise<Opinion | null> {
		const locale = { locale: tripLocale(this.language) };
		// Its ids of places are the one thing of it that may be kept.
		const key = `trip|${this.key(place)}`;
		const known = localStorage.getItem(key);
		if (known && !known.startsWith(NONE)) return tripOpinion(await this.trip(known, locale, signal));
		// A place it did not know may have come since.
		if (known && Date.now() - Number(known.slice(1)) < 30 * DAY_MS) return null;
		const found = await this.find(place, locale, signal);
		localStorage.setItem(key, str(found?.id) ?? `${NONE}${Date.now()}`);
		return found ? tripOpinion(found) : null;
	}

	/** Looks for a place in three ways, the cheapest and surest first. */
	private async find(place: Place, locale: Query, signal?: AbortSignal): Promise<Json | null> {
		const a = place.address;
		const category = tripCategory(place.kind);
		const around = { ...locale, country_code: a.countryCode, postal_code: a.postcode, geo_name: a.postcode ? null : a.city, size: 1 };
		const one = (answer: Json) => {
			const d = answer?.data?.[0]?.location;
			return d && fit(place, d) > 0 ? d : null;
		};
		// With its street: the right shop of a chain, and not what is inside. A park has no street of its own.
		const street = a.line && !WIDE.includes(place.kind) && (a.street || /\d/.test(a.line)) ? a.line : null;
		if (street) {
			const d = one(await this.trip("search", { ...around, query: `${place.name} ${street}`, search_type: "COMBINED", category }, signal));
			if (d) return d;
		}
		const named = one(await this.trip("search", { ...around, query: place.name, category: street ? null : category }, signal));
		if (named || ELSEWHERE.includes(place.kind)) return named;
		// Known by another name: what stands there.
		const answer = await this.trip("nearby", { ...locale, lat: place.position.lat, lon: place.position.lon, radius: WIDE.includes(place.kind) ? 0.4 : 0.1, unit: "KM", sort: "distance,asc", category, size: 3 }, signal);
		const fits = some(list(answer?.data).map((d) => d?.location))
			.map((d) => ({ d, f: fit(place, d) }))
			.filter((x) => x.f > 0)
			.sort((x, y) => y.f - x.f);
		return fits[0]?.d ?? null;
	}
}

/** A language as Tripadvisor calls it. British English is `en-UK` there: it refuses `en-GB`, and the whole request with it. */
export const tripLocale = (language: string): string => (language === "fr" ? "fr-FR" : "en-UK");

/** Kinds it seldom knows: looked for by their name only. */
const ELSEWHERE: Kind[] = ["Pharmacy", "Health", "Fuel", "Post", "Services", "School"];
/** Kinds so large that their point may be far from another's. */
const WIDE: Kind[] = ["Park", "Sport", "School"];

/** The three families Tripadvisor sorts places in. */
function tripCategory(kind: Kind): string | null {
	if (["Food", "Cafe", "Bar", "Bakery"].includes(kind)) return "RESTAURANT";
	if (kind === "Hotel") return "HOTEL";
	return ["Culture", "Cinema", "Park", "Sport", "Shop", "Grocery", "Worship", "School"].includes(kind) ? "ATTRACTION" : null;
}

/** What a place is, rather than what it is called. */
const COMMON = new Set(["restaurant", "bar", "cafe", "brasserie", "bistrot", "bistro", "hotel", "cinema", "theatre", "magasin", "boutique", "store", "shop", "le", "la", "les", "l", "de", "du", "des", "d", "the", "a", "au", "aux", "et", "and", "of", "en", "sur", "chez", "by", "at"]);

function nameWords(name: string, city: string | null | undefined): Set<string> {
	const all = folded(name).split(" ").filter((w) => w !== "").map((w) => (w === "st" ? "saint" : w === "ste" ? "sainte" : w));
	const town = new Set(city ? folded(city).split(" ") : []);
	const own = all.filter((w) => !COMMON.has(w) && !town.has(w));
	return new Set(own.length > 0 ? own : all);
}

/**
 * How well a place of Tripadvisor matches, from 0 (another one) to 2. Its name may say less than ours, not much more:
 * `Escape Game Musée d'Histoire` is a game in the museum, not the museum.
 */
export function fit(place: Place, d: Json): number {
	const other = tripPlace(d);
	if (!other) return 0;
	const apart = quick(place.position, other.position);
	if (apart > (WIDE.includes(place.kind) ? 700 : tripCategory(place.kind) === "ATTRACTION" ? 250 : 170)) return 0;
	const ours = [...nameWords(place.name, place.address.city)];
	const theirs = [...nameWords(other.name, place.address.city)];
	const shared = theirs.filter((w) => ours.some((o) => o === w || (o.length > 4 && w.length > 4 && (o.startsWith(w) || w.startsWith(o))))).length;
	const said = shared / theirs.length;
	const covered = shared / ours.length;
	const phone = digits(place.phone);
	if (phone !== null && phone === digits(other.phone) && shared > 0) return 2;
	return said >= 0.7 && covered >= 0.3 ? (said + covered) / 2 + 0.5 / (1 + apart / 50) : 0;
}

export function yelpPlace(b: Json): Place | null {
	const position = at(num(b?.coordinates?.latitude), num(b?.coordinates?.longitude));
	const name = str(b?.name);
	return position && name ? { name, position, kind: "Place", service: null, address: {}, phone: str(b.phone) } : null;
}

export function yelpOpinion(b: Json): Opinion | null {
	const id = str(b?.id);
	const count = int(b?.review_count) ?? 0;
	if (!id || count <= 0) return null;
	const rating = num(b.rating);
	return { critic: "Yelp", id, rating: rating && rating > 0 ? rating : null, count, url: str(b.url), price: str(b.price), stars: {}, parts: [], photos: some([str(b.image_url)]).filter(isPhoto), closed: bool(b.is_closed) };
}

export const yelpReviews = (answer: Json): Review[] =>
	some(
		list(answer?.reviews).map((r): Review | null => {
			const rating = num(r?.rating);
			const text = paragraphs(r?.text);
			return rating === null || !text ? null : { critic: "Yelp", author: str(r.user?.name), rating, date: day(r.time_created), title: null, text, url: str(r.url) };
		}),
	);

export function tripPlace(d: Json): Place | null {
	const position = at(num(d?.coordinates?.latitude), num(d?.coordinates?.longitude));
	const name = str(d?.names?.[0]?.value);
	return position && name ? { name, position, kind: "Place", service: null, address: {}, phone: str(d.phone_numbers?.[0]?.value) } : null;
}

const PRICES: Record<string, string> = { "Cheap Eats": "€", "Mid Range": "€€ – €€€", "Fine Dining": "€€€€" };

export function tripOpinion(d: Json): Opinion | null {
	const id = str(d?.id);
	const ratings = d?.traveler_ratings;
	const count = int(ratings?.overall?.count) ?? 0;
	if (!id || count <= 0) return null;
	const rating = num(ratings.overall.rating);
	return {
		critic: "Tripadvisor",
		id,
		rating: rating && rating > 0 ? rating : null,
		count,
		url: str(d.urls?.tripadvisor?.main),
		price: PRICES[str(d.price_level) ?? ""] ?? null,
		stars: Object.fromEntries(some(list(ratings.breakdowns).map((b) => (int(b?.rating) === null ? null : [int(b.rating), int(b.count) ?? 0])))),
		parts: some(
			list(ratings.subratings).map((p): [string, number] | null => {
				const name = str(p?.type_name);
				const r = num(p?.rating);
				return name && r !== null ? [name, r] : null;
			}),
		),
		photos: [],
		closed: str(d.status?.value) === "CLOSED",
	};
}

export const tripReviews = (answer: Json): Review[] =>
	some(
		list(answer?.data).map((r): Review | null => {
			const rating = num(r?.rating);
			const text = paragraphs(r?.text?.[0]?.value);
			return rating === null || !text ? null : { critic: "Tripadvisor", author: str(r.user?.username), rating, date: day(r.publish_ts), title: str(r.title?.[0]?.value), text, url: str(r.url) };
		}),
	);

/** The paragraphs of a review are kept; [str] would run them together. */
function paragraphs(v: Json): string | null {
	return typeof v === "string" ? some(v.split(/\r?\n/).map(clean)).join("\n") || null : null;
}

function day(v: Json): number | null {
	const m = /^(\d{4})-(\d{2})-(\d{2})/.exec(str(v) ?? "");
	return m ? new Date(Number(m[1]), Number(m[2]) - 1, Number(m[3])).getTime() : null;
}
