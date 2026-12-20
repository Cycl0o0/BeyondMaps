import { kindOf } from "./place.ts";
import type { Kind } from "./place.ts";
import type { LatLon } from "./latlon.ts";

/** One thing of a floor (Indoor.kt): a room, a corridor, a wall, a door, or a named place in it. */
export type Part = "Floor" | "Room" | "Corridor" | "Area" | "Wall" | "Door" | "Place";

export interface IndoorShape {
	kind: Part;
	name: string | null;
	/** The floors it is on. */
	levels: string[];
	/** Rings for a room, a corridor or a floor; one line for a wall; one point for a door or a place. */
	rings: LatLon[][];
	/** What a named place is, for its icon. */
	what: Kind | null;
}

/** What a building has inside, floor by floor, as OpenStreetMap maps it (Simple Indoor Tagging). */
export interface IndoorPlan {
	shapes: IndoorShape[];
	/** Its floors, the lowest first. */
	levels: string[];
}

/** The floors a `level` tag names: `0;1`, `-1;0;2`, `0-2`; `0.0` is `0`. */
export function levelsOf(tag: string | null | undefined): string[] {
	const out: string[] = [];
	for (const part of (tag ?? "").split(";")) {
		const p = part.trim();
		const range = /^(-?\d+)-(-?\d+)$/.exec(p);
		if (range) for (let i = Number(range[1]); i <= Number(range[2]); i++) out.push(String(i));
		else if (p !== "") out.push(Number.isFinite(Number(p)) ? String(Number(p)) : p);
	}
	return [...new Set(out)];
}

/** The order of floors: by height, those that are not numbers last. */
export function sortedLevels(levels: Iterable<string>): string[] {
	const num = (l: string) => (Number.isFinite(Number(l)) ? Number(l) : null);
	return [...new Set(levels)].sort((a, b) => {
		const [x, y] = [num(a), num(b)];
		if (x === null || y === null) return x === null && y === null ? a.localeCompare(b) : x === null ? 1 : -1;
		return x - y;
	});
}

export const centerOf = (s: IndoorShape): LatLon => {
	const r = s.rings[0]!;
	return r.length === 1 ? r[0]! : { lat: r.reduce((a, p) => a + p.lat, 0) / r.length, lon: r.reduce((a, p) => a + p.lon, 0) / r.length };
};

type Raw = { type?: string; tags?: Record<string, string>; lat?: number; lon?: number; geometry?: { lat: number; lon: number }[]; members?: { role?: string; geometry?: { lat: number; lon: number }[] }[] };

const points = (g: Raw["geometry"]): LatLon[] => (g ?? []).filter((p) => Number.isFinite(p?.lat) && Number.isFinite(p?.lon)).map((p) => ({ lat: p.lat, lon: p.lon }));
const same = (a: LatLon | undefined, b: LatLon | undefined) => a !== undefined && b !== undefined && a.lat === b.lat && a.lon === b.lon;

function shape(e: Raw): IndoorShape | null {
	const tags = e.tags ?? {};
	const text = (k: string) => tags[k]?.trim() || null;
	const levels = levelsOf(text("level"));
	if (levels.length === 0) return null;
	const indoor = text("indoor");
	const name = text("name") ?? (indoor === "room" ? text("ref") : null);
	const what0 = kindOf([text("shop"), text("amenity"), text("railway"), text("public_transport")]);
	const what = what0 === "Place" ? null : what0;
	if (e.type === "node") {
		if (!Number.isFinite(e.lat) || !Number.isFinite(e.lon)) return null;
		const at = { lat: e.lat!, lon: e.lon! };
		if (indoor === "door" || text("door") !== null) return { kind: "Door", name: null, levels, rings: [[at]], what: null };
		return name ? { kind: "Place", name, levels, rings: [[at]], what } : null;
	}
	if (e.type === "way") {
		const line = points(e.geometry);
		if (line.length < 2) return null;
		const part: Part | null = indoor === "room" ? "Room" : indoor === "corridor" ? "Corridor" : indoor === "area" ? "Area" : indoor === "level" ? "Floor" : indoor === "wall" ? "Wall" : name ? "Place" : null;
		if (!part) return null;
		if (part === "Place") return { kind: "Place", name, levels, rings: [[{ lat: line.reduce((a, p) => a + p.lat, 0) / line.length, lon: line.reduce((a, p) => a + p.lon, 0) / line.length }]], what };
		if (part !== "Wall" && !same(line[0], line.at(-1))) return null;
		return { kind: part, name: part === "Wall" ? null : name, levels, rings: [line], what };
	}
	if (e.type === "relation") {
		const rings = (e.members ?? []).filter((m) => m.role === "outer").map((m) => points(m.geometry)).filter((r) => r.length >= 4 && same(r[0], r.at(-1)));
		if (rings.length === 0) return null;
		return { kind: indoor === "room" ? "Room" : indoor === "corridor" ? "Corridor" : "Area", name, levels, rings, what };
	}
	return null;
}

/** The plan in an answer of Overpass (`out geom tags`). */
export function parseIndoor(answer: unknown): IndoorPlan {
	const elements = (answer as { elements?: Raw[] } | null)?.elements ?? [];
	const shapes = elements.map(shape).filter((s): s is IndoorShape => s !== null);
	return { shapes, levels: sortedLevels(shapes.flatMap((s) => s.levels)) };
}
