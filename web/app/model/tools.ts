import { similarity } from "../core/agreement.ts";
import { METERS_PER_DEGREE, quick } from "../core/geodesy.ts";
import type { LatLon } from "../core/latlon.ts";
import type { Kind } from "../core/place.ts";
import { transitKind } from "../core/route.ts";
import { findReach, profile, reachBounds } from "../data/ground.ts";
import { attempt, valueOr } from "../data/http.ts";
import type { Reached } from "../data/transit.ts";
import { graph } from "../graph.ts";
import { type MeasurePanel, measurePanel, type ReachPanel, reachPanel } from "../panels.ts";
import { BUSY, loaded } from "../state/observed.ts";
import { map } from "./map.ts";
import { ask, isShown, push } from "./stack.ts";

/** What can be done from a point: how far one gets, and measuring (ui/ToolsUi.kt). */

export function openReach(at: LatLon, name: string | null): void {
	const p = reachPanel(at, name, "Transit");
	push(p);
	void reach(p);
}

/** Asks again for another way of travelling, or another time. */
export async function reach(p: ReachPanel): Promise<void> {
	const given = ask(p);
	p.reach = BUSY;
	const answer = await attempt(20_000, (signal) => findReach(graph().transit, p.from, p.mode, p.minutes, AbortSignal.any([given, signal])));
	if (given.aborted) return;
	p.reach = loaded(answer);
	if (!answer.ok || !isShown(p)) return;
	const r = answer.value;
	const b = reachBounds(r);
	if (b) map.fit(p.mode === "Transit" ? around(r.from, r.stops.map((s) => s.at)) : [{ lat: b.south, lon: b.west }, { lat: b.north, lon: b.east }], { extra: 20 });
}

/** A train may go very far: the map shows what is around. */
function around(from: LatLon, stops: LatLon[]): LatLon[] {
	const sorted = [...stops].sort((a, b) => quick(a, from) - quick(b, from));
	return [...sorted.slice(0, Math.max(1, Math.trunc(sorted.length * 0.93))), from];
}

/** The stops worth naming: the busiest, each station once whatever its operators call it. */
export function notable(stops: Reached[]): Reached[] {
	const kept: Reached[] = [];
	for (const s of stops.filter((r) => r.minutes > 4).sort((a, b) => b.importance - a.importance)) {
		if (kept.length === 14) break;
		if (!kept.some((k) => quick(k.at, s.at) < 400 && similarity(k.name, s.name) >= 0.5)) kept.push(s);
	}
	return kept.sort((a, b) => a.minutes - b.minutes);
}

/** The busiest way to travel a stop offers. */
export function kindOfStop(modes: string[]): Kind {
	const order: Kind[] = ["Rail", "Metro", "Tram", "Ferry", "Bus"];
	const rank = (k: Kind) => (order.includes(k) ? order.indexOf(k) : 9);
	return modes.flatMap((m) => transitKind(m) ?? []).sort((a, b) => rank(a) - rank(b))[0] ?? "Bus";
}

// ----- measuring -----

export const openMeasure = (at: LatLon): void => push(measurePanel(at));

export function measureTo(p: MeasurePanel, at: LatLon): void {
	p.points = [...p.points, at];
	hills(p);
}

export function measureBack(p: MeasurePanel): void {
	if (p.points.length > 1) p.points = p.points.slice(0, -1);
	hills(p);
}

/** The hills along the line, once it has stopped growing. */
function hills(p: MeasurePanel): void {
	const given = ask(p);
	p.profile = null;
	setTimeout(async () => {
		if (given.aborted || p.points.length < 2) return;
		const found = valueOr(await attempt(8_000, (signal) => profile(p.points, signal)), null);
		if (!given.aborted) p.profile = found;
	}, 1_200);
}

/** Square meters inside a closed line (shoelace formula on a plane around its first point). */
export function surfaceOf(points: LatLon[]): number {
	const o = points[0];
	if (!o || points.length < 3) return 0;
	const k = Math.cos((o.lat * Math.PI) / 180);
	const xy = points.map((p): [number, number] => [(p.lon - o.lon) * k * METERS_PER_DEGREE, (p.lat - o.lat) * METERS_PER_DEGREE]);
	const twice = xy.reduce((sum, [x, y], i) => {
		const [u, v] = xy[(i + 1) % xy.length]!;
		return sum + x * v - u * y;
	}, 0);
	return Math.abs(twice) / 2;
}
