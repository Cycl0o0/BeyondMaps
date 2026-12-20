// The tests of what the services answer (ServicesTest.kt, ReviewsTest): answers made up in the format of each,
// in a town that does not exist (testdata/README.md).
import { readFileSync } from "node:fs";
import { describe, expect, it, vi } from "vite-plus/test";
import { factsOf, merge, same } from "../../app/core/agreement.ts";
import { destination, length } from "../../app/core/geodesy.ts";
import { ranges } from "../../app/core/hours.ts";
import { isAddress, keysOf, type Kind, type Place, SERVICES, whereOf } from "../../app/core/place.ts";
import { isWalk, transitKind } from "../../app/core/route.ts";
import { parseHere, parseMapbox, parseValhalla } from "../../app/data/directions.ts";
import { parseIncidents, profileOf, reachAreas, sample } from "../../app/data/ground.ts";
import { failureOf, json as asked, ServiceError } from "../../app/data/http.ts";
import { type Json, list, some } from "../../app/data/json.ts";
import { checked, esriPlace, herePlace, mapboxPlace, tomtomPlace } from "../../app/data/places.ts";
import { fit, tripLocale, tripOpinion, tripPlace, tripReviews, yelpOpinion, yelpPlace, yelpReviews } from "../../app/data/reviews.ts";
import { departures, itineraries, type TransitWords } from "../../app/data/transit.ts";

const json = (name: string): Json => JSON.parse(readFileSync(new URL(`../../../testdata/answers/${name}.json`, import.meta.url), "utf8"));
const mapbox = some(list(json("mapbox_forward").features).map(mapboxPlace));
const here = some(list(json("here_discover").items).map(herePlace));
const tomtom = some(list(json("tomtom_discover").results).map(tomtomPlace));
const esri = some(list(json("esri_find").candidates).map((c) => esriPlace(c.attributes, c.location, c.address)));

describe("places", () => {
	it("one restaurant, four services", () => {
		for (const all of [mapbox, here, tomtom, esri]) {
			const p = all[0]!;
			expect(p.name).toBe("Le Comptoir des Marées");
			expect(p.address).toMatchObject({ number: "14", postcode: "96100", city: "Sainte-Lune" });
			expect(p.kind, p.service!).toBe("Food");
			expect(whereOf(p)!.startsWith("Le Comptoir"), whereOf(p)!).toBe(false);
			expect(whereOf(p)!).toContain("Rue des Marées");
		}
		const found = merge({ Mapbox: mapbox, Here: here, TomTom: tomtom, Esri: esri })[0]!;
		expect(keysOf(found.by)).toEqual([...SERVICES]);
		// One number, written three ways by the four.
		expect(new Set(Object.values(found.by).map((p) => p!.phone)).size).toBe(3);
		expect(found.best.phone!.replace(/\D/g, "").endsWith("536490142")).toBe(true);
		expect(found.best.address.countryCode).toBe("FR");
		const facts = factsOf(found.by, new Date(2026, 11, 17, 13));
		expect(facts.position!.agree).toEqual([...SERVICES]);
		expect(facts.address!.agree.length).toBeGreaterThanOrEqual(3);
		// The services do not agree on when it opens: the disagreement is kept, not hidden.
		expect(keysOf(facts.hours!.differ).length).toBeGreaterThan(0);
		expect(ranges(tomtom[0]!.hours!, 4)).toEqual(["12:00–14:00", "19:15–22:00"]);
		expect(ranges(mapbox[0]!.hours!, 4)).toEqual(["12:00–22:00"]);
	});

	it("the address at a point", () => {
		const e = json("esri_reverse");
		const all = { Mapbox: some(list(json("mapbox_reverse").features).map(mapboxPlace))[0]!, Here: some(list(json("here_reverse").items).map(herePlace))[0]!, TomTom: some(list(json("tomtom_reverse").results).map(tomtomPlace))[0]!, Esri: esriPlace(e.address, e.location, null)! };
		for (const [s, p] of Object.entries(all)) {
			expect(isAddress(p.kind), s).toBe(true);
			expect(p.address.city, s).toBe("Sainte-Lune");
			expect(p.address.line, s).toBeTruthy();
			expect(p.name.includes("96100"), s).toBe(false);
		}
		expect(factsOf(all).address).not.toBeNull();
	});

	it("suggestions while typing", () => {
		const items = some(list(json("here_autosuggest").items).map(herePlace));
		expect(items.length).toBeGreaterThanOrEqual(5);
		expect(items.every((p) => p.name.startsWith("Croq'Lune"))).toBe(true);
		// One of the eight is the car park of one of the snack bars.
		expect([...new Set(items.map((p) => p.kind))]).toEqual(["Food", "Parking"]);
		expect(items.filter((p) => p.hours).length).toBeGreaterThanOrEqual(4);
	});
});

describe("routes", () => {
	it("a drive with Mapbox", () => {
		const route = parseMapbox(json("mapbox_drive"), "Drive")[0]!;
		expect(route.distanceM > 20_000 && route.durationS > 900).toBe(true);
		expect(route.steps[0]!.maneuver.type).toBe("depart");
		expect(route.steps.at(-1)!.maneuver.type).toBe("arrive");
		expect(route.steps.slice(1).every((s) => s.road)).toBe(true);
		expect(route.steps.some((s) => s.lanes!.length >= 2 && s.lanes!.some((l) => l.use) && s.lanes!.some((l) => !l.use))).toBe(true);
		expect(route.congestion.at(-1)!.to).toBe(route.geometry.length - 1);
		expect(route.limits.some((l) => l.value === 90)).toBe(true);
		expect(Math.abs(length(route.geometry) - route.distanceM)).toBeLessThan(route.distanceM * 0.01);
	});

	it("a drive with HERE", () => {
		const route = parseHere(json("here_drive"), "Drive")[0]!;
		expect(route.toll!.amount > 20 && route.toll!.currency === "EUR" && route.hasToll).toBe(true);
		expect(route.limits.some((l) => l.value === 130)).toBe(true);
		expect(route.steps.some((s) => s.instruction.endsWith("km."))).toBe(false);
		expect(route.summary).toContain("A97");
	});

	it("a ride with Valhalla", () => {
		const route = parseValhalla(json("valhalla_bike"), "Cycle")[0]!;
		expect(route.distanceM > 1_500 && route.distanceM < 4_000).toBe(true);
		expect(Math.abs(length(route.geometry) - route.distanceM)).toBeLessThan(route.distanceM * 0.02);
		expect(route.steps.at(-1)!.maneuver.type).toBe("arrive");
	});

	it("public transport", () => {
		const words: TransitWords = { walkTo: (p) => `Walk to ${p}`, take: (l, t, f) => `Take ${l} towards ${t} at ${f}`, arriveAt: (p) => `Arrive at ${p}`, start: "start", destination: "destination" };
		const routes = itineraries(json("transit_plan"), words);
		expect(routes.length).toBeGreaterThanOrEqual(3);
		for (const r of routes) {
			expect(r.legs[0]!.mode).toBe("WALK");
			expect(r.legs.at(-1)!.to.name).toBe("destination");
			expect(r.arrival!).toBeGreaterThan(r.departure!);
			expect(r.steps.length).toBe(r.legs.length + 1);
		}
		const tram = routes[0]!.legs.find((l) => !isWalk(l))!;
		expect(transitKind(tram.mode)).toBe("Tram");
		expect(tram.color).toMatch(/^#[0-9a-f]{6}$/);
		expect(tram.stops.length).toBeGreaterThan(0);
		const next = departures(json("transit_departures"));
		expect(next.length >= 10 && next.length <= 30).toBe(true);
		expect(next.every((d, i) => i === 0 || next[i - 1]!.time <= d.time)).toBe(true);
		// The same tram, published by two feeds, is listed once.
		const keys = next.map((d) => [d.line, d.headsign, d.scheduled, d.stop.name].join("|"));
		expect(new Set(keys).size).toBe(keys.length);
	});

	it("what is on the way", () => {
		expect(parseIncidents(json("tomtom_incidents")).length).toBeGreaterThan(0);
		const line = [{ lat: 46.1, lon: -0.45 }, destination({ lat: 46.1, lon: -0.45 }, 0, 1_000), destination({ lat: 46.1, lon: -0.45 }, 0, 3_000)];
		const samples = sample(line, 7);
		expect(samples.map(([m]) => Math.round(m / 500))).toEqual([0, 1, 2, 3, 4, 5, 6]);
		const p = profileOf([[0, 10], [1, 11], [2, 20], [3, 19], [4, 5]]);
		expect([p.min, p.max, p.climb, p.descent]).toEqual([5, 20, 10, 15]);
		expect(reachAreas({ features: [{ properties: { contour: 10 }, geometry: { type: "Polygon", coordinates: [[[0, 0], [1, 0], [1, 1], [0, 0]]] } }] }, [10, 20]).map((a) => a.length)).toEqual([1, 0]);
	});
});

describe("refusals", () => {
	it("are named", () => {
		expect([498, 401, 403, 404, 429, 400, 500].map(failureOf)).toEqual(["KeyRefused", "KeyRefused", "Forbidden", "NotFound", "RateLimited", "BadRequest", "ServerError"]);
		expect(() => checked({ error: { code: 498, message: "Invalid Token", details: [] } })).toThrow(ServiceError);
	});

	it("of the site itself are told apart: asking too fast is not having had the day's part", async () => {
		const said = async (status: number, body: unknown) => {
			vi.stubGlobal("fetch", async () => Response.json(body, { status }));
			vi.spyOn(console, "warn").mockImplementation(() => {});
			try {
				await asked("HERE", "here", "discover");
				return null;
			} catch (error) {
				return (error as ServiceError).failure;
			} finally {
				vi.unstubAllGlobals();
				vi.restoreAllMocks();
			}
		};
		expect(await said(429, { error: "too_many_requests" })).toBe("RateLimited");
		expect(await said(429, { error: "over_day" })).toBe("OverDay");
		expect(await said(429, { error: "over_allowance" })).toBe("OverAllowance");
		// What a service says of its own pace comes inside the site's word, and is a matter of waiting too.
		expect(await said(502, { error: "refused", status: 429 })).toBe("RateLimited");
	});
});

/** What the review sites answer, in the shape of their real answers; the people and their words are made up. */
describe("reviews", () => {
	const comptoir: Place = { name: "Le Comptoir des Marées", position: { lat: 46.1161, lon: -0.4319 }, kind: "Place", service: null, address: {} };

	it("Yelp", () => {
		const b = { id: "abc", name: "Le Comptoir des Marées", image_url: "https://s3-media0.fl.yelpcdn.com/x/o.jpg", url: "https://www.yelp.fr/biz/x", review_count: 144, rating: 3.6, price: "€€€", coordinates: { latitude: 46.11622, longitude: -0.43185 }, phone: "+33 5 36 49 01 42" };
		expect(yelpOpinion(b)).toMatchObject({ rating: 3.6, count: 144, price: "€€€" });
		expect(same(comptoir, yelpPlace(b)!)).toBe(true);
		expect(yelpOpinion({ id: "x", review_count: 0 })).toBeNull();
		const [r, ...others] = yelpReviews({ reviews: [{ id: "1", url: "https://www.yelp.fr/biz/x?hrid=1", text: "Très bien !\n\nService  rapide...", rating: 5, time_created: "2024-02-16 07:44:18", user: { name: "Camille T." } }, { text: "" }] });
		expect(others).toEqual([]);
		expect(r!.text).toBe("Très bien !\nService  rapide...");
		expect(new Date(r!.date!).getDate()).toBe(16);
	});

	it("Tripadvisor", () => {
		const d = {
			id: 9000417, names: [{ language: "en", value: "Le Comptoir des Marées", primary: true }], status: { value: "OPEN" }, coordinates: { latitude: 46.116185, longitude: -0.431873 }, phone_numbers: [{ value: "+33 5 36 49 01 42" }],
			urls: { tripadvisor: { main: "https://www.tripadvisor.com/Restaurant_Review-x.html" } }, price_level: "Mid Range",
			traveler_ratings: { overall: { rating: 3.6, count: 2471 }, breakdowns: [{ count: 216, rating: 1 }, { count: 243, rating: 2 }, { count: 433, rating: 3 }, { count: 883, rating: 4 }, { count: 696, rating: 5 }], subratings: [{ rating: 3.6, type_name: "Service" }] },
		};
		expect(same(comptoir, tripPlace(d)!)).toBe(true);
		const o = tripOpinion(d)!;
		expect(Object.values(o.stars).reduce((a, b) => a + b, 0)).toBe(o.count);
		expect(o.parts).toEqual([["Service", 3.6]]);
		expect(o.closed).toBe(false);
		const r = tripReviews({ data: [{ id: 1, publish_ts: "2026-12-06T18:20:04.414Z", rating: 4, url: "https://www.tripadvisor.com/r1", user: { username: "camille96" }, title: [{ value: "Bon moment" }], text: [{ value: "Très bon accueil." }] }] })[0]!;
		expect(r.title).toBe("Bon moment");
		expect(new Date(r.date!).getDate()).toBe(6);
		for (const language of ["fr", "en", "de", ""]) expect(["fr-FR", "en-UK"]).toContain(tripLocale(language));
	});

	it("the right place on Tripadvisor", () => {
		const from = { lat: 46.118, lon: -0.43 };
		const fits = (name: string, kind: Kind, other: string, metersEast: number) => {
			const p = destination(from, 90, metersEast);
			return fit({ name, position: from, kind, service: null, address: { city: "Sainte-Lune" } }, { id: 1, names: [{ value: other }], coordinates: { latitude: p.lat, longitude: p.lon } }) > 0;
		};
		// Its names as it writes them: with the town after them, without accents, or shorter than ours.
		expect(fits("Le Sextant", "Bar", "Restaurant Le Sextant Sainte-Lune", 5)).toBe(true);
		expect(fits("Astrolabe-Sainte-Lune le Grand Hôtel", "Hotel", "Astrolabe Sainte Lune Le Grand Hotel", 1)).toBe(true);
		expect(fits("Chapelle Saint-Elme", "Worship", "Chapelle Saint-Elme Sainte-Lune", 14)).toBe(true);
		expect(fits("Zodiaque St Hélier", "Cinema", "Zodiaque", 11)).toBe(true);
		expect(fits("Jardin du Cloître", "Park", "Jardin du Cloître Sainte-Lune", 227)).toBe(true);
		expect(fits("Musée du Cadran", "Culture", "Chasse Au Trésor Musée Du Cadran", 8)).toBe(false);
		expect(fits("Jardin du Cloître", "Park", "Les Lucioles Jardin du Cloître", 572)).toBe(false);
		expect(fits("Au Croissant de Lune", "Bakery", "Au Croissant De Lune", 490)).toBe(false);
		expect(fits("Au Croissant de Lune", "Bakery", "L'Heure Bleue Café", 29)).toBe(false);
	});
});
