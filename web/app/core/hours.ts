/** A day of the week (1 = Monday … 7 = Sunday) and a minute of that day. */
export interface DayTime {
	day: number;
	minute: number;
}

export const DAY = 24 * 60;
export const WEEK = 7 * DAY;

/** Minutes since Monday 00:00. */
const week = (t: DayTime) => (t.day - 1) * DAY + t.minute;
export const clock = (t: DayTime): string => `${String(Math.floor(t.minute / 60) % 24).padStart(2, "0")}:${String(t.minute % 60).padStart(2, "0")}`;

/** The services count from Sunday = 0. */
export const fromSunday = (day: number, hour: number, minute: number): DayTime => ({ day: day === 0 ? 7 : day, minute: hour * 60 + minute });

/** [close] is null for a place that never closes. */
export interface Period {
	open: DayTime;
	close: DayTime | null;
}

export type OpenStatus =
	| { state: "always" }
	/** Open until [at]. */
	| { state: "open"; at: DayTime; minutesLeft: number }
	/** Closed; opens at [at], [inDays] days from now (0 = today). Null when the week has no opening at all. */
	| { state: "closed"; at: DayTime | null; inDays: number };

export const isOpen = (status: OpenStatus): boolean => status.state !== "closed";

/** Weekly opening hours. */
export interface OpeningHours {
	periods: Period[];
}

export const ALWAYS: OpeningHours = { periods: [{ open: { day: 1, minute: 0 }, close: null }] };

export const hoursOrNull = (periods: Period[]): OpeningHours | null => (periods.length > 0 ? { periods } : null);

export const neverCloses = (h: OpeningHours): boolean => h.periods.length === 1 && h.periods[0]!.close === null;

/** 1 = Monday … 7 = Sunday, on the clock of this computer. */
export const weekday = (now: Date): number => now.getDay() || 7;

const dayTime = (w: number): DayTime => ({ day: Math.floor((w % WEEK) / DAY) + 1, minute: (w % WEEK) % DAY });

export function status(h: OpeningHours, now: Date): OpenStatus {
	if (neverCloses(h) || h.periods.some((p) => p.close === null)) return { state: "always" };
	const minute = week({ day: weekday(now), minute: now.getHours() * 60 + now.getMinutes() });
	// Periods that touch (…–24:00, 00:00–…) are one opening.
	let cursor = minute;
	while (cursor - minute < WEEK) {
		const here = cursor % WEEK;
		let stop = -1;
		for (const p of h.periods) {
			const from = week(p.open);
			const to = week(p.close!) > from ? week(p.close!) : week(p.close!) + WEEK;
			const inIt = [here, here + WEEK].find((x) => x >= from && x < to);
			if (inIt !== undefined) stop = Math.max(stop, cursor + to - inIt);
		}
		if (stop < 0) break;
		cursor = stop;
	}
	if (cursor > minute) {
		return cursor - minute >= WEEK ? { state: "always" } : { state: "open", at: dayTime(cursor), minutesLeft: cursor - minute };
	}
	const next = Math.min(...h.periods.map((p) => (week(p.open) > minute ? week(p.open) : week(p.open) + WEEK)));
	return Number.isFinite(next) ? { state: "closed", at: dayTime(next), inDays: Math.floor(next / DAY) - Math.floor(minute / DAY) } : { state: "closed", at: null, inDays: 0 };
}

/** The openings of a day, `12:00–14:30` each; empty when closed. */
export const ranges = (h: OpeningHours, day: number): string[] =>
	h.periods
		.filter((p) => p.open.day === day)
		.sort((a, b) => a.open.minute - b.open.minute)
		.map((p) => `${clock(p.open)}–${p.close ? clock(p.close) : ""}`);

/** The hours of a day as a text, for comparing sources. */
export const signature = (h: OpeningHours, day: number): string =>
	h.periods
		.filter((p) => p.open.day === day)
		.map((p) => [p.open.minute, p.close?.minute ?? null] as const)
		.sort((a, b) => a[0] - b[0])
		.map((p) => p.join("-"))
		.join(",");
