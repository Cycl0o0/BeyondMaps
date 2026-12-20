/**
 * A theme, as the Android build records it (palette/palettes.json) and scripts/generate.mjs brings it here: every color is
 * worked out there, once, and only read on this side.
 */
export interface Palette {
	id: string;
	accent: string;
	signal: string;
	/** The stripes of the flag as it is flown, from the top; none for a plain theme. */
	flag: readonly string[];
	/** The ring a flag carries in its middle, when it has one. */
	ring: string | null;
	light: Shades;
	dark: Shades;
}

/** What a theme gives the pages, by day or by night. */
export interface Shades {
	card: string;
	/** The ground of fields and of quiet buttons. */
	fill: string;
	line: string;
	text: string;
	soft: string;
	/** The accent as text and as icons. */
	tint: string;
	/** The accent as a ground, and what is written on it. */
	action: string;
	onAction: string;
	/** The accent as a bar, a dot, the way. */
	mark: string;
	/** A dark ground on the card, and what is drawn on it. */
	black: string;
	onBlack: string;
	/** The signal as a ground, and what is written on it. */
	go: string;
	onGo: string;
	/** A line of transport that has no color of its own, and its name on it. */
	other: string;
	onOther: string;
	open: string;
	closed: string;
	late: string;
	/** Under what is drawn over the map at night. */
	deep: string;
	/** What cannot be had. */
	absent: string;
	/** One for each service that answers, in their order: Mapbox, HERE, TomTom, Esri. */
	stripes: readonly [string, string, string, string];
	/** The ground of the map as it is seen: at night, what its light leaves of `map.land`. */
	ground: string;
	map: MapShades;
}

/** What a theme gives the map. */
export interface MapShades {
	land: string;
	water: string;
	roads: string;
	motorways: string;
	trunks: string;
	/** The name and the building of the place that is chosen. */
	chosen: string;
	chosenBuilding: string;
	puck: string;
	route: string;
	routeEdge: string;
	otherRoute: string;
	otherEdge: string;
	/** How far one gets, the nearest first. */
	reach: readonly [string, string, string];
	reachEdge: string;
	/** Inside a building: the floor, the rooms, the corridors, the walls, the doors. */
	inside: readonly [string, string, string, string, string];
	insideText: string;
	label: string;
	quiet: string;
	halo: string;
	/** A stretch of a way nothing is known of. */
	gap: string;
	/** A road that is closed. */
	closed: string;
	/** The lines of the rail network. */
	network: string;
	/** What Mapbox Standard is given at night only. */
	night: Night | null;
}

export interface Night {
	greenspace: string;
	commercial: string;
	education: string;
	medical: string;
	industrial: string;
	/** Buildings that stand, and buildings drawn flat. */
	buildings: string;
	flat: string;
	ambient: string;
	sun: string;
	fog: string;
	haze: string;
	space: string;
}

import { INK, WHITE } from "./generated/inks.ts";

const channels = (color: string): number[] => [1, 3, 5].map((i) => Number.parseInt(color.slice(i, i + 2), 16));

/** How bright a `#rrggbb` color is, from 0 to 1 (WCAG). */
export function luminance(color: string): number {
	const [r, g, b] = channels(color).map((v) => (v / 255 <= 0.04045 ? v / 255 / 12.92 : ((v / 255 + 0.055) / 1.055) ** 2.4));
	return 0.2126 * r! + 0.7152 * g! + 0.0722 * b!;
}

/** How well two colors are told apart, from 1 to 21 (WCAG). */
export function contrast(a: string, b: string): number {
	const [low, high] = [luminance(a), luminance(b)].sort((x, y) => x - y);
	return (high! + 0.05) / (low! + 0.05);
}

/** What is written on a line's own color: what its network gives when it can be read there, or the ink or the paper. */
export function inkOn(ground: string, given: string | null): string {
	if (given !== null && contrast(given, ground) >= 2.5) return given;
	return luminance(ground) > 0.45 ? INK : WHITE;
}

/** A color let through: `rgb(36 87 214 / 0.3)`. */
export const faded = (color: string, alpha: number): string => `rgb(${channels(color).join(" ")} / ${alpha})`;
