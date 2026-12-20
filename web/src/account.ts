import { DurableObject } from "cloudflare:workers";
import { hashToken, log, randomBase64Url, sameHash } from "./util.ts";

/** How long a browser stays signed in without being used. */
export const SESSION_MS = 30 * 24 * 60 * 60 * 1000;
/** A session is written as used at most this often. */
const TOUCH_MS = 60 * 60 * 1000;

/** Wrong passwords that cost nothing but being wrong. */
const FREE_FAILURES = 4;
const LONGEST_WAIT_MS = 15 * 60 * 1000;
const FORGET_MS = 24 * 60 * 60 * 1000;
/**
 * Failures from everywhere in an hour, after which everyone waits a little: never long, the owner is one of them. From
 * where they have signed in before, they do not wait for the others: a crowd could keep them out for as long as it likes.
 */
const CROWD = 40;
const HOME_MS = 90 * 24 * 60 * 60 * 1000;
const CROWD_WAIT_MS = 30_000;
const HOUR_MS = 60 * 60 * 1000;

export const MAX_ITEM_BYTES = 256 * 1024;
const MAX_ITEMS = 32;

export type Opening = { status: "ok"; token: string; expiresAt: number } | { status: "wrong" } | { status: "wait"; seconds: number };

export interface SessionInfo {
	id: string;
	agent: string;
	createdAt: number;
	lastUsedAt: number;
}

export interface SealedItem {
	rev: number;
	iv: string;
	ct: string;
	updatedAt: number;
}

export type Saved = { status: "ok"; rev: number } | { status: "newer"; rev: number } | { status: "full" };

/**
 * What belongs to the owner: the sessions their password opened, the attempts at it, and what their devices share,
 * which is sealed with a key this server never sees. A single object (`getByName("owner")`).
 */
export class Account extends DurableObject<Env> {
	constructor(ctx: DurableObjectState, env: Env) {
		super(ctx, env);
		ctx.storage.sql.exec(`
			CREATE TABLE IF NOT EXISTS sessions (
				token_hash TEXT PRIMARY KEY,
				id TEXT NOT NULL UNIQUE,
				password TEXT NOT NULL,
				agent TEXT NOT NULL,
				created_at INTEGER NOT NULL,
				used_at INTEGER NOT NULL
			);
			CREATE TABLE IF NOT EXISTS attempts (
				address TEXT PRIMARY KEY,
				failures INTEGER NOT NULL,
				last_at INTEGER NOT NULL
			);
			CREATE TABLE IF NOT EXISTS failures (at INTEGER NOT NULL);
			CREATE TABLE IF NOT EXISTS homes (address TEXT PRIMARY KEY, at INTEGER NOT NULL);
			CREATE TABLE IF NOT EXISTS vault (
				name TEXT PRIMARY KEY,
				rev INTEGER NOT NULL,
				iv TEXT NOT NULL,
				ct TEXT NOT NULL,
				updated_at INTEGER NOT NULL
			);
		`);
		if (!ctx.storage.sql.exec<{ name: string }>("PRAGMA table_info(vault)").toArray().some((column) => column.name === "password")) {
			ctx.storage.sql.exec("ALTER TABLE vault ADD COLUMN password TEXT NOT NULL DEFAULT ''");
		}
	}

	/**
	 * Weighs a proof of the password. The wait grows with the failures of one address; failures from everywhere make
	 * everyone wait a little. Judged here, one at a time, so that many attempts at once count as many.
	 */
	async prove(proof: string, expected: string, address: string): Promise<{ status: "ok" } | { status: "wrong" } | { status: "wait"; seconds: number }> {
		const presented = await hashToken(proof);
		const sql = this.ctx.storage.sql;
		const now = Date.now();
		sql.exec("DELETE FROM attempts WHERE last_at < ?", now - FORGET_MS);
		sql.exec("DELETE FROM failures WHERE at < ?", now - HOUR_MS);
		sql.exec("DELETE FROM homes WHERE at < ?", now - HOME_MS);
		const known = sql.exec<{ failures: number; last_at: number }>("SELECT failures, last_at FROM attempts WHERE address = ?", address).toArray()[0];
		const own = known && known.failures > FREE_FAILURES ? Math.min(LONGEST_WAIT_MS, 1000 * 2 ** (known.failures - FREE_FAILURES)) - (now - known.last_at) : 0;
		const crowd = sql.exec<{ n: number; last: number | null }>("SELECT COUNT(*) AS n, MAX(at) AS last FROM failures").one();
		const home = sql.exec("SELECT 1 FROM homes WHERE address = ?", address).toArray().length > 0;
		const all = crowd.n >= CROWD && !home ? CROWD_WAIT_MS - (now - (crowd.last ?? 0)) : 0;
		const wait = Math.max(own, all);
		if (wait > 0) {
			return { status: "wait", seconds: Math.ceil(wait / 1000) };
		}
		if (!sameHash(presented, expected)) {
			sql.exec(
				"INSERT INTO attempts (address, failures, last_at) VALUES (?, 1, ?) ON CONFLICT (address) DO UPDATE SET failures = failures + 1, last_at = excluded.last_at",
				address,
				now,
			);
			sql.exec("INSERT INTO failures (at) VALUES (?)", now);
			log("wrong_password", { failures: (known?.failures ?? 0) + 1 });
			return { status: "wrong" };
		}
		sql.exec("DELETE FROM attempts WHERE address = ?", address);
		sql.exec("INSERT INTO homes (address, at) VALUES (?, ?) ON CONFLICT (address) DO UPDATE SET at = excluded.at", address, now);
		return { status: "ok" };
	}

	/** Opens a session in a browser. The token is kept as its hash only. */
	async open(proof: string, expected: string, address: string, agent: string): Promise<Opening> {
		const verdict = await this.prove(proof, expected, address);
		if (verdict.status !== "ok") {
			return verdict;
		}
		const token = randomBase64Url(32);
		const tokenHash = await hashToken(token);
		const now = Date.now();
		const sql = this.ctx.storage.sql;
		sql.exec("DELETE FROM sessions WHERE used_at < ? OR password <> ?", now - SESSION_MS, expected);
		sql.exec(
			"INSERT INTO sessions (token_hash, id, password, agent, created_at, used_at) VALUES (?, ?, ?, ?, ?, ?)",
			tokenHash,
			randomBase64Url(8),
			expected,
			agent.slice(0, 120),
			now,
			now,
		);
		log("session_opened");
		return { status: "ok", token, expiresAt: now + SESSION_MS };
	}

	/** Whether a token is that of a session, opened with the password in use now. */
	session(tokenHash: string, password: string): { id: string; renewed: boolean } | null {
		const now = Date.now();
		const sql = this.ctx.storage.sql;
		const row = sql.exec<{ id: string; password: string; used_at: number }>("SELECT id, password, used_at FROM sessions WHERE token_hash = ?", tokenHash).toArray()[0];
		if (!row) {
			return null;
		}
		if (row.password !== password || now - row.used_at > SESSION_MS) {
			sql.exec("DELETE FROM sessions WHERE token_hash = ?", tokenHash);
			return null;
		}
		const renewed = now - row.used_at > TOUCH_MS;
		if (renewed) {
			sql.exec("UPDATE sessions SET used_at = ? WHERE token_hash = ?", now, tokenHash);
		}
		return { id: row.id, renewed };
	}

	close(tokenHash: string): void {
		this.ctx.storage.sql.exec("DELETE FROM sessions WHERE token_hash = ?", tokenHash);
	}

	/** Signs a browser out from another one. */
	closeById(id: string): boolean {
		return this.ctx.storage.sql.exec("DELETE FROM sessions WHERE id = ?", id).rowsWritten > 0;
	}

	sessions(): SessionInfo[] {
		return this.ctx.storage.sql
			.exec<{ id: string; agent: string; created_at: number; used_at: number }>("SELECT id, agent, created_at, used_at FROM sessions ORDER BY used_at DESC")
			.toArray()
			.map((row) => ({ id: row.id, agent: row.agent, createdAt: row.created_at, lastUsedAt: row.used_at }));
	}

	// ----- the vault -----

	/**
	 * What was sealed with a key of another password can be read by no one who knows the one in use: it goes, and the
	 * phone, which has all of it, fills the vault again.
	 */
	#empty(password: string): void {
		this.ctx.storage.sql.exec("DELETE FROM vault WHERE password <> ? AND password <> ''", password);
	}

	items(password: string): Record<string, { rev: number; updatedAt: number }> {
		this.#empty(password);
		const rows = this.ctx.storage.sql.exec<{ name: string; rev: number; updated_at: number }>("SELECT name, rev, updated_at FROM vault").toArray();
		return Object.fromEntries(rows.map((row) => [row.name, { rev: row.rev, updatedAt: row.updated_at }]));
	}

	item(name: string, password: string): SealedItem | null {
		this.#empty(password);
		const row = this.ctx.storage.sql.exec<{ rev: number; iv: string; ct: string; updated_at: number }>("SELECT rev, iv, ct, updated_at FROM vault WHERE name = ?", name).toArray()[0];
		return row ? { rev: row.rev, iv: row.iv, ct: row.ct, updatedAt: row.updated_at } : null;
	}

	/** Keeps a change made from revision [baseRev]. When there is a newer one, the change is for its maker to merge. */
	save(name: string, password: string, baseRev: number, iv: string, ct: string): Saved {
		this.#empty(password);
		const sql = this.ctx.storage.sql;
		const current = sql.exec<{ rev: number }>("SELECT rev FROM vault WHERE name = ?", name).toArray()[0];
		if ((current?.rev ?? 0) !== baseRev) {
			return { status: "newer", rev: current?.rev ?? 0 };
		}
		if (!current && sql.exec<{ n: number }>("SELECT COUNT(*) AS n FROM vault").one().n >= MAX_ITEMS) {
			return { status: "full" };
		}
		const rev = baseRev + 1;
		sql.exec(
			"INSERT INTO vault (name, rev, iv, ct, updated_at, password) VALUES (?, ?, ?, ?, ?, ?) ON CONFLICT (name) DO UPDATE SET rev = excluded.rev, iv = excluded.iv, ct = excluded.ct, updated_at = excluded.updated_at, password = excluded.password",
			name,
			rev,
			iv,
			ct,
			Date.now(),
			password,
		);
		return { status: "ok", rev };
	}
}
