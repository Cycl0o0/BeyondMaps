import type { Json } from "./json.ts";

/** Why a service gave no answer, in the terms the interface explains. */
export type Failure =
	/** No key on the server for this service. */
	| "NoKey"
	/** The key was refused: revoked, expired or mistyped. */
	| "KeyRefused"
	/** The key is good, but not for this. */
	| "Forbidden"
	| "NotFound"
	| "RateLimited"
	/** The web's share of the free allowance is spent. */
	| "OverAllowance"
	/** On a site open to all: what it gives in a day is spent, its own day or this visitor's part of it. */
	| "OverDay"
	| "BadRequest"
	| "ServerError"
	| "Timeout"
	| "Offline"
	| "BadAnswer";

export class ServiceError extends Error {
	constructor(
		readonly failure: Failure,
		readonly source: string,
		detail?: string | null,
	) {
		super(`${source}: ${failure}${detail ? ` (${detail})` : ""}`);
		this.name = "ServiceError";
	}
}

/** The way to a service, through this site's own server, which has the keys. */
export type Door = "mapbox" | "here" | "tomtom" | "esri" | "yelp" | "tripadvisor" | "accuweather" | "transitous" | "valhalla" | "overpass" | "grok";

export type Query = Record<string, string | number | boolean | null | undefined | readonly string[]>;

export function queryOf(query: Query): string {
	const out = new URLSearchParams();
	for (const [k, v] of Object.entries(query)) {
		if (v === null || v === undefined) continue;
		if (Array.isArray(v)) for (const one of v) out.append(k, one);
		else out.append(k, String(v));
	}
	const text = out.toString();
	return text === "" ? "" : `?${text}`;
}

/** Called when the session is over: the app goes back to the password. */
let onSignedOut = () => {};
export const whenSignedOut = (then: () => void): void => {
	onSignedOut = then;
};
/** For the requests that go to this site itself. */
export const signedOut = (): void => onSignedOut();

/** What the server of this site says itself, apart from what it passes on. */
export function failureOf(status: number): Failure {
	if (status === 401 || status === 498 || status === 499) return "KeyRefused";
	if (status === 403) return "Forbidden";
	if (status === 404) return "NotFound";
	if (status === 429) return "RateLimited";
	return status >= 400 && status < 500 ? "BadRequest" : "ServerError";
}

async function refusal(source: string, response: Response): Promise<ServiceError> {
	const said = (await response.json().catch(() => null)) as { error?: string; status?: number; detail?: string } | null;
	switch (said?.error) {
		case "over_allowance":
			return new ServiceError("OverAllowance", source);
		case "over_day":
			return new ServiceError("OverDay", source);
		case "no_key":
			return new ServiceError("NoKey", source);
		case "timeout":
			return new ServiceError("Timeout", source);
		case "unreachable":
			return new ServiceError("Offline", source);
		case "refused":
			return new ServiceError(failureOf(said.status ?? 500), source, `HTTP ${said.status} ${said.detail ?? ""}`);
	}
	if (response.status === 401) {
		onSignedOut();
		return new ServiceError("Forbidden", source, "signed out");
	}
	return new ServiceError(failureOf(response.status), source, `HTTP ${response.status}`);
}

export interface Ask {
	query?: Query;
	body?: unknown;
	headers?: Record<string, string>;
	signal?: AbortSignal;
}

async function send(source: string, door: Door, path: string, ask: Ask): Promise<Response> {
	let response: Response;
	try {
		response = await fetch(`/api/maps/${door}/${path}${queryOf(ask.query ?? {})}`, {
			method: ask.body === undefined ? "GET" : "POST",
			headers: { ...(ask.body === undefined ? {} : { "Content-Type": "application/json" }), ...ask.headers },
			...(ask.body === undefined ? {} : { body: JSON.stringify(ask.body) }),
			...(ask.signal ? { signal: ask.signal } : {}),
		});
	} catch (error) {
		if (ask.signal?.aborted) throw ask.signal.reason ?? error;
		throw new ServiceError("Offline", source);
	}
	if (!response.ok) {
		const refused = await refusal(source, response);
		// A refusal is written in the console, or it would be seen nowhere.
		if (refused.failure !== "OverAllowance" && refused.failure !== "OverDay") console.warn(refused.message.slice(0, 300));
		throw refused;
	}
	return response;
}

export async function json(source: string, door: Door, path: string, ask: Ask = {}): Promise<Json> {
	const response = await send(source, door, path, ask);
	try {
		return await response.json();
	} catch (error) {
		if (ask.signal?.aborted) throw ask.signal.reason ?? error;
		throw new ServiceError("BadAnswer", source, "not JSON");
	}
}

/**
 * An answer with the moment this site's server gave it. The browser keeps some answers a while (`keep`, src/maps.ts):
 * one it gives again is as old as when it first came, not as new as when it is read.
 */
export async function dated(source: string, door: Door, path: string, ask: Ask = {}): Promise<{ value: Json; at: number }> {
	const response = await send(source, door, path, ask);
	const at = Date.parse(response.headers.get("Date") ?? "");
	try {
		return { value: await response.json(), at: Number.isFinite(at) ? at : Date.now() };
	} catch (error) {
		if (ask.signal?.aborted) throw ask.signal.reason ?? error;
		throw new ServiceError("BadAnswer", source, "not JSON");
	}
}

/** An answer that is not text: a tile, an image. */
export async function bytes(source: string, door: Door, path: string, ask: Ask = {}): Promise<ArrayBuffer> {
	return (await send(source, door, path, ask)).arrayBuffer();
}

export type Result<T> = { ok: true; value: T } | { ok: false; failure: Failure };

/** Runs [act], turning a failure into a value. Past [limitMs], what it asked for is given up. */
export async function attempt<T>(limitMs: number, act: (signal: AbortSignal) => Promise<T>): Promise<Result<T>> {
	const clock = new AbortController();
	const timer = setTimeout(() => clock.abort(new ServiceError("Timeout", "request")), limitMs);
	const late = new Promise<never>((_, reject) => clock.signal.addEventListener("abort", () => reject(clock.signal.reason), { once: true }));
	try {
		return { ok: true, value: await Promise.race([act(clock.signal), late]) };
	} catch (error) {
		// An answer of an unforeseen shape is that service's failure, not the app's.
		if (!(error instanceof ServiceError)) console.warn("unreadable answer", error);
		return { ok: false, failure: error instanceof ServiceError ? error.failure : "BadAnswer" };
	} finally {
		clearTimeout(timer);
	}
}

export const valueOr = <T, D>(r: Result<T>, otherwise: D): T | D => (r.ok ? r.value : otherwise);

/** Keeps requests to a shared community server apart, as its operators ask. */
export function pace(intervalMs: number): () => Promise<void> {
	let next = 0;
	return async () => {
		const now = performance.now();
		const wait = Math.max(0, next - now);
		next = Math.max(now, next) + intervalMs;
		if (wait > 0) await new Promise((resolve) => setTimeout(resolve, wait));
	};
}

/** The lines of an answer as they come: words written while they are read. */
export async function* lines(source: string, door: Door, path: string, ask: Ask = {}): AsyncGenerator<string> {
	const response = await send(source, door, path, ask);
	const reader = response.body?.getReader();
	if (!reader) throw new ServiceError("BadAnswer", source, "no body");
	const decoder = new TextDecoder();
	let buffer = "";
	try {
		while (true) {
			const { done, value } = await reader.read();
			if (done) break;
			buffer += decoder.decode(value, { stream: true });
			let end = buffer.indexOf("\n");
			while (end >= 0) {
				yield buffer.slice(0, end).replace(/\r$/, "");
				buffer = buffer.slice(end + 1);
				end = buffer.indexOf("\n");
			}
		}
		if (buffer !== "") yield buffer;
	} catch (error) {
		if (ask.signal?.aborted) throw ask.signal.reason ?? error;
		// Cut in the middle, by the network or by this site's server.
		throw new ServiceError("Offline", source, "cut");
	} finally {
		reader.releaseLock();
	}
}
