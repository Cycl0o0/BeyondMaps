/**
 * The map of a live position: a dot in the circle of its accuracy, or the person's picture, the way travelled since the
 * page was opened, and a camera that follows until whoever looks moves the map themselves. Drawn as the app draws its own
 * (map/MapController.kt), over the map of one maker or of another (mapbox.ts, osm.ts).
 */

const EARTH_M = 6_371_008.8;
/** Positions closer than this to the last one do not lengthen the trail. */
const STEP_M = 5;
const MAX_STEPS = 2_000;
/** Faster than a runner: they ride. A red light does not make a driver a walker, so it holds for a while. */
const RIDE_MPS = 3.5;
const RIDE_HOLD_MS = 90_000;
/** Silent for this long and found elsewhere: the way between is not known. */
const GAP_MS = 150_000;
const GAP_M = 150;

export interface Spot {
	lat: number;
	lon: number;
	/** Accuracy, in meters. */
	acc?: number | undefined;
	/** The way they are heading, in degrees, while they move. */
	course?: number | undefined;
	speed?: number | undefined;
	/** How they travel, when they said so. */
	mode?: "drive" | "transit" | "walk" | "cycle" | undefined;
	/** When they were there (epoch milliseconds). */
	at: number;
}

/** What covers the map at its edges, in pixels: the rest is where the dot is kept. */
export interface Insets {
	top: number;
	right: number;
	bottom: number;
	left: number;
}

export interface MapOptions {
	night: boolean;
	language: string;
	label: string;
	insets: Insets;
	/** Where the person's picture is, for who has one here. */
	face: string | null;
	/** Told when the map begins or stops following, and which way is up. */
	onFollowing: (following: boolean) => void;
	onBearing: (degrees: number) => void;
	/** This maker's map cannot be had after all. */
	onFailed: () => void;
}

export type Point = [lon: number, lat: number];

export interface Camera {
	center?: Point;
	zoom?: number;
	bearing?: number;
	padding?: Insets;
	duration?: number;
	essential?: boolean;
	easing?: (t: number) => number;
}

interface Zooming {
	enable(options?: { around: "center" }): unknown;
	disable(): unknown;
}

/** What this page uses of a map. The libraries of both makers were one once, and still agree on it. */
export interface GroundMap {
	getZoom(): number;
	getBearing(): number;
	getContainer(): HTMLElement;
	easeTo(camera: Camera): unknown;
	jumpTo(camera: Camera): unknown;
	setPadding(padding: Insets): unknown;
	on(event: string, listener: (event: { originalEvent?: unknown }) => void): unknown;
	remove(): void;
	readonly scrollZoom: Zooming;
	readonly touchZoomRotate: Zooming;
}

export interface GroundOptions {
	container: HTMLElement;
	center: Point;
	zoom: number;
	night: boolean;
	language: string;
	label: string;
	/** How wide what stands for the person is, in pixels: nothing is written there. */
	room: number;
	/** Less motion was asked for. */
	calm: boolean;
	/** A style has just been loaded, with an empty trail. */
	onDressed: () => void;
	onFailed: () => void;
}

/** The map of one maker. */
export interface Ground {
	readonly map: GroundMap;
	/** Puts an element on the map, its middle at a point, and gives what moves it. */
	put(element: HTMLElement, at: Point): (to: Point) => void;
	/** Shows the way travelled, once there is a style for it. */
	trace(way: GeoJSON.FeatureCollection): void;
	setNight(night: boolean): void;
	/** Asks again for what could not be had. */
	mend(): void;
}

/** Throws when the browser cannot draw it. */
export type MakeGround = (options: GroundOptions) => Ground;

type Way = "walk" | "ride" | "gap";

const radians = (degrees: number) => (degrees * Math.PI) / 180;

/** Meters between two points near each other. */
function between(a: Point, b: Point): number {
	const x = radians(b[0] - a[0]) * Math.cos(radians((a[1] + b[1]) / 2));
	return EARTH_M * Math.hypot(x, radians(b[1] - a[1]));
}

/** The library moves what it is given by that element's own style: the dot goes in one made for it. */
export function holder(element: HTMLElement): HTMLElement {
	const around = document.createElement("div");
	around.className = "marker";
	// The card says where they are in words.
	around.setAttribute("aria-hidden", "true");
	around.append(element);
	return around;
}

const metersPerPixel = (lat: number, zoom: number) => (Math.cos(radians(lat)) * 2 * Math.PI * EARTH_M) / (512 * 2 ** zoom);

function box(name: string, parent: HTMLElement): HTMLElement {
	const element = document.createElement("div");
	element.className = name;
	parent.append(element);
	return element;
}

/** The dot, and the picture that stands in its place (live.css). */
const DOT = 21;
const FACE = 64;
/** The middle of the country, while nobody is there yet. */
const AFAR: Point = [2.4, 46.6];

export class PositionMap {
	#ground!: Ground;
	#options: MapOptions;
	#insets: Insets;
	#night: boolean;
	#following = true;
	#calm = matchMedia("(prefers-reduced-motion: reduce)");

	#dot = document.createElement("div");
	#ring = box("dot-ring", this.#dot);
	#cone = box("dot-cone", this.#dot);
	/** Moves the dot on the map, where there is one. */
	#move: ((to: Point) => void) | null = null;
	/** How far the cone has turned, past a whole turn too, so that it goes by the shorter way. */
	#turned = 0;

	#spot: Spot | null = null;
	#shown: Point | null = null;
	/** The way the dot is gliding along. */
	#glide: { from: Point; to: Point; began: number; ms: number } | null = null;
	#frame = 0;
	#home = 16;

	#steps: { point: Point; way: Way }[] = [];
	#rodeAt = Number.NEGATIVE_INFINITY;
	#traced = 0;

	/** Throws when the browser cannot draw it. Without a [first] position, it shows the country from afar. */
	constructor(container: HTMLElement, make: MakeGround, options: MapOptions, first: Spot | null) {
		this.#options = options;
		this.#insets = options.insets;
		this.#night = options.night;
		this.#dot.className = "dot";
		if (options.face) {
			const face = document.createElement("img");
			face.src = options.face;
			face.alt = "";
			box("dot-face", this.#dot).append(face);
			this.#dot.dataset.face = "";
		} else {
			box("dot-core", this.#dot);
		}
		this.#lay(container, make, first ? [first.lon, first.lat] : AFAR, first ? this.#zoomFor(first, container) : 4.6);
	}

	get #map(): GroundMap {
		return this.#ground.map;
	}

	/** Puts the map of another maker under the same position, the same way and the same camera. When it throws, the first stays. */
	change(make: MakeGround): void {
		const old = this.#map;
		this.#lay(old.getContainer(), make, this.#shown ?? AFAR, old.getZoom());
		old.remove();
		if (this.#shown) this.#move = this.#ground.put(this.#dot, this.#shown);
		this.#measureRing();
		this.#turnCone();
	}

	#lay(container: HTMLElement, make: MakeGround, center: Point, zoom: number): void {
		const options = this.#options;
		this.#ground = make({
			container, center, zoom,
			night: this.#night, language: options.language, label: options.label, room: options.face ? FACE : DOT, calm: this.#calm.matches,
			// A style brings its own empty trail: it is drawn again each time one is loaded.
			onDressed: () => this.#trace(true),
			onFailed: options.onFailed,
		});
		const map = this.#map;
		map.setPadding(this.#insets);
		map.on("dragstart", () => this.#setFollowing(false));
		map.on("movestart", ({ originalEvent: key }) => {
			if (key instanceof KeyboardEvent && key.key.startsWith("Arrow") && !key.shiftKey) this.#setFollowing(false);
		});
		map.on("zoom", () => this.#measureRing());
		map.on("zoomend", ({ originalEvent }) => {
			// Closer or farther, the dot stays in the middle while it is followed.
			if (originalEvent && this.#following) this.#aim(300);
		});
		map.on("rotate", () => {
			this.#turnCone();
			options.onBearing(map.getBearing());
		});
		this.#around(this.#following);
	}

	/** Shows a new position: the dot glides there in the time the next one will take to come, and the camera with it. */
	show(spot: Spot, afterMs = 0): void {
		const before = this.#spot;
		this.#spot = spot;
		const to: Point = [spot.lon, spot.lat];
		this.#lengthen(before, spot);
		if (!this.#shown) {
			this.#shown = to;
			this.#trace(true);
			this.#move = this.#ground.put(this.#dot, to);
			this.#home = this.#zoomFor(spot, this.#map.getContainer());
			this.#map.jumpTo({ center: to, zoom: this.#home, padding: this.#insets });
		} else {
			const far = between(this.#shown, to);
			// Elsewhere altogether, or nobody to see it: no gliding there.
			const ms = this.#calm.matches || document.hidden || far > 5_000 ? 0 : afterMs > 0 && afterMs <= 8_000 ? Math.max(800, Math.min(afterMs, 4_000)) : 1_200;
			this.#glide = far < 0.3 ? null : { from: this.#shown, to, began: performance.now(), ms };
			if (this.#glide && this.#frame === 0) this.#step(performance.now());
			if (this.#following && far >= 0.3) this.#aim(ms, true);
		}
		this.#measureRing();
		this.#cone.toggleAttribute("data-on", spot.course !== undefined);
		this.#turnCone();
	}

	/** `live`, or the last known position of someone who is silent (`old`) or no longer shares (`over`). */
	setState(state: "live" | "old" | "over"): void {
		this.#dot.dataset.state = state;
	}

	follow(): void {
		this.#setFollowing(true);
		const zoom = this.#map.getZoom();
		this.#aim(this.#calm.matches ? 0 : 500, false, Math.abs(zoom - this.#home) > 2.5 ? this.#home : zoom);
	}

	/** The connection is back: what could not be had of the map is asked for again. */
	mend(): void {
		this.#ground.mend();
	}

	zoomBy(steps: number): void {
		this.#map.easeTo({ zoom: this.#map.getZoom() + steps, duration: this.#calm.matches ? 0 : 260 });
	}

	north(): void {
		this.#map.easeTo({ bearing: 0, duration: this.#calm.matches ? 0 : 300 });
	}

	setInsets(insets: Insets): void {
		const same = (Object.keys(insets) as (keyof Insets)[]).every((side) => Math.abs(insets[side] - this.#insets[side]) < 1);
		if (same) return;
		this.#insets = insets;
		// The dot moves on its way; the camera takes the new middle from where it is.
		if (this.#following && this.#shown) this.#aim(this.#calm.matches ? 0 : 320);
		else this.#map.setPadding(insets);
	}

	setNight(night: boolean): void {
		if (night === this.#night) return;
		this.#night = night;
		this.#ground.setNight(night);
	}

	#setFollowing(following: boolean): void {
		if (this.#following === following) return;
		this.#following = following;
		this.#around(following);
		this.#options.onFollowing(following);
	}

	/** While it follows, the map grows around the dot; else around the finger or the pointer. */
	#around(center: boolean): void {
		for (const handler of [this.#map.scrollZoom, this.#map.touchZoomRotate]) {
			handler.disable();
			handler.enable(center ? { around: "center" } : undefined);
		}
	}

	#aim(ms: number, steady = false, zoom?: number): void {
		const to = this.#glide?.to ?? this.#shown;
		if (!to) return;
		this.#map.easeTo({ center: to, padding: this.#insets, duration: ms, essential: true, ...(zoom !== undefined ? { zoom } : {}), ...(steady ? { easing: (t: number) => t } : {}) });
	}

	/** Near enough to read the streets around, far enough to hold the circle of the accuracy. */
	#zoomFor(spot: Spot, container: HTMLElement): number {
		const { top, right, bottom, left } = this.#insets;
		const room = Math.max(160, Math.min(container.clientWidth - left - right, container.clientHeight - top - bottom)) * 0.36;
		const closest = (spot.speed ?? 0) > 14 ? 14 : (spot.speed ?? 0) > 6 ? 15 : 16;
		const fits = Math.log2((room * Math.cos(radians(spot.lat)) * 2 * Math.PI * EARTH_M) / (512 * Math.max(5, spot.acc ?? 5)));
		return Math.max(6, Math.min(closest, fits));
	}

	#step(now: number): void {
		const glide = this.#glide;
		if (!glide) {
			this.#frame = 0;
			return;
		}
		const t = glide.ms === 0 ? 1 : Math.min(1, Math.max(0, (now - glide.began) / glide.ms));
		this.#shown = [glide.from[0] + (glide.to[0] - glide.from[0]) * t, glide.from[1] + (glide.to[1] - glide.from[1]) * t];
		this.#move?.(this.#shown);
		this.#trace(t === 1);
		if (t === 1) this.#glide = null;
		this.#frame = t === 1 ? 0 : requestAnimationFrame((next) => this.#step(next));
	}

	#measureRing(): void {
		const spot = this.#spot;
		if (!spot) return;
		const size = (2 * (spot.acc ?? 0)) / metersPerPixel(spot.lat, this.#map.getZoom());
		this.#ring.style.width = this.#ring.style.height = `${Math.min(size, 4_000).toFixed(1)}px`;
	}

	#turnCone(): void {
		const course = this.#spot?.course;
		if (course === undefined) return;
		const wanted = course - this.#map.getBearing();
		this.#turned += ((((wanted - this.#turned) % 360) + 540) % 360) - 180;
		this.#cone.style.rotate = `${this.#turned.toFixed(1)}deg`;
	}

	// ----- the way travelled -----

	#lengthen(before: Spot | null, spot: Spot): void {
		const point: Point = [spot.lon, spot.lat];
		if (spot.mode === undefined ? (spot.speed ?? 0) > RIDE_MPS : spot.mode !== "walk") this.#rodeAt = spot.at;
		if (!before) {
			this.#steps = [{ point, way: "walk" }];
			return;
		}
		const last = this.#steps.at(-1)!;
		const far = between(last.point, point);
		// A vague position trembles more than it moves.
		if (far < Math.max(STEP_M, Math.min(30, (spot.acc ?? 0) * 0.5))) return;
		const way: Way = spot.at - before.at > GAP_MS && far > GAP_M ? "gap" : spot.at - this.#rodeAt < RIDE_HOLD_MS ? "ride" : "walk";
		this.#steps.push({ point, way });
		if (this.#steps.length > MAX_STEPS) this.#steps.shift();
	}

	/** Draws the trail up to the dot, ten times a second at most while it glides. */
	#trace(whole: boolean): void {
		const now = performance.now();
		if (!whole && now - this.#traced < 100) return;
		this.#traced = now;
		const lines: { way: Way; points: Point[] }[] = [];
		this.#steps.forEach(({ point, way }, i) => {
			if (i === 0) return;
			// The last stretch ends where the dot is.
			const end = i === this.#steps.length - 1 && this.#glide && this.#shown ? this.#shown : point;
			const line = lines.at(-1);
			if (line?.way === way) line.points.push(end);
			else lines.push({ way, points: [this.#steps[i - 1]!.point, end] });
		});
		this.#ground.trace({
			type: "FeatureCollection",
			features: [
				...lines.map(({ way, points }) => ({ type: "Feature" as const, properties: { way }, geometry: { type: "LineString" as const, coordinates: points } })),
				...(this.#shown ? [{ type: "Feature" as const, properties: { way: "dot" }, geometry: { type: "Point" as const, coordinates: this.#shown } }] : []),
			],
		});
	}
}
