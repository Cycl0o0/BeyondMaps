/**
 * The map of a live position when Mapbox's cannot be had (osm.ts): OpenFreeMap's tiles (the schema of OpenMapTiles), in
 * the colors the site's theme gives to Mapbox Standard (shared/standard.ts), as they are seen on its screens.
 */
import type { ExpressionSpecification, LayerSpecification, StyleSpecification } from "maplibre-gl";
import * as icons from "../shared/generated/icons.ts";
import { WHITE } from "../shared/generated/inks.ts";
import type { Shades } from "../shared/palette.ts";
import { theme } from "../shared/site.ts";
import { NOWHERE, room, TRAIL, trail } from "./trail.ts";

/** Where the tiles come from (src/http.ts lets the page speak to them). */
const TILES = "https://tiles.openfreemap.org/planet";

/** What the mark of a place is called on the map, before its row in PLACES. */
const MARK = "place-";

/** The fonts of live.css, by the names MapLibre reads their weight from. No letters are asked of any server. */
const REGULAR = ["Map Regular"];
const MEDIUM = ["Map Medium"];

type Group = "food" | "culture" | "park" | "stay" | "shop" | "health" | "school" | "sport" | "civic" | "transit";

/** What is worth a mark for who looks for someone, the first ones first: the app's icon, the color, and what OpenStreetMap calls it. */
const PLACES: [icon: string, group: Group, subclasses: string[]][] = [
	[icons.Tram, "transit", ["tram_stop"]],
	[icons.Metro, "transit", ["subway", "light_rail", "monorail", "funicular"]],
	[icons.Rail, "transit", ["station", "halt"]],
	[icons.Bus, "transit", ["bus_station"]],
	[icons.Ferry, "transit", ["ferry_terminal"]],
	[icons.Health, "health", ["hospital", "clinic"]],
	[icons.Culture, "culture", ["museum", "theatre", "arts_centre", "gallery", "attraction", "monument", "castle", "zoo", "theme_park", "concert_hall", "aquarium"]],
	[icons.Cinema, "culture", ["cinema"]],
	[icons.Park, "park", ["park", "garden", "nature_reserve"]],
	[icons.School, "school", ["university", "college", "school", "library"]],
	[icons.Sport, "sport", ["stadium", "sports_centre", "swimming_pool", "golf_course", "ice_rink", "water_park"]],
	[icons.Worship, "civic", ["christian", "muslim", "jewish", "buddhist", "hindu", "sikh", "shinto", "taoist", "place_of_worship"]],
	[icons.Services, "civic", ["townhall", "courthouse", "police", "fire_station", "community_centre", "embassy"]],
	[icons.Post, "civic", ["post_office"]],
	[icons.Hotel, "stay", ["hotel", "hostel", "motel", "guest_house", "camp_site"]],
	[icons.Fuel, "stay", ["fuel"]],
	[icons.Pharmacy, "health", ["pharmacy"]],
	[icons.Food, "food", ["restaurant", "food_court", "biergarten"]],
	[icons.Cafe, "food", ["cafe", "ice_cream"]],
	[icons.Bar, "food", ["bar", "pub", "nightclub"]],
	[icons.Takeaway, "food", ["fast_food"]],
	[icons.Bakery, "food", ["bakery"]],
	[icons.Grocery, "shop", ["supermarket", "marketplace", "department_store", "mall", "convenience"]],
];

interface Look {
	land: string;
	/** From afar, and near: the light of the app's map grows with the zoom. */
	water: [string, string];
	waterName: string;
	green: string;
	wood: string;
	lawn: string;
	plaza: string;
	trade: string;
	school: string;
	health: string;
	industry: string;
	sand: string;
	ice: string;
	building: string;
	buildingEdge: string;
	road: [string, string];
	roadEdge: string;
	path: string;
	pathEdge: string;
	motorway: string;
	motorwayEdge: string;
	trunk: string;
	trunkEdge: string;
	rail: string;
	border: string;
	place: string;
	placeHalo: string;
	quarter: string;
	quarterHalo: string;
	street: string;
	streetHalo: string;
	halo: string;
	/** The disc of a kind of place, and its name. */
	kinds: Record<Group, [string, string]>;
}

/** The marks of places, as Mapbox Standard colors them: the disc of each kind, and its name. No theme changes them. */
const KINDS_DAY: Look["kinds"] = {
	food: ["#fd9731", "#d96a00"],
	culture: ["#f37ac9", "#dc2f9f"],
	park: ["#37ad1f", "#2a7915"],
	stay: ["#8f7fee", "#5d4cd6"],
	shop: ["#639fe9", "#2a73cf"],
	health: ["#fb7474", "#d63333"],
	school: ["#be7e3f", "#8c5f33"],
	sport: ["#20c0df", "#127d92"],
	civic: ["#7492a2", "#596c81"],
	transit: ["#5373d5", "#3b5bc0"],
};
const KINDS_NIGHT: Look["kinds"] = {
	food: ["#eec064", "#eec064"],
	culture: ["#df8bc3", "#df8bc3"],
	park: ["#7dcb6e", "#7dcb6e"],
	stay: ["#9875dd", "#a68bde"],
	shop: ["#8cb5df", "#8cb5df"],
	health: ["#d87575", "#d87575"],
	school: ["#cba786", "#cba786"],
	sport: ["#74c4d2", "#74c4d2"],
	civic: ["#94a4b2", "#a3b1bd"],
	transit: ["#7d95e6", "#93a7ec"],
};

const channels = (color: string): number[] => [1, 3, 5].map((i) => Number.parseInt(color.slice(i, i + 2), 16));
const hex = (values: number[]): string => `#${values.map((v) => Math.round(Math.min(255, Math.max(0, v))).toString(16).padStart(2, "0")).join("")}`;
/** What the light of Standard's night leaves of a color it is given. */
const lit = (color: string, share: number): string => hex(channels(color).map((v) => v * share));
/** Between two colors of a theme, for what it has no name for: the edge of a road, the name of a river. */
function mix(from: string, to: string, share: number): string {
	const end = channels(to);
	return hex(channels(from).map((v, i) => v + (end[i]! - v) * share));
}

/**
 * The map in the colors of a theme. By day they are those Mapbox Standard is given, and its own for what grows and what is
 * built. By night its light takes a share of each: the shares below were measured on its screens under one theme, and are
 * applied to the others.
 */
export function lookOf(s: Shades): Look {
	const m = s.map;
	const night = m.night;
	if (!night)
		return {
			land: m.land,
			water: [m.water, m.water],
			waterName: mix(m.water, s.text, 0.45),
			green: "#b0e8ac",
			wood: "#a9dfa7",
			lawn: "#c1edbc",
			plaza: s.fill,
			trade: "#fcebdf",
			school: "#ede5d0",
			health: "#f2dede",
			industry: s.line,
			sand: "#f6ecd2",
			ice: "#ffffff",
			building: "#f2e5d8",
			buildingEdge: "#e6d4c5",
			road: [m.roads, m.roads],
			roadEdge: mix(s.line, s.absent, 0.1),
			path: m.roads,
			pathEdge: mix(s.line, s.absent, 0.13),
			motorway: m.motorways,
			motorwayEdge: mix(m.motorways, s.text, 0.12),
			trunk: m.trunks,
			trunkEdge: mix(m.trunks, s.text, 0.12),
			rail: mix(s.line, s.absent, 0.4),
			border: mix(s.mark, m.land, 0.3),
			place: m.label,
			placeHalo: m.halo,
			quarter: m.quiet,
			quarterHalo: m.halo,
			street: mix(m.label, m.quiet, 0.35),
			streetHalo: m.roads,
			halo: m.halo,
			kinds: KINDS_DAY,
		};
	return {
		land: s.ground,
		water: [lit(m.water, 0.45), lit(m.water, 0.5)],
		waterName: mix(lit(m.water, 0.5), s.text, 0.22),
		green: lit(night.greenspace, 0.5),
		wood: lit(night.greenspace, 0.46),
		lawn: lit(night.greenspace, 0.54),
		plaza: lit(m.land, 0.54),
		trade: lit(night.commercial, 0.5),
		school: lit(night.education, 0.5),
		health: lit(night.medical, 0.5),
		industry: lit(night.industrial, 0.5),
		sand: "#2f2c2b",
		ice: lit(m.land, 0.7),
		building: lit(night.buildings, 0.5),
		buildingEdge: lit(night.buildings, 0.39),
		road: [lit(m.roads, 0.61), lit(m.roads, 0.7)],
		roadEdge: lit(m.land, 0.8),
		path: m.roads,
		pathEdge: lit(m.land, 0.62),
		motorway: lit(m.motorways, 0.77),
		motorwayEdge: lit(m.motorways, 0.47),
		trunk: lit(m.trunks, 0.77),
		trunkEdge: lit(m.trunks, 0.49),
		rail: lit(m.roads, 0.53),
		border: mix(s.mark, s.ground, 0.3),
		place: lit(m.label, 0.8),
		placeHalo: s.card,
		quarter: lit(m.quiet, 0.85),
		quarterHalo: s.card,
		street: mix(m.label, m.quiet, 0.35),
		streetHalo: lit(m.roads, 0.5),
		halo: lit(m.halo, 0.5),
		kinds: KINDS_NIGHT,
	};
}

/** The site's theme, by night or by day. */
const shadesOf = (night: boolean): Shades => theme[night ? "dark" : "light"];

/** The ground of the map, for what is seen before it is drawn. */
export const groundOf = (night: boolean): string => shadesOf(night).ground;

const is = (key: string, ...values: string[]): ExpressionSpecification => ["match", ["get", key], values, true, false];
const all = (...filters: ExpressionSpecification[]) => ["all", ...filters] as ExpressionSpecification;
const not = (filter: ExpressionSpecification) => ["!", filter] as ExpressionSpecification;
const line: ExpressionSpecification = ["==", ["geometry-type"], "LineString"];
const area: ExpressionSpecification = ["match", ["geometry-type"], ["Polygon", "MultiPolygon"], true, false];

/** How wide a road is drawn, by its class, as in the app: figures at the zooms of 4, 12, 18 and 22. */
function wide(): ExpressionSpecification {
	const at = (motorway: number, primary: number, secondary: number, minor: number, service: number): ExpressionSpecification => [
		"match", ["get", "class"],
		["motorway", "trunk"], ["case", ["==", ["get", "ramp"], 1], minor, motorway],
		"primary", ["case", ["==", ["get", "ramp"], 1], minor, primary],
		["secondary", "tertiary", "busway"], ["case", ["==", ["get", "ramp"], 1], minor, secondary],
		["minor", "minor_construction", "raceway"], minor,
		service,
	];
	return ["interpolate", ["exponential", 1.5], ["zoom"], 4, at(0.8, 0.7, 0, 0, 0), 12, at(3.2, 3, 2.2, 0.6, 0), 18, at(30, 28, 25, 19, 9), 22, at(300, 280, 250, 190, 90)];
}

const PATH: ExpressionSpecification = ["interpolate", ["exponential", 1.5], ["zoom"], 13, 0, 18, 5.5, 22, 70];

/** The larger roads over the smaller. */
const ORDER: ExpressionSpecification = ["match", ["get", "class"], "motorway", 6, "trunk", 5, "primary", 4, ["secondary", "tertiary"], 3, ["minor", "busway"], 2, 1];

/** The whole style, by night or by day, and for a language (`fr` or `en`) of the names. */
export function mapStyle(night: boolean, language: string): StyleSpecification {
	const c = lookOf(shadesOf(night));
	// Between the far and the near, as the light grows.
	const middle = mix(c.road[0], c.road[1], 0.5);
	const name: ExpressionSpecification = ["coalesce", ["get", `name:${language}`], ["get", "name:latin"], ["get", "name"]];
	// Streets, quarters and places keep the name that is written on them: the other is an encyclopedia's.
	const local: ExpressionSpecification = ["coalesce", ["get", "name:latin"], ["get", "name"]];
	const water: ExpressionSpecification = ["interpolate", ["linear"], ["zoom"], 12, c.water[0], 16, c.water[1]];
	const plain: ExpressionSpecification = ["interpolate", ["linear"], ["zoom"], 12, c.road[0], 16, c.road[1]];
	const by = (motorway: string, trunk: string, other: string): ExpressionSpecification => ["match", ["get", "class"], "motorway", motorway, "trunk", trunk, other];

	/** Roads and paths of one level: their edges first, then themselves. */
	const roads = (id: string, where: ExpressionSpecification, faded: number): LayerSpecification[] => [
		{
			id: `${id}-path-edge`, type: "line", source: "map", "source-layer": "transportation", minzoom: 15,
			filter: all(line, is("class", "path"), where),
			layout: { "line-cap": "round", "line-join": "round" },
			paint: { "line-color": c.pathEdge, "line-gap-width": PATH, "line-width": ["interpolate", ["linear"], ["zoom"], 15, 0.4, 18, 1], "line-opacity": faded },
		},
		{
			id: `${id}-path`, type: "line", source: "map", "source-layer": "transportation", minzoom: 14,
			filter: all(line, is("class", "path"), not(is("subclass", "platform", "corridor")), where),
			layout: { "line-cap": "round", "line-join": "round" },
			paint: { "line-color": c.path, "line-width": PATH, "line-opacity": ["interpolate", ["linear"], ["zoom"], 14, 0, 15.5, faded] },
		},
		{
			id: `${id}-edge`, type: "line", source: "map", "source-layer": "transportation", minzoom: 13,
			filter: all(line, not(is("class", "path", "rail", "transit", "ferry", "aerialway", "pier", "bridge", "track")), where),
			layout: { "line-cap": "round", "line-join": "round", "line-sort-key": ORDER },
			paint: { "line-color": by(c.motorwayEdge, c.trunkEdge, c.roadEdge), "line-gap-width": wide(), "line-width": ["interpolate", ["exponential", 1.5], ["zoom"], 13, 0, 14, 0.8, 22, 2], "line-opacity": faded },
		},
		{
			id, type: "line", source: "map", "source-layer": "transportation", minzoom: 4,
			filter: all(line, not(is("class", "path", "rail", "transit", "ferry", "aerialway", "pier", "bridge", "track")), where),
			layout: { "line-cap": "round", "line-join": "round", "line-sort-key": ORDER },
			paint: {
				"line-color": ["step", ["zoom"], by(c.motorway, c.trunk, c.road[0]), 13, by(c.motorway, c.trunk, middle), 15, by(c.motorway, c.trunk, c.road[1])],
				"line-width": wide(),
				// From afar the motorways are only a hint.
				"line-opacity": ["interpolate", ["linear"], ["zoom"], 5, 0.4 * faded, 9, faded],
			},
		},
	];

	const mark = ["match", ["get", "subclass"], ...PLACES.flatMap(([, , subclasses], i) => [subclasses, `${MARK}${i}`]), ""] as unknown as ExpressionSpecification;
	const groups = Object.keys(c.kinds) as Group[];
	const inGroup = (group: Group) => PLACES.filter((p) => p[1] === group).flatMap((p) => p[2]);
	const placeColor = ["match", ["get", "subclass"], ...groups.flatMap((group) => [inGroup(group), c.kinds[group][1]]), c.quarter] as unknown as ExpressionSpecification;
	/** The first in the list of PLACES are kept when two marks meet. */
	const first = ["match", ["get", "subclass"], ...PLACES.flatMap(([, , subclasses], i) => [subclasses, i * 8]), 999] as unknown as ExpressionSpecification;

	const text = (color: string, halo: string, width = 1, blur = 0) => ({ "text-color": color, "text-halo-color": halo, "text-halo-width": width, "text-halo-blur": blur });
	const settlement = (id: string, classes: string[], minzoom: number, maxzoom: number, size: ExpressionSpecification, font: string[]): LayerSpecification => ({
		id, type: "symbol", source: "map", "source-layer": "place", minzoom, maxzoom, filter: is("class", ...classes),
		layout: { "text-field": name, "text-font": font, "text-size": size, "text-max-width": 7, "text-line-height": 1.1, "symbol-sort-key": ["get", "rank"], "text-padding": 4 },
		paint: text(c.place, c.placeHalo, 1.2, 0.4),
	});

	return {
		version: 8,
		// Half a second for what fades in with the zoom; what moves is not drawn by this style.
		transition: { duration: 300, delay: 0 },
		sources: { map: { type: "vector", url: TILES }, [TRAIL]: NOWHERE as never },
		layers: [
			{ id: "land", type: "background", paint: { "background-color": c.land } },
			// From afar, what grows on the ground; from near, what it is used for.
			{
				id: "cover", type: "fill", source: "map", "source-layer": "landcover", filter: is("class", "wood", "grass", "ice", "sand", "wetland"),
				paint: {
					"fill-color": ["match", ["get", "class"], "wood", c.wood, "ice", c.ice, "sand", c.sand, ["match", ["get", "subclass"], ["park", "garden", "village_green", "golf_course", "recreation_ground", "nature_reserve"], c.green, c.lawn]],
					"fill-opacity": ["interpolate", ["linear"], ["zoom"], 5, 0.5, 10, 0.75, 13, 1],
					"fill-antialias": false,
				},
			},
			{
				id: "use", type: "fill", source: "map", "source-layer": "landuse", minzoom: 10,
				filter: is("class", "commercial", "retail", "industrial", "garages", "railway", "school", "university", "college", "kindergarten", "education", "library", "hospital", "cemetery", "stadium", "pitch", "track", "playground", "zoo", "theme_park"),
				paint: {
					"fill-color": [
						"match", ["get", "class"],
						["commercial", "retail"], c.trade,
						["industrial", "garages", "railway"], c.industry,
						["school", "university", "college", "kindergarten", "education", "library"], c.school,
						"hospital", c.health,
						["cemetery", "zoo", "theme_park"], c.green,
						c.lawn,
					],
					"fill-opacity": ["interpolate", ["linear"], ["zoom"], 10, 0, 12, 1],
				},
			},
			{ id: "waterway", type: "line", source: "map", "source-layer": "waterway", minzoom: 8, filter: not(is("brunnel", "tunnel")), layout: { "line-cap": "round" }, paint: { "line-color": water, "line-width": ["interpolate", ["exponential", 1.3], ["zoom"], 9, ["match", ["get", "class"], ["river", "canal"], 0.6, 0], 20, ["match", ["get", "class"], ["river", "canal"], 9, 3]] } },
			{ id: "water", type: "fill", source: "map", "source-layer": "water", filter: not(is("brunnel", "tunnel")), paint: { "fill-color": water } },
			{ id: "plaza", type: "fill", source: "map", "source-layer": "transportation", minzoom: 13, filter: all(area, is("class", "path", "service", "pier", "bridge")), paint: { "fill-color": c.plaza, "fill-opacity": ["interpolate", ["linear"], ["zoom"], 13, 0, 14, 1] } },
			{ id: "runway", type: "line", source: "map", "source-layer": "aeroway", minzoom: 11, filter: all(line, is("class", "runway", "taxiway")), layout: { "line-cap": "butt" }, paint: { "line-color": c.road[0], "line-opacity": 0.6, "line-width": ["interpolate", ["exponential", 1.5], ["zoom"], 11, ["match", ["get", "class"], "runway", 3, 0.5], 18, ["match", ["get", "class"], "runway", 60, 16]] } },
			{ id: "ferry", type: "line", source: "map", "source-layer": "transportation", minzoom: 8, filter: all(line, is("class", "ferry")), paint: { "line-color": c.waterName, "line-opacity": 0.7, "line-width": 0.9, "line-dasharray": [8, 4] } },
			...roads("tunnel", is("brunnel", "tunnel"), 0.4),
			{
				id: "building", type: "fill", source: "map", "source-layer": "building", minzoom: 14,
				paint: { "fill-color": c.building, "fill-outline-color": c.buildingEdge, "fill-opacity": ["interpolate", ["linear"], ["zoom"], 14.3, 0, 15.6, 1] },
			},
			...roads("road", not(is("brunnel", "tunnel", "bridge")), 1),
			{ id: "rail", type: "line", source: "map", "source-layer": "transportation", minzoom: 11, filter: all(line, is("class", "rail", "transit"), not(is("brunnel", "tunnel")), not(is("service", "yard", "siding", "spur", "crossover"))), paint: { "line-color": c.rail, "line-width": ["interpolate", ["exponential", 1.5], ["zoom"], 11, 0.6, 14, 0.9, 18, 1.8] } },
			{ id: "rail-ties", type: "line", source: "map", "source-layer": "transportation", minzoom: 15, filter: all(line, is("class", "rail"), not(is("brunnel", "tunnel"))), paint: { "line-color": c.rail, "line-width": ["interpolate", ["exponential", 1.5], ["zoom"], 15, 2, 18, 7], "line-dasharray": [0.12, 1.4] } },
			...roads("bridge", is("brunnel", "bridge"), 1),
			{ id: "region", type: "line", source: "map", "source-layer": "boundary", minzoom: 4, filter: all(["==", ["get", "admin_level"], 4], ["!=", ["get", "maritime"], 1]), paint: { "line-color": c.border, "line-opacity": 0.35, "line-width": ["interpolate", ["linear"], ["zoom"], 4, 0.5, 12, 1.2], "line-dasharray": [3, 2] } },
			{ id: "country", type: "line", source: "map", "source-layer": "boundary", filter: all(["==", ["get", "admin_level"], 2], ["!=", ["get", "maritime"], 1]), layout: { "line-join": "round" }, paint: { "line-color": c.border, "line-opacity": 0.75, "line-width": ["interpolate", ["linear"], ["zoom"], 3, 0.6, 12, 2] } },

			...trail(night),

			// ----- names -----
			{ id: "river-name", type: "symbol", source: "map", "source-layer": "waterway", minzoom: 12, filter: is("class", "river", "canal"), layout: { "symbol-placement": "line", "text-field": name, "text-font": REGULAR, "text-size": ["interpolate", ["linear"], ["zoom"], 12, 12, 18, 18], "text-letter-spacing": 0.05, "text-max-angle": 30, "symbol-spacing": 400 }, paint: text(c.waterName, c.water[1], 0) },
			{ id: "water-name", type: "symbol", source: "map", "source-layer": "water_name", layout: { "text-field": name, "text-font": REGULAR, "text-size": ["interpolate", ["linear"], ["zoom"], 2, 11, 14, 14], "text-letter-spacing": ["match", ["get", "class"], "ocean", 0.2, 0.06], "text-max-width": 6 }, paint: text(c.waterName, c.water[1], 0) },
			{
				id: "street-name", type: "symbol", source: "map", "source-layer": "transportation_name", minzoom: 12.5,
				filter: [
					"step", ["zoom"], is("class", "motorway", "trunk", "primary", "secondary"),
					14, is("class", "motorway", "trunk", "primary", "secondary", "tertiary"),
					15, not(is("class", "path", "service", "ferry", "rail", "aerialway", "track")),
					17, not(is("class", "ferry", "rail", "aerialway")),
				],
				layout: {
					"symbol-placement": "line", "text-field": local, "text-font": MEDIUM, "text-transform": "uppercase", "text-letter-spacing": 0.13, "text-max-angle": 30, "text-padding": 6, "symbol-spacing": 320,
					"symbol-sort-key": ["-", 10, ORDER],
					"text-size": ["interpolate", ["linear"], ["zoom"], 12, ["match", ["get", "class"], ["motorway", "trunk", "primary", "secondary", "tertiary"], 10, 8.5], 18, ["match", ["get", "class"], ["motorway", "trunk", "primary", "secondary", "tertiary"], 15, 13]],
				},
				paint: text(c.street, c.streetHalo, 1),
			},
			{
				id: "place-name", type: "symbol", source: "map", "source-layer": "poi", minzoom: 14.5,
				filter: all(["!=", mark, ""], ["has", "name"], ["step", ["zoom"], ["<=", ["get", "rank"], 2], 15, ["<=", ["get", "rank"], 8], 16, ["<=", ["get", "rank"], 25], 17, true]),
				layout: {
					"icon-image": mark, "icon-padding": 3,
					"text-field": local, "text-font": MEDIUM, "text-size": 13, "text-anchor": "top", "text-offset": [0, 0.85], "text-max-width": 8, "text-line-height": 1.15,
					"text-padding": ["interpolate", ["linear"], ["zoom"], 15, 12, 17, 4], "symbol-sort-key": ["+", first, ["get", "rank"]],
				},
				paint: text(placeColor as unknown as string, c.halo, 1.1),
			},
			{
				id: "quarter-name", type: "symbol", source: "map", "source-layer": "place", minzoom: 11, maxzoom: 16.5, filter: ["step", ["zoom"], is("class", "suburb"), 13, is("class", "suburb", "quarter"), 14, is("class", "suburb", "quarter", "neighbourhood")],
				layout: { "text-field": local, "text-font": MEDIUM, "text-transform": "uppercase", "text-letter-spacing": ["match", ["get", "class"], "suburb", 0.15, 0.08], "text-size": ["interpolate", ["linear"], ["zoom"], 11, 11, 15, 15], "text-max-width": 7, "text-padding": 8, "symbol-sort-key": ["get", "rank"] },
				paint: text(c.quarter, c.quarterHalo, 1.3),
			},
			settlement("hamlet-name", ["hamlet", "isolated_dwelling", "island"], 12.5, 17, ["interpolate", ["linear"], ["zoom"], 12, 11, 15, 14], REGULAR),
			settlement("village-name", ["village"], 9.5, 16, ["interpolate", ["linear"], ["zoom"], 9, 11, 15, 18], REGULAR),
			settlement("town-name", ["town"], 7, 16, ["interpolate", ["linear"], ["zoom"], 7, 11, 13, 19], REGULAR),
			settlement("city-name", ["city"], 3.5, 15, ["interpolate", ["linear"], ["zoom"], 4, ["step", ["get", "rank"], 14, 4, 11], 8, ["step", ["get", "rank"], 19, 4, 15], 13, ["step", ["get", "rank"], 24, 6, 20]], MEDIUM),
			{ id: "state-name", type: "symbol", source: "map", "source-layer": "place", minzoom: 5, maxzoom: 8, filter: is("class", "state", "province"), layout: { "text-field": name, "text-font": MEDIUM, "text-transform": "uppercase", "text-letter-spacing": 0.15, "text-size": ["interpolate", ["linear"], ["zoom"], 5, 9, 8, 13], "text-max-width": 6 }, paint: text(c.quarter, c.quarterHalo, 1) },
			{ id: "country-name", type: "symbol", source: "map", "source-layer": "place", maxzoom: 7, filter: all(is("class", "country"), ["<=", ["get", "rank"], ["step", ["zoom"], 2, 5, 6]]), layout: { "text-field": name, "text-font": MEDIUM, "text-size": ["interpolate", ["linear"], ["zoom"], 1, ["step", ["get", "rank"], 11, 2, 9], 6, ["step", ["get", "rank"], 21, 2, 17, 3, 13]], "text-max-width": 6, "symbol-sort-key": ["get", "rank"] }, paint: text(c.place, c.placeHalo, 1.25) },
			room,
		],
	};
}

/** What the mark of a place is drawn with, from the name the style gives it. */
export function placeMark(image: string, night: boolean): { icon: string; ground: string; edge: string; ink: string; square: boolean } | null {
	const found = image.startsWith(MARK) ? PLACES[Number(image.slice(MARK.length))] : undefined;
	if (!found) {
		return null;
	}
	const [icon, group] = found;
	const c = lookOf(shadesOf(night));
	return { icon, ground: c.kinds[group][0], edge: c.halo, ink: night ? c.halo : WHITE, square: group === "transit" };
}
