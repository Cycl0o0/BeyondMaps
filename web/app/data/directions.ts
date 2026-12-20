import { between, length as lengthOf, project, quick } from "../core/geodesy.ts";
import { at, type LatLon, latLon, lonLat } from "../core/latlon.ts";
import { decode, decodeFlexible } from "../core/polyline.ts";
import { type Congestion, type Eta, type Incident, isWalk, type Lane, type Leg, type Maneuver, type Route, type Router, type Span, spans, type Step, type StopVisit, type Toll, type TravelMode } from "../core/route.ts";
import { calm, folded } from "../core/text.ts";
import { attempt, type Failure, json, pace, type Query, type Result, ServiceError } from "./http.ts";
import { bool, instant, int, type Json, list, num, pair, some, str, total } from "./json.ts";
import { checked } from "./places.ts";
import { color, type Transitous, type TransitWords, trip } from "./transit.ts";

export type Avoid = "Tolls" | "Motorways" | "Ferries";
export type Timing = { when: "now" } | { when: "depart" | "arrive"; at: number };

export interface RouteRequest {
	/** Origin, stops, destination. */
	stops: LatLon[];
	mode: TravelMode;
	avoid: Avoid[];
	timing: Timing;
	alternatives: boolean;
	language: string;
	imperial: boolean;
	/** By bike: away from the cars, on cycle paths and small streets, even a little longer. */
	quiet?: boolean;
}

const iso = (ms: number) => new Date(ms).toISOString();
const departAt = (r: RouteRequest) => (r.timing.when === "depart" ? r.timing.at : null);
const arriveBy = (r: RouteRequest) => (r.timing.when === "arrive" ? r.timing.at : null);
const signalOf = (signal?: AbortSignal) => (signal ? { signal } : {});

// ----- Mapbox Directions v5: the routes the app drives with, with traffic, lanes and limits -----

async function mapboxRoutes(r: RouteRequest, signal?: AbortSignal): Promise<Route[]> {
	// Only the profile without live traffic can work back from a time of arrival.
	const driving = r.mode === "Drive";
	const profile = driving ? (arriveBy(r) !== null ? "driving" : "driving-traffic") : r.mode === "Walk" ? "walking" : "cycling";
	const exclude = r.avoid.flatMap((a) => (a === "Ferries" ? ["ferry"] : !driving ? [] : a === "Tolls" ? ["toll"] : ["motorway"]));
	const minute = (ms: number | null) => (ms === null || !driving ? null : `${iso(ms).slice(0, 16)}Z`);
	const answer = await json("Mapbox", "mapbox", `directions/v5/mapbox/${profile}/${r.stops.map(lonLat).join(";")}`, {
		query: {
			alternatives: r.alternatives && r.stops.length === 2,
			geometries: "polyline6",
			overview: "full",
			steps: true,
			banner_instructions: true,
			roundabout_exits: true,
			language: r.language,
			annotations: profile === "driving-traffic" ? "congestion_numeric,maxspeed,closure,duration,distance" : driving ? "maxspeed,duration,distance" : "duration,distance",
			exclude: exclude.join(",") || null,
			depart_at: minute(departAt(r)),
			arrive_by: minute(arriveBy(r)),
		},
		...signalOf(signal),
	});
	return parseMapbox(answer, r.mode);
}

export function parseMapbox(answer: Json, mode: TravelMode): Route[] {
	const code = str(answer?.code);
	if (code === "NoRoute" || code === "NoSegment") throw new ServiceError("NotFound", "Mapbox", code);
	if (code !== "Ok") throw new ServiceError("BadRequest", "Mapbox", str(answer?.message) ?? code);
	const routes = some(list(answer.routes).map((route) => mapboxRoute(route, mode)));
	if (routes.length === 0) throw new ServiceError("NotFound", "Mapbox");
	return routes;
}

function mapboxRoute(r: Json, mode: TravelMode): Route | null {
	const line = typeof r?.geometry === "string" ? decode(r.geometry, 6) : some(list(r?.geometry?.coordinates).map(pair));
	const distanceM = num(r?.distance);
	const durationS = num(r?.duration);
	if (line.length < 2 || distanceM === null || durationS === null) return null;
	const legs = list(r.legs);
	const steps: Step[] = [];
	legs.forEach((leg, legIndex) => {
		const raws = list(leg?.steps);
		raws.forEach((s, i) => {
			const maneuver = s?.maneuver;
			const where = pair(maneuver?.location);
			if (!where) return;
			// The banner about this maneuver is shown while travelling the step before it.
			const banners = list(raws[i - 1]?.bannerInstructions);
			const banner = banners.at(-1);
			const towards = str(s.destinations);
			steps.push({
				instruction: str(maneuver.instruction) ?? "",
				maneuver: { type: str(maneuver.type) ?? "continue", modifier: str(maneuver.modifier), exit: int(maneuver.exit) },
				distanceM: num(s.distance) ?? 0,
				durationS: num(s.duration) ?? 0,
				at: where,
				road: str(banner?.primary?.text) ?? (some([str(s.ref), str(s.name)]).join(" ") || null),
				sign: str(banner?.secondary?.text) ?? (towards ? towards.slice(towards.includes(": ") ? towards.indexOf(": ") + 2 : 0).split(", ").slice(0, 2).join(", ") : null),
				travel: str(s.mode),
				lanes: lanes(banners, s),
			});
		});
		// The arrival at a stop on the way is followed by a departure from it.
		const last = steps.at(-1);
		if (legIndex < legs.length - 1 && last?.maneuver.type === "arrive") last.maneuver = { type: "arrive", modifier: "stop" };
	});
	const annotations = legs.map((l) => l?.annotation);
	const congestion = annotations.flatMap((a) => list(a?.congestion_numeric)).map((v) => level(num(v)));
	const limits = annotations
		.flatMap((a) => list(a?.maxspeed))
		.map((m) => {
			const speed = num(m?.speed);
			return speed === null ? null : str(m?.unit) === "mph" ? speed * 1.609344 : speed;
		});
	const intersections = legs.flatMap((l) => list(l?.steps)).flatMap((s) => list(s?.intersections));
	// Positions of incidents are counted from the start of their leg.
	let offset = 0;
	const incidents = legs.flatMap((leg) => {
		const start = offset;
		offset += list(leg?.annotation?.distance).length;
		return some(list(leg?.incidents).map((i) => incident(i, line, start)));
	});
	return {
		mode,
		router: "Mapbox",
		distanceM,
		durationS,
		typicalS: num(r.duration_typical),
		summary: some(legs.map((l) => str(l?.summary))).join(" / "),
		geometry: line,
		steps,
		legs: [],
		congestion: congestion.length === line.length - 1 ? spans(congestion) : [],
		limits: limits.length === line.length - 1 ? spans(limits).filter((s): s is Span<number> => s.value !== null) : [],
		hasToll: intersections.some((i) => i?.toll_collection !== undefined || list(i?.classes).includes("toll")),
		hasFerry: steps.some((s) => s.travel === "ferry"),
		incidents,
		notices: [],
	};
}

function lanes(banners: Json[], step: Json): Lane[] {
	const drawn = banners.findLast((b) => list(b?.sub?.components).some((c) => str(c?.type) === "lane"));
	if (drawn) {
		return list(drawn.sub.components)
			.filter((c) => str(c?.type) === "lane")
			.map((c) => {
				const directions = some(list(c.directions).map(str));
				return { indications: directions, use: bool(c.active) ? (str(c.active_direction) ?? directions[0] ?? null) : null };
			});
	}
	const own = list(step?.intersections?.[0]?.lanes);
	// Lanes that all lead the same way say nothing.
	if (own.length < 2 || own.every((l) => bool(l?.valid))) return [];
	return own.map((l) => ({ indications: some(list(l?.indications).map(str)), use: bool(l?.valid) ? str(l?.valid_indication) : null }));
}

const level = (v: number | null): Congestion => (v === null ? "Unknown" : v < 40 ? "Low" : v < 60 ? "Moderate" : v < 80 ? "Heavy" : "Severe");

function incident(i: Json, line: LatLon[], offset: number): Incident | null {
	const start = int(i?.geometry_index_start);
	const end = int(i?.geometry_index_end);
	if (start === null || end === null) return null;
	const from = offset + start;
	const where = line[from];
	if (!where) return null;
	return { at: where, kind: str(i.type) ?? "miscellaneous", text: str(i.description) ?? str(i.long_description) ?? "", line: line.slice(from, Math.min(line.length, Math.max(from + 1, offset + end + 1))), road: str(i.affected_road_names?.[0]), until: instant(i.end_time) };
}

// ----- HERE Routing v8: routes when Mapbox has none, a second opinion on the time, and tolls and limits along a line -----

function hereQuery(r: RouteRequest): Query {
	return {
		transportMode: r.mode === "Drive" ? "car" : r.mode === "Walk" ? "pedestrian" : "bicycle",
		origin: latLon(r.stops[0]!),
		destination: latLon(r.stops.at(-1)!),
		via: r.stops.slice(1, -1).map(latLon),
		departureTime: departAt(r) === null ? null : iso(departAt(r)!),
		arrivalTime: arriveBy(r) === null ? null : iso(arriveBy(r)!),
		"avoid[features]": r.avoid.map((a) => (a === "Tolls" ? "tollRoad" : a === "Motorways" ? "controlledAccessHighway" : "ferry")).join(",") || null,
		lang: r.language,
		units: r.imperial ? "imperial" : "metric",
	};
}

async function hereRoutes(r: RouteRequest, signal?: AbortSignal): Promise<Route[]> {
	const drive = r.mode === "Drive";
	const answer = await json("HERE", "here", "routes", {
		query: {
			...hereQuery(r),
			return: `polyline,summary,actions,instructions,turnByTurnActions,typicalDuration${drive ? ",tolls" : ""}`,
			spans: drive ? "maxSpeed" : null,
			"tolls[summaries]": drive ? "total" : null,
			currency: drive ? "EUR" : null,
			alternatives: r.alternatives && r.stops.length === 2 ? 2 : null,
		},
		...signalOf(signal),
	});
	return parseHere(answer, r.mode);
}

/** The price of the tolls and the speed limits along a line another service computed. */
async function hereAlong(line: LatLon[], signal?: AbortSignal): Promise<{ toll: Toll | null; limits: Span<number>[] }> {
	const answer = await json("HERE", "here", "import", {
		query: { transportMode: "car", return: "polyline,summary,tolls", "tolls[summaries]": "total", spans: "maxSpeed", currency: "EUR" },
		body: { trace: thin(line).map((p) => ({ lat: p.lat, lng: p.lon })) },
		...signalOf(signal),
	});
	const sections = list(answer?.routes?.[0]?.sections);
	return { toll: tollOf(sections), limits: limitsOn(sections, line) };
}

/** HERE takes long lines, but not endless ones: straight stretches need few points. */
export function thin(line: LatLon[], max = 3_000): LatLon[] {
	if (line.length <= max) return line;
	const step = line.length / (max - 1);
	return [...Array.from({ length: max - 1 }, (_, i) => line[Math.trunc(i * step)]!), line.at(-1)!];
}

function tollOf(sections: Json[]): Toll | null {
	const totals = sections.map((s) => s?.summary?.tolls?.total).filter((t) => t);
	const amount = total(totals.map((t) => num(t.value) ?? 0));
	return amount > 0 ? { amount, currency: str(totals[0].currency) ?? "EUR" } : null;
}

const flexible = (text: string | null): LatLon[] => {
	if (!text) return [];
	try {
		return decodeFlexible(text);
	} catch {
		return [];
	}
};

/** HERE's limits, put on [line]: each stretch of it takes the limit of the nearest point of HERE's own line. */
function limitsOn(sections: Json[], line: LatLon[]): Span<number>[] {
	const points: LatLon[] = [];
	const values: (number | null)[] = [];
	for (const section of sections) {
		const own = flexible(str(section?.polyline));
		const parts = list(section?.spans);
		parts.forEach((span, i) => {
			const to = Math.min(own.length, int(parts[i + 1]?.offset) ?? own.length);
			const limit = num(span?.maxSpeed);
			for (let k = int(span?.offset) ?? 0; k < to; k++) {
				points.push(own[k]!);
				values.push(limit === null ? null : limit * 3.6);
			}
		});
	}
	if (points.length < 2) return [];
	let cursor = 0;
	const onLine = line.slice(0, -1).map((a, i) => {
		const middle = between(a, line[i + 1]!, 0.5);
		// Both lines run the same way: the search goes on from the last match.
		let best = cursor;
		let bestOff = Number.POSITIVE_INFINITY;
		let ahead = 0;
		for (let k = cursor; k < points.length - 1 && ahead < 2_000; k++) {
			const off = project(middle, points[k]!, points[k + 1]!)[1];
			if (off < bestOff) {
				bestOff = off;
				best = k;
			}
			ahead += quick(points[k]!, points[k + 1]!);
		}
		if (bestOff >= 30) return null;
		cursor = best;
		return values[best] ?? null;
	});
	return spans(onLine).flatMap((s) => (s.value === null ? [] : [{ from: s.from, to: s.to, value: Math.round(s.value) }]));
}

export function parseHere(answer: Json, mode: TravelMode): Route[] {
	const routes = some(list(answer?.routes).map((r) => hereRoute(r, mode)));
	if (routes.length === 0) throw new ServiceError("NotFound", "HERE", str(answer?.notices?.[0]?.title));
	return routes;
}

function hereRoute(r: Json, mode: TravelMode): Route | null {
	const sections = list(r?.sections);
	const line: LatLon[] = [];
	const steps: Step[] = [];
	const limits: Span<number>[] = [];
	const roads = new Map<string, number>();
	for (const [index, section] of sections.entries()) {
		const own = flexible(str(section?.polyline));
		if (own.length === 0) return null;
		const turns = list(section.turnByTurnActions);
		for (const a of list(section.actions)) {
			const action = str(a?.action);
			// The arrival of a section that is not the last is told by the next departure.
			if (!action || (action === "arrive" && index < sections.length - 1)) continue;
			const here = Math.min(own.length - 1, Math.max(0, int(a.offset) ?? 0));
			const length = num(a.length) ?? 0;
			const next = turns.find((t) => int(t?.offset) === int(a.offset) && str(t?.action) === action)?.nextRoad;
			steps.push({
				instruction: withoutDistance(str(a.instruction) ?? "", length),
				maneuver: hereManeuver(action, str(a.direction), str(a.severity), int(a.exit)),
				distanceM: length,
				durationS: num(a.duration) ?? 0,
				at: own[here]!,
				road: some([str(next?.number?.[0]?.value), str(next?.name?.[0]?.value)]).join(" ") || null,
				sign: some(list(next?.toward).map((t) => str(t?.value))).slice(0, 2).join(", ") || null,
			});
		}
		for (const t of turns) {
			const road = str(t?.nextRoad?.number?.[0]?.value) ?? str(t?.nextRoad?.name?.[0]?.value);
			if (road) roads.set(road, (roads.get(road) ?? 0) + (num(t.length) ?? 0));
		}
		const last = line.at(-1);
		const base = last && last.lat === own[0]!.lat && last.lon === own[0]!.lon ? line.length - 1 : line.length;
		const parts = list(section.spans);
		parts.forEach((s, i) => {
			const value = num(s?.maxSpeed);
			if (value !== null) limits.push({ from: base + (int(s.offset) ?? 0), to: base + (int(parts[i + 1]?.offset) ?? own.length - 1), value: Math.round(value * 3.6) });
		});
		for (const p of base === line.length ? own : own.slice(1)) line.push(p);
	}
	if (line.length < 2 || steps.length === 0) return null;
	const toll = tollOf(sections);
	const typical = some(sections.map((s) => num(s?.summary?.typicalDuration)));
	return {
		mode,
		router: "Here",
		distanceM: total(sections.map((s) => num(s?.summary?.length) ?? 0)),
		durationS: total(sections.map((s) => num(s?.summary?.duration) ?? 0)),
		typicalS: typical.length === sections.length ? total(typical) : null,
		summary: longest(roads),
		geometry: line,
		steps,
		legs: [],
		congestion: [],
		limits,
		hasToll: toll !== null,
		hasFerry: sections.some((s) => str(s?.transport?.mode) === "ferry"),
		toll,
		incidents: [],
		notices: [...new Set(some(sections.flatMap((s) => list(s?.notices)).map((n) => str(n?.title))))],
	};
}

/** The two roads the most distance is covered on, in the order travelled. */
export function longest(roads: Map<string, number>): string {
	const kept = new Set([...roads].sort((a, b) => b[1] - a[1]).slice(0, 2).map(([road]) => road));
	return [...roads.keys()].filter((road) => kept.has(road)).join(", ");
}

/** HERE ends its instructions with how far to go ("… Go for 208 m."), which the app shows apart. */
function withoutDistance(text: string, length: number): string {
	const cut = text.lastIndexOf(". ");
	return length > 0 && cut > 0 && /\d/.test(text.slice(cut)) ? text.slice(0, cut + 1) : text;
}

function hereManeuver(action: string, direction: string | null, severity: string | null, exit: number | null): Maneuver {
	const side = direction === "left" || direction === "right" ? direction : null;
	const turn = side === null ? "straight" : severity === "light" ? `slight ${side}` : severity === "heavy" ? `sharp ${side}` : side;
	const slight = side ? `slight ${side}` : "straight";
	switch (action) {
		case "depart": case "arrive":
			return { type: action };
		case "turn":
			return { type: "turn", modifier: turn };
		case "uTurn":
			return { type: "turn", modifier: "uturn" };
		case "keep":
			return { type: "fork", modifier: slight };
		case "ramp": case "enterHighway":
			return { type: "on ramp", modifier: slight };
		case "exit":
			return { type: "off ramp", modifier: slight };
		case "roundaboutEnter": case "roundaboutPass":
			return { type: "roundabout", modifier: turn, exit };
		case "roundaboutExit":
			return { type: "exit roundabout", modifier: turn, exit };
		default:
			return { type: "continue", modifier: "straight" };
	}
}

// ----- TomTom: its Routing API of before Orbis, which also goes on foot and by bike; by car, with the traffic of the moment -----

async function tomtomRoutes(r: RouteRequest, signal?: AbortSignal): Promise<Route[]> {
	if (r.mode === "Transit") throw new ServiceError("BadRequest", "TomTom");
	const drive = r.mode === "Drive";
	const answer = await json("TomTom", "tomtom", `routing/1/calculateRoute/${r.stops.map(latLon).join(":")}/json`, {
		query: {
			travelMode: drive ? "car" : r.mode === "Walk" ? "pedestrian" : "bicycle",
			instructionsType: "text",
			language: r.language.startsWith("fr") ? "fr-FR" : "en-GB",
			routeRepresentation: "polyline",
			maxAlternatives: r.alternatives && r.stops.length === 2 ? 2 : null,
			traffic: drive,
			computeTravelTimeFor: drive ? "all" : null,
			departAt: departAt(r) === null ? null : iso(departAt(r)!),
			arriveAt: arriveBy(r) === null ? null : iso(arriveBy(r)!),
			avoid: r.avoid.map((a) => (a === "Tolls" ? "tollRoads" : a === "Motorways" ? "motorways" : "ferries")),
			sectionType: drive ? ["tollRoad", "ferry"] : [],
		},
		...signalOf(signal),
	});
	return parseTomTom(answer, r.mode);
}

export function parseTomTom(answer: Json, mode: TravelMode): Route[] {
	const routes = some(list(answer?.routes).map((r) => tomtomRoute(r, mode)));
	if (routes.length === 0) throw new ServiceError("NotFound", "TomTom");
	return routes;
}

function tomtomRoute(r: Json, mode: TravelMode): Route | null {
	const line: LatLon[] = [];
	for (const leg of list(r?.legs)) {
		const points = some(list(leg?.points).map((p) => at(num(p?.latitude), num(p?.longitude))));
		const last = line.at(-1);
		const first = points[0];
		line.push(...(last && first && last.lat === first.lat && last.lon === first.lon ? points.slice(1) : points));
	}
	if (line.length < 2) return null;
	const summary = r?.summary;
	const length = num(summary?.lengthInMeters) ?? lengthOf(line);
	const total = num(summary?.travelTimeInSeconds);
	if (total === null) return null;
	const instructions = list(r?.guidance?.instructions);
	const roads = new Map<string, number>();
	const steps: Step[] = [];
	instructions.forEach((ins, i) => {
		const next = instructions[i + 1];
		const index = int(ins?.pointIndex);
		const where = index !== null ? line[Math.min(Math.max(index, 0), line.length - 1)]! : at(num(ins?.point?.latitude), num(ins?.point?.longitude));
		if (!where) return;
		const distanceM = Math.max(0, (num(next?.routeOffsetInMeters) ?? length) - (num(ins?.routeOffsetInMeters) ?? 0));
		const durationS = Math.max(0, (num(next?.travelTimeInSeconds) ?? total) - (num(ins?.travelTimeInSeconds) ?? 0));
		const road = str(ins?.street);
		if (road) roads.set(road, (roads.get(road) ?? 0) + distanceM);
		steps.push({ instruction: str(ins?.message) ?? "", maneuver: tomtomManeuver(str(ins?.maneuver), int(ins?.roundaboutExitNumber)), distanceM, durationS, at: where, road, sign: str(ins?.signpostText) });
	});
	if (steps.length === 0) return null;
	const sections = some(list(r?.sections).map((s) => str(s?.sectionType)));
	return {
		mode, router: "TomTom", distanceM: length, durationS: total, typicalS: num(summary?.historicTrafficTravelTimeInSeconds), summary: longest(roads),
		geometry: line, steps, legs: [], congestion: [], limits: [], hasToll: sections.includes("TOLL_ROAD"), hasFerry: sections.includes("FERRY"), incidents: [], notices: [],
	};
}

/** TomTom's maneuvers in Mapbox's words (TomTomRouting.maneuver). */
function tomtomManeuver(code: string | null, exit: number | null): Maneuver {
	const turns: Record<string, [string, string | null]> = {
		DEPART: ["depart", null], ARRIVE: ["arrive", null], ARRIVE_LEFT: ["arrive", null], ARRIVE_RIGHT: ["arrive", null], WAYPOINT_LEFT: ["arrive", null], WAYPOINT_RIGHT: ["arrive", null], WAYPOINT_REACHED: ["arrive", null],
		TURN_LEFT: ["turn", "left"], TURN_RIGHT: ["turn", "right"], BEAR_LEFT: ["turn", "slight left"], BEAR_RIGHT: ["turn", "slight right"], SHARP_LEFT: ["turn", "sharp left"], SHARP_RIGHT: ["turn", "sharp right"],
		KEEP_LEFT: ["fork", "slight left"], KEEP_RIGHT: ["fork", "slight right"], MAKE_UTURN: ["turn", "uturn"], TRY_MAKE_UTURN: ["turn", "uturn"],
		ENTER_MOTORWAY: ["on ramp", "straight"], ENTER_FREEWAY: ["on ramp", "straight"], ENTER_HIGHWAY: ["on ramp", "straight"], ENTRANCE_RAMP: ["on ramp", "straight"],
		TAKE_EXIT: ["off ramp", "slight right"], MOTORWAY_EXIT_RIGHT: ["off ramp", "slight right"], MOTORWAY_EXIT_LEFT: ["off ramp", "slight left"],
		ROUNDABOUT_CROSS: ["roundabout", "straight"], ROUNDABOUT_RIGHT: ["roundabout", "right"], ROUNDABOUT_LEFT: ["roundabout", "left"], ROUNDABOUT_BACK: ["roundabout", "uturn"],
	};
	const [type, modifier] = turns[code ?? ""] ?? ["continue", "straight"];
	return { type, modifier, exit: type === "roundabout" ? exit : null };
}

// ----- Esri's routes (World Route): by car with the traffic of the moment, and on foot; it has none by bike -----

/** Its way of walking, as `retrieveTravelModes` gives it: it is only taken whole (EsriRouting.WALKING). */
const WALKING = {
	attributeParameterValues: [
		{ attributeName: "WalkTime", parameterName: "Walking Speed (km/h)", value: 5 },
		{ attributeName: "Avoid Private Roads", parameterName: "Restriction Usage", value: "AVOID_MEDIUM" },
		{ attributeName: "Avoid Roads Unsuitable for Pedestrians", parameterName: "Restriction Usage", value: "AVOID_HIGH" },
		{ attributeName: "Preferred for Pedestrians", parameterName: "Restriction Usage", value: "PREFER_LOW" },
		{ attributeName: "Walking", parameterName: "Restriction Usage", value: "PROHIBITED" },
	],
	description: "Follows paths and roads that allow pedestrian traffic and finds solutions that optimize travel time. The walking speed is set to 5 kilometers per hour.",
	distanceAttributeName: "Kilometers",
	id: "caFAgoThrvUpkFBW",
	impedanceAttributeName: "WalkTime",
	name: "Walking Time",
	restrictionAttributeNames: ["Avoid Private Roads", "Avoid Roads Unsuitable for Pedestrians", "Preferred for Pedestrians", "Walking"],
	simplificationTolerance: 2,
	simplificationToleranceUnits: "esriMeters",
	timeAttributeName: "WalkTime",
	type: "WALK",
	useHierarchy: true,
	uturnAtJunctions: "esriNFSBAllowBacktrack",
};

async function esriRoutes(r: RouteRequest, signal?: AbortSignal): Promise<Route[]> {
	// Its roads to avoid come with those of its way of travelling, which would have to be given whole: it is left out.
	if (r.mode === "Cycle" || r.mode === "Transit" || r.avoid.length > 0) throw new ServiceError("BadRequest", "Esri");
	const french = r.language.startsWith("fr");
	const name = (i: number) => (i === 0 ? (french ? "votre départ" : "your start") : i === r.stops.length - 1 ? (french ? "votre destination" : "your destination") : french ? `l'étape ${i}` : `stop ${i}`);
	const answer = checked(
		await json("Esri", "esri", "solve", {
			query: {
				f: "json",
				// Named, or its directions say "Location 2".
				stops: JSON.stringify({ features: r.stops.map((p, i) => ({ geometry: { x: p.lon, y: p.lat }, attributes: { Name: name(i) } })) }),
				returnDirections: true,
				returnRoutes: true,
				returnStops: false,
				outputLines: "esriNAOutputLineTrueShape",
				outSR: 4326,
				directionsLanguage: french ? "fr" : "en",
				directionsLengthUnits: "esriNAUKilometers",
				directionsOutputType: "esriDOTComplete",
				startTime: departAt(r) ?? "now",
				travelMode: r.mode === "Walk" ? JSON.stringify(WALKING) : null,
			},
			...signalOf(signal),
		}),
	);
	return parseEsri(answer, r.mode);
}

/** The road a direction leads onto: « … sur Rue de la Gare », « … onto Main Street ». */
const ESRI_ROAD = /(?:\bsur|\bonto|\bon) ((?:[^ ,]+ ?){1,6}?)(?:$|,| pour | to | toward| vers )/;

export function parseEsri(answer: Json, mode: TravelMode): Route[] {
	const feature = answer?.routes?.features?.[0];
	const line: LatLon[] = [];
	for (const path of list(feature?.geometry?.paths)) for (const p of list(path)) {
		const point = at(num(p?.[1]), num(p?.[0]));
		const last = line.at(-1);
		if (point && !(last && last.lat === point.lat && last.lon === point.lon)) line.push(point);
	}
	if (line.length < 2) throw new ServiceError("NotFound", "Esri");
	const attributes = feature?.attributes;
	const minutes = num(attributes?.Total_TravelTime) || num(attributes?.Total_WalkTime);
	if (!minutes) throw new ServiceError("NotFound", "Esri");
	// Each direction starts where the length of those before it ends, along the line.
	const along = [0];
	for (let i = 1; i < line.length; i++) along.push(along[i - 1]! + quick(line[i - 1]!, line[i]!));
	let done = 0;
	let cursor = 0;
	const roads = new Map<string, number>();
	const features = list(answer?.directions?.[0]?.features);
	const departs = str(features[0]?.attributes?.maneuverType) === "esriDMTDepart";
	const steps: Step[] = [];
	features.forEach((f, i) => {
		const a = f?.attributes;
		const type = str(a?.maneuverType);
		const meters = (num(a?.length) ?? 0) * 1000;
		while (cursor < line.length - 1 && along[cursor + 1]! <= done) cursor++;
		const where = line[cursor]!;
		done += meters;
		// Its first direction only says where it starts; the next one says which way to go.
		if (type === "esriDMTDepart" && meters === 0 && i < features.length - 1) return;
		const text = str(a?.text) ?? "";
		const road = ESRI_ROAD.exec(text)?.[1]?.trim();
		if (road) roads.set(road, (roads.get(road) ?? 0) + meters);
		steps.push({ instruction: text, maneuver: i === 1 && departs ? { type: "depart" } : esriManeuver(type), distanceM: meters, durationS: (num(a?.time) ?? 0) * 60, at: where });
	});
	return [{
		mode, router: "Esri", distanceM: (num(attributes?.Total_Kilometers) ?? 0) * 1000, durationS: minutes * 60, summary: longest(roads), geometry: line, steps,
		legs: [], congestion: [], limits: [], hasToll: false, hasFerry: features.some((f) => str(f?.attributes?.maneuverType) === "esriDMTFerry"), incidents: [], notices: [],
	}];
}

/** Esri's maneuvers in Mapbox's words (EsriRouting.maneuver). */
function esriManeuver(type: string | null): Maneuver {
	const turns: Record<string, [string, string | null]> = {
		esriDMTDepart: ["depart", null], esriDMTStop: ["arrive", null],
		esriDMTTurnLeft: ["turn", "left"], esriDMTTurnLeftLeft: ["turn", "left"], esriDMTTurnLeftRight: ["turn", "left"],
		esriDMTTurnRight: ["turn", "right"], esriDMTTurnRightRight: ["turn", "right"], esriDMTTurnRightLeft: ["turn", "right"],
		esriDMTBearLeft: ["turn", "slight left"], esriDMTBearRight: ["turn", "slight right"], esriDMTSharpLeft: ["turn", "sharp left"], esriDMTSharpRight: ["turn", "sharp right"],
		esriDMTUTurn: ["turn", "uturn"], esriDMTForkLeft: ["fork", "slight left"], esriDMTForkRight: ["fork", "slight right"], esriDMTForkCenter: ["fork", "straight"],
		esriDMTRoundabout: ["roundabout", "straight"], esriDMTHighwayMerge: ["merge", "slight left"],
		esriDMTHighwayExit: ["off ramp", "slight right"], esriDMTRampRight: ["off ramp", "slight right"], esriDMTRampLeft: ["off ramp", "slight left"],
	};
	const [name, modifier] = turns[type ?? ""] ?? ["continue", "straight"];
	return { type: name, modifier };
}

// ----- HERE's public transport (Public Transit API v8), beside Transitous's -----

async function hereTransit(r: RouteRequest, words: TransitWords, signal?: AbortSignal): Promise<Route[]> {
	const answer = await json("HERE", "here", "transit", {
		query: {
			origin: latLon(r.stops[0]!),
			destination: latLon(r.stops.at(-1)!),
			return: "polyline,travelSummary,intermediate",
			lang: r.language,
			alternatives: 3,
			departureTime: departAt(r) === null ? null : iso(departAt(r)!),
			arrivalTime: arriveBy(r) === null ? null : iso(arriveBy(r)!),
		},
		...signalOf(signal),
	});
	return parseHereTransit(answer, words);
}

export function parseHereTransit(answer: Json, words: TransitWords): Route[] {
	const routes = some(list(answer?.routes).map((r) => hereTrip(r, words)));
	if (routes.length === 0) throw new ServiceError("NotFound", "HERE", str(answer?.notices?.[0]?.title) ?? undefined);
	return routes;
}

/** HERE's modes in MOTIS's words, which the app knows. */
const HERE_MODES: Record<string, string> = {
	pedestrian: "WALK", highSpeedTrain: "HIGHSPEED_RAIL", intercityTrain: "LONG_DISTANCE", interRegionalTrain: "REGIONAL_FAST_RAIL", regionalTrain: "REGIONAL_RAIL",
	cityTrain: "SUBURBAN", subway: "SUBWAY", monorail: "SUBWAY", lightRail: "TRAM", bus: "BUS", privateBus: "BUS", busRapid: "BUS", ferry: "FERRY",
	aerial: "AERIAL_LIFT", inclined: "FUNICULAR", flight: "AIRPLANE",
};

function hereTrip(r: Json, words: TransitWords): Route | null {
	const sections = list(r?.sections);
	const legs = sections.map((s, i) => hereLeg(s, i === 0, i === sections.length - 1, words));
	if (legs.length === 0 || legs.some((l) => l === null)) return null;
	const all = legs as Leg[];
	// A walk alone is no trip by public transport.
	if (all.every(isWalk)) return null;
	return trip(all, "Here", (all.at(-1)!.arrival - all[0]!.departure) / 1000, words);
}

function hereLeg(s: Json, first: boolean, last: boolean, words: TransitWords): Leg | null {
	const transport = s?.transport;
	const mode = str(s?.type) === "pedestrian" ? "WALK" : (HERE_MODES[str(transport?.mode) ?? ""] ?? "BUS");
	const from = hereVisit(s?.departure, first ? words.start : null);
	const to = hereVisit(s?.arrival, last ? words.destination : null);
	if (!from?.time || !to?.time) return null;
	const geometry = (() => {
		const text = str(s?.polyline);
		try {
			return text ? decodeFlexible(text) : [];
		} catch {
			return [];
		}
	})();
	return {
		mode,
		line: str(transport?.shortName) ?? str(transport?.name),
		headsign: str(transport?.headsign) === null ? null : calm(str(transport?.headsign)!),
		agency: str(s?.agency?.name),
		from,
		to,
		departure: from.time,
		arrival: to.time,
		scheduledDeparture: from.scheduled,
		realtime: num(s?.departure?.delay) !== null,
		cancelled: false,
		stops: some(list(s?.intermediateStops).map((i) => hereVisit(i?.departure, null))),
		distanceM: num(s?.travelSummary?.length),
		color: color(transport?.color),
		textColor: color(transport?.textColor),
		geometry: geometry.length > 1 ? geometry : [from.position, to.position],
		tripId: null,
		told: [],
	};
}

/** Where a ride or a walk starts or ends: a stop, or the start and the end of the trip, which HERE leaves unnamed. */
function hereVisit(e: Json, end: string | null): StopVisit | null {
	const place = e?.place;
	const position = at(num(place?.location?.lat), num(place?.location?.lng));
	const name = str(place?.name) ?? end;
	if (!position || !name) return null;
	const time = instant(e?.time);
	const delay = num(e?.delay);
	// A delay is given only with real-time data: the timetable's time is what is left without it.
	return { name, position, stopId: str(place?.id), time, scheduled: delay !== null && time !== null ? time - delay * 1000 : time, platform: str(place?.platform) };
}

// ----- Valhalla, on OpenStreetMap data and without a key: the last resort, on a community server asked sparingly -----

const valhallaPace = pace(2_000);

async function valhallaRoutes(r: RouteRequest, signal?: AbortSignal): Promise<Route[]> {
	await valhallaPace();
	const auto = { ...(r.avoid.includes("Tolls") ? { use_tolls: 0 } : {}), ...(r.avoid.includes("Motorways") ? { use_highways: 0 } : {}), ...(r.avoid.includes("Ferries") ? { use_ferry: 0 } : {}) };
	try {
		const answer = await json("Valhalla", "valhalla", "route", {
			body: {
				locations: r.stops.map((p) => ({ lat: p.lat, lon: p.lon })),
				costing: r.mode === "Drive" ? "auto" : r.mode === "Walk" ? "pedestrian" : "bicycle",
				...(r.mode === "Drive" && r.avoid.length > 0 ? { costing_options: { auto } } : {}),
				// Quiet: as far from the roads as Valhalla goes, a little away from the hills and from bad surfaces.
				...(r.mode === "Cycle" && r.quiet ? { costing_options: { bicycle: { bicycle_type: "Hybrid", use_roads: 0.05, use_living_streets: 0.9, use_hills: 0.4, avoid_bad_surfaces: 0.4 } } } : {}),
				units: r.imperial ? "miles" : "kilometers",
				language: r.language,
				...(r.alternatives && !r.quiet && r.stops.length === 2 ? { alternates: 2 } : {}),
			},
			...signalOf(signal),
		});
		return parseValhalla(answer, r.mode).map((route) => (r.quiet ? { ...route, quiet: true } : route));
	} catch (error) {
		// No road near a point, or no way between them, comes as a refused request.
		throw error instanceof ServiceError && error.failure === "BadRequest" ? new ServiceError("NotFound", "Valhalla", error.message) : error;
	}
}

export function parseValhalla(answer: Json, mode: TravelMode): Route[] {
	const routes = some([answer?.trip, ...list(answer?.alternates).map((a) => a?.trip)].map((trip) => valhallaRoute(trip, mode)));
	if (routes.length === 0) throw new ServiceError("BadAnswer", "Valhalla");
	return routes;
}

function valhallaRoute(trip: Json, mode: TravelMode): Route | null {
	const unit = str(trip?.units) === "miles" ? 1_609.344 : 1_000;
	const line: LatLon[] = [];
	const steps: Step[] = [];
	const roads = new Map<string, number>();
	for (const leg of list(trip?.legs)) {
		const own = decode(str(leg?.shape) ?? "", 6);
		if (own.length === 0) return null;
		for (const m of list(leg.maneuvers)) {
			const length = (num(m?.length) ?? 0) * unit;
			const road = str(m?.street_names?.[0]);
			if (road) roads.set(road, (roads.get(road) ?? 0) + length);
			const type = int(m?.type) ?? 0;
			steps.push({
				instruction: str(m?.instruction) ?? "",
				maneuver: valhallaManeuver(type, int(m?.roundabout_exit_count)),
				distanceM: length,
				durationS: num(m?.time) ?? 0,
				at: own[Math.min(own.length - 1, Math.max(0, int(m?.begin_shape_index) ?? 0))]!,
				road,
				sign: some(list(m?.sign?.exit_toward_elements).map((e) => str(e?.text))).slice(0, 2).join(", ") || null,
				travel: type === 28 || type === 29 ? "ferry" : null,
			});
		}
		const last = line.at(-1);
		for (const p of last && last.lat === own[0]!.lat && last.lon === own[0]!.lon ? own.slice(1) : own) line.push(p);
	}
	const length = num(trip?.summary?.length);
	const time = num(trip?.summary?.time);
	if (line.length < 2 || steps.length === 0 || length === null || time === null) return null;
	return { mode, router: "Valhalla", distanceM: length * unit, durationS: time, summary: longest(roads), geometry: line, steps, legs: [], congestion: [], limits: [], hasToll: bool(trip.summary.has_toll), hasFerry: bool(trip.summary.has_ferry), incidents: [], notices: [] };
}

const VALHALLA: Record<number, [string, string?]> = {
	1: ["depart"], 2: ["depart"], 3: ["depart"], 4: ["arrive"], 5: ["arrive"], 6: ["arrive"],
	9: ["turn", "slight right"], 10: ["turn", "right"], 11: ["turn", "sharp right"], 12: ["turn", "uturn"], 13: ["turn", "uturn"], 14: ["turn", "sharp left"], 15: ["turn", "left"], 16: ["turn", "slight left"],
	17: ["on ramp", "straight"], 18: ["on ramp", "slight right"], 19: ["on ramp", "slight left"], 20: ["off ramp", "slight right"], 21: ["off ramp", "slight left"],
	23: ["fork", "slight right"], 24: ["fork", "slight left"], 25: ["merge", "straight"], 37: ["merge", "slight right"], 38: ["merge", "slight left"], 26: ["roundabout", "straight"], 27: ["exit roundabout", "straight"],
};

function valhallaManeuver(type: number, exit: number | null): Maneuver {
	const [name, modifier] = VALHALLA[type] ?? ["continue", "straight"];
	return { type: name, modifier: modifier ?? null, exit: type === 26 || type === 27 ? exit : null };
}

// ----- every service's routes, the same way once; or, where one answer is enough, the first service's -----

const LIMIT_MS = 14_000;
/** How long the first answer waits for the others before it is shown. */
const GRACE_MS = 700;
/** At most so many ways: the services' alternatives mostly go the same way. */
const MOST = 6;
/** The order the services' routes go first in: Mapbox's carries the traffic. */
const ORDER: Router[] = ["Transitous", "Mapbox", "Here", "TomTom", "Esri", "Valhalla"];

/** Who is asked for a way: a router, or Valhalla asked for the quiet way by bike. */
export interface Source {
	router: Router;
	quiet?: boolean;
}

const apart = (r: RouteRequest): boolean => !(r.stops.length === 2 && quick(r.stops[0]!, r.stops[1]!) < 5);

/** The quickest first; for public transport, the one there first, or that leaves the latest to be there by a time. */
function arranged(found: Route[], r: RouteRequest): Route[] {
	const out = [...found];
	if (r.mode !== "Transit") out.sort((a, b) => a.durationS - b.durationS);
	else if (r.timing.when === "arrive") out.sort((a, b) => (b.departure ?? 0) - (a.departure ?? 0));
	else out.sort((a, b) => (a.arrival ?? 0) - (b.arrival ?? 0) || (b.departure ?? 0) - (a.departure ?? 0));
	return out;
}

const eta = (r: Route): Eta => ({ router: r.router, durationS: r.durationS, distanceM: r.distanceM });

/**
 * The routes of all [answers] as one list (RouteRepository.merge): the same way once, as the service that goes first gives
 * it, with how long and how far each service that gives it says it is. By bike, the quiet way comes after, at the pace of
 * the quickest, when it is not one of the others and not much longer; when it is one of them, that one is the quiet way.
 */
export function mergeRoutes(answers: readonly [Source, Route[]][], r: RouteRequest): Route[] {
	const ways: Route[] = [];
	const quiet: Route[] = [];
	for (const [source, routes] of [...answers].sort((a, b) => ORDER.indexOf(a[0].router) - ORDER.indexOf(b[0].router))) {
		if (source.quiet) {
			quiet.push(...routes);
			continue;
		}
		for (const route of routes) {
			const i = ways.findIndex((w) => sameWay(w, route));
			if (i < 0) ways.push({ ...route, said: [eta(route)] });
			else if (!(ways[i]!.said ?? []).some((e) => e.router === route.router)) ways[i] = { ...ways[i]!, said: [...(ways[i]!.said ?? []), eta(route)] };
		}
	}
	const sorted = arranged(ways, r).slice(0, MOST);
	const quickest = sorted.reduce<Route | null>((a, b) => (a === null || b.durationS < a.durationS ? b : a), null);
	for (const q of quiet) {
		const i = sorted.findIndex((w) => sameWay(w, q));
		if (i >= 0) {
			sorted[i] = { ...sorted[i]!, quiet: true };
			continue;
		}
		// Valhalla rides faster than the others: at the pace of the quickest, the two can be compared.
		const way = quickest ? { ...q, durationS: (q.distanceM * quickest.durationS) / Math.max(1, quickest.distanceM) } : q;
		if (!quickest || way.durationS <= quickest.durationS * 1.4 + 300) sorted.push({ ...way, quiet: true, said: [eta(way)] });
	}
	return sorted;
}

/**
 * Whether two routes go the same way (RouteRepository.same): by public transport, the same rides at about the same times;
 * else, of about the same length, each along the other nearly all the way.
 */
export function sameWay(a: Route, b: Route): boolean {
	if (a.mode !== b.mode) return false;
	if (a.mode === "Transit") {
		const rides = (r: Route) => r.legs.filter((l) => !isWalk(l)).map((l) => folded(l.line ?? "").replaceAll(" ", "")).join("|");
		return rides(a) === rides(b) && Math.abs((a.departure ?? 0) - (b.departure ?? 0)) <= 180_000 && Math.abs((a.arrival ?? 0) - (b.arrival ?? 0)) <= 300_000;
	}
	if (Math.abs(a.distanceM - b.distanceM) > Math.max(300, 0.15 * Math.max(a.distanceM, b.distanceM))) return false;
	return along(a.geometry, b.geometry) > 0.8 && along(b.geometry, a.geometry) > 0.8;
}

/**
 * How much of [way] runs along [line], within 30 m: 1 when they are the same way. Both run the same way, so each point is
 * looked for first a little after the last one found; it gives up once too much of [way] is elsewhere.
 */
function along(way: LatLon[], line: LatLon[]): number {
	if (line.length < 2 || way.length === 0) return 0;
	const step = Math.max(1, Math.floor(way.length / 120));
	const points: LatLon[] = [];
	for (let i = 0; i < way.length; i += step) points.push(way[i]!);
	const allowed = Math.floor(points.length / 4);
	const near = (p: LatLon, k: number) => project(p, line[k - 1]!, line[k]!)[1] < 30;
	let missed = 0;
	let cursor = 1;
	for (const p of points) {
		let found = -1;
		for (let k = Math.max(1, cursor - 20); k <= Math.min(line.length - 1, cursor + 80) && found < 0; k++) if (near(p, k)) found = k;
		for (let k = 1; k < line.length && found < 0; k++) if (near(p, k)) found = k;
		if (found >= 0) cursor = found;
		else if (++missed > allowed) return 0;
	}
	return 1 - missed / points.length;
}

export class RouteRepository {
	constructor(
		private readonly transit: Transitous,
		private readonly words: TransitWords,
	) {}

	/** The routes of the first service that has some: for a single time, quick and cheap. */
	async routes(r: RouteRequest): Promise<Result<Route[]>> {
		if (!apart(r)) return { ok: false, failure: "NotFound" };
		const chain = r.mode === "Transit" ? [(s: AbortSignal) => this.transit.plan(r, s)] : [(s: AbortSignal) => mapboxRoutes(r, s), (s: AbortSignal) => hereRoutes(r, s), (s: AbortSignal) => valhallaRoutes(r, s)];
		let first: Failure | null = null;
		for (const ask of chain) {
			const answer = await attempt(LIMIT_MS, ask);
			if (answer.ok && answer.value.length > 0) return { ok: true, value: arranged(answer.value, r) };
			if (first === null || first === "NoKey") first = answer.ok ? "NotFound" : answer.failure;
		}
		return { ok: false, failure: first ?? "NotFound" };
	}

	/** What each service is asked for [r]: all those that go its way. */
	private sources(r: RouteRequest): [Source, (s: AbortSignal) => Promise<Route[]>][] {
		if (r.mode === "Transit") return [[{ router: "Transitous" }, (s) => this.transit.plan(r, s)], [{ router: "Here" }, (s) => hereTransit(r, this.words, s)]];
		return [
			[{ router: "Mapbox" }, (s) => mapboxRoutes(r, s)],
			[{ router: "Here" }, (s) => hereRoutes(r, s)],
			[{ router: "TomTom" }, (s) => tomtomRoutes(r, s)],
			// Esri has no way by bike, and takes its roads to avoid only with those of its way of travelling.
			...(r.mode !== "Cycle" && r.avoid.length === 0 ? [[{ router: "Esri" }, (s: AbortSignal) => esriRoutes(r, s)] as [Source, (s: AbortSignal) => Promise<Route[]>]] : []),
			[{ router: "Valhalla" }, (s) => valhallaRoutes(r, s)],
			// By bike, the way that keeps to cycle paths and small streets; asked once, as Valhalla is a community server.
			...(r.mode === "Cycle" && r.stops.length === 2
				? [[{ router: "Valhalla", quiet: true }, async (s: AbortSignal) => (await valhallaRoutes({ ...r, quiet: true, alternatives: false }, s)).slice(0, 1)] as [Source, (s: AbortSignal) => Promise<Route[]>]]
				: []),
		];
	}

	/**
	 * Every service's routes for [r], as they come (RouteRepository.all): [told] gets each time the whole list, the same way
	 * once. The first answer waits a moment for the others, so that the list does not change at once under the finger. The
	 * answer is the last list, or why there is none.
	 */
	async all(r: RouteRequest, told: (routes: Route[]) => void, signal?: AbortSignal): Promise<Result<Route[]>> {
		if (!apart(r)) return { ok: false, failure: "NotFound" };
		const answers: [Source, Route[]][] = [];
		let failure: Failure | null = null;
		let shown = false;
		let timer: ReturnType<typeof setTimeout> | undefined;
		const tell = () => {
			if (signal?.aborted) return;
			shown = true;
			told(mergeRoutes(answers, r));
		};
		await Promise.all(
			this.sources(r).map(async ([source, ask]) => {
				const answer = await attempt(LIMIT_MS, (own) => ask(signal ? AbortSignal.any([signal, own]) : own));
				if (answer.ok && answer.value.length > 0) {
					answers.push([source, answer.value]);
					if (shown) tell();
					else timer ??= setTimeout(tell, GRACE_MS);
				} else if (failure === null || failure === "NoKey") failure = answer.ok ? "NotFound" : answer.failure;
			}),
		);
		clearTimeout(timer);
		if (answers.length === 0) return { ok: false, failure: failure ?? "NotFound" };
		const all = mergeRoutes(answers, r);
		if (!shown) tell();
		return { ok: true, value: all };
	}

	/** A drive with the price of its tolls, and the speed limits its own service did not know. */
	async complete(route: Route): Promise<Route> {
		if (route.mode !== "Drive" || !route.hasToll || route.toll) return route;
		const along = await attempt(LIMIT_MS, (s) => hereAlong(route.geometry, s));
		return along.ok ? { ...route, toll: along.value.toll ?? null, limits: route.limits.length > 0 ? route.limits : along.value.limits } : route;
	}
}

