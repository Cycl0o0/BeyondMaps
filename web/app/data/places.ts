import { boundsAround } from "../core/geodesy.ts";
import { ALWAYS, DAY, type DayTime, fromSunday, hoursOrNull, type OpeningHours, type Period, WEEK } from "../core/hours.ts";
import { at, type Bounds, box, type LatLon, latLon, lonLat } from "../core/latlon.ts";
import { type Category, isAddress, type Kind, type Place, type Service } from "../core/place.ts";
import { calm, clean, countryCode } from "../core/text.ts";
import { json, type Query, ServiceError } from "./http.ts";
import { bool, int, type Json, list, num, pair, some, str } from "./json.ts";
import { esriKind, hereKind, MAPBOX_WIDE, mapboxKind, tomtomKind } from "./kinds.ts";

/** Finding places with one of the four services. Every answer comes in the app's own terms. */
export interface PlaceService {
	readonly service: Service;
	/** Free text: names, addresses, towns; near a point, or inside an area. */
	search(text: string, near: LatLon | null, within: Bounds | null, limit: number, signal?: AbortSignal): Promise<Place[]>;
	/** Places of a category in a circle. [name] is the category in the person's language, for services without it. */
	category(category: Category, name: string, center: LatLon, radiusM: number, limit: number, signal?: AbortSignal): Promise<Place[]>;
	/** What the service knows by this name right here. */
	lookup(name: string, where: LatLon, signal?: AbortSignal): Promise<Place[]>;
	/** The address at a point. */
	reverse(where: LatLon, signal?: AbortSignal): Promise<Place | null>;
}

/** Details only Mapbox's place records hold. */
export interface PlaceExtras {
	photos: string[];
	rating: number | null;
	/** Attributes that are true of the place: `feature_outdoor_seating`, `lgbtq_friendly`… */
	attributes: string[];
	/** How busy it usually is, 0–100 for each hour, by day (1 = Monday). */
	busy: Record<number, number[]>;
	closedForGood: boolean;
}

const clamp = (v: number, low: number, high: number) => Math.min(high, Math.max(low, v));
const firstPlace = (items: Json[], read: (item: Json) => Place | null): Place | null => {
	for (const item of items) {
		const p = read(item);
		if (p) return p;
	}
	return null;
};
/** By this site's own server, which leads every photo through itself. */
export const isPhoto = (url: string): boolean => url.startsWith("/api/photo/") || url.startsWith("https://");
const photos = (v: Json) => [...new Set(some(list(v).map((p) => str(p?.url))).filter(isPhoto))];

// ----- Mapbox: Search Box, Geocoding v6 and the Places records -----

export class MapboxPlaces implements PlaceService {
	readonly service = "Mapbox";
	constructor(private readonly language: string) {}

	private get(path: string, query: Query, signal?: AbortSignal): Promise<Json> {
		return json("Mapbox", "mapbox", path, { query: { language: this.language, ...query }, ...(signal ? { signal } : {}) });
	}

	search(text: string, near: LatLon | null, within: Bounds | null, limit: number, signal?: AbortSignal) {
		return this.forward(text, near, within, limit, null, false, signal);
	}

	private async forward(text: string, near: LatLon | null, within: Bounds | null, limit: number, types: string | null, typing: boolean, signal?: AbortSignal): Promise<Place[]> {
		const answer = await this.get(
			"search/searchbox/v1/forward",
			{ q: text.slice(0, 200), limit: clamp(limit, 1, 10), proximity: near && lonLat(near), bbox: within && box(within), types, auto_complete: typing ? "true" : null },
			signal,
		);
		return some(list(answer?.features).map(mapboxPlace));
	}

	/** While typing: businesses and stations from Search Box, addresses and towns from Geocoding. */
	suggestPlaces(text: string, near: LatLon | null, signal?: AbortSignal) {
		return this.forward(text, near, null, 6, "poi", true, signal);
	}

	async suggestAddresses(text: string, near: LatLon | null, signal?: AbortSignal): Promise<Place[]> {
		const answer = await this.get("search/geocode/v6/forward", { q: text.slice(0, 200), limit: 5, autocomplete: "true", proximity: near && lonLat(near) }, signal);
		return some(list(answer?.features).map(mapboxPlace));
	}

	async category(category: Category, _name: string, center: LatLon, radiusM: number, limit: number, signal?: AbortSignal): Promise<Place[]> {
		const answer = await this.get(`search/searchbox/v1/category/${category.mapbox}`, { limit: clamp(limit, 1, 25), proximity: lonLat(center), bbox: box(boundsAround(center, radiusM)) }, signal);
		return some(list(answer?.features).map(mapboxPlace)).map((p) => (p.kind === "Place" ? { ...p, kind: category.kind } : p));
	}

	lookup(name: string, where: LatLon, signal?: AbortSignal) {
		return this.forward(name, where, boundsAround(where, 400), 5, "poi", false, signal);
	}

	async reverse(where: LatLon, signal?: AbortSignal): Promise<Place | null> {
		return firstPlace(list((await this.get("search/geocode/v6/reverse", { longitude: where.lon, latitude: where.lat }, signal))?.features), mapboxPlace);
	}

	/** The photos, attributes and usual crowds of a place found by [lookup] or [search]. */
	async extras(id: string, signal?: AbortSignal): Promise<PlaceExtras> {
		const record = await this.get(`places/v1/details/retrieve/${encodeURIComponent(id)}`, {}, signal);
		const scores = record?.telemetry?.activity_score;
		const busy: Record<number, number[]> = {};
		["mon", "tue", "wed", "thu", "fri", "sat", "sun"].forEach((day, i) => {
			const hours = some(list(scores?.[day]).map(int));
			if (hours.length === 24 && hours.some((v) => v > 0)) busy[i + 1] = hours;
		});
		return {
			photos: photos(record?.photos),
			rating: null,
			attributes: Object.entries((record?.attributes ?? {}) as Record<string, unknown>).flatMap(([k, v]) => (bool(v) ? [k] : [])),
			busy,
			closedForGood: bool(record?.permanently_closed),
		};
	}

	/** The rating, and photos when the record had none. Each call is a search session, of which few a month are free. */
	async rating(id: string, signal?: AbortSignal): Promise<PlaceExtras> {
		const answer = await this.get(`search/searchbox/v1/retrieve/${encodeURIComponent(id)}`, { session_token: crypto.randomUUID(), attribute_sets: "photos,visit,venue" }, signal);
		const metadata = answer?.features?.[0]?.properties?.metadata;
		const rating = num(metadata?.rating);
		return { photos: photos(metadata?.photos), rating: rating !== null && rating >= 0.5 && rating <= 5 ? rating : null, attributes: [], busy: {}, closedForGood: false };
	}
}

export function mapboxPlace(feature: Json): Place | null {
	const p = feature?.properties;
	const name = str(p?.name);
	const position = at(num(p?.coordinates?.latitude), num(p?.coordinates?.longitude)) ?? pair(feature?.geometry?.coordinates);
	if (!name || !position) return null;
	const context = p.context;
	const ids = some(list(p.poi_category_ids).map(str));
	const names = some(list(p.poi_category).map(str));
	const metadata = p.metadata;
	const narrow = ids.filter((id) => !MAPBOX_WIDE.has(id));
	const type = str(p.feature_type);
	const kind: Kind =
		type === "poi"
			? mapboxKind([...(narrow.length ? narrow : ids), ...some([str(p.maki)])])
			: type === "address" || type === "secondary_address"
				? "Address"
				: type === "street" || type === "block"
					? "Street"
					: "Area";
	const door = p.coordinates?.routable_points?.[0];
	return {
		name: calm(name),
		position,
		kind,
		service: "Mapbox",
		sourceId: str(p.mapbox_id),
		address: {
			line: str(context?.address?.name) ?? (kind === "Address" ? name : null) ?? str(p.address),
			number: str(context?.address?.address_number),
			street: str(context?.street?.name) ?? str(context?.address?.street_name),
			neighborhood: str(context?.neighborhood?.name),
			postcode: str(context?.postcode?.name),
			city: str(context?.place?.name) ?? str(context?.locality?.name),
			district: str(context?.district?.name),
			region: str(context?.region?.name),
			country: str(context?.country?.name),
			countryCode: countryCode(context?.country?.country_code),
		},
		fullAddress: str(p.full_address) ?? str(p.place_formatted),
		// The most specific category: the others ("food", "shopping") say little.
		category: (ids.length === names.length ? (names.find((_, i) => !MAPBOX_WIDE.has(ids[i]!)) ?? names.at(-1)) : names[0]) ?? null,
		brand: str(p.brand?.[0]),
		phone: str(metadata?.phone),
		website: str(metadata?.website),
		email: str(metadata?.email),
		rating: num(metadata?.rating),
		reviews: int(metadata?.review_count),
		price: str(metadata?.price_level),
		hours: mapboxHours(metadata?.open_hours),
		entrance: at(num(door?.latitude), num(door?.longitude)),
	};
}

export function mapboxHours(value: Json): OpeningHours | null {
	const time = (e: Json): DayTime | null => {
		const day = int(e?.day);
		const text = str(e?.time);
		if (day === null || day < 0 || day > 6 || !text || !/^\d{4}$/.test(text)) return null;
		const t = fromSunday(day, Number(text.slice(0, 2)), Number(text.slice(2)));
		return t.minute <= DAY ? t : null;
	};
	return hoursOrNull(
		some(
			list(value?.periods).map((p): Period | null => {
				const open = time(p?.open);
				if (!open) return null;
				if (p.close === undefined || p.close === null) return { open, close: null };
				const close = time(p.close);
				return close && { open, close };
			}),
		),
	);
}

// ----- HERE Geocoding and Search v7 -----

const hereCircle = (center: LatLon, radiusM: number) => `circle:${latLon(center)};r=${clamp(radiusM, 1, 250_000).toFixed(0)}`;

/** A position or an area, and only one of them, as HERE requires. */
const hereWhere = (near: LatLon | null, within: Bounds | null): Query => (within ? { in: `bbox:${box(within)}` } : near ? { at: latLon(near) } : { in: "bbox:-180,-85,180,85" });

export class HerePlaces implements PlaceService {
	readonly service = "Here";
	constructor(private readonly language: string) {}

	private async items(path: string, query: Query, signal?: AbortSignal): Promise<Json[]> {
		return list((await json("HERE", "here", path, { query: { ...query, lang: this.language }, ...(signal ? { signal } : {}) }))?.items);
	}

	async search(text: string, near: LatLon | null, within: Bounds | null, limit: number, signal?: AbortSignal) {
		return some((await this.items("discover", { ...hereWhere(near, within), q: text.slice(0, 200), limit: clamp(limit, 1, 100) }, signal)).map(herePlace));
	}

	/** While typing. Brands and categories come as a text to search for. */
	async suggest(text: string, near: LatLon | null, signal?: AbortSignal): Promise<{ title: string; place: Place | null }[]> {
		const items = await this.items("autosuggest", { ...hereWhere(near, null), q: text.slice(0, 200), limit: 8, show: "details" }, signal);
		return some(
			items.map((item) => {
				const place = herePlace(item);
				const title = place?.name ?? str(item?.title);
				return title ? { title, place } : null;
			}),
		);
	}

	async category(category: Category, _name: string, center: LatLon, radiusM: number, limit: number, signal?: AbortSignal) {
		return some((await this.items("browse", { at: latLon(center), in: hereCircle(center, radiusM), categories: category.here, limit: clamp(limit, 1, 100) }, signal)).map(herePlace));
	}

	async lookup(name: string, where: LatLon, signal?: AbortSignal) {
		return some((await this.items("discover", { q: name, in: hereCircle(where, 400), limit: 5 }, signal)).map(herePlace));
	}

	async reverse(where: LatLon, signal?: AbortSignal) {
		return firstPlace(await this.items("revgeocode", { at: latLon(where), limit: 1 }, signal), herePlace);
	}
}

export function herePlace(item: Json): Place | null {
	const title = str(item?.title);
	const position = at(num(item?.position?.lat), num(item?.position?.lng));
	if (!title || !position) return null;
	const address = item.address;
	const label = str(address?.label);
	const categories = [...list(item.categories)].sort((a, b) => Number(bool(b?.primary)) - Number(bool(a?.primary)));
	let kind: Kind;
	switch (str(item.resultType)) {
		case "place":
			kind = hereKind(some(categories.map((c) => str(c?.id)))[0] ?? "");
			break;
		case "houseNumber": case "addressBlock":
			kind = "Address";
			break;
		case "street": case "intersection":
			kind = "Street";
			break;
		case "locality": case "administrativeArea": case "postalCodePoint":
			kind = "Area";
			break;
		default:
			return null;
	}
	const contacts = item.contacts?.[0];
	// The street address is the first part of the label, in the order of the country; a place's label starts with its name.
	const rest = !isAddress(kind) && label?.startsWith(`${title}, `) ? label.slice(title.length + 2) : label;
	const line = kind === "Address" || kind === "Street" ? (label?.split(", ")[0] ?? null) : kind === "Area" ? null : str(address?.street) !== null ? (rest?.split(", ")[0] ?? null) : null;
	const sites = some(list(contacts?.www).map((w) => str(w?.value)));
	const door = item.access?.[0];
	return {
		// A town comes with everything it is in: `Cassis, Provence-Alpes-Côte d'Azur, France`.
		name: kind === "Address" || kind === "Street" ? (line ?? title) : kind === "Area" ? title.split(", ")[0]! : calm(title),
		position,
		kind,
		service: "Here",
		sourceId: str(item.id),
		address: {
			line,
			number: str(address?.houseNumber),
			street: str(address?.street),
			neighborhood: str(address?.district) ?? str(address?.subdistrict),
			postcode: str(address?.postalCode),
			city: str(address?.city),
			district: str(address?.county),
			region: str(address?.state),
			country: str(address?.countryName),
			countryCode: countryCode(address?.countryCode),
		},
		fullAddress: rest,
		category: (kind === "Food" ? str(list(item.foodTypes).find((f) => bool(f?.primary))?.name) : null) ?? str(categories[0]?.name),
		brand: str(item.chains?.[0]?.name),
		phone: str(contacts?.phone?.[0]?.value) ?? str(contacts?.mobile?.[0]?.value),
		website: sites.find((site) => !site.includes("facebook.com")) ?? sites[0] ?? null,
		email: str(contacts?.email?.[0]?.value),
		hours: hereHours(list(item.openingHours?.[0]?.structured)),
		entrance: at(num(door?.lat), num(door?.lng)),
	};
}

/** `{start: T073000, duration: PT11H, recurrence: FREQ:DAILY;BYDAY:MO,TU}` */
export function hereHours(openings: Json[]): OpeningHours | null {
	const periods: Period[] = [];
	let always = 0;
	for (const o of openings) {
		const start = /^T?(\d{2})(\d{2})/.exec(str(o?.start) ?? "");
		const duration = /^PT(?:(\d+)H)?(?:(\d+)M)?(?:\d+S)?$/.exec(str(o?.duration) ?? "");
		if (!start || !duration) continue;
		const minute = Number(start[1]) * 60 + Number(start[2]);
		const length = Number(duration[1] ?? 0) * 60 + Number(duration[2] ?? 0);
		if (length < 1 || length > WEEK) continue;
		const by = (str(o?.recurrence) ?? "").split(";").map((r) => r.trim()).find((r) => r.startsWith("BYDAY:"));
		const days = by ? by.slice(6).split(",").map((d) => ["SU", "MO", "TU", "WE", "TH", "FR", "SA"].indexOf(d.trim())).filter((d) => d >= 0) : [0, 1, 2, 3, 4, 5, 6];
		if (minute === 0 && length >= DAY && days.length === 7) always++;
		for (const day of days) {
			const open = fromSunday(day, 0, minute);
			const end = minute + length;
			periods.push({ open, close: { day: ((open.day - 1 + Math.floor(end / DAY)) % 7) + 1, minute: end % DAY } });
		}
	}
	return always > 0 && always === openings.length ? ALWAYS : hoursOrNull(periods);
}

// ----- TomTom Orbis: Places Search v3 and Reverse Geocoding v2 -----

const point = (p: LatLon) => ({ type: "point", coordinates: [p.lon, p.lat] });
const tomtomCircle = (center: LatLon, radiusM: number) => ({ type: "circle", center: [center.lon, center.lat], radiusInMeters: Math.trunc(clamp(radiusM, 1, 1_000_000)) });

export class TomTomPlaces implements PlaceService {
	readonly service = "TomTom";
	constructor(private readonly language: string) {}

	private headers(version: number) {
		return { "TomTom-Api-Version": String(version), "Accept-Language": this.language, Attributes: "results" };
	}

	private async discover(limit: number, body: object, signal?: AbortSignal): Promise<Place[]> {
		const answer = await json("TomTom", "tomtom", "maps/orbis/places/discover", { body: { maxResults: clamp(limit, 1, 100), ...body }, headers: this.headers(3), ...(signal ? { signal } : {}) });
		return some(list(answer?.results).map(tomtomPlace));
	}

	search(text: string, near: LatLon | null, within: Bounds | null, limit: number, signal?: AbortSignal) {
		return this.discover(
			limit,
			{
				query: text.slice(0, 200),
				...(near ? { origin: point(near), preferences: { geometry: point(near) } } : {}),
				...(within ? { filters: { geometry: { type: "rectangle", bbox: [within.west, within.south, within.east, within.north] } } } : {}),
			},
			signal,
		);
	}

	async category(category: Category, name: string, center: LatLon, radiusM: number, limit: number, signal?: AbortSignal) {
		const places = await this.discover(
			limit,
			{ ...(category.tomtom === null ? { query: name } : {}), origin: point(center), filters: { types: ["poi"], ...(category.tomtom ? { poiTypes: [category.tomtom] } : {}), geometry: tomtomCircle(center, radiusM) } },
			signal,
		);
		return category.tomtom === null ? places.map((p) => ({ ...p, kind: category.kind })) : places;
	}

	lookup(name: string, where: LatLon, signal?: AbortSignal) {
		return this.discover(5, { query: name.slice(0, 200), origin: point(where), filters: { types: ["poi"], geometry: tomtomCircle(where, 400) } }, signal);
	}

	async reverse(where: LatLon, signal?: AbortSignal) {
		const answer = await json("TomTom", "tomtom", "maps/orbis/places/reverseGeocode", { query: { position: lonLat(where) }, headers: this.headers(2), ...(signal ? { signal } : {}) });
		return firstPlace(list(answer?.results), tomtomPlace);
	}
}

export function tomtomPlace(result: Json): Place | null {
	const title = str(result?.title);
	const position = pair(result?.position?.coordinates);
	if (!title || !position) return null;
	const a = result.address;
	const street = str(a?.street);
	const types = [...list(result.poiTypes)].sort((x, y) => Number(str(y?.role) === "preferred") - Number(str(x?.role) === "preferred"));
	let kind: Kind;
	switch (str(result.type)) {
		case "poi":
			kind = types[0] ? tomtomKind(str(types[0].id) ?? "", str(types[0].groupId)) : "Place";
			break;
		// A result found on an unnamed road is called a street or an address without having either.
		case "address":
			kind = street ? "Address" : "Area";
			break;
		case "street":
			kind = street ? "Street" : "Area";
			break;
		case "area":
			kind = "Area";
			break;
		default:
			return null;
	}
	const subtitles = some(list(result.subtitles).map(str));
	// Reverse geocoding writes the whole address in the title.
	const line = isAddress(kind) ? (kind === "Area" ? null : title.split(", ")[0]!) : street ? (subtitles[0] ?? null) : null;
	const country = str(a?.country);
	const full = (isAddress(kind) ? [title, ...subtitles] : subtitles).join(", ") || null;
	const contact = result.contacts?.[0];
	return {
		name: kind === "Address" || kind === "Street" ? (line ?? title) : calm(title),
		position,
		kind,
		service: "TomTom",
		sourceId: str(result.id),
		address: {
			line,
			number: str(a?.houseNumber),
			street,
			neighborhood: str(a?.neighborhood) ?? str(a?.municipalitySubdivision),
			postcode: str(a?.postalCode),
			city: str(a?.municipality),
			district: str(a?.countrySecondarySubdivision),
			region: str(a?.countrySubdivision),
			country,
			countryCode: str(a?.countryCodeIso2)?.toUpperCase() ?? null,
		},
		fullAddress: full && country && !full.endsWith(country) ? `${full}, ${country}` : full,
		category: str(types[0]?.name),
		brand: str(result.poiBrands?.[0]?.name),
		phone: str(contact?.phones?.[0]),
		website: str(contact?.websites?.[0]),
		hours: tomtomHours(list(result.openingHours)),
	};
}

/** The openings of the coming days, date by date, as a week. */
export function tomtomHours(days: Json[]): OpeningHours | null {
	const seen = new Set<number>();
	const periods: Period[] = [];
	const clock = (text: string | null) => {
		const m = /^(\d{2}):(\d{2})/.exec(text ?? "");
		return m ? Number(m[1]) * 60 + Number(m[2]) : null;
	};
	for (const day of days) {
		const date = /^(\d{4})-(\d{2})-(\d{2})$/.exec(str(day?.date) ?? "");
		if (!date) continue;
		const weekday = new Date(Number(date[1]), Number(date[2]) - 1, Number(date[3])).getDay() || 7;
		if (seen.has(weekday)) continue;
		seen.add(weekday);
		for (const range of list(day.timeRanges)) {
			const from = clock(str(range?.start));
			const to = clock(str(range?.end));
			if (from === null || to === null) continue;
			periods.push({ open: { day: weekday, minute: from }, close: { day: to <= from ? (weekday % 7) + 1 : weekday, minute: to } });
		}
	}
	return hoursOrNull(periods);
}

// ----- the ArcGIS Geocoding service, which finds businesses too -----

const ESRI_FIELDS = "PlaceName,Place_addr,Addr_type,Type,Phone,URL,StAddr,AddNum,Nbrhd,District,City,Subregion,Region,RegionAbbr,Postal,Country,CntryName,ShortLabel,LongLabel";

/** Esri's services answer some errors with HTTP 200 and the error in the body. */
export function checked(answer: Json): Json {
	const code = int(answer?.error?.code);
	if (code === null) return answer;
	const detail = some([str(answer.error.message), str(answer.error.details?.[0])]).join(": ");
	const status = code >= 400 && code <= 599 ? code : 500;
	throw new ServiceError(status === 401 || status === 498 || status === 499 ? "KeyRefused" : status === 403 ? "Forbidden" : status === 404 ? "NotFound" : status === 429 ? "RateLimited" : status < 500 ? "BadRequest" : "ServerError", "Esri", detail);
}

export class EsriPlaces implements PlaceService {
	readonly service = "Esri";
	constructor(private readonly language: string) {}

	/** Esri counts results, not requests. */
	private async find(limit: number, query: Query, signal?: AbortSignal): Promise<Place[]> {
		const answer = checked(await json("Esri", "esri", "findAddressCandidates", { query: { f: "json", outFields: ESRI_FIELDS, maxLocations: limit, langCode: this.language, ...query }, ...(signal ? { signal } : {}) }));
		return some(list(answer?.candidates).map((c) => esriPlace(c?.attributes, c?.location, str(c?.address))));
	}

	search(text: string, near: LatLon | null, within: Bounds | null, limit: number, signal?: AbortSignal) {
		return this.find(clamp(limit, 1, 20), { SingleLine: text.slice(0, 200), location: near && lonLat(near), searchExtent: within && box(within) }, signal);
	}

	async category(category: Category, _name: string, center: LatLon, radiusM: number, limit: number, signal?: AbortSignal) {
		const places = await this.find(clamp(limit, 1, 20), { category: category.esri, location: lonLat(center), searchExtent: box(boundsAround(center, radiusM)) }, signal);
		return places.filter((p) => !isAddress(p.kind));
	}

	lookup(name: string, where: LatLon, signal?: AbortSignal) {
		return this.find(3, { SingleLine: name.slice(0, 200), category: "POI", location: lonLat(where), searchExtent: box(boundsAround(where, 400)) }, signal);
	}

	async reverse(where: LatLon, signal?: AbortSignal): Promise<Place | null> {
		let answer: Json;
		try {
			answer = checked(await json("Esri", "esri", "reverseGeocode", { query: { f: "json", location: lonLat(where), langCode: this.language, featureTypes: "PointAddress,StreetAddress,StreetName,Locality" }, ...(signal ? { signal } : {}) }));
		} catch (error) {
			// Nothing within reach of the point is an answer, not a failure.
			if (error instanceof ServiceError && error.failure === "BadRequest" && error.message.includes("Unable to find address")) return null;
			throw error;
		}
		return esriPlace(answer?.address, answer?.location, str(answer?.address?.Match_addr));
	}
}

/** A candidate's attributes, or the `address` object of a reverse geocoding, which names some of them otherwise. */
export function esriPlace(a: Json, location: Json, label: string | null): Place | null {
	const position = at(num(location?.y), num(location?.x));
	if (!position) return null;
	const type = str(a?.Type);
	let kind: Kind;
	switch (str(a?.Addr_type)) {
		case "POI":
			kind = type ? esriKind(type) : "Place";
			break;
		case "PointAddress": case "StreetAddress": case "StreetAddressExt": case "BuildingName": case "Subaddress":
			kind = "Address";
			break;
		case "StreetName": case "StreetMidBlock": case "StreetBetween": case "DistanceMarker": case "StreetInt":
			kind = "Street";
			break;
		default:
			kind = "Area";
	}
	const line = str(a?.StAddr) ?? str(a?.Address);
	const number = str(a?.AddNum);
	const name = str(a?.PlaceName) ?? (kind === "Address" || kind === "Street" ? line : null) ?? str(a?.ShortLabel) ?? str(a?.Match_addr) ?? label;
	if (!name) return null;
	const country = str(a?.CntryName);
	const code = str(a?.Country) ?? str(a?.CountryCode);
	// The geocoder's own lines end with a country code, or with nothing.
	let full = str(a?.Place_addr) ?? str(a?.LongLabel) ?? label;
	if (full && code && full.endsWith(`, ${code}`)) full = full.slice(0, -code.length - 2);
	if (full && !isAddress(kind) && full.startsWith(`${name}, `)) full = full.slice(name.length + 2);
	let street = line;
	if (street && number) {
		if (street.startsWith(number)) street = street.slice(number.length);
		if (street.endsWith(number)) street = street.slice(0, -number.length);
		street = street.replace(/^[ ,]+|[ ,]+$/g, "");
	}
	return {
		name: calm(name),
		position,
		kind,
		service: "Esri",
		address: {
			line,
			number,
			street: clean(street),
			neighborhood: str(a?.Nbrhd) ?? str(a?.Neighborhood) ?? str(a?.District),
			postcode: str(a?.Postal),
			city: str(a?.City),
			district: str(a?.Subregion),
			region: str(a?.Region),
			country,
			countryCode: countryCode(code),
		},
		fullAddress: full && country && !full.endsWith(country) ? `${full}, ${country}` : full,
		category: isAddress(kind) ? null : type,
		// `+(33)-(5)-56102030` → `+33 5 56102030`
		phone: str(a?.Phone)?.replace(/[()]/g, "").replaceAll("-", " ") ?? null,
		website: str(a?.URL),
	};
}

