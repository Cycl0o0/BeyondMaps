import { quick } from "../core/geodesy.ts";
import type { LatLon } from "../core/latlon.ts";
import { type Found, foundOf, whereOf } from "../core/place.ts";
import { attempt } from "../data/http.ts";
import { graph } from "../graph.ts";
import { type HerePanel, herePanel } from "../panels.ts";
import { newPlace, removePlace, saved, savedAt, savePlace } from "../state/places.ts";
import { fix } from "../state/position.ts";
import { say } from "../words.ts";
import { map } from "./map.ts";
import { panel, push, tell } from "./stack.ts";

/** Where the person is, with all that is known of it (ui/TimelineModel.kt). */

export function openHere(): void {
	if (panel().type === "here") return;
	const p = herePanel();
	push(p);
	map.follow("Position");
	lookAround(p);
}

/** Asks what is at and around the position, after a real move. */
export function lookAround(p: HerePanel): void {
	const now = fix();
	if (!now) return;
	const fast = (now.speed ?? 0) > 4;
	const moved = p.at ? quick(p.at, now.position) : Number.POSITIVE_INFINITY;
	if (moved < Math.max(20, (now.accuracyM ?? 0) * 0.7) || (p.at && Date.now() - p.asked < (fast ? 15_000 : 8_000))) return;
	const at = now.position;
	p.at = at;
	p.asked = Date.now();
	p.looking = !fast;
	void address(p, at, fast);
	if (fast) return;
	if (moved > 60) p.info = null;
	void graph().points.at(at, (info) => {
		if (p.at === at && (!info.waiting || p.info?.waiting !== false)) p.info = info;
	});
}

async function address(p: HerePanel, at: LatLon, fast: boolean): Promise<void> {
	const { places } = graph();
	// On the road one service tells the street; at rest all of them do.
	if (fast) {
		const street = await attempt(10_000, (signal) => places.addressBy(at, signal));
		if (p.at === at && street.ok && street.value) p.found = foundOf(street.value);
		return;
	}
	const { found, failure } = await places.address(at);
	if (p.at !== at) return;
	if (found) {
		p.found = found;
		p.failure = null;
	} else if (!p.found) p.failure = failure;
}

/** Remembers where the car or the bike is left, or forgets it when it is here. */
export function park(at: LatLon, where: string | null): void {
	const before = saved().find((p) => p.role === "Parked");
	if (before && quick(before.position, at) < 30) {
		removePlace(before.id);
		tell(say("parked_forgotten"));
	} else {
		savePlace(newPlace({ name: say("parked"), position: at, kind: "Parking", role: "Parked", where }));
		tell(say("parked_kept"));
	}
}

export function keepHere(at: LatLon, found: Found | null): void {
	if (!savedAt(at)) savePlace(newPlace({ name: found?.best.address.line ?? say("dropped_pin"), position: at, kind: "Address", where: found ? whereOf(found.best) : null }));
	tell(say("saved"));
}
