import { fromPlusCode } from "./grids.ts";
import { at, type LatLon, parseLatLon } from "./latlon.ts";
import type { TravelMode } from "./route.ts";
import { clean } from "./text.ts";

/** What a map link points at: a position, a text to search for, or both; and whether it asks for the way there. */
export interface LinkTarget {
	position?: LatLon | null;
	zoom?: number | null;
	/** A name for the position, or what to search for when there is none. */
	query?: string | null;
	directions?: boolean;
	mode?: TravelMode | null;
	/** Where the way starts, when the link says so. */
	from?: string | null;
}

/** The links other map apps share: `geo:`, Google Maps, Apple Maps and OpenStreetMap read and written; Waze, HERE WeGo and Plus Codes read. */
export type LinkStyle = "Google" | "Apple" | "OpenStreetMap" | "Geo";

const trim = (v: number) => v.toFixed(6).replace(/\.?0+$/, "");
const encode = (text: string) => encodeURIComponent(text).replaceAll("%20", "+");

export function writeLink(style: LinkStyle, p: LatLon, name: string | null, zoom = 17): string {
	const [lat, lon] = [trim(p.lat), trim(p.lon)];
	const z = Math.min(19, Math.max(1, Math.round(zoom)));
	switch (style) {
		case "Google":
			return `https://www.google.com/maps/search/?api=1&query=${lat}%2C${lon}`;
		case "Apple":
			return `https://maps.apple.com/?ll=${lat},${lon}${name ? `&q=${encode(name)}` : ""}&z=${z}`;
		case "OpenStreetMap":
			return `https://www.openstreetmap.org/?mlat=${lat}&mlon=${lon}#map=${z}/${lat}/${lon}`;
		case "Geo":
			return `geo:${lat},${lon}?q=${lat},${lon}${name ? `(${encode(name)})` : ""}`;
	}
}

/** The first link in a pasted text, which often comes with the name of the place above it. */
export const findLink = (text: string): string | null => /(?:https?:\/\/|geo:|google\.navigation:)\S+/.exec(text)?.[0] ?? null;

const number = (text: string | null | undefined): number | null => (text && /^-?[0-9.]+$/.test(text.trim()) ? Number(text) : null);
const decode = (text: string) => {
	try {
		return decodeURIComponent(text.replaceAll("+", " "));
	} catch {
		return text;
	}
};
const pairs = (query: string): [string, string][] =>
	query
		.split("&")
		.filter((p) => p !== "")
		.map((p) => [decode(p.split("=")[0]!), decode(p.includes("=") ? p.slice(p.indexOf("=") + 1) : "")]);

/** Coordinates, with or without a label (`lat,lon(Label)`), else a text to search for. */
function aim(target: LinkTarget, value: string): LinkTarget {
	const open = value.indexOf("(");
	const p = parseLatLon(open < 0 ? value : value.slice(0, open));
	if (!p) return { ...target, query: clean(value) ?? target.query ?? null };
	const label = open < 0 ? null : clean(value.slice(open + 1).replace(/\)+$/, ""));
	return { ...target, position: p, query: label ?? target.query ?? null };
}

const modeOf = (text: string | null | undefined): TravelMode | null => {
	switch (text?.toLowerCase()) {
		case "d": case "driving": case "car":
			return "Drive";
		case "w": case "walking": case "walk":
			return "Walk";
		case "b": case "bicycling": case "cycling": case "c":
			return "Cycle";
		case "r": case "transit":
			return "Transit";
		default:
			return null;
	}
};

const useful = (t: LinkTarget | null): LinkTarget | null => (t && (t.position || t.query) ? t : null);

export function parseLink(text: string): LinkTarget | null {
	const t = text.trim();
	const lower = t.toLowerCase();
	if (lower.startsWith("geo:")) return geo(t.slice(4));
	if (lower.startsWith("google.navigation:")) {
		const query = new Map(pairs(t.slice("google.navigation:".length).replace(/^(?:\/\/)?\??/, "")).reverse());
		const to = query.get("q") ?? query.get("ll");
		return to === undefined ? null : aim({ directions: true, mode: modeOf(query.get("mode")) }, to);
	}
	const match = /^https?:\/\/([^/?#]+)([^?#]*)(?:\?([^#]*))?(?:#(.*))?$/i.exec(t);
	if (!match) return null;
	const host = match[1]!.toLowerCase().split(":")[0]!.replace(/^www\./, "");
	const path = match[2]!;
	const query = pairs(match[3] ?? "");
	const get = (name: string): string | null => query.find(([k]) => k === name)?.[1].trim() || null;
	if (host === "maps.apple.com" || host === "maps.apple") return useful(apple(get));
	if (host === "openstreetmap.org" || host === "osm.org") return useful(osm(get, match[4] ?? ""));
	if (host === "waze.com" || host === "ul.waze.com") {
		const to = get("ll") ?? get("latlng") ?? get("to")?.replace(/^ll\./, "") ?? get("q");
		return to === null ? null : useful(aim({ query: get("ll") ? get("q") : null, directions: get("navigate") === "yes" || get("to") !== null, mode: get("navigate") === "yes" ? "Drive" : null }, to));
	}
	if (host === "wego.here.com" || host === "share.here.com") return useful(here(get, path));
	if (host === "plus.codes") {
		const p = fromPlusCode(path.replaceAll("/", ""));
		return p ? { position: p } : null;
	}
	if (host.startsWith("maps.google.") || (host.startsWith("google.") && path.startsWith("/maps"))) return useful(google(get, path, t));
	return null;
}

function geo(rest: string): LinkTarget | null {
	const mark = rest.indexOf("?");
	const [lat, lon] = (mark < 0 ? rest : rest.slice(0, mark)).split(";")[0]!.split(",");
	let target: LinkTarget = { position: at(number(lat), number(lon)) };
	for (const [key, value] of pairs(mark < 0 ? "" : rest.slice(mark + 1))) {
		if (key === "z") target = { ...target, zoom: number(value) };
		if (key === "q" && value.trim() !== "") {
			// `0,0` with a query means that there is no position.
			if (target.position?.lat === 0 && target.position.lon === 0) target = { ...target, position: null };
			target = aim(target, value);
		}
	}
	return useful(target);
}

function google(get: (name: string) => string | null, path: string, full: string): LinkTarget {
	let target: LinkTarget = {};
	const segments = path.split("/");
	// The view (`@lat,lon,15z`), then the place itself (`!3dLAT!4dLON`), which wins.
	const view = segments.find((s) => s.startsWith("@"))?.slice(1).split(",");
	if (view) target = { position: at(number(view[0]), number(view[1])), zoom: view[2]?.endsWith("z") ? number(view[2].slice(0, -1)) : null };
	const lat = [...full.matchAll(/!3d(-?[0-9.]+)/g)].at(-1)?.[1];
	const lon = [...full.matchAll(/!4d(-?[0-9.]+)/g)].at(-1)?.[1];
	const own = at(number(lat), number(lon));
	if (own) target = { ...target, position: own };
	const after = segments.includes("place") ? segments[segments.indexOf("place") + 1] : undefined;
	if (after && !after.startsWith("@")) {
		const place = decode(after);
		if (!target.position) target = aim(target, place);
		else if (!parseLatLon(place)) target = { ...target, query: clean(place) };
	}
	const dir = segments.indexOf("dir");
	if (dir >= 0) {
		const named = segments.slice(dir + 1);
		const end = named.findIndex((s) => s.startsWith("@") || s.startsWith("data="));
		const stops = (end < 0 ? named : named.slice(0, end)).map(decode).filter((s) => s.trim() !== "");
		const to = get("destination") ?? stops.at(-1) ?? null;
		const way: LinkTarget = { directions: true, mode: modeOf(get("travelmode")), from: get("origin") ?? stops.slice(0, -1)[0] ?? null };
		return to === null ? way : aim(way, to);
	}
	for (const name of ["query", "q", "daddr", "destination", "ll"]) {
		if (target.position) break;
		const value = get(name);
		if (value) target = { ...aim(target, value), directions: name === "daddr" };
	}
	return target;
}

function apple(get: (name: string) => string | null): LinkTarget {
	let target: LinkTarget = { zoom: number(get("z")) };
	const to = get("daddr") ?? get("destination");
	if (to) return aim({ ...target, directions: true, mode: modeOf(get("dirflg") ?? get("mode")), from: get("saddr") ?? get("source") }, to);
	for (const name of ["coordinate", "ll", "sll", "center"]) {
		const p = parseLatLon(get(name) ?? "");
		if (p) {
			target = { ...target, position: p };
			break;
		}
	}
	for (const name of ["q", "name", "address"]) {
		const value = get(name);
		if (!value) continue;
		return target.position ? { ...target, query: clean(value) } : aim(target, value);
	}
	return target;
}

/** `share.here.com/l/lat,lon,Name`, `wego.here.com/directions/mix/From:lat,lon/To:lat,lon`, `?map=lat,lon,zoom`. */
function here(get: (name: string) => string | null, path: string): LinkTarget {
	const segments = path.split("/").filter((s) => s !== "");
	const last = segments.at(-1);
	if (last) {
		const colon = last.lastIndexOf(":");
		const parts = last.slice(colon + 1).split(",");
		const p = at(number(parts[0]), number(parts[1]));
		if (p) return { position: p, query: clean(decode(parts[2] ?? "")) ?? clean(decode(colon < 0 ? "" : last.slice(0, colon))), directions: segments[0] === "directions" || segments[0] === "r" };
	}
	const view = get("map")?.split(",");
	return view ? { position: at(number(view[0]), number(view[1])), zoom: number(view[2]) } : {};
}

function osm(get: (name: string) => string | null, fragment: string): LinkTarget {
	const route = parseLatLon(get("route")?.split(";").at(-1) ?? "");
	if (route) return { position: route, directions: true };
	const view = fragment.split("&").find((f) => f.startsWith("map="))?.slice(4).split("/");
	let target: LinkTarget = view ? { position: at(number(view[1]), number(view[2])), zoom: number(view[0]) } : {};
	// A marker is the point itself.
	const marker = at(number(get("mlat")), number(get("mlon")));
	if (marker) target = { ...target, position: marker };
	const query = get("query");
	return target.position || !query ? target : aim(target, query);
}
