import { VectorTile, type VectorTileFeature } from "@mapbox/vector-tile";
import { PbfReader } from "pbf";
import { english, french } from "../generated/mapwords.ts";
import { metersPerPixel, type Tile, TILE_PX, unworld, world } from "./grids.ts";
import type { LatLon } from "./latlon.ts";
import { type Kind, kindOf, type Place, SERVICES, type Service } from "./place.ts";
import { clean, folded } from "./text.ts";

/** What a thing on the map is to someone standing next to it. */
export const TRAITS = ["LandUse", "LandCover", "Building", "Road", "Water", "Waterway", "Nature", "Stop", "Place", "Airport", "Locality"] as const;
export type Trait = (typeof TRAITS)[number];

/** Something at or near a point, as the map data of the services has it. */
export interface Nearby {
	trait: Trait;
	name: string | null;
	/** What kind of one it is, in the services' word: `living street`. */
	kind: string | null;
	/** Meters from the point; 0 when the point is in it. */
	distance: number;
	by: Service[];
	heightM?: number | null;
	/** Where it is, or where it comes nearest to the point. */
	at?: LatLon | null;
}

export const isHere = (n: Nearby): boolean => n.distance < 1;

/** The words of map data in French; in English the services' own are read as they are. */
export const mapWord = (kind: string, language: string): string => (language === "fr" ? (french[kind] ?? french[kind.replace(/s$/, "")] ?? kind) : (english[kind] ?? kind));

/** How far around the point things are listed, in meters. */
export const RADIUS_M = 60;
/** A locality is a point at its middle: the nearest within this distance is the one the point is likely in. */
const LOCALITY_M = 1_000;
const MAX_NAME = 60;

const LAYERS: Partial<Record<Service, Set<string>>> = {
	Here: new Set(["landuse", "buildings", "water", "roads", "places", "pois"]),
	TomTom: new Set(["land_cover", "land_use", "buildings", "water", "water_lines", "roads", "places", "carto_labels", "poi"]),
	Esri: new Set([
		"Marine area", "Vegetation small scale", "Admin0 forest or park", "Admin1 forest or park", "Openspace or forest", "Park or farming", "Golf course", "Cemetery", "Zoo", "Beach",
		"Water area large scale", "Water area", "Building", "Water line large scale", "Water line", "Road/label", "City small scale", "City large scale", "Neighborhood",
		"Marine area/label", "Water area large scale/label", "Water area/label", "Water line large scale/label", "Water line/label", "Landform/label", "Airport/label",
	]),
};

interface Thing {
	trait: Trait;
	name: string | null;
	kind: string | null;
	height?: number | null;
}

const POINT = 1;
const LINE = 2;
const POLYGON = 3;

type Part = number[];

const text = (f: VectorTileFeature, key: string) => clean(f.properties[key]);
const number = (f: VectorTileFeature, key: string) => (typeof f.properties[key] === "number" ? (f.properties[key] as number) : null);

/** The kinds of places the map shows from the tiles of HERE, TomTom and Esri: what one goes to, not what one passes. */
export const SHOWN: ReadonlySet<Kind> = new Set<Kind>(["Food", "Cafe", "Bar", "Bakery", "Grocery", "Shop", "Pharmacy", "Health", "Fuel", "Charging", "Parking", "Money", "Hotel", "Culture", "Cinema", "Park", "Sport", "Post"]);

/** Of health, what one goes to without an appointment: a practice is a person's name more than a place. */
const HOSPITAL = ["hospital", "emergency"];

/** A name as short as a map's: what comes before a list of what the place does. */
export function short(name: string): string {
	if (name.length <= 26) return name;
	const cuts = [", ", " - ", " – ", " | ", " ("].map((c) => name.indexOf(c)).filter((i) => i >= 8);
	return cuts.length > 0 ? name.slice(0, Math.min(...cuts)) : name;
}

/** The named places of a tile of HERE, TomTom or Esri: a business or a sight each, stops left to the map of Mapbox (Surroundings.places). */
export function placesInTile(service: Service, bytes: ArrayBuffer, id: Tile, language: string): Place[] {
	if (service === "Mapbox") return [];
	const tile = new VectorTile(new PbfReader(new Uint8Array(bytes)));
	const names = service === "Here" ? ["pois"] : service === "TomTom" ? ["poi"] : Object.keys(ESRI_PLACES);
	const n = 2 ** id.z;
	const out: Place[] = [];
	for (const layerName of names) {
		const layer = tile.layers[layerName];
		if (!layer) continue;
		for (let i = 0; i < layer.length; i++) {
			const f = layer.feature(i);
			if (f.type !== POINT) continue;
			const words = service === "Here" ? [text(f, "kind"), text(f, "kind_detail")] : service === "TomTom" ? [text(f, "category"), text(f, "subcategory")] : [text(f, "category_labels")];
			if ((service === "Here" && HERE_STOPS.has(text(f, "kind") ?? "")) || (service === "TomTom" && text(f, "group") === "transport")) continue;
			const kind = service === "Esri" ? esriKind(words[0], ESRI_PLACES[layerName] ?? null) : kindOf(words);
			if (!SHOWN.has(kind) || (kind === "Health" && !words.some((w) => w && HOSPITAL.some((h) => w.toLowerCase().includes(h))))) continue;
			const name = label(service, f, language);
			const at = f.loadGeometry()[0]?.[0];
			if (!name || !at) continue;
			const category = service === "Esri" ? words[0]?.split(">").at(-1) : words.find(Boolean);
			out.push({ name, position: unworld((id.x + at.x / layer.extent) / n, (id.y + at.y / layer.extent) / n), kind, service, address: {}, category: word(category) });
		}
	}
	return out;
}

/** The layers of Esri's places (World_Places_v2, Foursquare's) of what one goes to, with what a place of each is when nothing more is said. */
export const ESRI_PLACES: Readonly<Record<string, Kind | null>> = {
	"Food and Drink place": "Food", "Shop or Service place": null, "Lodging place": "Hotel", "Medical place": null, "Arts and Entertainment place": "Culture",
	"Landmark place": "Culture", "Outdoors place": "Park", "Sport place": "Sport", "Religion place": "Worship", "Transportation place": null, "POI Other place": null,
};

/** What Foursquare's first word says when the rest says nothing: « Dining and Drinking > Bistro ». */
const ESRI_FAMILIES: Readonly<Record<string, Kind>> = {
	"dining and drinking": "Food", retail: "Shop", "arts and entertainment": "Culture", "sports and recreation": "Sport", "health and medicine": "Health",
};
const EATING: ReadonlySet<Kind> = new Set<Kind>(["Food", "Cafe", "Bar", "Bakery"]);

/**
 * The kind of one of Esri's places, from Foursquare's category, most precise last: « Retail > Food and Beverage Retail >
 * Supermarket ». The most precise word that says one wins; what sells in a place to eat stays one: « Dessert Shop ».
 */
function esriKind(labels: string | null | undefined, layer: Kind | null): Kind {
	const levels = (labels ?? "").split(">").map(folded).filter((l) => l !== "");
	const usual = ESRI_FAMILIES[levels[0] ?? ""];
	const said = levels.slice(1).reverse().map((l) => kindOf([l])).find((k) => k !== "Place");
	if (said === undefined) return usual ?? layer ?? "Place";
	return usual === "Food" && !EATING.has(said) ? "Food" : said;
}

/** A place on Mapbox's map, as its tiles give it. */
export interface MapboxPlace {
	/** Its names, the one its map writes first. */
	names: string[];
	position: LatLon;
	/** How important it is, the most first (`filterrank`); how large its name is written (`sizerank`); its class. */
	rank: number;
	size: number;
	group: string;
}

/**
 * The places Mapbox knows (streets-v8-lite, the tiles its Standard map is drawn from), with what decides whether and where
 * its map draws them: those of the other services that are the same are left to it (Surroundings.mapboxPlaces).
 */
export function mapboxPlaces(bytes: ArrayBuffer, id: Tile, language: string): MapboxPlace[] {
	const layer = new VectorTile(new PbfReader(new Uint8Array(bytes))).layers["poi_label"];
	if (!layer) return [];
	const n = 2 ** id.z;
	const out: MapboxPlace[] = [];
	for (let i = 0; i < layer.length; i++) {
		const f = layer.feature(i);
		const at = f.type === POINT ? f.loadGeometry()[0]?.[0] : undefined;
		if (!at) continue;
		// What the map writes first (Standard: `name_en`, else `name`), then its other names.
		const names = [...new Set([text(f, "name_en"), text(f, "name"), text(f, `name_${language}`)].map((t) => (t ? usable(t) : null)).filter((t): t is string => t !== null))];
		if (names.length === 0) continue;
		const rank = f.properties["filterrank"];
		const size = f.properties["sizerank"];
		out.push({
			names,
			position: unworld((id.x + at.x / layer.extent) / n, (id.y + at.y / layer.extent) / n),
			rank: typeof rank === "number" ? Math.trunc(rank) : 5,
			size: typeof size === "number" ? Math.trunc(size) : 16,
			group: text(f, "class") ?? "",
		});
	}
	return out;
}

/** What the tile [bytes] holds at and around [point], nearest first. Throws when they are not a tile. */
export function readTile(service: Service, bytes: ArrayBuffer, id: Tile, point: LatLon, language: string): Nearby[] {
	const tile = new VectorTile(new PbfReader(new Uint8Array(bytes)));
	const [wx, wy] = world(point);
	const n = 2 ** id.z;
	const wide = metersPerPixel(point.lat, id.z) * TILE_PX;
	const out: Nearby[] = [];
	for (const [name, layer] of Object.entries(tile.layers)) {
		if (!LAYERS[service]?.has(name)) continue;
		const unit = wide / layer.extent;
		const x = (wx * n - id.x) * layer.extent;
		const y = (wy * n - id.y) * layer.extent;
		for (let i = 0; i < layer.length; i++) {
			const f = layer.feature(i);
			const named = () => label(service, f, language);
			const thing = service === "Here" ? here(name, f, named) : service === "TomTom" ? tomtom(name, f, named) : esri(name, f, named);
			if (!thing || (thing.kind && CLUTTER.has(thing.kind))) continue;
			const parts = f.loadGeometry().map((ring) => ring.flatMap((p) => [p.x, p.y]));
			const near = nearest(f.type, parts, x, y);
			if (!near) continue;
			const distance = Math.hypot(x - near[0], y - near[1]) * unit;
			if (distance > (thing.trait === "Locality" ? LOCALITY_M : RADIUS_M)) continue;
			out.push({ trait: thing.trait, name: thing.name, kind: thing.kind, distance, by: [service], heightM: thing.height ?? null, at: unworld((id.x + near[0] / layer.extent) / n, (id.y + near[1] / layer.extent) / n) });
		}
	}
	return tidy(out);
}

const most = (values: string[]): string | null => {
	const counts = new Map<string, number>();
	for (const v of values) counts.set(v, (counts.get(v) ?? 0) + 1);
	let kept: string | null = null;
	for (const [v, c] of counts) if (kept === null || c > counts.get(kept)!) kept = v;
	return kept;
};

/**
 * One list of what the services say: a thing several of them know is there once, with all of them behind it. Of the
 * localities and of the buildings without a name, only the nearest is kept.
 */
export function mergeNearby(all: Nearby[][]): Nearby[] {
	const groups = new Map<string, Nearby[]>();
	for (const thing of all.flat()) {
		const key = thing.name !== null ? `${family(thing.trait)}|${spelled(thing.name)}` : `${thing.trait}|${thing.trait === "Building" ? null : thing.kind}`;
		groups.set(key, [...(groups.get(key) ?? []), thing]);
	}
	const merged = [...groups.values()].map((same): Nearby => {
		const near = same.reduce((a, b) => (b.distance < a.distance ? b : a));
		const heights = same.filter((t) => t.distance <= near.distance + 3 && t.heightM != null).map((t) => t.heightM!).sort((a, b) => a - b);
		const names = same.flatMap((t) => (t.name === null ? [] : [t.name]));
		const weight = (name: string) => name.length - (name.includes(".") ? 100 : 0);
		return {
			...near,
			// Written out rather than abbreviated.
			name: names.length ? names.reduce((a, b) => (weight(b) > weight(a) ? b : a)) : null,
			by: SERVICES.filter((s) => same.some((t) => t.by.includes(s))),
			// The word most services use; a word before none.
			kind: most(same.flatMap((t) => (t.kind === null ? [] : [t.kind]))),
			heightM: heights[Math.floor(heights.length / 2)] ?? null,
			at: near.at ?? same.find((t) => t.at)?.at ?? null,
		};
	});
	return tidy(merged);
}

function tidy(list: Nearby[]): Nearby[] {
	const sorted = [...list].sort((a, b) => a.distance - b.distance || TRAITS.indexOf(a.trait) - TRAITS.indexOf(b.trait));
	const locality = sorted.find((t) => t.trait === "Locality");
	const plain = sorted.filter((t) => t.trait === "Building" && t.name === null);
	// A large building is drawn in parts: its height is that of the tallest one at the point.
	const building = plain.filter((t) => t.distance <= plain[0]!.distance + 1).reduce<Nearby | undefined>((a, b) => (a && (a.heightM ?? 0) >= (b.heightM ?? 0) ? a : b), undefined);
	// A building known by its name needs no second line for its walls.
	const known = building !== undefined && sorted.some((t) => t.trait === "Building" && t.name !== null && t.distance <= building.distance + 1);
	const seen = new Set<string>();
	return sorted
		.filter((t) => (t.trait !== "Locality" || t === locality) && (t.trait !== "Building" || t.name !== null || (t === building && !known)))
		.filter((t) => {
			const key = [t.trait, t.name === null ? null : spelled(t.name), t.name === null ? t.kind : null].join("|");
			return !seen.has(key) && seen.add(key);
		});
}

/** One service's water is another's natural feature. */
function family(t: Trait): string {
	if (t === "Water" || t === "Waterway" || t === "Nature") return "water";
	if (t === "LandUse" || t === "LandCover") return "land";
	if (t === "Place" || t === "Stop" || t === "Airport" || t === "Building") return "place";
	return t;
}

const STREETS: Record<string, string> = { pl: "place", av: "avenue", ave: "avenue", bd: "boulevard", bld: "boulevard", blvd: "boulevard", boul: "boulevard", r: "rue", rte: "route", ch: "chemin", che: "chemin", all: "allee", al: "allee", crs: "cours", cr: "cours", imp: "impasse", sq: "square", q: "quai", pass: "passage", res: "residence", fbg: "faubourg", fg: "faubourg", esp: "esplanade", prom: "promenade" };
const SHORT: Record<string, string> = { st: "saint", ste: "sainte", dr: "docteur", gal: "general", mal: "marechal", pdt: "president", prof: "professeur", cdt: "commandant", col: "colonel", cap: "capitaine" };

/** A name as it is compared: without accents, and with the abbreviations of street signs written out. */
export const spelled = (name: string): string =>
	folded(name)
		.split(" ")
		.map((w, i) => (i === 0 ? STREETS[w] : undefined) ?? SHORT[w] ?? w)
		.join(" ");

/** Street furniture says nothing of where one is. */
export const CLUTTER = new Set(["information board", "guidepost", "board", "bench", "waste basket", "recycling", "vending machine", "street lamp", "bollard", "post box", "information", "tactile map"]);

// ----- distances, in the units of the tile -----

/** The point of a feature nearest to ([x], [y]): the point itself inside an area. */
function nearest(type: number, parts: Part[], x: number, y: number): [number, number] | null {
	if (type === POLYGON && inRings(parts, x, y)) return [x, y];
	let best: [number, number] | null = null;
	let least = Number.POSITIVE_INFINITY;
	const keep = (cx: number, cy: number) => {
		const d = Math.hypot(x - cx, y - cy);
		if (d < least) {
			least = d;
			best = [cx, cy];
		}
	};
	for (const part of parts) {
		if (part.length === 2) keep(part[0]!, part[1]!);
		for (let i = 0; i < part.length - 3; i += 2) {
			const [ax, ay] = [part[i]!, part[i + 1]!];
			const dx = part[i + 2]! - ax;
			const dy = part[i + 3]! - ay;
			const squared = dx * dx + dy * dy;
			const t = squared === 0 ? 0 : Math.min(1, Math.max(0, ((x - ax) * dx + (y - ay) * dy) / squared));
			keep(ax + t * dx, ay + t * dy);
		}
	}
	return best;
}

/** Even-odd rule, over all the rings: holes and several polygons included. */
function inRings(rings: Part[], x: number, y: number): boolean {
	let odd = false;
	for (const r of rings)
		for (let i = 0; i < r.length - 3; i += 2) {
			const [ax, ay, bx, by] = [r[i]!, r[i + 1]!, r[i + 2]!, r[i + 3]!];
			if (ay > y !== by > y && x < ((bx - ax) * (y - ay)) / (by - ay) + ax) odd = !odd;
		}
	return odd;
}

// ----- what each service calls things -----

function label(service: Service, f: VectorTileFeature, language: string): string | null {
	const keys = service === "Here" ? [`name:${language}`, "name"] : service === "Esri" ? [`_name_${language}`, "_name_global", "_name", "_name_local"] : [`name_${language}`, "name"];
	for (const key of keys) {
		const found = text(f, key);
		if (found) return usable(found);
	}
	return null;
}

/** What operators add to the name of a stand: `Sillage Sainte-Lune-Parking-Arceau-20417-zidSIL01K4Q`. */
const IDENTIFIER = /[-_ ]+\d{3,}[-_ ]+[A-Za-z]*\d\w{3,}$/;

/** A name someone would use: identifiers of operators (`saintelune_parking_Arceau_20417`) are none. */
export function usable(name: string): string | null {
	const t = name.replace(IDENTIFIER, "").split(/\s+/).join(" ").trim();
	return t === "" || t.includes("_") || !/[\p{L}\p{N}]/u.test(t) ? null : t.slice(0, MAX_NAME);
}

/** `living_street` → `living street`. */
export const word = (kind: string | null | undefined): string | null => kind?.replace(/[_-]/g, " ").trim().toLowerCase() || null;

const HERE_STOPS = new Set(["station", "bus_stop", "tram_stop", "ferry_terminal", "subway_entrance"]);

function here(layer: string, f: VectorTileFeature, name: () => string | null): Thing | null {
	const kind = text(f, "kind");
	const detail = text(f, "kind_detail");
	const named = (trait: Trait, sort: string | null): Thing | null => {
		const n = name();
		return n ? { trait, name: n, kind: sort } : null;
	};
	// A zone of traffic rules is no use of the land.
	if (layer === "landuse") return f.type === POLYGON && kind && kind !== "low_emission_zone" ? { trait: "LandUse", name: name(), kind: word(kind) } : null;
	if (layer === "water") return f.type === POLYGON ? { trait: "Water", name: name(), kind: null } : f.type === LINE ? { trait: "Waterway", name: name(), kind: word(kind) } : null;
	if (layer === "buildings") return f.type === POLYGON ? building(name(), detail, number(f, "height")) : null;
	if (layer === "roads") return f.type === LINE ? named("Road", word(detail ?? kind)) : null;
	if (layer === "places") return f.type === POINT ? named("Locality", word(detail ?? kind)) : null;
	if (layer === "pois") return f.type === POINT ? named(kind && HERE_STOPS.has(kind) ? "Stop" : "Place", word(kind)) : null;
	return null;
}

function tomtom(layer: string, f: VectorTileFeature, name: () => string | null): Thing | null {
	const category = text(f, "category");
	const sub = text(f, "subcategory");
	const named = (trait: Trait, sort: string | null): Thing | null => {
		const n = name();
		return n ? { trait, name: n, kind: sort } : null;
	};
	if (layer === "land_use" && f.type === POLYGON) {
		const tag = text(f, "primary_tag");
		const use = (tag?.includes(":") ? tag.slice(tag.indexOf(":") + 1) : "") || category;
		return use ? { trait: "LandUse", name: name(), kind: word(use) } : null;
	}
	if (layer === "land_cover" && f.type === POLYGON && category) return { trait: "LandCover", name: name(), kind: word(category) };
	if (layer === "water" && f.type === POLYGON) return { trait: "Water", name: name(), kind: null };
	if (layer === "water_lines" && f.type === LINE) return { trait: "Waterway", name: name(), kind: word(category) };
	if (layer === "buildings" && f.type === POLYGON) return building(name(), sub, number(f, "height"));
	if (layer === "roads" && f.type === LINE) return named("Road", word(sub ?? category));
	if (layer === "places" && f.type === POINT) return named("Locality", word(sub ?? category));
	if (layer === "carto_labels" && f.type === POINT) return named("Nature", null);
	if (layer === "poi" && f.type === POINT) {
		const stop = text(f, "group") === "transport" && ["station", "stop", "terminal"].some((w) => category?.includes(w));
		return named(stop ? "Stop" : "Place", word(category));
	}
	return null;
}

const ESRI_ROADS: Record<number, string> = { 0: "motorway", 1: "motorway", 75: "motorway", 2: "major road", 3: "major road", 4: "minor road", 5: "minor road", 6: "pedestrian" };

/** Esri's layers are named after what they hold; numbers tell the kinds apart. */
function esri(layer: string, f: VectorTileFeature, name: () => string | null): Thing | null {
	const symbol = number(f, "_symbol");
	const plain = (trait: Trait, kind: string | null): Thing => ({ trait, name: null, kind });
	if (f.type === POLYGON) {
		switch (layer) {
			case "Park or farming":
				return plain("LandUse", "park or farming");
			case "Openspace or forest":
				return plain("LandUse", "open space or forest");
			case "Admin0 forest or park": case "Admin1 forest or park":
				return plain("LandUse", "forest or park");
			case "Golf course": case "Cemetery": case "Zoo": case "Beach":
				return plain("LandUse", layer.toLowerCase());
			case "Vegetation small scale":
				return plain("LandCover", "vegetation");
			case "Water area":
				return symbol === 1 ? plain("LandCover", "playa") : symbol === 2 ? plain("LandCover", "ice") : symbol === 3 ? plain("LandCover", "swamp") : plain("Water", null);
			case "Marine area": case "Water area large scale":
				return plain("Water", null);
			case "Building":
				return plain("Building", null);
			default:
				return null;
		}
	}
	const named = (trait: Trait, sort: string | null): Thing | null => {
		const n = name();
		return n ? { trait, name: n, kind: sort } : null;
	};
	switch (layer) {
		// The names of roads are lines of their own, by class.
		case "Road/label": {
			const kind = ESRI_ROADS[number(f, "_label_class") ?? -1];
			return kind ? named("Road", kind) : null;
		}
		case "Water line/label": case "Water line large scale/label":
			return named("Waterway", null);
		case "Water line": case "Water line large scale":
			return plain("Waterway", null);
		case "City small scale": case "City large scale":
			return named("Locality", "city");
		case "Neighborhood":
			return named("Locality", "neighbourhood");
		case "Marine area/label": case "Water area large scale/label": case "Water area/label": case "Landform/label":
			return named("Nature", null);
		case "Airport/label":
			return named("Airport", null);
		default:
			return null;
	}
}

function building(name: string | null, kind: string | null, height: number | null): Thing {
	const w = word(kind);
	return { trait: "Building", name, kind: w && !w.startsWith("building") && w !== "yes" ? w : null, height: height !== null && height > 0 && height < 1_000 ? height : null };
}
