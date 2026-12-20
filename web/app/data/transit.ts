import { length as lengthOf, quick } from "../core/geodesy.ts";
import { at, type Bounds, inside, type LatLon, latLon } from "../core/latlon.ts";
import { decode } from "../core/polyline.ts";
import { type Departure, isWalk, type Leg, legSeconds, type Route, type Router, type Step, type StopVisit } from "../core/route.ts";
import { type Alert, plain, sortAlerts, titleOf } from "../core/alerts.ts";
import { type Fleet, type Operator, type Rental, type Ride, stationName } from "../core/rentals.ts";
import { calm, folded } from "../core/text.ts";
import type { Moving } from "../core/moving.ts";
import type { RouteRequest } from "./directions.ts";
import { json, pace, type Query } from "./http.ts";
import { bool, instant, int, type Json, list, num, some, str } from "./json.ts";

/** A stop on the map, with who stops there. */
export interface Stop {
	name: string;
	position: LatLon;
	id: string;
	modes: string[];
	importance: number;
}

/** A stop one can be at in so many minutes. */
export interface Reached {
	name: string;
	at: LatLon;
	minutes: number;
	modes: string[];
	importance: number;
}

/** The sentences of a public transport trip, in the person's language. */
export interface TransitWords {
	walkTo(place: string): string;
	take(line: string, towards: string | null, from: string): string;
	arriveAt(place: string): string;
	readonly start: string;
	readonly destination: string;
}

/**
 * Transitous (MOTIS 2): timetables and real-time data of public transport around the world, run by volunteers. Asked
 * only for what the person wants to see, a second apart.
 */
export class Transitous {
	private readonly wait = pace(1_000);

	constructor(
		private readonly language: string,
		private readonly words: TransitWords,
	) {}

	private async get(path: string, query: Query, signal?: AbortSignal): Promise<Json> {
		await this.wait();
		return json("Transitous", "transitous", path, { query: { ...query, language: this.language }, ...(signal ? { signal } : {}) });
	}

	async plan(r: RouteRequest, signal?: AbortSignal): Promise<Route[]> {
		const answer = await this.get(
			"v6/plan",
			{
				fromPlace: latLon(r.stops[0]!),
				toPlace: latLon(r.stops.at(-1)!),
				numItineraries: 6,
				time: r.timing.when === "now" ? null : new Date(r.timing.at).toISOString(),
				arriveBy: r.timing.when === "arrive" ? true : null,
				// Up to 20 minutes on foot at each end: stations are often farther than the default.
				maxPreTransitTime: 1200,
				maxPostTransitTime: 1200,
			},
			signal,
		);
		return itineraries(answer, this.words);
	}

	/** The next departures around a point. */
	async around(where: LatLon, radiusM: number, count: number, signal?: AbortSignal): Promise<Departure[]> {
		return departures(await this.get("v6/stoptimes", { center: latLon(where), radius: radiusM, n: count }, signal));
	}

	/** The next departures of a stop and of those beside it. */
	async at(stopId: string, count: number, signal?: AbortSignal): Promise<Departure[]> {
		return departures(await this.get("v6/stoptimes", { stopId, radius: 150, n: count }, signal));
	}

	/** The stops in an area, the busiest first; a stop known to several operators once. */
	async stops(area: Bounds, signal?: AbortSignal): Promise<Stop[]> {
		return stops(await this.get("v1/map/stops", { min: `${area.south.toFixed(5)},${area.west.toFixed(5)}`, max: `${area.north.toFixed(5)},${area.east.toFixed(5)}` }, signal));
	}

	/** The shared bikes, scooters and cars in an area, from the operators' own feeds. */
	async rentalsIn(area: Bounds, signal?: AbortSignal): Promise<Rental[]> {
		return rentals(await this.get("v1/rentals", { min: `${area.south.toFixed(5)},${area.west.toFixed(5)}`, max: `${area.north.toFixed(5)},${area.east.toFixed(5)}`, withZones: false }, signal));
	}

	async rentalsAround(around: LatLon, radiusM: number, signal?: AbortSignal): Promise<Rental[]> {
		return rentals(await this.get("v1/rentals", { point: latLon(around), radius: radiusM, withZones: false }, signal));
	}

	/** Every stop one can be at within [minutes], leaving now. */
	async reachable(from: LatLon, minutes: number, signal?: AbortSignal): Promise<Reached[]> {
		return reached(await this.get("v1/one-to-all", { one: latLon(from), maxTravelTime: minutes, time: new Date().toISOString() }, signal));
	}

	/**
	 * The vehicles in [area] between [from] and [until], as the bits of their runs between two stops: the map moves them on
	 * from these, and asks again only from time to time.
	 */
	async vehicles(area: Bounds, zoom: number, from: number, until: number, signal?: AbortSignal): Promise<Moving[]> {
		const answer = await this.get(
			"v6/map/trips",
			{ zoom: zoom.toFixed(1), min: `${area.south.toFixed(5)},${area.west.toFixed(5)}`, max: `${area.north.toFixed(5)},${area.east.toFixed(5)}`, startTime: second(from), endTime: second(until), precision: 5 },
			signal,
		);
		return moving(answer, area);
	}

	/** Every stop of one vehicle's run. */
	async trip(id: string, signal?: AbortSignal): Promise<Leg | null> {
		const answer = await this.get("v6/trip", { tripId: id }, signal);
		return some(list(answer?.legs).map((l) => leg(l, this.words, messages())))[0] ?? null;
	}
}

/** A moment as MOTIS reads it: to the second (given millionths of a second, it reads another day altogether). */
const second = (ms: number): string => new Date(Math.floor(ms / 1000) * 1000).toISOString().replace(".000Z", "Z");

/** The bits of runs of [answer] whose way passes in [area] (Transitous.moving): those of coaches from far away go by it. */
export function moving(answer: Json, area: Bounds): Moving[] {
	const dy = (area.north - area.south) * 0.1;
	const dx = (area.east - area.west) * 0.1;
	const wide = { south: area.south - dy, west: area.west - dx, north: area.north + dy, east: area.east + dx };
	return some(
		list(answer).map((s): Moving | null => {
			const trip = s?.trips?.[0];
			const tripId = str(trip?.tripId);
			const text = str(s?.polyline);
			let path: LatLon[] = [];
			try {
				path = text ? decode(text, 5) : [];
			} catch {
				path = [];
			}
			if (!tripId || path.length === 0 || !path.some((p) => inside(wide, p))) return null;
			const departure = instant(s?.departure);
			const arrival = instant(s?.arrival);
			if (departure === null || arrival === null) return null;
			const stop = (p: Json, time: number, scheduled: number | null): StopVisit => ({
				name: str(p?.name) ?? "", position: at(num(p?.lat), num(p?.lon)) ?? path[0]!, stopId: str(p?.parentId) ?? str(p?.stopId), time, scheduled, platform: null,
			});
			return {
				tripId,
				line: str(trip?.displayName) ?? str(trip?.routeShortName),
				mode: str(s?.mode) ?? "BUS",
				color: color(s?.routeColor),
				textColor: color(s?.routeTextColor),
				from: stop(s?.from, departure, instant(s?.scheduledDeparture)),
				to: stop(s?.to, arrival, instant(s?.scheduledArrival)),
				departure,
				arrival,
				realtime: bool(s?.realTime),
				path,
			};
		}),
	);
}

/** Reads each message once: the vehicles of a line all carry the same ones. */
export function messages(): (...from: Json[]) => Alert[] {
	const read = new Map<string, Alert | null>();
	return (...from) => {
		const out: Alert[] = [];
		for (const a of from.flatMap((e) => list(e?.alerts))) {
			const rawTitle = typeof a?.headerText === "string" ? a.headerText : "";
			const rawText = typeof a?.descriptionText === "string" ? a.descriptionText : "";
			const key = `${rawTitle}\u0000${rawText}`;
			if (!read.has(key)) {
				const head = titleOf(rawTitle);
				// Some pages begin with their own title.
				const lines = plain(rawText).split("\n");
				while (lines.length > 0 && (lines[0]!.trim() === "" || (head !== "" && titleOf(lines[0]!) === head))) lines.shift();
				const periods = list(a.impactPeriod).length > 0 ? list(a.impactPeriod) : list(a.communicationPeriod);
				const url = str(a.url);
				read.set(
					key,
					head === "" && lines.length === 0
						? null
						: {
								title: head || lines[0]!,
								text: (head === "" ? lines.slice(1) : lines).join("\n"),
								effect: str(a.effect),
								cause: str(a.cause),
								periods: periods.map((p) => ({ from: instant(p?.start), to: instant(p?.end) })),
								url: url && /^https?:\/\//.test(url) ? url : null,
							},
				);
			}
			const told = read.get(key);
			if (told && !out.includes(told)) out.push(told);
		}
		return out;
	};
}

export function itineraries(answer: Json, words: TransitWords): Route[] {
	const seen = new Set<string>();
	const read = messages();
	return some(list(answer?.itineraries).map((i) => route(i, words, read))).filter((r) => {
		const key = `${r.legs.filter((l) => !isWalk(l)).map((l) => `${l.line}@${l.departure}`).join("|")}>${r.arrival}`;
		return !seen.has(key) && seen.add(key);
	});
}

function route(i: Json, words: TransitWords, read: ReturnType<typeof messages>): Route | null {
	const legs = list(i?.legs).map((l) => leg(l, words, read));
	const durationS = num(i?.duration);
	if (legs.length === 0 || legs.some((l) => l === null) || durationS === null) return null;
	return trip(legs as Leg[], "Transitous", durationS, words);
}

/** A trip of public transport from its walks and rides, each a step, as [router] gives it. */
export function trip(all: Leg[], router: Router, durationS: number, words: TransitWords): Route {
	const line: LatLon[] = [];
	const steps: Step[] = [];
	let distanceM = 0;
	for (const l of all) {
		const meters = l.distanceM ?? lengthOf(l.geometry);
		distanceM += meters;
		steps.push({
			instruction: isWalk(l) ? words.walkTo(l.to.name) : words.take(l.line ?? "", l.headsign, l.from.name),
			maneuver: { type: isWalk(l) ? "walk" : "transit", modifier: l.mode.toLowerCase() },
			distanceM: meters,
			durationS: legSeconds(l),
			at: l.from.position,
			travel: l.mode.toLowerCase(),
		});
		const last = line.at(-1);
		const first = l.geometry[0];
		line.push(...(last && first && last.lat === first.lat && last.lon === first.lon ? l.geometry.slice(1) : l.geometry));
	}
	const end = all.at(-1)!;
	steps.push({ instruction: words.arriveAt(end.to.name), maneuver: { type: "arrive" }, distanceM: 0, durationS: 0, at: end.to.position });
	return {
		mode: "Transit",
		router,
		distanceM,
		durationS,
		summary: some(all.filter((l) => !isWalk(l)).map((l) => l.line)).join(" → "),
		geometry: line,
		steps,
		legs: all,
		departure: all[0]!.departure,
		arrival: end.arrival,
		congestion: [],
		limits: [],
		hasToll: false,
		hasFerry: false,
		incidents: [],
		notices: [],
	};
}

export function leg(l: Json, words: TransitWords, read = messages()): Leg | null {
	const mode = str(l?.mode);
	const from = visit(l?.from, false, words);
	const to = visit(l?.to, true, words);
	const departure = instant(l?.startTime);
	const arrival = instant(l?.endTime);
	if (!mode || !from || !to || departure === null || arrival === null) return null;
	const points = str(l.legGeometry?.points);
	const line = points ? decode(points, int(l.legGeometry.precision) ?? 6) : [];
	const headsign = str(l.headsign);
	const stops = some(list(l.intermediateStops).map((s) => visit(s, false, words)));
	return {
		mode,
		line: lineOf(l),
		headsign: headsign && calm(headsign),
		agency: str(l.agencyName),
		from,
		to,
		departure,
		arrival,
		scheduledDeparture: instant(l.scheduledStartTime),
		realtime: bool(l.realTime),
		cancelled: bool(l.cancelled),
		stops,
		distanceM: num(l.distance),
		color: color(l.routeColor),
		textColor: color(l.routeTextColor),
		geometry: line.length > 1 ? line : [from.position, to.position],
		tripId: str(l.tripId),
		told: sortAlerts(read(l, l.from, l.to), { stops: [from.name, to.name, ...stops.map((s) => s.name)], headsign: headsign && calm(headsign), from: departure, to: arrival }),
	};
}

function visit(p: Json, arriving: boolean, words: TransitWords): StopVisit | null {
	const position = at(num(p?.lat), num(p?.lon));
	if (!position) return null;
	const name = str(p.name);
	return {
		name: name === null || name === "START" ? words.start : name === "END" ? words.destination : name,
		position,
		stopId: str(p.parentId) ?? str(p.stopId),
		time: instant(str(arriving ? p.arrival : p.departure) ?? p.arrival),
		scheduled: instant(str(arriving ? p.scheduledArrival : p.scheduledDeparture) ?? p.scheduledArrival),
		platform: str(p.track) ?? str(p.scheduledTrack),
	};
}

const lineOf = (e: Json): string | null => str(e?.routeShortName) ?? str(e?.displayName) ?? str(e?.routeLongName);

/** `d5007f` as a color; black and white, which feeds use for "none", are kept as given. */
export function color(hex: Json): string | null {
	const h = str(hex)?.replace(/^#/, "").toLowerCase();
	return h && /^[0-9a-f]{6}$/.test(h) ? `#${h}` : null;
}

export function departures(answer: Json): Departure[] {
	const read = messages();
	const all = some(
		list(answer?.stopTimes).map((s): Departure | null => {
			const place = s?.place;
			const name = str(place?.name);
			const position = at(num(place?.lat), num(place?.lon));
			const mode = str(s?.mode);
			// The last stop of a run has no departure.
			const time = instant(place?.departure);
			if (!name || !position || !mode || time === null) return null;
			const headsign = str(s.headsign);
			return {
				stop: { name, position, stopId: str(place.parentId) ?? str(place.stopId), time: null, scheduled: null, platform: str(place.track) ?? str(place.scheduledTrack) },
				mode,
				line: lineOf(s),
				headsign: headsign && calm(headsign),
				time,
				scheduled: instant(place.scheduledDeparture),
				realtime: bool(s.realTime),
				cancelled: bool(s.cancelled) || bool(s.tripCancelled) || bool(place.cancelled),
				color: color(s.routeColor),
				textColor: color(s.routeTextColor),
				agency: str(s.agencyName),
				tripId: str(s.tripId),
				alerts: read(s, place),
			};
		}),
	);
	// A network published by its operator and by its region comes twice: the one with real times is kept.
	const kept: Departure[] = [];
	for (const d of [...all].sort((a, b) => Number(b.realtime) - Number(a.realtime))) {
		const twin = kept.some(
			(k) =>
				k.line === d.line &&
				k.mode === d.mode &&
				folded(k.stop.name) === folded(d.stop.name) &&
				k.tripId !== d.tripId &&
				Math.abs((k.scheduled ?? k.time) - (d.scheduled ?? d.time)) < 60_000 &&
				sameWay(k.headsign, d.headsign),
		);
		if (!twin) kept.push(d);
	}
	return kept.sort((a, b) => a.time - b.time);
}

function sameWay(a: string | null, b: string | null): boolean {
	if (a === null || b === null) return true;
	const y = new Set(folded(b).split(" "));
	return folded(a)
		.split(" ")
		.some((w) => w.length > 2 && y.has(w));
}

export function reached(answer: Json): Reached[] {
	return some(
		list(answer?.all).map((r): Reached | null => {
			const name = str(r?.place?.name);
			const where = at(num(r?.place?.lat), num(r?.place?.lon));
			const minutes = int(r?.duration);
			return name && where && minutes !== null ? { name: calm(name), at: where, minutes, modes: some(list(r.place.modes).map(str)), importance: num(r.place.importance) ?? 0 } : null;
		}),
	);
}

export function stops(answer: Json): Stop[] {
	const all = some(
		list(answer).map((s): Stop | null => {
			const name = str(s?.name);
			const position = at(num(s?.lat), num(s?.lon));
			const id = str(s?.parentId) ?? str(s?.stopId);
			return name && position && id ? { name, position, id, modes: some(list(s.modes).map(str)), importance: num(s.importance) ?? 0 } : null;
		}),
	);
	const kept: Stop[] = [];
	for (const s of all.sort((a, b) => b.importance - a.importance)) {
		const twin = kept.find((k) => folded(k.name) === folded(s.name) && quick(k.position, s.position) < 250);
		if (twin) twin.modes = [...new Set([...twin.modes, ...s.modes])];
		else kept.push(s);
	}
	return kept;
}

// ----- Shared vehicles -----

const rideOf = (formFactor: Json): Ride => {
	switch (str(formFactor)) {
		case "BICYCLE":
			return "Bike";
		case "CARGO_BICYCLE":
			return "CargoBike";
		case "SCOOTER_STANDING":
			return "Scooter";
		case "SCOOTER_SEATED":
		case "MOPED":
			return "Moped";
		case "CAR":
			return "Car";
		default:
			return "Other";
	}
};

const electric = (propulsion: Json): boolean => ["ELECTRIC", "ELECTRIC_ASSIST"].includes(str(propulsion) ?? "");

/** The operator's link to a station or a vehicle: its app opens on it. */
const linkOf = (e: Json): string | null =>
	[str(e?.rentalUriAndroid), str(e?.rentalUriWeb)].find((u): u is string => u !== null && /^https?:\/\//.test(u)) ?? null;

function fleetOf(sorts: [Ride, boolean][]): Fleet[] {
	const counts = new Map<string, Fleet>();
	for (const [ride, e] of sorts) {
		const key = `${ride}|${e}`;
		const f = counts.get(key);
		counts.set(key, f ? { ...f, count: f.count + 1 } : { ride, electric: e, count: 1 });
	}
	return [...counts.values()].sort((a, b) => b.count - a.count);
}

/**
 * Stations and vehicles (data/Transitous.kt). An operator that tells its vehicles one by one is read from them: its
 * stations are where some of them stand, and the counts of its other spots are not to be trusted. One that only
 * counts, as the bikes of a city do, is read from its stations, empty ones included.
 */
export function rentals(answer: Json): Rental[] {
	const groups = new Map(list(answer?.providerGroups).map((g): [string | null, string | null] => [str(g?.id), str(g?.name)]));
	const operators = new Map<string, Operator>();
	const types = new Map<string, [Ride, boolean]>();
	for (const p of list(answer?.providers)) {
		const id = str(p?.id);
		if (!id) continue;
		const group = str(p?.groupId);
		const url = [str(p?.url), str(p?.purchaseUrl)].find((u): u is string => u !== null && u.startsWith("https://")) ?? null;
		operators.set(id, { id: group ?? id, name: (group && groups.get(group)) || str(p?.name) || id, url });
		for (const t of list(p?.vehicleTypes)) {
			const type = str(t?.id);
			if (type) types.set(`${id}|${type}`, [rideOf(t?.formFactor), electric(t?.propulsionType)]);
		}
	}
	const vehicles = list(answer?.vehicles).filter((v) => !bool(v?.isReserved) && !bool(v?.isDisabled) && operators.has(str(v?.providerId) ?? ""));
	const counted = new Set(vehicles.map((v) => str(v?.providerId)));
	const stations = new Map<string, Json>();
	for (const s of list(answer?.stations)) {
		const p = str(s?.providerId);
		const id = str(s?.id);
		if (p && id) stations.set(`${p}|${id}`, s);
	}
	const at = new Map<string, Json[]>();
	const free: Json[] = [];
	for (const v of vehicles) {
		const key = `${str(v.providerId)}|${str(v.stationId) ?? ""}`;
		if (stations.has(key)) at.set(key, [...(at.get(key) ?? []), v]);
		else free.push(v);
	}
	const out: Rental[] = [];
	for (const [key, s] of stations) {
		const provider = key.slice(0, key.indexOf("|"));
		const operator = operators.get(provider);
		const position = at_(s);
		if (!operator || !position) continue;
		const shape = rideOf(list(s?.formFactors)[0]);
		let fleet: Fleet[];
		if (counted.has(provider)) fleet = fleetOf((at.get(key) ?? []).map((v): [Ride, boolean] => [rideOf(v?.formFactor), electric(v?.propulsionType)]));
		else {
			const sorts = new Map<string, Fleet>();
			for (const [type, n] of Object.entries(s?.vehicleTypesAvailable ?? {})) {
				const count = int(n);
				if (!count || count <= 0) continue;
				const [ride, e] = types.get(`${provider}|${type}`) ?? [shape, false];
				const f = sorts.get(`${ride}|${e}`);
				sorts.set(`${ride}|${e}`, { ride, electric: e, count: (f?.count ?? 0) + count });
			}
			fleet = [...sorts.values()];
			const n = int(s?.numVehiclesAvailable);
			if (fleet.length === 0 && n && n > 0) fleet = [{ ride: shape, electric: false, count: n }];
		}
		const docked = !counted.has(provider);
		if (fleet.length === 0 && !docked) continue;
		fleet.sort((a, b) => b.count - a.count);
		const docks = Object.values(s?.vehicleDocksAvailable ?? {}).map(int).filter((n): n is number => n !== null);
		out.push({
			id: key.replace("|", "/"), operator, at: position, station: stationName(str(s?.name)), address: str(s?.address),
			fleet, ride: fleet[0]?.ride ?? shape, docks: int(s?.numDocksAvailable) ?? (docks.length ? docks.reduce((a, b) => a + b, 0) : null),
			docked, open: bool(s?.isRenting), link: linkOf(s) ?? operator.url,
		});
	}
	// Vehicles in the street: those of one operator a few metres apart are one spot, as they are one walk.
	const spots: { r: Rental; sorts: [Ride, boolean][] }[] = [];
	for (const v of free) {
		const provider = str(v?.providerId)!;
		const operator = operators.get(provider)!;
		const position = at_(v);
		if (!position) continue;
		const sort: [Ride, boolean] = [rideOf(v?.formFactor), electric(v?.propulsionType)];
		const near = spots.find((s) => s.r.operator.id === operator.id && quick(s.r.at, position) < 25);
		if (near) near.sorts.push(sort);
		else spots.push({ r: { id: `${provider}/v/${str(v?.id)}`, operator, at: position, station: null, address: null, fleet: [], ride: sort[0], docks: null, docked: false, open: true, link: linkOf(v) ?? operator.url }, sorts: [sort] });
	}
	return [...out, ...spots.map(({ r, sorts }) => {
		const fleet = fleetOf(sorts);
		return { ...r, fleet, ride: fleet[0]!.ride };
	})];
}

const at_ = (e: Json): LatLon | null => at(num(e?.lat), num(e?.lon));
