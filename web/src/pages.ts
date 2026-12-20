import { iconOf } from "../shared/icon.ts";
import { type Site, site, theme } from "../shared/site.ts";
import { SESSION_MS } from "./account.ts";
import { APP_POLICY, livePolicy, LOGIN_POLICY, MAPBOX_TILES_POLICY, pageHeaders, TILES_POLICY } from "./http.ts";
import { sessionCookie, sessionOf } from "./session.ts";

/**
 * The pages and their files. Without the password there is the page that asks for it, those of a live position and of an
 * invitation, and what they are made of; everything else is as if it did not exist.
 *
 * A public site (`public` in site.json) has no password: the app is anyone's, with the page of a place or a way. It
 * relays no position, so the pages of one, and of an invitation, are not there.
 */

/** The page that shows a live position: what a link to a share leads to. */
export const LIVE_PATH = "/live";

/**
 * The same for the owner's own shares, with their name and their picture: their friends know who it is at a glance, and
 * from the link alone. Null for a site whose owner has no such page (site.json).
 */
export const OWN_PATH = site.owner.page || null;
export const OWNER = site.owner;

/** The page of a place or a way the owner sent: what a link made in the app leads to (shared/spot.ts). */
const SPOT_PATH = /^\/(?:place|route)\/[A-Za-z0-9_-]{22}\/?$/;

/** Files anyone may read: those of the open pages, the owner's picture, the word to the robots. By their plain names only. */
const OPEN = /^\/(?:open\/[\w.-]+|robots\.txt)$/;

/** What a public site tells the robots: its first page may be listed, which is how people find it; nothing behind it is theirs to read. */
const ROBOTS_OPEN = "User-agent: *\nAllow: /$\nDisallow: /\n";

/** The icon of the site, in its theme: it is drawn here, and is no file. */
const ICON_PATH = "/icon.svg";

/** Among them, what reads the tiles of a map in a thread of its own: it is held to its own headers. */
const TILE_READER = /^\/open\/(maplibre|mapbox)-gl-worker-[\w-]+\.m?js$/;

function policyOf(path: string): string {
	const reader = TILE_READER.exec(path)?.[1];
	return reader === "mapbox" ? MAPBOX_TILES_POLICY : reader ? TILES_POLICY : LOGIN_POLICY;
}

/**
 * Under `npm run dev` the pages are made of the sources themselves, with styles set by scripts, and Vite's own client
 * beside them. A built Worker has none of it: this is `false` there, and what it opens is cut out.
 */
const DEV = (import.meta as { env?: { MODE?: string } }).env?.MODE === "development";
const SOURCE = /^\/(?:@|node_modules\/|shared\/|open\/|app\/.*\.(?:tsx?|css|webp|json|mjs)$)/;

export function notFound(): Response {
	return new Response("Not found\n", {
		status: 404,
		headers: { "Content-Type": "text/plain; charset=utf-8", "Cache-Control": "no-store", ...pageHeaders(LOGIN_POLICY) },
	});
}

async function file(request: Request, env: Env, path: string, policy: string, cache: string): Promise<Response> {
	const wanted = new URL(request.url);
	// Set, and not resolved: a path may begin like an address (`//elsewhere`).
	wanted.pathname = path;
	const answer = await env.ASSETS.fetch(new Request(wanted, { method: request.method, headers: request.headers }));
	if (!answer.ok && answer.status !== 304) {
		return notFound();
	}
	const headers = new Headers(answer.headers);
	for (const [name, value] of Object.entries(pageHeaders(DEV ? policy.replace("style-src 'self'", "style-src 'self' 'unsafe-inline'") : policy))) {
		headers.set(name, value);
	}
	headers.set("Cache-Control", cache);
	return new Response(answer.body, { status: answer.status, headers });
}

/**
 * Writes who it is on the page of a live position, and in what an app shows of a link before it is opened. Their picture
 * too, when they have one: without it the page keeps the figure it has for anyone.
 */
export function named(page: Response, origin: string, owner: Site["owner"]): Response {
	const { name, picture } = owner;
	const content = (value: string) => ({ element: (e: Element) => void e.setAttribute("content", value) });
	const rewriter = new HTMLRewriter()
		.on('meta[property="og:title"]', content(`${name} · Position en direct · Live position`))
		.on('meta[property="og:description"]', content(`Ouvre le lien pour voir où se trouve ${name}. · Open the link to see where ${name} is.`))
		.on("title", {
			element: (e) => {
				e.setInnerContent(name);
				if (picture) {
					e.after(`<meta property="og:image" content="${origin}${picture}" />`, { html: true });
				}
			},
		})
		.on("body", { element: (e) => void e.setAttribute("data-who", name) })
		.on("#name", { element: (e) => void e.setInnerContent(name) });
	if (picture) {
		rewriter
			.on("#disc", { element: (e) => void e.prepend(`<img src="${picture}" alt="" width="52" height="52" />`, { html: true }) })
			.on("#whose", { element: (e) => void e.setAttribute("src", picture) });
	}
	return rewriter.transform(page);
}

/** The page of a live position, as the owner's own. */
async function ownPage(request: Request, url: URL, env: Env): Promise<Response> {
	const plain = new Request(request);
	// What is kept of the page would be that of anyone's.
	plain.headers.delete("If-None-Match");
	plain.headers.delete("If-Modified-Since");
	const page = await file(plain, env, LIVE_PATH, livePolicy(url), "no-cache");
	page.headers.delete("ETag");
	page.headers.delete("Last-Modified");
	return named(page, url.origin, OWNER);
}

function icon(): Response {
	return new Response(iconOf(theme), { headers: { "Content-Type": "image/svg+xml", "Cache-Control": "public, max-age=86400", ...pageHeaders(LOGIN_POLICY) } });
}

/** What anyone may open, whoever they are; null for all the rest. */
export async function openPage(request: Request, url: URL, env: Env, path = url.pathname): Promise<Response | null> {
	if (request.method !== "GET" && request.method !== "HEAD") {
		return notFound();
	}
	if (DEV && SOURCE.test(path)) {
		return env.ASSETS.fetch(request);
	}
	if (!site.public && (path === LIVE_PATH || path === `${LIVE_PATH}/`)) {
		return file(request, env, LIVE_PATH, livePolicy(url), "no-cache");
	}
	if (!site.public && OWN_PATH !== null && (path === OWN_PATH || path === `${OWN_PATH}/`)) {
		return ownPage(request, url, env);
	}
	if (SPOT_PATH.test(path)) {
		return file(request, env, "/spot", livePolicy(url), "no-cache");
	}
	if (!site.public && (path === "/join" || path === "/join/")) {
		return file(request, env, "/join", LOGIN_POLICY, "no-cache");
	}
	if (path === ICON_PATH) {
		return icon();
	}
	if (site.public && path === "/robots.txt") {
		return new Response(ROBOTS_OPEN, { headers: { "Content-Type": "text/plain; charset=utf-8", "Cache-Control": "public, max-age=86400", ...pageHeaders(LOGIN_POLICY) } });
	}
	if (OPEN.test(path) || (OWNER.picture !== "" && path === OWNER.picture)) {
		// Their names change with their content.
		return file(request, env, path, policyOf(path), path.startsWith("/open/") ? "public, max-age=31536000, immutable" : "public, max-age=86400");
	}
	return null;
}

export async function page(request: Request, url: URL, env: Env, ctx: ExecutionContext): Promise<Response> {
	const open = await openPage(request, url, env);
	if (open) {
		return open;
	}
	const path = url.pathname;
	if (site.public) {
		// The app and its files, for anyone: they hold nothing that is not said to every visitor.
		if (path === "/") {
			const app = await file(request, env, "/app", APP_POLICY, "no-cache");
			// The one page that may be listed (ROBOTS_OPEN).
			app.headers.delete("X-Robots-Tag");
			return app;
		}
		return path.startsWith("/app/") ? file(request, env, path, APP_POLICY, "public, max-age=31536000, immutable") : notFound();
	}
	const session = await sessionOf(request, env, ctx);
	if (path === "/") {
		if (!session) {
			return file(request, env, "/login", LOGIN_POLICY, "no-store");
		}
		const app = await file(request, env, "/app", APP_POLICY, "no-store");
		if (session.renewed) {
			app.headers.append("Set-Cookie", sessionCookie(session.token, SESSION_MS));
		}
		return app;
	}
	if (!session) {
		// What is behind the password is not even said to exist. A page asked for by name leads to it.
		return request.headers.get("Sec-Fetch-Mode") === "navigate" ? new Response(null, { status: 302, headers: { Location: "/", ...pageHeaders(LOGIN_POLICY) } }) : notFound();
	}
	return file(request, env, path, APP_POLICY, path.startsWith("/app/") ? "private, max-age=31536000, immutable" : "no-cache");
}
