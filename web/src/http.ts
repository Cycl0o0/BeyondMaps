/** What every page has in common: nothing from elsewhere, nowhere to be framed, nothing sent by a form. */
const BASE_POLICY = "default-src 'none'; base-uri 'none'; form-action 'none'; frame-ancestors 'none'; object-src 'none'; manifest-src 'self'; font-src 'self'";

/** The page that asks for the password: its own files, and this server. */
export const LOGIN_POLICY = `${BASE_POLICY}; script-src 'self'; style-src 'self'; img-src 'self'; connect-src 'self'`;

/** Where the style and the tiles of Mapbox's map come from, and where its library counts the maps it makes. */
const MAPBOX = "data: blob: https://api.mapbox.com https://*.tiles.mapbox.com https://events.mapbox.com";

/** A page with Mapbox's map. `wasm-unsafe-eval` lets its renderer open compressed buildings, and no text be run as code. */
const MAPBOX_PAGE = `${BASE_POLICY}; script-src 'self' 'wasm-unsafe-eval'; style-src 'self'; worker-src 'self' blob:; child-src 'self' blob:; img-src 'self' data: blob: https://api.mapbox.com; connect-src 'self' ${MAPBOX}`;

/** The app. Its map comes from Mapbox, everything else through this server. */
export const APP_POLICY = MAPBOX_PAGE;

/** Where the tiles of OpenStreetMap come from, for a live position when Mapbox's map cannot be had. */
const TILES = "https://tiles.openfreemap.org";

/** The page of a live position. Its WebSocket is named in full: not every browser takes `'self'` for one. */
export function livePolicy(url: URL): string {
	return `${MAPBOX_PAGE} ${TILES} ${url.protocol === "http:" ? "ws" : "wss"}://${url.host}`;
}

/** The part of a map that runs beside its page has a policy of its own: it reads the tiles, and that is all. */
export const TILES_POLICY = `default-src 'none'; script-src 'self'; connect-src ${TILES}`;

/** That of Mapbox reads those of the other makers too, through this server, and opens compressed buildings. */
export const MAPBOX_TILES_POLICY = `default-src 'none'; script-src 'self' 'wasm-unsafe-eval'; connect-src 'self' ${MAPBOX}`;

/**
 * What another site said, and only passes through here: data, a tile, a picture. Opened by itself it would be a page of
 * this site, so it is one that can do nothing.
 */
export const PASSING_POLICY = "default-src 'none'; frame-ancestors 'none'; sandbox";

/** Sent with every response the Worker makes. */
const COMMON_HEADERS = {
	"Referrer-Policy": "no-referrer",
	"X-Content-Type-Options": "nosniff",
	"X-Robots-Tag": "noindex, nofollow",
	// Once over TLS, never again without: for this very host, and not for its neighbours.
	"Strict-Transport-Security": "max-age=31536000",
	"Cross-Origin-Resource-Policy": "same-origin",
} as const;

/** Whether a policy lets what it is sent with speak to Mapbox: a page with its map, or the reader of its tiles. */
const speaksToMapbox = (policy: string): boolean => policy.includes("https://api.mapbox.com");

/**
 * Sent with every page and file. The position is asked for by the app's own pages only; nothing else of the machine is.
 *
 * What speaks to Mapbox tells it the name of this site and nothing after it: a token that is held to one site is
 * checked against that name. What is looked at on the page is in no address it sends, and no other site is told
 * anything: a link that leads out says nothing of where it was followed from (`away`, app/ui/components.tsx).
 */
export function pageHeaders(policy: string): Record<string, string> {
	const own = policy === APP_POLICY ? "(self)" : "()";
	return {
		"Content-Security-Policy": policy,
		"Permissions-Policy": `geolocation=${own}, microphone=${own}, camera=(), payment=(), usb=()`,
		"Cross-Origin-Opener-Policy": "same-origin",
		"X-Frame-Options": "DENY",
		...COMMON_HEADERS,
		...(speaksToMapbox(policy) ? { "Referrer-Policy": "strict-origin" } : {}),
	};
}

export function json(body: unknown, status = 200, headers: Record<string, string> = {}): Response {
	return new Response(JSON.stringify(body), {
		status,
		headers: {
			"Content-Type": "application/json; charset=utf-8",
			"Cache-Control": "no-store",
			...COMMON_HEADERS,
			...headers,
		},
	});
}

/** An error, as `{"error":"<code>"}`. */
export function fail(status: number, code: string, headers: Record<string, string> = {}): Response {
	return json({ error: code }, status, headers);
}

export function noContent(): Response {
	return new Response(null, {
		status: 204,
		headers: { "Cache-Control": "no-store", ...COMMON_HEADERS },
	});
}

export function notFoundPage(): Response {
	return new Response("Not found\n", {
		status: 404,
		headers: {
			"Content-Type": "text/plain; charset=utf-8",
			"Cache-Control": "no-store",
			...pageHeaders(LOGIN_POLICY),
		},
	});
}

/** The token of an `Authorization: Bearer …` header. */
export function bearerToken(request: Request): string | null {
	const match = /^Bearer ([A-Za-z0-9._~+/=-]{1,512})$/.exec(
		request.headers.get("Authorization") ?? "",
	);
	return match ? match[1]! : null;
}

export type Body = { ok: true; value: unknown } | { ok: false; status: 400 | 413; error: string };

/** Reads a JSON body of at most `limit` bytes without buffering more than that. */
export async function readJson(request: Request, limit: number): Promise<Body> {
	const declared = Number(request.headers.get("Content-Length") ?? "0");
	if (declared > limit) {
		return { ok: false, status: 413, error: "body_too_large" };
	}
	if (!request.body) {
		return { ok: false, status: 400, error: "invalid_json" };
	}
	const chunks: Uint8Array[] = [];
	let size = 0;
	const reader = request.body.getReader();
	for (;;) {
		const { done, value } = await reader.read();
		if (done) {
			break;
		}
		size += value.byteLength;
		if (size > limit) {
			await reader.cancel();
			return { ok: false, status: 413, error: "body_too_large" };
		}
		chunks.push(value);
	}
	const bytes = new Uint8Array(size);
	let offset = 0;
	for (const chunk of chunks) {
		bytes.set(chunk, offset);
		offset += chunk.byteLength;
	}
	try {
		return {
			ok: true,
			value: JSON.parse(new TextDecoder("utf-8", { fatal: true, ignoreBOM: false }).decode(bytes)),
		};
	} catch {
		return { ok: false, status: 400, error: "invalid_json" };
	}
}

/** Lets this much through, then breaks off: the length a site announces may be missing, or wrong. */
export function atMost(limit: number): TransformStream<Uint8Array, Uint8Array> {
	let passed = 0;
	return new TransformStream({
		transform(chunk, controller) {
			passed += chunk.byteLength;
			if (passed > limit) {
				controller.error(new RangeError("too large"));
			} else {
				controller.enqueue(chunk);
			}
		},
	});
}
