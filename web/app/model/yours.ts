import { readPoints, writeGeoJson, writeGpx, writeJson } from "../core/exchange.ts";
import { attempt, failureOf, ServiceError, signedOut } from "../data/http.ts";
import { dropVaultKey } from "../../shared/vault-key.ts";
import { type Browser, type Device, type DevicesPanel, devicesPanel, mapPanel, savedPanel, settingsPanel, type Used, type UsagePanel, usagePanel } from "../panels.ts";
import { loaded } from "../state/observed.ts";
import { exportPlaces, importPlaces } from "../state/places.ts";
import { count, failureText, say } from "../words.ts";
import { back, panel, push, tell } from "./stack.ts";

/** The person's own things: what they keep, how the map looks, what the services count, and who may come in. */

export const openSettings = (): void => push(settingsPanel());
export const openSavedList = (): void => push(savedPanel());
export const openMapPanel = (): void => void (panel().type === "map" ? back() : push(mapPanel()));

/** A request to this site itself. */
async function own<T>(path: string, init: RequestInit = {}): Promise<T> {
	const response = await fetch(`/api/v1/${path}`, init).catch(() => {
		throw new ServiceError("Offline", "maps");
	});
	if (response.status === 401) signedOut();
	if (!response.ok) throw new ServiceError(failureOf(response.status), "maps");
	return (response.status === 204 ? null : await response.json()) as T;
}

export function openUsage(): void {
	const p = usagePanel();
	push(p);
	void loadUsage(p);
}

export async function loadUsage(p: UsagePanel): Promise<void> {
	p.used = loaded(await attempt(10_000, async (signal) => (await own<{ products: Used[] }>("usage", { signal })).products));
}

export function openDevices(): void {
	const p = devicesPanel();
	push(p);
	void loadDevices(p);
}

export async function loadDevices(p: DevicesPanel): Promise<void> {
	const [devices, browsers] = await Promise.all([
		attempt(10_000, async (signal) => (await own<{ devices: Device[] }>("devices", { signal })).devices),
		attempt(10_000, async (signal) => (await own<{ sessions: Browser[] }>("sessions", { signal })).sessions),
	]);
	p.devices = loaded(devices);
	p.browsers = loaded(browsers);
}

/** Takes its key from a phone, or closes another browser. Its line goes once it is done. */
export async function unlink(p: DevicesPanel, what: "devices" | "sessions", id: string): Promise<void> {
	const done = await attempt(10_000, (signal) => own(`${what}/${encodeURIComponent(id)}`, { method: "DELETE", signal }));
	if (!done.ok) tell(failureText(done.failure));
	await loadDevices(p);
}

export async function signOut(): Promise<void> {
	const done = await attempt(10_000, (signal) => own("session", { method: "DELETE", signal }));
	if (!done.ok) return tell(failureText(done.failure));
	await dropVaultKey();
	location.replace("/");
}

// ----- files -----

const FORMATS = { json: ["favorites.json", "application/json", writeJson], gpx: ["favorites.gpx", "application/gpx+xml", writeGpx], geojson: ["favorites.geojson", "application/geo+json", writeGeoJson] } as const;
export type FileFormat = keyof typeof FORMATS;

export function exportFile(format: FileFormat): void {
	const [name, type, write] = FORMATS[format];
	const url = URL.createObjectURL(new Blob([write(exportPlaces())], { type }));
	const link = Object.assign(document.createElement("a"), { href: url, download: name });
	link.click();
	setTimeout(() => URL.revokeObjectURL(url), 10_000);
	tell(say("exported"));
}

export async function importFile(file: File): Promise<void> {
	try {
		tell(count("imported", importPlaces(readPoints(await file.text()))));
	} catch {
		tell(say("import_failed"));
	}
}

