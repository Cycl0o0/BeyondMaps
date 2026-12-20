import { fromPlusCode } from "./grids.ts";

/** A WGS 84 position in decimal degrees. Make one from outside data with [at]. */
export interface LatLon {
	readonly lat: number;
	readonly lon: number;
}

/** A position, or null when the numbers are not one. */
export function at(lat: number | null | undefined, lon: number | null | undefined): LatLon | null {
	if (typeof lat !== "number" || typeof lon !== "number" || !Number.isFinite(lat) || !Number.isFinite(lon)) return null;
	return lat >= -90 && lat <= 90 && lon >= -180 && lon <= 180 ? { lat, lon } : null;
}

/** `44.837800, -0.579200`: the form [parseLatLon] reads, for copying. */
export const decimal = (p: LatLon): string => `${p.lat.toFixed(6)}, ${p.lon.toFixed(6)}`;

/** `44.837800,-0.579200`, as HERE, TomTom and Valhalla write positions. */
export const latLon = (p: LatLon): string => `${p.lat.toFixed(6)},${p.lon.toFixed(6)}`;

/** `-0.579200,44.837800`, as Mapbox and Esri write positions. */
export const lonLat = (p: LatLon): string => `${p.lon.toFixed(6)},${p.lat.toFixed(6)}`;

/** `44°50'16.1"N 0°34'45.1"W` */
export function dms(p: LatLon): string {
	const part = (value: number) => {
		// In tenths of arc-seconds, so that rounding never gives 60".
		const tenths = Math.round(value * 36_000);
		const seconds = ((tenths % 600) / 10).toFixed(1).padStart(4, "0");
		return `${Math.floor(tenths / 36_000)}°${String(Math.floor((tenths % 36_000) / 600)).padStart(2, "0")}'${seconds}"`;
	};
	return `${part(Math.abs(p.lat))}${p.lat >= 0 ? "N" : "S"} ${part(Math.abs(p.lon))}${p.lon >= 0 ? "E" : "W"}`;
}

function component(raw: string, positive: string, negative: string): number | null {
	const upper = raw.trim().replace(/°+$/, "").toUpperCase();
	const letter = upper.endsWith(positive) || upper.endsWith(negative);
	const sign = upper.endsWith(negative) ? -1 : 1;
	const number = letter ? upper.slice(0, -1).replace(/°+$/, "") : upper;
	if (!/^[0-9.+-]+$/.test(number)) return null;
	const value = Number(number);
	// "-44S" says two things at once.
	return !Number.isFinite(value) || (sign < 0 && value < 0) ? null : value * sign;
}

/** Reads `lat,lon`, `lat lon` or `lat, lon`, with optional hemisphere letters (`44.8378N 0.5792W`), and full Plus Codes. */
export function parseLatLon(text: string): LatLon | null {
	const code = fromPlusCode(text);
	if (code) return code;
	const parts = text
		.trim()
		.split(/[,; \t\n]/)
		.filter((part) => part !== "");
	return parts.length === 2 ? at(component(parts[0]!, "N", "S"), component(parts[1]!, "E", "W")) : null;
}

/** A rectangle on the map, in degrees. */
export interface Bounds {
	readonly south: number;
	readonly west: number;
	readonly north: number;
	readonly east: number;
}

export const centerOf = (b: Bounds): LatLon => ({ lat: (b.south + b.north) / 2, lon: (b.west + b.east) / 2 });

export const inside = (b: Bounds, p: LatLon): boolean => p.lat >= b.south && p.lat <= b.north && p.lon >= b.west && p.lon <= b.east;

/** `west,south,east,north` */
export const box = (b: Bounds): string => [b.west, b.south, b.east, b.north].map((v) => v.toFixed(6)).join(",");

export function boundsOf(points: Iterable<LatLon>): Bounds | null {
	let south = 90;
	let west = 180;
	let north = -90;
	let east = -180;
	let any = false;
	for (const p of points) {
		any = true;
		south = Math.min(south, p.lat);
		west = Math.min(west, p.lon);
		north = Math.max(north, p.lat);
		east = Math.max(east, p.lon);
	}
	return any ? { south, west, north, east } : null;
}
