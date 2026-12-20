import { DurableObject } from "cloudflare:workers";
import { site } from "../shared/site.ts";
import { MAX_ITEM_BYTES } from "./account.ts";
import { bearerToken, fail, json, noContent, readJson } from "./http.ts";
import { hashToken, log, randomBase64Url, sameHash, short } from "./util.ts";

/**
 * A browser and a phone that found each other by a code on a screen (CONTRACT.md, "A browser and a phone"). A public
 * site knows nobody, so the two are known by what they made themselves: an id that comes from the code, and a token
 * each, kept here as its hash. What they keep for each other is sealed with a key this server never has.
 */

/** How long a code waits for a phone to read it. */
export const OFFER_MS = 10 * 60_000;
/** A pairing nobody used for this long is forgotten, with what it kept. */
export const IDLE_MS = 90 * 24 * 3_600_000;
/**
 * How long a phone that read a code is waited for by its browser. The browser says its name once the person has typed
 * there the digits their phone shows: until then the two share nothing, and a pairing left at that is forgotten.
 */
export const UNSURE_MS = 3_600_000;
/** What a browser sent and the phone has not taken yet: so many, for so long. */
export const MAX_SENT = 10;
export const SENT_MS = 7 * 24 * 3_600_000;
export const MAX_SENT_BYTES = 24 * 1024;
/** The codes one address may show in a day. A person shows a few; each takes one of the places the site has. */
export const OFFERS_A_DAY = 20;
/** What the two keep for each other: the saved places, and how the browser calls itself. */
const ITEMS = ["places", "browser"];
/** A pairing is written as used at most this often. */
const TOUCH_MS = 3_600_000;
const DAY_MS = 24 * 3_600_000;

const ID = /^[A-Za-z0-9_-]{22}$/;
const TOKEN = /^[A-Za-z0-9_-]{43}$/;
const IV = /^[A-Za-z0-9_-]{16}$/;
/** The phone's half of the agreement: a point of P-256 written whole, 65 bytes (shared/pairing.ts). */
const PHONE_KEY = /^[A-Za-z0-9_-]{87}$/;
const BASE64URL = /^[A-Za-z0-9_-]+$/;
/** AES-GCM's tag and one byte of what it seals. */
const MIN_SEALED_BYTES = 17;
const MAX_HELLO_BYTES = 512;

export interface Sealed {
	iv: string;
	ct: string;
}

export interface PairingState {
	/** The phone's half of the agreement and its first word, once it has read the code. */
	phone: { key: string; hello: Sealed } | null;
	/** Until when the code waits for a phone; null once one has read it. */
	expiresAt: number | null;
	items: Record<string, { rev: number; updatedAt: number }>;
	/** How many things the browser sent that the phone has not taken. */
	sent: number;
}

type Row = { browser: string; phone: string | null; phone_key: string | null; hello_iv: string | null; hello_ct: string | null; created_at: number; used_at: number; sent_n: number };
type Side = "browser" | "phone";

/** Every pairing of the site. A single object (`getByName("pairings")`). */
export class Pairings extends DurableObject<Env> {
	constructor(ctx: DurableObjectState, env: Env) {
		super(ctx, env);
		ctx.storage.sql.exec(`
			CREATE TABLE IF NOT EXISTS pairings (
				id TEXT PRIMARY KEY,
				browser TEXT NOT NULL,
				phone TEXT,
				phone_key TEXT,
				hello_iv TEXT,
				hello_ct TEXT,
				created_at INTEGER NOT NULL,
				used_at INTEGER NOT NULL,
				sent_n INTEGER NOT NULL DEFAULT 0
			);
			CREATE TABLE IF NOT EXISTS items (
				pairing TEXT NOT NULL,
				name TEXT NOT NULL,
				rev INTEGER NOT NULL,
				iv TEXT NOT NULL,
				ct TEXT NOT NULL,
				updated_at INTEGER NOT NULL,
				PRIMARY KEY (pairing, name)
			);
			CREATE TABLE IF NOT EXISTS sent (
				pairing TEXT NOT NULL,
				n INTEGER NOT NULL,
				iv TEXT NOT NULL,
				ct TEXT NOT NULL,
				at INTEGER NOT NULL,
				PRIMARY KEY (pairing, n)
			);
			CREATE TABLE IF NOT EXISTS offers (who TEXT PRIMARY KEY, n INTEGER NOT NULL);
			CREATE TABLE IF NOT EXISTS kept (name TEXT PRIMARY KEY, value TEXT NOT NULL);
		`);
	}

	#drop(id: string): void {
		const sql = this.ctx.storage.sql;
		sql.exec("DELETE FROM pairings WHERE id = ?", id);
		sql.exec("DELETE FROM items WHERE pairing = ?", id);
		sql.exec("DELETE FROM sent WHERE pairing = ?", id);
	}

	/** Forgets what is over: the codes no phone read in time, the pairings left unfinished or that nobody uses, what was sent and never taken. */
	#prune(now: number): void {
		const sql = this.ctx.storage.sql;
		const over = sql.exec<{ id: string }>(
			"SELECT id FROM pairings WHERE (phone IS NULL AND created_at < ?) OR used_at < ? OR (phone IS NOT NULL AND created_at < ? AND NOT EXISTS (SELECT 1 FROM items WHERE items.pairing = pairings.id AND items.name = 'browser'))",
			now - OFFER_MS,
			now - IDLE_MS,
			now - UNSURE_MS,
		);
		for (const { id } of over.toArray()) {
			this.#drop(id);
		}
		sql.exec("DELETE FROM sent WHERE at < ?", now - SENT_MS);
	}

	/** What is over goes whether or not anyone comes, for as long as there is something to forget. */
	override async alarm(): Promise<void> {
		this.#prune(Date.now());
		if (this.ctx.storage.sql.exec<{ n: number }>("SELECT COUNT(*) AS n FROM pairings").one().n > 0) {
			await this.ctx.storage.setAlarm(Date.now() + DAY_MS);
		}
	}

	/**
	 * The number an address goes by for a day, made with a secret of that day. The address itself is not kept, and the
	 * day after its number names no one.
	 */
	async #visitor(address: string, now: number): Promise<string> {
		const sql = this.ctx.storage.sql;
		const day = new Date(now).toISOString().slice(0, 10);
		const [of, kept] = (sql.exec<{ value: string }>("SELECT value FROM kept WHERE name = 'secret'").toArray()[0]?.value ?? "").split(" ");
		let secret = kept;
		if (of !== day || !secret) {
			secret = randomBase64Url(32);
			sql.exec("INSERT INTO kept (name, value) VALUES ('secret', ?) ON CONFLICT (name) DO UPDATE SET value = excluded.value", `${day} ${secret}`);
			sql.exec("DELETE FROM offers");
		}
		return hashToken(`${secret}/${address}`);
	}

	/** A browser shows a code. [most]: how many pairings the site keeps at a time. */
	async offer(id: string, browser: string, address: string, most: number): Promise<{ status: "ok"; expiresAt: number; created: boolean } | { status: "exists" | "too_many" | "full" }> {
		const who = await this.#visitor(address, Date.now());
		// Nothing is waited for from here on: what is counted is what is kept.
		const now = Date.now();
		const sql = this.ctx.storage.sql;
		this.#prune(now);
		const known = sql.exec<Row>("SELECT * FROM pairings WHERE id = ?", id).toArray()[0];
		if (known) {
			return known.phone === null && sameHash(known.browser, browser) ? { status: "ok", expiresAt: known.created_at + OFFER_MS, created: false } : { status: "exists" };
		}
		const shown = sql.exec<{ n: number }>("SELECT n FROM offers WHERE who = ?", who).toArray()[0]?.n ?? 0;
		if (shown >= OFFERS_A_DAY) {
			return { status: "too_many" };
		}
		if (sql.exec<{ n: number }>("SELECT COUNT(*) AS n FROM pairings").one().n >= most) {
			return { status: "full" };
		}
		sql.exec("INSERT INTO offers (who, n) VALUES (?, 1) ON CONFLICT (who) DO UPDATE SET n = n + 1", who);
		sql.exec("INSERT INTO pairings (id, browser, created_at, used_at) VALUES (?, ?, ?, ?)", id, browser, now, now);
		if ((await this.ctx.storage.getAlarm()) === null) {
			await this.ctx.storage.setAlarm(now + DAY_MS);
		}
		return { status: "ok", expiresAt: now + OFFER_MS, created: true };
	}

	/** A phone has read the code: its half of the agreement, what it will be known by, and a word sealed with the key the two now have. */
	join(id: string, phoneKey: string, phone: string, hello: Sealed): "ok" | "none" | "taken" {
		const now = Date.now();
		const sql = this.ctx.storage.sql;
		this.#prune(now);
		const known = sql.exec<Row>("SELECT * FROM pairings WHERE id = ?", id).toArray()[0];
		if (!known) {
			return "none";
		}
		if (known.phone !== null) {
			// Asked again by the same phone, whose first answer was lost on the way.
			return sameHash(known.phone, phone) && known.phone_key === phoneKey ? "ok" : "taken";
		}
		sql.exec("UPDATE pairings SET phone = ?, phone_key = ?, hello_iv = ?, hello_ct = ?, used_at = ? WHERE id = ?", phone, phoneKey, hello.iv, hello.ct, now, id);
		log("pairing_made", { pairing: short(id) });
		return "ok";
	}

	/** Whose token this is: the browser's, the phone's, or no one's. Counts as a use of the pairing. */
	#side(id: string, token: string): { side: Side; row: Row } | null {
		const now = Date.now();
		const sql = this.ctx.storage.sql;
		const row = sql.exec<Row>("SELECT * FROM pairings WHERE id = ?", id).toArray()[0];
		if (!row) {
			return null;
		}
		if ((row.phone === null && row.created_at < now - OFFER_MS) || row.used_at < now - IDLE_MS) {
			this.#drop(id);
			return null;
		}
		const side = sameHash(row.browser, token) ? "browser" : row.phone !== null && sameHash(row.phone, token) ? "phone" : null;
		if (side === null) {
			return null;
		}
		if (now - row.used_at > TOUCH_MS) {
			sql.exec("UPDATE pairings SET used_at = ? WHERE id = ?", now, id);
		}
		return { side, row };
	}

	state(id: string, token: string): PairingState | null {
		const known = this.#side(id, token);
		if (!known) {
			return null;
		}
		const { row } = known;
		const sql = this.ctx.storage.sql;
		const items = sql.exec<{ name: string; rev: number; updated_at: number }>("SELECT name, rev, updated_at FROM items WHERE pairing = ?", id).toArray();
		return {
			phone: row.phone_key === null ? null : { key: row.phone_key, hello: { iv: row.hello_iv ?? "", ct: row.hello_ct ?? "" } },
			expiresAt: row.phone === null ? row.created_at + OFFER_MS : null,
			items: Object.fromEntries(items.map((item) => [item.name, { rev: item.rev, updatedAt: item.updated_at }])),
			sent: sql.exec<{ n: number }>("SELECT COUNT(*) AS n FROM sent WHERE pairing = ? AND at >= ?", id, Date.now() - SENT_MS).one().n,
		};
	}

	item(id: string, token: string, name: string): { rev: number; iv: string; ct: string; updatedAt: number } | "none" | null {
		if (!this.#side(id, token)) {
			return null;
		}
		const row = this.ctx.storage.sql.exec<{ rev: number; iv: string; ct: string; updated_at: number }>("SELECT rev, iv, ct, updated_at FROM items WHERE pairing = ? AND name = ?", id, name).toArray()[0];
		return row ? { rev: row.rev, iv: row.iv, ct: row.ct, updatedAt: row.updated_at } : "none";
	}

	/** Keeps a change made from revision [baseRev]. When the other one wrote since, the change is for its maker to merge. */
	save(id: string, token: string, name: string, baseRev: number, sealed: Sealed): { status: "ok" | "newer"; rev: number } | "waiting" | null {
		const known = this.#side(id, token);
		if (!known) {
			return null;
		}
		if (known.row.phone === null) {
			return "waiting";
		}
		const sql = this.ctx.storage.sql;
		const current = sql.exec<{ rev: number }>("SELECT rev FROM items WHERE pairing = ? AND name = ?", id, name).toArray()[0]?.rev ?? 0;
		if (current !== baseRev) {
			return { status: "newer", rev: current };
		}
		sql.exec(
			"INSERT INTO items (pairing, name, rev, iv, ct, updated_at) VALUES (?, ?, ?, ?, ?, ?) ON CONFLICT (pairing, name) DO UPDATE SET rev = excluded.rev, iv = excluded.iv, ct = excluded.ct, updated_at = excluded.updated_at",
			id,
			name,
			baseRev + 1,
			sealed.iv,
			sealed.ct,
			Date.now(),
		);
		return { status: "ok", rev: baseRev + 1 };
	}

	/** The browser sends the phone a place or a way. Past [MAX_SENT] that wait, the oldest gives way. */
	send(id: string, token: string, sealed: Sealed): number | "waiting" | null {
		const known = this.#side(id, token);
		if (known?.side !== "browser") {
			return null;
		}
		if (known.row.phone === null) {
			return "waiting";
		}
		const sql = this.ctx.storage.sql;
		const n = known.row.sent_n + 1;
		sql.exec("UPDATE pairings SET sent_n = ? WHERE id = ?", n, id);
		sql.exec("INSERT INTO sent (pairing, n, iv, ct, at) VALUES (?, ?, ?, ?, ?)", id, n, sealed.iv, sealed.ct, Date.now());
		sql.exec("DELETE FROM sent WHERE pairing = ? AND n <= ?", id, n - MAX_SENT);
		return n;
	}

	/** What waits for the phone, the oldest first. */
	waiting(id: string, token: string): { n: number; iv: string; ct: string; at: number }[] | null {
		if (this.#side(id, token)?.side !== "phone") {
			return null;
		}
		return this.ctx.storage.sql.exec<{ n: number; iv: string; ct: string; at: number }>("SELECT n, iv, ct, at FROM sent WHERE pairing = ? AND at >= ? ORDER BY n", id, Date.now() - SENT_MS).toArray();
	}

	/** The phone has what was sent, up to [n]. */
	took(id: string, token: string, n: number): boolean {
		if (this.#side(id, token)?.side !== "phone") {
			return false;
		}
		this.ctx.storage.sql.exec("DELETE FROM sent WHERE pairing = ? AND n <= ?", id, n);
		return true;
	}

	/** Either one undoes the pairing: nothing of it stays. */
	end(id: string, token: string): boolean {
		if (!this.#side(id, token)) {
			return false;
		}
		this.#drop(id);
		log("pairing_ended", { pairing: short(id) });
		return true;
	}
}

// ----- over HTTP -----

const base64UrlBytes = (text: string): number => Math.floor((text.length * 3) / 4);

/** What is sealed, of a size that can be: null for anything else. */
function sealedOf(value: unknown, most: number): Sealed | "too_large" | null {
	const { iv, ct } = (typeof value === "object" && value !== null ? value : {}) as Record<string, unknown>;
	if (typeof iv !== "string" || !IV.test(iv) || typeof ct !== "string" || !BASE64URL.test(ct) || ct.length % 4 === 1 || base64UrlBytes(ct) < MIN_SEALED_BYTES) {
		return null;
	}
	return base64UrlBytes(ct) > most ? "too_large" : { iv, ct };
}

const record = (value: unknown): Record<string, unknown> => (typeof value === "object" && value !== null && !Array.isArray(value) ? (value as Record<string, unknown>) : {});

/**
 * `/api/v1/pairings/<id>…` on a public site that pairs (`pairings` in site.json). [visitor]: where the request comes
 * from, by which the codes of a day are counted.
 */
export async function pairings(request: Request, [id, part, last, ...more]: (string | undefined)[], ctx: ExecutionContext, visitor: string): Promise<Response> {
	if (id === undefined || !ID.test(id) || more.length > 0) {
		return fail(404, "not_found");
	}
	const all = ctx.exports.Pairings.getByName("pairings");
	const method = request.method;
	const allow = (...methods: string[]): Response | null => (methods.includes(method) ? null : fail(405, "method_not_allowed", { Allow: methods.join(", ") }));
	/** The token a request presents, as this server keeps it; null when it presents none. */
	const presented = async (): Promise<string | null> => {
		const token = bearerToken(request);
		return token !== null && TOKEN.test(token) ? hashToken(token) : null;
	};
	const unknown = (): Response => fail(404, "not_found");

	if (part === undefined) {
		const refused = allow("GET", "PUT", "DELETE");
		if (refused) {
			return refused;
		}
		if (method === "PUT") {
			const body = await readJson(request, 1024);
			if (!body.ok) {
				return fail(body.status, body.error);
			}
			const { tokenHash } = record(body.value);
			if (typeof tokenHash !== "string" || !TOKEN.test(tokenHash)) {
				return fail(400, "invalid_pairing");
			}
			const made = await all.offer(id, tokenHash, visitor, site.pairings);
			if (made.status === "ok") {
				return json({ expiresAt: made.expiresAt }, made.created ? 201 : 200);
			}
			return made.status === "exists" ? fail(409, "pairing_exists") : made.status === "too_many" ? fail(429, "too_many_pairings", { "Retry-After": "3600" }) : fail(503, "full");
		}
		const token = await presented();
		if (token === null) {
			return fail(401, "unauthorized");
		}
		if (method === "DELETE") {
			return (await all.end(id, token)) ? noContent() : unknown();
		}
		const state = await all.state(id, token);
		return state ? json(state) : unknown();
	}

	if (part === "phone" && last === undefined) {
		const refused = allow("POST");
		if (refused) {
			return refused;
		}
		const body = await readJson(request, 2048);
		if (!body.ok) {
			return fail(body.status, body.error);
		}
		const { key, tokenHash, hello } = record(body.value);
		const word = sealedOf(hello, MAX_HELLO_BYTES);
		if (typeof key !== "string" || !PHONE_KEY.test(key) || typeof tokenHash !== "string" || !TOKEN.test(tokenHash) || word === null || word === "too_large") {
			return fail(400, "invalid_pairing");
		}
		const joined = await all.join(id, key, tokenHash, word);
		return joined === "ok" ? json({}, 201) : joined === "taken" ? fail(409, "taken") : unknown();
	}

	const token = await presented();
	if (token === null) {
		return fail(401, "unauthorized");
	}

	if (part === "items" && last !== undefined && ITEMS.includes(last)) {
		const refused = allow("GET", "PUT");
		if (refused) {
			return refused;
		}
		if (method === "GET") {
			const item = await all.item(id, token, last);
			return item === null || item === "none" ? unknown() : json(item);
		}
		const body = await readJson(request, Math.ceil((MAX_ITEM_BYTES * 4) / 3) + 256);
		if (!body.ok) {
			return fail(body.status, body.error);
		}
		const { baseRev } = record(body.value);
		const sealed = sealedOf(body.value, MAX_ITEM_BYTES);
		if (typeof baseRev !== "number" || !Number.isSafeInteger(baseRev) || baseRev < 0 || sealed === null) {
			return fail(400, "invalid_item");
		}
		if (sealed === "too_large") {
			return fail(413, "body_too_large");
		}
		const saved = await all.save(id, token, last, baseRev, sealed);
		if (saved === null) {
			return unknown();
		}
		if (saved === "waiting") {
			return fail(409, "not_paired");
		}
		return saved.status === "ok" ? json({ rev: saved.rev }) : json({ error: "newer", rev: saved.rev }, 409);
	}

	if (part === "sent" && last === undefined) {
		const refused = allow("GET", "POST");
		if (refused) {
			return refused;
		}
		if (method === "GET") {
			const waiting = await all.waiting(id, token);
			return waiting ? json({ sent: waiting }) : unknown();
		}
		const body = await readJson(request, Math.ceil((MAX_SENT_BYTES * 4) / 3) + 256);
		if (!body.ok) {
			return fail(body.status, body.error);
		}
		const sealed = sealedOf(body.value, MAX_SENT_BYTES);
		if (sealed === null) {
			return fail(400, "invalid_item");
		}
		if (sealed === "too_large") {
			return fail(413, "body_too_large");
		}
		const n = await all.send(id, token, sealed);
		return n === null ? unknown() : n === "waiting" ? fail(409, "not_paired") : json({ n }, 201);
	}

	if (part === "sent" && last !== undefined && /^[1-9]\d{0,9}$/.test(last)) {
		const refused = allow("DELETE");
		if (refused) {
			return refused;
		}
		return (await all.took(id, token, Number(last))) ? noContent() : unknown();
	}

	return unknown();
}
