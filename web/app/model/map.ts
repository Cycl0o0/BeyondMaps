import { createEffect, createMemo, createSignal, on } from "solid-js";
import { project, quick } from "../core/geodesy.ts";
import { type Bounds, boundsOf, inside, type LatLon, latLon } from "../core/latlon.ts";
import type { Found } from "../core/place.ts";
import type { Rental } from "../core/rentals.ts";
import { type Incident, isWalk, type Route } from "../core/route.ts";
import { incidentsIn } from "../data/ground.ts";
import { attempt } from "../data/http.ts";
import { graph, hasOtherPlaces, mapAccess } from "../graph.ts";
import { lack } from "../map/bases.ts";
import { MapController, type Pin } from "../map/controller.ts";
import type { Scene } from "../map/layers.ts";
import { lookOf } from "../map/markers.ts";
import type { MapView } from "../../shared/standard.ts";
import { chosenRoute, type DirectionsPanel, incidentPanel, type Panel, type ResultsPanel, shownRoutes } from "../panels.ts";
import { valueOf } from "../state/observed.ts";
import { savedAt, saved } from "../state/places.ts";
import { dark, shades } from "../state/look.ts";
import { fix, heading } from "../state/position.ts";
import { changeSettings, settings } from "../state/settings.ts";
import { failureText, language, say } from "../words.ts";
import { card } from "./card.ts";
import { choose } from "./directions.ts";
import { openHere } from "./here.ts";
import { measureTo } from "./tools.ts";
import { openPhone, phoneMark } from "./phone.ts";
import { dropPin, openFeature, openFound, openMapPlace, openSaved } from "./places.ts";
import { placesWithin, SHOWN_FROM, shown, without } from "../data/mapPlaces.ts";
import { visible } from "./search.ts";
import { inView, loadMapRentals, openRental } from "./rentals.ts";
import { type Moving, vehiclesAt } from "../core/moving.ts";
import { type IndoorPlan, sortedLevels } from "../core/indoor.ts";
import { openRun } from "./transit.ts";
import { back, below, panel, panels, push, tell } from "./stack.ts";
import { lookAtSky } from "./weather.ts";

/** The map, and what it shows of the panels (ui/AppModel.kt, "The map"). */
export const map = new MapController();

// ----- where the map was left -----

const KEY = "camera";
const FRANCE = { center: { lat: 46.6, lon: 2.4 }, zoom: 4.6 };
const left = ((): { center: LatLon; zoom: number } | null => {
	try {
		const c = JSON.parse(localStorage.getItem(KEY) ?? "null");
		return typeof c?.lat === "number" && typeof c.lon === "number" && typeof c.zoom === "number" ? { center: { lat: c.lat, lon: c.lon }, zoom: c.zoom } : null;
	} catch {
		return null;
	}
})();
export const start = left ?? FRANCE;
/** The camera was placed on the person once, or where they left it. */
let placed = left !== null;

// ----- incidents -----

const [incidents, setIncidents] = createSignal<Incident[]>([]);
let known: { area: Bounds; at: number } | null = null;

const way = (p: Panel): DirectionsPanel | null => (p.type === "directions" ? p : p.type === "steps" || p.type === "emissions" ? p.directions : null);

/** The incidents worth showing: all of them on the map of the traffic, those on the way of a drive. */
function near(all: Incident[], route: Route | null, view: MapView): Incident[] {
	// The colors of the roads tell the small jams.
	if (!route) return view === "Drive" ? all.filter((i) => i.kind !== "jam" || (i.delayS ?? 0) >= 360) : [];
	const line = route.geometry;
	const b = boundsOf(line)!;
	const box = { south: b.south - 0.001, west: b.west - 0.0015, north: b.north + 0.001, east: b.east + 0.0015 };
	return all.filter((i) => inside(box, i.at) && line.some((p, k) => k > 0 && project(i.at, line[k - 1]!, p)[1] < 35));
}

function loadIncidents(area: Bounds): void {
	if (known && Date.now() - known.at < 5 * 60_000 && inside(known.area, { lat: area.south, lon: area.west }) && inside(known.area, { lat: area.north, lon: area.east })) return;
	const dy = (area.north - area.south) * 0.5;
	const dx = (area.east - area.west) * 0.5;
	const wide = { south: area.south - dy, west: area.west - dx, north: area.north + dy, east: area.east + dx };
	// TomTom answers for at most 10,000 km².
	if ((wide.north - wide.south) * 111 * (wide.east - wide.west) * 78 > 9_000) return;
	known = { area: wide, at: Date.now() };
	void attempt(8_000, (signal) => incidentsIn(wide, language(), signal)).then((r) => {
		if (r.ok) setIncidents(r.value.filter((i) => i.kind !== "jam" || (i.delayS ?? 0) >= 120));
	});
}

// ----- what is drawn -----

function sceneOf(p: Panel): Scene {
	const s = settings();
	const driving = p.type === "directions" && p.mode === "Drive";
	// A map that cannot be shown here, though it was chosen elsewhere or before: Mapbox's stands in for it.
	const available = s.base === "Mapbox" || lack(s.base, mapAccess()?.services ?? null) === null;
	return { base: available ? s.base : "Mapbox", view: s.view !== "Satellite" && driving ? "Drive" : s.view, dark: dark(), buildings: s.buildings, shades: shades() };
}

export const idOf = (f: Found): string => `r:${latLon(f.best.position)}:${f.best.name}`;

/** The pins of what the card shows: the results, and the place looked at. */
function pinsOf(p: Panel): Pin[] {
	// What Topo found, numbered as it names them.
	if (p.type === "ask") return p.places.map((f, i): Pin => ({ id: `a:${i}`, position: f.best.position, kind: f.best.kind, look: "Found", label: `${i + 1}. ${f.best.name}` }));
	const place = p.type === "place" ? p : p.type === "sources" ? p.place : null;
	const results = panels().findLast((q) => q.type === "results" || q.type === "directions" || q.type === "home");
	const list = (p.type === "results" || place) && results?.type === "results" ? visible(results).slice(0, 60) : [];
	const pins = list
		.filter((f) => !place || quick(f.best.position, place.found.best.position) > 8)
		.map((f): Pin => ({ id: idOf(f), position: f.best.position, kind: f.best.kind, look: "Found", label: f.best.name }));
	const chosen = (position: LatLon, of: Pick<Pin, "kind" | "look" | "label">): Pin => ({ id: "chosen", position, chosen: true, ...of });
	if (place) {
		const best = place.found.best;
		const kept = savedAt(best.position);
		pins.push(chosen(best.position, { kind: best.kind, look: kept ? lookOf[kept.role] : "Found", label: best.name }));
	} else if (p.type === "stop") pins.push(chosen(p.position, { kind: p.kind, look: "Found", label: p.name }));
	else if (p.type === "reach") pins.push(chosen(p.from, { kind: "Place", look: "Found", label: p.name }));
	else if (p.type === "rental") pins.push({ ...chosen(p.rental.at, { kind: "Place", look: "Found", label: p.rental.station ?? p.rental.operator.name }), ride: p.rental.ride });
	return pins;
}

/** A way or an area is being looked at: the saved places would be in its way. */
const quiet = (p: Panel) => ["directions", "steps", "emissions", "measure", "reach"].includes(p.type);

/** The shared vehicles on the map: those of the list, or of the transit view; the one looked at is a pin of its own. */
function rentalsShown(): Rental[] {
	const p = panel();
	const list = panels().findLast((q) => q.type === "rentals");
	const listed = list?.type === "rentals" ? valueOf(list.rentals) : null;
	const view = settings().view === "Transit";
	if (p.type === "rental") return (listed ?? (view ? inView() : [])).filter((r) => r.id !== p.rental.id);
	if (p.type === "rentals") return valueOf(p.rentals) ?? [];
	if (p.type === "ask" && p.rentals.length > 0) return p.rentals;
	return view ? inView() : [];
}

function ends(route: Route): [LatLon, boolean][] {
	const stops = [...route.legs.filter((l) => !isWalk(l)).flatMap((l) => [l.from.position, l.to.position]), ...route.steps.filter((s) => s.maneuver.type === "arrive" && s.maneuver.modifier === "stop").map((s) => s.at)];
	return [...stops.map((p): [LatLon, boolean] => [p, false]), [route.geometry[0]!, true], [route.geometry.at(-1)!, true]];
}

// ----- the places of HERE, TomTom and Esri -----

const [places, setPlaces] = createSignal<Found[]>([]);
let placesAsked: AbortController | null = null;

/**
 * The places of HERE, TomTom and Esri around what the map shows, when it shows streets on Mapbox's map, as many as Mapbox
 * leaves room for at this zoom: one it knows under its name (mapPlaces.ts, shown), when the map stops.
 */
function loadPlaces(area: Bounds, zoom: number): void {
	placesAsked?.abort();
	const s = settings();
	const view = sceneOf(panel()).view;
	const streets = view === "Explore" || view === "Satellite";
	if (!s.places || !hasOtherPlaces() || s.base !== "Mapbox" || !streets || zoom < SHOWN_FROM) {
		// Away from the streets they go; from a little further, they stay until the map comes closer again.
		if (zoom < SHOWN_FROM - 1 || !s.places || !streets) setPlaces([]);
		return;
	}
	const own = new AbortController();
	placesAsked = own;
	const dy = (area.north - area.south) * 0.2;
	const dx = (area.east - area.west) * 0.2;
	const wide = { south: area.south - dy, west: area.west - dx, north: area.north + dy, east: area.east + dx };
	void placesWithin(wide, mapAccess()?.services ?? [], language(), own.signal).then((around) => {
		if (own.signal.aborted) return;
		const drawn = map.drawnPlaces().filter(([, at]) => inside(wide, at));
		setPlaces(without(shown(around.places, around.mapbox, zoom), drawn, zoom).slice(0, 400));
	});
}

// ----- inside buildings, floor by floor -----

/** Plans inside buildings, from this zoom: a building fills a good part of the screen. */
const INDOOR_FROM = 17;
/** OpenStreetMap's plan of the building looked at, and Mapbox's own floors where it has a plan of its own. */
let indoorPlan: IndoorPlan | null = null;
let mapboxFloors: [string, string][] = [];
let indoorAsked: AbortController | null = null;
/** The floors one can choose between, by id and as they are written, the highest first; none outside a building. */
export const [floors, setFloors] = createSignal<[string, string][]>([]);
export const [floor, setFloor] = createSignal<string | null>(null);

/** Up close, the plan inside the buildings around, when OpenStreetMap has one (AppModel.loadIndoor). */
function loadIndoor(area: Bounds, zoom: number): void {
	if (zoom < INDOOR_FROM || sceneOf(panel()).view === "Drive" || settings().base !== "Mapbox") {
		if (indoorPlan) {
			indoorPlan = null;
			showFloors();
		}
		return;
	}
	// One asked goes on: it covers more than the screen, and Overpass's servers are slow when they are busy.
	if (indoorAsked) return;
	const own = new AbortController();
	indoorAsked = own;
	void attempt(45_000, (signal) => graph().indoor.within(area, AbortSignal.any([signal, own.signal]))).then((answer) => {
		if (indoorAsked === own) indoorAsked = null;
		if (!answer.ok) return;
		// Only what is in sight counts: a building beside the screen has no floors to choose.
		const seen = answer.value.shapes.filter((s) => s.rings.some((r) => r.some((p) => inside(area, p))));
		indoorPlan = seen.length === 0 ? null : { shapes: answer.value.shapes, levels: sortedLevels(seen.flatMap((s) => s.levels)) };
		showFloors();
	});
}

/** Mapbox's floors where it has its own plan, else OpenStreetMap's; the ground floor first shown. */
function showFloors(): void {
	const plan = indoorPlan;
	const all: [string, string][] = mapboxFloors.length > 0 ? [...mapboxFloors].reverse() : plan ? [...plan.levels].reverse().map((l): [string, string] => [l, l]) : [];
	setFloors(all);
	if (!all.some(([id]) => id === floor())) setFloor(all.find(([id]) => id === "0")?.[0] ?? all.at(-1)?.[0] ?? null);
	map.setIndoor(mapboxFloors.length === 0 ? plan : null, floor());
}

export function chooseFloor(id: string): void {
	setFloor(id);
	if (mapboxFloors.length > 0) map.chooseFloor(id);
	else map.setIndoor(indoorPlan, id);
}

// ----- the vehicles of public transport, where they are now -----

/** The vehicles show from this zoom of the transit view: a few streets. */
const VEHICLES_FROM = 13.5;
/** How long what was asked of their runs is enough. */
const VEHICLES_EVERY_MS = 120_000;

/** The bits of the runs around, and where and when they were last asked. */
let moving: Moving[] = [];
let movingIn: Bounds | null = null;
let movingAt = 0;
let movingAsked: AbortController | null = null;
let ticker: ReturnType<typeof setInterval> | null = null;
/** Where the map last stopped, and at what zoom. */
let lastArea: { area: Bounds; zoom: number } | null = null;

/**
 * The vehicles in the transit view, from a street's scale (AppModel.loadVehicles). Transitous is asked for a few minutes of
 * their runs at once, again only when those run out or the map goes elsewhere; in between, they move on by themselves.
 */
function loadVehicles(area: Bounds, zoom: number): void {
	if (sceneOf(panel()).view !== "Transit" || zoom < VEHICLES_FROM) return stopVehicles();
	fetchVehicles(area, zoom);
	ticker ??= setInterval(() => {
		if (sceneOf(panel()).view !== "Transit") return stopVehicles();
		if (document.visibilityState !== "visible") return;
		map.setVehicles(vehiclesAt(moving, Date.now()));
		if (lastArea && lastArea.zoom >= VEHICLES_FROM) fetchVehicles(lastArea.area, lastArea.zoom);
	}, 1_000);
}

/** Asks for the runs around [area] when those asked are old, or elsewhere; what failed counts too, not to press Transitous. */
function fetchVehicles(area: Bounds, zoom: number): void {
	const fresh = Date.now() - movingAt < VEHICLES_EVERY_MS;
	const covered = movingIn !== null && inside(movingIn, { lat: area.south, lon: area.west }) && inside(movingIn, { lat: area.north, lon: area.east });
	if ((fresh && covered) || movingAsked) return;
	const dy = (area.north - area.south) * 0.25;
	const dx = (area.east - area.west) * 0.25;
	const wide = { south: area.south - dy, west: area.west - dx, north: area.north + dy, east: area.east + dx };
	movingIn = wide;
	const own = new AbortController();
	movingAsked = own;
	const now = Date.now();
	void attempt(12_000, (signal) => graph().transit.vehicles(wide, zoom, now, now + 300_000, AbortSignal.any([signal, own.signal]))).then((answer) => {
		if (movingAsked === own) movingAsked = null;
		movingAt = Date.now();
		if (answer.ok && !own.signal.aborted) moving = answer.value;
	});
}

function stopVehicles(): void {
	if (ticker) clearInterval(ticker);
	ticker = null;
	movingAsked?.abort();
	movingAsked = null;
	moving = [];
	movingIn = null;
	movingAt = 0;
	map.setVehicles([]);
}

/** A vehicle touched: its run, stop by stop, from the stop it left. */
function openVehicle(trip: string): void {
	const m = vehiclesAt(moving, Date.now()).find((v) => v.segment.tripId === trip)?.segment ?? moving.find((s) => s.tripId === trip);
	if (!m) return;
	if (panel().type === "run") back();
	void openRun({ stop: m.from, mode: m.mode, line: m.line, headsign: null, time: m.departure, scheduled: m.from.scheduled, realtime: m.realtime, cancelled: false, color: m.color, textColor: m.textColor, agency: null, tripId: m.tripId, alerts: [] });
}

/** Ties the map to what the card shows, and what is touched on it to the panels. */
export function followMap(): void {
	map.onFeature = openFeature;
	map.onPin = (id) => {
		if (id.startsWith("s:")) {
			const place = saved().find((p) => `s:${p.id}` === id);
			if (place) openSaved(place);
		} else if (id.startsWith("a:")) {
			const p = panel();
			const found = p.type === "ask" ? p.places[Number(id.slice(2))] : undefined;
			if (found) openFound(found);
		} else if (id.startsWith("r:")) {
			const results = below("results") as ResultsPanel | undefined;
			const found = results?.result?.places.find((f) => idOf(f) === id);
			if (results && found) openFound(found, results.purpose);
		}
	};
	map.onRoute = (i) => {
		const p = panel();
		if (p.type === "directions") choose(p, i);
	};
	map.onIncident = (i) => push(incidentPanel(i));
	map.onPlace = (i) => {
		const found = places()[i];
		if (found) openMapPlace(found);
	};
	map.onRental = (id) => {
		const r = rentalsShown().find((x) => x.id === id);
		const p = panel();
		const list = panels().findLast((q) => q.type === "rentals");
		if (r) openRental(r, p.type === "rental" ? p.asked : list?.type === "rentals" ? list.asked : Date.now());
	};
	map.onSelf = openHere;
	map.onPhone = openPhone;
	map.onTap = (at) => {
		const p = panel();
		if (p.type === "measure") measureTo(p, at);
		else if (["place", "incident", "stop", "here", "phone", "rental"].includes(p.type)) back();
		else card.settle("Peek");
	};
	map.onLongPress = (at) => {
		const p = panel();
		if (p.type === "measure") measureTo(p, at);
		else dropPin(at, null);
	};
	map.onMoved = () => {
		const p = panel();
		if (p.type === "results") p.moved = true;
	};
	map.onSettled = (area, zoom) => {
		const c = map.center;
		if (c) localStorage.setItem(KEY, JSON.stringify({ lat: c.lat, lon: c.lon, zoom }));
		if (sceneOf(panel()).view === "Drive" && zoom >= 10) loadIncidents(area);
		if (sceneOf(panel()).view === "Transit" && zoom >= 15) loadMapRentals(area);
		lastArea = { area, zoom };
		if (sceneOf(panel()).view === "Transit") loadVehicles(area, zoom);
		loadIndoor(area, zoom);
		loadPlaces(area, zoom);
		lookAtSky();
	};
	map.onVehicle = openVehicle;
	map.onFloors = (floors, chosen) => {
		mapboxFloors = floors;
		if (floors.length > 0) setFloor(chosen ?? floors[0]![0]);
		showFloors();
	};
	// Into the transit view without moving the map: its vehicles come at once.
	createEffect(
		on(
			() => sceneOf(panel()).view,
			(view) => {
				if (view === "Transit" && lastArea) loadVehicles(lastArea.area, lastArea.zoom);
			},
			{ defer: true },
		),
	);
	map.onSceneFailed = (base, failure) => {
		tell(say("map_failed", base === "Here" ? "HERE" : base, failureText(failure)));
		changeSettings({ base: "Mapbox" });
	};

	const scene = createMemo(() => sceneOf(panel()), undefined, { equals: (a, b) => a.base === b.base && a.view === b.view && a.dark === b.dark && a.buildings === b.buildings && a.shades === b.shades });
	createEffect(() => map.show(scene()));
	createEffect(on(language, () => map.retell(), { defer: true }));
	createEffect(() => {
		const p = panel();
		const own = pinsOf(p);
		const kept = quiet(p)
			? []
			: saved()
					.filter((s) => !own.some((o) => quick(o.position, s.position) < 12))
					.map((s): Pin => ({ id: `s:${s.id}`, position: s.position, kind: s.kind, look: lookOf[s.role], label: s.name }));
		map.setPins([...kept, ...own]);
	});
	createEffect(() => {
		const p = panel();
		const d = way(p);
		const routes = d ? shownRoutes(d) : p.type === "ask" ? p.routes : [];
		const route = d ? chosenRoute(d) : (routes[0] ?? null);
		map.setRoutes(routes, d?.chosen ?? 0);
		map.setEnds(route ? ends(route) : []);
	});
	createEffect(() => {
		const p = panel();
		map.setTrace(p.type === "measure" ? p.points : null);
	});
	createEffect(() => {
		const p = panel();
		map.setReach(p.type === "reach" ? valueOf(p.reach) : p.type === "ask" ? p.reach : null);
	});
	createEffect(() => {
		const d = way(panel());
		map.setIncidents(near(incidents(), d?.mode === "Drive" ? chosenRoute(d) : null, scene().view));
	});
	createEffect(() => {
		const here = fix();
		if (!here) return;
		map.position(here.position, null, here.accuracyM);
		if (!placed) {
			placed = true;
			if (panel().type === "home") map.follow("Position", 15.5);
		}
	});
	createEffect(() => {
		const h = heading();
		if (h !== null) map.heading(h);
	});
	createEffect(() => map.setPhone(phoneMark()));
	createEffect(() => map.setRentals(rentalsShown()));
	createEffect(() => map.setPlaces(places()));
	// Turned off, or another map: they go at once.
	createEffect(() => {
		const s = settings();
		if (!s.places || s.base !== "Mapbox") setPlaces([]);
	});
}

/** A touch on the arrow: to where one is, then turned as one looks, where the device knows it. */
export function locate(): void {
	if (!fix()) tell(say("waiting_position"));
	map.follow(map.following === "Position" && map.faces && heading() !== null ? "Heading" : "Position");
}

/** Near what the person sees, or near them when the map still shows where they are. */
export function reference(): LatLon | null {
	const here = fix()?.position ?? null;
	const shown = map.center;
	if (!shown) return here;
	if (!here) return map.zoom > 7 ? shown : null;
	return quick(here, shown) > 3_000 && map.zoom > 9 ? shown : here;
}
