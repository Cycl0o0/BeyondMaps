/** How values are written. Symbols (m, km, min, h) are the same in English and French; decimals follow the language. */
export type Units = "Metric" | "Imperial";

/** A value and its unit, apart: the value is often set much larger. */
export class Measure {
	constructor(
		readonly value: string,
		readonly unit: string,
	) {}

	toString(): string {
		return `${this.value}\u00a0${this.unit}`;
	}
}

const METERS_PER_MILE = 1_609.344;
/** Halves go up, as in the app. */
const round = (value: number, step: number) => Math.floor(value / step + 0.5) * step;
const whole = (value: number) => String(Math.floor(value + 0.5));

export class Format {
	constructor(
		readonly units: Units,
		/** Of the browser: it writes the decimals, and the dates. */
		readonly locale: string,
	) {}

	decimal(value: number, digits: number): string {
		return new Intl.NumberFormat(this.locale, { minimumFractionDigits: digits, maximumFractionDigits: digits }).format(value);
	}

	count(value: number): string {
		return new Intl.NumberFormat(this.locale).format(value);
	}

	distance(meters: number): Measure {
		const m = Math.max(0, meters);
		if (this.units === "Imperial") {
			const miles = m / METERS_PER_MILE;
			if (miles < 0.1) return new Measure(String(round(m / 0.3048, m < 60 ? 10 : 50)), "ft");
			return new Measure(miles < 10 ? this.decimal(miles, 1) : whole(miles), "mi");
		}
		if (m < 20) return new Measure(whole(m), "m");
		if (m < 200) return new Measure(String(round(m, 5)), "m");
		if (m < 995) return new Measure(String(round(m, 10)), "m");
		return new Measure(m < 9_950 ? this.decimal(m / 1000, 1) : whole(m / 1000), "km");
	}

	/** The distance to a maneuver: in steps a driver can tell apart. */
	approach(meters: number): Measure {
		if (this.units === "Imperial" || meters >= 1000) return this.distance(meters);
		return new Measure(String(round(meters, meters >= 300 ? 50 : 10)), "m");
	}

	elevation(meters: number): Measure {
		return this.units === "Imperial" ? new Measure(whole(meters / 0.3048), "ft") : new Measure(whole(meters), "m");
	}

	speed(metersPerSecond: number): Measure {
		return this.units === "Imperial" ? new Measure(whole((metersPerSecond * 3600) / METERS_PER_MILE), "mph") : new Measure(whole(metersPerSecond * 3.6), "km/h");
	}

	time(epochMs: number): string {
		return hm(epochMs);
	}

	/** Grams of CO₂e: `0 g`, `8 g`, `340 g`, `1,4 kg`, `37 kg`, `1,2 t`. */
	carbon(grams: number): Measure {
		const g = Math.max(0, grams);
		if (g < 0.5) return new Measure("0", "g");
		if (g < 100) return new Measure(whole(g), "g");
		if (g < 995) return new Measure(String(round(g, 10)), "g");
		if (g < 9_950) return new Measure(this.decimal(g / 1000, 1), "kg");
		if (g < 999_500) return new Measure(whole(g / 1000), "kg");
		return new Measure(this.decimal(g / 1e6, 1), "t");
	}
}

/** `09:05`, on the clock of this computer. */
export function hm(epochMs: number): string {
	const d = new Date(epochMs);
	return `${String(d.getHours()).padStart(2, "0")}:${String(d.getMinutes()).padStart(2, "0")}`;
}

const clocks = new Map<string, Intl.DateTimeFormat | null>();

/** Minutes a time zone, as `Europe/Paris`, is ahead of UTC at a moment; null for one this browser does not know. */
export function offsetIn(zone: string, epochMs: number): number | null {
	let clock = clocks.get(zone);
	if (clock === undefined) {
		try {
			clock = new Intl.DateTimeFormat("en-US", { timeZone: zone, hourCycle: "h23", year: "numeric", month: "numeric", day: "numeric", hour: "numeric", minute: "numeric", second: "numeric" });
		} catch {
			clock = null;
		}
		clocks.set(zone, clock);
	}
	if (!clock || !Number.isFinite(epochMs)) return null;
	const read: Record<string, number> = {};
	for (const part of clock.formatToParts(epochMs)) read[part.type] = Number(part.value);
	const there = Date.UTC(read.year!, read.month! - 1, read.day!, read.hour!, read.minute!, read.second!);
	return Math.round((there - Math.floor(epochMs / 1000) * 1000) / 60_000);
}

/** `09:05` on the clock of a time zone; on this computer's without one, or with one the browser does not know. */
export function hmIn(epochMs: number, zone: string | null): string {
	const ahead = zone === null ? null : offsetIn(zone, epochMs);
	if (ahead === null) return hm(epochMs);
	const d = new Date(epochMs + ahead * 60_000);
	return `${String(d.getUTCHours()).padStart(2, "0")}:${String(d.getUTCMinutes()).padStart(2, "0")}`;
}

export const minutes = (seconds: number): number => Math.max(1, Math.floor(seconds / 60 + 0.5));

/** `12 min`, `1 h 05`, `2 d 3 h` (never zero minutes). */
export function duration(seconds: number, french = false): string {
	const m = minutes(seconds);
	if (m < 60) return `${m}\u00a0min`;
	if (m < 24 * 60) return `${Math.floor(m / 60)}\u00a0h\u00a0${String(m % 60).padStart(2, "0")}`;
	return `${Math.floor(m / 1440)}\u00a0${french ? "j" : "d"}\u00a0${Math.floor((m % 1440) / 60)}\u00a0h`;
}
