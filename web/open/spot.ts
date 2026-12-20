// The page a link to a place or a way opens (shared/spot.ts): the map, and over it the card that says what and where.
// What it shows is all in the link, after its #, which no server sees: the server only says whether its map may be Mapbox's.
import * as icons from "../shared/generated/icons.ts";
import { inkOn } from "../shared/palette.ts";
import { type At, decodeLine, decodeSpot, type PlaceSpot, type RouteSpot, type Spot, type SpotLeg } from "../shared/spot.ts";
import { Card } from "./card.ts";
import { type Ground, type Insets, type MakeGround, type Point } from "./map.ts";
import { decimal, Figures, imperialIn, languageOf, together, wordsIn } from "./words.ts";

const language = languageOf(navigator.languages);
const words = wordsIn(language);
const said = words.spot;
const figures = new Figures(language, imperialIn(navigator.languages));
/** The server does not say whether there is a map for longer than this. */
const ASK_MS = 8_000;

const root = document.documentElement;
const dark = matchMedia("(prefers-color-scheme: dark)");
const calm = matchMedia("(prefers-reduced-motion: reduce)");
const wide = matchMedia("(min-width: 600px)");

function element<T extends Element = HTMLElement>(id: string): T {
	const found = document.getElementById(id);
	if (!found) throw new Error(`no #${id}`);
	return found as unknown as T;
}

/** Only ever text: what a link holds is shown, never read as a page. */
function say(target: Element, text: string): void {
	target.textContent = text;
}

function draw(target: Element, path: string): void {
	target.querySelector("path")?.setAttribute("d", path);
}

root.lang = language;
root.dataset.theme = dark.matches ? "dark" : "light";
element("unstarted").remove();

const ui = {
	say: element("say"),
	kind: element("kind"),
	title: element("title"),
	under: element("under"),
	quiet: element("quiet"),
	figures: element("figures"),
	actions: element("actions"),
	directions: element<HTMLAnchorElement>("directions"),
	call: element<HTMLAnchorElement>("call"),
	website: element<HTMLAnchorElement>("website"),
	copy: element<HTMLButtonElement>("copy"),
	legs: element("legs"),
	app: element("app"),
	controls: element("controls"),
	credits: element("credits"),
	whose: element<HTMLImageElement>("whose"),
	announcer: element("announcer"),
};

draw(ui.directions, icons.Directions);
draw(ui.call, icons.Phone);
draw(ui.website, icons.Globe);
draw(ui.copy, icons.Copy);
draw(ui.quiet, icons.Leaf);
draw(element("closer"), icons.Plus);
draw(element("farther"), icons.Minus);
say(ui.directions.querySelector(".label")!, words.directions);
say(ui.call.querySelector(".label")!, said.call);
say(ui.website.querySelector(".label")!, said.website);
say(ui.copy.querySelector(".label")!, said.copy);
say(ui.app, said.app);
element("handle").setAttribute("aria-label", words.handle);
element("closer").setAttribute("aria-label", words.closer);
element("farther").setAttribute("aria-label", words.farther);

// ----- the card -----

let cover = 0;

/** What the card leaves of the map. */
function insets(): Insets {
	return wide.matches ? { top: 0, right: 0, bottom: 0, left: 402 } : { top: 8, right: 0, bottom: Math.min(cover, innerHeight * 0.62) + 8, left: 0 };
}

new Card({ card: element("card"), handle: element<HTMLButtonElement>("handle"), head: element("head"), body: element("body"), content: element("content"), foot: element("foot") }, (height) => {
	cover = height;
	root.style.setProperty("--under", `${Math.round(height + 8)}px`);
	frame(false);
});
wide.addEventListener("change", () => frame(false));

/** A figure under its name, as the app sets a few side by side. */
function figure(name: string, value: string): HTMLElement {
	const box = document.createElement("div");
	const dt = document.createElement("dt");
	const dd = document.createElement("dd");
	dt.className = "small soft";
	dd.className = "number";
	dt.textContent = name;
	dd.textContent = value;
	box.append(dt, dd);
	return box;
}

/** Where the person who opens it goes with their own map app. */
function directionsTo(to: At, from: At | null, way: RouteSpot["m"]): string {
	const point = (p: At) => `${p[0].toFixed(6)},${p[1].toFixed(6)}`;
	if (/iPhone|iPad|Macintosh/.test(navigator.userAgent)) {
		const flag = way === "drive" ? "d" : way === "transit" ? "r" : way === "walk" ? "w" : null;
		return `https://maps.apple.com/?${from ? `saddr=${point(from)}&` : ""}daddr=${point(to)}${flag ? `&dirflg=${flag}` : ""}`;
	}
	const mode = { drive: "driving", transit: "transit", walk: "walking", cycle: "bicycling" }[way];
	return `https://www.google.com/maps/dir/?api=1${from ? `&origin=${encodeURIComponent(point(from))}` : ""}&destination=${encodeURIComponent(point(to))}&travelmode=${mode}`;
}

function nothing([title, about]: readonly string[]): void {
	draw(ui.say, icons.Pin);
	say(ui.kind, "");
	say(ui.title, title!);
	say(ui.under, about!);
	ui.actions.hidden = true;
	ui.whose.hidden = false;
}

let copied = 0;

function showPlace(p: PlaceSpot): void {
	draw(ui.say, icons.Pin);
	say(ui.kind, p.b ? `${said.place} · ${said.by(p.b)}` : said.place);
	say(ui.title, p.n);
	say(ui.under, [p.c, p.a].filter(Boolean).join(" · ") || decimal(p.p[0], p.p[1]));
	document.title = `${p.n} · BeyondMaps`;
	ui.actions.hidden = false;
	ui.directions.href = directionsTo(p.p, null, "drive");
	if (p.t) {
		ui.call.hidden = false;
		ui.call.href = `tel:${p.t.replace(/[^\d+]/g, "")}`;
	}
	if (p.w) {
		ui.website.hidden = false;
		ui.website.href = p.w;
	}
	ui.copy.hidden = false;
	ui.copy.addEventListener("click", () => {
		const label = ui.copy.querySelector(".label")!;
		void navigator.clipboard.writeText(p.a ? `${p.n}, ${p.a}` : `${p.n}, ${decimal(p.p[0], p.p[1])}`).then(() => {
			say(label, said.copied);
			draw(ui.copy, icons.Check);
			say(ui.announcer, said.saidCopied);
			clearTimeout(copied);
			copied = window.setTimeout(() => {
				say(label, said.copy);
				draw(ui.copy, icons.Copy);
			}, 2_000);
		});
	});
}

function badge(leg: SpotLeg): HTMLElement {
	const span = document.createElement("span");
	span.className = "spot-badge";
	span.textContent = leg.l ?? leg.m.toLowerCase();
	// Colors are checked to be `#rrggbb` (shared/spot.ts): they are set as values, never as text of a style.
	// A line with a color of its own; without one, the styles give the other color of the theme.
	if (leg.c) {
		span.style.backgroundColor = leg.c;
		span.style.color = inkOn(leg.c, leg.tc ?? null);
	}
	return span;
}

function showRoute(r: RouteSpot): void {
	draw(ui.say, icons.Directions);
	say(ui.kind, r.b ? `${said.route} · ${said.by(r.b)}` : said.route);
	say(ui.title, said.to(said.modes[r.m], r.to.n));
	say(ui.under, [said.from(r.f.n), r.s ? said.via(r.s) : null].filter(Boolean).join(" · "));
	document.title = `${said.to(said.modes[r.m], r.to.n)} · BeyondMaps`;
	ui.quiet.hidden = r.q !== true;
	say(ui.quiet.querySelector("span")!, said.quiet);
	const cells = [figure(said.duration, figures.duration(r.d * 1000)), figure(said.distance, together(figures.distance(r.l)))];
	if (r.dep !== undefined) cells.push(figure(said.leave, figures.moment(r.dep, Date.now())));
	if (r.arr !== undefined) cells.push(figure(said.arrive, figures.moment(r.arr, Date.now())));
	ui.figures.replaceChildren(...cells);
	ui.figures.hidden = false;
	ui.actions.hidden = false;
	ui.directions.href = directionsTo(r.to.p, r.f.p, r.m);
	if (r.legs) {
		ui.legs.hidden = false;
		ui.legs.replaceChildren(
			...r.legs.map((leg) => {
				const li = document.createElement("li");
				const what = document.createElement("p");
				const when = document.createElement("p");
				what.className = "row";
				when.className = "small soft";
				const walk = leg.m === "WALK" || leg.m === "FOOT";
				if (walk) what.textContent = said.walk;
				else {
					what.append(badge(leg));
					if (leg.h) what.append(` ${said.towards(leg.h)}`);
				}
				when.textContent = `${figures.time(leg.dep)} → ${figures.time(leg.arr)} · ${walk ? figures.duration(leg.arr - leg.dep) : `${leg.f} → ${leg.t}`}`;
				li.append(what, when);
				return li;
			}),
		);
	}
}

// ----- the map -----

let ground: Ground | null = null;
let shown: Spot | null = null;

/** The way, and where the names of the map give way to the pin. */
function traceOf(s: Spot): GeoJSON.FeatureCollection {
	const end: Point = s.k === "place" ? [s.p[1], s.p[0]] : [s.to.p[1], s.to.p[0]];
	const features: GeoJSON.Feature[] = [{ type: "Feature", properties: { way: "dot" }, geometry: { type: "Point", coordinates: end } }];
	if (s.k === "route") {
		const line = decodeLine(s.g).map(([lat, lon]): Point => [lon, lat]);
		if (line.length >= 2) features.unshift({ type: "Feature", properties: { way: s.m === "walk" ? "walk" : "ride" }, geometry: { type: "LineString", coordinates: line } });
	}
	return { type: "FeatureCollection", features };
}

function pin(name: string, start = false): HTMLElement {
	const mark = document.createElement("div");
	mark.className = start ? "spot-start" : "spot-pin";
	if (!start) {
		const svg = document.createElementNS("http://www.w3.org/2000/svg", "svg");
		svg.setAttribute("viewBox", "0 0 256 256");
		svg.setAttribute("aria-hidden", "true");
		svg.append(document.createElementNS("http://www.w3.org/2000/svg", "path"));
		mark.append(svg);
		draw(svg, icons.Pin);
	}
	mark.title = name;
	return mark;
}

interface Fitting {
	fitBounds(bounds: [Point, Point], options: { padding: Insets; maxZoom: number; duration: number }): unknown;
}

/** The place in the middle of what the card leaves; the whole way in it. */
function frame(animated: boolean): void {
	const s = shown;
	if (!ground || !s) return;
	const room = insets();
	if (s.k === "place") {
		ground.map.easeTo({ center: [s.p[1], s.p[0]], padding: room, duration: animated && !calm.matches ? 600 : 0 });
		return;
	}
	const line = [...decodeLine(s.g), s.f.p, s.to.p];
	const lats = line.map((p) => p[0]);
	const lons = line.map((p) => p[1]);
	const pad = { top: room.top + 48, right: room.right + 48, bottom: room.bottom + 48, left: room.left + 48 };
	(ground.map as unknown as Fitting).fitBounds([[Math.min(...lons), Math.min(...lats)], [Math.max(...lons), Math.max(...lats)]], { padding: pad, maxZoom: 17, duration: animated && !calm.matches ? 600 : 0 });
}

/** Mapbox's, while the link is young; OpenStreetMap's after, or when it cannot be had. */
async function mapboxFor(id: string): Promise<MakeGround> {
	const answer = await fetch(`/api/v1/spots/${encodeURIComponent(id)}/map`, { signal: AbortSignal.timeout(ASK_MS) });
	if (!answer.ok) throw new Error(`no map here: ${answer.status}`);
	const { token } = (await answer.json()) as { token: string };
	return (await import("./mapbox.ts")).mapbox(token);
}

const osm = async (): Promise<MakeGround> => (await import("./osm.ts")).osm;

async function showMap(s: Spot, id: string | undefined): Promise<void> {
	const makers = id ? [() => mapboxFor(id), osm] : [osm];
	const way = traceOf(s);
	const center: Point = s.k === "place" ? [s.p[1], s.p[0]] : [s.to.p[1], s.to.p[0]];
	for (let make = makers.shift(); make; make = makers.shift()) {
		try {
			const made = await make();
			ground?.map.remove();
			const next: Ground = made({
				container: element("map"),
				center,
				zoom: s.k === "place" ? 16 : 13,
				night: dark.matches,
				language,
				label: s.k === "place" ? said.map : said.routeMap,
				room: 44,
				calm: calm.matches,
				onDressed: () => next.trace(way),
				onFailed: () => {
					// That maker's map cannot be had after all: the next one, if there is one.
					if (makers.length > 0) void showMap(s, undefined);
				},
			});
			ground = next;
			if (s.k === "route") next.put(pin(s.f.n, true), [s.f.p[1], s.f.p[0]]);
			next.put(pin(s.k === "place" ? s.n : s.to.n), center);
			ui.controls.hidden = false;
			ui.credits.hidden = make !== osm;
			frame(false);
			return;
		} catch {
			// The next one, if there is one.
		}
	}
	ui.whose.hidden = false;
}

element("closer").addEventListener("click", () => ground?.map.easeTo({ zoom: ground.map.getZoom() + 1, duration: calm.matches ? 0 : 300 }));
element("farther").addEventListener("click", () => ground?.map.easeTo({ zoom: ground.map.getZoom() - 1, duration: calm.matches ? 0 : 300 }));
dark.addEventListener("change", () => {
	root.dataset.theme = dark.matches ? "dark" : "light";
	ground?.setNight(dark.matches);
});

async function begin(): Promise<void> {
	const [, , id] = location.pathname.split("/");
	const hash = location.hash.slice(1);
	if (hash === "") return nothing(said.bare);
	if (typeof DecompressionStream !== "function") return nothing(said.old);
	const spot = await decodeSpot(hash);
	if (!spot) return nothing(said.broken);
	shown = spot;
	if (spot.k === "place") showPlace(spot);
	else showRoute(spot);
	await showMap(spot, id);
}

void begin();
