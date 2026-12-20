import { best, merge, same } from "../core/agreement.ts";
import { quick } from "../core/geodesy.ts";
import type { Bounds, LatLon } from "../core/latlon.ts";
import { type By, type Category, entries, type Found, isAddress, type Place, SERVICES, type Service, type Suggestion } from "../core/place.ts";
import { attempt, type Failure, valueOr } from "./http.ts";
import { EsriPlaces, HerePlaces, MapboxPlaces, type PlaceExtras, type PlaceService, TomTomPlaces } from "./places.ts";

export type Reply = { gave: number } | { failed: Failure };

export interface SearchResult {
	places: Found[];
	replies: By<Reply>;
	/** Some services have not answered yet. */
	waiting: boolean;
	/** The reason to give when there is nothing to show: none when a service did answer. */
	failure: Failure | null;
}

const GRACE_MS = 700;
const LIMIT_MS = 9_000;
const SUGGEST_MS = 4_000;

/** Puts a question about places to the four services at once, and makes one answer of theirs. */
export class PlaceRepository {
	private readonly mapbox: MapboxPlaces;
	private readonly here: HerePlaces;
	private readonly services: PlaceService[];

	constructor(language: string) {
		this.mapbox = new MapboxPlaces(language);
		this.here = new HerePlaces(language);
		this.services = [this.mapbox, this.here, new TomTomPlaces(language), new EsriPlaces(language)];
	}

	readonly asked: Service[] = [...SERVICES];

	/**
	 * Asks every service. The first result comes when all have answered or after [GRACE_MS], whichever is first; later
	 * answers complete it.
	 */
	private async askAll(lead: Service, arrange: (found: Found[]) => Found[], ask: (service: PlaceService, signal: AbortSignal) => Promise<Place[]>, tell: (result: SearchResult) => void, signal: AbortSignal): Promise<void> {
		const lists: By<Place[]> = {};
		const replies: By<Reply> = {};
		const publish = () => {
			if (signal.aborted) return;
			const all = entries(replies).map(([, r]) => r);
			const failed = all.flatMap((r) => ("failed" in r ? [r.failed] : []));
			tell({ places: arrange(merge(lists, lead)), replies: { ...replies }, waiting: all.length < this.services.length, failure: all.length > 0 && failed.length === all.length ? failed[0]! : null });
		};
		let late = false;
		const grace = setTimeout(() => {
			late = true;
			if (entries(lists).some(([, l]) => l.length > 0) && entries(replies).length < this.services.length) publish();
		}, GRACE_MS);
		await Promise.all(
			this.services.map(async (service) => {
				const answer = await attempt(LIMIT_MS, (own) => ask(service, AbortSignal.any([signal, own])));
				if (answer.ok) lists[service.service] = answer.value;
				replies[service.service] = answer.ok ? { gave: answer.value.length } : { failed: answer.failure };
				const done = entries(replies).length === this.services.length;
				if (done) clearTimeout(grace);
				if (done || (late && answer.ok && answer.value.length > 0)) publish();
			}),
		);
	}

	search(text: string, near: LatLon | null, within: Bounds | null, tell: (result: SearchResult) => void, signal: AbortSignal): Promise<void> {
		return this.askAll("Here", (found) => nearby(found, near), (s, own) => s.search(text, near, within, s.service === "Mapbox" ? 10 : 20, own), tell, signal);
	}

	category(category: Category, name: string, center: LatLon, radiusM: number, tell: (result: SearchResult) => void, signal: AbortSignal): Promise<void> {
		const away = (f: Found) => quick(f.best.position, center);
		return this.askAll("Here", (found) => found.filter((f) => away(f) <= radiusM * 1.1).sort((a, b) => away(a) - away(b)), (s, own) => s.category(category, name, center, radiusM, 40, own), tell, signal);
	}

	/** Suggestions for what is being typed: HERE's, with Mapbox's places and addresses. */
	async suggest(text: string, near: LatLon | null, signal: AbortSignal): Promise<{ ok: true; value: Suggestion[] } | { ok: false; failure: Failure }> {
		const both = (own: AbortSignal) => AbortSignal.any([signal, own]);
		const [fromHere, places, addresses] = await Promise.all([
			attempt(SUGGEST_MS, (own) => this.here.suggest(text, near, both(own))),
			attempt(SUGGEST_MS, (own) => this.mapbox.suggestPlaces(text, near, both(own))),
			attempt(SUGGEST_MS, (own) => this.mapbox.suggestAddresses(text, near, both(own))),
		]);
		const items = valueOr(fromHere, []);
		const mapboxPlaces = valueOr(places, []);
		const mapboxAddresses = valueOr(addresses, []);
		// Typing an address and typing a name call for different orders: the service that recognised one decides.
		const address = /\p{N}/u.test(text) && (items.some((i) => i.place && isAddress(i.place.kind)) || mapboxAddresses.some((p) => p.kind === "Address"));
		const merged = merge({ Here: items.flatMap((i) => (i.place ? [i.place] : [])), Mapbox: address ? [...mapboxAddresses, ...mapboxPlaces] : [...mapboxPlaces, ...mapboxAddresses] }, "Here");
		if (merged.length === 0 && !fromHere.ok && !places.ok && !addresses.ok) return { ok: false, failure: fromHere.failure };
		const texts = items.filter((i) => !i.place).slice(0, 1);
		return { ok: true, value: [...texts.map((i): Suggestion => ({ type: "text", title: i.title })), ...nearby(merged, near).slice(0, 9).map((found): Suggestion => ({ type: "place", found }))] };
	}

	/**
	 * Asks the services that have not spoken yet about a place, so that its facts can be compared. [within]: how far the
	 * answers may be, for places that share their name with the next one of their kind. [heard]: told of each answer as it comes.
	 */
	async describe(found: Found, within = Number.POSITIVE_INFINITY, heard: (service: Service) => void = () => {}): Promise<Found> {
		const place = found.best;
		if (isAddress(place.kind)) return found;
		const known = entries(found.by).map(([, p]) => p);
		const by: By<Place> = { ...found.by };
		await Promise.all(
			this.services
				.filter((s) => !found.by[s.service])
				.map(async (service) => {
					const answer = valueOr(await attempt(LIMIT_MS, (own) => service.lookup(place.name, place.position, own)), []);
					const own = answer
						.filter((p) => (same(place, p) || known.some((k) => same(k, p))) && quick(p.position, place.position) < within)
						.sort((a, b) => quick(a.position, place.position) - quick(b.position, place.position))[0];
					if (own) {
						by[service.service] = own;
						heard(service.service);
					}
				}),
		);
		if (entries(by).length === 0) return found;
		const kept = best(by);
		// Picked on the map, it stays where it was touched.
		return { best: { ...kept, name: place.name, kind: place.kind === "Place" ? kept.kind : place.kind, position: known.length === 0 ? place.position : kept.position }, by };
	}

	/** The address at a point, as the services see it. */
	async address(where: LatLon, heard: (service: Service) => void = () => {}): Promise<{ found: Found | null; failure: Failure | null }> {
		const by: By<Place> = {};
		let failure: Failure | null = null;
		await Promise.all(
			this.services.map(async (service) => {
				const answer = await attempt(LIMIT_MS, (own) => service.reverse(where, own));
				if (answer.ok && answer.value) {
					by[service.service] = answer.value;
					heard(service.service);
				} else if (!answer.ok) failure ??= answer.failure;
			}),
		);
		if (entries(by).length === 0) return { found: null, failure };
		// An answer far from the point is about somewhere else.
		const near = Object.fromEntries(entries(by).filter(([, p]) => quick(p.position, where) < 150)) as By<Place>;
		const kept = entries(near).length > 0 ? near : by;
		return { found: { best: best(kept), by: kept }, failure: null };
	}

	/** The address at a point, by one service: enough for a name. */
	addressBy(at: LatLon, signal: AbortSignal): Promise<Place | null> {
		return this.here.reverse(at, signal);
	}

	async extras(found: Found): Promise<PlaceExtras | null> {
		const id = found.by.Mapbox?.sourceId;
		if (!id || isAddress(found.best.kind)) return null;
		const [record, rating] = await Promise.all([attempt(LIMIT_MS, (s) => this.mapbox.extras(id, s)), attempt(LIMIT_MS, (s) => this.mapbox.rating(id, s))]);
		const a = valueOr(record, null);
		const b = valueOr(rating, null);
		if (!a && !b) return null;
		return { photos: a?.photos.length ? a.photos : (b?.photos ?? []), rating: b?.rating ?? null, attributes: a?.attributes ?? [], busy: a?.busy ?? {}, closedForGood: a?.closedForGood ?? false };
	}
}

/** Namesakes at the other end of the country go when there is one around the corner. */
function nearby(found: Found[], near: LatLon | null): Found[] {
	if (!near) return found;
	const away = (f: Found) => quick(f.best.position, near);
	if (!found.some((f) => !isAddress(f.best.kind) && away(f) < 30_000)) return found;
	return found.filter((f) => isAddress(f.best.kind) || away(f) < 150_000);
}
