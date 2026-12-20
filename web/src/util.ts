import { site } from "../shared/site.ts";

const encoder = new TextEncoder();

/**
 * How the site names itself to the services. One of a person's own says no more than what it is. A public one gives its
 * address: whoever runs a server that many people reach through it has to know whom to write to.
 */
export const USER_AGENT = site.public ? `BeyondMaps/1.0 (web; +https://${site.domains[0]})` : "BeyondMaps/1.0 (web; personal use)";

/**
 * What this server asks of another site, it asks in its own name. To a host outside its network Cloudflare names in
 * `CF-Connecting-IP` the address a request was made for, unless the Worker writes that header itself: written here is
 * the address Cloudflare gives for a Worker that asks one of its own sites.
 */
export const ASKED_BY: Readonly<Record<string, string>> = { "User-Agent": USER_AGENT, "CF-Connecting-IP": "2a06:98c0:3600::103" };

/** base64url (RFC 4648 §5) without padding. */
export function toBase64Url(bytes: Uint8Array): string {
	let binary = "";
	for (const byte of bytes) {
		binary += String.fromCharCode(byte);
	}
	return btoa(binary).replaceAll("+", "-").replaceAll("/", "_").replace(/=+$/, "");
}

export function randomBase64Url(byteLength: number): string {
	return toBase64Url(crypto.getRandomValues(new Uint8Array(byteLength)));
}

/** How write tokens and member keys are stored: base64url(SHA-256(UTF-8 text)). */
export async function hashToken(token: string): Promise<string> {
	return toBase64Url(new Uint8Array(await crypto.subtle.digest("SHA-256", encoder.encode(token))));
}

/** Compares two token hashes without revealing where they differ. */
export function sameHash(a: string, b: string): boolean {
	const left = encoder.encode(a);
	const right = encoder.encode(b);
	return left.byteLength === right.byteLength && crypto.subtle.timingSafeEqual(left, right);
}

/** Compares a presented secret with the expected one in constant time, whatever their lengths. */
export async function sameSecret(presented: string, expected: string): Promise<boolean> {
	const [left, right] = await Promise.all([
		crypto.subtle.digest("SHA-256", encoder.encode(presented)),
		crypto.subtle.digest("SHA-256", encoder.encode(expected)),
	]);
	return crypto.subtle.timingSafeEqual(left, right);
}

/** The number of characters (code points) in `text`, or -1 when it has control characters. */
export function printableLength(text: string): number {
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

/** Enough of an identifier to follow it through the logs, not enough to use it. */
export function short(id: string): string {
	return `${id.slice(0, 6)}…`;
}

/** One structured log line. Never pass request bodies, tokens, keys or whole share ids. */
export function log(
	event: string,
	fields: Record<string, string | number | boolean | null> = {},
): void {
	console.log(JSON.stringify({ event, ...fields }));
}
