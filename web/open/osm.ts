/** The map of OpenStreetMap, for when Mapbox's cannot be had: whoever opens this page is looking for someone. */
import { type GeoJSONSource, Map as MapLibreMap, Marker, setWorkerUrl } from "maplibre-gl";
import workerUrl from "maplibre-gl/dist/maplibre-gl-worker.mjs?url";
import { holder, type MakeGround } from "./map.ts";
import { mapStyle, placeMark } from "./style.ts";
import { ROOM, TRAIL } from "./trail.ts";

setWorkerUrl(workerUrl);

/** The mark of a place: a disc with the app's icon, its edge the color of the night or of the day. */
function drawMark(mark: NonNullable<ReturnType<typeof placeMark>>, scale: number): ImageData {
	const size = Math.ceil(20 * scale);
	const canvas = document.createElement("canvas");
	canvas.width = canvas.height = size;
	const c = canvas.getContext("2d")!;
	const shape = (r: number) => {
		c.beginPath();
		if (mark.square) c.roundRect(size / 2 - r, size / 2 - r, 2 * r, 2 * r, r * 0.5);
		else c.arc(size / 2, size / 2, r, 0, 2 * Math.PI);
		c.fill();
	};
	c.fillStyle = mark.edge;
	shape((mark.square ? 8.8 : 9.8) * scale);
	c.fillStyle = mark.ground;
	shape((mark.square ? 7.6 : 8.6) * scale);
	const icon = (mark.square ? 11.5 : 11) * scale;
	c.translate((size - icon) / 2, (size - icon) / 2);
	c.scale(icon / 256, icon / 256);
	c.fillStyle = mark.ink;
	c.fill(new Path2D(mark.icon));
	return c.getImageData(0, 0, size, size);
}

export const osm: MakeGround = (o) => {
	let { night } = o;
	let missing = false;
	const map = new MapLibreMap({
		container: o.container,
		style: mapStyle(night, o.language),
		center: o.center,
		zoom: o.zoom,
		minZoom: 2,
		maxPitch: 0,
		attributionControl: false,
		pitchWithRotate: false,
		touchPitch: false,
		fadeDuration: o.calm ? 0 : 200,
		locale: { "Map.Title": o.label },
	});
	map.setMissingStyleImageResolver((id) => {
		const mark = placeMark(id, night);
		const scale = Math.max(2, Math.ceil(devicePixelRatio));
		if (map.hasImage(id)) return;
		if (id === ROOM) map.addImage(id, new ImageData(o.room + 3, o.room + 3));
		else if (mark) map.addImage(id, drawMark(mark, scale), { pixelRatio: scale });
	});
	map.on("style.load", o.onDressed);
	// What comes from elsewhere may be missing; the ground and the dot are still there, and it is asked for again later.
	map.on("error", () => {
		missing = true;
	});
	return {
		map,
		put(element, at) {
			const marker = new Marker({ element: holder(element), subpixelPositioning: true }).setLngLat(at).addTo(map);
			return (to) => void marker.setLngLat(to);
		},
		trace(way) {
			void map.getSource<GeoJSONSource>(TRAIL)?.setData(way);
		},
		setNight(next) {
			night = next;
			map.setStyle(mapStyle(night, o.language), { diff: false });
		},
		mend() {
			if (!missing) return;
			missing = false;
			map.refreshTiles("map");
		},
	};
};
