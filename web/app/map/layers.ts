import type { ExpressionSpecification, LayerSpecification, SourceSpecification, SymbolLayerSpecification } from "mapbox-gl/esm";
import type { Door } from "../data/http.ts";
import type { BaseMap } from "../state/settings.ts";
import { fontOf } from "./bases.ts";
import { SHOWN_FROM } from "../data/mapPlaces.ts";
import type { Shades } from "../../shared/palette.ts";
import type { MapView } from "../../shared/standard.ts";

/** How the map is drawn: which map, for what, at which hour, and in the colors of which theme. */
export interface Scene {
	base: BaseMap;
	view: MapView;
	dark: boolean;
	buildings: boolean;
	shades: Shades;
}

/** The app's own sources. Their layers start with the same name. */
export const PINS = "beyond-pins";
export const ROUTE = "beyond-route";
export const ENDS = "beyond-ends";
export const INCIDENTS = "beyond-incidents";
export const RENTALS = "beyond-rentals";
export const VEHICLES = "beyond-vehicles";
export const INDOOR = "beyond-indoor";
export const PLACES = "beyond-places";
export const REACH = "beyond-reach";
export const SELF = "beyond-self";
export const PHONE = "beyond-phone";
const NETWORK = "beyond-network";
const TRAFFIC = "beyond-traffic";

/** Where a layer goes: the slots of Mapbox Standard, and "over" for what not even the name of a town may cover. */
export type Slot = "middle" | "top" | "over";

export interface Overlays {
	sources: [id: string, source: SourceSpecification][];
	layers: [slot: Slot, layer: LayerSpecification][];
}

/** Where it slows, from a little to a standstill: the colors of traffic, which are no theme's to change. */
const MODERATE = "#ffad1f";
const HEAVY = "#f0563d";
const SEVERE = "#b3132b";

const ROUND = { "line-cap": "round", "line-join": "round" } as const;
const GEO: SourceSpecification = { type: "geojson", data: { type: "FeatureCollection", features: [] }, tolerance: 0.2 };

/** The app's layers over any of the maps, as the phone draws them (map/MapController.kt). [doors]: the services that have a key. */
export function overlays(s: Scene, doors: readonly Door[]): Overlays {
	const out: Overlays = { sources: [], layers: [] };
	const layer = (slot: Slot, l: LayerSpecification) => out.layers.push([slot, l]);
	const site = `${location.origin}/api/maps`;
	if (s.view === "Transit" && doors.includes("here")) network(s, site, out);
	if (s.view === "Drive") traffic(s, site, doors, out);

	const look = s.shades.map;
	const [line, casing, other, otherCasing] = [look.route, look.routeEdge, look.otherRoute, look.otherEdge];
	const width = (extra: number): ExpressionSpecification => ["interpolate", ["exponential", 1.4], ["zoom"], 4, 2.5 + extra * 0.5, 10, 4.5 + extra, 14, 7 + extra, 18, 15 + extra];
	const part = (name: string): ExpressionSpecification => ["==", ["get", "part"], name];
	const edge = look.halo;

	// How far one gets: the outlines of the bands, over the picture of their areas.
	layer("middle", { id: `${REACH}-edge`, type: "line", source: REACH, paint: { "line-color": look.reachEdge, "line-width": ["match", ["get", "band"], 2, 2.5, 1.2], "line-opacity": 0.9, "line-emissive-strength": 1 } });
	const way = (id: string, name: string, color: string | ExpressionSpecification, extra: number) =>
		layer("middle", { id: `${ROUTE}-${id}`, type: "line", source: ROUTE, filter: part(name), layout: ROUND, paint: { "line-color": color, "line-width": width(extra), "line-emissive-strength": 1 } });
	way("other-edge", "other", otherCasing, 3);
	way("other", "other", other, 0);
	way("edge", "whole", casing, 3.5);
	way("line", "way", ["match", ["get", "flow"], "Moderate", MODERATE, "Heavy", HEAVY, "Severe", SEVERE, line], 0);
	way("ride-edge", "ride", edge, 3.5);
	way("ride", "ride", ["get", "color"], 0);
	layer("middle", {
		id: `${ROUTE}-walk`, type: "line", source: ROUTE, filter: part("walk"), layout: ROUND,
		paint: { "line-color": ["coalesce", ["get", "color"], line], "line-width": ["interpolate", ["linear"], ["zoom"], 10, 3.5, 18, 7], "line-dasharray": [0.01, 1.7], "line-emissive-strength": 1 },
	});

	// The person: how sure the position is, where they point, and the dot.
	layer("top", { id: `${SELF}-area`, type: "fill", source: SELF, filter: part("area"), paint: { "fill-color": look.puck, "fill-opacity": 0.15, "fill-emissive-strength": 1 } });
	layer("top", { id: `${SELF}-edge`, type: "line", source: SELF, filter: part("area"), paint: { "line-color": look.puck, "line-opacity": 0.3, "line-width": 1, "line-emissive-strength": 1 } });
	const flat = { "icon-rotation-alignment": "map", "icon-pitch-alignment": "map", "icon-allow-overlap": true, "icon-ignore-placement": true } as const;
	layer("top", { id: `${SELF}-cone`, type: "symbol", source: SELF, filter: ["all", part("dot"), ["has", "heading"]], layout: { ...flat, "icon-image": "cone", "icon-rotate": ["get", "heading"] }, paint: { "icon-emissive-strength": 1 } });
	layer("top", { id: `${SELF}-dot`, type: "symbol", source: SELF, filter: part("dot"), layout: { ...flat, "icon-image": "puck" }, paint: { "icon-emissive-strength": 1 } });

	layer("over", { id: ENDS, type: "symbol", source: ENDS, layout: { "icon-image": ["get", "icon"], "icon-allow-overlap": true, "icon-pitch-alignment": "map" }, paint: { "icon-emissive-strength": 1 } });
	// The places of HERE, TomTom and Esri that Mapbox does not know, quieter than its own: over the buildings, which would hide
	// them, and kept away from what Mapbox shows (mapPlaces.without), so that its names keep their room.
	layer("top", {
		id: PLACES, type: "symbol", source: PLACES, minzoom: SHOWN_FROM,
		layout: { "icon-image": ["get", "icon"], "icon-padding": 2, "symbol-sort-key": ["get", "order"], "text-field": ["get", "name"], "text-size": 11.5, "text-font": fontOf[s.base], "text-anchor": "top", "text-offset": [0, 0.85], "text-max-width": 8, "text-optional": true },
		paint: { "icon-emissive-strength": 1, "text-emissive-strength": 1, "text-color": look.quiet, "text-halo-color": edge, "text-halo-width": 1.4 },
	});
	// The plan inside a building, one floor at a time, from OpenStreetMap: over the buildings, which would hide it.
	const inside = look.inside;
	layer("top", { id: `${INDOOR}-floor`, type: "fill", source: INDOOR, minzoom: 16.5, filter: ["in", ["get", "part"], ["literal", ["Floor", "Area"]]], paint: { "fill-color": inside[0], "fill-opacity": 0.94, "fill-emissive-strength": 1 } });
	layer("top", { id: `${INDOOR}-corridor`, type: "fill", source: INDOOR, minzoom: 16.5, filter: ["==", ["get", "part"], "Corridor"], paint: { "fill-color": inside[1], "fill-emissive-strength": 1 } });
	layer("top", { id: `${INDOOR}-room`, type: "fill", source: INDOOR, minzoom: 16.5, filter: ["==", ["get", "part"], "Room"], paint: { "fill-color": inside[2], "fill-emissive-strength": 1 } });
	layer("top", { id: `${INDOOR}-edge`, type: "line", source: INDOOR, minzoom: 16.5, filter: ["in", ["get", "part"], ["literal", ["Room", "Corridor", "Floor"]]], paint: { "line-color": inside[3], "line-width": 1, "line-emissive-strength": 1 } });
	layer("top", { id: `${INDOOR}-wall`, type: "line", source: INDOOR, minzoom: 16.5, filter: ["==", ["get", "part"], "Wall"], paint: { "line-color": inside[4], "line-width": 2, "line-emissive-strength": 1 } });
	layer("top", { id: `${INDOOR}-door`, type: "circle", source: INDOOR, minzoom: 17.5, filter: ["==", ["get", "part"], "Door"], paint: { "circle-radius": 2.5, "circle-color": inside[1], "circle-stroke-color": inside[4], "circle-stroke-width": 1, "circle-emissive-strength": 1 } });
	layer("top", {
		id: `${INDOOR}-name`, type: "symbol", source: INDOOR, minzoom: 17, filter: ["has", "name"],
		layout: { "text-field": ["get", "name"], "text-size": 11.5, "text-font": fontOf[s.base], "text-max-width": 7, "icon-image": ["coalesce", ["get", "icon"], ""], "text-anchor": ["case", ["has", "icon"], "top", "center"], "text-offset": ["case", ["has", "icon"], ["literal", [0, 0.85]], ["literal", [0, 0]]], "text-optional": true },
		paint: { "icon-emissive-strength": 1, "text-emissive-strength": 1, "text-color": look.insideText, "text-halo-color": inside[1], "text-halo-width": 1.2 },
	});
	// The vehicles of public transport where they are now: their line's badge, and in front of it the point of where they
	// go; without live data, where their timetable has them, a little faded.
	layer("top", {
		id: `${VEHICLES}-nose`, type: "symbol", source: VEHICLES, minzoom: 13, filter: ["get", "moving"],
		layout: { "icon-image": "vehicle-nose", "icon-rotate": ["get", "bearing"], "icon-rotation-alignment": "map", "icon-offset": [0, -17], "icon-allow-overlap": true, "icon-ignore-placement": true },
		paint: { "icon-emissive-strength": 1, "icon-opacity": ["case", ["get", "live"], 1, 0.7] },
	});
	layer("top", {
		id: VEHICLES, type: "symbol", source: VEHICLES, minzoom: 13,
		layout: { "icon-image": ["get", "icon"], "icon-allow-overlap": true, "icon-ignore-placement": true, "symbol-sort-key": ["get", "order"] },
		paint: { "icon-emissive-strength": 1, "icon-opacity": ["case", ["get", "live"], 1, 0.7] },
	});
	// Shared vehicles: a disc for each spot, and how many there are beside a station's.
	layer("top", {
		id: RENTALS, type: "symbol", source: RENTALS, minzoom: 14.5,
		layout: { "icon-image": ["get", "icon"], "icon-padding": 1, "text-field": ["get", "label"], "text-size": 12.5, "text-font": fontOf[s.base], "text-anchor": "left", "text-offset": [1.05, 0], "text-optional": true, "symbol-sort-key": ["get", "order"] },
		paint: { "icon-emissive-strength": 1, "text-emissive-strength": 1, "text-color": look.label, "text-halo-color": edge, "text-halo-width": 1.6 },
	});
	layer("top", {
		id: INCIDENTS, type: "symbol", source: INCIDENTS, minzoom: 9,
		layout: { "icon-image": ["get", "icon"], "icon-size": ["interpolate", ["linear"], ["zoom"], 9, 0.6, 14, 1], "icon-allow-overlap": false, "icon-padding": 4 },
		paint: { "icon-emissive-strength": 1 },
	});
	const named: SymbolLayerSpecification["layout"] = {
		"text-field": ["get", "label"], "text-size": 13, "text-font": fontOf[s.base], "text-anchor": "top", "text-offset": [0, 0.2], "text-max-width": 9, "text-optional": true, "text-allow-overlap": false,
		"icon-image": ["get", "icon"], "icon-anchor": "bottom", "icon-allow-overlap": true, "icon-ignore-placement": false,
	};
	const ink = { "icon-emissive-strength": 1, "text-emissive-strength": 1, "text-color": look.label, "text-halo-color": edge, "text-halo-width": 1.6 };
	// The phone goes under the pins: what one looks at is never covered.
	layer("over", { id: PHONE, type: "symbol", source: PHONE, layout: named, paint: ink });
	layer("over", { id: PINS, type: "symbol", source: PINS, layout: { ...named, "symbol-sort-key": ["get", "order"] }, paint: ink });
	for (const id of [REACH, ROUTE, SELF, ENDS, INDOOR, PLACES, VEHICLES, RENTALS, INCIDENTS, PINS, PHONE]) out.sources.push([id, GEO]);
	return out;
}

/** The lines of public transport in their colors, from HERE's map data. */
function network(s: Scene, site: string, out: Overlays): void {
	out.sources.push([NETWORK, { type: "vector", tiles: [`${site}/here/omv/{z}/{x}/{y}?content=transit`], minzoom: 6, maxzoom: 15, attribution: "© HERE" }]);
	const color = s.shades.map.network;
	out.layers.push([
		"middle",
		{
			id: `${NETWORK}-rail`, type: "line", source: NETWORK, "source-layer": "transit", filter: ["all", ["==", ["get", "kind"], "train"], ["!", ["has", "colour"]]], layout: ROUND,
			paint: { "line-color": color, "line-width": ["interpolate", ["linear"], ["zoom"], 6, 0.8, 14, 2.2], "line-emissive-strength": 1 },
		},
	]);
	const edge = s.shades.map.halo;
	for (const [id, hue, wide] of [["edge", edge, 2.4], ["line", ["coalesce", ["get", "colour"], color], 0]] as [string, string | ExpressionSpecification, number][])
		out.layers.push([
			"middle",
			{
				id: `${NETWORK}-${id}`, type: "line", source: NETWORK, "source-layer": "transit", minzoom: 9,
				filter: ["any", ["has", "colour"], ["in", ["get", "kind"], ["literal", ["subway", "light_rail", "monorail", "funicular"]]]],
				layout: { ...ROUND, "line-sort-key": ["coalesce", ["get", "sort_rank"], 0] },
				paint: {
					"line-color": hue,
					"line-emissive-strength": 1,
					"line-width": ["interpolate", ["linear"], ["zoom"], 9, 1.6 + wide / 2, 12, 3 + wide, 15, 5 + wide, 18, 8 + wide],
					"line-offset": ["interpolate", ["linear"], ["zoom"], 10, 0, 13, ["*", 3.2, ["coalesce", ["get", "logical_offset"], 0]], 18, ["*", 8, ["coalesce", ["get", "logical_offset"], 0]]],
				},
			},
		]);
}

/** Where it slows: Mapbox's own traffic on its map, TomTom's on the others. */
function traffic(s: Scene, site: string, doors: readonly Door[], out: Overlays): void {
	const [moderate, heavy, severe] = [MODERATE, HEAVY, SEVERE];
	const closed = s.shades.map.closed;
	const own = s.base === "Mapbox";
	if (!own && !doors.includes("tomtom")) return;
	out.sources.push([TRAFFIC, own ? { type: "vector", url: "mapbox://mapbox.mapbox-traffic-v1" } : { type: "vector", tiles: [`${site}/tomtom/maps/orbis/traffic/flow/vector/tile/{z}/{x}/{y}?apiVersion=2`], minzoom: 6, maxzoom: 18 }]);
	const layer = own ? "traffic" : "Traffic flow";
	out.layers.push([
		"middle",
		{
			id: `${TRAFFIC}-flow`, type: "line", source: TRAFFIC, "source-layer": layer, minzoom: 6, layout: ROUND,
			filter: own ? ["in", ["get", "congestion"], ["literal", ["moderate", "heavy", "severe"]]] : ["all", ["<", ["get", "relative_speed"], 0.72], ["!=", ["get", "road_closure"], true]],
			paint: {
				"line-color": own ? ["match", ["get", "congestion"], "moderate", moderate, "heavy", heavy, severe] : ["step", ["get", "relative_speed"], severe, 0.3, heavy, 0.52, moderate],
				"line-width": ["interpolate", ["exponential", 1.3], ["zoom"], 7, 1.2, 12, 2.6, 16, 5.5],
				"line-offset": ["interpolate", ["linear"], ["zoom"], 9, 0.8, 16, 5],
				"line-emissive-strength": 1,
			},
		} as LayerSpecification,
	]);
	out.layers.push([
		"middle",
		{
			id: `${TRAFFIC}-closed`, type: "line", source: TRAFFIC, "source-layer": layer, minzoom: 10, filter: own ? ["==", ["get", "closed"], "yes"] : ["==", ["get", "road_closure"], true],
			paint: { "line-color": closed, "line-width": ["interpolate", ["linear"], ["zoom"], 10, 1.5, 16, 4], "line-dasharray": [1.2, 1.2], "line-emissive-strength": 1 },
		},
	]);
}
