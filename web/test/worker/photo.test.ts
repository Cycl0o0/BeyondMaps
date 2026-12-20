// The photos of places, which only this server fetches, and only those a service named.
import { createExecutionContext } from "cloudflare:test";
import { env } from "cloudflare:workers";
import { afterEach, beforeEach, describe, expect, it, vi } from "vite-plus/test";
import worker from "../../src/index.ts";
import { forget } from "../../src/session.ts";
import vectors from "../vectors.json";
import { call, ORIGIN } from "./helpers.ts";

let headers: Record<string, string>;
let sent: Request[];
let answer: (request: Request) => Response;
const ask = (path: string, own = headers) => worker.fetch(new Request(ORIGIN + path, { headers: own }) as never, env as never, createExecutionContext());

beforeEach(async () => {
	forget();
	const opened = await call("POST", "/api/v1/session", { json: { proof: vectors.account.proof }, headers: { Origin: ORIGIN } });
	headers = { Cookie: opened.headers.get("Set-Cookie")!.split(";")[0]!, Origin: ORIGIN };
	sent = [];
	vi.stubGlobal("fetch", async (input: RequestInfo | URL, init?: RequestInit) => {
		const request = new Request(input as never, init as never) as unknown as Request;
		sent.push(request);
		return answer(request);
	});
});

afterEach(() => vi.unstubAllGlobals());

/** What the server says the photos of a place are. */
async function photos(): Promise<string[]> {
	answer = () => Response.json({ name: "Le Comptoir des Marées", photos: [{ url: "https://a-restaurant.test/table é.jpg", width: 480 }, { url: "http://plain.test/x.jpg" }, "odd"], attributes: {} });
	const record = await (await ask("/api/maps/mapbox/places/v1/details/retrieve/abc")).json<{ name: string; photos: { url: string }[] }>();
	expect(record.name).toBe("Le Comptoir des Marées");
	return record.photos.map((p) => p.url);
}

describe("the photos of places", () => {
	it("are led through this server", async () => {
		const [first, plain] = await photos();
		expect(first).toMatch(/^\/api\/photo\/[A-Za-z0-9_-]{22}\/[A-Za-z0-9_-]+$/);
		// What is not safe to fetch is left as it is, and the page refuses it.
		expect(plain).toBe("http://plain.test/x.jpg");
		answer = () => new Response(new Uint8Array([1, 2, 3]), { headers: { "Content-Type": "image/jpeg", "Set-Cookie": "seen=1" } });
		const picture = await ask(first!);
		expect(picture.status).toBe(200);
		expect(picture.headers.get("Content-Type")).toBe("image/jpeg");
		expect(picture.headers.get("Set-Cookie")).toBeNull();
		expect([...new Uint8Array(await picture.arrayBuffer())]).toEqual([1, 2, 3]);
		const request = sent.at(-1)!;
		expect(new URL(request.url).hostname).toBe("a-restaurant.test");
		expect(request.headers.get("Cookie")).toBeNull();
		expect(request.headers.get("Referer")).toBeNull();
		// Nor is the place's own site told from where its picture is looked at.
		expect(request.headers.get("CF-Connecting-IP")).toBe("2a06:98c0:3600::103");
	});

	it("are those a service named, for the owner, and pictures", async () => {
		const [first] = await photos();
		const asked = sent.length;
		const [, , , seal] = first!.split("/");
		const elsewhere = btoa("https://elsewhere.test/?what=is-looked-at").replaceAll("+", "-").replaceAll("/", "_").replace(/=+$/, "");
		for (const path of [`/api/photo/${seal}/${elsewhere}`, "/api/photo/", "/api/photo/x", `/api/photo/${"A".repeat(22)}/${elsewhere}`, `${first}x`]) expect((await ask(path)).status, path).toBe(404);
		expect((await ask(first!, {})).status).toBe(401);
		expect(sent.length).toBe(asked);
		for (const type of ["text/html", "image/svg+xml", ""]) {
			answer = () => new Response("<script>", { headers: { "Content-Type": type } });
			expect((await ask(first!)).status, type).toBe(502);
		}
		answer = () => {
			throw new TypeError("no network");
		};
		expect((await ask(first!)).status).toBe(504);
	});
});
