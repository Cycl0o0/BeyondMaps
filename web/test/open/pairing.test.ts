// A browser and a phone brought together on a public site (src/pairing.ts, CONTRACT.md "A browser and a phone").
import { createExecutionContext, runDurableObjectAlarm, runInDurableObject } from "cloudflare:test";
import { env, exports } from "cloudflare:workers";
import { afterEach, beforeEach, describe, expect, it, vi } from "vite-plus/test";
import worker from "../../src/index.ts";
import { IDLE_MS, MAX_SENT, MAX_SENT_BYTES, OFFER_MS, OFFERS_A_DAY, SENT_MS, UNSURE_MS } from "../../src/pairing.ts";
import { hashToken, randomBase64Url } from "../../src/util.ts";
import phoneAsks from "../../../testdata/pairing.json";

const ORIGIN = "https://open.test";
const pace = { limit: async () => ({ success: true }) };

let from: string;
let visitors = 0;

interface Asked {
	bearer?: string;
	json?: unknown;
	headers?: Record<string, string>;
	address?: string;
}

function ask(method: string, path: string, { bearer, json, headers = {}, address = from }: Asked = {}): Promise<Response> {
	const all: Record<string, string> = { "CF-Connecting-IP": address, ...headers };
	if (bearer !== undefined) all.Authorization = `Bearer ${bearer}`;
	if (json !== undefined) all["Content-Type"] = "application/json";
	return worker.fetch(new Request(`${ORIGIN}/api/v1/pairings${path}`, { method, headers: all, ...(json !== undefined ? { body: JSON.stringify(json) } : {}) }) as never, { ...env, ASKS: pace, BULK: pace } as never, createExecutionContext());
}

const all = () => exports.Pairings.getByName("pairings");
const count = (table: string) => runInDurableObject(all(), (_, state) => state.storage.sql.exec<{ n: number }>(`SELECT COUNT(*) AS n FROM ${table}`).one().n);
const error = async (response: Response) => ((await response.json()) as { error: string }).error;
/** Sealed, as far as the site can tell: it reads none of it. */
const sealed = (bytes = 40) => ({ iv: randomBase64Url(12), ct: bytes > 4_096 ? "A".repeat(Math.ceil((bytes * 4) / 3)) : randomBase64Url(bytes) });
/** A point, as far as the site can tell. */
const point = () => randomBase64Url(65);

interface Made {
	id: string;
	browser: string;
	phone: string;
}

/** A code shown, and read by a phone unless [joined] is false. */
async function made(joined = true): Promise<Made> {
	const pair: Made = { id: randomBase64Url(16), browser: randomBase64Url(32), phone: randomBase64Url(32) };
	expect((await ask("PUT", `/${pair.id}`, { json: { tokenHash: await hashToken(pair.browser) } })).status).toBe(201);
	if (joined) {
		expect((await ask("POST", `/${pair.id}/phone`, { json: { key: point(), tokenHash: await hashToken(pair.phone), hello: sealed() } })).status).toBe(201);
	}
	return pair;
}

beforeEach(async () => {
	from = `198.51.100.${++visitors}`;
	await runInDurableObject(all(), (_, state) => {
		for (const table of ["pairings", "items", "sent", "offers"]) state.storage.sql.exec(`DELETE FROM ${table}`);
	});
});

afterEach(() => vi.useRealTimers());

describe("a browser and a phone", () => {
	it("are tied by what the two made, and the site passes on the phone's half", async () => {
		const id = randomBase64Url(16);
		const browser = randomBase64Url(32);
		const phone = randomBase64Url(32);
		const offered = await ask("PUT", `/${id}`, { json: { tokenHash: await hashToken(browser) } });
		expect(offered.status).toBe(201);
		const { expiresAt } = (await offered.json()) as { expiresAt: number };
		expect(expiresAt - Date.now()).toBeGreaterThan(OFFER_MS - 5_000);
		expect(expiresAt - Date.now()).toBeLessThanOrEqual(OFFER_MS);
		// Asked again by the same browser, it is the same code; by another, it is taken.
		expect((await ask("PUT", `/${id}`, { json: { tokenHash: await hashToken(browser) } })).status).toBe(200);
		const other = await ask("PUT", `/${id}`, { json: { tokenHash: await hashToken(randomBase64Url(32)) } });
		expect([other.status, await error(other)]).toEqual([409, "pairing_exists"]);
		expect(await (await ask("GET", `/${id}`, { bearer: browser })).json()).toEqual({ phone: null, expiresAt, items: {}, sent: 0 });
		// Nothing is kept for a code no phone has read.
		const early = await ask("PUT", `/${id}/items/places`, { bearer: browser, json: { baseRev: 0, ...sealed() } });
		expect([early.status, await error(early)]).toEqual([409, "not_paired"]);

		const key = point();
		const hello = sealed();
		const join = { key, tokenHash: await hashToken(phone), hello };
		expect((await ask("POST", `/${id}/phone`, { json: join })).status).toBe(201);
		// The phone whose answer was lost asks again; another one comes too late.
		expect((await ask("POST", `/${id}/phone`, { json: join })).status).toBe(201);
		const late = await ask("POST", `/${id}/phone`, { json: { key: point(), tokenHash: await hashToken(randomBase64Url(32)), hello: sealed() } });
		expect([late.status, await error(late)]).toEqual([409, "taken"]);
		const same = await ask("POST", `/${id}/phone`, { json: { ...join, key: point() } });
		expect(same.status).toBe(409);
		for (const bearer of [browser, phone]) {
			expect(await (await ask("GET", `/${id}`, { bearer })).json()).toEqual({ phone: { key, hello }, expiresAt: null, items: {}, sent: 0 });
		}
		// Once a phone has read it, the code is no longer anyone's to show.
		expect((await ask("PUT", `/${id}`, { json: { tokenHash: await hashToken(browser) } })).status).toBe(409);
	});

	it("keep for each other what the site cannot read, one change at a time", async () => {
		const { id, browser, phone } = await made();
		const first = sealed(300);
		const put = await ask("PUT", `/${id}/items/places`, { bearer: phone, json: { baseRev: 0, ...first } });
		expect([put.status, await put.json()]).toEqual([200, { rev: 1 }]);
		const read = (await (await ask("GET", `/${id}/items/places`, { bearer: browser })).json()) as { rev: number; iv: string; ct: string; updatedAt: number };
		expect(read).toMatchObject({ rev: 1, ...first });
		expect(Math.abs(read.updatedAt - Date.now())).toBeLessThan(5_000);
		// Written from what the other one has since changed, a change is for its maker to merge.
		const stale = await ask("PUT", `/${id}/items/places`, { bearer: browser, json: { baseRev: 0, ...sealed() } });
		expect([stale.status, await stale.json()]).toEqual([409, { error: "newer", rev: 1 }]);
		expect(await (await ask("PUT", `/${id}/items/places`, { bearer: browser, json: { baseRev: 1, ...sealed() } })).json()).toEqual({ rev: 2 });
		expect(await (await ask("PUT", `/${id}/items/browser`, { bearer: browser, json: { baseRev: 0, ...sealed() } })).json()).toEqual({ rev: 1 });
		expect(((await (await ask("GET", `/${id}`, { bearer: phone })).json()) as { items: object }).items).toMatchObject({ places: { rev: 2 }, browser: { rev: 1 } });
		// Two things are kept, and no third; nothing that is not sealed, nothing too large.
		expect((await ask("GET", `/${id}/items/browser`, { bearer: phone })).status).toBe(200);
		expect((await ask("PUT", `/${id}/items/history`, { bearer: phone, json: { baseRev: 0, ...sealed() } })).status).toBe(404);
		expect((await ask("GET", `/${id}/items/history`, { bearer: phone })).status).toBe(404);
		for (const json of [{ baseRev: 2, iv: "short", ct: randomBase64Url(40) }, { baseRev: 2, iv: randomBase64Url(12), ct: "not sealed!" }, { baseRev: -1, ...sealed() }, { baseRev: 1.5, ...sealed() }, { ...sealed() }, { baseRev: 2, iv: randomBase64Url(12), ct: randomBase64Url(8) }]) {
			const refused = await ask("PUT", `/${id}/items/places`, { bearer: phone, json });
			expect([refused.status, await error(refused)], JSON.stringify(json).slice(0, 60)).toEqual([400, "invalid_item"]);
		}
		expect((await ask("PUT", `/${id}/items/places`, { bearer: phone, json: { baseRev: 2, ...sealed(256 * 1024 + 64) } })).status).toBe(413);
		expect((await ask("PUT", `/${id}/items/places`, { bearer: phone, json: { baseRev: 2, ...sealed(256 * 1024 - 64) } })).status).toBe(200);
	});

	it("let the browser send the phone a place or a way, which waits for it", async () => {
		const { id, browser, phone } = await made();
		const place = sealed(200);
		const sent = await ask("POST", `/${id}/sent`, { bearer: browser, json: place });
		expect([sent.status, await sent.json()]).toEqual([201, { n: 1 }]);
		expect(((await (await ask("GET", `/${id}`, { bearer: phone })).json()) as { sent: number }).sent).toBe(1);
		const waiting = (await (await ask("GET", `/${id}/sent`, { bearer: phone })).json()) as { sent: { n: number; iv: string; ct: string; at: number }[] };
		expect(waiting.sent).toHaveLength(1);
		expect(waiting.sent[0]).toMatchObject({ n: 1, ...place });
		// It goes one way: the phone sends nothing, and the browser does not read what it sent.
		expect((await ask("POST", `/${id}/sent`, { bearer: phone, json: sealed() })).status).toBe(404);
		expect((await ask("GET", `/${id}/sent`, { bearer: browser })).status).toBe(404);
		expect((await ask("DELETE", `/${id}/sent/1`, { bearer: browser })).status).toBe(404);
		expect((await ask("POST", `/${id}/sent`, { bearer: browser, json: sealed(MAX_SENT_BYTES + 64) })).status).toBe(413);
		expect((await ask("POST", `/${id}/sent`, { bearer: browser, json: { iv: "x", ct: "y" } })).status).toBe(400);
		// Taken, it is gone; the next has the number after.
		expect((await ask("DELETE", `/${id}/sent/1`, { bearer: phone })).status).toBe(204);
		expect(await (await ask("GET", `/${id}/sent`, { bearer: phone })).json()).toEqual({ sent: [] });
		expect(await (await ask("POST", `/${id}/sent`, { bearer: browser, json: sealed() })).json()).toEqual({ n: 2 });
		// A phone that never comes is kept the last ones only.
		for (let i = 0; i < MAX_SENT + 2; i++) await ask("POST", `/${id}/sent`, { bearer: browser, json: sealed() });
		const kept = ((await (await ask("GET", `/${id}/sent`, { bearer: phone })).json()) as { sent: { n: number }[] }).sent.map((one) => one.n);
		expect(kept).toEqual(Array.from({ length: MAX_SENT }, (_, i) => i + 5));
		// The phone says how far it has read: what came since stays.
		expect((await ask("DELETE", `/${id}/sent/12`, { bearer: phone })).status).toBe(204);
		expect(((await (await ask("GET", `/${id}/sent`, { bearer: phone })).json()) as { sent: { n: number }[] }).sent.map((one) => one.n)).toEqual([13, 14]);
		// And what waited a week is no longer for anyone.
		vi.useFakeTimers({ toFake: ["Date"], now: Date.now() + SENT_MS + 60_000 });
		expect(await (await ask("GET", `/${id}/sent`, { bearer: phone })).json()).toEqual({ sent: [] });
		expect(((await (await ask("GET", `/${id}`, { bearer: phone })).json()) as { sent: number }).sent).toBe(0);
	});

	it("are known by their tokens alone", async () => {
		const { id, browser } = await made();
		const stranger = randomBase64Url(32);
		for (const [method, path, json] of [["GET", `/${id}`], ["DELETE", `/${id}`], ["GET", `/${id}/items/places`], ["PUT", `/${id}/items/places`, { baseRev: 0, ...sealed() }], ["GET", `/${id}/sent`], ["POST", `/${id}/sent`, sealed()], ["DELETE", `/${id}/sent/1`]] as const) {
			const none = await ask(method, path, { ...(json ? { json } : {}) });
			expect([none.status, await error(none)], `${method} ${path}`).toEqual([401, "unauthorized"]);
			expect((await ask(method, path, { bearer: stranger, ...(json ? { json } : {}) })).status, `${method} ${path}`).toBe(404);
			expect((await ask(method, path, { bearer: "not-a-token", ...(json ? { json } : {}) })).status, `${method} ${path}`).toBe(401);
		}
		// Nor is another pairing's token any good here.
		const other = await made();
		expect((await ask("GET", `/${id}`, { bearer: other.browser })).status).toBe(404);
		expect((await ask("GET", `/${id}`, { bearer: browser })).status).toBe(200);
		// What is not a pairing, or not asked as one is.
		expect((await ask("GET", "/short", { bearer: browser })).status).toBe(404);
		expect((await ask("GET", `/${id}/items`, { bearer: browser })).status).toBe(404);
		expect((await ask("GET", `/${id}/items/places/more`, { bearer: browser })).status).toBe(404);
		expect((await ask("GET", `/${id}/sent/0`, { bearer: browser })).status).toBe(404);
		expect((await ask("POST", `/${id}`, { bearer: browser })).status).toBe(405);
		expect((await ask("GET", `/${id}/phone`)).status).toBe(405);
		expect((await ask("PUT", `/${randomBase64Url(16)}`, { json: { tokenHash: "short" } })).status).toBe(400);
		expect((await ask("POST", `/${randomBase64Url(16)}/phone`, { json: { key: point(), tokenHash: await hashToken(stranger), hello: sealed() } })).status).toBe(404);
		for (const json of [{ key: "short", tokenHash: await hashToken(stranger), hello: sealed() }, { key: point(), tokenHash: "short", hello: sealed() }, { key: point(), tokenHash: await hashToken(stranger) }, { key: point(), tokenHash: await hashToken(stranger), hello: sealed(600) }]) {
			const refused = await ask("POST", `/${id}/phone`, { json });
			expect([refused.status, await error(refused)]).toEqual([400, "invalid_pairing"]);
		}
		// The page of another site ties nothing here.
		const elsewhere = await ask("PUT", `/${randomBase64Url(16)}`, { json: { tokenHash: await hashToken(stranger) }, headers: { Origin: "https://elsewhere.test" } });
		expect([elsewhere.status, await error(elsewhere)]).toEqual([403, "wrong_origin"]);
	});

	it("are undone by either, and nothing of them stays", async () => {
		for (const by of ["browser", "phone"] as const) {
			const pair = await made();
			await ask("PUT", `/${pair.id}/items/places`, { bearer: pair.phone, json: { baseRev: 0, ...sealed() } });
			await ask("POST", `/${pair.id}/sent`, { bearer: pair.browser, json: sealed() });
			expect((await ask("DELETE", `/${pair.id}`, { bearer: pair[by] })).status).toBe(204);
			expect((await ask("GET", `/${pair.id}`, { bearer: pair.browser })).status).toBe(404);
			expect((await ask("GET", `/${pair.id}`, { bearer: pair.phone })).status).toBe(404);
			expect((await ask("DELETE", `/${pair.id}`, { bearer: pair[by] })).status).toBe(404);
		}
		expect([await count("pairings"), await count("items"), await count("sent")]).toEqual([0, 0, 0]);
	});

	it("are forgotten when the code is not read in time, when the browser never says its name, or when nobody comes for three months", async () => {
		const waiting = await made(false);
		const tied = await made();
		// The digits of the phone were typed in the browser, which says its name: the two are paired for good.
		expect((await ask("PUT", `/${tied.id}/items/browser`, { bearer: tied.browser, json: { baseRev: 0, ...sealed() } })).status).toBe(200);
		await ask("PUT", `/${tied.id}/items/places`, { bearer: tied.phone, json: { baseRev: 0, ...sealed() } });
		// A phone read this code, and the browser went no further.
		const unsure = await made();
		const start = Date.now();
		vi.useFakeTimers({ toFake: ["Date"], now: start + OFFER_MS + 1_000 });
		// The code no phone read is nobody's, even to a phone that reads it now.
		expect((await ask("POST", `/${waiting.id}/phone`, { json: { key: point(), tokenHash: await hashToken(waiting.phone), hello: sealed() } })).status).toBe(404);
		expect((await ask("GET", `/${waiting.id}`, { bearer: waiting.browser })).status).toBe(404);
		expect((await ask("GET", `/${tied.id}`, { bearer: tied.browser })).status).toBe(200);
		expect((await ask("GET", `/${unsure.id}`, { bearer: unsure.phone })).status).toBe(200);
		// An hour on, what was left unfinished is gone, and what was finished is not.
		vi.setSystemTime(start + UNSURE_MS + 1_000);
		expect(await runDurableObjectAlarm(all())).toBe(true);
		expect((await ask("GET", `/${unsure.id}`, { bearer: unsure.phone })).status).toBe(404);
		expect((await ask("GET", `/${tied.id}`, { bearer: tied.browser })).status).toBe(200);
		expect(await count("pairings")).toBe(1);
		// Used, a pairing goes on: three months count from the last time.
		vi.setSystemTime(start + IDLE_MS - 3_600_000);
		expect((await ask("GET", `/${tied.id}`, { bearer: tied.phone })).status).toBe(200);
		vi.setSystemTime(start + IDLE_MS + 24 * 3_600_000);
		expect((await ask("GET", `/${tied.id}`, { bearer: tied.browser })).status).toBe(200);
		// Left alone, it goes by itself, whether or not anyone comes.
		vi.setSystemTime(start + 2 * IDLE_MS + 48 * 3_600_000);
		expect(await count("pairings")).toBe(1);
		expect(await runDurableObjectAlarm(all())).toBe(true);
		expect([await count("pairings"), await count("items")]).toEqual([0, 0]);
		expect((await ask("GET", `/${tied.id}`, { bearer: tied.browser })).status).toBe(404);
		// With nothing left to forget, nothing wakes the site again.
		expect(await runDurableObjectAlarm(all())).toBe(false);
	});

	it("take a place among those the site has, and an address shows only so many codes a day", async () => {
		// Three at a time here (vitest.config.ts).
		const kept = [await made(), await made(false), await made()];
		const full = await ask("PUT", `/${randomBase64Url(16)}`, { json: { tokenHash: await hashToken(randomBase64Url(32)) } });
		expect([full.status, await error(full)]).toEqual([503, "full"]);
		expect((await ask("DELETE", `/${kept[0]!.id}`, { bearer: kept[0]!.browser })).status).toBe(204);
		const next = await made();
		// What an address has shown is counted, read by a phone or not, undone or not.
		for (let i = 5; i <= OFFERS_A_DAY; i++) {
			expect((await ask("DELETE", `/${next.id}`, { bearer: next.browser })).status, `${i}`).toBeLessThan(500);
			const again = await ask("PUT", `/${next.id}`, { json: { tokenHash: await hashToken(next.browser) } });
			expect(again.status, `${i}`).toBe(201);
		}
		await ask("DELETE", `/${next.id}`, { bearer: next.browser });
		const over = await ask("PUT", `/${next.id}`, { json: { tokenHash: await hashToken(next.browser) } });
		expect([over.status, await error(over), over.headers.get("Retry-After")]).toEqual([429, "too_many_pairings", "3600"]);
		// Another address goes on, and so does this one the day after. Its address is nowhere in what is kept.
		expect((await ask("PUT", `/${next.id}`, { json: { tokenHash: await hashToken(next.browser) }, address: "203.0.113.77" })).status).toBe(201);
		const who = await runInDurableObject(all(), (_, state) => state.storage.sql.exec<{ who: string }>("SELECT who FROM offers").toArray().map((row) => row.who));
		expect(who).toHaveLength(2);
		expect(who.join()).not.toContain(from);
		await ask("DELETE", `/${next.id}`, { bearer: next.browser });
		vi.useFakeTimers({ toFake: ["Date"], now: Date.now() + 24 * 3_600_000 });
		expect((await ask("PUT", `/${next.id}`, { json: { tokenHash: await hashToken(next.browser) } })).status).toBe(201);
		expect(await count("offers")).toBe(1);
	});
});

// What the phone app asks when a browser is linked, as its own tests wrote it down (testdata/pairing.json,
// app/src/test/java/org/beyondmaps/PairingTest.kt): each request is put to the site in its turn, so that neither side
// changes what it asks or takes without the other one failing.
describe("the phone app", () => {
	it("asks what the site takes", async () => {
		const pair = await made(false);
		const mine = `/${pair.id}`;
		let rev = 0;
		let n = 0;
		expect(phoneAsks.map((asked) => `${asked.method} ${asked.path}`)).toEqual(expect.arrayContaining(["POST /api/v1/pairings/<id>/phone", "GET /api/v1/pairings/<id>", "DELETE /api/v1/pairings/<id>"]));
		for (const asked of phoneAsks) {
			// The browser has done its part before the phone asks for what comes of it.
			if (asked.path.endsWith("/items/browser")) {
				expect((await ask("PUT", `${mine}/items/browser`, { bearer: pair.browser, json: { baseRev: 0, ...sealed() } })).status).toBe(200);
			}
			if (asked.method === "GET" && asked.path.endsWith("/items/places") && rev === 0) {
				rev = ((await (await ask("PUT", `${mine}/items/places`, { bearer: pair.browser, json: { baseRev: 0, ...sealed() } })).json()) as { rev: number }).rev;
			}
			if (asked.path.endsWith("/sent/<n>")) {
				n = ((await (await ask("POST", `${mine}/sent`, { bearer: pair.browser, json: sealed() })).json()) as { n: number }).n;
			}
			const known: Record<string, unknown> = { key: point(), tokenHash: await hashToken(pair.phone), hello: sealed(), baseRev: rev, ...sealed() };
			const json: Record<string, unknown> = {};
			for (const name of asked.sends) {
				const [first, second] = name.split(".");
				expect(known, name).toHaveProperty(name);
				if (second === undefined) json[first] = known[first];
				else json[first] = { ...(json[first] as object), [second]: (known[first] as Record<string, unknown>)[second] };
			}
			const path = asked.path.replace("/api/v1/pairings", "").replace("<id>", pair.id).replace("<n>", String(n));
			const response = await ask(asked.method, path, { ...(asked.as === "phone" ? { bearer: pair.phone } : {}), ...(asked.sends.length > 0 ? { json } : {}) });
			expect(response.status, `${asked.method} ${asked.path}`).toBeGreaterThanOrEqual(200);
			expect(response.status, `${asked.method} ${asked.path}`).toBeLessThan(300);
			if (asked.method === "PUT" && asked.path.endsWith("/items/places")) rev = ((await response.json()) as { rev: number }).rev;
		}
		// The last thing a phone asks is to undo the pairing: nothing of it is left.
		expect(await count("pairings")).toBe(0);
	});
});
