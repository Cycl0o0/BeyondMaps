import type { ConnectionState, SharePayload, ShareUpdate } from "../shared/protocol.ts";

/** A page treats a position as live for this long (CONTRACT.md): at rest, the phone writes every 110 s at least. */
export const LIVE_MS = 120_000;
/** The phone ends a share itself at its destination: its last word is then a position at the very end of the trip. */
const ARRIVING_MS = 120_000;

/**
 * Where the page stands.
 *
 * Without a position: `connecting`, `waiting` (the phone has sent nothing yet), `offline`, `gone` (no such share, or no
 * longer), `cut` and `bare` (a link without its key), `old` (a browser that cannot open anything), `sealed` (what came
 * does not open).
 *
 * With one: `live`, `quiet` (the phone is silent), `lost` (this page is), `stopped`, `expired`, `arrived`.
 */
export type Phase = "connecting" | "waiting" | "offline" | "gone" | "cut" | "bare" | "old" | "sealed" | "live" | "quiet" | "lost" | "stopped" | "expired" | "arrived";

export interface Facts {
	state: ConnectionState;
	endReason: "stopped" | "expired" | null;
	/** When the share was to end by itself, and when this page learned that it had ended. */
	expiresAt: number | null;
	endedAt: number | null;
	last: ShareUpdate | null;
	/** How old the last position is, in milliseconds. */
	age: number;
}

/** Whether the last position says that they had reached the end of their trip. */
export function isArrival({ payload }: ShareUpdate): boolean {
	return payload.dest !== undefined && payload.eta !== undefined && payload.eta - (payload.sent ?? payload.t) <= ARRIVING_MS;
}

export function phaseOf({ state, endReason, expiresAt, endedAt, last, age }: Facts): Phase {
	if (state === "ended" || state === "not_found") {
		if (!last) {
			return "gone";
		}
		// Without its socket the page is not told why: past its time, a share has come to its end.
		if (endReason === "expired" || (endReason === null && expiresAt !== null && endedAt !== null && endedAt >= expiresAt - 5_000)) {
			return "expired";
		}
		return isArrival(last) ? "arrived" : "stopped";
	}
	if (!last) {
		switch (state) {
			case "connecting":
				return "connecting";
			case "live":
				return "waiting";
			case "reconnecting":
				return "offline";
			default:
				return "sealed";
		}
	}
	return state === "reconnecting" ? "lost" : age > LIVE_MS ? "quiet" : "live";
}

/** The share is over: nothing moves any more. */
/**
 * Whose position it is: the name the phone sends with it, which it only has when the person typed one, or the one of the
 * page (the owner's own page says who it is); neither on the page of anyone's share, which then has its own words.
 */
export const whoOf = (payload: Pick<SharePayload, "name">, page: string | undefined): string | undefined => payload.name ?? (page || undefined);

export const isOver = (phase: Phase): boolean => phase === "stopped" || phase === "expired" || phase === "arrived" || phase === "gone";

/**
 * How old a position is: the time since the relay got it, plus how old it already was when the phone sent it. The two
 * clocks are never compared.
 */
export function ageOf({ payload, receivedAt }: ShareUpdate, now: number): number {
	const before = payload.sent !== undefined ? Math.max(0, payload.sent - payload.t) : 0;
	return Math.max(0, now - receivedAt) + before;
}

/** A time of the phone's clock, on the relay's: they only differ when the phone's is set wrong. */
export function phoneTime(at: number, { payload, receivedAt }: ShareUpdate): number {
	const ahead = receivedAt - (payload.sent ?? payload.t);
	return Math.abs(ahead) > 30_000 && payload.sent !== undefined ? at + ahead : at;
}
