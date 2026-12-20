import { site } from "../shared/site.ts";
import { atMost, fail, pageHeaders, PASSING_POLICY } from "./http.ts";
import { password } from "./session.ts";
import { ASKED_BY, log, sameHash, toBase64Url } from "./util.ts";

/**
 * The photos of places are anywhere: at the places' own sites, in the stores of Mapbox and Yelp. This server fetches
 * them in its own name (`ASKED_BY`), so that the page needs no site but its own, and no other site learns who looks. It
 * fetches only what a service named: each address leaves here with a seal, and is refused without it.
 */

export const PHOTO_PATH = "/api/photo/";
const MAX_BYTES = 12 * 1024 * 1024;
const TIMEOUT_MS = 15_000;
/** Sixteen bytes of the seal are enough: no one can make one up. */
const SEAL_LENGTH = 22;
/** A picture may have moved; not for ever. */
const MAX_MOVES = 3;
/** Pictures only, and none that is a document: an SVG opened by itself would be a page of this site. Said once, and in full. */
const PICTURE = /^\s*image\/(jpeg|png|webp|avif|gif)\s*(?:;[^,]*)?$/i;

const encoder = new TextEncoder();

/**
 * An address a picture may be fetched at: a public name, over TLS, as anyone would ask for it. Not a number, nor a
 * machine of some inner network, nor with a password in it: neither from a service, nor from a site that sends on.
 */
function isPublic(url: URL): boolean {
	return (
		url.protocol === "https:" && url.port === "" && url.username === "" && url.password === "" &&
		/^(?:[a-z0-9_](?:[a-z0-9_-]{0,62})\.)+(?:[a-z][a-z0-9-]{1,62})$/.test(url.hostname) && !/\.(?:local|localhost|internal|lan|home|arpa|onion)$/.test(url.hostname)
	);
}

/** The secret of a public site, as this copy of the Worker last read it. */
let own: string | null = null;

/**
 * What the seals are made with: what the password left behind, where there is one; on a public site, a secret of its
 * own that the counter keeps (quota.ts). Null where there is neither: nobody was ever given a seal.
 */
async function secretOf(env: Env, ctx: ExecutionContext): Promise<string | null> {
	const known = password(env)?.proofHash;
	if (known !== undefined) {
		return known;
	}
	if (!site.public) {
		return null;
	}
	own ??= await ctx.exports.Counter.getByName("counter").secret();
	return own;
}

async function seal(address: string, secret: string): Promise<string> {
	const bytes = await crypto.subtle.digest("SHA-256", encoder.encode(`beyondmaps/photo/${secret}`));
	const key = await crypto.subtle.importKey("raw", bytes, { name: "HMAC", hash: "SHA-256" }, false, ["sign"]);
	return toBase64Url(new Uint8Array(await crypto.subtle.sign("HMAC", key, encoder.encode(address)))).slice(0, SEAL_LENGTH);
}

const sealed = async (address: string, secret: string): Promise<string> => `${PHOTO_PATH}${await seal(address, secret)}/${toBase64Url(encoder.encode(address))}`;

type Node = Record<string, unknown>;

/** Every photo an answer names, led through here: the lists of `photos` of Mapbox, the `image_url` of Yelp. */
export async function sealPhotos(text: string, env: Env, ctx: ExecutionContext): Promise<string> {
	let answer: unknown;
	try {
		answer = JSON.parse(text);
	} catch {
		return text;
	}
	const secret = await secretOf(env, ctx);
	if (secret === null) {
		return text;
	}
	const lead = async (node: Node, name: string): Promise<void> => {
		const address = node[name];
		if (typeof address === "string" && address.startsWith("https://")) {
			node[name] = await sealed(address, secret);
		}
	};
	const walk = async (node: unknown): Promise<void> => {
		if (typeof node !== "object" || node === null) {
			return;
		}
		if (Array.isArray(node)) {
			await Promise.all(node.map(walk));
			return;
		}
		await lead(node as Node, "image_url");
		for (const [name, value] of Object.entries(node)) {
			if (name === "photos" && Array.isArray(value)) {
				await Promise.all(value.filter((photo) => typeof photo === "object" && photo !== null).map((photo) => lead(photo as Node, "url")));
			} else {
				await walk(value);
			}
		}
	};
	await walk(answer);
	return JSON.stringify(answer);
}

/** The picture at a sealed address: what follows [PHOTO_PATH]. */
export async function photo(path: string, env: Env, ctx: ExecutionContext): Promise<Response> {
	const match = /^([A-Za-z0-9_-]{22})\/([A-Za-z0-9_-]{8,4000})$/.exec(path);
	if (!match) {
		return fail(404, "not_found");
	}
	let address: string;
	try {
		address = new TextDecoder("utf-8", { fatal: true, ignoreBOM: false }).decode(Uint8Array.from(atob(match[2]!.replaceAll("-", "+").replaceAll("_", "/")), (c) => c.charCodeAt(0)));
	} catch {
		return fail(404, "not_found");
	}
	// Without a secret there is nobody to have been given a seal.
	const secret = await secretOf(env, ctx);
	if (secret === null || !sameHash(await seal(address, secret), match[1]!)) {
		return fail(404, "not_found");
	}
	let answer: Response;
	try {
		answer = await follow(address);
	} catch {
		return fail(504, "unreachable");
	}
	const kind = PICTURE.exec(answer.headers.get("Content-Type") ?? "")?.[1]?.toLowerCase();
	if (answer.status !== 200 || kind === undefined || !answer.body || Number(answer.headers.get("Content-Length") ?? 0) > MAX_BYTES) {
		log("photo_refused", { status: answer.status });
		await answer.body?.cancel();
		return fail(502, "no_picture");
	}
	// Of what the far site says, its type alone is kept, and in our words.
	return new Response(answer.body.pipeThrough(atMost(MAX_BYTES)), { headers: { ...pageHeaders(PASSING_POLICY), "Content-Type": `image/${kind}`, "Cache-Control": "private, max-age=86400" } });
}

/** Asks for a picture, and again where it has moved to: the seal is for the first address, the rest is looked at here. */
async function follow(address: string): Promise<Response> {
	const signal = AbortSignal.timeout(TIMEOUT_MS);
	let url = new URL(address);
	for (let moves = 0; ; moves++) {
		if (!isPublic(url)) {
			throw new TypeError("not a public address");
		}
		// Nothing of the person goes along: not their browser, nor the page they look at.
		const answer = await fetch(url, { headers: { ...ASKED_BY, Accept: "image/avif,image/webp,image/*" }, redirect: "manual", signal });
		const next = answer.status >= 301 && answer.status <= 308 ? answer.headers.get("Location") : null;
		if (next === null) {
			return answer;
		}
		await answer.body?.cancel();
		if (moves === MAX_MOVES) {
			throw new TypeError("moved too often");
		}
		url = new URL(next, url);
	}
}
