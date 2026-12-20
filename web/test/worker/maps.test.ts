// The way to the services, and who may have which file.
import { createExecutionContext } from "cloudflare:test";
import { env, exports } from "cloudflare:workers";
import { afterEach, beforeEach, describe, expect, it, vi } from "vite-plus/test";
import { indoorQuery } from "../../shared/indoor.ts";
import worker from "../../src/index.ts";
import { named } from "../../src/pages.ts";
import { capOf, type Product } from "../../src/quota.ts";
import { forget } from "../../src/session.ts";
import vectors from "../vectors.json";
import { addMember, call, createShare, ORIGIN } from "./helpers.ts";

let headers: Record<string, string>;
/** What was sent to the services, and what they answer. */
let sent: Request[];
let answer: (request: Request) => Response;

const ask = (path: string, init: RequestInit = {}, own = headers) => worker.fetch(new Request(ORIGIN + path, { ...init, headers: { ...own, ...init.headers } }) as never, env as never, createExecutionContext());
const used = async (product: Product) => (await exports.Counter.getByName("counter").used())[product] ?? 0;

beforeEach(async () => {
	forget();
	const opened = await call("POST", "/api/v1/session", { json: { proof: vectors.account.proof }, headers: { Origin: ORIGIN } });
	headers = { Cookie: opened.headers.get("Set-Cookie")!.split(";")[0]!, Origin: ORIGIN };
	sent = [];
	answer = () => Response.json({ items: [] });
	vi.stubGlobal("fetch", async (input: RequestInfo | URL, init?: RequestInit) => {
		const request = new Request(input as never, init as never) as unknown as Request;
		sent.push(request);
		return answer(request);
	});
});

afterEach(() => vi.unstubAllGlobals());

describe("places and ways sent to someone", () => {
	it("are made by the owner only, and keep nothing of what they show", async () => {
		expect((await ask("/api/v1/spots", { method: "POST", body: "{}" }, { Origin: ORIGIN })).status).toBe(401);
		const made = await ask("/api/v1/spots", { method: "POST", body: "{}" });
		expect(made.status).toBe(201);
		const { id, expiresAt, by } = (await made.json()) as { id: string; expiresAt: number; by: string };
		expect(id).toMatch(/^[A-Za-z0-9_-]{22}$/);
		expect(expiresAt - Date.now()).toBeGreaterThan(29 * 24 * 3_600_000);
		// The owner, as the site names them (vitest.config.ts).
		expect(by).toBe("Robin");
		// The map is Mapbox's while the link is young, counted as that of a live position.
		const before = await used("MapboxMaps");
		const map = await ask(`/api/v1/spots/${id}/map`, {}, {});
		expect(map.status).toBe(200);
		expect(await map.json()).toEqual({ token: "pk.mapbox-token-of-the-test-suite" });
		await vi.waitFor(async () => expect(await used("MapboxMaps")).toBe(before + 1));
		expect((await ask(`/api/v1/spots/${"x".repeat(22)}/map`, {}, {})).status).toBe(404);
		expect((await ask("/api/v1/spots/short/map", {}, {})).status).toBe(404);
	});
});

describe("the way to the services", () => {
	it("adds the key, and takes none from the browser", async () => {
		const response = await ask("/api/maps/here/discover?q=caf%C3%A9&at=46.1,-0.4&apiKey=mine&access_token=x");
		expect(response.status).toBe(200);
		const url = new URL(sent[0]!.url);
		expect(url.origin + url.pathname).toBe("https://discover.search.hereapi.com/v1/discover");
		expect(url.searchParams.getAll("apiKey")).toEqual(["here-key-of-the-test-suite"]);
		expect(url.searchParams.get("q")).toBe("café");
		expect(url.searchParams.has("access_token")).toBe(false);
		// Nothing of the person goes along.
		expect(sent[0]!.headers.get("Cookie")).toBeNull();
		expect(sent[0]!.headers.get("User-Agent")).toBe("BeyondMaps/1.0 (web; personal use)");
		// Not even where they ask from, which Cloudflare would say in this header were it left unwritten.
		expect(sent[0]!.headers.get("CF-Connecting-IP")).toBe("2a06:98c0:3600::103");
		await ask("/api/maps/yelp/businesses/search?term=x");
		expect(sent[1]!.headers.get("Authorization")).toBe("Bearer yelp-key-of-the-test-suite");
	});

	it("is for the owner, and for what the app asks", async () => {
		expect((await ask("/api/maps/here/discover?q=x", {}, {})).status).toBe(401);
		for (const path of ["/api/maps", "/api/maps/", "/api/maps/here", "/api/maps/here/other", "/api/maps/nobody/x", "/api/maps/mapbox/tokens/v2", "/api/maps/mapbox/styles/v1/mapbox/standard", "/api/maps/esri/elsewhere/x", "/api/maps/tomtom/../x"]) {
			expect((await ask(path)).status, path).toBe(404);
		}
		expect((await ask("/api/maps/here/discover", { method: "POST", body: "{}" })).status).toBe(405);
		expect((await ask("/api/maps/tomtom/maps/orbis/places/reverseGeocode?position=0,0")).status).toBe(503);
		expect(sent).toEqual([]);
	});

	it("passes the language the app asks for, and not what the browser says of its owner", async () => {
		const traffic = "/api/maps/mapbox/search/geocode/v6/reverse?longitude=0&latitude=0";
		await ask(traffic, { headers: { "Accept-Language": "fr" } });
		expect(sent.at(-1)!.headers.get("Accept-Language")).toBeNull();
	});

	it("asks TomTom for a search as the apps write one, and tells it alone what they tell it", async () => {
		// TomTom has no key in this suite: it is given one for these.
		const own = { ...env, TOMTOM_KEY: "tomtom-key-of-this-test" };
		const tomtom = (init: RequestInit) => worker.fetch(new Request(`${ORIGIN}/api/maps/tomtom/maps/orbis/places/discover`, { method: "POST", ...init, headers: { ...headers, ...init.headers } }) as never, own as never, createExecutionContext());
		const names = ["TomTom-Api-Version", "Attributes", "Accept-Language"];
		const said = { "TomTom-Api-Version": "3", Attributes: "results", "Accept-Language": "fr" };
		await tomtom({ headers: said, body: JSON.stringify({ maxResults: 100_000, query: "x".repeat(300), origin: { type: "point", coordinates: [-0.4, 46.1] }, filters: { types: ["poi"] }, preferences: "near", batch: [{ query: "a" }, { query: "b" }] }) });
		expect(await sent.at(-1)!.clone().json()).toEqual({ maxResults: 100, query: "x".repeat(200), origin: { type: "point", coordinates: [-0.4, 46.1] }, filters: { types: ["poi"] } });
		expect(names.map((name) => sent.at(-1)!.headers.get(name))).toEqual(["3", "results", "fr"]);
		// What the apps never say is not said for them.
		await tomtom({ headers: { "TomTom-Api-Version": "1; other", Attributes: "everything", "Accept-Language": "fr-FR,fr;q=0.9" }, body: "{}" });
		expect(await sent.at(-1)!.clone().json()).toEqual({ maxResults: 10 });
		expect(names.map((name) => sent.at(-1)!.headers.get(name))).toEqual([null, null, null]);
		// And no other service is told any of it.
		await ask("/api/maps/here/discover?q=x", { headers: said });
		expect(names.map((name) => sent.at(-1)!.headers.get(name))).toEqual([null, null, null]);
	});

	it("asks Esri for one way at a time, writing its stops from the points the apps send", async () => {
		const way = (stops: string, more = "") => `/api/maps/esri/solve?f=json&stops=${stops}${more}`;
		const before = await used("EsriRoutes");
		expect((await ask(way("2.100000,48.800000;2.200000,48.900000;2.300000,48.700000", "&directionsLanguage=fr&travelMode=walk&startTime=now"))).status).toBe(200);
		const asked = new URL(sent[0]!.url).searchParams;
		// Each a stop with a name, all of one way.
		expect(JSON.parse(asked.get("stops")!)).toEqual({
			features: [
				{ geometry: { x: 2.1, y: 48.8 }, attributes: { Name: "votre départ" } },
				{ geometry: { x: 2.2, y: 48.9 }, attributes: { Name: "l'étape 1" } },
				{ geometry: { x: 2.3, y: 48.7 }, attributes: { Name: "votre destination" } },
			],
		});
		// Its way of walking, whole.
		expect(JSON.parse(asked.get("travelMode")!)).toMatchObject({ type: "WALK", impedanceAttributeName: "WalkTime", id: "caFAgoThrvUpkFBW" });
		expect(asked.get("startTime")).toBe("now");
		// By car and in English, no way of travelling is named.
		expect((await ask(way("-0.43,46.11;-0.42,46.12", "&directionsLanguage=en"))).status).toBe(200);
		const car = new URL(sent[1]!.url).searchParams;
		expect((JSON.parse(car.get("stops")!) as { features: { attributes: { Name: string } }[] }).features.map((stop) => stop.attributes.Name)).toEqual(["your start", "your destination"]);
		expect(car.has("travelMode")).toBe(false);
		const stop = (x: number, y: number, attributes: object) => ({ geometry: { x, y }, attributes });
		for (const [why, stops] of Object.entries({
			// As Esri itself takes them: stops told apart by the name of a way make as many ways, each of which is billed.
			"several ways": JSON.stringify({ features: [stop(2.1, 48.8, { RouteName: "a" }), stop(2.2, 48.9, { RouteName: "a" }), stop(2.3, 48.7, { RouteName: "b" }), stop(2.4, 48.6, { RouteName: "b" })] }),
			// Esri would go and fetch them.
			"an address": JSON.stringify({ url: "https://elsewhere.test/stops.json" }),
			"an address, written short": "https://elsewhere.test/stops.json",
			"one stop": "2.1,48.8",
			"too many": Array.from({ length: 13 }, (_, i) => `${(2 + i / 100).toFixed(2)},48.8`).join(";"),
			"half a point": "2.1,48.8;2.2",
			"more than a point": "2.1,48.8;2.2,48.9,0",
			"a name beside": "2.1,48.8;2.2,48.9;RouteName=b",
			"not a number": "2.1,48.8;1e3,4",
		})) {
			const response = await ask(way(encodeURIComponent(stops)));
			expect(response.status, why).toBe(400);
			expect(await response.json(), why).toEqual({ error: "unknown_parameter" });
		}
		// Nor a way without stops, another way of travelling than its walk, or directions in a language the apps do not speak.
		expect((await ask("/api/maps/esri/solve?f=json")).status).toBe(400);
		expect((await ask(way("2.1,48.8;2.2,48.9", `&travelMode=${encodeURIComponent('{"type":"TRUCK"}')}`))).status).toBe(400);
		expect((await ask(way("2.1,48.8;2.2,48.9", "&directionsLanguage=de"))).status).toBe(400);
		expect(sent).toHaveLength(2);
		expect(await used("EsriRoutes")).toBe(before + 2);
	});

	it("sends on of a body what the apps write in it, and nothing beside", async () => {
		// HERE is asked about a line, point by point.
		await ask("/api/maps/here/import?transportMode=car&return=polyline,summary,tolls", { method: "POST", body: JSON.stringify({ trace: [{ lat: 46.1, lng: -0.4, more: 1 }, { lat: "46.2", lng: -0.4 }, { lat: 46.3, lng: -0.5 }], via: [{ lat: 1, lng: 1 }] }) });
		expect(await sent.at(-1)!.clone().json()).toEqual({ trace: [{ lat: 46.1, lng: -0.4 }, { lat: 46.3, lng: -0.5 }] });
		await ask("/api/maps/here/import?transportMode=car", { method: "POST", body: JSON.stringify({ trace: Array.from({ length: 3_500 }, (_, i) => ({ lat: 46 + i / 10_000, lng: -0.4 })) }) });
		expect(((await sent.at(-1)!.clone().json()) as { trace: unknown[] }).trace).toHaveLength(3_000);
		// Valhalla, whose server volunteers run: a dozen stops at most, by the three ways of going the app has.
		const asked = {
			locations: Array.from({ length: 50 }, (_, i) => ({ lat: 46 + i / 100, lon: -0.4, type: "through" })),
			costing: "truck",
			costing_options: { truck: { weight: 40 }, auto: { use_tolls: 0, top_speed: 300 } },
			units: "furlongs",
			language: "fr-FR",
			alternates: 9,
			id: "mine",
		};
		await ask("/api/maps/valhalla/route", { method: "POST", body: JSON.stringify(asked) });
		expect(await sent.at(-1)!.clone().json()).toEqual({ locations: Array.from({ length: 12 }, (_, i) => ({ lat: 46 + i / 100, lon: -0.4 })), costing: "auto", costing_options: { auto: { use_tolls: 0 } }, units: "kilometers", language: "fr-FR" });
		const ride = { locations: [{ lat: 46.1, lon: -0.4 }, { lat: 46.2, lon: -0.4 }], costing: "bicycle", costing_options: { bicycle: { bicycle_type: "Hybrid", use_roads: 0.05 } }, units: "miles", alternates: 2 };
		await ask("/api/maps/valhalla/route", { method: "POST", body: JSON.stringify(ride) });
		expect(await sent.at(-1)!.clone().json()).toEqual(ride);
	});

	it("keeps its key when a service writes it in its answer", async () => {
		const style = (key: string) => ({ glyphs: `https://basemapstyles-api.arcgis.com/fonts/{fontstack}/{range}.pbf?token=${key}`, sources: {} });
		answer = () => Response.json(style("esri-key-of-the-test-suite"));
		const response = await ask("/api/maps/esri/style/navigation?language=fr");
		expect(response.headers.get("Content-Type")).toContain("application/json");
		expect(await response.json()).toEqual(style(""));
		// A picture or a tile goes through as it is.
		answer = () => new Response(new Uint8Array([1, 2, 3]), { headers: { "Content-Type": "application/x-protobuf" } });
		expect([...new Uint8Array(await (await ask("/api/maps/here/omv/17/65331/47361")).arrayBuffer())]).toEqual([1, 2, 3]);
	});

	it("draws the maps of the others with what their styles name, each counted", async () => {
		answer = () => new Response(new Uint8Array([7]), { headers: { "Content-Type": "application/octet-stream" } });
		const [here, esri] = [await used("HereTiles"), await used("EsriTiles")];
		const drawn: [path: string, to: string][] = [
			["here/omv/12/2043/1455", "https://vector.hereapi.com/v2/vectortiles/base/mc/12/2043/1455/omv"],
			["here/omv/12/2043/1455?content=transit", "https://vector.hereapi.com/v2/vectortiles/base/mc/12/2043/1455/omv"],
			["here/base/13/4087/2910/png?style=dem&size=256", "https://maps.hereapi.com/v3/base/mc/13/4087/2910/png"],
			["here/base/12/2043/1455/jpeg?style=explore.satellite.day&size=512&scale=2&lang=fr", "https://maps.hereapi.com/v3/base/mc/12/2043/1455/jpeg"],
			["esri/style/navigation-night?language=fr", "https://basemapstyles-api.arcgis.com/arcgis/rest/services/styles/v2/styles/arcgis/navigation-night"],
			["esri/basemaps-api/arcgis/rest/services/World_Basemap_v2/VectorTileServer/tile/12/1455/2043.pbf", "https://basemaps-api.arcgis.com/arcgis/rest/services/World_Basemap_v2/VectorTileServer/tile/12/1455/2043.pbf"],
			["esri/basemaps-api/arcgis/rest/services/World_Places_v2/VectorTileServer/tile/16/23282/32694.pbf", "https://basemaps-api.arcgis.com/arcgis/rest/services/World_Places_v2/VectorTileServer/tile/16/23282/32694.pbf"],
			["esri/ibasemaps-api/arcgis/rest/services/World_Imagery/MapServer/tile/12/1455/2043", "https://ibasemaps-api.arcgis.com/arcgis/rest/services/World_Imagery/MapServer/tile/12/1455/2043"],
			["esri/basemaps-api/arcgis/rest/services/World_Basemap_v2/VectorTileServer/resources/fonts/Arial%20Regular,Arial%20Bold/0-255.pbf", "https://basemaps-api.arcgis.com/arcgis/rest/services/World_Basemap_v2/VectorTileServer/resources/fonts/Arial%20Regular,Arial%20Bold/0-255.pbf"],
			[`esri/cdn/sharing/rest/content/items/${"0f".repeat(16)}/resources/sprites/sprite@2x.json`, `https://cdn.arcgis.com/sharing/rest/content/items/${"0f".repeat(16)}/resources/sprites/sprite@2x.json`],
		];
		for (const [path, to] of drawn) {
			expect((await ask(`/api/maps/${path}`)).status, path).toBe(200);
			const url = new URL(sent.at(-1)!.url);
			expect(url.origin + url.pathname, path).toBe(to);
		}
		expect([await used("HereTiles"), await used("EsriTiles")]).toEqual([here + 4, esri + 6]);
		// TomTom has no key in this suite: its map is known all the same.
		for (const path of ["maps/orbis/assets/styles/0.*/style.json?apiVersion=1&map=basic_street-dark", "maps/orbis/assets/sprites/0.8.1-0/sprite@2x.png?apiVersion=1&map=basic_street-light", "maps/orbis/assets/fonts/0.8.1-0/Noto-Medium,Noto-Regular/0-255.pbf?apiVersion=1", "maps/orbis/map-display/tile/12/2043/1455.pbf?apiVersion=1", "maps/orbis/map-display/tile/satellite/12/2043/1455.jpg?apiVersion=1", "maps/orbis/display/vector/tile/17/65331/47361", "maps/orbis/display/hillshade/tile/13/4087/2910"]) {
			expect((await ask(`/api/maps/tomtom/${path}`)).status, path).toBe(503);
		}
		// A map of another kind, or of another look, is no one's here.
		const asked = sent.length;
		for (const path of ["here/base/12/2043/1455/png?style=explore.day&size=256", "here/base/12/2043/1455/jpeg?style=explore.day&size=512&scale=2", "here/omv/12/2043/1455?content=default", "tomtom/maps/orbis/assets/styles/0.*/style.json?apiVersion=1&map=basic_main"]) {
			expect((await ask(`/api/maps/${path}`)).status, path).toBe(400);
		}
		for (const path of ["tomtom/maps/orbis/assets/sprites/x.png", "tomtom/maps/orbis/assets/styles/1.0/style.json", "tomtom/maps/orbis/map-display/tile/12/2043/1455.png"]) {
			expect((await ask(`/api/maps/${path}`)).status, path).toBe(404);
		}
		expect(sent.length).toBe(asked);
	});

	it("takes no parameter the apps do not send, nor one of them twice", async () => {
		for (const path of [
			// What a service would bill more for, or bill as something else.
			"esri/findAddressCandidates?f=json&SingleLine=cafe&forStorage=true",
			"esri/findAddressCandidates?f=json&SingleLine=cafe&maxLocations=1&maxLocations=50",
			"esri/findAddressCandidates?f=json&SingleLine=cafe&MaxLocations=50",
			"esri/solve?f=json&stops=2.1,48.8;2.2,48.9&findBestSequence=true",
			"mapbox/search/geocode/v6/forward?q=x&permanent=true",
			"here/routes?transportMode=truck&origin=0,0&destination=1,1",
			"here/routes?transportMode=pedestrian&transportMode=car&origin=0,0&destination=1,1",
			"here/routes?transportMode=car&origin=0,0&destination=1,1&ev[freeFlowSpeedTable]=0,0.2",
			"tripadvisor/nearby?size=1&size=10",
			"tripadvisor/123/reviews?size=500",
			// And what means nothing.
			"here/discover?q=x&anything=1",
			"yelp/businesses/search?term=x&Term=y",
		]) {
			const response = await ask(`/api/maps/${path}`);
			expect(response.status, path).toBe(400);
			expect(await response.json(), path).toEqual({ error: "unknown_parameter" });
		}
		// A body's parameters are in the body.
		expect((await ask("/api/maps/esri/at-many-points?coordinates=[[0,0],[1,1]]", { method: "POST", body: "{}" })).status).toBe(400);
		expect((await ask("/api/maps/valhalla/route?costing=auto", { method: "POST", body: "{}" })).status).toBe(400);
		expect(sent).toEqual([]);
		// A way goes by as many places as it has: these may come more than once, and nothing else.
		expect((await ask("/api/maps/here/routes?transportMode=car&origin=0,0&destination=1,1&via=0.4,0.4&via=0.6,0.6&avoid[features]=tollRoad,ferry&tolls[summaries]=total")).status).toBe(200);
		expect(new URL(sent[0]!.url).searchParams.getAll("via")).toEqual(["0.4,0.4", "0.6,0.6"]);
	});

	it("passes on the tiles of the places Mapbox knows, and none other of its tiles", async () => {
		answer = () => new Response(new Uint8Array([4, 5, 6]), { headers: { "Content-Type": "application/x-protobuf" } });
		const before = await used("MapboxTiles");
		const tile = await ask("/api/maps/mapbox/v4/mapbox.mapbox-streets-v8-lite/16/32663/23612.vector.pbf");
		expect([...new Uint8Array(await tile.arrayBuffer())]).toEqual([4, 5, 6]);
		const url = new URL(sent.at(-1)!.url);
		expect(`${url.origin}${url.pathname}`).toBe("https://api.mapbox.com/v4/mapbox.mapbox-streets-v8-lite/16/32663/23612.vector.pbf");
		expect(url.searchParams.get("access_token")).toBe("pk.mapbox-token-of-the-test-suite");
		expect(await used("MapboxTiles")).toBe(before + 1);
		for (const path of ["/api/maps/mapbox/v4/mapbox.satellite/16/1/1.vector.pbf", "/api/maps/mapbox/v4/mapbox.mapbox-streets-v8-lite/16/1/1.mvt", "/api/maps/mapbox/v4/mapbox.mapbox-streets-v8-lite/x/1/1.vector.pbf"]) {
			expect((await ask(path)).status, path).toBe(404);
		}
	});

	it("counts HERE's walks and rides apart from its drives, and passes its public transport", async () => {
		const [drives, plain, transit] = [await used("HereRoutes"), await used("HereRoutesNoTraffic"), await used("HereTransit")];
		await ask("/api/maps/here/routes?transportMode=pedestrian&origin=0,0&destination=1,1");
		await ask("/api/maps/here/routes?transportMode=car&origin=0,0&destination=1,1");
		expect([await used("HereRoutes"), await used("HereRoutesNoTraffic")]).toEqual([drives + 1, plain + 1]);
		await ask("/api/maps/here/transit?origin=0,0&destination=1,1");
		const url = new URL(sent.at(-1)!.url);
		expect(`${url.origin}${url.pathname}`).toBe("https://transit.router.hereapi.com/v8/routes");
		expect(url.searchParams.get("apiKey")).toBe("here-key-of-the-test-suite");
		expect(await used("HereTransit")).toBe(transit + 1);
		// Transitous's vehicles in an area.
		await ask("/api/maps/transitous/v6/map/trips?zoom=15&min=46.11,-0.44&max=46.13,-0.42&startTime=2026-12-18T10:00:00Z&endTime=2026-12-18T10:05:00Z");
		expect(new URL(sent.at(-1)!.url).pathname).toBe("/api/v6/map/trips");
		// OpenStreetMap's plans inside buildings, from Overpass's main server or another, with no key: the app names the
		// area, and the question about it is written here.
		const area = "46.11700,-0.43100,46.11900,-0.42800";
		expect((await ask(`/api/maps/overpass/mailru?area=${area}`)).status).toBe(200);
		const overpass = new URL(sent.at(-1)!.url);
		expect(overpass.origin + overpass.pathname).toBe("https://maps.mail.ru/osm/tools/overpass/api/interpreter");
		expect([...overpass.searchParams]).toEqual([["data", indoorQuery(area)]]);
		expect((await ask(`/api/maps/overpass/elsewhere?area=${area}`)).status).toBe(404);
		// Its servers are volunteers': they are asked about what a screen shows, and nothing of the question is written by who asks.
		const asked = sent.length;
		for (const query of [
			`data=${encodeURIComponent(indoorQuery(area))}`,
			`area=${area}&data=${encodeURIComponent("[out:json];node(0,-180,90,180);out;")}`,
			"area=46.00000,-0.43100,46.90000,-0.42800",
			"area=46.11900,-0.43100,46.11700,-0.42800",
			"area=46.117,-0.431,46.119,-0.428",
			`area=${area});node(1,1,2,2`,
			`area=${area}&area=${area}`,
			"area=",
			"",
		]) {
			const refused = await ask(`/api/maps/overpass/main?${query}`);
			expect(refused.status, query).toBe(400);
			expect(await refused.json(), query).toEqual({ error: "unknown_parameter" });
		}
		expect(sent.length).toBe(asked);
		// TomTom's routing of before Orbis is known, though this suite has no key for TomTom.
		expect((await ask("/api/maps/tomtom/routing/1/calculateRoute/46.12,-0.43:46.13,-0.43/json?travelMode=bicycle")).status).toBe(503);
		expect((await ask("/api/maps/tomtom/routing/1/calculateReachableRange/46.12,-0.43/json")).status).toBe(404);
	});

	it("gives a signed-in browser the public token of Mapbox, and no other key", async () => {
		expect((await ask("/api/v1/map", {}, {})).status).toBe(401);
		const response = await ask("/api/v1/map");
		expect(response.headers.get("Cache-Control")).toBe("no-store");
		// TomTom has no key in this suite.
		expect(await response.json()).toEqual({ token: "pk.mapbox-token-of-the-test-suite", services: ["mapbox", "here", "esri", "yelp", "tripadvisor", "accuweather", "grok"] });
		// The services alone, for what draws its map by itself: no map is counted for it.
		const before = await used("MapboxMaps");
		expect((await ask("/api/v1/services", {}, {})).status).toBe(401);
		expect(await (await ask("/api/v1/services")).json()).toEqual({ services: ["mapbox", "here", "esri", "yelp", "tripadvisor", "accuweather", "grok"] });
		expect((await ask("/api/v1/services", { method: "POST", body: "{}" })).status).toBe(405);
		expect(await used("MapboxMaps")).toBe(before);
	});

	it("says why a service refused, without its key", async () => {
		answer = () => new Response("apiKey here-key-of-the-test-suite is expired", { status: 401 });
		const response = await ask("/api/maps/here/discover?q=x");
		expect(response.status).toBe(502);
		expect(await response.json()).toEqual({ error: "refused", status: 401, detail: "apiKey … is expired" });
		answer = () => {
			throw new TypeError("no network");
		};
		expect((await ask("/api/maps/here/discover?q=x")).status).toBe(504);
	});

	it("passes the weather on with its key in a header, and lets the browser keep it no longer than AccuWeather allows", async () => {
		const before = await used("AccuWeather");
		answer = () => Response.json({ Key: "9000001" });
		const place = await ask("/api/maps/accuweather/locations/v1/cities/geoposition/search?q=46.125,-0.425&language=fr-fr&apikey=mine");
		expect(place.status).toBe(200);
		const url = new URL(sent[0]!.url);
		expect(url.origin + url.pathname).toBe("https://dataservice.accuweather.com/locations/v1/cities/geoposition/search");
		expect([...url.searchParams]).toEqual([["q", "46.125,-0.425"], ["language", "fr-fr"]]);
		// The key goes in a header, never in the address, and the browser's is not taken; nothing of the person goes along.
		expect(sent[0]!.headers.get("Authorization")).toBe("Bearer accuweather-key-of-the-test-suite");
		expect(sent[0]!.url).not.toMatch(/key|mine/i);
		expect(sent[0]!.headers.get("Cookie")).toBeNull();
		expect(sent[0]!.headers.get("User-Agent")).toBe("BeyondMaps/1.0 (web; personal use)");
		// A place's number is kept thirteen days, its terms allowing fourteen; its weather, as long as the app keeps it.
		expect(place.headers.get("Cache-Control")).toBe(`private, max-age=${13 * 24 * 3600}`);
		const kept = async (path: string) => (await ask(path)).headers.get("Cache-Control");
		expect(await kept("/api/maps/accuweather/currentconditions/v1/9000001?details=true&language=fr-fr")).toBe("private, max-age=1200");
		expect(await kept("/api/maps/accuweather/forecasts/v1/hourly/12hour/9000001?metric=true")).toBe("private, max-age=1800");
		expect(await kept("/api/maps/accuweather/forecasts/v1/daily/5day/9000001?metric=true&details=true")).toBe("private, max-age=3600");
		expect(sent.map((request) => new URL(request.url).pathname)).toEqual(["/locations/v1/cities/geoposition/search", "/currentconditions/v1/9000001", "/forecasts/v1/hourly/12hour/9000001", "/forecasts/v1/daily/5day/9000001"]);
		await vi.waitFor(async () => expect(await used("AccuWeather")).toBe(before + 4));
		// Only what its smallest plan gives, and what the app asks.
		for (const path of [
			"/api/maps/accuweather/forecasts/v1/daily/10day/9000001",
			"/api/maps/accuweather/forecasts/v1/hourly/72hour/9000001",
			"/api/maps/accuweather/forecasts/v1/minute?q=46.1,-0.4",
			"/api/maps/accuweather/alerts/v1/9000001",
			"/api/maps/accuweather/locations/v1/cities/search?q=Paris",
			"/api/maps/accuweather/currentconditions/v1/9000001/historical/24",
			"/api/maps/accuweather/currentconditions/v1/",
			"/api/maps/accuweather/currentconditions/v1/9%2F..%2Fx",
		]) {
			expect((await ask(path)).status, path).toBe(404);
		}
		expect((await ask("/api/maps/accuweather/currentconditions/v1/9000001", { method: "POST", body: "{}" })).status).toBe(405);
		expect((await ask("/api/maps/accuweather/currentconditions/v1/9000001", {}, {})).status).toBe(401);
		expect(sent).toHaveLength(4);
		// A refusal of AccuWeather's is told without the key, and the browser does not keep it.
		answer = () => Response.json({ detail: "Bearer accuweather-key-of-the-test-suite is not valid" }, { status: 401 });
		const refused = await ask("/api/maps/accuweather/currentconditions/v1/9000001");
		expect(refused.status).toBe(502);
		const said = (await refused.json()) as { error: string; status: number; detail: string };
		expect([said.error, said.status]).toEqual(["refused", 401]);
		expect(said.detail).not.toContain("accuweather-key");
		expect(refused.headers.get("Cache-Control")).toBe("no-store");
		// The web keeps to its share of what the plan holds each month.
		expect(capOf("AccuWeather")).toBe(4_500);
	});

	it("stops at the web's share of what is free", async () => {
		expect(capOf("HereSearch")).toBe(1_500);
		expect(capOf("Transitous")).toBeNull();
		const before = await used("HereRoutes");
		await ask("/api/maps/here/routes?transportMode=car");
		expect(await used("HereRoutes")).toBe(before + 1);
		await exports.Counter.getByName("counter").spend("HereRoutes", capOf("HereRoutes")! - before - 1);
		const held = await ask("/api/maps/here/routes?transportMode=car");
		expect(held.status).toBe(429);
		expect(await held.json()).toEqual({ error: "over_allowance" });
	});

	it("counts what Esri and Tripadvisor bill", async () => {
		const heights = await used("EsriElevation");
		await ask("/api/maps/esri/at-many-points", { method: "POST", body: JSON.stringify({ f: "pjson", coordinates: [[0, 0], [1, 1], [2, 2], "elsewhere", [3]], returnGeoid: true }) });
		expect(await used("EsriElevation")).toBe(heights + 3);
		// What is sent is what was counted: the points, and nothing asked beside them.
		expect(await sent[0]!.json()).toEqual({ f: "json", coordinates: [[0, 0], [1, 1], [2, 2]] });
		const places = await used("TripadvisorContent");
		answer = () => Response.json({ data: [{ location: { id: 1 } }] });
		const context = createExecutionContext();
		const response = await worker.fetch(new Request(`${ORIGIN}/api/maps/tripadvisor/nearby?size=3`, { headers }) as never, env as never, context);
		expect(await response.json()).toEqual({ data: [{ location: { id: 1 } }] });
		// Three were asked for, one came.
		await vi.waitFor(async () => expect(await used("TripadvisorContent")).toBe(places + 1));
	});

	it("asks for as many as it counts, whatever number is written", async () => {
		const asked = async (path: string): Promise<string | null> => {
			await ask(`/api/maps/${path}`);
			return new URL(sent.at(-1)!.url).searchParams.get(path.includes("tripadvisor") ? "size" : "maxLocations");
		};
		const candidates = await used("EsriGeocoding");
		expect(await asked("esri/findAddressCandidates?f=json&SingleLine=x&maxLocations=7")).toBe("7");
		expect(await used("EsriGeocoding")).toBe(candidates + 7);
		// No more than the app ever asks for, and one where nothing is said that can be counted.
		expect(await asked("esri/findAddressCandidates?f=json&SingleLine=x&maxLocations=500")).toBe("20");
		for (const said of ["&maxLocations=", "&maxLocations=0", "&maxLocations=-3", "&maxLocations=50abc", ""]) expect(await asked(`esri/findAddressCandidates?f=json&SingleLine=x${said}`), said).toBe("1");
		expect(await used("EsriGeocoding")).toBe(candidates + 7 + 20 + 5);
		const places = await used("TripadvisorContent");
		answer = () => Response.json({ data: Array.from({ length: 10 }, (_, id) => ({ location: { id } })) });
		expect(await asked("tripadvisor/search?query=x&size=50")).toBe("10");
		for (const said of ["&size=", "&size=abc", ""]) expect(await asked(`tripadvisor/search?query=x${said}`), said).toBe("1");
		// Ten came each time, of which thirteen were asked for in all: the rest is counted too, since it was given.
		await vi.waitFor(async () => expect(await used("TripadvisorContent")).toBe(places + 40));
	});

	it("gives back what never left, and keeps count of what was not answered in time", async () => {
		const before = await used("HereSearch");
		answer = () => {
			throw new TypeError("no network");
		};
		const lost = await ask("/api/maps/here/discover?q=x");
		expect([lost.status, await lost.json()]).toEqual([504, { error: "unreachable" }]);
		await vi.waitFor(async () => expect(await used("HereSearch")).toBe(before));
		answer = () => {
			throw new DOMException("The operation timed out.", "TimeoutError");
		};
		const late = await ask("/api/maps/here/discover?q=x");
		expect([late.status, await late.json()]).toEqual([504, { error: "timeout" }]);
		// It was asked, and may have been worked on.
		expect(await used("HereSearch")).toBe(before + 1);
	});

	it("reads no answer that weighs more than an answer does", async () => {
		const megabyte = new Uint8Array(1024 * 1024);
		const endless = () =>
			new ReadableStream<Uint8Array>({
				pull(controller) {
					controller.enqueue(megabyte);
				},
			});
		// Looked through for the key, it is refused whole; passed on as it comes, it breaks off.
		answer = () => new Response(endless(), { headers: { "Content-Type": "application/json" } });
		expect((await ask("/api/maps/here/discover?q=x")).status).toBe(502);
		answer = () => new Response("{}", { headers: { "Content-Type": "application/json", "Content-Length": String(64 * 1024 * 1024) } });
		expect((await ask("/api/maps/here/discover?q=x")).status).toBe(502);
		answer = () => new Response(endless(), { headers: { "Content-Type": "application/x-protobuf" } });
		const tile = await ask("/api/maps/mapbox/v4/mapbox.mapbox-streets-v8-lite/16/32663/23612.vector.pbf");
		expect(tile.status).toBe(200);
		await expect(tile.arrayBuffer()).rejects.toThrow();
	});

	it("passes a conversation to Grok as it is written, with its key, its model, and nothing kept at xAI", async () => {
		const stream = 'data: {"type":"response.output_text.delta","delta":"Bon"}\n\ndata: {"type":"response.completed","response":{"usage":{"input_tokens":3,"output_tokens":1}}}\n\n';
		answer = () => new Response(stream, { headers: { "Content-Type": "text/event-stream" } });
		const before = await used("Grok");
		const asked = { model: "grok-4.7", store: true, stream: false, input: [{ role: "user", content: "Bonjour" }], tools: [] };
		const response = await ask("/api/maps/grok/v1/responses", { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify(asked) });
		expect(response.status).toBe(200);
		expect(response.headers.get("Content-Type")).toBe("text/event-stream; charset=utf-8");
		expect(response.headers.get("Cache-Control")).toBe("no-store");
		expect(await response.text()).toBe(stream);
		const request = sent.at(-1)!;
		expect(request.url).toBe("https://api.x.ai/v1/responses");
		expect(request.headers.get("Authorization")).toBe("Bearer grok-key-of-the-test-suite");
		expect(await request.json()).toEqual({ ...asked, model: "grok-4.20-0309-non-reasoning", store: false, stream: true });
		expect(await used("Grok")).toBe(before + 1);
		// Only answers, and only for the owner.
		expect((await ask("/api/maps/grok/v1/responses")).status).toBe(405);
		expect((await ask("/api/maps/grok/v1/chat/completions", { method: "POST", body: "{}" })).status).toBe(404);
		expect((await ask("/api/maps/grok/v1/responses", { method: "POST", body: "{}" }, {})).status).toBe(401);
	});

	it("cuts an answer of Grok before its key, even written across two pieces", async () => {
		const pieces = ['data: {"delta":"the key: grok-key-of', '-the-test-suite"}\n\n'];
		answer = () =>
			new Response(
				new ReadableStream({
					start(c) {
						for (const piece of pieces) c.enqueue(new TextEncoder().encode(piece));
						c.close();
					},
				}),
				{ headers: { "Content-Type": "text/event-stream" } },
			);
		const response = await ask("/api/maps/grok/v1/responses", { method: "POST", body: JSON.stringify({ input: [] }) });
		expect(response.status).toBe(200);
		let got = "";
		let cut = false;
		const reader = response.body!.getReader();
		try {
			for (;;) {
				const { done, value } = await reader.read();
				if (done) break;
				got += new TextDecoder().decode(value);
			}
		} catch {
			cut = true;
		}
		expect(cut).toBe(true);
		// Not even its beginning has left: the end of a piece waits for the next.
		expect(got).not.toContain("grok-key");
		expect(got).not.toContain("the key");
	});

	it("passes an answer of Grok on whole, however small its pieces", async () => {
		const stream = `data: {"type":"response.output_text.delta","delta":"Bonjour, voilà — Sainte-Lune ☾"}\n\n${'data: {"type":"response.output_text.delta","delta":"…"}\n\n'.repeat(40)}data: [DONE]\n\n`;
		const bytes = new TextEncoder().encode(stream);
		for (const size of [1, 3, 25, 26, 27, 500, bytes.length]) {
			answer = () =>
				new Response(
					new ReadableStream({
						start(c) {
							for (let at = 0; at < bytes.length; at += size) c.enqueue(bytes.slice(at, at + size));
							c.close();
						},
					}),
					{ headers: { "Content-Type": "text/event-stream" } },
				);
			const response = await ask("/api/maps/grok/v1/responses", { method: "POST", body: JSON.stringify({ input: [] }) });
			expect(await response.text(), String(size)).toBe(stream);
		}
	});

	it("counts the maps that are drawn, and never refuses the owner theirs", async () => {
		const share = await createShare((await addMember("guest")).key);
		const friend = () => ask(`/api/v1/shares/${share.id}/map`, {}, {});
		const before = await used("MapboxMaps");
		expect((await friend()).status).toBe(200);
		await ask("/api/v1/map");
		await vi.waitFor(async () => expect(await used("MapboxMaps")).toBe(before + 2));
		expect(capOf("MapboxMaps")).toBe(15_000);
		await exports.Counter.getByName("counter").spend("MapboxMaps", capOf("MapboxMaps")! - before - 2);
		const held = await friend();
		expect(held.status).toBe(429);
		expect(await held.json()).toEqual({ error: "over_allowance" });
		expect(await (await ask("/api/v1/map")).json()).toMatchObject({ token: "pk.mapbox-token-of-the-test-suite" });
	});

	it("tells the owner what was used", async () => {
		const { products } = await (await ask("/api/v1/usage")).json<{ products: { product: string; cap: number | null; once: boolean }[] }>();
		expect(products.find((p) => p.product === "TripadvisorContent")).toMatchObject({ source: "Tripadvisor", cap: 1_000, once: true });
		expect((await ask("/api/v1/usage", {}, {})).status).toBe(401);
	});
});

describe("the pages", () => {
	const files: Record<string, string> = { "/login": "the password", "/app": "the app", "/live": "a live position", "/spot": "a place or a way", "/app/main-abc.js": "code", "/open/base-abc.css": "style", "/robots.txt": "Disallow: /", "/app/main-abc.css": "style of the app" };
	const assets = { fetch: async (request: Request) => (files[new URL(request.url).pathname] ? new Response(files[new URL(request.url).pathname]) : new Response(null, { status: 404 })) };
	const get = (path: string, own: Record<string, string> = {}, method = "GET") => worker.fetch(new Request(ORIGIN + path, { method, headers: own }) as never, { ...env, ASSETS: assets } as never, createExecutionContext());

	it("open a place or a way to anyone, what it shows being after its # where no request carries it", async () => {
		for (const kind of ["place", "route"]) {
			const page = await get(`/${kind}/${"A".repeat(22)}`);
			expect(await page.text(), kind).toBe("a place or a way");
			expect(page.headers.get("Content-Security-Policy")).toContain("script-src 'self'");
			expect(page.headers.get("Content-Security-Policy")).not.toContain("unsafe-inline");
		}
		for (const path of ["/place/short", "/route/", `/place/${"A".repeat(22)}/more`, `/spot`]) expect((await get(path)).status, path).toBe(404);
	});

	it("ask for the password, or show the app, at the same address", async () => {
		expect(await (await get("/")).text()).toBe("the password");
		const app = await get("/", headers);
		expect(await app.text()).toBe("the app");
		expect(app.headers.get("Cache-Control")).toBe("no-store");
		expect(app.headers.get("Content-Security-Policy")).toContain("script-src 'self' 'wasm-unsafe-eval'");
		expect(app.headers.get("Content-Security-Policy")).not.toContain("unsafe-inline");
	});

	it("keep the app's files to its owner", async () => {
		for (const path of ["/app/main-abc.js", "/app/main-abc.css", "/app", "/nothing"]) expect((await get(path)).status, path).toBe(404);
		expect((await get("/app/main-abc.js", headers)).status).toBe(200);
		expect((await get("/nothing", headers)).status).toBe(404);
		// A build without HERE's style has no such file: its owner is told so plainly, and the app goes on with another map.
		const style = await get("/app/here/berlin-day.json", headers);
		expect(style.status).toBe(404);
		expect(style.headers.get("Content-Type") ?? "").not.toContain("html");
		// Someone following an old link is led to the password.
		expect((await get("/app", { "Sec-Fetch-Mode": "navigate" })).headers.get("Location")).toBe("/");
	});

	it("let anyone read a live position and the word to the robots", async () => {
		// A page with Mapbox's map tells Mapbox the name of the site, which a token held to it is checked against; the rest says nothing.
		for (const [path, text, referrer] of [["/live", "a live position", "strict-origin"], ["/live/", "a live position", "strict-origin"], ["/open/base-abc.css", "style", "no-referrer"], ["/robots.txt", "Disallow: /", "no-referrer"]] as const) {
			const response = await get(path);
			expect(await response.text(), path).toBe(text);
			expect(response.headers.get("X-Robots-Tag")).toBe("noindex, nofollow");
			expect(response.headers.get("X-Content-Type-Options")).toBe("nosniff");
			expect(response.headers.get("Referrer-Policy"), path).toBe(referrer);
		}
		expect((await get("/live", {}, "POST")).status).toBe(404);
	});

	it("draw the icon in the theme of the site", async () => {
		const response = await get("/icon.svg");
		expect(response.headers.get("Content-Type")).toBe("image/svg+xml");
		expect(response.headers.get("Cache-Control")).toBe("public, max-age=86400");
		expect(response.headers.get("X-Content-Type-Options")).toBe("nosniff");
		const icon = await response.text();
		// Plum (vitest.config.ts): its accent under the pin, its signal in the middle of it. Nothing is styled in the file.
		expect(icon).toMatch(/^<svg xmlns="http:\/\/www\.w3\.org\/2000\/svg" viewBox="18 18 72 72">/);
		expect(icon).toContain('fill="#8e2f6f"');
		expect(icon).toContain('fill="#ffc53d"');
		expect(icon).not.toMatch(/style|<script|href/);
		expect((await get("/icon.svg", {}, "POST")).status).toBe(404);
	});

	const html = `<html><head><meta property="og:title" content="Position" /><meta property="og:description" content="Open it" /><title>BeyondMaps</title></head><body data-phase="connecting"><span id="disc"><svg></svg></span><p id="name"><span></span></p><img id="whose" src="/icon.svg" /></body></html>`;

	it("say whose position it is on the owner's own page, and show their picture", async () => {
		const asked: Request[] = [];
		const built = { fetch: async (request: Request) => (asked.push(request), new URL(request.url).pathname === "/live" ? new Response(html, { headers: { "Content-Type": "text/html", ETag: '"a"' } }) : new Response("png", { headers: { "Content-Type": "image/png" } })) };
		const see = (path: string, more: Record<string, string> = {}) => worker.fetch(new Request(ORIGIN + path, { headers: more }) as never, { ...env, ASSETS: built } as never, createExecutionContext());
		for (const path of ["/robin", "/robin/"]) {
			// An older copy of the page of anyone is not taken for this one.
			const response = await see(path, { "If-None-Match": '"a"' });
			expect(response.status).toBe(200);
			expect(asked.at(-1)!.headers.get("If-None-Match")).toBeNull();
			expect(response.headers.get("ETag")).toBeNull();
			expect(response.headers.get("X-Robots-Tag")).toBe("noindex, nofollow");
			const page = await response.text();
			expect(page).toContain('<body data-phase="connecting" data-who="Robin">');
			expect(page).toContain('<span id="disc"><img src="/robin.png"');
			expect(page).toContain('<p id="name">Robin</p>');
			expect(page).toContain('<img id="whose" src="/robin.png" />');
			expect(page).toContain(`<meta property="og:image" content="${ORIGIN}/robin.png" />`);
			expect(page).toContain("Robin · Position en direct · Live position");
		}
		expect(await (await see("/live")).text()).toBe(html);
		expect((await see("/robin.png")).headers.get("Cache-Control")).toBe("public, max-age=86400");
		// No other picture is anyone's to read.
		expect((await see("/other.png")).status).toBe(404);
	});

	it("keep the figure of anyone for an owner without a picture, and write their name as text", async () => {
		const page = await named(new Response(html, { headers: { "Content-Type": "text/html" } }), ORIGIN, { name: "Sam <b>&</b> Co", page: "/sam", picture: "" }).text();
		expect(page).toContain('<span id="disc"><svg></svg></span>');
		expect(page).toContain('<img id="whose" src="/icon.svg" />');
		expect(page).not.toContain("og:image");
		// As text where it is read, and inside its quotes where it is an attribute: nowhere as a part of the page.
		expect(page).toContain('<p id="name">Sam &lt;b&gt;&amp;&lt;/b&gt; Co</p>');
		expect(page).toContain("<title>Sam &lt;b&gt;&amp;&lt;/b&gt; Co</title>");
		expect(page).toContain('<body data-phase="connecting" data-who="Sam <b>&</b> Co">');
	});

	it("let no name out of the attribute it is written in", async () => {
		const page = named(new Response(html, { headers: { "Content-Type": "text/html" } }), ORIGIN, { name: 'x" onload="alert(1)', page: "/x", picture: "" });
		const seen: string[] = [];
		await new HTMLRewriter().on("*", { element: (e) => void seen.push(...[...e.attributes].map(([name]) => `${e.tagName}.${name}`)) }).transform(page).text();
		expect(seen).toContain("body.data-who");
		expect(seen.filter((name) => name.endsWith(".onload"))).toEqual([]);
	});
});
