import { site } from "../shared/site.ts";
import { MAX_ITEM_BYTES, SESSION_MS } from "./account.ts";
import { bearerToken, fail, json, noContent, readJson } from "./http.ts";
import { maps } from "./maps.ts";
import { pairings } from "./pairing.ts";
import { LIVE_PATH, OWN_PATH, OWNER, page } from "./pages.ts";
import { photo, PHOTO_PATH } from "./photo.ts";
import { DOORS } from "../shared/products.ts";
import { capOf, type Product, PRODUCTS } from "./quota.ts";
import { MAX_ACTIVE_SHARES, MAX_SHARE_MS } from "./registry.ts";
import { addressOf, clearedCookie, forget, isOwnPage, password, sessionCookie, sessionOf, tokenOf } from "./session.ts";
import type { SealedUpdate } from "./share.ts";
import { hashToken, printableLength, randomBase64Url, sameSecret } from "./util.ts";
import { refused, shut, tooFast, visitorOf } from "./visitor.ts";

export { Account } from "./account.ts";
export { Pairings } from "./pairing.ts";
export { Counter } from "./quota.ts";
export { Registry } from "./registry.ts";
export { Share } from "./share.ts";

/** A share id: 16 bytes as base64url. */
const SHARE_ID = /^[A-Za-z0-9_-]{22}$/;
/** The id of a link to a place or a way, as long as that of a share. */
const SPOT_ID = SHARE_ID;
/** For this long, the page of a place or a way draws Mapbox's map; after, OpenStreetMap's. What it shows stays. */
const SPOT_MS = 30 * 24 * 3_600_000;
/** A member key, a write token or the hash of either: 32 bytes as base64url. */
const TOKEN = /^[A-Za-z0-9_-]{43}$/;
/** The IV of an update: 12 bytes as base64url. */
const IV = /^[A-Za-z0-9_-]{16}$/;
const BASE64URL = /^[A-Za-z0-9_-]+$/;

/** A sealed position is far smaller; anything larger is not one. */
const MAX_BODY_BYTES = 8 * 1024;
const MAX_CIPHERTEXT_BYTES = 4096;
/** AES-GCM tag plus one byte of plaintext. */
const MIN_CIPHERTEXT_BYTES = 17;
/** How far ahead of this clock a phone's clock may run. */
const CLOCK_SKEW_MS = 60_000;

/** What an item of the vault is called. */
const ITEM = /^[a-z][a-z0-9-]{0,31}$/;

type Handlers = Partial<Record<"GET" | "POST" | "PUT" | "DELETE", () => Promise<Response>>>;

function dispatch(request: Request, handlers: Handlers): Promise<Response> {
	const handler = handlers[request.method as keyof Handlers];
	return handler
		? handler()
		: Promise.resolve(fail(405, "method_not_allowed", { Allow: Object.keys(handlers).join(", ") }));
}

/** This very machine, where the site is tried out without TLS. */
const LOCAL = /^(?:localhost|127\.0\.0\.1|\[::1\])$/;

export default {
	async fetch(request, env, ctx): Promise<Response> {
		const url = new URL(request.url);
		const called = url.pathname === "/api" || url.pathname.startsWith("/api/");
		try {
			if (url.protocol === "http:" && !LOCAL.test(url.hostname)) {
				return inTheClear(request, url, called);
			}
			return called ? await api(request, url.pathname, env, ctx) : await page(request, url, env, ctx);
		} catch (error) {
			console.error(
				JSON.stringify({
					event: "unhandled",
					message: error instanceof Error ? error.message : String(error),
				}),
			);
			return fail(500, "internal_error");
		}
	},
} satisfies ExportedHandler<Env>;

/** Nothing is answered without TLS: a page is asked for again with it, and a program is told, for it has spoken too loud. */
function inTheClear(request: Request, url: URL, called: boolean): Response {
	if (called || (request.method !== "GET" && request.method !== "HEAD")) {
		return fail(403, "https_required");
	}
	url.protocol = "https:";
	return new Response(null, { status: 301, headers: { Location: url.href, "Cache-Control": "no-store" } });
}

function api(
	request: Request,
	pathname: string,
	env: Env,
	ctx: ExecutionContext,
): Promise<Response> {
	const [, , version, resource, first, second, ...rest] = pathname.split("/");
	const notFound = Promise.resolve(fail(404, "not_found"));
	if (version === "maps") {
		return mapped(request, env, ctx, (visitor) => maps(request, new URL(request.url), env, ctx, visitor));
	}
	if (version === "photo") {
		return dispatch(request, { GET: () => mapped(request, env, ctx, (visitor) => photo(pathname.slice(PHOTO_PATH.length), env, ctx), true) });
	}
	// A browser and a phone tied by a code: on a public site, where there is no password to tie them.
	if (version === "v1" && resource === "pairings" && site.public && site.pairings > 0) {
		return mapped(request, env, ctx, (visitor) => pairings(request, [first, second, ...rest], ctx, visitor ?? ""));
	}
	if (version !== "v1" || rest.length > 0) {
		return notFound;
	}
	// A public site is the map alone: it has no password and relays no position.
	if (site.public && !OPEN.includes(resource ?? "")) {
		return notFound;
	}
	if (resource === "account" && first === undefined) {
		return dispatch(request, { GET: () => Promise.resolve(account(env)) });
	}
	if (resource === "session" && first === undefined) {
		return dispatch(request, { POST: () => signIn(request, env, ctx), DELETE: () => signOut(request, ctx) });
	}
	if (resource === "sessions") {
		if (first === undefined) {
			return dispatch(request, { GET: () => owned(request, env, ctx, (id) => listSessions(id, ctx)) });
		}
		if (first !== "" && second === undefined) {
			return dispatch(request, { DELETE: () => owned(request, env, ctx, () => closeSession(first, ctx)) });
		}
		return notFound;
	}
	if (resource === "devices") {
		if (first === undefined) {
			return dispatch(request, { GET: () => ownedOrDevice(request, env, ctx, () => listDevices(ctx)), POST: () => linkDevice(request, env, ctx) });
		}
		if (first !== "" && second === undefined) {
			return dispatch(request, { DELETE: () => unlinkDevice(request, first, env, ctx) });
		}
		return notFound;
	}
	if (resource === "vault") {
		if (first === undefined) {
			return dispatch(request, { GET: () => vaulted(request, env, ctx, async (hash) => json({ items: await owner(ctx).items(hash) })) });
		}
		if (second !== undefined || !ITEM.test(first)) {
			return notFound;
		}
		return dispatch(request, {
			GET: () => vaulted(request, env, ctx, (hash) => readItem(first, hash, ctx)),
			PUT: () => vaulted(request, env, ctx, (hash) => writeItem(request, first, hash, ctx)),
		});
	}
	if (resource === "usage" && first === undefined) {
		return dispatch(request, { GET: () => mapped(request, env, ctx, () => usage(ctx)) });
	}
	if (resource === "map" && first === undefined) {
		return dispatch(request, { GET: () => mapped(request, env, ctx, (visitor) => mapAccess(env, ctx, visitor)) });
	}
	if (resource === "services" && first === undefined) {
		return dispatch(request, { GET: () => mapped(request, env, ctx, () => Promise.resolve(json({ services: servicesOf(env) }))) });
	}
	if (resource === "me" && first === undefined) {
		return dispatch(request, { GET: () => me(request, ctx) });
	}
	if (resource === "spots") {
		if (first === undefined) {
			return dispatch(request, { POST: () => (site.public ? mapped(request, env, ctx, () => Promise.resolve(openSpot())) : ownedOrDevice(request, env, ctx, () => createSpot(ctx))) });
		}
		if (SPOT_ID.test(first) && second === "map") {
			return dispatch(request, { GET: () => (site.public ? mapped(request, env, ctx, (visitor) => mapAccess(env, ctx, visitor, false)) : spotMap(first, env, ctx)) });
		}
		return notFound;
	}
	if (resource === "admin" && first === "members") {
		if (second === undefined) {
			return dispatch(request, {
				GET: () => admin(request, env, () => listMembers(ctx)),
				POST: () => admin(request, env, () => addMember(request, ctx)),
			});
		}
		if (second === "") {
			return notFound;
		}
		return dispatch(request, {
			DELETE: () => admin(request, env, () => revokeMember(second, ctx)),
		});
	}
	if (resource === "shares" && first !== undefined && first !== "") {
		const routes: Handlers | undefined =
			second === undefined
				? {
						GET: () => snapshot(first, ctx),
						PUT: () => createShare(request, first, ctx),
						DELETE: () => endShare(request, first, ctx),
					}
				: second === "updates"
					? { POST: () => publish(request, first, ctx) }
					: second === "ws"
						? { GET: () => watch(request, first, ctx) }
						: second === "map"
							? { GET: () => sharedMap(first, env, ctx) }
							: undefined;
		if (!routes) {
			return notFound;
		}
		if (!SHARE_ID.test(first)) {
			return Promise.resolve(fail(400, "invalid_id"));
		}
		return dispatch(request, routes);
	}
	return notFound;
}

// ----- the owner -----

function owner(ctx: ExecutionContext) {
	return ctx.exports.Account.getByName("owner");
}

function account(env: Env): Response {
	const known = password(env);
	return known ? json({ salt: known.salt, iterations: known.iterations }) : fail(503, "not_set_up");
}

/** What a public site answers of `/api/v1/`: what the map needs, and nothing of an account. */
const OPEN = ["map", "services", "usage", "spots"];

/**
 * Runs [handler] for whoever may use the map. On a site of one's own that is a browser the password signed in. On a
 * public one it is anyone but the page of another site: [handler] is then given where they ask from, by which they are
 * counted, and they are first held to the pace of a person ([tile]: tiles and pictures, asked by the dozen).
 */
async function mapped(request: Request, env: Env, ctx: ExecutionContext, handler: (visitor: string | null) => Promise<Response>, tile = false): Promise<Response> {
	if (!site.public) {
		return owned(request, env, ctx, () => handler(null));
	}
	const visitor = visitorOf(request);
	if (visitor === null) {
		return fail(403, "wrong_origin");
	}
	// The way to the services looks at the pace itself, once it knows what is asked.
	if (!new URL(request.url).pathname.startsWith("/api/maps/") && (await tooFast(env, visitor, tile))) {
		return refused("too_many_requests");
	}
	return handler(visitor);
}

/** Runs [handler] for a browser the password signed in. A request that changes something has to come from the app's own page. */
async function owned(request: Request, env: Env, ctx: ExecutionContext, handler: (sessionId: string) => Promise<Response>): Promise<Response> {
	const session = await sessionOf(request, env, ctx);
	if (!session || !isOwnPage(request)) {
		// Told apart from a map service that refuses its key.
		return fail(401, "unauthorized", { "X-BeyondMaps": "session" });
	}
	return handler(session.id);
}

/** For a browser of the owner, or one of their devices. Someone invited to share has no business here. */
async function ownedOrDevice(request: Request, env: Env, ctx: ExecutionContext, handler: () => Promise<Response>): Promise<Response> {
	if (request.headers.has("Authorization")) {
		const device = await deviceOf(request, ctx);
		return device ? handler() : fail(401, "unauthorized");
	}
	return owned(request, env, ctx, handler);
}

/**
 * For the vault, which is sealed with a key of the password. A phone linked with the one before could read nothing in
 * it, and would write what no one else could read: it has to be linked again. [handler] is given the hash it goes by.
 */
async function vaulted(request: Request, env: Env, ctx: ExecutionContext, handler: (hash: string) => Promise<Response>): Promise<Response> {
	const hash = password(env)?.proofHash;
	if (hash === undefined) {
		return fail(401, "unauthorized");
	}
	if (request.headers.has("Authorization")) {
		const device = await deviceOf(request, ctx);
		return device && (device.password === null || device.password === hash) ? handler(hash) : fail(401, device ? "linked_before" : "unauthorized");
	}
	return owned(request, env, ctx, () => handler(hash));
}

async function deviceOf(request: Request, ctx: ExecutionContext): Promise<{ id: string; password: string | null } | null> {
	const keyHash = await memberKeyHash(request);
	const member = keyHash === null ? null : await registry(ctx).authenticate(keyHash);
	return member?.owner ? member : null;
}

type Proof = { ok: true; proof: string; name: string } | { ok: false; response: Response };

async function readProof(request: Request): Promise<Proof> {
	const body = await readJson(request, 2048);
	if (!body.ok) {
		return { ok: false, response: fail(body.status, body.error) };
	}
	const { proof, name } = (typeof body.value === "object" && body.value !== null ? body.value : {}) as Record<string, unknown>;
	if (typeof proof !== "string" || !TOKEN.test(proof)) {
		return { ok: false, response: fail(400, "invalid_proof") };
	}
	return { ok: true, proof, name: typeof name === "string" ? name.trim() : "" };
}

function wait(seconds: number): Response {
	return fail(429, "too_many_attempts", { "Retry-After": String(seconds) });
}

async function signIn(request: Request, env: Env, ctx: ExecutionContext): Promise<Response> {
	const known = password(env);
	if (!known) {
		return fail(503, "not_set_up");
	}
	if (!isOwnPage(request)) {
		return fail(403, "wrong_origin");
	}
	const body = await readProof(request);
	if (!body.ok) {
		return body.response;
	}
	const opened = await owner(ctx).open(body.proof, known.proofHash, addressOf(request), request.headers.get("User-Agent") ?? "");
	if (opened.status === "wait") {
		return wait(opened.seconds);
	}
	if (opened.status === "wrong") {
		return fail(401, "wrong_password");
	}
	return json({ expiresAt: opened.expiresAt }, 200, { "Set-Cookie": sessionCookie(opened.token, SESSION_MS) });
}

async function signOut(request: Request, ctx: ExecutionContext): Promise<Response> {
	const token = tokenOf(request);
	if (token === null || !isOwnPage(request)) {
		return fail(401, "unauthorized", { "X-BeyondMaps": "session" });
	}
	await owner(ctx).close(await hashToken(token));
	forget();
	const response = noContent();
	response.headers.append("Set-Cookie", clearedCookie());
	// What the browser kept of the app goes with the session.
	response.headers.set("Clear-Site-Data", '"cache", "storage"');
	return response;
}

async function listSessions(current: string, ctx: ExecutionContext): Promise<Response> {
	const sessions = await owner(ctx).sessions();
	return json({ sessions: sessions.map((session) => ({ ...session, current: session.id === current })) });
}

async function closeSession(id: string, ctx: ExecutionContext): Promise<Response> {
	const closed = await owner(ctx).closeById(id);
	forget();
	return closed ? noContent() : fail(404, "not_found");
}

async function linkDevice(request: Request, env: Env, ctx: ExecutionContext): Promise<Response> {
	const known = password(env);
	if (!known) {
		return fail(503, "not_set_up");
	}
	const body = await readProof(request);
	if (!body.ok) {
		return body.response;
	}
	const verdict = await owner(ctx).prove(body.proof, known.proofHash, addressOf(request));
	if (verdict.status === "wait") {
		return wait(verdict.seconds);
	}
	if (verdict.status === "wrong") {
		return fail(401, "wrong_password");
	}
	const length = printableLength(body.name);
	return length < 1 || length > 40 ? fail(400, "invalid_name") : json(await registry(ctx).addMember(body.name, known.proofHash), 201);
}

async function listDevices(ctx: ExecutionContext): Promise<Response> {
	const members = await registry(ctx).listMembers();
	return json({
		devices: members
			.filter((member) => member.owner && member.revokedAt === null)
			.map(({ id, name, createdAt, lastUsedAt }) => ({ id, name, createdAt, lastUsedAt })),
	});
}

/** A device may unlink itself, and no other; a browser of the owner, any of them. */
async function unlinkDevice(request: Request, id: string, env: Env, ctx: ExecutionContext): Promise<Response> {
	if (request.headers.has("Authorization")) {
		const device = await deviceOf(request, ctx);
		if (device?.id !== id) {
			return fail(401, "unauthorized");
		}
	} else if (!(await sessionOf(request, env, ctx)) || !isOwnPage(request)) {
		return fail(401, "unauthorized", { "X-BeyondMaps": "session" });
	}
	const known = (await registry(ctx).listMembers()).some((member) => member.id === id && member.owner);
	return known && (await registry(ctx).revokeMember(id)) ? noContent() : fail(404, "not_found");
}

async function readItem(name: string, hash: string, ctx: ExecutionContext): Promise<Response> {
	const item = await owner(ctx).item(name, hash);
	return item ? json(item) : fail(404, "not_found");
}

async function writeItem(request: Request, name: string, hash: string, ctx: ExecutionContext): Promise<Response> {
	const body = await readJson(request, Math.ceil((MAX_ITEM_BYTES * 4) / 3) + 256);
	if (!body.ok) {
		return fail(body.status, body.error);
	}
	const { baseRev, iv, ct } = (typeof body.value === "object" && body.value !== null ? body.value : {}) as Record<string, unknown>;
	if (
		typeof baseRev !== "number" ||
		!Number.isSafeInteger(baseRev) ||
		baseRev < 0 ||
		typeof iv !== "string" ||
		!IV.test(iv) ||
		typeof ct !== "string" ||
		!BASE64URL.test(ct) ||
		ct.length % 4 === 1 ||
		base64UrlBytes(ct) < MIN_CIPHERTEXT_BYTES
	) {
		return fail(400, "invalid_item");
	}
	if (base64UrlBytes(ct) > MAX_ITEM_BYTES) {
		return fail(413, "body_too_large");
	}
	const saved = await owner(ctx).save(name, hash, baseRev, iv, ct);
	return saved.status === "ok" ? json({ rev: saved.rev }) : saved.status === "newer" ? json({ error: "newer", rev: saved.rev }, 409) : fail(409, "vault_full");
}

/** What was taken of each service, and what the owner reads it against. */
async function usage(ctx: ExecutionContext): Promise<Response> {
	const used = await counter(ctx).used();
	return json({
		products: (Object.keys(PRODUCTS) as Product[]).map((product) => {
			const p: { source: string; once?: true } = PRODUCTS[product];
			return { product, source: p.source, used: used[product] ?? 0, cap: capOf(product), once: p.once ?? false };
		}),
	});
}

/** The public token of Mapbox, with which a browser draws its map: the one key one is ever given. */
function mapToken(env: Env): string | null {
	const token: unknown = env.MAPBOX_TOKEN;
	// A secret one (sk.) would never leave, whoever put it there.
	return typeof token === "string" && token.startsWith("pk.") ? token : null;
}

function counter(ctx: ExecutionContext) {
	return ctx.exports.Counter.getByName("counter");
}

/**
 * What the app draws its map with, and which of the services have a key here. The owner's map is counted and never
 * refused. A visitor's is within the site's share and their own part of the day; [services]: the page of a place or a
 * way needs the map alone.
 */
async function mapAccess(env: Env, ctx: ExecutionContext, visitor: string | null, services = true): Promise<Response> {
	const token = mapToken(env);
	if (token !== null) {
		if (visitor === null) {
			ctx.waitUntil(counter(ctx).spend("MapboxMaps", 1));
		} else {
			const verdict = await counter(ctx).spendFor(visitor, "MapboxMaps", 1);
			if (verdict !== "ok") {
				return refused(verdict);
			}
		}
	} else if (!services) {
		return fail(503, "no_key");
	}
	return json(services ? { token, services: servicesOf(env) } : { token });
}

/**
 * Which of the services have a key here: what the app on a phone asks when it is built to ask through this site, and
 * draws its own map. No map is counted for it. A door a public site takes nothing through is not said to be there (`caps`).
 */
function servicesOf(env: Env): string[] {
	const keys: Record<string, unknown> = { mapbox: env.MAPBOX_TOKEN, here: env.HERE_KEY, tomtom: env.TOMTOM_KEY, esri: env.ESRI_KEY, yelp: env.YELP_KEY, tripadvisor: env.TRIPADVISOR_KEY, accuweather: env.ACCUWEATHER_KEY, grok: env.GROK_KEY };
	const doors: Partial<Record<string, Product>> = DOORS;
	const open = (service: string) => typeof keys[service] === "string" && keys[service] !== "" && !(doors[service] !== undefined && shut(capOf(doors[service])));
	return Object.keys(keys).filter(open);
}

/**
 * What the page of a live position draws its map with. Whoever holds the link has it for as long as the share runs, and
 * within the web's share of the allowance: beyond, the page does with the map of OpenStreetMap.
 */
async function sharedMap(id: string, env: Env, ctx: ExecutionContext): Promise<Response> {
	if (!(await share(ctx, id).runs())) {
		return fail(404, "not_found");
	}
	const token = mapToken(env);
	if (token === null) {
		return fail(503, "no_key");
	}
	return (await counter(ctx).spend("MapboxMaps", 1)) ? json({ token }) : fail(429, "over_allowance");
}

// ----- places and ways sent to someone -----

/** A link to a place or a way, made by the owner: only its id is kept here, never what it shows. */
async function createSpot(ctx: ExecutionContext): Promise<Response> {
	const id = randomBase64Url(16);
	const expiresAt = Date.now() + SPOT_MS;
	await registry(ctx).addSpot(id, expiresAt);
	// The page says who sent it, as that of the owner's live position does.
	return json({ id, expiresAt, by: OWNER.name }, 201);
}

/** On a public site a link to a place or a way needs nothing kept: its page draws the map as any visitor's does. */
function openSpot(): Response {
	return json({ id: randomBase64Url(16) }, 201);
}

/** What the page of a place or a way draws its map with: as that of a live position, for as long as its link is young. */
async function spotMap(id: string, env: Env, ctx: ExecutionContext): Promise<Response> {
	if (!(await registry(ctx).spotOpen(id))) {
		return fail(404, "not_found");
	}
	const token = mapToken(env);
	if (token === null) {
		return fail(503, "no_key");
	}
	return (await counter(ctx).spend("MapboxMaps", 1)) ? json({ token }) : fail(429, "over_allowance");
}

// ----- members -----

function registry(ctx: ExecutionContext) {
	return ctx.exports.Registry.getByName("registry");
}

/** Runs `handler` for the holder of the admin key. */
async function admin(
	request: Request,
	env: Env,
	handler: () => Promise<Response>,
): Promise<Response> {
	const adminKey: unknown = env.ADMIN_KEY;
	if (typeof adminKey !== "string" || adminKey === "") {
		// Without a key nobody is the administrator; fail closed.
		return fail(503, "admin_key_not_configured");
	}
	const presented = bearerToken(request);
	if (presented === null || !(await sameSecret(presented, adminKey))) {
		return fail(401, "unauthorized");
	}
	return handler();
}

async function listMembers(ctx: ExecutionContext): Promise<Response> {
	return json({ members: await registry(ctx).listMembers() });
}

async function addMember(request: Request, ctx: ExecutionContext): Promise<Response> {
	const body = await readJson(request, MAX_BODY_BYTES);
	if (!body.ok) {
		return fail(body.status, body.error);
	}
	const raw =
		typeof body.value === "object" && body.value !== null
			? (body.value as Record<string, unknown>).name
			: undefined;
	const name = typeof raw === "string" ? raw.trim() : "";
	const length = printableLength(name);
	if (length < 1 || length > 40) {
		return fail(400, "invalid_name");
	}
	return json(await registry(ctx).addMember(name), 201);
}

async function revokeMember(memberId: string, ctx: ExecutionContext): Promise<Response> {
	const result = await registry(ctx).revokeMember(memberId);
	if (!result) {
		return fail(404, "not_found");
	}
	return json({
		revoked: true,
		endedShares: result.endedShares,
		...(result.failedShares > 0 ? { failedShares: result.failedShares } : {}),
	});
}

/** The hash of the member key a request presents, when it looks like one. */
async function memberKeyHash(request: Request): Promise<string | null> {
	const key = bearerToken(request);
	return key !== null && TOKEN.test(key) ? hashToken(key) : null;
}

async function me(request: Request, ctx: ExecutionContext): Promise<Response> {
	const keyHash = await memberKeyHash(request);
	const member = keyHash === null ? null : await registry(ctx).authenticate(keyHash);
	if (!member) {
		return fail(401, "unauthorized");
	}
	return json({ name: member.name, maxShareMs: MAX_SHARE_MS, maxActiveShares: MAX_ACTIVE_SHARES, live: LIVE_PATH, ...(member.owner && OWN_PATH !== null ? { own: OWN_PATH } : {}) });
}

// ----- shares -----

function share(ctx: ExecutionContext, id: string) {
	return ctx.exports.Share.getByName(id);
}

function parseCreate(
	value: unknown,
	now: number,
): { writeTokenHash: string; expiresAt: number | null } | null {
	if (typeof value !== "object" || value === null) {
		return null;
	}
	const { writeTokenHash, expiresAt } = value as Record<string, unknown>;
	if (typeof writeTokenHash !== "string" || !TOKEN.test(writeTokenHash)) {
		return null;
	}
	// `null` asks for a share that runs until it is stopped.
	if (expiresAt === null) {
		return { writeTokenHash, expiresAt: null };
	}
	if (
		typeof expiresAt !== "number" ||
		!Number.isSafeInteger(expiresAt) ||
		expiresAt <= now ||
		expiresAt > now + MAX_SHARE_MS + CLOCK_SKEW_MS
	) {
		return null;
	}
	return { writeTokenHash, expiresAt };
}

async function createShare(request: Request, id: string, ctx: ExecutionContext): Promise<Response> {
	const keyHash = await memberKeyHash(request);
	if (keyHash === null) {
		return fail(401, "unauthorized");
	}
	const body = await readJson(request, MAX_BODY_BYTES);
	const input = body.ok ? parseCreate(body.value, Date.now()) : null;
	if (!input) {
		// Only a member learns what is wrong with the request.
		if (!(await registry(ctx).authenticate(keyHash))) {
			return fail(401, "unauthorized");
		}
		return body.ok ? fail(400, "invalid_share") : fail(body.status, body.error);
	}
	const reservation = await registry(ctx).reserveShare(keyHash, id, input.expiresAt);
	if (reservation.status !== "ok") {
		return reservation.status === "unauthorized"
			? fail(401, "unauthorized")
			: reservation.status === "too_many_shares"
				? fail(429, "too_many_shares")
				: fail(409, "share_exists");
	}
	const created = await share(ctx, id).create({ id, ...input });
	if (created.status === "created" || created.status === "exists") {
		return json(
			{ id, createdAt: created.createdAt, expiresAt: created.expiresAt },
			created.status === "created" ? 201 : 200,
		);
	}
	if (reservation.inserted) {
		await registry(ctx).forgetShare(id);
	}
	return created.status === "conflict" ? fail(409, "share_exists") : fail(400, "invalid_share");
}

async function snapshot(id: string, ctx: ExecutionContext): Promise<Response> {
	const state = await share(ctx, id).snapshot();
	return state ? json({ id, ...state }) : fail(404, "not_found");
}

/** The hash of the write token a request presents, when it looks like one. */
async function writeTokenHash(request: Request): Promise<string | null> {
	const token = bearerToken(request);
	return token !== null && TOKEN.test(token) ? hashToken(token) : null;
}

function base64UrlBytes(text: string): number {
	return Math.floor((text.length * 3) / 4);
}

function parseUpdate(value: unknown): SealedUpdate | null {
	if (typeof value !== "object" || value === null) {
		return null;
	}
	const { seq, iv, ct } = value as Record<string, unknown>;
	if (typeof seq !== "number" || !Number.isSafeInteger(seq) || seq < 0) {
		return null;
	}
	if (typeof iv !== "string" || !IV.test(iv)) {
		return null;
	}
	if (
		typeof ct !== "string" ||
		!BASE64URL.test(ct) ||
		ct.length % 4 === 1 ||
		base64UrlBytes(ct) < MIN_CIPHERTEXT_BYTES ||
		base64UrlBytes(ct) > MAX_CIPHERTEXT_BYTES
	) {
		return null;
	}
	return { seq, iv, ct };
}

async function publish(request: Request, id: string, ctx: ExecutionContext): Promise<Response> {
	const tokenHash = await writeTokenHash(request);
	if (tokenHash === null) {
		return fail(401, "unauthorized");
	}
	const body = await readJson(request, MAX_BODY_BYTES);
	const update = body.ok ? parseUpdate(body.value) : null;
	if (!update) {
		// Only the holder of the write token learns what is wrong with the request.
		const access = await share(ctx, id).check(tokenHash);
		if (access !== "ok") {
			return access === "not_found" ? fail(404, "not_found") : fail(401, "unauthorized");
		}
		return body.ok ? fail(400, "invalid_update") : fail(body.status, body.error);
	}
	const result = await share(ctx, id).publish(tokenHash, update);
	if (result.status === "ok") {
		return json({ viewers: result.viewers, expiresAt: result.expiresAt });
	}
	return result.status === "not_found" ? fail(404, "not_found") : fail(401, "unauthorized");
}

async function endShare(request: Request, id: string, ctx: ExecutionContext): Promise<Response> {
	const tokenHash = await writeTokenHash(request);
	if (tokenHash === null) {
		return fail(401, "unauthorized");
	}
	const access = await share(ctx, id).end(tokenHash);
	if (access === "ok") {
		return noContent();
	}
	return access === "not_found" ? fail(404, "not_found") : fail(401, "unauthorized");
}

async function watch(request: Request, id: string, ctx: ExecutionContext): Promise<Response> {
	if (request.headers.get("Upgrade")?.toLowerCase() !== "websocket") {
		return fail(426, "upgrade_required", { Upgrade: "websocket" });
	}
	return share(ctx, id).fetch(request);
}
