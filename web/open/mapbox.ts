/** Mapbox Standard in the colors of the site's theme (shared/standard.ts): the map of a live position, as that of the app. */
import { AttributionControl, type GeoJSONSource, type LayerSpecification, Map as MapboxMap, Marker, setAccessToken, type StyleSpecification, supported } from "mapbox-gl/esm";
import "../shared/mapbox.css";
import { theme } from "../shared/site.ts";
import { standardStyle } from "../shared/standard.ts";
import { holder, type MakeGround } from "./map.ts";
import { NOWHERE, ROOM, room, TRAIL, trail } from "./trail.ts";

/** Without its style for this long, there is nothing but the dot to be seen: another map is better. */
const PATIENCE_MS = 20_000;

/** A style is loaded whole, never as what differs from the last. */
const WHOLE = { diff: false } as Parameters<MapboxMap["setStyle"]>[1];

/** Mapbox's style, and over it the way travelled: under the names of the map, and bright in its night. */
function dressed(night: boolean): StyleSpecification {
	const way = trail(night).map((layer) => ({ ...layer, slot: "middle", paint: { ...layer.paint, "line-emissive-strength": 1 } }));
	return { ...standardStyle({ view: "Explore", dark: night, buildings: true, shades: theme[night ? "dark" : "light"] }), sources: { [TRAIL]: NOWHERE as never }, layers: [...way, room] as unknown as LayerSpecification[] };
}

/** [token]: the public one of Mapbox, which the server gives while there is a share at this link. */
export const mapbox = (token: string): MakeGround => (o) => {
	if (!supported()) throw new Error("no map can be drawn here");
	setAccessToken(token);
	let { night } = o;
	/** The style came at least once. */
	let drawn = false;
	let missing = false;
	const map = new MapboxMap({
		container: o.container,
		style: dressed(night),
		center: o.center,
		zoom: o.zoom,
		minZoom: 2,
		maxPitch: 0,
		attributionControl: false,
		logoPosition: "bottom-left",
		pitchWithRotate: false,
		touchPitch: false,
		fadeDuration: o.calm ? 0 : 200,
		language: o.language,
		locale: { "Map.Title": o.label, "AttributionControl.ToggleAttribution": "© Mapbox" },
		performanceMetricsCollection: false,
	});
	map.addControl(new AttributionControl({ compact: true }), "bottom-left");
	const patience = setTimeout(o.onFailed, PATIENCE_MS);
	map.on("style.load", () => {
		// It is said to be loaded without Mapbox's own part too, which is what brings places to put a layer in.
		if (map.getSlots().length > 0) {
			clearTimeout(patience);
			drawn = true;
			o.onDressed();
		} else if (!drawn) {
			clearTimeout(patience);
			o.onFailed();
		}
	});
	map.on("styleimagemissing", ({ id }) => {
		if (id === ROOM && !map.hasImage(ROOM)) map.addImage(ROOM, new ImageData(o.room + 3, o.room + 3));
	});
	map.on("error", () => {
		missing = true;
	});
	map.on("remove", () => clearTimeout(patience));
	return {
		map,
		put(element, at) {
			const marker = new Marker({ element: holder(element) }).setLngLat(at).addTo(map);
			return (to) => void marker.setLngLat(to);
		},
		trace(way) {
			map.getSource<GeoJSONSource>(TRAIL)?.setData(way);
		},
		setNight(next) {
			night = next;
			map.setStyle(dressed(night), WHOLE);
		},
		mend() {
			if (!missing) return;
			missing = false;
			map.setStyle(dressed(night), WHOLE);
		},
	};
};
