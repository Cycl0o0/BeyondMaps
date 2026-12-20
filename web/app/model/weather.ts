import { createEffect, createMemo, createSignal, on } from "solid-js";
import type { LatLon } from "../core/latlon.ts";
import type { Route } from "../core/route.ts";
import { cell, expected, hourAt, sameCell } from "../core/weather.ts";
import { attempt, type Failure, valueOr } from "../data/http.ts";
import { graph, hasWeather } from "../graph.ts";
import { chosenRoute, type DirectionsPanel, type Glance, type WeatherPanel, weatherPanel } from "../panels.ts";
import { BUSY, failed, type Load, ready, valueOf } from "../state/observed.ts";
import { fix } from "../state/position.ts";
import { settings } from "../state/settings.ts";
import { language } from "../words.ts";
import { map } from "./map.ts";
import { ask, isOpen, panel, panels, push } from "./stack.ts";

// The weather, from AccuWeather (ui/WeatherModel.kt): on the map for what it looks at, in a panel when asked for, and
// where a way ends. It is asked by squares of some five kilometers, and what was answered serves for a while
// (data/weather.ts).

/** From this scale the map looks at a town and what is around it: its middle has one weather. */
const SKY_ZOOM = 9;

/** How long after a refusal the map asks again by itself. Opening the panel asks at once. */
function again(failure: Failure): number {
	switch (failure) {
		case "Offline":
		case "Timeout":
		case "ServerError":
		case "BadAnswer":
			return 2 * 60_000;
		case "RateLimited":
			return 15 * 60_000;
		// A key that is refused, an allowance that is spent, a place AccuWeather does not have: nothing changes soon.
		default:
			return 60 * 60_000;
	}
}

const [sky, setSky] = createSignal<Load<Glance> | null>(null);
/** The weather of the middle of the map; null when there is none to show. */
export { sky };
/** The square it is of, when it was asked, and which asking it is: an answer to an earlier one is left aside. */
let skyCell: LatLon | null = null;
let skyAt = 0;
let skyRound = 0;
let waiting: ReturnType<typeof setTimeout> | undefined;

function giveUpSky(): void {
	clearTimeout(waiting);
	skyRound++;
}

/** The weather of the middle of the map: looked at when the map comes to rest, and again as time passes. */
export function lookAtSky(): void {
	const center = map.center;
	if (!hasWeather() || !settings().weather || !center || map.zoom < SKY_ZOOM) {
		giveUpSky();
		setSky(null);
		skyCell = null;
		return;
	}
	const { weather } = graph();
	const at = cell(center);
	const now = Date.now();
	const same = sameCell(at, skyCell);
	const shown = sky();
	const current =
		shown === null
			? false
			: shown.state === "busy"
				? true
				: shown.state === "ready"
					? // As long as the source would give the same answer again.
						weather.known(at) !== null
					: // Unless the answer came since by another way: the panel, a route, Topo.
						now - skyAt < again(shown.failure) && weather.known(at) === null;
	if (same && current) return;
	giveUpSky();
	skyCell = at;
	skyAt = now;
	const known = weather.known(at);
	if (known) {
		setSky(ready(known));
		return;
	}
	// In the same square, what is shown stays while it is renewed.
	if (!same || shown?.state !== "ready") setSky(BUSY);
	const mine = skyRound;
	// Only where the map stays: passing over a region asks nothing.
	waiting = setTimeout(async () => {
		const answer = await attempt(12_000, async () => {
			const place = await weather.place(at);
			return { place, now: await weather.now(place) };
		});
		if (mine === skyRound) setSky(answer.ok ? ready(answer.value) : failed(answer.failure));
	}, 1_200);
}

/** The weather of a point, or of what the map looks at. */
export function openWeather(at: LatLon | null = null): void {
	const point = at ?? skyCell ?? map.center ?? fix()?.position;
	if (!point) return;
	const top = panel();
	if (top.type === "weather" && sameCell(top.at, point)) return;
	const p = weatherPanel(point);
	// What the map already shows is there at once.
	const shown = valueOf(sky());
	if (shown && sameCell(skyCell, point)) {
		p.place = ready(shown.place);
		p.now = ready(shown.now);
	}
	push(p);
	loadWeather(p);
}

/** Asks for the weather of a panel; what it already shows stays until the new answer is there. */
export function loadWeather(p: WeatherPanel): void {
	const signal = ask(p);
	p.asked = Date.now();
	const { weather } = graph();
	if (p.place.state !== "ready") p.place = BUSY;
	// Each part by itself: one that fails leaves the others.
	const part = async <T>(shown: () => Load<T>, show: (load: Load<T>) => void, asked: () => Promise<T>): Promise<void> => {
		if (shown().state !== "ready") show(BUSY);
		const answer = await attempt(12_000, asked);
		if (signal.aborted) return;
		if (answer.ok) show(ready(answer.value));
		else if (shown().state !== "ready") show(failed(answer.failure));
	};
	void attempt(12_000, () => weather.place(p.at)).then((place) => {
		if (signal.aborted) return;
		if (!place.ok) {
			p.place = failed(place.failure);
			return;
		}
		p.place = ready(place.value);
		const now = part(() => p.now, (load) => void (p.now = load), () => weather.now(place.value));
		// The map shows it too, if it had none for this square.
		void now.then(lookAtSky);
		void part(() => p.hours, (load) => void (p.hours = load), () => weather.hours(place.value));
		void part(() => p.days, (load) => void (p.days = load), () => weather.days(place.value));
	});
}

/** While the panel is looked at: what is still good is given again without a request. */
export function refreshWeather(p: WeatherPanel): void {
	if (Date.now() - p.asked > 10 * 60_000) loadWeather(p);
}

/** When a way arrives, as its row says it. */
export const arrivalOf = (p: DirectionsPanel, route: Route, now: number): number =>
	route.arrival ?? (p.timing.when === "arrive" ? p.timing.at : (p.timing.when === "depart" ? p.timing.at : now) + route.durationS * 1000);

/** Which asking of a panel's arrival weather is the last. */
const ahead = new WeakMap<DirectionsPanel, number>();

/** The weather where the way looked at ends, for when it gets there. Like its hills: without an answer, nothing is shown. */
export function lookAhead(p: DirectionsPanel): void {
	const route = chosenRoute(p);
	const end = route?.geometry.at(-1);
	if (!route || !end) return;
	const mine = (ahead.get(p) ?? 0) + 1;
	if (!hasWeather() || !settings().weather) {
		ahead.set(p, mine);
		p.skies = null;
		return;
	}
	const at = arrivalOf(p, route, Date.now());
	const known = p.skies && sameCell(p.skies.at, end) ? p.skies : null;
	if (known && expected(known.hours, known.days, at) !== null) return;
	if (!known) p.skies = null;
	ahead.set(p, mine);
	const stale = () => ahead.get(p) !== mine || !isOpen(p);
	const { weather } = graph();
	void (async () => {
		const place = await attempt(12_000, () => weather.place(end));
		if (stale() || !place.ok) return;
		const hours = valueOr(await attempt(12_000, () => weather.hours(place.value)), []);
		if (stale()) return;
		// The days only when the hours do not reach the arrival.
		const days = hourAt(hours, at) === null ? (valueOr(await attempt(12_000, () => weather.days(place.value)), null)?.days ?? []) : (known?.days ?? []);
		if (stale()) return;
		if (hours.length > 0 || days.length > 0) p.skies = { place: place.value, at: end, hours, days };
	})();
}

/** The weather follows its setting, the units and the language, on the map and where the ways end. */
export function followWeather(): void {
	// One word for all four: another setting that changes asks nothing again.
	const asked = createMemo(() => `${hasWeather()}|${settings().weather}|${settings().units}|${language()}`);
	createEffect(
		on(
			asked,
			() => {
				skyCell = null;
				lookAtSky();
				// Where a way ends too: none without the setting, and in the units chosen.
				for (const p of panels()) {
					if (p.type !== "directions") continue;
					p.skies = null;
					lookAhead(p);
				}
			},
			{ defer: true },
		),
	);
}
