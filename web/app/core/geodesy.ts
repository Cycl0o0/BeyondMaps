import type { Bounds, LatLon } from "./latlon.ts";

/** Distances and bearings on the WGS 84 ellipsoid. */
const A = 6_378_137;
const F = 1 / 298.257223563;
const B = A * (1 - F);
const { PI, abs, asin, atan, atan2, cos, hypot, sin, sqrt, tan } = Math;

/** Meters per degree of latitude (mean Earth radius). */
export const METERS_PER_DEGREE = 111_195.08;

const rad = (degrees: number) => (degrees * PI) / 180;

/** Meters between two positions (Vincenty's inverse formula; a sphere where it does not converge). */
export function distance(a: LatLon, b: LatLon): number {
	if (a.lat === b.lat && a.lon === b.lon) return 0;
	const l = rad(b.lon - a.lon);
	const u1 = atan((1 - F) * tan(rad(a.lat)));
	const u2 = atan((1 - F) * tan(rad(b.lat)));
	const [su1, cu1, su2, cu2] = [sin(u1), cos(u1), sin(u2), cos(u2)];
	let lambda = l;
	for (let i = 0; i < 60; i++) {
		const [sl, cl] = [sin(lambda), cos(lambda)];
		const ss = hypot(cu2 * sl, cu1 * su2 - su1 * cu2 * cl);
		if (ss === 0) return 0;
		const cs = su1 * su2 + cu1 * cu2 * cl;
		const sigma = atan2(ss, cs);
		const sa = (cu1 * cu2 * sl) / ss;
		const c2a = 1 - sa * sa;
		const c2sm = c2a === 0 ? 0 : cs - (2 * su1 * su2) / c2a;
		const c = (F / 16) * c2a * (4 + F * (4 - 3 * c2a));
		const previous = lambda;
		lambda = l + (1 - c) * F * sa * (sigma + c * ss * (c2sm + c * cs * (-1 + 2 * c2sm * c2sm)));
		if (abs(lambda - previous) < 1e-12) {
			const uu = (c2a * (A * A - B * B)) / (B * B);
			const aa = 1 + (uu / 16384) * (4096 + uu * (-768 + uu * (320 - 175 * uu)));
			const bb = (uu / 1024) * (256 + uu * (-128 + uu * (74 - 47 * uu)));
			const ds = bb * ss * (c2sm + (bb / 4) * (cs * (-1 + 2 * c2sm * c2sm) - (bb / 6) * c2sm * (-3 + 4 * ss * ss) * (-3 + 4 * c2sm * c2sm)));
			return B * aa * (sigma - ds);
		}
	}
	const h = sin(rad(b.lat - a.lat) / 2) ** 2 + cos(rad(a.lat)) * cos(rad(b.lat)) * sin(l / 2) ** 2;
	return 2 * 6_371_008.8 * asin(sqrt(h));
}

/** Initial bearing from [a] to [b], in degrees clockwise from north, in 0..<360. */
export function bearing(a: LatLon, b: LatLon): number {
	const [p1, p2, dl] = [rad(a.lat), rad(b.lat), rad(b.lon - a.lon)];
	const y = sin(dl) * cos(p2);
	const x = cos(p1) * sin(p2) - sin(p1) * cos(p2) * cos(dl);
	return ((atan2(y, x) * 180) / PI + 360) % 360;
}

/** The position reached from [from] after [meters] on [towards]. */
export function destination(from: LatLon, towards: number, meters: number): LatLon {
	const d = meters / 6_371_008.8;
	const [p, l, t] = [rad(from.lat), rad(from.lon), rad(towards)];
	const p2 = asin(sin(p) * cos(d) + cos(p) * sin(d) * cos(t));
	const l2 = l + atan2(sin(t) * sin(d) * cos(p), cos(d) - sin(p) * sin(p2));
	return { lat: (p2 * 180) / PI, lon: (((l2 * 180) / PI + 540) % 360) - 180 };
}

/** The box holding the circle of [radiusM] around [center]. */
export function boundsAround(center: LatLon, radiusM: number): Bounds {
	const dLat = radiusM / METERS_PER_DEGREE;
	const dLon = radiusM / (METERS_PER_DEGREE * Math.max(0.01, cos(rad(center.lat))));
	return { south: Math.max(-90, center.lat - dLat), west: Math.max(-180, center.lon - dLon), north: Math.min(90, center.lat + dLat), east: Math.min(180, center.lon + dLon) };
}

/** Meters between two near positions, on a plane: for lines of thousands of points. */
export function quick(a: LatLon, b: LatLon): number {
	return hypot((b.lon - a.lon) * cos(rad((a.lat + b.lat) / 2)), b.lat - a.lat) * METERS_PER_DEGREE;
}

/** Length of a line. */
export function length(points: readonly LatLon[]): number {
	let sum = 0;
	for (let i = 1; i < points.length; i++) sum += quick(points[i - 1]!, points[i]!);
	return sum;
}

/** The nearest point of segment [a]–[b] to [p]: how far along it (0..1), and how far from it in meters. */
export function project(p: LatLon, a: LatLon, b: LatLon): [along: number, off: number] {
	const k = cos(rad(a.lat));
	const bx = (b.lon - a.lon) * k * METERS_PER_DEGREE;
	const by = (b.lat - a.lat) * METERS_PER_DEGREE;
	const px = (p.lon - a.lon) * k * METERS_PER_DEGREE;
	const py = (p.lat - a.lat) * METERS_PER_DEGREE;
	const len2 = bx * bx + by * by;
	const t = len2 < 1e-12 ? 0 : Math.min(1, Math.max(0, (px * bx + py * by) / len2));
	return [t, hypot(px - t * bx, py - t * by)];
}

export const between = (a: LatLon, b: LatLon, t: number): LatLon => ({ lat: a.lat + (b.lat - a.lat) * t, lon: a.lon + (b.lon - a.lon) * t });
