import { createEffect, createSignal } from "solid-js";
import type { Sending } from "../../shared/pairing.ts";
import type { Found } from "../core/place.ts";
import type { TravelMode } from "../core/route.ts";
import { chosenRoute, type DirectionsPanel, pairingPanel } from "../panels.ts";
import { followPairing, heardEnded, pairingEnded, sendToPhone } from "../state/pairing.ts";
import { say } from "../words.ts";
import { push, tell } from "./stack.ts";

/** This browser and the phone (state/pairing.ts): the panel that pairs them, and what is sent from here to there. */

const WAY: Record<TravelMode, "drive" | "transit" | "walk" | "cycle"> = { Drive: "drive", Transit: "transit", Walk: "walk", Cycle: "cycle" };
/** A name as long as the phone takes one. */
const named = (name: string): string => name.slice(0, 200);

export const openPairing = (): void => push(pairingPanel());

async function send(what: Sending): Promise<void> {
	tell(say((await sendToPhone(what)) ? "sent_to_phone" : "not_sent_to_phone"));
}

export const sendPlace = (found: Found): Promise<void> => send({ k: "place", n: named(found.best.name), p: [found.best.position.lat, found.best.position.lon] });

/**
 * The way shown, by its two ends and how one goes: the phone works it out again. Set out from where one is, it starts
 * where the phone is, and nothing says where this browser was.
 */
export async function sendRoute(p: DirectionsPanel): Promise<void> {
	const first = p.stops[0];
	const last = p.stops.at(-1);
	const end = last?.position ?? chosenRoute(p)?.geometry.at(-1);
	if (!end) return;
	const to = { n: named(last?.name ?? say("destination")), p: [end.lat, end.lon] as [number, number] };
	const from = first?.position ? { f: { n: named(first.name ?? say("start_point")), p: [first.position.lat, first.position.lon] as [number, number] } } : {};
	await send({ k: "route", m: WAY[chosenRoute(p)?.mode ?? p.mode], ...from, to });
}

/** A code meant for the app was opened as a page, by the camera of a phone: said once, with where to read it from. */
const [scanned, setScanned] = createSignal(false);
export { scanned as pairScanned };
export const tellScanned = (): void => void setScanned(true);
export const heardScanned = (): void => void setScanned(false);

/** Follows the phone for as long as the page lives, and says when it has undone the pairing. */
export function beginPairing(): void {
	followPairing();
	createEffect(() => {
		if (!pairingEnded()) return;
		heardEnded();
		tell(say("pair_ended"));
	});
}
