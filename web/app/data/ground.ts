import type { Verdict } from "../core/agreement.ts";
import { between, length as lengthOf, quick } from "../core/geodesy.ts";
import { type Tile, tileOf, tilePath, world } from "../core/grids.ts";
import { type Bounds, box, boundsOf, type LatLon, lonLat } from "../core/latlon.ts";
import { type By, entries, SERVICES, type Service } from "../core/place.ts";
import type { Incident, TravelMode } from "../core/route.ts";
import { CLUTTER, mergeNearby, type Nearby, RADIUS_M, readTile, usable, word } from "../core/surroundings.ts";
import { calm, folded } from "../core/text.ts";
import { attempt, bytes, type Failure, json, ServiceError } from "./http.ts";
import { instant, int, type Json, list, num, pair, some, str } from "./json.ts";
import { checked } from "./places.ts";
import type { Reached, Transitous } from "./transit.ts";

// ----- heights along a line: Esri's elevation service -----

/** Meters from the start, and meters above the sea. */
export interface Profile {
	points: [along: number, height: number][];
	min: number;
	max: number;
	climb: number;
	descent: number;
}

export function profileOf(points: [number, number][]): Profile {
	let climb = 0;
	let descent = 0;
	let anchor = points[0]![1];
	for (const [, h] of points) {
		const d = h - anchor;
		// Small steps are the model's, not the road's.
		if (Math.abs(d) < 2.5) continue;
		if (d > 0) climb += d;
		else descent -= d;
		anchor = h;
	}
	const heights = points.map(([, h]) => h);
	return { points, min: Math.min(...heights), max: Math.max(...heights), climb, descent };
}

/** [count] points evenly spaced along a line, with their distance from its start. */
export function sample(line: LatLon[], count: number): [along: number, at: LatLon][] {
	const whole = lengthOf(line);
	const out: [number, LatLon][] = [];
	let i = 0;
	let before = 0;
	for (let k = 0; k < count; k++) {
		const target = (whole * k) / (count - 1);
		while (i < line.length - 2 && before + quick(line[i]!, line[i + 1]!) < target) {
			before += quick(line[i]!, line[i + 1]!);
			i++;
		}
		const l = quick(line[i]!, line[i + 1]!);
		out.push([target, between(line[i]!, line[i + 1]!, l === 0 ? 0 : Math.min(1, Math.max(0, (target - before) / l)))]);
	}
	return out;
}

/** A profile of up to 100 points. The service takes points within 50 km of one another: longer routes have none. */
export async function profile(line: LatLon[], signal?: AbortSignal): Promise<Profile | null> {
	const b = boundsOf(line);
	if (!b || quick({ lat: b.south, lon: b.west }, { lat: b.north, lon: b.east }) > 48_000) return null;
	const whole = lengthOf(line);
	if (whole < 200) return null;
	const samples = sample(line, Math.min(100, Math.max(12, Math.trunc(whole / 60))));
	const answer = checked(await json("Esri", "esri", "at-many-points", { body: { f: "json", coordinates: samples.map(([, p]) => [p.lon, p.lat]) }, ...(signal ? { signal } : {}) }));
	const heights = list(answer?.result?.points).map((p) => num(p?.z));
	if (heights.length !== samples.length || heights.some((h) => h === null)) return null;
	return profileOf(samples.map(([along], i) => [along, heights[i]!]));
}

// ----- TomTom's traffic incidents in an area -----

export async function incidentsIn(area: Bounds, language: string, signal?: AbortSignal): Promise<Incident[]> {
	const answer = await json("TomTom", "tomtom", "maps/orbis/traffic/incidents/details", {
		query: { bbox: box(area), language: language === "fr" ? "fr-FR" : "en-GB" },
		headers: { "TomTom-Api-Version": "2", Attributes: "incidents" },
		...(signal ? { signal } : {}),
	});
	return parseIncidents(answer);
}

export function parseIncidents(answer: Json): Incident[] {
	return some(
		list(answer?.incidents).map((i): Incident | null => {
			const p = i?.properties;
			const g = i?.geometry?.coordinates;
			const line = str(i?.geometry?.type) === "Point" ? some([pair(g)]) : some(list(g).map(pair));
			if (!line[0]) return null;
			return {
				at: line[0],
				kind: str(p?.iconCategory) ?? "unknown",
				text: [...new Set(some(list(p?.events).map((e) => str(e?.description))))].join(", "),
				delayS: num(p?.delayInSeconds),
				line,
				road: str(p?.roadNumbers?.[0]) ?? str(p?.from),
				until: instant(p?.endTime),
			};
		}),
	);
}

// ----- what is known of a point of the ground -----

/** How high a point is, and what is at and around it. */
export interface PointInfo {
	/** Meters above the sea, by the terrain model of each service. */
	heights: By<number>;
	/** Mapbox tells between which two contours the point is. */
	band: [number, number] | null;
	around: Nearby[];
	failed: By<Failure>;
	/** Those that have answered, while others are waited for. */
	heard: Service[];
	waiting: boolean;
}

/** The height in the middle of what the services say. Within 5 m of it, they agree. */
export function heightOf(info: PointInfo): Verdict<number> | null {
	const sorted = entries(info.heights).map(([, h]) => h).sort((a, b) => a - b);
	const band = info.band;
	const middle = sorted[Math.floor(sorted.length / 2)] ?? (band ? (band[0] + band[1]) / 2 : null);
	if (middle === null) return null;
	const near = entries(info.heights).filter(([, h]) => Math.abs(h - middle) <= 5).map(([s]) => s);
	const within = band !== null && middle >= band[0] - 3 && middle <= band[1] + 3;
	const differ: By<number> = Object.fromEntries(entries(info.heights).filter(([s]) => !near.includes(s)));
	if (band !== null && !within) differ.Mapbox = (band[0] + band[1]) / 2;
	return { value: middle, agree: SERVICES.filter((s) => near.includes(s) || (s === "Mapbox" && within)), differ };
}

const LIMIT_MS = 9_000;
/** The deepest zoom both models have: pixels of about 13 m here. */
const TERRAIN_ZOOM = 13;

/**
 * Asks the four services what is at and around a point: Mapbox answers from its map data (Tilequery); the vector tile
 * under the point tells for HERE, TomTom and Esri, and their terrain models give the height.
 */
export class PointLookup {
	/** Points looked at lately, to about 10 m. */
	private readonly cache = new Map<string, PointInfo>();

	constructor(private readonly language: string) {}

	async at(point: LatLon, tell: (info: PointInfo) => void): Promise<void> {
		const key = `${point.lat.toFixed(4)},${point.lon.toFixed(4)}`;
		const known = this.cache.get(key);
		if (known) return tell(known);
		const lists: By<Nearby[]> = {};
		let info: PointInfo = { heights: {}, band: null, around: [], failed: {}, heard: [], waiting: true };
		const ask = async <T>(service: Service, get: (signal: AbortSignal) => Promise<T>, put: (value: T) => void) => {
			const answer = await attempt(LIMIT_MS, get);
			if (answer.ok) put(answer.value);
			info = {
				...info,
				failed: answer.ok ? info.failed : { ...info.failed, [service]: answer.failure },
				heard: answer.ok ? SERVICES.filter((s) => s === service || info.heard.includes(s)) : info.heard,
				around: mergeNearby(SERVICES.flatMap((s) => (lists[s] ? [lists[s]] : []))),
			};
			tell(info);
		};
		await Promise.all([
			ask("Mapbox", (s) => this.tilequery(point, s), ([things, band]) => {
				lists.Mapbox = things;
				info = { ...info, band };
			}),
			...(["Here", "TomTom", "Esri"] as const).flatMap((service) => [
				ask(service, (s) => this.tile(service, point, s), (things) => {
					lists[service] = things;
				}),
				ask(service, (s) => height(service, point, s), (h) => {
					if (h !== null) info = { ...info, heights: { ...info.heights, [service]: h } };
				}),
			]),
		]);
		info = { ...info, waiting: false };
		if (info.around.length > 0 || entries(info.heights).length > 0) {
			if (this.cache.size > 40) this.cache.delete(this.cache.keys().next().value!);
			this.cache.set(key, info);
		}
		tell(info);
	}

	private async tilequery(p: LatLon, signal: AbortSignal): Promise<[Nearby[], [number, number] | null]> {
		return parseTilequery(await json("Mapbox", "mapbox", `v4/mapbox.mapbox-streets-v8,mapbox.mapbox-terrain-v2/tilequery/${lonLat(p)}.json`, { query: { radius: RADIUS_M, limit: 50, dedupe: true }, signal }), this.language);
	}

	private async tile(service: "Here" | "TomTom" | "Esri", p: LatLon, signal: AbortSignal): Promise<Nearby[]> {
		const id = tileOf(p, service === "Esri" ? 16 : 17);
		const data =
			service === "Here"
				? await bytes("HERE", "here", `omv/${tilePath(id)}`, { signal })
				: service === "TomTom"
					? await bytes("TomTom", "tomtom", `maps/orbis/display/vector/tile/${tilePath(id)}`, { headers: { "TomTom-Api-Version": "2" }, signal })
					: await bytes("Esri", "esri", `basemaps-api/arcgis/rest/services/World_Basemap_v2/VectorTileServer/tile/${id.z}/${id.y}/${id.x}.pbf`, { signal });
		try {
			return readTile(service, data, id, p, this.language);
		} catch {
			throw new ServiceError("BadAnswer", service, "not a tile");
		}
	}
}

async function height(service: "Here" | "TomTom" | "Esri", p: LatLon, signal: AbortSignal): Promise<number | null> {
	if (service === "Esri") return num(checked(await json("Esri", "esri", "at-point", { query: { lon: p.lon, lat: p.lat }, signal }))?.result?.point?.z);
	const id = tileOf(p, TERRAIN_ZOOM);
	const data =
		service === "Here"
			? // `png8` would round the colors, and with them the heights.
				await bytes("HERE", "here", `base/${tilePath(id)}/png`, { query: { style: "dem", size: 256 }, signal })
			: await bytes("TomTom", "tomtom", `maps/orbis/display/hillshade/tile/${tilePath(id)}`, { headers: { "TomTom-Api-Version": "2" }, signal });
	return pixel(data, p, id, service);
}

async function pixel(data: ArrayBuffer, p: LatLon, id: Tile, service: Service): Promise<number | null> {
	const image = await createImageBitmap(new Blob([data]), { premultiplyAlpha: "none", colorSpaceConversion: "none" }).catch(() => {
		throw new ServiceError("BadAnswer", service, "not an image");
	});
	const canvas = new OffscreenCanvas(1, 1);
	const draw = canvas.getContext("2d", { willReadFrequently: true })!;
	const [x, y] = world(p);
	const n = 2 ** id.z;
	// TomTom's images carry one pixel of their neighbours on each side.
	const edge = service === "TomTom" ? 1 : 0;
	const place = (fraction: number, size: number) => edge + Math.min(size - 2 * edge - 1, Math.max(0, Math.trunc(fraction * (size - 2 * edge))));
	draw.drawImage(image, -place(x * n - id.x, image.width), -place(y * n - id.y, image.height));
	const [r, g, b] = draw.getImageData(0, 0, 1, 1).data;
	return metersOf(((r ?? 0) << 16) | ((g ?? 0) << 8) | (b ?? 0));
}

/** The height written in the color of a terrain pixel; none where there is no data. */
export const metersOf = (color: number): number | null => (color === 0 ? null : color / 10 - 10_000);

/** Reads a Tilequery answer: what is around, and the contours the point is between. */
export function parseTilequery(answer: Json, language: string): [Nearby[], [number, number] | null] {
	let band: number | null = null;
	const things = some(
		list(answer?.features).map((f): Nearby | null => {
			const p = f?.properties;
			const distance = num(p?.tilequery?.distance);
			const layer = str(p?.tilequery?.layer);
			if (distance === null) return null;
			if (layer === "contour") {
				const e = int(p.ele);
				if (distance === 0 && e !== null) band = Math.max(band ?? e, e);
				return null;
			}
			const called = str(p[`name_${language}`]) ?? str(p.name);
			const name = called ? usable(called) : null;
			const kind = word(str(p.class) ?? str(p.type));
			const sort = word(str(p.category_en) ?? str(p.type) ?? str(p.class));
			// For a line or an area, its nearest point.
			const at = pair(f.geometry?.coordinates);
			const thing = (trait: Nearby["trait"], n: string | null, k: string | null, heightM: number | null = null): Nearby => ({ trait, name: n, kind: k, distance, by: ["Mapbox"], heightM, at });
			switch (layer) {
				case "road":
					return name ? thing("Road", name, word(str(p.class) === "path" && str(p.type) ? str(p.type) : str(p.class))) : null;
				case "poi_label":
					return name && !(sort && CLUTTER.has(sort)) ? thing("Place", name, sort) : null;
				case "transit_stop_label": {
					const mode = word(str(p.mode));
					return name ? thing("Stop", name, mode === "tram" || mode === "bus" ? `${mode} stop` : mode) : null;
				}
				case "airport_label":
					return name ? thing("Airport", name, null) : null;
				case "natural_label": case "water_label":
					return name ? thing("Nature", name, kind) : null;
				case "place_label": {
					const sub = kind?.replace(/^settlement /, "");
					return name ? thing("Locality", name, sub && sub !== "subdivision" ? sub : "quarter") : null;
				}
				case "building": {
					const type = word(str(p.type));
					const h = num(p.height);
					return thing("Building", null, type && !type.startsWith("building") ? type : null, h !== null && h > 0 ? h : null);
				}
				case "landuse": case "landuse_overlay":
					return kind ? thing("LandUse", null, kind) : null;
				case "water":
					return thing("Water", null, null);
				case "waterway":
					return thing("Waterway", name, kind);
				default:
					return null;
			}
		}),
	);
	return [mergeNearby([things]), band === null ? null : [band, band + 10]];
}

// ----- how far one gets -----

/** By road, areas; by public transport, stops, and what is within a walk of them. */
export interface Reach {
	from: LatLon;
	mode: TravelMode;
	/** Minutes of each band, the nearest first. */
	bands: number[];
	/** The outlines of each band, in the order of [bands]. */
	areas: LatLon[][][];
	stops: Reached[];
}

export const reachBounds = (r: Reach): Bounds | null => boundsOf(r.areas.length > 0 ? r.areas.flat(2) : [...r.stops.map((s) => s.at), r.from]);

/** Where one can go in a given time: Mapbox's isochrones by road, Transitous's timetables by public transport. */
export async function findReach(transit: Transitous, from: LatLon, mode: TravelMode, minutes: number, signal?: AbortSignal): Promise<Reach> {
	const bands = [Math.trunc(minutes / 3), Math.trunc((minutes * 2) / 3), minutes];
	if (mode === "Transit") return { from, mode, bands, areas: [], stops: tidyStops(await transit.reachable(from, minutes, signal)) };
	const profileName = mode === "Walk" ? "walking" : mode === "Cycle" ? "cycling" : "driving-traffic";
	const answer = await json("Mapbox", "mapbox", `isochrone/v1/mapbox/${profileName}/${lonLat(from)}`, { query: { contours_minutes: bands.join(","), polygons: true, denoise: 0.3 }, ...(signal ? { signal } : {}) });
	return { from, mode, bands, areas: reachAreas(answer, bands), stops: [] };
}

export const reachAreas = (answer: Json, bands: number[]): LatLon[][][] =>
	bands.map((band) =>
		list(answer?.features)
			.filter((f) => int(f?.properties?.contour) === band)
			.flatMap((f) => {
				const g = f.geometry;
				const rings = str(g?.type) === "MultiPolygon" ? list(g.coordinates).flatMap(list) : list(g?.coordinates);
				return rings.map((ring) => some(list(ring).map(pair))).filter((ring) => ring.length > 3);
			}),
	);

/** The stops of one place once, as soon as one can be there. */
export function tidyStops(all: Reached[]): Reached[] {
	const kept = new Map<string, Reached[]>();
	for (const r of [...all].sort((a, b) => a.minutes - b.minutes)) {
		const key = folded(r.name);
		const same = kept.get(key) ?? [];
		kept.set(key, same);
		const twin = same.find((s) => quick(s.at, r.at) < 300);
		if (twin) {
			twin.modes = [...new Set([...twin.modes, ...r.modes])];
			twin.importance = Math.max(twin.importance, r.importance);
		} else same.push({ ...r, name: calm(r.name) });
	}
	return [...kept.values()].flat().sort((a, b) => a.minutes - b.minutes);
}
