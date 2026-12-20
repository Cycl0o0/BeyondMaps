import { exports } from "cloudflare:workers";
import {
	type Bytes,
	deriveShare,
	encryptUpdate,
	hashToken,
	newSecret,
	newToken,
	type SharePayload,
	type SocketLike,
} from "../../shared/protocol.ts";

export const ORIGIN = "https://maps.test";
/** The admin key of the test Worker (vitest.config.ts). */
export const ADMIN_KEY = "admin-key-of-the-test-suite";

export const MINUTE = 60_000;
export const DAY = 24 * 60 * MINUTE;

export interface CallOptions {
	bearer?: string;
	json?: unknown;
	body?: BodyInit;
	headers?: Record<string, string>;
}

/** A request to the Worker under test. */
export function call(method: string, path: string, options: CallOptions = {}): Promise<Response> {
	const headers = new Headers(options.headers);
	if (options.bearer !== undefined) {
		headers.set("Authorization", `Bearer ${options.bearer}`);
	}
	let body = options.body;
	if (options.json !== undefined) {
		headers.set("Content-Type", "application/json");
		body = JSON.stringify(options.json);
	}
	return exports.default.fetch(new Request(ORIGIN + path, { method, headers, body }));
}

export interface TestMember {
	id: string;
	name: string;
	key: string;
	createdAt: number;
}

export async function addMember(name = "Tester"): Promise<TestMember> {
	const response = await call("POST", "/api/v1/admin/members", {
		bearer: ADMIN_KEY,
		json: { name },
	});
	if (response.status !== 201) {
		throw new Error(`adding a member answered ${response.status}`);
	}
	return response.json();
}

export interface ListedMember {
	id: string;
	name: string;
	createdAt: number;
	revokedAt: number | null;
	lastUsedAt: number | null;
	activeShares: number;
}

export async function listed(memberId: string): Promise<ListedMember> {
	const response = await call("GET", "/api/v1/admin/members", { bearer: ADMIN_KEY });
	const { members } = await response.json<{ members: ListedMember[] }>();
	const member = members.find((m) => m.id === memberId);
	if (!member) {
		throw new Error("the member is not listed");
	}
	return member;
}

export interface TestShare {
	secret: Bytes;
	id: string;
	key: CryptoKey;
	writeToken: string;
	writeTokenHash: string;
	expiresAt: number;
}

/** The keys of a share that does not exist yet. */
export async function prepareShare(ttlMs = 10 * MINUTE): Promise<TestShare> {
	const secret = newSecret();
	const writeToken = newToken();
	return {
		secret,
		...(await deriveShare(secret)),
		writeToken,
		writeTokenHash: await hashToken(writeToken),
		expiresAt: Date.now() + ttlMs,
	};
}

export function putShare(
	memberKey: string | undefined,
	share: TestShare,
	body?: unknown,
): Promise<Response> {
	return call("PUT", `/api/v1/shares/${share.id}`, {
		bearer: memberKey,
		json: body ?? { writeTokenHash: share.writeTokenHash, expiresAt: share.expiresAt },
	});
}

export async function createShare(memberKey: string, ttlMs = 10 * MINUTE): Promise<TestShare> {
	const share = await prepareShare(ttlMs);
	const response = await putShare(memberKey, share);
	if (response.status !== 201) {
		throw new Error(`creating a share answered ${response.status}`);
	}
	return share;
}

export function position(seq: number, extra: Partial<SharePayload> = {}): SharePayload {
	return {
		v: 1,
		seq,
		t: Date.now(),
		lat: 46.118 + seq / 10_000,
		lon: -0.4298,
		acc: 4,
		name: "Tester",
		...extra,
	};
}

/** Publishes position `seq` the way the phone does. */
export async function publish(
	share: TestShare,
	seq: number,
	extra: Partial<SharePayload> = {},
): Promise<Response> {
	const sealed = await encryptUpdate(share.key, share.id, position(seq, extra));
	return call("POST", `/api/v1/shares/${share.id}/updates`, {
		bearer: share.writeToken,
		json: { seq, ...sealed },
	});
}

export function sleep(ms: number): Promise<void> {
	return new Promise((resolve) => setTimeout(resolve, ms));
}

/** Waits until `check` holds; fails after `timeoutMs`. */
export async function until(check: () => boolean, timeoutMs = 3_000): Promise<void> {
	const deadline = Date.now() + timeoutMs;
	while (!check()) {
		if (Date.now() > deadline) {
			throw new Error("timed out waiting for a condition");
		}
		await sleep(5);
	}
}

/** Waits until the relay counts `count` viewers on a share. */
export async function viewers(shareId: string, count: number, timeoutMs = 3_000): Promise<void> {
	const deadline = Date.now() + timeoutMs;
	for (;;) {
		const snapshot = await (
			await call("GET", `/api/v1/shares/${shareId}`)
		).json<{ viewers: number }>();
		if (snapshot.viewers === count) {
			return;
		}
		if (Date.now() > deadline) {
			throw new Error(`the relay counts ${snapshot.viewers} viewers, not ${count}`);
		}
		await sleep(5);
	}
}

/** A viewer's WebSocket, with what it received kept in order. */
export class TestSocket {
	closed: { code: number; reason: string } | null = null;
	#ws: WebSocket;
	#received: string[] = [];
	#read = 0;

	constructor(ws: WebSocket) {
		this.#ws = ws;
		ws.addEventListener("message", (event) => {
			this.#received.push(String(event.data));
		});
		ws.addEventListener("close", (event) => {
			this.closed = { code: event.code, reason: event.reason };
		});
		ws.accept();
	}

	/** The next message not yet read. */
	async next(timeoutMs = 3_000): Promise<string> {
		await until(() => this.#received.length > this.#read, timeoutMs);
		return this.#received[this.#read++]!;
	}

	async nextJson<T = Record<string, any>>(timeoutMs?: number): Promise<T> {
		return JSON.parse(await this.next(timeoutMs)) as T;
	}

	/** Messages received and not yet read. */
	get pending(): number {
		return this.#received.length - this.#read;
	}

	async closure(timeoutMs = 3_000): Promise<{ code: number; reason: string }> {
		await until(() => this.closed !== null, timeoutMs);
		return this.closed!;
	}

	send(text: string): void {
		this.#ws.send(text);
	}

	close(): void {
		try {
			this.#ws.close(1000);
		} catch {
			// Already closed.
		}
	}
}

/** The answer to a WebSocket upgrade on a share. */
export function upgrade(shareId: string): Promise<Response> {
	return call("GET", `/api/v1/shares/${shareId}/ws`, { headers: { Upgrade: "websocket" } });
}

export async function watch(shareId: string): Promise<TestSocket> {
	const response = await upgrade(shareId);
	if (response.status !== 101 || !response.webSocket) {
		throw new Error(`the upgrade answered ${response.status}`);
	}
	return new TestSocket(response.webSocket);
}

/**
 * `ShareConnection` transports that reach the Worker under test. `sockets`
 * lets a test refuse them, to exercise the polling fallback.
 */
export function transport(options: { sockets?: () => boolean } = {}) {
	const opened: Array<{ drop(): void }> = [];
	return {
		opened,
		fetch: (url: string) => exports.default.fetch(new Request(url)),
		openSocket(url: string): SocketLike {
			const listeners: Record<string, Array<(event: { data?: unknown }) => void>> = {
				open: [],
				message: [],
				close: [],
				error: [],
			};
			const emit = (type: string, event: { data?: unknown } = {}) => {
				for (const listener of listeners[type]!) {
					listener(event);
				}
			};
			let ws: WebSocket | null = null;
			let closed = false;
			const refuse = () => {
				emit("error");
				emit("close");
			};
			if (options.sockets && !options.sockets()) {
				queueMicrotask(refuse);
			} else {
				exports.default
					.fetch(new Request(url.replace(/^ws/, "http"), { headers: { Upgrade: "websocket" } }))
					.then((response) => {
						if (response.status !== 101 || !response.webSocket) {
							refuse();
							return;
						}
						ws = response.webSocket;
						ws.addEventListener("message", (event) => emit("message", { data: event.data }));
						ws.addEventListener("close", () => emit("close"));
						ws.accept();
						if (closed) {
							ws.close(1000);
							return;
						}
						emit("open");
					}, refuse);
			}
			opened.push({
				// What a network failure looks like to the page.
				drop() {
					ws?.close(1000);
					emit("close");
				},
			});
			return {
				send(data) {
					if (!ws) {
						throw new Error("the socket is not open");
					}
					ws.send(data);
				},
				close(code, reason) {
					closed = true;
					ws?.close(code, reason);
				},
				addEventListener(type, listener) {
					listeners[type]!.push(listener);
				},
			};
		},
	};
}
