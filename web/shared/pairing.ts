/**
 * A browser and a phone, brought together by a code the one shows and the other reads with its camera (CONTRACT.md,
 * "A browser and a phone"). The code is the browser's half of a key agreement, and the phone's half comes back through
 * the site. What the two then seal for each other the site keeps and cannot read: it never saw the code, which went
 * from a screen to a lens. Runs in browsers, Workers and Node, like protocol.ts.
 */
import { type Bytes, fromBase64Url, hkdfSha256, openText, sealText, type SealedUpdate, toBase64Url } from "./protocol.ts";

const CURVE = { name: "ECDH", namedCurve: "P-256" } as const;
const ID_INFO = "beyondmaps/v1/pairing/id";
const KEY_INFO = "beyondmaps/v1/pairing/key";
const CHECK_INFO = "beyondmaps/v1/pairing/check";

const encoder = new TextEncoder();
const zeros = new Uint8Array(32);

/** What a code follows in the address the phone reads: `https://host/#pair:<code>`. */
export const PAIR_HASH = "pair:";
/** A code: the browser's public key, a point of P-256 written short (33 bytes), as base64url. */
export const CODE = /^[A-Za-z0-9_-]{44}$/;
/** The phone's public key, the point written whole (65 bytes), as base64url. */
export const PHONE_KEY = /^[A-Za-z0-9_-]{87}$/;

/** A point as Web Crypto writes it (4, x, y) made short: 2 or 3 by whether y is even, then x. */
export function compress(point: Bytes): Bytes {
	if (point.byteLength !== 65 || point[0] !== 4) {
		throw new TypeError("not a point");
	}
	const short = new Uint8Array(33);
	short[0] = 2 + (point[64]! & 1);
	short.set(point.subarray(1, 33), 1);
	return short;
}

/** What the site calls a pairing. It comes from the code, which the site is never given. */
export async function pairingId(code: Bytes): Promise<string> {
	return toBase64Url(await hkdfSha256(code, zeros, encoder.encode(ID_INFO), 16));
}

export interface Offer {
	/** The browser's own half, which it can use and not read. */
	own: CryptoKey;
	code: string;
	id: string;
}

/** The browser's half of a pairing: a key that never leaves it, and the code to show. */
export async function offer(): Promise<Offer> {
	const pair = await crypto.subtle.generateKey(CURVE, false, ["deriveBits"]);
	const code = compress(new Uint8Array(await crypto.subtle.exportKey("raw", pair.publicKey)));
	return { own: pair.privateKey, code: toBase64Url(code), id: await pairingId(code) };
}

export interface Agreed {
	/** What the two seal with. It can be used and not read. */
	key: CryptoKey;
	/**
	 * Four digits that only the two can work out. The phone shows them and the person types them in the browser, which
	 * so knows that the phone that answered is the one in their hand, and not another that saw the code first.
	 */
	check: string;
}

/**
 * What the two end with, from one's own half and the public half of the other ([theirs], written whole). Both public
 * halves go into it as they travelled, the code then the phone's: with other halves it is another key, and other
 * digits. Throws when [theirs] is no point of the curve.
 */
export async function agree(own: CryptoKey, theirs: Bytes, code: Bytes, phone: Bytes): Promise<Agreed> {
	const other = await crypto.subtle.importKey("raw", theirs, CURVE, false, []);
	const shared = new Uint8Array(await crypto.subtle.deriveBits({ name: "ECDH", public: other }, own, 256));
	const both = new Uint8Array(code.byteLength + phone.byteLength);
	both.set(code);
	both.set(phone, code.byteLength);
	const salt = new Uint8Array(await crypto.subtle.digest("SHA-256", both));
	const key = await crypto.subtle.importKey("raw", await hkdfSha256(shared, salt, encoder.encode(KEY_INFO), 32), "AES-GCM", false, ["encrypt", "decrypt"]);
	const four = await hkdfSha256(shared, salt, encoder.encode(CHECK_INFO), 4);
	return { key, check: String(new DataView(four.buffer, four.byteOffset, 4).getUint32(0) % 10_000).padStart(4, "0") };
}

/** What the browser ends with, once the site has passed on the phone's half. */
export function agreed(o: Offer, phoneKey: string): Promise<Agreed> {
	const phone = fromBase64Url(phoneKey);
	return agree(o.own, phone, fromBase64Url(o.code), phone);
}

type At = [lat: number, lon: number];

/**
 * What a browser sends the phone: a place, or a way by its two ends and how one goes. Without [f], the way starts
 * where the phone is. The phone looks the way up itself: no line is sent, and nothing of where the browser is.
 */
export type Sending = { k: "place"; n: string; p: At } | { k: "route"; m: "drive" | "transit" | "walk" | "cycle"; f?: { n: string; p: At }; to: { n: string; p: At } };

/** A sending as it is sealed: [at] is when it was sent, by which the phone tells one it has had from a new one. */
export const sendingText = (what: Sending, at: number): string => JSON.stringify({ v: 1, at, ...what });

/** Sealed for the other one of a pairing, under the name of what it is: it cannot pass for something else, nor for another pairing's. */
export const sealFor = (key: CryptoKey, id: string, name: string, text: string, iv?: Bytes): Promise<SealedUpdate> => sealText(key, `pairing/${id}/${name}`, text, iv);

/** Throws when it was sealed with another key, under another name or for another pairing. */
export const openFrom = (key: CryptoKey, id: string, name: string, sealed: SealedUpdate): Promise<string> => openText(key, `pairing/${id}/${name}`, sealed);
