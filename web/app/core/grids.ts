import { at, type LatLon } from "./latlon.ts";

const { PI, abs, acos, asin, atan, atanh, cos, cosh, exp, floor, log, sin, sinh, sqrt, tan } = Math;
const rad = (degrees: number) => (degrees * PI) / 180;
const deg = (radians: number) => (radians * 180) / PI;
const clamp = (v: number, low: number, high: number) => Math.min(high, Math.max(low, v));

/** A square of the map at a zoom level, as the services number them. */
export interface Tile {
	z: number;
	x: number;
	y: number;
}

export const tilePath = (t: Tile): string => `${t.z}/${t.x}/${t.y}`;

// ----- Web Mercator (EPSG:3857), the projection of map tiles -----

const MAX_LATITUDE = 85.05112877980659;
const RADIUS = 6_378_137;
export const TILE_PX = 256;

/** Where a point is on the square world: 0..1 to the east, 0..1 to the south. */
export function world(p: LatLon): [x: number, y: number] {
	const lat = rad(clamp(p.lat, -MAX_LATITUDE, MAX_LATITUDE));
	return [(p.lon + 180) / 360, 0.5 - log(tan(PI / 4 + lat / 2)) / (2 * PI)];
}

export const unworld = (x: number, y: number): LatLon => ({ lat: deg(atan(sinh(PI * (1 - 2 * y)))), lon: x * 360 - 180 });

/** Easting and northing, in meters. */
export function mercatorMeters(p: LatLon): [east: number, north: number] {
	const [x, y] = world(p);
	return [(x - 0.5) * 2 * PI * RADIUS, (0.5 - y) * 2 * PI * RADIUS];
}

/** Meters on the ground for one pixel of a 256-pixel tile. */
export const metersPerPixel = (lat: number, zoom: number): number => (2 * PI * RADIUS * cos(rad(lat))) / (TILE_PX * 2 ** zoom);

export function tileOf(p: LatLon, z: number): Tile {
	const [x, y] = world(p);
	const n = 2 ** z;
	return { z, x: clamp(floor(x * n), 0, n - 1), y: clamp(floor(y * n), 0, n - 1) };
}

// ----- the grids of paper maps and surveyors -----

/** A position on a grid in meters. */
export interface Grid {
	zone: string;
	east: number;
	north: number;
}

/** UTM on WGS 84, or null near the poles, which it leaves out. */
export function utm(p: LatLon): Grid | null {
	if (p.lat < -80 || p.lat > 84) return null;
	let zone = clamp(floor((p.lon + 180) / 6), 0, 59) + 1;
	// Norway and Svalbard widen some zones.
	if (p.lat >= 56 && p.lat < 64 && p.lon >= 3 && p.lon < 12) zone = 32;
	if (p.lat >= 72 && p.lon >= 0 && p.lon < 42) zone = p.lon < 9 ? 31 : p.lon < 21 ? 33 : p.lon < 33 ? 35 : 37;
	const f = 1 / 298.257223563;
	const n = f / (2 - f);
	const radius = (RADIUS / (1 + n)) * (1 + (n * n) / 4 + n ** 4 / 64);
	const series = [n / 2 - (2 * n * n) / 3 + (5 * n ** 3) / 16, (13 * n * n) / 48 - (3 * n ** 3) / 5, (61 * n ** 3) / 240];
	const k = (2 * sqrt(n)) / (1 + n);
	const s = sin(rad(p.lat));
	const t = sinh(atanh(s) - k * atanh(k * s));
	const dl = rad(p.lon - (zone * 6 - 183));
	const xi = atan(t / cos(dl));
	const eta = atanh(sin(dl) / sqrt(1 + t * t));
	let e = eta;
	let m = xi;
	series.forEach((a, i) => {
		const j = 2 * (i + 1);
		e += a * cos(j * xi) * sinh(j * eta);
		m += a * sin(j * xi) * cosh(j * eta);
	});
	const band = "CDEFGHJKLMNPQRSTUVWXX"[clamp(floor((p.lat + 80) / 8), 0, 20)];
	return { zone: `${zone}${band}`, east: 500_000 + 0.9996 * radius * e, north: (p.lat < 0 ? 10_000_000 : 0) + 0.9996 * radius * m };
}

/** Lambert-93 (EPSG:2154), the grid of French maps; null outside metropolitan France. */
export function lambert93(p: LatLon): Grid | null {
	if (p.lat < 41 || p.lat > 51.6 || p.lon < -5.8 || p.lon > 10.2) return null;
	const n = 0.725607765;
	const e = 0.081819191042816;
	const s = sin(rad(p.lat));
	const r = 11_754_255.426 * exp(-n * (atanh(s) - e * atanh(e * s)));
	const g = n * rad(p.lon - 3);
	return { zone: "L93", east: 700_000 + r * sin(g), north: 12_655_612.05 - r * cos(g) };
}

/** `380 412 E  4 965 733 N`, in groups of three figures. */
export function written(g: Grid): string {
	const grouped = (meters: number) => {
		const whole = Math.round(meters);
		return (whole < 0 ? "−" : "") + String(abs(whole)).replace(/\B(?=(\d{3})+$)/g, "\u202f");
	};
	return `${grouped(g.east)}\u00a0E  ${grouped(g.north)}\u00a0N`;
}

const CODE = "23456789CFGHJMPQRVWX";

/** The Plus Code of a point: a square of about 14 m. */
export function plusCode(p: LatLon): string {
	// In steps of 1/8000 of a degree, so that rounding never moves a digit.
	let lat = Math.min(180 * 8_000 - 1, floor((clamp(p.lat, -90, 90) + 90) * 8_000 + 1e-6));
	let lon = floor((p.lon + 180) * 8_000 + 1e-6) % (360 * 8_000);
	const digits: string[] = [];
	for (let i = 4; i >= 0; i--) {
		digits[2 * i] = CODE[lat % 20]!;
		digits[2 * i + 1] = CODE[lon % 20]!;
		lat = floor(lat / 20);
		lon = floor(lon / 20);
	}
	return `${digits.slice(0, 8).join("")}+${digits.slice(8).join("")}`;
}

/** The middle of the square a full Plus Code names; null for a short one, which needs a town. */
export function fromPlusCode(code: string): LatLon | null {
	const text = code.trim().toUpperCase();
	const digits = text.replaceAll("+", "");
	if (text.indexOf("+") !== 8 || digits.length < 10 || [...digits].some((c) => !CODE.includes(c))) return null;
	let lat = -90;
	let lon = -180;
	let size = 20;
	for (let i = 0; i < 10; i += 2) {
		lat += CODE.indexOf(digits[i]!) * size;
		lon += CODE.indexOf(digits[i + 1]!) * size;
		size /= 20;
	}
	// The last step left `size` at one twentieth of the square.
	return at(lat + size * 10, lon + size * 10);
}

// ----- when the sun rises and sets -----

export interface SunDay {
	rise: number | null;
	set: number | null;
	/** It stays up all day: neither time exists. */
	alwaysUp: boolean;
}

/** [date]: any moment of the day asked for. Times in epoch milliseconds. */
export function sun(date: Date, p: LatLon): SunDay {
	const midnight = Date.UTC(date.getFullYear(), date.getMonth(), date.getDate());
	// NOAA's solar equations, good to about a minute outside the polar circles.
	const noon = (midnight / 1000 + 43_200) / 86_400 - p.lon / 360;
	const century = (noon + 2_440_587.5 - 2_451_545) / 36_525;
	const mean = rad((280.46646 + century * (36_000.76983 + century * 0.0003032)) % 360);
	const anomaly = rad(357.52911 + century * (35_999.05029 - 0.0001537 * century));
	const eccentricity = 0.016708634 - century * (0.000042037 + 0.0000001267 * century);
	const center = sin(anomaly) * (1.914602 - century * (0.004817 + 0.000014 * century)) + sin(2 * anomaly) * (0.019993 - 0.000101 * century) + sin(3 * anomaly) * 0.000289;
	const node = rad(125.04 - 1934.136 * century);
	const apparent = rad(deg(mean) + center - 0.00569 - 0.00478 * sin(node));
	const tilt = rad(23.439291 - 0.0130042 * century + 0.00256 * cos(node));
	const declination = asin(sin(tilt) * sin(apparent));
	const y = tan(tilt / 2) ** 2;
	const equation =
		4 *
		deg(
			y * sin(2 * mean) -
				2 * eccentricity * sin(anomaly) +
				4 * eccentricity * y * sin(anomaly) * cos(2 * mean) -
				0.5 * y * y * sin(4 * mean) -
				1.25 * eccentricity * eccentricity * sin(2 * anomaly),
		);
	const cosine = cos(rad(90.833)) / (cos(rad(p.lat)) * cos(declination)) - tan(rad(p.lat)) * tan(declination);
	if (cosine < -1) return { rise: null, set: null, alwaysUp: true };
	if (cosine > 1) return { rise: null, set: null, alwaysUp: false };
	const half = 4 * deg(acos(cosine));
	const midday = midnight + (720 - 4 * p.lon - equation) * 60_000;
	return { rise: Math.round(midday - half * 60_000), set: Math.round(midday + half * 60_000), alwaysUp: false };
}
