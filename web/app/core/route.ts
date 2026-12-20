import type { Alert, Told } from "./alerts.ts";
import type { LatLon } from "./latlon.ts";
import type { Kind, Service } from "./place.ts";

export const MODES = ["Drive", "Transit", "Walk", "Cycle"] as const;
export type TravelMode = (typeof MODES)[number];

/** Who computed a route. */
export type Router = "Mapbox" | "Here" | "TomTom" | "Esri" | "Valhalla" | "Transitous";
export const routerLabel: Record<Router, string> = { Mapbox: "Mapbox", Here: "HERE", TomTom: "TomTom", Esri: "Esri", Valhalla: "Valhalla", Transitous: "Transitous" };
export const routerService = (r: Router): Service | null => (r === "Valhalla" || r === "Transitous" ? null : r);

/** A maneuver in Mapbox's words (`turn` + `slight left`), which the other routers are translated to. */
export interface Maneuver {
	type: string;
	modifier?: string | null;
	exit?: number | null;
}

/** A lane before a maneuver. [use] is the indication to follow in it, null when the lane does not serve the route. */
export interface Lane {
	indications: string[];
	use: string | null;
}

export interface Step {
	instruction: string;
	maneuver: Maneuver;
	distanceM: number;
	durationS: number;
	/** Where the maneuver is. */
	at: LatLon;
	/** The road the maneuver leads onto. */
	road?: string | null;
	/** What the signs say there, or the direction, when the service gives it. */
	sign?: string | null;
	/** `ferry`, `pushing bike`… when it is not the mode of the route. */
	travel?: string | null;
	/** The lanes just before the maneuver that starts this step. */
	lanes?: Lane[];
}

/** A value holding between two points of a route's line. */
export interface Span<T> {
	from: number;
	to: number;
	value: T;
}

export type Congestion = "Unknown" | "Low" | "Moderate" | "Heavy" | "Severe";

export interface Toll {
	amount: number;
	currency: string;
}

export interface Incident {
	at: LatLon;
	kind: string;
	text: string;
	delayS?: number | null;
	line: LatLon[];
	road?: string | null;
	/** Epoch milliseconds. */
	until?: number | null;
}

/** What a service says of a way: how long, and how far. */
export interface Eta {
	router: Router;
	durationS: number;
	distanceM: number;
}

export interface Route {
	mode: TravelMode;
	router: Router;
	distanceM: number;
	durationS: number;
	summary: string;
	geometry: LatLon[];
	steps: Step[];
	/** How long it usually takes at this hour. */
	typicalS?: number | null;
	/** Public transport: the walks and rides, in order. */
	legs: Leg[];
	departure?: number | null;
	arrival?: number | null;
	congestion: Span<Congestion>[];
	/** Speed limits, in km/h. */
	limits: Span<number>[];
	hasToll: boolean;
	hasFerry: boolean;
	toll?: Toll | null;
	incidents: Incident[];
	notices: string[];
	/** By bike, the way that keeps to cycle paths and small streets, rather than the quickest. */
	quiet?: boolean;
	/** Every service that gives this same way, its own first, with how long and how far each says it is. */
	said?: Eta[];
}

export const transfers = (r: Route): number => Math.max(0, r.legs.filter((l) => !isWalk(l)).length - 1);

/** When one would arrive, leaving now where the route has no timetable. */
export const arrivalAt = (r: Route, now: number): number => r.arrival ?? now + r.durationS * 1000;

/** Stretches of equal value along a line, from one value per segment. */
export function spans<T>(values: T[]): Span<T>[] {
	const out: Span<T>[] = [];
	let start = 0;
	for (let i = 1; i <= values.length; i++) {
		if (i === values.length || values[i] !== values[start]) {
			out.push({ from: start, to: i, value: values[start]! });
			start = i;
		}
	}
	return out;
}

// ----- public transport -----

export interface StopVisit {
	name: string;
	position: LatLon;
	stopId: string | null;
	/** Expected time, real-time when there is any. Epoch milliseconds. */
	time: number | null;
	scheduled: number | null;
	platform: string | null;
}

/** One part of a public transport trip: a walk or a ride. */
export interface Leg {
	/** MOTIS's mode: WALK, BUS, TRAM, SUBWAY… */
	mode: string;
	line: string | null;
	headsign: string | null;
	agency: string | null;
	from: StopVisit;
	to: StopVisit;
	departure: number;
	arrival: number;
	scheduledDeparture: number | null;
	realtime: boolean;
	cancelled: boolean;
	/** Stops between boarding and leaving. */
	stops: StopVisit[];
	distanceM: number | null;
	color: string | null;
	textColor: string | null;
	geometry: LatLon[];
	tripId: string | null;
	/** What its network says of it, what changes the ride first. */
	told: Told[];
}

export const isWalk = (l: Leg): boolean => l.mode === "WALK" || l.mode === "FOOT";
export const legSeconds = (l: Leg): number => Math.max(0, (l.arrival - l.departure) / 1000);

export interface Departure {
	stop: StopVisit;
	mode: string;
	line: string | null;
	headsign: string | null;
	time: number;
	scheduled: number | null;
	realtime: boolean;
	cancelled: boolean;
	color: string | null;
	textColor: string | null;
	agency: string | null;
	tripId: string | null;
	/** What its network says of the line and of the stop. */
	alerts: Alert[];
}

/** Minutes late, negative when early; null without real-time data. */
export const delayOf = (realtime: boolean, expected: number, scheduled: number | null): number | null => (realtime && scheduled !== null ? Math.trunc((expected - scheduled) / 60_000) : null);
export const legDelay = (l: Leg): number | null => delayOf(l.realtime, l.departure, l.scheduledDeparture);
export const departureDelay = (d: Departure): number | null => delayOf(d.realtime, d.time, d.scheduled);

/** The kind of vehicle behind a MOTIS mode; null for walks and what has no icon of its own. */
export function transitKind(mode: string): Kind | null {
	switch (mode) {
		case "BUS": case "COACH": case "ODM": case "FLEX": case "RIDE_SHARING":
			return "Bus";
		case "TRAM": case "CABLE_CAR": case "AERIAL_LIFT": case "FUNICULAR": case "AREAL_LIFT":
			return "Tram";
		case "SUBWAY": case "METRO":
			return "Metro";
		case "RAIL": case "REGIONAL_RAIL": case "REGIONAL_FAST_RAIL": case "LONG_DISTANCE": case "NIGHT_RAIL": case "HIGHSPEED_RAIL": case "SUBURBAN":
			return "Rail";
		case "FERRY":
			return "Ferry";
		case "AIRPLANE":
			return "Airport";
		default:
			return null;
	}
}
