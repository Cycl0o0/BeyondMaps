// What someone would try who has no password, or who has a page the owner could be led to, or a site the server asks.
import { createExecutionContext, runInDurableObject } from "cloudflare:test";
import { env, exports } from "cloudflare:workers";
import { afterEach, beforeEach, describe, expect, it, vi } from "vite-plus/test";
import worker from "../../src/index.ts";
import { addressOf, forget } from "../../src/session.ts";
import vectors from "../vectors.json";
import { ADMIN_KEY, addMember, call, createShare, ORIGIN } from "./helpers.ts";

const { proof } = vectors.account;
const own = { Origin: ORIGIN };
/** The keys of the suite (vitest.config.ts) that no answer may name. */
const KEYS = ["here-key-of-the-test-suite", "esri-key-of-the-test-suite", "yelp-key-of-the-test-suite", "tripadvisor-key-of-the-test-suite"];

const files: Record<string, string> = { "/login": "the password", "/app": "the app", "/live": "a live position", "/join": "an invitation", "/app/main-abc.js": "code", "/open/base-abc.css": "style", "/open/maplibre-gl-worker-a_B-1.mjs": "tiles", "/open/mapbox-gl-worker-a_B-1.js": "tiles", "/robots.txt": "Disallow: /" };
const assets = { fetch: async (request: Request) => (files[new URL(request.url).pathname] ? new Response(files[new URL(request.url).pathname]) : new Response(null, { status: 404 })) };

/** Asks this Worker as a browser or a program would, at any address, with a word from the sites it asks itself. */
const ask = (url: string, init: RequestInit = {}, more: Record<string, unknown> = {}) =>
	worker.fetch(new Request(url.startsWith("/") ? ORIGIN + url : url, { redirect: "manual", ...init }) as never, { ...env, ASSETS: assets, ...more } as never, createExecutionContext());

let sent: Request[];
let answer: (request: Request) => Response;

/** The pictures of the signs of Esri's map: what a style names, which is anyone's and asked without a key. */
const SIGNS = `/api/maps/esri/cdn/sharing/rest/content/items/${"a1".repeat(16)}/resources/sprites/sprite.png`;

beforeEach(async () => {
	forget();
	sent = [];
	answer = () => Response.json({});
	vi.stubGlobal("fetch", async (input: RequestInfo | URL, init?: RequestInit) => {
		const request = new Request(input as never, init as never) as unknown as Request;
		sent.push(request);
		return answer(request);
	});
	await runInDurableObject(exports.Account.getByName("owner"), (_, state) => {
		state.storage.sql.exec("DELETE FROM attempts; DELETE FROM failures; DELETE FROM sessions; DELETE FROM homes;");
	});
});

afterEach(() => vi.unstubAllGlobals());

async function session(): Promise<Record<string, string>> {
	const opened = await call("POST", "/api/v1/session", { json: { proof }, headers: own });
	return { Cookie: opened.headers.get("Set-Cookie")!.split(";")[0]!, ...own };
}

describe("without a session", () => {
	const forged = () => `__Host-beyondmaps=${"A".repeat(43)}`;
	const PRIVATE: [method: string, path: string][] = [
		["GET", "/api/maps/here/discover?q=x"], ["POST", "/api/maps/valhalla/route"], ["GET", `/api/photo/${"A".repeat(22)}/aHR0cHM6Ly9lLnRlc3Q`], ["GET", "/api/v1/map"], ["GET", "/api/v1/usage"],
		["GET", "/api/v1/sessions"], ["DELETE", "/api/v1/sessions/abc"], ["GET", "/api/v1/devices"], ["DELETE", "/api/v1/devices/abc"],
		["GET", "/api/v1/vault"], ["GET", "/api/v1/vault/places"], ["PUT", "/api/v1/vault/places"], ["GET", "/api/v1/me"], ["GET", "/api/v1/admin/members"], ["POST", "/api/v1/admin/members"], ["DELETE", "/api/v1/admin/members/abc"],
	];

	it("nothing private answers, and no service is asked", async () => {
		const guest = (await addMember("guest")).key;
		for (const headers of [{}, { Cookie: forged(), ...own }, { Cookie: "__Host-beyondmaps=", ...own }, { Authorization: `Bearer ${"A".repeat(43)}` }] as Record<string, string>[]) {
			for (const [method, path] of PRIVATE) {
				const response = await ask(path, { method, headers, ...(method === "POST" || method === "PUT" ? { body: "{}" } : {}) });
				expect([401, 403], `${method} ${path} ${JSON.stringify(headers)}`).toContain(response.status);
				expect(response.headers.get("Cache-Control")).toBe("no-store");
			}
		}
		// Someone invited to share has a key, which opens nothing but that.
		for (const [method, path] of PRIVATE.filter(([, path]) => path !== "/api/v1/me")) {
			expect((await ask(path, { method, headers: { Authorization: `Bearer ${guest}` }, ...(method === "POST" || method === "PUT" ? { body: "{}" } : {}) })).status, `${method} ${path}`).toBe(401);
		}
		expect(sent).toEqual([]);
		// Signing out with a cookie that is worth nothing only takes it away.
		const out = await ask("/api/v1/session", { method: "DELETE", headers: { Cookie: forged(), ...own } });
		expect(out.status).toBe(204);
		expect(out.headers.get("Set-Cookie")).toContain("Max-Age=0");
	});

	it("no way of writing a path leads to the app's files", async () => {
		for (const path of ["/app/main-abc.js", "//app/main-abc.js", "/open/../app/main-abc.js", "/open/%2e%2e/app/main-abc.js", "/open/..%2fapp%2fmain-abc.js", "/open/%2fapp%2fmain-abc.js", "/open//app/main-abc.js", "/%61pp/main-abc.js", "/app", "/app.html", "/login", "/live.html", "/.dev.vars"]) {
			const response = await ask(path);
			expect(response.status, path).toBe(404);
			expect(await response.text(), path).toBe("Not found\n");
		}
	});

	it("a linked phone reaches the vault and the devices, and neither the services nor the sessions", async () => {
		const { key } = await (await call("POST", "/api/v1/devices", { json: { proof, name: "Phone" } })).json<{ key: string }>();
		const as = { headers: { Authorization: `Bearer ${key}` } };
		expect((await ask("/api/v1/vault", as)).status).toBe(200);
		for (const path of ["/api/maps/here/discover?q=x", "/api/v1/map", "/api/v1/usage", "/api/v1/sessions", "/api/v1/admin/members"]) expect((await ask(path, as)).status, path).toBe(401);
	});

	it("no other site is told that it may ask", async () => {
		for (const method of ["PATCH", "OPTIONS"]) {
			const response = await ask("/api/v1/account", { method });
			expect(response.status, method).toBe(405);
			expect(response.headers.get("Access-Control-Allow-Origin")).toBeNull();
		}
	});
});

describe("guessing the password", () => {
	const attempt = (address: string, given = "A".repeat(43)) => ask("/api/v1/session", { method: "POST", headers: { ...own, "CF-Connecting-IP": address }, body: JSON.stringify({ proof: given }) });

	it("counts a whole IPv6 network as one, however its addresses are written", async () => {
		const from = (address: string) => addressOf(new Request(ORIGIN, { headers: { "CF-Connecting-IP": address } }));
		expect(from("2001:db8::1")).toBe("2001:db8:0:0");
		for (const same of ["2001:db8::ffff:1", "2001:DB8:0:0:1:2:3:4", "2001:0db8:0000:0000:9::"]) expect(from(same), same).toBe("2001:db8:0:0");
		expect(from("2001:db8:0:1::1")).toBe("2001:db8:0:1");
		expect(from("2001:db8:1:2:3:4:5:6")).toBe("2001:db8:1:2");
		expect(from("::1")).toBe("0:0:0:0");
		expect(from("203.0.113.9")).toBe("203.0.113.9");
		for (let i = 0; i < 5; i++) expect((await attempt(`2001:db8::${i}`)).status, `try ${i + 1}`).toBe(401);
		expect((await attempt("2001:db8::5:5")).status).toBe(429);
	});

	it("does not keep the owner out of their own home by making a crowd", async () => {
		expect((await attempt("198.51.100.7", proof)).status).toBe(200);
		const crowd = (at: number) => runInDurableObject(exports.Account.getByName("owner"), (_, state) => {
			for (let i = 0; i < 60; i++) state.storage.sql.exec("INSERT INTO failures (at) VALUES (?)", at);
		});
		await crowd(Date.now());
		expect((await attempt("203.0.113.50", proof)).status).toBe(429);
		expect((await attempt("198.51.100.7", proof)).status).toBe(200);
		// There too, wrong ones are counted.
		for (let i = 0; i < 5; i++) expect((await attempt("198.51.100.7")).status).toBe(401);
		expect((await attempt("198.51.100.7", proof)).status).toBe(429);
	});
});

describe("a page the owner is led to", () => {
	it("cannot have anything asked in their name, read or written", async () => {
		const { Cookie } = await session();
		for (const site of ["cross-site", "same-site"]) {
			// By a link that is followed, the cookie comes along.
			for (const path of ["/api/maps/here/discover?q=x", "/api/v1/vault", "/api/v1/map", "/api/v1/services"]) {
				expect((await ask(path, { headers: { Cookie, "Sec-Fetch-Site": site, "Sec-Fetch-Mode": "navigate" } })).status, `${site} ${path}`).toBe(401);
			}
			for (const [method, path] of [["PUT", "/api/v1/vault/places"], ["DELETE", "/api/v1/session"], ["DELETE", "/api/v1/sessions/abc"], ["POST", "/api/maps/valhalla/route"]] as const) {
				expect((await ask(path, { method, headers: { Cookie, "Sec-Fetch-Site": site, Origin: "https://elsewhere.example.test", "Content-Type": "text/plain" }, ...(method === "DELETE" ? {} : { body: "{}" }) })).status, `${site} ${method} ${path}`).toBe(401);
			}
		}
		// A browser that does not say what kind of request it makes still says where a page of another site is from.
		for (const origin of ["https://elsewhere.example.test", "null", `${ORIGIN}.elsewhere.example.test`]) {
			for (const path of ["/api/maps/here/discover?q=x", "/api/v1/map", "/api/v1/vault"]) expect((await ask(path, { headers: { Cookie, Origin: origin } })).status, `${origin} ${path}`).toBe(401);
		}
		expect(sent).toEqual([]);
		// Still signed in; and from the app itself, or typed in the bar, it answers.
		for (const site of ["same-origin", "none"]) expect((await ask("/api/v1/vault", { headers: { Cookie, "Sec-Fetch-Site": site } })).status, site).toBe(200);
	});
});

describe("what every answer says", () => {
	it("no page runs, frames or sends anything but its own", async () => {
		const headers = await session();
		// The pages with Mapbox's map name the site to it, and no more of the address than that; no other page says where it is.
		const NAMED = "strict-origin";
		const SILENT = "no-referrer";
		for (const [path, init, referrer] of [["/", {}, SILENT], ["/", { headers }, NAMED], ["/live", {}, NAMED], ["/robin", {}, NAMED], ["/join", {}, SILENT], ["/icon.svg", {}, SILENT], ["/open/base-abc.css", {}, SILENT], ["/nothing", {}, SILENT]] as [string, RequestInit, string][]) {
			const response = await ask(path, init);
			const policy = response.headers.get("Content-Security-Policy")!;
			const part = (name: string) => policy.split("; ").find((p) => p.startsWith(`${name} `))?.split(" ").slice(1) ?? [];
			expect(part("default-src"), path).toEqual(["'none'"]);
			expect(part("script-src").filter((s) => !["'self'", "'wasm-unsafe-eval'"].includes(s)), path).toEqual([]);
			for (const directive of ["base-uri", "form-action", "frame-ancestors", "object-src"]) expect(part(directive), `${path} ${directive}`).toEqual(["'none'"]);
			expect(policy, path).not.toMatch(/unsafe-inline|unsafe-eval(?!')|\*(?!\.tiles\.mapbox\.com)/);
			expect(response.headers.get("X-Frame-Options"), path).toBe("DENY");
			expect(response.headers.get("X-Content-Type-Options"), path).toBe("nosniff");
			expect(response.headers.get("Referrer-Policy"), path).toBe(referrer);
			expect(response.headers.get("Strict-Transport-Security"), path).toMatch(/^max-age=\d{8,}$/);
		}
	});

	it("the page of a live position speaks to its server and to those who make its map, and to no one else", async () => {
		const part = (policy: string, name: string) => policy.split("; ").find((p) => p.startsWith(`${name} `))?.split(" ").slice(1) ?? [];
		const mapbox = ["https://api.mapbox.com", "https://*.tiles.mapbox.com", "https://events.mapbox.com"];
		for (const path of ["/live", "/robin"]) {
			const { headers } = await ask(path);
			const policy = headers.get("Content-Security-Policy")!;
			expect(part(policy, "connect-src").toSorted(), path).toEqual(["'self'", "wss://maps.test", "https://tiles.openfreemap.org", "data:", "blob:", ...mapbox].toSorted());
			expect(part(policy, "img-src"), path).toEqual(["'self'", "data:", "blob:", "https://api.mapbox.com"]);
			expect(part(policy, "script-src"), path).toEqual(["'self'", "'wasm-unsafe-eval'"]);
			expect(headers.get("Permissions-Policy"), path).toContain("geolocation=(), microphone=()");
		}
		expect((await ask("/open/maplibre-gl-worker-a_B-1.mjs")).headers.get("Content-Security-Policy")).toBe("default-src 'none'; script-src 'self'; connect-src https://tiles.openfreemap.org");
		// The app uses this one too, for maps that go by the server.
		const tiles = await ask("/open/mapbox-gl-worker-a_B-1.js");
		const reader = tiles.headers.get("Content-Security-Policy")!;
		// It asks Mapbox in the name of the site, as its page does; that of OpenStreetMap's tiles says nothing of it.
		expect(tiles.headers.get("Referrer-Policy")).toBe("strict-origin");
		expect((await ask("/open/maplibre-gl-worker-a_B-1.mjs")).headers.get("Referrer-Policy")).toBe("no-referrer");
		expect(part(reader, "default-src")).toEqual(["'none'"]);
		expect(part(reader, "connect-src").toSorted()).toEqual(["'self'", "data:", "blob:", ...mapbox].toSorted());
		expect((await ask("/", { headers: await session() })).headers.get("Permissions-Policy")).toContain("geolocation=(self), microphone=(self)");
	});

	it("the token of the map goes to who follows a share, while it runs, and to no one else", async () => {
		const at = (id: string) => `/api/v1/shares/${id}/map`;
		expect((await ask(at("A".repeat(22)))).status).toBe(404);
		expect((await ask(at("short"))).status).toBe(400);
		const share = await createShare((await addMember("guest")).key);
		const given = await ask(at(share.id));
		expect(await given.json()).toEqual({ token: "pk.mapbox-token-of-the-test-suite" });
		expect(given.headers.get("Cache-Control")).toBe("no-store");
		expect(given.headers.get("Access-Control-Allow-Origin")).toBeNull();
		expect((await ask(at(share.id), { method: "POST", body: "{}" })).status).toBe(405);
		// Whatever is put there by mistake, only a public one leaves.
		for (const MAPBOX_TOKEN of ["sk.secret-token", "", undefined]) {
			const none = await ask(at(share.id), {}, { MAPBOX_TOKEN });
			expect(none.status).toBe(503);
			expect(await none.text()).not.toContain("sk.");
		}
		await call("DELETE", `/api/v1/shares/${share.id}`, { bearer: share.writeToken });
		expect((await ask(at(share.id))).status).toBe(404);
	});

	it("what is private is kept by no one on the way", async () => {
		const headers = await session();
		answer = () => new Response(new Uint8Array([1]), { headers: { "Content-Type": "application/x-protobuf", "Cache-Control": "public, max-age=999999" } });
		for (const path of ["/", "/app/main-abc.js", "/api/v1/vault", "/api/v1/map", "/api/v1/devices", "/api/maps/here/discover?q=x", "/api/maps/here/omv/14/8165/5904"]) {
			const response = await ask(path, { headers });
			expect(response.status, path).toBe(200);
			expect(response.headers.get("Cache-Control"), path).toMatch(/^(?:no-store|private, )/);
		}
	});

	it("nothing is answered in the clear", async () => {
		const page = await ask("http://maps.test/live?x=1");
		expect(page.status).toBe(301);
		expect(page.headers.get("Location")).toBe("https://maps.test/live?x=1");
		expect((await ask("http://maps.test/api/v1/session", { method: "POST", headers: { Origin: "http://maps.test" }, body: JSON.stringify({ proof }) })).status).toBe(403);
		expect((await ask("http://maps.test/api/v1/account")).status).toBe(403);
		// But on the machine it is tried out on.
		expect((await ask("http://localhost:5173/api/v1/account")).status).toBe(200);
	});
});

describe("the way to the services", () => {
	it("leads nowhere but where the app goes", async () => {
		const headers = await session();
		for (const path of ["constructor/x", "__proto__/x", "esri/static/%252e%252e/x", "esri/static/a%2f..%2fb", "esri/www%2ehost/x", "tomtom/maps/orbis/assets/%2500", "mapbox/search/searchbox/v1/retrieve/a%2Fb", "here/discover/../../x", "yelp/businesses/..", "transitous/v1/map/stops/x", "esri/evil.test/x"]) {
			expect((await ask(`/api/maps/${path}`, { headers })).status, path).toBe(404);
		}
		expect(sent).toEqual([]);
		// Nor does a service send it elsewhere.
		answer = () => new Response(null, { status: 302, headers: { Location: "https://elsewhere.test/" } });
		expect((await ask("/api/maps/here/discover?q=x", { headers })).status).toBe(502);
		expect(sent.length).toBe(1);
		expect(sent[0]!.redirect).toBe("manual");
	});

	it("never gives a page or a script of another site as one of this one", async () => {
		const headers = await session();
		for (const type of ["text/html", "text/html; charset=utf-8", "application/javascript", "image/svg+xml", "application/xhtml+xml", "text/xml", "application/pdf", "image/png, text/html", "image/png+xml", ""]) {
			answer = () => new Response("<script>alert(1)</script>", { headers: { "Content-Type": type, "Set-Cookie": "a=b", "Access-Control-Allow-Origin": "*", Refresh: "0;url=https://elsewhere.test" } });
			const response = await ask(SIGNS, { headers });
			expect(response.status, type).toBe(200);
			expect(response.headers.get("Content-Type"), type).toMatch(/^(?:application\/octet-stream|image\/png)$/);
			expect(response.headers.get("Content-Security-Policy"), type).toBe("default-src 'none'; frame-ancestors 'none'; sandbox");
			expect(response.headers.get("X-Content-Type-Options")).toBe("nosniff");
			for (const name of ["Set-Cookie", "Access-Control-Allow-Origin", "Refresh"]) expect(response.headers.get(name), name).toBeNull();
		}
		for (const [type, named] of [["application/json;charset=UTF-8", "application/json; charset=utf-8"], ["application/geo+json", "application/json; charset=utf-8"], ["image/jpeg", "image/jpeg"]] as const) {
			answer = () => new Response("{}", { headers: { "Content-Type": type } });
			expect((await ask(SIGNS, { headers })).headers.get("Content-Type"), type).toBe(named);
		}
		// What is anyone's is asked without the key.
		expect(JSON.stringify(sent.map((request) => [request.url, ...request.headers]))).not.toContain("esri-key-of-the-test-suite");
	});

	it("knows no other spelling of a path, and nothing a map is not drawn with", async () => {
		const headers = await session();
		for (const path of [
			// Files anyone may have put there, a token made from the key, and whatever else a host of Esri's answers.
			"esri/www/sharing/rest/content/items/abc/data",
			`esri/cdn/sharing/rest/content/items/${"a1".repeat(16)}/data`,
			"esri/static/fonts/x.pbf",
			"esri/basemapstyles-api/arcgis/rest/services/styles/v2/sessions/start",
			"esri/basemapstyles-api/arcgis/rest/services/styles/v2/styles/arcgis/navigation",
			"esri/basemaps-api/arcgis/rest/services/World_Basemap_v2/VectorTileServer/resources/info/root.json",
			"esri/basemaps-api/arcgis/rest/services/World_Hillshade/MapServer/tile/1/2/3",
			"esri/style/streets",
			// A letter written in code, to be taken for another path here and for the same one there.
			"esri/basemaps-api/arcgis/rest/services/World%5FBasemap_v2/VectorTileServer/tile/12/1432/2044.pbf",
			"esri/style/navigation%2Dnight",
			"here/%64iscover",
			"here/discover%",
			"here/discover%zz",
			"tomtom/maps/orbis/assets/styles/0.%2A/style.json",
		]) {
			expect((await ask(`/api/maps/${path}`, { headers })).status, path).toBe(404);
		}
		expect(sent).toEqual([]);
	});

	it("never names a key, in whatever it is written", async () => {
		const headers = await session();
		const key = "esri-key-of-the-test-suite";
		for (const type of ["application/json", "application/vnd.mapbox.style+json", "text/plain", "text/css", "application/xml", "application/javascript", "application/octet-stream", "application/x-protobuf", ""]) {
			answer = () => new Response(`é ${key} https://tiles.test/{z}?token=${key}`, { headers: { "Content-Type": type, "X-Echo": key, ETag: `"${key}"`, Link: `<https://x.test/?token=${key}>` } });
			const response = await ask("/api/maps/esri/style/navigation", { headers });
			expect(response.status, type).toBe(200);
			expect(await response.text(), type).toBe("é  https://tiles.test/{z}?token=");
			expect(JSON.stringify([...response.headers]), type).not.toContain(key);
		}
		// In the midst of bytes it cannot be taken out: the whole is refused.
		answer = () => new Response(new Uint8Array([0xff, 0xfe, ...new TextEncoder().encode(key), 0x00]), { headers: { "Content-Type": "application/x-protobuf" } });
		const refused = await ask("/api/maps/esri/basemaps-api/arcgis/rest/services/World_Basemap_v2/VectorTileServer/tile/1/2/3.pbf", { headers });
		expect(refused.status).toBe(502);
		expect(await refused.text()).not.toContain(key);
		// Nor when it is refused, or is not there.
		answer = () => new Response(`<b>bad token ${key}</b>`, { status: 403, headers: { "X-Echo": key } });
		const error = await ask("/api/maps/esri/style/navigation", { headers });
		expect(JSON.stringify([await error.text(), ...error.headers])).not.toContain(key);
		answer = () => {
			throw new TypeError(`could not fetch https://x.test/?token=${key}`);
		};
		expect(await (await ask("/api/maps/esri/style/navigation", { headers })).text()).not.toContain(key);
	});

	it("reads no more of a request than it has to", async () => {
		const headers = await session();
		const endless = new ReadableStream({
			pull(controller) {
				controller.enqueue(new Uint8Array(64 * 1024).fill(32));
			},
		});
		expect((await ask("/api/maps/valhalla/route", { method: "POST", headers, body: endless })).status).toBe(413);
		expect(sent).toEqual([]);
	});
});

describe("the photos of places", () => {
	/** What the server makes of the address of a photo, when a service names it. */
	async function sealed(address: string, headers: Record<string, string>): Promise<string> {
		answer = () => Response.json({ photos: [{ url: address }] });
		return (await (await ask("/api/maps/mapbox/places/v1/details/retrieve/abc", { headers })).json<{ photos: { url: string }[] }>()).photos[0]!.url;
	}
	const picture = (more: Record<string, string> = {}) => new Response(new Uint8Array([1, 2, 3]), { headers: { "Content-Type": "image/jpeg", ...more } });

	it("a seal is good for one address, and from this password", async () => {
		const headers = await session();
		const path = await sealed("https://photos.test/a.jpg", headers);
		const other = await sealed("https://photos.test/b.jpg", headers);
		const [, , , mine, first] = path.split("/");
		const [, , , theirs, second] = other.split("/");
		answer = () => picture();
		const asked = sent.length;
		for (const forged of [`/api/photo/${mine}/${second}`, `/api/photo/${theirs}/${first}`, `/api/photo/${mine!.slice(0, 21)}/${first}`, `/api/photo/${mine}A/${first}`, `/api/photo/${mine}/${first}/x`, `/api/photo/${mine!.toLowerCase()}/${first}`]) expect((await ask(forged, { headers })).status, forged).toBe(404);
		expect(sent.length).toBe(asked);
		expect((await ask(path, { headers })).status).toBe(200);
		// Another password, other seals; without one, none at all.
		const changed = JSON.parse(env.PASSWORD as string) as Record<string, unknown>;
		for (const PASSWORD of [JSON.stringify({ ...changed, proofHash: "B".repeat(43) }), ""]) expect((await ask(path, { headers }, { PASSWORD })).status).toBe(401);
		const { photo } = await import("../../src/photo.ts");
		for (const PASSWORD of [JSON.stringify({ ...changed, proofHash: "B".repeat(43) }), ""]) expect((await photo(path.slice("/api/photo/".length), { ...env, PASSWORD } as never, createExecutionContext())).status).toBe(404);
	});

	it("are asked of public sites only, wherever they are sent on to", async () => {
		const headers = await session();
		for (const address of ["https://127.0.0.1/x.jpg", "https://[::1]/x.jpg", "https://2130706433/x.jpg", "https://localhost/x.jpg", "https://nas.local/x.jpg", "https://router/x.jpg", "https://me:secret@photos.test/x.jpg", "https://photos.test:8443/x.jpg"]) {
			const path = await sealed(address, headers);
			const asked = sent.length;
			answer = () => picture();
			expect((await ask(path, { headers })).status, address).toBe(504);
			expect(sent.length, address).toBe(asked);
		}
		const path = await sealed("https://photos.test/a.jpg", headers);
		for (const [to, status] of [["https://cdn.photos.test/b.jpg", 200], ["/b.jpg", 200], ["http://photos.test/b.jpg", 504], ["https://127.0.0.1/b.jpg", 504], ["https://[fd00::1]/b.jpg", 504], ["file:///etc/passwd", 504], ["data:image/png,x", 504]] as const) {
			answer = (request) => (request.url.endsWith("/a.jpg") ? new Response(null, { status: 302, headers: { Location: to } }) : picture());
			expect((await ask(path, { headers })).status, to).toBe(status);
		}
		// For ever on the move.
		const asked = sent.length;
		answer = () => new Response(null, { status: 301, headers: { Location: "https://photos.test/a.jpg" } });
		expect((await ask(path, { headers })).status).toBe(504);
		expect(sent.length - asked).toBe(4);
	});

	it("are pictures, called so by this server and by no one else", async () => {
		const headers = await session();
		const path = await sealed("https://photos.test/a.jpg", headers);
		for (const type of ["text/html", "image/svg+xml", "image/png+xml", "image/jpeg, text/html", "image/jpeg;x=1, text/html", "image/jpegx", "application/octet-stream", ""]) {
			answer = () => picture({ "Content-Type": type });
			expect((await ask(path, { headers })).status, type).toBe(502);
		}
		answer = () => picture({ "Content-Type": "IMAGE/PNG; charset=binary", "Set-Cookie": "seen=1", "Cache-Control": "public", Link: "<https://elsewhere.test>; rel=preload", Refresh: "0;url=https://elsewhere.test", "Content-Disposition": "attachment; filename=x.html" });
		const response = await ask(path, { headers });
		expect(response.headers.get("Content-Type")).toBe("image/png");
		expect(response.headers.get("Content-Security-Policy")).toBe("default-src 'none'; frame-ancestors 'none'; sandbox");
		expect(response.headers.get("Cache-Control")).toBe("private, max-age=86400");
		for (const name of ["Set-Cookie", "Link", "Refresh", "Content-Disposition"]) expect(response.headers.get(name), name).toBeNull();
		answer = () => new Response(null, { status: 404, headers: { "Content-Type": "image/png" } });
		expect((await ask(path, { headers })).status).toBe(502);
	});

	it("are not endless, whatever length they announce", async () => {
		const headers = await session();
		const path = await sealed("https://photos.test/a.jpg", headers);
		answer = () => picture({ "Content-Length": String(13 * 1024 * 1024) });
		expect((await ask(path, { headers })).status).toBe(502);
		let given = 0;
		answer = () => new Response(new ReadableStream({
			pull(controller) {
				given += 1024 * 1024;
				controller.enqueue(new Uint8Array(1024 * 1024));
			},
		}), { headers: { "Content-Type": "image/jpeg" } });
		const response = await ask(path, { headers });
		await expect(response.arrayBuffer()).rejects.toThrow();
		expect(given).toBeLessThan(16 * 1024 * 1024);
	});
});

describe("the logs", () => {
	it("hold no key, no proof, no token, no address and no whole identifier", async () => {
		const lines: string[] = [];
		const spies = (["log", "error", "warn"] as const).map((level) => vi.spyOn(console, level).mockImplementation((...said: unknown[]) => void lines.push(said.map(String).join(" "))));
		let secrets: string[];
		try {
			await ask("/api/v1/session", { method: "POST", headers: { ...own, "CF-Connecting-IP": "203.0.113.77" }, body: JSON.stringify({ proof: "C".repeat(43) }) });
			const headers = await session();
			const member = await addMember("Someone");
			const share = await createShare(member.key);
			answer = () => new Response("no here-key-of-the-test-suite", { status: 500 });
			await ask("/api/maps/here/discover?q=secret-place&at=46.1,-0.4", { headers });
			answer = () => {
				throw new TypeError("https://x.test/?apiKey=here-key-of-the-test-suite");
			};
			await ask("/api/maps/here/discover?q=secret-place", { headers });
			await call("DELETE", `/api/v1/shares/${share.id}`, { bearer: share.writeToken });
			await ask("/api/v1/vault", { headers }, { ASSETS: null });
			secrets = [...KEYS, ADMIN_KEY, proof, "C".repeat(43), headers.Cookie!.split("=")[1]!, member.key, share.writeToken, share.id, "secret-place", "203.0.113.77"];
		} finally {
			for (const spy of spies) spy.mockRestore();
		}
		expect(lines.length).toBeGreaterThan(3);
		for (const secret of secrets) expect(lines.join("\n")).not.toContain(secret);
	});
});
