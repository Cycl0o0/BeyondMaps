import { type At, encodeLine, encodeSpot, type PlaceSpot, type RouteSpot, simplify, type Spot, type SpotLeg } from "../../shared/spot.ts";
import { type Found, whereOf } from "../core/place.ts";
import { type Route, type TravelMode } from "../core/route.ts";
import { chosenRoute, type DirectionsPanel } from "../panels.ts";
import { capital, say } from "../words.ts";
import { copy, share } from "./links.ts";
import { graph } from "../graph.ts";

/**
 * A place or a way handed over as a page anyone can open (shared/spot.ts, CONTRACT.md "Places and ways"): the server
 * gives the link an id, for its map; what it shows goes after its `#`, which no server ever sees.
 */

const WAY: Record<TravelMode, RouteSpot["m"]> = { Drive: "drive", Transit: "transit", Walk: "walk", Cycle: "cycle" };

/** Asks the server for an id: only that is kept there, and who sends it is said back. */
async function made(): Promise<{ id: string; by: string | null }> {
	const answer = await fetch("/api/v1/spots", { method: "POST", headers: { "Content-Type": "application/json" }, body: "{}" });
	if (!answer.ok) throw new Error(`spot: HTTP ${answer.status}`);
	const said = (await answer.json()) as { id?: unknown; by?: unknown };
	if (typeof said.id !== "string") throw new Error("spot: no id");
	return { id: said.id, by: typeof said.by === "string" ? said.by : null };
}

export async function linkTo(spot: Spot): Promise<string> {
	const { id, by } = await made();
	return `${location.origin}/${spot.k}/${id}#${await encodeSpot(by ? { ...spot, b: by } : spot)}`;
}

export function placeSpot(found: Found): PlaceSpot {
	const p = found.best;
	const out: PlaceSpot = { v: 1, k: "place", n: p.name, p: [p.position.lat, p.position.lon] };
	if (p.category) out.c = capital(p.category);
	const where = whereOf(p);
	if (where && where !== p.name) out.a = where;
	if (p.phone) out.t = p.phone;
	if (p.website) out.w = p.website;
	return out;
}

const hex = (c: string | null | undefined): string | undefined => (c && /^#?[0-9a-fA-F]{6}$/.test(c) ? (c.startsWith("#") ? c : `#${c}`) : undefined);

/** Where one sets out from, when it is where one is: its address, as the services read it. */
async function startName(at: { lat: number; lon: number }): Promise<string> {
	const found = await graph().places.addressBy(at, AbortSignal.timeout(4_000)).catch(() => null);
	return (found && (whereOf(found)?.split(", ")[0] ?? found.name)) || say("start_point");
}

export function routeSpot(p: DirectionsPanel, route: Route, startNamed: string | null = null): RouteSpot {
	const line = route.geometry.map((q): At => [q.lat, q.lon]);
	const first = p.stops[0];
	const last = p.stops.at(-1);
	const start = first?.position ?? route.geometry[0]!;
	const end = last?.position ?? route.geometry.at(-1)!;
	const out: RouteSpot = {
		v: 1,
		k: "route",
		m: WAY[route.mode],
		f: { n: first?.name ?? startNamed ?? say("start_point"), p: [start.lat, start.lon] },
		to: { n: last?.name ?? say("destination"), p: [end.lat, end.lon] },
		d: Math.round(route.durationS),
		l: Math.round(route.distanceM),
		g: encodeLine(simplify(line)),
	};
	if (route.summary) out.s = route.summary;
	if (route.departure && route.arrival) {
		out.dep = route.departure;
		out.arr = route.arrival;
	}
	if (route.quiet) out.q = true;
	const legs = route.legs.map((l): SpotLeg => {
		const leg: SpotLeg = { m: l.mode, f: l.from.name, t: l.to.name, dep: l.departure, arr: l.arrival };
		if (l.line) leg.l = l.line;
		if (hex(l.color)) leg.c = hex(l.color);
		if (hex(l.textColor)) leg.tc = hex(l.textColor);
		if (l.headsign) leg.h = l.headsign;
		return leg;
	});
	if (legs.length > 0) out.legs = legs.slice(0, 30);
	return out;
}

/** By the browser's own sharing on a phone, else on the clipboard. */
async function hand(title: string, url: string): Promise<void> {
	if (navigator.share && matchMedia("(pointer: coarse)").matches) {
		await navigator.share({ title, url }).catch(() => {});
		return;
	}
	await copy(`${title}\n${url}`);
}

/** A place, as a page anyone can open; as a link to another map when that page cannot be made. */
export async function sharePlace(found: Found): Promise<void> {
	let url: string;
	try {
		url = await linkTo(placeSpot(found));
	} catch {
		return share(found.best.name, found.best.position);
	}
	await hand(found.best.name, url);
}

/** The way shown, as a page anyone can open. */
export async function shareRoute(p: DirectionsPanel): Promise<void> {
	const route = chosenRoute(p);
	if (!route) return;
	const to = p.stops.at(-1)?.name ?? say("destination");
	let url: string;
	try {
		const first = p.stops[0];
		const from = first?.name ? null : await startName(first?.position ?? route.geometry[0]!);
		url = await linkTo(routeSpot(p, route, from));
	} catch {
		return share(to, route.geometry.at(-1)!);
	}
	await hand(to, url);
}
