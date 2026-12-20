import type { Told } from "./core/alerts.ts";
import type { LatLon } from "./core/latlon.ts";
import type { Rental } from "./core/rentals.ts";
import type { Category, Found, Kind, Service, Suggestion } from "./core/place.ts";
import { type By, SERVICES } from "./core/place.ts";
import type { Departure, Incident, Leg, Route, TravelMode } from "./core/route.ts";
import type { Outlook, WeatherDay, WeatherHour, WeatherNow, WeatherPlace } from "./core/weather.ts";
import type { Timing } from "./data/directions.ts";
import type { PointInfo, Profile, Reach } from "./data/ground.ts";
import type { Failure } from "./data/http.ts";
import type { PlaceExtras } from "./data/places.ts";
import type { SearchResult } from "./data/repository.ts";
import { type Critic, CRITICS, type Opinion, type Review } from "./data/reviews.ts";
import { BUSY, type Load, observed, valueOf } from "./state/observed.ts";
import type { Role } from "./state/places.ts";

/** How much of the card shows: its head, half the screen, or all of it. */
export const DETENTS = ["Peek", "Half", "Full"] as const;
export type Detent = (typeof DETENTS)[number];

/** The departures of one stop, line by line. */
export interface Board {
	stop: string;
	position: LatLon;
	stopId: string | null;
	lines: LineBoard[];
}

export interface LineBoard {
	line: string | null;
	kind: Kind | null;
	color: string | null;
	textColor: string | null;
	headsign: string | null;
	next: Departure[];
	/** What its network says of it. */
	told: Told[];
}

/** What a search is for: a place to see, an end of a route, or the place of home or work. */
export type Purpose = { for: "find" } | { for: "stop"; directions: DirectionsPanel; index: number } | { for: "keep"; role: Role };
export const FIND: Purpose = { for: "find" };

export type Query = { text: string } | { category: Category };

/** An end of a route or a stop on it. Without a position: where the person is. */
export interface RouteStop {
	name: string | null;
	position: LatLon | null;
	kind: Kind;
}
export const HERE: RouteStop = { name: null, position: null, kind: "Place" };

/*
 * What the card shows. Each panel holds its own state, so that going back finds it as it was left.
 */

export type HomePanel = ReturnType<typeof homePanel>;
export const homePanel = () =>
	observed({
		type: "home" as const,
		detent: "Half" as Detent,
		board: null as Load<Board | null> | null,
		/** When the board was answered. */
		asked: null as number | null,
		/** Seconds to each kept place, by its id. */
		times: {} as Record<string, number>,
		/** The shared vehicles around, and when they were answered. */
		rentals: null as Load<Rental[]> | null,
		rentalsAsked: null as number | null,
	});

export type SearchPanel = ReturnType<typeof searchPanel>;
export const searchPanel = (purpose: Purpose) =>
	observed({ type: "search" as const, detent: "Full" as Detent, purpose, text: "", suggestions: [] as Suggestion[], busy: false, failure: null as Failure | null });

export type ResultsPanel = ReturnType<typeof resultsPanel>;
export const resultsPanel = (query: Query, purpose: Purpose) =>
	observed({
		type: "results" as const,
		detent: "Half" as Detent,
		query,
		purpose,
		result: null as SearchResult | null,
		openNow: false,
		/** The map was moved since: the same search can be asked for here. */
		moved: false,
	});

export type PlacePanel = ReturnType<typeof placePanel>;
export const placePanel = (found: Found, { pinned = false, nameless = false } = {}) =>
	observed({
		type: "place" as const,
		detent: "Half" as Detent,
		/** A point of the map rather than a place. */
		pinned,
		/** A fountain, a bench: called what it is. */
		nameless,
		found,
		/** The other services are being asked about it; those that have answered. */
		checking: true,
		heard: [] as Service[],
		extras: null as PlaceExtras | null,
		elevation: null as number | null,
		/** For a point rather than a place: what is at and around it. */
		info: null as PointInfo | null,
		/** How long it takes to get there, and how: on foot when it is near, else the way last used. */
		eta: null as { mode: TravelMode; seconds: number } | null,
		failure: null as Failure | null,
		/** What the visitors of each review site think, and what they wrote. A site that does not cover the place is absent. */
		opinions: {} as Partial<Record<Critic, Load<Opinion | null>>>,
		reviews: {} as Partial<Record<Critic, Review[]>>,
		/** The sites that could not be read, and why. */
		unread: {} as Partial<Record<Critic, Failure>>,
	});

export const opinionsOf = (p: PlacePanel): Opinion[] => CRITICS.flatMap((c) => valueOf(p.opinions[c]) ?? []);

/** One rating for all the sites, each weighing as much as it has visitors; and how many they are. */
export function ratingOf(p: PlacePanel): { rating: number; count: number } | null {
	const rated = opinionsOf(p).filter((o) => o.rating !== null && o.count > 0);
	const count = rated.reduce((n, o) => n + o.count, 0);
	return count === 0 ? null : { rating: rated.reduce((sum, o) => sum + o.rating! * o.count, 0) / count, count };
}

/** Who says what about a place. */
export type SourcesPanel = ReturnType<typeof sourcesPanel>;
export const sourcesPanel = (place: PlacePanel) => observed({ type: "sources" as const, detent: "Full" as Detent, place });

export type StopPanel = ReturnType<typeof stopPanel>;
export const stopPanel = (name: string, position: LatLon, stopId: string | null, kind: Kind) =>
	observed({ type: "stop" as const, detent: "Half" as Detent, name, position, stopId, kind, departures: BUSY as Load<Departure[]>, asked: null as number | null });

/** What the network says of a line. */
export type AlertsPanel = ReturnType<typeof alertsPanel>;
export const alertsPanel = (line: string | null, kind: Kind | null, color: string | null, textColor: string | null, told: Told[]) =>
	observed({ type: "alerts" as const, detent: "Half" as Detent, line, kind, color, textColor, told });

/** One vehicle's run, stop by stop. */
export type RunPanel = ReturnType<typeof runPanel>;
export const runPanel = (departure: Departure) => observed({ type: "run" as const, detent: "Half" as Detent, departure, run: BUSY as Load<Leg>, asked: null as number | null });

export interface DirectionsPanel {
	readonly type: "directions";
	readonly detent: Detent;
	/** Origin, stops, destination. One still to be chosen is null. */
	stops: (RouteStop | null)[];
	mode: TravelMode;
	timing: Timing;
	routes: Partial<Record<TravelMode, Load<Route[]>>>;
	/** When each way of travelling was answered. */
	asked: Partial<Record<TravelMode, number>>;
	chosen: number;
	profile: { route: Route; profile: Profile | null } | null;
	/** What AccuWeather forecasts where the way looked at ends. Like the hills: null without an answer. */
	skies: Skies | null;
}
export const directionsPanel = (stops: (RouteStop | null)[], mode: TravelMode): DirectionsPanel =>
	observed<DirectionsPanel>({ type: "directions", detent: "Half", stops, mode, timing: { when: "now" }, routes: {}, asked: {}, chosen: 0, profile: null, skies: null });

export const shownRoutes = (p: DirectionsPanel): Route[] => valueOf(p.routes[p.mode]) ?? [];
export const chosenRoute = (p: DirectionsPanel): Route | null => shownRoutes(p)[p.chosen] ?? null;
export const isReady = (p: DirectionsPanel): boolean => p.stops.length >= 2 && p.stops.every((s) => s !== null);

export type StepsPanel = ReturnType<typeof stepsPanel>;
export const stepsPanel = (directions: DirectionsPanel) => observed({ type: "steps" as const, detent: "Half" as Detent, directions });

export type IncidentPanel = ReturnType<typeof incidentPanel>;
export const incidentPanel = (incident: Incident) => observed({ type: "incident" as const, detent: "Half" as Detent, incident });

/** Where the person is, with all that is known of it. It follows them. */
export type HerePanel = ReturnType<typeof herePanel>;
export const herePanel = () =>
	observed({
		type: "here" as const,
		detent: "Half" as Detent,
		/** The point the rest is about: the person moves on while the services answer. */
		at: null as LatLon | null,
		found: null as Found | null,
		info: null as PointInfo | null,
		failure: null as Failure | null,
		/** On the road the surroundings change too fast to be told. */
		looking: true,
		asked: 0,
	});

/** Where the person's phone is, as it tells it. */
export type PhonePanel = ReturnType<typeof phonePanel>;
export const phonePanel = () => observed({ type: "phone" as const, detent: "Half" as Detent });

export type SavedPanel = ReturnType<typeof savedPanel>;
export const savedPanel = () => observed({ type: "saved" as const, detent: "Full" as Detent });
export type MapPanel = ReturnType<typeof mapPanel>;
export const mapPanel = () => observed({ type: "map" as const, detent: "Half" as Detent });
export type SettingsPanel = ReturnType<typeof settingsPanel>;
export const settingsPanel = () => observed({ type: "settings" as const, detent: "Full" as Detent });

/** What the server counts for each service. */
export interface Used {
	product: string;
	source: string;
	used: number;
	cap: number | null;
	once: boolean;
}
export type UsagePanel = ReturnType<typeof usagePanel>;
export const usagePanel = () => observed({ type: "usage" as const, detent: "Full" as Detent, used: BUSY as Load<Used[]> });

export interface Device {
	id: string;
	name: string;
	createdAt: number;
	lastUsedAt: number | null;
}
export interface Browser {
	id: string;
	agent: string;
	createdAt: number;
	lastUsedAt: number;
	current: boolean;
}
/** What the password opened: the linked phones, and the browsers. */
/** This browser and a phone, on a site that knows nobody (state/pairing.ts). */
export type PairingPanel = ReturnType<typeof pairingPanel>;
export const pairingPanel = () => observed({ type: "pairing" as const, detent: "Full" as Detent });

export type DevicesPanel = ReturnType<typeof devicesPanel>;
export const devicesPanel = () => observed({ type: "devices" as const, detent: "Full" as Detent, devices: BUSY as Load<Device[]>, browsers: BUSY as Load<Browser[]> });

/** How far one gets from a point in a given time. [name] is null from where the person is. */
export type ReachPanel = ReturnType<typeof reachPanel>;
export const reachPanel = (from: LatLon, name: string | null, mode: TravelMode) =>
	observed({ type: "reach" as const, detent: "Half" as Detent, from, name, mode, minutes: 30, reach: BUSY as Load<Reach> });

/** Measuring on the map, point by point. */
export type MeasurePanel = ReturnType<typeof measurePanel>;
export const measurePanel = (first: LatLon) => observed({ type: "measure" as const, detent: "Half" as Detent, points: [first], profile: null as Profile | null });

/** The shared bikes, scooters and cars around a point, the nearest first. */
export type RentalsPanel = ReturnType<typeof rentalsPanel>;
export const rentalsPanel = (around: LatLon) => observed({ type: "rentals" as const, detent: "Half" as Detent, around, rentals: BUSY as Load<Rental[]>, asked: null as number | null });

/** A station, or vehicles left in the street. */
export type RentalPanel = ReturnType<typeof rentalPanel>;
export const rentalPanel = (rental: Rental, asked: number | null) => observed({ type: "rental" as const, detent: "Half" as Detent, rental, asked });

/** A place's weather at a glance: where AccuWeather says it is, and what it observes there. */
export interface Glance {
	place: WeatherPlace;
	now: WeatherNow;
}

/** The forecast of the place at [at]: its hours, and its days when the hours do not reach far enough. */
export interface Skies {
	place: WeatherPlace;
	at: LatLon;
	hours: WeatherHour[];
	days: WeatherDay[];
}

/** The weather of a point, from AccuWeather: now, hour by hour, day by day. Each part comes and fails by itself. */
export type WeatherPanel = ReturnType<typeof weatherPanel>;
export const weatherPanel = (at: LatLon) =>
	observed({
		type: "weather" as const,
		detent: "Half" as Detent,
		at,
		place: BUSY as Load<WeatherPlace>,
		now: BUSY as Load<WeatherNow>,
		hours: BUSY as Load<WeatherHour[]>,
		days: BUSY as Load<Outlook>,
		/** When it was last asked. */
		asked: 0,
	});

/** What a trip emits, way by way, and how it is counted. */
export type EmissionsPanel = ReturnType<typeof emissionsPanel>;
export const emissionsPanel = (directions: DirectionsPanel) => observed({ type: "emissions" as const, detent: "Half" as Detent, directions });

/** What a tool of the assistant found, shown as the app shows it everywhere else. */
export type Finding =
	| { kind: "places"; list: Found[] }
	| { kind: "routes"; list: Route[]; from: RouteStop; to: RouteStop; mode: TravelMode }
	| { kind: "lines"; board: Board }
	| { kind: "rentals"; list: Rental[] }
	| { kind: "phone" }
	/** The weather of a place, shown under AccuWeather's logo: the assistant is told that it is shown, never what it is. */
	| { kind: "sky"; at: LatLon; glance: Glance };

/** The assistant's words, written while they come. */
export type AnswerSaid = ReturnType<typeof answerSaid>;
export const answerSaid = () => observed({ kind: "answer" as const, text: "" });

/** A tool of the app the assistant used: what it asked, and what came of it. */
export type UseSaid = ReturnType<typeof useSaid>;
export const useSaid = (tool: string, label: string, asked: string) =>
	observed({ kind: "use" as const, tool, label, /** What was asked, as the person may read it. */ asked, done: false, told: null as string | null, failure: null as Failure | null, shown: null as Finding | null });

/** One thing said in a conversation with the assistant. */
export type Said = { readonly kind: "question"; readonly text: string } | AnswerSaid | UseSaid | { readonly kind: "problem"; readonly failure: Failure };

/** A conversation with the assistant, Grok: the person asks, it uses the app's tools, and the map shows what it found. */
export type AskPanel = ReturnType<typeof askPanel>;
export const askPanel = () =>
	observed({
		type: "ask" as const,
		detent: "Full" as Detent,
		said: [] as Said[],
		text: "",
		busy: false,
		/** The places of the last search, for `#n` and the pins; the last routes, vehicles and reach, on the map. */
		places: [] as Found[],
		routes: [] as Route[],
		rentals: [] as Rental[],
		reach: null as Reach | null,
	});

export type Panel =
	| HomePanel | SearchPanel | ResultsPanel | PlacePanel | SourcesPanel | StopPanel | RunPanel | AlertsPanel | DirectionsPanel | StepsPanel | IncidentPanel | HerePanel | PhonePanel
	| SavedPanel | MapPanel | SettingsPanel | UsagePanel | DevicesPanel | PairingPanel | ReachPanel | MeasurePanel | RentalsPanel | RentalPanel | EmissionsPanel | AskPanel | WeatherPanel;

export const ALL_SERVICES: Service[] = [...SERVICES];
