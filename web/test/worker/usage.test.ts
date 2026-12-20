// What is given once: the web counts it as the phone does (`data/Quota.kt`), by itself and up to the same end.
import { createExecutionContext, runInDurableObject } from "cloudflare:test";
import { env, exports } from "cloudflare:workers";
import { afterEach, beforeEach, describe, expect, it, vi } from "vite-plus/test";
import worker from "../../src/index.ts";
import { capOf } from "../../src/quota.ts";
import { forget } from "../../src/session.ts";
import vectors from "../vectors.json";
import { call, ORIGIN } from "./helpers.ts";

const TRIP = "TripadvisorContent";
/** What the key of the site of the tests has already given of Tripadvisor's thousand answers (vitest.config.ts). */
const BEFORE = 150;
/** Where the phone stops too: at 95 % of them. */
const END = 950;

interface Line {
	product: string;
	source: string;
	used: number;
	cap: number | null;
	once: boolean;
}

let headers: Record<string, string>;
/** What was sent to the services, and what they answer. */
let sent: string[];
let answer: () => Response;

const counter = () => exports.Counter.getByName("counter");
const ask = (path: string) => worker.fetch(new Request(ORIGIN + path, { headers }) as never, env as never, createExecutionContext());

/** A line the owner reads in the services of the web. */
async function line(product: string = TRIP): Promise<Line> {
	const { products } = await (await call("GET", "/api/v1/usage", { headers })).json<{ products: Line[] }>();
	return products.find((p) => p.product === product)!;
}

beforeEach(async () => {
	forget();
	await runInDurableObject(counter(), (_, state) => {
		state.storage.sql.exec("DELETE FROM counts");
	});
	const opened = await call("POST", "/api/v1/session", { json: { proof: vectors.account.proof }, headers: { Origin: ORIGIN } });
	headers = { Cookie: opened.headers.get("Set-Cookie")!.split(";")[0]!, Origin: ORIGIN };
	sent = [];
	answer = () => Response.json({ data: [{ location: { id: 1 } }] });
	vi.stubGlobal("fetch", async (input: RequestInfo | URL, init?: RequestInit) => {
		sent.push(new Request(input as never, init as never).url);
		return answer();
	});
});

afterEach(() => vi.unstubAllGlobals());

describe("what is given once", () => {
	it("is read out of the whole of it, with what the key gave elsewhere", async () => {
		expect(capOf(TRIP)).toBe(1_000);
		expect(await line()).toEqual({ product: TRIP, source: "Tripadvisor", used: BEFORE, cap: 1_000, once: true });
		expect(await counter().spend(TRIP, 20)).toBe(true);
		expect(await line()).toMatchObject({ used: BEFORE + 20, cap: 1_000 });
		expect((await counter().used())[TRIP]).toBe(BEFORE + 20);
	});

	it("counts on to the thousand, and stops by itself shortly before the end", async () => {
		expect(await counter().spend(TRIP, 100)).toBe(true);
		expect(await counter().spend(TRIP, 1)).toBe(true);
		expect(await counter().spend(TRIP, END - BEFORE - 101 - 2)).toBe(true);
		expect(await line()).toMatchObject({ used: END - 2, cap: 1_000 });
		// Three places would go past the end: they are not asked for. Two do not.
		const held = await ask("/api/maps/tripadvisor/nearby?size=3");
		expect(held.status).toBe(429);
		expect(await held.json()).toEqual({ error: "over_allowance" });
		expect(sent).toHaveLength(0);
		answer = () => Response.json({ data: [{ location: { id: 1 } }, { location: { id: 2 } }] });
		expect((await ask("/api/maps/tripadvisor/nearby?size=2")).status).toBe(200);
		expect(sent).toHaveLength(1);
		expect(await line()).toMatchObject({ used: END, cap: 1_000 });
		expect(await counter().spend(TRIP, 1)).toBe(false);
		expect((await ask("/api/maps/tripadvisor/123")).status).toBe(429);
		expect(sent).toHaveLength(1);
	});

	it("gives back what did not come, and never what making the app took", async () => {
		// Three places asked for and one given: one is counted.
		expect((await ask("/api/maps/tripadvisor/nearby?size=3")).status).toBe(200);
		await vi.waitFor(async () => expect((await counter().used())[TRIP]).toBe(BEFORE + 1));
		await counter().refund(TRIP, 5);
		expect(await line()).toMatchObject({ used: BEFORE, cap: 1_000 });
	});

	it("changes nothing to what comes back each month", async () => {
		expect(capOf("HereSearch")).toBe(1_500);
		expect(capOf("Transitous")).toBeNull();
		expect(await line("HereSearch")).toEqual({ product: "HereSearch", source: "HERE", used: 0, cap: 1_500, once: false });
		expect(await counter().spend("HereSearch", 1_500)).toBe(true);
		expect(await counter().spend("HereSearch", 1)).toBe(false);
		expect(await line("HereSearch")).toMatchObject({ used: 1_500, cap: 1_500 });
		expect(await line("Transitous")).toMatchObject({ used: 0, cap: null });
	});
});
