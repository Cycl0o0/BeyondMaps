import { boundsAround, quick } from "../core/geodesy.ts";
import { metersPerPixel, TILE_PX, unworld, world } from "../core/grids.ts";
import { type Bounds, boundsOf, type LatLon } from "../core/latlon.ts";
import type { Reach } from "../data/ground.ts";
import type { Shades } from "../../shared/palette.ts";

/**
 * Paints how far one gets as one picture, the nearer bands over the farther ones (map/ReachPainter.kt). By public
 * transport it is what one walks around each stop with the time left: thousands of discs, which drawn one by one would
 * darken one another.
 */

/** Meters per second on foot. */
const WALK = 1.25;
const MAX_WALK_M = 900;
const SIZE = 1_600;

/** The streets have to be read through it. */
export const OPACITY = 0.66;

const channels = (color: string) => [1, 3, 5].map((i) => Number.parseInt(color.slice(i, i + 2), 16));

/** The other maps have a night of their own, darker and bluer. */
const OTHER_NIGHT = "#26293a";

/**
 * The colors of the bands as they come out on the map, for its legend: over the ground, and at night in the light of
 * Mapbox Standard, which dims them a little.
 */
export function shownBands(shades: Shades, standard: boolean): string[] {
	const dark = shades.map.night !== null;
	const ground = channels(dark && !standard ? OTHER_NIGHT : shades.map.land);
	const light = dark && standard ? 0.84 : 1;
	return shades.map.reach.map((c) => `rgb(${channels(c).map((v, i) => Math.trunc((v * OPACITY + ground[i]! * (1 - OPACITY)) * light)).join(" ")})`);
}

export function paintReach(r: Reach, bands: readonly string[]): { canvas: HTMLCanvasElement; box: Bounds } {
	// Trains go far: what is beyond a region is left to the list.
	const near = r.stops.filter((s) => quick(s.at, r.from) < 60_000);
	const margin = r.areas.length === 0 ? MAX_WALK_M * 1.1 : 50;
	const all = boundsOf([...near.map((s) => s.at), ...r.areas.flat(2), r.from])!;
	const corner = boundsAround({ lat: all.south, lon: all.west }, margin);
	const other = boundsAround({ lat: all.north, lon: all.east }, margin);
	const [west, north] = world({ lat: other.north, lon: corner.west });
	const [east, south] = world({ lat: corner.south, lon: other.east });
	// Square, as the world is in this projection: a circle stays one.
	const side = Math.max(east - west, south - north);
	const scale = SIZE / side;
	const canvas = document.createElement("canvas");
	canvas.width = SIZE;
	canvas.height = SIZE;
	const c = canvas.getContext("2d")!;
	const place = (p: LatLon): [number, number] => {
		const [x, y] = world(p);
		return [(x - west) * scale, (y - north) * scale];
	};
	for (let band = r.bands.length - 1; band >= 0; band--) {
		c.fillStyle = bands[band]!;
		c.beginPath();
		const rings = r.areas[band];
		if (rings) {
			for (const ring of rings) {
				ring.forEach((p, i) => (i === 0 ? c.moveTo(...place(p)) : c.lineTo(...place(p))));
				c.closePath();
			}
			// Holes are rings too: what is inside an odd number of them is reached.
			c.fill("evenodd");
			continue;
		}
		const disc = (p: LatLon, seconds: number) => {
			if (seconds <= 0) return;
			const pixels = (Math.min(seconds * WALK, MAX_WALK_M) / (metersPerPixel(p.lat, 0) * TILE_PX)) * scale;
			const [x, y] = place(p);
			const radius = Math.max(1.5, pixels);
			c.moveTo(x + radius, y);
			c.arc(x, y, radius, 0, 2 * Math.PI);
		};
		const limit = r.bands[band]! * 60;
		for (const s of near) disc(s.at, limit - s.minutes * 60);
		disc(r.from, limit);
		c.fill();
	}
	const top = unworld(west, north);
	const bottom = unworld(west + side, north + side);
	return { canvas, box: { south: bottom.lat, west: top.lon, north: top.lat, east: bottom.lon } };
}
