import { createSignal } from "solid-js";
import { quick } from "../core/geodesy.ts";
import { at, type LatLon } from "../core/latlon.ts";
import type { Kind } from "../core/place.ts";

/** Something looked for or looked at lately: a text, or a place. Kept in this browser only. */
export interface Recent {
	text: string;
	position: LatLon | null;
	kind: Kind | null;
	where: string | null;
	at: number;
}

const KEY = "recents";
const MOST = 40;

function load(): Recent[] {
	try {
		const kept = JSON.parse(localStorage.getItem(KEY) ?? "[]") as Partial<Recent>[];
		return kept.flatMap((r) => (typeof r.text === "string" && typeof r.at === "number" ? [{ text: r.text, position: at(r.position?.lat, r.position?.lon), kind: r.kind ?? null, where: r.where ?? null, at: r.at }] : []));
	} catch {
		return [];
	}
}

const [recents, set] = createSignal<Recent[]>(load());
export { recents };

function change(next: Recent[]): void {
	set(next);
	localStorage.setItem(KEY, JSON.stringify(next));
}

export function addRecent(text: string, position: LatLon | null = null, kind: Kind | null = null, where: string | null = null): void {
	const same = (r: Recent) => (r.position && position ? quick(r.position, position) < 30 && r.text === text : !r.position && !position && r.text.toLowerCase() === text.toLowerCase());
	change([{ text, position, kind, where, at: Date.now() }, ...recents().filter((r) => !same(r))].slice(0, MOST));
}

export const removeRecent = (recent: Recent): void => change(recents().filter((r) => r !== recent));
export const clearRecents = (): void => change([]);
