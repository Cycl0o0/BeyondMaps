import type { EasingOptions, GeoJSONSource, Map as Mapbox, MapMouseEvent, Point, StyleSpecification, TargetFeature } from "mapbox-gl/esm";
import { createSignal } from "solid-js";
import { destination, quick } from "../core/geodesy.ts";
import { world, unworld } from "../core/grids.ts";
import { type Bounds, boundsOf, type LatLon } from "../core/latlon.ts";
import { type Found, type Kind, kindOf } from "../core/place.ts";
import { type Incident, isWalk, type Route } from "../core/route.ts";
import { movingKind, type Vehicle } from "../core/moving.ts";
import { mapWord, short, word } from "../core/surroundings.ts";
import { clean } from "../core/text.ts";
import type { Reach } from "../data/ground.ts";
import { type Door, type Failure, ServiceError } from "../data/http.ts";
import type { BaseMap } from "../state/settings.ts";
import { capital, language, say } from "../words.ts";
import { baseStyle, firstLabel } from "./bases.ts";
import { countOf, isStation, type Rental, type Ride } from "../core/rentals.ts";
import { ofRide } from "./rides.ts";
import { ENDS, INCIDENTS, INDOOR, overlays, PHONE, PINS, PLACES, REACH, RENTALS, ROUTE, type Scene, SELF, VEHICLES } from "./layers.ts";
import { centerOf, type IndoorPlan } from "../core/indoor.ts";
import { rank } from "../data/mapPlaces.ts";
import * as markers from "./markers.ts";
import { OPACITY, paintReach } from "./reach.ts";
import type { Shades } from "../../shared/palette.ts";
import { site } from "../../shared/site.ts";
import { standardSettings, standardStyle } from "../../shared/standard.ts";

/** A mark on the map that can be touched. */
export interface Pin {
	id: string;
	position: LatLon;
	kind: Kind;
	look: markers.Look;
	label: string | null;
	chosen?: boolean;
	/** A shared vehicle's icon instead of the kind's. */
	ride?: Ride;
}

/** Something the map itself names, touched. */
export interface MapFeature {
	name: string;
	position: LatLon;
	kind: Kind;
	/** It has no name of its own: it is called what it is. */
	nameless: boolean;
	/** A station of shared bikes, as the map draws it. */
	station?: boolean;
}

/** The person's phone, as it shows itself here. */
export interface PhoneMark {
	position: LatLon;
	label: string;
	live: boolean;
}

/** Points measured on the map, and the line through them. */
export type Trace = LatLon[];

export type Following = "None" | "Position" | "Heading";

/** Room taken by what is drawn over the map, in pixels. */
export interface Insets {
	left: number;
	top: number;
	right: number;
	bottom: number;
}

export interface Start {
	center: LatLon;
	zoom: number;
}

type Feature = GeoJSON.Feature;
const point = (p: LatLon): GeoJSON.Point => ({ type: "Point", coordinates: [p.lon, p.lat] });
const feature = (geometry: GeoJSON.Geometry, properties: GeoJSON.GeoJsonProperties): Feature => ({ type: "Feature", geometry, properties });
const coordinates = (line: LatLon[]): [number, number][] => line.map((p) => [p.lon, p.lat]);

/** A style is loaded whole, never as what differs from the last: the app's layers are put over it again. */
const WHOLE = { diff: false } as Parameters<Mapbox["setStyle"]>[1];

/**
 * The map: one renderer for the maps of the four services, and over it the app's own layers, which survive a change of
 * map (map/MapController.kt).
 */
/** A point as GeoJSON writes it: longitude, latitude. */
const pairOf = (p: LatLon): [number, number] => [p.lon, p.lat];

export class MapController {
	private map: Mapbox | null = null;
	private doors: readonly Door[] = [];
	private scene: Scene | null = null;
	private drawn: Scene | null = null;
	private loading = 0;
	private picture: HTMLImageElement | null = null;

	// What is shown, kept to be drawn again after a change of style.
	private pins: Pin[] = [];
	private routes: Route[] = [];
	private chosen = 0;
	private ends: [LatLon, boolean][] = [];
	private trace: Trace | null = null;
	private reach: Reach | null = null;
	private incidents: Incident[] = [];
	private rentals: Rental[] = [];
	private vehicles: Vehicle[] = [];
	private indoor: IndoorPlan | null = null;
	private floor: string | null = null;
	private watchedIndoor: unknown = null;
	/** The floors of Mapbox's own plan inside the building looked at, and the one shown: none outside one. */
	onFloors: (floors: [string, string][], chosen: string | null) => void = () => {};
	private phone: PhoneMark | null = null;
	private insets: Insets = { left: 0, top: 0, right: 0, bottom: 0 };

	onFeature: (f: MapFeature) => void = () => {};
	onPin: (id: string) => void = () => {};
	onRoute: (index: number) => void = () => {};
	onIncident: (i: Incident) => void = () => {};
	/** A station or a shared vehicle, by its id. */
	onRental: (id: string) => void = () => {};
	/** A vehicle of public transport touched: the id of its run. */
	onVehicle: (trip: string) => void = () => {};
	/** One of the places of HERE, TomTom and Esri, by its index in [setPlaces]'s list. */
	onPlace: (index: number) => void = () => {};
	onTap: (at: LatLon) => void = () => {};
	/** The person's own position was touched, or their phone. */
	onSelf: () => void = () => {};
	onPhone: () => void = () => {};
	onLongPress: (at: LatLon) => void = () => {};
	/** The person moved the map by hand. */
	onMoved: () => void = () => {};
	/** The map came to rest: what it shows, and its zoom. */
	onSettled: (area: Bounds, zoom: number) => void = () => {};
	onSceneFailed: (base: BaseMap, failure: Failure) => void = () => {};

	private readonly state = { following: createSignal<Following>("None"), bearing: createSignal(0), pitch: createSignal(0), zoom: createSignal(14) };
	get following(): Following {
		return this.state.following[0]();
	}
	get bearing(): number {
		return this.state.bearing[0]();
	}
	get pitch(): number {
		return this.state.pitch[0]();
	}
	/** As it was when the map last came to rest, for what is written on a card. */
	get restingZoom(): number {
		return this.state.zoom[0]();
	}

	get center(): LatLon | null {
		const c = this.map?.getCenter().wrap();
		return c ? { lat: c.lat, lon: c.lng } : null;
	}
	get zoom(): number {
		return this.map?.getZoom() ?? 14;
	}

	// ----- Life -----

	/** Makes the map in [container]. The renderer is heavy: it is fetched only here. */
	async attach(container: HTMLElement, token: string, doors: readonly Door[], start: Start): Promise<void> {
		const gl = await import("mapbox-gl/esm");
		this.doors = doors;
		gl.setAccessToken(token);
		const first = this.scene;
		const own = first?.base === "Mapbox";
		const map = new gl.Map({
			container,
			center: [start.center.lon, start.center.lat],
			zoom: start.zoom,
			...(own ? { style: standardStyle(first) } : { style: { version: 8, sources: {}, layers: [] } as StyleSpecification }),
			attributionControl: false,
			logoPosition: "bottom-left",
			performanceMetricsCollection: false,
			locale: { "Map.Title": say("map"), "AttributionControl.ToggleAttribution": "© Mapbox" },
		});
		this.map = map;
		// Where it was left, in what the card leaves free.
		map.jumpTo({ padding: this.padding() });
		map.addControl(new gl.AttributionControl({ compact: true }), "bottom-left");
		this.credits();
		if (site.owner.picture) {
			const picture = new Image();
			picture.src = site.owner.picture;
			picture.decode().then(() => {
				this.picture = picture;
				// The figure that stood for it is drawn over.
				for (const live of [true, false]) this.forget(`phone-${live}`);
				this.drawPhone();
			}, () => {});
		}

		map.on("style.load", () => this.dress());
		map.on("rotate", () => this.turned());
		map.on("pitch", () => this.turned());
		map.on("idle", () => this.settled());
		map.on("movestart", (e) => {
			// The person takes over.
			if (!(e as { originalEvent?: Event }).originalEvent) return;
			this.aim = null;
			if (this.following !== "None") this.stopFollowing();
		});
		map.on("dragstart", () => this.onMoved());
		map.on("click", (e) => this.touched(e));
		this.hover(map);
		this.press(map);
		this.drawing = own ? first : null;
		if (first && !own) this.show(first);
		else if (this.scene && this.scene !== first) this.show(this.scene);
		// A link opens the app before there is a map: it starts where the link leads.
		const wanted = this.wanted;
		this.wanted = null;
		this.arriving = true;
		this.aim?.();
		this.arriving = false;
		if (wanted) this.follow(...wanted);
	}

	/** The scene whose style is being loaded. */
	private drawing: Scene | null = null;

	private turned(): void {
		const map = this.map!;
		if (Math.abs(map.getBearing() - this.bearing) > 0.3) this.state.bearing[1](map.getBearing());
		if (Math.abs(map.getPitch() - this.pitch) > 0.3) this.state.pitch[1](map.getPitch());
	}

	private settled(): void {
		const b = this.map?.getBounds();
		if (!b) return;
		this.turned();
		this.state.zoom[1](this.zoom);
		this.onSettled({ south: b.getSouth(), west: b.getWest(), north: b.getNorth(), east: b.getEast() }, this.zoom);
	}

	// ----- Touching -----

	/** What is under the pointer, the app's own marks first; null when there is only the ground. */
	private under(at: Point, finger: boolean): (() => void) | null {
		const map = this.map!;
		const around = (r: number): [[number, number], [number, number]] => [[at.x - r, at.y - r], [at.x + r, at.y + r]];
		const own = (layer: string, r: number) => (map.getLayer(layer) ? map.queryRenderedFeatures(around(r), { layers: [layer] })[0]?.properties : undefined);
		const room = finger ? 8 : 2;
		if (own(PHONE, room)) return () => this.onPhone();
		const pin = own(PINS, room);
		if (pin?.id) return () => this.onPin(String(pin.id));
		const incident = this.incidents[own(INCIDENTS, room)?.i ?? -1];
		if (incident) return () => this.onIncident(incident);
		const vehicle = own(VEHICLES, room);
		if (vehicle?.trip) return () => this.onVehicle(String(vehicle.trip));
		const rental = own(RENTALS, room);
		if (rental?.id) return () => this.onRental(String(rental.id));
		const place = own(PLACES, room);
		if (typeof place?.i === "number") return () => this.onPlace(place.i as number);
		const other = own(`${ROUTE}-other`, finger ? 14 : 8);
		if (other) return () => this.onRoute(Number(other.route));
		if (this.self) {
			const dot = map.project([this.self.lon, this.self.lat]);
			if (Math.hypot(dot.x - at.x, dot.y - at.y) < (finger ? 24 : 14)) return () => this.onSelf();
		}
		const named = this.drawn?.base === "Mapbox" ? this.standard(around(finger ? 6 : 0)) : this.foreign(around(finger ? 14 : 4));
		return named && (() => this.onFeature(named));
	}

	/** The places and towns Mapbox Standard names. */
	private standard(box: [[number, number], [number, number]]): MapFeature | null {
		const map = this.map!;
		const find = (featuresetId: string): TargetFeature | undefined => {
			try {
				return map.queryRenderedFeatures(box, { target: { featuresetId, importId: "basemap" } })[0] as TargetFeature | undefined;
			} catch {
				// The style is being changed.
				return undefined;
			}
		};
		const read = (f: TargetFeature, key: string) => clean(f.properties?.[key]);
		const poi = find("poi");
		if (poi?.geometry.type === "Point") {
			const name = read(poi, "name");
			const sort = read(poi, "maki") ?? read(poi, "class");
			const [lon, lat] = poi.geometry.coordinates;
			// A fountain, a bench: called what it is.
			const called = name ?? (sort ? capital(mapWord(word(sort) ?? "", language())) : null);
			// Mapbox draws a station of shared bikes as a stop of transit: `transit_mode` bicycle, `transit_network` bicycle-share.
			const station = read(poi, "transit_mode") === "bicycle" || isStation([read(poi, "transit_network"), read(poi, "maki"), read(poi, "class")].filter(Boolean).join(" "));
			if (called) return { name: called, position: { lat: lat!, lon: lon! }, kind: kindOf([read(poi, "class"), read(poi, "maki"), read(poi, "transit_mode"), read(poi, "transit_stop_type")]), nameless: name === null, station };
		}
		const label = find("place-labels");
		const name = label && read(label, "name");
		if (name && label.geometry.type === "Point") return { name, position: { lat: label.geometry.coordinates[1]!, lon: label.geometry.coordinates[0]! }, kind: "Area", nameless: false };
		return null;
	}

	/** The maps of the other services have no ready-made names to touch: the one under the finger is looked for. */
	private foreign(box: [[number, number], [number, number]]): MapFeature | null {
		for (const f of this.map!.queryRenderedFeatures(box)) {
			if (f.geometry.type !== "Point" || f.source?.startsWith("beyond-")) continue;
			const p = f.properties ?? {};
			const name = [`name:${language()}`, "name", "_name", "_name_global"].map((k) => clean(p[k])).find((n) => n);
			if (!name) continue;
			const layer = (f.sourceLayer ?? "").toLowerCase();
			const area = ["place", "city", "admin", "boundar"].some((w) => layer.includes(w));
			const about = ["category", "kind", "kind_detail", "class", "poi_type", "icon"].map((k) => clean(p[k]));
			return { name, position: { lat: f.geometry.coordinates[1]!, lon: f.geometry.coordinates[0]! }, kind: area ? "Area" : kindOf(about), nameless: false, station: !area && isStation(about.filter(Boolean).join(" ")) };
		}
		return null;
	}

	private held = 0;

	private touched(e: MapMouseEvent): void {
		// The end of a long press is not a touch.
		if (performance.now() - this.held < 700) return;
		const finger = (e.originalEvent as PointerEvent).pointerType === "touch" || matchMedia("(pointer: coarse)").matches;
		const act = this.under(e.point, finger);
		if (act) act();
		else this.onTap({ lat: e.lngLat.lat, lon: e.lngLat.lng });
	}

	private hover(map: Mapbox): void {
		if (!matchMedia("(hover: hover)").matches) return;
		let waiting = false;
		map.on("mousemove", (e) => {
			if (waiting || map.isMoving()) return;
			waiting = true;
			requestAnimationFrame(() => {
				waiting = false;
				map.getCanvas().style.cursor = this.under(e.point, false) ? "pointer" : "";
			});
		});
	}

	/** A long press with a finger, or the other button of a mouse. */
	private press(map: Mapbox): void {
		const hold = (at: { lat: number; lng: number }) => {
			this.held = performance.now();
			this.onLongPress({ lat: at.lat, lon: at.lng });
		};
		map.on("contextmenu", (e) => {
			e.preventDefault();
			if ((e.originalEvent as PointerEvent).pointerType !== "touch") hold(e.lngLat);
		});
		let timer: ReturnType<typeof setTimeout> | undefined;
		let from: Point | null = null;
		const stop = () => clearTimeout(timer);
		map.on("touchstart", (e) => {
			stop();
			if (e.points.length !== 1) return;
			from = e.point;
			timer = setTimeout(() => hold(e.lngLat), 500);
		});
		map.on("touchmove", (e) => {
			if (from && from.dist(e.point) > 10) stop();
		});
		map.on("touchend", stop);
		map.on("touchcancel", stop);
	}

	// ----- Styles -----

	show(next: Scene): void {
		this.scene = next;
		const map = this.map;
		if (!map) return;
		const before = this.drawing ?? this.drawn;
		if (before && same(before, next)) return;
		const turn = ++this.loading;
		if (next.base === "Mapbox") {
			const satellite = next.view === "Satellite";
			if (!this.drawing && before?.base === "Mapbox" && (before.view === "Satellite") === satellite && before.shades === next.shades) {
				// The same style with other settings: no need to load it again.
				for (const [name, value] of Object.entries(standardSettings(next))) map.setConfigProperty("basemap", name, value);
				this.undress(map);
				this.drawing = next;
				this.dress();
				return;
			}
			this.drawing = next;
			map.setStyle(standardStyle(next), WHOLE);
			return;
		}
		baseStyle(next.base, next.view, next.dark, language()).then(
			(style) => {
				if (turn !== this.loading) return;
				this.drawing = next;
				map.setStyle(style, WHOLE);
			},
			(error: unknown) => {
				if (turn === this.loading) this.onSceneFailed(next.base, error instanceof ServiceError ? error.failure : "BadAnswer");
			},
		);
	}

	/** Another language: the names of the other services' maps are in it. */
	retell(): void {
		const s = this.scene;
		if (s && s.base !== "Mapbox" && this.map) {
			this.drawn = null;
			this.drawing = null;
			this.show(s);
		}
	}

	private undress(map: Mapbox): void {
		const { layers, sources } = map.getStyle();
		for (const l of layers) if (l.id.startsWith("beyond-")) map.removeLayer(l.id);
		for (const id of Object.keys(sources)) if (id.startsWith("beyond-")) map.removeSource(id);
	}

	/** Puts the app's layers over a style that has just been loaded. */
	private dress(): void {
		const map = this.map!;
		const s = this.drawing;
		if (!s) return;
		this.drawing = null;
		this.drawn = s;
		this.credits();
		const standard = s.base === "Mapbox";
		// The pictures are in the colors of a theme, by day or by night: those of another are drawn again.
		if (this.painted !== s.shades) this.made.clear();
		this.painted = s.shades;
		for (const [name, make] of Object.entries(markers.common(s.shades))) this.need(name, make);
		const { sources, layers } = overlays(s, this.doors);
		for (const [id, source] of sources) if (!map.getSource(id)) map.addSource(id, source);
		const label = standard ? undefined : firstLabel(map.getStyle().layers);
		for (const [slot, l] of layers) {
			if (standard) map.addLayer(slot === "over" ? l : { ...l, slot });
			else map.addLayer(l, slot === "middle" ? label : undefined);
		}
		this.drawReach();
		this.drawPins();
		this.drawRoutes();
		this.drawEnds();
		this.drawIncidents();
		this.drawRentals();
		this.drawVehicles();
		this.drawIndoor();
		this.watchIndoor();
		this.drawPlaces();
		this.drawSelf();
		this.drawPhone();
	}

	private readonly made = new Map<string, markers.Picture>();
	/** The colors the pictures were made in. */
	private painted: Shades | null = null;

	private need(name: string, make: () => markers.Picture): string {
		const map = this.map!;
		if (!map.hasImage(name)) {
			let picture = this.made.get(name);
			if (!picture) this.made.set(name, (picture = make()));
			map.addImage(name, picture, { pixelRatio: markers.DENSITY });
		}
		return name;
	}

	/** A picture that is no longer right: it is made again when next needed. */
	private forget(name: string): void {
		this.made.delete(name);
		if (this.map?.hasImage(name)) this.map.removeImage(name);
	}

	// ----- What is drawn -----

	private data(id: string, features: Feature[]): void {
		if (!this.drawn) return;
		(this.map?.getSource(id) as GeoJSONSource | undefined)?.setData({ type: "FeatureCollection", features });
	}

	setPins(next: Pin[]): void {
		this.pins = next;
		this.drawPins();
	}

	private drawPins(): void {
		if (!this.drawn) return;
		const shades = this.drawn.shades;
		this.data(
			PINS,
			this.pins.map((p, i) => {
				const chosen = p.chosen === true;
				const icon = p.ride
					? this.need(`pin-ride-${p.ride}-${p.look}-${chosen}`, () => markers.pin(p.kind, p.look, shades, chosen, ofRide[p.ride!]))
					: this.need(markers.pinName(p.kind, p.look, chosen), () => markers.pin(p.kind, p.look, shades, chosen));
				// Later in the order is above: the chosen one first of all, then the first results.
				return feature(point(p.position), { id: p.id, icon, label: p.label ?? "", order: chosen ? 10_000 : this.pins.length - i });
			}),
		);
	}

	/** Shows routes, the one at [index] in full. */
	setRoutes(next: Route[], index: number): void {
		this.routes = next;
		this.chosen = index;
		this.drawRoutes();
	}

	private drawRoutes(): void {
		const features: Feature[] = [];
		const add = (line: LatLon[], part: string, more: Record<string, unknown> = {}) => {
			if (line.length >= 2) features.push(feature({ type: "LineString", coordinates: coordinates(line) }, { part, ...more }));
		};
		if (!this.drawn) return;
		const shades = this.drawn.shades;
		// As on the card: what has no color of its own takes the other one of the theme.
		const other = shades.other;
		this.routes.forEach((r, i) => {
			if (i !== this.chosen && r.mode !== "Transit") add(r.geometry, "other", { route: i });
		});
		const route = this.routes[this.chosen];
		if (route && route.legs.length > 0) {
			for (const leg of route.legs) isWalk(leg) ? add(leg.geometry, "walk") : add(leg.geometry, "ride", { color: leg.color ?? other });
		} else if (route?.mode === "Walk") add(route.geometry, "walk");
		else if (route) {
			add(route.geometry, "whole");
			add(route.geometry, "way");
			// Slow stretches are drawn over the line.
			for (const s of route.congestion) if (s.value !== "Unknown" && s.value !== "Low") add(route.geometry.slice(s.from, s.to + 1), "way", { flow: s.value });
		}
		if (this.trace) add(this.trace, "ride", { color: shades.action });
		this.data(ROUTE, features);
	}

	/** The ends of a route and the stops on it; true for the ends. */
	setEnds(next: [LatLon, boolean][]): void {
		this.ends = next;
		this.drawEnds();
	}

	/** Shows the points being measured, or takes them away. */
	setTrace(next: Trace | null): void {
		if (next === this.trace) return;
		this.trace = next;
		this.drawRoutes();
		this.drawEnds();
	}

	private drawEnds(): void {
		this.data(ENDS, this.trace ? this.trace.map((p) => feature(point(p), { icon: "spot" })) : this.ends.map(([p, end]) => feature(point(p), { icon: end ? "end" : "stop" })));
	}

	setIncidents(next: Incident[]): void {
		this.incidents = next;
		this.drawIncidents();
	}

	private drawIncidents(): void {
		if (!this.drawn) return;
		const shades = this.drawn.shades;
		this.data(INCIDENTS, this.incidents.map((i, index) => feature(point(i.at), { i: index, icon: this.need(`incident-${i.kind}`, () => markers.incident(i.kind, shades)) })));
	}

	private places: Found[] = [];

	/** Shows the places of HERE, TomTom and Esri that fill in Mapbox's: a quiet disc each, its name when there is room. */
	setPlaces(next: Found[]): void {
		if (next === this.places) return;
		this.places = next;
		this.drawPlaces();
	}

	private drawPlaces(): void {
		if (!this.drawn) return;
		const shades = this.drawn.shades;
		this.data(
			PLACES,
			this.places.map((f, i) => {
				const icon = this.need(`place-${f.best.kind}`, () => markers.place(f.best.kind, shades));
				return feature(point(f.best.position), { i, icon, name: short(f.best.name), order: -rank(f) });
			}),
		);
	}

	/** The places Mapbox draws itself at the moment, by name: those of the others that are the same are left out. */
	drawnPlaces(): [string, LatLon][] {
		const map = this.map;
		if (!map || this.drawn?.base !== "Mapbox") return [];
		try {
			const box = map.getContainer();
			return map.queryRenderedFeatures([[0, 0], [box.clientWidth, box.clientHeight]], { target: { featuresetId: "poi", importId: "basemap" } }).flatMap((f): [string, LatLon][] => {
				const name = clean(f.properties?.name);
				return name && f.geometry.type === "Point" ? [[name, { lat: f.geometry.coordinates[1]!, lon: f.geometry.coordinates[0]! }]] : [];
			});
		} catch {
			// The style is being changed.
			return [];
		}
	}

	/** Shows one floor of the plan inside a building; none when [plan] is null. */
	setIndoor(plan: IndoorPlan | null, level: string | null): void {
		if (plan === this.indoor && level === this.floor) return;
		this.indoor = plan;
		this.floor = level;
		this.drawIndoor();
	}

	private drawIndoor(): void {
		if (!this.drawn) return;
		const shades = this.drawn.shades;
		const shown = (this.indoor?.shapes ?? []).filter((s) => this.floor !== null && s.levels.includes(this.floor));
		this.data(
			INDOOR,
			shown.map((s) => {
				const geometry: GeoJSON.Geometry =
					s.kind === "Door" || s.kind === "Place"
						? { type: "Point", coordinates: pairOf(centerOf(s)) }
						: s.kind === "Wall"
							? { type: "LineString", coordinates: s.rings[0]!.map(pairOf) }
							: { type: "Polygon", coordinates: s.rings.map((r) => r.map(pairOf)) };
				const icon = s.what ? this.need(`indoor-${s.what}`, () => markers.indoor(s.what!, shades)) : undefined;
				return { type: "Feature" as const, geometry, properties: { part: s.kind, ...(s.name ? { name: s.name } : {}), ...(icon ? { icon } : {}) } };
			}),
		);
	}

	/** Mapbox's own floors, shown and chosen as those of OpenStreetMap: [onFloors] hears them. */
	private watchIndoor(): void {
		const manager = this.map?.style?.indoorManager;
		if (!manager || manager === this.watchedIndoor) return;
		this.watchedIndoor = manager;
		manager.on("selector-update", (model) => this.onFloors(model.floors.map((f): [string, string] => [f.id, f.name]), model.selectedFloorId));
	}

	/** Shows the floor [id] of Mapbox's own plan. */
	chooseFloor(id: string): void {
		this.map?.style?.indoorManager?.selectFloor(id);
	}

	/** Shows the vehicles of public transport where they are now. */
	setVehicles(next: Vehicle[]): void {
		if (next.length === 0 && this.vehicles.length === 0) return;
		this.vehicles = next;
		this.drawVehicles();
	}

	private drawVehicles(): void {
		if (!this.drawn) return;
		const shades = this.drawn.shades;
		this.data(
			VEHICLES,
			this.vehicles.map((v) => {
				const m = v.segment;
				const name = m.line ?? "•";
				const [ground, ink] = markers.badgeColors(m.color, m.textColor, shades);
				const icon = this.need(`vehicle-${name}-${ground}-${ink}`, () => markers.badge(name, ground, ink));
				return feature(point(v.at), { trip: m.tripId, icon, bearing: v.bearing, live: m.realtime, moving: !v.stopped, order: movingKind(m) === "Tram" ? 0 : 1 });
			}),
		);
	}

	/** Shows stations and shared vehicles. */
	setRentals(next: Rental[]): void {
		this.rentals = next;
		this.drawRentals();
	}

	private drawRentals(): void {
		if (!this.drawn) return;
		const shades = this.drawn.shades;
		this.data(
			RENTALS,
			this.rentals.map((r) => {
				const empty = countOf(r) === 0 || !r.open;
				const icon = this.need(`rent-${r.ride}-${empty}`, () => markers.rental(ofRide[r.ride], empty, shades));
				return feature(point(r.at), { id: r.id, icon, label: r.docked || countOf(r) > 1 ? String(countOf(r)) : "", order: r.docked ? 1 : 2 });
			}),
		);
	}

	/** Shows how far one gets, or takes it away. */
	setReach(next: Reach | null): void {
		if (next === this.reach) return;
		this.reach = next;
		this.drawReach();
	}

	private drawReach(): void {
		const map = this.map;
		if (!map || !this.drawn) return;
		const r = this.reach;
		const image = `${REACH}-image`;
		this.data(REACH, (r?.areas ?? []).flatMap((rings, band) => rings.map((ring) => feature({ type: "Polygon", coordinates: [coordinates(ring)] }, { band }))).reverse());
		if (map.getLayer(image)) map.removeLayer(image);
		if (map.getSource(image)) map.removeSource(image);
		if (!r || (r.stops.length === 0 && r.areas.every((a) => a.length === 0))) return;
		const { canvas, box } = paintReach(r, this.drawn.shades.map.reach);
		map.addSource(image, { type: "canvas", canvas, animate: false, coordinates: [[box.west, box.north], [box.east, box.north], [box.east, box.south], [box.west, box.south]] });
		map.addLayer({ id: image, type: "raster", source: image, ...(this.drawn.base === "Mapbox" ? { slot: "middle" } : {}), paint: { "raster-opacity": OPACITY, "raster-fade-duration": 0, "raster-emissive-strength": 1 } }, `${REACH}-edge`);
	}

	// ----- The person, and their phone -----

	private self: LatLon | null = null;
	private sure: number | null = null;
	private facing: number | null = null;
	private moving = 0;

	/** Moves the dot from where it was to where it is now. */
	position(at: LatLon, course: number | null, accuracyM: number | null): void {
		const from = this.self;
		const before = this.sure;
		const turn = ++this.moving;
		if (course !== null) this.facing = course;
		const far = !from || quick(from, at) > 2_000 || matchMedia("(prefers-reduced-motion: reduce)").matches;
		const began = performance.now();
		const step = () => {
			if (turn !== this.moving) return;
			const t = far ? 1 : Math.min(1, (performance.now() - began) / 900);
			this.self = far || t === 1 ? at : { lat: from.lat + (at.lat - from.lat) * t, lon: from.lon + (at.lon - from.lon) * t };
			this.sure = before === null || accuracyM === null ? accuracyM : before + (accuracyM - before) * t;
			this.drawSelf();
			if (t < 1) requestAnimationFrame(step);
		};
		step();
		if (this.following !== "None") this.keepUp(at);
	}

	heading(degrees: number): void {
		this.facing = degrees;
		this.drawSelf();
		if (this.following === "Heading" && this.map && !this.map.isEasing()) this.map.easeTo({ bearing: degrees, duration: 180 });
	}

	private drawSelf(): void {
		const at = this.self;
		if (!at) return;
		const features = [feature(point(at), { part: "dot", ...(this.facing === null ? {} : { heading: this.facing }) })];
		if (this.sure !== null && this.sure > 3) {
			const ring = Array.from({ length: 65 }, (_, i) => destination(at, (i * 360) / 64, this.sure!));
			features.push(feature({ type: "Polygon", coordinates: [coordinates(ring)] }, { part: "area" }));
		}
		this.data(SELF, features);
	}

	setPhone(next: PhoneMark | null): void {
		this.phone = next;
		this.drawPhone();
	}

	private drawPhone(): void {
		const p = this.phone;
		if (!p || !this.drawn) return this.data(PHONE, []);
		const [picture, shades] = [this.picture, this.drawn.shades];
		this.data(PHONE, [feature(point(p.position), { label: p.label, icon: this.need(`phone-${p.live}`, () => markers.portrait(picture, p.live, shades)) })]);
	}

	// ----- Camera -----

	/** The last place or line the app brought into view: shown again when the map is there, and when the room left for it changes. */
	private aim: (() => void) | null = null;
	/** The map has just been made: it is put in place at once, not moved there from where it was left. */
	private arriving = false;
	/** What to follow once the map is there: a position may come before it. */
	private wanted: [Following, number?] | null = null;

	/** Room taken over the map: the camera centers in what is left. */
	setInsets(next: Insets): void {
		const i = this.insets;
		if (next.left === i.left && next.top === i.top && next.right === i.right && next.bottom === i.bottom) return;
		this.insets = next;
		this.credits();
		this.aim?.();
		if (this.following !== "None" && this.self) this.keepUp(this.self);
	}

	/** Where the logo of Mapbox and its notice go: beside what covers the map, never under it. */
	private credits(): void {
		const box = this.map?.getContainer();
		if (!box) return;
		const height = box.clientHeight || 4_000;
		box.style.setProperty("--credit-left", `${this.insets.left + 14}px`);
		box.style.setProperty("--credit-bottom", `${Math.min(this.insets.bottom, height * 0.6) + 6}px`);
		box.toggleAttribute("data-foreign", (this.drawing ?? this.drawn ?? this.scene)?.base !== "Mapbox");
	}

	private padding(): Insets {
		const height = this.map?.getContainer().clientHeight || innerHeight;
		// A card at its full height leaves nothing: the camera then centers as if it were at half.
		return { ...this.insets, bottom: Math.min(this.insets.bottom, height * 0.55) };
	}

	private move(camera: EasingOptions, ms: number, fly = false): void {
		const map = this.map!;
		if (this.arriving) map.jumpTo(camera);
		else if (fly) map.flyTo({ ...camera, duration: ms });
		else map.easeTo({ ...camera, duration: ms });
	}

	goTo(at: LatLon, zoom: number | null = null): void {
		const map = this.map;
		if (!map) {
			this.aim = () => this.goTo(at, zoom);
			this.wanted = null;
			return;
		}
		this.stopFollowing();
		const target = zoom ?? Math.max(map.getZoom(), 15);
		this.aim = () => this.goTo(at, target);
		const far = !this.center || quick(this.center, at) > 30_000;
		this.move({ center: [at.lon, at.lat], zoom: target, padding: this.padding() }, far ? 1_400 : 500, far);
	}

	fit(points: LatLon[], { maxZoom = 16.5, extra = 44 }: { maxZoom?: number; extra?: number } = {}): void {
		const b = boundsOf(points);
		if (!b) return;
		const map = this.map;
		const corners = [{ lat: b.south, lon: b.west }, { lat: b.north, lon: b.east }];
		if (!map) {
			this.aim = () => this.fit(corners, { maxZoom, extra });
			this.wanted = null;
			return;
		}
		if (b.north - b.south < 1e-5 && b.east - b.west < 1e-5) return this.goTo(points[0]!);
		this.stopFollowing();
		this.aim = () => this.fit(corners, { maxZoom, extra });
		const box = map.getContainer();
		const room = this.padding();
		const [left, top] = world({ lat: b.north, lon: b.west });
		const [right, bottom] = world({ lat: b.south, lon: b.east });
		const width = Math.max(60, box.clientWidth - room.left - room.right - 2 * extra);
		const height = Math.max(60, box.clientHeight - room.top - room.bottom - 2 * extra);
		// At zoom 0 the world is 512 pixels wide.
		const zoom = Math.min(maxZoom, Math.log2(Math.min(width / (right - left), height / (bottom - top)) / 512));
		const center = unworld((left + right) / 2, (top + bottom) / 2);
		this.move({ center: [center.lon, center.lat], zoom, bearing: 0, pitch: 0, padding: room }, 700);
	}

	private stopFollowing(): void {
		this.wanted = null;
		if (this.following !== "None") this.state.following[1]("None");
	}

	/** Whether the device tells where it points: without it there is nothing to turn the map with. */
	get faces(): boolean {
		return this.facing !== null;
	}

	follow(mode: Following, zoom?: number): void {
		if (!this.map || !this.self) {
			this.wanted = mode === "None" ? null : zoom === undefined ? [mode] : [mode, zoom];
			if (this.wanted) this.aim = null;
			// Shown as followed: the map goes there as soon as the position is known.
			this.state.following[1](mode);
			return;
		}
		if (mode === "None") return this.stopFollowing();
		this.aim = null;
		this.state.following[1](mode);
		this.move(
			{
				center: [this.self.lon, this.self.lat],
				zoom: zoom ?? Math.min(17.5, Math.max(this.zoom, 15.5)),
				pitch: mode === "Heading" ? 40 : 0,
				bearing: mode === "Heading" ? (this.facing ?? 0) : 0,
				padding: this.padding(),
			},
			900,
			quick(this.center ?? this.self, this.self) > 30_000,
		);
	}

	private keepUp(at: LatLon): void {
		if (!this.map) return;
		if (this.wanted) {
			const wanted = this.wanted;
			this.wanted = null;
			this.self = at;
			return this.follow(...wanted);
		}
		this.map.easeTo({ center: [at.lon, at.lat], padding: this.padding(), duration: 900, easing: (t) => t });
	}

	north(): void {
		this.stopFollowing();
		this.map?.easeTo({ bearing: 0, pitch: 0, duration: 400 });
	}
}

const same = (a: Scene, b: Scene) => a.base === b.base && a.view === b.view && a.dark === b.dark && a.buildings === b.buildings && a.shades === b.shades;

