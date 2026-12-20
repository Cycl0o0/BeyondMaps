import { hashToken } from "./util.ts";

/** `__Host-`: set by this very host, over HTTPS, for all of it. */
const COOKIE = "__Host-beyondmaps";
const TOKEN = /^[A-Za-z0-9_-]{43}$/;

export interface Password {
	salt: string;
	iterations: number;
	/** base64url(SHA-256(proof)). */
	proofHash: string;
}

/** What the password left behind; null before one is chosen. */
export function password(env: Env): Password | null {
	const stored: unknown = env.PASSWORD;
	if (typeof stored !== "string" || stored === "") {
		return null;
	}
	try {
		const value = JSON.parse(stored) as Partial<Password>;
		return typeof value.salt === "string" && typeof value.iterations === "number" && typeof value.proofHash === "string" && TOKEN.test(value.proofHash)
			? { salt: value.salt, iterations: value.iterations, proofHash: value.proofHash }
			: null;
	} catch {
		return null;
	}
}

export function tokenOf(request: Request): string | null {
	for (const part of (request.headers.get("Cookie") ?? "").split(";")) {
		const at = part.indexOf("=");
		if (at > 0 && part.slice(0, at).trim() === COOKIE) {
			const value = part.slice(at + 1).trim();
			return TOKEN.test(value) ? value : null;
		}
	}
	return null;
}

export function sessionCookie(token: string, lifeMs: number): string {
	return `${COOKIE}=${token}; Path=/; Secure; HttpOnly; SameSite=Lax; Max-Age=${Math.floor(lifeMs / 1000)}`;
}

export function clearedCookie(): string {
	return `${COOKIE}=; Path=/; Secure; HttpOnly; SameSite=Lax; Max-Age=0`;
}

/**
 * Sessions seen lately by this copy of the Worker: a page is dozens of files and tiles, each of them behind the
 * password. One closed elsewhere stays open here for this long at most.
 */
const seen = new Map<string, { id: string; until: number }>();
const SEEN_MS = 30_000;

export async function sessionOf(request: Request, env: Env, ctx: ExecutionContext): Promise<{ id: string; renewed: boolean; token: string } | null> {
	const token = tokenOf(request);
	const known = password(env);
	if (token === null || known === null) {
		return null;
	}
	const tokenHash = await hashToken(token);
	// With the password in the name, a new one closes them all at once.
	const name = `${tokenHash}/${known.proofHash}`;
	const now = Date.now();
	const before = seen.get(name);
	if (before && before.until > now) {
		return { id: before.id, renewed: false, token };
	}
	seen.delete(name);
	const session = await ctx.exports.Account.getByName("owner").session(tokenHash, known.proofHash);
	if (!session) {
		return null;
	}
	if (seen.size > 50) {
		seen.clear();
	}
	seen.set(name, { id: session.id, until: now + SEEN_MS });
	return { ...session, token };
}

/** Forgets a session at once in this copy of the Worker. */
export function forget(): void {
	seen.clear();
}

/**
 * Where a request comes from, for counting attempts. An IPv6 network (its first 64 bits) counts as one address: whoever
 * has one has all of it. They are written short (`2001:db8::1`), and have to be read in full before they are cut.
 */
export function addressOf(request: Request): string {
	const address = (request.headers.get("CF-Connecting-IP") ?? "local").toLowerCase();
	if (!address.includes(":")) {
		return address;
	}
	const [head = "", tail] = address.split("::");
	const before = head === "" ? [] : head.split(":");
	const after = tail ? tail.split(":") : [];
	const zeros = tail === undefined ? 0 : Math.max(0, 8 - before.length - after.length);
	return [...before, ...Array<string>(zeros).fill("0"), ...after].slice(0, 4).map((group) => group.replace(/^0+(?=.)/, "")).join(":");
}

/**
 * Whether a request that carries the cookie was made by a page of this site, or by its owner. `SameSite` already keeps
 * other sites from sending it, but for a link that is followed, and for the neighbours under the same domain: this is
 * the second lock.
 *
 * [app]: on a public site the app on a phone asks too. It is no browser and says nothing of where it comes from, which
 * a page of another site always does: that page is still refused, and what it would have spent stays here.
 */
export function isOwnPage(request: Request, app = false): boolean {
	const origin = request.headers.get("Origin");
	const site = request.headers.get("Sec-Fetch-Site");
	// A request that names another site as where it comes from comes from there, whatever else it says or leaves out.
	if (origin !== null && origin !== new URL(request.url).origin) {
		return false;
	}
	if (request.method === "GET" || request.method === "HEAD") {
		// What only reads spends the allowances of the services all the same. An old browser does not say where it comes from.
		return site === null || site === "same-origin" || site === "none";
	}
	return origin !== null || site === "same-origin" || (app && site === null);
}
