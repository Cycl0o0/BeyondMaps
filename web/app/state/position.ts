import { createSignal } from "solid-js";
import { quick } from "../core/geodesy.ts";
import { at, type LatLon } from "../core/latlon.ts";

/** A position measured by the browser. */
export interface Fix {
	position: LatLon;
	accuracyM: number | null;
	/** Meters per second. */
	speed: number | null;
	/** Degrees from north, when it moves. */
	course: number | null;
	altitudeM: number | null;
	altitudeAccuracyM: number | null;
	/** Epoch milliseconds. */
	at: number;
}

export type Permission = /** Not known yet. */ "unknown" | /** It has to be asked for. */ "ask" | "refused" | "given";

const [fix, setFix] = createSignal<Fix | null>(null);
const [permission, setPermission] = createSignal<Permission>("unknown");
const [heading, setHeading] = createSignal<number | null>(null);
/** The last position received, kept while nothing listens. */
export { fix, permission };
/** Degrees from north that the top of the screen points to; null on a computer, which does not know. */
export { heading };

let watching: number | null = null;

function accept(p: GeolocationPosition): void {
	const c = p.coords;
	const position = at(c.latitude, c.longitude);
	if (!position) return;
	const finite = (v: number | null) => (v !== null && Number.isFinite(v) ? v : null);
	const speed = finite(c.speed);
	setPermission("given");
	setFix({ position, accuracyM: finite(c.accuracy), speed, course: speed === null || speed > 0.8 ? finite(c.heading) : null, altitudeM: finite(c.altitude), altitudeAccuracyM: finite(c.altitudeAccuracy), at: p.timestamp });
}

function listen(): void {
	if (watching !== null || !("geolocation" in navigator)) return;
	watching = navigator.geolocation.watchPosition(
		accept,
		(error) => {
			if (error.code !== error.PERMISSION_DENIED) return;
			setPermission("refused");
			if (watching !== null) navigator.geolocation.clearWatch(watching);
			watching = null;
		},
		{ enableHighAccuracy: true, maximumAge: 10_000 },
	);
	compass();
}

/** Asks the person for the position: the browser puts the question, once. */
export function askPosition(): void {
	if (permission() !== "refused") listen();
}

/** Listens when the position was given before, without asking anything. */
export async function startPosition(): Promise<void> {
	try {
		const answer = await navigator.permissions.query({ name: "geolocation" });
		const read = () => {
			setPermission(answer.state === "granted" ? "given" : answer.state === "denied" ? "refused" : "ask");
			if (answer.state === "granted") listen();
		};
		read();
		answer.addEventListener("change", read);
	} catch {
		setPermission("ask");
	}
}

/** Meters from the person to a place, as the crow flies. */
export function distanceTo(place: LatLon): number | null {
	const here = fix();
	return here ? quick(here.position, place) : null;
}

let smooth: number | null = null;

/** Phones tell where they point; their sensor trembles, and is followed slowly. */
function compass(): void {
	if (!("ondeviceorientationabsolute" in globalThis)) return;
	addEventListener("deviceorientationabsolute", (event) => {
		if (event.alpha === null) return;
		const raw = (360 - event.alpha + (screen.orientation?.angle ?? 0) + 360) % 360;
		smooth = smooth === null ? raw : (smooth + 0.18 * (((raw - smooth + 540) % 360) - 180) + 360) % 360;
		const shown = heading();
		// A tremble of the hand is not a turn.
		if (shown === null || Math.abs(((smooth - shown + 540) % 360) - 180) > 1.5) setHeading(smooth);
	});
}
