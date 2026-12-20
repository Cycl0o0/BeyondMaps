import { createSignal } from "solid-js";
import type { Units } from "../core/format.ts";
import { MODES, type TravelMode } from "../core/route.ts";
import type { Avoid } from "../data/directions.ts";
import { type Car, CARS } from "../core/emissions.ts";
import { ids, type PaletteId } from "../../shared/generated/palettes.ts";
import type { MapMaker } from "../../shared/products.ts";
import { site } from "../../shared/site.ts";
import type { MapView } from "../../shared/standard.ts";

export const THEMES = ["System", "Light", "Dark"] as const;
export type ThemeChoice = (typeof THEMES)[number];

/** The themes: the plain ones, then the flags (palette/palettes.json). */
export const PALETTES: readonly PaletteId[] = ids;

/** Whose map is drawn: those the site draws (`maps` in site.json), the first being the one it opens with. */
export type BaseMap = MapMaker;
export const BASES: readonly BaseMap[] = site.maps;

export const VIEWS: readonly MapView[] = ["Explore", "Drive", "Transit", "Satellite"];
export const AVOIDS: readonly Avoid[] = ["Tolls", "Motorways", "Ferries"];

export interface Settings {
	theme: ThemeChoice;
	/** The colors of the app: those of the site until others are chosen. */
	palette: PaletteId;
	units: Units;
	avoid: Avoid[];
	base: BaseMap;
	view: MapView;
	buildings: boolean;
	/** Up close, the map shows the places of HERE, TomTom and Esri that Mapbox does not know. */
	places: boolean;
	/** AccuWeather's weather on the map, for what it looks at, and where a way ends. Off: it is asked nothing by itself. */
	weather: boolean;
	mode: TravelMode;
	technical: boolean;
	/** Empty: that of the browser. */
	language: "" | "fr" | "en";
	/** What the owner's car runs on, for the CO₂ of a drive. */
	car: Car;
}

const DEFAULTS: Settings = { theme: "System", palette: site.theme as PaletteId, units: "Metric", avoid: [], base: BASES[0] ?? "Mapbox", view: "Explore", buildings: true, places: true, weather: true, mode: "Drive", technical: true, language: "", car: "Combustion" };
const KEY = "settings";

/** What was kept, as far as it makes sense: the rest is as at the first day. */
function load(): Settings {
	let kept: Partial<Record<keyof Settings, unknown>> = {};
	try {
		kept = JSON.parse(localStorage.getItem(KEY) ?? "{}") ?? {};
	} catch {
		// Not ours: as at the first day.
	}
	const one = <T>(value: unknown, among: readonly T[], otherwise: T): T => (among.includes(value as T) ? (value as T) : otherwise);
	const yes = (value: unknown, otherwise: boolean) => (typeof value === "boolean" ? value : otherwise);
	return {
		theme: one(kept.theme, THEMES, DEFAULTS.theme),
		palette: one(kept.palette, PALETTES, DEFAULTS.palette),
		units: one(kept.units, ["Metric", "Imperial"] as const, DEFAULTS.units),
		avoid: Array.isArray(kept.avoid) ? AVOIDS.filter((a) => (kept.avoid as unknown[]).includes(a)) : [],
		base: one(kept.base, BASES, DEFAULTS.base),
		view: one(kept.view, VIEWS, DEFAULTS.view),
		buildings: yes(kept.buildings, DEFAULTS.buildings),
		places: yes(kept.places, DEFAULTS.places),
		weather: yes(kept.weather, DEFAULTS.weather),
		mode: one(kept.mode, MODES, DEFAULTS.mode),
		technical: yes(kept.technical, DEFAULTS.technical),
		language: one(kept.language, ["", "fr", "en"] as const, DEFAULTS.language),
		car: one(kept.car, CARS, DEFAULTS.car),
	};
}

const [settings, set] = createSignal<Settings>(load());
export { settings };

export function changeSettings(change: Partial<Settings>): void {
	const next = { ...settings(), ...change };
	set(next);
	localStorage.setItem(KEY, JSON.stringify(next));
	// The page that asks for the password takes its colors from here (open/login.ts).
	localStorage.setItem("theme", next.theme);
}
