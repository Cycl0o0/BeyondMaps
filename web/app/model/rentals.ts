import { quick } from "../core/geodesy.ts";
import { type Bounds, inside, type LatLon } from "../core/latlon.ts";
import type { Found } from "../core/place.ts";
import { type Rental, stationOf } from "../core/rentals.ts";
import { attempt } from "../data/http.ts";
import { graph } from "../graph.ts";
import { type HomePanel, type RentalsPanel, rentalPanel, rentalsPanel } from "../panels.ts";
import { BUSY, failed, ready, valueOf } from "../state/observed.ts";
import { fix } from "../state/position.ts";
import { map } from "./map.ts";
import { drop, homeOf, panel, panels, push, replace } from "./stack.ts";
import { createSignal } from "solid-js";

/** The shared bikes, scooters and cars (ui/RentalsModel.kt): around the person, and in the transit view of the map. */

/** How far around the person the home card looks. */
export const RENTALS_AROUND_M = 500;

let around: { at: LatLon; when: number } | null = null;

/** On the home card: asked again every two minutes, or 150 m further, while the card can be seen. */
export function refreshRentals(home: HomePanel, here: LatLon): void {
	const now = Date.now();
	if (around && now - around.when < 120_000 && quick(around.at, here) < 150) return;
	around = { at: here, when: now };
	void attempt(12_000, (signal) => graph().transit.rentalsAround(here, RENTALS_AROUND_M, signal)).then((answer) => {
		if (answer.ok) {
			home.rentals = ready(answer.value);
			home.rentalsAsked = Date.now();
		} else if (!valueOf(home.rentals)) home.rentals = failed(answer.failure);
	});
}

/** All that is around, the nearest first: what the home card knows, when it is fresh and from here. */
export function openRentals(): void {
	const here = fix()?.position ?? map.center;
	if (!here) return;
	const p = rentalsPanel(here);
	const home = panels()[0];
	push(p);
	const known = home?.type === "home" ? valueOf(home.rentals) : null;
	if (home?.type === "home" && known && around && quick(around.at, here) < 100 && Date.now() - (home.rentalsAsked ?? 0) < 60_000) {
		p.rentals = ready([...known].sort((a, b) => quick(a.at, here) - quick(b.at, here)));
		p.asked = home.rentalsAsked;
	} else void loadRentals(p);
}

async function loadRentals(p: RentalsPanel): Promise<void> {
	const answer = await attempt(12_000, (signal) => graph().transit.rentalsAround(p.around, RENTALS_AROUND_M, signal));
	if (answer.ok) {
		p.rentals = ready([...answer.value].sort((a, b) => quick(a.at, p.around) - quick(b.at, p.around)));
		p.asked = Date.now();
	} else if (p.rentals.state !== "ready") p.rentals = failed(answer.failure);
}

export function retryRentals(p: RentalsPanel): void {
	p.rentals = BUSY;
	void loadRentals(p);
}

export function refreshRentalsPanel(p: RentalsPanel): void {
	if (!document.hidden && p.rentals.state !== "busy" && Date.now() - (p.asked ?? 0) > 120_000) void loadRentals(p);
}

/** One station or spot; another one touched on the map takes its place. */
export function openRental(r: Rental, asked: number | null): void {
	const next = rentalPanel(r, asked);
	if (panel().type === "rental") replace(next);
	else push(next);
	map.goTo(r.at);
}

/**
 * A station of shared bikes, touched on the map or found: what it holds now, from its operator's feed. What the home card
 * or the transit view holds answers at once; else Transitous is asked around it. Without a station there: [otherwise].
 */
export function openStation(found: Found, nameless: boolean, replacing: boolean, otherwise: () => void): void {
	const at = found.best.position;
	const name = nameless ? null : found.best.name;
	const now = Date.now();
	const home = homeOf();
	const lists: [Rental[] | null, number | null][] = [
		[home.rentalsAsked !== null && now - home.rentalsAsked < 120_000 ? valueOf(home.rentals) : null, home.rentalsAsked],
		[known && now - known.when < 120_000 && inside(known.area, at) ? inView() : null, known?.when ?? null],
	];
	for (const [list, asked] of lists) {
		const r = list ? stationOf(list, at, name) : null;
		if (!r) continue;
		if (replacing) drop();
		return openRental(r, asked);
	}
	const from = panel();
	void attempt(3_000, (signal) => graph().transit.rentalsAround(at, 120, signal)).then((answer) => {
		// The person has gone elsewhere meanwhile.
		if (panel() !== from) return;
		if (replacing) drop();
		const r = answer.ok ? stationOf(answer.value, at, name) : null;
		if (r) openRental(r, Date.now());
		else otherwise();
	});
}

// ----- the map -----

const [inView, setInView] = createSignal<Rental[]>([]);
/** The shared vehicles of the transit view. */
export { inView };
let known: { area: Bounds; when: number } | null = null;

/** The transit view, from the scale of a street: what is in sight and a little around it, every two minutes. */
export function loadMapRentals(area: Bounds): void {
	const now = Date.now();
	if (known && now - known.when < 120_000 && inside(known.area, { lat: area.south, lon: area.west }) && inside(known.area, { lat: area.north, lon: area.east })) return;
	const dy = (area.north - area.south) * 0.25;
	const dx = (area.east - area.west) * 0.25;
	const wide = { south: area.south - dy, west: area.west - dx, north: area.north + dy, east: area.east + dx };
	// An answer covers a few square kilometres at most.
	const km2 = (wide.north - wide.south) * 111.2 * (wide.east - wide.west) * 111.2 * Math.cos((((wide.north + wide.south) / 2) * Math.PI) / 180);
	if (km2 > 12) return;
	known = { area: wide, when: now };
	void attempt(12_000, (signal) => graph().transit.rentalsIn(wide, signal)).then((answer) => {
		if (answer.ok) setInView(answer.value);
		else known = null;
	});
}
