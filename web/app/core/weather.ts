import type { LatLon } from "./latlon.ts";

// The weather, as AccuWeather gives it (core/Weather.kt). Its figures and its words are shown as they come: only what the
// app draws (which of its own pictures stands for theirs) and what it picks (the hour of an arrival) is decided here.

/** What the sky does, as the app draws it: AccuWeather's forty-four pictures come down to these. */
export type Sky = "Sun" | "Moon" | "SunCloud" | "MoonCloud" | "Cloud" | "Fog" | "Rain" | "Storm" | "Snow" | "Ice" | "Wind" | "Hot" | "Cold";

const PICTURES: [Sky, number[]][] = [
	["Sun", [1, 2, 5]],
	["SunCloud", [3, 4, 6]],
	["Cloud", [7, 8]],
	["Fog", [11]],
	["Rain", [12, 13, 14, 18, 39, 40]],
	["Storm", [15, 16, 17, 41, 42]],
	["Snow", [19, 20, 21, 22, 23, 43, 44]],
	["Ice", [24, 25, 26, 29]],
	["Hot", [30]],
	["Cold", [31]],
	["Wind", [32]],
	["Moon", [33, 34, 37]],
	["MoonCloud", [35, 36, 38]],
];

/** By AccuWeather's picture number, 1 to 44 (9, 10, 27 and 28 are not used); null for one it never gave. */
export const skyOf = (icon: number | null | undefined): Sky | null => PICTURES.find(([, numbers]) => numbers.includes(icon as number))?.[0] ?? null;

/** A figure with the unit AccuWeather gave it in: the app asks for the person's units, and converts nothing. */
export interface Reading {
	value: number;
	unit: string;
}

/** Whole degrees, as weather is read: `12°`, `−3°`. Never `−0°`. */
export function degrees(r: Reading): string {
	const n = Math.round(r.value);
	return n < 0 ? `\u2212${-n}°` : `${n}°`;
}

/** A whole number before its unit: `20 km/h`. */
export const whole = (r: Reading): string => `${Math.round(r.value)}\u00A0${r.unit}`;

/** A place as AccuWeather knows it: every other answer is asked with its key. */
export interface WeatherPlace {
	key: string;
	/** Its name there: a town, or a part of one. */
	name: string;
	/** The town it is a part of. */
	city: string | null;
	area: string | null;
	country: string | null;
	/** Its time zone, as `Europe/Paris`: its hours are told as its people read them. */
	zone: string | null;
}

/**
 * `Lyon`; `Cassis, Bouches-du-Rhône`. The town rather than the part of it: the weather is asked for the middle of a square,
 * and the district that middle falls in is not always the one looked at.
 */
export const labelOf = (p: WeatherPlace): string => p.city ?? [p.name, p.area !== p.name ? p.area : null].filter((part) => part !== null).join(", ");

export interface WeatherWind {
	speed: Reading;
	/** Where it comes from, in the language asked for: `SO`. */
	from: string | null;
	degrees: number | null;
}

/** What it is like now: an observation, with its hour. */
export interface WeatherNow {
	at: number;
	text: string;
	icon: number;
	daylight: boolean;
	temperature: Reading;
	feels: Reading | null;
	humidity: number | null;
	wind: WeatherWind | null;
	gust: Reading | null;
	uv: number | null;
	uvText: string | null;
	visibility: Reading | null;
	cloud: number | null;
	pressure: Reading | null;
	/** Its page at AccuWeather. */
	link: string | null;
}

/** One of the hours to come. */
export interface WeatherHour {
	at: number;
	icon: number;
	text: string;
	daylight: boolean;
	temperature: Reading;
	/** Of rain or snow, in percent. */
	chance: number | null;
}

/** A day or a night of a forecast. */
export interface HalfDay {
	icon: number;
	text: string;
	chance: number | null;
}

const HOUR = 3_600_000;
const HALF = 12 * HOUR;
const DAY = 24 * HOUR;

/** A day as AccuWeather counts it: from seven in the morning, its day then its night, twelve hours each. */
export interface WeatherDay {
	/** The day written there, as `2026-12-19`, wherever this computer is. */
	date: string;
	from: number;
	low: Reading;
	high: Reading;
	day: HalfDay;
	night: HalfDay;
}

export const halfOf = (d: WeatherDay, at: number): HalfDay => (at < d.from + HALF ? d.day : d.night);

/** The days to come, and what AccuWeather has to say of them in a sentence. */
export interface Outlook {
	headline: string | null;
	days: WeatherDay[];
	link: string | null;
}

/** What is forecast for a moment: its hour while the hours reach that far, then its half of a day. */
export type Expected = ({ by: "hour"; hour: WeatherHour } | { by: "day"; day: WeatherDay; half: HalfDay }) & { icon: number; text: string; chance: number | null };

/** The side of the squares the weather is asked by, in degrees: some five kilometers. */
export const CELL = 0.05;

/** The last square stops at the pole, and at the line where the day changes. */
const middle = (degrees: number, end: number): number => Math.round((Math.floor(Math.min(Math.max(degrees, -end), end - CELL / 2) / CELL) + 0.5) * CELL * 1000) / 1000;

/**
 * The middle of the square a point falls in. The weather is asked for that middle: it is the same a few kilometers on,
 * the answer serves the whole square, and AccuWeather learns the neighbourhood, not the address.
 */
export const cell = (at: LatLon): LatLon => ({ lat: middle(at.lat, 90), lon: middle(at.lon, 180) });

export const sameCell = (a: LatLon | null | undefined, b: LatLon | null | undefined): boolean => {
	if (!a || !b) return false;
	const x = cell(a);
	const y = cell(b);
	return x.lat === y.lat && x.lon === y.lon;
};

/** The hour a moment falls in. The first one also stands for what is left of the hour before it. */
export function hourAt(hours: WeatherHour[], at: number): WeatherHour | null {
	const first = hours[0];
	if (!first) return null;
	if (at < first.at) return at >= first.at - HOUR ? first : null;
	const last = hours.findLast((h) => h.at <= at);
	return last && at < last.at + HOUR ? last : null;
}

export const dayAt = (days: WeatherDay[], at: number): WeatherDay | null => days.find((d) => at >= d.from && at < d.from + DAY) ?? null;

/** The hours first: they say more. Null past what both reach. */
export function expected(hours: WeatherHour[], days: WeatherDay[], at: number): Expected | null {
	const hour = hourAt(hours, at);
	if (hour) return { by: "hour", hour, icon: hour.icon, text: hour.text, chance: hour.chance };
	const day = dayAt(days, at);
	if (!day) return null;
	const half = halfOf(day, at);
	return { by: "day", day, half, icon: half.icon, text: half.text, chance: half.chance };
}

/** The hours that are not over, at most [count]. */
export const hoursAhead = (hours: WeatherHour[], now: number, count = 12): WeatherHour[] => hours.filter((h) => h.at + HOUR > now).slice(0, count);

/** The days that are not over. */
export const daysAhead = (days: WeatherDay[], now: number): WeatherDay[] => days.filter((d) => d.from + DAY > now);
