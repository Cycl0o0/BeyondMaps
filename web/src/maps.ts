import { atMost, fail, json, pageHeaders, PASSING_POLICY, readJson } from "./http.ts";
import { sealPhotos } from "./photo.ts";
import { KEYS, rulesFor, type Service, takes } from "./rules.ts";
import { ASKED_BY, log } from "./util.ts";
import { refused, tooFast } from "./visitor.ts";

/**
 * The way to the map services: the browser asks here, without a key, and this server adds it. Only what the apps ask
 * for can be asked (rules.ts), and each request counts in the web's share of the free allowances. On a public site the
 * app on a phone asks here too, and each visitor is counted apart (visitor.ts).
 */

const MAX_BODY = 512 * 1024;
/** What a visitor of a public site may send: a question and what led to it, not a library. */
const MAX_BODY_OPEN = 160 * 1024;
/** What an answer may weigh: the largest tile, way or plan is far below. */
const MAX_ANSWER = 16 * 1024 * 1024;
const TIMEOUT_MS = 18_000;
/** An answer written over several seconds, tools and all. */
const STREAM_MS = 90_000;

interface Access {
	query?: Record<string, string>;
	headers?: Record<string, string>;
	key: string;
}

/** What a service asks to let someone in; null without a key for it. */
function access(service: Service, target: URL, env: Env): Access | null {
	const keys: Record<string, unknown> = { mapbox: env.MAPBOX_TOKEN, here: env.HERE_KEY, tomtom: env.TOMTOM_KEY, esri: env.ESRI_KEY, yelp: env.YELP_KEY, tripadvisor: env.TRIPADVISOR_KEY, accuweather: env.ACCUWEATHER_KEY, grok: env.GROK_KEY };
	if (service === "transitous" || service === "valhalla" || service === "overpass") {
		return { key: "", headers: service === "valhalla" ? { "X-Client-Id": "beyondmaps" } : {} };
	}
	const key = keys[service];
	if (typeof key !== "string" || key === "") {
		return null;
	}
	switch (service) {
		case "mapbox":
			return { key, query: { access_token: key } };
		case "here":
			return { key, query: { apiKey: key } };
		case "tomtom":
			// The orbis tiles and searches take a header; the assets of the style, and the routing of before Orbis, a parameter.
			return target.pathname.includes("/assets/") || target.pathname.includes("/map-display/") || target.pathname.includes("/traffic/flow/") || target.pathname.startsWith("/routing/1/")
				? { key, query: { key } }
				: { key, headers: { "TomTom-Api-Key": key } };
		case "esri":
			// The pictures of its signs are anyone's: its key does not go with them.
			return /^(?:geocode|route|elevation)-api\./.test(target.hostname) ? { key, headers: { "X-Esri-Authorization": `Bearer ${key}` } } : /^(?:i?basemaps|basemapstyles)-api\./.test(target.hostname) ? { key, query: { token: key } } : { key: "" };
		case "yelp":
			return { key, headers: { Authorization: `Bearer ${key}` } };
		case "tripadvisor":
			return { key, headers: { "X-API-Key": key } };
		case "accuweather":
			return { key, headers: { Authorization: `Bearer ${key}` } };
		case "grok":
			return { key, headers: { Authorization: `Bearer ${key}` } };
	}
}

const JSON_TYPE = "application/json; charset=utf-8";

/**
 * What an answer is called here: data, or a picture, and mere bytes for all the rest. Whatever a service says it is, it
 * is never a page or a script of this site.
 */
function nameOf(type: string | null): string {
	const said = (type ?? "").split(/[;,]/)[0]!.trim().toLowerCase();
	return /^(?:application|text)\/(?:[\w.-]+\+)?json$/.test(said) ? JSON_TYPE : /^image\/(?:png|jpeg|webp|avif|gif)$/.test(said) ? said : "application/octet-stream";
}

/** An answer read whole, to look through it; null when it weighs more than any answer of a service does. */
async function whole(answer: Response): Promise<ArrayBuffer | null> {
	if (Number(answer.headers.get("Content-Length") ?? 0) > MAX_ANSWER) {
		await answer.body?.cancel();
		return null;
	}
	try {
		return await new Response(answer.body?.pipeThrough(atMost(MAX_ANSWER))).arrayBuffer();
	} catch {
		return null;
	}
}

/**
 * The answer without the key it was asked with: the style of a map names its pictures, letters and tiles with it. It
 * stays here, and this server adds it again when they are asked for. Null when it is in the midst of something else than
 * text, which cannot be mended.
 */
function without(key: string, bytes: ArrayBuffer): ArrayBuffer | string | null {
	// One character for each byte: whatever it is, it can be looked through.
	if (!new TextDecoder("latin1").decode(bytes).includes(key)) {
		return bytes;
	}
	try {
		return new TextDecoder("utf-8", { fatal: true, ignoreBOM: false }).decode(bytes).replaceAll(key, "");
	} catch {
		return null;
	}
}

/**
 * An answer passed on as it comes. The end of each piece waits for the next, as long as a key less one letter: a key
 * cut in two is then seen whole before any of it has left, and the answer stops there.
 */
function guarded(body: ReadableStream<Uint8Array> | null, key: string, service: string): ReadableStream<Uint8Array> | null {
	if (!body || key === "") return body;
	const decoder = new TextDecoder();
	const encoder = new TextEncoder();
	let held = "";
	const look = (seen: string, out: TransformStreamDefaultController<Uint8Array>, keep: number): void => {
		if (seen.includes(key)) {
			log("service_named_key", { service });
			held = "";
			out.error(new Error("refused"));
			return;
		}
		held = seen.slice(seen.length - Math.min(keep, seen.length));
		if (seen.length > held.length) {
			out.enqueue(encoder.encode(seen.slice(0, seen.length - held.length)));
		}
	};
	return body.pipeThrough(
		new TransformStream<Uint8Array, Uint8Array>({
			transform: (piece, out) => look(held + decoder.decode(piece, { stream: true }), out, key.length - 1),
			flush: (out) => look(held + decoder.decode(), out, 0),
		}),
	);
}

/**
 * Headers that mean something to TomTom, with what the apps say in them. The language is the app's own, which it asks
 * TomTom for by this header: what the browser adds by itself says more of the person, and TomTom refuses what it does
 * not know.
 */
const PASSED: Record<string, RegExp> = { "tomtom-api-version": /^[23]$/, attributes: /^(?:results|incidents)$/, "accept-language": /^(?:fr|en)$/ };

/** [visitor]: on a public site, where the request comes from; null for the owner of a site of their own. */
export async function maps(request: Request, url: URL, env: Env, ctx: ExecutionContext, visitor: string | null = null): Promise<Response> {
	const [, , , service, ...rest] = url.pathname.split("/");
	const path = rest.join("/");
	const known = rulesFor(service ?? "", path);
	if (known.length === 0) {
		return fail(404, "not_found");
	}
	const asked = known.filter((r) => r.method === request.method);
	if (asked.length === 0) {
		return fail(405, "method_not_allowed", { Allow: [...new Set(known.map((r) => r.method))].join(", ") });
	}
	const rule = asked.find((r) => takes(r, url.searchParams));
	if (!rule) {
		return fail(400, "unknown_parameter");
	}
	if (visitor !== null && (await tooFast(env, visitor, rule.tile === true))) {
		return refused("too_many_requests");
	}
	const target = new URL(rule.to(rule.path.exec(path)!));
	for (const [name, value] of url.searchParams) {
		if (!KEYS.includes(name.toLowerCase())) {
			target.searchParams.append(name, value);
		}
	}
	for (const [name, value] of Object.entries(rule.sends?.(url.searchParams) ?? {})) {
		if (value === null) {
			target.searchParams.delete(name);
		} else {
			target.searchParams.set(name, value);
		}
	}
	let cost = 1;
	if (rule.many) {
		// Counted as many as are asked for, and asked for as many as are counted.
		cost = Math.min(Math.max(1, Math.trunc(Number(target.searchParams.get(rule.many.name) ?? 1)) || 1), rule.many.most);
		target.searchParams.set(rule.many.name, String(cost));
	}
	const door = access(service as Service, target, env);
	if (!door) {
		return fail(503, "no_key");
	}
	for (const [name, value] of Object.entries(door.query ?? {})) {
		target.searchParams.set(name, value);
	}
	let text: string | undefined;
	if (rule.method === "POST") {
		const given = await readJson(request, visitor === null ? MAX_BODY : MAX_BODY_OPEN);
		if (!given.ok) {
			return fail(given.status, given.error);
		}
		const shape = visitor !== null && rule.open ? rule.open : rule.shape;
		const body = shape ? shape(given.value) : given.value;
		text = JSON.stringify(body);
		if (rule.cost) {
			cost = Math.min(Math.max(1, Math.round(rule.cost(body)) || 1), 10_000);
		}
	}
	const counter = ctx.exports.Counter.getByName("counter");
	const product = typeof rule.product === "function" ? rule.product(target.searchParams) : rule.product;
	const verdict = visitor === null ? ((await counter.spend(product, cost)) ? "ok" : "over_allowance") : await counter.spendFor(visitor, product, cost);
	if (verdict !== "ok") {
		return refused(verdict);
	}
	/**
	 * Gives back [n] that were counted and did not come: all of them to the site, whose count is what the service bills.
	 * A visitor keeps one of what they asked for, come or not: it is the asking their day holds them to, or one who
	 * asks for what never comes would never be done.
	 */
	const giveBack = (n: number): void => {
		if (n > 0) {
			ctx.waitUntil(counter.refund(product, n, visitor, Math.min(n, cost - 1)));
		}
	};
	const headers: Record<string, string> = { ...ASKED_BY, ...door.headers };
	if (service === "mapbox") {
		// A token held to one site is checked against where a request says it comes from: here it comes from this site.
		headers.Referer = `${url.origin}/`;
	}
	for (const [name, said] of service === "tomtom" ? Object.entries(PASSED) : []) {
		const value = request.headers.get(name);
		if (value && said.test(value)) {
			headers[name] = value;
		}
	}
	if (text !== undefined) {
		headers["Content-Type"] = "application/json";
	}
	let answer: Response;
	try {
		answer = await fetch(target, { method: rule.method, headers, ...(text !== undefined ? { body: text } : {}), redirect: "manual", signal: AbortSignal.timeout(rule.stream ? STREAM_MS : TIMEOUT_MS) });
	} catch (error) {
		const late = error instanceof Error && error.name === "TimeoutError";
		// What was not answered in time was asked all the same, and may have been worked on: it stays counted.
		if (!late) {
			giveBack(cost);
		}
		log("service_unreachable", { service: service!, late });
		return fail(504, late ? "timeout" : "unreachable");
	}
	if (!answer.ok) {
		log("service_refused", { service: service!, status: answer.status });
		if (product === "TripadvisorContent") {
			giveBack(cost);
		}
		if (visitor !== null) {
			// Why a service refuses may name the account behind the key: that is for its owner.
			await answer.body?.cancel();
			return json({ error: "refused", status: answer.status }, 502);
		}
		const said = await answer.text().catch(() => "");
		return json({ error: "refused", status: answer.status, detail: (door.key ? said.replaceAll(door.key, "…") : said).replace(/\s+/g, " ").slice(0, 400) }, 502);
	}
	if (rule.stream) {
		return new Response(guarded(answer.body, door.key, service!), {
			headers: { ...pageHeaders(PASSING_POLICY), "Content-Type": "text/event-stream; charset=utf-8", "Cache-Control": "no-store" },
		});
	}
	let type = nameOf(answer.headers.get("Content-Type"));
	// Mapbox's token is public, and a picture holds no text.
	const looked = door.key !== "" && service !== "mapbox" && !type.startsWith("image/");
	let said: ArrayBuffer | string | ReadableStream<Uint8Array> | null;
	if (!looked && !rule.photos && !rule.came) {
		said = answer.body?.pipeThrough(atMost(MAX_ANSWER)) ?? null;
	} else {
		const bytes = await whole(answer);
		if (bytes === null) {
			log("service_said_too_much", { service: service! });
			return fail(502, "refused");
		}
		const clean = looked ? without(door.key, bytes) : bytes;
		if (clean === null) {
			log("service_named_key", { service: service! });
			return fail(502, "refused");
		}
		said = clean;
		const words = (): string => (typeof clean === "string" ? clean : new TextDecoder().decode(clean));
		if (rule.photos) {
			said = await sealPhotos(words(), env, ctx);
			type = JSON_TYPE;
		} else if (rule.came) {
			let came = cost;
			try {
				came = rule.came(JSON.parse(words()));
			} catch {
				// Counted whole.
			}
			giveBack(cost - came);
			if (came > cost) {
				ctx.waitUntil(counter.owed(product, came - cost, visitor));
			}
		}
	}
	return new Response(said, {
		headers: {
			...pageHeaders(PASSING_POLICY),
			"Content-Type": type,
			"Cache-Control": rule.keep ? `private, max-age=${rule.keep}` : "no-store",
		},
	});
}
