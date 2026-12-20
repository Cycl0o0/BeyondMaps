import { length } from "./geodesy.ts";
import type { Route } from "./route.ts";

/**
 * The greenhouse gases of a way, in grams of CO₂ equivalent, as ADEME's Impact CO2 counts them (core/Emissions.kt):
 * what the vehicle burns and what its energy cost upstream, without making the vehicle; per traveller, and for a car
 * with only its driver. The figures are the comparator's of December 2026, per kilometre.
 */

/** What the owner's car runs on. */
export type Car = "Combustion" | "Electric";
export const CARS: readonly Car[] = ["Combustion", "Electric"];

/** ADEME's "voiture thermique" (a mid-sized diesel) and "voiture électrique". */
export const carGrams = (car: Car): number => (car === "Electric" ? 19.343 : 176.894);

/** Per traveller and kilometre, for a mode of MOTIS; null where ADEME has no figure, as for ferries. */
export function modeGrams(mode: string): number | null {
	switch (mode) {
		case "WALK":
		case "FOOT":
		case "BIKE":
		case "BICYCLE":
			return 0;
		case "TRAM":
		case "CABLE_CAR":
		case "AERIAL_LIFT":
		case "AREAL_LIFT":
		case "FUNICULAR":
			return 3.8;
		case "SUBWAY":
		case "METRO":
			return 4.2;
		// City buses: ADEME's bus, which burns fuel; an electric one is ten times less.
		case "BUS":
		case "ODM":
		case "FLEX":
			return 113.5;
		case "COACH":
			return 33.14;
		case "SUBURBAN":
			return 6.6;
		case "RAIL":
		case "REGIONAL_RAIL":
		case "REGIONAL_FAST_RAIL":
			return 22.9;
		case "LONG_DISTANCE":
		case "NIGHT_RAIL":
			return 5.8;
		case "HIGHSPEED_RAIL":
			return 2.3;
		case "AIRPLANE":
			return 123.2;
		case "RIDE_SHARING":
			return 88.447;
		case "CAR":
			return 176.894;
		default:
			return null;
	}
}

/** The grams of a route; null when a part of it has no figure. */
export function gramsOf(route: Route, car: Car): number | null {
	if (route.mode === "Drive") return (route.distanceM / 1000) * carGrams(car);
	if (route.mode !== "Transit") return 0;
	let grams = 0;
	for (const leg of route.legs) {
		const g = modeGrams(leg.mode);
		if (g === null) return null;
		grams += (g * (leg.distanceM ?? length(leg.geometry))) / 1000;
	}
	return grams;
}

/** Driving 20 km/h slower where 130 is allowed: how far that is, the time it costs and the grams it saves. */
export interface Slower {
	meters: number;
	seconds: number;
	grams: number;
}

/** What going at 110 rather than 130 would change on a drive: a fifth of the fuel there. Null under 5 km at 130. */
export function slower(route: Route, car: Car): Slower | null {
	if (route.mode !== "Drive") return null;
	let meters = 0;
	for (const s of route.limits) if (s.value >= 125 && s.to < route.geometry.length) meters += length(route.geometry.slice(s.from, s.to + 1));
	if (meters < 5_000) return null;
	return { meters, seconds: meters / (110 / 3.6) - meters / (130 / 3.6), grams: (meters / 1000) * carGrams(car) * 0.2 };
}

/** How long a route takes from [now], waiting included; its own duration when it is for another time. */
export function total(route: Route, now: number | null): number {
	const left = now !== null && route.arrival ? (route.arrival - now) / 1000 : null;
	return left !== null && left > 0 ? left : route.durationS;
}

/** Not much longer than [than]: half as long again, and ten minutes. */
export const reasonable = (route: Route, than: Route, now: number | null): boolean => total(route, now) <= total(than, now) * 1.5 + 600;

/** Of the other ways of going, the one that emits least among those not much longer than the drive, when it saves a fifth and 100 g. */
export function greener(drive: Route, others: Route[], car: Car, now: number | null): { route: Route; grams: number } | null {
	const driving = gramsOf(drive, car);
	if (driving === null) return null;
	const fit = others
		.filter((r) => r.mode !== "Drive" && reasonable(r, drive, now))
		.map((route) => ({ route, grams: gramsOf(route, car) }))
		.filter((c): c is { route: Route; grams: number } => c.grams !== null && c.grams <= driving * 0.8 && driving - c.grams >= 100);
	fit.sort((a, b) => a.grams - b.grams || total(a.route, now) - total(b.route, now));
	return fit[0] ?? null;
}

/** The message for a drive, as the decree of 2022 had them, followed by `#SeDéplacerMoinsPolluer`. */
export type Hint = "Slower" | "Short" | "Transit" | "Share";
export const HASHTAG = "#SeDéplacerMoinsPolluer";

export function hint(drive: Route, transit: Route | null, car: Car, now: number | null): Hint {
	if (slower(drive, car)) return "Slower";
	if (drive.distanceM < 5_000) return "Short";
	if (transit && reasonable(transit, drive, now)) return "Transit";
	return "Share";
}

/** The grams of each route of a list, and which one emits clearly less than the others (-1 when none). */
export function listGrams(routes: Route[], car: Car): { grams: (number | null)[]; least: number } {
	const grams = routes.map((r) => gramsOf(r, car));
	const known = grams.filter((g): g is number => g !== null);
	if (known.length < 2) return { grams, least: -1 };
	const least = Math.min(...known);
	const most = Math.max(...known);
	return { grams, least: most - least >= Math.max(50, most * 0.1) ? grams.indexOf(least) : -1 };
}
