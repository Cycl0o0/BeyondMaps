import { site } from "../../shared/site.ts";
import { type Args, argumentsOf, kept, moment, type Reference, referenceOf, SCHEMAS, skyShown, TOOLS } from "../core/ask.ts";
import { gramsOf } from "../core/emissions.ts";
import { duration } from "../core/format.ts";
import { boundsAround, distance, quick } from "../core/geodesy.ts";
import { lambert93, plusCode, sun, utm } from "../core/grids.ts";
import { clock, isOpen, type OpeningHours, ranges, status } from "../core/hours.ts";
import { dms, type LatLon } from "../core/latlon.ts";
import { entries, type Found, keysOf, serviceLabel, whereOf } from "../core/place.ts";
import { nearestRentals } from "../core/rentals.ts";
import { arrivalAt, departureDelay, isWalk, legDelay, legSeconds, type Route, routerLabel, transfers, type TravelMode } from "../core/route.ts";
import type { Told } from "../core/alerts.ts";
import { folded } from "../core/text.ts";
import { labelOf } from "../core/weather.ts";
import type { Timing } from "../data/directions.ts";
import { respond } from "../data/grok.ts";
import { findReach, incidentsIn, type PointInfo } from "../data/ground.ts";
import { type Failure, ServiceError } from "../data/http.ts";
import type { Json } from "../data/json.ts";
import type { SearchResult } from "../data/repository.ts";
import { graph, mapAccess } from "../graph.ts";
import { answerSaid, type AskPanel, askPanel, chosenRoute, type Panel, type UseSaid, useSaid } from "../panels.ts";
import { saved } from "../state/places.ts";
import { fix, permission } from "../state/position.ts";
import { settings } from "../state/settings.ts";
import { capital, categoryName, count, failureText, format, language, say, type Text } from "../words.ts";
import { card } from "./card.ts";
import { requestOf } from "./directions.ts";
import { nearest } from "./home.ts";
import { map } from "./map.ts";
import { ageOf, isLive, phone, phonePosition } from "./phone.ts";
import { RENTALS_AROUND_M } from "./rentals.ts";
import { ask as own, giveUp, panel, panels, push, replace } from "./stack.ts";

// Topo, the assistant (ui/AskModel.kt): Grok writes, the app answers it with its own services, and shows what it found
// as it always does. What goes to xAI, through this site's server, is the conversation and what the tools found for it.
// The history stays on the phone: the web version has none.

/** Rounds of tools before an answer must come. */
const ROUNDS = 6;
/** What a tool tells the assistant, at most. */
const OUTPUT_MAX = 6_000;

/** What Topo may use: on a public site, where no phone shows itself, not the tool that reads one. */
const OFFERED = site.public ? SCHEMAS.filter((tool) => tool.name !== "my_phone") : SCHEMAS;
/** How much of a conversation goes along on a public site, which holds what a visitor sends to less (src/maps.ts). */
const OPEN_QUESTIONS = 4;

/** Topo answers only where the server has a key for xAI. */
export const topoReady = (): boolean => mapAccess()?.services.includes("grok") ?? false;

// ----- who the assistant is -----

const two = (n: number) => String(n).padStart(2, "0");

/** Who the assistant is, the moment, and how to answer. */
function instructions(): string {
	const now = new Date();
	const day = now.toLocaleDateString("en-GB", { weekday: "long" });
	const zone = Intl.DateTimeFormat().resolvedOptions().timeZone;
	const kept = saved().map((s) => `${s.name} (${s.role.toLowerCase()})`).join(", ") || "none";
	const own = phone();
	// A public site knows nobody: it has no owner to speak to, and no phone shows itself there.
	const phoneLine = site.public ? "" : own ? `Their phone${own.name ? `, "${own.name}",` : ""} shows itself live to this site.` : "Their phone does not show itself to this site.";
	return [
		site.public
			? 'You are Topo, the assistant inside BeyondMaps, a map app, on a site of it that anyone may use, in a browser. Speak to the person as "you"; their pronouns are they/them.'
			: 'You are Topo, the assistant inside BeyondMaps, the personal map app of its owner, here in its web version, in a browser; the app itself is on their Android phone. Speak to them as "you"; their pronouns are they/them.',
		`Now: ${day} ${now.getFullYear()}-${two(now.getMonth() + 1)}-${two(now.getDate())} ${two(now.getHours())}:${two(now.getMinutes())}, time zone ${zone}. The app speaks ${language() === "fr" ? "French" : "English"}; units are ${settings().units === "Imperial" ? "imperial" : "metric"}. Saved places: ${kept}. ${phoneLine}`,
		"Answer in the language of the person's last message, whatever the language of the app or of what the tools return, in one to four short sentences or a short list. When they write in French, say tu. Plain text: no emoji, no headings, no tables.",
		"Use the tools for every fact about places, addresses, positions, routes, public transport, traffic, shared vehicles and the map: never invent a name, an address, a time, a line or a distance, and never describe a place from its coordinates alone. The map services are HERE, TomTom, Mapbox and Esri; public transport and shared vehicles come from Transitous, walks and rides by bike from Valhalla. When services disagree, say so and name them.",
		"What the tools find is shown on the map and as rows under your answer: do not repeat long lists. Pick, compare, and give what matters: minutes, distances, when to leave, CO2e.",
		`In tool arguments, places are "here" (where the person is), "map" (the middle of what the map shows), ${site.public ? "" : '"phone" (where their phone is), '}"home", "work", a saved place's name, a name or an address, "lat,lon", or "#n" for the n-th place of the last search.`,
		site.public
			? "This site keeps nothing about the person, and no location history: the Android app keeps one, on the phone only. If they ask about their past days or their year, say so."
			: "Their location history stays in the app on their phone: this web version cannot read it. If they ask about their past days or their year, say so.",
		"The weather is AccuWeather's, and its terms forbid giving it to an AI model: the weather tool shows it to the person and tells you nothing of it. After calling it, say that the weather is on their screen and that the row opens the hours and days to come; never state, guess or recall a temperature, a sky or a forecast.",
		"If a tool fails, say which service did not answer. When a tool fails or finds nothing, say so: never give a time, a distance or a place that no tool returned.",
	].join("\n");
}

// ----- asking -----

/** The conversation as the API reads it. */
const inputs = new WeakMap<AskPanel, Json[]>();
function inputOf(p: AskPanel): Json[] {
	let input = inputs.get(p);
	if (!input) inputs.set(p, (input = []));
	return input;
}

/** From the search: what was typed is asked at once. */
export function openAsk(question?: string): void {
	const p = askPanel();
	if (panel().type === "search") replace(p);
	else push(p);
	if (question?.trim()) ask(p, question);
}

/** A new conversation: what was said goes, the map is left as it is. */
export function restart(p: AskPanel): void {
	giveUp(p);
	inputs.set(p, []);
	p.said = [];
	p.places = [];
	p.routes = [];
	p.rentals = [];
	p.reach = null;
	p.busy = false;
}

/** After a failure: the same conversation, asked again. */
export function retry(p: AskPanel): void {
	if (p.busy) return;
	p.said = p.said.filter((s) => s.kind !== "problem");
	void converse(p, own(p));
}

export function stop(p: AskPanel): void {
	giveUp(p);
	for (const s of p.said) if (s.kind === "use" && !s.done) s.done = true;
	p.busy = false;
}

export function ask(p: AskPanel, text: string): void {
	const question = text.trim();
	if (question === "" || p.busy) return;
	p.text = "";
	p.said = [...p.said, { kind: "question", text: question }];
	inputOf(p).push({ role: "user", content: question });
	// The map shows what is found; the answer is a gesture away.
	if (!card.wide) card.settle("Half");
	void converse(p, own(p));
}

type Call = { callId: string; name: string; arguments: string };

async function converse(p: AskPanel, signal: AbortSignal): Promise<void> {
	p.busy = true;
	const input = inputOf(p);
	try {
		for (let round = 1; round <= ROUNDS; round++) {
			const answer = answerSaid();
			let shown = false;
			const calls: Call[] = [];
			for await (const e of respond([{ role: "system", content: instructions() }, ...kept(input, ...(site.public ? [OPEN_QUESTIONS] : []))], OFFERED, signal)) {
				if (e.kind === "text") {
					if (!shown) p.said = [...p.said, answer];
					shown = true;
					answer.text += e.delta;
				} else if (e.kind === "call") calls.push(e);
			}
			if (signal.aborted) return;
			if (answer.text.trim() !== "") input.push({ role: "assistant", content: answer.text });
			if (calls.length === 0 || round === ROUNDS) break;
			// A search numbers the places that the other calls of the round may name: it goes first.
			const outputs = new Map<string, Json>();
			for (const batch of [calls.filter((c) => c.name === "search_places"), calls.filter((c) => c.name !== "search_places")]) {
				const done = await Promise.all(batch.map((c) => use(p, c, signal)));
				batch.forEach((c, i) => outputs.set(c.callId, done[i]));
			}
			if (signal.aborted) return;
			// The calls go in with what came of them: a call without its answer would be refused next time.
			for (const c of calls) input.push({ type: "function_call", call_id: c.callId, name: c.name, arguments: c.arguments });
			for (const c of calls) input.push({ type: "function_call_output", call_id: c.callId, output: JSON.stringify(outputs.get(c.callId) ?? null).slice(0, OUTPUT_MAX) });
		}
	} catch (e) {
		if (signal.aborted) return;
		if (!(e instanceof ServiceError)) console.warn("Topo", e);
		p.said = [...p.said, { kind: "problem", failure: e instanceof ServiceError ? e.failure : "BadAnswer" }];
	} finally {
		if (!signal.aborted) p.busy = false;
	}
}

const str = (a: Args, key: string): string | null => {
	const v = a[key];
	const t = typeof v === "string" ? v.trim() : typeof v === "number" ? String(v) : "";
	return t === "" ? null : t;
};
const int = (a: Args, key: string): number | null => {
	const v = a[key];
	const n = typeof v === "number" ? v : typeof v === "string" && v.trim() !== "" ? Number(v) : Number.NaN;
	return Number.isFinite(n) ? Math.round(n) : null;
};
const yes = (a: Args, key: string): boolean => a[key] === true || a[key] === "true";

/** Uses a tool, shows it, and tells the assistant what came of it. */
async function use(p: AskPanel, c: Call, signal: AbortSignal): Promise<Json> {
	const args = argumentsOf(c.arguments);
	if (!TOOLS.some((t) => t.name === c.name)) return { error: `There is no tool called ${c.name}.` };
	const asked = Object.entries(args)
		.map(([k, v]) => `${k}: ${typeof v === "string" ? v : JSON.stringify(v)}`)
		.join(" · ");
	const u = useSaid(c.name, capital(label(c.name, args, p)), asked);
	p.said = [...p.said, u];
	try {
		const out = await run(p, c.name, args, u, signal);
		u.done = true;
		return out;
	} catch (e) {
		const failure: Failure = e instanceof ServiceError ? e.failure : "BadAnswer";
		if (!(e instanceof ServiceError)) console.warn("Topo", c.name, e);
		u.failure = failure;
		u.done = true;
		// Not even AccuWeather's refusal is given to the model: its terms keep what it answers from AI models.
		const told = c.name === "weather" ? null : e instanceof ServiceError ? e.message : null;
		return { error: told ?? `BeyondMaps: ${failureText(failure)}` };
	}
}

const DIRECTIONS: Record<TravelMode, Text> = { Drive: "ask_use_drive", Transit: "ask_use_transit", Walk: "ask_use_walk", Cycle: "ask_use_cycle" };
const modeOf = (text: string | null): TravelMode => (text === "transit" ? "Transit" : text === "walk" ? "Walk" : text === "cycle" ? "Cycle" : "Drive");

/** What the person reads while a tool is used: « café » près de toi, À vélo vers la gare. */
function label(name: string, a: Args, p: AskPanel): string {
	const spot = (key: string) => {
		const t = str(a, key);
		return t ? word(t, p) : say("ask_you");
	};
	switch (name) {
		case "map_context":
			return say("ask_use_map");
		case "where_am_i":
			return say("ask_use_here");
		case "my_phone":
			return say("ask_use_phone");
		case "address":
			return say("ask_use_address", spot("place"));
		case "what_is_here":
			return say("ask_use_around", spot("place"));
		case "search_places":
			return say("ask_use_search", str(a, "query") ?? "", spot("near"));
		case "place_details":
			return say("ask_use_details", spot("place"));
		case "directions":
			return say(DIRECTIONS[modeOf(str(a, "mode"))], spot("to"));
		case "departures":
			return say("ask_use_departures", spot("at"));
		case "shared_vehicles":
			return say("ask_use_rentals", spot("near"));
		case "traffic":
			return say("ask_use_traffic", spot("near"));
		case "reach":
			return say("ask_use_reach", int(a, "minutes") ?? 15, spot("from"));
		case "saved_places":
			return say("ask_use_saved");
		case "weather":
			return say("ask_use_weather", spot("place"));
		case "show_on_map":
			return say("ask_use_show", spot("place"));
		default:
			return name;
	}
}

/** A place as the person would say it: `toi`, `la maison`, `#2`… or as written. */
function word(text: string, p: AskPanel): string {
	const r = referenceOf(text);
	switch (r.kind) {
		case "here":
			return say("ask_you");
		case "map":
			return say("ask_the_map");
		case "phone":
			return say("ask_your_phone");
		case "home":
			return say("home");
		case "work":
			return say("work");
		case "result":
			return p.places[r.index - 1]?.best.name ?? text;
		default:
			return text.slice(0, 40);
	}
}

// ----- places named in a question -----

interface Spot {
	/** Null: where the person is. */
	name: string | null;
	at: LatLon;
	found?: Found;
}

const missing = (what: string): never => {
	throw new ServiceError("NotFound", "BeyondMaps", what);
};

const ALL = "HERE, TomTom, Mapbox, Esri";

/** What the four services find for a text, near a point. */
async function search(text: string, near: LatLon | null, signal: AbortSignal): Promise<Found[]> {
	const got: { last: SearchResult | null } = { last: null };
	await graph().places.search(text, near, null, (r) => (got.last = r), signal);
	const last = got.last;
	if (last && last.places.length === 0 && last.failure) throw new ServiceError(last.failure, ALL);
	return last?.places ?? [];
}

/** The place a tool's argument names, found as the app would find it. */
async function locate(text: string | null, p: AskPanel, signal: AbortSignal, otherwise: Reference = { kind: "here" }): Promise<Spot> {
	const r = text ? referenceOf(text) : otherwise;
	const kept = saved();
	const center = map.center;
	switch (r.kind) {
		case "here": {
			const f = fix();
			if (f) return { name: null, at: f.position };
			// Without the browser's position: the phone's, while it is live; else what the map shows.
			const own = phone();
			const there = own && isLive(own) ? phonePosition(own) : null;
			if (own && there) return { name: own.name, at: there };
			return center ? { name: say("ask_the_map"), at: center } : missing("no position");
		}
		case "map":
			return center ? { name: say("ask_the_map"), at: center } : missing("no map");
		case "phone": {
			const own = phone();
			const there = phonePosition(own);
			return own && there ? { name: own.name, at: there } : missing("the phone does not show itself to this site");
		}
		case "home":
		case "work": {
			const s = kept.find((k) => k.role === (r.kind === "home" ? "Home" : "Work"));
			return s ? { name: s.name, at: s.position } : missing(`no ${r.kind} saved`);
		}
		case "at":
			return { name: null, at: r.at };
		case "result": {
			const f = p.places[r.index - 1];
			return f ? { name: f.best.name, at: f.best.entrance ?? f.best.position, found: f } : missing(`no place #${r.index}`);
		}
		case "named": {
			const name = folded(r.text);
			const s = kept.find((k) => folded(k.name) === name);
			if (s) return { name: s.name, at: s.position };
			const f = p.places.find((k) => folded(k.best.name) === name);
			if (f) return { name: f.best.name, at: f.best.entrance ?? f.best.position, found: f };
			const found = (await search(r.text, fix()?.position ?? center, signal))[0] ?? missing(`nothing found for ${r.text}`);
			return { name: found.best.name, at: found.best.entrance ?? found.best.position, found };
		}
	}
}

const round = (p: LatLon) => ({ lat: Math.round(p.lat * 1e4) / 1e4, lon: Math.round(p.lon * 1e4) / 1e4 });
const meters = (m: number) => Math.round(m);
const labelled = <T, U>(by: Partial<Record<keyof typeof serviceLabel, T>>, f: (value: T) => U): Record<string, U> => Object.fromEntries(entries(by).map(([s, v]) => [serviceLabel[s], f(v)]));
const titles = (told: Told[]) => {
	const here = told.filter((t) => t.concern === "Here").map((t) => t.alert.title);
	return here.length > 0 ? here : null;
};

/** The address of a point by each service, and whether they agree. */
async function addresses(at: LatLon): Promise<{ address: string | null; by_service: Record<string, string>; services_agree: boolean }> {
	const { found, failure } = await graph().places.address(at);
	if (!found && failure) throw new ServiceError(failure, ALL);
	const by = labelled(found?.by ?? {}, (place) => whereOf(place) ?? place.name);
	return { address: found ? (whereOf(found.best) ?? found.best.name) : null, by_service: by, services_agree: new Set(Object.values(by).map((w) => folded(w).slice(0, 24))).size <= 1 };
}

/** The map goes to the point a tool is about, close enough to see what is there. */
const look = (at: LatLon) => map.goTo(at, Math.max(map.zoom, 16));

const DAYS = ["monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday"];

/** When a closed place opens: `today 08:30`, `tomorrow 10:00`, `monday 09:00`. */
function opens(h: OpeningHours, now: Date): string | null {
	const s = status(h, now);
	if (s.state !== "closed" || !s.at) return null;
	return `${s.inDays === 0 ? "today" : s.inDays === 1 ? "tomorrow" : DAYS[s.at.day - 1]} ${clock(s.at)}`;
}

/** What the person has open under the conversation. */
function lookingAt(q: Panel): Json {
	switch (q.type) {
		case "place": {
			const b = q.found.best;
			return { place: b.name, kind: b.kind, category: b.category ?? null, address: whereOf(b), position: round(b.position), services: keysOf(q.found.by).map((s) => serviceLabel[s]) };
		}
		case "directions": {
			const r = chosenRoute(q);
			return r ? { route: `${q.mode.toLowerCase()} to ${q.stops.at(-1)?.name ?? "a point"}`, duration_min: Math.round(r.durationS / 60), distance_m: meters(r.distanceM), via: r.summary || null } : null;
		}
		case "results":
			return { search: "text" in q.query ? q.query.text : categoryName(q.query.category), results: q.result?.places.length ?? 0 };
		case "stop":
			return { stop: q.name, position: round(q.position) };
		case "rental":
			return { shared_vehicles: q.rental.station ?? q.rental.operator.name, operator: q.rental.operator.name };
		case "reach":
			return { reach_from: q.name ?? "the person", minutes: q.minutes, mode: q.mode.toLowerCase() };
		case "incident":
			return { incident: q.incident.text, road: q.incident.road ?? null };
		case "phone":
			return { phone: "the panel of their phone" };
		default:
			return null;
	}
}

/** A route in a few figures, for the assistant: what it needs to compare and tell. */
function brief(r: Route): Json {
	const f = format();
	const grams = gramsOf(r, settings().car);
	const late = r.typicalS ? Math.round((r.durationS - r.typicalS) / 60) : 0;
	const legs = r.legs
		.filter((l) => !isWalk(l) || legSeconds(l) >= 120)
		.map((l) => ({
			way: isWalk(l) ? "walk" : l.mode.toLowerCase(),
			line: l.line,
			towards: l.headsign,
			from: l.from.name,
			to: l.to.name,
			leaves: f.time(l.departure),
			arrives: f.time(l.arrival),
			delay_min: legDelay(l),
			cancelled: l.cancelled || null,
			disruptions: titles(l.told),
		}));
	return {
		duration_min: Math.round(r.durationS / 60),
		distance_m: meters(r.distanceM),
		arrival: f.time(arrivalAt(r, Date.now())),
		departure: r.departure ? f.time(r.departure) : null,
		via: r.summary || null,
		co2e_g: grams === null ? null : Math.round(grams),
		late_vs_usual_min: late !== 0 ? late : null,
		toll: r.toll ? `${r.toll.amount} ${r.toll.currency}` : r.hasToll ? "yes" : null,
		incidents: r.incidents.length || null,
		quiet_by_bike: r.quiet || null,
		// The services that give this same way, and the time each says it takes.
		by: r.said && r.said.length > 0 ? Object.fromEntries(r.said.map((e) => [routerLabel[e.router], Math.round(e.durationS / 60)])) : null,
		transfers: r.legs.length > 0 ? transfers(r) : null,
		legs: legs.length > 0 ? legs : null,
	};
}

// ----- the tools -----

async function run(p: AskPanel, name: string, a: Args, u: UseSaid, signal: AbortSignal): Promise<Json> {
	const f = format();
	switch (name) {
		case "map_context": {
			const all = panels();
			const under = all[all.indexOf(p) - 1];
			const center = map.center;
			const here = fix()?.position;
			u.told = center ? `${center.lat.toFixed(4)}, ${center.lon.toFixed(4)}` : null;
			return {
				map_center: center ? round(center) : null,
				zoom: Math.round(map.zoom * 10) / 10,
				view: settings().view.toLowerCase(),
				base_map: settings().base,
				looking_at: under ? lookingAt(under) : null,
				position_known: here !== undefined,
				person_to_center_m: here && center ? meters(distance(here, center)) : null,
			};
		}
		case "where_am_i": {
			const elsewhere = site.public ? "" : permission() === "refused" ? "; my_phone may know" : "; my_phone may";
			const own = fix() ?? missing(`${permission() === "refused" ? "this browser refuses the position to the site" : "this browser does not know where the person is"}${elsewhere}`);
			look(own.position);
			const said = await addresses(own.position);
			u.told = said.address;
			return {
				position: round(own.position),
				accuracy_m: own.accuracyM === null ? null : Math.round(own.accuracyM),
				speed_kmh: own.speed === null ? null : Math.round(own.speed * 3.6),
				heading_deg: own.course === null ? null : Math.round(own.course),
				altitude_m: own.altitudeM === null ? null : Math.round(own.altitudeM),
				address: said,
			};
		}
		case "my_phone": {
			const own = phone();
			const there = phonePosition(own);
			if (!own?.last || !there) return missing("the phone does not show itself to this site: on the phone, Yours, Sharing live, then My phone on the web");
			const said = own.last.payload;
			look(there);
			u.shown = { kind: "phone" };
			u.told = ageOf(own);
			const address = await addresses(there).catch(() => null);
			return {
				name: own.name,
				live: isLive(own),
				last_seen: ageOf(own),
				position: round(there),
				accuracy_m: said.acc === undefined ? null : Math.round(said.acc),
				speed_kmh: said.spd === undefined ? null : Math.round(said.spd * 3.6),
				battery_percent: said.bat ?? null,
				charging: said.chg ?? null,
				address_from_phone: said.addr ?? null,
				going_to: own.trip.dest,
				arrives_at: own.trip.eta ? f.time(own.trip.eta) : null,
				still_since: own.trip.still ? f.time(own.trip.still) : null,
				address,
			};
		}
		case "address": {
			const spot = await locate(str(a, "place"), p, signal);
			look(spot.at);
			const said = await addresses(spot.at);
			u.told = said.address;
			return said;
		}
		case "what_is_here": {
			const spot = await locate(str(a, "place"), p, signal);
			look(spot.at);
			const got: { info: PointInfo | null } = { info: null };
			await graph().points.at(spot.at, (info) => (got.info = info));
			const info = got.info;
			const day = sun(new Date(), spot.at);
			const grid = utm(spot.at);
			const lambert = lambert93(spot.at);
			u.told = info?.around.find((n) => n.name)?.name ?? null;
			return {
				point: round(spot.at),
				dms: dms(spot.at),
				plus_code: plusCode(spot.at),
				utm: grid ? `${grid.zone} ${Math.round(grid.east)} ${Math.round(grid.north)}` : null,
				lambert93: lambert ? `${Math.round(lambert.east)} ${Math.round(lambert.north)}` : null,
				elevation_m_by_service: info ? labelled(info.heights, Math.round) : null,
				around: info ? info.around.slice(0, 25).map((n) => ({ name: n.name, what: n.kind ?? n.trait, distance_m: meters(n.distance), services: n.by.map((s) => serviceLabel[s]) })) : null,
				services_failed: info ? labelled(info.failed, failureText) : null,
				sunrise: day.rise === null ? null : f.time(day.rise),
				sunset: day.set === null ? null : f.time(day.set),
			};
		}
		case "search_places": {
			const near = await locate(str(a, "near"), p, signal);
			const query = str(a, "query") ?? missing("nothing to look for");
			let list = await search(query, near.at, signal);
			// A word may match a place across the world: those around are kept when there are any.
			const around = list.filter((x) => quick(x.best.position, near.at) <= 50_000);
			if (around.length > 0) list = around;
			const now = new Date();
			const open = (x: Found) => (x.best.hours ? isOpen(status(x.best.hours, now)) : null);
			// None is open: those that are closed are told, with when they open, rather than nothing.
			const shut = yes(a, "open_now") && list.length > 0 && list.every((x) => open(x) === false);
			if (yes(a, "open_now") && !shut) list = list.filter((x) => open(x) !== false);
			list = list.slice(0, 8);
			p.places = list;
			u.shown = { kind: "places", list };
			u.told = count("ask_places", list.length);
			const person = near.name === null ? fix()?.position : undefined;
			if (list.length > 0) map.fit([...list.map((x) => x.best.position), ...(person ? [person] : [])], { maxZoom: 16 });
			return {
				near: near.name ?? "the person",
				none_open_now: shut || null,
				places: list.map((x, i) => ({
					n: i + 1,
					name: x.best.name,
					what: x.best.category ?? x.best.kind,
					address: whereOf(x.best),
					distance_m: meters(distance(near.at, x.best.position)),
					open_now: open(x),
					opens: x.best.hours ? opens(x.best.hours, now) : null,
					rating: x.best.rating ?? null,
					services: keysOf(x.by).map((s) => serviceLabel[s]),
				})),
			};
		}
		case "place_details": {
			const spot = await locate(str(a, "place"), p, signal);
			if (!spot.found && !spot.name) return missing("a bare point has no details: use address or what_is_here");
			const known: Found = spot.found ?? { best: { name: spot.name!, position: spot.at, kind: "Place", service: null, address: {} }, by: {} };
			const found = await graph().places.describe(known);
			const b = found.best;
			// The places keep their numbers: the one described takes the place of what it was, or comes last.
			const i = spot.found ? p.places.indexOf(spot.found) : -1;
			p.places = i >= 0 ? p.places.map((x, k) => (k === i ? found : x)) : [...p.places, found];
			u.shown = { kind: "places", list: [found] };
			u.told = b.name;
			const here = fix()?.position;
			return {
				name: b.name,
				what: b.category ?? b.kind,
				address: whereOf(b),
				phone: b.phone ?? null,
				website: b.website ?? null,
				rating: b.rating ?? null,
				reviews: b.reviews ?? null,
				price: b.price ?? null,
				open_now: b.hours ? isOpen(status(b.hours, new Date())) : null,
				opens: b.hours ? opens(b.hours, new Date()) : null,
				hours: b.hours ? Object.fromEntries(DAYS.map((d, k) => [d, ranges(b.hours!, k + 1).join(", ") || "closed"])) : null,
				services: keysOf(found.by).map((s) => serviceLabel[s]),
				distance_from_person_m: here ? meters(distance(here, b.position)) : null,
			};
		}
		case "directions": {
			const [from, to] = await Promise.all([locate(str(a, "from"), p, signal), locate(str(a, "to"), p, signal, { kind: "map" })]);
			const mode = modeOf(str(a, "mode"));
			const arrive = moment(str(a, "arrive_by"));
			const leave = moment(str(a, "leave_at"));
			const timing: Timing = arrive !== null ? { when: "arrive", at: arrive } : leave !== null ? { when: "depart", at: leave } : { when: "now" };
			const request = requestOf([from.at, to.at], mode, timing);
			// Every service's ways, as many as answer within a few seconds.
			let found: Route[] = [];
			const routes = await Promise.race([
				graph().routes.all(request, (all) => (found = all), signal),
				new Promise<null>((resolve) => setTimeout(() => resolve(null), 9_000)),
			]);
			if (routes && !routes.ok) throw new ServiceError(routes.failure, mode === "Transit" ? "Transitous" : "Mapbox");
			const list = routes?.ok ? routes.value : found;
			const first = list[0] ?? missing("no route");
			p.routes = list;
			u.shown = { kind: "routes", list, from: { name: from.name, position: from.at, kind: "Place" }, to: { name: to.name, position: to.at, kind: "Place" }, mode };
			u.told = duration(first.durationS, language() === "fr");
			map.fit(first.geometry);
			// What each service says of the first way, or of its own quickest when it gives another.
			const routers = [...new Set(list.flatMap((r) => (r.said ?? []).map((e) => e.router)))];
			const services = Object.fromEntries(
				routers.map((router) => {
					const own = (first.said ?? []).find((e) => e.router === router);
					const e = own ?? list.flatMap((r) => (r.said ?? []).filter((x) => x.router === router)).reduce((a, b) => (b.durationS < a.durationS ? b : a));
					return [routerLabel[router], { duration_min: Math.round(e.durationS / 60), distance_m: meters(e.distanceM), same_way_as_first: own !== undefined }];
				}),
			);
			return {
				from: from.name ?? "the person",
				to: to.name,
				mode: mode.toLowerCase(),
				routes: list.slice(0, 3).map(brief),
				services: routers.length > 1 ? services : null,
			};
		}
		case "departures": {
			const spot = await locate(str(a, "at"), p, signal);
			const board = nearest(await graph().transit.around(spot.at, 300, 50, signal), spot.at) ?? missing(`no departures near ${spot.name ?? "the person"}`);
			u.shown = { kind: "lines", board };
			u.told = board.stop;
			const now = Date.now();
			return {
				stop: board.stop,
				distance_m: meters(distance(spot.at, board.position)),
				lines: board.lines.slice(0, 10).map((l) => ({
					line: l.line,
					towards: l.headsign,
					next: l.next
						.filter((d) => d.time > now - 60_000)
						.slice(0, 3)
						.map((d) => ({ time: f.time(d.time), real_time: d.realtime, delay_min: departureDelay(d), cancelled: d.cancelled || null })),
					disruptions: titles(l.told),
				})),
			};
		}
		case "shared_vehicles": {
			const spot = await locate(str(a, "near"), p, signal);
			const all = await graph().transit.rentalsAround(spot.at, RENTALS_AROUND_M, signal);
			const near = nearestRentals(all, spot.at);
			p.rentals = all;
			u.shown = { kind: "rentals", list: near };
			u.told = count("ask_spots", near.length);
			map.fit([spot.at, ...near.slice(0, 6).map((r) => r.at)], { maxZoom: 17 });
			return {
				near: spot.name ?? "the person",
				spots: near.slice(0, 8).map((r) => ({
					operator: r.operator.name,
					station: r.station,
					vehicles: r.fleet.map((v) => `${v.count} ${v.ride.toLowerCase()}${v.electric ? " electric" : ""}`),
					free_docks: r.docks,
					distance_m: meters(distance(spot.at, r.at)),
				})),
			};
		}
		case "traffic": {
			const spot = await locate(str(a, "near"), p, signal);
			const all = await incidentsIn(boundsAround(spot.at, 5_000), language(), signal);
			const list = [...all].sort((x, y) => quick(x.at, spot.at) - quick(y.at, spot.at)).slice(0, 12);
			u.told = count("incidents", list.length);
			return {
				near: spot.name ?? "the person",
				incidents: list.map((i) => ({ what: i.kind, text: i.text, road: i.road ?? null, delay_min: i.delayS == null ? null : Math.round(i.delayS / 60), distance_m: meters(distance(spot.at, i.at)) })),
			};
		}
		case "reach": {
			const spot = await locate(str(a, "from"), p, signal);
			const minutes = Math.min(60, Math.max(5, int(a, "minutes") ?? 15));
			const mode = modeOf(str(a, "mode"));
			const reach = await findReach(graph().transit, spot.at, mode, minutes, signal);
			p.reach = reach;
			const stops = [...reach.stops].sort((x, y) => x.minutes - y.minutes);
			// A train may go very far: the map shows what is near.
			const shown = reach.areas.length > 0 ? reach.areas.flat(2) : stops.slice(0, 30).map((s) => s.at);
			if (shown.length > 0) map.fit([spot.at, ...shown], { maxZoom: 15, extra: 20 });
			u.told = say("ask_reach_told", minutes);
			const outline = reach.areas.at(-1)?.flat() ?? [];
			const far = outline.reduce((most, q) => Math.max(most, distance(spot.at, q)), 0);
			return {
				from: spot.name ?? "the person",
				minutes,
				mode: mode.toLowerCase(),
				farthest_m: outline.length > 0 ? meters(far) : null,
				stops: stops.length > 0 ? stops.slice(0, 20).map((s) => ({ name: s.name, minutes: s.minutes })) : null,
			};
		}
		case "saved_places": {
			const all = saved();
			const here = fix()?.position;
			u.told = count("ask_places", all.length);
			return { places: all.map((s) => ({ name: s.name, role: s.role.toLowerCase(), address: s.where, distance_from_person_m: here ? meters(distance(here, s.position)) : null })) };
		}
		case "weather": {
			const spot = await locate(str(a, "place"), p, signal);
			const { weather } = graph();
			const place = await weather.place(spot.at);
			u.shown = { kind: "sky", at: spot.at, glance: { place, now: await weather.now(place) } };
			// The town AccuWeather answers for, when it is not the name that was asked.
			const town = labelOf(place);
			u.told = town.toLowerCase() === spot.name?.toLowerCase() ? null : town;
			return skyShown(spot.name);
		}
		case "show_on_map": {
			const spot = await locate(str(a, "place"), p, signal);
			map.goTo(spot.at, Math.min(18, Math.max(3, int(a, "zoom") ?? 16)));
			u.told = spot.name;
			return { shown: spot.name ?? "the point", point: round(spot.at) };
		}
		default:
			return { error: "unknown tool" };
	}
}
