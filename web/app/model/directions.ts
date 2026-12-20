import { quick } from "../core/geodesy.ts";
import type { LatLon } from "../core/latlon.ts";
import { MODES, type Route, type TravelMode } from "../core/route.ts";
import type { Place } from "../core/place.ts";
import { type Avoid, type RouteRequest, sameWay, type Timing } from "../data/directions.ts";
import { profile } from "../data/ground.ts";
import { attempt, valueOr } from "../data/http.ts";
import { graph } from "../graph.ts";
import { chosenRoute, type DirectionsPanel, directionsPanel, HERE, isReady, type RouteStop, shownRoutes, stepsPanel, emissionsPanel } from "../panels.ts";
import { BUSY, failed, loaded, ready, valueOf } from "../state/observed.ts";
import { fix, permission } from "../state/position.ts";
import { changeSettings, settings } from "../state/settings.ts";
import { language } from "../words.ts";
import { card } from "./card.ts";
import { map } from "./map.ts";
import { openSearch } from "./search.ts";
import { ask, giveUp, isOpen, isShown, push } from "./stack.ts";
import { lookAhead } from "./weather.ts";

/** The way from one place to another (ui/AppModel.kt, "Directions"). */

export const requestOf = (stops: LatLon[], mode: TravelMode, timing: Timing = { when: "now" }): RouteRequest => ({
	stops,
	mode,
	avoid: settings().avoid,
	timing,
	alternatives: true,
	language: language(),
	imperial: settings().units === "Imperial",
});

export function directionsTo(place: Place, mode: TravelMode = settings().mode): void {
	const p = directionsPanel([HERE, { name: place.name, position: place.entrance ?? place.position, kind: place.kind }], mode);
	push(p);
	void compute(p);
}

/** Between two points of the map; the first one without a name is where the person is, when they are there. */
export function directionsFrom(from: LatLon, name: string | null, to: Place, mode: TravelMode): void {
	const here = fix();
	const p = directionsPanel([here && quick(here.position, from) < 60 ? HERE : { name, position: from, kind: "Place" }, { name: to.name, position: to.position, kind: to.kind }], mode);
	openDirections(p);
}

export function openDirections(p: DirectionsPanel): void {
	push(p);
	void compute(p);
	void nameEnds(p);
}

export function setStop(p: DirectionsPanel, index: number, stop: RouteStop): void {
	p.stops = index < p.stops.length ? p.stops.map((s, i) => (i === index ? stop : s)) : [...p.stops, stop];
	card.settle("Half");
	void compute(p);
}

export function addStop(p: DirectionsPanel): void {
	p.stops = [...p.stops.slice(0, -1), null, p.stops.at(-1)!];
	openSearch({ for: "stop", directions: p, index: p.stops.length - 2 });
}

export function removeStop(p: DirectionsPanel, index: number): void {
	if (p.stops.length <= 2) return;
	p.stops = p.stops.filter((_, i) => i !== index);
	void compute(p);
}

export function swap(p: DirectionsPanel): void {
	p.stops = [...p.stops].reverse();
	void compute(p);
}

export function setTiming(p: DirectionsPanel, timing: Timing): void {
	p.timing = timing;
	void compute(p);
}

export function setAvoid(p: DirectionsPanel | null, avoid: Avoid[]): void {
	changeSettings({ avoid });
	if (p) void compute(p);
}

export function setMode(p: DirectionsPanel, mode: TravelMode): void {
	p.mode = mode;
	p.chosen = 0;
	changeSettings({ mode });
	if (p.routes[mode]) shown(p);
	else void compute(p);
}

export function choose(p: DirectionsPanel, index: number): void {
	p.chosen = index;
	const route = chosenRoute(p);
	if (!route) return;
	map.fit(route.geometry);
	void enrich(p, route);
	lookAhead(p);
}

const PATIENCE_MS = 8_000;

/** The stops as positions; null while the person's own is unknown. */
async function positions(p: DirectionsPanel): Promise<LatLon[] | null> {
	let here = fix()?.position ?? null;
	const began = Date.now();
	while (!here && p.stops.some((s) => s && !s.position) && permission() !== "refused" && permission() !== "ask" && Date.now() - began < PATIENCE_MS) {
		await new Promise((resolve) => setTimeout(resolve, 250));
		here = fix()?.position ?? null;
	}
	const out = p.stops.map((s) => (s ? (s.position ?? here) : null));
	return out.every((at) => at !== null) ? (out as LatLon[]) : null;
}

export async function compute(p: DirectionsPanel): Promise<void> {
	giveUp(p);
	p.routes = {};
	p.profile = null;
	p.chosen = 0;
	if (!isReady(p)) return;
	const first = p.mode;
	p.routes = { [first]: BUSY };
	const signal = ask(p);
	const stops = await positions(p);
	if (signal.aborted) return;
	if (!stops) {
		p.routes = { [first]: failed(permission() === "given" ? "NotFound" : "Forbidden") };
		return;
	}
	// Every way of travelling at once, to compare them; the one looked at first.
	const apart = quick(stops[0]!, stops.at(-1)!);
	const worth = (mode: TravelMode) => mode === "Drive" || (mode === "Transit" && stops.length === 2) || (mode === "Cycle" && apart < 120_000) || (mode === "Walk" && apart < 40_000);
	const modes = [first, ...MODES.filter((mode) => mode !== first && worth(mode))];
	p.routes = Object.fromEntries(modes.map((mode) => [mode, BUSY]));
	const { routes } = graph();
	// Every service at once; the list grows as they answer, the way looked at staying the one looked at.
	for (const mode of modes) {
		const told = (found: Route[]) => {
			if (signal.aborted) return;
			const before = valueOf(p.routes[mode]);
			const looked = mode === p.mode ? before?.[p.chosen] : undefined;
			const list = found.map((r) => {
				const full = completed.get(r.geometry);
				return full ? { ...full, said: r.said, quiet: r.quiet } : r;
			});
			p.routes = { ...p.routes, [mode]: ready(list) };
			p.asked = { ...p.asked, [mode]: Date.now() };
			if (mode === p.mode) {
				if (looked) p.chosen = Math.max(0, list.findIndex((r) => sameWay(r, looked)));
				if (!before) shown(p);
				// Another service may have changed the way looked at, and when it arrives.
				else lookAhead(p);
			}
		};
		void routes.all(requestOf(stops, mode, p.timing), told, signal).then((answer) => {
			if (!signal.aborted && !answer.ok && !valueOf(p.routes[mode])) p.routes = { ...p.routes, [mode]: loaded(answer) };
		});
	}
}

/** The drives completed with their tolls and limits, by their line: the services' later answers keep them so. */
const completed = new WeakMap<LatLon[], Route>();

function shown(p: DirectionsPanel): void {
	const route = chosenRoute(p);
	if (!route) return;
	if (isShown(p)) map.fit(route.geometry);
	void enrich(p, route);
	lookAhead(p);
}

/** Tolls and limits of a drive, hills of a ride or a walk. */
async function enrich(p: DirectionsPanel, route: Route): Promise<void> {
	if (route.mode === "Drive") {
		const full = await graph().routes.complete(route);
		const drives = valueOf(p.routes.Drive);
		if (full !== route) {
			completed.set(route.geometry, full);
			if (drives?.some((r) => r.geometry === route.geometry)) p.routes = { ...p.routes, Drive: ready(drives.map((r) => (r.geometry === route.geometry ? { ...full, said: r.said, quiet: r.quiet } : r))) };
		}
	} else if (route.mode !== "Transit" && p.profile?.route !== route) {
		const hills = valueOr(await attempt(8_000, (signal) => profile(route.geometry, signal)), null);
		if (chosenRoute(p) === route) p.profile = { route, profile: hills };
	}
}

export const openSteps = (p: DirectionsPanel): void => push(stepsPanel(p));
export const openEmissions = (p: DirectionsPanel): void => push(emissionsPanel(p));
export const showStep = (at: LatLon): void => map.goTo(at, 17);
export const showLine = (line: LatLon[]): void => map.fit(line);

/** Gives their address to the ends that are only a position. */
export async function nameEnds(p: DirectionsPanel): Promise<void> {
	for (const stop of p.stops) {
		if (!stop?.position || stop.name !== null) continue;
		const at = stop.position;
		const place = valueOr(await attempt(8_000, (signal) => graph().places.addressBy(at, signal)), null);
		if (!isOpen(p)) return;
		if (place) p.stops = p.stops.map((s) => (s === stop ? { ...stop, name: place.address.line ?? place.name } : s));
	}
}

export { shownRoutes };
