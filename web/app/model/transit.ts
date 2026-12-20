import type { LatLon } from "../core/latlon.ts";
import type { Kind } from "../core/place.ts";
import type { Told } from "../core/alerts.ts";
import { type Departure, transitKind } from "../core/route.ts";
import { attempt } from "../data/http.ts";
import { graph } from "../graph.ts";
import { alertsPanel, runPanel, type StopPanel, stopPanel } from "../panels.ts";
import { BUSY, failed, ready } from "../state/observed.ts";
import { map } from "./map.ts";
import { panel, push, replace } from "./stack.ts";

/** The departures of a stop, and the run of a vehicle (ui/AppModel.kt, "Public transport"). */

let stopAt = 0;

export function openStop(name: string, position: LatLon, stopId: string | null, kind: Kind, move = true): void {
	const p = stopPanel(name, position, stopId, kind);
	if (panel().type === "search") replace(p);
	else push(p);
	if (move) map.goTo(position, 16.5);
	void loadStop(p);
}

async function loadStop(p: StopPanel): Promise<void> {
	stopAt = Date.now();
	const { transit } = graph();
	const answer = await attempt(12_000, (signal) => (p.stopId !== null ? transit.at(p.stopId, 60, signal) : transit.around(p.position, 160, 60, signal)));
	if (answer.ok) {
		p.departures = ready(answer.value);
		p.asked = Date.now();
	} else if (p.departures.state !== "ready") p.departures = failed(answer.failure);
}

export function refreshStop(p: StopPanel): void {
	if (!document.hidden && Date.now() - stopAt > 45_000) void loadStop(p);
}

export function retryStop(p: StopPanel): void {
	p.departures = BUSY;
	void loadStop(p);
}

export function openAlerts(of: { line: string | null; kind?: Kind | null; mode?: string; color: string | null; textColor: string | null; told: Told[] }): void {
	push(alertsPanel(of.line, of.kind ?? (of.mode ? transitKind(of.mode) : null), of.color, of.textColor, of.told));
}

export async function openRun(d: Departure): Promise<void> {
	const p = runPanel(d);
	push(p);
	const id = d.tripId;
	const answer = id === null ? null : await attempt(12_000, (signal) => graph().transit.trip(id, signal));
	p.run = answer?.ok ? (answer.value ? ready(answer.value) : failed("NotFound")) : failed(answer?.failure ?? "NotFound");
	p.asked = Date.now();
}
