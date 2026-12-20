import type { LatLon } from "../core/latlon.ts";
import { cell, type HalfDay, type Outlook, type Reading, type WeatherDay, type WeatherHour, type WeatherNow, type WeatherPlace } from "../core/weather.ts";
import { dated, type Query, ServiceError } from "./http.ts";
import { bool, instant, int, type Json, list, num, str } from "./json.ts";

export const NAME = "AccuWeather";

/** Where its logo must lead, by its terms. */
export const SITE = "https://www.accuweather.com";

/** Thirteen days: its terms allow fourteen. */
const PLACE_MS = 13 * 24 * 3_600_000;
export const NOW_MS = 20 * 60_000;
const HOURS_MS = 30 * 60_000;
const DAYS_MS = 60 * 60_000;

/** An answer of AccuWeather's, and when it was given. */
export type Asked = (path: string, query: Query) => Promise<{ value: Json; at: number }>;

/** Through this site's server, which has the key and counts the request. */
const through: Asked = (path, query) => dated(NAME, "accuweather", path, { query });

interface Kept<T> {
	value: T;
	at: number;
}

/**
 * AccuWeather: the weather of a place now, hour by hour and day by day (data/Weather.kt). Only what its smallest plan
 * gives is asked for (a place by its position, current conditions, twelve hours, five days).
 *
 * Its terms shape this class. An answer is kept a while, so that looking twice costs one request: two weeks at most, and
 * here no longer than the page, the browser keeping each answer as long as the server of this site lets it. Nothing is
 * converted or reworded. And nothing of it is handed to anyone else: not to the assistant, which is why no tool of
 * Topo's reads from here.
 */
export class Weather {
	private readonly places = new Map<string, Kept<WeatherPlace>>();
	private readonly observed = new Map<string, Kept<WeatherNow>>();
	private readonly hourly = new Map<string, Kept<WeatherHour[]>>();
	private readonly daily = new Map<string, Kept<Outlook>>();
	/** What is being asked: the map and the card often ask for the same thing at once, and share the one request. */
	private readonly asking = new Map<string, Promise<unknown>>();

	constructor(
		private readonly language: string,
		private readonly imperial: () => boolean,
		private readonly ask: Asked = through,
		private readonly clock: () => number = Date.now,
	) {}

	/** AccuWeather's names for the two languages of the app. */
	private get tongue(): string {
		return this.language === "fr" ? "fr-fr" : "en-us";
	}

	private fresh<T>(kept: Map<string, Kept<T>>, id: string, maxAgeMs: number): T | null {
		const one = kept.get(id);
		const age = one ? this.clock() - one.at : -1;
		return one && age >= 0 && age < maxAgeMs ? one.value : null;
	}

	/**
	 * One request for one thing, however many wait for it. It is not given up when they stop waiting: an answer that was
	 * counted is kept for the next one who asks.
	 */
	private once<T>(kept: Map<string, Kept<T>>, kind: string, id: string, maxAgeMs: number, path: string, query: Query, read: (answer: Json) => T): Promise<T> {
		const known = this.fresh(kept, id, maxAgeMs);
		if (known !== null) return Promise.resolve(known);
		const name = `${kind}|${id}`;
		const running = this.asking.get(name) as Promise<T> | undefined;
		if (running) return running;
		const next = this.ask(path, { ...query, language: this.tongue })
			.then(({ value, at }) => {
				const out = read(value);
				const now = this.clock();
				for (const [other, one] of kept) if (now - one.at < 0 || now - one.at >= maxAgeMs) kept.delete(other);
				// As old as when it was given. A moment that cannot be (a clock that is off) is taken for now.
				kept.set(id, { value: out, at: at > now || now - at >= maxAgeMs ? now : at });
				return out;
			})
			.finally(() => this.asking.delete(name));
		this.asking.set(name, next);
		return next;
	}

	/** Answers depend on the language and the units they were asked in. */
	private id(place: WeatherPlace): string {
		return `${place.key}|${this.tongue}|${this.imperial() ? "i" : "m"}`;
	}

	private spot(at: LatLon): string {
		const c = cell(at);
		return `${c.lat},${c.lon}`;
	}

	/** The place AccuWeather has for a point. It is asked for the middle of the point's square, once. */
	place(at: LatLon): Promise<WeatherPlace> {
		const q = this.spot(at);
		return this.once(this.places, "place", `${q}|${this.tongue}`, PLACE_MS, "locations/v1/cities/geoposition/search", { q }, (o) => {
			const place = placeOf(o);
			if (!place) throw new ServiceError("NotFound", NAME, "no place");
			return place;
		});
	}

	/** What is observed there. Asked again after twenty minutes: AccuWeather itself renews it a few times an hour. */
	now(place: WeatherPlace): Promise<WeatherNow> {
		const imperial = this.imperial();
		return this.once(this.observed, "now", this.id(place), NOW_MS, `currentconditions/v1/${encodeURIComponent(place.key)}`, { details: true }, (o) => {
			const now = nowOf(list(o)[0], imperial);
			if (!now) throw new ServiceError("BadAnswer", NAME, "no conditions");
			return now;
		});
	}

	/** The twelve hours to come. */
	hours(place: WeatherPlace): Promise<WeatherHour[]> {
		return this.once(this.hourly, "hours", this.id(place), HOURS_MS, `forecasts/v1/hourly/12hour/${encodeURIComponent(place.key)}`, { metric: !this.imperial() }, (o) => {
			const hours = list(o).flatMap((h) => hourOf(h) ?? []);
			if (hours.length === 0) throw new ServiceError("BadAnswer", NAME, "no hours");
			return hours;
		});
	}

	/** Today and the four days after it. */
	days(place: WeatherPlace): Promise<Outlook> {
		return this.once(this.daily, "days", this.id(place), DAYS_MS, `forecasts/v1/daily/5day/${encodeURIComponent(place.key)}`, { metric: !this.imperial(), details: true }, (o) => {
			const outlook = outlookOf(o);
			if (!outlook) throw new ServiceError("BadAnswer", NAME, "no days");
			return outlook;
		});
	}

	/** What is already known of a point without asking anyone: what the map may show at once when it comes back there. */
	known(at: LatLon): { place: WeatherPlace; now: WeatherNow } | null {
		const place = this.fresh(this.places, `${this.spot(at)}|${this.tongue}`, PLACE_MS);
		const now = place ? this.fresh(this.observed, this.id(place), NOW_MS) : null;
		return place && now ? { place, now } : null;
	}
}

// ----- reading its answers -----

function reading(o: Json): Reading | null {
	const value = num(o?.Value);
	const unit = str(o?.Unit);
	return value === null || unit === null ? null : { value, unit };
}

function moment(seconds: Json, text: Json): number | null {
	const s = num(seconds);
	return s !== null ? Math.trunc(s) * 1000 : instant(text);
}

/** A page of AccuWeather's, as it gives it. What is not the address of a page is not followed. */
function page(v: Json): string | null {
	const text = str(v);
	return text && /^https?:\/\/[^\s/]/i.test(text) ? text : null;
}

export function placeOf(o: Json): WeatherPlace | null {
	const name = str(o?.LocalizedName) ?? str(o?.EnglishName);
	const key = str(o?.Key);
	if (name === null || key === null) return null;
	return { key, name, city: str(o?.ParentCity?.LocalizedName), area: str(o?.AdministrativeArea?.LocalizedName), country: str(o?.Country?.LocalizedName), zone: str(o?.TimeZone?.Name) };
}

/** Current conditions come in both systems of units: the person's is read. */
export function nowOf(o: Json, imperial: boolean): WeatherNow | null {
	const system = imperial ? "Imperial" : "Metric";
	const at = moment(o?.EpochTime, o?.LocalObservationDateTime);
	const text = str(o?.WeatherText);
	const icon = int(o?.WeatherIcon);
	const temperature = reading(o?.Temperature?.[system]);
	if (at === null || text === null || icon === null || temperature === null) return null;
	const speed = reading(o?.Wind?.Speed?.[system]);
	return {
		at,
		text,
		icon,
		daylight: bool(o?.IsDayTime),
		temperature,
		feels: reading(o?.RealFeelTemperature?.[system]),
		humidity: int(o?.RelativeHumidity),
		wind: speed ? { speed, from: str(o?.Wind?.Direction?.Localized), degrees: int(o?.Wind?.Direction?.Degrees) } : null,
		gust: reading(o?.WindGust?.Speed?.[system]),
		uv: int(o?.UVIndex),
		uvText: str(o?.UVIndexText),
		visibility: reading(o?.Visibility?.[system]),
		cloud: int(o?.CloudCover),
		pressure: reading(o?.Pressure?.[system]),
		link: page(o?.MobileLink) ?? page(o?.Link),
	};
}

export function hourOf(o: Json): WeatherHour | null {
	const at = moment(o?.EpochDateTime, o?.DateTime);
	const icon = int(o?.WeatherIcon);
	const text = str(o?.IconPhrase);
	const temperature = reading(o?.Temperature);
	if (at === null || icon === null || text === null || temperature === null) return null;
	return { at, icon, text, daylight: bool(o?.IsDaylight), temperature, chance: int(o?.PrecipitationProbability) };
}

function half(o: Json): HalfDay | null {
	const icon = int(o?.Icon);
	const text = str(o?.ShortPhrase) ?? str(o?.IconPhrase);
	return icon === null || text === null ? null : { icon, text, chance: int(o?.PrecipitationProbability) };
}

/** `2026-12-19`, when there is such a day. */
function dateOf(text: string | null): string | null {
	const found = /^(\d{4})-(\d{2})-(\d{2})/.exec(text ?? "");
	if (!found) return null;
	const day = new Date(Date.UTC(Number(found[1]), Number(found[2]) - 1, Number(found[3])));
	return Number.isFinite(day.getTime()) && day.toISOString().startsWith(found[0]) ? found[0] : null;
}

export function dayOf(o: Json): WeatherDay | null {
	// The day is the one written there, wherever this computer is.
	const date = dateOf(str(o?.Date));
	const from = moment(o?.EpochDate, o?.Date);
	const low = reading(o?.Temperature?.Minimum);
	const high = reading(o?.Temperature?.Maximum);
	const day = half(o?.Day);
	const night = half(o?.Night);
	if (date === null || from === null || low === null || high === null || day === null || night === null) return null;
	return { date, from, low, high, day, night };
}

export function outlookOf(o: Json): Outlook | null {
	const days = list(o?.DailyForecasts).flatMap((d) => dayOf(d) ?? []);
	return days.length === 0 ? null : { headline: str(o?.Headline?.Text), days, link: page(o?.Headline?.MobileLink) ?? page(o?.Headline?.Link) };
}
