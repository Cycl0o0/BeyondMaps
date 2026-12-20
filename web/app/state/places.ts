import { createMemo, createRoot, createSignal } from "solid-js";
import { quick } from "../core/geodesy.ts";
import { at, type LatLon } from "../core/latlon.ts";
import type { Kind } from "../core/place.ts";
import { ofKind } from "../generated/kinds.ts";
import type { Waypoint } from "../core/exchange.ts";

export const ROLES = ["Home", "Work", "Favorite", /** Where the car or the bike was left. */ "Parked"] as const;
export type Role = (typeof ROLES)[number];

/** A place the person keeps: the name they gave it, where it is and what it is. Written as the phone writes it (data/Store.kt). */
export interface SavedPlace {
	id: string;
	name: string;
	position: LatLon;
	kind: Kind;
	role: Role;
	where: string | null;
	/** Seconds since 1970, as in `favorites.json`. */
	created: number;
	/** When it was last changed, in milliseconds: the latest wins when the phone and the web both did. */
	updatedAt: number;
	/** Removed, and remembered as such for a while: the phone has to hear of it. */
	deleted: boolean;
	/** What a newer phone may have written, and this page does not know: handed back as it was. */
	more?: Record<string, unknown>;
}

const REMEMBERED_MS = 90 * 24 * 3_600_000;

/** A place as it was written, by the phone or here; null when it is not one. */
export function readPlace(value: unknown): SavedPlace | null {
	if (typeof value !== "object" || value === null) return null;
	const { id, name, position, kind, role, where, created, updatedAt, deleted, ...more } = value as Record<string, unknown>;
	const where2 = position as { lat?: number; lon?: number } | undefined;
	const p = at(where2?.lat, where2?.lon);
	if (typeof id !== "string" || typeof name !== "string" || !p) return null;
	const since = typeof created === "number" ? created : 0;
	return {
		id,
		name,
		position: p,
		kind: typeof kind === "string" && kind in ofKind ? (kind as Kind) : "Place",
		role: ROLES.includes(role as Role) ? (role as Role) : "Favorite",
		where: typeof where === "string" ? where : null,
		created: since,
		updatedAt: typeof updatedAt === "number" ? updatedAt : since * 1000,
		deleted: deleted === true,
		...(Object.keys(more).length > 0 ? { more } : {}),
	};
}

/** Always in the same order, so that two copies of a place can be told equal. */
export const writePlace = (p: SavedPlace): Record<string, unknown> => ({
	...p.more,
	id: p.id,
	name: p.name,
	position: { lat: p.position.lat, lon: p.position.lon },
	kind: p.kind,
	role: p.role,
	...(p.where === null ? {} : { where: p.where }),
	created: p.created,
	updatedAt: p.updatedAt,
	deleted: p.deleted,
});

/** Two lists of the same places, changed apart: of each place, its latest state. */
export function mergePlaces(here: SavedPlace[], there: SavedPlace[], now = Date.now()): SavedPlace[] {
	const latest = new Map<string, SavedPlace>();
	for (const p of [...here, ...there]) {
		const known = latest.get(p.id);
		if (!known || p.updatedAt > known.updatedAt) latest.set(p.id, p);
	}
	// Home set on both sides: the last one set is home.
	for (const role of ["Home", "Work", "Parked"] as const) {
		const same = [...latest.values()].filter((p) => !p.deleted && p.role === role).sort((a, b) => b.updatedAt - a.updatedAt);
		for (const p of same.slice(1)) latest.set(p.id, { ...p, deleted: true });
	}
	return [...latest.values()].filter((p) => !(p.deleted && now - p.updatedAt > REMEMBERED_MS));
}

export const samePlaces = (a: SavedPlace[], b: SavedPlace[]): boolean => {
	const text = (list: SavedPlace[]) => list.map((p) => JSON.stringify(writePlace(p))).sort().join("\n");
	return a.length === b.length && text(a) === text(b);
};

const [all, setAll] = createSignal<SavedPlace[]>([]);
/** Those removed lately included. */
export const allPlaces = all;
export const saved = createRoot(() => createMemo(() => all().filter((p) => !p.deleted)));

const changed: (() => void)[] = [];
/** Called after each change made here: there is something to keep, and to send. */
export const whenPlacesChange = (then: () => void): void => {
	changed.push(then);
};

/** Takes the places as they are after those of the phone were merged in. */
export const takePlaces = (merged: SavedPlace[]): void => {
	if (!samePlaces(merged, all())) setAll(merged);
};

function change(next: SavedPlace[]): void {
	setAll(next);
	for (const then of changed) then();
}

export function savedAt(position: LatLon): SavedPlace | null {
	const near = saved().filter((p) => quick(p.position, position) < 25);
	return near.sort((a, b) => quick(a.position, position) - quick(b.position, position))[0] ?? null;
}

export const newPlace = (of: Pick<SavedPlace, "name" | "position"> & Partial<SavedPlace>): SavedPlace => {
	const now = Date.now();
	return { id: crypto.randomUUID(), kind: "Place", role: "Favorite", where: null, created: Math.floor(now / 1000), updatedAt: now, deleted: false, ...of };
};

export function savePlace(place: SavedPlace): void {
	const now = Date.now();
	// One home, one work: a new one replaces the old.
	const others = all()
		.filter((p) => p.id !== place.id)
		.map((p) => (!p.deleted && place.role !== "Favorite" && p.role === place.role ? { ...p, deleted: true, updatedAt: now } : p));
	change([...others, { ...place, deleted: false, updatedAt: now }]);
}

export const removePlace = (id: string): void => change(all().map((p) => (p.id === id ? { ...p, deleted: true, updatedAt: Date.now() } : p)));

/** Adds the points that are not already there; returns how many. */
export function importPlaces(points: Waypoint[]): number {
	const out = [...all()];
	let added = 0;
	for (const p of points) {
		if (out.some((o) => !o.deleted && o.name === p.name && quick(o.position, p.position) < 5)) continue;
		out.push(newPlace({ name: p.name, position: p.position, ...(p.created ? { created: p.created } : {}) }));
		added++;
	}
	if (added > 0) change(out);
	return added;
}

export const exportPlaces = (): Waypoint[] => saved().filter((p) => p.role !== "Parked").map((p) => ({ name: p.name, position: p.position, created: p.created }));
