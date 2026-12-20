import type { LayerSpecification, SourceSpecification, StyleSpecification } from "mapbox-gl/esm";
import { type Door, json, ServiceError } from "../data/http.ts";
import type { Json } from "../data/json.ts";
import type { BaseMap } from "../state/settings.ts";
import type { MapView } from "../../shared/standard.ts";

/**
 * The official vector styles of HERE, TomTom and Esri, which the renderer of Mapbox draws like its own: HERE "Berlin",
 * TomTom "street light / dark", "ArcGIS Navigation", each by day and by night (map/BaseStyles.kt). All they name is asked
 * for through this site's server, which adds the key.
 */
export const doorOf: Record<BaseMap, Door> = { Mapbox: "mapbox", Here: "here", TomTom: "tomtom", Esri: "esri" };

/** Why a base map cannot be shown: its service has no key, or its style did not come with this build. */
export type Lack = "Key" | "Style";

declare const __HERE_STYLE__: boolean;
/** HERE's style is not this project's to hand on: a build has it only when it was fetched before (README.md). */
const HERE_STYLE: boolean = __HERE_STYLE__;

/** What a base map lacks to be shown; null when it lacks nothing. [services]: those that have a key, once that is known. */
export function lack(base: BaseMap, services: readonly Door[] | null, style: boolean = HERE_STYLE): Lack | null {
	if (services !== null && !services.includes(doorOf[base])) return "Key";
	return base === "Here" && !style ? "Style" : null;
}

const kept = new Map<string, StyleSpecification>();

/** What must be written on the map for each service. Mapbox's own logo and notice are drawn by its library. */
export function credit(base: BaseMap, view: MapView): string | null {
	switch (base) {
		case "Mapbox":
			return null;
		case "Here":
			return `© ${new Date().getFullYear()} HERE`;
		case "TomTom":
			return "© TomTom © OpenStreetMap";
		case "Esri":
			return view === "Satellite" ? "Powered by Esri · Vantor, Earthstar Geographics" : "Powered by Esri · TomTom, Garmin, © OpenStreetMap";
	}
}

export async function baseStyle(base: Exclude<BaseMap, "Mapbox">, view: MapView, dark: boolean, language: string): Promise<StyleSpecification> {
	const key = `${base}-${view === "Satellite"}-${dark}-${language}`;
	const known = kept.get(key);
	if (known) return known;
	const style = base === "Here" ? (view === "Satellite" ? hereSatellite(language) : await here(dark, language)) : base === "TomTom" ? await tomtom(view, dark) : await esri(view, dark, language);
	kept.set(key, style);
	return style;
}

const site = () => `${location.origin}/api/maps`;

/** The style and its letters are files of this site. Only the tiles are asked for. */
async function here(dark: boolean, language: string): Promise<StyleSpecification> {
	const answer = await fetch(`/app/here/berlin-${dark ? "night" : "day"}.json`);
	// Its style is not in this build.
	if (!answer.ok) throw new ServiceError("NotFound", "HERE", "style");
	const style = JSON.parse((await answer.text()).replaceAll("name:en", `name:${language}`)) as StyleSpecification;
	const source = style.sources.omv as { tiles: string[]; maxzoom?: number };
	source.tiles = [`${site()}/here/omv/{z}/{x}/{y}`];
	style.glyphs = `${location.origin}/app/here/fonts/{fontstack}/{range}.pbf`;
	return style;
}

function hereSatellite(language: string): StyleSpecification {
	const tiles = `${site()}/here/base/{z}/{x}/{y}/jpeg?style=explore.satellite.day&size=512&scale=2&lang=${language}`;
	return { version: 8, sources: { here: { type: "raster", tiles: [tiles], tileSize: 256, maxzoom: 19 } }, glyphs: `${location.origin}/app/here/fonts/{fontstack}/{range}.pbf`, layers: [{ id: "here", type: "raster", source: "here" }] };
}

/** Every address of a service in a style, led through this site. */
function led(node: Json, from: RegExp, to: string): Json {
	if (typeof node === "string") return node.replace(from, to);
	if (Array.isArray(node)) return node.map((n) => led(n, from, to));
	if (node !== null && typeof node === "object") return Object.fromEntries(Object.entries(node).map(([k, v]) => [k, led(v, from, to)]));
	return node;
}

async function tomtom(view: MapView, dark: boolean): Promise<StyleSpecification> {
	const map = view === "Satellite" ? "basic_street-satellite" : dark ? "basic_street-dark" : "basic_street-light";
	const style = await json("TomTom", "tomtom", "maps/orbis/assets/styles/0.*/style.json", { query: { apiVersion: 1, map } });
	return led(style, /^https:\/\/api\.tomtom\.com/, `${site()}/tomtom`);
}

async function esri(view: MapView, dark: boolean, language: string): Promise<StyleSpecification> {
	const name = view === "Satellite" ? "imagery" : dark ? "navigation-night" : "navigation";
	const style = await json("Esri", "esri", `style/${name}`, { query: { language } });
	// Its sources are ArcGIS services, which only answer ArcGIS software: they are named by their tiles instead.
	const sources: Record<string, SourceSpecification> = {};
	for (const [id, source] of Object.entries<Json>(style.sources ?? {})) {
		const { url, tiles, ...rest } = source;
		const root = String(url ?? tiles?.[0] ?? "").split("/tile/")[0]!.split("?")[0]!.replace(/\/$/, "");
		const vector = rest.type === "vector";
		sources[id] = { ...rest, tiles: [`${root}/tile/{z}/{y}/{x}${vector ? ".pbf" : ""}`], maxzoom: rest.maxzoom ?? (vector ? 16 : 19) };
	}
	return led({ ...style, sources }, /^https:\/\/([a-z-]+)\.arcgis\.com/, `${site()}/esri/$1`);
}

/** Only the letters a service publishes can be used on its map. */
export const fontOf: Record<BaseMap, string[]> = { Here: ["FiraGO-Regular"], TomTom: ["Noto-Medium"], Esri: ["Arial Regular"], Mapbox: ["DIN Pro Medium", "Arial Unicode MS Regular"] };

/** The first of the layers that write names: what is drawn under names goes before it. */
export const firstLabel = (layers: LayerSpecification[]): string | undefined => layers.find((l) => l.type === "symbol")?.id;
