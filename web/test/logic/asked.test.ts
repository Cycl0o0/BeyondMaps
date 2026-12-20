// What the web app asks of the services, with every option it has, held against what the site passes on
// (src/rules.ts), as what the phone app asks is (testdata/relay.json, test/worker/relay.test.ts). A request that gains
// a parameter without its rule fails here, and not in front of someone.
import { readFileSync } from "node:fs";
import { afterEach, beforeEach, describe, expect, it, vi } from "vite-plus/test";
import { CATEGORIES, type Place } from "../../app/core/place.ts";
import type { Route, TravelMode } from "../../app/core/route.ts";
import { type Avoid, RouteRepository, type RouteRequest, type Timing } from "../../app/data/directions.ts";
import { respond } from "../../app/data/grok.ts";
import { findReach, incidentsIn, PointLookup, profile } from "../../app/data/ground.ts";
import { IndoorPlans } from "../../app/data/indoor.ts";
import { type Json, list, some } from "../../app/data/json.ts";
import { placesWithin } from "../../app/data/mapPlaces.ts";
import { EsriPlaces, HerePlaces, mapboxPlace, MapboxPlaces, TomTomPlaces } from "../../app/data/places.ts";
import { Reviews } from "../../app/data/reviews.ts";
import { Transitous, type TransitWords } from "../../app/data/transit.ts";
import { Weather } from "../../app/data/weather.ts";
import { baseStyle, fontOf } from "../../app/map/bases.ts";
import { overlays } from "../../app/map/layers.ts";
import { palettes } from "../../shared/generated/palettes.ts";
import { knows } from "../../src/rules.ts";

const SITE = "https://maps.example.org";
const from = { lat: 46.11799, lon: -0.42984 };
const to = { lat: 46.1245, lon: -0.4215 };
const by = { lat: 46.121, lon: -0.426 };
const area = { south: 46.117, west: -0.431, north: 46.119, east: -0.428 };

interface Asked {
	door: string;
	method: string;
	path: string;
	query: URLSearchParams;
}

/** What a style of TomTom's names, as its server hands it on: the key is gone, the name it travels under is not. */
const tomtomStyle = {
	version: 8,
	glyphs: "https://api.tomtom.com/maps/orbis/assets/fonts/0.8.1-0/{fontstack}/{range}.pbf?apiVersion=1&key=",
	sprite: "https://api.tomtom.com/maps/orbis/assets/sprites/0.8.1-0/sprite?map=basic_street-light&apiVersion=1&key=",
	sources: {
		vectorTiles: { type: "vector", tiles: ["https://api.tomtom.com/maps/orbis/map-display/tile/{z}/{x}/{y}.pbf?apiVersion=1&key="] },
		satellite: { type: "raster", tiles: ["https://api.tomtom.com/maps/orbis/map-display/tile/satellite/{z}/{x}/{y}.jpg?apiVersion=1&key="] },
	},
	layers: [],
};
/** And one of Esri's. A browser reads `styles/../sprites` as `sprites`. */
const esriStyle = {
	version: 8,
	glyphs: "https://basemaps-api.arcgis.com/arcgis/rest/services/World_Basemap_v2/VectorTileServer/resources/fonts/{fontstack}/{range}.pbf?token=",
	sprite: `https://cdn.arcgis.com/sharing/rest/content/items/${"0f".repeat(16)}/resources/styles/../sprites/sprite`,
	sources: {
		esri: { type: "vector", url: "https://basemaps-api.arcgis.com/arcgis/rest/services/World_Basemap_v2/VectorTileServer", tiles: ["https://basemaps-api.arcgis.com/arcgis/rest/services/World_Basemap_v2/VectorTileServer/tile/{z}/{y}/{x}.pbf?token="] },
		imagery: { type: "raster", url: "https://ibasemaps-api.arcgis.com/arcgis/rest/services/World_Imagery/MapServer", tiles: ["https://ibasemaps-api.arcgis.com/arcgis/rest/services/World_Imagery/MapServer/tile/{z}/{y}/{x}?token="] },
	},
	layers: [],
};
const hereStyle = { version: 8, sources: { omv: { type: "vector", tiles: [] } }, layers: [] };

let asked: Asked[];
const kept = new Map<string, string>();

/** A request as the site reads it. */
function read(address: string, method = "GET"): Asked | null {
	const url = new URL(address, SITE);
	const [, api, maps, door, ...rest] = url.pathname.split("/");
	return url.origin === SITE && api === "api" && maps === "maps" && door ? { door, method, path: rest.join("/"), query: url.searchParams } : null;
}

const refused = (all: Asked[]) => all.filter((one) => !knows(one.door, one.method, one.path, one.query)).map((one) => `${one.method} ${one.door}/${one.path}?${one.query}`);

beforeEach(() => {
	asked = [];
	kept.clear();
	vi.useFakeTimers();
	vi.stubGlobal("location", { origin: SITE });
	vi.stubGlobal("localStorage", { getItem: (key: string) => kept.get(key) ?? null, setItem: (key: string, value: string) => void kept.set(key, value), removeItem: (key: string) => void kept.delete(key) });
	vi.stubGlobal("fetch", async (input: RequestInfo | URL, init?: RequestInit) => {
		const address = String(input);
		const one = read(address, init?.method ?? "GET");
		if (one) asked.push(one);
		if (address.startsWith("/app/here/")) return Response.json(hereStyle);
		if (one?.path.endsWith("style.json")) return Response.json(tomtomStyle);
		if (one?.path.startsWith("style/")) return Response.json(esriStyle);
		return Response.json({});
	});
});

afterEach(() => {
	vi.useRealTimers();
	vi.unstubAllGlobals();
});

/** Lets the app ask, at the pace it keeps to: what comes back is nothing it can read, and that is not looked at here. */
async function ask(work: () => Promise<unknown>): Promise<void> {
	let done = false;
	void work()
		.catch(() => undefined)
		.finally(() => {
			done = true;
		});
	while (!done) await vi.advanceTimersByTimeAsync(500);
}

const words: TransitWords = { walkTo: (place) => `Marcher jusqu’à ${place}`, take: (line, towards, from) => `Prendre ${line} à ${from}${towards ? ` vers ${towards}` : ""}`, arriveAt: (place) => `Arriver à ${place}`, start: "Départ", destination: "Arrivée" };
const place = (): Place => some(list((JSON.parse(readFileSync(new URL("../../../testdata/answers/mapbox_forward.json", import.meta.url), "utf8")) as Json).features).map(mapboxPlace))[0]!;

describe("what the web app asks of the services", () => {
	it("is passed on by the site: places and addresses", async () => {
		const [food, bakery] = [CATEGORIES.find((c) => c.tomtom !== null)!, CATEGORIES.find((c) => c.tomtom === null)!];
		const mapbox = new MapboxPlaces("fr");
		await ask(() => mapbox.search("café", from, null, 8));
		await ask(() => mapbox.search("café", null, area, 8));
		await ask(() => mapbox.suggestPlaces("caf", from));
		await ask(() => mapbox.suggestAddresses("14 rue des", from));
		await ask(() => mapbox.category(food, "Restaurants", from, 600, 10));
		await ask(() => mapbox.lookup("Le Comptoir des Marées", from));
		await ask(() => mapbox.reverse(from));
		await ask(() => mapbox.extras("dXJuOm1ieHBvaTpzZWxlbml0ZXM"));
		await ask(() => mapbox.rating("dXJuOm1ieHBvaTpzZWxlbml0ZXM="));
		const here = new HerePlaces("fr");
		await ask(() => here.suggest("caf", from));
		await ask(() => here.suggest("caf", null));
		for (const service of [here, new TomTomPlaces("fr"), new EsriPlaces("fr")]) {
			await ask(() => service.search("café", from, null, 8));
			await ask(() => service.search("café", null, area, 8));
			await ask(() => service.search("café", null, null, 8));
			await ask(() => service.category(food, "Restaurants", from, 600, 10));
			await ask(() => service.category(bakery, "Boulangeries", from, 600, 10));
			await ask(() => service.lookup("Le Comptoir des Marées", from));
			await ask(() => service.reverse(from));
		}
		expect(refused(asked)).toEqual([]);
		expect(new Set(asked.map((one) => one.door))).toEqual(new Set(["mapbox", "here", "tomtom", "esri"]));
		expect(asked.length).toBeGreaterThan(25);
	});

	it("is passed on by the site: ways, by every means and with every wish", async () => {
		const transit = new Transitous("fr", words);
		const routes = new RouteRepository(transit, words);
		const way = (mode: TravelMode, more: Partial<RouteRequest> = {}): RouteRequest => ({ stops: [from, to], mode, avoid: [], timing: { when: "now" }, alternatives: true, language: "fr", imperial: false, ...more });
		const timings: Timing[] = [{ when: "now" }, { when: "depart", at: Date.UTC(2026, 11, 17, 13) }, { when: "arrive", at: Date.UTC(2026, 11, 17, 13) }];
		const avoids: Avoid[][] = [[], ["Tolls"], ["Tolls", "Motorways", "Ferries"]];
		for (const mode of ["Drive", "Walk", "Cycle", "Transit"] as const) {
			for (const timing of timings) {
				for (const avoid of avoids) await ask(() => routes.all(way(mode, { timing, avoid }), () => {}));
			}
			await ask(() => routes.all(way(mode, { stops: [from, by, by, to], imperial: true, language: "en", alternatives: false }), () => {}));
			await ask(() => routes.routes(way(mode)));
		}
		await ask(() => routes.complete({ mode: "Drive", hasToll: true, toll: null, limits: [], geometry: [from, by, to] } as unknown as Route));
		expect(refused(asked)).toEqual([]);
		expect(new Set(asked.map((one) => one.door))).toEqual(new Set(["mapbox", "here", "tomtom", "esri", "valhalla", "transitous"]));
		// A way by two places names both to HERE, which takes each by the same name.
		expect(asked.some((one) => one.door === "here" && one.path === "routes" && one.query.getAll("via").length === 2)).toBe(true);
		expect(asked.some((one) => one.door === "tomtom" && one.query.getAll("avoid").length === 3)).toBe(true);
		expect(asked.some((one) => one.door === "here" && one.path === "import" && one.method === "POST")).toBe(true);
	});

	it("is passed on by the site: the ground, public transport, the weather, what people say and Topo", async () => {
		const transit = new Transitous("fr", words);
		await ask(() => profile([from, by, to]));
		await ask(() => incidentsIn(area, "fr"));
		await ask(() => new PointLookup("fr").at(from, () => {}));
		for (const mode of ["Drive", "Walk", "Cycle", "Transit"] as const) await ask(() => findReach(transit, from, mode, 15));
		await ask(() => transit.around(from, 300, 8));
		await ask(() => transit.at("fr-astrolabe_T1", 8));
		await ask(() => transit.stops(area));
		await ask(() => transit.rentalsIn(area));
		await ask(() => transit.rentalsAround(from, 300));
		await ask(() => transit.vehicles(area, 15.5, Date.UTC(2026, 11, 17, 13), Date.UTC(2026, 11, 17, 13, 5)));
		await ask(() => transit.trip("20261217_13:00_fr-astrolabe_T1"));
		for (const [language, imperial] of [["fr", false], ["en", true]] as const) {
			const weather = new Weather(language, () => imperial);
			const town = { key: "623", name: "Sainte-Lune", city: "Sainte-Lune", area: "Haute-Rive", country: "France", zone: "Europe/Paris" };
			await ask(() => weather.place(from));
			await ask(() => weather.now(town));
			await ask(() => weather.hours(town));
			await ask(() => weather.days(town));
		}
		const reviews = new Reviews("fr");
		const cafe = place();
		await ask(() => reviews.about("Yelp", cafe));
		await ask(() => reviews.about("Tripadvisor", cafe));
		await ask(() => reviews.about("Tripadvisor", { ...cafe, address: { ...cafe.address, postcode: null } }));
		// A place it was asked about before is asked for by its number.
		for (const key of [...kept.keys()].filter((name) => name.startsWith("trip|"))) kept.set(key, "1234567");
		await ask(() => new Reviews("en").about("Tripadvisor", cafe));
		await ask(() => reviews.read({ critic: "Yelp", id: "lune0Cafe1Selenites2xy" } as never));
		await ask(() => reviews.read({ critic: "Tripadvisor", id: "1234567" } as never));
		await ask(() => placesWithin(area, ["mapbox", "here", "tomtom", "esri"], "fr", new AbortController().signal));
		await ask(() => new IndoorPlans().within(area));
		await ask(async () => {
			for await (const _ of respond([{ role: "user", content: "Bonjour" }], [])) break;
		});
		expect(refused(asked)).toEqual([]);
		expect(new Set(asked.map((one) => one.door))).toEqual(new Set(["mapbox", "here", "tomtom", "esri", "transitous", "accuweather", "yelp", "tripadvisor", "overpass", "grok"]));
		expect(asked.some((one) => one.door === "tripadvisor" && one.path === "1234567")).toBe(true);
		expect(asked.filter((one) => one.door === "tripadvisor").map((one) => one.path)).toEqual(expect.arrayContaining(["search", "nearby", "1234567/reviews"]));
		// The heights, the places and what is around a point are read in the tiles of each maker's own map.
		expect(asked.filter((one) => /^(?:omv|base)\/|\/tile\/\d/.test(one.path)).map((one) => `${one.door}/${one.path.replace(/\d+/g, "N")}`)).toEqual(
			expect.arrayContaining([
				"here/omv/N/N/N",
				"here/base/N/N/N/png",
				"tomtom/maps/orbis/display/vector/tile/N/N/N",
				"tomtom/maps/orbis/display/hillshade/tile/N/N/N",
				"esri/basemaps-api/arcgis/rest/services/World_Basemap_vN/VectorTileServer/tile/N/N/N.pbf",
				"esri/basemaps-api/arcgis/rest/services/World_Places_vN/VectorTileServer/tile/N/N/N.pbf",
			]),
		);
	});

	it("is passed on by the site: the maps of the others, and what the app lays over any of them", async () => {
		/** Every address a style names, as the map asks for it. */
		const named = (style: Json, letters: string[]): string[] => {
			const fill = (address: string) => address.replace("{z}", "12").replace("{x}", "2043").replace("{y}", "1455").replace("{fontstack}", letters.join(",")).replace("{range}", "0-255");
			const sprite = String(style.sprite ?? "");
			const pictures = sprite === "" ? [] : ["", "@2x"].flatMap((size) => ["json", "png"].map((kind) => sprite.replace(/(\?|$)/, `${size}.${kind}$1`)));
			return [...Object.values<Json>(style.sources ?? {}).flatMap((source) => list(source.tiles).map(String)), ...(style.glyphs ? [String(style.glyphs)] : []), ...pictures].map(fill);
		};
		const drawn: Asked[] = [];
		for (const base of ["Here", "TomTom", "Esri"] as const) {
			for (const view of ["Explore", "Satellite"] as const) {
				for (const dark of [false, true]) {
					const style = (await baseStyle(base, view, dark, "fr")) as unknown as Json;
					for (const address of named(style, [...fontOf[base], ...fontOf[base]])) {
						const one = read(address);
						// HERE's letters are files of this site.
						if (one) drawn.push(one);
						else expect(address).toMatch(/^https:\/\/maps\.example\.org\/app\/here\/fonts\//);
					}
				}
			}
		}
		const shades = palettes.blue!.light;
		for (const [base, view] of [["Mapbox", "Transit"], ["Here", "Transit"], ["Mapbox", "Drive"], ["TomTom", "Drive"]] as const) {
			for (const [, source] of overlays({ base, view, dark: false, buildings: true, shades }, ["mapbox", "here", "tomtom", "esri"]).sources) {
				for (const address of "tiles" in source ? (source.tiles ?? []) : []) {
					const one = read(address.replace("{z}", "12").replace("{x}", "2043").replace("{y}", "1455"));
					if (one) drawn.push(one);
				}
			}
		}
		expect(refused([...asked, ...drawn])).toEqual([]);
		const kinds = new Set(drawn.map((one) => `${one.door}/${one.path.replace(/\d+/g, "N")}`));
		for (const kind of ["here/omv/N/N/N", "here/base/N/N/N/jpeg", "tomtom/maps/orbis/map-display/tile/N/N/N.pbf", "tomtom/maps/orbis/map-display/tile/satellite/N/N/N.jpg", "tomtom/maps/orbis/assets/sprites/N.N.N-N/sprite@Nx.png", "tomtom/maps/orbis/traffic/flow/vector/tile/N/N/N", "esri/ibasemaps-api/arcgis/rest/services/World_Imagery/MapServer/tile/N/N/N", `esri/cdn/sharing/rest/content/items/${"0f".repeat(16).replace(/\d+/g, "N")}/resources/sprites/sprite.json`]) {
			expect([...kinds], kind).toContain(kind);
		}
		// The lines of public transport are HERE's, over any map.
		expect(drawn.some((one) => one.door === "here" && one.query.get("content") === "transit")).toBe(true);
	});
});
