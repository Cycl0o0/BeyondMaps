import { createEffect, createMemo, createRoot, createSignal, onCleanup } from "solid-js";
import { fromBase64Url, ShareConnection, type ShareUpdate, type ConnectionState } from "../../shared/protocol.ts";
import { site } from "../../shared/site.ts";
import { duration } from "../core/format.ts";
import type { LatLon } from "../core/latlon.ts";
import { phoneName } from "../core/text.ts";
import type { PhoneMark } from "../map/controller.ts";
import { phonePanel } from "../panels.ts";
import { phoneShare } from "../state/vault.ts";
import { language, say } from "../words.ts";
import { map } from "./map.ts";
import { panel, push } from "./stack.ts";

/**
 * The person's own phone, live on the map of their own page, when they turned that on there. The relay passes the
 * positions on without being able to read them: the secret is in the vault (CONTRACT.md).
 */

/** A page treats a position as live for this long. */
const LIVE_MS = 120_000;

/** What the phone adds to the positions of the protocol: where it goes, and since when it has not moved. */
export interface Trip {
	dest: string | null;
	eta: number | null;
	still: number | null;
}

export interface Phone {
	/** Never empty: the owner's own name stands for a phone that gives none. */
	name: string;
	state: ConnectionState;
	last: ShareUpdate | null;
	/** How long ago the relay received the last position, in milliseconds. */
	age: number | null;
	trip: Trip;
}

const [state, setState] = createSignal<ConnectionState>("connecting");
const [last, setLast] = createSignal<ShareUpdate | null>(null);
const [age, setAge] = createSignal<number | null>(null);

/** Null when the phone does not show itself here; undefined until that is known. */
export const phone = createRoot(() =>
	createMemo<Phone | null | undefined>(() => {
		const share = phoneShare();
		if (!share) return share;
		const p = last()?.payload as (ShareUpdate["payload"] & { dest?: unknown; eta?: unknown; still?: unknown }) | undefined;
		const number = (v: unknown) => (typeof v === "number" && Number.isFinite(v) ? v : null);
		return { name: phoneName(site.owner.name, share.name, p?.name), state: state(), last: last(), age: age(), trip: { dest: typeof p?.dest === "string" && p.dest !== "" ? p.dest : null, eta: number(p?.eta), still: number(p?.still) } };
	}),
);

export const isLive = (p: Phone): boolean => p.age !== null && p.age < LIVE_MS && p.state !== "ended" && p.state !== "not_found";

export const phonePosition = (p: Phone | null | undefined): LatLon | null => (p?.last ? { lat: p.last.payload.lat, lon: p.last.payload.lon } : null);

/** How old the last position is: `à l’instant`, `il y a 2 min`. */
export const ageOf = (p: Phone): string => {
	const seconds = Math.floor((p.age ?? 0) / 1000);
	return seconds < 25 ? say("just_now") : seconds < 60 ? say("seconds_ago", seconds) : say("ago", duration(seconds, language() === "fr"));
};

export function phoneMark(): PhoneMark | null {
	const p = phone();
	const position = phonePosition(p);
	if (!p || !position) return null;
	const live = isLive(p);
	return { position, live, label: live ? p.name : `${p.name} · ${ageOf(p)}` };
}

/** Follows the phone for as long as its share is in the vault. */
export function followPhone(): void {
	createEffect(() => {
		const share = phoneShare();
		setLast(null);
		setAge(null);
		setState("connecting");
		if (!share) return;
		let connection: ShareConnection;
		try {
			connection = new ShareConnection({ server: location.origin, secret: fromBase64Url(share.secret) });
		} catch {
			setState("error");
			return;
		}
		connection.on("state", setState);
		connection.on("update", (update) => {
			setLast(update);
			setAge(connection.age());
		});
		connection.start();
		const clock = setInterval(() => setAge(connection.age()), 5_000);
		const look = () => {
			if (!document.hidden) connection.refresh();
		};
		document.addEventListener("visibilitychange", look);
		addEventListener("online", look);
		onCleanup(() => {
			clearInterval(clock);
			document.removeEventListener("visibilitychange", look);
			removeEventListener("online", look);
			connection.close();
		});
	});
}

export function openPhone(): void {
	const at = phonePosition(phone());
	if (panel().type !== "phone") push(phonePanel());
	if (at) map.goTo(at);
}
