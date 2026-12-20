// The key a browser and a phone agree on (shared/pairing.ts), against the known answers the phone's tests read too (test/vectors.json).
import { describe, expect, it } from "vite-plus/test";
import { agree, agreed, CODE, compress, offer, openFrom, pairingId, PHONE_KEY, sealFor, sendingText } from "../../shared/pairing.ts";
import { type Bytes, fromBase64Url, toBase64Url } from "../../shared/protocol.ts";
import vectors from "../vectors.json" with { type: "json" };

const v = vectors.pairing;
const CURVE = { name: "ECDH", namedCurve: "P-256" } as const;

/** The curve, to write a point whole again as the phone does (live/Pairing.kt): y² = x³ − 3x + b. */
const P = 0xffffffff00000001000000000000000000000000ffffffffffffffffffffffffn;
const B = 0x5ac635d8aa3a93e7b3ebbd55769886bc651d06b0cc53b0f63bce3c3e27d2604bn;
const power = (base: bigint, exponent: bigint): bigint => {
	let out = 1n;
	for (let b = base % P, e = exponent; e > 0n; e >>= 1n, b = (b * b) % P) if (e & 1n) out = (out * b) % P;
	return out;
};
function expand(code: Bytes): Bytes {
	const x = BigInt(`0x${[...code.subarray(1)].map((byte) => byte.toString(16).padStart(2, "0")).join("")}`);
	const square = (((x * x - 3n) % P) * x + B) % P;
	let y = power((square + P) % P, (P + 1n) / 4n);
	if ((y * y) % P !== (square + P) % P) throw new TypeError("not a point");
	if (Number(y & 1n) !== (code[0]! & 1)) y = P - y;
	const whole = new Uint8Array(65);
	whole[0] = 4;
	whole.set(fromBase64Url(toBase64Url(Uint8Array.from(x.toString(16).padStart(64, "0").match(/../g)!.map((h) => parseInt(h, 16))))), 1);
	whole.set(Uint8Array.from(y.toString(16).padStart(64, "0").match(/../g)!.map((h) => parseInt(h, 16))), 33);
	return whole;
}

const half = (d: string, x: string, y: string) => crypto.subtle.importKey("jwk", { kty: "EC", crv: "P-256", d, x, y }, CURVE, false, ["deriveBits"]);

describe("a pairing", () => {
	it("is named after the code, which is the browser's half written short", async () => {
		const code = fromBase64Url(v.code);
		const whole = new Uint8Array([4, ...fromBase64Url(v.browser.x), ...fromBase64Url(v.browser.y)]);
		expect(toBase64Url(compress(whole))).toBe(v.code);
		expect(toBase64Url(expand(code))).toBe(toBase64Url(whole));
		expect(await pairingId(code)).toBe(v.id);
		expect(CODE.test(v.code)).toBe(true);
		expect(PHONE_KEY.test(v.phone.key)).toBe(true);
		expect(() => compress(code)).toThrow(TypeError);
	});

	it("gives the browser and the phone one key, which opens what the other sealed", async () => {
		const code = fromBase64Url(v.code);
		const phoneKey = fromBase64Url(v.phone.key);
		const browser = await agree(await half(v.browser.d, v.browser.x, v.browser.y), phoneKey, code, phoneKey);
		const phone = await agree(await half(v.phone.d, toBase64Url(phoneKey.subarray(1, 33)), toBase64Url(phoneKey.subarray(33))), expand(code), code, phoneKey);
		for (const { key, check } of [browser, phone]) {
			expect(await openFrom(key, v.id, "hello", v.hello)).toBe(v.hello.plaintext);
			expect(await openFrom(key, v.id, "sent", v.sent)).toBe(v.sent.plaintext);
			expect(await openFrom(key, v.id, "sent", v.way)).toBe(v.way.plaintext);
			// The four digits the phone shows, and the browser asks for.
			expect(check).toBe(v.check);
		}
		expect(v.check).toMatch(/^\d{4}$/);
		expect(await sealFor(browser.key, v.id, "hello", v.hello.plaintext, fromBase64Url(v.hello.iv))).toEqual({ iv: v.hello.iv, ct: v.hello.ct });
		expect(await openFrom(phone.key, v.id, "places", await sealFor(browser.key, v.id, "places", "{}"))).toBe("{}");
		// Sealed as one thing, it does not open as another, nor as another pairing's.
		await expect(openFrom(phone.key, v.id, "sent", v.hello)).rejects.toThrow();
		await expect(openFrom(phone.key, v.id.replace(/^./, "_"), "hello", v.hello)).rejects.toThrow();
	});

	it("sends a place, or a way by its two ends, as the phone reads them", () => {
		expect(sendingText({ k: "place", n: "Café des Sélénites", p: [46.11799, -0.42984] }, 1766230000000)).toBe(v.sent.plaintext);
		expect(sendingText({ k: "route", m: "walk", f: { n: "Gare de Sainte-Lune", p: [46.1212, -0.4257] }, to: { n: "Café des Sélénites", p: [46.11799, -0.42984] } }, 1766230060000)).toBe(v.way.plaintext);
		// Without a start, the way begins where the phone is: nothing says where the browser was.
		expect(sendingText({ k: "route", m: "cycle", to: { n: "Phare de Sainte-Lune", p: [46.13, -0.44] } }, 5)).toBe('{"v":1,"at":5,"k":"route","m":"cycle","to":{"n":"Phare de Sainte-Lune","p":[46.13,-0.44]}}');
	});

	it("gives another key to whoever has another half", async () => {
		// Someone who saw the code, and has no half of their own in it.
		const stranger = (await crypto.subtle.generateKey(CURVE, false, ["deriveBits"])) as CryptoKeyPair;
		const code = fromBase64Url(v.code);
		const theirs = new Uint8Array((await crypto.subtle.exportKey("raw", stranger.publicKey)) as ArrayBuffer);
		const theirEnd = await agree(stranger.privateKey, expand(code), code, theirs);
		await expect(openFrom(theirEnd.key, v.id, "hello", v.hello)).rejects.toThrow();
		// The browser, given the half of that stranger by a site that lies, ends with what the stranger has: and the
		// phone in the person's hand, which made its own half, shows other digits than those the browser asks for.
		const deceived = await agree(await half(v.browser.d, v.browser.x, v.browser.y), theirs, code, theirs);
		expect(deceived.check).toBe(theirEnd.check);
		const honest = fromBase64Url(v.phone.key);
		const inHand = await agree(await half(v.phone.d, toBase64Url(honest.subarray(1, 33)), toBase64Url(honest.subarray(33))), expand(code), code, honest);
		await expect(openFrom(inHand.key, v.id, "places", await sealFor(deceived.key, v.id, "places", "{}"))).rejects.toThrow();
		// And what is no point of the curve is no half at all.
		const off = fromBase64Url(v.phone.key);
		off[64] = off[64]! ^ 1;
		await expect(agree(await half(v.browser.d, v.browser.x, v.browser.y), off, code, off)).rejects.toThrow();
	});

	it("starts with a code of the browser's own, and ends with the phone's half", async () => {
		const mine = await offer();
		expect(CODE.test(mine.code)).toBe(true);
		expect(mine.id).toBe(await pairingId(fromBase64Url(mine.code)));
		// The phone, here: it reads the code, makes its half, and seals its first word.
		const pair = (await crypto.subtle.generateKey(CURVE, false, ["deriveBits"])) as CryptoKeyPair;
		const phoneKey = new Uint8Array((await crypto.subtle.exportKey("raw", pair.publicKey)) as ArrayBuffer);
		const code = fromBase64Url(mine.code);
		const phone = await agree(pair.privateKey, expand(code), code, phoneKey);
		const hello = await sealFor(phone.key, mine.id, "hello", '{"v":1,"name":"Pixel"}');
		const browser = await agreed(mine, toBase64Url(phoneKey));
		expect(await openFrom(browser.key, mine.id, "hello", hello)).toBe('{"v":1,"name":"Pixel"}');
		expect(browser.check).toBe(phone.check);
		expect((await offer()).code).not.toBe(mine.code);
	});
});
