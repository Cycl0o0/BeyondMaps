import { createSignal } from "solid-js";
import { agreed, type Offer, offer, openFrom, PAIR_HASH, sealFor, type Sending, sendingText } from "../../shared/pairing.ts";
import { hashToken, newToken } from "../../shared/protocol.ts";
import { site } from "../../shared/site.ts";
import { dropVaultKey, keepVaultKey, vaultKey } from "../../shared/vault-key.ts";
import { type Failure, failureOf, ServiceError } from "../data/http.ts";
import { allPlaces, mergePlaces, samePlaces, takePlaces, whenPlacesChange } from "./places.ts";
import { placesOf, writeHere, written } from "./vault.ts";

/**
 * This browser and a phone, on a site that knows nobody (CONTRACT.md, "A browser and a phone"). The browser shows a
 * code, the app reads it with the camera, and the two then have a key the site never saw: the saved places are the
 * same on both, and a place or a way found here can be sent to the phone.
 */

/** Whether this site brings browsers and phones together at all. */
export const pairs = site.public && site.pairings > 0;

/** What this browser remembers of its phone. The key itself is beside it, kept so that it can be used and not read. */
interface Kept {
	id: string;
	token: string;
	/** How the phone called itself. */
	phone: string | null;
	since: number;
}

export type Pairing =
	| { is: "none" }
	/** A code is on the screen: [link] is what it says. */
	| { is: "offered"; link: string }
	/** A phone read the code and shows four digits, which are asked for here. [left]: the tries that remain. */
	| { is: "met"; phone: string | null; left: number }
	/**
	 * The code was not read in time, what answered had not read it, the digits typed were not those of the phone that
	 * answered, or this browser cannot keep a key.
	 */
	| { is: "over"; why: "late" | "key" | "digits" | "browser" }
	| { is: "linked"; phone: string | null; since: number };

const RECORD = "pairing";
const KEY = "pairing";
/** How often the site is asked whether a phone has read the code. */
const WAIT_MS = 2_000;
const SETTLE_MS = 700;
/** How many times the digits may be typed: a guess is right one time in ten thousand. */
export const GUESSES = 3;
const LOOK_MS = 60_000;
const TRIES = 3;

function recalled(): Kept | null {
	try {
		const kept = JSON.parse(localStorage.getItem(RECORD) ?? "null") as Partial<Kept> | null;
		return kept && typeof kept.id === "string" && typeof kept.token === "string" ? { id: kept.id, token: kept.token, phone: typeof kept.phone === "string" ? kept.phone : null, since: Number(kept.since) || 0 } : null;
	} catch {
		return null;
	}
}

let kept: Kept | null = pairs ? recalled() : null;
const [state, setState] = createSignal<Pairing>(kept ? { is: "linked", phone: kept.phone, since: kept.since } : { is: "none" });
export const pairing = state;
/** Whether a phone shares the places of this browser: those removed here are then kept as such until it knows. */
export const isPaired = (): boolean => kept !== null;
export const linked = (): boolean => state().is === "linked";

/** Why the last thing asked of the site did not go through; null when it did. "Full": the site keeps no more pairings; "TooMany": too many codes from here today. */
const [trouble, setTrouble] = createSignal<Failure | "Full" | "TooMany" | null>(null);
export { trouble as pairingTrouble };

/** Changes made here that the phone does not have yet. */
let unsent = false;
let revision = 0;

async function ask(path: string, token: string | null, init: { method?: string; json?: unknown } = {}): Promise<Response> {
	try {
		return await fetch(`/api/v1/pairings/${path}`, {
			method: init.method ?? "GET",
			headers: { ...(token ? { Authorization: `Bearer ${token}` } : {}), ...(init.json !== undefined ? { "Content-Type": "application/json" } : {}) },
			...(init.json !== undefined ? { body: JSON.stringify(init.json) } : {}),
		});
	} catch {
		throw new ServiceError("Offline", "pairing");
	}
}

/** The phone has undone the pairing, or the site has forgotten it: nothing ties this browser any more. The places stay. */
async function forget(): Promise<void> {
	kept = null;
	revision = 0;
	unsent = false;
	localStorage.removeItem(RECORD);
	await dropVaultKey(KEY);
	writeHere();
	setState({ is: "none" });
}

// ----- the code -----

let shown: { offer: Offer; token: string; timer: ReturnType<typeof setInterval> } | null = null;
/** The phone that read the code, until the digits it shows are typed here: nothing is shared with it before. */
let met: { id: string; token: string; key: CryptoKey; check: string; phone: string | null } | null = null;

function hide(): void {
	if (shown) clearInterval(shown.timer);
	shown = null;
}

/** Leaves at the site nothing of a pairing that was not made. */
function drop(id: string, token: string): void {
	void ask(id, token, { method: "DELETE" }).catch(() => {});
}

/** `Firefox · macOS`, from what a browser says of itself: how the phone lists this one. */
export function browserName(agent: string): string {
	const one = (names: [RegExp, string][]) => names.find(([pattern]) => pattern.test(agent))?.[1];
	const name = one([[/Edg\//, "Edge"], [/Firefox\//, "Firefox"], [/OPR\//, "Opera"], [/Chrome\//, "Chrome"], [/Safari\//, "Safari"]]);
	const system = one([[/Android/, "Android"], [/iPhone|iPad/, "iOS"], [/Mac OS X/, "macOS"], [/Windows/, "Windows"], [/Linux|CrOS/, "Linux"]]);
	return [name, system].filter(Boolean).join(" · ") || agent.slice(0, 40) || "?";
}

/** A phone read the code: its half makes the key, which has to open its first word. Then its digits are asked for. */
async function meet(mine: Offer, token: string, phone: { key: string; hello: { iv: string; ct: string } }): Promise<void> {
	try {
		const { key, check } = await agreed(mine, phone.key);
		const said = JSON.parse(await openFrom(key, mine.id, "hello", phone.hello)) as { name?: unknown };
		const name = typeof said.name === "string" && said.name.trim() !== "" ? said.name.trim().slice(0, 60) : null;
		met = { id: mine.id, token, key, check, phone: name };
		setState({ is: "met", phone: name, left: GUESSES });
	} catch {
		// Not the half of whoever read the code: nothing is shared with them.
		drop(mine.id, token);
		setState({ is: "over", why: "key" });
	}
}

/**
 * The digits the person reads on their phone. Right, the two are paired, and only then does anything of this browser
 * go to the phone: another phone that saw the code first shows digits the person does not see. Wrong too many times,
 * the pairing is undone.
 */
export async function confirm(digits: string): Promise<void> {
	const other = met;
	const now = state();
	if (!other || now.is !== "met") return;
	if (digits !== other.check) {
		if (now.left > 1) return void setState({ ...now, left: now.left - 1 });
		met = null;
		drop(other.id, other.token);
		return void setState({ is: "over", why: "digits" });
	}
	met = null;
	try {
		await keepVaultKey(other.key, KEY);
	} catch {
		// A key that is not kept is a pairing that ends with the page: better none.
		drop(other.id, other.token);
		return void setState({ is: "over", why: "browser" });
	}
	kept = { id: other.id, token: other.token, phone: other.phone, since: Date.now() };
	localStorage.setItem(RECORD, JSON.stringify(kept));
	setState({ is: "linked", phone: other.phone, since: kept.since });
	// How this browser calls itself: by it, the phone knows the digits were typed, and what to list.
	const about = await sealFor(other.key, other.id, "browser", JSON.stringify({ v: 1, name: browserName(navigator.userAgent) }));
	await ask(`${other.id}/items/browser`, other.token, { method: "PUT", json: { baseRev: 0, ...about } }).catch(() => {});
	unsent = true;
	void syncPairing();
}

/** Makes a code and shows it, until a phone reads it or its time is up. */
export async function showCode(): Promise<void> {
	if (!pairs || kept) return;
	hide();
	setTrouble(null);
	try {
		const mine = await offer();
		const token = newToken();
		const made = await ask(mine.id, null, { method: "PUT", json: { tokenHash: await hashToken(token) } });
		if (!made.ok) {
			const said = ((await made.json().catch(() => null)) as { error?: string } | null)?.error;
			setTrouble(said === "full" ? "Full" : said === "too_many_pairings" ? "TooMany" : failureOf(made.status));
			return;
		}
		const look = async () => {
			if (shown?.offer !== mine) return;
			const answer = await ask(mine.id, token).catch(() => null);
			if (shown?.offer !== mine || answer === null) return;
			// The site says when the time of a code is up: its clock, not this one.
			if (answer.status === 404) {
				hide();
				setState({ is: "over", why: "late" });
				return;
			}
			if (!answer.ok) return;
			const { phone } = (await answer.json()) as { phone: { key: string; hello: { iv: string; ct: string } } | null };
			if (phone && shown?.offer === mine) {
				hide();
				await meet(mine, token, phone);
			}
		};
		shown = { offer: mine, token, timer: setInterval(() => void look(), WAIT_MS) };
		setState({ is: "offered", link: `${location.origin}/#${PAIR_HASH}${mine.code}` });
	} catch (error) {
		setTrouble(error instanceof ServiceError ? error.failure : "BadAnswer");
	}
}

/** The code leaves the screen, read or not, before the two were paired: the site forgets it. */
export function hideCode(): void {
	if (shown) drop(shown.offer.id, shown.token);
	if (met) drop(met.id, met.token);
	met = null;
	hide();
	if (state().is !== "linked") setState({ is: "none" });
	setTrouble(null);
}

/** Undoes the pairing, here and at the site, where the phone learns of it. */
export async function unpair(): Promise<void> {
	const was = kept;
	if (!was) return;
	await forget();
	await ask(was.id, was.token, { method: "DELETE" }).catch(() => {});
}

// ----- what the two share -----

let running: Promise<void> | null = null;
let again = false;

/** Brings the places of this browser and those of the phone together. One at a time; asked again meanwhile, it is done once more. */
export function syncPairing(): Promise<void> {
	if (running) {
		again = true;
		return running;
	}
	running = (async () => {
		const mine = kept;
		const key = mine && (await vaultKey(KEY));
		if (!mine) return;
		if (!key) {
			// The browser has lost the key: what the phone seals can no longer be read here.
			await unpair();
			return;
		}
		try {
			const known = await ask(mine.id, mine.token);
			if (known.status === 404 || known.status === 401) {
				await forget();
				setEnded(true);
				return;
			}
			if (!known.ok) throw new ServiceError(failureOf(known.status), "pairing");
			const { items } = (await known.json()) as { items: Record<string, { rev: number }> };
			const there = items.places?.rev ?? 0;
			if (there === revision && !unsent && there !== 0) return void setTrouble(null);
			for (let i = 0; i < TRIES; i++) {
				const read = there === 0 && i === 0 ? null : await ask(`${mine.id}/items/places`, mine.token);
				if (read && !read.ok && read.status !== 404) throw new ServiceError(failureOf(read.status), "pairing");
				const item = read?.ok ? ((await read.json()) as { rev: number; iv: string; ct: string }) : null;
				const theirs = item ? placesOf(await openFrom(key, mine.id, "places", item)) : [];
				const merged = mergePlaces(allPlaces(), theirs);
				takePlaces(merged);
				writeHere();
				if (item && samePlaces(merged, theirs)) {
					revision = item.rev;
					unsent = false;
					return void setTrouble(null);
				}
				const put = await ask(`${mine.id}/items/places`, mine.token, { method: "PUT", json: { baseRev: item?.rev ?? 0, ...(await sealFor(key, mine.id, "places", written(merged))) } });
				if (put.ok) {
					revision = ((await put.json()) as { rev: number }).rev;
					unsent = false;
					return void setTrouble(null);
				}
				// The phone wrote in between: read again, merged again.
				if (put.status !== 409) throw new ServiceError(failureOf(put.status), "pairing");
			}
			throw new ServiceError("ServerError", "pairing");
		} catch (error) {
			setTrouble(error instanceof ServiceError ? error.failure : "BadAnswer");
		}
	})().finally(() => {
		running = null;
		if (again) {
			again = false;
			void syncPairing();
		}
	});
	return running;
}

/** The phone undid the pairing since this page last looked: said once. */
const [ended, setEnded] = createSignal(false);
export { ended as pairingEnded };
export const heardEnded = (): void => void setEnded(false);

/** A place or a way for the phone, which finds it the next time the app is looked at. */
export async function sendToPhone(what: Sending): Promise<boolean> {
	const mine = kept;
	const key = mine && (await vaultKey(KEY));
	if (!mine || !key) return false;
	const sealed = await sealFor(key, mine.id, "sent", sendingText(what, Date.now()));
	const sent = await ask(`${mine.id}/sent`, mine.token, { method: "POST", json: sealed }).catch(() => null);
	if (sent?.status === 404 || sent?.status === 401) {
		await forget();
		setEnded(true);
	}
	return sent?.ok === true;
}

let timer: ReturnType<typeof setTimeout> | undefined;

/** Follows what the phone writes for as long as the page is looked at, and sends it what changes here. */
export function followPairing(): void {
	if (!pairs) return;
	whenPlacesChange(() => {
		if (!kept) return;
		unsent = true;
		clearTimeout(timer);
		timer = setTimeout(() => void syncPairing(), SETTLE_MS);
	});
	if (kept) {
		unsent = true;
		void syncPairing();
	}
	setInterval(() => {
		if (kept && !document.hidden && navigator.onLine) void syncPairing();
	}, LOOK_MS);
	document.addEventListener("visibilitychange", () => {
		if (kept && !document.hidden) void syncPairing();
	});
	addEventListener("online", () => kept && void syncPairing());
	// Another window of this browser made the pairing, or undid it.
	addEventListener("storage", (e) => {
		if (e.key !== RECORD && e.key !== null) return;
		const was = kept?.id;
		kept = recalled();
		if (kept?.id === was) return;
		hide();
		met = null;
		revision = 0;
		setState(kept ? { is: "linked", phone: kept.phone, since: kept.since } : { is: "none" });
		if (kept) void syncPairing();
	});
}
