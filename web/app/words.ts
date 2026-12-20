import { createMemo, createRoot } from "solid-js";
import { Format } from "./core/format.ts";
import type { Category } from "./core/place.ts";
import type { TravelMode } from "./core/route.ts";
import type { Failure } from "./data/http.ts";
import * as en from "./generated/texts.en.ts";
import * as fr from "./generated/texts.fr.ts";
import * as web from "./webtexts.ts";
import { settings } from "./state/settings.ts";

export type Language = "fr" | "en";
/** A text of the app, or one of those only its web version needs. */
export type Text = keyof typeof en.texts | keyof typeof web.en;
export type Plural = keyof typeof en.plurals;

/** What the browser asks for, among the two languages the app speaks. */
const ofBrowser = (): Language => (navigator.languages.find((l) => /^(?:fr|en)/i.test(l))?.toLowerCase().startsWith("fr") ? "fr" : "en");

const region = (): string | undefined => {
	const tag = navigator.languages.find((l) => l.includes("-")) ?? navigator.language;
	try {
		return new Intl.Locale(tag).region;
	} catch {
		return undefined;
	}
};

/** The country of the browser, whatever language the app speaks. */
export const homeCountry = (): string => region() ?? "FR";

const spoken = createRoot(() => {
	const language = createMemo<Language>(() => settings().language || ofBrowser());
	// Figures and dates are written as in the country of the browser, in the language of the app.
	const locale = createMemo(() => {
		const own = region();
		return own ? `${language()}-${own}` : language();
	});
	const format = createMemo(() => new Format(settings().units, locale()));
	const texts = createMemo<Record<string, string>>(() => (language() === "fr" ? { ...fr.texts, ...web.fr } : { ...en.texts, ...web.en }));
	return { language, locale, format, texts };
});

export const language = spoken.language;
export const locale = spoken.locale;
export const format = spoken.format;

const fill = (text: string, args: unknown[]) => text.replace(/\{(\d)\}/g, (_, i) => String(args[Number(i)] ?? ""));

/** A text in the language of the app. */
export const say = (text: Text, ...args: unknown[]): string => fill(spoken.texts()[text] ?? text, args);

/** A text that changes with a number. */
export function count(text: Plural, n: number, ...args: unknown[]): string {
	const forms: Record<string, string> = (language() === "fr" ? fr.plurals : en.plurals)[text];
	return fill(forms[new Intl.PluralRules(language()).select(n)] ?? forms.other ?? "", args.length > 0 ? args : [n]);
}

const FAILURES: Record<Failure, Text> = {
	NoKey: "failure_no_key",
	KeyRefused: "failure_key",
	Forbidden: "failure_forbidden",
	NotFound: "failure_not_found",
	RateLimited: "failure_rate",
	OverAllowance: "failure_allowance",
	OverDay: "failure_day",
	BadRequest: "failure_answer",
	BadAnswer: "failure_answer",
	ServerError: "failure_server",
	Timeout: "failure_timeout",
	Offline: "failure_offline",
};

export const failureText = (f: Failure): string => say(FAILURES[f]);

const MODES: Record<TravelMode, Text> = { Drive: "mode_drive", Transit: "mode_transit", Walk: "mode_walk", Cycle: "mode_cycle" };
export const modeName = (mode: TravelMode): string => say(MODES[mode]);

const CATEGORY: Record<string, Text> = {
	Restaurants: "cat_restaurants", Cafes: "cat_cafes", Bars: "cat_bars", Bakeries: "cat_bakeries", Groceries: "cat_groceries", Pharmacies: "cat_pharmacies", Fuel: "cat_fuel", Charging: "cat_charging",
	Parking: "cat_parking", Atms: "cat_atms", Hotels: "cat_hotels", Cinemas: "cat_cinemas", Museums: "cat_museums", Parks: "cat_parks", Hospitals: "cat_hospitals", PostOffices: "cat_post",
};
/** The name of a category, in the language of the app. */
export const categoryName = (c: Category): string => say(CATEGORY[c.id]!);

export const capital = (text: string): string => text.charAt(0).toLocaleUpperCase() + text.slice(1);
export const small = (text: string): string => text.charAt(0).toLocaleLowerCase() + text.slice(1);

/** A day of the week by its number, 1 = Monday. */
export function dayName(day: number, style: "long" | "short" = "long"): string {
	// The fifth of January 1970 was a Monday.
	return new Intl.DateTimeFormat(locale(), { weekday: style, timeZone: "UTC" }).format(new Date(Date.UTC(1970, 0, 4 + day)));
}

/** Eight directions, in the language of the app. */
export const compass = (degrees: number): string => say("compass_points").split(" ")[Math.floor((((degrees + 22.5) % 360) + 360) % 360 / 45)] ?? "";
