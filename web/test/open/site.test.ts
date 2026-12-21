// A public site (vitest.config.ts): the map for anyone, and what holds each visitor to their part of it.
import { createExecutionContext, runDurableObjectAlarm, runInDurableObject } from "cloudflare:test";
import { env, exports } from "cloudflare:workers";
import { afterEach, beforeEach, describe, expect, it, vi } from "vite-plus/test";
import worker from "../../src/index.ts";
import { passes } from "../../src/rules.ts";
import { capOf, dayOf, partOf, type Product } from "../../src/quota.ts";

const ORIGIN = "https://open.test";
const TOKEN = "pk.mapbox-token-of-the-test-suite";

const files: Record<string, string> = { "/login": "the password", "/app": "the app", "/live": "a live position", "/join": "an invitation", "/spot": "a place or a way", "/app/main-abc.js": "code", "/open/base-abc.css": "style", "/robots.txt": "Disallow: /" };
const assets = { fetch: async (request: Request) => (files[new URL(request.url).pathname] ? new Response(files[new URL(request.url).pathname]) : new Response(null, { status: 404 })) };

/** Where the visitor of a test asks from: each has their own, so that what one took is not held against the next. */
let from: string;
let visitors = 0;
/** What was sent to the services, and what they answer. */
let sent: Request[];
let answer: (request: Request) => Response;
/** Whom the pace was asked about, and whether they are within it. */
let paced: { asks: string[]; bulk: string[] };
let hasty: boolean;

const pace = (kept: string[]) => ({
	limit: async ({ key }: { key: string }) => {
		kept.push(key);
		return { success: !hasty };
	},
});

const ask = (path: string, init: RequestInit = {}, address = from) =>
	worker.fetch(new Request(ORIGIN + path, { ...init, headers: { "CF-Connecting-IP": address, ...init.headers } }) as never, { ...env, ASSETS: assets, ASKS: pace(paced.asks), BULK: pace(paced.bulk) } as never, createExecutionContext());

const counter = () => exports.Counter.getByName("counter");
const used = async (product: Product) => (await counter().used())[product] ?? 0;
/** What the visitors of the day were counted of a product, each for themselves. */
const taken = (product: Product) => runInDurableObject(counter(), (_, state) => state.storage.sql.exec<{ n: number }>("SELECT COALESCE(SUM(n), 0) AS n FROM visits WHERE product = ? AND who <> 'all'", product).one().n);
const error = async (response: Response) => ((await response.json()) as { error: string }).error;

beforeEach(async () => {
	from = `198.51.100.${++visitors}`;
	await runInDurableObject(counter(), (_, state) => {
		state.storage.sql.exec("DELETE FROM counts");
		state.storage.sql.exec("DELETE FROM visits");
	});
	sent = [];
	paced = { asks: [], bulk: [] };
	hasty = false;
	answer = () => Response.json({ items: [] });
	vi.stubGlobal("fetch", async (input: RequestInfo | URL, init?: RequestInit) => {
		const request = new Request(input as never, init as never) as unknown as Request;
		sent.push(request);
		return answer(request);
	});
});

afterEach(() => vi.unstubAllGlobals());

describe("the pages of a public site", () => {
	it("give the app to anyone, and let its first page be found", async () => {
		const app = await ask("/");
		expect(app.status).toBe(200);
		expect(await app.text()).toBe("the app");
		expect(app.headers.get("Set-Cookie")).toBeNull();
		expect(app.headers.get("X-Robots-Tag")).toBeNull();
		expect(app.headers.get("Cache-Control")).toBe("no-cache");
		// Mapbox is told the name of the site, which a token held to it is checked against.
		expect(app.headers.get("Referrer-Policy")).toBe("strict-origin");
		expect(app.headers.get("Content-Security-Policy")).toContain("default-src 'none'");
		const code = await ask("/app/main-abc.js");
		expect(await code.text()).toBe("code");
		expect(code.headers.get("Cache-Control")).toBe("public, max-age=31536000, immutable");
		expect(code.headers.get("X-Robots-Tag")).toBe("noindex, nofollow");
		const robots = await ask("/robots.txt");
		expect(await robots.text()).toBe("User-agent: *\nAllow: /$\nDisallow: /\n");
		expect(robots.headers.get("Content-Type")).toBe("text/plain; charset=utf-8");
		expect(await (await ask(`/place/${"a".repeat(22)}`)).text()).toBe("a place or a way");
		expect((await ask("/icon.svg")).headers.get("Content-Type")).toBe("image/svg+xml");
	});

	it("have no door, and none of what a site of one's own shows of a person", async () => {
		for (const path of ["/live", "/live/", "/join", "/login", "/me", "/robin", "/app", "/app/nothing.js", "/nothing"]) {
			const response = await ask(path, { headers: { "Sec-Fetch-Mode": "navigate" } });
			expect(response.status, path).toBe(404);
			expect(response.headers.get("Location"), path).toBeNull();
		}
		expect((await ask("/", { method: "POST" })).status).toBe(404);
	});
});

describe("what a public site does not have", () => {
	it("is an account, a vault, a device or a position to relay", async () => {
		const id = "s".repeat(22);
		for (const [method, path] of [["GET", "/api/v1/account"], ["POST", "/api/v1/session"], ["DELETE", "/api/v1/session"], ["GET", "/api/v1/sessions"], ["GET", "/api/v1/devices"], ["POST", "/api/v1/devices"], ["GET", "/api/v1/vault"], ["PUT", "/api/v1/vault/places"], ["GET", "/api/v1/me"], ["PUT", `/api/v1/shares/${id}`], ["GET", `/api/v1/shares/${id}`], ["GET", `/api/v1/shares/${id}/map`], ["GET", "/api/v1/admin/members"], ["POST", "/api/v1/admin/members"]] as const) {
			const response = await ask(path, { method, headers: { Origin: ORIGIN, Authorization: "Bearer anything", "Content-Type": "application/json" }, ...(method === "GET" || method === "DELETE" ? {} : { body: "{}" }) });
			expect(response.status, `${method} ${path}`).toBe(404);
			expect(await error(response), `${method} ${path}`).toBe("not_found");
		}
		expect(sent).toHaveLength(0);
	});
});

describe("the map of a public site", () => {
	it("is anyone's, with the services that answer here", async () => {
		const response = await ask("/api/v1/map");
		expect(response.status).toBe(200);
		expect(response.headers.get("Cache-Control")).toBe("no-store");
		// TomTom has no key in this suite, and the site takes nothing of Tripadvisor.
		expect(await response.json()).toEqual({ token: TOKEN, services: ["mapbox", "here", "esri", "yelp", "accuweather", "grok"] });
		expect(await used("MapboxMaps")).toBe(1);
		expect(paced.asks).toEqual([from]);
	});

	it("is Mapbox's alone, where the site says so", async () => {
		// What only the map of another maker is drawn with: its style, its pictures, its letters, its tiles from above.
		for (const path of [
			"here/base/12/2044/1432/jpeg?style=explore.satellite.day&size=512&scale=2&lang=fr",
			"tomtom/maps/orbis/assets/styles/0.*/style.json?apiVersion=1&map=basic_street-light",
			"tomtom/maps/orbis/assets/sprites/0.8.1-0/sprite.png?apiVersion=1&map=basic_street-light",
			"tomtom/maps/orbis/assets/fonts/0.8.1-0/Noto-Medium/0-255.pbf?apiVersion=1",
			"tomtom/maps/orbis/map-display/tile/12/2044/1432.pbf?apiVersion=1",
			"esri/style/navigation?language=fr",
			"esri/ibasemaps-api/arcgis/rest/services/World_Imagery/MapServer/tile/12/1432/2044",
			"esri/basemaps-api/arcgis/rest/services/World_Basemap_v2/VectorTileServer/resources/fonts/Arial%20Regular/0-255.pbf",
			`esri/cdn/sharing/rest/content/items/${"0f".repeat(16)}/resources/sprites/sprite.json`,
		]) {
			expect((await ask(`/api/maps/${path}`)).status, path).toBe(404);
		}
		expect(sent).toHaveLength(0);
		expect(passes("esri", "GET", "style/navigation", ["language"])).toBe(false);
		expect(passes("tomtom", "GET", "maps/orbis/map-display/tile/12/2044/1432.pbf", ["apiVersion"])).toBe(false);
		// What is asked beside a map is still passed on: places, ways, traffic.
		expect(passes("here", "GET", "discover", ["q", "at", "limit", "lang"])).toBe(true);
		expect(passes("here", "POST", "discover")).toBe(false);
		expect(passes("tomtom", "GET", "maps/orbis/traffic/flow/vector/tile/12/2044/1432", ["apiVersion"])).toBe(true);
		expect(passes("esri", "GET", "solve", ["f", "stops"])).toBe(true);
		expect(passes("nobody", "GET", "discover")).toBe(false);
		expect(passes("here", "GET", "discover/../routes")).toBe(false);
		expect(passes("here", "GET", "discover", ["q", "apiVersion"])).toBe(false);
	});

	it("is still told what the other makers know, read in the tiles of their maps", async () => {
		answer = () => new Response(new Uint8Array([1, 2]), { headers: { "Content-Type": "application/x-protobuf" } });
		// The places on the map and what is around a point, the lines of public transport, the heights.
		for (const path of [
			"here/omv/17/65412/45824",
			"here/omv/12/2044/1432?content=transit",
			"here/base/13/4088/2864/png?style=dem&size=256",
			"esri/basemaps-api/arcgis/rest/services/World_Basemap_v2/VectorTileServer/tile/16/22912/32706.pbf",
			"esri/basemaps-api/arcgis/rest/services/World_Places_v2/VectorTileServer/tile/16/22912/32706.pbf",
			"mapbox/v4/mapbox.mapbox-streets-v8-lite/12/2044/1432.vector.pbf",
		]) {
			const response = await ask(`/api/maps/${path}`);
			expect(response.status, path).toBe(200);
			expect([...new Uint8Array(await response.arrayBuffer())], path).toEqual([1, 2]);
		}
		expect([await used("HereTiles"), await used("EsriTiles"), await used("MapboxTiles")]).toEqual([3, 2, 1]);
		// Tiles come by the dozen: their pace is counted apart from that of the questions.
		expect(paced).toEqual({ asks: [], bulk: Array(6).fill(from) });
		// TomTom has no key in this suite: its tiles are known all the same.
		expect((await ask("/api/maps/tomtom/maps/orbis/display/vector/tile/17/65412/45824")).status).toBe(503);
		expect((await ask("/api/maps/tomtom/maps/orbis/display/hillshade/tile/13/4088/2864")).status).toBe(503);
		// A picture of HERE's map is not its heights.
		const asked = sent.length;
		expect((await ask("/api/maps/here/base/13/4088/2864/png?style=explore.day&size=256")).status).toBe(400);
		// Nor is the picture HERE draws when it is not told which.
		expect((await ask("/api/maps/here/base/13/4088/2864/png")).status).toBe(400);
		expect((await ask("/api/maps/here/base/13/4088/2864/png?size=256")).status).toBe(400);
		expect(sent.length).toBe(asked);
	});

	it("tells the app on a phone which services answer here, and counts no map for it", async () => {
		const response = await ask("/api/v1/services");
		expect(response.status).toBe(200);
		expect(response.headers.get("Cache-Control")).toBe("no-store");
		expect(await response.json()).toEqual({ services: ["mapbox", "here", "esri", "yelp", "accuweather", "grok"] });
		expect(await used("MapboxMaps")).toBe(0);
		expect(paced.asks).toEqual([from]);
		expect((await ask("/api/v1/services", { method: "POST", headers: { Origin: ORIGIN }, body: "{}" })).status).toBe(405);
		expect((await ask("/api/v1/services/more")).status).toBe(404);
	});

	it("is drawn for the page of a place or a way, of which nothing is kept", async () => {
		const made = await ask("/api/v1/spots", { method: "POST", headers: { Origin: ORIGIN, "Content-Type": "application/json" }, body: "{}" });
		expect(made.status).toBe(201);
		const link = (await made.json()) as Record<string, unknown>;
		// No one sends it: a public site knows nobody.
		expect(Object.keys(link)).toEqual(["id"]);
		expect(link.id).toMatch(/^[A-Za-z0-9_-]{22}$/);
		expect(await runInDurableObject(exports.Registry.getByName("registry"), (_, state) => state.storage.sql.exec("SELECT name FROM sqlite_master WHERE type = 'table' AND name = 'spots'").toArray().length === 0 || state.storage.sql.exec("SELECT id FROM spots").toArray().length === 0)).toBe(true);
		// Any link draws its map, young or old: what it shows was never here.
		for (const id of [link.id as string, "z".repeat(22)]) {
			const map = await ask(`/api/v1/spots/${id}/map`);
			expect(map.status).toBe(200);
			expect(await map.json()).toEqual({ token: TOKEN });
		}
		expect(await used("MapboxMaps")).toBe(2);
		expect((await ask("/api/v1/spots/short/map")).status).toBe(404);
	});
});

describe("the way to the services, for anyone", () => {
	it("adds the key and says whose site asks", async () => {
		const response = await ask("/api/maps/here/discover?q=caf%C3%A9&at=46.118,-0.43&apiKey=mine");
		expect(response.status).toBe(200);
		const url = new URL(sent[0]!.url);
		expect(url.origin + url.pathname).toBe("https://discover.search.hereapi.com/v1/discover");
		expect(url.searchParams.getAll("apiKey")).toEqual(["here-key-of-the-test-suite"]);
		// A server that many people reach through this site is told whom to write to; of the visitor, nothing.
		expect(sent[0]!.headers.get("User-Agent")).toBe("BeyondMaps/1.0 (web; +https://open.example.org)");
		expect(sent[0]!.headers.get("Cookie")).toBeNull();
		expect(sent[0]!.headers.get("X-Forwarded-For")).toBeNull();
		expect(sent[0]!.headers.get("Referer")).toBeNull();
		// Where they ask from least of all: the header Cloudflare would name it in is written here, with a Worker's address.
		expect(sent[0]!.headers.get("CF-Connecting-IP")).toBe("2a06:98c0:3600::103");
		expect(JSON.stringify([sent[0]!.url, ...sent[0]!.headers])).not.toContain(from);
		// Mapbox holds a token to the site it was made for.
		await ask("/api/maps/mapbox/search/searchbox/v1/forward?q=x");
		expect(sent[1]!.headers.get("Referer")).toBe(`${ORIGIN}/`);
		expect(new URL(sent[1]!.url).searchParams.get("access_token")).toBe(TOKEN);
	});

	it("answers the app on a phone, which says nothing of where it comes from, and no page of another site", async () => {
		expect((await ask("/api/maps/valhalla/route", { method: "POST", headers: { "Content-Type": "application/json" }, body: "{}" })).status).toBe(200);
		expect((await ask("/api/maps/here/discover?q=x", { headers: { "Sec-Fetch-Site": "same-origin" } })).status).toBe(200);
		expect((await ask("/api/maps/valhalla/route", { method: "POST", headers: { Origin: ORIGIN, "Content-Type": "application/json" }, body: "{}" })).status).toBe(200);
		const before = sent.length;
		for (const [path, init] of [
			["/api/maps/here/discover?q=x", { headers: { "Sec-Fetch-Site": "cross-site" } }],
			["/api/maps/here/discover?q=x", { headers: { "Sec-Fetch-Site": "same-site" } }],
			["/api/v1/map", { headers: { "Sec-Fetch-Site": "cross-site" } }],
			["/api/v1/usage", { headers: { "Sec-Fetch-Site": "cross-site" } }],
			["/api/v1/services", { headers: { "Sec-Fetch-Site": "cross-site" } }],
			// A browser that does not say what kind of request it makes still says where a page of another site is from.
			["/api/maps/here/discover?q=x", { headers: { Origin: "https://elsewhere.test" } }],
			["/api/maps/here/discover?q=x", { headers: { Origin: "null" } }],
			["/api/v1/map", { headers: { Origin: "https://open.test.elsewhere.test" } }],
			["/api/maps/valhalla/route", { method: "POST", headers: { Origin: "https://elsewhere.test", "Content-Type": "text/plain" }, body: "{}" }],
			["/api/maps/valhalla/route", { method: "POST", headers: { "Sec-Fetch-Site": "cross-site" }, body: "{}" }],
			["/api/v1/spots", { method: "POST", headers: { Origin: "https://open.test.elsewhere.test" }, body: "{}" }],
		] as [string, RequestInit][]) {
			const response = await ask(path, init);
			expect(response.status, path).toBe(403);
			expect(await error(response), path).toBe("wrong_origin");
		}
		// Nothing was asked for them, and nothing counted.
		expect(sent.length).toBe(before);
		expect(await used("MapboxMaps")).toBe(0);
		expect(closed(await ask("/api/v1/usage"))).toBe(true);
	});

	it("lets anyone read what the site has taken, and no one change it", async () => {
		await ask("/api/maps/here/discover?q=x");
		const { products } = (await (await ask("/api/v1/usage")).json()) as { products: { product: string; source: string; used: number; cap: number | null; once: boolean }[] };
		const line = (product: string) => products.find((p) => p.product === product);
		expect(line("HereSearch")).toEqual({ product: "HereSearch", source: "HERE", used: 1, cap: 1_500, once: false });
		// The servers of volunteers are not to be worn out by a site open to all, and what is paid by the answer is taken as far as the site says.
		expect(line("Transitous")).toMatchObject({ cap: 300_000 });
		expect(line("Valhalla")).toMatchObject({ cap: 60_000 });
		expect(line("Overpass")).toMatchObject({ cap: 30_000 });
		expect(line("Grok")).toMatchObject({ cap: 3 });
		expect(line("TripadvisorContent")).toMatchObject({ cap: 0, once: true });
		for (const method of ["POST", "PUT", "DELETE"]) expect((await ask("/api/v1/usage", { method, headers: { Origin: ORIGIN } })).status, method).toBe(405);
	});
});

/** No other site may read an answer: none is named as allowed to. */
function closed(response: Response): boolean {
	return response.headers.get("Access-Control-Allow-Origin") === null && response.headers.get("Cross-Origin-Resource-Policy") === "same-origin";
}

describe("what holds a visitor to their part", () => {
	it("is half of what the site may take in a day, which is a third of its month", async () => {
		expect(capOf("HereSearch")).toBe(1_500);
		expect([dayOf("HereSearch"), partOf("HereSearch")]).toEqual([500, 250]);
		expect([dayOf("MapboxSearch"), partOf("MapboxSearch")]).toEqual([5_000, 2_500]);
		// Never more than this, however much the site may take; nor less than ten of what it has any of.
		expect(partOf("EsriTiles")).toBe(5_000);
		expect(partOf("Grok")).toBe(10);
		expect([dayOf("TripadvisorContent"), partOf("TripadvisorContent")]).toEqual([0, 0]);
		// Of what is given once and never again, a tenth: on a site that has all of it left.
		const whole = { public: true, share: 0.3, caps: {}, tripadvisorSpent: 0 };
		expect([dayOf("TripadvisorContent", whole), partOf("TripadvisorContent", whole)]).toEqual([317, 32]);
		for (let i = 0; i < 250; i++) expect((await ask(`/api/maps/here/discover?q=${i}`)).status, String(i)).toBe(200);
		const held = await ask("/api/maps/here/discover?q=more");
		expect(held.status).toBe(429);
		// Not the word of one who asks too fast: waiting a minute would change nothing. They are told when the day turns.
		expect(await error(held)).toBe("over_day");
		const day = 24 * 3_600_000;
		expect(Math.abs(Number(held.headers.get("Retry-After")) - (day - (Date.now() % day)) / 1000)).toBeLessThan(3);
		expect(sent).toHaveLength(250);
		// Their part of one service is not their part of another, and it is theirs alone.
		expect((await ask("/api/maps/here/autosuggest?q=x")).status).toBe(200);
		expect((await ask("/api/maps/here/discover?q=x", {}, "203.0.113.7")).status).toBe(200);
		expect(await used("HereSearch")).toBe(251);
		expect(await taken("HereSearch")).toBe(251);
	});

	it("is the site's day for all who come: a bad day is not the end of the month", async () => {
		for (let visitor = 1; visitor <= 2; visitor++) {
			for (let i = 0; i < 250; i++) expect((await ask(`/api/maps/here/discover?q=${i}`, {}, `203.0.113.${visitor}`)).status, `${visitor}/${i}`).toBe(200);
		}
		// Five hundred of the month's fifteen hundred: whoever comes next is told the site has had its day.
		const over = await ask("/api/maps/here/discover?q=x", {}, "203.0.113.11");
		expect(over.status).toBe(429);
		expect(await error(over)).toBe("over_day");
		expect(Number(over.headers.get("Retry-After"))).toBeGreaterThan(0);
		expect(sent).toHaveLength(500);
		expect(await used("HereSearch")).toBe(500);
		// The day after, it answers again.
		vi.useFakeTimers({ toFake: ["Date"], now: Date.now() + 24 * 3_600_000 });
		try {
			expect((await ask("/api/maps/here/discover?q=x", {}, "203.0.113.11")).status).toBe(200);
		} finally {
			vi.useRealTimers();
		}
	});

	it("draws the map for a visitor as often as a person opens it in a day", async () => {
		expect([dayOf("MapboxMaps"), partOf("MapboxMaps")]).toEqual([5_000, 1_000]);
		for (let i = 0; i < 1_000; i++) expect((await ask("/api/v1/map")).status, String(i)).toBe(200);
		const held = await ask("/api/v1/map");
		expect(held.status).toBe(429);
		expect(await error(held)).toBe("over_day");
		// The app on a phone draws its own map, and is not counted for it.
		expect((await ask("/api/v1/services")).status).toBe(200);
	});

	it("counts a whole network of the newer addresses as one visitor", async () => {
		for (let i = 0; i < 250; i++) await ask(`/api/maps/here/discover?q=${i}`, {}, `2001:db8:1:2::${(i + 1).toString(16)}`);
		expect((await ask("/api/maps/here/discover?q=x", {}, "2001:db8:1:2:ffff::1")).status).toBe(429);
		expect((await ask("/api/maps/here/discover?q=x", {}, "2001:db8:1:3::1")).status).toBe(200);
	});

	it("gives the site back what could not be asked, and holds the visitor to having asked", async () => {
		answer = () => {
			throw new TypeError("no network");
		};
		for (let i = 0; i < 5; i++) expect((await ask("/api/maps/here/discover?q=x")).status).toBe(504);
		// The site was billed nothing. The visitor asked five times: one who asks for what never comes would otherwise never be done.
		await vi.waitFor(async () => expect(await used("HereSearch")).toBe(0));
		expect(await taken("HereSearch")).toBe(5);
		// What was not answered in time was asked all the same, and may have been worked on: it stays counted, for both.
		answer = () => {
			throw new DOMException("The operation timed out.", "TimeoutError");
		};
		expect(await error(await ask("/api/maps/here/discover?q=x"))).toBe("timeout");
		// And so does what a service refused.
		answer = () => new Response("down", { status: 503 });
		expect((await ask("/api/maps/here/discover?q=x")).status).toBe(502);
		expect([await used("HereSearch"), await taken("HereSearch")]).toEqual([2, 7]);
	});

	it("gives them back all but one of what was asked for and did not come", async () => {
		// Twenty candidates asked of Esri at once count for twenty.
		answer = () => {
			throw new TypeError("no network");
		};
		expect((await ask("/api/maps/esri/findAddressCandidates?f=json&SingleLine=x&maxLocations=20")).status).toBe(504);
		await vi.waitFor(async () => expect(await used("EsriGeocoding")).toBe(0));
		expect(await taken("EsriGeocoding")).toBe(1);
	});

	it("does not say why a service refused, which may name the account behind the key", async () => {
		answer = () => new Response('{"error":"The team 4f1c has no credits left: https://console.example.test/team/4f1c"}', { status: 429 });
		const response = await ask("/api/maps/here/discover?q=x");
		expect(response.status).toBe(502);
		expect(await response.json()).toEqual({ error: "refused", status: 429 });
	});

	it("takes no parameter the apps do not send, and counts none of what it refuses", async () => {
		for (const path of [
			"esri/findAddressCandidates?f=json&SingleLine=cafe&maxLocations=1&maxLocations=50&forStorage=true",
			"esri/solve?f=json&stops=2.1,48.8;2.2,48.9&findBestSequence=true",
			"here/routes?transportMode=taxi&origin=0,0&destination=1,1",
			"mapbox/search/geocode/v6/forward?q=x&permanent=true",
			"yelp/businesses/search?term=x&limit=5&limit=50",
		]) {
			const response = await ask(`/api/maps/${path}`);
			expect(response.status, path).toBe(400);
			expect(await error(response), path).toBe("unknown_parameter");
		}
		expect(sent).toHaveLength(0);
		expect(await taken("EsriGeocoding")).toBe(0);
		// Nor is the pace of a person spent on it.
		expect(paced.asks).toEqual([]);
		// What it counts is what it asks for.
		expect((await ask("/api/maps/esri/findAddressCandidates?f=json&SingleLine=cafe&maxLocations=500")).status).toBe(200);
		expect(new URL(sent[0]!.url).searchParams.getAll("maxLocations")).toEqual(["20"]);
		expect([await used("EsriGeocoding"), await taken("EsriGeocoding")]).toEqual([20, 20]);
	});

	it("is their part of the day too, of a service that stops a key for the day", async () => {
		// Yelp answers five hundred times a day, whoever asks: the site takes its share of that day, and a visitor half of it.
		expect([dayOf("YelpReviews"), partOf("YelpReviews")]).toEqual([150, 75]);
		// And so does AccuWeather, whatever its month would allow.
		expect([dayOf("AccuWeather"), partOf("AccuWeather")]).toEqual([150, 75]);
		answer = () => Response.json({ businesses: [] });
		for (let i = 0; i < 75; i++) expect((await ask("/api/maps/yelp/businesses/search?term=x")).status, String(i)).toBe(200);
		expect(await error(await ask("/api/maps/yelp/businesses/search?term=x"))).toBe("over_day");
		for (let i = 0; i < 75; i++) expect((await ask("/api/maps/yelp/businesses/search?term=x", {}, "203.0.113.2")).status, String(i)).toBe(200);
		// A hundred and fifty in the day: the rest of it is left to whoever else shares the key.
		const over = await ask("/api/maps/yelp/businesses/search?term=x", {}, "203.0.113.11");
		expect(over.status).toBe(429);
		expect(await error(over)).toBe("over_day");
		expect(sent).toHaveLength(150);
	});

	it("keeps nothing that says who they are, and nothing of the day before", async () => {
		await ask("/api/maps/here/discover?q=x");
		const rows = await runInDurableObject(counter(), (_, state) => state.storage.sql.exec<{ day: string; who: string }>("SELECT day, who FROM visits WHERE who <> 'all'").toArray());
		expect(rows).toHaveLength(1);
		expect(rows[0]!.day).toBe(new Date().toISOString().slice(0, 10));
		expect(rows[0]!.who).toMatch(/^[A-Za-z0-9_-]{22}$/);
		expect(JSON.stringify(rows)).not.toContain("198.51");
		// The day turns: what was counted goes, with the secret that named its visitors.
		vi.useFakeTimers({ toFake: ["Date"], now: Date.now() + 24 * 3_600_000 });
		try {
			await ask("/api/maps/here/discover?q=y");
			const next = await runInDurableObject(counter(), (_, state) => ({ visits: state.storage.sql.exec<{ day: string; who: string }>("SELECT day, who FROM visits WHERE who <> 'all'").toArray(), all: state.storage.sql.exec<{ day: string }>("SELECT DISTINCT day FROM visits").toArray(), days: state.storage.sql.exec("SELECT name FROM kept WHERE name LIKE 'day/%'").toArray() }));
			expect(next.visits).toHaveLength(1);
			expect(next.visits[0]!.day).not.toBe(rows[0]!.day);
			expect(next.visits[0]!.who).not.toBe(rows[0]!.who);
			// What all of them took together goes with the day as well.
			expect(next.all).toEqual([{ day: next.visits[0]!.day }]);
			expect(next.days).toHaveLength(1);
		} finally {
			vi.useRealTimers();
		}
	});

	it("forgets them the day after, whether or not anyone comes", async () => {
		await ask("/api/maps/here/discover?q=x");
		const midnight = new Date(`${new Date().toISOString().slice(0, 10)}T00:00:00Z`).getTime() + 24 * 3_600_000;
		expect(await runInDurableObject(counter(), (_, state) => state.storage.getAlarm())).toBe(midnight + 60_000);
		vi.useFakeTimers({ toFake: ["Date"], now: midnight + 60_000 });
		try {
			expect(await runDurableObjectAlarm(counter())).toBe(true);
			const left = await runInDurableObject(counter(), (_, state) => ({ visits: state.storage.sql.exec("SELECT day FROM visits").toArray(), days: state.storage.sql.exec("SELECT name FROM kept WHERE name LIKE 'day/%'").toArray() }));
			expect(left).toEqual({ visits: [], days: [] });
			// What the site took of the month is not a visitor's, and stays.
			expect(await used("HereSearch")).toBe(1);
		} finally {
			vi.useRealTimers();
		}
	});

	it("is the pace of a person, counted before anything is asked", async () => {
		hasty = true;
		for (const path of ["/api/maps/here/discover?q=x", "/api/v1/map", "/api/v1/usage", `/api/v1/spots/${"a".repeat(22)}/map`, "/api/maps/mapbox/v4/mapbox.mapbox-streets-v8-lite/12/2044/1432.vector.pbf", `/api/photo/${"A".repeat(22)}/aHR0cHM6Ly9hLnRlc3QvYS5qcGc`]) {
			const response = await ask(path);
			expect(response.status, path).toBe(429);
			expect(await error(response), path).toBe("too_many_requests");
			expect(response.headers.get("Retry-After"), path).toBe("60");
		}
		expect(sent).toHaveLength(0);
		expect(await used("MapboxMaps")).toBe(0);
		expect(paced).toEqual({ asks: [from, from, from, from], bulk: [from, from] });
		// What no rule knows is not counted against anyone.
		expect((await ask("/api/maps/here/nothing")).status).toBe(404);
		expect(paced.asks).toHaveLength(4);
	});
});

describe("what a public site may take", () => {
	it("stops at the number it gave itself, and takes nothing of what it gave itself no part of", async () => {
		const stream = 'data: {"type":"response.completed","response":{"usage":{"input_tokens":3,"output_tokens":1}}}\n\n';
		answer = () => new Response(stream, { headers: { "Content-Type": "text/event-stream" } });
		const talk = (address = from) => ask("/api/maps/grok/v1/responses", { method: "POST", headers: { Origin: ORIGIN, "Content-Type": "application/json" }, body: JSON.stringify({ input: [{ role: "user", content: "Bonjour" }], tools: [] }) }, address);
		for (let i = 0; i < 3; i++) expect((await talk()).status).toBe(200);
		const over = await talk("203.0.113.9");
		expect(over.status).toBe(429);
		expect(await error(over)).toBe("over_allowance");
		expect(sent).toHaveLength(3);
		const shut = await ask("/api/maps/tripadvisor/nearby?size=1");
		expect(shut.status).toBe(429);
		expect(await error(shut)).toBe("over_allowance");
		expect(sent).toHaveLength(3);
	});

	it("passes to Topo what the app sends, and nothing xAI would do and bill on its own", async () => {
		answer = () => new Response("data: {}\n\n", { headers: { "Content-Type": "text/event-stream" } });
		const own = { type: "function", name: "find_places", description: "…", parameters: { type: "object", properties: {} } };
		const said = [{ role: "system", content: "Tu es Topo." }, { role: "user", content: "Bonjour" }, { type: "function_call", call_id: "c1", name: "find_places", arguments: "{}" }, { type: "function_call_output", call_id: "c1", output: "[]" }, { role: "assistant", content: "Voilà." }];
		// What xAI would fetch and bill by itself, or what is no part of a conversation in words.
		const more = [{ role: "user", content: [{ type: "input_image", image_url: "https://elsewhere.test/large.png", detail: "high" }] }, { type: "input_file", file_url: "https://elsewhere.test/book.pdf" }, { role: "tool", content: "x" }, { type: "function_call", call_id: "c2", name: "find_places", arguments: { q: 1 } }, { type: "web_search_call", id: "w1" }, "Bonjour", null];
		expect((await ask("/api/maps/grok/v1/responses", { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify({ input: [...said, ...more], tools: [{ ...own, strict: true, defer_loading: true }, { type: "function", name: 7, description: "…", parameters: {} }] }) })).status).toBe(200);
		expect(await sent[0]!.json()).toMatchObject({ input: said, tools: [own] });
		sent = [];
		const asked = { model: "grok-9", store: true, stream: false, max_output_tokens: 100_000, temperature: 2, previous_response_id: "r_1", input: [{ role: "user", content: "Bonjour" }], tools: [own, { type: "web_search" }, { type: "code_interpreter" }, "odd"], parallel_tool_calls: true };
		expect((await ask("/api/maps/grok/v1/responses", { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify(asked) })).status).toBe(200);
		expect(await sent[0]!.json()).toEqual({ input: asked.input, tools: [own], parallel_tool_calls: true, model: "grok-4.20-0309-non-reasoning", store: false, stream: true, max_output_tokens: 1_000 });
		expect(sent[0]!.headers.get("Authorization")).toBe("Bearer grok-key-of-the-test-suite");
		// A question and what led to it, not a library.
		const long = await ask("/api/maps/grok/v1/responses", { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify({ input: [{ role: "user", content: "x".repeat(170 * 1024) }] }) });
		expect(long.status).toBe(413);
		expect(sent).toHaveLength(1);
	});
});

describe("the photos of places, on a public site", () => {
	const photos = async (): Promise<string[]> => {
		answer = () => Response.json({ name: "Halle des Perséides", photos: [{ url: "https://a-restaurant.test/table.jpg" }] });
		const record = (await (await ask("/api/maps/mapbox/places/v1/details/retrieve/abc")).json()) as { photos: { url: string }[] };
		return record.photos.map((p) => p.url);
	};

	it("are sealed with a secret of the site, which has no password to make one from", async () => {
		const [first] = await photos();
		expect(first).toMatch(/^\/api\/photo\/[A-Za-z0-9_-]{22}\/[A-Za-z0-9_-]+$/);
		// The same address is sealed the same way each time: the secret is kept.
		expect((await photos())[0]).toBe(first);
		expect(await runInDurableObject(counter(), (_, state) => state.storage.sql.exec<{ value: string }>("SELECT value FROM kept WHERE name = 'secret'").one().value)).toMatch(/^[A-Za-z0-9_-]{43}$/);
		answer = () => new Response(new Uint8Array([1, 2, 3]), { headers: { "Content-Type": "image/jpeg", "Set-Cookie": "seen=1" } });
		const picture = await ask(first!);
		expect(picture.status).toBe(200);
		expect(picture.headers.get("Set-Cookie")).toBeNull();
		expect(new URL(sent.at(-1)!.url).hostname).toBe("a-restaurant.test");
		expect(sent.at(-1)!.headers.get("User-Agent")).toBe("BeyondMaps/1.0 (web; +https://open.example.org)");
		// Only what a service named is fetched: no visitor has this server ask an address of their own choosing.
		const asked = sent.length;
		const [, , , seal] = first!.split("/");
		const elsewhere = btoa("https://elsewhere.test/x.jpg").replaceAll("+", "-").replaceAll("/", "_").replace(/=+$/, "");
		for (const path of [`/api/photo/${seal}/${elsewhere}`, `/api/photo/${"A".repeat(22)}/${elsewhere}`, `${first}x`]) expect((await ask(path)).status, path).toBe(404);
		expect((await ask(first!, { headers: { "Sec-Fetch-Site": "cross-site" } })).status).toBe(403);
		expect(sent.length).toBe(asked);
	});
});
