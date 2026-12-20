import { createExecutionContext, runDurableObjectAlarm, runInDurableObject } from "cloudflare:test";
import { env, exports } from "cloudflare:workers";
import { describe, expect, it, vi } from "vite-plus/test";
import worker from "../../src/index.ts";
import { Registry } from "../../src/registry.ts";
import { IDLE_LIMIT_MS, Share } from "../../src/share.ts";
import { encryptUpdate, newToken, toBase64Url } from "../../shared/protocol.ts";
import {
	ADMIN_KEY,
	DAY,
	MINUTE,
	ORIGIN,
	addMember,
	call,
	createShare,
	listed,
	prepareShare,
	publish,
	putShare,
	upgrade,
	viewers,
	watch,
} from "./helpers.ts";

/** Everything a share's object has stored. */
function storage(shareId: string) {
	return runInDurableObject(exports.Share.getByName(shareId), async (_share, state) => ({
		keys: [...state.storage.kv.list()].map(([key]) => key),
		alarm: await state.storage.getAlarm(),
		tables: state.storage.sql.exec("SELECT name FROM sqlite_master").toArray().length,
	}));
}

const NOTHING = { keys: [], alarm: null, tables: 0 };

async function error(response: Response): Promise<string> {
	return (await response.json<{ error: string }>()).error;
}

describe("the admin API", () => {
	it("is closed without the admin key", async () => {
		for (const bearer of [undefined, "wrong-key", (await addMember()).key]) {
			for (const [method, path] of [
				["GET", "/api/v1/admin/members"],
				["POST", "/api/v1/admin/members"],
				["DELETE", "/api/v1/admin/members/AAAAAAAAAAA"],
			] as const) {
				const response = await call(method, path, {
					bearer,
					json: method === "POST" ? { name: "Mallory" } : undefined,
				});
				expect(response.status, `${method} with ${bearer}`).toBe(401);
				expect(await error(response)).toBe("unauthorized");
			}
		}
	});

	it("fails closed when no admin key is configured", async () => {
		for (const adminKey of ["", undefined]) {
			const response = await worker.fetch(
				new Request(`${ORIGIN}/api/v1/admin/members`, { headers: { Authorization: "Bearer x" } }) as never,
				{ ...env, ADMIN_KEY: adminKey as string },
				createExecutionContext(),
			);
			expect(response.status).toBe(503);
			expect(await error(response)).toBe("admin_key_not_configured");
		}
	});

	it("creates members and shows their key once", async () => {
		const before = Date.now();
		const response = await call("POST", "/api/v1/admin/members", {
			bearer: ADMIN_KEY,
			json: { name: "  Zoé  " },
		});
		expect(response.status).toBe(201);
		expect(response.headers.get("Cache-Control")).toBe("no-store");
		const member = await response.json<Record<string, unknown>>();
		expect(Object.keys(member).sort()).toEqual(["createdAt", "id", "key", "name"]);
		expect(member.name).toBe("Zoé");
		expect(member.id).toMatch(/^[A-Za-z0-9_-]{11}$/);
		expect(member.key).toMatch(/^[A-Za-z0-9_-]{43}$/);
		expect(member.createdAt).toBeGreaterThanOrEqual(before);

		const list = await call("GET", "/api/v1/admin/members", { bearer: ADMIN_KEY });
		expect(list.status).toBe(200);
		const text = await list.text();
		expect(text).not.toContain(member.key as string);
		const entry = (JSON.parse(text) as { members: Array<Record<string, unknown>> }).members.find(
			(m) => m.id === member.id,
		);
		expect(entry).toEqual({
			id: member.id,
			name: "Zoé",
			createdAt: member.createdAt,
			revokedAt: null,
			lastUsedAt: null,
			activeShares: 0,
			owner: false,
		});
	});

	it("rejects names it cannot keep", async () => {
		for (const json of [
			{},
			{ name: "" },
			{ name: "   " },
			{ name: 7 },
			{ name: "x".repeat(41) },
			{ name: "line\nbreak" },
			"name",
			null,
		]) {
			const response = await call("POST", "/api/v1/admin/members", { bearer: ADMIN_KEY, json });
			expect(response.status, JSON.stringify(json)).toBe(400);
			expect(await error(response)).toBe("invalid_name");
		}
		expect(
			(
				await call("POST", "/api/v1/admin/members", {
					bearer: ADMIN_KEY,
					json: { name: "é".repeat(40) },
				})
			).status,
		).toBe(201);
		const garbage = await call("POST", "/api/v1/admin/members", {
			bearer: ADMIN_KEY,
			body: "{name",
		});
		expect(garbage.status).toBe(400);
		expect(await error(garbage)).toBe("invalid_json");
	});

	it("revokes members, as often as asked", async () => {
		const member = await addMember("Leaving");
		const first = await call("DELETE", `/api/v1/admin/members/${member.id}`, { bearer: ADMIN_KEY });
		expect(first.status).toBe(200);
		expect(await first.json()).toEqual({ revoked: true, endedShares: 0 });
		const revokedAt = (await listed(member.id)).revokedAt;
		expect(revokedAt).toBeGreaterThanOrEqual(member.createdAt);

		const again = await call("DELETE", `/api/v1/admin/members/${member.id}`, { bearer: ADMIN_KEY });
		expect(again.status).toBe(200);
		expect(await again.json()).toEqual({ revoked: true, endedShares: 0 });
		expect((await listed(member.id)).revokedAt).toBe(revokedAt);

		const unknown = await call("DELETE", "/api/v1/admin/members/AAAAAAAAAAA", {
			bearer: ADMIN_KEY,
		});
		expect(unknown.status).toBe(404);
	});
});

describe("member keys", () => {
	it("identify a member", async () => {
		const member = await addMember("Ada");
		const response = await call("GET", "/api/v1/me", { bearer: member.key });
		expect(response.status).toBe(200);
		expect(await response.json()).toEqual({ name: "Ada", maxShareMs: 7 * DAY, maxActiveShares: 5, live: "/live" });
		expect((await listed(member.id)).lastUsedAt).toBeGreaterThanOrEqual(member.createdAt);
	});

	it("are refused when unknown, malformed or missing", async () => {
		for (const bearer of [undefined, newToken(), "short", ADMIN_KEY]) {
			const response = await call("GET", "/api/v1/me", { bearer });
			expect(response.status, String(bearer)).toBe(401);
		}
	});

	it("stop working once revoked", async () => {
		const member = await addMember("Revoked");
		await call("DELETE", `/api/v1/admin/members/${member.id}`, { bearer: ADMIN_KEY });
		expect((await call("GET", "/api/v1/me", { bearer: member.key })).status).toBe(401);
		const share = await prepareShare();
		expect((await putShare(member.key, share)).status).toBe(401);
		expect(await storage(share.id)).toEqual(NOTHING);
	});
});

describe("creating a share", () => {
	it("answers 201 and keeps only the hash of the write token", async () => {
		const member = await addMember();
		const share = await prepareShare(15 * MINUTE);
		const before = Date.now();
		const response = await putShare(member.key, share);
		expect(response.status).toBe(201);
		expect(response.headers.get("Cache-Control")).toBe("no-store");
		const body = await response.json<{ id: string; createdAt: number; expiresAt: number }>();
		expect(body.id).toBe(share.id);
		expect(body.expiresAt).toBe(share.expiresAt);
		expect(body.createdAt).toBeGreaterThanOrEqual(before);
		expect(await storage(share.id)).toMatchObject({ keys: ["meta"], alarm: share.expiresAt });
		const stored = await runInDurableObject(exports.Share.getByName(share.id), (_s, state) =>
			JSON.stringify(state.storage.kv.get("meta")),
		);
		expect(stored).toContain(share.writeTokenHash);
		expect(stored).not.toContain(share.writeToken);
		expect((await listed(member.id)).activeShares).toBe(1);
	});

	it("needs a member key, whatever else is wrong", async () => {
		const share = await prepareShare();
		for (const bearer of [undefined, newToken(), ADMIN_KEY, share.writeToken]) {
			expect((await putShare(bearer, share)).status, String(bearer)).toBe(401);
			expect((await putShare(bearer, share, { nonsense: true })).status, String(bearer)).toBe(401);
		}
		expect(await storage(share.id)).toEqual(NOTHING);
	});

	it("rejects malformed requests from members", async () => {
		const member = await addMember();
		const share = await prepareShare();
		const now = Date.now();
		const bad = [
			{},
			{ writeTokenHash: share.writeTokenHash },
			{ writeTokenHash: share.writeTokenHash, expiresAt: now - 1000 },
			{ writeTokenHash: share.writeTokenHash, expiresAt: now + 7 * DAY + 2 * MINUTE },
			{ writeTokenHash: share.writeTokenHash, expiresAt: now + 1000.5 },
			{ writeTokenHash: share.writeTokenHash, expiresAt: String(now + MINUTE) },
			{ writeTokenHash: "too-short", expiresAt: now + MINUTE },
			{ writeTokenHash: share.writeToken + "=", expiresAt: now + MINUTE },
			[],
		];
		for (const body of bad) {
			const response = await putShare(member.key, share, body);
			expect(response.status, JSON.stringify(body)).toBe(400);
			expect(await error(response)).toBe("invalid_share");
		}
		const garbage = await call("PUT", `/api/v1/shares/${share.id}`, {
			bearer: member.key,
			body: "not json",
		});
		expect(garbage.status).toBe(400);
		expect(await error(garbage)).toBe("invalid_json");
		const wrongId = await call("PUT", "/api/v1/shares/short", {
			bearer: member.key,
			json: { writeTokenHash: share.writeTokenHash, expiresAt: now + MINUTE },
		});
		expect(wrongId.status).toBe(400);
		expect(await error(wrongId)).toBe("invalid_id");
		expect(await storage(share.id)).toEqual(NOTHING);
		expect((await listed(member.id)).activeShares).toBe(0);
	});

	it("accepts seven days, and a phone clock that runs a little ahead", async () => {
		const member = await addMember();
		const share = await prepareShare(7 * DAY + 30_000);
		expect((await putShare(member.key, share)).status).toBe(201);
	});

	it("answers a retry like the first request, and refuses another token for the same id", async () => {
		const member = await addMember();
		const share = await prepareShare();
		const first = await putShare(member.key, share);
		expect(first.status).toBe(201);
		const created = await first.json();

		const retry = await putShare(member.key, share, {
			writeTokenHash: share.writeTokenHash,
			expiresAt: share.expiresAt + MINUTE,
		});
		expect(retry.status).toBe(200);
		expect(await retry.json()).toEqual(created);
		expect((await listed(member.id)).activeShares).toBe(1);

		const other = await prepareShare();
		const stolen = await putShare(member.key, share, {
			writeTokenHash: other.writeTokenHash,
			expiresAt: share.expiresAt,
		});
		expect(stolen.status).toBe(409);
		expect(await error(stolen)).toBe("share_exists");

		const stranger = await addMember("Stranger");
		expect((await putShare(stranger.key, share)).status).toBe(409);
		expect((await listed(stranger.id)).activeShares).toBe(0);
		// The share is untouched.
		expect((await publish(share, 1)).status).toBe(200);
	});

	it("allows five live shares per member", async () => {
		const member = await addMember("Busy");
		const shares = [];
		for (let i = 0; i < 5; i++) {
			shares.push(await createShare(member.key));
		}
		expect((await listed(member.id)).activeShares).toBe(5);
		const sixth = await prepareShare();
		const refused = await putShare(member.key, sixth);
		expect(refused.status).toBe(429);
		expect(await error(refused)).toBe("too_many_shares");
		expect(await storage(sixth.id)).toEqual(NOTHING);
		// A retry of an existing share is not a sixth one.
		expect((await putShare(member.key, shares[0]!)).status).toBe(200);
		// Other members are not affected.
		await createShare((await addMember("Other")).key);

		expect(
			(await call("DELETE", `/api/v1/shares/${shares[0]!.id}`, { bearer: shares[0]!.writeToken }))
				.status,
		).toBe(204);
		expect((await listed(member.id)).activeShares).toBe(4);
		expect((await putShare(member.key, sixth)).status).toBe(201);
	});
});

describe("publishing positions", () => {
	it("stores the newest sealed position and says who is watching", async () => {
		const member = await addMember();
		const share = await createShare(member.key);
		const before = Date.now();
		const response = await publish(share, 1);
		expect(response.status).toBe(200);
		expect(await response.json()).toEqual({ viewers: 0, expiresAt: share.expiresAt });

		const snapshot = await call("GET", `/api/v1/shares/${share.id}`);
		expect(snapshot.status).toBe(200);
		expect(snapshot.headers.get("Cache-Control")).toBe("no-store");
		const body = await snapshot.json<Record<string, any>>();
		expect(Object.keys(body).sort()).toEqual([
			"createdAt",
			"expiresAt",
			"id",
			"serverTime",
			"update",
			"viewers",
		]);
		expect(body).toMatchObject({ id: share.id, expiresAt: share.expiresAt, viewers: 0 });
		expect(body.serverTime).toBeGreaterThanOrEqual(before);
		expect(Object.keys(body.update).sort()).toEqual(["ct", "iv", "receivedAt", "seq"]);
		expect(body.update.seq).toBe(1);
		expect(body.update.receivedAt).toBeGreaterThanOrEqual(before);
	});

	it("needs the write token of that share", async () => {
		const member = await addMember();
		const share = await createShare(member.key);
		const other = await createShare(member.key);
		const sealed = await encryptUpdate(share.key, share.id, { v: 1, seq: 1, t: 1, lat: 0, lon: 0 });
		for (const bearer of [
			undefined,
			"short",
			newToken(),
			other.writeToken,
			member.key,
			ADMIN_KEY,
		]) {
			const response = await call("POST", `/api/v1/shares/${share.id}/updates`, {
				bearer,
				json: { seq: 1, ...sealed },
			});
			expect(response.status, String(bearer)).toBe(401);
		}
		const snapshot = await call("GET", `/api/v1/shares/${share.id}`);
		expect((await snapshot.json<{ update: unknown }>()).update).toBeNull();
	});

	it("answers 404 for a share that does not exist", async () => {
		const ghost = await prepareShare();
		expect((await publish(ghost, 1)).status).toBe(404);
		expect(
			(
				await call("POST", `/api/v1/shares/${ghost.id}/updates`, {
					bearer: ghost.writeToken,
					body: "x".repeat(9000),
				})
			).status,
		).toBe(404);
		expect(await storage(ghost.id)).toEqual(NOTHING);
	});

	it("ignores positions that arrive late", async () => {
		const share = await createShare((await addMember()).key);
		expect((await publish(share, 5)).status).toBe(200);
		const kept = (
			await (await call("GET", `/api/v1/shares/${share.id}`)).json<{ update: { ct: string } }>()
		).update.ct;
		for (const seq of [3, 5, 0]) {
			expect((await publish(share, seq)).status).toBe(200);
		}
		const after = await (
			await call("GET", `/api/v1/shares/${share.id}`)
		).json<{ update: { seq: number; ct: string } }>();
		expect(after.update).toMatchObject({ seq: 5, ct: kept });
		expect((await publish(share, 6)).status).toBe(200);
		expect(
			(await (await call("GET", `/api/v1/shares/${share.id}`)).json<{ update: { seq: number } }>())
				.update.seq,
		).toBe(6);
	});

	it("rejects bodies over 8 KB, but only tells the holder of the token", async () => {
		const share = await createShare((await addMember()).key);
		const path = `/api/v1/shares/${share.id}/updates`;
		const big = JSON.stringify({ seq: 1, iv: "A".repeat(16), ct: "A".repeat(9000) });
		const refused = await call("POST", path, { bearer: share.writeToken, body: big });
		expect(refused.status).toBe(413);
		expect(await error(refused)).toBe("body_too_large");
		// Without a declared length, the body is cut off while it streams in.
		const stream = new ReadableStream({
			start(controller) {
				controller.enqueue(new TextEncoder().encode(big.slice(0, 5000)));
				controller.enqueue(new TextEncoder().encode(big.slice(5000)));
				controller.close();
			},
		});
		expect((await call("POST", path, { bearer: share.writeToken, body: stream })).status).toBe(413);
		expect((await call("POST", path, { bearer: newToken(), body: big })).status).toBe(401);
	});

	it("rejects updates that are not sealed positions", async () => {
		const share = await createShare((await addMember()).key);
		const path = `/api/v1/shares/${share.id}/updates`;
		const iv = "A".repeat(16);
		const ct = "A".repeat(40);
		const bad = [
			{},
			{ seq: -1, iv, ct },
			{ seq: 1.5, iv, ct },
			{ seq: "1", iv, ct },
			{ seq: 1, iv: "A".repeat(15), ct },
			{ seq: 1, iv: "A".repeat(15) + "=", ct },
			{ seq: 1, iv, ct: "A".repeat(22) },
			{ seq: 1, iv, ct: "A".repeat(41) },
			{ seq: 1, iv, ct: "A".repeat(39) + "+" },
			{ seq: 1, iv, ct: toBase64Url(new Uint8Array(4097)) },
			{ seq: 1, iv },
			[1, iv, ct],
		];
		for (const json of bad) {
			const response = await call("POST", path, { bearer: share.writeToken, json });
			expect(response.status, JSON.stringify(json).slice(0, 80)).toBe(400);
			expect(await error(response)).toBe("invalid_update");
		}
		expect((await call("POST", path, { bearer: newToken(), json: {} })).status).toBe(401);
		const garbage = await call("POST", path, { bearer: share.writeToken, body: "{" });
		expect(await error(garbage)).toBe("invalid_json");
		// The largest ciphertext that is allowed.
		expect(
			(
				await call("POST", path, {
					bearer: share.writeToken,
					json: { seq: 1, iv, ct: toBase64Url(new Uint8Array(4096)) },
				})
			).status,
		).toBe(200);
	});
});

describe("viewers", () => {
	it("see a share that has no position yet", async () => {
		const share = await createShare((await addMember()).key);
		const snapshot = await (
			await call("GET", `/api/v1/shares/${share.id}`)
		).json<Record<string, unknown>>();
		expect(snapshot).toMatchObject({
			id: share.id,
			update: null,
			viewers: 0,
			expiresAt: share.expiresAt,
		});
	});

	it("learn nothing about an id that is not a live share, and leave no trace there", async () => {
		const ghost = await prepareShare();
		const snapshot = await call("GET", `/api/v1/shares/${ghost.id}`);
		expect(snapshot.status).toBe(404);
		expect(await snapshot.json()).toEqual({ error: "not_found" });
		const socket = await upgrade(ghost.id);
		expect(socket.status).toBe(404);
		expect(socket.webSocket).toBeNull();
		expect(
			(await call("DELETE", `/api/v1/shares/${ghost.id}`, { bearer: ghost.writeToken })).status,
		).toBe(404);
		expect(await storage(ghost.id)).toEqual(NOTHING);
	});

	it("get the last position on connecting, then every new one", async () => {
		const share = await createShare((await addMember()).key);
		const early = await watch(share.id);
		const before = Date.now();
		const hello = await early.nextJson();
		expect(Object.keys(hello).sort()).toEqual(["expiresAt", "serverTime", "type", "update"]);
		expect(hello).toMatchObject({ type: "hello", expiresAt: share.expiresAt, update: null });
		expect(hello.serverTime).toBeGreaterThanOrEqual(before - 1000);

		expect(await (await publish(share, 1)).json()).toMatchObject({ viewers: 1 });
		const first = await early.nextJson();
		expect(first.type).toBe("update");
		expect(Object.keys(first.update).sort()).toEqual(["ct", "iv", "receivedAt", "seq"]);
		expect(first.update.seq).toBe(1);

		const late = await watch(share.id);
		expect(await late.nextJson()).toMatchObject({ type: "hello", update: first.update });

		expect(await (await publish(share, 2)).json()).toMatchObject({ viewers: 2 });
		expect((await early.nextJson()).update.seq).toBe(2);
		expect((await late.nextJson()).update.seq).toBe(2);
		// A late position reaches nobody.
		await publish(share, 1);
		await publish(share, 3);
		expect((await early.nextJson()).update.seq).toBe(3);

		late.close();
		await viewers(share.id, 1);
		expect(await (await publish(share, 4)).json()).toMatchObject({ viewers: 1 });
		early.close();
	});

	it("are kept alive by ping and dropped when they talk", async () => {
		const share = await createShare((await addMember()).key);
		const socket = await watch(share.id);
		await socket.next();
		socket.send("ping");
		expect(await socket.next()).toBe("pong");
		socket.send("hello?");
		expect((await socket.closure()).code).toBe(1008);
	});

	it("must ask for a WebSocket on the socket path", async () => {
		const share = await createShare((await addMember()).key);
		const response = await call("GET", `/api/v1/shares/${share.id}/ws`);
		expect(response.status).toBe(426);
		expect(response.headers.get("Upgrade")).toBe("websocket");
	});

	it("are limited to fifty per share", async () => {
		const share = await createShare((await addMember()).key);
		const sockets = [];
		for (let i = 0; i < 50; i++) {
			sockets.push(await watch(share.id));
		}
		const refused = await upgrade(share.id);
		expect(refused.status).toBe(429);
		expect(await error(refused)).toBe("too_many_viewers");
		expect(await (await publish(share, 1)).json()).toMatchObject({ viewers: 50 });
		sockets[0]!.close();
		await viewers(share.id, 49);
		const admitted = await watch(share.id);
		for (const socket of [...sockets, admitted]) {
			socket.close();
		}
	});
});

describe("the end of a share", () => {
	it("comes when its owner stops it: viewers are told and nothing is kept", async () => {
		const member = await addMember();
		const share = await createShare(member.key);
		await publish(share, 1);
		const socket = await watch(share.id);
		await socket.next();

		expect(
			(await call("DELETE", `/api/v1/shares/${share.id}`, { bearer: newToken() })).status,
		).toBe(401);
		expect((await call("DELETE", `/api/v1/shares/${share.id}`)).status).toBe(401);
		expect(
			(await call("DELETE", `/api/v1/shares/${share.id}`, { bearer: member.key })).status,
		).toBe(401);
		expect((await listed(member.id)).activeShares).toBe(1);

		const ended = await call("DELETE", `/api/v1/shares/${share.id}`, { bearer: share.writeToken });
		expect(ended.status).toBe(204);
		expect(await ended.text()).toBe("");
		expect(await socket.nextJson()).toEqual({ type: "ended", reason: "stopped" });
		expect(await socket.closure()).toEqual({ code: 1000, reason: "stopped" });

		expect(await storage(share.id)).toEqual(NOTHING);
		expect((await listed(member.id)).activeShares).toBe(0);
		expect((await call("GET", `/api/v1/shares/${share.id}`)).status).toBe(404);
		expect((await upgrade(share.id)).status).toBe(404);
		expect((await publish(share, 2)).status).toBe(404);
		expect(
			(await call("DELETE", `/api/v1/shares/${share.id}`, { bearer: share.writeToken })).status,
		).toBe(404);
	});

	it("comes by itself when the alarm rings", async () => {
		const member = await addMember();
		const share = await createShare(member.key);
		await publish(share, 1);
		const socket = await watch(share.id);
		await socket.next();
		expect((await listed(member.id)).activeShares).toBe(1);

		expect(await runDurableObjectAlarm(exports.Share.getByName(share.id))).toBe(true);
		expect(await socket.nextJson()).toEqual({ type: "ended", reason: "expired" });
		expect(await socket.closure()).toEqual({ code: 1000, reason: "expired" });
		expect(await storage(share.id)).toEqual(NOTHING);
		expect((await listed(member.id)).activeShares).toBe(0);
		expect((await call("GET", `/api/v1/shares/${share.id}`)).status).toBe(404);
		expect((await publish(share, 2)).status).toBe(404);
		expect(await runDurableObjectAlarm(exports.Share.getByName(share.id))).toBe(false);
	});

	it("is not outlived by a share whose alarm is late", async () => {
		const member = await addMember();
		const share = await createShare(member.key);
		await publish(share, 1);
		const socket = await watch(share.id);
		await socket.next();
		// The expiry time has passed and the alarm has not rung yet.
		const now = vi.spyOn(Date, "now").mockReturnValue(share.expiresAt);
		try {
			expect((await call("GET", `/api/v1/shares/${share.id}`)).status).toBe(404);
		} finally {
			now.mockRestore();
		}
		expect(await socket.nextJson()).toEqual({ type: "ended", reason: "expired" });
		expect(await storage(share.id)).toEqual(NOTHING);
		expect((await listed(member.id)).activeShares).toBe(0);
		expect((await publish(share, 2)).status).toBe(404);
	});

	it("comes for every share of a member who is revoked", async () => {
		const member = await addMember("Revoked with shares");
		const bystander = await createShare((await addMember("Bystander")).key);
		const shares = [await createShare(member.key), await createShare(member.key)];
		const sockets = [];
		for (const share of shares) {
			await publish(share, 1);
			const socket = await watch(share.id);
			await socket.next();
			sockets.push(socket);
		}

		const response = await call("DELETE", `/api/v1/admin/members/${member.id}`, {
			bearer: ADMIN_KEY,
		});
		expect(response.status).toBe(200);
		expect(await response.json()).toEqual({ revoked: true, endedShares: 2 });
		for (const socket of sockets) {
			expect(await socket.nextJson()).toEqual({ type: "ended", reason: "stopped" });
			expect((await socket.closure()).code).toBe(1000);
		}
		for (const share of shares) {
			expect(await storage(share.id)).toEqual(NOTHING);
			expect((await call("GET", `/api/v1/shares/${share.id}`)).status).toBe(404);
			expect((await publish(share, 2)).status).toBe(404);
		}
		expect(await listed(member.id)).toMatchObject({ activeShares: 0 });
		expect((await putShare(member.key, await prepareShare())).status).toBe(401);
		// Nobody else is affected.
		expect((await publish(bystander, 1)).status).toBe(200);
	});
});

describe("when one object cannot reach the other", () => {
	it("a share still ends, and the registry forgets it at its expiry", async () => {
		const member = await addMember();
		const share = await createShare(member.key);
		const socket = await watch(share.id);
		await socket.next();
		const forget = vi.spyOn(Registry.prototype, "forgetShare").mockImplementation(() => {
			throw new Error("registry unavailable (simulated by this test)");
		});
		try {
			expect(
				(await call("DELETE", `/api/v1/shares/${share.id}`, { bearer: share.writeToken })).status,
			).toBe(204);
			expect(forget).toHaveBeenCalledWith(share.id);
		} finally {
			forget.mockRestore();
		}
		expect(await socket.nextJson()).toEqual({ type: "ended", reason: "stopped" });
		expect(await storage(share.id)).toEqual(NOTHING);
		expect((await call("GET", `/api/v1/shares/${share.id}`)).status).toBe(404);
		// The row is stale until the share's expiry time, then stops counting.
		expect((await listed(member.id)).activeShares).toBe(1);
		const now = vi.spyOn(Date, "now").mockReturnValue(share.expiresAt + 1);
		try {
			expect((await listed(member.id)).activeShares).toBe(0);
		} finally {
			now.mockRestore();
		}
	});

	it("a revocation reports the shares it could not end, and ends them when repeated", async () => {
		const member = await addMember();
		const share = await createShare(member.key);
		const revoke = vi.spyOn(Share.prototype, "revoke").mockImplementation(() => {
			throw new Error("share unavailable (simulated by this test)");
		});
		try {
			const response = await call("DELETE", `/api/v1/admin/members/${member.id}`, {
				bearer: ADMIN_KEY,
			});
			expect(response.status).toBe(200);
			expect(await response.json()).toEqual({ revoked: true, endedShares: 0, failedShares: 1 });
		} finally {
			revoke.mockRestore();
		}
		// The key is dead at once; the share it could not end is still recorded.
		expect((await call("GET", "/api/v1/me", { bearer: member.key })).status).toBe(401);
		expect((await call("GET", `/api/v1/shares/${share.id}`)).status).toBe(200);
		expect((await listed(member.id)).activeShares).toBe(1);

		const again = await call("DELETE", `/api/v1/admin/members/${member.id}`, { bearer: ADMIN_KEY });
		expect(await again.json()).toEqual({ revoked: true, endedShares: 1 });
		expect((await call("GET", `/api/v1/shares/${share.id}`)).status).toBe(404);
		expect((await listed(member.id)).activeShares).toBe(0);
	});
});

describe("routing", () => {
	it("answers 404 for what is not part of the API", async () => {
		for (const path of [
			"/api",
			"/api/",
			"/api/v1",
			"/api/v2/me",
			"/api/v1/nothing",
			"/api/v1/me/",
			"/api/v1/me/x",
			"/api/v1/shares",
			"/api/v1/shares/",
			"/api/v1/admin",
			"/api/v1/admin/members/",
			"/api/v1/admin/members/a/b",
		]) {
			const response = await call("GET", path, { bearer: ADMIN_KEY });
			expect(response.status, path).toBe(404);
			expect(await response.json(), path).toEqual({ error: "not_found" });
		}
		const share = await prepareShare();
		for (const path of [
			`/api/v1/shares/${share.id}/other`,
			`/api/v1/shares/${share.id}/updates/x`,
			`/api/v1/shares/${share.id}/`,
		]) {
			expect((await call("GET", path)).status, path).toBe(404);
		}
	});

	it("answers 405 for the wrong method and 400 for an id that cannot be one", async () => {
		const share = await prepareShare();
		const cases: Array<[string, string, string]> = [
			["POST", "/api/v1/me", "GET"],
			["PUT", "/api/v1/admin/members", "GET, POST"],
			["GET", "/api/v1/admin/members/AAAAAAAAAAA", "DELETE"],
			["POST", `/api/v1/shares/${share.id}`, "GET, PUT, DELETE"],
			["GET", `/api/v1/shares/${share.id}/updates`, "POST"],
			["POST", `/api/v1/shares/${share.id}/ws`, "GET"],
			["OPTIONS", `/api/v1/shares/${share.id}`, "GET, PUT, DELETE"],
		];
		for (const [method, path, allow] of cases) {
			const response = await call(method, path);
			expect(response.status, `${method} ${path}`).toBe(405);
			expect(response.headers.get("Allow")).toBe(allow);
			expect(await error(response)).toBe("method_not_allowed");
		}
		for (const id of ["short", "A".repeat(23), "A".repeat(21) + "!", "A".repeat(21) + "="]) {
			const response = await call("GET", `/api/v1/shares/${id}`);
			expect(response.status, id).toBe(400);
			expect(await error(response)).toBe("invalid_id");
		}
	});

	it("marks API answers as not to be cached, indexed or sniffed", async () => {
		const response = await call("GET", "/api/v1/me");
		expect(response.headers.get("Content-Type")).toBe("application/json; charset=utf-8");
		expect(response.headers.get("Cache-Control")).toBe("no-store");
		expect(response.headers.get("X-Content-Type-Options")).toBe("nosniff");
		expect(response.headers.get("X-Robots-Tag")).toBe("noindex, nofollow");
		expect(response.headers.get("Referrer-Policy")).toBe("no-referrer");
	});
});

describe("a share without an end", () => {
	async function createEndless(memberKey: string) {
		const share = await prepareShare();
		const response = await putShare(memberKey, share, {
			writeTokenHash: share.writeTokenHash,
			expiresAt: null,
		});
		return { share, response };
	}

	it("is created with no end and outlives the seven days of the others", async () => {
		const member = await addMember("Always");
		const { share, response } = await createEndless(member.key);
		expect(response.status).toBe(201);
		expect(await response.json()).toMatchObject({ id: share.id, expiresAt: null });
		// Its alarm is the day it would be given up for silence, not an end.
		const stored = await storage(share.id);
		expect(stored.keys).toEqual(["meta"]);
		expect(stored.alarm! - Date.now()).toBeGreaterThan(IDLE_LIMIT_MS - MINUTE);

		const published = await publish(share, 1);
		expect(published.status).toBe(200);
		expect(await published.json()).toEqual({ viewers: 0, expiresAt: null });

		const later = vi.spyOn(Date, "now").mockReturnValue(Date.now() + 8 * DAY);
		try {
			const snapshot = await call("GET", `/api/v1/shares/${share.id}`);
			expect(snapshot.status).toBe(200);
			expect(await snapshot.json()).toMatchObject({ id: share.id, expiresAt: null });
			expect((await listed(member.id)).activeShares).toBe(1);
		} finally {
			later.mockRestore();
		}
	});

	it("answers a repeated creation like the first, and refuses another token", async () => {
		const member = await addMember();
		const { share } = await createEndless(member.key);
		const again = await putShare(member.key, share, {
			writeTokenHash: share.writeTokenHash,
			expiresAt: null,
		});
		expect(again.status).toBe(200);
		expect(await again.json()).toMatchObject({ id: share.id, expiresAt: null });
		const other = await putShare(member.key, share, {
			writeTokenHash: (await prepareShare()).writeTokenHash,
			expiresAt: null,
		});
		expect(other.status).toBe(409);
	});

	it("tells its viewers it has no end, and stops like any other", async () => {
		const member = await addMember();
		const { share } = await createEndless(member.key);
		await publish(share, 1);
		const socket = await watch(share.id);
		expect(await socket.nextJson()).toMatchObject({ type: "hello", expiresAt: null });

		const stopped = await call("DELETE", `/api/v1/shares/${share.id}`, {
			bearer: share.writeToken,
		});
		expect(stopped.status).toBe(204);
		expect(await socket.nextJson()).toEqual({ type: "ended", reason: "stopped" });
		expect(await storage(share.id)).toEqual(NOTHING);
		expect((await listed(member.id)).activeShares).toBe(0);
	});

	it("is given up when its phone has been silent for thirty days", async () => {
		const member = await addMember();
		const { share } = await createEndless(member.key);
		await publish(share, 1);
		const socket = await watch(share.id);
		await socket.next();

		expect(await runDurableObjectAlarm(exports.Share.getByName(share.id))).toBe(true);
		expect(await socket.nextJson()).toEqual({ type: "ended", reason: "expired" });
		expect(await storage(share.id)).toEqual(NOTHING);
		expect((await listed(member.id)).activeShares).toBe(0);
		expect((await publish(share, 2)).status).toBe(404);
	});

	it("pushes that day back while the phone publishes, at most once a day", async () => {
		const member = await addMember();
		const { share } = await createEndless(member.key);
		const created = Date.now();
		const first = (await storage(share.id)).alarm!;

		// An hour later: the alarm is where it was.
		let now = vi.spyOn(Date, "now").mockReturnValue(created + 60 * MINUTE);
		try {
			expect((await publish(share, 1)).status).toBe(200);
		} finally {
			now.mockRestore();
		}
		expect((await storage(share.id)).alarm).toBe(first);

		// Two days later: thirty days from then.
		now = vi.spyOn(Date, "now").mockReturnValue(created + 2 * DAY);
		try {
			expect((await publish(share, 2)).status).toBe(200);
		} finally {
			now.mockRestore();
		}
		expect((await storage(share.id)).alarm).toBe(created + 2 * DAY + IDLE_LIMIT_MS);
	});

	it("counts among the five shares of its member", async () => {
		const member = await addMember();
		for (let i = 0; i < 5; i++) {
			expect((await createEndless(member.key)).response.status).toBe(201);
		}
		const sixth = await createEndless(member.key);
		expect(sixth.response.status).toBe(429);
		expect(await error(sixth.response)).toBe("too_many_shares");
	});
});

describe("a site of one's own", () => {
	it("pairs no browser with a phone by a code: its password does that", async () => {
		const id = "8G1iX0I6r0Jx3K4Ty14k2A";
		const token = "A".repeat(43);
		const sealed = { iv: "A".repeat(16), ct: "A".repeat(40) };
		const asked: [string, string, unknown?][] = [
			["PUT", `/api/v1/pairings/${id}`, { tokenHash: token }],
			["GET", `/api/v1/pairings/${id}`],
			["POST", `/api/v1/pairings/${id}/phone`, { key: "A".repeat(87), tokenHash: token, hello: sealed }],
			["GET", `/api/v1/pairings/${id}/items/places`],
			["PUT", `/api/v1/pairings/${id}/items/places`, { baseRev: 0, ...sealed }],
			["POST", `/api/v1/pairings/${id}/sent`, sealed],
			["DELETE", `/api/v1/pairings/${id}`],
		];
		for (const [method, path, json] of asked) {
			const response = await call(method, path, { bearer: token, ...(json ? { json } : {}) });
			expect(response.status, `${method} ${path}`).toBe(404);
			expect(await error(response), `${method} ${path}`).toBe("not_found");
		}
		// And nothing of it was kept.
		expect(await runInDurableObject(exports.Pairings.getByName("pairings"), (_all, state) => state.storage.sql.exec<{ n: number }>("SELECT COUNT(*) AS n FROM pairings").one().n)).toBe(0);
	});
});
