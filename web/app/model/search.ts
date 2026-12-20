import { isOpen as isOpenNow, status } from "../core/hours.ts";
import { quick } from "../core/geodesy.ts";
import { type LatLon, parseLatLon } from "../core/latlon.ts";
import { findLink } from "../core/links.ts";
import { CATEGORIES, type Category, type Found, type Suggestion } from "../core/place.ts";
import { folded } from "../core/text.ts";
import { graph } from "../graph.ts";
import { FIND, type Purpose, type Query, type ResultsPanel, resultsPanel, type SearchPanel, searchPanel } from "../panels.ts";
import { addRecent } from "../state/recents.ts";
import { categoryName } from "../words.ts";
import { openLink } from "./links.ts";
import { map, reference } from "./map.ts";
import { dropPin, openFound } from "./places.ts";
import { ask, drop, giveUp, isShown, panel, push, replace } from "./stack.ts";

/** Searching (ui/AppModel.kt, "Search"). */

export const openSearch = (purpose: Purpose = FIND): void => push(searchPanel(purpose));

const PAUSE_MS = 190;

export function type(p: SearchPanel, text: string): void {
	p.text = text;
	p.failure = null;
	giveUp(p);
	const query = text.trim();
	if (query.length < 2 || parseLatLon(query)) {
		p.suggestions = [];
		p.busy = false;
		return;
	}
	p.busy = true;
	const signal = ask(p);
	setTimeout(async () => {
		if (signal.aborted) return;
		const answer = await graph().places.suggest(query, reference(), signal);
		if (signal.aborted) return;
		if (answer.ok) p.suggestions = answer.value;
		else {
			p.failure = answer.failure;
			p.suggestions = [];
		}
		p.busy = false;
	}, PAUSE_MS);
}

/** Categories whose name starts like the text. */
export function categoriesLike(text: string): Category[] {
	const t = folded(text);
	return t.length < 2 ? [] : CATEGORIES.filter((c) => folded(categoryName(c)).split(" ").some((w) => w.startsWith(t))).slice(0, 2);
}

export function submit(text: string, purpose: Purpose): void {
	const query = text.trim();
	if (query === "") return;
	const at = parseLatLon(query);
	if (at) return dropPin(at, null, purpose);
	const link = findLink(query);
	if (link) return void openLink(link);
	if (purpose.for === "find") addRecent(query);
	find({ text: query }, purpose);
}

export const openCategory = (category: Category, purpose: Purpose = FIND): void => find({ category }, purpose);

function find(query: Query, purpose: Purpose): void {
	const results = resultsPanel(query, purpose);
	if (panel().type === "search") replace(results);
	else push(results);
	void look(results, true);
}

export const searchHere = (p: ResultsPanel): void => void look(p, false);

async function look(p: ResultsPanel, fit: boolean): Promise<void> {
	const signal = ask(p);
	p.moved = false;
	p.result = null;
	const here = fit ? reference() : map.center;
	let framed = !fit;
	const tell = (result: NonNullable<ResultsPanel["result"]>) => {
		if (signal.aborted) return;
		p.result = result;
		if (!framed && result.places.length > 0) {
			framed = true;
			frame(result.places, here);
		}
		// One answer, and everyone has spoken: straight to it.
		const only = result.places[0];
		if (!result.waiting && only && result.places.length === 1 && isShown(p) && "text" in p.query) {
			drop();
			openFound(only, p.purpose);
		}
	};
	if ("text" in p.query) return graph().places.search(p.query.text, here, null, tell, signal);
	if (!here) return tell({ places: [], replies: {}, waiting: false, failure: null });
	// What fits on the screen, between a short walk and a short drive.
	const radius = fit ? 2_500 : Math.min(20_000, Math.max(400, ((40_000_000 / 2 ** map.zoom) * Math.cos((here.lat * Math.PI) / 180)) / 1.6));
	return graph().places.category(p.query.category, categoryName(p.query.category), here, radius, tell, signal);
}

/** The first results and the person, when they are not worlds apart. */
function frame(places: Found[], here: LatLon | null): void {
	const first = places.slice(0, 8).map((f) => f.best.position);
	const near = first.filter((p) => quick(p, first[0]!) < 25_000);
	const me = here && Math.min(...near.map((p) => quick(p, here))) < 4_000 ? [here] : [];
	map.fit([...near, ...me], { maxZoom: 16 });
}

export function visible(p: ResultsPanel): Found[] {
	const all = p.result?.places ?? [];
	if (!p.openNow) return all;
	const now = new Date();
	return all.filter((f) => f.best.hours && isOpenNow(status(f.best.hours, now)));
}

export function chooseSuggestion(s: Suggestion, purpose: Purpose): void {
	if (s.type === "place") openFound(s.found, purpose);
	else submit(s.title, purpose);
}
