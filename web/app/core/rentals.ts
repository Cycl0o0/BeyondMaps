import { similarity } from "./agreement.ts";
import { quick } from "./geodesy.ts";
import type { LatLon } from "./latlon.ts";
import { folded } from "./text.ts";

/** What a shared vehicle is: the form factors of GBFS, as one calls them (core/Rentals.kt). */
export type Ride = "Bike" | "CargoBike" | "Scooter" | "Moped" | "Car" | "Other";

/** Vehicles of one sort at one spot. */
export interface Fleet {
	ride: Ride;
	electric: boolean;
	count: number;
}

/** Who rents them: one name for all the cities of a brand. */
export interface Operator {
	id: string;
	name: string;
	url: string | null;
}

/** Where a shared vehicle can be taken: a station and what it holds, or vehicles left in the street. */
export interface Rental {
	id: string;
	operator: Operator;
	at: LatLon;
	/** A station's own name; null for vehicles in the street and for spots named only by a code. */
	station: string | null;
	address: string | null;
	/** What can be taken there now, the most numerous first. */
	fleet: Fleet[];
	/** What it is for when it is empty: the icon of a station without a vehicle. */
	ride: Ride;
	/** Free docks, when the station tells. */
	docks: number | null;
	/** A real station, where vehicles are taken and left: shown even when empty. */
	docked: boolean;
	/** It rents at the moment. */
	open: boolean;
	/** The operator's own link to it, else to its service. */
	link: string | null;
}

export const countOf = (r: Rental): number => r.fleet.reduce((n, f) => n + f.count, 0);

/**
 * The nearest spot of each operator for each sort of vehicle it has there, the nearest first: what one would walk to.
 * A spot that is the nearest for two sorts comes once. Empty stations and closed ones do not count.
 */
export function nearestRentals(all: Rental[], here: LatLon): Rental[] {
	const best = new Map<string, { r: Rental; d: number }>();
	for (const r of all) {
		if (!r.open) continue;
		const d = quick(here, r.at);
		for (const ride of new Set(r.fleet.map((f) => f.ride))) {
			const key = `${r.operator.id}|${ride}`;
			const known = best.get(key);
			if (!known || d < known.d) best.set(key, { r, d });
		}
	}
	const seen = new Set<string>();
	return [...best.values()]
		.sort((a, b) => a.d - b.d)
		.map((b) => b.r)
		.filter((r) => !seen.has(r.id) && seen.add(r.id));
}

/** Words a map or a service gives a station of shared bikes: `bicycle-share`, « Vélos en libre-service »… */
const STATION = [
	"bicycle-share", "bicycle_share", "bike-share", "bike share", "bikeshare", "bicycle shar", "bicycle rental", "bicycle_rental", "bicycle-rental",
	"bike rental", "bike_rental", "velo en libre", "velos en libre", "location de velo",
];

export function isStation(words: string | null | undefined): boolean {
	const t = words ? folded(words) : "";
	return t !== "" && STATION.some((w) => t.includes(w));
}

/** How far a station may be from the place that stands for it: a few steps, or a little more under the same name. */
export const NEAR_M = 35;
export const NAMED_M = 90;

/** The station a place of the map or of a search stands for (Rentals.station); null when no operator's feed has one there. */
export function stationOf(all: Rental[], at: LatLon, name: string | null): Rental | null {
	let best: { r: Rental; d: number } | null = null;
	for (const r of all) {
		if (!r.docked) continue;
		const d = quick(r.at, at);
		const there = d <= NEAR_M || (d <= NAMED_M && name !== null && r.station !== null && similarity(r.station, name) >= 0.6);
		if (there && (!best || d < best.d)) best = { r, d };
	}
	return best?.r ?? null;
}

/** A station's name, unless it is only a code: `saintelune_parking_Arceau_20417_zidSIL01K4Q`. */
export function stationName(text: string | null): string | null {
	const t = text?.trim().replace(/\s*\(\d+\)$/, "") ?? "";
	if (!t) return null;
	const letters = [...t].filter((c) => /\p{L}/u.test(c)).length;
	if (!t.includes(" ") && (t.includes("_") || t.length > 24 || (/\d/.test(t) && letters < 3))) return null;
	return t;
}
