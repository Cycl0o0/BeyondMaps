import { DurableObject } from "cloudflare:workers";
import { hashToken, log, randomBase64Url, short } from "./util.ts";

/** Longest life of a share. */
export const MAX_SHARE_MS = 7 * 24 * 60 * 60 * 1000;
/** Shares one member may have live at the same time. */
export const MAX_ACTIVE_SHARES = 5;
/** What the `shares` table holds as the end of a share that has none: the last second of the year 9999. */
const NEVER = 253_402_300_799_000;

export interface Member {
	id: string;
	name: string;
	createdAt: number;
	revokedAt: number | null;
	lastUsedAt: number | null;
	activeShares: number;
	/** One of the owner's own devices, linked with the password; the others are invited. */
	owner: boolean;
}

/** A member as created: the only time the key exists outside the member's phone. */
export interface NewMember {
	id: string;
	name: string;
	key: string;
	createdAt: number;
}

export type Reservation =
	/** `inserted` is false when the member had already reserved this share id. */
	{ status: "ok"; inserted: boolean } | { status: "unauthorized" | "conflict" | "too_many_shares" };

type MemberRow = {
	id: string;
	name: string;
	created_at: number;
	revoked_at: number | null;
	last_used_at: number | null;
	active_shares: number;
	owner: number;
};

/**
 * Who may create shares, and which shares each member has live.
 *
 * A single object (`idFromName("registry")`). Member keys are stored as
 * SHA-256 hashes only. The `shares` table exists to count a member's live
 * shares and to end them when the member is revoked; a share's own object
 * removes its row when the share ends, and rows past their expiry are pruned
 * here in case that call was lost.
 */
export class Registry extends DurableObject<Env> {
	constructor(ctx: DurableObjectState, env: Env) {
		super(ctx, env);
		ctx.storage.sql.exec(`
			CREATE TABLE IF NOT EXISTS members (
				id TEXT PRIMARY KEY,
				name TEXT NOT NULL,
				key_hash TEXT NOT NULL UNIQUE,
				created_at INTEGER NOT NULL,
				revoked_at INTEGER,
				last_used_at INTEGER
			);
			CREATE TABLE IF NOT EXISTS shares (
				share_id TEXT PRIMARY KEY,
				member_id TEXT NOT NULL,
				expires_at INTEGER NOT NULL
			);
			CREATE INDEX IF NOT EXISTS shares_by_member ON shares (member_id);
			CREATE TABLE IF NOT EXISTS spots (
				id TEXT PRIMARY KEY,
				expires_at INTEGER NOT NULL
			);
		`);
		const columns = ctx.storage.sql.exec<{ name: string }>("PRAGMA table_info(members)").toArray();
		if (!columns.some((column) => column.name === "owner")) {
			ctx.storage.sql.exec("ALTER TABLE members ADD COLUMN owner INTEGER NOT NULL DEFAULT 0");
		}
		if (!columns.some((column) => column.name === "password")) {
			ctx.storage.sql.exec("ALTER TABLE members ADD COLUMN password TEXT");
		}
	}

	/**
	 * A link to a place or a way the owner sent (shared/spot.ts): its page draws Mapbox's map until [expiresAt]. Only the id
	 * is kept; what the link shows is after its `#`, and never comes here.
	 */
	async addSpot(id: string, expiresAt: number): Promise<void> {
		const sql = this.ctx.storage.sql;
		sql.exec("DELETE FROM spots WHERE expires_at < ?", Date.now());
		sql.exec("INSERT INTO spots (id, expires_at) VALUES (?, ?)", id, expiresAt);
	}

	async spotOpen(id: string): Promise<boolean> {
		return this.ctx.storage.sql.exec("SELECT 1 FROM spots WHERE id = ? AND expires_at > ?", id, Date.now()).toArray().length > 0;
	}

	/** [password]: for a device of the owner, the hash of the proof it was linked with; null for someone invited. */
	async addMember(name: string, password: string | null = null): Promise<NewMember> {
		const member: NewMember = {
			id: randomBase64Url(8),
			name,
			key: randomBase64Url(32),
			createdAt: Date.now(),
		};
		const keyHash = await hashToken(member.key);
		this.ctx.storage.sql.exec(
			"INSERT INTO members (id, name, key_hash, created_at, owner, password) VALUES (?, ?, ?, ?, ?, ?)",
			member.id,
			member.name,
			keyHash,
			member.createdAt,
			password === null ? 0 : 1,
			password,
		);
		log("member_added", { member: member.id });
		return member;
	}

	listMembers(): Member[] {
		const rows = this.ctx.storage.sql
			.exec<MemberRow>(
				`SELECT m.id, m.name, m.created_at, m.revoked_at, m.last_used_at, m.owner,
					(SELECT COUNT(*) FROM shares s WHERE s.member_id = m.id AND s.expires_at > ?) AS active_shares
				FROM members m ORDER BY m.created_at, m.id`,
				Date.now(),
			)
			.toArray();
		return rows.map((row) => ({
			id: row.id,
			name: row.name,
			createdAt: row.created_at,
			revokedAt: row.revoked_at,
			lastUsedAt: row.last_used_at,
			activeShares: row.active_shares,
			owner: row.owner === 1,
		}));
	}

	/** The member a key belongs to, unless it was revoked. Counts as a use of the key. */
	authenticate(keyHash: string): { id: string; name: string; owner: boolean; password: string | null } | null {
		const member = this.#member(keyHash);
		if (member) {
			this.#touch(member.id);
		}
		return member;
	}

	/** Records a share a member is about to create, within the member's limit. */
	reserveShare(keyHash: string, shareId: string, expiresAt: number | null): Reservation {
		const end = expiresAt ?? NEVER;
		const member = this.#member(keyHash);
		if (!member) {
			return { status: "unauthorized" };
		}
		const sql = this.ctx.storage.sql;
		this.#touch(member.id);
		sql.exec("DELETE FROM shares WHERE expires_at <= ?", Date.now());
		const existing = sql
			.exec<{ member_id: string }>("SELECT member_id FROM shares WHERE share_id = ?", shareId)
			.toArray()[0];
		if (existing) {
			if (existing.member_id !== member.id) {
				return { status: "conflict" };
			}
			// The same request again: keep the later of the two expiry times.
			sql.exec(
				"UPDATE shares SET expires_at = MAX(expires_at, ?) WHERE share_id = ?",
				end,
				shareId,
			);
			return { status: "ok", inserted: false };
		}
		const { live } = sql
			.exec<{ live: number }>("SELECT COUNT(*) AS live FROM shares WHERE member_id = ?", member.id)
			.one();
		if (live >= MAX_ACTIVE_SHARES) {
			return { status: "too_many_shares" };
		}
		sql.exec(
			"INSERT INTO shares (share_id, member_id, expires_at) VALUES (?, ?, ?)",
			shareId,
			member.id,
			end,
		);
		return { status: "ok", inserted: true };
	}

	/** A share has ended (or was never created after all). */
	forgetShare(shareId: string): void {
		this.ctx.storage.sql.exec("DELETE FROM shares WHERE share_id = ?", shareId);
	}

	/**
	 * Revokes a member's key and ends every share the member has live.
	 * `null` when there is no such member. Safe to repeat: a share that could
	 * not be ended stays recorded and is tried again by the next call.
	 */
	async revokeMember(
		memberId: string,
	): Promise<{ endedShares: number; failedShares: number } | null> {
		const sql = this.ctx.storage.sql;
		const changed = sql.exec(
			"UPDATE members SET revoked_at = COALESCE(revoked_at, ?) WHERE id = ?",
			Date.now(),
			memberId,
		).rowsWritten;
		if (changed === 0) {
			return null;
		}
		const shares = sql
			.exec<{ share_id: string }>("SELECT share_id FROM shares WHERE member_id = ?", memberId)
			.toArray();
		let endedShares = 0;
		let failedShares = 0;
		for (const { share_id: shareId } of shares) {
			try {
				if (await this.ctx.exports.Share.getByName(shareId).revoke()) {
					endedShares += 1;
				}
				sql.exec("DELETE FROM shares WHERE share_id = ?", shareId);
			} catch (error) {
				failedShares += 1;
				log("revoke_share_failed", {
					share: short(shareId),
					message: error instanceof Error ? error.message : String(error),
				});
			}
		}
		log("member_revoked", {
			member: memberId,
			ended_shares: endedShares,
			failed_shares: failedShares,
		});
		return { endedShares, failedShares };
	}

	#member(keyHash: string): { id: string; name: string; owner: boolean; password: string | null } | null {
		const row = this.ctx.storage.sql
			.exec<{ id: string; name: string; owner: number; password: string | null }>(
				"SELECT id, name, owner, password FROM members WHERE key_hash = ? AND revoked_at IS NULL",
				keyHash,
			)
			.toArray()[0];
		return row ? { id: row.id, name: row.name, owner: row.owner === 1, password: row.password } : null;
	}

	#touch(memberId: string): void {
		this.ctx.storage.sql.exec(
			"UPDATE members SET last_used_at = ? WHERE id = ?",
			Date.now(),
			memberId,
		);
	}
}
