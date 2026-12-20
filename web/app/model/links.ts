import { PAIR_HASH } from "../../shared/pairing.ts";
import type { LatLon } from "../core/latlon.ts";
import { parseLatLon } from "../core/latlon.ts";
import { parseLink, writeLink } from "../core/links.ts";
import type { SearchResult } from "../data/repository.ts";
import { graph } from "../graph.ts";
import { directionsPanel, FIND, HERE, type RouteStop } from "../panels.ts";
import { pairs } from "../state/pairing.ts";
import { changeSettings, settings } from "../state/settings.ts";
import { say } from "../words.ts";
import { openDirections } from "./directions.ts";
import { map, reference } from "./map.ts";
import { tellScanned } from "./pairing.ts";
import { dropPin } from "./places.ts";
import { submit } from "./search.ts";
import { tell } from "./stack.ts";

/** The links of other maps, pasted in the search or given with the address of the page (ui/AppModel.kt, "Links and files"). */

export async function openLink(link: string): Promise<void> {
	// A short link says nothing by itself, and a page may not ask its maker where it leads.
	const t = parseLink(link);
	if (!t) return tell(say("link_unknown"));
	if (t.directions) {
		if (t.mode) changeSettings({ mode: t.mode });
		const to: RouteStop | null = t.position ? { name: t.query ?? null, position: t.position, kind: "Place" } : t.query ? await find(t.query) : null;
		if (to) {
			const from = t.from ? await find(t.from) : null;
			return openDirections(directionsPanel([from ?? HERE, to], settings().mode));
		}
	}
	if (t.position) {
		dropPin(t.position, t.query ?? null);
		// As close as the link asks.
		if (t.zoom && t.zoom > 12) map.goTo(t.position, Math.min(19, t.zoom));
	} else if (t.query) submit(t.query, FIND);
}

/** Where a text of a link is: a position, or the first place the services find for it. */
async function find(text: string): Promise<RouteStop | null> {
	const at = parseLatLon(text);
	if (at) return { name: null, position: at, kind: "Place" };
	const giveUp = AbortSignal.timeout(12_000);
	const first = await new Promise<SearchResult["places"][number] | null>((resolve) => {
		giveUp.addEventListener("abort", () => resolve(null), { once: true });
		void graph().places.search(text, reference(), null, (r) => (r.places[0] || !r.waiting) && resolve(r.places[0] ?? null), giveUp);
	});
	return first ? { name: first.best.name, position: first.best.entrance ?? first.best.position, kind: first.best.kind } : null;
}

/** What follows the address of the page: `#geo:44.84,-0.57`, or the link of another map. */
export function openAsked(): void {
	const asked = decodeURIComponent(location.hash.slice(1));
	if (!asked) return;
	// Not kept in the history of the browser.
	history.replaceState(history.state, "", location.pathname);
	// The code of a pairing, which the camera of a phone opened as a page: it is the app that reads it.
	if (pairs && asked.startsWith(PAIR_HASH)) return tellScanned();
	void openLink(asked);
}

/** Hands a place over: by the browser's own sharing, or on the clipboard. */
export async function share(name: string, at: LatLon): Promise<void> {
	const url = writeLink("Google", at, name);
	if (navigator.share && matchMedia("(pointer: coarse)").matches) {
		await navigator.share({ title: name, text: name, url }).catch(() => {});
		return;
	}
	await copy(`${name}\n${url}`);
}

export async function copy(text: string): Promise<void> {
	try {
		await navigator.clipboard.writeText(text);
		tell(say("copied"));
	} catch {
		// The browser refuses it: the text can still be selected.
	}
}
