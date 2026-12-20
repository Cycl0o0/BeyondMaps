import { factsOf } from "../core/agreement.ts";
import { quick } from "../core/geodesy.ts";
import type { LatLon } from "../core/latlon.ts";
import { type Address, entries, type Found, isAddress, isTransit, type Kind, type Place, whereOf } from "../core/place.ts";
import type { Nearby } from "../core/surroundings.ts";
import { checked } from "../data/places.ts";
import { attempt, json, valueOr } from "../data/http.ts";
import { num } from "../data/json.ts";
import { type Critic, CRITICS } from "../data/reviews.ts";
import { graph, mapAccess } from "../graph.ts";
import type { MapFeature } from "../map/controller.ts";
import { FIND, type PlacePanel, placePanel, type Purpose, sourcesPanel } from "../panels.ts";
import { BUSY, failed, ready } from "../state/observed.ts";
import { newPlace, removePlace, savedAt, type SavedPlace, savePlace } from "../state/places.ts";
import { fix } from "../state/position.ts";
import { addRecent, type Recent } from "../state/recents.ts";
import { settings } from "../state/settings.ts";
import { say } from "../words.ts";
import { requestOf, setStop } from "./directions.ts";
import { forgetTimes } from "./home.ts";
import { map } from "./map.ts";
import { measureTo } from "./tools.ts";
import { submit } from "./search.ts";
import { backTo, drop, home, isOpen, panel, push, replace } from "./stack.ts";
import { openStop } from "./transit.ts";
import { openStation } from "./rentals.ts";
import { isStation } from "../core/rentals.ts";

/** A place known by its name and where it is, before anyone is asked. */
export const bare = (name: string, position: LatLon, kind: Kind, where: string | null = null): Found => ({ best: { name, position, kind, service: null, address: {}, fullAddress: where }, by: {} });

export function openRecent(r: Recent, purpose: Purpose): void {
	if (r.position) openFound(bare(r.text, r.position, r.kind ?? "Place", r.where), purpose);
	else submit(r.text, purpose);
}

export const openSaved = (s: SavedPlace): void => openFound(bare(s.name, s.position, s.kind, s.where), FIND);

/** Something the map names was touched. */
export function openFeature(f: MapFeature): void {
	const p = panel();
	if (p.type === "measure") return measureTo(p, f.position);
	if (p.type === "directions" && p.stops.includes(null)) return setStop(p, p.stops.indexOf(null), { name: f.name, position: f.position, kind: f.kind });
	const replacing = p.type === "place" || p.type === "incident" || p.type === "stop";
	const found = bare(f.name, f.position, f.kind);
	// A station of shared bikes shows what it holds.
	if (f.station) return openStation(found, f.nameless, replacing, () => openFound(found, FIND, { move: false, nameless: f.nameless }));
	if (replacing) drop();
	openFound(found, FIND, { move: false, nameless: f.nameless });
}

/** A place of HERE, TomTom or Esri touched on the map: its card, which the other services then complete. */
export function openMapPlace(found: Found): void {
	const p = panel();
	if (p.type === "measure") return measureTo(p, found.best.position);
	if (p.type === "directions" && p.stops.includes(null)) return setStop(p, p.stops.indexOf(null), { name: found.best.name, position: found.best.position, kind: found.best.kind });
	if (p.type === "place" || p.type === "incident" || p.type === "stop") drop();
	openFound(found, FIND, { move: false });
}

export function openFound(found: Found, purpose: Purpose = FIND, { move = true, nameless = false } = {}): void {
	const place = found.best;
	if (purpose.for === "stop") {
		backTo(purpose.directions);
		return setStop(purpose.directions, purpose.index, { name: place.name, position: place.entrance ?? place.position, kind: place.kind });
	}
	if (purpose.for === "keep") {
		savePlace(newPlace({ name: say(purpose.role === "Home" ? "home" : "work"), position: place.position, kind: place.kind, role: purpose.role, where: whereOf(place) ?? place.name }));
		forgetTimes();
		return home();
	}
	addRecent(place.name, place.position, place.kind, whereOf(place));
	if (isTransit(place.kind)) return openStop(place.name, place.position, null, place.kind, move);
	if (isStation(place.category)) return openStation(found, nameless, false, () => showPlace(found, { move, nameless }));
	showPlace(found, { move, nameless });
}

function showPlace(found: Found, { move = true, nameless = false } = {}): void {
	const place = found.best;
	const p = placePanel(found, { nameless });
	if (panel().type === "search") replace(p);
	else push(p);
	if (move) map.goTo(place.position, place.kind === "Area" ? 12.5 : null);
	learn(p);
}

export function dropPin(at: LatLon, name: string | null, purpose: Purpose = FIND): void {
	const found = bare(name ?? say("dropped_pin"), at, name === null ? "Address" : "Place");
	if (purpose.for !== "find") return openFound(found, purpose);
	const shown = panel();
	if (shown.type === "place" && shown.pinned) drop();
	const p = placePanel(found, { pinned: name === null });
	if (panel().type === "search") replace(p);
	else push(p);
	map.goTo(at);
	learn(p);
}

/** Something around a point was touched. */
export function openAround(n: Nearby): void {
	if (!n.at) return;
	if (n.trait === "Stop") openStop(n.name ?? "", n.at, null, n.kind?.includes("tram") ? "Tram" : n.kind?.includes("rail") ? "Rail" : "Bus");
	else if (n.trait === "Place" || n.trait === "Airport") openFound(bare(n.name ?? "", n.at, n.trait === "Airport" ? "Airport" : "Place"));
	else map.goTo(n.at, 18);
}

/** Asks everything there is to know about a place. */
function learn(p: PlacePanel): void {
	const place = p.found.best;
	void height(p, place);
	void timeThere(p, place);
	void facts(p, place);
}

async function height(p: PlacePanel, place: Place): Promise<void> {
	if (p.pinned || isAddress(place.kind)) {
		await graph().points.at(place.position, (info) => {
			p.info = info;
		});
		return;
	}
	if (!settings().technical) return;
	const answer = await attempt(8_000, async (signal) => checked(await json("Esri", "esri", "at-point", { query: { lon: place.position.lon, lat: place.position.lat }, signal })));
	p.elevation = num(valueOr(answer, null)?.result?.point?.z);
}

async function timeThere(p: PlacePanel, place: Place): Promise<void> {
	const here = fix()?.position;
	if (!here) return;
	const last = settings().mode;
	const mode = quick(here, place.position) < 900 ? "Walk" : last === "Transit" ? "Drive" : last;
	const answer = await graph().routes.routes({ ...requestOf([here, place.entrance ?? place.position], mode), alternatives: false });
	if (answer.ok && answer.value[0]) p.eta = { mode, seconds: answer.value[0].durationS };
}

async function facts(p: PlacePanel, place: Place): Promise<void> {
	const { places, reviews } = graph();
	const heard = (service: PlacePanel["heard"][number]) => {
		p.heard = [...p.heard, service];
	};
	if (isAddress(place.kind) && place.kind !== "Area") {
		const { found, failure } = await places.address(place.position, heard);
		if (found) {
			// A point is called by the address most services give it.
			const named: Place = p.pinned ? { ...found.best, name: factsOf(found.by).address?.value ?? found.best.name, position: place.position, kind: "Address" } : { ...found.best, name: place.name, position: place.position, kind: place.kind };
			p.found = { best: named, by: found.by };
		}
		p.failure = failure;
		p.checking = false;
		return;
	}
	p.found = await places.describe(p.found, p.nameless ? 25 : undefined, heard);
	// A place read off the map, which nobody knows by name: its address at least.
	if (entries(p.found.by).length === 0) {
		const { found, failure } = await places.address(place.position);
		if (found) p.found = { ...p.found, best: { ...p.found.best, address: found.best.address, fullAddress: found.best.fullAddress ?? null } };
		else p.failure = failure;
	}
	p.checking = false;
	// The card was closed before anyone could read it.
	if (!isOpen(p)) return;
	// Asked by the name the services know: a place read off the map may carry another.
	if (!p.nameless && reviews.covers(p.found.best.kind)) for (const critic of critics()) void askCritic(p, critic);
	p.extras = await places.extras(p.found);
}

/** The review sites that answer on this site: one it has no key for, or takes nothing of, is left alone. */
function critics(): readonly Critic[] {
	const doors = mapAccess()?.services;
	return doors ? CRITICS.filter((critic) => doors.includes(critic === "Yelp" ? "yelp" : "tripadvisor")) : CRITICS;
}

/** Brings what a review site thinks of a place, then what its visitors wrote. */
async function askCritic(p: PlacePanel, critic: Critic): Promise<void> {
	if (!isOpen(p)) return;
	const { reviews } = graph();
	const { [critic]: _, ...unread } = p.unread;
	p.unread = unread;
	p.opinions = { ...p.opinions, [critic]: BUSY };
	const answer = await attempt(12_000, (signal) => reviews.about(critic, p.found.best, signal));
	p.opinions = { ...p.opinions, [critic]: answer.ok ? ready(answer.value) : failed(answer.failure) };
	if (!answer.ok) p.unread = { ...p.unread, [critic]: answer.failure };
	if (!answer.ok || !answer.value) return;
	const opinion = answer.value;
	const written = await attempt(12_000, (signal) => reviews.read(opinion, signal));
	if (written.ok) p.reviews = { ...p.reviews, [critic]: written.value };
	else p.unread = { ...p.unread, [critic]: written.failure };
}

/** Asks again the review sites that gave no answer. */
export function askAgain(p: PlacePanel): void {
	for (const critic of CRITICS) if (p.unread[critic]) void askCritic(p, critic);
}

export function toggleSaved(p: PlacePanel): void {
	const place = p.found.best;
	const kept = savedAt(place.position);
	if (kept) removePlace(kept.id);
	else savePlace(newPlace({ name: place.name, position: place.position, kind: place.kind, where: whereOf(place) }));
}

export const openSources = (p: PlacePanel): void => push(sourcesPanel(p));

/** An address without its country, when that is the one of the browser. */
export const homely = (where: string, a: Address, own: string): string => (a.country && a.countryCode === own && where.endsWith(`, ${a.country}`) ? where.slice(0, -a.country.length - 2) : where);
