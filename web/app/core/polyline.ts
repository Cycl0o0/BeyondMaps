import { at, type LatLon } from "./latlon.ts";

/** The two line encodings the routing services use. */
const FLEXIBLE = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_";

/** Google's algorithm, used by Mapbox (6 decimals), Valhalla (6) and MOTIS. Reads as far as the text makes sense. */
export function decode(text: string, precision: number): LatLon[] {
	const factor = 10 ** precision;
	const out: LatLon[] = [];
	let i = 0;
	let lat = 0;
	let lon = 0;
	const next = (): number | null => {
		let result = 0;
		let scale = 1;
		for (;;) {
			if (i >= text.length || scale > 2 ** 45) return null;
			const b = text.charCodeAt(i++) - 63;
			if (b < 0 || b > 63) return null;
			result += (b & 0x1f) * scale;
			scale *= 32;
			if (b < 0x20) return result % 2 === 1 ? -(result + 1) / 2 : result / 2;
		}
	};
	while (i < text.length) {
		const dLat = next();
		if (dLat === null) break;
		const dLon = next();
		if (dLon === null) break;
		lat += dLat;
		lon += dLon;
		const p = at(lat / factor, lon / factor);
		if (p) out.push(p);
	}
	return out;
}

/** HERE's flexible polyline. A third dimension (altitude…) is read and dropped. Throws on what is not one. */
export function decodeFlexible(text: string): LatLon[] {
	let i = 0;
	const next = (): number => {
		let value = 0;
		let scale = 1;
		for (;;) {
			if (i >= text.length) throw new Error("line ends inside a number");
			const bits = FLEXIBLE.indexOf(text[i++]!);
			if (bits < 0) throw new Error("not a flexible polyline");
			value += (bits & 0x1f) * scale;
			if ((bits & 0x20) === 0) return value;
			scale *= 32;
			if (scale > 2 ** 45) throw new Error("number too large");
		}
	};
	const signed = () => {
		const v = next();
		return v % 2 === 1 ? -(v + 1) / 2 : v / 2;
	};
	if (text === "" || next() !== 1) throw new Error("unsupported polyline version");
	const header = next();
	const factor = 10 ** (header & 15);
	const third = ((header >> 4) & 7) !== 0;
	const out: LatLon[] = [];
	let lat = 0;
	let lon = 0;
	while (i < text.length) {
		lat += signed();
		lon += signed();
		if (third) signed();
		const p = at(lat / factor, lon / factor);
		if (!p) throw new Error("coordinates outside the world");
		out.push(p);
	}
	return out;
}
