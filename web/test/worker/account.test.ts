// What CONTRACT.md promises of the password, the sessions, the devices and the vault.
import { env, exports } from "cloudflare:workers";
import { runInDurableObject } from "cloudflare:test";
import { beforeEach, describe, expect, it } from "vite-plus/test";
import { Account } from "../../src/account.ts";
import { forget } from "../../src/session.ts";
import { hashToken } from "../../shared/protocol.ts";
import vectors from "../vectors.json";
import { ADMIN_KEY, call, createShare, ORIGIN, publish } from "./helpers.ts";

const { proof } = vectors.account;
const WRONG = "A".repeat(43);
const own = { Origin: ORIGIN };

const signIn = (given = proof, headers: Record<string, string> = own) => call("POST", "/api/v1/session", { json: { proof: given }, headers });
const cookieOf = (response: Response) => response.headers.get("Set-Cookie")!.split(";")[0]!;
const error = async (response: Response) => (await response.json<{ error: string }>()).error;

async function session(): Promise<Record<string, string>> {
	return { Cookie: cookieOf(await signIn()), ...own };
}

async function link(name = "Phone"): Promise<{ id: string; key: string }> {
	const response = await call("POST", "/api/v1/devices", { json: { proof, name } });
	expect(response.status).toBe(201);
	return response.json();
}

function account<T>(act: (instance: Account, state: DurableObjectState) => T | Promise<T>): Promise<T> {
	return runInDurableObject(exports.Account.getByName("owner"), act);
}

beforeEach(async () => {
	forget();
	await account((_, state) => {
		state.storage.sql.exec("DELETE FROM attempts; DELETE FROM failures; DELETE FROM sessions; DELETE FROM vault;");
	});
});

describe("the password", () => {
	it("gives away only what deriving it needs", async () => {
		const response = await call("GET", "/api/v1/account");
		expect(await response.json()).toEqual({ salt: vectors.account.salt, iterations: 600_000 });
	});

	it("opens a session with the right proof, in a cookie no script can read", async () => {
		const response = await signIn();
		expect(response.status).toBe(200);
		expect(response.headers.get("Set-Cookie")).toMatch(/^__Host-beyondmaps=[A-Za-z0-9_-]{43}; Path=\/; Secure; HttpOnly; SameSite=Lax; Max-Age=2592000$/);
		const headers = { Cookie: cookieOf(response) };
		expect((await call("GET", "/api/v1/devices", { headers })).status).toBe(200);
		// What the server keeps could not open another one.
		await account((_, state) => {
			const rows = state.storage.sql.exec("SELECT * FROM sessions").toArray();
			expect(JSON.stringify(rows)).not.toContain(headers.Cookie.split("=")[1]);
		});
	});

	it("refuses anything else, and another site's page", async () => {
		expect(await error(await signIn(WRONG))).toBe("wrong_password");
		expect((await signIn(WRONG)).status).toBe(401);
		expect(await error(await signIn("short"))).toBe("invalid_proof");
		expect((await signIn(proof, { Origin: "https://elsewhere.test" })).status).toBe(403);
		expect((await signIn(proof, {})).status).toBe(403);
		expect((await call("GET", "/api/v1/session")).status).toBe(405);
	});

	it("makes one wait longer after each failure, and forgives a success", async () => {
		for (let i = 0; i < 5; i++) expect((await signIn(WRONG)).status, `try ${i + 1}`).toBe(401);
		const held = await signIn(WRONG);
		expect(held.status).toBe(429);
		expect(await error(held)).toBe("too_many_attempts");
		expect(Number(held.headers.get("Retry-After"))).toBeGreaterThanOrEqual(1);
		// Held, even the right one waits: it is not weighed at all.
		expect((await signIn()).status).toBe(429);
		// Another address is not.
		expect((await signIn(proof, { ...own, "CF-Connecting-IP": "203.0.113.9" })).status).toBe(200);
		// The longest wait is a quarter of an hour.
		await account((_, state) => {
			state.storage.sql.exec("UPDATE attempts SET failures = 60, last_at = ?", Date.now());
		});
		const long = await signIn();
		expect(Number(long.headers.get("Retry-After"))).toBeLessThanOrEqual(900);
		await account((_, state) => {
			state.storage.sql.exec("UPDATE attempts SET failures = 6, last_at = ?", Date.now() - 60_000);
		});
		expect((await signIn()).status).toBe(200);
		await account((_, state) => {
			expect(state.storage.sql.exec("SELECT * FROM attempts WHERE address = 'local'").toArray()).toEqual([]);
		});
	});

	it("slows a crowd down without locking the owner out", async () => {
		await account((_, state) => {
			state.storage.sql.exec("DELETE FROM homes");
			for (let i = 0; i < 60; i++) state.storage.sql.exec("INSERT INTO failures (at) VALUES (?)", Date.now());
		});
		const held = await signIn();
		expect(held.status).toBe(429);
		expect(Number(held.headers.get("Retry-After"))).toBeLessThanOrEqual(30);
		await account((_, state) => {
			state.storage.sql.exec("UPDATE failures SET at = ?", Date.now() - 31_000);
		});
		expect((await signIn()).status).toBe(200);
	});

	it("closes the sessions opened with the one before", async () => {
		const headers = await session();
		await account((_, state) => {
			state.storage.sql.exec("UPDATE sessions SET password = 'another'");
		});
		forget();
		expect((await call("GET", "/api/v1/devices", { headers })).status).toBe(401);
	});

	it("signs out, here and from elsewhere", async () => {
		const here = await session();
		const there = await session();
		forget();
		const { sessions } = await (await call("GET", "/api/v1/sessions", { headers: here })).json<{ sessions: { id: string; current: boolean }[] }>();
		expect(sessions.filter((s) => s.current).length).toBe(1);
		expect((await call("DELETE", `/api/v1/sessions/${sessions.find((s) => !s.current)!.id}`, { headers: here })).status).toBe(204);
		expect((await call("GET", "/api/v1/vault", { headers: there })).status).toBe(401);
		const out = await call("DELETE", "/api/v1/session", { headers: here });
		expect(out.status).toBe(204);
		expect(out.headers.get("Set-Cookie")).toContain("Max-Age=0");
		const after = await call("GET", "/api/v1/vault", { headers: here });
		expect(after.status).toBe(401);
		expect(after.headers.get("X-BeyondMaps")).toBe("session");
	});

	it("does nothing a page of another site asks for", async () => {
		const { Cookie } = await session();
		for (const headers of [{ Cookie, Origin: "https://elsewhere.test" }, { Cookie }, { Cookie, "Sec-Fetch-Site": "cross-site" }] as Record<string, string>[]) {
			expect((await call("PUT", "/api/v1/vault/places", { headers, json: { baseRev: 0, iv: vectors.vault.iv, ct: vectors.vault.ct } })).status).toBe(401);
		}
		expect(await account((instance) => instance.item("places", vectors.account.proofHash))).toBeNull();
	});
});

describe("linked devices", () => {
	it("get a key the relay takes, and lose their shares with it", async () => {
		const device = await link("The phone in my pocket");
		expect(device.key).toMatch(/^[A-Za-z0-9_-]{43}$/);
		expect(await (await call("GET", "/api/v1/me", { bearer: device.key })).json()).toMatchObject({ name: "The phone in my pocket", live: "/live", own: "/robin" });
		const share = await createShare(device.key);
		expect((await publish(share, 1)).status).toBe(200);
		const headers = await session();
		const { devices } = await (await call("GET", "/api/v1/devices", { headers })).json<{ devices: Record<string, unknown>[] }>();
		expect(devices.find((d) => d.id === device.id)).toEqual({ id: device.id, name: "The phone in my pocket", createdAt: expect.any(Number), lastUsedAt: expect.any(Number) });
		expect((await call("DELETE", `/api/v1/devices/${device.id}`, { headers })).status).toBe(204);
		expect((await call("GET", "/api/v1/me", { bearer: device.key })).status).toBe(401);
		expect((await call("GET", `/api/v1/shares/${share.id}`)).status).toBe(404);
	});

	it("need the password, and a name", async () => {
		expect((await call("POST", "/api/v1/devices", { json: { proof: WRONG, name: "x" } })).status).toBe(401);
		expect(await error(await call("POST", "/api/v1/devices", { json: { proof, name: " " } }))).toBe("invalid_name");
		expect(await error(await call("POST", "/api/v1/devices", { json: { proof, name: "x".repeat(41) } }))).toBe("invalid_name");
	});

	it("unlink themselves, and no other", async () => {
		const [one, two] = [await link("one"), await link("two")];
		expect((await call("DELETE", `/api/v1/devices/${two.id}`, { bearer: one.key })).status).toBe(401);
		expect((await call("DELETE", `/api/v1/devices/${one.id}`, { bearer: one.key })).status).toBe(204);
		expect((await call("GET", "/api/v1/devices", { bearer: two.key })).status).toBe(200);
		expect((await call("GET", "/api/v1/devices")).status).toBe(401);
	});

	it("are not the people invited to share", async () => {
		const invited = await (await call("POST", "/api/v1/admin/members", { bearer: ADMIN_KEY, json: { name: "Zoé" } })).json<{ id: string; key: string }>();
		expect((await call("GET", "/api/v1/me", { bearer: invited.key })).status).toBe(200);
		expect((await call("GET", "/api/v1/vault", { bearer: invited.key })).status).toBe(401);
		expect((await call("GET", "/api/v1/devices", { bearer: invited.key })).status).toBe(401);
		const headers = await session();
		expect((await call("DELETE", `/api/v1/devices/${invited.id}`, { headers })).status).toBe(404);
	});
});

describe("the vault", () => {
	const item = { iv: vectors.vault.iv, ct: vectors.vault.ct };

	it("is shared by the phone and the browser, revision by revision", async () => {
		const { key } = await link();
		const headers = await session();
		expect((await call("GET", "/api/v1/vault/places", { bearer: key })).status).toBe(404);
		expect(await (await call("PUT", "/api/v1/vault/places", { bearer: key, json: { baseRev: 0, ...item } })).json()).toEqual({ rev: 1 });
		expect(await (await call("GET", "/api/v1/vault/places", { headers })).json()).toEqual({ rev: 1, ...item, updatedAt: expect.any(Number) });
		expect(await (await call("PUT", "/api/v1/vault/places", { headers, json: { baseRev: 1, ...item } })).json()).toEqual({ rev: 2 });
		// Made from what is no longer the latest.
		const late = await call("PUT", "/api/v1/vault/places", { bearer: key, json: { baseRev: 1, ...item } });
		expect(late.status).toBe(409);
		expect(await late.json()).toEqual({ error: "newer", rev: 2 });
		expect(await (await call("GET", "/api/v1/vault", { headers })).json()).toEqual({ items: { places: { rev: 2, updatedAt: expect.any(Number) } } });
	});

	it("takes nothing that is not sealed, nor too much of it", async () => {
		const { key } = await link();
		const put = (json: unknown, name = "places") => call("PUT", `/api/v1/vault/${name}`, { bearer: key, json });
		for (const bad of [{}, { baseRev: -1, ...item }, { baseRev: 0, iv: "short", ct: item.ct }, { baseRev: 0, iv: item.iv, ct: "é" }, { baseRev: 0, iv: item.iv, ct: "AAAA" }]) {
			expect((await put(bad)).status, JSON.stringify(bad).slice(0, 60)).toBe(400);
		}
		expect((await put({ baseRev: 0, iv: item.iv, ct: "A".repeat(350_000) })).status).toBe(413);
		expect((await put({ baseRev: 0, ...item }, "UPPER")).status).toBe(404);
		expect((await call("GET", "/api/v1/vault")).status).toBe(401);
	});
});

describe("after the password has changed", () => {
	it("the vault is empty, and a phone linked before has to be linked again", async () => {
		const { key } = await link("Phone");
		const item = { iv: vectors.vault.iv, ct: vectors.vault.ct };
		expect((await call("PUT", "/api/v1/vault/places", { bearer: key, json: { baseRev: 0, ...item } })).status).toBe(200);
		const { createExecutionContext } = await import("cloudflare:test");
		const worker = (await import("../../src/index.ts")).default;
		const changed = { ...env, PASSWORD: JSON.stringify({ salt: vectors.account.salt, iterations: 600_000, proofHash: await hashToken(WRONG) }) };
		const ask = (path: string, init: RequestInit = {}) => worker.fetch(new Request(ORIGIN + path, init) as never, changed as never, createExecutionContext());
		const before = { headers: { Authorization: `Bearer ${key}` } };
		// It shares as before, and is kept from the vault.
		expect((await ask("/api/v1/me", before)).status).toBe(200);
		const refused = await ask("/api/v1/vault/places", before);
		expect(refused.status).toBe(401);
		expect(await error(refused)).toBe("linked_before");
		expect((await ask("/api/v1/vault/places", { method: "PUT", ...before, body: JSON.stringify({ baseRev: 1, ...item }) })).status).toBe(401);
		// Linked with the new one, it finds nothing there, and writes the first revision of it.
		const again = await (await ask("/api/v1/devices", { method: "POST", body: JSON.stringify({ proof: WRONG, name: "Phone" }) })).json<{ key: string }>();
		const after = { headers: { Authorization: `Bearer ${again.key}` } };
		expect(await (await ask("/api/v1/vault", after)).json()).toEqual({ items: {} });
		expect((await ask("/api/v1/vault/places", after)).status).toBe(404);
		expect(await (await ask("/api/v1/vault/places", { method: "PUT", ...after, body: JSON.stringify({ baseRev: 0, ...item }) })).json()).toEqual({ rev: 1 });
	});
});

describe("before a password is chosen", () => {
	it("nobody comes in", async () => {
		const worker = (await import("../../src/index.ts")).default;
		const { createExecutionContext } = await import("cloudflare:test");
		const ask = (path: string, init?: RequestInit) => worker.fetch(new Request(ORIGIN + path, init) as never, { ...env, PASSWORD: "" } as never, createExecutionContext());
		expect((await ask("/api/v1/account")).status).toBe(503);
		expect((await ask("/api/v1/session", { method: "POST", headers: own, body: JSON.stringify({ proof }) })).status).toBe(503);
		expect((await ask("/api/v1/devices", { method: "POST", body: JSON.stringify({ proof, name: "x" }) })).status).toBe(503);
	});
});
