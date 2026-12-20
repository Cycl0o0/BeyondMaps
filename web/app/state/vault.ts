import { createSignal } from "solid-js";
import { openItem, sealItem } from "../../shared/account.ts";
import { vaultKey } from "../../shared/vault-key.ts";
import { allPlaces, mergePlaces, readPlace, samePlaces, type SavedPlace, takePlaces, whenPlacesChange, writePlace } from "./places.ts";
import { failureOf, type Failure, ServiceError, signedOut } from "../data/http.ts";

/**
 * What the phone and this page share, sealed with a key that comes from the password: the server keeps what it cannot
 * read (CONTRACT.md). The saved places, merged one by one, and the way to see where the phone is.
 */

/** How it stands: being opened, open, or why not. */
export type VaultState = { is: "opening" } | { is: "open" } | /** This browser has forgotten the key. */ { is: "locked" } | /** Sealed with another password. */ { is: "other" } | { is: "failed"; failure: Failure };

const [state, setState] = createSignal<VaultState>({ is: "opening" });
export const vaultState = state;

/** The share by which the phone shows itself; null when its owner has not turned that on. */
export interface PhoneShare {
	secret: string;
	name: string | null;
}
const [phone, setPhone] = createSignal<PhoneShare | null | undefined>(undefined);
/** Undefined until it is known. */
export const phoneShare = phone;

/** Changes made here that the server does not have yet. */
const [unsaved, setUnsaved] = createSignal(false);
export { unsaved };

interface Sealed {
	rev: number;
	iv: string;
	ct: string;
}

/** The places as this browser last had them, sealed like the server's: it starts with them, and loses no change made without a connection. */
const KEPT = "vault/places";
const revisions: Record<string, number> = {};

async function ask(path: string, init?: RequestInit): Promise<Response> {
	let response: Response;
	try {
		response = await fetch(`/api/v1/vault${path}`, init);
	} catch {
		throw new ServiceError("Offline", "vault");
	}
	if (response.status === 401) {
		signedOut();
		throw new ServiceError("Forbidden", "vault");
	}
	return response;
}

async function read(key: CryptoKey, name: string): Promise<{ rev: number; text: string | null }> {
	const response = await ask(`/${name}`);
	if (response.status === 404) return { rev: 0, text: null };
	if (!response.ok) throw new ServiceError(failureOf(response.status), "vault");
	const item = (await response.json()) as Sealed;
	let text: string;
	try {
		text = await openItem(key, name, item);
	} catch {
		throw new ServiceError("KeyRefused", "vault");
	}
	return { rev: item.rev, text };
}

/** False when the phone wrote in between. */
async function write(key: CryptoKey, name: string, from: number, text: string): Promise<boolean> {
	const response = await ask(`/${name}`, { method: "PUT", headers: { "Content-Type": "application/json" }, body: JSON.stringify({ baseRev: from, ...(await sealItem(key, name, text)) }) });
	if (response.status === 409) return false;
	if (!response.ok) throw new ServiceError(failureOf(response.status), "vault");
	revisions[name] = ((await response.json()) as { rev: number }).rev;
	return true;
}

export const written = (places: SavedPlace[]) => JSON.stringify({ v: 1, places: places.map(writePlace) });
export function placesOf(text: string | null): SavedPlace[] {
	const list = text === null ? [] : (JSON.parse(text) as { places?: unknown }).places;
	return Array.isArray(list) ? list.flatMap((p) => readPlace(p) ?? []) : [];
}

async function keep(key: CryptoKey): Promise<void> {
	localStorage.setItem(KEPT, JSON.stringify({ ...(await sealItem(key, "places", written(allPlaces()))), unsaved: unsaved() }));
}

async function recall(key: CryptoKey): Promise<void> {
	const kept = localStorage.getItem(KEPT);
	if (!kept) return;
	try {
		const item = JSON.parse(kept) as Sealed & { unsaved?: boolean };
		const places = placesOf(await openItem(key, "places", item));
		takePlaces(mergePlaces(allPlaces(), places));
		setUnsaved(item.unsaved === true);
	} catch {
		// Sealed with a password of before: the server has the rest.
		localStorage.removeItem(KEPT);
	}
}

const TRIES = 3;
/** An item nobody has written yet. */
const NONE = { rev: 0, text: null };

/** Brings the places of this page and those of the phone together. */
async function syncPlaces(key: CryptoKey, exists: boolean): Promise<void> {
	for (let i = 0; i < TRIES; i++) {
		const { rev, text } = exists || i > 0 ? await read(key, "places") : NONE;
		revisions.places = rev;
		const there = placesOf(text);
		const merged = mergePlaces(allPlaces(), there);
		takePlaces(merged);
		if ((text === null && merged.length === 0) || samePlaces(merged, there) || (await write(key, "places", rev, written(merged)))) {
			setUnsaved(false);
			await keep(key);
			return;
		}
		// The phone wrote in between: read again, merged again.
	}
	throw new ServiceError("ServerError", "vault");
}

async function readPhone(key: CryptoKey, exists: boolean): Promise<void> {
	const { rev, text } = exists ? await read(key, "phone") : NONE;
	revisions.phone = rev;
	const value = text === null ? {} : (JSON.parse(text) as { secret?: unknown; name?: unknown });
	const next = typeof value.secret === "string" && value.secret !== "" ? { secret: value.secret, name: typeof value.name === "string" && value.name !== "" ? value.name : null } : null;
	if (phone()?.secret !== next?.secret || phone() === undefined) setPhone(next);
}

let running: Promise<void> | null = null;
let again = false;

/** [whole]: whatever the server says of the revisions. One at a time; asked again meanwhile, it is done once more. */
export function syncVault(whole = true): Promise<void> {
	if (running) {
		again ||= whole;
		return running;
	}
	running = (async () => {
		try {
			const key = await vaultKey();
			if (!key) {
				setState({ is: "locked" });
				return;
			}
			if (state().is === "opening") await recall(key);
			// Only what is there is asked for, and only when it changed.
			const { items } = (await (await ask("")).json()) as { items: Record<string, { rev: number }> };
			const stale = (name: string) => whole || (items[name]?.rev ?? 0) !== (revisions[name] ?? 0);
			if (stale("places") || unsaved()) await syncPlaces(key, "places" in items);
			if (stale("phone")) await readPhone(key, "phone" in items);
			setState({ is: "open" });
		} catch (error) {
			const failure = error instanceof ServiceError ? error.failure : "BadAnswer";
			setState(failure === "KeyRefused" ? { is: "other" } : { is: "failed", failure });
		}
	})().finally(() => {
		running = null;
		if (again) {
			again = false;
			void syncVault();
		}
	});
	return running;
}

/** Where the places are kept on a site that knows nobody: in this browser, as they are. */
const HERE = "places";

/** Keeps the places as they are now, where [keepHere] keeps them: after those of a phone were merged in. */
export let writeHere: () => void = () => {};

/**
 * A public site (`public` in site.json) has no vault: the places a visitor keeps stay in their browser, which is theirs
 * to empty. Another window of it that changes them is followed. [whole]: whether a place that was removed is still
 * kept as such, for a phone that has yet to learn of it (state/pairing.ts).
 */
export function keepHere(whole: () => boolean = () => false): void {
	const recall = () => {
		try {
			takePlaces(placesOf(localStorage.getItem(HERE)).filter((p) => !p.deleted || whole()));
		} catch {
			// Not written by this page: nothing is kept yet.
		}
	};
	recall();
	writeHere = () => localStorage.setItem(HERE, written(allPlaces().filter((p) => !p.deleted || whole())));
	whenPlacesChange(() => writeHere());
	addEventListener("storage", (e) => {
		if (e.key === HERE) recall();
	});
	setState({ is: "open" });
}

const SETTLE_MS = 700;
const LOOK_MS = 60_000;
let timer: ReturnType<typeof setTimeout> | undefined;

/** Opens the vault, and follows what the phone writes in it for as long as the page is looked at. */
export function followVault(): void {
	whenPlacesChange(() => {
		setUnsaved(true);
		clearTimeout(timer);
		timer = setTimeout(() => void syncVault(), SETTLE_MS);
		// Kept at once: the page may be closed before the server has it.
		void vaultKey().then((key) => key && keep(key));
	});
	void syncVault();
	setInterval(() => {
		if (!document.hidden && navigator.onLine) void syncVault(false);
	}, LOOK_MS);
	document.addEventListener("visibilitychange", () => {
		if (!document.hidden) void syncVault(false);
	});
	addEventListener("online", () => void syncVault());
}
