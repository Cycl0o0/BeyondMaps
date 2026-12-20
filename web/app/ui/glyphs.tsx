import { Show } from "solid-js";
import type { Maneuver } from "../core/route.ts";

/** The arrows of maneuvers, drawn in a square of 100 (ui/Glyphs.kt). */

interface Glyph {
	/** What to follow, in full. */
	way: string;
	width: number;
	/** The way not taken, or the ring of a roundabout. */
	faint?: string;
	faintWidth?: number;
	filled?: string;
	exit?: number | null;
}

/** Degrees to turn, clockwise from straight ahead. */
function angle(modifier: string | null | undefined): number {
	const turns: Record<string, number> = { "slight right": 45, right: 90, "sharp right": 135, uturn: -180, "sharp left": -135, left: -90, "slight left": -45 };
	return turns[modifier ?? ""] ?? 0;
}

const rad = (degrees: number) => (degrees * Math.PI) / 180;
const at = (x: number, y: number) => `${x.toFixed(2)} ${y.toFixed(2)}`;

/** The two strokes of an arrow's head. */
const head = (x: number, y: number, degrees: number, reach: number): string =>
	[-1, 1]
		.map((side) => {
			const b = rad(degrees) + Math.PI - (side * Math.PI) / 4;
			return `M${at(x, y)}L${at(x + reach * Math.sin(b), y - reach * Math.cos(b))}`;
		})
		.join("");

function arrow(degrees: number, mergeFrom = 0): string {
	// Back the way one came.
	if (degrees === -180) return `M70 88V36A20 20 0 0 0 30 36V72${head(30, 74, 180, 21)}`;
	const a = rad(degrees);
	// The stem stands away from the side one turns to, so that every arrow sits in the middle of its square.
	const x = 100 * (0.5 - 0.22 * Math.sin(a));
	const steep = Math.abs(degrees);
	const pivot = steep === 0 ? 50 : steep < 90 ? 54 : steep === 90 ? 40 : 30;
	const reach = steep === 0 ? 38 : 46;
	const ex = x + reach * Math.sin(a);
	const ey = pivot - reach * Math.cos(a);
	const bend = 14;
	const stem = steep === 0 ? `L${at(ex, ey)}` : `L${at(x, pivot + bend)}Q${at(x, pivot)} ${at(x + bend * Math.sin(a), pivot - bend * Math.cos(a))}L${at(ex, ey)}`;
	const side = mergeFrom > 0 ? -1 : 1;
	const merge = mergeFrom === 0 ? "" : `M${at(x + side * 26, 88)}Q${at(x + side * 24, 62)} ${at(x, 50)}`;
	return `M${at(x, 88)}${stem}${merge}${head(ex, ey, degrees, 23)}`;
}

/** Two ways part: the one to take in full, the other faint. */
function fork(degrees: number): Glyph {
	const side = degrees < 0 ? -1 : 1;
	const faint = `M50 60Q50 44 ${at(50 - side * 24, 20)}`;
	const end = 50 + side * 26;
	const way = degrees === 0 ? `M50 88V14${head(50, 14, 0, 23)}` : `M50 88V60Q50 44 ${at(end, 18)}${head(end, 18, side * 42, 23)}`;
	return { way, width: 13, faint, faintWidth: 10 };
}

function roundabout(degrees: number, exit: number | null | undefined): Glyph {
	const r = 21;
	const y = 46;
	// Driven anticlockwise from the bottom to the exit, as where one drives on the right.
	const out = degrees === -180 ? -165 : degrees;
	const sweep = 180 - out <= 20 ? 540 - out : 180 - out;
	const a = rad(out);
	const on = { x: 50 + r * Math.sin(a), y: y - r * Math.cos(a) };
	const ex = 50 + 42 * Math.sin(a);
	const ey = y - 42 * Math.cos(a);
	return {
		way: `M50 92V${y + r}A${r} ${r} 0 ${sweep > 180 ? 1 : 0} 0 ${at(on.x, on.y)}L${at(ex, ey)}${head(ex, ey, out, 18)}`,
		width: 11,
		faint: `M${50 - r} ${y}a${r} ${r} 0 1 0 ${2 * r} 0a${r} ${r} 0 1 0 ${-2 * r} 0`,
		faintWidth: 10,
		exit: exit && exit <= 9 ? exit : null,
	};
}

function glyph(m: Maneuver): Glyph {
	const turn = angle(m.modifier);
	if (m.type === "arrive") return { way: "M28 14V90", width: 11, filled: "M28 14H84L70 34L84 54H28Z" };
	if (m.type.startsWith("roundabout") || ["rotary", "exit roundabout", "exit rotary"].includes(m.type)) return roundabout(turn, m.exit);
	if (m.type === "fork" || m.type === "off ramp" || (m.type === "on ramp" && m.modifier !== "straight")) return fork(turn);
	return { way: m.type === "merge" ? arrow(0, turn) : arrow(turn), width: 13 };
}

export function ManeuverGlyph(p: { of: Maneuver; size: number }) {
	const g = () => glyph(p.of);
	return (
		<svg class="glyph" viewBox="0 0 100 100" width={p.size} height={p.size} aria-hidden="true">
			<Show when={g().faint}>{(d) => <path class="glyph-faint" d={d()} stroke-width={g().faintWidth} />}</Show>
			<path d={g().way} stroke-width={g().width} />
			<Show when={g().filled}>{(d) => <path class="glyph-filled" d={d()} />}</Show>
			<Show when={g().exit}>
				{(n) => (
					<text x="50" y="54.5" text-anchor="middle">
						{n()}
					</text>
				)}
			</Show>
		</svg>
	);
}
