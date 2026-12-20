/**
 * A place or a way sent to someone (CONTRACT.md, "Places and ways"): what a link to `/place/<id>` or `/route/<id>` carries
 * after its `#`, which no server ever sees. JSON, compressed with raw deflate, in base64url; the phone writes the same
 * (core/SpotLink.kt). Anyone can make such a link: what is read is checked, field by field, and only ever shown as text.
 */

export type Ways = "drive" | "transit" | "walk" | "cycle";
const WAYS: readonly Ways[] = ["drive", "transit", "walk", "cycle"];

/** A point: latitude, longitude. */
export type At = [lat: number, lon: number];

export interface SpotEnd {
	/** Its name: a place, an address, "My position". */
	n: string;
	p: At;
}

/** A ride of public transport within a way, or a walk between two. */
export interface SpotLeg {
	/** MOTIS's mode: WALK, BUS, TRAM… */
	m: string;
	/** The line's short name. */
	l?: string;
	/** Its colors, `#rrggbb`. */
	c?: string;
	tc?: string;
	/** Where it goes. */
	h?: string;
	/** Where it is taken and left. */
	f: string;
	t: string;
	/** When, in epoch milliseconds. */
	dep: number;
	arr: number;
}

export interface PlaceSpot {
	v: 1;
	k: "place";
	n: string;
	/** What it is: `Café`. */
	c?: string;
	/** Its address, on one line. */
	a?: string;
	p: At;
	/** Its phone and its website. */
	t?: string;
	w?: string;
	/** Who sends it. */
	b?: string;
}

export interface RouteSpot {
	v: 1;
	k: "route";
	m: Ways;
	f: SpotEnd;
	to: SpotEnd;
	/** Seconds, and meters. */
	d: number;
	l: number;
	/** The way itself, as an encoded polyline of precision 5. */
	g: string;
	/** Its main roads. */
	s?: string;
	/** When one leaves and arrives, when the way is for a time. */
	dep?: number;
	arr?: number;
	legs?: SpotLeg[];
	/** By bike, the quiet way. */
	q?: true;
	b?: string;
}

export type Spot = PlaceSpot | RouteSpot;

// ----- the text of the link -----

const toBase64Url = (bytes: Uint8Array): string => {
	let text = "";
	for (const b of bytes) text += String.fromCharCode(b);
	return btoa(text).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
};

function fromBase64Url(text: string): Uint8Array | null {
	if (!/^[A-Za-z0-9_-]*$/.test(text)) return null;
	try {
		const plain = atob(text.replace(/-/g, "+").replace(/_/g, "/") + "=".repeat((4 - (text.length % 4)) % 4));
		return Uint8Array.from(plain, (c) => c.charCodeAt(0));
	} catch {
		return null;
	}
}

/** More than this once opened, and it is no link of ours. */
const MAX_JSON = 64 * 1024;
/** And as long a link: what a message carries without trouble. */
const MAX_LINK = 16 * 1024;

async function squeeze(text: string): Promise<Uint8Array> {
	const stream = new Blob([new TextEncoder().encode(text)]).stream().pipeThrough(new CompressionStream("deflate-raw"));
	return new Uint8Array(await new Response(stream).arrayBuffer());
}

async function unsqueeze(bytes: Uint8Array): Promise<string | null> {
	try {
		const reader = new Blob([bytes as BlobPart]).stream().pipeThrough(new DecompressionStream("deflate-raw")).getReader();
		const parts: Uint8Array[] = [];
		let size = 0;
		for (;;) {
			const { done, value } = await reader.read();
			if (done) break;
			size += value.byteLength;
			if (size > MAX_JSON) {
				await reader.cancel();
				return null;
			}
			parts.push(value);
		}
		const all = new Uint8Array(size);
		let at = 0;
		for (const part of parts) {
			all.set(part, at);
			at += part.byteLength;
		}
		return new TextDecoder("utf-8", { fatal: true }).decode(all);
	} catch {
		return null;
	}
}

/** The text after the `#`. */
export async function encodeSpot(spot: Spot): Promise<string> {
	return toBase64Url(await squeeze(JSON.stringify(spot)));
}

/** What the text after the `#` holds; null when it is no place or way of ours, or is broken. */
export async function decodeSpot(text: string): Promise<Spot | null> {
	if (text.length === 0 || text.length > MAX_LINK) return null;
	const bytes = fromBase64Url(text);
	const json = bytes && (await unsqueeze(bytes));
	if (!json) return null;
	try {
		return checked(JSON.parse(json));
	} catch {
		return null;
	}
}

// ----- what is read is checked -----

type Raw = Record<string, unknown>;
const isObject = (v: unknown): v is Raw => typeof v === "object" && v !== null && !Array.isArray(v);

function text(v: unknown, max: number): string | undefined {
	if (typeof v !== "string") return undefined;
	// No characters that would move or hide what is around them.
	const t = v.replace(/[\u0000-\u001f\u007f-\u009f\u200e\u200f\u202a-\u202e\u2066-\u2069]/g, "").trim();
	return t === "" ? undefined : t.slice(0, max);
}

const at = (v: unknown): At | null =>
	Array.isArray(v) && v.length === 2 && v.every((n) => typeof n === "number" && Number.isFinite(n)) && Math.abs(v[0] as number) <= 90 && Math.abs(v[1] as number) <= 180 ? [v[0] as number, v[1] as number] : null;

const count = (v: unknown, max: number): number | null => (typeof v === "number" && Number.isFinite(v) && v >= 0 && v <= max ? v : null);
/** A moment of the last ten years or the next one. */
const moment = (v: unknown): number | undefined => (typeof v === "number" && Number.isFinite(v) && v > 1.5e12 && v < 4.2e12 ? v : undefined);
const color = (v: unknown): string | undefined => (typeof v === "string" && /^#[0-9a-fA-F]{6}$/.test(v) ? v : undefined);
/** A website, only on the web: no other kind of link is followed. */
const website = (v: unknown): string | undefined => {
	const t = text(v, 300);
	if (!t) return undefined;
	try {
		const url = new URL(/^https?:\/\//i.test(t) ? t : `https://${t}`);
		return url.protocol === "https:" || url.protocol === "http:" ? url.href : undefined;
	} catch {
		return undefined;
	}
};
const phone = (v: unknown): string | undefined => {
	const t = text(v, 40);
	return t && /^[+0-9 ().-]{3,40}$/.test(t) && /\d/.test(t) ? t : undefined;
};
const defined = <T extends object>(o: T): T => Object.fromEntries(Object.entries(o).filter(([, v]) => v !== undefined)) as T;

function end(v: unknown): SpotEnd | null {
	if (!isObject(v)) return null;
	const p = at(v.p);
	const n = text(v.n, 120);
	return p && n ? { n, p } : null;
}

function leg(v: unknown): SpotLeg | null {
	if (!isObject(v)) return null;
	const m = typeof v.m === "string" && /^[A-Z_]{2,24}$/.test(v.m) ? v.m : null;
	const f = text(v.f, 80);
	const t = text(v.t, 80);
	const dep = moment(v.dep);
	const arr = moment(v.arr);
	if (!m || !f || !t || dep === undefined || arr === undefined) return null;
	return defined({ m, l: text(v.l, 16), c: color(v.c), tc: color(v.tc), h: text(v.h, 80), f, t, dep, arr });
}

export function checked(v: unknown): Spot | null {
	if (!isObject(v) || v.v !== 1) return null;
	const b = text(v.b, 40);
	if (v.k === "place") {
		const p = at(v.p);
		const n = text(v.n, 120);
		if (!p || !n) return null;
		return defined({ v: 1, k: "place", n, c: text(v.c, 60), a: text(v.a, 200), p, t: phone(v.t), w: website(v.w), b }) as PlaceSpot;
	}
	if (v.k === "route") {
		const m = WAYS.find((w) => w === v.m);
		const f = end(v.f);
		const to = end(v.to);
		const d = count(v.d, 2_000_000);
		const l = count(v.l, 20_000_000);
		const g = typeof v.g === "string" && v.g.length <= MAX_LINK && /^[?-~]*$/.test(v.g) ? v.g : null;
		if (!m || !f || !to || d === null || l === null || g === null) return null;
		const legs = Array.isArray(v.legs) ? v.legs.slice(0, 30).map(leg).filter((x): x is SpotLeg => x !== null) : [];
		return defined({ v: 1, k: "route", m, f, to, d, l, g, s: text(v.s, 120), dep: moment(v.dep), arr: moment(v.arr), legs: legs.length > 0 ? legs : undefined, q: v.q === true ? (true as const) : undefined, b }) as RouteSpot;
	}
	return null;
}

// ----- the way, as an encoded polyline -----

/** Google's encoded polyline, precision 5: some 6 characters a point. */
export function encodeLine(points: readonly At[]): string {
	let out = "";
	let lat = 0;
	let lon = 0;
	const write = (delta: number) => {
		let v = delta < 0 ? ~(delta << 1) : delta << 1;
		while (v >= 0x20) {
			out += String.fromCharCode((0x20 | (v & 0x1f)) + 63);
			v >>= 5;
		}
		out += String.fromCharCode(v + 63);
	};
	for (const [a, o] of points) {
		const la = Math.round(a * 1e5);
		const lo = Math.round(o * 1e5);
		write(la - lat);
		write(lo - lon);
		lat = la;
		lon = lo;
	}
	return out;
}

export function decodeLine(text: string): At[] {
	const out: At[] = [];
	let i = 0;
	let lat = 0;
	let lon = 0;
	const read = (): number | null => {
		let shift = 0;
		let result = 0;
		for (;;) {
			if (i >= text.length) return null;
			const b = text.charCodeAt(i++) - 63;
			result |= (b & 0x1f) << shift;
			shift += 5;
			if (b < 0x20) break;
			if (shift > 30) return null;
		}
		return result & 1 ? ~(result >> 1) : result >> 1;
	};
	while (i < text.length) {
		const dla = read();
		const dlo = read();
		if (dla === null || dlo === null) break;
		lat += dla;
		lon += dlo;
		out.push([lat / 1e5, lon / 1e5]);
	}
	return out;
}

/**
 * The way with fewer points, as it is drawn (Ramer-Douglas-Peucker): within a few meters of it, and no more points than
 * a link may carry. [line]: latitude, longitude pairs.
 */
export function simplify(line: readonly At[], most = 400): At[] {
	if (line.length <= 2) return [...line];
	for (let tolerance = 3; ; tolerance *= 2) {
		const kept = rdp(line, tolerance);
		if (kept.length <= most || tolerance > 5_000) return kept;
	}
}

function rdp(line: readonly At[], toleranceM: number): At[] {
	const lat0 = (line[0]![0] * Math.PI) / 180;
	const x = (p: At) => p[1] * 111_320 * Math.cos(lat0);
	const y = (p: At) => p[0] * 110_540;
	const keep = new Uint8Array(line.length);
	keep[0] = 1;
	keep[line.length - 1] = 1;
	const stack: [number, number][] = [[0, line.length - 1]];
	while (stack.length > 0) {
		const [a, b] = stack.pop()!;
		let far = -1;
		let farthest = toleranceM;
		const ax = x(line[a]!);
		const ay = y(line[a]!);
		const dx = x(line[b]!) - ax;
		const dy = y(line[b]!) - ay;
		const length = Math.hypot(dx, dy);
		for (let i = a + 1; i < b; i++) {
			const px = x(line[i]!) - ax;
			const py = y(line[i]!) - ay;
			const d = length === 0 ? Math.hypot(px, py) : Math.abs(px * dy - py * dx) / length;
			if (d > farthest) [far, farthest] = [i, d];
		}
		if (far >= 0) {
			keep[far] = 1;
			stack.push([a, far], [far, b]);
		}
	}
	return line.filter((_, i) => keep[i] === 1);
}
