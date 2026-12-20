import { at, decimal, type LatLon } from "./latlon.ts";
import { clean } from "./text.ts";

export interface Waypoint {
	name: string;
	position: LatLon;
	/** Seconds since 1970. */
	created?: number | null;
}

type Node = Record<string, unknown>;
const object = (v: unknown): Node | null => (typeof v === "object" && v !== null && !Array.isArray(v) ? (v as Node) : null);
const items = (v: unknown): unknown[] => (Array.isArray(v) ? v : []);
const number = (v: unknown): number | null => (typeof v === "number" ? v : null);

/** Favorites as files: a JSON of their own (`favorites.json`), GPX and GeoJSON (core/Exchange.kt). Told apart by their content. */
export function readPoints(text: string): Waypoint[] {
	const t = text.replace(/^\uFEFF?\s*/, "");
	if (t.startsWith("<")) return gpx(t);
	const root = object(JSON.parse(t));
	if (!root) throw new Error("not a GPX, GeoJSON or favorites file");
	return "favorites" in root ? favorites(root) : geoJson(root, null);
}

/** `favorites.json`: a name, a position and when it was kept. */
function favorites(root: Node): Waypoint[] {
	return items(root.favorites).flatMap((item) => {
		const o = object(item);
		const p = object(o?.position);
		const position = at(number(p?.lat), number(p?.lon));
		return position ? [{ name: clean(o?.name) ?? decimal(position), position, created: number(o?.created) }] : [];
	});
}

export const writeJson = (points: Waypoint[]): string =>
	`${JSON.stringify({ version: 1, favorites: points.map((p) => ({ name: p.name, position: { lat: p.position.lat, lon: p.position.lon }, created: p.created ?? 0 })) }, null, 2)}\n`;

function geoJson(node: Node, name: string | null): Waypoint[] {
	const point = (v: unknown): Waypoint[] => {
		const position = at(number(items(v)[1]), number(items(v)[0]));
		return position ? [{ name: name ?? decimal(position), position }] : [];
	};
	const each = (v: unknown, title: string | null) => items(v).flatMap((n) => (object(n) ? geoJson(object(n)!, title) : []));
	switch (node.type) {
		case "FeatureCollection":
			return each(node.features, null);
		case "Feature": {
			const properties = object(node.properties);
			const title = clean(properties?.name) ?? clean(properties?.title) ?? clean(properties?.Name);
			return each([node.geometry], title);
		}
		case "Point":
			return point(node.coordinates);
		case "MultiPoint":
			return items(node.coordinates).flatMap(point);
		case "GeometryCollection":
			return each(node.geometries, name);
		default:
			return [];
	}
}

export const writeGeoJson = (points: Waypoint[]): string =>
	`${JSON.stringify({ type: "FeatureCollection", features: points.map((p) => ({ type: "Feature", properties: { name: p.name }, geometry: { type: "Point", coordinates: [p.position.lon, p.position.lat] } })) }, null, 2)}\n`;

function gpx(text: string): Waypoint[] {
	// No document type: nothing is expanded while reading.
	if (/<!DOCTYPE/i.test(text)) throw new Error("GPX files with a document type are refused");
	const root = new DOMParser().parseFromString(text, "text/xml").documentElement;
	if (root.localName !== "gpx") throw new Error("not a GPX file");
	return [...root.children].flatMap((e) => {
		if (e.localName !== "wpt") return [];
		const degrees = (name: string) => {
			const v = e.getAttribute(name)?.trim();
			return v ? Number(v) : null;
		};
		const position = at(degrees("lat"), degrees("lon"));
		const name = clean([...e.children].find((c) => c.localName === "name")?.textContent);
		return position ? [{ name: name ?? decimal(position), position }] : [];
	});
}

const escaped = (text: string) =>
	// biome-ignore lint: control characters are what is taken out
	text.replace(/[\u0000-\u001f\u007f-\u009f]/g, "").replaceAll("&", "&amp;").replaceAll("<", "&lt;").replaceAll(">", "&gt;").replaceAll('"', "&quot;").replaceAll("'", "&apos;");

export const writeGpx = (points: Waypoint[]): string =>
	'<?xml version="1.0" encoding="UTF-8"?>\n<gpx version="1.1" creator="BeyondMaps" xmlns="http://www.topografix.com/GPX/1/1">\n' +
	points.map((p) => `  <wpt lat="${p.position.lat}" lon="${p.position.lon}">\n    <name>${escaped(p.name)}</name>\n  </wpt>\n`).join("") +
	"</gpx>\n";
