import * as icons from "../../shared/generated/icons.ts";
import { INK, WHITE } from "../../shared/generated/inks.ts";
import { faded, luminance, type Shades } from "../../shared/palette.ts";
import { isAddress, type Kind } from "../core/place.ts";
import { ofKind } from "../generated/kinds.ts";
import type { Role } from "../state/places.ts";

/** The marks drawn on the map, as pictures (map/Markers.kt). Sizes are in pixels of the page. */

/** How a place is marked. Its colors are those of the theme: the accent, the signal, and the dark for work. */
export type Look = /** A result. */ "Found" | /** A place the person keeps. */ "Kept" | "Home" | "Work" | /** Where the car was left. */ "Parked";
const colorsOf = (look: Look, s: Shades): [ground: string, ink: string] => (look === "Found" || look === "Home" ? [s.action, s.onAction] : look === "Work" ? [INK, s.go] : [s.go, s.onGo]);
export const lookOf: Record<Role, Look> = { Home: "Home", Work: "Work", Favorite: "Kept", Parked: "Parked" };

/** How many pixels of a picture make one of the page. */
export const DENSITY = Math.min(4, Math.max(2, Math.ceil(globalThis.devicePixelRatio ?? 2)));

export type Picture = ImageData;

function draw(width: number, height: number, paint: (c: CanvasRenderingContext2D) => void): Picture {
	const canvas = document.createElement("canvas");
	canvas.width = Math.ceil(width * DENSITY);
	canvas.height = Math.ceil(height * DENSITY);
	const c = canvas.getContext("2d", { willReadFrequently: true })!;
	c.scale(DENSITY, DENSITY);
	paint(c);
	return c.getImageData(0, 0, canvas.width, canvas.height);
}

const circle = (x: number, y: number, r: number) => {
	const p = new Path2D();
	p.arc(x, y, r, 0, 2 * Math.PI);
	return p;
};

function glyph(c: CanvasRenderingContext2D, icon: string, x: number, y: number, size: number, color: string): void {
	const scale = size / 256;
	const p = new Path2D();
	p.addPath(new Path2D(icon), new DOMMatrix([scale, 0, 0, scale, x - size / 2, y - size / 2]));
	c.fillStyle = color;
	c.fill(p);
}

/** Android's blur of a radius, as the shadow of a canvas, which is not scaled with the rest. */
const blurred = (c: CanvasRenderingContext2D, radius: number, color: string) => {
	c.shadowColor = color;
	c.shadowBlur = 2 * (0.577 * radius + 0.2) * DENSITY;
};

interface Balloon {
	r: number;
	tail: number;
	paint: (c: CanvasRenderingContext2D, x: number, y: number, inner: Path2D) => void;
}

/** A balloon standing on its point, with a white edge. */
function balloon({ r, tail, paint }: Balloon): Picture {
	const edge = 2.2;
	const blur = 3;
	const w = 2 * (r + edge + blur);
	const x = w / 2;
	const y = blur + edge + r;
	const shape = (radius: number, tip: number) => {
		const p = circle(x, y, radius);
		// Turned the same way as the circle, or the two would leave a hole where they meet.
		p.moveTo(x + radius * 0.46, y + radius * 0.82);
		p.quadraticCurveTo(x + radius * 0.1, y + radius * 1.05, x, y + radius + tip);
		p.quadraticCurveTo(x - radius * 0.1, y + radius * 1.05, x - radius * 0.46, y + radius * 0.82);
		p.closePath();
		return p;
	};
	return draw(w, 2 * (r + edge) + tail + 2 * blur, (c) => {
		c.save();
		blurred(c, blur, "rgb(0 0 0 / 0.35)");
		c.fillStyle = WHITE;
		c.fill(shape(r + edge, tail));
		c.restore();
		paint(c, x, y, shape(r, tail * 0.55));
	});
}

/** [chosen] is larger; [icon] replaces that of the kind, as for a shared vehicle. */
export function pin(kind: Kind, look: Look, shades: Shades, chosen: boolean, icon: string | null = null): Picture {
	const [ground, ink] = colorsOf(look, shades);
	const r = chosen ? 25 : 15;
	return balloon({
		r,
		tail: chosen ? 10 : 6,
		paint: (c, x, y, inner) => {
			c.fillStyle = ground;
			c.fill(inner);
			glyph(c, icon ?? pinIcon(kind, look), x, y, r * 1.12, ink);
		},
	});
}

/** The person's phone: their picture when the site has one, a figure without. Pale when nothing was heard of it for a while. */
export function portrait(picture: CanvasImageSource | null, live: boolean, shades: Shades): Picture {
	const r = 21;
	return balloon({
		r,
		tail: 8,
		paint: (c, x, y, inner) => {
			c.fillStyle = !live ? shades.absent : picture ? shades.map.puck : shades.action;
			c.fill(inner);
			if (!picture) return glyph(c, icons.Person, x, y, r * 1.12, live ? shades.onAction : WHITE);
			c.save();
			c.clip(circle(x, y, r - 2));
			c.filter = live ? "none" : "grayscale(1) opacity(0.75)";
			c.drawImage(picture, x - r + 2, y - r + 2, 2 * r - 4, 2 * r - 4);
			c.restore();
		},
	});
}

/** A disc lying on the map: stops, the ends of a route, incidents. */
export function disc(icon: string | null, ground: string, ink: string, r: number, edge: string = WHITE): Picture {
	const size = 2 * (r + 2 + 1);
	return draw(size, size, (c) => {
		c.fillStyle = edge;
		c.fill(circle(size / 2, size / 2, r + 2));
		c.fillStyle = ground;
		c.fill(circle(size / 2, size / 2, r));
		if (icon) glyph(c, icon, size / 2, size / 2, r * 1.2, ink);
	});
}

/** The person's own position, and the cone showing where they point, in the color the theme gives them. */
const puck = (color: string): Picture =>
	draw(26, 26, (c) => {
		c.save();
		c.filter = `blur(${DENSITY}px)`;
		c.fillStyle = "rgb(0 0 0 / 0.25)";
		c.fill(circle(13, 13, 11.5));
		c.restore();
		c.fillStyle = WHITE;
		c.fill(circle(13, 13, 10.5));
		c.fillStyle = color;
		c.fill(circle(13, 13, 7.5));
	});

const cone = (color: string): Picture =>
	draw(92, 92, (c) => {
		const g = c.createRadialGradient(46, 46, 0, 46, 46, 46);
		g.addColorStop(0.2, faded(color, 0.6));
		g.addColorStop(0.5, faded(color, 0.4));
		g.addColorStop(1, faded(color, 0));
		c.fillStyle = g;
		c.beginPath();
		c.moveTo(46, 46);
		c.arc(46, 46, 46, (-122 * Math.PI) / 180, (-58 * Math.PI) / 180);
		c.closePath();
		c.fill();
	});

/** The font of a line's name on its badge: the app's, in bold. */
const BADGE_FONT = "700 13px system-ui, sans-serif";

/** The colors of a vehicle's badge: those of its line, or the accent; without a color for the name, the one that reads on its ground. */
export const badgeColors = (color: string | null, textColor: string | null, shades: Shades): [ground: string, ink: string] => {
	const ground = color ?? shades.action;
	return [ground, textColor ?? (color === null ? shades.onAction : luminance(ground) > 0.55 ? INK : WHITE)];
};

/** A line as on the boards of the app: its name on its own color, with a white edge to stand out on the map (Markers.badge). */
export function badge(name: string, ground: string, ink: string): Picture {
	const measure = document.createElement("canvas").getContext("2d")!;
	measure.font = BADGE_FONT;
	const rim = 2;
	const h = 22 + 2 * rim;
	const w = Math.max(h, measure.measureText(name).width + 14 + 2 * rim);
	return draw(w, h, (c) => {
		c.fillStyle = WHITE;
		c.beginPath();
		c.roundRect(0, 0, w, h, 7);
		c.fill();
		c.fillStyle = ground;
		c.beginPath();
		c.roundRect(rim, rim, w - 2 * rim, h - 2 * rim, 6);
		c.fill();
		c.font = BADGE_FONT;
		c.fillStyle = ink;
		c.textAlign = "center";
		c.textBaseline = "middle";
		c.fillText(name, w / 2, h / 2 + 0.5);
	});
}

/** The point of a vehicle, which way it goes: turned with it, in front of its badge. */
const nose = (ink: string): Picture =>
	draw(14, 10, (c) => {
		c.fillStyle = ink;
		c.strokeStyle = ink;
		c.lineWidth = 1.5;
		c.lineJoin = "round";
		c.beginPath();
		c.moveTo(7, 1);
		c.lineTo(13, 9);
		c.lineTo(1, 9);
		c.closePath();
		c.fill();
		c.stroke();
	});

/** The marks of every map. */
export const common = (s: Shades): Record<string, () => Picture> => ({
	"vehicle-nose": () => nose(s.text),
	end: () => disc(null, INK, WHITE, 6),
	spot: () => disc(null, s.action, WHITE, 6.5),
	stop: () => disc(null, WHITE, WHITE, 4.5, INK),
	puck: () => puck(s.map.puck),
	cone: () => cone(s.map.puck),
});

export const pinName = (kind: Kind, look: Look, chosen: boolean): string => `pin-${kind}-${look}-${chosen}`;

/** A place of HERE, TomTom or Esri, quieter than a pin. */
export const place = (kind: Kind, s: Shades): Picture => disc(ofKind[kind], s.fill, s.tint, 7.5, s.card);

/** What a plan inside a building names: a shop, a gate, a counter. */
export const indoor = (kind: Kind, s: Shades): Picture => disc(ofKind[kind], s.action, s.onAction, 7);

function pinIcon(kind: Kind, look: Look): string {
	if (look === "Home") return icons.Home;
	if (look === "Work") return icons.Work;
	if (look === "Parked") return icons.Parking;
	return look === "Kept" && (kind === "Place" || isAddress(kind)) ? icons.Star : ofKind[kind];
}

export const incident = (kind: string, s: Shades): Picture => disc(incidentIcon(kind), INK, s.go, 12);

/** A shared vehicle: white on black, grey when there is none to take. */
export const rental = (icon: string, empty: boolean, s: Shades): Picture => disc(icon, empty ? s.absent : INK, WHITE, 10);

function incidentIcon(kind: string): string {
	switch (kind) {
		case "accident": case "brokenDownVehicle": case "disabled_vehicle":
			return icons.Crash;
		case "roadWorks": case "construction":
			return icons.Roadworks;
		case "roadClosed": case "laneClosed": case "road_closure": case "lane_restriction": case "road_hazard":
			return icons.Closed;
		case "jam": case "congestion":
			return icons.Traffic;
		case "fog": case "rain": case "ice": case "wind": case "flooding": case "weather":
			return icons.Weather;
		default:
			return icons.WarningFill;
	}
}
