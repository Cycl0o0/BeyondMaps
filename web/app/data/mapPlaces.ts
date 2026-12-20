import { best, same as samePlace, similarity } from "../core/agreement.ts";
import { quick } from "../core/geodesy.ts";
import { type Tile, tileOf, tilePath } from "../core/grids.ts";
import { type Bounds, inside, type LatLon } from "../core/latlon.ts";
import type { By, Found, Kind, Place, Service } from "../core/place.ts";
import { type MapboxPlace, mapboxPlaces, placesInTile, short } from "../core/surroundings.ts";
import { attempt, bytes, type Door, ServiceError } from "./http.ts";

/**
 * The places of the maps of HERE, TomTom and Esri around what the map shows, the same place once (data/MapPlaces.kt):
 * the map of Mapbox draws its own, and these add those it does not know. A tile of zoom 16 holds all of a service's
 * places; tiles are kept while the page is open.
 */

const ZOOM = 16;
/** From this zoom of the map, a street's: before, they would be too many. */
export const SHOWN_FROM = 16.5;
/** More tiles than this, and the map is too far out for its places. */
const MAX_TILES = 6;
/** A cell of the grid places are looked up in: about 130 m by 95 m here. */
const CELL = 0.0012;
/** Two services may set one place this far apart: one at its door, one in the middle of its building. */
const SAME_M = 80;
/** How many places Mapbox's map writes where the app shows streets (shared/standard.ts: `densityPointOfInterestLabels`). */
export const DENSITY = 4;
const LIMIT_MS = 9_000;

const kept = new Map<string, Place[] | MapboxPlace[]>();

/** The tiles of zoom 16 that cover [area]; null when they are too many. */
export function tilesOf(area: Bounds): Tile[] | null {
	const a = tileOf({ lat: area.north, lon: area.west }, ZOOM);
	const b = tileOf({ lat: area.south, lon: area.east }, ZOOM);
	if ((b.x - a.x + 1) * (b.y - a.y + 1) > MAX_TILES) return null;
	const out: Tile[] = [];
	for (let x = a.x; x <= b.x; x++) for (let y = a.y; y <= b.y; y++) out.push({ z: ZOOM, x, y });
	return out;
}

const DOORS: Record<Service, Door> = { Mapbox: "mapbox", Here: "here", TomTom: "tomtom", Esri: "esri" };

async function tile(service: Service, id: Tile, language: string, signal: AbortSignal): Promise<Place[] | MapboxPlace[]> {
	const key = `${service}/${language}/${tilePath(id)}`;
	const known = kept.get(key);
	if (known) return known;
	const data =
		service === "Mapbox"
			? await bytes("Mapbox", "mapbox", `v4/mapbox.mapbox-streets-v8-lite/${tilePath(id)}.vector.pbf`, { signal })
			: service === "Here"
				? await bytes("HERE", "here", `omv/${tilePath(id)}`, { signal })
				: service === "TomTom"
					? await bytes("TomTom", "tomtom", `maps/orbis/display/vector/tile/${tilePath(id)}`, { headers: { "TomTom-Api-Version": "2" }, signal })
					: await bytes("Esri", "esri", `basemaps-api/arcgis/rest/services/World_Places_v2/VectorTileServer/tile/${id.z}/${id.y}/${id.x}.pbf`, { signal });
	let places: Place[] | MapboxPlace[];
	try {
		places = service === "Mapbox" ? mapboxPlaces(data, id, language) : placesInTile(service, data, id, language);
	} catch {
		throw new ServiceError("BadAnswer", service, "not a tile");
	}
	kept.set(key, places);
	if (kept.size > 64) kept.delete(kept.keys().next().value!);
	return places;
}

/** The places the others know around, each once, and those Mapbox's map knows. */
export interface Around {
	places: Found[];
	mapbox: MapboxPlace[];
}

/** The places within [area], from the services that have a key here. Nothing when it would take more than a few tiles. */
export async function placesWithin(area: Bounds, doors: readonly Door[], language: string, signal: AbortSignal): Promise<Around> {
	const ids = tilesOf(area);
	if (!ids) return { places: [], mapbox: [] };
	const services = (["Mapbox", "Here", "TomTom", "Esri"] as const).filter((s) => doors.includes(DOORS[s]));
	// Mapbox's own places are read to leave them to its map: with no one else's to add, there is nothing to ask.
	if (!services.some((s) => s !== "Mapbox")) return { places: [], mapbox: [] };
	const lists: Partial<Record<Service, (Place | MapboxPlace)[]>> = {};
	await Promise.all(
		services.map(async (s) => {
			const all = await Promise.all(ids.map(async (id) => {
				const answer = await attempt(LIMIT_MS, (own) => tile(s, id, language, AbortSignal.any([signal, own])));
				return answer.ok ? answer.value : [];
			}));
			lists[s] = all.flat().filter((p) => inside(area, p.position));
		}),
	);
	const { Mapbox: mapbox = [], ...others } = lists;
	return { places: mergePlaces(others as By<Place[]>), mapbox: mapbox as MapboxPlace[] };
}

/**
 * The same place once, with every service that knows it: each is joined to the nearest group of the same place that its
 * service is not in yet. Only the places a few cells around are compared, so that thousands stay quick.
 */
export function mergePlaces(lists: By<Place[]>): Found[] {
	const grid = new Map<string, Map<Service, Place>[]>();
	const all: Map<Service, Place>[] = [];
	const cell = (p: LatLon): [number, number] => [Math.floor(p.lat / CELL), Math.floor(p.lon / CELL)];
	for (const service of ["Mapbox", "Here", "TomTom", "Esri"] as const) {
		for (const place of lists[service] ?? []) {
			const [row, column] = cell(place.position);
			const near: Map<Service, Place>[] = [];
			for (let dy = -1; dy <= 1; dy++) for (let dx = -1; dx <= 1; dx++) near.push(...(grid.get(`${row + dy}:${column + dx}`) ?? []));
			let home: Map<Service, Place> | null = null;
			let least = Number.POSITIVE_INFINITY;
			for (const g of near) {
				if (g.has(service) || ![...g.values()].some((p) => samePlace(p, place))) continue;
				const d = Math.min(...[...g.values()].map((p) => quick(p.position, place.position)));
				if (d < least) [home, least] = [g, d];
			}
			// A service may list one place twice, its name written two ways: the second is dropped.
			const twice = near.some((g) => {
				const own = g.get(service);
				return own !== undefined && quick(own.position, place.position) < 30 && similarity(own.name, place.name) >= 0.99;
			});
			if (home) home.set(service, place);
			else if (!twice) {
				const g = new Map<Service, Place>([[service, place]]);
				all.push(g);
				const key = `${row}:${column}`;
				grid.set(key, [...(grid.get(key) ?? []), g]);
			}
		}
	}
	return all.map((g) => {
		const by = Object.fromEntries(g) as By<Place>;
		return { best: best(by), by };
	});
}

const members = (f: Found): Place[] => {
	const all = Object.values(f.by).filter((p): p is Place => p !== undefined);
	return all.length > 0 ? all : [f.best];
};

/** Whether what Mapbox names [names] at [at] is [f]: a name alike under any of the names it is given, a few steps away. */
export const same = (f: Found, names: readonly string[], at: LatLon): boolean =>
	members(f).some((p) => quick(at, p.position) < SAME_M && names.some((n) => similarity(n, p.name) >= 0.6));

/** Whether Mapbox's Standard map means to write [p] at [zoom], as many as [density] asks for: its filter of `poi-label`. */
export function drawable(p: MapboxPlace, zoom: number, density = DENSITY): boolean {
	const step = zoom < 16 ? -2 : zoom < 18 ? -1 : 0;
	const more = p.group === "park_like" ? 4 : p.group === "store_like" ? 3 : p.group === "visitor_amenities" ? 2 : p.group === "lodging" ? 1 : 2;
	return p.rank <= step + more + density;
}

/** The room a name takes around its point, in px, y downwards. */
interface Box {
	x: number;
	y: number;
	left: number;
	top: number;
	right: number;
	bottom: number;
}
const hits = (a: Box, b: Box): boolean => a.x + a.left < b.x + b.right && b.x + b.left < a.x + a.right && a.y + a.top < b.y + b.bottom && b.y + b.top < a.y + a.bottom;

/** The classes whose name Mapbox writes above their point. */
const ABOVE = new Set(["building", "general", "place_like"]);

/** The map at [zoom] around [origin], in px: where names are written, and the room they take (MapPlaces.Screen). */
function screen(origin: LatLon, zoom: number) {
	const px = (40_075_016 * Math.cos((origin.lat * Math.PI) / 180)) / (512 * 2 ** zoom);
	const kx = (111_320 * Math.cos((origin.lat * Math.PI) / 180)) / px;
	const ky = 110_574 / px;
	const x = (p: LatLon) => (p.lon - origin.lon) * kx;
	const y = (p: LatLon) => (origin.lat - p.lat) * ky;
	/** How wide [name] is written at [size], at most [most], and on how many lines. */
	const text = (name: string, size: number, most: number): [number, number] => {
		const wide = name.length * 0.55 * size;
		return [Math.min(wide, most), Math.min(3, Math.max(1, Math.ceil(wide / most)))];
	};
	return {
		/** A name of Mapbox's Standard map (`poi-label`): its icon, and the name, 13 or 18 px, under it or, for a building, above. */
		mapbox(p: MapboxPlace): Box {
			const size = p.size < (zoom < 17 ? 5 : 13) ? 18 : 13;
			const [wide, lines] = text(p.names[0]!, size, 10 * size);
			const half = Math.max(wide, 22) / 2 + 4;
			const tall = lines * size * 1.2;
			return ABOVE.has(p.group)
				? { x: x(p.position), y: y(p.position), left: -half, top: -(11 + 0.6 * size + tall) - 4, right: half, bottom: 15 }
				: { x: x(p.position), y: y(p.position), left: -half, top: -15, right: half, bottom: 11 + 0.8 * size + tall + 4 };
		},
		/** One of the app's (map/layers.ts): a disc of 15 px, the short name under it in 11.5 px, 8 ems wide at most. */
		own(name: string, at: LatLon): Box {
			const [wide, lines] = text(short(name), 11.5, 92);
			const half = Math.max(wide, 15) / 2 + 2;
			return { x: x(at), y: y(at), left: -half, top: -9.5, right: half, bottom: 7.5 + 9.8 + lines * 13.8 + 2 };
		},
	};
}

/**
 * What the map shows at [zoom] (MapPlaces.shown). Mapbox's places first, as its Standard map writes them: the most
 * important first, each where its name has room. Then those of the others that keep out of that room. One Mapbox knows but
 * has no room for here is shown under Mapbox's name and where Mapbox puts it, so that nothing changes when Mapbox writes it
 * itself; one it writes is left to it. Those that go first come first.
 */
export function shown(places: Found[], mapbox: readonly MapboxPlace[], zoom: number, density = DENSITY): Found[] {
	const origin = places[0]?.best.position;
	if (!origin) return places;
	const at = screen(origin, zoom);
	const taken: Box[] = [];
	const written = new Set<MapboxPlace>();
	for (const k of mapbox.filter((p) => drawable(p, zoom, density)).sort((a, b) => a.rank - b.rank)) {
		const b = at.mapbox(k);
		if (!taken.some((t) => hits(t, b))) {
			taken.push(b);
			written.add(k);
		}
	}
	const grid = new Map<string, MapboxPlace[]>();
	const cell = (p: LatLon): [number, number] => [Math.floor(p.lat / CELL), Math.floor(p.lon / CELL)];
	for (const k of mapbox) {
		const key = cell(k.position).join(":");
		grid.set(key, [...(grid.get(key) ?? []), k]);
	}
	const near = (p: LatLon): MapboxPlace[] => {
		const [row, column] = cell(p);
		const out: MapboxPlace[] = [];
		for (let dy = -1; dy <= 1; dy++) for (let dx = -1; dx <= 1; dx++) out.push(...(grid.get(`${row + dy}:${column + dx}`) ?? []));
		return out;
	};
	const out: Found[] = [];
	for (const f of [...places].sort((a, b) => rank(b) - rank(a))) {
		let k: MapboxPlace | undefined;
		for (const p of members(f)) {
			k = near(p.position).find((m) => same(f, m.names, m.position));
			if (k) break;
		}
		if (k && written.has(k)) continue;
		const g: Found = k ? { ...f, best: { ...f.best, name: k.names[0]!, position: k.position } } : f;
		const b = at.own(g.best.name, g.best.position);
		if (!taken.some((t) => hits(t, b))) out.push(g);
	}
	return out;
}

/**
 * The places away from what Mapbox writes at the moment, as the map tells it: one of the same name a few steps away is the
 * same, and one in the room of its name would take it.
 */
export function without(places: Found[], drawn: readonly [string, LatLon][], zoom: number): Found[] {
	const origin = drawn[0]?.[1];
	if (!origin) return places;
	const at = screen(origin, zoom);
	const taken = drawn.map(([name, p]) => at.mapbox({ names: [name], position: p, rank: 0, size: 16, group: "" }));
	return places.filter((f) => drawn.every(([name, p]) => !same(f, [name], p)) && !taken.some((t) => hits(t, at.own(f.best.name, f.best.position))));
}

const GOING: ReadonlySet<Kind> = new Set<Kind>(["Food", "Cafe", "Bar", "Bakery", "Culture", "Cinema", "Park"]);
const NEEDED: ReadonlySet<Kind> = new Set<Kind>(["Grocery", "Pharmacy", "Hotel", "Health"]);

/** Which go first when there is no room for all: those more services know, then what one goes out to. */
export const rank = (f: Found): number => Object.keys(f.by).length * 10 + (GOING.has(f.best.kind) ? 3 : NEEDED.has(f.best.kind) ? 2 : 0);
