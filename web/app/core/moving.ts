import { between, bearing, quick } from "./geodesy.ts";
import type { LatLon } from "./latlon.ts";
import { type StopVisit, transitKind } from "./route.ts";
import type { Kind } from "./place.ts";

/**
 * A vehicle of public transport between two stops (Moving.kt): at the times its network gives, or without its live data
 * at those of its timetable (Transitous's `map/trips`).
 */
export interface Moving {
	tripId: string;
	line: string | null;
	/** MOTIS's mode: TRAM, BUS… */
	mode: string;
	color: string | null;
	textColor: string | null;
	from: StopVisit;
	to: StopVisit;
	/** Epoch milliseconds. */
	departure: number;
	arrival: number;
	realtime: boolean;
	/** The way between the two stops. */
	path: LatLon[];
}

/** A vehicle where it is at a moment, and which way it faces; [stopped] at a stop. */
export interface Vehicle {
	segment: Moving;
	at: LatLon;
	bearing: number;
	stopped: boolean;
}

export const movingKind = (m: Moving): Kind | null => transitKind(m.mode);

/** How long before it leaves a run not yet started shows at its first stop. */
const EARLY_MS = 90_000;

/** Which way the way goes from its point [i]. */
function heading(path: LatLon[], i: number): number {
	if (path.length < 2) return 0;
	const k = Math.min(Math.max(i, 0), path.length - 2);
	return bearing(path[k]!, path[k + 1]!);
}

/** Along the way of [m], as far as the share of its time gone at [t]. */
function along(m: Moving, t: number): Vehicle | null {
	const path = m.path;
	if (path.length === 0) return null;
	if (path.length === 1) return { segment: m, at: path[0]!, bearing: 0, stopped: true };
	const share = Math.min(1, Math.max(0, (t - m.departure) / Math.max(1, m.arrival - m.departure)));
	const lengths = path.slice(1).map((p, i) => quick(path[i]!, p));
	let left = lengths.reduce((a, b) => a + b, 0) * share;
	for (let i = 0; i < lengths.length; i++) {
		if (left <= lengths[i]! || i === lengths.length - 1) {
			const f = lengths[i]! > 0 ? Math.min(1, Math.max(0, left / lengths[i]!)) : 0;
			return { segment: m, at: between(path[i]!, path[i + 1]!, f), bearing: heading(path, i), stopped: share <= 0 || share >= 1 };
		}
		left -= lengths[i]!;
	}
	return null;
}

/**
 * Where each run of [segments] is at [t] (Vehicles.at): between two stops along the way, as far as the time gone since it
 * left; between two segments waiting at the stop; one not yet started at its first stop shortly before it leaves.
 */
export function vehiclesAt(segments: readonly Moving[], t: number): Vehicle[] {
	const runs = new Map<string, Moving[]>();
	for (const s of segments) runs.set(s.tripId, [...(runs.get(s.tripId) ?? []), s]);
	const out: Vehicle[] = [];
	for (const run of runs.values()) {
		const sorted = [...run].sort((a, b) => a.departure - b.departure);
		const now = sorted.find((s) => t >= s.departure && t <= s.arrival);
		if (now) {
			const v = along(now, t);
			if (v) out.push(v);
			continue;
		}
		const before = sorted.filter((s) => t >= s.arrival).at(-1);
		const after = sorted.find((s) => t < s.departure);
		if (before && after && before.path.length > 0) out.push({ segment: before, at: before.path.at(-1)!, bearing: heading(before.path, before.path.length - 2), stopped: true });
		else if (!before && after && after.path.length > 0 && after.departure - t <= EARLY_MS) out.push({ segment: after, at: after.path[0]!, bearing: heading(after.path, 0), stopped: true });
	}
	return out;
}
