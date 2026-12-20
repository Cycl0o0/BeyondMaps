import { quick } from "./geodesy.ts";
import { neverCloses, type OpeningHours, signature, weekday } from "./hours.ts";
import type { LatLon } from "./latlon.ts";
import { type By, entries, type Found, isAddress, type Kind, type Place, SERVICES, type Service } from "./place.ts";
import { folded } from "./text.ts";

/** What the services say about one thing. */
export interface Verdict<T> {
	/** The answer kept: the one most services give. */
	value: T;
	agree: Service[];
	/** Other answers, by who gives them. */
	differ: By<T>;
}

/**
 * The answer most services share. Two answers are the same when [key] gives the same for both; between equal camps,
 * the one holding the first service in the order of SERVICES wins.
 */
export function vote<T>(answers: By<T>, key: (answer: T) => unknown): Verdict<T> | null {
	const all = entries(answers);
	if (all.length === 0) return null;
	const camps = new Map<unknown, [Service, T][]>();
	for (const answer of all) {
		const k = key(answer[1]);
		camps.set(k, [...(camps.get(k) ?? []), answer]);
	}
	let winner: [Service, T][] = [];
	for (const camp of camps.values()) if (camp.length > winner.length) winner = camp;
	const agree = winner.map(([s]) => s);
	return { value: winner[0]![1], agree, differ: Object.fromEntries(all.filter(([s]) => !agree.includes(s))) as By<T> };
}

/** Words that say little about which place it is. */
const COMMON = new Set(["le", "la", "les", "l", "de", "du", "des", "d", "the", "a", "au", "aux", "et", "and", "of", "en", "sur", "chez"]);

/** Numbers one name writes out and another in figures: « Les deux frères », « Les 2 Frères ». */
const NUMBERS: Readonly<Record<string, string>> = {
	deux: "2", trois: "3", quatre: "4", cinq: "5", six: "6", sept: "7", huit: "8", neuf: "9", dix: "10",
	two: "2", three: "3", four: "4", five: "5", seven: "7", eight: "8", nine: "9", ten: "10",
};

const words = (name: string): string[] => [...new Set(folded(name).split(" ").filter((w) => w !== "" && !COMMON.has(w)).map((w) => NUMBERS[w] ?? w))];

/** Two and three words in a row, written together. */
function joined(all: readonly string[]): string[] {
	const out: string[] = [];
	for (let n = 2; n <= 3; n++) for (let i = 0; i + n <= all.length; i++) out.push(all.slice(i, i + n).join(""));
	return out;
}

const alike = (a: string, b: string): boolean => a === b || (a.length > 4 && b.length > 4 && close(a, b));

/** One letter apart (a plural, a typing slip). */
function close(a: string, b: string): boolean {
	if (Math.abs(a.length - b.length) > 1) return false;
	const [short, long] = a.length <= b.length ? [a, b] : [b, a];
	let i = 0;
	while (i < short.length && short[i] === long[i]) i++;
	return short.length === long.length ? short.slice(i + 1) === long.slice(i + 1) : short.slice(i) === long.slice(i + 1);
}

/**
 * How much two names share, 0 to 1; 1 when every word of the shorter is in the other. A word may be two or three of the
 * other's written together: « Tacos comète » and « Tac'Oz Comète Vieux-Port », « Lunepizza » and « Lune Pizza ».
 */
export function similarity(a: string, b: string): number {
	const x = words(a);
	const y = words(b);
	if (x.length === 0 || y.length === 0) return folded(a) === folded(b) ? 1 : 0;
	const [few, many] = x.length <= y.length ? [x, y] : [y, x];
	const runs = [...many, ...joined(many)];
	let shared = 0;
	let i = 0;
	while (i < few.length) {
		if (runs.some((r) => alike(few[i]!, r))) {
			shared++;
			i++;
			continue;
		}
		const n = [2, 3].find((n) => i + n <= few.length && many.some((m) => alike(few.slice(i, i + n).join(""), m)));
		if (n !== undefined) shared += n;
		i += n ?? 1;
	}
	return shared / few.length;
}

export function digits(phone: string | null | undefined): string | null {
	const d = phone?.replace(/\D/g, "").slice(-9);
	return d && d.length >= 8 ? d : null;
}

export function host(url: string | null | undefined): string | null {
	const h = url?.toLowerCase().replace(/^.*?:\/\//, "").split(/[/?]/)[0]?.replace(/^www\./, "");
	return h?.includes(".") ? h : null;
}

const FAMILIES: Kind[][] = [
	["Food", "Cafe", "Bar", "Bakery"],
	["Grocery", "Bakery"],
	["Pharmacy", "Health"],
	["Rail", "Tram", "Metro", "Bus"],
	["Culture", "Cinema", "Park", "Worship"],
];
const LOOSE: Kind[] = ["Place", "Services", "Shop"];

/** Whether two kinds can name the same place. */
function compatible(a: Kind, b: Kind): boolean {
	if (a === b) return true;
	if (LOOSE.includes(a) || LOOSE.includes(b)) return !(isAddress(a) || isAddress(b)) && a !== "Parking" && b !== "Parking";
	return FAMILIES.some((f) => f.includes(a) && f.includes(b));
}

export function same(a: Place, b: Place): boolean {
	const apart = quick(a.position, b.position);
	if (isAddress(a.kind) || isAddress(b.kind)) {
		if (!isAddress(a.kind) || !isAddress(b.kind)) return false;
		if (a.kind === "Address" && b.kind === "Address") {
			const number = (p: Place) => (p.address.number ? folded(p.address.number) : null);
			return apart < 400 && number(a) === number(b) && similarity(a.address.street ?? a.name, b.address.street ?? b.name) >= 0.99;
		}
		return a.kind === b.kind && apart < 5_000 && folded(a.name) === folded(b.name);
	}
	if (!compatible(a.kind, b.kind)) return false;
	const large = ["Rail", "Airport", "Park", "Health", "School"].includes(a.kind);
	if (apart > (large ? 500 : 180)) return false;
	const phone = digits(a.phone);
	if (phone !== null && phone === digits(b.phone)) return true;
	const likeness = similarity(a.name, b.name);
	return likeness >= 0.99 || (likeness >= 0.6 && apart < 70);
}

/**
 * The results of several services as one list: the same place once, with everyone who knows it. The order is that of
 * the first service to give each place, with those known to more services moved up; [lead] goes first between equals.
 */
export function merge(results: By<Place[]>, lead: Service = "Mapbox"): Found[] {
	const groups: { rank: number; members: Map<Service, Place> }[] = [];
	for (const [service, places] of entries(results)) {
		places.forEach((place, index) => {
			const nearest = (g: { members: Map<Service, Place> }) => Math.min(...[...g.members.values()].map((m) => quick(m.position, place.position)));
			const home = groups.filter((g) => !g.members.has(service) && [...g.members.values()].some((m) => same(m, place))).sort((a, b) => nearest(a) - nearest(b))[0];
			if (home) {
				home.members.set(service, place);
				return;
			}
			// A service may list one place twice: the second is dropped.
			const twice = groups.some((g) => {
				const own = g.members.get(service);
				return own !== undefined && same(own, place) && quick(own.position, place.position) < 60;
			});
			if (!twice) groups.push({ rank: index + (service === lead ? 0 : 0.5), members: new Map([[service, place]]) });
		});
	}
	const weight = (g: { rank: number; members: Map<Service, Place> }) => g.rank - 3 * (g.members.size - 1);
	return groups
		.map((g, i) => ({ g, i }))
		.sort((a, b) => weight(a.g) - weight(b.g) || a.i - b.i)
		.map(({ g }) => {
			const by = Object.fromEntries(g.members) as By<Place>;
			return { best: best(by), by };
		});
}

/** The position nearest to all the others: one service far off does not pull it. */
export function middle(points: LatLon[]): LatLon {
	let kept = points[0]!;
	let least = Number.POSITIVE_INFINITY;
	for (const p of points) {
		const sum = points.reduce((s, q) => s + quick(p, q), 0);
		if (sum < least) {
			least = sum;
			kept = p;
		}
	}
	return kept;
}

/** Meters between the two positions farthest apart. */
export const spread = (points: LatLon[]): number => Math.round(Math.max(...points.map((a) => Math.max(...points.map((b) => quick(a, b))))));

/** Each detail from the services that give it: the majority where they can be compared, else the first. */
export function best(by: By<Place>): Place {
	const places = entries(by).map(([, p]) => p);
	const lead = places[0]!;
	const first = <T>(get: (p: Place) => T | null | undefined): T | null => {
		for (const p of places) {
			const v = get(p);
			if (v !== null && v !== undefined) return v;
		}
		return null;
	};
	const facts = factsOf(by);
	const extras = new Map<string, string>();
	for (const p of places) for (const [k, v] of p.extras ?? []) if (!extras.has(k)) extras.set(k, v);
	return {
		...lead,
		kind: places.map((p) => p.kind).find((k) => k !== "Place") ?? lead.kind,
		position: middle(places.map((p) => p.position)),
		address: lead.address.line ? lead.address : (first((p) => (p.address.line ? p.address : null)) ?? lead.address),
		fullAddress: first((p) => p.fullAddress),
		category: first((p) => p.category),
		brand: first((p) => p.brand),
		phone: facts.phone?.value ?? null,
		website: facts.website?.value ?? null,
		email: first((p) => p.email),
		rating: first((p) => p.rating),
		reviews: first((p) => p.reviews),
		price: first((p) => p.price),
		hours: facts.hours?.value ?? null,
		photos: first((p) => (p.photos?.length ? p.photos : null)) ?? [],
		extras: [...extras],
		entrance: first((p) => p.entrance),
	};
}

/** What the services that know a place say about it, detail by detail. */
export interface Facts {
	phone: Verdict<string> | null;
	website: Verdict<string> | null;
	/** Compared on today's openings: what matters to someone about to go. */
	hours: Verdict<OpeningHours> | null;
	address: Verdict<string> | null;
	/** Positions within 40 m of the kept one agree with it. */
	position: Verdict<LatLon> | null;
}

const answers = <T>(by: By<Place>, get: (p: Place) => T | null | undefined): By<T> =>
	Object.fromEntries(entries(by).flatMap(([s, p]) => (get(p) === null || get(p) === undefined ? [] : [[s, get(p)]]))) as By<T>;

const STREET_WORDS = /\b(rue|r|avenue|av|ave|boulevard|bd|blvd|place|pl|cours|cr|route|rte|chemin|ch|allee|all|quai|du|de|des|la|le|l|d)\b/g;

export function factsOf(by: By<Place>, now: Date = new Date()): Facts {
	const points = answers(by, (p) => p.position);
	let position: Verdict<LatLon> | null = null;
	if (entries(points).length > 0) {
		const kept = middle(entries(points).map(([, p]) => p));
		const near = entries(points).filter(([, p]) => quick(p, kept) <= 40).map(([s]) => s);
		position = { value: kept, agree: near, differ: Object.fromEntries(entries(points).filter(([s]) => !near.includes(s))) as By<LatLon> };
	}
	return {
		phone: vote(answers(by, (p) => p.phone), (phone) => digits(phone) ?? phone),
		website: vote(answers(by, (p) => p.website), (url) => host(url) ?? url),
		hours: vote(answers(by, (p) => p.hours), (h) => (neverCloses(h) ? null : signature(h, weekday(now)))),
		address: vote(answers(by, (p) => p.address.line), (line) => folded(line).replace(STREET_WORDS, "").replaceAll(" ", "")),
		position,
	};
}

/** Asked, and without an answer. */
export const silent = (v: Verdict<unknown>, asked: Service[]): Service[] => SERVICES.filter((s) => asked.includes(s) && !v.agree.includes(s) && v.differ[s] === undefined);
