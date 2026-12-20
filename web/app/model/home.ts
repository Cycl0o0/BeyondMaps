import { sortAlerts } from "../core/alerts.ts";
import { quick } from "../core/geodesy.ts";
import type { LatLon } from "../core/latlon.ts";
import { type Departure, transitKind } from "../core/route.ts";
import { folded } from "../core/text.ts";
import { attempt } from "../data/http.ts";
import { graph } from "../graph.ts";
import type { Board, HomePanel, LineBoard } from "../panels.ts";
import { BUSY, failed, ready, valueOf } from "../state/observed.ts";
import { ROLES, saved, type SavedPlace } from "../state/places.ts";
import { fix } from "../state/position.ts";
import { settings } from "../state/settings.ts";
import { card } from "./card.ts";
import { requestOf } from "./directions.ts";
import { refreshRentals } from "./rentals.ts";

/** The first panel: the board of the nearest stop, and the way to each kept place (ui/AppModel.kt, "Home"). */

let boardAt: { at: LatLon; when: number } | null = null;
let timesAt: { at: LatLon; when: number } | null = null;

/** The kept places changed: the times to them are asked again. */
export function forgetTimes(): void {
	timesAt = null;
}

export function refreshHome(home: HomePanel): void {
	const here = fix()?.position;
	// Only while it can be seen.
	if (!here || card.target === "Peek" || document.hidden) return;
	const now = Date.now();
	if (!boardAt || now - boardAt.when > 60_000 || quick(boardAt.at, here) > 200) {
		boardAt = { at: here, when: now };
		void loadBoard(home, here);
	}
	refreshRentals(home, here);
	if (!timesAt || now - timesAt.when > 5 * 60_000 || quick(timesAt.at, here) > 400) {
		timesAt = { at: here, when: now };
		const places = [...saved()].sort((a, b) => ROLES.indexOf(a.role) - ROLES.indexOf(b.role)).slice(0, 6);
		for (const place of places) void timeTo(home, place, here);
	}
}

async function loadBoard(home: HomePanel, here: LatLon): Promise<void> {
	home.board ??= BUSY;
	const answer = await attempt(12_000, (signal) => graph().transit.around(here, 450, 40, signal));
	if (answer.ok) {
		home.board = ready(nearest(answer.value, here));
		home.asked = Date.now();
	} else if (!valueOf(home.board)) home.board = failed(answer.failure);
}

async function timeTo(home: HomePanel, place: SavedPlace, here: LatLon): Promise<void> {
	const told = (seconds: number) => {
		home.times = { ...home.times, [place.id]: seconds };
	};
	if (quick(place.position, here) < 60) return told(0);
	const mode = settings().mode === "Transit" ? "Drive" : settings().mode;
	const answer = await graph().routes.routes({ ...requestOf([here, place.position], mode), alternatives: false });
	if (answer.ok && answer.value[0]) told(answer.value[0].durationS);
}

function groups<T>(list: T[], key: (item: T) => string): T[][] {
	const out = new Map<string, T[]>();
	for (const item of list) out.set(key(item), [...(out.get(key(item)) ?? []), item]);
	return [...out.values()];
}

/** The nearest stop that has departures, its lines with their next times. */
export function nearest(list: Departure[], here: LatLon): Board | null {
	const away = (d: Departure) => quick(d.stop.position, here);
	const least = (g: Departure[]) => Math.min(...g.map(away));
	const stop = groups(list, (d) => folded(d.stop.name)).sort((a, b) => least(a) - least(b))[0];
	if (!stop) return null;
	const first = [...stop].sort((a, b) => away(a) - away(b))[0]!;
	return { stop: first.stop.name, position: first.stop.position, stopId: first.stop.stopId, lines: lines(stop) };
}

let linesOf: { list: Departure[]; lines: LineBoard[] } | null = null;

/** The lines of a stop; what is said of each holds for the vehicles of the next hour. The last board is kept: the screen asks for it each time it is drawn. */
export const lines = (list: Departure[]): LineBoard[] => {
	if (linesOf?.list === list) return linesOf.lines;
	const out = groups(list, (d) => `${d.line ?? d.mode}|${d.headsign === null ? "" : folded(d.headsign)}`)
		.map((g): LineBoard => {
			const from = Math.min(Date.now(), g[0]!.time);
			const told = sortAlerts(g.flatMap((d) => d.alerts), { stops: [...new Set(g.map((d) => d.stop.name))], headsign: g[0]!.headsign, from, to: Math.max(g[0]!.time, from + 3_600_000) });
			return { line: g[0]!.line, kind: transitKind(g[0]!.mode), color: g[0]!.color, textColor: g[0]!.textColor, headsign: g[0]!.headsign, next: g, told };
		})
		.sort((a, b) => (a.line?.length ?? 9) - (b.line?.length ?? 9) || compare(a.line ?? "", b.line ?? "") || compare(a.headsign ?? "", b.headsign ?? ""));
	linesOf = { list, lines: out };
	return out;
};

const compare = (a: string, b: string) => (a < b ? -1 : a > b ? 1 : 0);
