import { DurableObject } from "cloudflare:workers";
import { fail } from "./http.ts";
import { log, sameHash, short } from "./util.ts";

/** Viewer sockets one share accepts. */
export const MAX_VIEWERS = 50;

/**
 * A share without an end is kept for as long as its phone publishes. After
 * this long without a position it is ended, so a share whose phone is gone
 * for good does not stay open for ever.
 */
export const IDLE_LIMIT_MS = 30 * 24 * 60 * 60 * 1000;
/** The idle alarm of such a share is pushed back at most this often. */
const IDLE_REARM_MS = 24 * 60 * 60 * 1000;

interface Meta {
	id: string;
	createdAt: number;
	/** `null` for a share that runs until it is stopped. */
	expiresAt: number | null;
	writeTokenHash: string;
}

/** A position as the phone sealed it; the relay cannot read it. */
export interface SealedUpdate {
	seq: number;
	iv: string;
	ct: string;
}

export interface StoredUpdate extends SealedUpdate {
	receivedAt: number;
}

export type CreateResult =
	| { status: "created" | "exists"; createdAt: number; expiresAt: number | null }
	| { status: "conflict" | "expired" };

export type Access = "ok" | "not_found" | "unauthorized";

export type PublishResult =
	| { status: "ok"; viewers: number; expiresAt: number | null }
	| { status: "not_found" | "unauthorized" };

export interface Snapshot {
	createdAt: number;
	expiresAt: number | null;
	serverTime: number;
	viewers: number;
	update: StoredUpdate | null;
}

/**
 * One live share: the last sealed position and the viewers connected to it.
 *
 * Storage holds two keys, `meta` and `last`, and exists only between the
 * creation of the share and its end. Nothing is written for an id that was
 * never created, so probing ids costs no storage, and an ended share leaves
 * nothing behind: it cannot be told from one that never existed.
 */
export class Share extends DurableObject<Env> {
	/** The share's record while it is live. An expired share is ended on the way. */
	async #live(): Promise<Meta | undefined> {
		const meta = this.ctx.storage.kv.get<Meta>("meta");
		if (meta && meta.expiresAt !== null && Date.now() >= meta.expiresAt) {
			// The alarm is due; do its work now rather than serve a dead share.
			await this.#finish("expired", true);
			return undefined;
		}
		return meta;
	}

	async create(input: {
		id: string;
		writeTokenHash: string;
		expiresAt: number | null;
	}): Promise<CreateResult> {
		const now = Date.now();
		let meta = this.ctx.storage.kv.get<Meta>("meta");
		if (meta && meta.expiresAt !== null && now >= meta.expiresAt) {
			// Not reported to the registry: it has just recorded the new share under this id.
			await this.#finish("expired", false);
			meta = undefined;
		}
		if (meta) {
			// A retry of the request that created the share is answered like the first one.
			return sameHash(meta.writeTokenHash, input.writeTokenHash)
				? { status: "exists", createdAt: meta.createdAt, expiresAt: meta.expiresAt }
				: { status: "conflict" };
		}
		if (input.expiresAt !== null && input.expiresAt <= now) {
			return { status: "expired" };
		}
		this.ctx.storage.kv.put<Meta>("meta", {
			id: input.id,
			createdAt: now,
			expiresAt: input.expiresAt,
			writeTokenHash: input.writeTokenHash,
		});
		// A share with an end rings at its end; one without rings when its phone has been silent too long.
		await this.ctx.storage.setAlarm(input.expiresAt ?? now + IDLE_LIMIT_MS);
		log("share_created", {
			share: short(input.id),
			ttl_s: input.expiresAt === null ? null : Math.round((input.expiresAt - now) / 1000),
		});
		return { status: "created", createdAt: now, expiresAt: input.expiresAt };
	}

	/** Whether the share exists, and has not ended. */
	async runs(): Promise<boolean> {
		return (await this.#live()) !== undefined;
	}

	/** Whether `tokenHash` may write to this share. */
	async check(tokenHash: string): Promise<Access> {
		const meta = await this.#live();
		if (!meta) {
			return "not_found";
		}
		return sameHash(meta.writeTokenHash, tokenHash) ? "ok" : "unauthorized";
	}

	async publish(tokenHash: string, update: SealedUpdate): Promise<PublishResult> {
		const meta = await this.#live();
		if (!meta) {
			return { status: "not_found" };
		}
		if (!sameHash(meta.writeTokenHash, tokenHash)) {
			return { status: "unauthorized" };
		}
		if (meta.expiresAt === null) {
			// The phone is there: push back the day this share would be given up.
			const now = Date.now();
			const alarm = await this.ctx.storage.getAlarm();
			if (alarm === null || alarm - now < IDLE_LIMIT_MS - IDLE_REARM_MS) {
				await this.ctx.storage.setAlarm(now + IDLE_LIMIT_MS);
			}
		}
		const last = this.ctx.storage.kv.get<StoredUpdate>("last");
		// A late retry must not replace a newer position.
		if (!last || update.seq > last.seq) {
			const stored: StoredUpdate = {
				seq: update.seq,
				iv: update.iv,
				ct: update.ct,
				receivedAt: Date.now(),
			};
			this.ctx.storage.kv.put("last", stored);
			this.#broadcast(JSON.stringify({ type: "update", update: stored }));
		}
		return { status: "ok", viewers: this.ctx.getWebSockets().length, expiresAt: meta.expiresAt };
	}

	/** Ends the share for the holder of its write token. */
	async end(tokenHash: string): Promise<Access> {
		const access = await this.check(tokenHash);
		if (access === "ok") {
			await this.#finish("stopped", true);
		}
		return access;
	}

	/**
	 * Ends the share because its member was revoked. Only the registry calls
	 * this, and it forgets the share itself. Returns whether a share was live.
	 */
	async revoke(): Promise<boolean> {
		const meta = await this.#live();
		if (!meta) {
			return false;
		}
		await this.#finish("stopped", false);
		return true;
	}

	async snapshot(): Promise<Snapshot | null> {
		const meta = await this.#live();
		if (!meta) {
			return null;
		}
		return {
			createdAt: meta.createdAt,
			expiresAt: meta.expiresAt,
			serverTime: Date.now(),
			viewers: this.ctx.getWebSockets().length,
			update: this.ctx.storage.kv.get<StoredUpdate>("last") ?? null,
		};
	}

	/** The viewer WebSocket; everything else reaches the object through RPC. */
	override async fetch(request: Request): Promise<Response> {
		const meta = await this.#live();
		if (!meta) {
			return fail(404, "not_found");
		}
		if (request.headers.get("Upgrade")?.toLowerCase() !== "websocket") {
			return fail(426, "upgrade_required", { Upgrade: "websocket" });
		}
		if (this.ctx.getWebSockets().length >= MAX_VIEWERS) {
			return fail(429, "too_many_viewers");
		}
		const { 0: client, 1: server } = new WebSocketPair();
		// Answered by the runtime, so keep-alives do not wake a hibernating object.
		this.ctx.setWebSocketAutoResponse(new WebSocketRequestResponsePair("ping", "pong"));
		this.ctx.acceptWebSocket(server);
		server.send(
			JSON.stringify({
				type: "hello",
				expiresAt: meta.expiresAt,
				serverTime: Date.now(),
				update: this.ctx.storage.kv.get<StoredUpdate>("last") ?? null,
			}),
		);
		return new Response(null, { status: 101, webSocket: client });
	}

	/**
	 * Rings at the end of a share that has one. For a share without an end it
	 * rings only when no position has pushed it back for `IDLE_LIMIT_MS`.
	 */
	override async alarm(): Promise<void> {
		if (this.ctx.storage.kv.get<Meta>("meta")) {
			await this.#finish("expired", true);
		}
	}

	/** Viewers only listen; apart from the keep-alive, a message is a misuse. */
	override webSocketMessage(ws: WebSocket): void {
		ws.close(1008, "viewers do not send messages");
	}

	override webSocketClose(ws: WebSocket): void {
		try {
			ws.close(1000);
		} catch {
			// The runtime has already completed the closing handshake.
		}
	}

	#broadcast(message: string): void {
		for (const ws of this.ctx.getWebSockets()) {
			try {
				ws.send(message);
			} catch {
				// A socket on its way out.
			}
		}
	}

	/** Tells the viewers, then leaves no trace of the share. */
	async #finish(reason: "stopped" | "expired", tellRegistry: boolean): Promise<void> {
		const meta = this.ctx.storage.kv.get<Meta>("meta");
		const message = JSON.stringify({ type: "ended", reason });
		for (const ws of this.ctx.getWebSockets()) {
			try {
				ws.send(message);
				ws.close(1000, reason);
			} catch {
				// A socket on its way out.
			}
		}
		await this.ctx.storage.deleteAlarm();
		await this.ctx.storage.deleteAll();
		if (!meta) {
			return;
		}
		log("share_ended", { share: short(meta.id), reason });
		if (tellRegistry) {
			try {
				await this.ctx.exports.Registry.getByName("registry").forgetShare(meta.id);
			} catch (error) {
				// The registry drops the row by itself once the expiry time has passed.
				log("registry_forget_failed", {
					share: short(meta.id),
					message: error instanceof Error ? error.message : String(error),
				});
			}
		}
	}
}
