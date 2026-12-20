/**
 * The share protocol of BeyondMaps, version 1: what the phone, the relay and the viewer
 * page agree on. No dependencies; runs in browsers, Workers and Node 22.18+
 * (which loads this file as is, so it sticks to erasable TypeScript syntax).
 *
 * A share is addressed by a 32-byte secret that only ever travels in the
 * fragment of the viewer link. The relay knows the share by an id derived
 * from that secret and stores positions it cannot read.
 */

export const PROTOCOL_VERSION = 1;
export const API_PREFIX = "/api/v1";

const SECRET_BYTES = 32;
const IV_BYTES = 12;
const ID_INFO = "beyondmaps/v1/id";
const KEY_INFO = "beyondmaps/v1/key";
const AAD_PREFIX = "beyondmaps/v1/";
const TOKEN_PATTERN = /^[A-Za-z0-9_-]{43}$/;

/** Bytes backed by a plain ArrayBuffer, as Web Crypto wants them. */
export type Bytes = Uint8Array<ArrayBuffer>;

const encoder = new TextEncoder();
const decoder = new TextDecoder("utf-8", { fatal: true, ignoreBOM: false });

function utf8(text: string): Bytes {
	return encoder.encode(text);
}

// ----- base64url (RFC 4648 §5, no padding) -----

export function toBase64Url(bytes: Uint8Array): string {
	let binary = "";
	for (const byte of bytes) {
		binary += String.fromCharCode(byte);
	}
	return btoa(binary).replaceAll("+", "-").replaceAll("/", "_").replace(/=+$/, "");
}

/** Throws a `TypeError` for anything that is not unpadded base64url. */
export function fromBase64Url(text: string): Bytes {
	if (!/^[A-Za-z0-9_-]*$/.test(text) || text.length % 4 === 1) {
		throw new TypeError("not base64url");
	}
	const binary = atob(text.replaceAll("-", "+").replaceAll("_", "/"));
	const bytes = new Uint8Array(binary.length);
	for (let i = 0; i < binary.length; i++) {
		bytes[i] = binary.charCodeAt(i);
	}
	return bytes;
}

export function randomBytes(length: number): Bytes {
	return crypto.getRandomValues(new Uint8Array(length));
}

// ----- keys -----

/** HKDF-SHA256 (RFC 5869). */
export async function hkdfSha256(
	ikm: Bytes,
	salt: Bytes,
	info: Bytes,
	length: number,
): Promise<Bytes> {
	const key = await crypto.subtle.importKey("raw", ikm, "HKDF", false, ["deriveBits"]);
	const bits = await crypto.subtle.deriveBits(
		{ name: "HKDF", hash: "SHA-256", salt, info },
		key,
		length * 8,
	);
	return new Uint8Array(bits);
}

/** The share id and the raw AES-256 key for a link secret. */
export async function deriveShareBytes(secret: Bytes): Promise<{ id: string; key: Bytes }> {
	if (secret.byteLength !== SECRET_BYTES) {
		throw new TypeError("a share secret is 32 bytes");
	}
	const salt = new Uint8Array(32);
	const [id, key] = await Promise.all([
		hkdfSha256(secret, salt, utf8(ID_INFO), 16),
		hkdfSha256(secret, salt, utf8(KEY_INFO), 32),
	]);
	return { id: toBase64Url(id), key };
}

export interface ShareKeys {
	/** What the relay knows the share by (22 characters). */
	id: string;
	/** AES-256-GCM key for the positions. Never leaves the device. */
	key: CryptoKey;
}

export async function deriveShare(secret: Bytes): Promise<ShareKeys> {
	const { id, key } = await deriveShareBytes(secret);
	return {
		id,
		key: await crypto.subtle.importKey("raw", key, "AES-GCM", false, ["encrypt", "decrypt"]),
	};
}

export function newSecret(): Bytes {
	return randomBytes(SECRET_BYTES);
}

/** A write token: 32 random bytes as base64url (43 characters). */
export function newToken(): string {
	return toBase64Url(randomBytes(32));
}

/** How the relay stores write tokens and member keys: base64url(SHA-256(UTF-8 text)). */
export async function hashToken(token: string): Promise<string> {
	return toBase64Url(new Uint8Array(await crypto.subtle.digest("SHA-256", utf8(token))));
}

// ----- links -----

function origin(server: string): string {
	return new URL(server).origin;
}

/**
 * `https://maps.example.org/#<secret>`. `path` is where the relay has its page of a live position: what
 * `GET /api/v1/me` answers as `live`, or `/` when it says nothing of it.
 */
export function shareLink(server: string, secret: Bytes, path = "/"): string {
	return `${origin(server)}${path}#${toBase64Url(secret)}`;
}

/**
 * The secret in a viewer link's fragment (`location.hash`, with or without
 * the `#`), or `null` when there is none or it is damaged. Punctuation that a
 * chat application glued to the end of the link is tolerated.
 */
export function parseFragment(hash: string): Bytes | null {
	const text = hash.slice(hash.indexOf("#") + 1);
	const match = /^([A-Za-z0-9_-]{43})(?![A-Za-z0-9_-])/.exec(text);
	if (!match) {
		return null;
	}
	try {
		const secret = fromBase64Url(match[1]!);
		return secret.byteLength === SECRET_BYTES ? secret : null;
	} catch {
		return null;
	}
}

/** What an invitation carries: where the relay is and the member's key. */
export interface Invite {
	v: 1;
	/** Origin of the relay, such as `https://maps.example.org`. */
	server: string;
	/** The member key. Treat it like a password. */
	key: string;
	name: string;
}

function isRelayOrigin(server: unknown): server is string {
	if (typeof server !== "string") {
		return false;
	}
	let url: URL;
	try {
		url = new URL(server);
	} catch {
		return false;
	}
	const loopback = ["localhost", "127.0.0.1", "[::1]"].includes(url.hostname);
	return (
		url.origin === server && (url.protocol === "https:" || (url.protocol === "http:" && loopback))
	);
}

/** The number of characters (code points) in `text`, or -1 when it has control characters. */
function printableLength(text: string): number {
	let length = 0;
	for (const character of text) {
		const code = character.codePointAt(0)!;
		if (code < 0x20 || code === 0x7f) {
			return -1;
		}
		length += 1;
	}
	return length;
}

function isMemberName(name: unknown): name is string {
	if (typeof name !== "string" || name.trim() !== name) {
		return false;
	}
	const length = printableLength(name);
	return length >= 1 && length <= 40;
}

/**
 * The payload of an invitation: base64url of the UTF-8 JSON
 * `{"v":1,"server":…,"key":…,"name":…}`. It is the fragment of the invite
 * link and the `c` parameter of `beyondmaps://join?c=…`.
 */
export function encodeInvite(invite: { server: string; key: string; name: string }): string {
	const server = origin(invite.server);
	if (!isRelayOrigin(server) || !TOKEN_PATTERN.test(invite.key) || !isMemberName(invite.name)) {
		throw new TypeError("not a valid invitation");
	}
	return toBase64Url(utf8(JSON.stringify({ v: 1, server, key: invite.key, name: invite.name })));
}

/** `https://maps.example.org/join#<payload>`: the key stays in the fragment. */
export function buildInvite(invite: { server: string; key: string; name: string }): string {
	return `${origin(invite.server)}/join#${encodeInvite(invite)}`;
}

/**
 * Reads an invitation from an invite link, its fragment (with or without the
 * `#`) or the bare payload. `null` when it is not one.
 */
export function parseInvite(hash: string): Invite | null {
	const text = hash.slice(hash.indexOf("#") + 1).trim();
	let value: unknown;
	try {
		value = JSON.parse(decoder.decode(fromBase64Url(text)));
	} catch {
		return null;
	}
	if (typeof value !== "object" || value === null) {
		return null;
	}
	const { v, server, key, name } = value as Record<string, unknown>;
	if (
		v !== 1 ||
		!isRelayOrigin(server) ||
		typeof key !== "string" ||
		!TOKEN_PATTERN.test(key) ||
		!isMemberName(name)
	) {
		return null;
	}
	return { v: 1, server, key, name };
}

// ----- positions -----

/** How someone travels. */
export type Mode = "drive" | "transit" | "walk" | "cycle";

const MODES: readonly unknown[] = ["drive", "transit", "walk", "cycle"] satisfies Mode[];

/** One position, as the phone encrypts it. Only the first five fields are required. */
export interface SharePayload {
	v: number;
	/** Counts up with every position of a share. */
	seq: number;
	/** When the position was measured (epoch milliseconds, phone clock). */
	t: number;
	lat: number;
	lon: number;
	/** When the phone sent it (epoch milliseconds, phone clock). */
	sent?: number;
	/** Horizontal accuracy radius in meters. */
	acc?: number;
	/** Altitude in meters. */
	alt?: number;
	/** Speed in meters per second. */
	spd?: number;
	/** Direction of travel in degrees clockwise from north. */
	crs?: number;
	/** What the position is based on: `satellite`, `wifi`, `cell`, `network`, `fused`… */
	src?: string;
	/** One-line address. */
	addr?: string;
	/** The town and the country of that address, for the datestamp. */
	town?: string;
	country?: string;
	/** Who is sharing. */
	name?: string;
	/** Battery level, 0 to 100. */
	bat?: number;
	/** Whether the phone is charging. */
	chg?: boolean;
	/** The name of where they are going. */
	dest?: string;
	/** When they arrive there (epoch milliseconds, phone clock). */
	eta?: number;
	/** How they travel there. */
	mode?: Mode;
	/** Since when they have not moved (epoch milliseconds, phone clock). */
	still?: number;
}

/** A position as the relay stores and forwards it. */
export interface SealedUpdate {
	iv: string;
	ct: string;
}

/** A sealed position with what the relay adds to it. */
export interface RelayedUpdate extends SealedUpdate {
	seq: number;
	/** When the relay received it (epoch milliseconds, relay clock). */
	receivedAt: number;
}

/**
 * Why a position could not be read: `bad_key` when it was not encrypted for
 * this link (or was altered), `bad_payload` when it decrypts to something
 * that is not a position.
 */
export class ShareDecodeError extends Error {
	kind: "bad_key" | "bad_payload";

	constructor(kind: "bad_key" | "bad_payload", message: string) {
		super(message);
		this.name = "ShareDecodeError";
		this.kind = kind;
	}
}

function aad(id: string): Bytes {
	return utf8(AAD_PREFIX + id);
}

/** AES-256-GCM with a 12-byte IV; the 16-byte tag ends the ciphertext. */
export async function sealText(
	key: CryptoKey,
	id: string,
	plaintext: string,
	iv: Bytes = randomBytes(IV_BYTES),
): Promise<SealedUpdate> {
	if (iv.byteLength !== IV_BYTES) {
		throw new TypeError("the IV is 12 bytes");
	}
	const ct = await crypto.subtle.encrypt(
		{ name: "AES-GCM", iv, additionalData: aad(id), tagLength: 128 },
		key,
		utf8(plaintext),
	);
	return { iv: toBase64Url(iv), ct: toBase64Url(new Uint8Array(ct)) };
}

export async function openText(key: CryptoKey, id: string, sealed: SealedUpdate): Promise<string> {
	let iv: Bytes;
	let ct: Bytes;
	try {
		iv = fromBase64Url(sealed.iv);
		ct = fromBase64Url(sealed.ct);
	} catch {
		throw new ShareDecodeError("bad_key", "the update is not base64url");
	}
	if (iv.byteLength !== IV_BYTES) {
		throw new ShareDecodeError("bad_key", "the IV is not 12 bytes");
	}
	let plain: ArrayBuffer;
	try {
		plain = await crypto.subtle.decrypt(
			{ name: "AES-GCM", iv, additionalData: aad(id), tagLength: 128 },
			key,
			ct,
		);
	} catch {
		throw new ShareDecodeError("bad_key", "the update was not encrypted for this link");
	}
	try {
		return decoder.decode(plain);
	} catch {
		throw new ShareDecodeError("bad_payload", "the update is not UTF-8 text");
	}
}

export function encryptUpdate(
	key: CryptoKey,
	id: string,
	payload: SharePayload,
	iv?: Bytes,
): Promise<SealedUpdate> {
	return sealText(key, id, JSON.stringify(payload), iv);
}

function finite(value: unknown): number | undefined {
	return typeof value === "number" && Number.isFinite(value) ? value : undefined;
}

function shortText(value: unknown, max: number): string | undefined {
	return typeof value === "string" && value.length > 0 ? value.slice(0, max) : undefined;
}

/** Checks a decrypted position. Optional fields of the wrong type are dropped. */
export function readPayload(value: unknown): SharePayload {
	if (typeof value !== "object" || value === null) {
		throw new ShareDecodeError("bad_payload", "the update is not an object");
	}
	const raw = value as Record<string, unknown>;
	const { v, seq, t, lat, lon } = raw;
	if (
		typeof v !== "number" ||
		typeof seq !== "number" ||
		!Number.isSafeInteger(seq) ||
		seq < 0 ||
		finite(t) === undefined ||
		finite(lat) === undefined ||
		finite(lon) === undefined ||
		Math.abs(lat as number) > 90 ||
		Math.abs(lon as number) > 180
	) {
		throw new ShareDecodeError("bad_payload", "the update has no valid position");
	}
	const payload: SharePayload = { v, seq, t: t as number, lat: lat as number, lon: lon as number };
	const sent = finite(raw.sent);
	const acc = finite(raw.acc);
	const alt = finite(raw.alt);
	const spd = finite(raw.spd);
	const crs = finite(raw.crs);
	const bat = finite(raw.bat);
	const src = shortText(raw.src, 40);
	const addr = shortText(raw.addr, 300);
	const name = shortText(raw.name, 80);
	const town = shortText(raw.town, 80);
	const country = shortText(raw.country, 80);
	const dest = shortText(raw.dest, 120);
	const eta = finite(raw.eta);
	const still = finite(raw.still);
	if (sent !== undefined) payload.sent = sent;
	if (acc !== undefined && acc >= 0) payload.acc = acc;
	if (alt !== undefined) payload.alt = alt;
	if (spd !== undefined && spd >= 0) payload.spd = spd;
	if (crs !== undefined) payload.crs = ((crs % 360) + 360) % 360;
	if (bat !== undefined) payload.bat = Math.min(100, Math.max(0, bat));
	if (src !== undefined) payload.src = src;
	if (addr !== undefined) payload.addr = addr;
	if (name !== undefined) payload.name = name;
	if (town !== undefined) payload.town = town;
	if (country !== undefined) payload.country = country;
	if (typeof raw.chg === "boolean") payload.chg = raw.chg;
	if (dest !== undefined) payload.dest = dest;
	if (eta !== undefined) payload.eta = eta;
	if (MODES.includes(raw.mode)) payload.mode = raw.mode as Mode;
	if (still !== undefined) payload.still = still;
	return payload;
}

/** Throws a `ShareDecodeError` when the update cannot be read. */
export async function decryptUpdate(
	key: CryptoKey,
	id: string,
	sealed: SealedUpdate,
): Promise<SharePayload> {
	const text = await openText(key, id, sealed);
	let value: unknown;
	try {
		value = JSON.parse(text);
	} catch {
		throw new ShareDecodeError("bad_payload", "the update is not JSON");
	}
	return readPayload(value);
}

// ----- following a share -----

/**
 * - `connecting`: nothing is known yet.
 * - `live`: connected to the relay (`lastUpdate` is `null` until the phone
 *   has sent a first position).
 * - `reconnecting`: the relay cannot be reached; what is shown may be stale.
 * - `ended`: the share was stopped or has expired. Final.
 * - `not_found`: no such share: it ended earlier, or the link is incomplete. Final.
 * - `bad_key`: a position arrived that this link cannot decrypt.
 * - `error`: a position arrived that is not one, or this browser cannot
 *   decrypt at all (Web Crypto needs HTTPS).
 */
export type ConnectionState =
	| "connecting"
	| "live"
	| "reconnecting"
	| "ended"
	| "not_found"
	| "bad_key"
	| "error";

export interface ShareUpdate {
	payload: SharePayload;
	/** When the relay received the position (epoch milliseconds, relay clock; compare with `serverNow()`). */
	receivedAt: number;
	/** Open viewer connections when this was fetched; `null` when the relay did not say. */
	viewers: number | null;
}

/** The part of a WebSocket that `ShareConnection` uses. */
export interface SocketLike {
	send(data: string): void;
	close(code?: number, reason?: string): void;
	addEventListener(
		type: "open" | "message" | "close" | "error",
		listener: (event: { data?: unknown }) => void,
	): void;
}

export interface ShareConnectionOptions {
	/** Origin of the relay, such as `location.origin`. */
	server: string;
	/** The secret from the link (`parseFragment`). */
	secret: Bytes;
	/** Defaults to the global `fetch`. */
	fetch?: (url: string) => Promise<{ status: number; json(): Promise<unknown> }>;
	/** Defaults to `new WebSocket(url)`. */
	openSocket?: (url: string) => SocketLike;
	/** Snapshot polling while the socket is down. Default 5 s. */
	pollIntervalMs?: number;
	/** Keep-alive on the socket. Default 30 s. */
	pingIntervalMs?: number;
	/** First reconnection delay; doubles up to `maxBackoffMs`. Default 1 s. */
	minBackoffMs?: number;
	/** Default 30 s. */
	maxBackoffMs?: number;
	/** Source of jitter in `[0, 1)`. Defaults to `Math.random`. */
	random?: () => number;
}

type Timer = ReturnType<typeof setTimeout>;

/** Stops a timer, if there is one: browsers and Workers do not agree on what nothing is called. */
function stopTimer(timer: Timer | undefined): void {
	if (timer !== undefined) {
		clearTimeout(timer);
	}
}

interface Listeners {
	state: Set<(state: ConnectionState) => void>;
	update: Set<(update: ShareUpdate) => void>;
}

function isRelayedUpdate(value: unknown): value is RelayedUpdate {
	if (typeof value !== "object" || value === null) {
		return false;
	}
	const update = value as Record<string, unknown>;
	return (
		typeof update.iv === "string" &&
		typeof update.ct === "string" &&
		typeof update.seq === "number" &&
		typeof update.receivedAt === "number"
	);
}

/**
 * Follows one share: a WebSocket to the relay, kept alive and reopened with
 * backoff, and the snapshot endpoint every few seconds for as long as the
 * socket is down (some networks block WebSockets). Positions are decrypted
 * here and handed out in order, newest only.
 *
 * ```ts
 * const secret = parseFragment(location.hash);
 * const share = new ShareConnection({ server: location.origin, secret });
 * share.on("state", (state) => …);
 * share.on("update", ({ payload, receivedAt }) => …);
 * share.start();
 * ```
 */
export class ShareConnection {
	state: ConnectionState = "connecting";
	/** How positions currently arrive; `null` while the relay is unreachable. */
	transport: "socket" | "polling" | null = null;
	/** When the share was made (epoch milliseconds, relay clock); `null` until the relay has said so. */
	createdAt: number | null = null;
	/** When the share ends by itself (epoch milliseconds, relay clock); `null` when it runs until stopped. */
	expiresAt: number | null = null;
	/** The relay has said when the share ends, or that it has no end. */
	endKnown = false;
	/** The newest position. */
	lastUpdate: ShareUpdate | null = null;
	/** Why the share ended, when the relay said so. */
	endReason: "stopped" | "expired" | null = null;
	/** The share id, once derived. */
	id: string | null = null;

	#server: string;
	#secret: Bytes;
	#fetch: (url: string) => Promise<{ status: number; json(): Promise<unknown> }>;
	#openSocketWith: (url: string) => SocketLike;
	#pollIntervalMs: number;
	#pingIntervalMs: number;
	#minBackoffMs: number;
	#maxBackoffMs: number;
	#random: () => number;

	#listeners: Listeners = { state: new Set(), update: new Set() };
	#keys: ShareKeys | null = null;
	#started = false;
	#closed = false;
	/** The relay has confirmed this share exists. */
	#seen = false;
	#socket: SocketLike | null = null;
	/** The current socket has said hello. */
	#greeted = false;
	#attempt = 0;
	#lastSeq = -1;
	#lastHeard = 0;
	#clockOffset = 0;
	#queue: Promise<void> = Promise.resolve();
	#pollTimer: Timer | undefined;
	#reconnectTimer: Timer | undefined;
	#connectTimer: Timer | undefined;
	#probeTimer: Timer | undefined;
	#pingTimer: Timer | undefined;

	constructor(options: ShareConnectionOptions) {
		this.#server = origin(options.server);
		this.#secret = options.secret;
		this.#fetch = options.fetch ?? ((url) => fetch(url));
		this.#openSocketWith = options.openSocket ?? ((url) => new WebSocket(url) as SocketLike);
		this.#pollIntervalMs = options.pollIntervalMs ?? 5_000;
		this.#pingIntervalMs = options.pingIntervalMs ?? 30_000;
		this.#minBackoffMs = options.minBackoffMs ?? 1_000;
		this.#maxBackoffMs = options.maxBackoffMs ?? 30_000;
		this.#random = options.random ?? Math.random;
	}

	on(type: "state", listener: (state: ConnectionState) => void): () => void;
	on(type: "update", listener: (update: ShareUpdate) => void): () => void;
	on(
		type: "state" | "update",
		listener: ((state: ConnectionState) => void) | ((update: ShareUpdate) => void),
	): () => void {
		const listeners = this.#listeners[type] as Set<typeof listener>;
		listeners.add(listener);
		return () => {
			listeners.delete(listener);
		};
	}

	/** Starts following the share. Calling it again does nothing. */
	start(): void {
		if (this.#started || this.#closed) {
			return;
		}
		this.#started = true;
		void this.#run();
	}

	/** Stops for good; nothing is emitted afterwards. */
	close(): void {
		this.#closed = true;
		this.#teardown();
	}

	/**
	 * Checks the connection now instead of at the next timer: call it when the
	 * page becomes visible again or the network comes back.
	 */
	refresh(): void {
		if (!this.#started || this.#done()) {
			return;
		}
		const socket = this.#socket;
		if (socket && this.#greeted) {
			const asked = Date.now();
			try {
				socket.send("ping");
			} catch {
				this.#socketLost(socket);
				return;
			}
			stopTimer(this.#probeTimer);
			this.#probeTimer = setTimeout(() => {
				if (this.#socket === socket && this.#lastHeard < asked) {
					this.#socketLost(socket);
				}
			}, 5_000);
			return;
		}
		this.#attempt = 0;
		stopTimer(this.#reconnectTimer);
		this.#reconnectTimer = undefined;
		stopTimer(this.#pollTimer);
		this.#pollTimer = undefined;
		this.#schedulePoll(0);
		if (!socket && this.#keys) {
			this.#openSocket();
		}
	}

	/** The relay's clock, to measure the time left to `expiresAt`. */
	serverNow(): number {
		return Date.now() + this.#clockOffset;
	}

	/** How long ago the relay received the newest position, in milliseconds; `null` before the first one. */
	age(): number | null {
		return this.lastUpdate ? Math.max(0, this.serverNow() - this.lastUpdate.receivedAt) : null;
	}

	#done(): boolean {
		return this.#closed || this.state === "ended" || this.state === "not_found";
	}

	#setState(state: ConnectionState): void {
		if (this.#closed || this.state === state) {
			return;
		}
		this.state = state;
		for (const listener of this.#listeners.state) {
			listener(state);
		}
	}

	#teardown(): void {
		stopTimer(this.#pollTimer);
		stopTimer(this.#reconnectTimer);
		stopTimer(this.#connectTimer);
		stopTimer(this.#probeTimer);
		stopTimer(this.#pingTimer);
		this.#pollTimer = this.#reconnectTimer = this.#connectTimer = this.#probeTimer = undefined;
		this.#pingTimer = undefined;
		const socket = this.#socket;
		this.#socket = null;
		this.#greeted = false;
		this.transport = null;
		if (socket) {
			try {
				socket.close(1000);
			} catch {
				// Already closed.
			}
		}
	}

	#finish(state: "ended" | "not_found", reason: "stopped" | "expired" | null = null): void {
		if (this.#done()) {
			return;
		}
		this.endReason = reason;
		this.#teardown();
		this.#setState(state);
	}

	async #run(): Promise<void> {
		try {
			this.#keys = await deriveShare(this.#secret);
		} catch {
			this.#setState("error");
			return;
		}
		this.id = this.#keys.id;
		if (this.#closed) {
			return;
		}
		// The snapshot first: it says at once whether the share exists and
		// gives the last position without waiting for the socket.
		await this.#poll();
		if (this.#done()) {
			return;
		}
		this.#openSocket();
		if (!this.#greeted) {
			this.#schedulePoll(this.#pollIntervalMs);
		}
	}

	#schedulePoll(delay: number): void {
		if (this.#pollTimer !== undefined || this.#done() || !this.#keys) {
			return;
		}
		this.#pollTimer = setTimeout(() => {
			this.#pollTimer = undefined;
			void this.#poll().then(() => {
				if (!this.#greeted) {
					this.#schedulePoll(this.#pollIntervalMs);
				}
			});
		}, delay);
	}

	async #poll(): Promise<void> {
		const keys = this.#keys;
		if (!keys) {
			return;
		}
		let status: number;
		let body: unknown;
		try {
			const response = await this.#fetch(`${this.#server}${API_PREFIX}/shares/${keys.id}`);
			status = response.status;
			body = status === 200 ? await response.json() : null;
		} catch {
			status = 0;
		}
		// A socket that said hello meanwhile is the fresher source.
		if (this.#done() || this.#greeted) {
			return;
		}
		if (status === 404) {
			this.#finish(this.#seen ? "ended" : "not_found");
			return;
		}
		if (status !== 200 || typeof body !== "object" || body === null) {
			this.transport = null;
			this.#setState("reconnecting");
			return;
		}
		const snapshot = body as Record<string, unknown>;
		this.#seen = true;
		this.transport = "polling";
		this.#syncClock(snapshot.serverTime);
		if (typeof snapshot.createdAt === "number") {
			this.createdAt = snapshot.createdAt;
		}
		if (typeof snapshot.expiresAt === "number" || snapshot.expiresAt === null) {
			this.expiresAt = snapshot.expiresAt;
			this.endKnown = true;
		}
		const viewers = typeof snapshot.viewers === "number" ? snapshot.viewers : null;
		if (isRelayedUpdate(snapshot.update)) {
			await this.#enqueue(snapshot.update, viewers);
		} else {
			this.#setState("live");
		}
	}

	#openSocket(): void {
		const keys = this.#keys;
		if (this.#done() || !keys || this.#socket) {
			return;
		}
		const url = new URL(`${API_PREFIX}/shares/${keys.id}/ws`, this.#server);
		url.protocol = url.protocol === "https:" ? "wss:" : "ws:";
		let socket: SocketLike;
		try {
			socket = this.#openSocketWith(url.href);
		} catch {
			this.#scheduleReconnect();
			return;
		}
		this.#socket = socket;
		this.#greeted = false;
		socket.addEventListener("open", () => {
			if (this.#socket === socket) {
				this.#lastHeard = Date.now();
			}
		});
		socket.addEventListener("message", (event) => {
			if (this.#socket === socket) {
				this.#onMessage(socket, event.data);
			}
		});
		socket.addEventListener("close", () => this.#socketLost(socket));
		socket.addEventListener("error", () => this.#socketLost(socket));
		stopTimer(this.#connectTimer);
		this.#connectTimer = setTimeout(() => {
			if (this.#socket === socket && !this.#greeted) {
				this.#socketLost(socket);
			}
		}, 10_000);
	}

	#onMessage(socket: SocketLike, data: unknown): void {
		this.#lastHeard = Date.now();
		if (typeof data !== "string" || data === "pong") {
			return;
		}
		let message: Record<string, unknown>;
		try {
			const parsed: unknown = JSON.parse(data);
			if (typeof parsed !== "object" || parsed === null) {
				return;
			}
			message = parsed as Record<string, unknown>;
		} catch {
			return;
		}
		if (message.type === "hello") {
			this.#greeted = true;
			this.#seen = true;
			this.#attempt = 0;
			this.transport = "socket";
			stopTimer(this.#connectTimer);
			stopTimer(this.#pollTimer);
			this.#connectTimer = this.#pollTimer = undefined;
			this.#syncClock(message.serverTime);
			if (typeof message.expiresAt === "number" || message.expiresAt === null) {
				this.expiresAt = message.expiresAt;
				this.endKnown = true;
			}
			this.#startPing(socket);
			if (isRelayedUpdate(message.update)) {
				void this.#enqueue(message.update);
			} else {
				this.#setState("live");
			}
		} else if (message.type === "update") {
			if (isRelayedUpdate(message.update)) {
				void this.#enqueue(message.update);
			}
		} else if (message.type === "ended") {
			this.#finish(
				"ended",
				message.reason === "expired" ? "expired" : message.reason === "stopped" ? "stopped" : null,
			);
		}
	}

	#startPing(socket: SocketLike): void {
		stopTimer(this.#pingTimer);
		this.#pingTimer = setInterval(() => {
			if (this.#socket !== socket) {
				return;
			}
			// Two unanswered pings: the network went away without closing the socket.
			if (Date.now() - this.#lastHeard > 2 * this.#pingIntervalMs + 5_000) {
				this.#socketLost(socket);
				return;
			}
			try {
				socket.send("ping");
			} catch {
				this.#socketLost(socket);
			}
		}, this.#pingIntervalMs);
	}

	#socketLost(socket: SocketLike): void {
		if (this.#socket !== socket) {
			return;
		}
		this.#socket = null;
		this.#greeted = false;
		stopTimer(this.#connectTimer);
		stopTimer(this.#probeTimer);
		stopTimer(this.#pingTimer);
		this.#connectTimer = this.#probeTimer = undefined;
		this.#pingTimer = undefined;
		try {
			socket.close(1000);
		} catch {
			// Already closed.
		}
		if (this.#done()) {
			return;
		}
		if (this.transport === "socket") {
			this.transport = null;
			this.#setState("reconnecting");
		}
		this.#schedulePoll(0);
		this.#scheduleReconnect();
	}

	#scheduleReconnect(): void {
		if (this.#reconnectTimer !== undefined || this.#done()) {
			return;
		}
		const ceiling = Math.min(this.#maxBackoffMs, this.#minBackoffMs * 2 ** this.#attempt);
		this.#attempt += 1;
		const delay = ceiling / 2 + this.#random() * (ceiling / 2);
		this.#reconnectTimer = setTimeout(() => {
			this.#reconnectTimer = undefined;
			this.#openSocket();
		}, delay);
	}

	#syncClock(serverTime: unknown): void {
		if (typeof serverTime === "number") {
			this.#clockOffset = serverTime - Date.now();
		}
	}

	/** Positions are decrypted one after the other so they stay in order. */
	#enqueue(update: RelayedUpdate, viewers: number | null = null): Promise<void> {
		this.#queue = this.#queue.then(() => this.#apply(update, viewers));
		return this.#queue;
	}

	async #apply(update: RelayedUpdate, viewers: number | null): Promise<void> {
		const keys = this.#keys;
		if (this.#done() || !keys) {
			return;
		}
		let payload: SharePayload;
		try {
			payload = await decryptUpdate(keys.key, keys.id, update);
		} catch (error) {
			if (!this.#done()) {
				this.#setState(
					error instanceof ShareDecodeError && error.kind === "bad_payload" ? "error" : "bad_key",
				);
			}
			return;
		}
		if (this.#done()) {
			return;
		}
		if (payload.seq > this.#lastSeq) {
			this.#lastSeq = payload.seq;
			this.lastUpdate = { payload, receivedAt: update.receivedAt, viewers };
			this.#setState("live");
			for (const listener of this.#listeners.update) {
				listener(this.lastUpdate);
			}
		} else {
			this.#setState("live");
		}
	}
}
