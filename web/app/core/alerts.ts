import { folded } from "./text.ts";

/** What a network says of a line or a stop: works, a strike, a stop that is moved (core/Alerts.kt). */
export interface Alert {
	title: string;
	text: string;
	/** What it does and why, in the words of GTFS: `NO_SERVICE`, `STRIKE`… Most networks leave them vague. */
	effect: string | null;
	cause: string | null;
	/** When it changes something; empty: for as long as it is said. A missing end is open. Epoch milliseconds. */
	periods: { from: number | null; to: number | null }[];
	url: string | null;
}

/** How a message bears on a ride: it changes it, it will at another time, or it is about another part of the line. */
export type Concern = "Here" | "Later" | "Aside";
const ORDER: Record<Concern, number> = { Here: 0, Later: 1, Aside: 2 };

export interface Told {
	alert: Alert;
	concern: Concern;
}

/** A ride, as far as a message can be about it. */
export interface Ride {
	stops: string[];
	headsign: string | null;
	/** Epoch milliseconds. */
	from: number;
	to: number;
}

/** Names too short or too common would be found everywhere. */
const COMMON = new Set(["gare", "mairie", "centre", "eglise", "ecole", "stade", "poste", "place", "hopital", "marche", "parc", "pont", "port", "station", "terminus", "college", "lycee", "cimetiere"]);
const PLAIN = new Set(["gare", "porte", "place", "mairie", "centre", "saint", "rue", "les", "des", "hopital", "pole", "ville", "parc", "pont", "port", "aeroport", "stade", "nord", "sud", "est", "ouest"]);
const names = (r: Ride): string[] => [...new Set(r.stops.map(folded).filter((n) => n.length >= 4 && !COMMON.has(n)))];

/**
 * What [alerts] are to a ride, those that change it first. Said twice, they are kept once; over, they are left out. One
 * line has ten of them on an ordinary evening, about markets, lifts and stops at its other end: what changes the ride
 * has to be told from the rest. Their codes do not say it, their words do.
 */
export function sortAlerts(alerts: Alert[], ride: Ride): Told[] {
	const seen = new Set<string>();
	const out: Told[] = [];
	for (const a of alerts) {
		const key = `${a.title}\u0000${a.text}`;
		if (seen.has(key)) continue;
		seen.add(key);
		const concern = concernOf(a, ride);
		if (concern) out.push({ alert: a, concern });
	}
	const begins = (t: Told) => Math.min(...t.alert.periods.map((p) => p.from ?? Number.POSITIVE_INFINITY), Number.POSITIVE_INFINITY);
	return out.sort((a, b) => ORDER[a.concern] - ORDER[b.concern] || (begins(b) === begins(a) ? 0 : begins(b) > begins(a) ? 1 : -1));
}

const dayOf = (ms: number): number => {
	const d = new Date(ms);
	return Date.UTC(d.getFullYear(), d.getMonth(), d.getDate()) / 86_400_000;
};

/** Null when it is over. */
export function concernOf(a: Alert, ride: Ride): Concern | null {
	if (a.periods.length > 0 && !a.periods.some((p) => (p.from === null || p.from < ride.to) && (p.to === null || p.to > ride.from))) return a.periods.some((p) => p.from !== null && p.from >= ride.to) ? "Later" : null;
	const day = dayOf(ride.from);
	// Networks give a message its period from the day they write it: the day it is about is in its words.
	const title = folded(a.title);
	const titleBegins = starts(a.title, day, true);
	const begins = titleBegins.length > 0 ? titleBegins : starts(a.text, day, false);
	if (begins.length > 0 && begins.every((d) => d > day)) return "Later";
	const days = weekdays(a, title);
	if (days.size > 0 && !days.has(weekday(ride.from))) return "Aside";
	// Vehicles run all the same.
	if (LIFTS.test(title)) return "Aside";
	const said = sayOf(a.text, ride.headsign);
	if (said === null) return STRIKE.test(title) ? "Here" : "Aside";
	const all = ` ${title} ${folded(said)} `;
	const general = GENERAL.test(all);
	const named = names(ride).some((n) => all.includes(` ${n} `));
	// A strike is felt all along the line, unless it is said between which stops.
	if (STRIKE.test(all)) return named || !BETWEEN.test(all) ? "Here" : "Aside";
	if (named && (general || LOCAL.test(all))) return "Here";
	if (PLACED.test(all)) return "Aside";
	return general || a.effect === "NO_SERVICE" || a.effect === "SIGNIFICANT_DELAYS" ? "Here" : "Aside";
}

/** Monday 1 to Sunday 7. */
const weekday = (ms: number): number => ((new Date(ms).getDay() + 6) % 7) + 1;

/** What is said of the way one goes: `Direction Gare :` holds for the lines after it, `en direction de Gare` for its sentence. Null when all of it is about the other way. */
function sayOf(text: string, headsign: string | null): string | null {
	if (headsign === null) return text.replace(DIRECTION(), " ");
	let ours = true;
	let told = false;
	let found = false;
	let out = "";
	for (const line of text.split(/\r?\n/)) {
		const head = HEAD.exec(line);
		if (head) {
			told = true;
			ours = same(head[1]!, headsign);
			found ||= ours;
			continue;
		}
		for (const sentence of line.split(/(?<=[.;])\s+/)) {
			const ways = [...sentence.matchAll(DIRECTION())].map((m) => m[1]!);
			const mine = ways.some((w) => same(w, headsign));
			told ||= ways.length > 0;
			found ||= mine;
			if ((ways.length === 0 && ours) || mine) out += `${sentence.replace(DIRECTION(), " ")}. `;
		}
	}
	return told && !found ? null : out;
}

function same(a: string, b: string): boolean {
	const words = (t: string) => new Set(folded(t).split(" ").filter((w) => w.length > 2 && !PLAIN.has(w)));
	const x = words(a);
	const y = words(b);
	return x.size === 0 || y.size === 0 ? folded(a) === folded(b) : [...x].some((w) => y.has(w));
}

const MONTHS = ["janv", "fevr", "mars", "avr", "mai", "juin", "juil", "aout", "sept", "oct", "nov", "dec", "jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec"];
const DAYS = ["lundi", "mardi", "mercredi", "jeudi", "vendredi", "samedi", "dimanche", "monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday"];

/** The days a text says something begins on: `du lundi 21 décembre`, `le 19/12`. Its end alone is not one of them. */
function starts(text: string, near: number, inTitle: boolean): number[] {
	const found: number[] = [];
	for (const m of text.toLowerCase().matchAll(DATE)) {
		const [, before = "", d1 = "", m1 = "", d2 = "", m2 = ""] = m;
		const ends = before.trim() !== "" && ENDS.test(before);
		const begins = before.trim() !== "" && BEGINS.test(before);
		if (ends || (!begins && !inTitle)) continue;
		const named = MONTHS.findIndex((x) => folded(m2).startsWith(x));
		const month = m1 ? Number(m1) : named < 0 ? null : (named % 12) + 1;
		const number = Number(d1 || d2);
		if (month === null || month < 1 || month > 12 || !number) continue;
		// Without its year, the day is the nearest one of that name.
		const year = new Date(near * 86_400_000).getUTCFullYear();
		const days = [year - 1, year, year + 1].map((y) => Date.UTC(y, month - 1, number) / 86_400_000).filter((d) => new Date(d * 86_400_000).getUTCDate() === number);
		const best = days.sort((a, b) => Math.abs(a - near) - Math.abs(b - near))[0];
		if (best !== undefined) found.push(best);
	}
	return found;
}

/** `Tous les samedis`, `Samedi matin : marché`: the days of the week it comes back on, Monday 1. */
function weekdays(a: Alert, title: string): Set<number> {
	let often = [...`${title} ${folded(a.text)}`.matchAll(OFTEN)].map((m) => m[0]);
	if (often.length === 0) often = [...title.matchAll(ONCE)].map((m) => m[1]!);
	return new Set(often.map((w) => DAYS.findIndex((d) => w.startsWith(d))).filter((i) => i >= 0).map((i) => (i % 7) + 1));
}

// ----- reading -----

const ENTITIES: Record<string, string> = {
	nbsp: " ", amp: "&", lt: "<", gt: ">", quot: '"', apos: "'", rsquo: "’", lsquo: "‘", ldquo: "“", rdquo: "”", laquo: "«", raquo: "»", hellip: "…", ndash: "–", mdash: "—", bull: "•", middot: "·", rarr: "→", larr: "←", euro: "€", deg: "°",
	agrave: "à", acirc: "â", ccedil: "ç", egrave: "è", eacute: "é", ecirc: "ê", euml: "ë", icirc: "î", iuml: "ï", ocirc: "ô", ugrave: "ù", ucirc: "û", uuml: "ü", ouml: "ö", auml: "ä", szlig: "ß", oelig: "œ",
	Agrave: "À", Ccedil: "Ç", Egrave: "È", Eacute: "É", Ecirc: "Ê", Icirc: "Î", Ocirc: "Ô", OElig: "Œ",
};

function entity(name: string): string | null {
	const code = /^#x/i.test(name) ? Number.parseInt(name.slice(2), 16) : name.startsWith("#") ? Number(name.slice(1)) : null;
	if (code === null) return ENTITIES[name] ?? null;
	return Number.isInteger(code) && code >= 32 && code <= 0x10ffff ? String.fromCodePoint(code) : null;
}

const lines = (text: string): string =>
	text
		.replaceAll("<->", "↔")
		.replaceAll("<>", "↔")
		.split(/\r?\n/)
		.map((l) => l.replace(/[\s\u00a0\u202f]+/g, " ").trim())
		.filter((l) => l !== "" && l !== "•")
		.join("\n");

/** The words of a message written as a web page, as plain lines. */
export function plain(html: string): string {
	if (!html.includes("<") && !html.includes("&")) return lines(html);
	// Arrows between two towns are not tags.
	const text = html.replaceAll("<->", "↔").replace(/<(br|\/p|\/h\d|\/div|\/tr|\/ul|\/table)\b[^>]*>/gi, "\n").replace(/<li\b[^>]*>/gi, "\n• ").replace(/<\/?[A-Za-z!][^>]*>/g, "");
	return lines(text.replace(/&(#?[A-Za-z0-9]+);/g, (m, name: string) => entity(name) ?? m));
}

/** A title without the pictures some networks put in it, nor the spaces around them. */
export const titleOf = (raw: string): string =>
	plain(raw).replaceAll("\n", " ").replace(/[\u{1F000}-\u{1FAFF}\u{2600}-\u{27BF}\u{2B00}-\u{2BFF}\u{FE0F}\u{200D}]/gu, "").replace(/[\s\u00a0\u202f]+/g, " ").trim();

const HEAD = /^\W*(?:en )?directions?(?: de| du| des| d['’])? *(.+?) *:\s*$/i;
const DIRECTION = () => /\b(?:en )?directions? (?:de |du |des |d['’])?([^.,;:\n]+)/gi;
const DATE = /(.{0,24}?)(?:\b(\d{1,2})\/(\d{1,2})(?:\/\d{2,4})?\b|\b(\d{1,2})(?:er)? (janvier|février|fevrier|mars|avril|mai|juin|juillet|août|aout|septembre|octobre|novembre|décembre|decembre|january|february|march|april|may|june|july|august|september|october|november|december)\b)/g;
const ENDS = /(\bau|\baux|jusqu['’]au|\buntil|\bto|[-–>])\s*(?:lundi|mardi|mercredi|jeudi|vendredi|samedi|dimanche)?\s*$/;
const BEGINS = /(\bdu|\ble|\bles|dès le|à partir du|à compter du|\bfrom|\bon)\s+(?:lundi|mardi|mercredi|jeudi|vendredi|samedi|dimanche)?\s*$/;
const OFTEN = /\b(lundis|mardis|mercredis|jeudis|vendredis|samedis|dimanches|mondays|tuesdays|wednesdays|thursdays|fridays|saturdays|sundays)\b/g;
const ONCE = /\b(lundi|mardi|mercredi|jeudi|vendredi|samedi|dimanche) (?:matin|midi|soir|apres)\b/g;

// Looked for in folded text: no capitals, no accents, no signs.
const STRIKE = /\b(greve|greves|mouvement social|mouvements sociaux|strike|strikes)\b/;
const LIFTS = /\b(ascenseurs?|escalators?|escaliers?|elevators?|lifts?|bornes?|distributeurs?|agences?)\b/;
const GENERAL = /\b(perturb\w*|interr?omp\w*|interrupt\w*|ne circul\w+|circulera uniquement|circulent uniquement|retards?|non assures?|non assurees?|suppr\w+|suspend\w*|reduite?s?|alleg\w+|ralenti\w*|coupee?s?|disrupt\w*|delay\w*|reduced|cancell?ed|not running|no service)\b/;
const LOCAL = /\b(desservie?s?|reportee?s?|report|devie\w*|deviation\w*|deplacee?s?|deplacement d arret|fermee?s?|fermeture|terminus|travaux|marques?|served|moved|diver\w+|closed|relocated|works)\b/;
const BETWEEN = /\b(entre .{2,60} et|between .{2,60} and)\b/;
const PLACED = /\b(entre .{2,60} et|arrets?|stations?|gares?|terminus|rue|avenue|boulevard|quai|place|between .{2,60} and|stops?|street)\b/;
