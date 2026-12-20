import type { LatLon } from "./latlon.ts";

/**
 * How far a compass points from the true north. The World Magnetic Model of 2020, and the sum of it, are those of
 * Android (GeomagneticField.java, Apache 2.0): the phone and the web say the same.
 */

/** The coefficients of the model, by degree and order, in nanoteslas, and what each changes in a year. */
const G = [[0], [-29404.5, -1450.7], [-2500, 2982, 1676.8], [1363.9, -2381, 1236.2, 525.7], [903.1, 809.4, 86.2, -309.4, 47.9], [-234.4, 363.1, 187.8, -140.7, -151.2, 13.7], [65.9, 65.6, 73, -121.5, -36.2, 13.5, -64.7], [80.6, -76.8, -8.3, 56.5, 15.8, 6.4, -7.2, 9.8], [23.6, 9.8, -17.5, -0.4, -21.1, 15.3, 13.7, -16.5, -0.3], [5, 8.2, 2.9, -1.4, -1.1, -13.3, 1.1, 8.9, -9.3, -11.9], [-1.9, -6.2, -0.1, 1.7, -0.9, 0.6, -0.9, 1.9, 1.4, -2.4, -3.9], [3, -1.4, -2.5, 2.4, -0.9, 0.3, -0.7, -0.1, 1.4, -0.6, 0.2, 3.1], [-2, -0.1, 0.5, 1.3, -1.2, 0.7, 0.3, 0.5, -0.2, -0.5, 0.1, -1.1, -0.3]];
const H = [[0], [0, 4652.9], [0, -2991.6, -734.8], [0, -82.2, 241.8, -542.9], [0, 282, -158.4, 199.8, -350.1], [0, 47.7, 208.4, -121.3, 32.2, 99.1], [0, -19.1, 25, 52.7, -64.4, 9, 68.1], [0, -51.4, -16.8, 2.3, 23.5, -2.2, -27.2, -1.9], [0, 8.4, -15.3, 12.8, -11.8, 14.9, 3.6, -6.9, 2.8], [0, -23.3, 11.1, 9.8, -5.1, -6.2, 7.8, 0.4, -1.5, 9.7], [0, 3.4, -0.2, 3.5, 4.8, -8.6, -0.1, -4.2, -3.4, -0.1, -8.8], [0, 0, 2.6, -0.5, -0.4, 0.6, -0.2, -1.7, -1.6, -3, -2, -2.6], [0, -1.2, 0.5, 1.3, -1.8, 0.1, 0.7, -0.1, 0.6, 0.2, -0.9, 0, 0.5]];
const YEARLY_G = [[0], [6.7, 7.7], [-11.5, -7.1, -2.2], [2.8, -6.2, 3.4, -12.2], [-1.1, -1.6, -6, 5.4, -5.5], [-0.3, 0.6, -0.7, 0.1, 1.2, 1], [-0.6, -0.4, 0.5, 1.4, -1.4, 0, 0.8], [-0.1, -0.3, -0.1, 0.7, 0.2, -0.5, -0.8, 1], [-0.1, 0.1, -0.1, 0.5, -0.1, 0.4, 0.5, 0, 0.4], [-0.1, -0.2, 0, 0.4, -0.3, 0, 0.3, 0, 0, -0.4], [0, 0, 0, 0.2, -0.1, -0.2, 0, -0.1, -0.2, -0.1, 0], [0, -0.1, 0, 0, 0, -0.1, 0, 0, -0.1, -0.1, -0.1, -0.1], [0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, -0.1]];
const YEARLY_H = [[0], [0, -25.1], [0, -30.2, -23.9], [0, 5.7, -1, 1.1], [0, 0.2, 6.9, 3.7, -5.6], [0, 0.1, 2.5, -0.9, 3, 0.5], [0, 0.1, -1.8, -1.4, 0.9, 0.1, 1], [0, 0.5, 0.6, -0.7, -0.2, -1.2, 0.2, 0.3], [0, -0.3, 0.7, -0.2, 0.5, -0.3, -0.5, 0.4, 0.1], [0, -0.3, 0.2, -0.4, 0.4, 0.1, 0, -0.2, 0.5, 0.2], [0, 0, 0.1, -0.3, 0.1, -0.2, 0.1, 0, -0.1, 0.2, 0], [0, 0, 0.1, 0, 0.2, 0, 0, 0.1, 0, -0.1, 0, 0], [0, 0, 0, -0.1, 0.1, 0, 0, 0, 0.1, 0, 0, 0, -0.1]];

const BASE = Date.UTC(2020, 0, 1);
const YEAR_MS = 365 * 24 * 3_600_000;
/** In kilometers: the ellipsoid, and the sphere the model is written on. */
const MAJOR = 6378.137;
const MINOR = 6356.7523142;
const REFERENCE = 6371.2;
const DEGREES = G.length;

/** The ratio between the Gauss-normalized associated Legendre functions and the Schmidt quasi-normalized ones. */
const SCHMIDT = (() => {
	const out: number[][] = [[1]];
	for (let n = 1; n < DEGREES; n++) {
		const row = [(out[n - 1]![0]! * (2 * n - 1)) / n];
		for (let m = 1; m <= n; m++) row.push(row[m - 1]! * Math.sqrt(((n - m + 1) * (m === 1 ? 2 : 1)) / (n + m)));
		out.push(row);
	}
	return out;
})();

/** Degrees east of the true north, at the level of the sea. */
export function declination(at: LatLon, now: number): number {
	const latitude = (Math.min(90 - 1e-5, Math.max(-90 + 1e-5, at.lat)) * Math.PI) / 180;
	const longitude = (at.lon * Math.PI) / 180;
	const [c, s] = [Math.cos(latitude), Math.sin(latitude)];
	const [a2, b2] = [MAJOR ** 2, MINOR ** 2];
	const geocentric = Math.atan(((s / c) * b2) / a2);
	const radius = Math.sqrt((a2 * a2 * c * c + b2 * b2 * s * s) / (a2 * c * c + b2 * s * s));

	// The Legendre functions of the colatitude, and their derivatives.
	const theta = Math.PI / 2 - geocentric;
	const [cos, sin] = [Math.cos(theta), Math.sin(theta)];
	const p: number[][] = [[1]];
	const d: number[][] = [[0]];
	for (let n = 1; n < DEGREES; n++) {
		p.push([]);
		d.push([]);
		for (let m = 0; m <= n; m++) {
			const [before, slope] = [p[n - 1]!, d[n - 1]!];
			if (n === m) {
				p[n]![m] = sin * before[m - 1]!;
				d[n]![m] = cos * before[m - 1]! + sin * slope[m - 1]!;
			} else {
				const k = n === 1 || m === n - 1 ? 0 : ((n - 1) ** 2 - m * m) / ((2 * n - 1) * (2 * n - 3));
				p[n]![m] = cos * before[m]! - (k === 0 ? 0 : k * p[n - 2]![m]!);
				d[n]![m] = -sin * before[m]! + cos * slope[m]! - (k === 0 ? 0 : k * d[n - 2]![m]!);
			}
		}
	}

	const years = (now - BASE) / YEAR_MS;
	let north = 0;
	let east = 0;
	let down = 0;
	for (let n = 1; n < DEGREES; n++) {
		const power = (REFERENCE / radius) ** (n + 2);
		for (let m = 0; m <= n; m++) {
			const g = G[n]![m]! + years * YEARLY_G[n]![m]!;
			const h = H[n]![m]! + years * YEARLY_H[n]![m]!;
			const [cosM, sinM] = [Math.cos(m * longitude), Math.sin(m * longitude)];
			const scale = power * SCHMIDT[n]![m]!;
			north += scale * (g * cosM + h * sinM) * d[n]![m]!;
			east += (scale * m * (g * sinM - h * cosM) * p[n]![m]!) / Math.cos(geocentric);
			down -= scale * (n + 1) * (g * cosM + h * sinM) * p[n]![m]!;
		}
	}
	// From the center of the Earth back to its surface.
	const tilt = latitude - geocentric;
	return (Math.atan2(east, north * Math.cos(tilt) + down * Math.sin(tilt)) * 180) / Math.PI;
}
