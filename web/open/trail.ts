import type { ExpressionSpecification, LayerSpecification } from "maplibre-gl";
import { theme } from "../shared/site.ts";

/** The source of the way travelled: lines whose `way` is `walk`, `ride` or `gap`, and a point, `dot`, at its end. */
export const TRAIL = "trail";
/** An empty picture as large as the dot: the names of the map give way to it. */
export const ROOM = "room";

/** The way before anything is known of it. */
export const NOWHERE = { type: "geojson", data: { type: "FeatureCollection", features: [] } } as const;

/** The way travelled since the page was opened, as the app draws a recorded day: dots on foot, a line otherwise, dashes where nothing is known. */
export function trail(night: boolean): LayerSpecification[] {
	const shades = theme[night ? "dark" : "light"];
	// The other color of the theme: its signal at night, the ink by day.
	const color = shades.other;
	const ride = (extra: number): ExpressionSpecification => ["interpolate", ["exponential", 1.4], ["zoom"], 4, 2.5 + extra / 2, 10, 4.5 + extra, 14, 7 + extra, 18, 15 + extra];
	const of = (way: string): ExpressionSpecification => ["==", ["get", "way"], way];
	const layout = { "line-cap": "round", "line-join": "round" } as const;
	return [
		{ id: "trail-edge", type: "line", source: TRAIL, filter: of("ride"), layout, paint: { "line-color": shades.map.halo, "line-width": ride(3.5) } },
		{ id: "trail-ride", type: "line", source: TRAIL, filter: of("ride"), layout, paint: { "line-color": color, "line-width": ride(0) } },
		{ id: "trail-gap", type: "line", source: TRAIL, filter: of("gap"), paint: { "line-color": shades.map.gap, "line-width": 2.5, "line-dasharray": [2, 2.5] } },
		{ id: "trail-walk", type: "line", source: TRAIL, filter: of("walk"), layout, paint: { "line-color": color, "line-width": ["interpolate", ["linear"], ["zoom"], 10, 3.5, 18, 7], "line-dasharray": [0.01, 1.7] } },
	];
}

/** Where nothing else may be written. Last of the layers, hence placed first. */
export const room: LayerSpecification = { id: "room", type: "symbol", source: TRAIL, filter: ["==", ["get", "way"], "dot"], layout: { "icon-image": ROOM, "icon-allow-overlap": true, "icon-padding": 0 } };
